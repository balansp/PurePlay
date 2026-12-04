package com.pureplay.player.network.dlna

import com.pureplay.player.network.ReceiverDiscovery
import com.pureplay.player.network.ssdp.SsdpDiscovery
import com.pureplay.player.network.ssdp.SsdpResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DiscoveryFallbackTest {

    /** Renderer that ignores unicast M-SEARCH but answers multicast (common for UPnP 1.0 devices). */
    private class MulticastOnly : SsdpDiscovery() {
        val calls = mutableListOf<String?>()
        override suspend fun search(targets: List<String>, unicastHost: String?): List<SsdpResponse> {
            calls += unicastHost
            if (unicastHost != null) return emptyList()
            return listOf(
                SsdpResponse("http://192.168.1.50:60006/d.xml", RENDERER_ST, "uuid:a", null, "192.168.1.50"),
                SsdpResponse("http://192.168.1.77:49152/other.xml", RENDERER_ST, "uuid:b", null, "192.168.1.77"),
            )
        }
    }

    @Test
    fun `by-IP connection keeps the DLNA renderer when only multicast is answered`() = runBlocking {
        val ssdp = MulticastOnly()
        // Same description shape as the AVR, but a non-Denon manufacturer so no HEOS probe is attempted.
        val xml = DlnaAndDiscoveryTest.DENON_DESCRIPTION.replace("<manufacturer>Denon</manufacturer>", "<manufacturer>Test</manufacturer>")
        val discovery = ReceiverDiscovery(ssdp, fetchDescription = { UpnpDeviceDescription.parse(xml, it) })
        val found = discovery.discover("192.168.1.50")
        assertEquals(listOf("192.168.1.50", null), ssdp.calls)
        assertEquals(1, found.size)
        assertEquals("192.168.1.50", found.single().host)
        assertNotNull(found.single().avTransportControlUrl) // → DLNA transport, seek supported
    }
}
