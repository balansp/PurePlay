package com.pureplay.player.ui.player

import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.soundmode.SoundModeStatus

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
    val outputName: String = "This Phone",
    /** The user prefers a receiver (it may be connecting or unavailable). */
    val receiverPreferred: Boolean = false,
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val errorMessage: String? = null,
    val canPreviousFolder: Boolean = false,
    val canNextFolder: Boolean = false,
    /** Receiver sound mode; null hides the row (local playback, no receiver or no Denon control channel). */
    val soundMode: SoundModeStatus? = null,
)

/** All user intents from the main player. */
data class PlayerActions(
    val onFolders: () -> Unit = {},
    val onPlaylist: () -> Unit = {},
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
    val onSoundMode: () -> Unit = {},
)
