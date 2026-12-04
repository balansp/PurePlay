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
import com.pureplay.player.domain.playlist.PlaylistSummary
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.ui.playlist.ActivePlaylistActions
import com.pureplay.player.ui.playlist.ActivePlaylistScreen
import com.pureplay.player.ui.playlist.ActivePlaylistUiState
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

private fun sample(title: String) = SampleLibrary.tracks.first { it.title == title }.id

/**
 * Active Playlist sample built through the same code path as the app. Shuffle off: Roja and Bombay
 * completed, Pachai Nirame playing, Snehithane next, Yaro Yarodi upcoming.
 */
fun previewPlaylistState(
    completed: List<String> = listOf("Chinna Chinna Aasai", "Kadhal Rojave", "Pudhu Vellai Mazhai", "Kannalane", "Uyire Uyire", "Andha Arabic Kadaloram"),
    current: String = "Pachai Nirame",
    next: String? = "Snehithane",
    isPlaying: Boolean = true,
): ActivePlaylistUiState {
    val done = completed.map(::sample).toSet()
    val track = SampleLibrary.tracks.first { it.title == current }
    return ActivePlaylistUiState(
        entries = PlaylistRows.withStatus(PlaylistRows.build(SampleLibrary.tracks), done, track.id, next?.let(::sample), isPlaying),
        summary = PlaylistSummary(SampleLibrary.tracks.size, done.size),
        currentTrackId = track.id,
        title = track.title,
        album = track.album,
        isPlaying = isPlaying,
    )
}

/**
 * Shuffle All Songs example: completion is non-sequential and "Next" points to the engine's actual
 * next track (Kadhal Rojave), not the row below the current one.
 */
val PreviewShuffledPlaylistState: ActivePlaylistUiState = previewPlaylistState(
    completed = listOf("Uyire Uyire", "Yaro Yarodi", "Chinna Chinna Aasai", "Andha Arabic Kadaloram"),
    current = "Snehithane",
    next = "Kadhal Rojave",
)

@Composable
fun PlayerAndPlaylistSideBySide(
    state: PlayerUiState = PreviewPlayerState,
    playlist: ActivePlaylistUiState = previewPlaylistState(),
    volumeOverlay: VolumeOverlayState = VolumeOverlayState(),
) {
    PurePlayTheme {
        Row(Modifier.background(PureColors.Divider), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.width(390.dp)) {
                PlayerScreen(state, PlayerActions(), artworkContent = { m -> ArtworkPlaceholder(m) }, volumeOverlay = volumeOverlay)
            }
            Box(Modifier.width(390.dp)) {
                ActivePlaylistScreen(playlist, ActivePlaylistActions(), volumeOverlay = volumeOverlay)
            }
        }
    }
}

@Preview(name = "Player + Active Playlist (shuffled)", widthDp = 782, heightDp = 844, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun PlayerAndShuffledPlaylistPreview() = PlayerAndPlaylistSideBySide(
    state = PreviewPlayerState.copy(track = SampleLibrary.tracks.first { it.title == "Snehithane" }, shuffle = ShuffleMode.SHUFFLE_ALL_SONGS),
    playlist = PreviewShuffledPlaylistState,
)

@Preview(name = "Volume overlay", widthDp = 120, heightDp = 200, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun VolumeOverlayPreview() = PurePlayTheme { VolumeOverlayContent(volume = 43.5, ceiling = 75.0) }

@Preview(name = "Player + Active Playlist", widthDp = 782, heightDp = 844, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun PlayerAndPlaylistPreview() = PlayerAndPlaylistSideBySide()

@Preview(name = "Empty player", widthDp = 390, heightDp = 844)
@Composable
private fun EmptyPlayerPreview() = PurePlayTheme {
    Box(Modifier.fillMaxSize()) { PlayerScreen(PlayerUiState(), PlayerActions()) }
}

@Preview(name = "Player · small 360×640", widthDp = 360, heightDp = 640, showBackground = true, backgroundColor = 0xFF101010)
@Preview(name = "Player · tall 412×915", widthDp = 412, heightDp = 915, showBackground = true, backgroundColor = 0xFF101010)
@Preview(name = "Player · local playback", widthDp = 390, heightDp = 844, showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun PlayerSizesPreview() = PurePlayTheme {
    PlayerScreen(PreviewPlayerState, PlayerActions(), artworkContent = { m -> ArtworkPlaceholder(m) })
}
