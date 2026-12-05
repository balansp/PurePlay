package com.pureplay.player.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Reports whether any call interruption is active (true) or all have ended (false). Only changes are
 * reported. Sources, combined into one state:
 * - `cellular`: RINGING/OFFHOOK on any SIM (TelephonyCallback / PhoneStateListener).
 * - `audio-mode`: AudioManager mode other than NORMAL — IN_CALL, IN_COMMUNICATION (WhatsApp, Teams,
 *   Meet, … while a call is live), RINGTONE, call screening/redirect (Android 12+ mode listener).
 * - `audio-focus`: transient focus loss while PurePlay holds focus for receiver playback (VoIP
 *   ringing/calls on any Android version). Ducking requests (notifications, navigation) are ignored.
 * Reads states only: no numbers, call log, contacts, notifications or call content.
 *
 * Android delivers TelephonyCallback / PhoneStateListener events through a *weak* reference, so every
 * registered callback is kept in [callbacks]; without that the callback is garbage-collected and
 * events silently stop while the registration still looks active.
 *
 * Android 12+ needs READ_PHONE_STATE; without it [start] returns false and only audio focus (local
 * playback) handles calls.
 */
class CallStateMonitor(
    context: Context,
    /** Another app took audio focus permanently: a pending interruption resume must be dropped. */
    private val onPermanentFocusLoss: () -> Unit = {},
    private val onCallActive: (Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val telephony = appContext.getSystemService(TelephonyManager::class.java)
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val sources = LinkedHashSet<String>()
    private var modeListener: Any? = null
    private var focusRequest: AudioFocusRequest? = null
    private var wantFocus = false
    private var focusHeld = false
    private val subscriptions = appContext.getSystemService(SubscriptionManager::class.java)

    /** Strong references to the registered callbacks, keyed by subscription id. */
    private val callbacks = HashMap<Int, Any>()
    private val states = HashMap<Int, Int>()
    private var subscriptionListener: SubscriptionManager.OnSubscriptionsChangedListener? = null
    private var lastActive: Boolean? = null
    private var registered = false

    @Synchronized
    fun start(): Boolean {
        startModeListener() // no permission needed: works for VoIP even if READ_PHONE_STATE is denied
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

    /**
     * Receiver playback is active. Holds media audio focus meanwhile (allowed: PlaybackService is a
     * mediaPlayback foreground service while playing) so VoIP apps' focus requests are seen even
     * though the phone outputs no audio. Kept while a focus interruption is pending so its end
     * (AUDIOFOCUS_GAIN) is delivered. Local playback is not affected: ExoPlayer owns focus there.
     */
    @Synchronized
    fun setRemotePlaying(playing: Boolean) {
        if (wantFocus == playing) return
        wantFocus = playing
        updateFocus()
    }

    private fun updateFocus() {
        val am = audio ?: return
        val keep = wantFocus || FOCUS in sources
        if (keep && !focusHeld) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(::onFocusChange, Handler(Looper.getMainLooper()))
                .build().also { focusRequest = it }
            val r = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            focusHeld = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            Log.d(TAG, "audio focus request for receiver playback: ${if (focusHeld) "granted" else "denied ($r; e.g. a call is active or background restriction)"}")
        } else if (!keep && focusHeld) {
            focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
            focusHeld = false
            Log.d(TAG, "audio focus abandoned (receiver not playing)")
        }
    }

    private fun onFocusChange(change: Int) {
        Log.d(TAG, "audio focus -> ${focusName(change)}; mode=${modeName(audio?.mode ?: AudioManager.MODE_NORMAL)}")
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> setSource(FOCUS, true)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Log.d(TAG, "ducking request (notification/navigation): not an interruption")
            AudioManager.AUDIOFOCUS_GAIN -> { setSource(FOCUS, false); synchronized(this) { updateFocus() } }
            AudioManager.AUDIOFOCUS_LOSS -> {
                synchronized(this) { focusHeld = false }
                val pending = synchronized(this) { FOCUS in sources }
                if (pending) { onPermanentFocusLoss(); setSource(FOCUS, false) }
            }
        }
    }

    private fun startModeListener() {
        if (modeListener != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val am = audio ?: return
        val l = AudioManager.OnModeChangedListener { onMode(it) }
        runCatching { am.addOnModeChangedListener(appContext.mainExecutor, l) }
            .onSuccess { modeListener = l; Log.d(TAG, "registered audio mode listener"); onMode(am.mode) }
            .onFailure { Log.w(TAG, "audio mode listener unavailable: ${it.javaClass.simpleName}") }
    }

    private fun onMode(mode: Int) {
        Log.d(TAG, "audio mode -> ${modeName(mode)}")
        setSource(MODE, mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_INVALID && mode != AudioManager.MODE_CURRENT)
    }

    @Synchronized
    fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (modeListener as? AudioManager.OnModeChangedListener)?.let { runCatching { audio?.removeOnModeChangedListener(it) } }
        modeListener = null
        wantFocus = false
        sources.remove(FOCUS)
        updateFocus()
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
        val cellular = synchronized(this) {
            states[subId] = state
            states.values.any { it != TelephonyManager.CALL_STATE_IDLE }
        }
        Log.d(TAG, "call state: subscription $subId -> ${name(state)}; cellular call active=$cellular")
        setSource(CELLULAR, cellular)
    }

    /** Unified interruption state: reports only when the first source starts or the last one ends. */
    private fun setSource(source: String, on: Boolean) {
        val active: Boolean
        synchronized(this) {
            if (!(if (on) sources.add(source) else sources.remove(source))) return
            active = sources.isNotEmpty()
            Log.d(TAG, "interruption sources=$sources")
            if (active == lastActive || (lastActive == null && !active)) { lastActive = active; return }
            lastActive = active
        }
        onCallActive(active)
    }

    companion object {
        const val TAG = "PurePlayCallState"
        private const val CELLULAR = "cellular"
        private const val MODE = "audio-mode"
        private const val FOCUS = "audio-focus"
        fun modeName(mode: Int) = when (mode) {
            AudioManager.MODE_NORMAL -> "NORMAL"
            AudioManager.MODE_RINGTONE -> "RINGTONE"
            AudioManager.MODE_IN_CALL -> "IN_CALL"
            AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            AudioManager.MODE_CALL_SCREENING -> "CALL_SCREENING"
            else -> "MODE($mode)"
        }
        fun focusName(change: Int) = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
            AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "LOSS_TRANSIENT_CAN_DUCK"
            else -> "FOCUS($change)"
        }
        fun name(state: Int) = when (state) {
            TelephonyManager.CALL_STATE_IDLE -> "IDLE"
            TelephonyManager.CALL_STATE_RINGING -> "RINGING"
            TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
            else -> "UNKNOWN($state)"
        }
    }
}
