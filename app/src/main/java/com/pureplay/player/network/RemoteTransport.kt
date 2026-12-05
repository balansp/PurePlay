package com.pureplay.player.network

import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.DeliveryInfo
import com.pureplay.player.domain.playback.PlaybackTransport
import com.pureplay.player.domain.playback.TransportEvent
import com.pureplay.player.domain.playback.UnsupportedFormatException
import com.pureplay.player.domain.safety.GuardResult
import com.pureplay.player.domain.safety.ReceiverCommand
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import com.pureplay.player.network.dlna.PositionInfo
import com.pureplay.player.network.dlna.ProtocolInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/** Publishes a track on the embedded HTTP server. */
interface MediaUrlPublisher {
    val urlPrefix: String?
    fun publish(track: Track, mimeType: String): String
    /** Artwork URL for the most recently published track, or null when unavailable. */
    fun publishArtwork(track: Track): String? = null
}

/**
 * Remote playback on the receiver. Every command goes through [ReceiverSafetyGuard]. The receiver
 * fetches the original file from the embedded HTTP server and decodes it natively — no
 * transcoding, resampling or Android mixer involvement.
 */
class RemoteTransport(
    private val session: ReceiverSession,
    private val guard: ReceiverSafetyGuard,
    private val publisher: MediaUrlPublisher,
    private val pollIntervalMs: Long = 1_000,
) : PlaybackTransport {
    override val kind: TransportKind get() = session.playbackKind
    override val canSeek: Boolean get() = kind == TransportKind.DLNA

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<TransportEvent> = _events

    private var pollJob: Job? = null
    /** Bumped whenever polling stops; results of polls started before that are stale and dropped. */
    @Volatile private var pollGeneration = 0
    private var pendingHeosLoad: Pair<Track, String>? = null
    @Volatile private var lastPosition: Long = 0
    /**
     * Furthest position reported for the current track. Natural completion is judged on this, not on
     * [lastPosition]: renderers commonly report RelTime/cur_pos 0 once a track has ended, which made
     * every natural end look like an early stop.
     */
    @Volatile private var furthestPosition: Long = 0
    @Volatile private var lastDuration: Long? = null
    @Volatile private var wasPlaying = false
    @Volatile private var userStopped = false

    init {
        scope.launch {
            session.events.collect { e ->
                when (e) {
                    is SessionEvent.HeosEvent -> onHeosEvent(e)
                    SessionEvent.Disconnected -> {
                        stopPolling()
                        _events.emit(TransportEvent.Error("Receiver disconnected"))
                    }
                }
            }
        }
    }

    override suspend fun load(track: Track, startPositionMs: Long, playWhenReady: Boolean): DeliveryInfo {
        val (mime, verified) = negotiateMime(track)
        userStopped = false
        wasPlaying = false
        lastPosition = startPositionMs
        furthestPosition = startPositionMs
        lastDuration = track.durationMs
        val url = publisher.publish(track, mime)
        // DLNA only: HEOS play_stream documents no metadata/artwork parameters.
        val artUrl = if (kind == TransportKind.DLNA) runCatching { publisher.publishArtwork(track) }.getOrNull() else null
        val load = ReceiverCommand.LoadMedia(url, mime, track.title, track.artist, track.album, track.durationMs, artUrl)
        if (kind == TransportKind.HEOS && !playWhenReady) {
            // HEOS play_stream starts playback immediately; defer until the user presses play.
            pendingHeosLoad = track to url
        } else {
            pendingHeosLoad = null
            guard.execute(load).orThrow()
            if (kind == TransportKind.DLNA && playWhenReady) {
                guard.execute(ReceiverCommand.Play).orThrow()
                if (startPositionMs > 0) seekWhenReady(startPositionMs)
            }
            if (playWhenReady) startPolling()
        }
        return DeliveryInfo(
            transport = kind,
            servedMimeType = mime,
            transcoded = false,
            formatVerifiedByReceiver = verified,
            note = when (kind) {
                TransportKind.HEOS -> "HEOS Play URL: seeking is not available; format support is not advertised by the protocol."
                else -> null
            },
        )
    }

    private fun negotiateMime(track: Track): Pair<String, Boolean?> {
        if (kind != TransportKind.DLNA) return track.format.mimeType to null
        val sink = session.sinkMimeTypes ?: return track.format.mimeType to null
        val mime = ProtocolInfo.negotiate(track.format, sink)
            ?: throw UnsupportedFormatException("${session.device.displayName} does not advertise ${track.format.label} support over DLNA. PurePlay does not transcode.")
        return mime to true
    }

    private suspend fun seekWhenReady(positionMs: Long) {
        repeat(10) {
            val state = (guard.execute(ReceiverCommand.QueryTransportState) as? GuardResult.Ok)?.value as? String
            if (state == "PLAYING" || state == "PAUSED_PLAYBACK") {
                guard.execute(ReceiverCommand.Seek(positionMs))
                return
            }
            delay(300)
        }
    }

    override suspend fun play() {
        userStopped = false
        val pending = pendingHeosLoad
        if (pending != null) {
            pendingHeosLoad = null
            val (track, url) = pending
            guard.execute(ReceiverCommand.LoadMedia(url, track.format.mimeType, track.title, track.artist, track.album, track.durationMs)).orThrow()
        } else {
            guard.execute(ReceiverCommand.Play).orThrow()
        }
        _events.tryEmit(TransportEvent.Status(PlaybackStatus.PLAYING))
        startPolling()
    }

    override suspend fun pause() {
        guard.execute(ReceiverCommand.Pause).orThrow()
        wasPlaying = false
        _events.tryEmit(TransportEvent.Status(PlaybackStatus.PAUSED))
        stopPolling()
    }

    override suspend fun stop() {
        userStopped = true
        stopPolling()
        if (guard.isSessionActive && pendingHeosLoad == null) guard.execute(ReceiverCommand.Stop)
        pendingHeosLoad = null
        _events.tryEmit(TransportEvent.Status(PlaybackStatus.STOPPED))
    }

    override suspend fun seekTo(positionMs: Long) {
        if (!canSeek) throw UnsupportedOperationException("Seeking is not supported over HEOS")
        guard.execute(ReceiverCommand.Seek(positionMs)).orThrow()
        lastPosition = positionMs
        furthestPosition = positionMs
        _events.tryEmit(TransportEvent.Position(positionMs, lastDuration))
    }

    override suspend fun release() {
        stopPolling()
        scope.cancel()
    }

    // Light polling only while playing over DLNA; HEOS reports progress via change events.
    private fun startPolling() {
        if (kind != TransportKind.DLNA) return
        pollJob?.cancel()
        val gen = ++pollGeneration
        pollJob = scope.launch {
            while (isActive) {
                delay(pollIntervalMs)
                pollOnce(gen)
            }
        }
    }

    private fun stopPolling() { pollGeneration++; pollJob?.cancel(); pollJob = null }

    private suspend fun pollOnce(gen: Int) {
        // A query in flight when the user paused/stopped must not report the old PLAYING state.
        (guard.execute(ReceiverCommand.QueryPosition) as? GuardResult.Ok)?.value?.takeIf { gen == pollGeneration }?.let { v ->
            val p = v as? PositionInfo ?: return@let
            p.relTimeMs?.let { lastPosition = it; furthestPosition = maxOf(furthestPosition, it) }
            p.durationMs?.takeIf { it > 0 }?.let { lastDuration = it }
            _events.emit(TransportEvent.Position(lastPosition, lastDuration))
        }
        val state = (guard.execute(ReceiverCommand.QueryTransportState) as? GuardResult.Ok)?.value as? String ?: return
        if (gen != pollGeneration) return
        when (state) {
            "PLAYING" -> { wasPlaying = true; _events.emit(TransportEvent.Status(PlaybackStatus.PLAYING)) }
            "TRANSITIONING" -> _events.emit(TransportEvent.Status(PlaybackStatus.BUFFERING))
            "PAUSED_PLAYBACK" -> _events.emit(TransportEvent.Status(PlaybackStatus.PAUSED))
            "STOPPED", "NO_MEDIA_PRESENT" -> if (wasPlaying && !userStopped) onEnded()
        }
    }

    private suspend fun onEnded() {
        wasPlaying = false
        stopPolling()
        val d = lastDuration
        if (d == null || furthestPosition >= d - END_TOLERANCE_MS) _events.emit(TransportEvent.Completed)
        else _events.emit(TransportEvent.Status(PlaybackStatus.STOPPED))
    }

    private suspend fun onHeosEvent(e: SessionEvent.HeosEvent) {
        val m = e.message
        if (session.heosPid != null && m.attributes["pid"] != session.heosPid) return
        when (m.command) {
            "event/player_now_playing_progress" -> {
                m.attributes["cur_pos"]?.toLongOrNull()?.let { lastPosition = it; furthestPosition = maxOf(furthestPosition, it) }
                m.attributes["duration"]?.toLongOrNull()?.takeIf { it > 0 }?.let { lastDuration = it }
                if (kind == TransportKind.HEOS) _events.emit(TransportEvent.Position(lastPosition, lastDuration))
            }
            "event/player_state_changed" -> if (kind == TransportKind.HEOS) {
                when (m.attributes["state"]) {
                    "play" -> { wasPlaying = true; _events.emit(TransportEvent.Status(PlaybackStatus.PLAYING)) }
                    "pause" -> _events.emit(TransportEvent.Status(PlaybackStatus.PAUSED))
                    "stop" -> if (wasPlaying && !userStopped) onEnded()
                }
            }
            "event/player_playback_error" -> _events.emit(TransportEvent.Error("Receiver: ${m.attributes["error"] ?: "playback error"}"))
        }
    }

    private fun GuardResult<Any?>.orThrow(): Any? = when (this) {
        is GuardResult.Ok -> value
        is GuardResult.Rejected -> throw IOException("Blocked by safety guard: $reason")
        is GuardResult.Failed -> throw IOException(reason)
    }

    companion object {
        private const val END_TOLERANCE_MS = 5_000L
    }
}
