package com.pureplay.player.domain.model

enum class PlaybackStatus { IDLE, BUFFERING, PLAYING, PAUSED, STOPPED, ERROR }

enum class TransportKind(val label: String) {
    LOCAL("Phone (local playback)"),
    DLNA("DLNA / UPnP AVTransport"),
    HEOS("HEOS Play URL"),
}

enum class ConnectionState { DISCONNECTED, DISCOVERING, CONNECTING, CONNECTED, FAILED }

/** A receiver discovered on the network (or entered manually). Nothing is controlled until authorised. */
data class ReceiverDevice(
    val id: String,
    val host: String,
    val friendlyName: String,
    val manufacturer: String?,
    val modelName: String?,
    val udn: String?,
    val serial: String? = null,
    val avTransportControlUrl: String? = null,
    val connectionManagerControlUrl: String? = null,
    val heosAvailable: Boolean = false,
    val descriptionUrl: String? = null,
) {
    val isDenon: Boolean get() = manufacturer?.contains("Denon", ignoreCase = true) == true ||
        modelName?.contains("Denon", ignoreCase = true) == true
    val isAvrX1800H: Boolean get() = modelName?.contains("X1800H", ignoreCase = true) == true ||
        friendlyName.contains("X1800H", ignoreCase = true)
    val displayName: String get() = modelName?.takeIf { it.isNotBlank() }?.let {
        if (it.startsWith("Denon", ignoreCase = true) || manufacturer == null) it else "$manufacturer $it"
    } ?: friendlyName
}

sealed interface OutputTarget {
    data object Local : OutputTarget
    data class Receiver(val device: ReceiverDevice) : OutputTarget
}

/** Volume on the Denon absolute scale (0.0 .. 98.0, 80.0 == 0 dB), stamped with when it was observed. */
data class ReceiverVolume(val absolute: Double, val observedAtMs: Long, val maxAbsolute: Double? = null) {
    val decibels: Double get() = absolute - 80.0
}

data class PlaybackState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val currentTrack: Track? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val transport: TransportKind = TransportKind.LOCAL,
    val canSeek: Boolean = true,
    val errorMessage: String? = null,
    /** Seek target awaiting transport/receiver confirmation; positions far from it are ignored meanwhile. */
    val pendingSeekMs: Long? = null,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING
}

data class ReceiverState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val device: ReceiverDevice? = null,
    val volume: ReceiverVolume? = null,
    /** Effective command ceiling: min(application ceiling 75, receiver-reported MVMAX). */
    val volumeCeiling: Double = 75.0,
    val identityVerified: Boolean = false,
    val message: String? = null,
    val reportedInputSignal: String? = null,
    /** Receiver sound mode; null when there is no Denon control channel (or no receiver). */
    val soundMode: com.pureplay.player.domain.soundmode.SoundModeStatus? = null,
    /** Name of the receiver the user prefers (explicit choice), even while it is not connected. */
    val preferredName: String? = null,
)
