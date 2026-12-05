package com.pureplay.player.service

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import com.pureplay.player.data.preferences.SavedReceiver
import com.pureplay.player.data.preferences.SettingsRepository
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.ReceiverState
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.safety.GuardResult
import com.pureplay.player.domain.safety.ReceiverCommand
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import com.pureplay.player.network.MediaUrlPublisher
import com.pureplay.player.network.ReceiverDiscovery
import com.pureplay.player.network.ReceiverIdentifier
import com.pureplay.player.network.ReceiverSession
import com.pureplay.player.network.ReceiverPorts
import com.pureplay.player.network.RemoteTransport
import com.pureplay.player.network.SessionEvent
import com.pureplay.player.network.dlna.DlnaClient
import com.pureplay.player.network.http.MediaPublisher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import android.net.ConnectivityManager
import android.net.Network
import java.util.concurrent.atomic.AtomicLong
import com.pureplay.player.data.preferences.PreferredOutput
import com.pureplay.player.domain.soundmode.SoundMode
import com.pureplay.player.domain.soundmode.SoundModeResult
import com.pureplay.player.domain.soundmode.SoundModeStatus
import com.pureplay.player.domain.soundmode.SoundModeSync
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import com.pureplay.player.domain.model.TransportKind
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Owns receiver discovery, user authorisation, the single control session and reconnection.
 *
 * Reconnection only restores the control channel: it never starts playback, powers on the
 * receiver, or touches volume.
 */
