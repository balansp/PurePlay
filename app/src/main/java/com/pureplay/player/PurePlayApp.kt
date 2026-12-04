package com.pureplay.player

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.pureplay.player.data.metadata.MetadataExtractor
import com.pureplay.player.ui.components.EmbeddedArtworkFetcher
import com.pureplay.player.ui.components.EmbeddedArtworkKeyer
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PurePlayApp : Application(), SingletonImageLoader.Factory {

    @Inject lateinit var metadata: MetadataExtractor

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(EmbeddedArtworkKeyer())
                add(EmbeddedArtworkFetcher.Factory(metadata))
            }
            .build()
}
