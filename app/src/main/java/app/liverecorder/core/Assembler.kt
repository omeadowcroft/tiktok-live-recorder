package app.liverecorder.core

import java.io.File
import java.io.IOException
import java.nio.channels.SeekableByteChannel

/** Joins the pieces of a session into playable MP4 files. */
object Assembler {
    private const val SCRAP_MS = 1_500L
    private const val SCRAP_BYTES = 8_000_000L // too big to be a scrap, so not worth measuring

    private class Setup(val video: ByteArray, val audio: ByteArray?) {
        fun matches(o: Setup) = video.contentEquals(o.video) &&
            (audio == null || o.audio == null || audio.contentEquals(o.audio))
    }

    /** Pieces that can share one MP4. The streamer changing resolution starts a new group. */
    fun plan(segments: List<File>): List<List<File>> {
        val groups = mutableListOf<MutableList<File>>()
        var current: Setup? = null
        for (f in segments) {
            val s = setup(f) ?: continue
            if (current == null || !current.matches(s)) { groups += mutableListOf(f); current = s } else groups.last() += f
        }
        return groups
    }

    /**
     * When a guest joins, the picture size can flick through several values in a second. Those scraps are
     * dropped, unless they are all there is.
     */
    fun withoutScraps(groups: List<List<File>>): List<List<File>> {
        val kept = groups.filter { g -> g.sumOf { it.length() } > SCRAP_BYTES || g.sumOf(::videoMs) >= SCRAP_MS }
        return kept.ifEmpty { groups }
    }

    private fun videoMs(file: File): Long {
        var first = -1L
        var last = -1L
        read(file) { tag ->
            if (tag.type == FlvTag.VIDEO && FlvReader.video(tag.data)?.kind == Kind.FRAME) {
                if (first < 0) first = tag.timestampMs
                last = tag.timestampMs
            }
            true
        }
        return last - first
    }

    /** Returns the length in milliseconds. */
    fun write(group: List<File>, out: SeekableByteChannel): Long {
        val mp4 = Mp4Writer(out)
        val timeline = Timeline()
        var videoConfig: ByteArray? = null
        var audioConfig: ByteArray? = null
        var hevc = false
        for (file in group) {
            timeline.newSegment()
            read(file) { tag ->
                val d = tag.data
                if (tag.type == FlvTag.VIDEO) {
                    val p = FlvReader.video(d) ?: return@read true
                    if (p.kind == Kind.CONFIG && videoConfig == null) {
                        videoConfig = d.copyOfRange(p.offset, d.size); hevc = p.hevc
                    } else if (p.kind == Kind.FRAME && d.size > p.offset) {
                        timeline.video(tag.timestampMs, p.key)?.let { mp4.video(it, p.ctsMs, p.key, d, p.offset) }
                    }
                } else if (tag.type == FlvTag.AUDIO) when (FlvReader.audio(d)) {
                    Kind.CONFIG -> if (audioConfig == null) audioConfig = d.copyOfRange(2, d.size)
                    Kind.FRAME -> if (audioConfig != null && d.size > 2) timeline.audio(tag.timestampMs)?.let { mp4.audio(it, d, 2) }
                    else -> Unit
                }
                true
            }
        }
        val config = videoConfig
        if (config == null || !mp4.hasVideo) throw IOException("No video in recording")
        val (w, h) = Sps.size(hevc, config) ?: (720 to 1280)
        return mp4.finish(hevc, config, w, h, audioConfig)
    }

    private fun setup(file: File): Setup? {
        var video: ByteArray? = null
        var audio: ByteArray? = null
        var key = false
        read(file) { tag ->
            if (tag.type == FlvTag.VIDEO) FlvReader.video(tag.data)?.let {
                if (it.kind == Kind.CONFIG) video = tag.data else if (it.kind == Kind.FRAME && it.key) key = true
            } else if (tag.type == FlvTag.AUDIO && FlvReader.audio(tag.data) == Kind.CONFIG) audio = tag.data
            !key
        }
        return video?.takeIf { key }?.let { Setup(it, audio) }
    }

    private inline fun read(file: File, each: (FlvTag) -> Boolean) {
        file.inputStream().buffered(256 * 1024).use { s ->
            val r = FlvReader(s)
            try {
                while (true) { if (!each(r.next() ?: break)) break }
            } catch (_: NotFlvException) {
                // an unreadable piece should not cost the rest of the recording
            }
        }
    }
}