@Singleton
class ReceiverManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @Named("app") private val scope: CoroutineScope,
    private val controller: PlaybackController,
    private val guard: ReceiverSafetyGuard,
    private val publisher: MediaPublisher,
    private val settings: SettingsRepository,
    private val localTransport: LocalTransport,
) {
    private val discovery = ReceiverDiscovery()
    private val mutex = Mutex()
    private var session: ReceiverSession? = null
    private var sessionJob: Job? = null
    private var soundModeJob: Job? = null
    private var soundModeSync: SoundModeSync? = null
    /** Preferred output (explicit user choice), distinct from the actual connection in [state]. */
    private val preferReceiver = MutableStateFlow(false)
    /** Incremented on every explicit user choice; older connection attempts check it and give up. */
    private val choice = AtomicLong(0)
    internal var reconnect = ReconnectLoop(scope, isOnline = ::isOnline)

    // Test seams; production uses SSDP/HEOS discovery and the standard receiver ports.
    internal var discover: suspend (host: String?) -> List<ReceiverDevice> = { discovery.discover(it) }
    internal var ports = ReceiverPorts()

    private val _state = MutableStateFlow(ReceiverState())

    /** Pauses/resumes around phone calls for every transport; lives as long as the app process. */
    private val callMonitor = CallStateMonitor(
        context,
        onPermanentFocusLoss = { scope.launch { controller.cancelInterruptionResume("another app took audio focus") } },
    ) { active -> scope.launch { controller.onCallStateChanged(active) } }

    /** Call after READ_PHONE_STATE is granted (Android 12+). */
    fun startCallMonitoring() = callMonitor.start()

    private val _discovered = MutableStateFlow<List<ReceiverDevice>>(emptyList())
    val discovered: StateFlow<List<ReceiverDevice>> = _discovered.asStateFlow()

    private val _savedReceiver = MutableStateFlow<SavedReceiver?>(null)
    val savedReceiver: StateFlow<SavedReceiver?> = _savedReceiver.asStateFlow()

    val state: StateFlow<ReceiverState> = combine(_state, _savedReceiver, preferReceiver) { st, saved, prefer ->
        st.copy(preferredName = saved?.name?.takeIf { prefer })
    }.stateIn(scope, SharingStarted.Eagerly, ReceiverState())

    private val urlPublisher = object : MediaUrlPublisher {
        override val urlPrefix: String? get() = publisher.urlPrefix
        override fun publish(track: Track, mimeType: String): String = publisher.publish(Uri.parse(track.uri), track.fileName, mimeType)
        override fun publishArtwork(track: Track): String? = publisher.publishArtwork(Uri.parse(track.uri))
    }

    init {
        scope.launch {
            guard.volumeFlow.collect { v -> _state.update { it.copy(volume = v, volumeCeiling = guard.effectiveCeiling) } }
        }
        // While the receiver is preferred but unavailable, never fall back to phone audio.
        controller.playBlocker = {
            if (preferReceiver.value && session == null) "${_savedReceiver.value?.name ?: "Receiver"} unavailable — reconnecting" else null
        }
        // Retry at once when a network comes back (no polling while offline).
        runCatching {
            context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = reconnect.kick()
            })
        }
        callMonitor.start()
        val locks = StreamingLocks(context)
        scope.launch {
            controller.state
                .map { it.playback.transport != TransportKind.LOCAL && it.playback.isPlaying }
                .distinctUntilChanged()
                .collect { locks.update(it); callMonitor.setRemotePlaying(it) }
        }
    }

    suspend fun refresh(manualHost: String? = null) {
        _state.update { if (it.connection == ConnectionState.CONNECTED) it else it.copy(connection = ConnectionState.DISCOVERING, message = null) }
        val found = withMulticastLock { runCatching { discovery.discover(manualHost) }.getOrDefault(emptyList()) }
        _discovered.value = if (manualHost == null) found else (found + _discovered.value).distinctBy { it.id }
        _state.update {
            if (it.connection == ConnectionState.DISCOVERING) it.copy(
                connection = ConnectionState.DISCONNECTED,
                message = if (found.isEmpty()) (if (manualHost != null) "No receiver found at $manualHost" else "No receivers found") else null,
            ) else it
        }
    }

    /** User explicitly chose [device]: this is the authorisation and the new preferred output. */
    suspend fun connect(device: ReceiverDevice) {
        val gen = newChoice()
        settings.saveReceiver(device)
        settings.savePreferredOutput(PreferredOutput.RECEIVER)
        _savedReceiver.value = settings.savedReceiver()
        preferReceiver.value = true
        mutex.withLock { if (gen == choice.get()) openSession(device, authorised = device) }
        // Explicit choice stands even if the receiver is unavailable right now.
        if (session == null && gen == choice.get()) startReconnect(gen, immediate = false)
    }

    /**
     * Called on app load: restores the preferred output. Phone ▸ nothing is contacted. Receiver ▸
     * connect to it (last IP first, then rediscovery by UDN/serial), retrying while unavailable.
     */
    suspend fun autoReconnect() {
        val saved = settings.savedReceiver()
        _savedReceiver.value = saved
        val preferred = settings.preferredOutput() ?: if (saved != null) PreferredOutput.RECEIVER else PreferredOutput.PHONE
        preferReceiver.value = preferred == PreferredOutput.RECEIVER && saved != null
        if (!preferReceiver.value || session != null) return
        startReconnect(choice.get(), immediate = true)
    }

    /** User explicitly chose this phone: cancels all receiver work; no automatic reconnection. */
    suspend fun useLocal() {
        newChoice()
        settings.savePreferredOutput(PreferredOutput.PHONE)
        preferReceiver.value = false
        mutex.withLock {
            closeSession()
            controller.switchTransport(localTransport)
            _state.value = ReceiverState(message = "Playing on this phone")
        }
    }

    suspend fun disconnect() = useLocal()

    private fun newChoice(): Long {
        reconnect.cancel()
        return choice.incrementAndGet()
    }

    private fun startReconnect(gen: Long, immediate: Boolean) = reconnect.start(immediate) { attemptPreferred(gen) }

    /** One connection attempt. Returns true when retrying should stop. Restores the control connection only. */
    private suspend fun attemptPreferred(gen: Long): Boolean {
        if (gen != choice.get() || !preferReceiver.value || session != null) return true
        val saved = _savedReceiver.value ?: return true
        val authorised = saved.toDevice()
        _state.update { if (it.connection == ConnectionState.CONNECTED) it else it.copy(connection = ConnectionState.CONNECTING, device = authorised, message = null) }
        val match = withMulticastLock { locate(authorised) { host -> runCatching { discover(host) }.getOrDefault(emptyList()) } }
        return mutex.withLock {
            // A newer explicit choice wins over this (possibly delayed) attempt.
            if (gen != choice.get() || session != null) return@withLock true
            if (match == null) {
                _state.value = ReceiverState(connection = ConnectionState.DISCONNECTED, device = authorised, message = "${saved.name} not available")
                false
            } else {
                openSession(match, authorised)
                session != null
            }
        }
    }

    private fun isOnline(): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    /** Hardware volume buttons. Returns a short user message when the guard refuses. */
    suspend fun volumeStep(up: Boolean): String? {
        if (!guard.isSessionActive) return null
        return when (val r = guard.execute(ReceiverCommand.VolumeStep(up))) {
            is GuardResult.Ok -> null
            is GuardResult.Rejected -> r.reason.takeUnless { it.contains("rate limited") }
            is GuardResult.Failed -> r.reason
        }
    }

    val isRemoteActive: Boolean get() = guard.isSessionActive

    /**
     * Explicit user selection. Returns null once the receiver confirms, otherwise a short reason.
     * Concurrent requests while one is pending are dropped.
     */
    suspend fun selectSoundMode(mode: SoundMode): String? = when (val r = soundModeSync?.select(mode)) {
        null -> "Receiver not connected"
        is SoundModeResult.Confirmed -> null
        SoundModeResult.Busy -> "Sound mode change in progress"
        is SoundModeResult.Failed -> r.reason
    }

    /** Read-only refresh (MS?), e.g. when the selector opens. Never changes the mode. */
    suspend fun refreshSoundMode() { soundModeSync?.refresh() }

    private suspend fun openSession(device: ReceiverDevice, authorised: ReceiverDevice) {
        closeSession()
        _state.value = ReceiverState(connection = ConnectionState.CONNECTING, device = device)
        val failure: String? = run {
            if (!verifyIdentity(device, authorised)) return@run "Receiver identity could not be verified"
            if (!publisher.start()) return@run "Connect the phone to Wi-Fi to stream to the receiver"
            null
        }
        if (failure != null) {
            controller.switchTransport(localTransport)
            _state.value = ReceiverState(connection = ConnectionState.FAILED, device = device, message = failure)
            return
        }
        val s = ReceiverSession(device, guard, ports)
        try {
            s.open()
        } catch (e: Exception) {
            publisher.stop()
            controller.switchTransport(localTransport)
            _state.value = ReceiverState(connection = ConnectionState.FAILED, device = device, message = e.message ?: "Connection failed")
            return
        }
        session = s
        guard.beginSession(s, identityVerified = true, allowedMediaPrefix = publisher.urlPrefix)
        controller.switchTransport(RemoteTransport(s, guard, urlPublisher))
        settings.saveReceiver(device)
        _savedReceiver.value = settings.savedReceiver()
        _state.value = ReceiverState(
            connection = ConnectionState.CONNECTED, device = device, identityVerified = true,
            volume = guard.volumeFlow.value, volumeCeiling = guard.effectiveCeiling,
            message = if (!s.absoluteVolumeAvailable) "Volume control unavailable (Denon control port busy or disabled)" else null,
        )
        sessionJob = scope.launch {
            s.events.collect { e ->
                if (e is SessionEvent.Disconnected) onConnectionLost(s, device)
            }
        }
        if (s.absoluteVolumeAvailable) {
            val sync = SoundModeSync(guard, s.soundMode)
            soundModeSync = sync
            soundModeJob = scope.launch {
                launch {
                    // Receiver events (remote, official app, input changes) and our own confirmations.
                    combine(s.soundMode, sync.pending, sync.error) { raw, pending, error -> SoundModeStatus(raw, pending, error) }
                        .collect { st -> if (session === s) _state.update { it.copy(soundMode = st) } }
                }
                // Read the current mode on (re)connection. Never sets one.
                sync.refresh()
            }
        }
    }

    private suspend fun verifyIdentity(device: ReceiverDevice, authorised: ReceiverDevice): Boolean {
        // Re-read the device description and require the same UDN/serial the user authorised.
        val url = device.descriptionUrl ?: return device.heosAvailable && authorised.serial != null && authorised.serial == device.serial
        val fresh = runCatching { DlnaClient.fetchDescription(url) }.getOrNull() ?: return false
        return ReceiverIdentifier.verify(authorised, ReceiverIdentifier.fromDescription(device.host, fresh, url))
    }

    private fun onConnectionLost(lost: ReceiverSession, device: ReceiverDevice) {
        scope.launch {
            mutex.withLock {
                if (session !== lost) return@launch
                closeSession()
                // Switching stops the dead remote transport and leaves playback paused (never auto-resumed).
                controller.switchTransport(localTransport)
                _state.value = ReceiverState(connection = ConnectionState.DISCONNECTED, device = device, message = "Receiver connection lost")
            }
            // Preference is kept; retry with bounded backoff until available or the user chooses otherwise.
            if (preferReceiver.value) startReconnect(choice.get(), immediate = false)
        }
    }

    private fun closeSession() {
        sessionJob?.cancel()
        sessionJob = null
        soundModeJob?.cancel()
        soundModeJob = null
        soundModeSync = null
        guard.endSession()
        session?.close()
        session = null
        publisher.stop()
    }

    private suspend fun <T> withMulticastLock(block: suspend () -> T): T {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("pureplay-ssdp")?.apply { setReferenceCounted(false); acquire() }
        try { return block() } finally { runCatching { lock?.release() } }
    }
}

