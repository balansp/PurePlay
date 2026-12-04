package com.pureplay.player.network.http

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

/** Serves a SAF content URI by seeking its file descriptor; the bytes are the original file's. */
class ContentUriMediaSource(
    private val context: Context,
    private val uri: Uri,
    override val mimeType: String,
    override val sizeBytes: Long,
) : MediaSource {
    override fun openAt(offset: Long): InputStream {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open media")
        val fis = FileInputStream(pfd.fileDescriptor)
        fis.channel.position(offset)
        return object : FilterInputStream(fis) {
            override fun close() {
                runCatching { super.close() }
                runCatching { pfd.close() }
            }
        }
    }

    companion object {
        fun sizeOf(context: Context, uri: Uri): Long? = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize.takeIf { s -> s >= 0 } }
        }.getOrNull()
    }
}

/** Owns the embedded HTTP server lifecycle and publishes authorised tracks as LAN URLs. */
@Singleton
class MediaPublisher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val metadata: com.pureplay.player.data.metadata.MetadataExtractor,
) {
    private val server = MediaHttpServer()
    @Volatile private var hostAddress: String? = null

    /** URL prefix the safety guard accepts, e.g. "http://192.168.1.20:41234/media/". Null when stopped. */
    val urlPrefix: String? get() = hostAddress?.takeIf { server.isRunning }?.let { "http://$it:${server.port}${MediaHttpServer.MEDIA_PREFIX}" }

    @Synchronized
    fun start(): Boolean {
        val ip = localIpv4() ?: return false
        if (server.isRunning && hostAddress == ip.hostAddress) return true
        server.stop()
        // Bind to the Wi-Fi/Ethernet address only, not all interfaces.
        server.start(ip, 0)
        hostAddress = ip.hostAddress
        return true
    }

    @Synchronized
    fun stop() {
        server.stop()
        server.clear()
        hostAddress = null
    }

    /** Publishes [uri]; returns the absolute URL. Previously published tracks are revoked. */
    fun publish(uri: Uri, fileName: String, mimeType: String): String {
        val prefix = urlPrefix ?: throw IOException("Media server not running")
        val size = ContentUriMediaSource.sizeOf(context, uri) ?: throw IOException("Cannot read file size")
        server.clear()
        val path = server.register(ContentUriMediaSource(context, uri, mimeType, size), fileName.substringAfterLast('.', ""))
        return prefix.removeSuffix(MediaHttpServer.MEDIA_PREFIX) + path
    }

    /**
     * Publishes the current track's artwork as /artwork/<token>.jpg. Extraction is lazy: it runs on
     * the HTTP worker thread when the receiver first requests the image, never on the playback path.
     * Missing/corrupt artwork → 404. Call after [publish] (which revokes the previous track's URLs).
     */
    fun publishArtwork(uri: Uri): String? {
        val prefix = urlPrefix ?: return null
        val source = object : MediaSource {
            private val bytes by lazy { metadata.artworkJpeg(uri.toString()) ?: ByteArray(0) }
            override val mimeType = "image/jpeg"
            override val sizeBytes: Long get() = bytes.size.toLong()
            override fun openAt(offset: Long): InputStream = bytes.inputStream().apply { skip(offset) }
        }
        val path = server.register(source, "jpg", MediaHttpServer.ARTWORK_PREFIX)
        return prefix.removeSuffix(MediaHttpServer.MEDIA_PREFIX) + path
    }

    private fun localIpv4(): InetAddress? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null
        val lp: LinkProperties = cm.getLinkProperties(network) ?: return null
        return lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }
}
