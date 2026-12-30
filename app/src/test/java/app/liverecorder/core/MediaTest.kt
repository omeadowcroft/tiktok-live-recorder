package app.liverecorder.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption.*

class MediaTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, b: ByteArray) = File(tmp.root, name).apply { writeBytes(b) }

    private fun assemble(files: List<File>): Pair<Long, ByteArray> {
        val out = File(tmp.root, "out.mp4").toPath()
        val ms = Files.newByteChannel(out, CREATE, WRITE, TRUNCATE_EXISTING).use { Assembler.write(files, it) }
        return ms to Files.readAllBytes(out)
    }

    /** First box found at the end of a path such as moov/trak/mdia, with its type and size removed. */
    private fun find(b: ByteArray, path: String, track: Int = 0): ByteBuffer {
        var from = 0; var to = b.size
        for (name in path.split("/")) {
            var skip = if (name == "trak") track else 0
            var at = from; var found = false
            while (at < to) {
                val h = ByteBuffer.wrap(b, at, to - at)
                var size = h.int.toLong(); val type = ByteArray(4).also { h.get(it) }.decodeToString(); var head = 8
                if (size == 1L) { size = h.long; head = 16 }
                assertTrue("bad box $type at $at", size >= head && at + size <= to)
                if (type == name && skip-- == 0) { from = at + head; to = (at + size).toInt(); found = true; break }
                at += size.toInt()
            }
            assertTrue("missing $name in $path", found)
        }
        return ByteBuffer.wrap(b, from, to - from).slice()
    }

    @Test fun `reads back what it writes`() {
        val tags = FakeFlv.tags(0, 2000)
        val r = FlvReader(FakeFlv.bytes(tags).inputStream())
        val back = generateSequence { r.next() }.toList()
        assertEquals(tags.map { Triple(it.type, it.timestampMs, it.data.toList()) }, back.map { Triple(it.type, it.timestampMs, it.data.toList()) })
    }

    @Test fun `keeps timestamps beyond 24 bits`() {
        val big = 0x0123_4567L
        val r = FlvReader(FakeFlv.bytes(listOf(FakeFlv.audio(big))).inputStream())
        assertEquals(big, r.next()!!.timestampMs)
    }

    @Test fun `a file cut off anywhere is still readable up to the cut`() {
        val whole = FakeFlv.live(0, 400)
        for (n in 13..whole.size) { val r = FlvReader(whole.copyOf(n).inputStream()); while (r.next() != null) Unit }
    }

    @Test(expected = NotFlvException::class) fun `a web page is not a stream`() {
        FlvReader("<html><body>Access denied</body></html>".byteInputStream()).next()
    }

    @Test fun `joins one connection starting far into a live`() {
        val (ms, mp4) = assemble(listOf(file("1.flv", FakeFlv.live(9_000_000, 9_004_000))))
        assertEquals(4000.0, ms.toDouble(), 30.0)
        val stsz = find(mp4, "moov/trak/mdia/minf/stbl/stsz")
        assertEquals(100, stsz.getInt(8))
        val entry = find(mp4, "moov/trak/mdia/minf/stbl/stsd")
        assertEquals(1280, entry.getShort(8 + 8 + 24).toInt()); assertEquals(720, entry.getShort(8 + 8 + 26).toInt())
    }

    @Test fun `every frame is found where the index says`() {
        val (_, mp4) = assemble(listOf(file("1.flv", FakeFlv.live(0, 3000))))
        val co = find(mp4, "moov/trak/mdia/minf/stbl/co64"); val sz = find(mp4, "moov/trak/mdia/minf/stbl/stsz")
        assertEquals(75, co.getInt(4))
        for (i in 0 until 75) {
            assertEquals(10, sz.getInt(12 + i * 4))
            val at = co.getLong(8 + i * 8).toInt()
            assertEquals(6, ByteBuffer.wrap(mp4).getInt(at)); assertEquals(i.toByte(), mp4[at + 4])
        }
    }

    @Test fun `repeated footage after a reconnect is kept once`() {
        for (overlap in listOf(0L, 2_000L, 4_000L, 9_000L, 30_000L)) {
            val a = file("1.flv", FakeFlv.live(100_000, 140_000)); val b = file("2.flv", FakeFlv.live(140_000 - overlap, 150_000))
            val (ms, mp4) = assemble(listOf(a, b))
            assertEquals("overlap $overlap", 50_000.0, ms.toDouble(), 30.0)
            assertEquals("overlap $overlap", 1250, find(mp4, "moov/trak/mdia/minf/stbl/stsz").getInt(8))
        }
    }

    @Test fun `a gap is closed up instead of freezing`() {
        val (ms, _) = assemble(listOf(file("1.flv", FakeFlv.live(0, 5000)), file("2.flv", FakeFlv.live(65_000, 70_000))))
        assertEquals(10_000.0, ms.toDouble(), 100.0)
    }

    @Test fun `a restarted live whose clock went back to zero is kept`() {
        val (ms, _) = assemble(listOf(file("1.flv", FakeFlv.live(900_000, 905_000)), file("2.flv", FakeFlv.live(0, 5000))))
        assertEquals(10_000.0, ms.toDouble(), 100.0)
    }

    @Test fun `scraps from a size change are dropped but a lone short recording is kept`() {
        val main = file("1.flv", FakeFlv.live(0, 9000)); val scrap = file("2.flv", FakeFlv.live(9000, 9800)); val rest = file("3.flv", FakeFlv.live(10_000, 13_000))
        assertEquals(listOf(listOf(main), listOf(rest)), Assembler.withoutScraps(listOf(listOf(main), listOf(scrap), listOf(rest))))
        assertEquals(listOf(listOf(scrap)), Assembler.withoutScraps(listOf(listOf(scrap))))
    }

    @Test fun `a new resolution goes in its own file and empty pieces are ignored`() {
        val other = SPS_1280x720.copyOf().also { it[3] = 0x20 }
        val a = file("1.flv", FakeFlv.live(0, 1000)); val b = file("2.flv", FakeFlv.live(1000, 2000))
        val c = file("3.flv", FakeFlv.bytes(FakeFlv.tags(2000, 3000, other)))
        val empty = file("4.flv", ByteArray(0)); val junk = file("5.flv", "nonsense data here".toByteArray())
        assertEquals(listOf(listOf(a, b), listOf(c)), Assembler.plan(listOf(empty, a, b, junk, c)))
    }
}
