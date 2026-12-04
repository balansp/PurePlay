package com.pureplay.player.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/**
 * Keeps Wi-Fi and the CPU awake only while the receiver is actively streaming from the embedded
 * HTTP server. Never held while paused, stopped or playing locally (ExoPlayer manages its own).
 */
class StreamingLocks(context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val power = context.applicationContext.getSystemService(PowerManager::class.java)

    @Suppress("DEPRECATION")
    private val wifiLock = wifi?.createWifiLock(
        if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
        "pureplay:streaming",
    )?.apply { setReferenceCounted(false) }
    private val wakeLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pureplay:streaming")?.apply { setReferenceCounted(false) }

    private var lastRenewal = 0L

    fun update(remoteStreaming: Boolean) {
        if (remoteStreaming) {
            if (wifiLock?.isHeld == false) wifiLock.acquire()
            // Bounded timeout as a safety net, renewed (at most every 5 minutes) while streaming continues.
            val now = System.currentTimeMillis()
            if (wakeLock?.isHeld == false || now - lastRenewal > 5 * 60 * 1000L) {
                wakeLock?.acquire(30 * 60 * 1000L)
                lastRenewal = now
            }
        } else {
            if (wifiLock?.isHeld == true) wifiLock.release()
            if (wakeLock?.isHeld == true) wakeLock.release()
        }
    }
}
