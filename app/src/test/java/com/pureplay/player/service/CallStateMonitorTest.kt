package com.pureplay.player.service

import android.Manifest
import android.app.Application
import android.telephony.SubscriptionManager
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
}
