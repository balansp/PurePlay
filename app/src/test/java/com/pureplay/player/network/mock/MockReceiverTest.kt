package com.pureplay.player.network.mock

import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.TransportEvent
import com.pureplay.player.domain.playback.UnsupportedFormatException
import com.pureplay.player.domain.safety.GuardResult
import com.pureplay.player.domain.safety.ReceiverCommand
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import com.pureplay.player.domain.safety.SafetyPolicy
import com.pureplay.player.network.MediaUrlPublisher
import com.pureplay.player.network.ReceiverPorts
import com.pureplay.player.network.ReceiverSession
import com.pureplay.player.network.RemoteTransport
import com.pureplay.player.network.http.MediaHttpServer
import com.pureplay.player.network.http.MediaHttpServerTest.FileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

class MockReceiverTest {

    private lateinit var mock: MockReceiver
    private lateinit var server: MediaHttpServer
    private lateinit var guard: ReceiverSafetyGuard
    private val files = mutableListOf<File>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = mutableListOf<ReceiverSession>()

    private val prefix get() = "http://127.0.0.1:${server.port}/media/"

    private val publisher = object : MediaUrlPublisher {
        override val urlPrefix: String get() = prefix
        override fun publish(track: Track, mimeType: String): String {
            server.clear() // mirrors MediaPublisher.publish: only the current track is served
            val path = server.register(FileSource(File(track.uri), mimeType), track.fileName.substringAfterLast('.'))
            return "http://127.0.0.1:${server.port}$path"
        }
        override fun publishArtwork(track: Track): String {
            val bytes = artwork[track.fileName] ?: ByteArray(0)
            val path = server.register(object : com.pureplay.player.network.http.MediaSource {
                override val mimeType = "image/jpeg"
                override val sizeBytes get() = bytes.size.toLong()
                override fun openAt(offset: Long) = bytes.inputStream().apply { skip(offset) }
            }, "jpg", MediaHttpServer.ARTWORK_PREFIX)
            return "http://127.0.0.1:${server.port}$path"
        }
    }
    private val artwork = mutableMapOf<String, ByteArray>()

    @Before
    fun setUp() {
        mock = MockReceiver()
        server = MediaHttpServer().apply { start(InetAddress.getLoopbackAddress(), 0) }
        guard = ReceiverSafetyGuard(SafetyPolicy(maxCommandsPerSecond = 200, commandTimeoutMs = 3_000))
    }

    @After
    fun tearDown() {
        scope.cancel()
        sessions.forEach { it.close() }
        mock.close()
        server.stop()
        files.forEach { it.delete() }
    }

    private fun device(dlna: Boolean = true) = ReceiverDevice(
        id = "uuid:mock", host = "127.0.0.1", friendlyName = "Living Room", manufacturer = "Denon",
        modelName = "Denon AVR-X1800H", udn = "uuid:mock",
        avTransportControlUrl = if (dlna) mock.avTransportUrl else null,
        connectionManagerControlUrl = if (dlna) mock.connectionManagerUrl else null,
    )

    private fun track(name: String = "01 Pachai Nirame.flac", format: AudioFormat = AudioFormat.FLAC, size: Int = 512 * 1024): Track {
        val f = File.createTempFile("pureplay", "-" + name.replace(' ', '_')).apply { writeBytes(Random(name.hashCode()).nextBytes(size)); deleteOnExit() }
        files += f
        return Track(f.name, f.absolutePath, name, listOf("A.R. Rahman", "2000 - Alaipayuthey"), Track.titleFromFileName(name), "A. R. Rahman", "Alaipayuthey", 10_000, format)
    }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private suspend fun connect(dlna: Boolean = true): Pair<RemoteTransport, CopyOnWriteArrayList<TransportEvent>> {
        val s = ReceiverSession(device(dlna), guard, ReceiverPorts(heos = mock.heosPort, denon = mock.denonPort))
        s.open()
        sessions += s
        guard.beginSession(s, identityVerified = true, allowedMediaPrefix = prefix)
        val t = RemoteTransport(s, guard, publisher, pollIntervalMs = 100)
        val events = CopyOnWriteArrayList<TransportEvent>()
        scope.launch { t.events.collect { events += it } }
        delay(50)
        return t to events
    }

    private suspend fun eventually(timeoutMs: Long = 5_000, cond: () -> Boolean) {
        withTimeout(timeoutMs) { while (!cond()) delay(20) }
    }

