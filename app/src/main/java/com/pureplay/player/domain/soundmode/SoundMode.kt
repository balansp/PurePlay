package com.pureplay.player.domain.soundmode

import com.pureplay.player.domain.safety.GuardResult
import com.pureplay.player.domain.safety.ReceiverCommand
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Receiver sound (surround) modes PurePlay can show and, where [command] is non-null, select.
 *
 * Commands are the "MS" parameters of the Denon AVR control protocol (CY2022 spec, same platform as
 * the AVR-X1800H); the modes are those the AVR-X1800H owner's manual lists for 2-channel input.
 * [command] is null for modes the receiver can report but the protocol has no documented command for.
 */
enum class SoundMode(val label: String, val command: String?) {
    STEREO("Stereo", "STEREO"),
    DIRECT("Direct", "DIRECT"),
    PURE_DIRECT("Pure Direct", "PURE DIRECT"),
    AUTO("Auto", "AUTO"),
    DOLBY_SURROUND("Dolby Surround", "DOLBY DIGITAL"),
    DTS_NEURAL_X("DTS Neural:X", "DTS SURROUND"),
    DTS_VIRTUAL_X("DTS Virtual:X", null),
    MULTI_CH_STEREO("Multi Ch Stereo", "MCH STEREO"),
    ROCK_ARENA("Rock Arena", "ROCK ARENA"),
    JAZZ_CLUB("Jazz Club", "JAZZ CLUB"),
    MONO_MOVIE("Mono Movie", "MONO MOVIE"),
    MATRIX("Matrix", "MATRIX"),
    VIDEO_GAME("Video Game", "VIDEO GAME");

    val selectable: Boolean get() = command != null

    /** Receiver reports that confirm a request: "DTS SURROUND" upmixes PCM with Neural:X or, as the receiver decides, Virtual:X. */
    val accepts: Set<SoundMode> get() = if (this == DTS_NEURAL_X) setOf(DTS_NEURAL_X, DTS_VIRTUAL_X) else setOf(this)

    fun confirmedBy(raw: String?): Boolean = fromRaw(raw) in accepts

    companion object {
        /** Exact "MS" parameters that may be sent. Nothing else (MSQUICK, MSLEFT/RIGHT, ...) is allowed. */
        val COMMANDS: Set<String> = entries.mapNotNull { it.command }.toSet()

        /**
         * Maps a receiver report (the text after "MS") to a mode. Combined decoder+upmixer reports such
         * as "DTS+NEURAL:X" or "DOLBY AUDIO-DD+DSUR" map to the processing that is applied.
         * Returns null for anything else (native decoders, unknown or future values).
         */
        fun fromRaw(raw: String?): SoundMode? {
            val r = raw?.trim()?.uppercase() ?: return null
            return when {
                r == "STEREO" -> STEREO
                r == "DIRECT" || r == "DSD DIRECT" -> DIRECT
                r == "PURE DIRECT" || r == "DSD PURE DIRECT" -> PURE_DIRECT
                r == "AUTO" -> AUTO
                r.contains("VIRTUAL:X") -> DTS_VIRTUAL_X
                // "NERUAL:X" is spelled that way in Denon's own protocol sheet.
                r.contains("NEURAL:X") || r.contains("NERUAL:X") -> DTS_NEURAL_X
                r.endsWith("DSUR") || r.contains("DOLBY SURROUND") -> DOLBY_SURROUND
                r == "MCH STEREO" || r == "MULTI CH STEREO" -> MULTI_CH_STEREO
                r == "ROCK ARENA" -> ROCK_ARENA
                r == "JAZZ CLUB" -> JAZZ_CLUB
                r == "MONO MOVIE" -> MONO_MOVIE
                r == "MATRIX" -> MATRIX
                r == "VIDEO GAME" -> VIDEO_GAME
                else -> null
            }
        }

        /** Display text: a known label, otherwise the receiver's own words (never guessed). */
        fun label(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { fromRaw(it)?.label ?: it }
    }
}

/**
 * Receiver sound-mode state for the UI. [raw] is the last receiver-confirmed report, kept verbatim
 * for diagnostics; null until the receiver reports one.
 */
data class SoundModeStatus(
    val raw: String? = null,
    val pending: SoundMode? = null,
    val error: String? = null,
) {
    val mode: SoundMode? get() = SoundMode.fromRaw(raw)
    val label: String? get() = SoundMode.label(raw)
    val canSelect: Boolean get() = raw != null && pending == null
}

sealed interface SoundModeResult {
    data class Confirmed(val raw: String) : SoundModeResult
    data class Failed(val reason: String) : SoundModeResult
    /** Another change is still waiting for the receiver; this request was dropped (never queued). */
    data object Busy : SoundModeResult
}

/**
 * One explicit, user-initiated sound-mode change at a time, confirmed only by the receiver.
 *
 * Nothing here runs automatically: no change on connect, reconnect or track/folder transitions and no
 * restore of a previous mode. Commands go through [ReceiverSafetyGuard]; volume is never touched.
 */
class SoundModeSync(
    private val guard: ReceiverSafetyGuard,
    /** Receiver-confirmed raw reports (MS events and MS? responses); null when the channel is lost. */
    private val reports: StateFlow<String?>,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
) {
    private val busy = AtomicBoolean(false)
    private val _pending = MutableStateFlow<SoundMode?>(null)
    val pending: StateFlow<SoundMode?> = _pending.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Reads the current mode (MS?). Never changes it. */
    suspend fun refresh(): String? = (guard.execute(ReceiverCommand.QuerySoundMode) as? GuardResult.Ok)?.value as? String

    suspend fun select(mode: SoundMode): SoundModeResult {
        if (!busy.compareAndSet(false, true)) return SoundModeResult.Busy
        try {
            _error.value = null
            val current = reports.value ?: return fail("Sound mode unavailable")
            if (mode.confirmedBy(current)) return SoundModeResult.Confirmed(current)
            _pending.value = mode
            when (val r = guard.execute(ReceiverCommand.SetSoundMode(mode))) {
                is GuardResult.Ok -> Unit
                is GuardResult.Rejected -> return fail(r.reason)
                is GuardResult.Failed -> return fail(r.reason)
            }
            // The receiver first re-reports the old mode, then the new one; wait for a matching report.
            withTimeoutOrNull(ackTimeoutMs) { reports.first { it == null || mode.confirmedBy(it) } }
            val reported = reports.value ?: return fail("Receiver disconnected")
            if (mode.confirmedBy(reported)) return SoundModeResult.Confirmed(reported)
            // No matching event: ask once, then report what the receiver actually uses.
            val now = refresh() ?: return fail("No response from receiver")
            if (mode.confirmedBy(now)) return SoundModeResult.Confirmed(now)
            return fail("${mode.label} not applied; receiver reports ${SoundMode.label(now)}")
        } finally {
            _pending.value = null
            busy.set(false)
        }
    }

    private fun fail(reason: String): SoundModeResult.Failed {
        _error.value = reason
        return SoundModeResult.Failed(reason)
    }

    companion object {
        /** Denon: an EVENT is sent within 5 s of a state change. */
        const val ACK_TIMEOUT_MS = 5_000L
    }
}
