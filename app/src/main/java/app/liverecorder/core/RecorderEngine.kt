package app.liverecorder.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream

fun interface LiveResolver { suspend fun resolve(user: String): Resolution }

interface StreamOpener {
    @Throws(IOException::class) fun open(url: String): InputStream
    /** Makes a blocked [open] or read fail straight away. */
    fun abort()
}

enum class Phase { CONNECTING, WAITING, RECORDING, RECONNECTING }

data class RecorderStatus(
    val phase: Phase = Phase.CONNECTING,
    val recordedMs: Long = 0,
    val bytes: Long = 0,
    val reconnects: Int = 0,
    val nextTryAt: Long? = null,
    /** Why the last attempt did not give video, if it did not. */
    val problem: Resolution? = null,
    val failures: Int = 0,
)

/**
 * Finds the live, saves it, and keeps going through every kind of failure until cancelled.
 * Only a full disk makes it stop by itself, with a [StorageException].
 */
class RecorderEngine(
    private val resolver: LiveResolver,
    private val opener: StreamOpener,
    private val store: SessionStore,
    private val freeSpace: () -> Long,
    private val onSessionReady: (Session) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val maxPartBytes: Long = 2_000_000_000L,
) {
    private enum class Result { GOOD, SHORT, NOTHING }

    private val _status = MutableStateFlow(RecorderStatus())
    val status: StateFlow<RecorderStatus> = _status

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val offline = Backoff(10_000, 15_000, 20_000, 30_000, 45_000, 60_000)
    private val dropped = Backoff(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)

    private var session: Session? = null
    private var sink: SegmentSink? = null
    private var timeline = Timeline()
    private var earlierBytes = 0L

    /** The network changed: give up on a dead connection now and skip any waiting. */
    fun networkChanged() { opener.abort(); wake.trySend(Unit) }

    suspend fun run(user: String) {
        var offlineSince: Long? = null
        try {
            while (true) {
                _status.update {
                    it.copy(phase = when {
                        session != null -> Phase.RECONNECTING
                        it.phase == Phase.WAITING -> Phase.WAITING
                        else -> Phase.CONNECTING
                    }, nextTryAt = null)
                }
                val found = resolver.resolve(user)
                currentCoroutineContext().ensureActive()
                _status.update {
                    it.copy(problem = found.takeIf { r -> r !is Resolution.Live },
                        failures = if (found is Resolution.Failed) it.failures + 1 else 0)
                }
                if (found !is Resolution.Offline) offlineSince = null
                val wait = when (found) {
                    is Resolution.Live -> {
                        offline.reset()
                        if (record(user, found.streams)) dropped.reset()
                        dropped.next()
                    }
                    Resolution.Offline, Resolution.NotFound -> if (session != null) {
                        // Streamers often drop out and come back, so do not close the file at once.
                        val since = offlineSince ?: now().also { offlineSince = it }
                        if (now() - since >= END_GRACE_MS) { finishSession(); offline.next() } else 10_000L
                    } else offline.next()
                    else -> dropped.next()
                }
                _status.update {
                    it.copy(
                        phase = when {
                            session != null -> Phase.RECONNECTING
                            found is Resolution.Offline -> Phase.WAITING
                            else -> Phase.CONNECTING
                        },
                        nextTryAt = now() + wait,
                    )
                }
                withTimeoutOrNull(wait) { wake.receive() }
            }
        } finally {
            finishSession()
        }
    }

    /** True if a healthy stretch of video was saved. */
    private suspend fun record(user: String, streams: List<StreamOption>): Boolean {
        for (option in streams.take(4)) {
            var result = download(user, option.url)
            if (result == Result.NOTHING) continue
            var healthy = result == Result.GOOD
            // The same address usually still works after a drop, and this is the quickest way back.
            while (result == Result.GOOD) { result = download(user, option.url); healthy = true }
            return healthy
        }
        return false
    }

    private suspend fun download(user: String, url: String): Result = coroutineScope {
        val watcher = launch { try { awaitCancellation() } finally { opener.abort() } }
        var frames = 0L
        val opened = now()
        var firstFrame = 0L
        try {
            withContext(io) {
                opener.open(url).use { input ->
                    val reader = FlvReader(input)
                    sink?.newConnection()
                    val pending = ArrayDeque<FlvTag>() // setup data that arrives before any picture
                    var checked = now()
                    while (true) {
                        val tag = reader.next() ?: break
                        ensureActive()
                        val t = now()
                        if (frames == 0L && t - opened > NO_PICTURE_MS) throw IOException("No picture in stream")
                        val p = if (tag.type == FlvTag.VIDEO) FlvReader.video(tag.data) else null
                        val keyframe = p != null && p.kind == Kind.FRAME && p.key
                        if (session == null) {
                            if (!keyframe) { if (isSetup(tag, p)) pending += tag; continue }
                            timeline = Timeline(); earlierBytes = 0
                            openSession(user, 1)
                            pending.forEach { sink!!.accept(it) }
                        }
                        if (keyframe && sink!!.bytes >= maxPartBytes) nextPart(user)
                        if (sink!!.accept(tag)) {
                            if (frames++ == 0L) {
                                firstFrame = t
                                timeline.newSegment()
                                _status.update {
                                    it.copy(phase = Phase.RECORDING, problem = null, failures = 0, nextTryAt = null,
                                        reconnects = if (it.recordedMs > 0) it.reconnects + 1 else 0)
                                }
                            }
                            val out = timeline.video(tag.timestampMs, p!!.key)
                            if (t - checked >= 1_000 || (frames == 1L && out != null)) {
                                checked = t
                                sink!!.flush()
                                _status.update {
                                    it.copy(recordedMs = maxOf(it.recordedMs, (out ?: 0) + 1), bytes = earlierBytes + sink!!.bytes)
                                }
                                // Joining the pieces needs a second copy for a moment.
                                val unsaved = store.all().sumOf { it.bytes() }
                                if (freeSpace() < unsaved + RESERVE_BYTES) throw StorageException(null)
                            }
                        }
                    }
                }
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
        } finally {
            sink?.closeFile()
            watcher.cancel()
        }
        when {
            frames == 0L -> Result.NOTHING
            now() - firstFrame >= HEALTHY_MS -> Result.GOOD
            else -> Result.SHORT
        }
    }

    private fun isSetup(tag: FlvTag, p: VideoPacket?) =
        p?.kind == Kind.CONFIG || (tag.type == FlvTag.AUDIO && FlvReader.audio(tag.data) == Kind.CONFIG)

    private fun openSession(user: String, part: Int, startedAt: Long = now()) {
        val s = store.create(user, startedAt, part)
        session = s
        sink = sink?.also { it.moveTo(s) }?.takeIf { part > 1 } ?: SegmentSink(s)
        if (part == 1) _status.update { it.copy(recordedMs = 0, bytes = 0, reconnects = 0) }
    }

    private fun nextPart(user: String) {
        val old = session!!
        earlierBytes += sink!!.bytes
        openSession(user, old.part + 1, old.startedAt)
        onSessionReady(old)
    }

    private fun finishSession() {
        sink?.closeFile()
        sink = null
        session?.let { if (it.segments().isEmpty()) it.delete() else onSessionReady(it) }
        session = null
    }

    private companion object {
        const val END_GRACE_MS = 40_000L
        const val NO_PICTURE_MS = 20_000L
        const val HEALTHY_MS = 10_000L
        const val RESERVE_BYTES = 300_000_000L
    }
}
