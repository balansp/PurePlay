package com.pureplay.player.domain.playback

import com.pureplay.player.domain.model.PlaybackState
import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playlist.SelectionResolver
import com.pureplay.player.domain.shuffle.SequenceItem
import com.pureplay.player.domain.shuffle.ShuffleEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Persistence needed by the controller (Room + DataStore in the app, fakes in tests). */
interface PlaybackPersistence {
    suspend fun loadQueue(): List<Track>
    suspend fun saveQueue(queue: List<Track>)
    suspend fun loadSession(): SavedSession
    suspend fun saveModes(shuffle: ShuffleMode, repeat: RepeatMode)
    suspend fun savePosition(trackId: String?, positionMs: Long)
    /** Track ids that completed in the active playback cycle. */
    suspend fun loadCompleted(): List<String>
    suspend fun saveCompleted(ids: List<String>)
}

data class SavedSession(
    val shuffle: ShuffleMode = ShuffleMode.SHUFFLE_OFF,
    val repeat: RepeatMode = RepeatMode.OFF,
    val currentTrackId: String? = null,
    val positionMs: Long = 0,
)

data class ControllerState(
    val queue: List<Track> = emptyList(),
    val playback: PlaybackState = PlaybackState(),
    val shuffle: ShuffleMode = ShuffleMode.SHUFFLE_OFF,
    val repeat: RepeatMode = RepeatMode.OFF,
    val delivery: DeliveryInfo? = null,
    val canPreviousFolder: Boolean = false,
    val canNextFolder: Boolean = false,
    /** Tracks that played to the end in the current cycle (never skipped/failed ones). */
    val completedIds: Set<String> = emptySet(),
    /** What automatic advance will play next (current track under Repeat ONE); null when playback ends. */
    val nextTrackId: String? = null,
)

/**
 * Single authoritative playback state. All UI, MediaSession and hardware-button paths call into
 * this class; it drives exactly one [PlaybackTransport] at a time.
 *
 * Never starts playback by itself after restore, transport switch or reconnection.
 */
