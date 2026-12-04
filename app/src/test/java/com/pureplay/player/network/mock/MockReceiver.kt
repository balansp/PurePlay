package com.pureplay.player.network.mock

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Simulated Denon AVR-X1800H for tests: HEOS CLI (JSON over TCP), Denon control protocol (MV),
 * and a UPnP MediaRenderer AVTransport/ConnectionManager over HTTP. Never touches real hardware.
 */
class MockReceiver(
    val sinkProtocolInfo: String = "http-get:*:audio/flac:*,http-get:*:audio/x-flac:*,http-get:*:audio/wav:*,http-get:*:audio/mp4:*",
    initialVolume: Double = 30.0,
    /** Receiver-enforced volume limit (Denon "Volume Limit" setting), reported as MVMAX. */
    var receiverMaxVolume: Double = 98.0,
    val pid: String = "-1465850739",
) {
    private val loopback = InetAddress.getLoopbackAddress()
    private val heosServer = ServerSocket(0, 8, loopback)
    private val denonServer = ServerSocket(0, 8, loopback)
    private val http = MiniHttpServer { path, headers, body ->
        when (path) {
            "/upnp/control/AVTransport" -> {
                val action = headers["soapaction"]?.substringAfter('#')?.trim('"').orEmpty()
                dlnaActions += action
                if (dlnaDelayMs > 0) Thread.sleep(dlnaDelayMs)
                avTransport(action, body)
            }
            "/upnp/control/ConnectionManager" ->
                200 to soapOk("GetProtocolInfo", "urn:schemas-upnp-org:service:ConnectionManager:1", "<Source></Source><Sink>${sinkProtocolInfo}</Sink>")
            else -> 404 to ""
        }
    }
    private val running = AtomicBoolean(true)
    private val heosClients = CopyOnWriteArrayList<Socket>()
    private val denonClients = CopyOnWriteArrayList<Socket>()

    // --- Behaviour knobs ---
    @Volatile var heosResponseDelayMs = 0L
    @Volatile var heosMalformedNext = false
    @Volatile var dlnaDelayMs = 0L
    @Volatile var denonSilent = false
    /** Like many real renderers: once a track ends, RelTime / cur_pos read 0 again. */
    @Volatile var resetPositionOnEnd = false
    /** Applies MS changes but sends no MS event (forces the MS? fallback). */
    @Volatile var soundModeEventsSilent = false
    /** MS parameters this simulated input/speaker setup refuses (the AVR only re-reports the current mode). */
    val refusedSoundModes = java.util.concurrent.CopyOnWriteArraySet<String>()
    /** Mode the AVR picks for "DTS SURROUND" on PCM: Neural:X, or Virtual:X without height speakers. */
    @Volatile var dtsUpmix = "NEURAL:X"

    // --- Simulated state ---
    @Volatile var volume: Double = initialVolume
    @Volatile var soundMode = "STEREO"
    @Volatile var transportState = "NO_MEDIA_PRESENT"
    @Volatile var currentUri: String? = null
    @Volatile var positionMs = 0L
    @Volatile var durationMs = 0L
    @Volatile var lastDownloadSha256: String? = null
    @Volatile var lastMetadata: String? = null
    val heosCommands = CopyOnWriteArrayList<String>()
    val denonCommands = CopyOnWriteArrayList<String>()
    val dlnaActions = CopyOnWriteArrayList<String>()

    val heosPort: Int get() = heosServer.localPort
    val denonPort: Int get() = denonServer.localPort
    val httpBase: String get() = "http://127.0.0.1:${http.port}"
    val avTransportUrl: String get() = "$httpBase/upnp/control/AVTransport"
    val connectionManagerUrl: String get() = "$httpBase/upnp/control/ConnectionManager"

    init {
        thread(isDaemon = true, name = "mock-heos") { acceptLoop(heosServer, heosClients) { heosSession(it) } }
        thread(isDaemon = true, name = "mock-denon") { acceptLoop(denonServer, denonClients) { denonSession(it) } }
    }

    private fun acceptLoop(server: ServerSocket, clients: MutableList<Socket>, handler: (Socket) -> Unit) {
        while (running.get()) {
            val s = runCatching { server.accept() }.getOrNull() ?: break
            clients += s
            thread(isDaemon = true) { runCatching { handler(s) }; clients -= s; runCatching { s.close() } }
        }
    }

    // ---------------- HEOS ----------------

    private fun heosSession(s: Socket) {
        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
        val out = s.getOutputStream()
        while (true) {
            val line = reader.readLine() ?: break
            heosCommands += line
            if (heosResponseDelayMs > 0) Thread.sleep(heosResponseDelayMs)
            if (heosMalformedNext) { heosMalformedNext = false; send(out, "{not json"); }
            val cmd = line.removePrefix("heos://").substringBefore('?')
            val query = line.substringAfter('?', "")
            val resp = when (cmd) {
                "player/get_players" -> """{"heos":{"command":"player/get_players","result":"success","message":""},"payload":[{"name":"Living Room","pid":$pid,"model":"Denon AVR-X1800H","version":"3.34.410","ip":"127.0.0.1","network":"wired","lineout":0,"serial":"BBM28200000000"}]}"""
                "system/register_for_change_events" -> ok(cmd, query)
                "player/get_play_state" -> ok(cmd, "pid=$pid&state=${heosState()}")
                "player/set_play_state" -> {
                    val st = query.substringAfter("state=")
                    transportState = when (st) { "play" -> "PLAYING"; "pause" -> "PAUSED_PLAYBACK"; else -> "STOPPED" }
                    broadcastHeos("""{"heos":{"command":"event/player_state_changed","message":"pid=$pid&state=$st"}}""")
                    ok(cmd, query)
                }
                "browse/play_stream" -> {
                    val url = query.substringAfter("url=")
                    load(url); transportState = "PLAYING"
                    broadcastHeos("""{"heos":{"command":"event/player_state_changed","message":"pid=$pid&state=play"}}""")
                    ok(cmd, "pid=$pid&url=$url")
                }
                "player/volume_down" -> { applyVolume(volume - 0.5); ok(cmd, query) }
                else -> """{"heos":{"command":"$cmd","result":"fail","message":"eid=1&text=Command not recognized."}}"""
            }
            send(out, resp)
        }
    }

    private fun heosState() = when (transportState) { "PLAYING" -> "play"; "PAUSED_PLAYBACK" -> "pause"; else -> "stop" }
    private fun ok(cmd: String, msg: String) = """{"heos":{"command":"$cmd","result":"success","message":"$msg"}}"""
    private fun send(out: OutputStream, s: String) = synchronized(out) { out.write((s + "\r\n").toByteArray()); out.flush() }
    fun broadcastHeos(json: String) = heosClients.forEach { c -> runCatching { send(c.getOutputStream(), json) } }

    // ---------------- Denon control ----------------

    private fun denonSession(s: Socket) {
        val input = s.getInputStream()
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) break
            if (b == '\r'.code) {
                val cmd = sb.toString(); sb.clear()
                denonCommands += cmd
                if (denonSilent) continue
                when {
                    cmd == "MV?" -> { reply(s, "MV" + enc(volume)); reply(s, "MVMAX " + enc(receiverMaxVolume)) }
                    cmd == "MVDOWN" -> applyVolume(volume - 0.5)
                    cmd == "MVUP" -> applyVolume(volume + 0.5)
                    cmd == "MS?" -> reply(s, "MS$soundMode")
                    cmd.startsWith("MS") -> applySoundMode(cmd.removePrefix("MS"))
                    cmd.startsWith("MV") -> cmd.removePrefix("MV").let { v ->
                        val target = if (v.length == 3) v.substring(0, 2).toInt() + 0.5 else v.toInt().toDouble()
                        applyVolume(target)
                    }
                }
            } else sb.append(b.toChar())
        }
    }

    /** Applies the receiver's own limit and broadcasts the result, like a real AVR. */
    fun applyVolume(v: Double) {
        volume = v.coerceIn(0.0, receiverMaxVolume)
        denonClients.forEach { reply(it, "MV" + enc(volume)) }
        broadcastHeos("""{"heos":{"command":"event/player_volume_changed","message":"pid=$pid&level=${volume.toInt()}&mute=off"}}""")
    }

    /** Denon rule F: the current mode is reported first, then the new one. Reports use decoder names. */
    private fun applySoundMode(param: String) {
        denonClients.forEach { reply(it, "MS$soundMode") }
        if (param in refusedSoundModes) return
        soundMode = when (param) {
            "DOLBY DIGITAL" -> "DOLBY AUDIO-DSUR"
            "DTS SURROUND" -> dtsUpmix
            else -> param
        }
        if (!soundModeEventsSilent) denonClients.forEach { reply(it, "MS$soundMode") }
    }

    /** Sound mode changed with the physical remote / official app (an unsolicited EVENT). */
    fun externalSoundModeChange(raw: String) {
        soundMode = raw
        denonClients.forEach { reply(it, "MS$raw") }
    }

    /** Volume changed by the physical remote. */
    fun externalVolumeChange(v: Double) = applyVolume(v)

    private fun reply(s: Socket, line: String) = runCatching { synchronized(s) { s.getOutputStream().write("$line\r".toByteArray()); s.getOutputStream().flush() } }
    private fun enc(v: Double): String { val w = v.toInt(); return w.toString().padStart(2, '0') + if (v - w >= 0.5) "5" else "" }

    // ---------------- DLNA ----------------

    private fun avTransport(action: String, body: String): Pair<Int, String> {
        val type = "urn:schemas-upnp-org:service:AVTransport:1"
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = Regex("<CurrentURI>(.*?)</CurrentURI>").find(body)?.groupValues?.get(1)?.replace("&amp;", "&")
                    ?: return 500 to fault(402, "Invalid Args")
                lastMetadata = Regex("<CurrentURIMetaData>(.*?)</CurrentURIMetaData>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
                    ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&apos;", "'")?.replace("&amp;", "&")
                load(uri); transportState = "STOPPED"
                200 to soapOk(action, type, "")
            }
            "Play" -> { if (currentUri == null) 500 to fault(701, "Transition not available") else { transportState = "PLAYING"; 200 to soapOk(action, type, "") } }
            "Pause" -> { transportState = "PAUSED_PLAYBACK"; 200 to soapOk(action, type, "") }
            "Stop" -> { transportState = "STOPPED"; positionMs = 0; 200 to soapOk(action, type, "") }
            "Seek" -> {
                val t = Regex("<Target>(\\d+):(\\d+):(\\d+)</Target>").find(body)?.groupValues ?: return 500 to fault(711, "Illegal seek target")
                positionMs = ((t[1].toLong() * 60 + t[2].toLong()) * 60 + t[3].toLong()) * 1000
                200 to soapOk(action, type, "")
            }
            "GetPositionInfo" -> 200 to soapOk(action, type, "<Track>1</Track><TrackDuration>${fmt(durationMs)}</TrackDuration><TrackURI>${currentUri.orEmpty().replace("&", "&amp;")}</TrackURI><RelTime>${fmt(positionMs)}</RelTime><AbsTime>NOT_IMPLEMENTED</AbsTime>")
            "GetTransportInfo" -> 200 to soapOk(action, type, "<CurrentTransportState>$transportState</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>")
            else -> 500 to fault(401, "Invalid Action")
        }
    }

    /** "Renderer" fetches the media like a real receiver and records its SHA-256. */
    private fun load(uri: String) {
        currentUri = uri
        positionMs = 0
        val bytes = URL(uri).openStream().use { it.readBytes() }
        lastDownloadSha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        durationMs = 10_000
    }

    /** Simulates playback time passing; finishing the track transitions to STOPPED like a renderer. */
    fun advance(ms: Long) {
        if (transportState != "PLAYING") return
        positionMs = (positionMs + ms).coerceAtMost(durationMs)
        broadcastHeos("""{"heos":{"command":"event/player_now_playing_progress","message":"pid=$pid&cur_pos=$positionMs&duration=$durationMs"}}""")
        if (positionMs >= durationMs) {
            if (resetPositionOnEnd) {
                positionMs = 0
                broadcastHeos("""{"heos":{"command":"event/player_now_playing_progress","message":"pid=$pid&cur_pos=0&duration=$durationMs"}}""")
            }
            transportState = "STOPPED"
            broadcastHeos("""{"heos":{"command":"event/player_state_changed","message":"pid=$pid&state=stop"}}""")
        }
    }

    /** Receiver stops on its own mid-track (input change, power, another app). */
    fun interruptPlayback() {
        transportState = "STOPPED"
        broadcastHeos("""{"heos":{"command":"event/player_state_changed","message":"pid=$pid&state=stop"}}""")
    }

    private fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) }
    private fun soapOk(action: String, type: String, inner: String) =
        """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="$type">$inner</u:${action}Response></s:Body></s:Envelope>"""
    private fun fault(code: Int, desc: String) =
        """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>$code</errorCode><errorDescription>$desc</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""

    /** Drops every control connection (simulated network loss / receiver reboot). */
    fun dropConnections() {
        heosClients.forEach { runCatching { it.close() } }
        denonClients.forEach { runCatching { it.close() } }
    }

    fun close() {
        running.set(false)
        dropConnections()
        runCatching { heosServer.close() }
        runCatching { denonServer.close() }
        http.stop()
    }
}
