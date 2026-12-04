package com.pureplay.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.ui.player.ArtworkPlaceholder
import com.pureplay.player.ui.player.PlayerActions
import com.pureplay.player.ui.player.PlayerScreen
import com.pureplay.player.ui.player.PlayerTags
import com.pureplay.player.ui.player.PlayerUiState
import com.pureplay.player.ui.player.PreviewPlayerState
import com.pureplay.player.ui.theme.PurePlayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class SeekBarTest {

    @get:Rule val rule = createComposeRule()
    private val seeks = mutableListOf<Long>()
    private var state by mutableStateOf(PreviewPlayerState) // 1:30 of 6:00, canSeek

    private fun launch(initial: PlayerUiState = PreviewPlayerState) {
        state = initial
        rule.setContent {
            PurePlayTheme {
                PlayerScreen(state, PlayerActions(onSeek = { seeks += it }), artworkContent = { m -> ArtworkPlaceholder(m) })
            }
        }
    }

    private fun elapsed() = rule.onNodeWithTag(PlayerTags.ELAPSED)

    @Test
    fun tapSeeksOnceToTheTappedPosition() {
        launch()
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { click(percentOffset(0.75f, 0.5f)) }
        rule.waitForIdle()
        assertEquals(listOf(270_000L), seeks)
        elapsed().assertTextEquals("4:30") // held until the player reports
    }

    @Test
    fun dragPreviewsLocallyAndSeeksOnlyOnRelease() {
        launch()
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { down(percentOffset(0.2f, 0.5f)) }
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { moveTo(percentOffset(0.5f, 0.5f)) }
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { moveTo(percentOffset(0.6f, 0.5f)) }
        elapsed().assertTextEquals("3:36")
        // Receiver position updates during the drag do not move the preview.
        Snapshot.withMutableSnapshot { state = state.copy(positionMs = 95_000) }
        rule.waitForIdle()
        elapsed().assertTextEquals("3:36")
        assertTrue("no commands while dragging", seeks.isEmpty())
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { moveTo(percentOffset(0.1f, 0.5f)); up() } // backward
        rule.waitForIdle()
        assertEquals(listOf(36_000L), seeks)
    }

    @Test
    fun heldPositionGivesWayToTheConfirmedPosition() {
        launch()
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { click(percentOffset(0.5f, 0.5f)) }
        rule.waitForIdle()
        elapsed().assertTextEquals("3:00")
        // Seek failed: controller restored the confirmed position; hold expires and it is shown.
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        elapsed().assertTextEquals("1:30")
    }

    @Test
    fun touchTargetIs48dpWithoutChangingLayout() {
        launch()
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).assertHeightIsEqualTo(48.dp)
        // Touch 4 dp from the top of the 48 dp target (outside the old 24 dp strip).
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.25f, 4.dp.toPx())) }
        rule.waitForIdle()
        assertEquals(listOf(90_000L), seeks)
    }

    @Test
    fun unsupportedSeekGivesFeedbackAndDoesNotMove() {
        launch(PreviewPlayerState.copy(canSeek = false))
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { click(percentOffset(0.9f, 0.5f)) }
        rule.waitForIdle()
        assertEquals(listOf(-1L), seeks) // controller turns this into a "not available" message
        elapsed().assertTextEquals("1:30")
    }
}
