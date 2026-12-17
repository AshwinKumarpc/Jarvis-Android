package com.example.jarvis

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Low-level phone helpers shared by normal commands and the emergency flow. */
object PhoneOps {

    fun has(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun smsManager(context: Context): SmsManager =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()

    /** Sends a text with no screen interaction. Returns false when SMS permission is missing or sending failed. */
    fun sendSms(context: Context, number: String, body: String): Boolean {
        if (!has(context, Manifest.permission.SEND_SMS)) return false
        return try {
            val mgr = smsManager(context)
            val parts = mgr.divideMessage(body)
            if (parts.size > 1) mgr.sendMultipartTextMessage(number, null, parts, null, null)
            else mgr.sendTextMessage(number, null, body, null, null)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Places a call straight away (no dialer confirmation). */
    fun placeCall(context: Context, number: String): Boolean {
        if (!has(context, Manifest.permission.CALL_PHONE)) return false
        val uri = Uri.fromParts("tel", number, null)
        try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.placeCall(uri, Bundle())
            return true
        } catch (_: Exception) {
        }
        return try {
            context.startActivity(Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Best available location: instant last-known fix, then a fresh one if it arrives within [timeoutMs]. */
    @SuppressLint("MissingPermission")
    fun lastKnown(context: Context): Location? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION) && !has(context, Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var best: Location? = null
        try {
            for (p in lm.getProviders(true)) {
                val l = lm.getLastKnownLocation(p) ?: continue
                if (best == null || l.time > best.time) best = l
            }
        } catch (_: Exception) {
        }
        return best
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun freshLocation(context: Context, timeoutMs: Long, callback: (Location?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        var done = false
        val fallback = lastKnown(context)
        fun finish(l: Location?) {
            if (done) return
            done = true
            callback(l ?: fallback)
        }
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION) && !has(context, Manifest.permission.ACCESS_COARSE_LOCATION)) {
            finish(null); return
        }
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val provider = when {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) && has(context, Manifest.permission.ACCESS_FINE_LOCATION) -> LocationManager.GPS_PROVIDER
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> null
            }
            if (provider == null) { finish(null); return }
            if (Build.VERSION.SDK_INT >= 30) {
                val cs = CancellationSignal()
                lm.getCurrentLocation(provider, cs, ContextCompat.getMainExecutor(context)) { loc: Location? -> finish(loc) }
                main.postDelayed({ cs.cancel(); finish(null) }, timeoutMs)
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        lm.removeUpdates(this)
                        finish(location)
                    }
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                main.postDelayed({ lm.removeUpdates(listener); finish(null) }, timeoutMs)
            }
        } catch (e: Exception) {
            finish(null)
        }
    }
}

/**
 * The "I'm in trouble" flow. One voice command ("Jarvis, emergency" or your secret phrase) and, with no
 * screen contact at all, it:
 *   1. texts every trusted contact with your live location,
 *   2. calls your first trusted contact (or emergency services, if you chose that),
 *   3. keeps texting fresh locations every few minutes until you say "I'm safe" + your passcode.
 * Main thread only.
 */
class EmergencyManager(
    private val context: Context,
    private val prefs: Prefs,
    private val speaker: Speaker,
    private val say: (String) -> Unit,
) {
    companion object {
        private const val UPDATE_INTERVAL_MS = 3 * 60_000L
        private const val MAX_UPDATES = 10
        private const val RETRIGGER_GUARD_MS = 4_000L
    }

    private val main = Handler(Looper.getMainLooper())
    var active = false
        private set
    private var updatesSent = 0
    private var lastTriggerAt = 0L

    private val updateRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            if (updatesSent >= MAX_UPDATES) return
            updatesSent++
            PhoneOps.freshLocation(context, 12_000) { loc ->
                if (active) sendToAll("EMERGENCY UPDATE $updatesSent. ${locationText(loc)}")
            }
            main.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    private fun locationText(l: Location?): String {
        if (l == null) return "Location unavailable right now."
        val ageMin = ((System.currentTimeMillis() - l.time) / 60_000L).coerceAtLeast(0)
        val link = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", l.latitude, l.longitude)
        val acc = if (l.hasAccuracy()) " (accuracy ${l.accuracy.toInt()} m)" else ""
        val at = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        return "Location: $link$acc, fix ${ageMin} min old, sent $at."
    }

    /** @return how many contacts were texted */
    private fun sendToAll(body: String): Int {
        var n = 0
        for (c in prefs.contacts) if (PhoneOps.sendSms(context, c.number, body)) n++
        return n
    }

    fun trigger() {
        val now = SystemClock.elapsedRealtime()
        if (active && now - lastTriggerAt < RETRIGGER_GUARD_MS) return
        lastTriggerAt = now

        val firstTime = !active
        active = true
        if (prefs.silentEmergency) {
            // Leave no visible or audible trace on the phone while someone may be watching it.
            speaker.muted = true
        } else {
            JarvisBus.emergency = true
            JarvisBus.add("!! EMERGENCY MODE ACTIVE")
        }

        // 1. Text everyone right now using the last known location (instant), then refine below.
        val quick = PhoneOps.lastKnown(context)
        val texted = sendToAll(
            "EMERGENCY! I need help. Please call me right away and, if I do not answer, alert the police. " +
                locationText(quick) + " Sent automatically by my JARVIS assistant."
        )

        // 2. Call.
        if (firstTime) placeEmergencyCall()

        // 3. Refined location a few seconds later, then periodic updates.
        PhoneOps.freshLocation(context, 12_000) { loc ->
            if (active && loc != null) sendToAll("EMERGENCY: precise location. ${locationText(loc)}")
        }
        if (firstTime) {
            updatesSent = 0
            main.removeCallbacks(updateRunnable)
            main.postDelayed(updateRunnable, UPDATE_INTERVAL_MS)
        }

        // Spoken feedback only when not in silent mode (speaker.muted already enforces this).
        if (prefs.contacts.isEmpty()) say("Emergency mode on. You have no trusted contacts saved, so I could not send any messages.")
        else say("Emergency mode on. I texted $texted contacts with your location.")
    }

    private fun placeEmergencyCall() {
        val target: String? = when {
            prefs.callEmergencyServices -> prefs.emergencyNumber
            prefs.callOnSos -> prefs.contacts.firstOrNull()?.number ?: prefs.emergencyNumber
            prefs.contacts.isEmpty() -> prefs.emergencyNumber // nobody to text or call: dial emergency services
            else -> null
        }
        if (target != null) PhoneOps.placeCall(context, target)
    }

    /** Ends emergency mode and tells contacts it was a false alarm / you're safe. */
    fun allClear() {
        if (!active) { say("No emergency is active."); return }
        active = false
        JarvisBus.emergency = false
        main.removeCallbacks(updateRunnable)
        speaker.muted = false
        sendToAll("I am safe now. Please ignore my earlier emergency alerts. Sent by my JARVIS assistant.")
        JarvisBus.add("Emergency cleared")
        say("Emergency mode cleared. I told your contacts you are safe.")
    }

    fun shutdown() {
        main.removeCallbacks(updateRunnable)
    }
}
