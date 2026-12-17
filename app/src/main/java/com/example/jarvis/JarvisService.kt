package com.example.jarvis

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * The always-on JARVIS. Runs as a foreground service (Android shows its notification; that is how it is
 * allowed to keep the microphone open with the screen off).
 *
 * Flow for every thing you say:
 *   heard -> wake word? -> pull out spoken passcode -> parse -> passcode needed? -> do it -> speak result
 */
class JarvisService : Service(), VoiceEngine.Listener {

    companion object {
        const val ACTION_START = "com.example.jarvis.START"
        const val ACTION_STOP = "com.example.jarvis.STOP"
        const val ACTION_SOS = "com.example.jarvis.SOS"
        const val EXTRA_AUTOSTART = "autostart"

        private const val CHANNEL_ID = "jarvis_core"
        private const val CHANNEL_ACTIVATE = "jarvis_activate"
        private const val NOTIF_ID = 7
        private const val NOTIF_ID_ACTIVATE = 8

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, JarvisService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            Prefs(context).enabled = false
            context.stopService(Intent(context, JarvisService::class.java))
        }

        /**
         * Android 14+ does not let a microphone service start by itself in the background (e.g. after a reboot).
         * In that case we leave a notification; one tap on it brings JARVIS back.
         */
        fun postActivateNotice(context: Context) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ACTIVATE, "Activate JARVIS", NotificationManager.IMPORTANCE_DEFAULT)
                )
                val open = Intent(context, MainActivity::class.java)
                    .putExtra(EXTRA_AUTOSTART, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val pi = PendingIntent.getActivity(context, 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val n = NotificationCompat.Builder(context, CHANNEL_ACTIVATE)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("JARVIS is offline")
                    .setContentText("Tap to bring JARVIS back online")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
                nm.notify(NOTIF_ID_ACTIVATE, n)
            } catch (_: Exception) {
            }
        }
    }

    private class Pending(val cmd: Command, val expiresAt: Long)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var speaker: Speaker
    private lateinit var contacts: ContactResolver
    private lateinit var emergency: EmergencyManager
    private lateinit var actions: Actions
    private lateinit var voice: VoiceEngine
    private lateinit var orb: OrbOverlay
    private var wakeLock: PowerManager.WakeLock? = null

    private var started = false
    private var commandModeUntil = 0L
    private var pending: Pending? = null

    private val renewWakeLock = object : Runnable {
        override fun run() {
            acquireWakeLock()
            main.postDelayed(this, 11 * 60 * 60 * 1000L)
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        speaker = Speaker(this, prefs) { speaking -> if (speaking) voice.pause() else voice.resume() }
        contacts = ContactResolver(this, prefs)
        emergency = EmergencyManager(this, prefs, speaker) { say(it) }
        actions = Actions(this, prefs, contacts, speaker)
        voice = VoiceEngine(this, prefs, this)
        orb = OrbOverlay(this)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.enabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SOS -> {
                if (!started && !goForeground()) { stopSelf(); return START_NOT_STICKY }
                if (!started) startEverything()
                triggerEmergency()
                return START_STICKY
            }
        }
        if (!goForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) startEverything()
        return START_STICKY
    }

    override fun onDestroy() {
        try { voice.stop() } catch (_: Exception) {}
        try { speaker.shutdown() } catch (_: Exception) {}
        try { orb.hide() } catch (_: Exception) {}
        emergency.shutdown()
        actions.cancelPending()
        main.removeCallbacksAndMessages(null)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        JarvisBus.running = false
        JarvisBus.status = "OFFLINE"
        started = false
        super.onDestroy()
    }

    private fun startEverything() {
        started = true
        prefs.enabled = true
        JarvisBus.running = true
        JarvisBus.status = "STARTING"
        main.removeCallbacks(renewWakeLock)
        main.post(renewWakeLock)
        voice.start()
        orb.show(prefs.showOrb)
        Thread { contacts.refresh(); contacts.best("warmup") }.start()
        JarvisBus.add("JARVIS online")
        say("JARVIS online, ${prefs.honorific}.")
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listen").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
            wl.acquire(12 * 60 * 60 * 1000L)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ foreground + notification

    private fun hasLocation() =
        PhoneOps.has(this, Manifest.permission.ACCESS_FINE_LOCATION) || PhoneOps.has(this, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun goForeground(): Boolean {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= 30) {
            val mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            val withLoc = mic or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            val attempts = if (hasLocation()) listOf(withLoc, mic) else listOf(mic)
            for (t in attempts) {
                try {
                    startForeground(NOTIF_ID, notif, t)
                    return true
                } catch (_: Exception) {
                }
            }
            postActivateNotice(this)
            return false
        }
        return try {
            startForeground(NOTIF_ID, notif)
            true
        } catch (_: Exception) {
            postActivateNotice(this)
            false
        }
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "JARVIS is listening", NotificationManager.IMPORTANCE_LOW))
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, JarvisService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val sos = PendingIntent.getService(
            this, 3, Intent(this, JarvisService::class.java).setAction(ACTION_SOS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("JARVIS")
            .setContentText("Listening. Say \"Jarvis\" followed by a command.")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "SOS", sos)
            .addAction(0, "Stop", stop)
            .build()
    }

    // ------------------------------------------------------------------ output

    private fun say(text: String) {
        if (!speaker.muted) JarvisBus.add("JARVIS: $text")
        speaker.say(text)
    }

    private fun logYou(text: String) {
        if (!speaker.muted) JarvisBus.add("YOU: $text")
    }

    // ------------------------------------------------------------------ VoiceEngine.Listener

    override fun onStatus(status: String) { JarvisBus.status = status }

    override fun onLevel(level: Float) { JarvisBus.level = level }

    override fun onPartial(text: String) {
        JarvisBus.partial = if (speaker.muted) "" else CommandParser.redact(text)
    }

    override fun onHeard(alternatives: List<String>) {
        JarvisBus.partial = ""
        val now = SystemClock.elapsedRealtime()

        // A secret phrase triggers an emergency even without the wake word.
        val duress = Fuzzy.norm(prefs.duressPhrase)
        if (duress.isNotEmpty() && alternatives.any { Fuzzy.norm(it).contains(duress) }) {
            triggerEmergency()
            return
        }

        var text: String? = null
        for (a in alternatives) {
            val after = CommandParser.afterWakeWord(a)
            if (after != null) { text = after; break }
        }
        if (text == null) {
            if (now < commandModeUntil) text = alternatives.first() else return
        }
        handleUtterance(text)
    }

    // ------------------------------------------------------------------ the brain

    private fun handleUtterance(text: String) {
        val now = SystemClock.elapsedRealtime()
        commandModeUntil = 0L

        val extracted = CommandParser.extractPasscode(text)
        val cmd = CommandParser.parse(extracted.text)

        if (cmd is Command.Emergency) { triggerEmergency(); return }

        logYou(if (extracted.passcode != null) "${extracted.text} [passcode]".trim() else extracted.text)

        if (cmd is Command.Empty) {
            val p = pending
            when {
                extracted.passcode != null && p != null && now < p.expiresAt -> authorizeAndRun(p.cmd, extracted.passcode)
                extracted.passcode != null -> say("I have nothing waiting for authorization.")
                else -> { say("Yes, ${prefs.honorific}?"); commandModeUntil = now + 8_000L }
            }
            return
        }

        if (!prefs.needsPasscode(cmd)) { run(cmd); return }
        authorizeAndRun(cmd, extracted.passcode)
    }

    private fun authorizeAndRun(cmd: Command, code: String?) {
        val now = SystemClock.elapsedRealtime()
        if (!prefs.hasPasscode) {
            say("No passcode is set, ${prefs.honorific}. Please open the app and set one.")
            return
        }
        if (code == null) {
            pending = Pending(cmd, now + 30_000L)
            commandModeUntil = now + 12_000L
            say("Passcode required.")
            return
        }
        val r = prefs.verifyPasscode(code)
        when (r.status) {
            Prefs.Status.OK -> run(cmd)
            Prefs.Status.WRONG -> {
                pending = Pending(cmd, now + 30_000L)
                commandModeUntil = now + 10_000L
                say("Incorrect passcode.")
            }
            Prefs.Status.LOCKED -> {
                pending = null
                say("Too many wrong attempts. Passcode commands are locked for ${(r.lockedSeconds + 59) / 60} minutes.")
            }
            Prefs.Status.NOT_SET -> say("No passcode is set, ${prefs.honorific}.")
        }
    }

    private fun run(cmd: Command) {
        pending = null
        when (cmd) {
            is Command.Emergency -> triggerEmergency()
            is Command.AllClear -> {
                emergency.allClear()
                orb.setStealth(false)
                orb.setEmergency(false)
            }
            is Command.Shutdown -> {
                say("Shutting down. Goodbye, ${prefs.honorific}.")
                prefs.enabled = false
                main.postDelayed({ stopSelf() }, 2_500L)
            }
            is Command.Question -> ask(cmd.text)
            is Command.Unknown -> {
                if (prefs.aiKey.isNotBlank()) ask(cmd.text)
                else say("I'm afraid I didn't understand that, ${prefs.honorific}.")
            }
            is Command.Empty -> {}
            else -> actions.execute(cmd) { say(it) }
        }
    }

    private fun ask(question: String) {
        if (prefs.aiKey.isBlank()) {
            actions.execute(Command.WebSearch(question)) { say(it) }
            return
        }
        AiBrain.ask(prefs.aiKey, prefs.aiModel, prefs.honorific, question) { reply ->
            say(reply ?: "I couldn't reach my knowledge service, ${prefs.honorific}.")
        }
    }

    private fun triggerEmergency() {
        emergency.trigger()
        orb.setEmergency(true)
        orb.setStealth(prefs.silentEmergency)
    }
}
