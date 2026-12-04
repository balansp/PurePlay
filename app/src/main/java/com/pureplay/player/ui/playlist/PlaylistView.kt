package com.pureplay.player.ui.playlist

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureplay.player.domain.playlist.PlaylistEntry
import com.pureplay.player.domain.playlist.PlaylistSummary
import com.pureplay.player.domain.playlist.SongStatus
import com.pureplay.player.ui.player.VolumeOverlay
import com.pureplay.player.ui.player.VolumeOverlayState
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PureIcons

/** Immutable state of the Active Playlist screen. Rows keep the visible hierarchy regardless of shuffle. */
data class ActivePlaylistUiState(
    val entries: List<PlaylistEntry> = emptyList(),
    val summary: PlaylistSummary = PlaylistSummary(0, 0),
    val currentTrackId: String? = null,
    val title: String? = null,
    val album: String? = null,
    val isPlaying: Boolean = false,
)

data class ActivePlaylistActions(
    val onBack: () -> Unit = {},
    val onTrackClick: (String) -> Unit = {},
    val onRemoveTrack: (String) -> Unit = {},
    val onPlayPause: () -> Unit = {},
    val onNext: () -> Unit = {},
)

object PlaylistTags {
    const val SCREEN = "active_playlist"
    const val LIST = "playlist"
    const val SUMMARY = "playlist_summary"
    const val BACK = "playlist_back"
    const val MINI_INFO = "mini_info"
    const val MINI_PLAY_PAUSE = "mini_play_pause"
    const val MINI_NEXT = "mini_next"
    fun song(id: String) = "track:$id"
    fun folderDone(key: String) = "folder_done:$key"
}

fun PlaylistSummary.text(): String =
    "$songs song${if (songs == 1) "" else "s"} · $played played · $remaining remaining"

/** Full-screen Active Playlist with a fixed mini-player. Opening it sends no receiver commands. */
@Composable
fun ActivePlaylistScreen(
    state: ActivePlaylistUiState,
    actions: ActivePlaylistActions,
    modifier: Modifier = Modifier,
    volumeOverlay: VolumeOverlayState = VolumeOverlayState(),
    listState: LazyListState = rememberLazyListState(),
) {
    Column(modifier.fillMaxSize().background(PureColors.Background).safeDrawingPadding().testTag(PlaylistTags.SCREEN)) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions.onBack, modifier = Modifier.testTag(PlaylistTags.BACK)) {
                Icon(PureIcons.Back, contentDescription = "Back to player", tint = PureColors.Active, modifier = Modifier.size(24.dp))
            }
            Text("Playlist", fontSize = 20.sp, color = PureColors.TextPrimary, modifier = Modifier.semantics { heading() })
        }
        Text(
            state.summary.text(),
            fontSize = 13.sp, color = PureColors.TextSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).testTag(PlaylistTags.SUMMARY),
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            PlaylistList(state, actions, listState, Modifier.fillMaxSize())
            VolumeOverlay(volumeOverlay, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
        MiniPlayer(state, actions)
    }
}

@Composable
private fun PlaylistList(state: ActivePlaylistUiState, actions: ActivePlaylistActions, listState: LazyListState, modifier: Modifier) {
    // Scroll to the current song once, when it is first known (state may arrive after the first frame).
    var scrolled by rememberSaveable { mutableStateOf(false) }
    val currentIndex = state.entries.indexOfFirst { it is PlaylistEntry.Song && it.trackId == state.currentTrackId }
    LaunchedEffect(currentIndex) {
        if (!scrolled && currentIndex >= 0) {
            listState.scrollToItem((currentIndex - 3).coerceAtLeast(0))
            scrolled = true
        }
    }
    if (state.entries.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("Playlist is empty", color = PureColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(24.dp))
        }
        return
    }
    LazyColumn(state = listState, modifier = modifier.testTag(PlaylistTags.LIST)) {
        items(state.entries, key = { it.key }, contentType = { it::class }) { entry ->
            when (entry) {
                is PlaylistEntry.Folder -> FolderRow(entry)
                is PlaylistEntry.Song -> SongRow(entry, actions.onTrackClick, actions.onRemoveTrack)
            }
        }
    }
}

