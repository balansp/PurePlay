package com.pureplay.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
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
class FakeLibrary(private val root: FakeNode = FakeNode.rahmanLibrary()) : LibrarySource {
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

    private fun browser(): Pair<FolderBrowserViewModel, PlaybackController> {
        val controller = PlaybackController(CoroutineScope(SupervisorJob() + Dispatchers.Main), FakePersistence(), initialTransport = FakeTransport())
        runBlocking { controller.restore() }
        val lib = FakeLibrary()
        val vm = FolderBrowserViewModel(lib, controller)
        var closed = false
        rule.setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            PurePlayTheme {
                FolderBrowserScreen(s, FolderBrowserActions(
                    onBack = { if (!vm.up()) closed = true },
                    onOpen = vm::open, onToggle = vm::toggle, onQuery = vm::setQuery,
                    onAddToPlaylist = { vm.commit(false) {} }, onPlayNow = { vm.commit(true) {} },
                    onRequestCounts = vm::requestCounts, onClearSelection = vm::clearSelection,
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
        rule.onNodeWithText("Music / A.R. Rahman").assertIsDisplayed()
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
        rule.onNodeWithText("A.R. Rahman").performClick()
        // Also select a child album: must not create duplicates.
        rule.onNodeWithTag("select:1995 - Bombay").performClick()
        rule.onNodeWithText("2 selected").assertIsDisplayed()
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
}
