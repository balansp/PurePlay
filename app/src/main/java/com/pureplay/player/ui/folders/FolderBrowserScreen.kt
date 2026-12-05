package com.pureplay.player.ui.folders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureplay.player.data.repository.FolderCounts
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PureIcons

data class FolderBrowserActions(
    val onBack: () -> Unit = {},
    val onOpen: (BrowserEntry) -> Unit = {},
    val onToggle: (BrowserEntry) -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onAddRoot: () -> Unit = {},
    val onAddToPlaylist: () -> Unit = {},
    val onPlayNow: () -> Unit = {},
    val onRequestCounts: (BrowserEntry) -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onBreadcrumb: (Int) -> Unit = {},
    val onToggleAll: () -> Unit = {},
    val onPlayAll: () -> Unit = {},
    val onShufflePlay: () -> Unit = {},
    /** Row tap on a file (selects it and remembers it as last opened). */
    val onTapFile: (BrowserEntry) -> Unit = onToggle,
    /** Saved list position for a directory, and reports of the current one. */
    val scrollFor: (String) -> DirMemory = { DirMemory() },
    val onScroll: (dirKey: String, index: Int, offset: Int) -> Unit = { _, _, _ -> },
)

@Composable
fun FolderBrowserScreen(state: FolderBrowserUiState, actions: FolderBrowserActions, modifier: Modifier = Modifier) {
    var searching by remember { mutableStateOf(false) }
    BackHandler { if (searching) { searching = false; actions.onQuery("") } else actions.onBack() }

    Column(modifier.fillMaxSize().background(PureColors.Background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions.onBack, modifier = Modifier.testTag("browser_back")) {
                Icon(PureIcons.Back, contentDescription = if (state.atRoots) "Close folder browser" else "Up one folder", tint = PureColors.Active)
            }
            if (searching) {
                BasicTextField(
                    value = state.query,
                    onValueChange = actions.onQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = PureColors.TextPrimary, fontSize = 17.sp),
                    cursorBrush = SolidColor(PureColors.Active),
                    modifier = Modifier.weight(1f).testTag("browser_search_field").semantics { contentDescription = "Search in this folder" },
                    decorationBox = { inner ->
                        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(PureColors.Surface).padding(horizontal = 12.dp, vertical = 8.dp)) {
                            if (state.query.isEmpty()) Text("Search in this folder", color = PureColors.Disabled, fontSize = 17.sp)
                            inner()
                        }
                    },
                )
            } else {
                Text(
                    state.breadcrumb.lastOrNull() ?: "Music folders",
                    color = PureColors.TextPrimary, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
            }
            IconButton(onClick = { searching = !searching; if (!searching) actions.onQuery("") }, modifier = Modifier.testTag("browser_search")) {
                Icon(if (searching) PureIcons.Close else PureIcons.Search, contentDescription = if (searching) "Close search" else "Search", tint = PureColors.Active)
            }
        }
        if (!state.atRoots && state.breadcrumb.isNotEmpty()) Breadcrumb(state.breadcrumb, actions.onBreadcrumb)
        HorizontalDivider(color = PureColors.Divider)
        if (!state.atRoots || state.folders.isNotEmpty()) { // empty folder: shown, buttons disabled
            ActionToolbar(state, actions)
            HorizontalDivider(color = PureColors.Divider)
        }

        Box(Modifier.weight(1f)) {
          // One list state per directory, created when that directory's contents are on screen
          // (dirKey changes together with the contents), so the saved position applies on the first
          // layout without a visible jump.
          key(state.dirKey) {
            val saved = remember { actions.scrollFor(state.dirKey) }
            val listState = rememberLazyListState(saved.index, saved.offset)
            val current by rememberUpdatedState(state)
            LaunchedEffect(Unit) {
                // Make the previously opened item visible if the restored position does not show it.
                val target = current.highlighted
                if (target != null) {
                    val idx = (if (current.atRoots) 1 else 0) + (current.visibleFolders + current.visibleFiles).indexOfFirst { it.node.uri == target }
                    val visible = listState.layoutInfo.visibleItemsInfo.filter { it.offset >= 0 && it.offset + it.size <= listState.layoutInfo.viewportEndOffset }.map { it.index }
                    if (idx >= (if (current.atRoots) 1 else 0) && idx !in visible) listState.scrollToItem((idx - 2).coerceAtLeast(0))
                }
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .collect { (i, o) -> if (!current.loading && current.dirKey == state.dirKey) actions.onScroll(state.dirKey, i, o) }
            }
            LazyColumn(Modifier.fillMaxSize().testTag("browser_list"), state = listState) {
                if (state.atRoots) {
                    item(key = "add_root") {
                        Row(
                            Modifier.fillMaxWidth().clickable(onClick = actions.onAddRoot).padding(horizontal = 16.dp, vertical = 14.dp).testTag("add_root"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(PureIcons.Add, contentDescription = null, tint = PureColors.Active, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(14.dp))
                            Text("Add music folder", color = PureColors.TextPrimary, fontSize = 16.sp)
                        }
                        HorizontalDivider(color = PureColors.Divider)
                    }
                }
                items(state.visibleFolders, key = { "d:" + it.node.uri }) { entry ->
                    LaunchedEffect(entry.node.uri) { actions.onRequestCounts(entry) }
                    EntryRow(
                        entry = entry,
                        isFolder = true,
                        selected = entry.node.uri in state.selected,
                        highlighted = entry.node.uri == state.highlighted,
                        counts = state.counts[entry.node.uri],
                        onClick = { actions.onOpen(entry) },
                        onToggle = { actions.onToggle(entry) },
                    )
                }
                items(state.visibleFiles, key = { "f:" + it.node.uri }) { entry ->
                    EntryRow(
                        entry = entry,
                        isFolder = false,
                        selected = entry.node.uri in state.selected,
                        highlighted = entry.node.uri == state.highlighted,
                        counts = null,
                        onClick = { actions.onTapFile(entry) },
                        onToggle = { actions.onToggle(entry) },
                    )
                }
                if (!state.loading && state.visibleFolders.isEmpty() && state.visibleFiles.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            when {
                                state.query.isNotBlank() -> "Nothing matches \"${state.query}\""
                                state.atRoots -> "Add a music folder to get started. PurePlay only sees folders you choose."
                                else -> "No folders or supported audio files here"
                            },
                            color = PureColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(24.dp),
                        )
                    }
                }
            }
          }
            if (state.loading || state.resolvingCount != null) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = PureColors.Active, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                    state.resolvingCount?.let {
                        Spacer(Modifier.height(8.dp))
                        Text("Reading $it files…", color = PureColors.TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        }

        if (state.selectionCount > 0) {
            HorizontalDivider(color = PureColors.Divider)
            Row(
                Modifier.fillMaxWidth().background(PureColors.Surface).padding(horizontal = 12.dp, vertical = 10.dp).testTag("selection_bar"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = actions.onClearSelection) {
                    Icon(PureIcons.Close, contentDescription = "Clear selection", tint = PureColors.TextSecondary)
                }
                Text("${state.selectionCount} selected", color = PureColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                ActionButton("Add to playlist", filled = false, enabled = state.resolvingCount == null, onClick = actions.onAddToPlaylist, tag = "add_to_playlist")
                ActionButton("Play now", filled = true, enabled = state.resolvingCount == null, onClick = actions.onPlayNow, tag = "play_now")
            }
        }
    }
}

