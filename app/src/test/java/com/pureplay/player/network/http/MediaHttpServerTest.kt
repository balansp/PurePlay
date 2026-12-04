package com.pureplay.player.network.http

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class MediaHttpServerTest {

    private lateinit var server: MediaHttpServer
    private lateinit var file: File
    private lateinit var bytes: ByteArray
    private lateinit var path: String

    /** File-backed source that seeks with RandomAccessFile — never decodes. */
    class FileSource(private val f: File, override val mimeType: String = "audio/flac") : MediaSource {
        override val sizeBytes: Long get() = f.length()
        var opens = 0
        override fun openAt(offset: Long): InputStream {
            opens++
            val raf = RandomAccessFile(f, "r")
            raf.seek(offset)
            return object : InputStream() {
                override fun read(): Int = raf.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)
                override fun close() = raf.close()
            }
        }
    }

    data class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    @Before
    fun setUp() {
        bytes = Random(1).nextBytes(3 * 1024 * 1024 + 123)
        file = File.createTempFile("pureplay", ".flac").apply { writeBytes(bytes); deleteOnExit() }
        server = MediaHttpServer(maxConcurrentConnections = 4)
        server.start(InetAddress.getLoopbackAddress(), 0)
        path = server.register(FileSource(file), "flac")
    }

    @After
    fun tearDown() { server.stop(); file.delete() }

    private fun raw(request: String, readBody: Boolean = true): Response {
        Socket(InetAddress.getLoopbackAddress(), server.port).use { s ->
            s.soTimeout = 10_000
            s.getOutputStream().write(request.toByteArray(Charsets.ISO_8859_1))
            val input = s.getInputStream().buffered()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) break; head.append(c.toChar()) }
            val lines = head.trim().lines()
            val status = lines.first().split(' ')[1].toInt()
            val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val body = if (readBody) input.readBytes() else ByteArray(0)
            return Response(status, headers, body)
        }
    }

    private fun get(p: String, extra: String = "", method: String = "GET") = raw("$method $p HTTP/1.1\r\nHost: x\r\n$extra\r\n")

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun `full GET returns the original bytes with identical SHA-256`() {
        val r = get(path)
        assertEquals(200, r.status)
        assertEquals(bytes.size.toString(), r.headers["content-length"])
        assertEquals("audio/flac", r.headers["content-type"])
        assertEquals("bytes", r.headers["accept-ranges"])
        assertEquals(sha(bytes), sha(r.body))
    }

    @Test
    fun `byte ranges return 206 with exact slices`() {
        val r = get(path, "Range: bytes=1000-1999\r\n")
        assertEquals(206, r.status)
        assertEquals("1000", r.headers["content-length"])
        assertEquals("bytes 1000-1999/${bytes.size}", r.headers["content-range"])
        assertArrayEquals(bytes.copyOfRange(1000, 2000), r.body)

        val open = get(path, "Range: bytes=${bytes.size - 10}-\r\n")
        assertArrayEquals(bytes.copyOfRange(bytes.size - 10, bytes.size), open.body)

        val suffix = get(path, "Range: bytes=-500\r\n")
        assertEquals("bytes ${bytes.size - 500}-${bytes.size - 1}/${bytes.size}", suffix.headers["content-range"])
        assertArrayEquals(bytes.copyOfRange(bytes.size - 500, bytes.size), suffix.body)

        val clamp = get(path, "Range: bytes=0-999999999999\r\n")
        assertEquals(206, clamp.status)
        assertEquals(sha(bytes), sha(clamp.body))
    }

    @Test
    fun `reassembled ranges hash identically to the original`() {
        val out = ByteArrayOutputStream()
        var pos = 0
        val chunk = 700_001
        while (pos < bytes.size) {
            val end = minOf(pos + chunk, bytes.size) - 1
            out.write(get(path, "Range: bytes=$pos-$end\r\n").body)
            pos = end + 1
        }
        assertEquals(sha(bytes), sha(out.toByteArray()))
    }

    @Test
    fun `HEAD returns headers without a body`() {
        val r = get(path, method = "HEAD")
        assertEquals(200, r.status)
        assertEquals(bytes.size.toString(), r.headers["content-length"])
        assertEquals(0, r.body.size)
    }

    @Test
    fun `invalid and unsatisfiable ranges return 416`() {
        listOf("bytes=${bytes.size}-", "bytes=500-100", "bytes=abc", "items=0-1", "bytes=-0", "bytes=-").forEach { range ->
            val r = get(path, "Range: $range\r\n")
            assertEquals("range $range", 416, r.status)
            assertEquals("bytes */${bytes.size}", r.headers["content-range"])
        }
        // Multiple ranges are not supported; served as a full 200 (permitted by RFC 9110).
        assertEquals(200, get(path, "Range: bytes=0-1,5-6\r\n").status)
    }

    @Test
    fun `dlna content features are returned on request`() {
        val r = get(path, "getcontentFeatures.dlna.org: 1\r\n", method = "HEAD")
        assertTrue(r.headers["contentfeatures.dlna.org"]!!.contains("DLNA.ORG_OP=01"))
        assertEquals("Streaming", r.headers["transfermode.dlna.org"])
    }

    @Test
    fun `unknown tokens, traversal and other paths are rejected`() {
        listOf(
            "/media/AAAAAAAAAAAAAAAAAAAAAA.flac",
            "/media/../../etc/passwd",
            "/media/%2e%2e/%2e%2e/etc/passwd",
            path.replace("/media/", "/media/../media/"),
            "/",
            "/etc/passwd",
            "/data/data/com.pureplay.player/databases/pureplay.db",
            path + "/../x",
        ).forEach { p -> assertEquals("path $p", 404, get(p).status) }
        assertEquals(405, get(path, method = "POST").status)
        assertEquals(405, get(path, method = "PUT").status)
        assertEquals(400, raw("garbage\r\n\r\n").status)
    }

    @Test
    fun `revoked media is no longer served`() {
        server.unregister(path)
        assertEquals(404, get(path).status)
    }

    @Test
    fun `non local clients are refused`() {
        val strict = MediaHttpServer(clientFilter = { false })
        strict.start(InetAddress.getLoopbackAddress(), 0)
        try {
            val p = strict.register(FileSource(file), "flac")
            Socket(InetAddress.getLoopbackAddress(), strict.port).use { s ->
                s.getOutputStream().write("GET $p HTTP/1.1\r\n\r\n".toByteArray())
                val status = s.getInputStream().bufferedReader().readLine()
                assertTrue(status.startsWith("HTTP/1.1 403"))
            }
        } finally { strict.stop() }
        assertTrue(MediaHttpServer.isLocalNetworkAddress(InetAddress.getByName("192.168.1.10")))
        assertTrue(MediaHttpServer.isLocalNetworkAddress(InetAddress.getByName("10.0.0.2")))
        assertTrue(MediaHttpServer.isLocalNetworkAddress(InetAddress.getByName("fd00::1")))
        assertTrue(!MediaHttpServer.isLocalNetworkAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun `concurrent requests are served and excess connections get 503`() {
        val pool = Executors.newFixedThreadPool(4)
        val results = (0 until 4).map { i ->
            pool.submit(Callable { get(path, "Range: bytes=${i * 1000}-${i * 1000 + 99999}\r\n") })
        }.map { it.get(30, TimeUnit.SECONDS) }
        results.forEachIndexed { i, r -> assertArrayEquals(bytes.copyOfRange(i * 1000, i * 1000 + 100_000), r.body) }
        pool.shutdown()

        // Hold all workers with slow (unread) clients, then the next connection is refused with 503.
        val holders = (0 until 4).map {
            Socket(InetAddress.getLoopbackAddress(), server.port).apply {
                receiveBufferSize = 1024
                getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
            }
        }
        Thread.sleep(300)
        val extra = get(path)
        assertEquals(503, extra.status)
        holders.forEach { it.close() }
    }

    @Test
    fun `client disconnects mid-stream are cleaned up and server keeps serving`() {
        repeat(5) {
            Socket(InetAddress.getLoopbackAddress(), server.port).use { s ->
                s.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
                s.getInputStream().read(ByteArray(4096))
            } // closed early
        }
        Thread.sleep(200)
        assertEquals(sha(bytes), sha(get(path).body))
    }

    @Test
    fun `large file streaming does not buffer the whole file`() {
        val big = File.createTempFile("pureplay-big", ".wav").apply { deleteOnExit() }
        RandomAccessFile(big, "rw").use { it.setLength(256L * 1024 * 1024) } // sparse 256 MB
        val p = server.register(FileSource(big, "audio/wav"), "wav")
        val r = get(p, "Range: bytes=268435000-\r\n")
        assertEquals(206, r.status)
        assertEquals("bytes 268435000-268435455/268435456", r.headers["content-range"])
        assertEquals(456, r.body.size)
        val head = get(p, method = "HEAD")
        assertEquals("268435456", head.headers["content-length"])
        big.delete()
    }

    @Test
    fun `range parser unit cases`() {
        assertEquals(RangeResult.None, RangeParser.parse(null, 100))
        assertEquals(RangeResult.Satisfiable(ByteRange(0, 99)), RangeParser.parse("bytes=0-", 100))
        assertEquals(RangeResult.Satisfiable(ByteRange(90, 99)), RangeParser.parse("bytes=-10", 100))
        assertEquals(RangeResult.Satisfiable(ByteRange(0, 99)), RangeParser.parse("bytes=-1000", 100))
        assertEquals(RangeResult.Unsatisfiable, RangeParser.parse("bytes=0-0", 0))
    }

    // ---- Artwork endpoint ----

    private class BytesSource(private val b: ByteArray, override val mimeType: String = "image/jpeg") : MediaSource {
        override val sizeBytes: Long get() = b.size.toLong()
        override fun openAt(offset: Long): InputStream = b.inputStream().apply { skip(offset) }
    }

    @Test
    fun `artwork is served with image content type and length for GET and HEAD`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + Random(3).nextBytes(5_000)
        val art = server.register(BytesSource(jpeg), "jpg", MediaHttpServer.ARTWORK_PREFIX)
        assertTrue(art.matches(Regex("/artwork/[A-Za-z0-9_-]{22}\\.jpg")))
        val get = get(art)
        assertEquals(200, get.status)
        assertEquals("image/jpeg", get.headers["content-type"])
        assertEquals(jpeg.size.toString(), get.headers["content-length"])
        assertArrayEquals(jpeg, get.body)
        val head = get(art, method = "HEAD")
        assertEquals(200, head.status)
        assertEquals(jpeg.size.toString(), head.headers["content-length"])
        assertEquals(0, head.body.size)
    }

    @Test
    fun `missing artwork is 404 and prefixes cannot be swapped`() {
        val empty = server.register(BytesSource(ByteArray(0)), "jpg", MediaHttpServer.ARTWORK_PREFIX)
        assertEquals(404, get(empty).status)
        val art = server.register(BytesSource(ByteArray(10) { 1 }), "jpg", MediaHttpServer.ARTWORK_PREFIX)
        assertEquals(404, get(art.replace("/artwork/", "/media/")).status)          // artwork token not reachable as media
        assertEquals(404, get(path.replace("/media/", "/artwork/")).status)         // audio token not reachable as artwork
        assertEquals(404, get("/artwork/../media/" + path.substringAfter("/media/")).status)
        assertEquals(404, get("/artwork/AAAAAAAAAAAAAAAAAAAAAA.jpg").status)
    }
}
