package com.pureplay.player.network.dlna

import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.network.dlna.Xml.childText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.w3c.dom.Element

class UpnpException(message: String, val errorCode: Int? = null) : IOException(message)

data class PositionInfo(val relTimeMs: Long?, val durationMs: Long?, val trackUri: String?)
data class TransportInfo(val state: String, val status: String?)

/** SOAP helpers for UPnP AVTransport:1 and ConnectionManager:1. */
object Soap {
    fun envelope(serviceType: String, action: String, args: List<Pair<String, String>>): String = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?>""")
        append("""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""")
        append("<u:$action xmlns:u=\"${Xml.escape(serviceType)}\">")
        args.forEach { (k, v) -> append("<$k>${Xml.escape(v)}</$k>") }
        append("</u:$action></s:Body></s:Envelope>")
    }

    /** Returns the out-arguments of [action]Response, or throws [UpnpException] for a SOAP fault. */
    fun parseResponse(xml: String, action: String): Map<String, String> {
        val doc = Xml.parse(xml)
        val faults = doc.getElementsByTagNameNS("*", "Fault")
        if (faults.length > 0) {
            val code = doc.getElementsByTagNameNS("*", "errorCode").item(0)?.textContent?.trim()?.toIntOrNull()
            val desc = doc.getElementsByTagNameNS("*", "errorDescription").item(0)?.textContent?.trim()
            throw UpnpException("UPnP error ${code ?: "?"}: ${desc ?: "fault"}", code)
        }
        val resp = doc.getElementsByTagNameNS("*", "${action}Response").item(0) as? Element
            ?: throw UpnpException("Missing ${action}Response")
        val out = LinkedHashMap<String, String>()
        val nodes = resp.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element) out[n.localName ?: n.nodeName] = n.textContent.orEmpty()
        }
        return out
    }

    /** "H+:MM:SS[.F]" -> ms. "NOT_IMPLEMENTED" or malformed -> null. */
    fun parseTime(value: String?): Long? {
        val v = value?.trim() ?: return null
        val parts = v.split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val secParts = parts[2].split('.')
        val s = secParts[0].toLongOrNull() ?: return null
        val frac = secParts.getOrNull(1)?.let { f -> f.padEnd(3, '0').take(3).toLongOrNull() } ?: 0
        return ((h * 60 + m) * 60 + s) * 1000 + frac
    }

    fun formatTime(ms: Long): String {
        val total = ms / 1000
        return "%d:%02d:%02d".format(total / 3600, (total / 60) % 60, total % 60)
    }
}

/** DLNA format support derived from a renderer's ConnectionManager Sink protocol info. */
object ProtocolInfo {
    private val MIME_ALIASES: Map<AudioFormat, List<String>> = mapOf(
        AudioFormat.FLAC to listOf("audio/flac", "audio/x-flac"),
        AudioFormat.WAV to listOf("audio/wav", "audio/x-wav", "audio/wave"),
        AudioFormat.AIFF to listOf("audio/aiff", "audio/x-aiff"),
        AudioFormat.ALAC to listOf("audio/mp4", "audio/x-m4a", "audio/m4a", "audio/x-alac"),
        AudioFormat.AAC to listOf("audio/mp4", "audio/x-m4a", "audio/m4a", "audio/aac"),
        AudioFormat.DSF to listOf("audio/dsf", "audio/x-dsf", "audio/x-dsd"),
        AudioFormat.DFF to listOf("audio/dff", "audio/x-dff", "audio/x-dsd"),
    )

    fun sinkMimeTypes(sink: String): Set<String> = sink.split(',').mapNotNull { entry ->
        val parts = entry.trim().split(':')
        if (parts.size >= 3 && parts[0].equals("http-get", ignoreCase = true)) parts[2].trim().lowercase() else null
    }.toSet()

    /** The MIME type to serve [format] with, chosen from what the sink advertises; null if unsupported. */
    fun negotiate(format: AudioFormat, sinkMimes: Set<String>): String? {
        if ("*" in sinkMimes || "audio/*" in sinkMimes) return format.mimeType
        return MIME_ALIASES[format].orEmpty().firstOrNull { it in sinkMimes }
    }

    fun protocolInfoFor(mime: String) =
        "http-get:*:$mime:DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
}

object Didl {
    fun metadata(url: String, mime: String, title: String, artist: String?, album: String?, durationMs: Long?, artUrl: String? = null): String {
        val duration = durationMs?.let { " duration=\"${Soap.formatTime(it)}.000\"" }.orEmpty()
        return buildString {
            append("""<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/">""")
            append("""<item id="pureplay" parentID="0" restricted="1">""")
            append("<dc:title>${Xml.escape(title)}</dc:title>")
            artist?.let { append("<upnp:artist>${Xml.escape(it)}</upnp:artist><dc:creator>${Xml.escape(it)}</dc:creator>") }
            album?.let { append("<upnp:album>${Xml.escape(it)}</upnp:album>") }
            artUrl?.let { append("<upnp:albumArtURI dlna:profileID=\"JPEG_TN\">${Xml.escape(it)}</upnp:albumArtURI>") }
            append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>")
            append("<res protocolInfo=\"${Xml.escape(ProtocolInfo.protocolInfoFor(mime))}\"$duration>${Xml.escape(url)}</res>")
            append("</item></DIDL-Lite>")
        }
    }
}

