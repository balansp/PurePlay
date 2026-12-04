package com.pureplay.player.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.ui.player.PlayerAndPlaylistSideBySide
import com.pureplay.player.ui.player.PlayerAndSoundModeSideBySide
import com.pureplay.player.ui.player.PreviewPlayerState
import com.pureplay.player.ui.player.VolumeOverlayState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp

/**
 * Renders the main player and playlist side by side (Robolectric native graphics) and writes
 * docs/screenshots/player_and_playlist.png. Artwork uses the monochrome placeholder because no
 * copyrighted artwork is bundled.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w782dp-h844dp-xxhdpi")
class ScreenshotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun playerAndPlaylistSideBySide() = capture("player_and_playlist.png") { PlayerAndPlaylistSideBySide(PreviewPlayerState) }

    @Test
    fun volumeOverlaySideBySide() = capture("volume_overlay.png") {
        PlayerAndPlaylistSideBySide(PreviewPlayerState, volumeOverlay = VolumeOverlayState(token = 1, active = true, volume = 43.5, ceiling = 75.0))
    }

    @Test
    fun shuffledActivePlaylist() = capture("active_playlist_shuffled.png") {
        PlayerAndPlaylistSideBySide(
            PreviewPlayerState.copy(track = com.pureplay.player.ui.components.SampleLibrary.tracks.first { it.title == "Snehithane" }),
            playlist = com.pureplay.player.ui.player.PreviewShuffledPlaylistState,
        )
    }

    @Test
    fun soundModeSelector() = capture("sound_mode.png") { PlayerAndSoundModeSideBySide() }

    @Test
    fun fileExplorer() = capture("file_explorer.png") {
        com.pureplay.player.ui.theme.PurePlayTheme {
            androidx.compose.foundation.layout.Row {
                val s = com.pureplay.player.ui.folders.RahmanBrowserPreviewState
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(390.dp)) {
                    com.pureplay.player.ui.folders.FolderBrowserScreen(s, com.pureplay.player.ui.folders.FolderBrowserActions())
                }
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(390.dp)) {
                    com.pureplay.player.ui.folders.FolderBrowserScreen(
                        s.copy(selected = s.folders.take(2).associate { it.node.uri to com.pureplay.player.domain.playlist.BrowserSelection(it.node, it.path) }),
                        com.pureplay.player.ui.folders.FolderBrowserActions(),
                    )
                }
            }
        }
    }

    private fun capture(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent(content)
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { view.draw(Canvas(bitmap)) }
        val dir = File(System.getProperty("user.dir"), "../docs/screenshots").apply { mkdirs() }
        File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(bitmap.width > 0 && bitmap.height > 0)
    }
}
