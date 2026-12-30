package app.liverecorder.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.StandardOpenOption.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class EngineTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val limit: Timeout = Timeout.seconds(40)

    private val live = Resolution.Live("t", listOf(StreamOption("a", "hd", "h264", 60), StreamOption("b", "sd", "h264", 40)))
    private val saved = CopyOnWriteArrayList<Session>()
    private var clock = 0L

    /** Hands out bytes while moving a pretend clock at real live speed. */
    private inner class Paced(b: ByteArray, private val msPerByte: Double) : InputStream() {
        private val s = b.inputStream(); private var used = 0.0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = s.read(b, off, len); if (n > 0) { used += n * msPerByte; clock += used.toLong(); used %= 1.0 }; return n
        }
    }

    private fun paced(from: Long, to: Long): InputStream { val b = FakeFlv.live(from, to); return Paced(b, (to - from).toDouble() / b.size) }

    private fun TestScope.engine(
        resolve: (Int) -> Resolution, open: (Int, String) -> InputStream,
        free: () -> Long = { Long.MAX_VALUE }, partBytes: Long = Long.MAX_VALUE,
    ): RecorderEngine {
        var r = 0; var o = 0
        return RecorderEngine({ resolve(r++) }, object : StreamOpener {
            override fun open(url: String) = open(o++, url)
            override fun abort() = Unit
        }, SessionStore(tmp.root), free, { saved += it }, { clock + currentTime }, StandardTestDispatcher(testScheduler), partBytes)
    }

    private fun lengthOf(s: Session): Long = Assembler.plan(s.segments()).sumOf { g ->
        Files.newByteChannel(File(tmp.root, "o.mp4").toPath(), CREATE, WRITE, TRUNCATE_EXISTING).use { Assembler.write(g, it) }
    }

    @Test fun `keeps trying until the account goes live, then records`() = runTest {
        val e = engine({ if (it < 50) Resolution.Offline else live }, { n, _ -> if (n == 0) paced(0, 20_000) else throw IOException() })
        val job = launch { e.run("u") }
        delay(120_000); assertEquals(Phase.WAITING, e.status.value.phase); assertTrue(saved.isEmpty())
        delay(3_600_000); job.cancel(); job.join()
        assertEquals(1, saved.size); assertEquals(20_000.0, lengthOf(saved[0]).toDouble(), 50.0)
    }

    @Test fun `survives every kind of first failure`() = runTest {
        val bad = listOf(Resolution.Failed(Resolution.Reason.NO_NETWORK), Resolution.Failed(Resolution.Reason.NO_ANSWER), Resolution.NotFound, Resolution.Restricted)
        val e = engine({ bad.getOrElse(it) { live } }, { n, _ -> when (n) {
            0 -> throw IOException("refused"); 1 -> "<html>".repeat(9).byteInputStream(); 2 -> ByteArray(0).inputStream()
            3 -> paced(0, 15_000); else -> throw IOException() } })
        val job = launch { e.run("u") }; delay(300_000); job.cancel(); job.join()
        assertEquals(1, saved.size); assertEquals(15_000.0, lengthOf(saved[0]).toDouble(), 50.0)
    }

    @Test fun `drops become one recording with no repeats`() = runTest {
        val e = engine({ live }, { n, _ -> if (n < 5) paced(n * 20_000L - if (n > 0) 3_000 else 0, (n + 1) * 20_000L) else throw IOException() })
        val job = launch { e.run("u") }; delay(60_000)
        assertEquals(4, e.status.value.reconnects); assertEquals(100_000.0, e.status.value.recordedMs.toDouble(), 1100.0)
        job.cancel(); job.join()
        assertEquals(1, saved.size); assertEquals(100_000.0, lengthOf(saved[0]).toDouble(), 100.0)
    }

    @Test fun `falls back to the next quality`() = runTest {
        val urls = mutableListOf<String>()
        val e = engine({ live }, { _, u -> urls += u; if (u == "a" || urls.size > 2) throw IOException("404") else paced(0, 12_000) })
        val job = launch { e.run("u") }; delay(500); job.cancel(); job.join()
        assertEquals(listOf("a", "b"), urls.take(2)); assertEquals(1, saved.size)
    }

    @Test fun `saves when the live ends, then waits for the next one`() = runTest {
        val e = engine({ if (it == 0 || it == 40) live else Resolution.Offline }, { n, _ -> if (n == 0 || n == 2) paced(0, 12_000) else throw IOException() })
        val job = launch { e.run("u") }
        delay(15_000); assertEquals("a brief drop-out must not end the file", 0, saved.size)
        delay(60_000); assertEquals(1, saved.size); assertEquals(Phase.WAITING, e.status.value.phase)
        delay(3_600_000); job.cancel(); job.join(); assertEquals(2, saved.size)
    }

    @Test fun `stream with sound but no picture is abandoned`() = runTest {
        val soundOnly = FakeFlv.bytes(FakeFlv.tags(0, 200_000).filter { it.type == 8 })
        val used = mutableListOf<String>()
        val e = engine({ live }, { _, u -> used += u; when { used.size > 2 -> throw IOException(); u == "a" -> Paced(soundOnly, 200_000.0 / soundOnly.size); else -> paced(0, 12_000) } })
        val job = launch { e.run("u") }; delay(500); job.cancel(); job.join()
        assertEquals(listOf("a", "b"), used.take(2)); assertTrue(clock < 60_000); assertEquals(1, saved.size)
    }

    @Test fun `full disk stops it and keeps the footage`() = runTest {
        var free = Long.MAX_VALUE
        val e = engine({ live }, { _, _ -> free = 299_000_000; paced(0, 60_000) }, { if (clock > 5_000) free else Long.MAX_VALUE })
        var stopped = false
        launch { try { e.run("u") } catch (_: StorageException) { stopped = true } }.join()
        assertTrue(stopped); assertEquals(1, saved.size); assertTrue(lengthOf(saved[0]) in 4_000..8_000)
    }

    @Test fun `long recordings split with nothing lost`() = runTest {
        val e = engine({ live }, { n, _ -> if (n == 0) paced(0, 60_000) else throw IOException() }, partBytes = 40_000)
        val job = launch { e.run("u") }; delay(500); job.cancel(); job.join()
        assertTrue(saved.size > 1); assertEquals((1..saved.size).toList(), saved.map { it.part })
        assertEquals(60_000.0, saved.sumOf { lengthOf(it) }.toDouble(), 60.0 * saved.size)
        assertEquals(60_000.0, e.status.value.recordedMs.toDouble(), 1100.0)
    }

    @Test fun `a crash leaves footage that can be recovered`() {
        val s = SessionStore(tmp.root).create("bob", 5, 1)
        s.nextSegment().writeBytes(FakeFlv.live(0, 8000).let { it.copyOf(it.size - 57) })
        val found = SessionStore(tmp.root).all().single()
        assertEquals("bob", found.user); assertEquals(8000.0, lengthOf(found).toDouble(), 100.0)
    }

    /** Real sockets and real time: refuses, drops, stalls, then serves. */
    @Test fun `rides out a badly behaved server`() = runBlocking {
        val server = ServerSocket(0); val n = java.util.concurrent.atomic.AtomicInteger()
        val t = thread(isDaemon = true) { try { while (true) { val s = server.accept(); thread(isDaemon = true) { try { s.use {
            val i = n.getAndIncrement(); val inp = s.getInputStream().bufferedReader(); while (inp.readLine().orEmpty().isNotEmpty()) Unit
            val o = s.getOutputStream(); fun ok() = o.write("HTTP/1.1 200 OK\r\nContent-Type: video/x-flv\r\nConnection: close\r\n\r\n".toByteArray())
            when (i) {
                0 -> o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                1 -> { ok(); o.write(FakeFlv.live(0, 5_000).let { it.copyOf(it.size - 33) }) }
                2 -> { ok(); o.write(FakeFlv.live(4_000, 9_000)); o.flush(); Thread.sleep(8_000) }
                else -> { ok(); o.write(FakeFlv.live(8_000, 12_000)); o.flush(); Thread.sleep(8_000) }
            } } } catch (_: IOException) {} } } } catch (_: IOException) {} }
        val url = "http://127.0.0.1:${server.localPort}/s.flv"
        val e = RecorderEngine({ Resolution.Live("", listOf(StreamOption(url, "hd", "h264", 1))) }, HttpStreamOpener(2),
            SessionStore(tmp.root), { Long.MAX_VALUE }, { saved += it })
        val job = launch(Dispatchers.Default) { e.run("u") }
        while (e.status.value.reconnects < 2 || n.get() < 4) delay(50)
        delay(500)
        val stop = System.currentTimeMillis(); job.cancel(); job.join()
        assertTrue("stop must be quick", System.currentTimeMillis() - stop < 1_000)
        server.close(); t.join(1000)
        assertEquals(1, saved.size); assertEquals(12_000.0, lengthOf(saved[0]).toDouble(), 120.0)
    }
}
