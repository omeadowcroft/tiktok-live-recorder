package app.liverecorder.core

import java.io.ByteArrayOutputStream

fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

val SPS_1280x720 = hex("6764001facd9405005bb011000000300100000030 3c0f1831960".replace(" ", ""))
val PPS = hex("68ebecb22c")

fun avcC(sps: ByteArray = SPS_1280x720) =
    byteArrayOf(1, sps[1], sps[2], sps[3], -1, 0xe1.toByte(), 0, sps.size.toByte()) + sps + byteArrayOf(1, 0, PPS.size.toByte()) + PPS

/** Builds a made-up live: 25 pictures a second, a keyframe every second, sound every 40 ms. */
object FakeFlv {
    fun config(ts: Long, sps: ByteArray = SPS_1280x720) = FlvTag(9, ts, byteArrayOf(0x17, 0, 0, 0, 0) + avcC(sps))
    fun audioConfig(ts: Long) = FlvTag(8, ts, hex("af001210"))
    fun frame(ts: Long, key: Boolean) =
        FlvTag(9, ts, byteArrayOf(if (key) 0x17 else 0x27, 1, 0, 0, 0, 0, 0, 0, 6) + ByteArray(6) { (ts / 40).toByte() })
    fun audio(ts: Long) = FlvTag(8, ts, hex("af01") + ByteArray(20) { ts.toByte() })

    fun tags(fromMs: Long, toMs: Long, sps: ByteArray = SPS_1280x720): List<FlvTag> = buildList {
        add(FlvTag(18, 0, hex("02000a6f6e4d65746144617461"))); add(audioConfig(0)); add(config(fromMs, sps))
        for (ts in fromMs until toMs step 40) { add(frame(ts, ts % 1000 == 0L)); add(audio(ts + 5)) }
    }

    fun bytes(tags: List<FlvTag>): ByteArray =
        ByteArrayOutputStream().also { o -> FlvWriter(o).apply { header(); tags.forEach { tag(it) } } }.toByteArray()

    fun live(fromMs: Long, toMs: Long) = bytes(tags(fromMs, toMs))
}