    @Test
    fun `dlna playback delivers the original file byte for byte`() = runBlocking {
        val (t, _) = connect()
        assertEquals(TransportKind.DLNA, t.kind)
        val tr = track()
        val info = t.load(tr, 0, playWhenReady = true)
        assertEquals("PLAYING", mock.transportState)
        assertEquals(sha(File(tr.uri)), mock.lastDownloadSha256)
        assertEquals("audio/flac", info.servedMimeType)
        assertEquals(false, info.transcoded)
        assertEquals(true, info.formatVerifiedByReceiver)
        assertTrue(mock.dlnaActions.containsAll(listOf("SetAVTransportURI", "Play")))
        // DLNA is the playback transport; HEOS must not receive competing playback commands.
        assertTrue(mock.heosCommands.none { it.contains("play_stream") || it.contains("set_play_state") })
    }

    @Test
    fun `pause resume and seek`() = runBlocking {
        val (t, _) = connect()
        t.load(track(), 0, true)
        t.pause(); assertEquals("PAUSED_PLAYBACK", mock.transportState)
        t.play(); assertEquals("PLAYING", mock.transportState)
        t.seekTo(5_000); assertEquals(5_000L, mock.positionMs)
    }

    @Test
    fun `track completion is detected`() = runBlocking {
        val (t, events) = connect()
        t.load(track(), 0, true)
        eventually { events.any { it is TransportEvent.Status } }
        mock.advance(9_000)
        eventually { events.any { it is TransportEvent.Position && it.positionMs >= 9_000 } }
        mock.advance(1_000)
        eventually { events.contains(TransportEvent.Completed) }
    }

    @Test
    fun `user stop is not mistaken for completion`() = runBlocking {
        val (t, events) = connect()
        t.load(track(), 0, true)
        eventually { events.any { it is TransportEvent.Status } }
        t.stop()
        delay(400)
        assertFalse(events.contains(TransportEvent.Completed))
    }

    @Test
    fun `volume steps go through the guard in 0_5 dB absolute writes`() = runBlocking {
        connect()
        assertTrue(guard.execute(ReceiverCommand.VolumeStep(up = true)) is GuardResult.Ok)
        eventually { mock.volume == 30.5 }
        assertTrue("MV305" in mock.denonCommands)
        delay(200)
        assertTrue(guard.execute(ReceiverCommand.VolumeStep(up = false)) is GuardResult.Ok)
        eventually { mock.volume == 30.0 }
    }

