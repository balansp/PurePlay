package com.pureplay.player.network

import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.safety.ApprovedCommand
import com.pureplay.player.domain.safety.ReceiverCommand
import com.pureplay.player.domain.safety.ReceiverControlPort
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import com.pureplay.player.network.denon.DenonControlClient
import com.pureplay.player.network.denon.DenonStatus
import com.pureplay.player.network.dlna.Didl
import com.pureplay.player.network.dlna.DlnaClient
import com.pureplay.player.network.dlna.ProtocolInfo
import com.pureplay.player.network.heos.HeosClient
import com.pureplay.player.network.heos.HeosCommands
import com.pureplay.player.network.heos.HeosMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** Ports used by a session; overridable so the mock receiver tests can use ephemeral ports. */
data class ReceiverPorts(val heos: Int = HeosCommands.PORT, val denon: Int = DenonControlClient.PORT)

sealed interface SessionEvent {
    data class HeosEvent(val message: HeosMessage) : SessionEvent
    data object Disconnected : SessionEvent
}

/**
 * A live control session with one authorised receiver. Implements [ReceiverControlPort], so it is
 * only ever driven by [ReceiverSafetyGuard]. Protocol clients are private to this class.
 *
 * Transport choice: DLNA AVTransport when the renderer exposes it (supports seek), otherwise HEOS
 * Play URL (no documented seek). Only one is used for playback in a session — never both.
 */
class ReceiverSession(
    val device: ReceiverDevice,
    private val guard: ReceiverSafetyGuard,
    private val ports: ReceiverPorts = ReceiverPorts(),
) : ReceiverControlPort {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heos: HeosClient? = null
    private var denon: DenonControlClient? = null
    private var dlna: DlnaClient? = null
    var heosPid: String? = null
        private set
    var sinkMimeTypes: Set<String>? = null
        private set

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<SessionEvent> = _events

    val playbackKind: TransportKind
        get() = if (dlna != null) TransportKind.DLNA else TransportKind.HEOS

    override val absoluteVolumeAvailable: Boolean get() = denon?.isConnected == true

    /** Receiver-confirmed sound mode (raw MS report); null when unknown or the Denon channel is lost. */
    private val _soundMode = MutableStateFlow<String?>(null)
    val soundMode: StateFlow<String?> = _soundMode.asStateFlow()

    /** Opens protocol connections. Throws if no playback transport is available. */
    suspend fun open() {
        device.avTransportControlUrl?.let { dlna = DlnaClient(it, device.connectionManagerControlUrl) }
        dlna?.let { client -> sinkMimeTypes = runCatching { client.getSinkProtocolInfo() }.getOrNull()?.let(ProtocolInfo::sinkMimeTypes) }

        runCatching {
            val client = HeosClient(device.host, ports.heos)
            client.connect()
            val players = client.getPlayers()
            val player = players.firstOrNull { it.ip == device.host } ?: players.singleOrNull()
                ?: players.firstOrNull { it.serial != null && it.serial == device.serial }
            heosPid = player?.pid
            heos = client
            if (player != null) client.send(HeosCommands.registerForChangeEvents(true))
            scope.launch { client.events.collect { _events.emit(SessionEvent.HeosEvent(it)) } }
            scope.launch { client.disconnected.collect { _events.emit(SessionEvent.Disconnected) } }
        }.onFailure { heos?.close(); heos = null }

        runCatching {
            val client = DenonControlClient(device.host, ports.denon)
            client.connect()
            denon = client
            scope.launch {
                client.status.collect { st ->
                    when (st) {
                        is DenonStatus.MasterVolume -> if (client.isConnected) guard.observeVolume(st.absolute)
                        is DenonStatus.MaxVolume -> guard.observeMaxVolume(st.absolute)
                        is DenonStatus.SoundModeReport -> if (client.isConnected) _soundMode.value = st.raw
                        DenonStatus.Disconnected -> { guard.invalidateVolume(); _soundMode.value = null }
                        is DenonStatus.Other -> Unit
                    }
                }
            }
        }.onFailure { denon?.close(); denon = null }

        if (dlna == null && (heos == null || heosPid == null)) {
            close()
            throw IOException("Receiver exposes neither DLNA AVTransport nor a HEOS player")
        }
    }

    override suspend fun perform(command: ApprovedCommand): Any? = when (command) {
        is ApprovedCommand.Transport -> transport(command.command)
        is ApprovedCommand.Query -> query(command.command)
        is ApprovedCommand.AbsoluteVolume -> requireDenon().setVolume(command.write.targetAbsolute)
        is ApprovedCommand.SetSoundMode -> requireDenon().setSoundMode(command.parameter)
        ApprovedCommand.StepDown -> {
            val d = denon
            if (d != null && d.isConnected) d.volumeDown()
            else heos?.send(HeosCommands.volumeDown(requirePid())) ?: throw IOException("No volume channel")
        }
    }

    private suspend fun transport(cmd: ReceiverCommand): Any? {
        val d = dlna
        return when (cmd) {
            is ReceiverCommand.LoadMedia -> if (d != null) {
                d.setAvTransportUri(cmd.url, Didl.metadata(cmd.url, cmd.mimeType, cmd.title, cmd.artist, cmd.album, cmd.durationMs, cmd.artUrl))
            } else requireHeos().send(HeosCommands.playUrl(requirePid(), cmd.url))
            ReceiverCommand.Play -> d?.play() ?: requireHeos().send(HeosCommands.setPlayState(requirePid(), HeosCommands.PlayState.PLAY))
            ReceiverCommand.Pause -> d?.pause() ?: requireHeos().send(HeosCommands.setPlayState(requirePid(), HeosCommands.PlayState.PAUSE))
            ReceiverCommand.Stop -> d?.stop() ?: requireHeos().send(HeosCommands.setPlayState(requirePid(), HeosCommands.PlayState.STOP))
            is ReceiverCommand.Seek -> d?.seek(cmd.positionMs) ?: throw UnsupportedOperationException("HEOS CLI has no seek command")
            else -> throw UnsupportedOperationException("Not a transport command")
        }
    }

    private suspend fun query(cmd: ReceiverCommand): Any? = when (cmd) {
        ReceiverCommand.QueryVolume -> requireDenon().queryVolume().also { guard.observeVolume(it) }
        ReceiverCommand.QuerySoundMode -> requireDenon().querySoundMode().also { _soundMode.value = it }
        ReceiverCommand.QueryPosition -> dlna?.getPositionInfo() ?: throw UnsupportedOperationException("Position via HEOS events only")
        ReceiverCommand.QueryTransportState -> dlna?.getTransportInfo()?.state
            ?: requireHeos().send(HeosCommands.getPlayState(requirePid())).attributes["state"]
        else -> throw UnsupportedOperationException("Not a query")
    }

    private fun requireHeos() = heos ?: throw IOException("HEOS not connected")
    private fun requirePid() = heosPid ?: throw IOException("HEOS player not identified")
    private fun requireDenon() = denon?.takeIf { it.isConnected } ?: throw IOException("Denon control channel unavailable")

    fun close() {
        heos?.close(); heos = null
        denon?.close(); denon = null
        _soundMode.value = null
        dlna = null
        scope.cancel()
    }
}
