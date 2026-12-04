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
    private var userDisconnected = false

    private val _state = MutableStateFlow(ReceiverState())
    val state: StateFlow<ReceiverState> = _state.asStateFlow()

    private val _discovered = MutableStateFlow<List<ReceiverDevice>>(emptyList())
    val discovered: StateFlow<List<ReceiverDevice>> = _discovered.asStateFlow()

    private val _savedReceiver = MutableStateFlow<SavedReceiver?>(null)
    val savedReceiver: StateFlow<SavedReceiver?> = _savedReceiver.asStateFlow()

    private val urlPublisher = object : MediaUrlPublisher {
        override val urlPrefix: String? get() = publisher.urlPrefix
        override fun publish(track: Track, mimeType: String): String = publisher.publish(Uri.parse(track.uri), track.fileName, mimeType)
        override fun publishArtwork(track: Track): String? = publisher.publishArtwork(Uri.parse(track.uri))
    }

    init {
        scope.launch {
            guard.volumeFlow.collect { v -> _state.update { it.copy(volume = v, volumeCeiling = guard.effectiveCeiling) } }
        }
        val locks = StreamingLocks(context)
        scope.launch {
            controller.state
                .map { it.playback.transport != TransportKind.LOCAL && it.playback.isPlaying }
                .collect { locks.update(it) }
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

    /** User explicitly chose [device]: this is the authorisation. */
    suspend fun connect(device: ReceiverDevice) = mutex.withLock {
        userDisconnected = false
        openSession(device, authorised = device)
    }

    /** Called on app start: reconnect to the previously authorised receiver if its identity matches. */
    suspend fun autoReconnect() {
        val saved = settings.savedReceiver() ?: return
        _savedReceiver.value = saved
        if (session != null || userDisconnected) return
        val found = withMulticastLock { runCatching { discovery.discover(saved.host) }.getOrDefault(emptyList()) }
        val authorised = ReceiverDevice(id = saved.udn ?: "host:${saved.host}", host = saved.host, friendlyName = saved.name,
            manufacturer = null, modelName = saved.model, udn = saved.udn, serial = saved.serial)
        val match = found.firstOrNull { ReceiverIdentifier.verify(authorised, it) }
        if (match == null) {
            _state.update { it.copy(message = "${saved.name} not available") }
            return
        }
        mutex.withLock { if (session == null && !userDisconnected) openSession(match, authorised) }
    }

    suspend fun disconnect() = mutex.withLock {
        userDisconnected = true
        closeSession()
        controller.switchTransport(localTransport)
        settings.saveReceiver(null)
        _savedReceiver.value = null
        _state.value = ReceiverState(message = "Playing on this phone")
    }

    suspend fun useLocal() = disconnect()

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
        val s = ReceiverSession(device, guard)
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
                if (e is SessionEvent.Disconnected) onConnectionLost(device, authorised)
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

    private fun onConnectionLost(device: ReceiverDevice, authorised: ReceiverDevice) {
        scope.launch {
            mutex.withLock {
                if (session == null) return@withLock
                closeSession()
                // Switching stops the dead remote transport and leaves playback paused (never auto-resumed).
                controller.switchTransport(localTransport)
                _state.value = ReceiverState(connection = ConnectionState.DISCONNECTED, device = device, message = "Receiver connection lost")
            }
            // Bounded reconnection with exponential backoff. Restores control only.
            var backoff = 2_000L
            repeat(5) {
                delay(backoff)
                if (userDisconnected || session != null) return@launch
                val found = withMulticastLock { runCatching { discovery.discover(device.host) }.getOrDefault(emptyList()) }
                val match = found.firstOrNull { ReceiverIdentifier.verify(authorised, it) }
                if (match != null) {
                    mutex.withLock { if (session == null && !userDisconnected) openSession(match, authorised) }
                    if (session != null) return@launch
                }
                backoff = (backoff * 2).coerceAtMost(30_000)
            }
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
