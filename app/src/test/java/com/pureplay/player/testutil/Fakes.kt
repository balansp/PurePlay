package com.pureplay.player.testutil

import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.DeliveryInfo
import com.pureplay.player.domain.playback.PlaybackPersistence
import com.pureplay.player.domain.playback.PlaybackTransport
import com.pureplay.player.domain.playback.SavedSession
import com.pureplay.player.domain.playback.TransportEvent
import com.pureplay.player.domain.playback.UnsupportedFormatException
import kotlinx.coroutines.flow.MutableSharedFlow

class FakeTransport(override val kind: TransportKind = TransportKind.LOCAL, override val canSeek: Boolean = true) : PlaybackTransport {
    val calls = mutableListOf<String>()
    val events_ = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events = events_
    var rejectFormats: Set<String> = emptySet()
    var failSeek = false
    /** When set, seekTo suspends until completed (simulates a slow receiver). */
    var seekGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** When false the transport does not echo the seek target (like a receiver reporting later). */
    var echoSeek = true

    override suspend fun load(track: Track, startPositionMs: Long, playWhenReady: Boolean): DeliveryInfo {
        if (track.format.name in rejectFormats) throw UnsupportedFormatException("${track.format.label} not supported")
        calls += "load:${track.title}@$startPositionMs:${if (playWhenReady) "play" else "pause"}"
        events_.tryEmit(TransportEvent.Status(if (playWhenReady) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED))
        return DeliveryInfo(kind, track.format.mimeType)
    }
    override suspend fun play() { calls += "play"; events_.tryEmit(TransportEvent.Status(PlaybackStatus.PLAYING)) }
    /** Number of upcoming pause() calls that fail (e.g. receiver command refused). */
    var failPauses = 0
    override suspend fun pause() { if (failPauses-- > 0) throw java.io.IOException("Command rate limited"); calls += "pause"; events_.tryEmit(TransportEvent.Status(PlaybackStatus.PAUSED)) }
    override suspend fun stop() { calls += "stop" }
    override suspend fun seekTo(positionMs: Long) {
        seekGate?.await()
        if (failSeek) throw java.io.IOException("timeout")
        calls += "seek:$positionMs"
        if (echoSeek) events_.tryEmit(TransportEvent.Position(positionMs, null))
    }
    override suspend fun release() { calls += "release" }
}

class FakePersistence(
    var queue: List<Track> = emptyList(),
    var session: SavedSession = SavedSession(),
    var completed: List<String> = emptyList(),
) : PlaybackPersistence {
    override suspend fun loadCompleted() = completed
    override suspend fun saveCompleted(ids: List<String>) { completed = ids }
    override suspend fun loadQueue() = queue
    override suspend fun saveQueue(queue: List<Track>) { this.queue = queue }
    override suspend fun loadSession() = session
    override suspend fun saveModes(shuffle: ShuffleMode, repeat: RepeatMode) { session = session.copy(shuffle = shuffle, repeat = repeat) }
    override suspend fun savePosition(trackId: String?, positionMs: Long) { session = session.copy(currentTrackId = trackId, positionMs = positionMs) }
}
