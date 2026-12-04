package com.pureplay.player.ui.playlist

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureplay.player.domain.playlist.PlaylistRow
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PureIcons

/**
 * Hierarchical active playlist shown in place of the artwork. A downward drag that starts while
 * the list is scrolled to the top dismisses it (nested scroll, so normal scrolling is unaffected).
 */
@Composable
fun PlaylistView(
    rows: List<PlaylistRow>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onTrackClick: (String) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val dismiss by rememberUpdatedState(onDismiss)
    val threshold = with(LocalDensity.current) { 80.dp.toPx() }

    LaunchedEffect(Unit) {
        val idx = rows.indexOfFirst { it is PlaylistRow.TrackRow && it.track.id == currentTrackId }
        if (idx > 0) listState.scrollToItem((idx - 3).coerceAtLeast(0))
    }

    val connection = remember {
        object : NestedScrollConnection {
            var pull = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0 && !listState.canScrollBackward) {
                    pull += available.y
                    if (pull > threshold) { pull = 0f; dismiss() }
                    return Offset(0f, available.y)
                }
                if (available.y <= 0) pull = 0f
                return Offset.Zero
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                pull = 0f
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }

    if (rows.isEmpty()) {
        Box(modifier.semantics { customActions = listOf(CustomAccessibilityAction("Hide playlist") { dismiss(); true }) }
            .nestedScroll(connection), contentAlignment = Alignment.Center) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                item {
                    Text("Playlist is empty", color = PureColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().padding(24.dp))
                }
            }
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .nestedScroll(connection)
            .semantics { customActions = listOf(CustomAccessibilityAction("Hide playlist") { dismiss(); true }) },
    ) {
        items(rows, key = { it.key }, contentType = { it::class }) { row ->
            when (row) {
                is PlaylistRow.FolderHeader -> FolderHeaderRow(row)
                is PlaylistRow.TrackRow -> TrackRowItem(
                    row = row,
                    isCurrent = row.track.id == currentTrackId,
                    isPlaying = isPlaying,
                    onClick = { onTrackClick(row.track.id) },
                    onRemove = { onRemoveTrack(row.track.id) },
                )
            }
        }
    }
}

@Composable
private fun FolderHeaderRow(row: PlaylistRow.FolderHeader) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp)
            .height(40.dp)
            .background(PureColors.Surface)
            .padding(start = 8.dp + (row.depth * 14).dp, end = 8.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PureIcons.Folder, contentDescription = null, tint = PureColors.TextPrimary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(row.name, color = PureColors.TextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRowItem(row: PlaylistRow.TrackRow, isCurrent: Boolean, isPlaying: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(if (isCurrent) PureColors.NowPlaying else PureColors.Background)
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }, onLongClickLabel = "Track options")
                .padding(start = 10.dp + (row.depth * 14).dp, end = 10.dp)
                .testTag("track:${row.track.id}")
                .semantics(mergeDescendants = true) {
                    selected = isCurrent
                    customActions = listOf(CustomAccessibilityAction("Remove from playlist") { onRemove(); true })
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(PureIcons.MusicNote, contentDescription = null, tint = if (isCurrent) PureColors.TextPrimary else PureColors.TextSecondary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                row.track.title,
                color = PureColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isCurrent) {
                Icon(
                    PureIcons.Waveform,
                    contentDescription = if (isPlaying) "Now playing" else "Current track",
                    tint = if (isPlaying) PureColors.Active else PureColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = PureColors.Surface) {
            DropdownMenuItem(
                text = { Text("Remove from playlist", color = PureColors.TextPrimary) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}
