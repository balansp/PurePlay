package com.pureplay.player.ui

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.PlaybackState
import com.pureplay.player.domain.model.ReceiverState
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.ControllerState
import com.pureplay.player.ui.player.PlayerViewModel
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.playlist.PlaylistRows
import com.pureplay.player.ui.components.SampleLibrary
import com.pureplay.player.ui.player.ArtworkPlaceholder
import com.pureplay.player.ui.player.PlayerActions
import com.pureplay.player.ui.player.PlayerAndPlaylistSideBySide
import com.pureplay.player.ui.player.PlayerScreen
import com.pureplay.player.ui.player.PlayerTags
import com.pureplay.player.ui.player.SoundModeSelector
import com.pureplay.player.ui.playlist.PlaylistTags
import com.pureplay.player.domain.soundmode.SoundMode
import com.pureplay.player.domain.soundmode.SoundModeStatus
import com.pureplay.player.ui.player.PlayerUiState
import com.pureplay.player.ui.player.PreviewPlayerState
import com.pureplay.player.ui.theme.PurePlayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class PlayerScreenTest {

    @get:Rule val rule = createComposeRule()

    private val log = mutableListOf<String>()

    /** Stateful harness mirroring what the ViewModel does for the controls under test. */
    private fun launch(initial: PlayerUiState = PreviewPlayerState.copy(isPlaying = false)) {
        rule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurePlayTheme {
                PlayerScreen(
                    state = state,
                    actions = PlayerActions(
                        onPlayPause = { log += "playPause"; state = state.copy(isPlaying = !state.isPlaying) },
                        onNext = { log += "next" },
                        onPrevious = { log += "previous" },
                        onShuffle = { state = state.copy(shuffle = state.shuffle.next()) },
                        onRepeat = { state = state.copy(repeat = state.repeat.next()) },
                        onTrackClick = { log += "track:$it" },
                        onFolders = { log += "folders" },
                        onPlaylist = { log += "playlist" },
                        onDevices = { log += "devices" },
                        onAudioInfo = { log += "info" },
                        onSeek = { log += "seek" },
                        onPreviousFolder = { log += "prevFolder" },
                        onNextFolder = { log += "nextFolder" },
                        onSoundMode = { log += "soundMode" },
                    ),
                    artworkContent = { m -> ArtworkPlaceholder(m) },
                )
            }
        }
    }

    @Test
    fun mainPlayerShowsTrackInfoAndReceiver() {
        launch()
        rule.onNodeWithText("Pachai Nirame").assertIsDisplayed()
        rule.onNodeWithText("Alaipayuthey · A. R. Rahman").assertIsDisplayed()
        rule.onNodeWithText("FLAC · 16-bit / 44.1 kHz").assertIsDisplayed()
        rule.onNodeWithText("Denon AVR-X1800H").assertIsDisplayed()
        rule.onNodeWithText("1:30").assertIsDisplayed()
        rule.onNodeWithText("6:00").assertIsDisplayed()
        rule.onNodeWithTag(PlaylistTags.LIST).assertDoesNotExist()
    }

    @Test
    fun playPauseButtonIsCircular64dpAndToggles() {
        launch()
        rule.onNodeWithTag(PlayerTags.PLAY_PAUSE).assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
        rule.onNodeWithContentDescription("Play").performClick()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        assertEquals(listOf("playPause"), log)
    }

    @Test
    fun verticalSwipesOnArtworkDoNothing() {
        launch()
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipeUp() }
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipeDown() }
        rule.waitForIdle()
        rule.onNodeWithTag(PlaylistTags.LIST).assertDoesNotExist()
        rule.onNodeWithTag(PlayerTags.ARTWORK).assertIsDisplayed()
        assertTrue(log.isEmpty())
    }

    @Test
    fun horizontalSwipesChangeTrackAndShortDragsDoNot() {
        launch()
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipeLeft() }
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipeRight() }
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipeLeft(startX = centerX, endX = centerX - 20f) }
        rule.onNodeWithTag(PlayerTags.ARTWORK).performTouchInput { swipe(center, center.copy(x = left + 10f, y = centerY - (centerX - left))) } // diagonal
        assertEquals(listOf("next", "previous"), log)
    }

    @Test
    fun playlistIconSitsNextToTheFolderIconAndOpensThePlaylist() {
        launch()
        val folders = rule.onNodeWithTag(PlayerTags.FOLDERS).getUnclippedBoundsInRoot()
        val icon = rule.onNodeWithTag(PlayerTags.PLAYLIST_BUTTON).assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp).getUnclippedBoundsInRoot()
        assertTrue("adjacent: $folders / $icon", (icon.left - folders.right).value in 0f..8.5f)
        assertEquals((folders.top + folders.bottom).value / 2, (icon.top + icon.bottom).value / 2, 0.5f)
        rule.onNodeWithContentDescription("Open playlist").performClick()
        assertEquals(listOf("playlist"), log)
        // The artwork stays the default; the playlist is never shown in place of it.
        rule.onNodeWithTag(PlayerTags.ARTWORK).assertIsDisplayed()
    }

    @Test
    fun shuffleCyclesThroughFourModes() {
        launch()
        val expected = listOf(ShuffleMode.SHUFFLE_ALL_SONGS, ShuffleMode.SHUFFLE_FOLDERS, ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS, ShuffleMode.SHUFFLE_OFF)
        rule.onNodeWithTag(PlayerTags.SHUFFLE).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Shuffle off"))
        expected.forEach { mode ->
            rule.onNodeWithTag(PlayerTags.SHUFFLE).performClick()
            rule.onNodeWithTag(PlayerTags.SHUFFLE).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, mode.label))
        }
    }

    @Test
    fun repeatCyclesThroughThreeModes() {
        launch()
        listOf(RepeatMode.ALL, RepeatMode.ONE, RepeatMode.OFF).forEach { mode ->
            rule.onNodeWithTag(PlayerTags.REPEAT).performClick()
            rule.onNodeWithTag(PlayerTags.REPEAT).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, mode.label))
        }
        rule.onNodeWithContentDescription("Repeat: Repeat off").assertExists()
    }

    @Test
    fun headerButtonsAndQualityAreActionable() {
        launch()
        rule.onNodeWithContentDescription("Browse folders").performClick()
        rule.onNodeWithTag(PlayerTags.DEVICES).performClick()
        rule.onNodeWithTag(PlayerTags.QUALITY).performClick()
        assertEquals(listOf("folders", "devices", "info"), log)
    }

    @Test
    fun errorAndEmptyStatesAreShown() {
        launch(PlayerUiState(errorMessage = null))
        rule.onNodeWithText("No track").assertIsDisplayed()
        rule.onNodeWithText("Tap the folder icon to add music").assertIsDisplayed()
        rule.onNodeWithText("This Phone").assertIsDisplayed()
    }

    @Test
    fun errorMessageIsVisible() {
        launch(PreviewPlayerState.copy(errorMessage = "Denon AVR-X1800H does not advertise DSD support over DLNA. PurePlay does not transcode.", connection = ConnectionState.CONNECTED))
        rule.onNodeWithText("PurePlay does not transcode", substring = true).assertIsDisplayed()
    }

    @Test
    fun accessibilityLabelsAndActionsExist() {
        launch()
        listOf("Browse folders", "Previous track", "Next track", "Play", "Shuffle: Shuffle off", "Repeat: Repeat off").forEach {
            rule.onNodeWithContentDescription(it).assertExists()
        }
        rule.onNodeWithTag(PlayerTags.ARTWORK).assert(SemanticsMatcher("has gesture alternatives") { node ->
            node.config.getOrNull(SemanticsActions.CustomActions)?.map { it.label }?.toSet() == setOf("Next track", "Previous track")
        })
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        rule.onNodeWithTag(PlayerTags.SEEK_BAR).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(listOf("seek"), log)
    }

    @Test
    fun folderButtonsFlankTrackInfoAndReflectAvailability() {
        launch(PreviewPlayerState.copy(canPreviousFolder = true, canNextFolder = false,
            track = SampleLibrary.pachaiNirame.copy(title = "A very long song title that would otherwise run underneath the folder buttons")))
        rule.onNodeWithTag(PlayerTags.PREVIOUS_FOLDER).assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp).assertIsEnabled()
        rule.onNodeWithTag(PlayerTags.NEXT_FOLDER).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Previous folder").assertExists()
        rule.onNodeWithContentDescription("Next folder").assertExists()
        rule.onNodeWithTag(PlayerTags.PREVIOUS_FOLDER).performClick()
        rule.onNodeWithTag(PlayerTags.NEXT_FOLDER).performClick()
        assertEquals(listOf("prevFolder"), log)
        val prev = rule.onNodeWithTag(PlayerTags.PREVIOUS_FOLDER).fetchSemanticsNode().boundsInRoot
        val next = rule.onNodeWithTag(PlayerTags.NEXT_FOLDER).fetchSemanticsNode().boundsInRoot
        val title = rule.onNodeWithText("A very long song title", substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue(title.left >= prev.right && title.right <= next.left)
        assertTrue(title.center.y in prev.top..prev.bottom || prev.center.y in title.top..(title.bottom + 200f))
        // Five playback controls unchanged.
        listOf(PlayerTags.SHUFFLE, PlayerTags.PREVIOUS, PlayerTags.PLAY_PAUSE, PlayerTags.NEXT, PlayerTags.REPEAT)
            .forEach { rule.onNodeWithTag(it).assertIsDisplayed() }
    }

    @Test
    fun soundModeRowShowsReceiverConfirmedModeAndOpensSelector() {
        launch()
        rule.onNodeWithTag(PlayerTags.SOUND_MODE).assertIsDisplayed().assertIsEnabled()
            .assertHeightIsEqualTo(48.dp) // touch target
        rule.onNodeWithText("Stereo", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(PlayerTags.SOUND_MODE).performClick()
        assertEquals(listOf("soundMode"), log)
        // Folder navigation buttons stay beside the track information.
        rule.onNodeWithTag(PlayerTags.PREVIOUS_FOLDER).assertIsDisplayed()
        rule.onNodeWithTag(PlayerTags.NEXT_FOLDER).assertIsDisplayed()
    }

    @Test
    fun soundModeRowIsHiddenWithoutReceiverAndDisabledWhileUnknown() {
        var status by mutableStateOf<SoundModeStatus?>(null)
        rule.setContent {
            PurePlayTheme {
                PlayerScreen(PreviewPlayerState.copy(soundMode = status), PlayerActions(onSoundMode = { log += "soundMode" }),
                    artworkContent = { m -> ArtworkPlaceholder(m) })
            }
        }
        rule.onNodeWithTag(PlayerTags.SOUND_MODE).assertDoesNotExist()
        val artwork = rule.onNodeWithTag(PlayerTags.ARTWORK).getUnclippedBoundsInRoot()
        status = SoundModeStatus()
        rule.onNodeWithTag(PlayerTags.SOUND_MODE).assertIsNotEnabled()
        rule.onNodeWithText("Sound mode —", useUnmergedTree = true).assertIsDisplayed()
        // Second header row: 4 dp below the top row, right-aligned with the cast icon, never overlapping it.
        val cast = rule.onNodeWithTag(PlayerTags.DEVICES).getUnclippedBoundsInRoot()
        val row = rule.onNodeWithTag(PlayerTags.SOUND_MODE).getUnclippedBoundsInRoot()
        val castIconRight = (cast.left + cast.right) / 2 + 12.dp
        assertEquals(castIconRight.value, (row.right - 12.dp).value, 0.6f) // chevron edge = cast icon edge
        assertTrue("$cast / $row", row.top >= cast.bottom)
        assertEquals(48f + 2f - 4f, (row.top - rule.onNodeWithTag(PlayerTags.FOLDERS).getUnclippedBoundsInRoot().top).value, 0.6f) // 40 dp button centred in the 48 dp row
        // Not in the track information any more; the artwork keeps its size.
        assertTrue(row.bottom <= artwork.top + 48.dp)
        rule.onNodeWithTag(PlayerTags.ARTWORK).getUnclippedBoundsInRoot().let { assertEquals((artwork.right - artwork.left).value, (it.right - it.left).value, 0.5f) }
        assertTrue(rule.onNodeWithTag(PlayerTags.QUALITY).getUnclippedBoundsInRoot().top > row.bottom)
        status = SoundModeStatus(raw = "STEREO", pending = SoundMode.MATRIX)
        rule.onNodeWithTag(PlayerTags.SOUND_MODE).assertIsNotEnabled()
        assertTrue(log.isEmpty())
    }

    @Test
    fun selectorMarksConfirmedModeAndSendsOnlyTheTappedSelectableMode() {
        val picked = mutableListOf<SoundMode>()
        var status by mutableStateOf(SoundModeStatus(raw = "DOLBY AUDIO-DSUR"))
        rule.setContent { PurePlayTheme { SoundModeSelector(status, onSelect = { picked += it }) } }
        rule.onNodeWithTag("sound_mode:DOLBY_SURROUND").assertIsSelected()
        rule.onNodeWithTag("sound_mode:STEREO").assertIsNotSelected()
        rule.onNodeWithTag("sound_mode:DTS_VIRTUAL_X").assertIsNotEnabled()
        rule.onNodeWithTag("sound_mode:MATRIX").performClick()
        assertEquals(listOf(SoundMode.MATRIX), picked)
        // While the receiver has not confirmed, nothing else can be sent.
        status = status.copy(pending = SoundMode.MATRIX)
        rule.onNodeWithTag("sound_mode:STEREO").assertIsNotEnabled()
        rule.onNodeWithTag("sound_mode:STEREO").performClick()
        assertEquals(listOf(SoundMode.MATRIX), picked)
        status = SoundModeStatus(raw = "DOLBY AUDIO-DSUR", error = "Matrix not applied; receiver reports Dolby Surround")
        rule.onNodeWithTag("sound_mode_error", useUnmergedTree = true).assertIsDisplayed()
        // Unknown report: shown verbatim, nothing ticked.
        status = SoundModeStatus(raw = "MPEG-H")
        rule.onNodeWithText("MPEG-H").assertIsDisplayed()
        rule.onNodeWithTag("sound_mode:STEREO").assertIsNotSelected()
    }

    @Test
    fun soundModeIsOnlyExposedWhileTheReceiverIsTheOutput() {
        val sm = SoundModeStatus(raw = "STEREO")
        val connected = ReceiverState(connection = ConnectionState.CONNECTED, soundMode = sm)
        val remote = ControllerState(playback = PlaybackState(transport = TransportKind.DLNA))
        assertEquals(sm, PlayerViewModel.toUi(remote, connected).soundMode)
        assertEquals(null, PlayerViewModel.toUi(ControllerState(), connected).soundMode)
        assertEquals(null, PlayerViewModel.toUi(remote, connected.copy(connection = ConnectionState.DISCONNECTED)).soundMode)
    }

    private fun compactLayoutChecks(): Pair<androidx.compose.ui.unit.DpRect, androidx.compose.ui.unit.DpRect> {
        launch(PreviewPlayerState)
        val root = rule.onRoot().getUnclippedBoundsInRoot()
        val folders = rule.onNodeWithTag(PlayerTags.FOLDERS).getUnclippedBoundsInRoot()
        val artwork = rule.onNodeWithTag(PlayerTags.ARTWORK).getUnclippedBoundsInRoot()
        val title = rule.onNodeWithText("Pachai Nirame").getUnclippedBoundsInRoot()
        val quality = rule.onNodeWithTag(PlayerTags.QUALITY).getUnclippedBoundsInRoot()
        val seek = rule.onNodeWithTag(PlayerTags.SEEK_BAR).getUnclippedBoundsInRoot()
        val region = rule.onNodeWithTag(PlayerTags.ARTWORK_REGION).getUnclippedBoundsInRoot()
        // Region starts 8 dp under header (48) + 2 + sound mode (20); folder button is 40 dp, centred.
        assertEquals(48f + 2f + 20f + 8f, (region.top - (folders.top - 4.dp)).value, 0.6f)
        assertEquals((artwork.right - artwork.left).value, (artwork.bottom - artwork.top).value, 0.6f) // square
        // Artwork centred in its region; the bottom group follows the region directly (24 dp to the title).
        assertEquals((artwork.top - region.top).value, (region.bottom - artwork.bottom).value, 0.6f)
        assertEquals(24f, (title.top - region.bottom).value, 0.6f)
        // Controls anchored: 24 dp above the bottom inset (64 dp button centred in the 72 dp row).
        assertEquals(28f, (root.bottom - rule.onNodeWithTag(PlayerTags.PLAY_PAUSE).getUnclippedBoundsInRoot().bottom).value, 0.6f)
        // Visible seek track (4 dp, centred in the 48 dp touch node) is 24 dp below the quality text.
        assertEquals(24f, ((seek.top + seek.bottom) / 2 - 2.dp - (quality.bottom - 2.dp)).value, 0.6f)
        for (tag in listOf(PlayerTags.SHUFFLE, PlayerTags.PREVIOUS, PlayerTags.PLAY_PAUSE, PlayerTags.NEXT, PlayerTags.REPEAT, PlayerTags.SEEK_BAR)) {
            val b = rule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$tag visible", b.bottom <= root.bottom)
        }
        rule.onNodeWithTag(PlayerTags.PLAY_PAUSE).assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
        return root to artwork
    }

    @Test
    fun compactSpacingWithWidthLimitedArtworkOnATallPhone() {
        val (root, artwork) = compactLayoutChecks()
        assertEquals((root.right - root.left - 32.dp).value, (artwork.right - artwork.left).value, 0.6f) // grows to full width
    }

    @Test
    @Config(qualifiers = "w411dp-h731dp-xxhdpi")
    fun mediumPhoneCentresFullWidthArtworkAndAnchorsControls() {
        val (root, artwork) = compactLayoutChecks()
        assertEquals((root.right - root.left - 32.dp).value, (artwork.right - artwork.left).value, 0.6f)
    }

    @Test
    @Config(qualifiers = "w800dp-h600dp-land-mdpi")
    fun landscapeTabletKeepsSquareArtworkAndAllControls() {
        val (root, artwork) = compactLayoutChecks()
        assertTrue((artwork.right - artwork.left) < root.right - root.left - 32.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h560dp-xhdpi")
    fun artworkShrinksOnSmallScreensSoAllControlsStayVisible() {
        val (root, artwork) = compactLayoutChecks()
        assertTrue((artwork.right - artwork.left) < root.right - root.left - 32.dp)
    }

    @Test
    fun headerShowsPreferredReceiverConnectionStatus() {
        val name = "Denon AVR-X1800H"
        fun label(connection: ConnectionState, preferred: String?) = PlayerViewModel.toUi(
            ControllerState(), ReceiverState(connection = connection, preferredName = preferred),
        )
        var ui by mutableStateOf(label(ConnectionState.CONNECTED, name).copy(outputName = name))
        rule.setContent { PurePlayTheme { PlayerScreen(ui, PlayerActions(), artworkContent = { m -> ArtworkPlaceholder(m) }) } }
        rule.onNodeWithText(name).assertIsDisplayed()
        ui = label(ConnectionState.CONNECTING, name)
        rule.onNodeWithText("$name…").assertIsDisplayed()
        ui = label(ConnectionState.DISCONNECTED, name)
        rule.onNodeWithText("$name — ✕").assertIsDisplayed()
        ui = label(ConnectionState.FAILED, name)
        rule.onNodeWithText("$name — ✕").assertIsDisplayed()
        ui = label(ConnectionState.DISCONNECTED, null)
        rule.onNodeWithText("This Phone").assertIsDisplayed()
    }

    @Test
    fun positionTicksDoNotRecomposeArtworkOrTrackInfo() {
        var state by mutableStateOf(PreviewPlayerState)
        var artworkCompositions = 0
        val actions = PlayerActions()
        val art: @androidx.compose.runtime.Composable (androidx.compose.ui.Modifier) -> Unit = { m -> artworkCompositions++; ArtworkPlaceholder(m) }
        rule.setContent { PurePlayTheme { PlayerScreen(state, actions, artworkContent = art) } }
        rule.waitForIdle()
        val before = artworkCompositions
        repeat(30) { i -> state = state.copy(positionMs = 1_000L * i); rule.waitForIdle() }
        java.io.File("build/perf").apply { mkdirs() }.resolve("results.txt").appendText("compose.artwork_recompositions_per_30_ticks\t${artworkCompositions - before}\n")
        rule.onNodeWithTag(PlayerTags.ELAPSED).assertTextEquals("0:29") // the seek bar still follows
        assertEquals(0, artworkCompositions - before)
    }
}