class PlaybackController(
    private val scope: CoroutineScope,
    private val persistence: PlaybackPersistence,
    private val engine: ShuffleEngine = ShuffleEngine(),
    initialTransport: PlaybackTransport,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(ControllerState())
    val state: StateFlow<ControllerState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-off user-facing messages (toasts). */
    val messages: SharedFlow<String> = _messages

    private var transport: PlaybackTransport = initialTransport
    private var transportJob: Job? = null
    /** Whether the current track has been handed to the transport. */
    private var loaded = false
    private var lastSavedPositionAt = 0L
    private var restored = false
    private var cycle = 0
    private class CallPause(val trackId: String, val transport: PlaybackTransport)
    /** Set only when the call handler itself paused playback. */
    @Volatile private var callPause: CallPause? = null
    private var inCall = false
    private var pendingSeekAt = 0L
    /** Latest requested seek; queued older requests are dropped (one command per user gesture burst). */
    @Volatile private var latestSeekRequest: Long? = null

    val activeTransport: PlaybackTransport get() = transport

    /**
     * Returns a reason when starting playback must not happen on the current transport (preferred
     * receiver unavailable: never fall back to phone audio). Pausing/stopping is never blocked.
     */
    @Volatile var playBlocker: (() -> String?)? = null

    private fun blocked(): Boolean {
        val reason = playBlocker?.invoke() ?: return false
        _messages.tryEmit(reason)
        return true
    }

    init {
        bindTransport(initialTransport)
    }

    suspend fun restore() = op {
        if (restored) return@op
        restored = true
        val queue = persistence.loadQueue()
        val session = persistence.loadSession()
        val ids = queue.mapTo(HashSet()) { it.id }
        val completed = persistence.loadCompleted().filterTo(LinkedHashSet()) { it in ids }
        engine.reset(queue.toItems(), session.shuffle, session.currentTrackId ?: queue.firstOrNull()?.id, played = completed)
        cycle = engine.cycle
        val current = queue.firstOrNull { it.id == engine.currentId }
        val position = if (current?.id == session.currentTrackId) session.positionMs else 0
        _state.value = ControllerState(
            queue = queue,
            shuffle = session.shuffle,
            repeat = session.repeat,
            completedIds = completed,
            playback = PlaybackState(
                status = if (current == null) PlaybackStatus.IDLE else PlaybackStatus.PAUSED,
                currentTrack = current,
                positionMs = position,
                durationMs = current?.durationMs ?: 0,
                transport = transport.kind,
                canSeek = transport.canSeek,
            ),
        )
        loaded = false
    }

    // ---- Queue -------------------------------------------------------------------------------

    /**
     * Replace the queue and start playing (folder browser "Play now" / "Play all" / "Shuffle & play").
     * [shuffle], when given, becomes (and is persisted as) the active mode first. In shuffle modes
     * playback starts with the first track of the new sequence. The visible queue stays hierarchical.
     */
    suspend fun playNow(tracks: List<Track>, shuffle: ShuffleMode? = null) = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        val queue = SelectionResolver.dedupe(tracks) { it.id }
        if (queue.isEmpty()) return@op
        persistence.saveQueue(queue)
        val mode = shuffle ?: _state.value.shuffle
        if (mode != _state.value.shuffle) {
            _state.update { it.copy(shuffle = mode) }
            persistence.saveModes(mode, _state.value.repeat)
        }
        engine.reset(queue.toItems(), mode, startId = if (mode == ShuffleMode.SHUFFLE_OFF) queue.first().id else null)
        _state.update { it.copy(queue = queue) }
        // A replaced playlist starts a fresh history.
        setCompleted(emptySet())
        loadCurrent(playWhenReady = true, startPositionMs = 0)
    }

    /** Append to the queue (folder browser "Add to playlist"). Duplicates are skipped. */
    suspend fun addToQueue(tracks: List<Track>) = op {
        val existing = _state.value.queue
        val ids = existing.mapTo(HashSet()) { it.id }
        val added = SelectionResolver.dedupe(tracks) { it.id }.filter { it.id !in ids }
        if (added.isEmpty()) { _messages.tryEmit("Already in playlist"); return@op }
        val queue = existing + added
        persistence.saveQueue(queue)
        if (existing.isEmpty()) {
            engine.reset(queue.toItems(), _state.value.shuffle, queue.first().id)
            loaded = false
        } else engine.onQueueChanged(queue.toItems())
        _state.update { s ->
            val current = s.playback.currentTrack ?: queue.firstOrNull { it.id == engine.currentId }
            s.copy(queue = queue, playback = s.playback.copy(
                currentTrack = current,
                status = if (s.playback.status == PlaybackStatus.IDLE) PlaybackStatus.PAUSED else s.playback.status,
                durationMs = current?.durationMs ?: 0,
            ))
        }
        _messages.tryEmit("Added ${added.size} track${if (added.size == 1) "" else "s"}")
    }

    suspend fun removeTrack(trackId: String) = op {
        val s = _state.value
        val queue = s.queue.filterNot { it.id == trackId }
        if (queue.size == s.queue.size) return@op
        persistence.saveQueue(queue)
        val wasCurrent = s.playback.currentTrack?.id == trackId
        if (wasCurrent) callPause = null
        engine.onQueueChanged(queue.toItems())
        _state.update { it.copy(queue = queue) }
        if (trackId in s.completedIds) setCompleted(s.completedIds - trackId)
        if (wasCurrent) {
            val wasPlaying = s.playback.isPlaying
            if (engine.currentId == null) stopInternal()
            else if (wasPlaying) loadCurrent(playWhenReady = true, startPositionMs = 0)
            else setCurrentWithoutLoading(0)
        }
    }

    // ---- Transport controls ---------------------------------------------------------------------

    suspend fun playTrack(trackId: String) = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        if (!engine.select(trackId)) return@op
        loadCurrent(playWhenReady = true, startPositionMs = 0)
    }

    suspend fun togglePlayPause() = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        val pb = _state.value.playback
        if (pb.currentTrack == null) return@op
        if (pb.isPlaying) guarded { transport.pause() }
        else if (!loaded) loadCurrent(playWhenReady = true, startPositionMs = pb.positionMs)
        else if (!blocked()) guarded { transport.play() }
    }

    suspend fun pause() = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        if (_state.value.playback.isPlaying) guarded { transport.pause() }
    }

    suspend fun play() = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        val pb = _state.value.playback
        if (pb.currentTrack == null || pb.isPlaying) return@op
        if (!loaded) loadCurrent(playWhenReady = true, startPositionMs = pb.positionMs) else if (!blocked()) guarded { transport.play() }
    }

    suspend fun next() = op { callPause = null; advance(automatic = false) }

    suspend fun previous() = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        val pb = _state.value.playback
        if (pb.positionMs > RESTART_THRESHOLD_MS && transport.canSeek && loaded) {
            guarded { transport.seekTo(0) }
            return@op
        }
        val id = engine.previous(_state.value.repeat)
        syncCycle()
        if (id == null) {
            if (loaded && transport.canSeek) guarded { transport.seekTo(0) }
            return@op
        }
        // Changing track while paused only moves the selection; it never starts playback.
        if (pb.isPlaying) loadCurrent(playWhenReady = true, startPositionMs = 0) else setCurrentWithoutLoading(0)
    }

    /** Plays the first song of the previous playable folder (no-op when there is none). */
    suspend fun previousFolder() = op { callPause = null; jumpFolder(-1) }

    /** Plays the first song of the next playable folder (no-op when there is none). */
    suspend fun nextFolder() = op { callPause = null; jumpFolder(+1) }

    private suspend fun jumpFolder(direction: Int) {
        engine.jumpFolder(direction) ?: return
        // Same transition path as track changes: never touches receiver volume.
        loadCurrent(playWhenReady = true, startPositionMs = 0)
    }

    /**
     * Seeks the current track. Called once per completed tap/drag. Requests are serialised; if
     * several queue up, only the newest is sent. The target is validated against the known
     * duration. While the transport/receiver catches up, stale position reports cannot pull the
     * position back; a failed seek restores the last confirmed position and keeps playing.
     * Never touches volume.
     */
    suspend fun seekTo(positionMs: Long) {
        latestSeekRequest = positionMs
        op {
            if (latestSeekRequest != positionMs) return@op
            latestSeekRequest = null
            val pb = _state.value.playback
            val track = pb.currentTrack ?: return@op
            if (!transport.canSeek) {
                _messages.tryEmit("Seeking is not available with ${transport.kind.label}")
                return@op
            }
            val duration = pb.durationMs.takeIf { it > 0 } ?: track.durationMs ?: 0
            if (duration <= 0) {
                _messages.tryEmit("Track length unknown; seeking unavailable")
                return@op
            }
            val target = positionMs.coerceIn(0, duration)
            if (!loaded) {
                _state.update { it.copy(playback = it.playback.copy(positionMs = target)) }
                return@op
            }
            val confirmed = pb.positionMs
            pendingSeekAt = now()
            _state.update { it.copy(playback = it.playback.copy(positionMs = target, pendingSeekMs = target)) }
            try {
                transport.seekTo(target)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(playback = it.playback.copy(positionMs = confirmed, pendingSeekMs = null)) }
                _messages.tryEmit("Seek failed: ${e.message ?: "receiver did not respond"}")
            }
        }
    }

    suspend fun cycleShuffle(): ShuffleMode = op {
        val mode = _state.value.shuffle.next()
        engine.setMode(mode)
        _state.update { it.copy(shuffle = mode) }
        persistence.saveModes(mode, _state.value.repeat)
        _messages.tryEmit(mode.label)
        mode
    }

    suspend fun cycleRepeat(): RepeatMode = op {
        val mode = _state.value.repeat.next()
        _state.update { it.copy(repeat = mode) }
        persistence.saveModes(_state.value.shuffle, mode)
        _messages.tryEmit(mode.label)
        mode
    }

    /**
     * Switch output. The old transport is stopped and released; the new one is idle until the user
     * presses play. Position is kept so playback can continue from the same point.
     */
    suspend fun switchTransport(newTransport: PlaybackTransport) = op {
        callPause = null // explicit user/device action: never auto-resume after the call
        if (newTransport === transport) return@op
        val old = transport
        runCatching { old.stop() }
        runCatching { old.release() }
        transport = newTransport
        loaded = false
        bindTransport(newTransport)
        _state.update { s ->
            s.copy(
                delivery = null,
                playback = s.playback.copy(
                    status = if (s.playback.currentTrack == null) PlaybackStatus.IDLE else PlaybackStatus.PAUSED,
                    transport = newTransport.kind,
                    canSeek = newTransport.canSeek,
                    errorMessage = null,
                    pendingSeekMs = null,
                ),
            )
        }
    }

    /**
     * Phone call state from the telephony monitor (RINGING/OFFHOOK = true, IDLE = false). The only
     * automatic resume in PurePlay: playback that was playing when a call began, and was paused by
     * this handler, resumes when the call ends — on the same transport instance (same verified
     * receiver session or the phone) and the same track, unless the user acted in between. Uses the
     * normal transport pause/play (receiver commands go through ReceiverSafetyGuard); never volume.
     * Repeated events (RINGING→OFFHOOK, call waiting) are ignored while a call is active. Local
     * playback is also covered by ExoPlayer's audio focus handling; whichever pauses first owns the
     * resume (if focus already suppressed playback, isPlaying is false here and focus resumes it).
     */
    suspend fun onCallStateChanged(callActive: Boolean) = op {
        val pb = _state.value.playback
        callLog("call ${if (callActive) "started" else "ended"}: device=${transport.kind.label} status=${pb.status} loaded=$loaded inCall=$inCall")
        if (callActive) {
            if (inCall) { callLog("already handling a call: ignored"); return@op }
            inCall = true
            val track = pb.currentTrack
            if (track == null || !pb.isPlaying || !loaded) { callLog("not playing before the call: nothing to pause"); return@op }
            // A transient refusal (e.g. receiver command rate limit) must not leave music playing.
            repeat(CALL_PAUSE_ATTEMPTS) { attempt ->
                try {
                    callLog("pause -> ${transport.kind.label} (attempt ${attempt + 1})")
                    transport.pause()
                    callPause = CallPause(track.id, transport)
                    callLog("pause acknowledged by ${transport.kind.label}")
                    return@op
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    callLog("pause failed: ${e.message}")
                    kotlinx.coroutines.delay(CALL_PAUSE_RETRY_MS)
                }
            }
        } else {
            if (!inCall) return@op
            inCall = false
            val cp = callPause ?: run { callLog("resume: not eligible (not paused by the call handler or a user action intervened)"); return@op }
            callPause = null
            val reason = when {
                cp.transport !== transport -> "playback device changed or receiver disconnected"
                pb.currentTrack?.id != cp.trackId -> "track changed"
                !loaded || pb.status == PlaybackStatus.ERROR -> "playback error"
                pb.isPlaying -> "already playing"
                else -> playBlocker?.invoke()
            }
            if (reason != null) { callLog("resume: not eligible ($reason)"); return@op }
            callLog("resume -> ${transport.kind.label}")
            try {
                transport.play()
                callLog("resume acknowledged by ${transport.kind.label}")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                callLog("resume failed: ${e.message}")
                fail(e.message ?: "Resume failed")
            }
        }
    }

    /** The interruption can no longer end in a resume (e.g. another app took audio focus for good). */
    suspend fun cancelInterruptionResume(reason: String) = op {
        if (callPause != null) { callPause = null; callLog("resume: not eligible ($reason)") }
    }

        private fun callLog(msg: String) { runCatching { android.util.Log.d(CallStateMonitorTag, msg) } }

    suspend fun persistNow() {
        val pb = _state.value.playback
        persistence.savePosition(pb.currentTrack?.id, pb.positionMs)
    }

    // ---- Internals ------------------------------------------------------------------------------

    private suspend fun advance(automatic: Boolean) {
        val id = engine.next(_state.value.repeat, automatic)
        syncCycle()
        if (id == null) {
            if (automatic) stopInternal(resetToStart = true)
            return
        }
        if (automatic || _state.value.playback.isPlaying) loadCurrent(playWhenReady = true, startPositionMs = 0)
        else setCurrentWithoutLoading(0)
    }

    private suspend fun stopInternal(resetToStart: Boolean = false) {
        runCatching { transport.stop() }
        loaded = false
        _state.update { s ->
            val current = s.queue.firstOrNull { it.id == engine.currentId } ?: s.playback.currentTrack
            s.copy(playback = s.playback.copy(
                status = PlaybackStatus.STOPPED,
                pendingSeekMs = null,
                currentTrack = if (s.queue.isEmpty()) null else current,
                positionMs = if (resetToStart) 0 else s.playback.positionMs,
            ))
        }
        persistNow()
    }

    private fun setCurrentWithoutLoading(positionMs: Long) {
        loaded = false
        _state.update { s ->
            val current = s.queue.firstOrNull { it.id == engine.currentId }
            s.copy(playback = s.playback.copy(currentTrack = current, positionMs = positionMs, durationMs = current?.durationMs ?: 0, status = PlaybackStatus.PAUSED, pendingSeekMs = null))
        }
    }

    private suspend fun loadCurrent(playWhenReady: Boolean, startPositionMs: Long) {
        val track = _state.value.queue.firstOrNull { it.id == engine.currentId } ?: return
        if (playWhenReady && blocked()) { setCurrentWithoutLoading(startPositionMs); return }
        val next = engine.peekNext(_state.value.repeat)
        _state.update { s ->
            // Next target changes together with the current track (not after the receiver load).
            s.copy(nextTrackId = next, playback = s.playback.copy(
                currentTrack = track,
                positionMs = startPositionMs,
                durationMs = track.durationMs ?: 0,
                status = if (playWhenReady) PlaybackStatus.BUFFERING else PlaybackStatus.PAUSED,
                errorMessage = null,
                pendingSeekMs = null,
            ))
        }
        try {
            val delivery = transport.load(track, startPositionMs, playWhenReady)
            loaded = true
            _state.update { it.copy(delivery = delivery) }
        } catch (e: UnsupportedFormatException) {
            loaded = false
            fail(e.message ?: "Unsupported format")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            loaded = false
            fail(e.message ?: "Playback failed")
        }
        persistence.savePosition(track.id, startPositionMs)
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try { block() } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            fail(e.message ?: "Command failed")
        }
    }

    private fun fail(message: String) {
        _state.update { it.copy(playback = it.playback.copy(status = PlaybackStatus.ERROR, errorMessage = message, pendingSeekMs = null)) }
        _messages.tryEmit(message)
    }

    private fun bindTransport(t: PlaybackTransport) {
        transportJob?.cancel()
        transportJob = scope.launch {
            t.events.collect { event -> if (t === transport) onTransportEvent(event) }
        }
    }

    private suspend fun onTransportEvent(event: TransportEvent) {
        when (event) {
            is TransportEvent.Status -> _state.update { it.copy(playback = it.playback.copy(status = event.status)) }
            is TransportEvent.Position -> {
                val pending = _state.value.playback.pendingSeekMs
                if (pending != null) {
                    val settled = kotlin.math.abs(event.positionMs - pending) <= SEEK_TOLERANCE_MS
                    // A report from before the seek took effect: ignore it (until the settle timeout).
                    if (!settled && now() - pendingSeekAt < SEEK_SETTLE_TIMEOUT_MS) return
                    _state.update { it.copy(playback = it.playback.copy(pendingSeekMs = null)) }
                }
                _state.update { s ->
                    s.copy(playback = s.playback.copy(
                        positionMs = event.positionMs,
                        durationMs = event.durationMs?.takeIf { it > 0 } ?: s.playback.durationMs,
                    ))
                }
                val now = System.currentTimeMillis()
                if (now - lastSavedPositionAt > POSITION_SAVE_INTERVAL_MS) {
                    lastSavedPositionAt = now
                    persistNow()
                }
            }
            TransportEvent.Completed -> op {
                // Confirmed end of the current track: the only way a track becomes "played".
                _state.value.playback.currentTrack?.id?.let { id ->
                    if (id !in _state.value.completedIds) setCompleted(_state.value.completedIds + id)
                }
                advance(automatic = true)
            }
            is TransportEvent.Error -> {
                callPause = null // e.g. receiver disconnected during a call: never resume
                loaded = false
                fail(event.message)
            }
        }
    }

    /** Serialises every state-changing operation and refreshes folder-navigation availability. */
    private suspend fun <T> op(block: suspend () -> T): T = mutex.withLock {
        try { block() } finally {
            val nav = engine.folderNavigation()
            val next = engine.peekNext(_state.value.repeat)
            _state.update { it.copy(canPreviousFolder = nav.canPrevious, canNextFolder = nav.canNext, nextTrackId = next) }
        }
    }

    private fun List<Track>.toItems() = map { SequenceItem(it.id, it.folderKey) }

    private suspend fun setCompleted(ids: Set<String>) {
        _state.update { it.copy(completedIds = ids) }
        persistence.saveCompleted(ids.toList())
    }

    /** A new Repeat ALL cycle clears the completion indicators. */
    private suspend fun syncCycle() {
        if (engine.cycle == cycle) return
        cycle = engine.cycle
        setCompleted(emptySet())
    }

    companion object {
        const val RESTART_THRESHOLD_MS = 3_000L
        private const val CallStateMonitorTag = "PurePlayCallState"
        private const val CALL_PAUSE_ATTEMPTS = 3
        private const val CALL_PAUSE_RETRY_MS = 400L
        const val SEEK_TOLERANCE_MS = 2_500L
        const val SEEK_SETTLE_TIMEOUT_MS = 4_000L
        private const val POSITION_SAVE_INTERVAL_MS = 5_000L
    }
}
