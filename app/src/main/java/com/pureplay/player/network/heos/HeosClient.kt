package com.pureplay.player.network.heos

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

class HeosException(message: String, val errorId: Int? = null) : IOException(message)

/**
 * HEOS CLI connection over TCP 1255.
 *
 * - "\r\n" framed JSON lines.
 * - One command in flight at a time (serialized by a mutex); the matching response is the
 *   next non-event line whose command equals the request. "command under process" is skipped.
 * - Unsolicited events are published on [events].
 * - Malformed lines are dropped; a broken socket fails the in-flight command and closes the client.
 */
class HeosClient(
    private val host: String,
    private val port: Int = HeosCommands.PORT,
    private val connectTimeoutMs: Int = 3_000,
    private val commandTimeoutMs: Long = 5_000,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendMutex = Mutex()
    private var socket: Socket? = null
    private var output: OutputStream? = null
    private var readerJob: Job? = null
    @Volatile private var pending: Pair<String, CompletableDeferred<HeosMessage>>? = null

    private val _events = MutableSharedFlow<HeosMessage>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<HeosMessage> = _events

    private val _disconnected = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val disconnected: SharedFlow<Unit> = _disconnected

    val isConnected: Boolean get() = socket?.isConnected == true && socket?.isClosed == false

    suspend fun connect() = withContext(Dispatchers.IO) {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.keepAlive = true
        socket = s
        output = s.getOutputStream()
        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
        readerJob = scope.launch { readLoop(reader) }
    }

    private suspend fun readLoop(reader: BufferedReader) {
        try {
            while (scope.isActive) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val msg = runCatching { HeosMessage.parse(line) }.getOrNull() ?: continue
                if (msg.isEvent) { _events.tryEmit(msg); continue }
                val p = pending
                if (p != null && p.first == msg.command && !msg.isUnderProcess) p.second.complete(msg)
            }
        } catch (_: IOException) {
        } finally {
            pending?.second?.completeExceptionally(HeosException("HEOS connection closed"))
            closeSocket()
            _disconnected.tryEmit(Unit)
        }
    }

    /** Sends an allowlisted command string and returns the successful response. */
    suspend fun send(command: String): HeosMessage = sendMutex.withLock {
        val name = command.removePrefix("heos://").substringBefore('?')
        if (name !in HeosCommands.ALLOWED) throw HeosException("Command not allowlisted: $name")
        val out = output ?: throw HeosException("Not connected")
        val deferred = CompletableDeferred<HeosMessage>()
        pending = name to deferred
        try {
            withContext(Dispatchers.IO) {
                out.write((command + HeosCommands.DELIMITER).toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val response = withTimeout(commandTimeoutMs) { deferred.await() }
            if (!response.isSuccess) throw HeosException(response.errorText ?: "HEOS command failed", response.errorId)
            response
        } finally {
            pending = null
        }
    }

    suspend fun getPlayers(): List<HeosPlayer> = send(HeosCommands.getPlayers()).players()

    fun close() {
        closeSocket()
        scope.cancel()
    }

    private fun closeSocket() {
        runCatching { socket?.close() }
        socket = null
        output = null
    }
}
