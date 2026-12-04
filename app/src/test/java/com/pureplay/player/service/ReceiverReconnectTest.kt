package com.pureplay.player.service

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.data.preferences.PreferredOutput
import com.pureplay.player.data.preferences.SavedReceiver
import com.pureplay.player.data.preferences.SettingsRepository
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import com.pureplay.player.domain.shuffle.ShuffleEngine
import com.pureplay.player.network.ReceiverPorts
import com.pureplay.player.network.http.MediaPublisher
import com.pureplay.player.network.mock.MockReceiver
import com.pureplay.player.testutil.FakePersistence
import com.pureplay.player.ui.components.SampleLibrary
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Preferred output persistence, automatic connection and reconnection against the simulated AVR. */
@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class)
class ReceiverReconnectTest {

    private lateinit var mock: MockReceiver
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    // In-memory stand-in for the DataStore-backed repository (its own persistence is tested below).
    private var preferred: PreferredOutput? = null
    private var saved: SavedReceiver? = null
    private val settings = mockk<SettingsRepository>(relaxed = true).also { s ->
        coEvery { s.preferredOutput() } answers { preferred }
        coEvery { s.savePreferredOutput(any()) } answers { preferred = firstArg() }
        coEvery { s.savedReceiver() } answers { saved }
        coEvery { s.saveReceiver(any()) } answers {
            val d = firstArg<ReceiverDevice?>()
            saved = d?.let { SavedReceiver(it.host, it.displayName, it.modelName, it.udn, it.serial) }
        }
    }
    private val publisher = mockk<MediaPublisher>(relaxed = true).also {
        every { it.start() } returns true
        every { it.urlPrefix } returns "http://127.0.0.1:1/media/"
    }
    private val local = mockk<LocalTransport>(relaxed = true).also {
        every { it.events } returns emptyFlow()
        every { it.kind } returns TransportKind.LOCAL
    }
    private lateinit var controller: PlaybackController
    private lateinit var manager: ReceiverManager
    private val discoverCalls = CopyOnWriteArrayList<String?>()
    /** host -> devices answered by the fake network; null key = full rediscovery. */
    @Volatile private var network: (String?) -> List<ReceiverDevice> = { emptyList() }
    @Volatile private var discoverGate: CompletableDeferred<Unit>? = null

    private val denon = ReceiverDevice(
        id = "BBM28200000000", host = "127.0.0.1", friendlyName = "Living Room", manufacturer = "Denon",
        modelName = "Denon AVR-X1800H", udn = null, serial = "BBM28200000000", heosAvailable = true,
    )

    @Before
    fun setUp() = runBlocking {
        mock = MockReceiver()
        controller = PlaybackController(scope, FakePersistence(SampleLibrary.tracks), ShuffleEngine(), local)
        controller.restore()
        manager = ReceiverManager(context, scope, controller, ReceiverSafetyGuard(), publisher, settings, local)
        manager.ports = ReceiverPorts(heos = mock.heosPort, denon = mock.denonPort)
        manager.reconnect = ReconnectLoop(scope, delaysMs = listOf(50, 100, 200))
        manager.discover = { host -> discoverCalls += host; discoverGate?.await(); network(host) }
    }

    @After
    fun tearDown() = runBlocking {
        manager.useLocal()
        scope.cancel()
        mock.close()
    }

    private suspend fun eventually(ms: Long = 5_000, cond: () -> Boolean) = withTimeout(ms) { while (!cond()) delay(20) }
    private val state get() = manager.state.value
    private fun connected() = state.connection == ConnectionState.CONNECTED

    /** Nothing but read-only queries and the HEOS session setup may reach the receiver. */
    private fun assertNoReceiverSideEffects() {
        assertTrue(mock.denonCommands.toString(), mock.denonCommands.all { it == "MV?" || it == "MS?" })
        assertTrue(mock.heosCommands.toString(), mock.heosCommands.all { it.contains("get_players") || it.contains("register_for_change_events") })
        assertEquals(30.0, mock.volume, 0.0)
        assertEquals("STEREO", mock.soundMode)
        assertFalse(controller.state.value.playback.isPlaying)
    }

    @Test
    fun startupConnectsToThePreferredReceiverAtItsLastIpWithoutSideEffects() = runBlocking {
        preferred = PreferredOutput.RECEIVER
        saved = SavedReceiver("127.0.0.1", "Denon AVR-X1800H", "Denon AVR-X1800H", null, denon.serial)
        network = { host -> if (host == "127.0.0.1") listOf(denon) else emptyList() }
        manager.autoReconnect()
        eventually { connected() }
        assertEquals(listOf<String?>("127.0.0.1"), discoverCalls.toList())
        assertEquals("Denon AVR-X1800H", state.preferredName)
        delay(300)
        assertNoReceiverSideEffects()
    }

    @Test
    fun changedIpIsRediscoveredByStableIdentityAndRemembered() = runBlocking {
        preferred = PreferredOutput.RECEIVER
        saved = SavedReceiver("10.0.0.99", "Denon AVR-X1800H", "Denon AVR-X1800H", null, denon.serial)
        val impostor = denon.copy(id = "other", serial = "OTHER", host = "10.0.0.99")
        network = { host -> if (host == null) listOf(denon) else listOf(impostor) }
        manager.autoReconnect()
        eventually { connected() }
        assertEquals(listOf("10.0.0.99", null), discoverCalls.toList())
        assertEquals("127.0.0.1", saved!!.host)
        assertEquals(PreferredOutput.RECEIVER, preferred)
    }

