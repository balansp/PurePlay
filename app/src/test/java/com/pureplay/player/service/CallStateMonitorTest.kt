package com.pureplay.player.service

import android.Manifest
import android.app.Application
import android.telephony.SubscriptionManager
import android.media.AudioManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder
import org.robolectric.shadow.api.Shadow

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class CallStateMonitorTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val tm get() = app.getSystemService(TelephonyManager::class.java)

    private fun set(t: TelephonyManager, state: Int) { shadowOf(t).setCallState(state); ShadowLooper.idleMainLooper() }

    @Test
    @Config(sdk = [35])
    fun `android 12+ needs read phone state and then reports call start and end once each`() {
        val seen = mutableListOf<Boolean>()
        assertFalse("denied: degrade to audio focus only", CallStateMonitor(app) { seen += it }.start())
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val monitor = CallStateMonitor(app) { seen += it }
        assertTrue(monitor.start())
        assertTrue(monitor.start()) // idempotent (activity recreated / onStart)
        seen.clear()
        set(tm, TelephonyManager.CALL_STATE_RINGING)   // incoming
        set(tm, TelephonyManager.CALL_STATE_OFFHOOK)   // answered: no duplicate
        set(tm, TelephonyManager.CALL_STATE_IDLE)
        set(tm, TelephonyManager.CALL_STATE_OFFHOOK)   // outgoing
        set(tm, TelephonyManager.CALL_STATE_IDLE)
        assertEquals(listOf(true, false, true, false), seen)
    }

    @Test
    @Config(sdk = [35])
    fun `callbacks are strongly referenced so they survive garbage collection`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val monitor = CallStateMonitor(app) {}
        monitor.start()
        val field = CallStateMonitor::class.java.getDeclaredField("callbacks").apply { isAccessible = true }
        val held = (field.get(monitor) as Map<*, *>).values
        assertTrue(held.isNotEmpty() && held.all { it is TelephonyCallback })
        monitor.stop()
        assertTrue((field.get(monitor) as Map<*, *>).isEmpty())
    }

    @Test
    @Config(sdk = [35])
    fun `dual sim calls on either sim are combined`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val sim2 = Shadow.newInstanceOf(TelephonyManager::class.java)
        shadowOf(tm).setTelephonyManagerForSubscriptionId(1, tm)
        shadowOf(tm).setTelephonyManagerForSubscriptionId(2, sim2)
        shadowOf(app.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(
            SubscriptionInfoBuilder.newBuilder().setId(1).setSimSlotIndex(0).buildSubscriptionInfo(),
            SubscriptionInfoBuilder.newBuilder().setId(2).setSimSlotIndex(1).buildSubscriptionInfo(),
        )
        val seen = mutableListOf<Boolean>()
        CallStateMonitor(app) { seen += it }.start()
        seen.clear()
        set(sim2, TelephonyManager.CALL_STATE_OFFHOOK)   // outgoing on SIM 2
        set(tm, TelephonyManager.CALL_STATE_RINGING)     // call waiting on SIM 1
        set(tm, TelephonyManager.CALL_STATE_IDLE)
        assertEquals(listOf(true), seen)                 // still in the SIM 2 call
        set(sim2, TelephonyManager.CALL_STATE_IDLE)
        assertEquals(listOf(true, false), seen)
    }

    @Test
    @Config(sdk = [29])
    fun `older android uses PhoneStateListener without extra permission`() {
        val seen = mutableListOf<Boolean>()
        assertTrue(CallStateMonitor(app) { seen += it }.start())
        seen.clear()
        set(tm, TelephonyManager.CALL_STATE_OFFHOOK)
        set(tm, TelephonyManager.CALL_STATE_IDLE)
        assertEquals(listOf(true, false), seen)
    }

    // ---- VoIP: audio mode and audio focus ----

    private val audio get() = app.getSystemService(AudioManager::class.java)
    private fun mode(m: Int) { audio.mode = m; ShadowLooper.idleMainLooper() }
    private fun focus(change: Int) {
        shadowOf(audio).lastAudioFocusRequest!!.listener.onAudioFocusChange(change)
        ShadowLooper.idleMainLooper()
    }

    @Test
    @Config(sdk = [35])
    fun `voip calls via communication mode work without phone permission, ringtone too`() {
        mode(AudioManager.MODE_NORMAL)
        val seen = mutableListOf<Boolean>()
        assertFalse(CallStateMonitor(app) { seen += it }.start()) // telephony not registered (denied)
        mode(AudioManager.MODE_RINGTONE)          // incoming (apps that use the ringtone mode)
        mode(AudioManager.MODE_IN_COMMUNICATION)  // WhatsApp/Teams/Meet call live: no duplicate
        mode(AudioManager.MODE_NORMAL)            // ended
        mode(AudioManager.MODE_IN_COMMUNICATION)  // outgoing VoIP
        mode(AudioManager.MODE_NORMAL)
        assertEquals(listOf(true, false, true, false), seen)
    }

    @Test
    @Config(sdk = [35])
    fun `focus is held only for receiver playback, transient loss interrupts, ducking does not`() {
        mode(AudioManager.MODE_NORMAL)
        val seen = mutableListOf<Boolean>()
        val m = CallStateMonitor(app) { seen += it }
        m.start()
        assertEquals(null, shadowOf(audio).lastAudioFocusRequest)  // nothing requested while not on the receiver
        m.setRemotePlaying(true)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)     // notification sound
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(seen.isEmpty())
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)              // WhatsApp ringing
        m.setRemotePlaying(false)                                  // PurePlay paused: focus kept until GAIN
        assertEquals(null, shadowOf(audio).lastAbandonedAudioFocusRequest)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(true, false), seen)
        assertTrue(shadowOf(audio).lastAbandonedAudioFocusRequest != null) // released afterwards
    }

    @Test
    @Config(sdk = [35])
    fun `overlapping cellular, mode and focus interruptions resume only after all end`() {
        mode(AudioManager.MODE_NORMAL)
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val seen = mutableListOf<Boolean>()
        val m = CallStateMonitor(app) { seen += it }
        m.start(); m.setRemotePlaying(true); seen.clear()
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)            // VoIP rings
        mode(AudioManager.MODE_IN_COMMUNICATION)                 // answered
        focus(AudioManager.AUDIOFOCUS_GAIN)                      // focus back while the call is still live
        set(tm, TelephonyManager.CALL_STATE_RINGING)             // cellular call waiting
        mode(AudioManager.MODE_NORMAL)                           // VoIP call ends
        assertEquals(listOf(true), seen)
        set(tm, TelephonyManager.CALL_STATE_IDLE)                // cellular rejected
        assertEquals(listOf(true, false), seen)
    }

    @Test
    @Config(sdk = [35])
    fun `permanent focus loss during an interruption drops the resume`() {
        mode(AudioManager.MODE_NORMAL)
        var dropped = 0
        val seen = mutableListOf<Boolean>()
        val m = CallStateMonitor(app, onPermanentFocusLoss = { dropped++ }) { seen += it }
        m.start(); m.setRemotePlaying(true)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focus(AudioManager.AUDIOFOCUS_LOSS)                      // another media app took over
        assertEquals(1, dropped)
        assertEquals(listOf(true, false), seen)
    }
}
