package com.pureplay.player.network.denon

import com.pureplay.player.domain.safety.DenonVolumeScale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Parsed Denon control-protocol status line. */
sealed interface DenonStatus {
    data class MasterVolume(val absolute: Double) : DenonStatus
    data class MaxVolume(val absolute: Double) : DenonStatus
    data class Other(val raw: String) : DenonStatus

    companion object {
        /** "MV455" -> 45.5, "MVMAX 80" -> max 80. Anything malformed -> Other. */
        fun parse(line: String): DenonStatus {
            val l = line.trim()
            if (l.startsWith("MVMAX")) {
                return DenonVolumeScale.decode(l.removePrefix("MVMAX").trim())?.let { MaxVolume(it) } ?: Other(l)
            }
            if (l.startsWith("MV")) {
                return DenonVolumeScale.decode(l.removePrefix("MV"))?.let { MasterVolume(it) } ?: Other(l)
            }
            return Other(l)
        }
    }
}

/**
 * Denon AVR control protocol (TCP 23, CR-terminated ASCII), restricted to master-volume
 * commands. Allowlist: "MV?", "MV<abs>", "MVDOWN". No power, input, sound-mode, speaker,
 * Audyssey, limit or setup commands can be produced by this class.
 *
 * Note: many Denon models accept only one control connection at a time.
 */
class DenonControlClient(
    private val host: String,
    private val port: Int = PORT,
    private val connectTimeoutMs: Int = 3_000,
    private val responseTimeoutMs: Long = 1_500,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var socket: Socket? = null
    private var output: OutputStream? = null
    @Volatile private var awaitingVolume: CompletableDeferred<Double>? = null
    private var lastSendAt = 0L

    private val _status = MutableSharedFlow<DenonStatus>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val status: SharedFlow<DenonStatus> = _status

    private val _disconnected = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val disconnected: SharedFlow<Unit> = _disconnected

    val isConnected: Boolean get() = socket?.isClosed == false

    suspend fun connect() = withContext(Dispatchers.IO) {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        socket = s
        output = s.getOutputStream()
        val input = s.getInputStream()
        scope.launch { readLoop(input) }
    }

    private fun readLoop(input: InputStream) {
        val sb = StringBuilder()
        try {
            while (scope.isActive) {
                val b = input.read()
                if (b < 0) break
                if (b == '\r'.code || b == '\n'.code) {
                    if (sb.isNotEmpty()) { dispatch(sb.toString()); sb.clear() }
                } else if (sb.length < 128) sb.append(b.toChar())
            }
        } catch (_: IOException) {
        } finally {
            awaitingVolume?.completeExceptionally(IOException("Denon control connection closed"))
            runCatching { socket?.close() }
            socket = null; output = null
            _disconnected.tryEmit(Unit)
        }
    }

    private fun dispatch(line: String) {
        val st = DenonStatus.parse(line)
        if (st is DenonStatus.MasterVolume) awaitingVolume?.complete(st.absolute)
        _status.tryEmit(st)
    }

    /** Queries master volume; returns the absolute value reported by the receiver. */
    suspend fun queryVolume(): Double = mutex.withLock {
        val d = CompletableDeferred<Double>()
        awaitingVolume = d
        try {
            write("MV?")
            withTimeout(responseTimeoutMs) { d.await() }
        } finally {
            awaitingVolume = null
        }
    }

    /** Sets an absolute master volume. Callers must be the safety guard. */
    suspend fun setVolume(absolute: Double) = mutex.withLock { write("MV" + DenonVolumeScale.encode(absolute)) }

    suspend fun volumeDown() = mutex.withLock { write("MVDOWN") }

    private suspend fun write(command: String) {
        require(command == "MV?" || command == "MVDOWN" || ABS.matches(command)) { "Denon command not allowlisted" }
        val out = output ?: throw IOException("Not connected")
        // Denon recommends spacing commands; keep at least 50 ms between sends.
        val wait = 50 - (System.currentTimeMillis() - lastSendAt)
        if (wait > 0) delay(wait)
        withContext(Dispatchers.IO) {
            out.write((command + "\r").toByteArray(Charsets.US_ASCII))
            out.flush()
        }
        lastSendAt = System.currentTimeMillis()
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
        scope.cancel()
    }

    companion object {
        const val PORT = 23
        private val ABS = Regex("""^MV\d{2}5?$""")
    }
}
