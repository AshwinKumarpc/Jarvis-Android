package com.example.jarvis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Brings JARVIS back after a reboot or an app update, if it was running before. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = Prefs(context)
        if (!prefs.autoStart || !prefs.enabled) return
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+ forbids starting a microphone service from the background; ask for one tap instead.
            JarvisService.postActivateNotice(context)
        } else {
            try {
                JarvisService.start(context)
            } catch (e: Exception) {
                JarvisService.postActivateNotice(context)
            }
        }
    }
}
