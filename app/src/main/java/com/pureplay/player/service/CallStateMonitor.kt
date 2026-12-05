package com.pureplay.player.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Reports whether any phone call is active (RINGING or OFFHOOK on any SIM) — true — or all SIMs are
 * IDLE — false. Only changes are reported. Reads call state only: no numbers, call log or contacts.
 *
 * Android delivers TelephonyCallback / PhoneStateListener events through a *weak* reference, so every
 * registered callback is kept in [callbacks]; without that the callback is garbage-collected and
 * events silently stop while the registration still looks active.
 *
 * Android 12+ needs READ_PHONE_STATE; without it [start] returns false and only audio focus (local
 * playback) handles calls.
 */
class CallStateMonitor(context: Context, private val onCallActive: (Boolean) -> Unit) {
    private val appContext = context.applicationContext
    private val telephony = appContext.getSystemService(TelephonyManager::class.java)
    private val subscriptions = appContext.getSystemService(SubscriptionManager::class.java)

    /** Strong references to the registered callbacks, keyed by subscription id. */
    private val callbacks = HashMap<Int, Any>()
    private val states = HashMap<Int, Int>()
    private var subscriptionListener: SubscriptionManager.OnSubscriptionsChangedListener? = null
    private var lastActive: Boolean? = null
    private var registered = false

    @Synchronized
    fun start(): Boolean {
        val granted = hasPhoneState()
        Log.d(TAG, "start: READ_PHONE_STATE granted=$granted sdk=${Build.VERSION.SDK_INT} registered=$registered")
        if (registered) return true
        if (telephony == null) { Log.w(TAG, "no TelephonyManager: call monitoring unavailable"); return false }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !granted) {
            Log.w(TAG, "not registered: READ_PHONE_STATE denied (local playback still pauses via audio focus)")
            return false
        }
        registered = runCatching {
            syncSubscriptions()
            val l = object : SubscriptionManager.OnSubscriptionsChangedListener() {
                override fun onSubscriptionsChanged() { synchronized(this@CallStateMonitor) { if (registered) syncSubscriptions() } }
            }
            subscriptionListener = l
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) subscriptions?.addOnSubscriptionsChangedListener(appContext.mainExecutor, l)
            else subscriptions?.addOnSubscriptionsChangedListener(l)
            callbacks.isNotEmpty()
        }.onFailure { Log.w(TAG, "registration failed: ${it.javaClass.simpleName}") }.getOrDefault(false)
        return registered
    }

    @Synchronized
    fun stop() {
        subscriptionListener?.let { runCatching { subscriptions?.removeOnSubscriptionsChangedListener(it) } }
        subscriptionListener = null
        callbacks.keys.toList().forEach(::unregister)
        registered = false
        Log.d(TAG, "stopped")
    }

    /** One listener per active SIM (dual SIM: a call on either SIM counts). Falls back to the default subscription. */
    @SuppressLint("MissingPermission") // checked by hasPhoneState(); SecurityException also caught
    private fun syncSubscriptions() {
        // Listing SIMs needs READ_PHONE_STATE (not requested below Android 12): default subscription then.
        val active = (if (hasPhoneState()) runCatching { subscriptions?.activeSubscriptionInfoList?.map { it.subscriptionId } }.getOrNull() else null)
            ?.takeIf { it.isNotEmpty() } ?: listOf(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID)
        (callbacks.keys - active.toSet()).forEach(::unregister)
        (active.toSet() - callbacks.keys).forEach(::register)
    }

    private fun register(subId: Int) {
        val tm = if (subId == SubscriptionManager.DEFAULT_SUBSCRIPTION_ID) telephony!! else telephony!!.createForSubscriptionId(subId)
        val cb: Any = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = report(subId, state)
            }.also { tm.registerTelephonyCallback(appContext.mainExecutor, it) }
        } else {
            @Suppress("DEPRECATION")
            object : PhoneStateListener(appContext.mainExecutor) {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = report(subId, state) // number ignored
            }.also { @Suppress("DEPRECATION") tm.listen(it, PhoneStateListener.LISTEN_CALL_STATE) }
        }
        callbacks[subId] = cb
        Log.d(TAG, "registered ${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "TelephonyCallback" else "PhoneStateListener"} for subscription $subId")
    }

    private fun unregister(subId: Int) {
        val cb = callbacks.remove(subId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (cb as? TelephonyCallback)?.let { runCatching { telephony?.unregisterTelephonyCallback(it) } }
        else (cb as? PhoneStateListener)?.let { @Suppress("DEPRECATION") runCatching { telephony?.listen(it, PhoneStateListener.LISTEN_NONE) } }
        states.remove(subId)
        Log.d(TAG, "unregistered subscription $subId")
    }

    private fun hasPhoneState() =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    private fun report(subId: Int, state: Int) {
        val active: Boolean
        synchronized(this) {
            states[subId] = state
            active = states.values.any { it != TelephonyManager.CALL_STATE_IDLE }
            Log.d(TAG, "call state: subscription $subId -> ${name(state)}; any call active=$active")
            if (active == lastActive) return
            lastActive = active
        }
        onCallActive(active)
    }

    companion object {
        const val TAG = "PurePlayCallState"
        fun name(state: Int) = when (state) {
            TelephonyManager.CALL_STATE_IDLE -> "IDLE"
            TelephonyManager.CALL_STATE_RINGING -> "RINGING"
            TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
            else -> "UNKNOWN($state)"
        }
    }
}
