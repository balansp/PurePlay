package com.pureplay.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import org.junit.Assert.assertTrue
import com.pureplay.player.domain.model.ShuffleMode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.data.repository.FolderCounts
import com.pureplay.player.data.repository.LibrarySource
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.ReceiverState
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.playlist.BrowserSelection
import com.pureplay.player.domain.playlist.FileNode
import com.pureplay.player.domain.playlist.FolderTraversal
import com.pureplay.player.domain.playlist.FoundAudioFile
import com.pureplay.player.domain.playlist.SelectionResolver
import com.pureplay.player.testutil.FakeNode
import com.pureplay.player.testutil.FakePersistence
import com.pureplay.player.testutil.FakeTransport
import com.pureplay.player.ui.devices.DeviceSelectorDialog
import com.pureplay.player.ui.folders.FolderBrowserActions
import com.pureplay.player.ui.folders.FolderBrowserScreen
import com.pureplay.player.ui.folders.FolderBrowserViewModel
import com.pureplay.player.ui.theme.PurePlayTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Library backed by an in-memory tree (no SAF). */
class FakeLibrary(private val root: com.pureplay.player.domain.playlist.FileNode = FakeNode.rahmanLibrary()) : LibrarySource {
    var saved: List<String> = emptyList()
    override suspend fun roots(): List<FileNode> = listOf(root)
    override suspend fun list(dir: FileNode) = FolderTraversal.sortChildren(dir.children())
    override suspend fun counts(dir: FileNode): FolderCounts {
        val (d, f) = FolderTraversal.sortChildren(dir.children()); return FolderCounts(d.size, f.size)
    }
    override suspend fun resolve(selections: List<BrowserSelection>, onProgress: (Int) -> Unit): List<Track> {
        val files = SelectionResolver.removeNested(selections).flatMap { s ->
            if (s.node.isDirectory) FolderTraversal.collect(s.node, s.path.dropLast(1)) else listOf(FoundAudioFile(s.node, s.path))
        }
        return SelectionResolver.dedupe(files) { it.node.uri }.map { f ->
            Track(f.node.uri, f.node.uri, f.node.name, f.folderPath, Track.titleFromFileName(f.node.name))
        }
    }
    override suspend fun addRoot(treeUri: String) {}
    override suspend fun saveLocation(stack: List<FileNode>) { saved = stack.map { it.name } }
    override suspend fun restoreLocation(): List<FileNode> = emptyList()
}

@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class)
class FolderAndDeviceUiTest {

    @get:Rule val rule = createComposeRule()

    private val transport = FakeTransport()
    private var closed = 0

