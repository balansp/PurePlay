package com.pureplay.player.domain.safety

import com.pureplay.player.domain.soundmode.SoundMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ReceiverSafetyGuardTest {

    private var clock = 1_000_000L
    private val prefix = "http://192.168.1.20:4000/media/"

    /** Records approved commands; simulates a receiver with a reported volume. */
    private inner class FakePort(var reportedVolume: Double? = 40.0, override val absoluteVolumeAvailable: Boolean = true) : ReceiverControlPort {
        val performed = mutableListOf<ApprovedCommand>()
        var failNext: Exception? = null
        var hangOn: ApprovedCommand? = null
        var queryFailures = 0
        lateinit var guard: ReceiverSafetyGuard

        override suspend fun perform(command: ApprovedCommand): Any? {
            performed += command
            failNext?.let { failNext = null; throw it }
            if (hangOn == command) CompletableDeferred<Unit>().await()
            if (command is ApprovedCommand.Query && command.command == ReceiverCommand.QueryVolume) {
                if (queryFailures-- > 0) throw IOException("no reply")
                reportedVolume?.let { guard.observeVolume(it) }
                return reportedVolume
            }
            if (command is ApprovedCommand.Query) {
                if (queryFailures-- > 0) throw IOException("no reply")
                return "PLAYING"
            }
            return Unit
        }
        val volumeWrites get() = performed.filterIsInstance<ApprovedCommand.AbsoluteVolume>().map { it.write.targetAbsolute }
    }

    private fun setup(port: FakePort = FakePort(), verified: Boolean = true, policy: SafetyPolicy = SafetyPolicy()): Pair<ReceiverSafetyGuard, FakePort> {
        val g = ReceiverSafetyGuard(policy) { clock }
        port.guard = g
        g.beginSession(port, verified, prefix)
        return g to port
    }

    private fun tick(ms: Long = 1_000) { clock += ms }

    @Test
    fun `volume scale conversion matches the Denon MV protocol`() {
        assertEquals("45", DenonVolumeScale.encode(45.0))
        assertEquals("455", DenonVolumeScale.encode(45.5))
        assertEquals("05", DenonVolumeScale.encode(5.0))
        assertEquals("055", DenonVolumeScale.encode(5.5))
        assertEquals(45.5, DenonVolumeScale.decode("455")!!, 0.0)
        assertEquals(80.0, DenonVolumeScale.decode("80")!!, 0.0)
        assertEquals(null, DenonVolumeScale.decode("99"))
        assertEquals(null, DenonVolumeScale.decode("4"))
        assertEquals(null, DenonVolumeScale.decode("457"))
        assertEquals(null, DenonVolumeScale.decode("ab"))
        assertEquals(-5.0, DenonVolumeScale.toDecibels(75.0), 0.0)
        assertEquals(0.0, DenonVolumeScale.toDecibels(80.0), 0.0)
        assertEquals(75.0, DenonVolumeScale.snapDown(75.3), 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `policy ceiling cannot be raised above 75`() { SafetyPolicy(volumeCeiling = 80.0) }

    @Test
    fun `volume up uses a 0_5 step from a fresh reading`() = runTest {
        val (g, port) = setup()
        g.observeVolume(40.0)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(up = true)) is GuardResult.Ok)
        assertEquals(listOf(40.5), port.volumeWrites)
    }

    @Test
    fun `volume up never exceeds the 75 ceiling`() = runTest {
        val (g, port) = setup()
        g.observeVolume(74.5)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        tick()
        g.observeVolume(75.0)
        val r = g.execute(ReceiverCommand.VolumeStep(true))
        assertTrue(r is GuardResult.Rejected)
        assertEquals(listOf(75.0), port.volumeWrites)
    }

    @Test
    fun `at or above ceiling only reduction is allowed`() = runTest {
        val (g, port) = setup()
        g.observeVolume(80.0) // set externally, e.g. by the physical remote
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Rejected)
        tick()
        g.observeVolume(80.0)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(false)) is GuardResult.Ok)
        assertEquals(listOf(79.5), port.volumeWrites)
    }

    @Test
    fun `lower receiver-configured limit is respected`() = runTest {
        val (g, port) = setup()
        g.observeVolume(59.5, maxAbsolute = 60.0)
        assertEquals(60.0, g.effectiveCeiling, 0.0)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        tick(); g.observeVolume(60.0)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Rejected)
        assertEquals(listOf(60.0), port.volumeWrites)
    }

    @Test
    fun `stale volume is refreshed before an increase and unknown volume refuses increase`() = runTest {
        val port = FakePort(reportedVolume = 30.0)
        val (g, _) = setup(port)
        g.observeVolume(70.0)
        tick(5_000) // stale
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        // Increase is computed from the fresh reading (30), not the stale one (70).
        assertEquals(listOf(30.5), port.volumeWrites)

        tick(5_000)
        port.reportedVolume = null
        g.invalidateVolume()
        val r = g.execute(ReceiverCommand.VolumeStep(true))
        assertTrue(r is GuardResult.Rejected)
        assertEquals(1, port.volumeWrites.size)
    }

    @Test
    fun `volume down with unknown volume uses a relative step down`() = runTest {
        val port = FakePort(reportedVolume = null)
        val (g, _) = setup(port)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(false)) is GuardResult.Ok)
        assertEquals(ApprovedCommand.StepDown, port.performed.last())
    }

    @Test
    fun `increase is refused without an absolute volume channel`() = runTest {
        val (g, port) = setup(FakePort(absoluteVolumeAvailable = false))
        g.observeVolume(20.0)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Rejected)
        assertTrue(port.volumeWrites.isEmpty())
    }

    @Test
    fun `rapid volume button events are dropped not queued`() = runTest {
        val (g, port) = setup()
        g.observeVolume(40.0)
        val results = (1..10).map { g.execute(ReceiverCommand.VolumeStep(true)) }
        assertEquals(1, results.count { it is GuardResult.Ok })
        assertEquals(listOf(40.5), port.volumeWrites)
        tick(200)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        assertEquals(listOf(40.5, 41.0), port.volumeWrites)
    }

    @Test
    fun `general command rate is limited`() = runTest {
        val (g, _) = setup()
        val results = (1..15).map { g.execute(ReceiverCommand.QueryTransportState) }
        assertEquals(10, results.count { it is GuardResult.Ok })
        tick(1_000)
        assertTrue(g.execute(ReceiverCommand.QueryTransportState) is GuardResult.Ok)
    }

    @Test
    fun `unverified identity rejects everything`() = runTest {
        val (g, port) = setup(verified = false)
        assertTrue(g.execute(ReceiverCommand.Play) is GuardResult.Rejected)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(false)) is GuardResult.Rejected)
        assertTrue(port.performed.isEmpty())
    }

    @Test
    fun `media URLs must be PurePlay URLs and metadata must be well formed`() = runTest {
        val (g, port) = setup()
        val ok = ReceiverCommand.LoadMedia(prefix + "abc.flac", "audio/flac", "Song", null, null, null)
        assertTrue(g.execute(ok) is GuardResult.Ok)
        assertTrue(g.execute(ok.copy(url = "http://evil/x.flac")) is GuardResult.Rejected)
        assertTrue(g.execute(ok.copy(url = prefix + "a b.flac")) is GuardResult.Rejected)
        assertTrue(g.execute(ok.copy(mimeType = "audio/flac\r\nX: y")) is GuardResult.Rejected)
        assertTrue(g.execute(ok.copy(title = "a\nb")) is GuardResult.Rejected)
        assertTrue(g.execute(ReceiverCommand.Seek(-1)) is GuardResult.Rejected)
        assertEquals(1, port.performed.size)
    }

    @Test
    fun `ending a session discards commands waiting for the lock and clears volume`() = runTest {
        val port = FakePort()
        val (g, _) = setup(port)
        port.hangOn = ApprovedCommand.Transport(ReceiverCommand.Play)
        val blocked = async { g.execute(ReceiverCommand.Play) }
        yield()
        val waiting = async { g.execute(ReceiverCommand.Pause) }
        yield()
        g.observeVolume(50.0)
        g.endSession()
        blocked.cancel()
        assertTrue(waiting.await() is GuardResult.Rejected)
        assertEquals(null, g.currentVolume)
        assertFalse(port.performed.any { it == ApprovedCommand.Transport(ReceiverCommand.Pause) })
    }

    @Test
    fun `new session never restores previous volume`() = runTest {
        val (g, _) = setup()
        g.observeVolume(70.0)
        val port2 = FakePort(reportedVolume = null).also { it.guard = g }
        g.beginSession(port2, true, prefix)
        assertEquals(null, g.currentVolume)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Rejected)
    }

    @Test
    fun `transport commands time out and are not retried`() = runTest {
        val port = FakePort()
        val (g, _) = setup(port, policy = SafetyPolicy(commandTimeoutMs = 100))
        port.hangOn = ApprovedCommand.Transport(ReceiverCommand.Play)
        val r = g.execute(ReceiverCommand.Play)
        assertTrue(r is GuardResult.Failed)
        assertEquals(1, port.performed.size)
    }

    @Test
    fun `queries are retried with backoff a bounded number of times`() = runTest {
        val port = FakePort()
        val (g, _) = setup(port)
        port.queryFailures = 2
        assertTrue(g.execute(ReceiverCommand.QueryTransportState) is GuardResult.Ok)
        assertEquals(3, port.performed.size)
        port.queryFailures = 5
        assertTrue(g.execute(ReceiverCommand.QueryTransportState) is GuardResult.Failed)
        assertEquals(6, port.performed.size)
    }

    @Test
    fun `failed volume write invalidates volume so the next increase must re-read`() = runTest {
        val port = FakePort(reportedVolume = null)
        val (g, _) = setup(port)
        g.observeVolume(40.0)
        port.failNext = IOException("socket closed")
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Failed)
        assertEquals(null, g.currentVolume)
        tick(500)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Rejected)
    }

    @Test
    fun `external volume changes are used as the base for the next step`() = runTest {
        val (g, port) = setup()
        g.observeVolume(40.0)
        g.execute(ReceiverCommand.VolumeStep(true))
        tick(500)
        g.observeVolume(30.0) // someone turned it down with the remote
        g.execute(ReceiverCommand.VolumeStep(true))
        assertEquals(listOf(40.5, 30.5), port.volumeWrites)
    }

    @Test
    fun `published volume is receiver-confirmed only, never the optimistic write`() = runTest {
        val (g, port) = setup()
        g.observeVolume(40.0)
        assertTrue(g.execute(ReceiverCommand.VolumeStep(true)) is GuardResult.Ok)
        assertEquals(listOf(40.5), port.volumeWrites)
        // The step base moved, but nothing is published until the receiver reports it.
        assertEquals(40.5, g.currentVolume!!.absolute, 0.0)
        assertEquals(40.0, g.volumeFlow.value!!.absolute, 0.0)
        g.observeVolume(40.5) // receiver MV405 echo
        assertEquals(40.5, g.volumeFlow.value!!.absolute, 0.0)
    }

    @Test
    fun `published volume clears on failed write, invalidation and session end`() = runTest {
        val (g, port) = setup()
        g.observeVolume(40.0)
        port.failNext = IOException("socket closed")
        g.execute(ReceiverCommand.VolumeStep(true))
        assertEquals(null, g.volumeFlow.value)

        tick(); g.observeVolume(41.0)
        g.invalidateVolume()
        assertEquals(null, g.volumeFlow.value)

        g.observeVolume(41.0)
        g.endSession()
        assertEquals(null, g.volumeFlow.value)
    }

    @Test
    fun `receiver limit report republishes volume with the lower ceiling`() = runTest {
        val (g, _) = setup()
        g.observeVolume(45.0)
        assertEquals(75.0, g.effectiveCeiling, 0.0)
        g.observeMaxVolume(60.0)
        assertEquals(60.0, g.volumeFlow.value!!.maxAbsolute!!, 0.0)
        assertEquals(60.0, g.effectiveCeiling, 0.0)
        assertEquals(75.0, g.applicationCeiling, 0.0)
    }

    @Test
    fun `volume is never written by non-volume commands`() = runTest {
        val (g, port) = setup()
        g.observeVolume(40.0)
        g.execute(ReceiverCommand.LoadMedia(prefix + "a.flac", "audio/flac", "t", null, null, null))
        g.execute(ReceiverCommand.Play)
        g.execute(ReceiverCommand.Stop)
        delay(10)
        assertTrue(port.volumeWrites.isEmpty())
    }

    @Test
    fun `artwork url must be a PurePlay artwork url`() = runTest {
        val (g, port) = setup()
        val base = ReceiverCommand.LoadMedia(prefix + "abc.flac", "audio/flac", "Song", null, null, null)
        assertTrue(g.execute(base.copy(artUrl = "http://192.168.1.20:4000/artwork/abc.jpg")) is GuardResult.Ok)
        assertTrue(g.execute(base.copy(artUrl = "http://evil/artwork/abc.jpg")) is GuardResult.Rejected)
        assertTrue(g.execute(base.copy(artUrl = "http://192.168.1.20:4000/media/abc.flac")) is GuardResult.Rejected)
        assertTrue(g.execute(base.copy(artUrl = "http://192.168.1.20:4000/artwork/a b.jpg")) is GuardResult.Rejected)
        assertEquals(1, port.performed.size)
    }

    @Test
    fun `sound mode changes are allowlisted, rate limited, single shot and never touch volume`() = runTest {
        val (g, port) = setup()
        // No documented command (receiver-reported only): refused before reaching the port.
        assertTrue(g.execute(ReceiverCommand.SetSoundMode(SoundMode.DTS_VIRTUAL_X)) is GuardResult.Rejected)
        assertTrue(port.performed.isEmpty())

        assertTrue(g.execute(ReceiverCommand.SetSoundMode(SoundMode.STEREO)) is GuardResult.Ok)
        assertEquals(listOf<ApprovedCommand>(ApprovedCommand.SetSoundMode("STEREO")), port.performed)
        tick(500)
        val flood = g.execute(ReceiverCommand.SetSoundMode(SoundMode.DIRECT))
        assertTrue(flood is GuardResult.Rejected && flood.reason.contains("rate limited"))

        tick(1_000)
        port.failNext = IOException("broken pipe")
        assertTrue(g.execute(ReceiverCommand.SetSoundMode(SoundMode.DIRECT)) is GuardResult.Failed)
        assertEquals(2, port.performed.count { it is ApprovedCommand.SetSoundMode }) // not retried
        assertTrue(port.volumeWrites.isEmpty())
        assertTrue(port.performed.none { it is ApprovedCommand.StepDown })
        assertEquals(40.0, port.reportedVolume)
    }

    @Test
    fun `sound mode needs a verified session and the denon control channel`() = runTest {
        val (g, port) = setup(FakePort(absoluteVolumeAvailable = false))
        assertTrue(g.execute(ReceiverCommand.SetSoundMode(SoundMode.STEREO)) is GuardResult.Rejected)
        assertTrue(g.execute(ReceiverCommand.QuerySoundMode) is GuardResult.Rejected)
        val (unverified, p2) = setup(verified = false)
        assertTrue(unverified.execute(ReceiverCommand.SetSoundMode(SoundMode.STEREO)) is GuardResult.Rejected)
        val (ended, p3) = setup()
        ended.endSession()
        assertTrue(ended.execute(ReceiverCommand.SetSoundMode(SoundMode.STEREO)) is GuardResult.Rejected)
        assertTrue(port.performed.isEmpty() && p2.performed.isEmpty() && p3.performed.isEmpty())
    }

    @Test
    fun `sound mode reports map to the applied processing, not the source format`() {
        assertEquals(SoundMode.STEREO, SoundMode.fromRaw("STEREO"))
        assertEquals(SoundMode.DIRECT, SoundMode.fromRaw("DSD DIRECT"))
        assertEquals(SoundMode.PURE_DIRECT, SoundMode.fromRaw("PURE DIRECT"))
        assertEquals(SoundMode.DOLBY_SURROUND, SoundMode.fromRaw("DOLBY AUDIO-DSUR"))
        assertEquals(SoundMode.DOLBY_SURROUND, SoundMode.fromRaw("DTS HD+DSUR"))
        assertEquals(SoundMode.DTS_NEURAL_X, SoundMode.fromRaw("NEURAL:X"))
        assertEquals(SoundMode.DTS_NEURAL_X, SoundMode.fromRaw("DOLBY AUDIO-DD+ +NERUAL:X"))
        assertEquals(SoundMode.DTS_VIRTUAL_X, SoundMode.fromRaw("M CH IN+VIRTUAL:X"))
        assertEquals(SoundMode.MULTI_CH_STEREO, SoundMode.fromRaw("MCH STEREO"))
        assertEquals(SoundMode.VIDEO_GAME, SoundMode.fromRaw(" video game "))
        // Dolby Surround applied to stereo PCM is never shown as Atmos; unknown reports stay verbatim.
        assertEquals("Dolby Surround", SoundMode.label("DOLBY AUDIO-DSUR"))
        assertEquals(null, SoundMode.fromRaw("DOLBY ATMOS"))
        assertEquals("MPEG-H", SoundMode.label("MPEG-H"))
        assertEquals(null, SoundMode.label(""))
        assertTrue(SoundMode.COMMANDS.none { it.startsWith("QUICK") || it == "LEFT" || it == "RIGHT" })
    }
}
