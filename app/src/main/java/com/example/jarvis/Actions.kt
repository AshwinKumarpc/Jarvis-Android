package com.example.jarvis

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ResolveInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Does the actual work for each [Command]. Main thread only.
 * Every path reports back through the `say` callback so you always hear what happened.
 */
class Actions(
    private val context: Context,
    private val prefs: Prefs,
    private val contacts: ContactResolver,
    private val speaker: Speaker,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var cancellable: Runnable? = null

    private val sir: String get() = prefs.honorific

    fun execute(cmd: Command, say: (String) -> Unit) {
        when (cmd) {
            is Command.Call -> call(cmd, say)
            is Command.Message -> message(cmd, say)
            is Command.OpenApp -> openApp(cmd.name, say)
            is Command.Flashlight -> flashlight(cmd.on, say)
            is Command.Volume -> volume(cmd, say)
            is Command.Ringer -> ringer(cmd.mode, say)
            is Command.Brightness -> brightness(cmd, say)
            is Command.Alarm -> alarm(cmd, say)
            is Command.Timer -> timer(cmd, say)
            is Command.Media -> media(cmd.key, say)
            is Command.PlayQuery -> play(cmd, say)
            is Command.Navigate -> navigate(cmd.destination, say)
            is Command.WebSearch -> webSearch(cmd.query, say)
            is Command.Tell -> tell(cmd.info, say)
            is Command.ReadNotifications -> readNotifications(say)
            is Command.AnswerCall -> answerCall(say)
            is Command.EndCall -> endCall(say)
            is Command.GlobalAction -> globalAction(cmd.action, say)
            is Command.ClickText -> clickText(cmd.text, say)
            is Command.TypeText -> typeText(cmd.text, say)
            is Command.SettingsPanel -> settingsPanel(cmd.panel, say)
            is Command.Cancel -> cancel(say)
            is Command.Help -> say(helpText())
            is Command.Greeting -> say(greeting())
            is Command.Thanks -> say("At your service, $sir.")
            // Handled by JarvisService itself:
            is Command.Emergency, is Command.AllClear, is Command.Shutdown,
            is Command.Question, is Command.Unknown, is Command.Empty -> {}
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun has(permission: String) = PhoneOps.has(context, permission)

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:wake").acquire(4000)
            }
        } catch (_: Exception) {
        }
    }

    private fun launch(intent: Intent): Boolean = try {
        wakeScreen()
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun isInstalled(pkg: String) = context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** Runs [block] after [delayMs] unless the user says "cancel". No delay in silent emergency mode. */
    private fun schedule(delayMs: Long, block: () -> Unit) {
        cancellable?.let { main.removeCallbacks(it) }
        val r = Runnable { cancellable = null; block() }
        cancellable = r
        main.postDelayed(r, if (speaker.muted) 0L else delayMs)
    }

    fun cancelPending(): Boolean {
        val r = cancellable ?: return false
        main.removeCallbacks(r)
        cancellable = null
        return true
    }

    private fun cancel(say: (String) -> Unit) {
        say(if (cancelPending()) "Cancelled, $sir." else "There is nothing to cancel.")
    }

    /** "98765 43210", "+91 98765-43210" or "nine eight seven six five ..." -> digits, else null. */
    private fun spokenNumber(target: String): String? {
        val cleaned = target.replace(Regex("[\\s\\-().]"), "")
        if (cleaned.matches(Regex("\\+?\\d{3,15}"))) return cleaned
        val viaWords = CommandParser.extractPasscode(target).passcode
        if (viaWords != null && viaWords.length >= 5) return viaWords
        return null
    }

    private fun matchFor(name: String): ContactResolver.Match? {
        spokenNumber(name)?.let { return ContactResolver.Match(ContactResolver.Entry(it, it), 100) }
        return contacts.best(name)
    }

    // ------------------------------------------------------------------ calls and messages

    private fun call(cmd: Command.Call, say: (String) -> Unit) {
        if (!has(Manifest.permission.CALL_PHONE)) {
            say("I don't have phone permission yet, $sir. Please run setup in the app."); return
        }
        val m = matchFor(cmd.target)
        if (m == null) { say("I couldn't find ${cmd.target} in your contacts."); return }
        val fuzzy = m.score < 90
        say(if (fuzzy) "Calling ${m.entry.name}. Say cancel to stop." else "Calling ${m.entry.name}.")
        schedule(if (fuzzy) 4500L else 1400L) {
            if (!PhoneOps.placeCall(context, m.entry.number)) say("The call could not be placed.")
        }
    }

    private fun message(cmd: Command.Message, say: (String) -> Unit) {
        // Work out who and what.
        var match: ContactResolver.Match? = null
        var body: String? = cmd.body
        if (cmd.name != null && cmd.body != null) {
            match = matchFor(cmd.name)
            if (match == null && cmd.channel != Command.Channel.EMAIL) {
                say("I couldn't find ${cmd.name} in your contacts."); return
            }
        } else if (cmd.rest != null) {
            val first = cmd.rest.substringBefore(' ')
            if (first.matches(Regex("\\+?\\d{6,15}"))) {
                match = ContactResolver.Match(ContactResolver.Entry(first, first), 100)
                body = cmd.rest.substringAfter(' ', "")
            } else {
                val sp = contacts.splitNameAndBody(cmd.rest)
                if (sp != null) { match = sp.first; body = sp.second }
            }
        }

        if (cmd.channel == Command.Channel.EMAIL) { email(cmd, match, say); return }

        if (match == null) { say("I couldn't tell who the message is for, $sir."); return }
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) { say("What should the message say, $sir?"); return }

        val target = match
        val fuzzy = target.score < 90
        say(if (fuzzy) "Messaging ${target.entry.name}: $text. Say cancel to stop." else "Messaging ${target.entry.name}.")
        schedule(if (fuzzy) 4500L else 1400L) {
            when (cmd.channel) {
                Command.Channel.SMS -> sendSms(target.entry, text, say)
                Command.Channel.WHATSAPP -> sendWhatsApp(target.entry, text, say)
                Command.Channel.EMAIL -> {}
            }
        }
    }

    private fun sendSms(to: ContactResolver.Entry, text: String, say: (String) -> Unit) {
        if (!has(Manifest.permission.SEND_SMS)) { say("I don't have SMS permission yet. Please run setup."); return }
        say(if (PhoneOps.sendSms(context, to.number, text)) "Message sent to ${to.name}." else "I couldn't send that message.")
    }

    private fun waNumber(number: String): String {
        var d = number.filter { it.isDigit() || it == '+' }
        if (d.startsWith("+")) return d.drop(1)
        if (d.startsWith("00")) return d.drop(2)
        d = d.trimStart('0')
        return if (d.length <= 10) prefs.countryCode + d else d
    }

    private fun sendWhatsApp(to: ContactResolver.Entry, text: String, say: (String) -> Unit) {
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { isInstalled(it) }
        if (pkg == null) { say("WhatsApp isn't installed."); return }
        val uri = Uri.parse("https://wa.me/${waNumber(to.number)}?text=${Uri.encode(text)}")
        if (!launch(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))) { say("I couldn't open WhatsApp."); return }
        val svc = JarvisAccessibilityService.instance
        if (svc != null) {
            svc.armSend(setOf(pkg), 20_000L) { ok ->
                say(if (ok) "WhatsApp message sent to ${to.name}." else "I opened the chat but couldn't press send. The phone may be locked.")
            }
        } else {
            say("WhatsApp is open with your message ready. Turn on JARVIS accessibility so I can press send for you.")
        }
    }

    private fun email(cmd: Command.Message, matched: ContactResolver.Match?, say: (String) -> Unit) {
        var name: String? = cmd.name
        var body: String? = cmd.body
        var addr: String? = null
        if (name != null) {
            addr = contacts.emailFor(name)
        } else if (cmd.rest != null) {
            val words = cmd.rest.trim().split(Regex("\\s+"))
            for (k in minOf(3, words.size) downTo 1) {
                val candidate = words.subList(0, k).joinToString(" ")
                val a = contacts.emailFor(candidate)
                if (a != null) { addr = a; name = candidate; body = words.drop(k).joinToString(" "); break }
            }
        }
        if (addr == null && matched != null) addr = contacts.emailFor(matched.entry.name)
        if (addr == null) { say("I couldn't find an email address for that contact."); return }
        val to: String = addr
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) { say("What should the email say, $sir?"); return }

        say("Emailing ${name ?: to}.")
        schedule(1400L) {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$to"))
                .putExtra(Intent.EXTRA_SUBJECT, "Message")
                .putExtra(Intent.EXTRA_TEXT, text)
            val pkg = intent.resolveActivity(context.packageManager)?.packageName
            if (!launch(intent)) { say("I couldn't open your email app."); return@schedule }
            val svc = JarvisAccessibilityService.instance
            if (svc != null) {
                svc.armSend(setOfNotNull(pkg), 20_000L) { ok ->
                    say(if (ok) "Email sent." else "The email is ready but I couldn't press send.")
                }
            } else say("The email is ready. Turn on JARVIS accessibility so I can press send for you.")
        }
    }

    private fun answerCall(say: (String) -> Unit) {
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS)) { say("I don't have permission to answer calls yet."); return }
        try {
            (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
            say("Answered.")
        } catch (e: Exception) {
            say("I couldn't answer the call.")
        }
    }

    private fun endCall(say: (String) -> Unit) {
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS) || Build.VERSION.SDK_INT < 28) {
            say("I can't end calls on this phone."); return
        }
        try {
            val ended = (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).endCall()
            say(if (ended) "Call ended." else "There is no call to end.")
        } catch (e: Exception) {
            say("I couldn't end the call.")
        }
    }

    // ------------------------------------------------------------------ apps, web, maps

    private fun openApp(name: String, say: (String) -> Unit) {
        val pm = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps: List<ResolveInfo> = pm.queryIntentActivities(query, 0)
        var best: ResolveInfo? = null
        var bestScore = 0
        var bestLabel = ""
        for (ri in apps) {
            val label = ri.loadLabel(pm).toString()
            val s = Fuzzy.score(name, label)
            if (s > bestScore) { bestScore = s; best = ri; bestLabel = label }
        }
        if (best == null || bestScore < 60) { say("I couldn't find an app called $name."); return }
        val intent = pm.getLaunchIntentForPackage(best.activityInfo.packageName)
        if (intent == null) { say("I couldn't open $bestLabel."); return }
        say(if (launch(intent)) "Opening $bestLabel." else "I couldn't open $bestLabel.")
    }

    private fun webSearch(q: String, say: (String) -> Unit) {
        val i = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q)
        val ok = launch(i) || launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(q)}")))
        say(if (ok) "Searching for $q." else "I couldn't open a browser.")
    }

    private fun navigate(dest: String, say: (String) -> Unit) {
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(dest)}"))
        if (isInstalled("com.google.android.apps.maps")) nav.setPackage("com.google.android.apps.maps")
        val ok = launch(nav) || launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")))
        say(if (ok) "Starting navigation to $dest." else "I couldn't open a maps app.")
    }

    private fun play(cmd: Command.PlayQuery, say: (String) -> Unit) {
        val q = cmd.query
        val svc = cmd.service?.lowercase()
        val ok = when {
            svc == "spotify" -> launch(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(q)}")))
            svc == null -> launch(
                Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    .putExtra(SearchManager.QUERY, q)
            ) || playYoutube(q)
            else -> playYoutube(q)
        }
        say(if (ok) "Playing $q." else "I couldn't find a player for that.")
    }

    private fun playYoutube(q: String): Boolean {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}"))
        if (isInstalled("com.google.android.youtube")) i.setPackage("com.google.android.youtube")
        return launch(i)
    }

    private fun settingsPanel(panel: Command.Panel, say: (String) -> Unit) {
        val (action, label) = when (panel) {
            Command.Panel.WIFI ->
                Pair(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS, "Wi-Fi")
            Command.Panel.BLUETOOTH -> Pair(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")
            Command.Panel.AIRPLANE -> Pair(Settings.ACTION_AIRPLANE_MODE_SETTINGS, "airplane mode")
            Command.Panel.DATA -> Pair(Settings.ACTION_WIRELESS_SETTINGS, "mobile data")
            Command.Panel.LOCATION -> Pair(Settings.ACTION_LOCATION_SOURCE_SETTINGS, "location")
            Command.Panel.DISPLAY -> Pair(Settings.ACTION_DISPLAY_SETTINGS, "display")
            Command.Panel.SOUND -> Pair(Settings.ACTION_SOUND_SETTINGS, "sound")
        }
        say(if (launch(Intent(action))) "Opening $label settings. Android doesn't let apps flip that switch directly." else "I couldn't open settings.")
    }

    // ------------------------------------------------------------------ hardware

    private fun flashlight(on: Boolean, say: (String) -> Unit) {
        try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = cm.cameraIdList.filter { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            val id = ids.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: ids.firstOrNull()
            if (id == null) { say("This phone has no flashlight."); return }
            cm.setTorchMode(id, on)
            say(if (on) "Flashlight on." else "Flashlight off.")
        } catch (e: Exception) {
            say("I couldn't control the flashlight.")
        }
    }

    private fun volume(cmd: Command.Volume, say: (String) -> Unit) {
        val stream = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream)
        try {
            val reply = when (cmd.action) {
                Command.VolumeAction.UP -> { audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); "Volume up." }
                Command.VolumeAction.DOWN -> { audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); "Volume down." }
                Command.VolumeAction.MAX -> { audio.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI); "Volume at maximum." }
                Command.VolumeAction.MIN -> { audio.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI); "Volume at minimum." }
                Command.VolumeAction.MUTE -> { audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); "Muted." }
                Command.VolumeAction.UNMUTE -> { audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI); "Unmuted." }
                Command.VolumeAction.SET -> {
                    val p = (cmd.percent ?: 50).coerceIn(0, 100)
                    audio.setStreamVolume(stream, (max * p / 100.0).roundToInt(), AudioManager.FLAG_SHOW_UI)
                    "Volume at $p percent."
                }
            }
            say(reply)
        } catch (e: SecurityException) {
            say("Android wouldn't let me change the volume.")
        }
    }

    private fun ringer(mode: Command.RingerMode, say: (String) -> Unit) {
        try {
            audio.ringerMode = when (mode) {
                Command.RingerMode.SILENT -> AudioManager.RINGER_MODE_SILENT
                Command.RingerMode.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
                Command.RingerMode.NORMAL -> AudioManager.RINGER_MODE_NORMAL
            }
            say(when (mode) {
                Command.RingerMode.SILENT -> "Phone on silent."
                Command.RingerMode.VIBRATE -> "Phone on vibrate."
                Command.RingerMode.NORMAL -> "Ringer on."
            })
        } catch (e: SecurityException) {
            say("Android needs Do Not Disturb access for that. Please allow it in setup.")
        }
    }

    private fun brightness(cmd: Command.Brightness, say: (String) -> Unit) {
        if (!Settings.System.canWrite(context)) { say("I need permission to change system settings. Please allow it in setup."); return }
        try {
            val cr = context.contentResolver
            val current = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
            val target = when (cmd.action) {
                Command.BrightnessAction.UP -> minOf(255, current + 50)
                Command.BrightnessAction.DOWN -> maxOf(5, current - 50)
                Command.BrightnessAction.MAX -> 255
                Command.BrightnessAction.MIN -> 10
                Command.BrightnessAction.SET -> ((cmd.percent ?: 50) * 255 / 100).coerceIn(5, 255)
            }
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
            say("Brightness at ${target * 100 / 255} percent.")
        } catch (e: Exception) {
            say("I couldn't change the brightness.")
        }
    }

    private fun media(key: Command.MediaKey, say: (String) -> Unit) {
        val code = when (key) {
            Command.MediaKey.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            Command.MediaKey.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            Command.MediaKey.TOGGLE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            Command.MediaKey.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            Command.MediaKey.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        say("Done.")
    }

    // ------------------------------------------------------------------ clock

    private fun alarm(cmd: Command.Alarm, say: (String) -> Unit) {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, cmd.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, cmd.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val h12 = if (cmd.hour % 12 == 0) 12 else cmd.hour % 12
        val label = String.format(Locale.US, "%d:%02d %s", h12, cmd.minute, if (cmd.hour < 12) "AM" else "PM")
        say(if (launch(i)) "Alarm set for $label." else "I couldn't set the alarm.")
    }

    private fun timer(cmd: Command.Timer, say: (String) -> Unit) {
        val secs = cmd.seconds.coerceIn(1, 86_400)
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val h = secs / 3600; val m = (secs % 3600) / 60; val s = secs % 60
        val parts = ArrayList<String>()
        if (h > 0) parts.add("$h hour" + if (h > 1) "s" else "")
        if (m > 0) parts.add("$m minute" + if (m > 1) "s" else "")
        if (s > 0) parts.add("$s second" + if (s > 1) "s" else "")
        say(if (launch(i)) "Timer set for ${parts.joinToString(" ")}." else "I couldn't set the timer.")
    }

    // ------------------------------------------------------------------ information

    private fun tell(info: Command.Info, say: (String) -> Unit) {
        when (info) {
            Command.Info.TIME -> say("It's ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())}.")
            Command.Info.DATE -> say("Today is ${SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())}.")
            Command.Info.BATTERY -> {
                val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                if (level < 0) { say("I can't read the battery right now."); return }
                val pct = level * 100 / scale
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                say("Battery is at $pct percent${if (charging) " and charging" else ""}.")
            }
        }
    }

    private fun readNotifications(say: (String) -> Unit) {
        if (!JarvisNotificationListener.isEnabled(context)) {
            say("Notification access isn't turned on. Please enable it in setup, $sir."); return
        }
        val list = JarvisNotificationListener.recent(6)
        if (list.isEmpty()) { say("You have no new notifications."); return }
        val sb = StringBuilder("You have ${list.size} notification${if (list.size > 1) "s" else ""}. ")
        for (n in list.take(5)) {
            sb.append(n.app).append(": ")
            if (n.title.isNotBlank()) sb.append(n.title).append(". ")
            if (n.text.isNotBlank()) sb.append(n.text.take(140)).append(". ")
        }
        say(sb.toString())
    }

    // ------------------------------------------------------------------ screen control

    private fun accessibilityOrExplain(say: (String) -> Unit): JarvisAccessibilityService? {
        val svc = JarvisAccessibilityService.instance
        if (svc == null) say("Accessibility access isn't turned on. Please enable JARVIS in Accessibility settings.")
        return svc
    }

    private fun globalAction(action: Command.Global, say: (String) -> Unit) {
        val svc = accessibilityOrExplain(say) ?: return
        say(if (svc.global(action)) "Done." else "That didn't work.")
    }

    private fun clickText(text: String, say: (String) -> Unit) {
        val svc = accessibilityOrExplain(say) ?: return
        say(if (svc.clickByText(text)) "Done." else "I couldn't find $text on the screen.")
    }

    private fun typeText(text: String, say: (String) -> Unit) {
        val svc = accessibilityOrExplain(say) ?: return
        say(if (svc.typeText(text)) "Typed." else "There's no text field ready to type into.")
    }

    // ------------------------------------------------------------------ small talk

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when {
            h < 5 -> "Good evening"
            h < 12 -> "Good morning"
            h < 17 -> "Good afternoon"
            else -> "Good evening"
        }
        return "$part, $sir. All systems online."
    }

    private fun helpText(): String =
        "I can call and message people, send WhatsApp and email, open apps, set alarms and timers, " +
            "control volume, brightness, the flashlight and music, navigate, read your notifications and press buttons on screen. " +
            "In trouble, say emergency, and I will alert your trusted contacts with your location."
}
