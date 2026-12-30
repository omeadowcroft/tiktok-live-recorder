package app.liverecorder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.liverecorder.core.FlvTag
import app.liverecorder.core.FlvWriter
import app.liverecorder.core.SessionStore
import app.liverecorder.recording.Recordings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/** Encodes a real test picture, saves it the way a live arrives, then has Android's own player code read it. */
@RunWith(AndroidJUnit4::class)
class Mp4OnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class Encoded(val config: ByteArray, val frames: List<Pair<ByteArray, Boolean>>)

    private fun nals(b: ByteArray): List<ByteArray> {
        val starts = (0..b.size - 3).filter { b[it].toInt() == 0 && b[it + 1].toInt() == 0 && b[it + 2].toInt() == 1 }
        return starts.mapIndexed { i, s ->
            var end = if (i + 1 < starts.size) starts[i + 1] else b.size
            if (i + 1 < starts.size && b[end - 1].toInt() == 0) end--
            b.copyOfRange(s + 3, end)
        }
    }

    private fun encode(mime: String, w: Int, h: Int, count: Int): Encoded {
        val c = MediaCodec.createEncoderByType(mime)
        c.configure(MediaFormat.createVideoFormat(mime, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000); setInteger(MediaFormat.KEY_FRAME_RATE, 25); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        var config = ByteArray(0); val frames = mutableListOf<Pair<ByteArray, Boolean>>(); val info = MediaCodec.BufferInfo(); var sent = 0; var done = false
        while (!done) {
            if (sent <= count) c.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { i ->
                if (sent == count) c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) else {
                    val img = c.getInputImage(i)!!
                    val y = img.planes[0]; for (r in 0 until h step 2) for (x in 0 until w step 2) y.buffer.put(r * y.rowStride + x * y.pixelStride, (x + r + sent * 4).toByte())
                    c.queueInputBuffer(i, 0, w * h * 3 / 2, sent * 40_000L, 0)
                }
                sent++
            }
            val o = c.dequeueOutputBuffer(info, 10_000)
            if (o >= 0) {
                val b = ByteArray(info.size); c.getOutputBuffer(o)!!.apply { position(info.offset) }.get(b)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) config = b
                else if (b.isNotEmpty()) frames += b to (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                c.releaseOutputBuffer(o, false)
            }
        }
        c.stop(); c.release()
        return Encoded(config, frames)
    }

    private fun flv(e: Encoded, hevc: Boolean, from: Int, to: Int, base: Long): ByteArray {
        val out = ByteArrayOutputStream(); val w = FlvWriter(out); w.header()
        fun len(b: ByteArray) = byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b
        val sets = nals(e.config)
        val record = if (hevc) ByteArray(22).also { it[0] = 1; it[21] = 0x0f } + byteArrayOf(sets.size.toByte()) +
            sets.map { byteArrayOf(((it[0].toInt() shr 1) and 63).toByte(), 0, 1) + len(it) }.reduce { a, b -> a + b }
        else byteArrayOf(1, sets[0][1], sets[0][2], sets[0][3], -1, 0xe1.toByte()) + len(sets[0]) + byteArrayOf(1) + len(sets[1])
        val codec = if (hevc) 12 else 7
        w.tag(FlvTag(9, base, byteArrayOf((0x10 or codec).toByte(), 0, 0, 0, 0) + record))
        for (i in from until to) {
            val (b, key) = e.frames[i]
            val body = nals(b).map { ByteBuffer.allocate(4).putInt(it.size).array() + it }.reduce { a, c -> a + c }
            w.tag(FlvTag(9, base + i * 40L, byteArrayOf(((if (key) 0x10 else 0x20) or codec).toByte(), 1, 0, 0, 0) + body))
        }
        return out.toByteArray()
    }

    private fun check(mime: String, hevc: Boolean) {
        val e = encode(mime, 320, 640, 100)
        val second = (26 until 100).first { e.frames[it].second }
        val root = File(context.cacheDir, "test-$hevc").apply { deleteRecursively() }
        val session = SessionStore(root).create("test_$hevc", System.currentTimeMillis(), 1)
        // A drop after frame 60, then a reconnect that repeats from an earlier keyframe.
        session.nextSegment().writeBytes(flv(e, hevc, 0, 60, 7_000_000))
        session.nextSegment().writeBytes(flv(e, hevc, second, 100, 7_000_000))
        val library = Recordings(context)
        library.publish(session)
        val r = library.list().first { it.name.startsWith("test_$hevc") }
        try {
            assertEquals(4000.0, r.lengthMs.toDouble(), 50.0)
            val x = MediaExtractor().apply { setDataSource(context, r.uri, null) }
            val f = x.getTrackFormat(0)
            assertEquals(mime, f.getString(MediaFormat.KEY_MIME)); assertEquals(320, f.getInteger(MediaFormat.KEY_WIDTH)); assertEquals(640, f.getInteger(MediaFormat.KEY_HEIGHT))
            x.selectTrack(0); var n = 0; do n++ while (x.advance()); assertEquals(100, n); x.release()
            val m = MediaMetadataRetriever().apply { setDataSource(context, r.uri) }
            for (t in listOf(0L, 1_900_000L, 3_800_000L)) assertNotNull("picture at $t", m.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST))
            m.release()
            assertTrue(session.dir.exists().not())
        } finally { library.delete(r) }
    }

    @Test fun h264_joined_file_plays() = check(MediaFormat.MIMETYPE_VIDEO_AVC, false)
    @Test fun h265_joined_file_plays() = check(MediaFormat.MIMETYPE_VIDEO_HEVC, true)
}