/** "Music › Tamil › A. R. Rahman": parents are grey and tappable, the current folder is white. */
@Composable
private fun Breadcrumb(segments: List<String>, onClick: (Int) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(segments) { scroll.scrollTo(scroll.maxValue) } // keep the current folder visible
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 8.dp).testTag("breadcrumb"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { i, name ->
            val current = i == segments.lastIndex
            if (i > 0) Icon(PureIcons.ChevronRight, contentDescription = null, tint = PureColors.Disabled, modifier = Modifier.size(14.dp))
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .then(if (current) Modifier else Modifier.clickable(onClickLabel = "Go to $name") { onClick(i) })
                    .padding(horizontal = 8.dp)
                    .semantics(mergeDescendants = true) {}
                    .testTag("crumb:$i"),
                contentAlignment = Alignment.Center,
            ) {
                Text(name, color = if (current) PureColors.TextPrimary else PureColors.TextSecondary, fontSize = 14.sp, maxLines = 1)
            }
        }
    }
}

/** [tri-state Select all] … [▶ Play all] [⤮ Shuffle & play] — one row, fits 320 dp screens. */
@Composable
private fun ActionToolbar(state: FolderBrowserUiState, actions: FolderBrowserActions) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val tri = state.selectAllState
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .triStateToggleable(state = tri, onClick = actions.onToggleAll, role = Role.Checkbox)
                .padding(horizontal = 8.dp)
                .testTag("select_all"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                when (tri) {
                    ToggleableState.On -> PureIcons.CheckboxChecked
                    ToggleableState.Indeterminate -> PureIcons.CheckboxPartial
                    ToggleableState.Off -> PureIcons.CheckboxEmpty
                },
                contentDescription = null,
                tint = if (tri == ToggleableState.Off) PureColors.TextSecondary else PureColors.Active,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                if (state.selectionCount > 0) "${state.selectionCount} selected" else "Select all",
                color = PureColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("select_all_label"),
            )
        }
        ToolbarButton(PureIcons.Play, "Play all", state.canPlay, actions.onPlayAll, "play_all")
        Spacer(Modifier.width(6.dp))
        ToolbarButton(PureIcons.ShuffleAll, "Shuffle & play", state.canPlay, actions.onShufflePlay, "shuffle_play")
    }
}

