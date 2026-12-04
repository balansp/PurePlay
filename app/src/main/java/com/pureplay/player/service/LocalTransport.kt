package com.pureplay.player.service

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.DeliveryInfo
import com.pureplay.player.domain.playback.PlaybackTransport
import com.pureplay.player.domain.playback.TransportEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Local playback on the phone via Media3 ExoPlayer. This path decodes on Android and goes through
 * the system mixer, so it is never presented as bit-perfect.
 */
class LocalTransport(private val context: Context) : PlaybackTransport {
    override val kind = TransportKind.LOCAL
    override val canSeek = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<TransportEvent> = _events

    private var player: ExoPlayer? = null
    private var ticker: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            emitStatus()
            if (isPlaying) startTicker() else { ticker?.cancel(); emitPosition() }
        }
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) _events.tryEmit(TransportEvent.Completed) else emitStatus()
        }
        override fun onPlayerError(error: PlaybackException) {
            _events.tryEmit(TransportEvent.Error("Local playback error: ${error.errorCodeName}"))
        }
    }

    private fun ensurePlayer(): ExoPlayer = player ?: ExoPlayer.Builder(context)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()
        .also { it.addListener(listener); player = it }

    private fun emitStatus() {
        val p = player ?: return
        val status = when {
            p.isPlaying -> PlaybackStatus.PLAYING
            p.playbackState == Player.STATE_BUFFERING && p.playWhenReady -> PlaybackStatus.BUFFERING
            p.playbackState == Player.STATE_IDLE -> PlaybackStatus.STOPPED
            else -> PlaybackStatus.PAUSED
        }
        _events.tryEmit(TransportEvent.Status(status))
    }

    private fun emitPosition() {
        val p = player ?: return
        _events.tryEmit(TransportEvent.Position(p.currentPosition, p.duration.takeIf { it != C.TIME_UNSET }))
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch { while (isActive) { emitPosition(); delay(500) } }
    }

    override suspend fun load(track: Track, startPositionMs: Long, playWhenReady: Boolean): DeliveryInfo = withContext(Dispatchers.Main) {
        val p = ensurePlayer()
        p.setMediaItem(MediaItem.fromUri(Uri.parse(track.uri)), startPositionMs)
        p.playWhenReady = playWhenReady
        p.prepare()
        DeliveryInfo(
            transport = kind,
            servedMimeType = null,
            transcoded = false,
            note = "Decoded on the phone. Android's audio mixer may resample; not bit-perfect.",
        )
    }

    override suspend fun play() = withContext(Dispatchers.Main) { player?.play(); Unit }
    override suspend fun pause() = withContext(Dispatchers.Main) { player?.pause(); Unit }
    override suspend fun stop() = withContext(Dispatchers.Main) { player?.stop(); Unit }
    override suspend fun seekTo(positionMs: Long) = withContext(Dispatchers.Main) { player?.seekTo(positionMs); emitPosition() }

    override suspend fun release() = withContext(Dispatchers.Main) {
        ticker?.cancel()
        player?.removeListener(listener)
        player?.release()
        player = null
    }
}