private fun SavedReceiver.toDevice() = ReceiverDevice(
    id = udn ?: "host:$host", host = host, friendlyName = name,
    manufacturer = null, modelName = model, udn = udn, serial = serial,
)

/**
 * Finds the authorised receiver: last known IP first, then (IP changed) full rediscovery matched by
 * stable identity (UDN, else serial). Never returns a device whose identity does not match.
 */
suspend fun locate(authorised: ReceiverDevice, discover: suspend (host: String?) -> List<ReceiverDevice>): ReceiverDevice? =
    discover(authorised.host).firstOrNull { ReceiverIdentifier.verify(authorised, it) }
        ?: discover(null).firstOrNull { ReceiverIdentifier.verify(authorised, it) }

/**
 * Single-flight reconnection with bounded exponential backoff (2, 5, 10, 20, 30 s, then every 30 s).
 * [kick] (network available) retries immediately and restarts the backoff. While offline it waits
 * for [kick] instead of polling. [cancel] stops it; [start] while running is ignored.
 */
class ReconnectLoop(
    private val scope: CoroutineScope,
    private val delaysMs: List<Long> = listOf(2_000, 5_000, 10_000, 20_000, 30_000),
    private val isOnline: () -> Boolean = { true },
) {
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    val isActive: Boolean get() = job?.isActive == true

    @Synchronized
    fun start(immediate: Boolean, attempt: suspend () -> Boolean) {
        if (isActive) return
        wake.tryReceive()
        job = scope.launch {
            var n = 0
            suspend fun pause() {
                val ms = delaysMs[minOf(n++, delaysMs.lastIndex)]
                if (withTimeoutOrNull(ms) { wake.receive() } != null) n = 0
            }
            if (!immediate) pause()
            while (true) {
                if (!isOnline()) { wake.receive(); n = 0; continue }
                if (attempt()) return@launch
                pause()
            }
        }
    }

    fun kick() { if (isActive) wake.trySend(Unit) }

    @Synchronized
    fun cancel() { job?.cancel(); job = null }
}
