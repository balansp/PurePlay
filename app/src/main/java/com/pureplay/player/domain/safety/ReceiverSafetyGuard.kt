package com.pureplay.player.domain.safety

import com.pureplay.player.domain.model.ReceiverVolume
import com.pureplay.player.domain.soundmode.SoundMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong

/** A command the guard has approved, in the exact form the transport may send. */
sealed interface ApprovedCommand {
    data class Transport(val command: ReceiverCommand) : ApprovedCommand
    data class Query(val command: ReceiverCommand) : ApprovedCommand
    data class AbsoluteVolume(val write: VolumeWrite) : ApprovedCommand
    /** Smallest relative decrease; only used when the current volume is unknown (decrease is the safe direction). */
    data object StepDown : ApprovedCommand
    /** A validated Denon "MS" parameter from [com.pureplay.player.domain.soundmode.SoundMode.COMMANDS]. */
    data class SetSoundMode(val parameter: String) : ApprovedCommand
}

/** Implemented by the receiver session. Only the guard calls it. */
interface ReceiverControlPort {
    /** True when an absolute 0.5 dB-capable volume channel (Denon "MV") is available. */
    val absoluteVolumeAvailable: Boolean
    /** True when the Denon control channel (sound mode) is connected. */
    val controlChannelAvailable: Boolean get() = absoluteVolumeAvailable
    suspend fun perform(command: ApprovedCommand): Any?
}

data class SafetyPolicy(
    /** Application command ceiling on the Denon absolute scale (75 == -5 dB). Not a hardware guarantee. */
    val volumeCeiling: Double = 75.0,
    val staleVolumeAfterMs: Long = 2_000,
    val minVolumeIntervalMs: Long = 150,
    val maxCommandsPerSecond: Int = 10,
    val commandTimeoutMs: Long = 5_000,
    val maxQueryRetries: Int = 2,
    /** Minimum spacing between explicit sound-mode changes; faster requests are dropped, never queued. */
    val minSoundModeIntervalMs: Long = 1_000,
    val retryBaseDelayMs: Long = 250,
) {
    init {
        require(volumeCeiling <= 75.0) { "The application ceiling must never exceed 75 (-5 dB)" }
    }
}

/**
 * ReceiverSafetyGuard — every receiver control command passes through [execute].
 *
 * Fails closed: unknown identity, unknown/stale volume, malformed parameters, an ended session
 * or flooding all cause rejection rather than a best-effort send.
 */
