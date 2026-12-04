package com.pureplay.player.network.http

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal embedded HTTP/1.1 server that serves only registered media, byte for byte.
 *
 * - URLs are /media/<128-bit random token>.<ext>; nothing else is reachable.
 * - Only loopback / private (RFC 1918, link-local, IPv6 ULA) clients are served.
 * - GET and HEAD, single byte ranges (206), 416 for unsatisfiable ranges.
 * - One request per connection (Connection: close), bounded worker pool.
 */
class MediaHttpServer(
    private val maxConcurrentConnections: Int = 8,
    private val socketTimeoutMs: Int = 30_000,
    private val clientFilter: (InetAddress) -> Boolean = ::isLocalNetworkAddress,
) {
    private val sources = ConcurrentHashMap<String, MediaSource>()
    private val prefixes = ConcurrentHashMap<String, String>()
    private val random = SecureRandom()
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val threadIds = AtomicInteger()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var executor: ThreadPoolExecutor? = null
    private var acceptThread: Thread? = null

    val port: Int get() = serverSocket?.localPort ?: -1
    val isRunning: Boolean get() = serverSocket?.isClosed == false

    @Synchronized
    fun start(bindAddress: InetAddress? = null, port: Int = 0) {
        if (isRunning) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(bindAddress, port), 16)
        serverSocket = ss
        executor = ThreadPoolExecutor(
            0, maxConcurrentConnections, 30, TimeUnit.SECONDS, SynchronousQueue(),
        ) { r -> Thread(r, "pureplay-http-${threadIds.incrementAndGet()}").apply { isDaemon = true } }
        acceptThread = Thread({ acceptLoop(ss) }, "pureplay-http-accept").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        executor?.shutdownNow()
        executor = null
        acceptThread = null
    }

    /** Registers [source] and returns the URL path (e.g. "/media/AbC...xyz.flac"). */
    /** Registers [source] under [prefix] ([MEDIA_PREFIX] or [ARTWORK_PREFIX]); returns the URL path. */
    fun register(source: MediaSource, extension: String, prefix: String = MEDIA_PREFIX): String {
        require(prefix == MEDIA_PREFIX || prefix == ARTWORK_PREFIX)
        val bytes = ByteArray(16).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val ext = extension.lowercase().filter { it.isLetterOrDigit() }.take(5)
        val key = if (ext.isEmpty()) token else "$token.$ext"
        sources[key] = source
        prefixes[key] = prefix
        return "$prefix$key"
    }

    fun unregister(path: String) { sources.remove(path.removePrefix(MEDIA_PREFIX).removePrefix(ARTWORK_PREFIX)) }
    fun clear() { sources.clear(); prefixes.clear() }
    val registeredCount: Int get() = sources.size

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val socket = try { ss.accept() } catch (_: IOException) { break }
            val exec = executor
            if (exec == null) { runCatching { socket.close() }; break }
            try {
                exec.execute { handle(socket) }
            } catch (_: RejectedExecutionException) {
                // Over capacity: answer 503 off the accept thread. Draining the request first avoids
                // a TCP reset that would hide the status from the client.
                Thread {
                    runCatching {
                        socket.soTimeout = 2_000
                        readRequest(socket.getInputStream().buffered(1024))
                        socket.getOutputStream().write(simpleResponse(503, "Service Unavailable", "Retry-After: 1\r\n"))
                        socket.getOutputStream().flush()
                        socket.shutdownOutput()
                    }
                    runCatching { socket.close() }
                }.apply { isDaemon = true; start() }
            }
        }
    }

    private fun handle(socket: Socket) {
        activeSockets += socket
        try {
            socket.soTimeout = socketTimeoutMs
            socket.tcpNoDelay = true
            val out = BufferedOutputStream(socket.getOutputStream(), BUFFER_SIZE)
            val request = readRequest(socket.getInputStream().buffered(1024))
            if (!clientFilter(socket.inetAddress)) {
                out.write(simpleResponse(403, "Forbidden")); out.flush(); return
            }
            if (request == null) {
                out.write(simpleResponse(400, "Bad Request")); out.flush(); return
            }
            respond(request, out)
        } catch (_: SocketException) {
            // Client went away (seek, stop, track change) — normal.
        } catch (_: IOException) {
        } finally {
            activeSockets -= socket
            runCatching { if (!socket.isClosed) socket.shutdownOutput() }
            runCatching { socket.close() }
        }
    }

    private data class Request(val method: String, val path: String, val headers: Map<String, String>)

    private fun readRequest(input: InputStream): Request? {
        val head = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.append(b.toChar())
            if (head.length > MAX_HEADER_BYTES) return null
            if (head.endsWith("\r\n\r\n") || head.endsWith("\n\n")) break
        }
        val lines = head.lines().filter { it.isNotEmpty() }
        val parts = lines.firstOrNull()?.split(' ') ?: return null
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return null
        val headers = HashMap<String, String>()
        lines.drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        return Request(parts[0], parts[1], headers)
    }

    private fun respond(req: Request, out: OutputStream) {
        if (req.method != "GET" && req.method != "HEAD") {
            out.write(simpleResponse(405, "Method Not Allowed", "Allow: GET, HEAD\r\n")); out.flush(); return
        }
        val source = resolve(req.path) ?: run {
            out.write(simpleResponse(404, "Not Found")); out.flush(); return
        }
        val size = source.sizeBytes
        val dlna = buildString {
            append("transferMode.dlna.org: Streaming\r\n")
            if (req.headers["getcontentfeatures.dlna.org"] == "1") {
                append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n")
            }
        }
        val common = "Content-Type: ${source.mimeType}\r\nAccept-Ranges: bytes\r\nCache-Control: no-store\r\n$dlna"
        when (val range = RangeParser.parse(req.headers["range"], size)) {
            RangeResult.Unsatisfiable -> {
                out.write(simpleResponse(416, "Range Not Satisfiable", "Content-Range: bytes */$size\r\n")); out.flush()
            }
            RangeResult.None -> {
                out.write(header(200, "OK", "${common}Content-Length: $size\r\n")); out.flush()
                if (req.method == "GET") copy(source, 0, size, out)
            }
            is RangeResult.Satisfiable -> {
                val r = range.range
                out.write(header(206, "Partial Content", "${common}Content-Length: ${r.length}\r\nContent-Range: bytes ${r.start}-${r.endInclusive}/$size\r\n"))
                out.flush()
                if (req.method == "GET") copy(source, r.start, r.length, out)
            }
        }
        out.flush()
    }

    private fun resolve(rawPath: String): MediaSource? {
        val path = rawPath.substringBefore('?')
        val prefix = listOf(MEDIA_PREFIX, ARTWORK_PREFIX).firstOrNull { path.startsWith(it) } ?: return null
        val key = path.substring(prefix.length)
        if (!TOKEN_PATTERN.matches(key)) return null
        // The prefix must match the one the token was registered under.
        val source = sources[key]?.takeIf { prefixes[key] == prefix } ?: return null
        // Lazily produced content (artwork) that turned out empty is reported as missing.
        return source.takeIf { it.sizeBytes > 0 }
    }

    private fun copy(source: MediaSource, offset: Long, length: Long, out: OutputStream) {
        source.openAt(offset).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            var remaining = length
            while (remaining > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (n < 0) break
                out.write(buffer, 0, n)
                remaining -= n
            }
        }
    }

    private fun header(code: Int, reason: String, extra: String): ByteArray =
        "HTTP/1.1 $code $reason\r\nServer: PurePlay\r\nConnection: close\r\n$extra\r\n".toByteArray(Charsets.ISO_8859_1)

    private fun simpleResponse(code: Int, reason: String, extra: String = ""): ByteArray =
        header(code, reason, "${extra}Content-Length: 0\r\n")

    companion object {
        const val MEDIA_PREFIX = "/media/"
        const val ARTWORK_PREFIX = "/artwork/"
        private const val BUFFER_SIZE = 64 * 1024
        private const val MAX_HEADER_BYTES = 8 * 1024
        private val TOKEN_PATTERN = Regex("""^[A-Za-z0-9_-]{22}(\.[a-z0-9]{1,5})?$""")

        fun isLocalNetworkAddress(address: InetAddress): Boolean = when {
            address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress -> true
            address is Inet6Address -> (address.address[0].toInt() and 0xFE) == 0xFC
            address is Inet4Address -> false
            else -> false
        }
    }
}
