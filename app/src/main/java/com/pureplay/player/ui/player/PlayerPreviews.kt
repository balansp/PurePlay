package com.pureplay.player.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.Alignment
import com.pureplay.player.domain.soundmode.SoundModeStatus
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
    canPreviousFolder = true,
    canNextFolder = false,
    soundMode = SoundModeStatus(raw = "STEREO"),
)

/** Main player beside the open sound-mode selector (as shown over the player). */
@Composable
fun PlayerAndSoundModeSideBySide(state: PlayerUiState = PreviewPlayerState) {
    PurePlayTheme {
        Row(Modifier.background(PureColors.Divider), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.width(390.dp)) {
                PlayerScreen(state, PlayerActions(), artworkContent = { m -> ArtworkPlaceholder(m) })
            }
            Box(Modifier.width(390.dp).fillMaxHeight().background(PureColors.Background), contentAlignment = Alignment.Center) {
                SoundModeSelector(state.soundMode ?: SoundModeStatus(), onSelect = {})
            }
        }
    }
}

@Preview(name = "Player + sound mode selector", widthDp = 782, heightDp = 844, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun PlayerAndSoundModePreview() = PlayerAndSoundModeSideBySide()

@Composable
fun PlayerAndPlaylistSideBySide(state: PlayerUiState = PreviewPlayerState, volumeOverlay: VolumeOverlayState = VolumeOverlayState()) {
    PurePlayTheme {
        Row(Modifier.background(PureColors.Divider), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.width(390.dp)) {
                PlayerScreen(state, PlayerActions(), playlistVisible = false,
                    artworkContent = { m -> ArtworkPlaceholder(m) }, volumeOverlay = volumeOverlay)
            }
            Box(Modifier.width(390.dp)) {
                PlayerScreen(state, PlayerActions(), playlistVisible = true, volumeOverlay = volumeOverlay)
            }
        }
    }
}

@Preview(name = "Volume overlay", widthDp = 120, heightDp = 200, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun VolumeOverlayPreview() = PurePlayTheme { VolumeOverlayContent(volume = 43.5, ceiling = 75.0) }

@Preview(name = "Player + playlist", widthDp = 782, heightDp = 844, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun PlayerAndPlaylistPreview() = PlayerAndPlaylistSideBySide()

@Preview(name = "Empty player", widthDp = 390, heightDp = 844)
@Composable
private fun EmptyPlayerPreview() = PurePlayTheme {
    Box(Modifier.fillMaxSize()) { PlayerScreen(PlayerUiState(), PlayerActions()) }
}