@Composable
private fun FolderRow(entry: PlaylistEntry.Folder) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp)
            .height(36.dp)
            .background(PureColors.Surface)
            .padding(start = 12.dp + (entry.depth * 14).dp, end = 12.dp)
            .semantics(mergeDescendants = true) {
                heading()
                if (entry.completed) stateDescription = "Completed"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PureIcons.Folder, contentDescription = null, tint = PureColors.TextPrimary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(entry.name, color = PureColors.TextPrimary, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (entry.completed) {
            Spacer(Modifier.width(6.dp))
            Icon(PureIcons.Check, contentDescription = null, tint = PureColors.Disabled, modifier = Modifier.size(14.dp).testTag(PlaylistTags.folderDone(entry.key)))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongRow(entry: PlaylistEntry.Song, onClick: (String) -> Unit, onRemove: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val status = entry.status
    val current = status == SongStatus.PLAYING || status == SongStatus.PAUSED
    val played = status == SongStatus.PLAYED
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(if (current) PureColors.NowPlaying else PureColors.Background)
                .combinedClickable(onClick = { onClick(entry.trackId) }, onLongClick = { menu = true }, onLongClickLabel = "Remove from playlist")
                .padding(start = 14.dp + (entry.depth * 14).dp, end = 14.dp)
                .testTag(PlaylistTags.song(entry.trackId))
                .semantics(mergeDescendants = true) {
                    selected = current
                    stateDescription = when (status) {
                        SongStatus.PLAYED -> "Played"
                        SongStatus.PLAYING -> "Now playing"
                        SongStatus.PAUSED -> "Paused"
                        SongStatus.NEXT -> "Next"
                        SongStatus.UPCOMING -> "Upcoming"
                    }
                    customActions = listOf(CustomAccessibilityAction("Remove from playlist") { onRemove(entry.trackId); true })
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(PureIcons.MusicNote, contentDescription = null, tint = if (played) PureColors.Disabled else PureColors.TextPrimary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                entry.title,
                color = if (played) PureColors.Disabled else PureColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when (status) {
                SongStatus.PLAYED -> Icon(PureIcons.Check, contentDescription = null, tint = PureColors.Disabled, modifier = Modifier.size(14.dp))
                SongStatus.PLAYING -> Icon(PureIcons.Waveform, contentDescription = null, tint = PureColors.Active, modifier = Modifier.size(18.dp))
                SongStatus.PAUSED -> Icon(PureIcons.Pause, contentDescription = null, tint = PureColors.TextSecondary, modifier = Modifier.size(14.dp))
                SongStatus.NEXT -> Text("Next", fontSize = 12.sp, color = PureColors.TextSecondary)
                SongStatus.UPCOMING -> Unit
            }
        }
        // Minimal confirmation: the long-press menu has one explicit action. Only the queue entry is removed.
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = PureColors.Surface) {
            DropdownMenuItem(
                text = { Text("Remove from playlist", color = PureColors.TextPrimary) },
                onClick = { menu = false; onRemove(entry.trackId) },
            )
        }
    }
}

@Composable
private fun MiniPlayer(state: ActivePlaylistUiState, actions: ActivePlaylistActions) {
    val hasTrack = state.title != null
    Column(Modifier.fillMaxWidth().background(PureColors.MiniPlayer)) {
        HorizontalDivider(thickness = 1.dp, color = PureColors.Divider)
        Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .clickable(onClickLabel = "Open player", onClick = actions.onBack)
                    .testTag(PlaylistTags.MINI_INFO)
                    .padding(vertical = 8.dp),
            ) {
                Text(state.title ?: "No track", fontSize = 15.sp, color = PureColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                state.album?.let { Text(it, fontSize = 13.sp, color = PureColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            IconButton(onClick = actions.onPlayPause, enabled = hasTrack, modifier = Modifier.testTag(PlaylistTags.MINI_PLAY_PAUSE)) {
                Icon(
                    if (state.isPlaying) PureIcons.Pause else PureIcons.Play,
                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                    tint = if (hasTrack) PureColors.Active else PureColors.Disabled,
                    modifier = Modifier.size(26.dp),
                )
            }
            IconButton(onClick = actions.onNext, enabled = hasTrack, modifier = Modifier.testTag(PlaylistTags.MINI_NEXT)) {
                Icon(PureIcons.Next, contentDescription = "Next track", tint = if (hasTrack) PureColors.Active else PureColors.Disabled, modifier = Modifier.size(24.dp))
            }
        }
    }
}