    private fun browser(lib: FakeLibrary = FakeLibrary()): Pair<FolderBrowserViewModel, PlaybackController> {
        val controller = PlaybackController(CoroutineScope(SupervisorJob() + Dispatchers.Main), FakePersistence(), initialTransport = transport)
        runBlocking { controller.restore() }
        val vm = FolderBrowserViewModel(lib, controller)
        rule.setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            PurePlayTheme {
                FolderBrowserScreen(s, FolderBrowserActions(
                    onBack = { if (!vm.up()) closed++ },
                    onOpen = vm::open, onToggle = vm::toggle, onQuery = vm::setQuery,
                    onAddToPlaylist = { vm.commit(false) {} }, onPlayNow = { vm.commit(true) {} },
                    onRequestCounts = vm::requestCounts, onClearSelection = vm::clearSelection,
                    onBreadcrumb = vm::navigateTo, onToggleAll = vm::toggleAll,
                    onPlayAll = { vm.playAll(false) { closed++ } }, onShufflePlay = { vm.playAll(true) { closed++ } },
                ))
            }
        }
        return vm to controller
    }

    @Test
    fun folderNavigationShowsHierarchyCountsAndBreadcrumb() {
        browser()
        rule.onNodeWithText("Add music folder").assertIsDisplayed()
        rule.onNodeWithText("Music").performClick()
        rule.onNodeWithText("A.R. Rahman").assertIsDisplayed()
        rule.onNodeWithText("3 folders").assertIsDisplayed()
        rule.onNodeWithText("A.R. Rahman").performClick()
        rule.onNodeWithText("1992 - Roja").assertIsDisplayed()
        assertEquals(3, rule.onAllNodesWithText("3 songs").fetchSemanticsNodes().size)
        rule.onNodeWithTag("crumb:0").assertTextEquals("Music"); rule.onNodeWithTag("crumb:1").assertTextEquals("A.R. Rahman")
        rule.onNodeWithText("1995 - Bombay").performClick()
        rule.onNodeWithText("01 Kannalane.flac").assertIsDisplayed()
        rule.onNodeWithText("cover.jpg").assertDoesNotExist()
        rule.onNodeWithTag("browser_back").performClick()
        rule.onNodeWithText("2000 - Alaipayuthey").assertIsDisplayed()
    }

    @Test
    fun recursiveFolderSelectionPlaysAllNineInOrderWithoutDuplicates() {
        val (_, controller) = browser()
        rule.onNodeWithText("Music").performClick()
        rule.onNodeWithTag("select:A.R. Rahman").performClick()
        // Selection is per directory now (navigation clears it); parent+child de-duplication is
        // covered by SelectionResolver tests.
        rule.onNodeWithTag("select_all_label", useUnmergedTree = true).assertTextEquals("1 selected")
        rule.onNodeWithTag("play_now").performClick()
        rule.waitUntil(5_000) { controller.state.value.queue.size == 9 }
        assertEquals(
            listOf("Chinna Chinna Aasai", "Kadhal Rojave", "Pudhu Vellai Mazhai", "Kannalane", "Uyire Uyire",
                "Andha Arabic Kadaloram", "Pachai Nirame", "Snehithane", "Yaro Yarodi"),
            controller.state.value.queue.map { it.title },
        )
        assertEquals("Chinna Chinna Aasai", controller.state.value.playback.currentTrack?.title)
    }

    @Test
    fun individualFilesCanBeAddedToPlaylist() {
        val (_, controller) = browser()
        rule.onNodeWithText("Music").performClick()
        rule.onNodeWithText("A.R. Rahman").performClick()
        rule.onNodeWithText("1992 - Roja").performClick()
        rule.onNodeWithText("02 Kadhal Rojave.flac").performClick()
        rule.onNodeWithTag("add_to_playlist").performClick()
        rule.waitUntil(5_000) { controller.state.value.queue.size == 1 }
        assertEquals("Kadhal Rojave", controller.state.value.queue.single().title)
    }

    @Test
    fun searchFiltersTheCurrentFolder() {
        browser()
        rule.onNodeWithText("Music").performClick()
        rule.onNodeWithText("A.R. Rahman").performClick()
        rule.onNodeWithTag("browser_search").performClick()
        rule.onNodeWithTag("browser_search_field").performTextInput("bom")
        rule.onNodeWithText("1995 - Bombay").assertIsDisplayed()
        rule.onNodeWithText("1992 - Roja").assertDoesNotExist()
    }

    @Test
    fun deviceSelectorListsReceiversAndValidatesManualIp() {
        val picked = mutableListOf<String>()
        val avr = ReceiverDevice("uuid:1", "192.168.1.50", "Living Room", "Denon", "Denon AVR-X1800H", "uuid:1")
        rule.setContent {
            PurePlayTheme {
                DeviceSelectorDialog(
                    receiver = ReceiverState(ConnectionState.DISCONNECTED, message = "Receiver connection lost"),
                    discovered = listOf(avr), scanning = false,
                    onRefresh = { picked += "refresh" }, onManual = { picked += "manual:$it" },
                    onSelect = { picked += "select:${it.host}" }, onUseLocal = { picked += "local" }, onDismiss = {},
                )
            }
        }
        rule.onNodeWithText("This phone").assertIsDisplayed()
        rule.onNodeWithText("Denon AVR-X1800H · 192.168.1.50").assertIsDisplayed()
        rule.onNodeWithText("Receiver connection lost").assertIsDisplayed()
        rule.onNodeWithTag("manual_find").assertIsNotEnabled()
        rule.onNodeWithTag("manual_ip").performTextInput("192.168.1.300")
        rule.onNodeWithTag("manual_find").assertIsNotEnabled()
        rule.onNodeWithTag("device:192.168.1.50").performClick()
        rule.onNodeWithTag("device_refresh").performClick()
        assertEquals(listOf("select:192.168.1.50", "refresh"), picked)
    }

    @Test
    fun manualIpIsAccepted() {
        val picked = mutableListOf<String>()
        rule.setContent {
            PurePlayTheme {
                DeviceSelectorDialog(ReceiverState(), emptyList(), false, {}, { picked += it }, {}, {}, {})
            }
        }
        rule.onNodeWithTag("manual_ip").performTextInput("192.168.1.50")
        rule.onNodeWithTag("manual_find").performClick()
        assertEquals(listOf("192.168.1.50"), picked)
    }

    // ---- Breadcrumbs, select all, Play all / Shuffle & play ----

    private val nine = listOf("Chinna Chinna Aasai", "Kadhal Rojave", "Pudhu Vellai Mazhai", "Kannalane", "Uyire Uyire",
        "Andha Arabic Kadaloram", "Pachai Nirame", "Snehithane", "Yaro Yarodi")

    private fun toArtist() { rule.onNodeWithText("Music").performClick(); rule.onNodeWithText("A.R. Rahman").performClick() }
    private fun selectAll() = rule.onNodeWithTag("select_all")
    private fun tri(state: ToggleableState) = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, state)

    @Test
    fun breadcrumbNavigatesToEveryParentAndClearsSelection() {
        browser()
        toArtist()
        rule.onNodeWithText("1995 - Bombay").performClick()
        rule.onNodeWithTag("select:01 Kannalane.flac").performClick()
        rule.onNodeWithTag("crumb:1").performClick() // A.R. Rahman
        rule.onNodeWithText("1992 - Roja").assertIsDisplayed()
        selectAll().assert(tri(ToggleableState.Off))
        rule.onNodeWithTag("crumb:0").performClick() // Music
        rule.onNodeWithText("A.R. Rahman").assertIsDisplayed()
        rule.onNodeWithTag("crumb:0").assertHasNoClickAction() // current folder is not a link
        rule.onNodeWithTag("browser_back").performClick()   // existing back behaviour: up to roots
        rule.onNodeWithText("Add music folder").assertIsDisplayed()
    }

    @Test
    fun deeplyNestedBreadcrumbScrollsAndJumpsToTheTop() {
        var deep = FakeNode.dir("L9", FakeNode.file("01 song.flac"))
        for (n in 8 downTo 1) deep = FakeNode.dir("Level $n with a fairly long folder name", deep)
        browser(FakeLibrary(FakeNode.dir("Music", deep)))
        rule.onNodeWithText("Music").performClick()
        for (n in 1..8) rule.onNodeWithText("Level $n with a fairly long folder name").performClick()
        rule.onNodeWithText("L9").performClick()
        rule.onNodeWithTag("breadcrumb").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        rule.onNodeWithTag("crumb:9").assertIsDisplayed() // current folder scrolled into view
        rule.onNodeWithTag("crumb:0").performScrollTo().performClick()
        rule.onNodeWithText("Level 1 with a fairly long folder name").assertIsDisplayed()
    }

    @Test
    fun selectAllDeselectAllAndPartialState() {
        browser()
        toArtist()
        selectAll().assert(tri(ToggleableState.Off))
        rule.onNodeWithTag("select:1995 - Bombay").performClick()
        selectAll().assert(tri(ToggleableState.Indeterminate))
        rule.onNodeWithTag("select_all_label", useUnmergedTree = true).assertTextEquals("1 selected")
        selectAll().performClick()
        selectAll().assert(tri(ToggleableState.On))
        rule.onNodeWithTag("select_all_label", useUnmergedTree = true).assertTextEquals("3 selected")
        rule.onNodeWithTag("select:1992 - Roja").performClick() // individual change syncs the checkbox
        selectAll().assert(tri(ToggleableState.Indeterminate))
        selectAll().performClick(); selectAll().performClick()
        selectAll().assert(tri(ToggleableState.Off))
        rule.onNodeWithTag("select_all_label", useUnmergedTree = true).assertTextEquals("Select all")
    }

    @Test
    fun playAllWithoutSelectionPlaysEverythingInOrderWithShuffleOff() {
        val (_, c) = browser()
        runBlocking { c.cycleShuffle() } // start from a shuffle mode to prove it is switched off
        toArtist()
        rule.onNodeWithTag("play_all").performClick()
        rule.waitUntil(5_000) { closed == 1 }
        assertEquals(nine, c.state.value.queue.map { it.title })
        assertEquals(ShuffleMode.SHUFFLE_OFF, c.state.value.shuffle)
        assertEquals("Chinna Chinna Aasai", c.state.value.playback.currentTrack?.title)
    }

    @Test
    fun shufflePlayWithSelectionPlaysOnlySelectedFoldersShuffled() {
        val (_, c) = browser()
        toArtist()
        rule.onNodeWithTag("select:1992 - Roja").performClick()
        rule.onNodeWithTag("select:2000 - Alaipayuthey").performClick()
        rule.onNodeWithTag("shuffle_play").performClick()
        rule.waitUntil(5_000) { closed == 1 }
        val queue = c.state.value.queue.map { it.title }
        assertEquals(nine.take(3) + nine.takeLast(3), queue) // visible hierarchy kept, no Bombay, no duplicates
        assertEquals(ShuffleMode.SHUFFLE_ALL_SONGS, c.state.value.shuffle)
        assertTrue(c.state.value.playback.currentTrack!!.title in queue)
        assertEquals(1, transport.calls.count { it.startsWith("load:") })
    }

    @Test
    fun selectedFilesOnlyAndRapidPressesStartPlaybackOnce() {
        val (_, c) = browser()
        toArtist()
        rule.onNodeWithText("1995 - Bombay").performClick()
        rule.onNodeWithTag("select:03 Andha Arabic Kadaloram.flac").performClick()
        rule.onNodeWithTag("select:01 Kannalane.flac").performClick()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("play_all").performClick()
        rule.onNodeWithTag("play_all").performClick()
        rule.onNodeWithTag("shuffle_play").performClick()
        rule.mainClock.autoAdvance = true
        rule.waitUntil(5_000) { closed >= 1 }
        rule.waitForIdle()
        assertEquals(1, closed)
        assertEquals(listOf("Kannalane", "Andha Arabic Kadaloram"), c.state.value.queue.map { it.title })
        assertEquals(1, transport.calls.count { it.startsWith("load:") })
    }

    @Test
    fun emptyAndInaccessibleFoldersAreHandled() {
        val broken = object : com.pureplay.player.domain.playlist.FileNode {
            override val name = "Revoked"; override val uri = "fake:/Music/Revoked"; override val isDirectory = true; override val sizeBytes: Long? = null
            override suspend fun children(): List<com.pureplay.player.domain.playlist.FileNode> = throw SecurityException("permission revoked")
        }
        val root = object : com.pureplay.player.domain.playlist.FileNode {
            private val inner = FakeNode.dir("Music", FakeNode.dir("Empty", FakeNode.file("notes.txt")), FakeNode.dir("Roja", FakeNode.file("01 a.flac")))
            override val name = "Music"; override val uri = inner.uri; override val isDirectory = true; override val sizeBytes: Long? = null
            override suspend fun children() = inner.children() + broken
        }
        val (_, c) = browser(FakeLibrary(root))
        rule.onNodeWithText("Music").performClick()
        rule.onNodeWithText("Empty").performClick()
        rule.onNodeWithTag("play_all").assertIsNotEnabled()
        rule.onNodeWithTag("shuffle_play").assertIsNotEnabled()
        rule.onNodeWithTag("crumb:0").performClick()
        rule.onNodeWithTag("select:Empty").performClick()
        rule.onNodeWithTag("play_all").performClick()
        rule.waitUntil(5_000) { c.state.value.queue.isEmpty() && closed == 0 }
        rule.onNodeWithTag("select:Empty").performClick()
        rule.onNodeWithTag("play_all").performClick() // nothing selected: whole folder; revoked subfolder skipped
        rule.waitUntil(5_000) { closed == 1 }
        assertEquals(listOf("a"), c.state.value.queue.map { it.title })
    }
}
