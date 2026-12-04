package com.pureplay.player.network.mock

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Tiny HTTP/1.1 server for the mock UPnP renderer (one request per connection). */
class MiniHttpServer(private val handler: (path: String, headers: Map<String, String>, body: String) -> Pair<Int, String>) {
    private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    @Volatile private var running = true
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "mock-http") {
            while (running) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { serve(s) }; runCatching { s.close() } }
            }
        }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) return; head.append(c.toChar()) }
        val lines = head.trim().lines()
        val path = lines.first().split(' ')[1]
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var read = 0
        while (read < len) { val n = input.read(body, read, len - read); if (n < 0) break; read += n }
        val (code, text) = handler(path, headers, body.toString(Charsets.UTF_8))
        val bytes = text.toByteArray()
        val out = s.getOutputStream()
        out.write("HTTP/1.1 $code X\r\nContent-Type: text/xml\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    fun stop() { running = false; runCatching { server.close() } }
}
