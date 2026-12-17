package com.example.jarvis

/** Everything JARVIS understands. Pure Kotlin (no Android imports) so it can be unit-tested on a JVM. */
sealed class Command {
    /** Only a wake word / only a passcode was spoken. */
    object Empty : Command()

    data class Call(val target: String) : Command()

    enum class Channel { SMS, WHATSAPP, EMAIL }

    /**
     * A message to send. If the speaker used a clear separator ("... saying ...") [name] and [body]
     * are both filled in. Otherwise [rest] holds "name + body" and the executor splits it using the
     * contact list.
     */
    data class Message(
        val channel: Channel,
        val name: String?,
        val body: String?,
        val rest: String?,
    ) : Command()

    data class OpenApp(val name: String) : Command()
    data class Flashlight(val on: Boolean) : Command()

    enum class VolumeAction { UP, DOWN, MAX, MIN, MUTE, UNMUTE, SET }
    data class Volume(val action: VolumeAction, val percent: Int? = null) : Command()

    enum class RingerMode { SILENT, VIBRATE, NORMAL }
    data class Ringer(val mode: RingerMode) : Command()

    enum class BrightnessAction { UP, DOWN, MAX, MIN, SET }
    data class Brightness(val action: BrightnessAction, val percent: Int? = null) : Command()

    data class Alarm(val hour: Int, val minute: Int) : Command()
    data class Timer(val seconds: Int) : Command()

    enum class MediaKey { PLAY, PAUSE, TOGGLE, NEXT, PREVIOUS }
    data class Media(val key: MediaKey) : Command()
    data class PlayQuery(val query: String, val service: String?) : Command()

    data class Navigate(val destination: String) : Command()
    data class WebSearch(val query: String) : Command()
    data class Question(val text: String) : Command()

    enum class Info { TIME, DATE, BATTERY }
    data class Tell(val info: Info) : Command()

    object ReadNotifications : Command()
    object AnswerCall : Command()
    object EndCall : Command()

    enum class Global { BACK, HOME, RECENTS, LOCK, SCREENSHOT, NOTIFICATIONS, QUICK_SETTINGS, SCROLL_DOWN, SCROLL_UP }
    data class GlobalAction(val action: Global) : Command()
    data class ClickText(val text: String) : Command()
    data class TypeText(val text: String) : Command()

    enum class Panel { WIFI, BLUETOOTH, AIRPLANE, DATA, LOCATION, DISPLAY, SOUND }
    data class SettingsPanel(val panel: Panel) : Command()

    object Emergency : Command()
    object AllClear : Command()

    /** "cancel" / "never mind": aborts a call or message that is about to go out. */
    object Cancel : Command()
    object Shutdown : Command()
    object Help : Command()
    object Greeting : Command()
    object Thanks : Command()
    data class Unknown(val text: String) : Command()

    /** Which protection level (see Prefs) first requires the passcode for this command. */
    fun risk(): Risk = when (this) {
        is Emergency, is Empty, is Help, is Greeting, is Thanks, is Cancel -> Risk.NONE
        is Call, is Message, is AnswerCall, is EndCall, is Shutdown, is AllClear,
        is ClickText, is TypeText -> Risk.HIGH
        else -> Risk.NORMAL
    }

    enum class Risk { NONE, NORMAL, HIGH }
}
