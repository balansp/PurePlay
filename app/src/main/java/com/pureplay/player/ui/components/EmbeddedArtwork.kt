package com.pureplay.player.ui.components

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.pureplay.player.data.metadata.MetadataExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem

/** Coil model for artwork embedded in an audio file. */
data class EmbeddedArtwork(val uri: String)

class EmbeddedArtworkKeyer : Keyer<EmbeddedArtwork> {
    override fun key(data: EmbeddedArtwork, options: Options): String = "embedded-art:${data.uri}"
}

class EmbeddedArtworkFetcher(private val data: EmbeddedArtwork, private val metadata: MetadataExtractor) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val bytes = withContext(Dispatchers.IO) { metadata.embeddedArtwork(data.uri) }
            ?: throw NoSuchElementException("No embedded artwork")
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), FileSystem.SYSTEM),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    class Factory(private val metadata: MetadataExtractor) : Fetcher.Factory<EmbeddedArtwork> {
        override fun create(data: EmbeddedArtwork, options: Options, imageLoader: ImageLoader): Fetcher =
            EmbeddedArtworkFetcher(data, metadata)
    }
}
