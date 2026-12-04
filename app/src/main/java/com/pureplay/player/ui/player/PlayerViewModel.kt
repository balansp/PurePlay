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
import com.pureplay.player.domain.playlist.PlaylistSummary
import com.pureplay.player.domain.model.Track
import com.pureplay.player.ui.playlist.ActivePlaylistUiState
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

    val uiState: StateFlow<PlayerUiState> = combine(controller.state, receivers.state) { c, r -> toUi(c, r) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    // Hierarchy rows are rebuilt only when the queue changes; statuses only when history, current,
    // next or play state change — never on position ticks.
    private val rows = controller.state.map { it.queue }.distinctUntilChanged().map { PlaylistRows.build(it) }
    private val playlistStatus = controller.state.map { playlistKey(it) }.distinctUntilChanged()

    /** Active Playlist screen state (derived from the controller's StateFlow; opening it sends nothing). */
    val playlist: StateFlow<ActivePlaylistUiState> = combine(rows, playlistStatus) { r, k -> toPlaylist(r, k) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ActivePlaylistUiState())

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

    /** Everything the playlist rows depend on except the queue itself (no position ticks). */
    data class PlaylistKey(val completed: Set<String>, val current: Track?, val nextId: String?, val isPlaying: Boolean, val queueSize: Int)

    companion object {
        fun playlistKey(c: ControllerState) =
            PlaylistKey(c.completedIds, c.playback.currentTrack, c.nextTrackId, c.playback.isPlaying, c.queue.size)

        fun toPlaylist(rows: List<com.pureplay.player.domain.playlist.PlaylistRow>, k: PlaylistKey) = ActivePlaylistUiState(
            entries = PlaylistRows.withStatus(rows, k.completed, k.current?.id, k.nextId, k.isPlaying),
            summary = PlaylistSummary(k.queueSize, k.completed.size),
            currentTrackId = k.current?.id,
            title = k.current?.title,
            album = k.current?.album,
            isPlaying = k.isPlaying,
        )

        fun toPlaylist(c: ControllerState) = toPlaylist(PlaylistRows.build(c.queue), playlistKey(c))
        fun toUi(c: ControllerState, r: ReceiverState): PlayerUiState {
            val pb = c.playback
            val outputName = when (r.connection) {
                ConnectionState.CONNECTED, ConnectionState.CONNECTING -> r.device?.displayName ?: r.preferredName ?: "Receiver"
                else -> r.preferredName ?: "This Phone"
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
                receiverPreferred = r.preferredName != null,
                connection = r.connection,
                errorMessage = pb.errorMessage.takeIf { pb.status == PlaybackStatus.ERROR },
                canPreviousFolder = c.canPreviousFolder,
                canNextFolder = c.canNextFolder,
                // Receiver processing only means something while the receiver is the output.
                soundMode = r.soundMode.takeIf { r.connection == ConnectionState.CONNECTED && pb.transport != TransportKind.LOCAL },
            )
        }
    }
}
