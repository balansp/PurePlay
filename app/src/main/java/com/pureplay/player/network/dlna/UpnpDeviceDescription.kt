package com.pureplay.player.network.dlna

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

object Xml {
    /** Namespace-aware DOM parse with external entities disabled (XXE-safe). */
    fun parse(text: String): Document {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        runCatching { f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        f.isExpandEntityReferences = false
        return f.newDocumentBuilder().parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
    }

    fun escape(s: String): String = buildString(s.length + 16) {
        s.forEach { c ->
            when (c) {
                '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
                '"' -> append("&quot;"); '\'' -> append("&apos;")
                else -> if (c.code >= 0x20 || c == '\t' || c == '\n' || c == '\r') append(c)
            }
        }
    }

    fun Element.childText(localName: String): String? {
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && (n.localName ?: n.nodeName) == localName) return n.textContent?.trim()
        }
        return null
    }

    fun Document.firstText(localName: String): String? {
        val nodes = getElementsByTagNameNS("*", localName)
        return if (nodes.length > 0) nodes.item(0).textContent?.trim() else null
    }
}

data class UpnpService(val serviceType: String, val controlUrl: String, val eventSubUrl: String?)

data class UpnpDeviceDescription(
    val friendlyName: String,
    val manufacturer: String?,
    val modelName: String?,
    val modelNumber: String?,
    val serialNumber: String?,
    val udn: String?,
    val deviceType: String?,
    val services: List<UpnpService>,
) {
    fun service(typePrefix: String): UpnpService? = services.firstOrNull { it.serviceType.startsWith(typePrefix) }
    val avTransport: UpnpService? get() = service(AV_TRANSPORT)
    val connectionManager: UpnpService? get() = service(CONNECTION_MANAGER)

    companion object {
        const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:"
        const val CONNECTION_MANAGER = "urn:schemas-upnp-org:service:ConnectionManager:"
        const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:"

        /**
         * Parses a UPnP device description. Embedded devices are searched too (Denon/HEOS nest the
         * MediaRenderer). Identity fields come from the MediaRenderer if present, otherwise the root.
         */
        fun parse(xml: String, locationUrl: String): UpnpDeviceDescription {
            val doc = Xml.parse(xml)
            val base = with(Xml) { doc.firstText("URLBase") }?.takeIf { it.isNotBlank() } ?: locationUrl
            val devices = doc.getElementsByTagNameNS("*", "device")
            var chosen: Element? = null
            for (i in 0 until devices.length) {
                val d = devices.item(i) as Element
                if (chosen == null) chosen = d
                if (with(Xml) { d.childText("deviceType") }?.startsWith(MEDIA_RENDERER) == true) { chosen = d; break }
            }
            val root = devices.item(0) as? Element ?: throw IllegalArgumentException("No device element")
            val d = chosen ?: root
            val services = ArrayList<UpnpService>()
            val svcNodes = doc.getElementsByTagNameNS("*", "service")
            for (i in 0 until svcNodes.length) {
                val s = svcNodes.item(i) as Element
                val type = with(Xml) { s.childText("serviceType") } ?: continue
                val control = with(Xml) { s.childText("controlURL") } ?: continue
                services += UpnpService(type, resolve(base, control), with(Xml) { s.childText("eventSubURL") }?.let { resolve(base, it) })
            }
            fun field(name: String) = with(Xml) { d.childText(name) ?: root.childText(name) }
            return UpnpDeviceDescription(
                friendlyName = field("friendlyName").orEmpty(),
                manufacturer = field("manufacturer"),
                modelName = field("modelName"),
                modelNumber = field("modelNumber"),
                serialNumber = field("serialNumber"),
                udn = with(Xml) { root.childText("UDN") },
                deviceType = with(Xml) { d.childText("deviceType") },
                services = services,
            )
        }

        fun resolve(base: String, path: String): String = runCatching { URI(base).resolve(path.trim()).toString() }.getOrDefault(path)
    }
}
