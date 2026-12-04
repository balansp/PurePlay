package com.pureplay.player.ui.folders

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pureplay.player.data.repository.FolderCounts
import com.pureplay.player.data.repository.LibrarySource
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.playlist.BrowserSelection
import com.pureplay.player.domain.playlist.FileNode
import dagger.hilt.android.lifecycle.HiltViewModel
import androidx.compose.ui.state.ToggleableState
import com.pureplay.player.domain.model.ShuffleMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BrowserEntry(val node: FileNode, val path: List<String>)

data class FolderBrowserUiState(
    val atRoots: Boolean = true,
    val breadcrumb: List<String> = emptyList(),
    val folders: List<BrowserEntry> = emptyList(),
    val files: List<BrowserEntry> = emptyList(),
    val counts: Map<String, FolderCounts> = emptyMap(),
    val query: String = "",
    val selected: Map<String, BrowserSelection> = emptyMap(),
    val loading: Boolean = false,
    val resolvingCount: Int? = null,
    val message: String? = null,
) {
    val visibleFolders: List<BrowserEntry> get() = if (query.isBlank()) folders else folders.filter { it.node.name.contains(query.trim(), ignoreCase = true) }
    val visibleFiles: List<BrowserEntry> get() = if (query.isBlank()) files else files.filter { it.node.name.contains(query.trim(), ignoreCase = true) }
    val selectionCount: Int get() = selected.size
    private val allEntries: List<BrowserEntry> get() = folders + files
    /** Select-all checkbox state for the current directory. */
    val selectAllState: ToggleableState get() = when {
        allEntries.isEmpty() || allEntries.none { it.node.uri in selected } -> ToggleableState.Off
        allEntries.all { it.node.uri in selected } -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    /** Play all / Shuffle & play are possible when something is selected or the directory has content. */
    val canPlay: Boolean get() = resolvingCount == null && (selected.isNotEmpty() || allEntries.isNotEmpty())
}

@HiltViewModel
class FolderBrowserViewModel @Inject constructor(
    private val library: LibrarySource,
    private val controller: PlaybackController,
) : ViewModel() {

    private val _state = MutableStateFlow(FolderBrowserUiState())
    val state: StateFlow<FolderBrowserUiState> = _state.asStateFlow()

    private val stack = ArrayList<FileNode>()
    private var listJob: Job? = null
    private var lastStartAt = 0L

    init {
        viewModelScope.launch {
            val restored = runCatching { library.restoreLocation() }.getOrDefault(emptyList())
            if (restored.isNotEmpty()) { stack.addAll(restored); load() } else showRoots()
        }
    }

    fun refresh() = if (stack.isEmpty()) showRoots() else load()

    fun onRootAdded(treeUri: String) {
        viewModelScope.launch {
            runCatching { library.addRoot(treeUri) }.onFailure { msg("Could not keep access to that folder") }
            showRoots()
        }
    }

    fun open(entry: BrowserEntry) {
        if (!entry.node.isDirectory) return
        stack += entry.node
        _state.update { it.copy(query = "", selected = emptyMap()) }
        load()
    }

    /** Breadcrumb tap: jump to the directory at [index] (0 = the authorised root folder). */
    fun navigateTo(index: Int) {
        if (index !in stack.indices || index == stack.lastIndex) return
        while (stack.size > index + 1) stack.removeAt(stack.lastIndex)
        _state.update { it.copy(query = "", selected = emptyMap()) }
        load()
    }

    /** Returns false when already at the top (caller should close the browser). */
    fun up(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.lastIndex)
        _state.update { it.copy(selected = emptyMap()) }
        if (stack.isEmpty()) showRoots() else load()
        return true
    }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun toggle(entry: BrowserEntry) = _state.update { s ->
        val key = entry.node.uri
        val sel = if (key in s.selected) s.selected - key else s.selected + (key to BrowserSelection(entry.node, entry.path))
        s.copy(selected = sel)
    }

    fun clearSelection() = _state.update { it.copy(selected = emptyMap()) }

    /** Select-all checkbox: everything in the current directory, or nothing when all are selected. */
    fun toggleAll() = _state.update { s ->
        if (s.selectAllState == ToggleableState.On) s.copy(selected = emptyMap())
        else s.copy(selected = (s.folders + s.files).associate { it.node.uri to BrowserSelection(it.node, it.path) })
    }

    /**
     * "Play all" (Shuffle Off) / "Shuffle & play" (Shuffle All Songs): replaces the playlist with the
     * selection, or with everything in the current directory (recursively) when nothing is selected.
     * Ignored while a previous request is still being resolved.
     */
    fun playAll(shuffle: Boolean, onDone: () -> Unit) {
        val s = _state.value
        // Busy, or a start just happened (taps queued before the browser closed): ignore.
        if (s.resolvingCount != null || System.currentTimeMillis() - lastStartAt < REPEAT_GUARD_MS) return
        // Directory (natural) order, folders first, regardless of the order items were tapped.
        val listed = (s.folders + s.files).map { BrowserSelection(it.node, it.path) }
        val selections = if (s.selected.isEmpty()) listed else {
            val inList = listed.filter { it.node.uri in s.selected }
            inList + s.selected.values.filter { sel -> inList.none { it.node.uri == sel.node.uri } }
        }
        if (selections.isEmpty()) return
        _state.update { it.copy(resolvingCount = 0) }
        viewModelScope.launch {
            val tracks = runCatching {
                library.resolve(selections) { n -> _state.update { st -> st.copy(resolvingCount = n) } }
            }.getOrElse { emptyList() }
            if (tracks.isEmpty()) {
                _state.update { it.copy(resolvingCount = null) }
                msg("No playable audio files here")
                return@launch
            }
            lastStartAt = System.currentTimeMillis()
            controller.playNow(tracks, if (shuffle) ShuffleMode.SHUFFLE_ALL_SONGS else ShuffleMode.SHUFFLE_OFF)
            _state.update { it.copy(resolvingCount = null, selected = emptyMap()) }
            onDone()
        }
    }

    fun requestCounts(entry: BrowserEntry) {
        if (entry.node.uri in _state.value.counts) return
        viewModelScope.launch {
            val c = runCatching { library.counts(entry.node) }.getOrNull() ?: return@launch
            _state.update { it.copy(counts = it.counts + (entry.node.uri to c)) }
        }
    }

    /** "Add to playlist": append; "Play now": replace and start. [onDone] closes the browser. */
    fun commit(playNow: Boolean, onDone: () -> Unit) {
        val selections = _state.value.selected.values.toList()
        if (selections.isEmpty() || _state.value.resolvingCount != null) return
        _state.update { it.copy(resolvingCount = 0) }
        viewModelScope.launch {
            val tracks = runCatching {
                library.resolve(selections) { n -> _state.update { s -> s.copy(resolvingCount = n) } }
            }.getOrElse { emptyList() }
            _state.update { it.copy(resolvingCount = null) }
            if (tracks.isEmpty()) { msg("No supported audio files in the selection"); return@launch }
            if (playNow) controller.playNow(tracks) else controller.addToQueue(tracks)
            clearSelection()
            onDone()
        }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun msg(m: String) = _state.update { it.copy(message = m) }

    private fun showRoots() {
        listJob?.cancel()
        listJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val roots = runCatching { library.roots() }.getOrDefault(emptyList())
            _state.update {
                it.copy(atRoots = true, breadcrumb = emptyList(), folders = roots.map { r -> BrowserEntry(r, listOf(r.name)) }, files = emptyList(), loading = false)
            }
            library.saveLocation(emptyList())
        }
    }

    private fun load() {
        listJob?.cancel()
        val snapshot = stack.toList()
        val names = snapshot.map { it.name }
        listJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, atRoots = false, breadcrumb = names) }
            val (dirs, files) = runCatching { library.list(snapshot.last()) }.getOrElse {
                msg("Folder is no longer accessible"); emptyList<FileNode>() to emptyList()
            }
            _state.update {
                it.copy(
                    folders = dirs.map { d -> BrowserEntry(d, names + d.name) },
                    files = files.map { f -> BrowserEntry(f, names) },
                    loading = false,
                )
            }
            library.saveLocation(snapshot)
        }
    }

    private companion object { const val REPEAT_GUARD_MS = 1_000L }
}
