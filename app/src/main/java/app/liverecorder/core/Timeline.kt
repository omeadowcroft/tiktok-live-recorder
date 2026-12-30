package app.liverecorder.core

/**
 * Turns the timestamps of several connections into one continuous recording.
 *
 * TikTok's timestamps count from the start of the live. After a reconnect the server often repeats the
 * last few seconds, which are skipped here, and missed time is closed up so the video never freezes.
 */
class Timeline {
    private var offset = 0L
    private var lastSrc = NONE      // where the current connection has got to
    private var lastVideoSrc = NONE
    private var lastVideoOut = NONE
    private var lastAudioOut = NONE
    private var needKey = true

    /** Call at the start of each saved connection. */
    fun newSegment() { needKey = true }

    /** Output decode time, or null when the frame should be left out. */
    fun video(src: Long, key: Boolean): Long? {
        val jumped = lastSrc != NONE && (src < lastSrc - BACK_MS || src > lastSrc + FORWARD_MS)
        if (jumped && !needKey) needKey = true
        if (needKey) {
            if (!key) return null
            when {
                lastSrc == NONE -> offset = -src
                lastVideoSrc != NONE && src > lastVideoSrc - OVERLAP_MS && src <= lastSrc + CONTIGUOUS_MS -> Unit
                else -> offset = maxOf(lastVideoOut, lastAudioOut) + FRAME_MS - src
            }
            needKey = false
            lastSrc = src // follow the new connection, even while it repeats old footage
        }
        lastSrc = maxOf(lastSrc, src)
        val out = src + offset
        if (lastVideoOut != NONE && out <= lastVideoOut) return null
        lastVideoOut = out
        lastVideoSrc = src
        return out
    }

    fun audio(src: Long): Long? {
        if (needKey) return null
        if (src < lastSrc - FORWARD_MS || src > lastSrc + FORWARD_MS) return null
        lastSrc = maxOf(lastSrc, src)
        val out = src + offset
        if (out < 0 || (lastAudioOut != NONE && out <= lastAudioOut)) return null
        lastAudioOut = out
        return out
    }

    private companion object {
        const val NONE = Long.MIN_VALUE / 4
        const val FRAME_MS = 40L
        const val BACK_MS = 5_000L
        const val FORWARD_MS = 10_000L
        const val OVERLAP_MS = 60_000L
        const val CONTIGUOUS_MS = 1_000L
    }
}
