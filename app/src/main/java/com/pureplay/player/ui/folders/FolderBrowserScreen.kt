package com.pureplay.player.ui.folders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
        if (state.breadcrumb.size > 1) {
            Text(
                state.breadcrumb.joinToString(" / "),
                color = PureColors.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        HorizontalDivider(color = PureColors.Divider)

        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().testTag("browser_list")) {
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
                        counts = null,
                        onClick = { actions.onToggle(entry) },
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
private fun EntryRow(entry: BrowserEntry, isFolder: Boolean, selected: Boolean, counts: FolderCounts?, onClick: () -> Unit, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) PureColors.NowPlaying else PureColors.Background)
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
