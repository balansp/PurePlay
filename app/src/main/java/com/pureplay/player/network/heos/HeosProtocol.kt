package com.pureplay.player.network.heos

import com.pureplay.player.network.JsonLite

/**
 * Builders for the HEOS CLI commands PurePlay uses (HEOS CLI Protocol Specification v1.17).
 * This is an allowlist: nothing else can be produced. Notably absent: set_volume, volume_up,
 * power/reboot, account and system configuration commands.
 */
object HeosCommands {
    const val PORT = 1255
    const val DELIMITER = "\r\n"

    /** Documented commands PurePlay is permitted to send. */
    val ALLOWED = setOf(
        "system/register_for_change_events",
        "system/heart_beat",
        "player/get_players",
        "player/get_player_info",
        "player/get_play_state",
        "player/set_play_state",
        "player/get_now_playing_media",
        "player/get_volume",
        "player/volume_down",
        "browse/play_stream",
    )

    private val PID = Regex("""^-?\d{1,12}$""")
    private val SAFE_URL = Regex("""^http://[A-Za-z0-9.:\[\]-]+/media/[A-Za-z0-9_-]{22}(\.[a-z0-9]{1,5})?$""")

    fun registerForChangeEvents(enable: Boolean) = build("system/register_for_change_events", "enable" to if (enable) "on" else "off")
    fun heartBeat() = build("system/heart_beat")
    fun getPlayers() = build("player/get_players")
    fun getPlayerInfo(pid: String) = build("player/get_player_info", "pid" to pid(pid))
    fun getPlayState(pid: String) = build("player/get_play_state", "pid" to pid(pid))
    fun setPlayState(pid: String, state: PlayState) = build("player/set_play_state", "pid" to pid(pid), "state" to state.wire)
    fun getNowPlayingMedia(pid: String) = build("player/get_now_playing_media", "pid" to pid(pid))
    fun getVolume(pid: String) = build("player/get_volume", "pid" to pid(pid))

    /** Volume decrease only, smallest documented step (1). Increases never go through HEOS. */
    fun volumeDown(pid: String) = build("player/volume_down", "pid" to pid(pid), "step" to "1")

    /** Play URL (spec 4.4.10). The url attribute must be last. Only PurePlay media URLs are accepted. */
    fun playUrl(pid: String, url: String): String {
        require(SAFE_URL.matches(url)) { "Refusing non-PurePlay URL" }
        return "heos://browse/play_stream?pid=${pid(pid)}&url=$url"
    }

    private fun pid(value: String): String {
        require(PID.matches(value)) { "Invalid HEOS pid" }
        return value
    }

    private fun build(command: String, vararg attrs: Pair<String, String>): String {
        require(command in ALLOWED) { "Command not allowlisted: $command" }
        val query = attrs.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
        return "heos://$command" + if (query.isEmpty()) "" else "?$query"
    }

    /** Spec 3.1: '&', '=', '%' in values must be encoded. */
    fun encode(value: String): String = buildString {
        value.forEach { c ->
            when (c) {
                '%' -> append("%25"); '&' -> append("%26"); '=' -> append("%3D")
                else -> append(c)
            }
        }
    }

    fun decode(value: String): String = value.replace("%26", "&").replace("%3D", "=").replace("%25", "%")

    enum class PlayState(val wire: String) {
        PLAY("play"), PAUSE("pause"), STOP("stop");
        companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s?.trim() } }
    }
}

data class HeosPlayer(val name: String, val pid: String, val model: String?, val version: String?, val serial: String?, val ip: String?)

/** A parsed HEOS CLI line: either a command response or an unsolicited event. */
data class HeosMessage(
    val command: String,
    val result: String?,
    val message: String,
    val payload: Any?,
) {
    val isEvent: Boolean get() = command.startsWith("event/")
    val isSuccess: Boolean get() = result == "success"
    /** Spec 3.2: a provisional response; the real one follows later. */
    val isUnderProcess: Boolean get() = message.contains("command under process")
    val attributes: Map<String, String> by lazy { parseAttributes(message) }

    val errorId: Int? get() = attributes["eid"]?.toIntOrNull()
    val errorText: String? get() = attributes["text"]

    companion object {
        fun parse(line: String): HeosMessage {
            val root = JsonLite.parse(line) as? Map<*, *> ?: throw JsonLite.ParseException("Not an object")
            val heos = root["heos"] as? Map<*, *> ?: throw JsonLite.ParseException("Missing 'heos'")
            // The spec's own examples contain stray spaces ("player/ get_volume "); normalise them.
            val command = (heos["command"] as? String)?.replace(" ", "") ?: throw JsonLite.ParseException("Missing command")
            return HeosMessage(
                command = command,
                result = (heos["result"] as? String)?.trim(),
                message = (heos["message"] as? String).orEmpty(),
                payload = root["payload"],
            )
        }

        fun parseAttributes(message: String): Map<String, String> {
            if (message.isBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            message.split('&').forEach { part ->
                val idx = part.indexOf('=')
                if (idx > 0) out[part.substring(0, idx).trim()] = HeosCommands.decode(part.substring(idx + 1).trim().trim('\''))
                else if (part.isNotBlank()) out[part.trim()] = ""
            }
            return out
        }
    }

    fun players(): List<HeosPlayer> = (payload as? List<*>).orEmpty().mapNotNull { item ->
        val m = item as? Map<*, *> ?: return@mapNotNull null
        val pid = m["pid"]?.toString()?.substringBefore('.') ?: return@mapNotNull null
        HeosPlayer(
            name = m["name"]?.toString().orEmpty(),
            pid = pid,
            model = m["model"]?.toString(),
            version = m["version"]?.toString(),
            serial = m["serial"]?.toString(),
            ip = m["ip"]?.toString(),
        )
    }
}
