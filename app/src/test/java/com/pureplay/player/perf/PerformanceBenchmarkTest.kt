package com.pureplay.player.perf

import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.playback.TransportEvent
import com.pureplay.player.domain.playlist.FileNode
import com.pureplay.player.domain.playlist.FolderTraversal
import com.pureplay.player.domain.playlist.PlaylistRows
import com.pureplay.player.domain.shuffle.SequenceItem
import com.pureplay.player.domain.shuffle.ShuffleEngine
import com.pureplay.player.network.http.MediaHttpServer
import com.pureplay.player.network.http.MediaSource
import com.pureplay.player.testutil.FakePersistence
import com.pureplay.player.testutil.FakeTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import kotlin.random.Random

/**
 * JVM micro-benchmarks for PERFORMANCE_REPORT.md (host JVM, not a phone: absolute numbers are
 * indicative; before/after comparisons on the same machine are what matter). Results are appended to
 * app/build/perf/results.txt. Bounds are generous: they only catch gross regressions.
 */
class PerformanceBenchmarkTest {

    private val out = File("build/perf").apply { mkdirs() }.resolve("results.txt")
    private fun record(name: String, value: String) { println("PERF $name: $value"); out.appendText("$name\t$value\n") }

    /** Median of [runs] timings in ms after [warmup] runs. */
    private inline fun measure(warmup: Int = 3, runs: Int = 7, block: () -> Unit): Double {
        repeat(warmup) { block() }
        return List(runs) { val t = System.nanoTime(); block(); (System.nanoTime() - t) / 1e6 }.sorted()[runs / 2]
    }
    private fun Double.ms() = "%.3f ms".format(this)

    private fun library(n: Int): List<Track> = (0 until n).map { i ->
        val album = "Album %04d".format(i / 10)
        Track("t$i", "content://x/$i", "%02d Song $i.flac".format(i % 10 + 1), listOf("Music", "Artist ${i / 500}", album), "Song $i")
    }

    /** Production-equivalent source: seek a file descriptor, stream from there. */
    private class FdSource(private val f: File) : MediaSource {
        override val mimeType = "audio/flac"
        override val sizeBytes get() = f.length()
        override fun openAt(offset: Long): InputStream {
            val fis = FileInputStream(f); fis.channel.position(offset)
            return object : FilterInputStream(fis) {}
        }
    }

    private fun sha(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun httpStreamingThroughputIntegrityAndSeekLatency() {
        val f = File.createTempFile("perf", ".flac").apply { deleteOnExit() }
        f.outputStream().buffered().use { o -> val r = Random(7); val b = ByteArray(1 shl 20); repeat(64) { r.nextBytes(b); o.write(b) } }
        val expected = sha(f.inputStream())
        val server = MediaHttpServer().apply { start(InetAddress.getLoopbackAddress(), 0) }
        try {
            val url = "http://127.0.0.1:${server.port}" + server.register(FdSource(f), "flac")
            var digest = ""
            val ms = measure(warmup = 1, runs = 5) { (URL(url).openConnection() as HttpURLConnection).inputStream.use { digest = sha(it) } }
            assertEquals("byte-for-byte delivery", expected, digest)
            record("http.full_64MiB", "${ms.ms()} (%.0f MiB/s), sha256 match".format(64_000.0 / ms))
            val rnd = Random(3)
            val seek = measure(warmup = 3, runs = 21) {
                val start = rnd.nextLong(f.length() - 1_000_000)
                val c = URL(url).openConnection() as HttpURLConnection
                c.setRequestProperty("Range", "bytes=$start-")
                c.inputStream.use { it.read(ByteArray(65_536)) }
                c.disconnect()
            }
            record("http.range_seek_first_64KiB", seek.ms())
        } finally { server.stop() }
    }

    @Test
    fun playlistRowsAndStatus() {
        for (n in listOf(100, 1_000, 10_000)) {
            val q = library(n)
            val build = measure { PlaylistRows.build(q) }
            val rows = PlaylistRows.build(q)
            val done = q.take(n / 2).mapTo(HashSet()) { it.id }
            val status = measure { PlaylistRows.withStatus(rows, done, q[n / 2].id, q[n / 2 + 1].id, true) }
            record("playlist.build.$n", build.ms()); record("playlist.withStatus.$n", status.ms())
        }
    }

    @Test
    fun shuffleEngine() {
        val items = library(10_000).map { SequenceItem(it.id, it.folderKey) }
        for (mode in ShuffleMode.entries) record("shuffle.reset.10000.$mode", measure { ShuffleEngine(Random(1)).reset(items, mode) }.ms())
        val e = ShuffleEngine(Random(1)).apply { reset(items, ShuffleMode.SHUFFLE_FOLDERS) }
        record("shuffle.folderNavigation.10000", measure { repeat(100) { e.folderNavigation() } }.let { it / 100 }.ms())
        record("shuffle.peekNext.10000", measure { repeat(100) { e.peekNext(RepeatMode.ALL) } }.let { it / 100 }.ms())
        record("shuffle.select.10000", measure { repeat(100) { e.select(items[it * 97].id) } }.let { it / 100 }.ms())
    }

    @Test
    fun controllerOperationsOn10kQueue() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val q = library(10_000)
            val t = FakeTransport()
            val c = PlaybackController(scope, FakePersistence(), ShuffleEngine(Random(1)), t)
            c.restore()
            val playNow = measure(warmup = 1, runs = 5) { runBlocking { c.playNow(q) } }
            record("controller.playNow.10000", playNow.ms())
            val next = measure { runBlocking { repeat(50) { c.next() } } } / 50
            record("controller.next.10000", next.ms())
            val complete = measure { repeat(50) { t.events_.tryEmit(TransportEvent.Completed) } } / 50
            record("controller.completed_advance.10000", complete.ms())
            val pos = measure { repeat(200) { t.events_.tryEmit(TransportEvent.Position(it * 10L, 360_000)) } } / 200
            record("controller.position_event.10000", pos.ms())
        } finally { scope.cancel() }
    }

    @Test
    fun folderSorting() {
        class N(override val name: String, override val isDirectory: Boolean) : FileNode {
            override val uri = "u:$name"; override val sizeBytes: Long? = null
            override suspend fun children() = emptyList<FileNode>()
        }
        val kids = (0 until 1_000).map { N(if (it % 2 == 0) "Album $it" else "%03d Track $it.flac".format(it), it % 2 == 0) }.shuffled(Random(2))
        record("folder.sortChildren.1000", measure { FolderTraversal.sortChildren(kids) }.ms())
    }
}
