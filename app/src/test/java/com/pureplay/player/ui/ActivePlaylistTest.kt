package com.pureplay.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.playback.TransportEvent
import com.pureplay.player.domain.playlist.PlaylistRows
import com.pureplay.player.domain.playlist.PlaylistSummary
import com.pureplay.player.domain.shuffle.ShuffleEngine
import com.pureplay.player.testutil.FakePersistence
import com.pureplay.player.testutil.FakeTransport
import com.pureplay.player.ui.components.SampleLibrary
import com.pureplay.player.ui.player.PlayerViewModel
import com.pureplay.player.ui.player.PreviewShuffledPlaylistState
import com.pureplay.player.ui.player.previewPlaylistState
import com.pureplay.player.ui.playlist.ActivePlaylistActions
import com.pureplay.player.ui.playlist.ActivePlaylistScreen
import com.pureplay.player.ui.playlist.ActivePlaylistUiState
import com.pureplay.player.ui.playlist.PlaylistTags
import com.pureplay.player.ui.theme.PurePlayTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class ActivePlaylistTest {

    @get:Rule val rule = createComposeRule()

    private val log = mutableListOf<String>()
    private var state by mutableStateOf(ActivePlaylistUiState())

    private fun id(title: String) = SampleLibrary.tracks.first { it.title == title }.id
    private fun status(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text)

    private fun launch(initial: ActivePlaylistUiState) {
        state = initial
        rule.setContent {
            PurePlayTheme {
                ActivePlaylistScreen(
                    state = state,
                    actions = ActivePlaylistActions(
                        onBack = { log += "back" },
                        onTrackClick = { log += "track:$it" },
                        onRemoveTrack = { log += "remove:$it" },
                        onPlayPause = { log += "playPause" },
                        onNext = { log += "next" },
                    ),
                )
            }
        }
    }

    @Test
    fun showsHierarchySummaryAndEveryPlaybackStatus() {
        launch(previewPlaylistState())
        rule.onNodeWithText("Playlist").assertIsDisplayed()
        rule.onNodeWithTag(PlaylistTags.SUMMARY).assertTextEquals("9 songs · 6 played · 3 remaining")
        // Folder order and nesting are preserved.
        val roja = rule.onNodeWithText("1992 - Roja").fetchSemanticsNode().boundsInRoot.top
        val bombay = rule.onNodeWithText("1995 - Bombay").fetchSemanticsNode().boundsInRoot.top
        val alai = rule.onNodeWithText("2000 - Alaipayuthey").fetchSemanticsNode().boundsInRoot.top
        assertTrue(roja < bombay && bombay < alai)
        val folders = PlaylistRows.build(SampleLibrary.tracks).filterIsInstance<com.pureplay.player.domain.playlist.PlaylistRow.FolderHeader>()
        rule.onNodeWithTag(PlaylistTags.folderDone(folders[0].key), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(PlaylistTags.folderDone(folders[1].key), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(PlaylistTags.folderDone(folders[2].key), useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag(PlaylistTags.song(id("Kannalane"))).assert(status("Played"))
        rule.onNodeWithTag(PlaylistTags.song(id("Pachai Nirame"))).assert(status("Now playing"))
        rule.onNodeWithTag(PlaylistTags.song(id("Snehithane"))).assert(status("Next"))
        rule.onNodeWithText("Next", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(PlaylistTags.song(id("Yaro Yarodi"))).assert(status("Upcoming"))
        state = previewPlaylistState(isPlaying = false)
        rule.onNodeWithTag(PlaylistTags.song(id("Pachai Nirame"))).assert(status("Paused"))
    }

    @Test
    fun shuffledPlaybackShowsNonSequentialHistoryAndTheActualNextTrack() {
        launch(PreviewShuffledPlaylistState)
        rule.onNodeWithTag(PlaylistTags.SUMMARY).assertTextEquals("9 songs · 4 played · 5 remaining")
        rule.onNodeWithTag(PlaylistTags.song(id("Uyire Uyire"))).assert(status("Played"))
        rule.onNodeWithTag(PlaylistTags.song(id("Kannalane"))).assert(status("Upcoming")) // above current, not assumed played
        rule.onNodeWithTag(PlaylistTags.song(id("Kadhal Rojave"))).assert(status("Next"))
        rule.onNodeWithTag(PlaylistTags.song(id("Yaro Yarodi"))).assert(status("Played"))
    }

    @Test
    fun tapPlaysAndKeepsTheScreenOpenLongPressRemovesAfterConfirmation() {
        launch(previewPlaylistState())
        rule.onNodeWithText("Yaro Yarodi").performClick()
        assertEquals(listOf("track:${id("Yaro Yarodi")}"), log)
        rule.onNodeWithTag(PlaylistTags.SCREEN).assertIsDisplayed()
        rule.onNodeWithTag(PlaylistTags.song(id("Snehithane"))).performTouchInput { longClick() }
        assertEquals(1, log.size) // nothing removed before confirming
        rule.onNodeWithText("Remove from playlist").performClick()
        assertEquals("remove:${id("Snehithane")}", log.last())
    }

    @Test
    fun miniPlayerControlsAndNavigationBack() {
        launch(previewPlaylistState())
        rule.onNodeWithTag(PlaylistTags.MINI_INFO).assertIsDisplayed()
        rule.onNodeWithText("Alaipayuthey", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause").performClick()
        rule.onNodeWithContentDescription("Next track").performClick()
        rule.onNodeWithTag(PlaylistTags.MINI_INFO).performClick()
        rule.onNodeWithTag(PlaylistTags.BACK).performClick()
        assertEquals(listOf("playPause", "next", "back", "back"), log)
        // The list scrolls above the fixed mini-player.
        val list = rule.onNodeWithTag(PlaylistTags.LIST).fetchSemanticsNode().boundsInRoot
        val mini = rule.onNodeWithTag(PlaylistTags.MINI_INFO).fetchSemanticsNode().boundsInRoot
        assertTrue(list.bottom <= mini.top)
    }

    @Test
    fun largePlaylistRendersAndOpensScrolledToTheCurrentSong() {
        val tracks = (0 until 5_000).map { i ->
            val folder = "Album %03d".format(i / 50)
            Track(id = "t$i", uri = "u$i", fileName = "%02d Song $i.flac".format(i % 50), folderPath = listOf("Music", folder), title = "Song $i")
        }
        val current = tracks[4_321]
        val done = tracks.take(4_000).mapTo(HashSet()) { it.id }
        val entries = PlaylistRows.withStatus(PlaylistRows.build(tracks), done, current.id, tracks[4_322].id, true)
        launch(ActivePlaylistUiState(entries, PlaylistSummary(5_000, done.size), current.id, current.title, null, true))
        rule.onNodeWithTag(PlaylistTags.song(current.id)).assertIsDisplayed().assert(status("Now playing"))
        rule.onNodeWithTag(PlaylistTags.SUMMARY).assertTextEquals("5000 songs · 4000 played · 1000 remaining")
    }

    @Test
    fun indicatorsFollowTheRealControllerIncludingDisconnection() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val transport = FakeTransport()
            val c = PlaybackController(scope, FakePersistence(), ShuffleEngine(Random(1)), transport)
            c.restore()
            c.playNow(SampleLibrary.tracks)
            launch(PlayerViewModel.toPlaylist(c.state.value))
            transport.events_.tryEmit(TransportEvent.Completed)
            c.next() // skipped, not played
            state = PlayerViewModel.toPlaylist(c.state.value)
            rule.onNodeWithTag(PlaylistTags.song(id("Chinna Chinna Aasai"))).assert(status("Played"))
            rule.onNodeWithTag(PlaylistTags.song(id("Kadhal Rojave"))).assert(status("Upcoming"))
            rule.onNodeWithTag(PlaylistTags.song(id("Pudhu Vellai Mazhai"))).assert(status("Now playing"))
            rule.onNodeWithTag(PlaylistTags.song(id("Kannalane"))).assert(status("Next"))
            // Receiver lost: the transport switches, playback pauses, history is unchanged.
            c.switchTransport(FakeTransport())
            state = PlayerViewModel.toPlaylist(c.state.value)
            rule.onNodeWithTag(PlaylistTags.song(id("Pudhu Vellai Mazhai"))).assert(status("Paused"))
            rule.onNodeWithTag(PlaylistTags.SUMMARY).assertTextEquals("9 songs · 1 played · 8 remaining")
            // Only transport (playback) commands were ever issued — the controller has no volume path.
            assertTrue(transport.calls.all { it.startsWith("load:") || it == "stop" || it == "release" })
        } finally {
            scope.cancel()
        }
    }
}
