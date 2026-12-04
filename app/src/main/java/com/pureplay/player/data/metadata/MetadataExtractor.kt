package com.pureplay.player.data.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** ByteReader over a content URI using a seekable file descriptor channel. */
private class ContentByteReader(private val stream: FileInputStream, override val size: Long) : ByteReader {
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset >= size || length <= 0) return ByteArray(0)
        val channel = stream.channel
        val buf = java.nio.ByteBuffer.allocate(minOf(length.toLong(), size - offset).toInt())
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        return buf.array().copyOf(buf.position())
    }
}

@Singleton
class MetadataExtractor @Inject constructor(@ApplicationContext private val context: Context) {

    /**
     * Reads tags (MediaMetadataRetriever) and technical stream info (native header parsing).
     * Technical values come only from the file; nothing is inferred.
     */
    suspend fun extract(uri: String, fileName: String, folderPath: List<String>, sizeBytes: Long?): Track = withContext(Dispatchers.IO) {
        val parsed = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    NativeAudioParser.parse(fileName, ContentByteReader(fis, pfd.statSize))
                }
            }
        }.getOrNull()

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var duration: Long? = null
        var bitrate: Long? = null
        var sampleRate: Int? = null
        var bits: Int? = null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, Uri.parse(uri))
            title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            artist = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))?.takeIf { it.isNotBlank() }
            album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }
            duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            bitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                sampleRate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                bits = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()
            }
        } catch (_: Exception) {
            // Unsupported by the platform extractor (e.g. DSD) — native values still apply.
        } finally {
            runCatching { mmr.release() }
        }

        val format = parsed?.format ?: AudioFormat.fromExtension(fileName)
        val durationMs = parsed?.durationMs ?: duration
        val computedBitrate = bitrate ?: if (sizeBytes != null && durationMs != null && durationMs > 0) sizeBytes * 8000 / durationMs else null
        Track(
            id = idFor(uri),
            uri = uri,
            fileName = fileName,
            folderPath = folderPath,
            title = title ?: Track.titleFromFileName(fileName),
            artist = artist,
            album = album,
            durationMs = durationMs,
            format = format,
            bitDepth = parsed?.bitDepth ?: bits,
            sampleRateHz = parsed?.sampleRateHz ?: sampleRate,
            bitrateBps = computedBitrate,
            channels = parsed?.channels,
            sizeBytes = sizeBytes,
        )
    }

    /** Embedded artwork bytes, or null. */
    fun embeddedArtwork(uri: String): ByteArray? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, Uri.parse(uri))
            mmr.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** Embedded artwork as a JPEG no larger than [maxPx] on its longest side (for the receiver). */
    fun artworkJpeg(uri: String, maxPx: Int = 500): ByteArray? = embeddedArtwork(uri)?.let { scaleToJpeg(it, maxPx) }

    companion object {
        /**
         * Decodes with power-of-two subsampling (never a full-size decode of huge covers), scales to
         * fit [maxPx] preserving aspect ratio and encodes JPEG. Corrupt/undecodable data → null.
         */
        fun scaleToJpeg(bytes: ByteArray, maxPx: Int): ByteArray? = runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
            val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val scale = minOf(1f, maxPx.toFloat() / maxOf(decoded.width, decoded.height))
            val out = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(decoded,
                maxOf(1, (decoded.width * scale).toInt()), maxOf(1, (decoded.height * scale).toInt()), true) else decoded
            java.io.ByteArrayOutputStream().also { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
                .also { if (out !== decoded) out.recycle(); decoded.recycle() }
        }.getOrNull()

        fun idFor(uri: String): String {
            val d = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray())
            return d.joinToString("") { "%02x".format(it) }
        }
    }
}
