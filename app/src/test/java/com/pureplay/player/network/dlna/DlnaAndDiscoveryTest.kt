package com.pureplay.player.network.dlna

import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.network.ReceiverIdentifier
import com.pureplay.player.network.denon.DenonStatus
import com.pureplay.player.network.heos.HeosPlayer
import com.pureplay.player.network.ssdp.SsdpParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaAndDiscoveryTest {

    companion object {
        /** Shape of a HEOS-era Denon AVR description: root device with an embedded MediaRenderer. */
        val DENON_DESCRIPTION = """<?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-denon-com:device:AiosDevice:1</deviceType>
                <friendlyName>Living Room</friendlyName>
                <manufacturer>Denon</manufacturer>
                <modelName>Denon AVR-X1800H</modelName>
                <serialNumber>BBM28200000000</serialNumber>
                <UDN>uuid:11111111-2222-3333-4444-555555555555</UDN>
                <deviceList>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                    <friendlyName>Living Room</friendlyName>
                    <manufacturer>Denon</manufacturer>
                    <modelName>Denon AVR-X1800H</modelName>
                    <UDN>uuid:aaaaaaaa-2222-3333-4444-555555555555</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                        <controlURL>/upnp/control/renderer_dvc/AVTransport</controlURL>
                        <eventSubURL>/upnp/event/renderer_dvc/AVTransport</eventSubURL>
                      </service>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
                        <controlURL>/upnp/control/renderer_dvc/ConnectionManager</controlURL>
                      </service>
                    </serviceList>
                  </device>
                </deviceList>
              </device>
            </root>""".trimIndent()
    }

    @Test
    fun `parses device description with embedded renderer and resolves control urls`() {
        val d = UpnpDeviceDescription.parse(DENON_DESCRIPTION, "http://192.168.1.50:60006/upnp/desc/aios_device/aios_device.xml")
        assertEquals("Denon AVR-X1800H", d.modelName)
        assertEquals("Denon", d.manufacturer)
        assertEquals("uuid:11111111-2222-3333-4444-555555555555", d.udn)
        assertEquals("http://192.168.1.50:60006/upnp/control/renderer_dvc/AVTransport", d.avTransport?.controlUrl)
        assertEquals("http://192.168.1.50:60006/upnp/control/renderer_dvc/ConnectionManager", d.connectionManager?.controlUrl)
    }

    @Test
    fun `xml parser refuses external entities`() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><root><device><friendlyName>&x;</friendlyName></device></root>"""
        val result = runCatching { UpnpDeviceDescription.parse(xxe, "http://h/") }
        assertTrue(result.isFailure || result.getOrNull()?.friendlyName?.contains("root:") != true)
    }

    @Test
    fun `soap envelope escapes arguments`() {
        val env = Soap.envelope("urn:schemas-upnp-org:service:AVTransport:1", "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURI" to "http://h/a.flac", "CurrentURIMetaData" to "<DIDL-Lite>&</DIDL-Lite>"))
        assertTrue(env.contains("<CurrentURIMetaData>&lt;DIDL-Lite&gt;&amp;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>"))
        assertTrue(env.contains("<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"))
        // Round-trips through an XML parser.
        Xml.parse(env)
    }

    @Test
    fun `parses position info and transport info responses`() {
        val pos = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
            <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
            <Track>1</Track><TrackDuration>0:06:00</TrackDuration><TrackMetaData></TrackMetaData>
            <TrackURI>http://h/media/x.flac</TrackURI><RelTime>0:01:30.500</RelTime><AbsTime>NOT_IMPLEMENTED</AbsTime>
            </u:GetPositionInfoResponse></s:Body></s:Envelope>"""
        val r = Soap.parseResponse(pos, "GetPositionInfo")
        assertEquals(90_500L, Soap.parseTime(r["RelTime"]))
        assertEquals(360_000L, Soap.parseTime(r["TrackDuration"]))
        assertNull(Soap.parseTime(r["AbsTime"]))
        assertEquals("0:01:30", Soap.formatTime(90_999))
        assertEquals("1:00:00", Soap.formatTime(3_600_000))
    }

    @Test
    fun `soap faults surface the upnp error code`() {
        val fault = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>
            <faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>
            <UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>714</errorCode><errorDescription>Illegal MIME-type</errorDescription></UPnPError>
            </detail></s:Fault></s:Body></s:Envelope>"""
        val e = runCatching { Soap.parseResponse(fault, "SetAVTransportURI") }.exceptionOrNull() as UpnpException
        assertEquals(714, e.errorCode)
        assertTrue(e.message!!.contains("Illegal MIME-type"))
    }

    @Test
    fun `protocol info negotiation picks an advertised mime or refuses`() {
        val sink = "http-get:*:audio/x-flac:*,http-get:*:audio/wav:*,http-get:*:audio/L16;rate=44100;channels=2:*,http-get:*:audio/mp4:*,rtsp-rtp-udp:*:audio/dsf:*"
        val mimes = ProtocolInfo.sinkMimeTypes(sink)
        assertEquals("audio/x-flac", ProtocolInfo.negotiate(AudioFormat.FLAC, mimes))
        assertEquals("audio/wav", ProtocolInfo.negotiate(AudioFormat.WAV, mimes))
        assertEquals("audio/mp4", ProtocolInfo.negotiate(AudioFormat.ALAC, mimes))
        // DSF only advertised for rtsp, not http-get — so not supported for our transport.
        assertNull(ProtocolInfo.negotiate(AudioFormat.DSF, mimes))
        assertEquals("audio/dsf", ProtocolInfo.negotiate(AudioFormat.DSF, setOf("*")))
    }

    @Test
    fun `didl metadata is escaped and contains protocol info`() {
        val didl = Didl.metadata("http://h/media/x.flac", "audio/flac", "Rock & Roll <Live>", "A. R. Rahman", "Roja", 360_000)
        assertTrue(didl.contains("Rock &amp; Roll &lt;Live&gt;"))
        assertTrue(didl.contains("protocolInfo=\"http-get:*:audio/flac:DLNA.ORG_OP=01"))
        assertTrue(didl.contains("duration=\"0:06:00.000\""))
        Xml.parse(didl)
    }

    @Test
    fun `ssdp responses are parsed and invalid ones ignored`() {
        val resp = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=180\r\nLOCATION: http://192.168.1.50:60006/upnp/desc/aios_device/aios_device.xml\r\nST: urn:schemas-denon-com:device:ACT-Denon:1\r\nUSN: uuid:1::urn:schemas-denon-com:device:ACT-Denon:1\r\n\r\n"
        val r = SsdpParser.parse(resp, "192.168.1.50")!!
        assertEquals("urn:schemas-denon-com:device:ACT-Denon:1", r.st)
        assertTrue(r.location.endsWith("aios_device.xml"))
        assertNull(SsdpParser.parse("M-SEARCH * HTTP/1.1\r\n\r\n", "x"))
        assertNull(SsdpParser.parse("HTTP/1.1 200 OK\r\nLOCATION: file:///etc\r\n\r\n", "x"))
    }

    @Test
    fun `identifies the AVR-X1800H and verifies identity by UDN or serial`() {
        val desc = UpnpDeviceDescription.parse(DENON_DESCRIPTION, "http://192.168.1.50:60006/d.xml")
        val dev = ReceiverIdentifier.fromDescription("192.168.1.50", desc, "http://192.168.1.50:60006/d.xml")
        assertTrue(dev.isAvrX1800H)
        assertTrue(dev.isDenon)
        assertTrue(ReceiverIdentifier.isAvrX1800H("AVR-X1800H"))
        assertTrue(ReceiverIdentifier.isAvrX1800H("Denon AVR X1800H"))
        assertFalse(ReceiverIdentifier.isAvrX1800H("Denon AVR-X2800H"))

        assertTrue(ReceiverIdentifier.verify(dev, dev.copy(host = "192.168.1.99")))
        assertFalse(ReceiverIdentifier.verify(dev, dev.copy(udn = "uuid:someone-else")))
        val noIds = ReceiverDevice("x", "h", "n", null, null, null)
        assertFalse(ReceiverIdentifier.verify(noIds, noIds))
        val bySerial = noIds.copy(serial = "S1")
        assertTrue(ReceiverIdentifier.verify(bySerial, bySerial))

        val merged = ReceiverIdentifier.mergeHeos(dev.copy(modelName = null), HeosPlayer("Living Room", "1", "Denon AVR-X1800H", null, "S", "192.168.1.50"))
        assertTrue(merged.heosAvailable)
        assertEquals("Denon AVR-X1800H", merged.modelName)
    }

    @Test
    fun `denon status lines are parsed`() {
        assertEquals(DenonStatus.MasterVolume(45.5), DenonStatus.parse("MV455"))
        assertEquals(DenonStatus.MasterVolume(45.0), DenonStatus.parse("MV45"))
        assertEquals(DenonStatus.MaxVolume(80.0), DenonStatus.parse("MVMAX 80"))
        assertEquals(DenonStatus.MaxVolume(85.5), DenonStatus.parse("MVMAX 855"))
        assertTrue(DenonStatus.parse("MVgarbage") is DenonStatus.Other)
        assertTrue(DenonStatus.parse("PWON") is DenonStatus.Other)
        assertEquals(DenonStatus.SoundModeReport("STEREO"), DenonStatus.parse("MSSTEREO"))
        assertEquals(DenonStatus.SoundModeReport("DOLBY AUDIO-DSUR"), DenonStatus.parse("MSDOLBY AUDIO-DSUR"))
        assertTrue(DenonStatus.parse("MSQUICK1") is DenonStatus.Other)
        assertTrue(DenonStatus.parse("MS") is DenonStatus.Other)
    }

    @Test
    fun `didl carries album art uri only when available`() {
        val art = "http://192.168.1.20:41234/artwork/AAAAAAAAAAAAAAAAAAAAAA.jpg"
        val didl = Didl.metadata("http://h/media/x.flac", "audio/flac", "Pachai Nirame", "A. R. Rahman", "Alaipayuthey", 360_000, art)
        val doc = Xml.parse(didl)
        val node = doc.getElementsByTagNameNS("urn:schemas-upnp-org:metadata-1-0/upnp/", "albumArtURI").item(0) as org.w3c.dom.Element
        assertEquals(art, node.textContent)
        assertEquals("JPEG_TN", node.getAttributeNS("urn:schemas-dlna-org:metadata-1-0/", "profileID"))
        assertFalse(Didl.metadata("http://h/media/x.flac", "audio/flac", "t", null, null, null).contains("albumArtURI"))
        assertTrue(Didl.metadata("u", "audio/flac", "t", null, null, null, "http://h/artwork/a.jpg?x=1&y=2").contains("x=1&amp;y=2"))
    }
}
