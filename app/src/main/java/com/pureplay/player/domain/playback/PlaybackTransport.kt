package com.pureplay.player.domain.playback

import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.model.TransportKind
import kotlinx.coroutines.flow.Flow

sealed interface TransportEvent {
    data class Status(val status: PlaybackStatus) : TransportEvent
    data class Position(val positionMs: Long, val durationMs: Long?) : TransportEvent
    /** The current track reached its natural end. */
    data object Completed : TransportEvent
    data class Error(val message: String) : TransportEvent
}

/** Facts about how a track is delivered, shown in the audio information dialog. */
data class DeliveryInfo(
    val transport: TransportKind,
    val servedMimeType: String?,
    val transcoded: Boolean = false,
    val formatVerifiedByReceiver: Boolean? = null,
    val note: String? = null,
)

class UnsupportedFormatException(message: String) : Exception(message)

/** Common interface for local and remote playback. Exactly one transport is active at a time. */
interface PlaybackTransport {
    val kind: TransportKind
    val canSeek: Boolean
    val events: Flow<TransportEvent>

    /** Loads [track]. Throws [UnsupportedFormatException] rather than transcoding. */
    suspend fun load(track: Track, startPositionMs: Long, playWhenReady: Boolean): DeliveryInfo
    suspend fun play()
    suspend fun pause()
    suspend fun stop()
    suspend fun seekTo(positionMs: Long)
    suspend fun release()
}
