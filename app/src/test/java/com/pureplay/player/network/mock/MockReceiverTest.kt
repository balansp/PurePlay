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
import com.pureplay.player.domain.soundmode.SoundMode
import com.pureplay.player.ui.playlist.text
import com.pureplay.player.domain.soundmode.SoundModeResult
import com.pureplay.player.domain.soundmode.SoundModeSync
import com.pureplay.player.network.MediaUrlPublisher
import com.pureplay.player.network.ReceiverPorts
import com.pureplay.player.network.ReceiverSession
import com.pureplay.player.network.RemoteTransport
import com.pureplay.player.network.http.MediaHttpServer
import com.pureplay.player.network.http.MediaHttpServerTest.FileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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

    // ---------------- Sound mode (Denon MS) ----------------

    private suspend fun soundSession(ackMs: Long = 2_000): Pair<ReceiverSession, SoundModeSync> {
        connect()
        val s = sessions.last()
        return s to SoundModeSync(guard, s.soundMode, ackTimeoutMs = ackMs)
    }

    private val volumeWrites get() = mock.denonCommands.filter { it.startsWith("MV") && it != "MV?" }
    private val modeWrites get() = mock.denonCommands.filter { it.startsWith("MS") && it != "MS?" }

    @Test
    fun `current sound mode is queried and parsed without changing it`() = runBlocking {
        mock.soundMode = "DOLBY AUDIO-DSUR"
        val (s, sync) = soundSession()
        assertEquals("DOLBY AUDIO-DSUR", sync.refresh())
        assertEquals("DOLBY AUDIO-DSUR", s.soundMode.value)
        assertEquals(SoundMode.DOLBY_SURROUND, SoundMode.fromRaw(s.soundMode.value))
        assertEquals(listOf("MS?"), mock.denonCommands.filter { it.startsWith("MS") })
    }

    @Test
    fun `selection is confirmed by the receiver event and never touches volume`() = runBlocking {
        val (s, sync) = soundSession()
        sync.refresh()
        val r = sync.select(SoundMode.DOLBY_SURROUND)
        assertEquals(SoundModeResult.Confirmed("DOLBY AUDIO-DSUR"), r)
        assertEquals("DOLBY AUDIO-DSUR", s.soundMode.value)
        assertEquals(listOf("MSDOLBY DIGITAL"), modeWrites)
        assertTrue(volumeWrites.isEmpty())
        assertEquals(30.0, mock.volume, 0.0)
        assertNull(sync.pending.value)
    }

    @Test
    fun `dts surround is confirmed by whichever dts upmixer the receiver applies`() = runBlocking {
        mock.dtsUpmix = "VIRTUAL:X"
        val (s, sync) = soundSession()
        sync.refresh()
        assertTrue(sync.select(SoundMode.DTS_NEURAL_X) is SoundModeResult.Confirmed)
        assertEquals(SoundMode.DTS_VIRTUAL_X, SoundMode.fromRaw(s.soundMode.value))
    }

    @Test
    fun `refused mode fails gracefully and shows the receiver's actual mode`() = runBlocking {
        mock.refusedSoundModes += "PURE DIRECT"
        val (s, sync) = soundSession(ackMs = 300)
        sync.refresh()
        val r = sync.select(SoundMode.PURE_DIRECT)
        assertTrue(r is SoundModeResult.Failed && r.reason.contains("receiver reports Stereo"))
        assertEquals("STEREO", s.soundMode.value)
        assertEquals(listOf("MSPURE DIRECT"), modeWrites) // never retried or restored
        assertEquals(sync.error.value, (r as SoundModeResult.Failed).reason)
    }

    @Test
    fun `missing event falls back to one MS query for acknowledgement`() = runBlocking {
        mock.soundModeEventsSilent = true
        val (_, sync) = soundSession(ackMs = 300)
        sync.refresh()
        assertEquals(SoundModeResult.Confirmed("JAZZ CLUB"), sync.select(SoundMode.JAZZ_CLUB))
        assertEquals(2, mock.denonCommands.count { it == "MS?" })
    }

    @Test
    fun `command timeout without any receiver response fails cleanly`() = runBlocking {
        guard = ReceiverSafetyGuard(SafetyPolicy(maxCommandsPerSecond = 200, commandTimeoutMs = 1_000, maxQueryRetries = 0))
        val (_, sync) = soundSession(ackMs = 200)
        sync.refresh()
        mock.denonSilent = true
        val r = sync.select(SoundMode.MATRIX)
        assertEquals(SoundModeResult.Failed("No response from receiver"), r)
        assertNull(sync.pending.value)
    }

    @Test
    fun `external changes from the remote are reported including unknown modes`() = runBlocking {
        val (s, sync) = soundSession()
        sync.refresh()
        mock.externalSoundModeChange("ROCK ARENA")
        eventually { s.soundMode.value == "ROCK ARENA" }
        mock.externalSoundModeChange("DOLBY ATMOS")
        eventually { s.soundMode.value == "DOLBY ATMOS" }
        assertNull(SoundMode.fromRaw("DOLBY ATMOS"))
        assertEquals("DOLBY ATMOS", SoundMode.label(s.soundMode.value)) // raw kept, never mapped to a guess
        assertTrue(modeWrites.isEmpty())
    }

    @Test
    fun `rapid selections send one command and later ones are dropped`() = runBlocking {
        val (_, sync) = soundSession()
        sync.refresh()
        val a = async { sync.select(SoundMode.MATRIX) }
        val b = async { sync.select(SoundMode.ROCK_ARENA) }
        val results = listOf(a.await(), b.await())
        assertTrue(SoundModeResult.Busy in results)
        assertEquals(1, modeWrites.size)
        // Still inside the guard's 1 s window: dropped, not queued.
        val c = sync.select(SoundMode.JAZZ_CLUB)
        assertTrue(c is SoundModeResult.Failed && c.reason.contains("rate limited"))
        assertEquals(1, modeWrites.size)
    }

    @Test
    fun `disconnection clears the mode and reconnection only reads it`() = runBlocking {
        val (s, sync) = soundSession()
        sync.refresh()
        mock.dropConnections()
        eventually { s.soundMode.value == null }
        assertEquals(SoundModeResult.Failed("Sound mode unavailable"), sync.select(SoundMode.STEREO))
        guard.endSession()
        assertTrue(guard.execute(ReceiverCommand.SetSoundMode(SoundMode.MATRIX)) is GuardResult.Rejected)
        val (s2, sync2) = soundSession()
        assertEquals("STEREO", sync2.refresh())
        assertEquals("STEREO", s2.soundMode.value)
        assertTrue(modeWrites.isEmpty())
        assertTrue(volumeWrites.isEmpty())
    }

    @Test
    fun `sound mode change leaves lossless playback untouched`() = runBlocking {
        val (t, _) = connect()
        val sync = SoundModeSync(guard, sessions.last().soundMode)
        val tr = track()
        t.load(tr, 0, true)
        eventually { mock.transportState == "PLAYING" }
        val dlnaBefore = mock.dlnaActions.toList()
        sync.refresh()
        assertTrue(sync.select(SoundMode.MULTI_CH_STEREO) is SoundModeResult.Confirmed)
        assertEquals("PLAYING", mock.transportState)
        assertEquals(dlnaBefore, mock.dlnaActions.toList().take(dlnaBefore.size))
        assertTrue(mock.dlnaActions.drop(dlnaBefore.size).none { it == "SetAVTransportURI" || it == "Stop" || it == "Play" })
        assertEquals(sha(File(tr.uri)), mock.lastDownloadSha256)
        assertTrue(volumeWrites.isEmpty())
    }

    @Test
    fun `playlist interactions only issue playback commands and never touch volume`() = runBlocking {
        val (t, _) = connect()
        val queue = listOf(track("01 Pachai Nirame.flac"), track("02 Snehithane.flac"), track("03 Yaro Yarodi.flac"))
        val c = com.pureplay.player.domain.playback.PlaybackController(scope, com.pureplay.player.testutil.FakePersistence(), com.pureplay.player.domain.shuffle.ShuffleEngine(), t)
        c.restore()
        c.playNow(queue)                 // replace playlist
        c.playTrack(queue[2].id)         // tap a song
        c.next()                         // mini-player next
        c.togglePlayPause()              // mini-player pause
        c.removeTrack(queue[1].id)       // long-press remove
        c.togglePlayPause()
        delay(200)
        assertTrue(mock.denonCommands.none { it.startsWith("MV") && it != "MV?" })
        assertEquals(30.0, mock.volume, 0.0)
        assertTrue(queue.all { File(it.uri).exists() }) // removal never deletes the file
        assertEquals(2, c.state.value.queue.size)
    }

    // ---------------- Natural completion → playback history ----------------

    @Test
    fun `natural end is completion even when the renderer resets its position after stopping`() = runBlocking {
        for (dlna in listOf(true, false)) {
            mock.resetPositionOnEnd = true
            val (t, events) = connect(dlna)
            t.load(track("01 Aalochane.flac"), 0, true)
            if (!dlna) t.play()
            eventually { mock.transportState == "PLAYING" }
            delay(250) // receiver reported PLAYING
            mock.advance(6_000); delay(250)
            mock.advance(4_000)
            eventually { events.any { it == TransportEvent.Completed } }
            sessions.removeAt(sessions.lastIndex).close()
            guard.endSession()
        }
    }

    @Test
    fun `receiver stopping mid track is not completion`() = runBlocking {
        val (t, events) = connect()
        t.load(track(), 0, true)
        eventually { mock.transportState == "PLAYING" }
        delay(250)
        mock.advance(3_000); delay(250)
        mock.interruptPlayback()
        eventually { events.any { it == TransportEvent.Status(com.pureplay.player.domain.model.PlaybackStatus.STOPPED) } }
        assertTrue(events.none { it == TransportEvent.Completed })
    }

    @Test
    fun `history and summary follow natural completion, automatic advance, skips, shuffle and repeat`() = runBlocking {
        mock.resetPositionOnEnd = true
        val (t, _) = connect()
        val songs = listOf(track("01 Aalochane.flac"), track("02 Kanasalu.flac"), track("03 Belageddu.flac"))
        val c = com.pureplay.player.domain.playback.PlaybackController(scope, com.pureplay.player.testutil.FakePersistence(), com.pureplay.player.domain.shuffle.ShuffleEngine(Random(5)), t)
        c.restore()
        c.playNow(songs)
        suspend fun finishCurrent() {
            val id = c.state.value.playback.currentTrack!!.id
            eventually { mock.transportState == "PLAYING" && mock.currentUri != null }
            delay(250)
            mock.advance(10_000)
            // Advanced automatically and the controller operation finished (next target refreshed).
            eventually { c.state.value.let { s -> s.playback.currentTrack?.id.let { cur -> cur != id && cur != s.nextTrackId } } }
        }
        finishCurrent()
        // Recorded before advancing; summary and statuses update immediately.
        val ui = com.pureplay.player.ui.player.PlayerViewModel.toPlaylist(c.state.value)
        assertEquals("3 songs · 1 played · 2 remaining", ui.summary.text())
        val status = ui.entries.filterIsInstance<com.pureplay.player.domain.playlist.PlaylistEntry.Song>().associate { it.title to it.status }
        assertEquals(com.pureplay.player.domain.playlist.SongStatus.PLAYED, status["Aalochane"])
        assertEquals(com.pureplay.player.domain.playlist.SongStatus.PLAYING, status["Kanasalu"])
        assertEquals(com.pureplay.player.domain.playlist.SongStatus.NEXT, status["Belageddu"])
        // Manual skip is not completion.
        c.next()
        assertEquals(setOf(songs[0].id), c.state.value.completedIds)
        // Shuffle All + Repeat All: finishing the last song of the cycle starts a new one (history reset),
        // then completions accumulate again without duplicates.
        c.cycleShuffle(); c.cycleRepeat()
        finishCurrent()
        assertEquals(emptySet<String>(), c.state.value.completedIds)
        val first = c.state.value.playback.currentTrack!!.id
        finishCurrent()
        assertEquals(setOf(first), c.state.value.completedIds)
        assertTrue(volumeWrites.isEmpty())
    }

    // ---------------- Phone calls on the receiver ----------------

    @Test
    fun `phone call pauses and resumes the same receiver track over dlna and heos without volume or sound mode changes`() = runBlocking {
        for (dlna in listOf(true, false)) {
            val (t, _) = connect(dlna)
            val c = com.pureplay.player.domain.playback.PlaybackController(scope, com.pureplay.player.testutil.FakePersistence(), com.pureplay.player.domain.shuffle.ShuffleEngine(), t)
            c.restore()
            val songs = listOf(track("01 Aalochane.flac"), track("02 Kanasalu.flac"))
            c.playNow(songs)
            eventually { mock.transportState == "PLAYING" && c.state.value.playback.isPlaying }
            val uri = mock.currentUri
            c.onCallStateChanged(true)
            eventually { mock.transportState == "PAUSED_PLAYBACK" }
            c.onCallStateChanged(true) // OFFHOOK after RINGING
            c.onCallStateChanged(false)
            eventually { mock.transportState == "PLAYING" }
            assertEquals(uri, mock.currentUri) // same track, same stream; nothing reloaded
            assertTrue(mock.denonCommands.none { (it.startsWith("MV") && it != "MV?") || (it.startsWith("MS") && it != "MS?") })
            assertEquals(30.0, mock.volume, 0.0)
            sessions.removeAt(sessions.lastIndex).close()
            guard.endSession()
        }
    }

    @Test
    fun `receiver lost during a call is not resumed or reconnected for it`() = runBlocking {
        val (t, _) = connect()
        val c = com.pureplay.player.domain.playback.PlaybackController(scope, com.pureplay.player.testutil.FakePersistence(), com.pureplay.player.domain.shuffle.ShuffleEngine(), t)
        c.restore()
        c.playNow(listOf(track()))
        eventually { mock.transportState == "PLAYING" && c.state.value.playback.isPlaying }
        c.onCallStateChanged(true)
        eventually { mock.transportState == "PAUSED_PLAYBACK" }
        mock.dropConnections()
        eventually { c.state.value.playback.status == com.pureplay.player.domain.model.PlaybackStatus.ERROR }
        val before = mock.dlnaActions.size
        c.onCallStateChanged(false)
        delay(300)
        assertEquals(before, mock.dlnaActions.size)
        assertEquals("PAUSED_PLAYBACK", mock.transportState)
    }
}
