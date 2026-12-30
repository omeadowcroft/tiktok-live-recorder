package app.liverecorder.core

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class StorageException(cause: Throwable?) : Exception(cause)

/** One recording that is still in pieces on disk. It survives a crash and can be finished later. */
class Session(val dir: File, val user: String, val startedAt: Long, val part: Int) {
    fun segments(): List<File> = dir.listFiles { f -> f.name.endsWith(".flv") }.orEmpty().sortedBy { it.name }
    fun bytes(): Long = segments().sumOf { it.length() }
    fun nextSegment(): File = File(dir, "%06d.flv".format((segments().lastOrNull()?.name?.take(6)?.toInt() ?: 0) + 1))
    fun delete() { dir.deleteRecursively() }
}

class SessionStore(private val root: File) {
    fun create(user: String, startedAt: Long, part: Int): Session {
        try {
            val dir = File(root, "$startedAt-$part-$user")
            if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create $dir")
            File(dir, META).writeText(JSONObject().put("user", user).put("startedAt", startedAt).put("part", part).toString())
            return Session(dir, user, startedAt, part)
        } catch (e: IOException) {
            throw StorageException(e)
        }
    }

    fun all(): List<Session> = root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.map { dir ->
        try {
            val o = JSONObject(File(dir, META).readText())
            Session(dir, o.getString("user"), o.getLong("startedAt"), o.getInt("part"))
        } catch (_: Exception) {
            Session(dir, "live", dir.lastModified(), 1) // damaged notes, but the footage may be fine
        }
    }

    private companion object { const val META = "session.json" }
}

/** Splits incoming footage into files that can each be read on their own. */
class SegmentSink(private var session: Session) {
    private var videoConfig: FlvTag? = null
    private var audioConfig: FlvTag? = null
    private var stream: BufferedOutputStream? = null
    private var writer: FlvWriter? = null
    private var closedBytes = session.bytes()

    val bytes: Long get() = closedBytes + (writer?.bytes ?: 0)

    fun newConnection() { closeFile(); videoConfig = null; audioConfig = null }

    /** Carry on in another session, keeping the codec setup of the current connection. */
    fun moveTo(next: Session) { closeFile(); session = next; closedBytes = next.bytes() }

    /** Returns true if this was a frame of video that was kept. */
    fun accept(tag: FlvTag): Boolean {
        try {
            when (tag.type) {
                FlvTag.VIDEO -> {
                    val p = FlvReader.video(tag.data) ?: return false
                    when (p.kind) {
                        Kind.CONFIG -> {
                            if (videoConfig?.data?.contentEquals(tag.data) != true) closeFile()
                            videoConfig = tag
                        }
                        Kind.FRAME -> {
                            if (writer == null) {
                                if (!p.key || videoConfig == null) return false
                                open(tag.timestampMs)
                            }
                            writer!!.tag(tag)
                            return true
                        }
                        Kind.OTHER -> Unit
                    }
                }
                FlvTag.AUDIO -> when (FlvReader.audio(tag.data)) {
                    Kind.CONFIG -> {
                        val changed = audioConfig?.data?.contentEquals(tag.data) != true
                        audioConfig = tag
                        if (changed) closeFile()
                    }
                    Kind.FRAME -> writer?.tag(tag)
                    else -> Unit
                }
            }
        } catch (e: IOException) {
            throw StorageException(e)
        }
        return false
    }

    fun flush() { try { stream?.flush() } catch (e: IOException) { throw StorageException(e) } }

    /** Never throws: whatever reached the disk is still usable. */
    fun closeFile() {
        try { stream?.close() } catch (_: IOException) {}
        closedBytes += writer?.bytes ?: 0
        stream = null; writer = null
    }

    private fun open(ts: Long) {
        val s = BufferedOutputStream(FileOutputStream(session.nextSegment()), 256 * 1024)
        stream = s
        writer = FlvWriter(s).apply {
            header()
            tag(FlvTag(FlvTag.VIDEO, ts, videoConfig!!.data))
            audioConfig?.let { tag(FlvTag(FlvTag.AUDIO, ts, it.data)) }
        }
    }
}