@Composable
private fun ToolbarButton(icon: ImageVector, text: String, enabled: Boolean, onClick: () -> Unit, tag: String) {
    val tint = if (enabled) PureColors.Active else PureColors.Disabled
    // 48 dp touch target around a compact 36 dp visible button.
    Box(
        Modifier.heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).background(PureColors.Surface).padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, color = tint, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun ActionButton(text: String, filled: Boolean, enabled: Boolean, onClick: () -> Unit, tag: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (filled) PureColors.Active else PureColors.Background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .testTag(tag),
    ) {
        Text(text, color = if (filled) PureColors.Background else PureColors.TextPrimary, fontSize = 14.sp)
    }
}

@Composable
private fun EntryRow(entry: BrowserEntry, isFolder: Boolean, selected: Boolean, highlighted: Boolean = false, counts: FolderCounts?, onClick: () -> Unit, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected || highlighted) PureColors.NowPlaying else PureColors.Background)
            .semantics { if (highlighted) this.selected = true }
            .clickable(onClickLabel = if (isFolder) "Open folder" else "Select file", onClick = onClick)
            .padding(end = 16.dp)
            .height(56.dp)
            .testTag((if (isFolder) "folder:" else "file:") + entry.node.name),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onToggle,
            modifier = Modifier.testTag("select:" + entry.node.name).semantics {
                stateDescription = if (selected) "Selected" else "Not selected"
            },
        ) {
            Icon(
                if (selected) PureIcons.CheckboxChecked else PureIcons.CheckboxEmpty,
                contentDescription = "Select ${entry.node.name}",
                tint = if (selected) PureColors.Active else PureColors.Disabled,
                modifier = Modifier.size(22.dp),
            )
        }
        Icon(
            if (isFolder) PureIcons.Folder else PureIcons.MusicNote,
            contentDescription = null,
            tint = PureColors.TextSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.node.name,
                color = PureColors.TextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (isFolder && counts != null && (counts.folders > 0 || counts.songs > 0)) {
                Text(countLabel(counts), color = PureColors.TextSecondary, fontSize = 12.sp)
            }
        }
    }
}

fun countLabel(c: FolderCounts): String = listOfNotNull(
    c.folders.takeIf { it > 0 }?.let { "$it folder${if (it == 1) "" else "s"}" },
    c.songs.takeIf { it > 0 }?.let { "$it song${if (it == 1) "" else "s"}" },
).joinToString(" · ")

// ---- Preview: Music › Tamil › A. R. Rahman (folder names only; no audio is bundled) ----

private class PreviewFolder(override val name: String, override val isDirectory: Boolean = true) : com.pureplay.player.domain.playlist.FileNode {
    override val uri: String = "preview://$name"
    override val sizeBytes: Long? = null
    override suspend fun children(): List<com.pureplay.player.domain.playlist.FileNode> = emptyList()
}

val RahmanBrowserPreviewState: FolderBrowserUiState = run {
    val albums = listOf("1992 - Roja" to 3, "1993 - Gentleman" to 2, "1995 - Bombay" to 2, "1999 - Mudhalvan" to 2, "2000 - Alaipayuthey" to 3)
    val path = listOf("Music", "Tamil", "A. R. Rahman")
    FolderBrowserUiState(
        atRoots = false,
        breadcrumb = path,
        folders = albums.map { (n, _) -> BrowserEntry(PreviewFolder(n), path + n) },
        counts = albums.associate { (n, c) -> "preview://$n" to FolderCounts(0, c) },
    )
}

@androidx.compose.ui.tooling.preview.Preview(name = "File Explorer", widthDp = 384, heightDp = 700, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun FolderBrowserPreview() = com.pureplay.player.ui.theme.PurePlayTheme {
    FolderBrowserScreen(RahmanBrowserPreviewState, FolderBrowserActions())
}

@androidx.compose.ui.tooling.preview.Preview(name = "File Explorer – partial selection, 320 dp", widthDp = 320, heightDp = 560, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun FolderBrowserPartialPreview() = com.pureplay.player.ui.theme.PurePlayTheme {
    val s = RahmanBrowserPreviewState
    FolderBrowserScreen(s.copy(selected = s.folders.take(2).associate { it.node.uri to com.pureplay.player.domain.playlist.BrowserSelection(it.node, it.path) }), FolderBrowserActions())
}