class ReceiverSafetyGuard(
    private val policy: SafetyPolicy = SafetyPolicy(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val epoch = AtomicLong(0)

    @Volatile private var port: ReceiverControlPort? = null
    @Volatile private var identityVerified = false
    @Volatile private var allowedMediaPrefix: String? = null
    /**
     * Base for the next step: receiver-reported, or the value just written successfully (so a quick
     * second press steps from the new level). Never published to the UI.
     */
    @Volatile private var volume: ReceiverVolume? = null
    /** Receiver-confirmed volume only (Denon MV reports / queries). Null when unknown or invalidated. */
    private val confirmedState = kotlinx.coroutines.flow.MutableStateFlow<ReceiverVolume?>(null)
    @Volatile private var receiverMax: Double? = null
    private var lastVolumeWriteAt = Long.MIN_VALUE / 2
    private var lastSoundModeAt = Long.MIN_VALUE / 2
    private val recentCommands = ArrayDeque<Long>()

    /** Receiver-confirmed volume; never an optimistic local value. Null when unknown, failed or disconnected. */
    val volumeFlow: kotlinx.coroutines.flow.StateFlow<ReceiverVolume?> get() = confirmedState
    val currentVolume: ReceiverVolume? get() = volume
    val applicationCeiling: Double get() = policy.volumeCeiling
    val effectiveCeiling: Double get() = minOf(policy.volumeCeiling, receiverMax ?: policy.volumeCeiling)
    val isSessionActive: Boolean get() = port != null && identityVerified

    /**
     * Starts a control session. Volume state from any previous session is discarded — it is never
     * restored or replayed.
     */
    fun beginSession(port: ReceiverControlPort, identityVerified: Boolean, allowedMediaPrefix: String?): Long {
        val e = epoch.incrementAndGet()
        this.port = port
        this.identityVerified = identityVerified
        this.allowedMediaPrefix = allowedMediaPrefix
        receiverMax = null
        clearVolume()
        recentCommands.clear()
        return e
    }

    fun updateAllowedMediaPrefix(prefix: String?) { allowedMediaPrefix = prefix }

    /** Ends the session; commands still waiting for the lock are discarded. */
    fun endSession() {
        epoch.incrementAndGet()
        port = null
        identityVerified = false
        receiverMax = null
        clearVolume()
    }

    /** Receiver-reported volume (including external changes from the remote or other apps). */
    fun observeVolume(absolute: Double, maxAbsolute: Double? = null) {
        if (!DenonVolumeScale.isValid(absolute)) return
        maxAbsolute?.let { observeMaxVolume(it) }
        val v = ReceiverVolume(absolute, now(), receiverMax)
        volume = v
        confirmedState.value = v
    }

    fun observeMaxVolume(maxAbsolute: Double) {
        if (maxAbsolute !in DenonVolumeScale.MIN..DenonVolumeScale.MAX) return
        receiverMax = maxAbsolute
        // Re-publish so observers see the new effective ceiling (MVMAX usually follows MV).
        confirmedState.value?.let { confirmedState.value = it.copy(maxAbsolute = maxAbsolute) }
    }

    fun invalidateVolume() = clearVolume()

    private fun clearVolume() {
        volume = null
        confirmedState.value = null
    }

    suspend fun execute(command: ReceiverCommand): GuardResult<Any?> {
        val myEpoch = epoch.get()
        validate(command)?.let { return GuardResult.Rejected(it) }
        if (command is ReceiverCommand.VolumeStep) {
            // Drop (never queue) bursts of hardware button events so stale steps are never replayed.
            val t = now()
            if (t - lastVolumeWriteAt < policy.minVolumeIntervalMs) return GuardResult.Rejected("Volume rate limited")
        }
        return mutex.withLock {
            if (epoch.get() != myEpoch) return@withLock GuardResult.Rejected("Session ended; command discarded")
            val p = port ?: return@withLock GuardResult.Rejected("No receiver session")
            if (!identityVerified) return@withLock GuardResult.Rejected("Receiver identity not verified")
            if (!admitRate()) return@withLock GuardResult.Rejected("Command rate limited")
            when (command) {
                is ReceiverCommand.VolumeStep -> volumeStep(p, command.up, myEpoch)
                is ReceiverCommand.SetSoundMode -> soundMode(p, command)
                ReceiverCommand.QuerySoundMode ->
                    if (!p.controlChannelAvailable) GuardResult.Rejected("Denon control channel unavailable") else run(p, command)
                else -> run(p, command)
            }
        }
    }

    private fun validate(command: ReceiverCommand): String? = when (command) {
        is ReceiverCommand.LoadMedia -> {
            val prefix = allowedMediaPrefix
            when {
                prefix == null -> "Media server not running"
                !command.url.startsWith(prefix) -> "URL is not an authorised PurePlay media URL"
                command.url.any { it.isWhitespace() || it.code < 0x20 } -> "Malformed URL"
                command.artUrl != null && (!command.artUrl.startsWith(prefix.removeSuffix("media/") + "artwork/") ||
                    command.artUrl.any { it.isWhitespace() || it.code < 0x20 }) -> "Artwork URL is not an authorised PurePlay URL"
                command.mimeType.isBlank() || command.mimeType.any { it == '\r' || it == '\n' } -> "Malformed MIME type"
                listOfNotNull(command.title, command.artist, command.album).any { s -> s.any { it == '\r' || it == '\n' } } -> "Malformed metadata"
                else -> null
            }
        }
        is ReceiverCommand.Seek -> if (command.positionMs !in 0..MAX_SEEK_MS) "Seek position out of range" else null
        is ReceiverCommand.SetSoundMode -> command.mode.command.let { c ->
            if (c == null || c !in SoundMode.COMMANDS || !SOUND_MODE_PARAM.matches(c)) "Sound mode not selectable" else null
        }
        else -> null
    }

    private fun admitRate(): Boolean {
        val t = now()
        while (recentCommands.isNotEmpty() && t - recentCommands.first() >= 1_000) recentCommands.removeFirst()
        if (recentCommands.size >= policy.maxCommandsPerSecond) return false
        recentCommands.addLast(t)
        return true
    }

    private suspend fun run(p: ReceiverControlPort, command: ReceiverCommand): GuardResult<Any?> {
        val approved = if (command.category == ReceiverCommand.Category.QUERY) ApprovedCommand.Query(command)
        else ApprovedCommand.Transport(command)
        val attempts = if (command.category == ReceiverCommand.Category.QUERY) policy.maxQueryRetries + 1 else 1
        var lastError: Throwable? = null
        repeat(attempts) { attempt ->
            if (attempt > 0) delay(policy.retryBaseDelayMs shl (attempt - 1))
            try {
                return GuardResult.Ok(withTimeout(policy.commandTimeoutMs) { p.perform(approved) })
            } catch (e: CancellationException) {
                if (e is kotlinx.coroutines.TimeoutCancellationException) lastError = e else throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        return GuardResult.Failed(lastError?.message ?: "Command failed")
    }

    /** One explicit sound-mode write: no retry (a resend could change the mode twice), no volume change. */
    private suspend fun soundMode(p: ReceiverControlPort, command: ReceiverCommand.SetSoundMode): GuardResult<Any?> {
        if (!p.controlChannelAvailable) return GuardResult.Rejected("Denon control channel unavailable")
        val t = now()
        if (t - lastSoundModeAt < policy.minSoundModeIntervalMs) return GuardResult.Rejected("Sound mode rate limited")
        lastSoundModeAt = t
        return try {
            GuardResult.Ok(withTimeout(policy.commandTimeoutMs) { p.perform(ApprovedCommand.SetSoundMode(command.mode.command!!)) })
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            GuardResult.Failed("Sound mode command timed out")
        } catch (e: Exception) {
            GuardResult.Failed(e.message ?: "Sound mode command failed")
        }
    }

    private suspend fun volumeStep(p: ReceiverControlPort, up: Boolean, myEpoch: Long): GuardResult<Any?> {
        var current = volume?.takeIf { now() - it.observedAtMs <= policy.staleVolumeAfterMs }
        if (current == null && p.absoluteVolumeAvailable) {
            // Refresh once; the port reports the fresh value back through observeVolume().
            runCatching { withTimeout(policy.commandTimeoutMs) { p.perform(ApprovedCommand.Query(ReceiverCommand.QueryVolume)) } }
            if (epoch.get() != myEpoch) return GuardResult.Rejected("Session ended; command discarded")
            current = volume?.takeIf { now() - it.observedAtMs <= policy.staleVolumeAfterMs }
        }
        val write: ApprovedCommand = if (up) {
            if (!p.absoluteVolumeAvailable) return GuardResult.Rejected("No verified 0.5 dB volume channel; increase refused")
            val c = current ?: return GuardResult.Rejected("Receiver volume unknown or stale; increase refused")
            val ceiling = effectiveCeiling
            if (c.absolute >= ceiling) return GuardResult.Rejected("At or above volume ceiling; only reduction allowed")
            val target = DenonVolumeScale.snapDown(minOf(c.absolute + DenonVolumeScale.STEP, ceiling))
            if (target <= c.absolute) return GuardResult.Rejected("No safe increase available")
            ApprovedCommand.AbsoluteVolume(VolumeWrite(target, c.absolute))
        } else {
            val c = current
            if (c != null && p.absoluteVolumeAvailable) {
                val target = DenonVolumeScale.snapDown(maxOf(c.absolute - DenonVolumeScale.STEP, DenonVolumeScale.MIN))
                if (target >= c.absolute) return GuardResult.Rejected("Already at minimum")
                ApprovedCommand.AbsoluteVolume(VolumeWrite(target, c.absolute))
            } else ApprovedCommand.StepDown
        }
        lastVolumeWriteAt = now()
        return try {
            withTimeout(policy.commandTimeoutMs) { p.perform(write) }
            if (write is ApprovedCommand.AbsoluteVolume) {
                // Step base only; the published value waits for the receiver's MV confirmation.
                volume = ReceiverVolume(write.write.targetAbsolute, now(), receiverMax)
            } else {
                clearVolume()
            }
            GuardResult.Ok(write)
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            clearVolume()
            GuardResult.Failed("Volume command timed out")
        } catch (e: Exception) {
            // Outcome unknown: force a fresh read before any further increase.
            clearVolume()
            GuardResult.Failed(e.message ?: "Volume command failed")
        }
    }

    companion object {
        const val MAX_SEEK_MS = 24L * 60 * 60 * 1000
        private val SOUND_MODE_PARAM = Regex("""^[A-Z][A-Z :]{0,24}$""")
    }
}
