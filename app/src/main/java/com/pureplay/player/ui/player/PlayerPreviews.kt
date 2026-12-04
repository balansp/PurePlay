package com.pureplay.player.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.playlist.PlaylistRows
import com.pureplay.player.ui.components.SampleLibrary
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PurePlayTheme

val PreviewPlayerState = PlayerUiState(
    track = SampleLibrary.pachaiNirame,
    isPlaying = true,
    positionMs = 90_000,
    durationMs = 360_000,
    outputName = "Denon AVR-X1800H",
    connection = ConnectionState.CONNECTED,
    rows = PlaylistRows.build(SampleLibrary.tracks),
)

@Composable
fun PlayerAndPlaylistSideBySide(state: PlayerUiState = PreviewPlayerState) {
    PurePlayTheme {
        Row(Modifier.background(PureColors.Divider), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.width(390.dp)) {
                PlayerScreen(state, PlayerActions(), playlistVisible = false, onPlaylistVisibleChange = {},
                    artworkContent = { m -> ArtworkPlaceholder(m) })
            }
            Box(Modifier.width(390.dp)) {
                PlayerScreen(state, PlayerActions(), playlistVisible = true, onPlaylistVisibleChange = {})
            }
        }
    }
}

@Preview(name = "Player + playlist", widthDp = 782, heightDp = 844, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun PlayerAndPlaylistPreview() = PlayerAndPlaylistSideBySide()

@Preview(name = "Empty player", widthDp = 390, heightDp = 844)
@Composable
private fun EmptyPlayerPreview() = PurePlayTheme {
    Box(Modifier.fillMaxSize()) { PlayerScreen(PlayerUiState(), PlayerActions(), false, {}) }
}
