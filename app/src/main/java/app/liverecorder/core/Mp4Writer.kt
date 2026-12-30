package app.liverecorder.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.WritableByteChannel
import java.nio.channels.SeekableByteChannel

/** Writes H.264/H.265 video and AAC audio into an MP4 without re-encoding. */
class Mp4Writer(private val out: SeekableByteChannel) {
    private class Track {
        val sizes = Ints(); val cts = Ints(); val keys = Ints()
        val dts = Longs()
        val chunkAt = Longs(); val chunkCount = Ints()
    }

    private val video = Track()
    private val audio = Track()
    private var lastTrack: Track? = null
    private val buffer = ByteBuffer.allocate(1 shl 20)
    private var pos = 0L
    private val mdatAt: Long

    init {
        put(box("ftyp") { ascii("isom"); u32(512); ascii("isomiso2mp41") })
        mdatAt = pos
        put(Box().apply { u32(1); ascii("mdat"); u64(0) }.bytes())
    }

    val hasVideo get() = video.sizes.n > 0

    fun video(dtsMs: Long, ctsMs: Int, key: Boolean, d: ByteArray, from: Int) {
        if (key) video.keys.add(video.sizes.n + 1)
        video.cts.add(ctsMs)
        sample(video, dtsMs, d, from)
    }

    fun audio(dtsMs: Long, d: ByteArray, from: Int) = sample(audio, dtsMs, d, from)

    private fun sample(t: Track, dts: Long, d: ByteArray, from: Int) {
        if (lastTrack !== t) { t.chunkAt.add(pos); t.chunkCount.add(0); lastTrack = t }
        t.chunkCount.a[t.chunkCount.n - 1]++
        t.sizes.add(d.size - from)
        t.dts.add(dts)
        put(d, from)
    }

    /** Returns the length in milliseconds. */
    fun finish(hevc: Boolean, videoConfig: ByteArray, width: Int, height: Int, audioConfig: ByteArray?): Long {
        val end = pos
        val videoMs = length(video, 40)
        val withAudio = audioConfig != null && audio.sizes.n > 0
        val total = maxOf(videoMs, if (withAudio) length(audio, 23) else 0)
        put(box("moov") {
            full("mvhd", 0) {
                u32(0); u32(0); u32(1000); u32(total.toInt()); u32(0x10000); u16(0x100); zero(10); matrix(); zero(24); u32(3)
            }
            track(video, 1, videoMs, width, height, false) {
                box(if (hevc) "hvc1" else "avc1") {
                    zero(6); u16(1); zero(16); u16(width); u16(height)
                    u32(0x480000); u32(0x480000); u32(0); u16(1); zero(32); u16(24); u16(0xffff)
                    box(if (hevc) "hvcC" else "avcC") { raw(videoConfig) }
                }
            }
            if (withAudio) track(audio, 2, length(audio, 23), 0, 0, true) {
                val asc = audioConfig!!
                box("mp4a") {
                    zero(6); u16(1); zero(8); u16(channels(asc)); u16(16); zero(4); u32(sampleRate(asc) shl 16)
                    full("esds", 0) {
                        u8(3); u8(23 + asc.size); u16(0); u8(0)
                        u8(4); u8(15 + asc.size); u8(0x40); u8(0x15); zero(3); u32(0); u32(0)
                        u8(5); u8(asc.size); raw(asc)
                        u8(6); u8(1); u8(2)
                    }
                }
            }
        })
        flush()
        out.position(mdatAt + 8)
        writeAll(out, ByteBuffer.allocate(8).putLong(end - mdatAt).apply { flip() })
        out.position(pos)
        return total
    }

    private fun length(t: Track, last: Int): Long = if (t.dts.n == 0) 0 else t.dts.a[t.dts.n - 1] + last

