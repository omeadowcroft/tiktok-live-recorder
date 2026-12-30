package app.liverecorder.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class NotFlvException : IOException("Response is not a video stream")

class FlvTag(val type: Int, val timestampMs: Long, val data: ByteArray) {
    companion object {
        const val AUDIO = 8
        const val VIDEO = 9
        const val SCRIPT = 18
    }
}

enum class Kind { CONFIG, FRAME, OTHER }

class VideoPacket(val hevc: Boolean, val kind: Kind, val key: Boolean, val ctsMs: Int, val offset: Int)

class FlvReader(private val input: InputStream) {
    private var started = false

    /** Next tag, or null at the end. A tag cut off part way counts as the end. */
    fun next(): FlvTag? = try {
        if (!started) { readHeader(); started = true }
        val h = readFully(11)
        val size = u24(h, 1)
        val ts = (u24(h, 4).toLong() or ((h[7].toLong() and 0xff) shl 24))
        val data = readFully(size)
        readFully(4)
        FlvTag(h[0].toInt() and 0x1f, ts, data)
    } catch (_: EOFException) {
        null
    }

    private fun readHeader() {
        val h = readFully(9)
        if (h[0] != 'F'.code.toByte() || h[1] != 'L'.code.toByte() || h[2] != 'V'.code.toByte()) throw NotFlvException()
        val offset = (u24(h, 5) shl 8) or (h[8].toInt() and 0xff)
        if (offset !in 9..1024) throw NotFlvException()
        readFully(offset - 9 + 4)
    }

    private fun readFully(n: Int): ByteArray {
        val b = ByteArray(n)
        var at = 0
        while (at < n) {
            val r = input.read(b, at, n - at)
            if (r < 0) throw EOFException()
            at += r
        }
        return b
    }

    companion object {
        fun u24(b: ByteArray, i: Int): Int =
            ((b[i].toInt() and 0xff) shl 16) or ((b[i + 1].toInt() and 0xff) shl 8) or (b[i + 2].toInt() and 0xff)

        private fun s24(b: ByteArray, i: Int): Int = (u24(b, i) shl 8) shr 8

        fun video(d: ByteArray): VideoPacket? {
            if (d.size < 5) return null
            val b0 = d[0].toInt() and 0xff
            if (b0 and 0x80 != 0) { // extended header with a four letter codec name
                val key = (b0 shr 4) and 7 == 1
                val hevc = when (String(d, 1, 4, Charsets.ISO_8859_1)) { "hvc1" -> true; "avc1" -> false; else -> return null }
                return when (b0 and 0x0f) {
                    0 -> VideoPacket(hevc, Kind.CONFIG, key, 0, 5)
                    1 -> if (d.size < 8) null else VideoPacket(hevc, Kind.FRAME, key, s24(d, 5), 8)
                    3 -> VideoPacket(hevc, Kind.FRAME, key, 0, 5)
                    else -> VideoPacket(hevc, Kind.OTHER, key, 0, 5)
                }
            }
            val hevc = when (b0 and 0x0f) { 7 -> false; 12 -> true; else -> return null }
            val kind = when (d[1].toInt()) { 0 -> Kind.CONFIG; 1 -> Kind.FRAME; else -> Kind.OTHER }
            return VideoPacket(hevc, kind, b0 shr 4 == 1, s24(d, 2), 5)
        }

        /** AAC only: CONFIG or FRAME, payload starts at byte 2. */
        fun audio(d: ByteArray): Kind? =
            if (d.size < 2 || (d[0].toInt() and 0xff) shr 4 != 10) null
            else if (d[1].toInt() == 0) Kind.CONFIG else Kind.FRAME
    }
}

class FlvWriter(private val out: OutputStream) {
    var bytes = 0L
        private set

    fun header() = put(byteArrayOf(0x46, 0x4c, 0x56, 1, 5, 0, 0, 0, 9, 0, 0, 0, 0))

    fun tag(t: FlvTag) {
        val n = t.data.size
        val ts = t.timestampMs
        put(byteArrayOf(
            t.type.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte(),
            (ts shr 16).toByte(), (ts shr 8).toByte(), ts.toByte(), (ts shr 24).toByte(), 0, 0, 0,
        ))
        put(t.data)
        val total = n + 11
        put(byteArrayOf((total shr 24).toByte(), (total shr 16).toByte(), (total shr 8).toByte(), total.toByte()))
    }

    private fun put(b: ByteArray) { out.write(b); bytes += b.size }
}
