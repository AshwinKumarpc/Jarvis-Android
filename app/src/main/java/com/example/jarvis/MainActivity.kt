package com.example.jarvis

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat

/**
 * The control panel. You open it once to run setup and set your passcode and emergency contacts;
 * after that JARVIS lives in the background service and is driven entirely by voice.
 */
class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTick = mutableIntStateOf(0)

    // "Grant everything" walks through the steps one by one, advancing each time you come back.
    private var chain: List<Step> = emptyList()
    private var chainIndex = 0
    private var chainActive = false
    private var awaitingReturn = false

    private val runtimeLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    private val singleLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    // ------------------------------------------------------------------ permission helpers

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun requestRuntime(perms: List<String>) {
        val missing = perms.filter { !granted(it) }
        if (missing.isNotEmpty()) runtimeLauncher.launch(missing.toTypedArray())
    }

    private val allRuntime: List<String> by lazy {
        buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
            add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestBackgroundLocation() {
        if (Build.VERSION.SDK_INT < 29) return
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestRuntime(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        // On Android 11+ this opens the system page where you choose "Allow all the time".
        singleLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    private fun openSettings(action: String, withPackage: Boolean = false) {
        try {
            val i = Intent(action)
            if (withPackage) i.data = Uri.parse("package:$packageName")
            startActivity(i)
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
        }
    }

    private val runtimeSteps: List<Step> by lazy {
        listOf(
            Step("Microphone", "Hear “Jarvis” and your commands.", false,
                { granted(Manifest.permission.RECORD_AUDIO) },
                { requestRuntime(listOf(Manifest.permission.RECORD_AUDIO)) }),
            Step("Contacts", "Find people by name, like “Mom”.", false,
                { granted(Manifest.permission.READ_CONTACTS) },
                { requestRuntime(listOf(Manifest.permission.READ_CONTACTS)) }),
            Step("Phone calls", "Place and answer calls without opening the dialer.", false,
                { granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.ANSWER_PHONE_CALLS) },
                { requestRuntime(listOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS)) }),
            Step("Text messages", "Send SMS and emergency alerts without opening anything.", false,
                { granted(Manifest.permission.SEND_SMS) },
                { requestRuntime(listOf(Manifest.permission.SEND_SMS)) }),
            Step("Location", "Share where you are in an emergency.", false,
                { granted(Manifest.permission.ACCESS_FINE_LOCATION) },
                { requestRuntime(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }),
            Step("Notifications", "Show the small “JARVIS is listening” status.", false,
                { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) },
                { requestRuntime(listOf(Manifest.permission.POST_NOTIFICATIONS)) }),
        )
    }

    private val specialSteps: List<Step> by lazy {
        listOf(
            Step("Location all the time", "Lets emergency alerts include your location even with the screen off. Choose “Allow all the time”.", false,
                { Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
                { requestBackgroundLocation() }),
            Step("Display over other apps", "Lets JARVIS open apps while you are not looking at the screen.", false,
                { Settings.canDrawOverlays(this) },
                { openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, withPackage = true) }),
            Step("Accessibility", "Lets JARVIS press Back, Home and Send, and tap buttons for you. Find JARVIS and switch it on.", false,
                { JarvisAccessibilityService.isEnabled(this) },
                { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }),
            Step("Notification access", "Lets JARVIS read your notifications aloud when you ask.", true,
                { JarvisNotificationListener.isEnabled(this) },
                { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }),
            Step("Change system settings", "Lets JARVIS change screen brightness.", true,
                { Settings.System.canWrite(this) },
                { openSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS, withPackage = true) }),
            Step("Do Not Disturb access", "Lets JARVIS switch the phone to silent or vibrate.", true,
                { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted },
                { openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) }),
            Step("Unrestricted battery", "Stops Android from putting JARVIS to sleep in the background.", false,
                { (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName) },
                { openSettings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, withPackage = true) }),
        )
    }

    private val allSteps: List<Step> by lazy { runtimeSteps + specialSteps }

    // ------------------------------------------------------------------ "grant everything"

    private fun startChain() {
        // One dialog sequence for all the ordinary permissions, then each special screen in turn.
        val runtimeAll = Step("Runtime", "", false,
            { allRuntime.all { granted(it) } }, { requestRuntime(allRuntime) })
        chain = listOf(runtimeAll) + specialSteps
        chainIndex = 0
        chainActive = true
        awaitingReturn = false
        advanceChain()
    }

    private fun advanceChain() {
        while (chainIndex < chain.size) {
            val step = chain[chainIndex++]
            if (!step.granted()) {
                awaitingReturn = true
                step.request()
                return
            }
        }
        chainActive = false
        awaitingReturn = false
        refresh()
    }

    // ------------------------------------------------------------------ start / stop / SOS

    private fun activate() {
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            toast("JARVIS needs the microphone first.")
            requestRuntime(listOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        if (!prefs.hasPasscode && prefs.protectionLevel != Prefs.LEVEL_NONE) {
            toast("Set your spoken passcode first (see Spoken Passcode below).")
        }
        try {
            JarvisService.start(this)
        } catch (e: Exception) {
            toast("Could not start JARVIS: ${e.message}")
        }
    }

    private fun sendSos() {
        try {
            ContextCompat.startForegroundService(
                this, Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_SOS)
            )
        } catch (e: Exception) {
            toast("Could not start the emergency alert: ${e.message}")
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun refresh() { refreshTick.intValue++ }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContent {
            val tick = refreshTick.intValue
            JarvisApp(
                prefs = prefs,
                tick = tick,
                steps = allSteps,
                onActivate = { activate() },
                onStop = { JarvisService.stop(this) },
                onGrantAll = { startChain() },
                onSos = { sendSos() },
                onStep = { it.request() },
            )
        }
        handleLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(JarvisService.EXTRA_AUTOSTART, false) == true && !JarvisBus.running) activate()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (chainActive && awaitingReturn) {
            awaitingReturn = false
            handler.postDelayed({ if (chainActive) advanceChain() }, 400)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
