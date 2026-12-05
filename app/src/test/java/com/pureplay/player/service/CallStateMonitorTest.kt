package com.pureplay.player.service

import android.Manifest
import android.app.Application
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

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class CallStateMonitorTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val tm get() = shadowOf(app.getSystemService(TelephonyManager::class.java))

    private fun cycle(): List<Boolean> {
        val seen = mutableListOf<Boolean>()
        val monitor = CallStateMonitor(app) { seen += it }
        assertTrue(monitor.start())
        for (state in listOf(TelephonyManager.CALL_STATE_RINGING, TelephonyManager.CALL_STATE_OFFHOOK, TelephonyManager.CALL_STATE_IDLE)) {
            tm.setCallState(state)
            ShadowLooper.idleMainLooper()
        }
        return seen
    }

    @Test
    @Config(sdk = [35])
    fun `android 12+ needs read phone state and then reports ringing, offhook and idle`() {
        assertFalse("denied: degrade to audio focus only", CallStateMonitor(app) {}.start())
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        assertEquals(listOf(true, true, false), cycle().takeLast(3))
    }

    @Test
    @Config(sdk = [29])
    fun `older android uses PhoneStateListener without extra permission`() {
        assertEquals(listOf(true, true, false), cycle().takeLast(3))
    }
}