/** UPnP AVTransport/ConnectionManager control. Only documented standard actions are exposed. */
class DlnaClient(
    private val avTransportControlUrl: String,
    private val connectionManagerControlUrl: String?,
    private val avTransportType: String = "urn:schemas-upnp-org:service:AVTransport:1",
    private val connectionManagerType: String = "urn:schemas-upnp-org:service:ConnectionManager:1",
    private val timeoutMs: Int = 5_000,
) {
    suspend fun setAvTransportUri(url: String, metadata: String) {
        call(avTransportControlUrl, avTransportType, "SetAVTransportURI", listOf("InstanceID" to "0", "CurrentURI" to url, "CurrentURIMetaData" to metadata))
    }
    suspend fun play() { call(avTransportControlUrl, avTransportType, "Play", listOf("InstanceID" to "0", "Speed" to "1")) }
    suspend fun pause() { call(avTransportControlUrl, avTransportType, "Pause", listOf("InstanceID" to "0")) }
    suspend fun stop() { call(avTransportControlUrl, avTransportType, "Stop", listOf("InstanceID" to "0")) }
    suspend fun seek(positionMs: Long) {
        call(avTransportControlUrl, avTransportType, "Seek", listOf("InstanceID" to "0", "Unit" to "REL_TIME", "Target" to Soap.formatTime(positionMs)))
    }

    suspend fun getPositionInfo(): PositionInfo {
        val r = call(avTransportControlUrl, avTransportType, "GetPositionInfo", listOf("InstanceID" to "0"))
        return PositionInfo(Soap.parseTime(r["RelTime"]), Soap.parseTime(r["TrackDuration"]), r["TrackURI"])
    }

    suspend fun getTransportInfo(): TransportInfo {
        val r = call(avTransportControlUrl, avTransportType, "GetTransportInfo", listOf("InstanceID" to "0"))
        return TransportInfo(r["CurrentTransportState"].orEmpty(), r["CurrentTransportStatus"])
    }

    /** Sink protocol info, used to verify format support before playing. Null if unavailable. */
    suspend fun getSinkProtocolInfo(): String? {
        val url = connectionManagerControlUrl ?: return null
        return call(url, connectionManagerType, "GetProtocolInfo", emptyList())["Sink"]
    }

    private suspend fun call(controlUrl: String, serviceType: String, action: String, args: List<Pair<String, String>>): Map<String, String> =
        withContext(Dispatchers.IO) {
            val body = Soap.envelope(serviceType, action, args).toByteArray(Charsets.UTF_8)
            val conn = URL(controlUrl).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                conn.setRequestProperty("SOAPACTION", "\"$serviceType#$action\"")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                if (text.isBlank()) throw UpnpException("HTTP $code for $action")
                Soap.parseResponse(text, action)
            } finally {
                conn.disconnect()
            }
        }

    companion object {
        /** Fetches and parses a device description. */
        suspend fun fetchDescription(location: String, timeoutMs: Int = 4_000): UpnpDeviceDescription = withContext(Dispatchers.IO) {
            val conn = URL(location).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                val text = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                UpnpDeviceDescription.parse(text, location)
            } finally {
                conn.disconnect()
            }
        }
    }
}
