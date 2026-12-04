package com.pureplay.player.network.ssdp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

data class SsdpResponse(val location: String, val st: String?, val usn: String?, val server: String?, val sourceHost: String)

object SsdpParser {
    /** Parses an HTTP-over-UDP SSDP search response or NOTIFY. Returns null if not usable. */
    fun parse(datagram: String, sourceHost: String): SsdpResponse? {
        val lines = datagram.split("\r\n", "\n")
        val first = lines.firstOrNull()?.trim() ?: return null
        if (!first.startsWith("HTTP/1.1 200") && !first.startsWith("NOTIFY")) return null
        val headers = lines.drop(1).mapNotNull { l ->
            val i = l.indexOf(':')
            if (i > 0) l.substring(0, i).trim().uppercase() to l.substring(i + 1).trim() else null
        }.toMap()
        val location = headers["LOCATION"]?.takeIf { it.startsWith("http://") } ?: return null
        return SsdpResponse(location, headers["ST"] ?: headers["NT"], headers["USN"], headers["SERVER"], sourceHost)
    }
}

/**
 * SSDP M-SEARCH (UPnP Device Architecture 1.1 §1.3). Read-only discovery; nothing is controlled.
 * On Android the caller must hold a Wi-Fi MulticastLock while this runs.
 */
open class SsdpDiscovery(private val timeoutMs: Int = 3_000) {

    open suspend fun search(
        targets: List<String> = DEFAULT_TARGETS,
        unicastHost: String? = null,
    ): List<SsdpResponse> = withContext(Dispatchers.IO) {
        val results = LinkedHashMap<String, SsdpResponse>()
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0))
            socket.soTimeout = 500
            val dest = if (unicastHost != null) InetAddress.getByName(unicastHost) else InetAddress.getByName(MULTICAST_ADDRESS)
            repeat(2) {
                targets.forEach { st ->
                    val host = if (unicastHost != null) "$unicastHost:$PORT" else "$MULTICAST_ADDRESS:$PORT"
                    val msg = "M-SEARCH * HTTP/1.1\r\nHOST: $host\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\nUSER-AGENT: Android/10 UPnP/1.1 PurePlay/1.0\r\n\r\n"
                    val bytes = msg.toByteArray(Charsets.US_ASCII)
                    socket.send(DatagramPacket(bytes, bytes.size, dest, PORT))
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                SsdpParser.parse(text, packet.address.hostAddress.orEmpty())?.let { results.putIfAbsent(it.location, it) }
            }
        }
        results.values.toList()
    }

    companion object {
        const val MULTICAST_ADDRESS = "239.255.255.250"
        const val PORT = 1900
        const val HEOS_ST = "urn:schemas-denon-com:device:ACT-Denon:1"
        const val RENDERER_ST = "urn:schemas-upnp-org:device:MediaRenderer:1"
        val DEFAULT_TARGETS = listOf(RENDERER_ST, HEOS_ST)
    }
}
