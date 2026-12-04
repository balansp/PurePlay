package com.pureplay.player.service

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.playback.ControllerState
import com.pureplay.player.domain.playback.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Media3 facade over [PlaybackController] for MediaSession, notification and lock screen.
 *
 * When a receiver session is active the player reports PLAYBACK_TYPE_REMOTE with relative-only
 * volume, so hardware volume keys (including on the lock screen) arrive as increase/decrease
 * requests and are routed to [ReceiverManager.volumeStep] → ReceiverSafetyGuard.
 */
@UnstableApi
class SessionPlayer(
    private val controller: PlaybackController,
    private val receivers: ReceiverManager,
    private val artwork: (String) -> ByteArray?,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var artworkFor: String? = null
    private var artworkBytes: ByteArray? = null

    init {
        scope.launch { controller.state.collect { onControllerState(it) } }
        scope.launch { receivers.state.collect { invalidateState() } }
    }

    private fun onControllerState(s: ControllerState) {
        val id = s.playback.currentTrack?.id
        if (id != artworkFor) {
            artworkFor = id
            artworkBytes = null
            val uri = s.playback.currentTrack?.uri
            if (uri != null) scope.launch(Dispatchers.IO) {
                val bytes = artwork(uri)
                launch(Dispatchers.Main) { if (artworkFor == id) { artworkBytes = bytes; invalidateState() } }
            }
        }
        invalidateState()
    }

    override fun getState(): State {
        val s = controller.state.value
        val pb = s.playback
        val track = pb.currentTrack
        val remote = receivers.isRemoteActive
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE, Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_RELEASE,
        ).apply {
            if (pb.canSeek) add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            if (remote) addAll(Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
        }.build()

        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(pb.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setShuffleModeEnabled(s.shuffle != ShuffleMode.SHUFFLE_OFF)
            .setRepeatMode(when (s.repeat) { RepeatMode.OFF -> Player.REPEAT_MODE_OFF; RepeatMode.ALL -> Player.REPEAT_MODE_ALL; RepeatMode.ONE -> Player.REPEAT_MODE_ONE })

        if (remote) {
            val vol = receivers.state.value.volume
            builder.setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(196).build())
                .setDeviceVolume(((vol?.absolute ?: 0.0) * 2).toInt())
        } else {
            builder.setDeviceInfo(DeviceInfo.UNKNOWN)
        }

        if (track == null) {
            return builder.setPlaybackState(Player.STATE_IDLE).setPlaylist(emptyList()).build()
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .apply { artworkBytes?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        val item = MediaItemData.Builder(track.id)
            .setMediaItem(MediaItem.Builder().setMediaId(track.id).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .setDurationUs(if (pb.durationMs > 0) pb.durationMs * 1000 else C.TIME_UNSET)
            .setIsSeekable(pb.canSeek)
            .build()
        val state = when (pb.status) {
            PlaybackStatus.BUFFERING -> Player.STATE_BUFFERING
            PlaybackStatus.IDLE -> Player.STATE_IDLE
            else -> Player.STATE_READY
        }
        return builder
            .setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(pb.positionMs)
            .setPlaybackState(state)
            .build()
    }

    private fun launchVoid(block: suspend () -> Unit): ListenableFuture<*> {
        scope.launch { block() }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = launchVoid {
        if (playWhenReady) controller.play() else controller.pause()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop() = launchVoid { controller.pause() }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = launchVoid {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> controller.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> controller.previous()
            else -> if (positionMs != C.TIME_UNSET) controller.seekTo(positionMs)
        }
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean) = launchVoid { controller.cycleShuffle() }
    override fun handleSetRepeatMode(repeatMode: Int) = launchVoid { controller.cycleRepeat() }

    override fun handleIncreaseDeviceVolume(flags: Int) = launchVoid { receivers.volumeStep(up = true) }
    override fun handleDecreaseDeviceVolume(flags: Int) = launchVoid { receivers.volumeStep(up = false) }

    override fun handleRelease(): ListenableFuture<*> {
        scope.cancel()
        return Futures.immediateVoidFuture()
    }
}
