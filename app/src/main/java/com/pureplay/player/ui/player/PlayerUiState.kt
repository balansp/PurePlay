package com.pureplay.player.ui.player

import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playlist.PlaylistRow

/** Immutable state rendered by [PlayerScreen]. */
data class PlayerUiState(
    val track: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val canSeek: Boolean = true,
    val shuffle: ShuffleMode = ShuffleMode.SHUFFLE_OFF,
    val repeat: RepeatMode = RepeatMode.OFF,
    val outputName: String = "This phone",
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val rows: List<PlaylistRow> = emptyList(),
    val errorMessage: String? = null,
    val canPreviousFolder: Boolean = false,
    val canNextFolder: Boolean = false,
)

/** All user intents from the main player. */
data class PlayerActions(
    val onFolders: () -> Unit = {},
    val onDevices: () -> Unit = {},
    val onPlayPause: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onPrevious: () -> Unit = {},
    val onShuffle: () -> Unit = {},
    val onRepeat: () -> Unit = {},
    val onSeek: (Long) -> Unit = {},
    val onTrackClick: (String) -> Unit = {},
    val onRemoveTrack: (String) -> Unit = {},
    val onAudioInfo: () -> Unit = {},
    val onPreviousFolder: () -> Unit = {},
    val onNextFolder: () -> Unit = {},
)
