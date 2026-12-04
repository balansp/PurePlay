package com.pureplay.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.ui.player.ArtworkPlaceholder
import com.pureplay.player.ui.player.PlayerActions
import com.pureplay.player.ui.player.PlayerScreen
import com.pureplay.player.ui.player.previewPlaylistState
import com.pureplay.player.ui.playlist.ActivePlaylistActions
import com.pureplay.player.ui.playlist.ActivePlaylistScreen
import com.pureplay.player.ui.playlist.PlaylistTags
import com.pureplay.player.ui.player.PlayerTags
import com.pureplay.player.ui.player.PreviewPlayerState
import com.pureplay.player.ui.player.VolumeOverlayMath
import com.pureplay.player.ui.player.VolumeOverlayState
import com.pureplay.player.ui.player.VolumeOverlayTags
import com.pureplay.player.ui.theme.PurePlayTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class VolumeOverlayTest {

    @get:Rule val rule = createComposeRule()

    private var overlay by mutableStateOf(VolumeOverlayState(active = true, volume = 43.5, ceiling = 75.0))
    private var playlist by mutableStateOf(false)
    private val log = mutableListOf<String>()

    private fun launch() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            PurePlayTheme {
                if (playlist) ActivePlaylistScreen(previewPlaylistState(), ActivePlaylistActions(), volumeOverlay = overlay)
                else PlayerScreen(
                    state = PreviewPlayerState,
                    actions = PlayerActions(onNext = { log += "next" }),
                    artworkContent = { m -> ArtworkPlaceholder(m) },
                    volumeOverlay = overlay,
                )
            }
        }
        rule.mainClock.advanceTimeBy(500)
    }

    /** Applies a state change made from the test thread while the main clock is paused. */
    private fun update(ms: Long = 50, change: () -> Unit) {
        change()
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(ms)
    }

    private fun press() = update(200) { overlay = overlay.copy(token = overlay.token + 1) }
    private fun shown() = rule.onAllNodes(androidx.compose.ui.test.hasTestTag(VolumeOverlayTags.OVERLAY)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun hiddenUntilAVolumeKeyIsPressed() {
        launch()
        assertEquals(false, shown())
        press()
        rule.onNodeWithTag(VolumeOverlayTags.OVERLAY).assertIsDisplayed()
            .assertWidthIsEqualTo(36.dp).assertHeightIsEqualTo(174.dp)
        rule.onNodeWithTag(VolumeOverlayTags.VALUE, useUnmergedTree = true).assertTextEquals("43.5")
    }

    @Test
    fun dismissesAfterTwoSecondsAndEachPressResetsTheTimer() {
        launch()
        press()
        rule.mainClock.advanceTimeBy(1_500)
        press() // reset
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(true, shown())
        rule.mainClock.advanceTimeBy(800) // > 2 s since last press, plus 150 ms fade
        assertEquals(false, shown())
    }

    @Test
    fun followsReceiverConfirmedUpdatesWhileVisible() {
        launch()
        press()
        update { overlay = overlay.copy(volume = 44.0) }
        rule.onNodeWithTag(VolumeOverlayTags.VALUE, useUnmergedTree = true).assertTextEquals("44.0")
        update { overlay = overlay.copy(volume = null) } // failed command / stale invalidated
        rule.onNodeWithTag(VolumeOverlayTags.VALUE, useUnmergedTree = true).assertTextEquals("--")
    }

    @Test
    fun hidesImmediatelyOnDisconnect() {
        launch()
        press()
        update(300) { overlay = overlay.copy(active = false) }
        assertEquals(false, shown())
    }

    @Test
    fun isNonInteractiveSoArtworkGesturesStillWork() {
        launch()
        press()
        // swipeLeft starts at the right edge, directly over the overlay.
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipeLeft() }
        rule.mainClock.advanceTimeBy(300)
        assertEquals(listOf("next"), log)
    }

    @Test
    fun alsoShownOverThePlaylistAtTheRightEdge() {
        playlist = true
        launch()
        press()
        // Over the Active Playlist screen: right edge of the list region, vertically centred.
        val region = rule.onNodeWithTag(PlaylistTags.LIST).fetchSemanticsNode().boundsInRoot
        val box = rule.onNodeWithTag(VolumeOverlayTags.OVERLAY).fetchSemanticsNode().boundsInRoot
        val density = rule.density.density
        assertEquals(8f, (region.right - box.right) / density, 0.5f)
        assertEquals(region.center.y, box.center.y, 2f)
    }

    @Test
    fun progressUsesEffectiveRangeAndClamps() {
        assertEquals(0.58f, VolumeOverlayMath.progress(43.5, 75.0), 0.001f)
        assertEquals(1f, VolumeOverlayMath.progress(60.0, 60.0), 0f)
        assertEquals(0.5f, VolumeOverlayMath.progress(30.0, 60.0), 0f)  // lower receiver limit
        assertEquals(1f, VolumeOverlayMath.progress(80.0, 75.0), 0f)    // set externally above ceiling
        assertEquals(0f, VolumeOverlayMath.progress(-1.0, 75.0), 0f)
        assertEquals(0f, VolumeOverlayMath.progress(null, 75.0), 0f)
        assertEquals("--", VolumeOverlayMath.label(null))
        assertEquals("43.0", VolumeOverlayMath.label(43.0))
    }
}
