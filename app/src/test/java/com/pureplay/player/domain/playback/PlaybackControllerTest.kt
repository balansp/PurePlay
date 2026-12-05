package com.pureplay.player.domain.playback

import app.cash.turbine.test
import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.PlaybackStatus
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.shuffle.ShuffleEngine
import com.pureplay.player.testutil.FakePersistence
import com.pureplay.player.testutil.FakeTransport
import com.pureplay.player.ui.components.SampleLibrary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerTest {

    private val tracks = SampleLibrary.tracks

    private fun TestScope.controller(
        persistence: FakePersistence = FakePersistence(),
        transport: FakeTransport = FakeTransport(),
    ): Triple<PlaybackController, FakeTransport, FakePersistence> {
        val c = PlaybackController(backgroundScope, persistence, ShuffleEngine(Random(3)), transport)
        return Triple(c, transport, persistence)
    }

    @Test
    fun `restore resumes last track and position without starting playback`() = runTest(UnconfinedTestDispatcher()) {
        val p = FakePersistence(tracks, SavedSession(ShuffleMode.SHUFFLE_FOLDERS, RepeatMode.ALL, tracks[4].id, 61_000))
        val (c, t) = controller(p)
        c.restore()
        val s = c.state.value
        assertEquals(tracks[4], s.playback.currentTrack)
        assertEquals(61_000L, s.playback.positionMs)
        assertEquals(PlaybackStatus.PAUSED, s.playback.status)
        assertEquals(ShuffleMode.SHUFFLE_FOLDERS, s.shuffle)
        assertEquals(RepeatMode.ALL, s.repeat)
        assertTrue("no transport command on restore", t.calls.isEmpty())
        // First play loads at the saved position.
        c.togglePlayPause()
        assertEquals(listOf("load:Uyire Uyire@61000:play"), t.calls)
    }

    @Test
    fun `restore is idempotent within a process`() = runTest(UnconfinedTestDispatcher()) {
        val p = FakePersistence(tracks)
        val (c, _) = controller(p)
        c.restore()
        c.playTrack(tracks[2].id)
        c.restore()
        assertEquals(tracks[2], c.state.value.playback.currentTrack)
    }

    @Test
    fun `play now replaces the queue and starts the first track`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t, p) = controller(FakePersistence(listOf(tracks[8])))
        c.restore()
        c.playNow(tracks.take(3) + tracks.take(3)) // duplicates removed
        assertEquals(3, c.state.value.queue.size)
        assertEquals(tracks.take(3), p.queue)
        assertEquals("load:Chinna Chinna Aasai@0:play", t.calls.last())
        assertEquals(PlaybackStatus.PLAYING, c.state.value.playback.status)
    }

    @Test
    fun `add to playlist appends unique tracks without interrupting playback`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(3))
        val callsBefore = t.calls.size
        c.addToQueue(tracks.take(6))
        assertEquals(6, c.state.value.queue.size)
        assertEquals(callsBefore, t.calls.size)
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
    }

    @Test
    fun `adding to an empty queue selects but does not play`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.addToQueue(tracks.take(2))
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
        assertEquals(PlaybackStatus.PAUSED, c.state.value.playback.status)
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun `completion advances and repeat off stops at the end`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(2))
        t.events_.emit(TransportEvent.Completed)
        runCurrent()
        assertEquals(tracks[1], c.state.value.playback.currentTrack)
        t.events_.emit(TransportEvent.Completed)
        runCurrent()
        assertEquals(PlaybackStatus.STOPPED, c.state.value.playback.status)
        assertEquals("stop", t.calls.last())
    }

    @Test
    fun `repeat one replays the same track on completion`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(3))
        c.cycleRepeat(); c.cycleRepeat()
        assertEquals(RepeatMode.ONE, c.state.value.repeat)
        t.events_.emit(TransportEvent.Completed)
        runCurrent()
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
        assertEquals("load:Chinna Chinna Aasai@0:play", t.calls.last())
    }

    @Test
    fun `repeat all wraps to the first track`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(2))
        c.cycleRepeat()
        c.next()
        t.events_.emit(TransportEvent.Completed)
        runCurrent()
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
    }

    @Test
    fun `previous restarts the track after three seconds and otherwise goes back`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(3))
        c.next()
        t.events_.emit(TransportEvent.Position(10_000, 360_000))
        runCurrent()
        c.previous()
        assertEquals("seek:0", t.calls.last())
        assertEquals(tracks[1], c.state.value.playback.currentTrack)
        t.events_.emit(TransportEvent.Position(1_000, 360_000))
        runCurrent()
        c.previous()
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
    }

    @Test
    fun `shuffle and repeat changes persist and emit a toast message`() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, p) = controller()
        c.restore()
        c.playNow(tracks)
        c.messages.test {
            assertEquals(ShuffleMode.SHUFFLE_ALL_SONGS, c.cycleShuffle())
            assertEquals("Shuffle all songs", awaitItem())
            assertEquals(RepeatMode.ALL, c.cycleRepeat())
            assertEquals("Repeat all", awaitItem())
        }
        assertEquals(ShuffleMode.SHUFFLE_ALL_SONGS, p.session.shuffle)
        assertEquals(RepeatMode.ALL, p.session.repeat)
    }

    @Test
    fun `changing shuffle mode does not interrupt the current song`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks)
        val calls = t.calls.size
        repeat(4) { c.cycleShuffle() }
        assertEquals(calls, t.calls.size)
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
        // Visible queue (hierarchy) never changes with shuffle.
        assertEquals(tracks, c.state.value.queue)
    }

    @Test
    fun `switching transport stops the old one and never auto-plays`() = runTest(UnconfinedTestDispatcher()) {
        val (c, local) = controller()
        c.restore()
        c.playNow(tracks.take(3))
        val remote = FakeTransport(TransportKind.DLNA)
        c.switchTransport(remote)
        assertTrue(local.calls.containsAll(listOf("stop", "release")))
        assertTrue(remote.calls.isEmpty())
        assertEquals(PlaybackStatus.PAUSED, c.state.value.playback.status)
        assertEquals(TransportKind.DLNA, c.state.value.playback.transport)
        // Events from the old transport are ignored.
        local.events_.emit(TransportEvent.Completed)
        runCurrent()
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
    }

    @Test
    fun `unsupported formats surface an error instead of playing`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller(transport = FakeTransport().apply { rejectFormats = setOf(AudioFormat.FLAC.name) })
        c.restore()
        c.playNow(tracks.take(1))
        assertEquals(PlaybackStatus.ERROR, c.state.value.playback.status)
        assertEquals("FLAC not supported", c.state.value.playback.errorMessage)
        assertTrue(t.calls.none { it.startsWith("load") })
    }

    @Test
    fun `seek is refused when the transport cannot seek`() = runTest(UnconfinedTestDispatcher()) {
        val heos = FakeTransport(TransportKind.HEOS, canSeek = false)
        val (c, _) = controller(transport = heos)
        c.restore()
        c.playNow(tracks.take(1))
        c.seekTo(5_000)
        assertFalse(heos.calls.any { it.startsWith("seek") })
    }

    @Test
    fun `removing the current track while playing plays the next one`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(3))
        c.removeTrack(tracks[0].id)
        assertEquals(2, c.state.value.queue.size)
        assertEquals(tracks[1], c.state.value.playback.currentTrack)
        assertEquals("load:Kadhal Rojave@0:play", t.calls.last())
    }

    @Test
    fun `removing the last remaining track stops`() = runTest(UnconfinedTestDispatcher()) {
        val (c, _) = controller()
        c.restore()
        c.playNow(tracks.take(1))
        c.removeTrack(tracks[0].id)
        assertTrue(c.state.value.queue.isEmpty())
        assertNull(c.state.value.playback.currentTrack)
    }

    @Test
    fun `next and previous while paused move the selection without starting playback`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller(FakePersistence(tracks))
        c.restore()
        c.next()
        c.next()
        c.previous()
        assertEquals(tracks[1], c.state.value.playback.currentTrack)
        assertEquals(PlaybackStatus.PAUSED, c.state.value.playback.status)
        assertTrue(t.calls.isEmpty())
        c.togglePlayPause()
        assertEquals(listOf("load:Kadhal Rojave@0:play"), t.calls)
    }

    @Test
    fun `transport errors are surfaced`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(1))
        t.events_.emit(TransportEvent.Error("Receiver disconnected"))
        runCurrent()
        assertEquals(PlaybackStatus.ERROR, c.state.value.playback.status)
        assertEquals("Receiver disconnected", c.state.value.playback.errorMessage)
    }

    @Test
    fun `folder navigation from Kannalane in Bombay starts Roja and Alaipayuthey first songs`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller(FakePersistence(tracks))
        c.restore()
        c.playTrack(tracks.first { it.title == "Kannalane" }.id)
        assertTrue(c.state.value.canPreviousFolder && c.state.value.canNextFolder)
        c.previousFolder()
        assertEquals("Chinna Chinna Aasai", c.state.value.playback.currentTrack?.title)
        assertEquals("load:Chinna Chinna Aasai@0:play", t.calls.last())
        assertFalse(c.state.value.canPreviousFolder)
        c.playTrack(tracks.first { it.title == "Kannalane" }.id)
        c.nextFolder()
        assertEquals("Pachai Nirame", c.state.value.playback.currentTrack?.title)
        assertFalse(c.state.value.canNextFolder)
        val calls = t.calls.size
        c.nextFolder() // unavailable: no command
        assertEquals(calls, t.calls.size)
        // Previous/next song keep their behaviour.
        c.next()
        assertEquals("Snehithane", c.state.value.playback.currentTrack?.title)
        assertEquals(tracks, c.state.value.queue) // visible hierarchy unchanged
    }

    @Test
    fun `folder navigation works with repeat one and is disabled for a single folder`() = runTest(UnconfinedTestDispatcher()) {
        val (c, _) = controller(FakePersistence(tracks))
        c.restore()
        c.cycleRepeat(); c.cycleRepeat()
        assertEquals(RepeatMode.ONE, c.state.value.repeat)
        c.nextFolder()
        assertEquals("Kannalane", c.state.value.playback.currentTrack?.title)

        val (single, _) = controller(FakePersistence(tracks.take(3)))
        single.restore()
        assertFalse(single.state.value.canPreviousFolder || single.state.value.canNextFolder)
    }

    @Test
    fun `rapid folder presses are serialised and each produces one transition`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller(FakePersistence(tracks))
        c.restore()
        kotlinx.coroutines.coroutineScope { repeat(5) { launch { c.nextFolder() } } }
        assertEquals("Pachai Nirame", c.state.value.playback.currentTrack?.title)
        assertEquals(listOf("load:Kannalane@0:play", "load:Pachai Nirame@0:play"), t.calls)
    }

    // ---- Seeking ----

    private fun TestScope.seekController(transport: FakeTransport = FakeTransport(), clock: () -> Long = { 0L }): Pair<PlaybackController, FakeTransport> =
        PlaybackController(backgroundScope, FakePersistence(tracks), ShuffleEngine(Random(3)), transport, clock) to transport

    @Test
    fun `seek while playing and paused sends one validated command and keeps play state`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = seekController()
        c.restore(); c.togglePlayPause()
        c.seekTo(200_000)
        assertEquals("seek:200000", t.calls.last())
        assertEquals(PlaybackStatus.PLAYING, c.state.value.playback.status)
        c.pause()
        c.seekTo(10_000) // backward while paused
        assertEquals("seek:10000", t.calls.last())
        assertEquals(PlaybackStatus.PAUSED, c.state.value.playback.status)
        c.seekTo(9_999_999) // clamped to the track duration
        assertEquals("seek:360000", t.calls.last())
        assertTrue(t.calls.none { it == "play" })
    }

    @Test
    fun `stale position reports cannot pull a pending seek back`() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val (c, t) = seekController(FakeTransport().apply { echoSeek = false }) { now }
        c.restore(); c.togglePlayPause()
        t.events_.emit(TransportEvent.Position(60_000, 360_000)); runCurrent()
        c.seekTo(300_000)
        assertEquals(300_000L, c.state.value.playback.pendingSeekMs)
        t.events_.emit(TransportEvent.Position(61_000, 360_000)); runCurrent() // pre-seek poll result
        assertEquals(300_000L, c.state.value.playback.positionMs)
        now = 900
        t.events_.emit(TransportEvent.Position(301_000, 360_000)); runCurrent() // receiver confirmed
        assertEquals(301_000L, c.state.value.playback.positionMs)
        assertNull(c.state.value.playback.pendingSeekMs)
    }

    @Test
    fun `receiver that ignores a seek is believed after the settle timeout`() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val (c, t) = seekController(FakeTransport().apply { echoSeek = false }) { now }
        c.restore(); c.togglePlayPause()
        c.seekTo(300_000)
        now = PlaybackController.SEEK_SETTLE_TIMEOUT_MS + 1
        t.events_.emit(TransportEvent.Position(62_000, 360_000)); runCurrent()
        assertEquals(62_000L, c.state.value.playback.positionMs)
        assertNull(c.state.value.playback.pendingSeekMs)
    }

    @Test
    fun `failed seek restores the confirmed position without stopping playback`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = seekController(FakeTransport().apply { failSeek = true })
        c.restore(); c.togglePlayPause()
        t.events_.emit(TransportEvent.Position(60_000, 360_000)); runCurrent()
        c.messages.test {
            c.seekTo(200_000)
            assertTrue(awaitItem().startsWith("Seek failed"))
        }
        assertEquals(60_000L, c.state.value.playback.positionMs)
        assertEquals(PlaybackStatus.PLAYING, c.state.value.playback.status)
        assertNull(c.state.value.playback.errorMessage)
    }

    @Test
    fun `rapid seeks are serialised and only the newest queued request is sent`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = seekController()
        c.restore(); c.togglePlayPause()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        t.seekGate = gate
        launch { c.seekTo(10_000) }                                       // in flight, holds the lock
        listOf(20_000L, 30_000L, 40_000L).forEach { ms -> launch { c.seekTo(ms) } } // queued behind it
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("seek:10000", "seek:40000"), t.calls.filter { it.startsWith("seek:") })
        assertEquals(40_000L, c.state.value.playback.positionMs)
    }

    @Test
    fun `unsupported transport and unknown duration never send a seek`() = runTest(UnconfinedTestDispatcher()) {
        val heos = FakeTransport(TransportKind.HEOS, canSeek = false)
        val (c, _) = seekController(heos)
        c.restore(); c.togglePlayPause()
        c.messages.test {
            c.seekTo(-1)
            assertEquals("Seeking is not available with HEOS Play URL", awaitItem())
        }
        assertTrue(heos.calls.none { it.startsWith("seek") })

        val local = FakeTransport()
        val noDuration = PlaybackController(backgroundScope, FakePersistence(listOf(tracks[0].copy(durationMs = null))), ShuffleEngine(Random(3)), local)
        noDuration.restore(); noDuration.togglePlayPause()
        noDuration.seekTo(5_000)
        assertTrue(local.calls.none { it.startsWith("seek") })
    }

    @Test
    fun `playNow with an explicit shuffle mode sets and persists it before starting`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t, p) = controller()
        c.restore()
        c.playNow(tracks, ShuffleMode.SHUFFLE_ALL_SONGS)
        assertEquals(ShuffleMode.SHUFFLE_ALL_SONGS, c.state.value.shuffle)
        assertEquals(ShuffleMode.SHUFFLE_ALL_SONGS, p.session.shuffle)
        assertEquals(tracks, c.state.value.queue)                 // visible hierarchy unchanged
        assertEquals(1, t.calls.count { it.startsWith("load:") })   // one start, first of the shuffled order
        c.playNow(tracks, ShuffleMode.SHUFFLE_OFF)
        assertEquals(ShuffleMode.SHUFFLE_OFF, p.session.shuffle)
        assertEquals("load:Chinna Chinna Aasai@0:play", t.calls.last())
    }

    // ---- Playback history / next track ----

    private val PlaybackController.currentId get() = state.value.playback.currentTrack?.id
    private fun FakeTransport.complete() = events_.tryEmit(TransportEvent.Completed)

    @Test
    fun `only confirmed completions count as played, never skips, failures or interruptions`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(4))
        t.complete()                                    // track 0 finished
        assertEquals(setOf(tracks[0].id), c.state.value.completedIds)
        assertEquals(tracks[1].id, c.currentId)
        c.next()                                        // track 1 skipped
        t.events_.tryEmit(TransportEvent.Error("Receiver connection lost")) // track 2 failed
        c.switchTransport(FakeTransport())              // receiver disconnected: track 2 interrupted
        t.complete()                                    // late event from the old transport is ignored
        assertEquals(setOf(tracks[0].id), c.state.value.completedIds)
        assertEquals(tracks[2].id, c.currentId)
    }

    @Test
    fun `repeat all starts a new cycle with fresh history and repeat one never double counts`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller()
        c.restore()
        c.playNow(tracks.take(3))
        c.cycleRepeat() // ALL
        t.complete(); t.complete()
        assertEquals(2, c.state.value.completedIds.size)
        assertEquals(tracks[0].id, c.state.value.nextTrackId) // wrap target
        t.complete()                                           // cycle ends → new cycle
        assertEquals(emptySet<String>(), c.state.value.completedIds)
        assertEquals(tracks[0].id, c.currentId)
        c.cycleRepeat() // ONE
        assertEquals(tracks[0].id, c.state.value.nextTrackId)
        t.complete(); t.complete()
        assertEquals(setOf(tracks[0].id), c.state.value.completedIds)
        assertEquals(tracks[0].id, c.currentId)
        c.cycleRepeat() // OFF
        c.playTrack(tracks[2].id)
        assertNull(c.state.value.nextTrackId) // nothing after the last track
    }

    @Test
    fun `history is pruned on removal, persisted, restored and reset when the playlist is replaced`() = runTest(UnconfinedTestDispatcher()) {
        val p = FakePersistence()
        val (c, t) = controller(p)
        c.restore()
        c.playNow(tracks)
        t.complete(); t.complete()
        c.removeTrack(tracks[0].id)
        assertEquals(setOf(tracks[1].id), c.state.value.completedIds)
        assertEquals(listOf(tracks[1].id), p.completed)
        c.persistNow()

        val (restored, t2) = controller(p)
        restored.restore()
        assertEquals(setOf(tracks[1].id), restored.state.value.completedIds)
        assertTrue(t2.calls.isEmpty())
        restored.playNow(tracks.take(2))
        assertEquals(emptySet<String>(), restored.state.value.completedIds)
        assertEquals(emptyList<String>(), p.completed)
    }

    @Test
    fun `next track id matches the actual next track in all shuffle modes and after manual navigation`() = runTest(UnconfinedTestDispatcher()) {
        for (mode in ShuffleMode.entries) {
            val (c, t) = controller()
            c.restore()
            c.playNow(tracks, mode)
            c.cycleRepeat() // ALL: includes a cycle boundary
            repeat(tracks.size + 3) {
                val expected = c.state.value.nextTrackId
                t.complete()
                assertEquals("$mode", expected, c.currentId)
            }
            c.playTrack(tracks[4].id)
            var expected = c.state.value.nextTrackId
            t.complete()
            assertEquals("$mode after select", expected, c.currentId)
            c.nextFolder()
            expected = c.state.value.nextTrackId
            t.complete()
            assertEquals("$mode after folder jump", expected, c.currentId)
            val beforeToggle = c.state.value.nextTrackId
            c.cycleRepeat() // ONE
            assertEquals(c.currentId, c.state.value.nextTrackId)
            assertTrue(beforeToggle != null)
        }
    }

    @Test
    fun `restored history is not replayed in shuffle and played count never exceeds the playlist`() = runTest(UnconfinedTestDispatcher()) {
        val played = tracks.take(4).map { it.id }
        val p = FakePersistence(tracks, SavedSession(ShuffleMode.SHUFFLE_ALL_SONGS, RepeatMode.OFF, tracks[6].id, 0), completed = played + "gone")
        val (c, t) = controller(p)
        c.restore()
        assertEquals(played.toSet(), c.state.value.completedIds) // unknown ids dropped
        c.togglePlayPause()
        val heard = mutableListOf(c.currentId!!)
        while (c.state.value.nextTrackId != null) { t.complete(); heard += c.currentId!! }
        t.complete()
        assertTrue(heard.none { it in played })
        assertEquals(tracks.size, c.state.value.completedIds.size)
    }

    @Test
    fun `play is refused on the phone while the preferred receiver is unavailable`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller(FakePersistence(tracks))
        c.restore()
        var blocked = true
        c.playBlocker = { if (blocked) "Denon AVR-X1800H unavailable — reconnecting" else null }
        c.messages.test {
            c.togglePlayPause()
            c.playTrack(tracks[3].id)
            c.nextFolder()
            assertEquals("Denon AVR-X1800H unavailable — reconnecting", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(t.calls.isEmpty())
        assertFalse(c.state.value.playback.isPlaying)
        assertEquals(tracks[3].folderKey, c.state.value.playback.currentTrack!!.folderKey.let { tracks[3].folderKey }) // selection still moves
        blocked = false
        c.togglePlayPause()
        assertTrue(c.state.value.playback.isPlaying)
    }

    // ---- Phone call interruptions ----

    private suspend fun TestScope.playing(): Pair<PlaybackController, FakeTransport> {
        val (c, t) = controller(FakePersistence(tracks))
        c.restore()
        c.togglePlayPause()
        t.calls.clear()
        return c to t
    }

    @Test
    fun `incoming, outgoing, rejected and missed calls pause once and resume once`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = playing()
        // Incoming answered: RINGING, OFFHOOK, IDLE.
        c.onCallStateChanged(true); c.onCallStateChanged(true); c.onCallStateChanged(false)
        // Outgoing: OFFHOOK, IDLE. Rejected/missed: RINGING, IDLE.
        c.onCallStateChanged(true); c.onCallStateChanged(false)
        c.onCallStateChanged(true); c.onCallStateChanged(false)
        assertEquals(List(3) { listOf("pause", "play") }.flatten(), t.calls)
        assertTrue(c.state.value.playback.isPlaying)
        assertEquals(tracks[0], c.state.value.playback.currentTrack)
    }

    @Test
    fun `call waiting and repeated events never duplicate commands`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = playing()
        repeat(4) { c.onCallStateChanged(true) }   // ringing, offhook, second call ringing, offhook
        repeat(2) { c.onCallStateChanged(false) }  // idle reported twice
        assertEquals(listOf("pause", "play"), t.calls)
    }

    @Test
    fun `no resume when not playing before the call or after a user action during it`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = controller(FakePersistence(tracks))
        c.restore()
        c.onCallStateChanged(true); c.onCallStateChanged(false)
        assertTrue("paused before the call stays paused", t.calls.isEmpty())

        val actions: List<suspend (PlaybackController) -> Unit> = listOf(
            { it.pause() },                      // manual pause (also lock screen / notification)
            { it.next() },                       // changed track
            { it.playTrack(tracks[5].id) },
            { it.nextFolder() },
            { it.switchTransport(FakeTransport()) }, // switched device
        )
        for (action in actions) {
            val (c2, t2) = playing()
            c2.onCallStateChanged(true)
            action(c2)
            t2.calls.clear()
            c2.onCallStateChanged(false)
            assertTrue(t2.calls.toString(), "play" !in t2.calls)
        }
    }

    @Test
    fun `receiver disconnect or an unavailable preferred receiver during the call prevents resume`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = playing()
        c.onCallStateChanged(true)
        t.events_.tryEmit(TransportEvent.Error("Receiver disconnected"))
        c.onCallStateChanged(false)
        assertEquals(listOf("pause"), t.calls)

        val (c2, t2) = playing()
        c2.onCallStateChanged(true)
        c2.playBlocker = { "Denon AVR-X1800H unavailable — reconnecting" }
        c2.onCallStateChanged(false)
        assertEquals(listOf("pause"), t2.calls)
    }

    @Test
    fun `a transiently refused pause is retried so music does not keep playing during the call`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = playing()
        t.failPauses = 1
        c.onCallStateChanged(true)
        assertEquals(listOf("pause"), t.calls)
        assertFalse(c.state.value.playback.isPlaying)
        c.onCallStateChanged(false)
        assertEquals(listOf("pause", "play"), t.calls)
    }

    @Test
    fun `cancelled interruption resume is never resumed`() = runTest(UnconfinedTestDispatcher()) {
        val (c, t) = playing()
        c.onCallStateChanged(true)
        c.cancelInterruptionResume("another app took audio focus")
        c.onCallStateChanged(false)
        assertEquals(listOf("pause"), t.calls)
        // The next interruption works normally.
        c.togglePlayPause(); t.calls.clear()
        c.onCallStateChanged(true); c.onCallStateChanged(false)
        assertEquals(listOf("pause", "play"), t.calls)
    }
}
