package com.pureplay.player.network

import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.network.dlna.DlnaClient
import com.pureplay.player.network.dlna.UpnpDeviceDescription
import com.pureplay.player.network.heos.HeosClient
import com.pureplay.player.network.heos.HeosCommands
import com.pureplay.player.network.ssdp.SsdpDiscovery
import com.pureplay.player.network.ssdp.SsdpResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI

/**
 * Read-only discovery: SSDP search, device-description fetch, optional HEOS get_players for model
 * details. Never sends control commands.
 */
class ReceiverDiscovery(
    private val ssdp: SsdpDiscovery = SsdpDiscovery(),
    private val fetchDescription: suspend (String) -> UpnpDeviceDescription = { DlnaClient.fetchDescription(it) },
    private val heosPort: Int = HeosCommands.PORT,
) {
    suspend fun discover(unicastHost: String? = null): List<ReceiverDevice> {
        var responses = ssdp.search(unicastHost = unicastHost)
        if (responses.isEmpty() && unicastHost != null) {
            // Many renderers only answer multicast M-SEARCH. Without this, a by-IP connection
            // (manual entry or auto-reconnect) lost the DLNA AVTransport endpoint and fell back to
            // HEOS Play URL, which has no seek command.
            responses = ssdp.search().filter { (hostOf(it.location) ?: it.sourceHost) == unicastHost }
        }
        val devices = devicesFrom(responses)
        if (devices.isEmpty() && unicastHost != null) {
            // Still no SSDP reply: fall back to a HEOS-only identification (no seek available).
            heosOnly(unicastHost)?.let { return listOf(it) }
        }
        return devices
    }

    suspend fun devicesFrom(responses: List<SsdpResponse>): List<ReceiverDevice> = coroutineScope {
        val byHost = responses.groupBy { hostOf(it.location) ?: it.sourceHost }
        byHost.map { (host, rs) ->
            async {
                // Prefer the MediaRenderer description; fall back to any Denon/HEOS description.
                val ordered = rs.sortedByDescending { it.st?.contains("MediaRenderer") == true }
                var device: ReceiverDevice? = null
                for (r in ordered) {
                    val desc = runCatching { fetchDescription(r.location) }.getOrNull() ?: continue
                    val d = ReceiverIdentifier.fromDescription(host, desc, r.location)
                    if (device == null || (device.avTransportControlUrl == null && d.avTransportControlUrl != null)) device = d
                    if (device.avTransportControlUrl != null) break
                }
                device?.let { enrichWithHeos(it, rs.any { r -> r.st?.contains("ACT-Denon") == true }) }
            }
        }.awaitAll().filterNotNull().sortedWith(compareByDescending<ReceiverDevice> { it.isAvrX1800H }.thenBy { it.displayName })
    }

    private suspend fun enrichWithHeos(device: ReceiverDevice, advertisesHeos: Boolean): ReceiverDevice {
        if (!advertisesHeos && !device.isDenon) return device
        val player = withTimeoutOrNull(4_000) {
            runCatching {
                val c = HeosClient(device.host, heosPort, connectTimeoutMs = 1_500, commandTimeoutMs = 2_500)
                try { c.connect(); c.getPlayers() } finally { c.close() }
            }.getOrNull()
        }?.let { ps -> ps.firstOrNull { it.ip == device.host } ?: ps.singleOrNull() }
        return ReceiverIdentifier.mergeHeos(device, player)
    }

    private suspend fun heosOnly(host: String): ReceiverDevice? = withTimeoutOrNull(5_000) {
        runCatching {
            val c = HeosClient(host, heosPort, connectTimeoutMs = 2_000, commandTimeoutMs = 3_000)
            val players = try { c.connect(); c.getPlayers() } finally { c.close() }
            val p = players.firstOrNull { it.ip == host } ?: players.singleOrNull() ?: return@runCatching null
            ReceiverDevice(
                id = p.serial?.let { "heos:$it" } ?: "host:$host",
                host = host, friendlyName = p.name, manufacturer = "Denon".takeIf { p.model?.contains("Denon", true) == true },
                modelName = p.model, udn = null, serial = p.serial, heosAvailable = true,
            )
        }.getOrNull()
    }

    private fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()
}
