package com.pureplay.player.network.heos

import com.pureplay.player.network.JsonLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeosProtocolTest {

    @Test
    fun `commands serialize exactly as documented`() {
        assertEquals("heos://player/get_players", HeosCommands.getPlayers())
        assertEquals("heos://system/register_for_change_events?enable=on", HeosCommands.registerForChangeEvents(true))
        assertEquals("heos://system/heart_beat", HeosCommands.heartBeat())
        assertEquals("heos://player/get_play_state?pid=-1465850739", HeosCommands.getPlayState("-1465850739"))
        assertEquals("heos://player/set_play_state?pid=1&state=pause", HeosCommands.setPlayState("1", HeosCommands.PlayState.PAUSE))
        assertEquals("heos://player/get_volume?pid=1", HeosCommands.getVolume("1"))
        assertEquals("heos://player/volume_down?pid=1&step=1", HeosCommands.volumeDown("1"))
        assertEquals("heos://player/get_now_playing_media?pid=7", HeosCommands.getNowPlayingMedia("7"))
    }

    @Test
    fun `play url puts url last and only accepts PurePlay media urls`() {
        val url = "http://192.168.1.20:41234/media/AAAAAAAAAAAAAAAAAAAAAA.flac"
        assertEquals("heos://browse/play_stream?pid=1&url=$url", HeosCommands.playUrl("1", url))
        listOf(
            "http://192.168.1.20/other/x.flac",
            "http://192.168.1.20:41234/media/short.flac",
            "http://192.168.1.20:41234/media/AAAAAAAAAAAAAAAAAAAAAA.flac\r\nheos://system/reboot",
            "file:///sdcard/x.flac",
        ).forEach { bad -> assertThrows { HeosCommands.playUrl("1", bad) } }
    }

    @Test
    fun `invalid pids are rejected`() {
        listOf("", "1&state=play", "abc", "1 2").forEach { assertThrows { HeosCommands.getVolume(it) } }
    }

    @Test
    fun `there is no way to build volume increase or system commands`() {
        assertFalse("player/set_volume" in HeosCommands.ALLOWED)
        assertFalse("player/volume_up" in HeosCommands.ALLOWED)
        assertFalse("system/reboot" in HeosCommands.ALLOWED)
        assertFalse("system/sign_in" in HeosCommands.ALLOWED)
    }

    @Test
    fun `special characters are encoded per spec 3_1`() {
        assertEquals("a%26b%3Dc%25d", HeosCommands.encode("a&b=c%d"))
        assertEquals("a&b=c%d", HeosCommands.decode("a%26b%3Dc%25d"))
    }

    @Test
    fun `parses success response with attributes`() {
        val m = HeosMessage.parse("""{"heos": {"command": "player/get_volume", "result": "success", "message": "pid=1&level=24"}}""")
        assertEquals("player/get_volume", m.command)
        assertTrue(m.isSuccess)
        assertEquals("24", m.attributes["level"])
    }

    @Test
    fun `normalises stray spaces in command names as shown in the spec`() {
        val m = HeosMessage.parse("""{"heos": {"command": " player/ get_volume ", "result": "success", "message": "pid='1'&level='5'"}}""")
        assertEquals("player/get_volume", m.command)
        assertEquals("5", m.attributes["level"])
    }

    @Test
    fun `parses error response`() {
        val m = HeosMessage.parse("""{"heos": {"command": "browse/play_stream", "result": "fail", "message": "eid=14&text=cannot play&pid=1"}}""")
        assertFalse(m.isSuccess)
        assertEquals(14, m.errorId)
        assertEquals("cannot play", m.errorText)
    }

    @Test
    fun `detects command under process`() {
        val m = HeosMessage.parse("""{"heos": {"command": "browse/browse", "result": "success", "message": "command under process&sid=1"}}""")
        assertTrue(m.isUnderProcess)
    }

    @Test
    fun `parses events`() {
        val m = HeosMessage.parse("""{"heos": {"command": "event/player_now_playing_progress", "message": "pid=1&cur_pos=61000&duration=360000"}}""")
        assertTrue(m.isEvent)
        assertEquals("61000", m.attributes["cur_pos"])
        assertNull(m.result)
    }

    @Test
    fun `parses players payload including numeric pids`() {
        val json = """{"heos": {"command": "player/get_players", "result": "success", "message": ""},
            "payload": [{"name": "Living Room", "pid": -1465850739, "model": "Denon AVR-X1800H", "version": "3.34.410", "ip": "192.168.1.50", "network": "wired", "lineout": 0, "serial": "BBM28200000000"}]}"""
        val players = HeosMessage.parse(json).players()
        assertEquals(1, players.size)
        assertEquals("-1465850739", players[0].pid)
        assertEquals("Denon AVR-X1800H", players[0].model)
        assertEquals("192.168.1.50", players[0].ip)
        assertEquals("BBM28200000000", players[0].serial)
    }

    @Test
    fun `malformed responses throw`() {
        listOf("", "not json", """{"x":1}""", """{"heos": {"result": "success"}}""", """{"heos": {"command": "a"}} trailing""").forEach {
            assertThrows { HeosMessage.parse(it) }
        }
    }

    @Test
    fun `json lite handles escapes numbers and nesting`() {
        val v = JsonLite.parse("""{"a":[1,-2.5,true,false,null],"b":"x\"y\u0041\n"}""") as Map<*, *>
        assertEquals(listOf(1L, -2.5, true, false, null), v["a"])
        assertEquals("x\"yA\n", v["b"])
    }

    private fun assertThrows(block: () -> Unit) {
        try { block() } catch (_: Exception) { return }
        throw AssertionError("Expected exception")
    }
}