    @Test
    fun `overlay volume source follows the receiver echo not the command`() = runBlocking {
        connect()
        guard.execute(ReceiverCommand.QueryVolume)
        eventually { guard.volumeFlow.value?.absolute == 30.0 }
        assertTrue(guard.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        eventually { guard.volumeFlow.value?.absolute == 30.5 }
        // Receiver stops answering: a further write is sent but nothing new is published.
        delay(200)
        mock.denonSilent = true
        guard.execute(ReceiverCommand.VolumeStep(true))
        delay(300)
        assertEquals(30.5, guard.volumeFlow.value!!.absolute, 0.0)
    }

    @Test
    fun `receiver enforced volume limit is respected`() = runBlocking {
        mock.receiverMaxVolume = 50.0
        mock.volume = 49.5
        connect()
        assertTrue(guard.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        eventually { mock.volume == 50.0 }
        delay(200)
        assertTrue(guard.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Rejected)
        assertEquals(50.0, guard.effectiveCeiling, 0.0)
    }

    @Test
    fun `application ceiling holds even when the receiver allows more`() = runBlocking {
        mock.volume = 74.0
        connect()
        repeat(6) { guard.execute(ReceiverCommand.VolumeStep(true)); delay(200) }
        assertEquals(75.0, mock.volume, 0.0)
        assertTrue(mock.denonCommands.none { it.startsWith("MV") && it != "MV?" && it != "MVDOWN" && (it.removePrefix("MV").let { v -> (if (v.length == 3) v.take(2).toDouble() + .5 else v.toDouble()) > 75.0 }) })
    }

    @Test
    fun `external volume change is observed and used`() = runBlocking {
        connect()
        guard.execute(ReceiverCommand.QueryVolume)
        mock.externalVolumeChange(20.0)
        eventually { guard.currentVolume?.absolute == 20.0 }
        delay(200)
        guard.execute(ReceiverCommand.VolumeStep(true))
        eventually { mock.volume == 20.5 }
    }

    @Test
    fun `rapid hardware volume presses cannot cause a jump`() = runBlocking {
        connect()
        val start = mock.volume
        repeat(30) { guard.execute(ReceiverCommand.VolumeStep(true)) }
        delay(300)
        assertTrue("volume rose by ${mock.volume - start}", mock.volume - start <= 1.0)
    }

    @Test
    fun `silent volume channel fails closed`() = runBlocking {
        mock.denonSilent = true
        connect()
        val r = guard.execute(ReceiverCommand.VolumeStep(true))
        assertTrue(r is GuardResult.Rejected)
        assertTrue(mock.denonCommands.none { it.matches(Regex("MV\\d+")) })
    }

    @Test
    fun `delayed receiver responses beyond the timeout fail the command`() = runBlocking {
        val g = ReceiverSafetyGuard(SafetyPolicy(commandTimeoutMs = 300, maxCommandsPerSecond = 200))
        guard = g
        val (t, _) = connect()
        mock.dlnaDelayMs = 1_000
        try {
            t.load(track(), 0, true)
            fail("expected failure")
        } catch (e: IOException) {
            assertTrue(e.message!!.isNotBlank())
        }
        mock.dlnaDelayMs = 100
        t.load(track("02 Snehithane.flac"), 0, true)
        assertEquals("PLAYING", mock.transportState)
    }

    @Test
    fun `malformed heos lines are ignored and the session keeps working`() = runBlocking {
        val (t, _) = connect(dlna = false)
        mock.heosMalformedNext = true
        t.load(track(), 0, playWhenReady = true)
        assertEquals("PLAYING", mock.transportState)
    }

    @Test
    fun `heos url playback defers loading until play and reports progress and completion`() = runBlocking {
        val (t, events) = connect(dlna = false)
        assertEquals(TransportKind.HEOS, t.kind)
        assertFalse(t.canSeek)
        val tr = track()
        t.load(tr, 0, playWhenReady = false)
        assertTrue(mock.heosCommands.none { it.contains("play_stream") })
        t.play()
        assertTrue(mock.heosCommands.any { it.startsWith("heos://browse/play_stream?pid=${mock.pid}&url=http://127.0.0.1") })
        assertEquals(sha(File(tr.uri)), mock.lastDownloadSha256)
        mock.advance(4_000)
        eventually { events.any { it is TransportEvent.Position && it.positionMs == 4_000L } }
        mock.advance(6_000)
        eventually { events.contains(TransportEvent.Completed) }
    }

    @Test
    fun `seek over heos is unsupported`() = runBlocking {
        val (t, _) = connect(dlna = false)
        t.load(track(), 0, true)
        try { t.seekTo(1_000); fail() } catch (_: UnsupportedOperationException) {}
    }

    @Test
    fun `unsupported formats are refused without transcoding or sending anything`() = runBlocking {
        val (t, _) = connect()
        val before = mock.dlnaActions.size
        try {
            t.load(track("01 Track.dsf", AudioFormat.DSF), 0, true)
            fail("expected UnsupportedFormatException")
        } catch (e: UnsupportedFormatException) {
            assertTrue(e.message!!.contains("does not transcode"))
        }
        assertEquals(before, mock.dlnaActions.size)
        assertEquals(0, server.registeredCount)
    }

    @Test
    fun `disconnection is reported and volume state is invalidated`() = runBlocking {
        val (t, events) = connect()
        t.load(track(), 0, true)
        guard.execute(ReceiverCommand.QueryVolume)
        assertNotNull(guard.currentVolume)
        mock.dropConnections()
        eventually { events.any { it is TransportEvent.Error } }
        eventually { guard.currentVolume == null }
    }

    @Test
    fun `reconnection never sends playback or volume commands by itself`() = runBlocking {
        val (t, _) = connect()
        t.load(track(), 0, true)
        t.pause()
        mock.dropConnections()
        guard.endSession()
        delay(200)
        val heosBefore = mock.heosCommands.size
        val denonBefore = mock.denonCommands.size
        val dlnaBefore = mock.dlnaActions.size
        connect()
        delay(300)
        assertNull(guard.currentVolume)
        assertEquals(listOf("heos://player/get_players", "heos://system/register_for_change_events?enable=on"), mock.heosCommands.drop(heosBefore))
        assertEquals(denonBefore, mock.denonCommands.size)
        assertEquals(dlnaBefore, mock.dlnaActions.size)
        assertEquals("PAUSED_PLAYBACK", mock.transportState)
    }

    @Test
    fun `unknown heos commands are rejected before sending`() = runBlocking {
        val c = com.pureplay.player.network.heos.HeosClient("127.0.0.1", mock.heosPort)
        c.connect()
        try {
            c.send("heos://system/reboot")
            fail()
        } catch (e: com.pureplay.player.network.heos.HeosException) {
            assertTrue(e.message!!.contains("allowlisted"))
        } finally { c.close() }
        assertTrue(mock.heosCommands.none { it.contains("reboot") })
    }

    @Test
    fun `dlna seeks forward and backward with REL_TIME for FLAC WAV and ALAC while playing and paused`() = runBlocking {
        val (t, events) = connect()
        listOf("01 Pachai Nirame.flac" to AudioFormat.FLAC, "02 Snehithane.wav" to AudioFormat.WAV, "03 Yaro Yarodi.m4a" to AudioFormat.ALAC).forEach { (name, fmt) ->
            val tr = track(name, fmt)
            t.load(tr, 0, playWhenReady = true)
            assertEquals(sha(File(tr.uri)), mock.lastDownloadSha256)       // original bytes, no transcoding
            t.seekTo(7_000); assertEquals(7_000L, mock.positionMs)         // forward while playing
            assertEquals("PLAYING", mock.transportState)
            t.pause()
            t.seekTo(2_000); assertEquals(2_000L, mock.positionMs)         // backward while paused
            assertEquals("PAUSED_PLAYBACK", mock.transportState)           // play state preserved
            t.play()
        }
        assertEquals(6, mock.dlnaActions.count { it == "Seek" })
        // Receiver-confirmed position comes back through polling.
        mock.positionMs = 3_000
        eventually { events.any { it is TransportEvent.Position && it.positionMs == 3_000L } }
        // Seeking never produced a volume command.
        assertTrue(mock.denonCommands.none { it != "MV?" })
        assertTrue(mock.heosCommands.none { it.contains("volume") })
    }

    @Test
    fun `seek after disconnection fails cleanly without commands`() = runBlocking {
        val (t, _) = connect()
        t.load(track(), 0, true)
        mock.dropConnections()
        guard.endSession()
        val before = mock.dlnaActions.size
        try { t.seekTo(5_000); fail("expected failure") } catch (e: IOException) { assertTrue(e.message!!.contains("safety guard")) }
        assertEquals(before, mock.dlnaActions.size)
    }

    @Test
    fun `seek flooding is rate limited by the guard`() = runBlocking {
        guard = ReceiverSafetyGuard(SafetyPolicy(maxCommandsPerSecond = 5))
        val (t, _) = connect()
        t.load(track(), 0, true)
        val outcomes = (1..10).map { i -> runCatching { t.seekTo(i * 500L) }.isSuccess }
        assertTrue(outcomes.count { !it } > 0)
        assertTrue(mock.dlnaActions.count { it == "Seek" } < 10)
    }

    private fun artUrlFromMetadata(): String? =
        Regex("<upnp:albumArtURI[^>]*>(.*?)</upnp:albumArtURI>").find(mock.lastMetadata.orEmpty())?.groupValues?.get(1)?.replace("&amp;", "&")

    private fun fetch(url: String): Pair<Int, String?> {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        return try { c.responseCode to c.contentType } finally { c.disconnect() }
    }

    @Test
    fun `dlna metadata carries a fetchable artwork url that changes with the track`() = runBlocking {
        val (t, _) = connect()
        val roja = track("01 Chinna Chinna Aasai.flac")
        artwork[roja.fileName] = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
        t.load(roja, 0, true)
        val first = artUrlFromMetadata()!!
        assertTrue(first.matches(Regex("http://127\\.0\\.0\\.1:\\d+/artwork/[A-Za-z0-9_-]{22}\\.jpg")))
        assertEquals(200 to "image/jpeg", fetch(first))
        assertEquals(sha(File(roja.uri)), mock.lastDownloadSha256) // audio bytes unchanged

        val noArt = track("02 Kadhal Rojave.flac")
        t.load(noArt, 0, true)
        val second = artUrlFromMetadata()!!
        assertTrue(second != first)
        assertEquals(404, fetch(first).first)   // previous track's artwork revoked
        assertEquals(404, fetch(second).first)  // missing artwork handled as 404
        assertTrue(mock.denonCommands.none { it != "MV?" })
    }

    @Test
    fun `heos play url sends no artwork parameters`() = runBlocking {
        val (t, _) = connect(dlna = false)
        t.load(track(), 0, true)
        val cmd = mock.heosCommands.single { it.startsWith("heos://browse/play_stream") }
        assertTrue(cmd.matches(Regex("heos://browse/play_stream\\?pid=-?\\d+&url=http://127\\.0\\.0\\.1:\\d+/media/[A-Za-z0-9_-]{22}\\.flac")))
    }
}
