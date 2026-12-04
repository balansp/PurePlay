package com.pureplay.player.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.ReceiverState
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.soundmode.SoundMode
import com.pureplay.player.domain.playback.ControllerState
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.playlist.PlaylistRows
import com.pureplay.player.service.ReceiverManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PlayerViewModel @Inject constructor(
    val controller: PlaybackController,
    val receivers: ReceiverManager,
) : ViewModel() {

    // Rows are rebuilt only when the queue changes, not on every position tick.
    private val rows = controller.state.map { it.queue }.distinctUntilChanged().map { PlaylistRows.build(it) }

    val uiState: StateFlow<PlayerUiState> = combine(controller.state, receivers.state, rows) { c, r, rows ->
        toUi(c, r, rows)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    val controllerState: StateFlow<ControllerState> get() = controller.state
    val messages get() = controller.messages

    private val volumeKeyToken = MutableStateFlow(0L)

    /** Overlay data: receiver-confirmed volume and effective ceiling from ReceiverManager.state. */
    val volumeOverlay: StateFlow<VolumeOverlayState> = combine(receivers.state, volumeKeyToken) { r, token ->
        VolumeOverlayState(
            token = token,
            active = r.connection == ConnectionState.CONNECTED,
            volume = r.volume?.absolute,
            ceiling = r.volumeCeiling,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VolumeOverlayState())

    /**
     * Hardware volume key while a receiver session is active. Shows the overlay immediately (with the
     * last confirmed value) and performs exactly one guarded step; the overlay updates when the
     * receiver confirms. Returns a refusal/failure reason worth surfacing, if any.
     */
    suspend fun onVolumeKey(up: Boolean): String? {
        volumeKeyToken.value += 1
        return receivers.volumeStep(up)
    }

    val actions = PlayerActions(
        onPlayPause = { launch { controller.togglePlayPause() } },
        onNext = { launch { controller.next() } },
        onPrevious = { launch { controller.previous() } },
        onShuffle = { launch { controller.cycleShuffle() } },
        onRepeat = { launch { controller.cycleRepeat() } },
        onSeek = { ms -> launch { controller.seekTo(ms) } },
        onTrackClick = { id -> launch { controller.playTrack(id) } },
        onRemoveTrack = { id -> launch { controller.removeTrack(id) } },
        onPreviousFolder = { launch { controller.previousFolder() } },
        onNextFolder = { launch { controller.nextFolder() } },
    )

    /** Explicit user choice; [onConfirmed] runs only after the receiver reports the new mode. */
    fun selectSoundMode(mode: SoundMode, onConfirmed: () -> Unit) = launch {
        if (receivers.selectSoundMode(mode) == null) onConfirmed()
    }

    /** Read-only MS? when the selector opens. */
    fun refreshSoundMode() = launch { receivers.refreshSoundMode() }

    private fun launch(block: suspend () -> Unit) { viewModelScope.launch { block() } }

    companion object {
        fun toUi(c: ControllerState, r: ReceiverState, rows: List<com.pureplay.player.domain.playlist.PlaylistRow>): PlayerUiState {
            val pb = c.playback
            val outputName = when (r.connection) {
                ConnectionState.CONNECTED, ConnectionState.CONNECTING -> r.device?.displayName ?: "Receiver"
                else -> "This phone"
            }
            return PlayerUiState(
                track = pb.currentTrack,
                isPlaying = pb.isPlaying,
                isBuffering = pb.status == PlaybackStatus.BUFFERING,
                positionMs = pb.positionMs,
                durationMs = pb.durationMs.takeIf { it > 0 } ?: pb.currentTrack?.durationMs ?: 0,
                canSeek = pb.canSeek,
                shuffle = c.shuffle,
                repeat = c.repeat,
                outputName = outputName,
                connection = r.connection,
                rows = rows,
                errorMessage = pb.errorMessage.takeIf { pb.status == PlaybackStatus.ERROR },
                canPreviousFolder = c.canPreviousFolder,
                canNextFolder = c.canNextFolder,
                // Receiver processing only means something while the receiver is the output.
                soundMode = r.soundMode.takeIf { r.connection == ConnectionState.CONNECTED && pb.transport != TransportKind.LOCAL },
            )
        }
    }
}
