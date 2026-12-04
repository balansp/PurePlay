package com.pureplay.player.domain.safety

/**
 * Every operation PurePlay may ever ask a receiver to perform. Anything not representable
 * here (power, speaker/Audyssey/sound-mode configuration, firmware, factory reset, volume
 * limit settings, ...) cannot be sent at all.
 */
sealed interface ReceiverCommand {
    val category: Category

    enum class Category { QUERY, TRANSPORT, VOLUME }

    /** Load an authorised media URL served by PurePlay's embedded HTTP server. */
    data class LoadMedia(val url: String, val mimeType: String, val title: String, val artist: String?, val album: String?, val durationMs: Long?, val artUrl: String? = null) : ReceiverCommand {
        override val category get() = Category.TRANSPORT
    }
    data object Play : ReceiverCommand { override val category get() = Category.TRANSPORT }
    data object Pause : ReceiverCommand { override val category get() = Category.TRANSPORT }
    data object Stop : ReceiverCommand { override val category get() = Category.TRANSPORT }
    data class Seek(val positionMs: Long) : ReceiverCommand { override val category get() = Category.TRANSPORT }

    data object QueryTransportState : ReceiverCommand { override val category get() = Category.QUERY }
    data object QueryPosition : ReceiverCommand { override val category get() = Category.QUERY }
    data object QueryVolume : ReceiverCommand { override val category get() = Category.QUERY }

    /** One hardware-button step. The guard converts it into a validated absolute target. */
    data class VolumeStep(val up: Boolean) : ReceiverCommand { override val category get() = Category.VOLUME }
}

/** The single concrete volume write the guard may issue: an absolute Denon-scale target. */
data class VolumeWrite(val targetAbsolute: Double, val previousAbsolute: Double?)

sealed interface GuardResult<out T> {
    data class Ok<T>(val value: T) : GuardResult<T>
    data class Rejected(val reason: String) : GuardResult<Nothing>
    data class Failed(val reason: String) : GuardResult<Nothing>
}