    private fun Box.track(t: Track, id: Int, ms: Long, w: Int, h: Int, sound: Boolean, entry: Box.() -> Unit) = box("trak") {
        full("tkhd", 7) {
            u32(0); u32(0); u32(id); u32(0); u32(ms.toInt()); zero(8); u16(0); u16(0); u16(if (sound) 0x100 else 0); u16(0)
            matrix(); u32(w shl 16); u32(h shl 16)
        }
        box("mdia") {
            full("mdhd", 0) { u32(0); u32(0); u32(1000); u32(ms.toInt()); u16(0x55c4); u16(0) }
            full("hdlr", 0) { u32(0); ascii(if (sound) "soun" else "vide"); zero(12); ascii(if (sound) "Sound" else "Video"); u8(0) }
            box("minf") {
                if (sound) full("smhd", 0) { u32(0) } else full("vmhd", 1) { zero(8) }
                box("dinf") { full("dref", 0) { u32(1); full("url ", 1) {} } }
                box("stbl") {
                    full("stsd", 0) { u32(1); entry() }
                    full("stts", 0) { runs(t.dts.n) { duration(t, it, if (sound) 23 else 40) } }
                    if (!sound && (0 until t.cts.n).any { t.cts.a[it] != 0 }) {
                        full("ctts", 0, version = 1) { runs(t.cts.n) { t.cts.a[it] } }
                    }
                    if (!sound) full("stss", 0) { u32(t.keys.n); for (i in 0 until t.keys.n) u32(t.keys.a[i]) }
                    full("stsc", 0) {
                        val at = patch(); var n = 0; var prev = -1
                        for (i in 0 until t.chunkCount.n) if (t.chunkCount.a[i] != prev) {
                            prev = t.chunkCount.a[i]; u32(i + 1); u32(prev); u32(1); n++
                        }
                        fill(at, n)
                    }
                    full("stsz", 0) { u32(0); u32(t.sizes.n); for (i in 0 until t.sizes.n) u32(t.sizes.a[i]) }
                    full("co64", 0) { u32(t.chunkAt.n); for (i in 0 until t.chunkAt.n) u64(t.chunkAt.a[i]) }
                }
            }
        }
    }

    // The first frame is pinned to zero so both tracks start together.
    private fun duration(t: Track, i: Int, last: Int): Int =
        if (i == t.dts.n - 1) last else (t.dts.a[i + 1] - if (i == 0) 0 else t.dts.a[i]).toInt()

    private fun put(b: ByteArray, from: Int = 0) {
        val n = b.size - from
        if (n > buffer.remaining()) flush()
        if (n > buffer.capacity()) writeAll(out, ByteBuffer.wrap(b, from, n)) else buffer.put(b, from, n)
        pos += n
    }

    private fun flush() { buffer.flip(); writeAll(out, buffer); buffer.clear() }

    private fun writeAll(c: WritableByteChannel, b: ByteBuffer) { while (b.hasRemaining()) c.write(b) }

    private class Ints { var a = IntArray(1024); var n = 0; fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }
    private class Longs { var a = LongArray(1024); var n = 0; fun add(v: Long) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }

    private class Buf : ByteArrayOutputStream() {
        fun set(at: Int, v: Int) { for (k in 0..3) buf[at + k] = (v shr (24 - 8 * k)).toByte() }
    }

    private class Box {
        private val o = Buf()
        fun bytes(): ByteArray = o.toByteArray()
        fun u8(v: Int) = o.write(v)
        fun u16(v: Int) { u8(v shr 8); u8(v) }
        fun u32(v: Int) { u16(v shr 16); u16(v) }
        fun u64(v: Long) { u32((v shr 32).toInt()); u32(v.toInt()) }
        fun zero(n: Int) = repeat(n) { u8(0) }
        fun ascii(s: String) = raw(s.toByteArray(Charsets.ISO_8859_1))
        fun raw(b: ByteArray) = o.write(b, 0, b.size)
        fun matrix() { for (v in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) u32(v) }
        fun patch(): Int { u32(0); return o.size() - 4 }
        fun fill(at: Int, v: Int) = o.set(at, v)
        inline fun box(type: String, body: Box.() -> Unit) { val at = patch(); ascii(type); body(); fill(at, o.size() - at) }
        inline fun full(type: String, flags: Int, version: Int = 0, body: Box.() -> Unit) =
            box(type) { u32((version shl 24) or flags); body() }
        inline fun runs(n: Int, value: (Int) -> Int) {
            val at = patch(); var entries = 0; var i = 0
            while (i < n) {
                val v = value(i); var c = 1
                while (i + c < n && value(i + c) == v) c++
                u32(c); u32(v); entries++; i += c
            }
            fill(at, entries)
        }
    }

    private inline fun box(type: String, body: Box.() -> Unit): ByteArray = Box().apply { box(type, body) }.bytes()

    companion object {
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        fun sampleRate(asc: ByteArray): Int {
            if (asc.size < 2) return 44100
            return RATES.getOrElse(((asc[0].toInt() and 7) shl 1) or ((asc[1].toInt() and 0xff) shr 7)) { 44100 }
        }

        fun channels(asc: ByteArray): Int =
            if (asc.size < 2) 2 else ((asc[1].toInt() shr 3) and 15).let { if (it in 1..6) it else 2 }
    }
}