    @Test
    fun temporarilyUnavailableReceiverIsRetriedWithBackoffAndPreferenceKept() = runBlocking {
        preferred = PreferredOutput.RECEIVER
        saved = SavedReceiver("127.0.0.1", "Denon AVR-X1800H", "Denon AVR-X1800H", null, denon.serial)
        val tries = AtomicInteger()
        network = { if (tries.incrementAndGet() <= 4) emptyList() else listOf(denon) } // 2 attempts fail (IP + rediscovery each)
        manager.autoReconnect()
        eventually { state.connection == ConnectionState.DISCONNECTED && state.preferredName != null }
        assertEquals(PreferredOutput.RECEIVER, preferred)
        // Never falls back to phone audio while the preferred receiver is unavailable.
        controller.togglePlayPause()
        assertFalse(controller.state.value.playback.isPlaying)
        io.mockk.coVerify(exactly = 0) { local.load(any(), any(), any()) }
        eventually { connected() }
        assertNoReceiverSideEffects()
    }

    @Test
    fun lostConnectionReconnectsWithoutResumingPlaybackOrTouchingVolume() = runBlocking {
        manager.connect(denon)
        eventually { connected() }
        network = { listOf(denon) }
        val heosBefore = mock.heosCommands.size
        mock.dropConnections()
        eventually { !connected() }
        assertEquals("Denon AVR-X1800H", state.preferredName)
        eventually { connected() }
        assertEquals(heosBefore + 2, mock.heosCommands.size) // get_players + register only
        assertNoReceiverSideEffects()
    }

    @Test
    fun switchingToPhoneDuringAReconnectionAttemptWinsOverTheDelayedResult() = runBlocking {
        preferred = PreferredOutput.RECEIVER
        saved = SavedReceiver("127.0.0.1", "Denon AVR-X1800H", "Denon AVR-X1800H", null, denon.serial)
        network = { listOf(denon) }
        val gate = CompletableDeferred<Unit>().also { discoverGate = it }
        manager.autoReconnect()
        eventually { discoverCalls.isNotEmpty() }
        manager.useLocal()
        gate.complete(Unit)
        delay(500)
        assertFalse(connected())
        assertEquals(PreferredOutput.PHONE, preferred)
        assertNull(state.preferredName)
        assertTrue(mock.heosCommands.isEmpty())
        // Phone preference survives a restart: no receiver contact at all.
        discoverCalls.clear()
        manager.autoReconnect()
        delay(300)
        assertTrue(discoverCalls.isEmpty())
        // Explicit switch back to the receiver.
        discoverGate = null
        manager.connect(denon)
        eventually { connected() }
        assertEquals(PreferredOutput.RECEIVER, preferred)
    }

    @Test
    fun repeatedStartupCallsOpenOnlyOneConnection() = runBlocking {
        preferred = PreferredOutput.RECEIVER
        saved = SavedReceiver("127.0.0.1", "Denon AVR-X1800H", "Denon AVR-X1800H", null, denon.serial)
        network = { listOf(denon) }
        (1..4).map { async { manager.autoReconnect() } }.awaitAll()
        eventually { connected() }
        delay(300)
        manager.autoReconnect()
        delay(200)
        assertEquals(1, mock.heosCommands.count { it.contains("get_players") })
    }

    @Test
    fun preferenceIsPersistedInDataStoreAcrossRepositoryInstances() = runBlocking {
        SettingsRepository(context).savePreferredOutput(PreferredOutput.RECEIVER)
        SettingsRepository(context).saveReceiver(denon)
        val restarted = SettingsRepository(context)
        assertEquals(PreferredOutput.RECEIVER, restarted.preferredOutput())
        assertEquals(denon.serial, restarted.savedReceiver()!!.serial)
        assertEquals("127.0.0.1", restarted.savedReceiver()!!.host)
        restarted.savePreferredOutput(PreferredOutput.PHONE)
        assertEquals(PreferredOutput.PHONE, SettingsRepository(context).preferredOutput())
        assertEquals(denon.serial, SettingsRepository(context).savedReceiver()!!.serial) // receiver remembered
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectLoopTest {

    @Test
    fun `retries with bounded exponential backoff until success`() = runTest {
        val at = mutableListOf<Long>()
        val loop = ReconnectLoop(backgroundScope)
        loop.start(immediate = false) { at += currentTime; at.size == 7 }
        advanceTimeBy(200_000); runCurrent()
        assertEquals(listOf(2_000L, 7_000, 17_000, 37_000, 67_000, 97_000, 127_000), at)
        assertFalse(loop.isActive)
    }

    @Test
    fun `network return retries immediately, offline waits without polling, start is single flight`() = runTest {
        var online = false
        val at = mutableListOf<Long>()
        val loop = ReconnectLoop(backgroundScope, isOnline = { online })
        loop.start(immediate = true) { at += currentTime; false }
        loop.start(immediate = true) { error("second loop must not start") }
        advanceTimeBy(60_000); runCurrent()
        assertTrue("no attempts while offline", at.isEmpty())
        online = true
        loop.kick(); runCurrent()
        assertEquals(listOf(60_000L), at)
        advanceTimeBy(10_000); runCurrent()  // backoff 2 s, 5 s
        assertEquals(listOf(60_000L, 62_000, 67_000), at)
        loop.kick(); runCurrent()            // Wi-Fi back: immediate retry, backoff restarts
        assertEquals(70_000L, at.last())
        loop.cancel()
        advanceTimeBy(100_000); runCurrent()
        assertEquals(4, at.size)
    }
}
