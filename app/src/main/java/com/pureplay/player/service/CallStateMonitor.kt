package com.pureplay.player.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/**
 * Reports phone call state: RINGING / OFFHOOK → true, IDLE → false. Reads only the call state —
 * no phone numbers, call log or contacts. Android 12+ needs READ_PHONE_STATE; without it [start]
 * returns false and only audio focus (local playback) handles calls.
 */
class CallStateMonitor(context: Context, private val onCallActive: (Boolean) -> Unit) {
    private val appContext = context.applicationContext
    private val telephony = appContext.getSystemService(TelephonyManager::class.java)
    private var registered = false

    @Synchronized
    fun start(): Boolean {
        if (registered) return true
        val tm = telephony ?: return false
        registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return false
                tm.registerTelephonyCallback(appContext.mainExecutor, object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) = report(state)
                })
            } else {
                @Suppress("DEPRECATION")
                tm.listen(object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = report(state)
                }, PhoneStateListener.LISTEN_CALL_STATE)
            }
            true
        }.getOrDefault(false) // SecurityException etc.: degrade gracefully
        return registered
    }

    private fun report(state: Int) = onCallActive(state != TelephonyManager.CALL_STATE_IDLE)
}
