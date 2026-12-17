package com.example.jarvis

import java.util.Locale

/**
 * Turns what the speech recogniser heard into a [Command]. Pure Kotlin (no Android imports).
 *
 * Typical flow:  heard -> afterWakeWord() -> extractPasscode() -> parse()
 */
object CommandParser {

    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    // ------------------------------------------------------------------ wake word

    private val WAKE = re("\\b(?:jarvis|jarvish|jarves|jarvas|jarviz|garvis|charvis|jervis|jar vis|jarvi's)\\b")

    fun hasWakeWord(text: String): Boolean = WAKE.containsMatchIn(text)

    /**
     * Text spoken after the wake word, or null when the wake word was not said.
     * "Hey Jarvis, call mom" -> "call mom".  "call mom Jarvis" -> "call mom".  "Jarvis" -> "".
     */
    fun afterWakeWord(text: String): String? {
        val m = WAKE.find(text) ?: return null
        val strip = charArrayOf(',', '.', ':', '!', '?', ' ', ';', '-')
        val after = text.substring(m.range.last + 1).trim(*strip)
        if (after.isNotEmpty()) return after
        val before = text.substring(0, m.range.first)
            .replace(re("\\b(?:hey|ok|okay|hi|hello)\\s*$"), "")
            .trim(*strip)
        return before
    }

    // ------------------------------------------------------------------ passcode

    data class Extracted(val passcode: String?, val text: String)

    private val STRICT_DIGIT_WORDS = mapOf(
        "zero" to '0', "one" to '1', "two" to '2', "three" to '3', "four" to '4',
        "five" to '5', "six" to '6', "seven" to '7', "eight" to '8', "nine" to '9', "niner" to '9',
    )

    /** Words a speech engine often produces instead of a digit; only trusted when a digit follows. */
    private val HOMOPHONE_DIGITS = mapOf(
        "oh" to '0', "o" to '0', "won" to '1', "to" to '2', "too" to '2', "tree" to '3',
        "for" to '4', "fore" to '4', "ate" to '8',
    )

    private val FILLER_AFTER_KEY = setOf("is", "equals", "number", "the", "its", "it's", "are", "was", "code")
    private val FILLER_BEFORE_KEY = setOf("the", "my", "and", "with", "using", "use", "its", "it's", "also", "plus")

    private val KEY_NORMALISE = re(
        "\\b(?:pass ?word|pass ?code|pin ?code|pin number|secret code|security code|access code|pass ?key|pin)\\b"
    )

    private fun core(t: String): String = t.trim { !it.isLetterOrDigit() }.lowercase()

    private fun isAllDigits(s: String) = s.isNotEmpty() && s.all { it.isDigit() }

    private fun digitOf(c: String): Char? = STRICT_DIGIT_WORDS[c] ?: HOMOPHONE_DIGITS[c]

    private fun isDigitLike(c: String): Boolean =
        isAllDigits(c) || STRICT_DIGIT_WORDS.containsKey(c) || HOMOPHONE_DIGITS.containsKey(c)

    /**
     * Pulls a spoken passcode out of an utterance, in any position:
     *   "call mom, the password is 124421"          -> (124421, "call mom,")
     *   "password one two four four two one call mom" -> (124421, "call mom")
     *   "124421"                                      -> (124421, "")
     * Spoken digits ("one two four ...", "double four") are converted.
     */
    fun extractPasscode(input: String): Extracted {
        val norm = KEY_NORMALISE.replace(input.replace('’', '\''), "password")
        val tokens = norm.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return Extracted(null, input)

        val keyIdx = tokens.indexOfFirst { core(it) == "password" }
        if (keyIdx >= 0) {
            var j = keyIdx + 1
            while (j < tokens.size && core(tokens[j]) in FILLER_AFTER_KEY) j++
            val sb = StringBuilder()
            var k = j
            loop@ while (k < tokens.size) {
                val c = core(tokens[k])
                val next = if (k + 1 < tokens.size) core(tokens[k + 1]) else ""
                when {
                    isAllDigits(c) -> { sb.append(c); k++ }
                    c == "double" || c == "triple" -> {
                        val d = digitOf(next)
                        if (d != null) {
                            repeat(if (c == "double") 2 else 3) { sb.append(d) }
                            k += 2
                        } else break@loop
                    }
                    STRICT_DIGIT_WORDS.containsKey(c) -> { sb.append(STRICT_DIGIT_WORDS[c]); k++ }
                    HOMOPHONE_DIGITS.containsKey(c) && isDigitLike(next) -> { sb.append(HOMOPHONE_DIGITS[c]); k++ }
                    else -> break@loop
                }
            }
            if (sb.isEmpty()) return Extracted(null, input)
            val before = tokens.subList(0, keyIdx).toMutableList()
            while (before.isNotEmpty() && core(before.last()) in FILLER_BEFORE_KEY) before.removeAt(before.size - 1)
            val after = tokens.subList(k, tokens.size)
            return Extracted(sb.toString(), (before + after).joinToString(" "))
        }

        // No keyword: maybe the whole utterance is just the code ("one two four four two one", "124421").
        val body = tokens.filter { core(it) !in setOf("it's", "its", "is", "the") }
        if (body.isNotEmpty()) {
            val cores = body.map { core(it) }
            val strong = cores.all { isAllDigits(it) || STRICT_DIGIT_WORDS.containsKey(it) }
            val loose = cores.size >= 3 && cores.all { isDigitLike(it) || it == "double" || it == "triple" }
            if (strong || loose) {
                val sb = StringBuilder()
                var i = 0
                while (i < cores.size) {
                    val c = cores[i]
                    if (isAllDigits(c)) sb.append(c)
                    else if ((c == "double" || c == "triple") && i + 1 < cores.size) {
                        val d = digitOf(cores[i + 1])
                        if (d != null) { repeat(if (c == "double") 2 else 3) { sb.append(d) }; i++ }
                    } else digitOf(c)?.let { sb.append(it) }
                    i++
                }
                if (sb.isNotEmpty()) return Extracted(sb.toString(), "")
            }
        }
        return Extracted(null, input)
    }

    /** Text safe to show on screen / log: any spoken passcode removed. */
    fun redact(text: String): String {
        val e = extractPasscode(text)
        return if (e.passcode != null) (e.text + " [passcode]").trim() else text
    }

    // ------------------------------------------------------------------ cleaning

    private val LEAD_FILLER = re(
        "^(?:(?:hey|ok|okay|so|um|uh|well|please|kindly|just|now|can you|could you|would you|will you|" +
            "i want you to|i need you to|i'd like you to|i would like you to|go ahead and|and)\\s+)+"
    )
    private val TRAIL_FILLER = re("(?:\\s+(?:please|for me|right now|now|thanks|thank you|sir|boss))+$")

    private fun clean(raw: String): String {
        val trim = charArrayOf(' ', '.', ',', '!', '?', ';')
        var t = raw.trim().replace('’', '\'').replace(Regex("\\s+"), " ").trim(*trim)
        t = LEAD_FILLER.replace(t, "")
        t = TRAIL_FILLER.replace(t, "")
        return t.trim(*trim)
    }

    private fun cap(s: String): String =
        s.trim().replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }

    // ------------------------------------------------------------------ rules

    private val ALL_CLEAR = re(
        "\\b(?:i(?:'m| am) safe|all clear|false alarm|(?:cancel|stop|end|abort|clear) (?:the )?(?:emergency|sos))\\b"
    )
    private val EMERGENCY = re(
        "\\b(?:emergency|sos|i(?:'m| am) in danger|in danger|being kidnapped|kidnapped|kidnap|abducted|" +
            "send help|call for help|code red|panic)\\b"
    )
    private val NOT_EMERGENCY_LEAD = re("^(?:open|launch|show|read|what is|what's|tell me about|explain|define)\\b")

    private val SHUTDOWN = re("^(?:shut ?down|stop listening|go offline|power down|deactivate|go to sleep|turn yourself off|stand down)$")
    private val ANSWER = re("^(?:answer|pick up|accept)(?: the| this| my)?(?: phone)?(?: call)?$")
    private val HANGUP = re("^(?:end|hang ?up|disconnect|cut|reject|decline|drop)(?: the| this| my)?(?: phone)?(?: call)?$")

    private val CALL = re(
        "^(?:video call|call|phone|ring|dial|make a (?:phone )?call to|place a (?:phone )?call to|" +
            "give (?:me )?a call to|give a call to)\\s+(?:to\\s+)?(.+)$"
    )

    private val WA_SPELLINGS = re("\\b(?:whats ?app|what's app|watsapp|whatsap)\\b")
    private val VIA_WA = re("\\s+(?:on|via|using|in|through|over)\\s+whatsapp\\b")
    private val MSG_VERB = re(
        "^(?:(?:send|write|compose|drop|shoot)\\s+)?(?:(?:a|an|the|new|quick|short)\\s+)*" +
            "(?:(whatsapp|sms|text|email|e-mail|mail)\\s+)?(message|msg|text|sms|mail|email|e-mail)\\s+(?:to\\s+)?(.+)$"
    )
    private val MSG_SHORT = re("^(text|message|msg|sms|email|e-mail|mail|ping|tell|dm|whatsapp)\\s+(?:to\\s+)?(.+)$")
    private val MSG_SPLIT = re(
        "^(.+?)\\s+(?:saying|says|say|that|telling(?: him| her| them)?|with (?:the )?message|and say|to say)\\s+(.+)$"
    )
    private val MSG_COMMA = re("^([^,]{1,30}?),\\s*(.+)$")

    private fun channelOf(word: String?, viaWa: Boolean): Command.Channel {
        val w = word?.lowercase() ?: ""
        return when {
            w == "whatsapp" || viaWa -> Command.Channel.WHATSAPP
            w == "email" || w == "e-mail" || w == "mail" -> Command.Channel.EMAIL
            else -> Command.Channel.SMS
        }
    }

    private fun parseMessage(t0: String): Command.Message? {
        val viaWa = VIA_WA.containsMatchIn(t0)
        val t = VIA_WA.replace(WA_SPELLINGS.replace(t0, "whatsapp"), "")

        var channel: Command.Channel? = null
        var rest: String? = null

        val v = MSG_VERB.find(t)
        if (v != null) {
            channel = channelOf(v.groupValues[1].ifEmpty { v.groupValues[2] }, viaWa)
            rest = v.groupValues[3]
        } else {
            val s = MSG_SHORT.find(t)
            if (s != null) {
                val verb = s.groupValues[1].lowercase()
                rest = s.groupValues[2]
                if (verb == "tell" && re("^(?:me|us|you)\\b").containsMatchIn(rest)) return null
                channel = channelOf(verb, viaWa)
            }
        }
        if (channel == null || rest == null) return null
        rest = rest.trim()
        if (rest.isEmpty()) return null

        val sp = MSG_SPLIT.find(rest)
        if (sp != null) {
            val body = sp.groupValues[2].replace(re("^that\\s+"), "")
            return Command.Message(channel, sp.groupValues[1].trim(), cap(body), rest)
        }
        val cm = MSG_COMMA.find(rest)
        if (cm != null) return Command.Message(channel, cm.groupValues[1].trim(), cap(cm.groupValues[2]), rest)
        return Command.Message(channel, null, null, rest)
    }

    // --- time helpers

    private val AMPM = re("(\\d{1,2})(?:[:. ]?(\\d{2}))?\\s*([ap])\\.?\\s?m\\b\\.?")
    private val H24 = re("\\b(\\d{1,2})[:.](\\d{2})\\b")
    private val AT_HOUR = re("\\bat (\\d{1,2})\\b(?!\\s*(?:minutes?|mins?|hours?|hrs?))")

    private fun parseAlarm(t: String): Command.Alarm? {
        AMPM.find(t)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val pm = m.groupValues[3].equals("p", ignoreCase = true)
            if (min > 59) return null
            if (h in 1..12) h = if (pm) (h % 12) + 12 else h % 12 else if (h > 23) return null
            return Command.Alarm(h, min)
        }
        H24.find(t)?.let { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            if (h in 0..23 && min in 0..59) return Command.Alarm(h, min)
        }
        AT_HOUR.find(t)?.let { m ->
            val h = m.groupValues[1].toInt()
            if (h in 0..23) return Command.Alarm(h, 0)
        }
        return null
    }

    private val WORD_NUM = mapOf(
        "a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0,
        "six" to 6.0, "seven" to 7.0, "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "fifteen" to 15.0,
        "twenty" to 20.0, "thirty" to 30.0, "half a" to 0.5, "half an" to 0.5,
    )
    private val TIMER_PART = re(
        "(\\d+(?:\\.\\d+)?|half an?|an?|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty)\\s*" +
            "(second|sec|minute|min|hour|hr)s?\\b"
    )

    private fun parseTimer(t: String): Command.Timer? {
        var total = 0.0
        for (m in TIMER_PART.findAll(t)) {
            val amount = m.groupValues[1].lowercase().toDoubleOrNull() ?: WORD_NUM[m.groupValues[1].lowercase()] ?: continue
            total += amount * when (m.groupValues[2].lowercase()) {
                "second", "sec" -> 1.0
                "minute", "min" -> 60.0
                else -> 3600.0
            }
        }
        return if (total >= 1.0) Command.Timer(total.toInt()) else null
    }

    private val PERCENT = re("(\\d{1,3})\\s*(?:%|percent|per cent)?")

    private fun parseVolume(t: String): Command.Volume? {
        val l = t.lowercase()
        if (!(l.contains("volume") || l.contains("louder") || l.contains("quieter") || l.contains("mute") || l.contains("softer"))) return null
        if (re("\\bunmute\\b").containsMatchIn(l)) return Command.Volume(Command.VolumeAction.UNMUTE)
        if (re("\\bmute\\b").containsMatchIn(l)) return Command.Volume(Command.VolumeAction.MUTE)
        if (l.contains("volume")) {
            PERCENT.find(l)?.let { m ->
                val p = m.groupValues[1].toInt()
                if (p in 0..100) return Command.Volume(Command.VolumeAction.SET, p)
            }
        }
        return when {
            re("\\b(?:max|maximum|full|highest)\\b").containsMatchIn(l) -> Command.Volume(Command.VolumeAction.MAX)
            re("\\b(?:min|minimum|lowest|zero)\\b").containsMatchIn(l) -> Command.Volume(Command.VolumeAction.MIN)
            re("\\b(?:up|increase|raise|higher|louder)\\b").containsMatchIn(l) -> Command.Volume(Command.VolumeAction.UP)
            re("\\b(?:down|decrease|lower|reduce|quieter|softer)\\b").containsMatchIn(l) -> Command.Volume(Command.VolumeAction.DOWN)
            else -> null
        }
    }

    private fun parseBrightness(t: String): Command.Brightness? {
        val l = t.lowercase()
        if (!l.contains("brightness")) return null
        PERCENT.find(l)?.let { m ->
            val p = m.groupValues[1].toInt()
            if (p in 0..100) return Command.Brightness(Command.BrightnessAction.SET, p)
        }
        return when {
            re("\\b(?:max|maximum|full|highest)\\b").containsMatchIn(l) -> Command.Brightness(Command.BrightnessAction.MAX)
            re("\\b(?:min|minimum|lowest)\\b").containsMatchIn(l) -> Command.Brightness(Command.BrightnessAction.MIN)
            re("\\b(?:up|increase|raise|higher|more)\\b").containsMatchIn(l) -> Command.Brightness(Command.BrightnessAction.UP)
            re("\\b(?:down|decrease|lower|reduce|less|dim)\\b").containsMatchIn(l) -> Command.Brightness(Command.BrightnessAction.DOWN)
            else -> null
        }
    }

    private fun parseGlobal(t: String): Command? {
        val g = { a: Command.Global -> Command.GlobalAction(a) }
        return when {
            re("^(?:go |press )?back$").containsMatchIn(t) -> g(Command.Global.BACK)
            re("^(?:go (?:to )?|press )?(?:the )?home(?: screen)?$|^close (?:this |the )?app$|^minimi[sz]e$").containsMatchIn(t) -> g(Command.Global.HOME)
            re("^(?:show |open )?(?:the )?(?:recent apps|recents|recent|app switcher|overview|multitask(?:ing)?)$").containsMatchIn(t) -> g(Command.Global.RECENTS)
            re("^lock(?: the)?(?: phone| screen| device)?$|^turn off (?:the )?screen$|^screen off$").containsMatchIn(t) -> g(Command.Global.LOCK)
            re("^(?:take |capture )?(?:a )?screen ?shot$").containsMatchIn(t) -> g(Command.Global.SCREENSHOT)
            re("^(?:open|show|pull down|expand)(?: the)? (?:notifications?|notification (?:panel|shade|bar|drawer))$").containsMatchIn(t) -> g(Command.Global.NOTIFICATIONS)
            re("^(?:open|show|pull down)(?: the)? quick settings$").containsMatchIn(t) -> g(Command.Global.QUICK_SETTINGS)
            re("^scroll down$|^swipe up$|^scroll$").containsMatchIn(t) -> g(Command.Global.SCROLL_DOWN)
            re("^scroll up$|^swipe down$").containsMatchIn(t) -> g(Command.Global.SCROLL_UP)
            else -> null
        }
    }

    private fun parsePanel(t: String): Command.SettingsPanel? {
        val l = t.lowercase()
        if (!re("\\b(?:turn|switch|enable|disable|toggle|open|settings|on|off)\\b").containsMatchIn(l)) return null
        val p = when {
            re("\\bwi-?fi\\b|\\bwi fi\\b|\\bwireless internet\\b").containsMatchIn(l) -> Command.Panel.WIFI
            l.contains("bluetooth") -> Command.Panel.BLUETOOTH
            re("airplane|aeroplane|flight mode").containsMatchIn(l) -> Command.Panel.AIRPLANE
            re("mobile data|cellular|internet").containsMatchIn(l) -> Command.Panel.DATA
            re("location (?:settings|services)|\\bgps\\b").containsMatchIn(l) -> Command.Panel.LOCATION
            l.contains("display settings") -> Command.Panel.DISPLAY
            l.contains("sound settings") -> Command.Panel.SOUND
            else -> null
        }
        return p?.let { Command.SettingsPanel(it) }
    }

    // ------------------------------------------------------------------ main entry

    /** Parse an utterance that has already had the wake word and passcode removed. */
    fun parse(raw: String): Command {
        val t = clean(raw)
        if (t.isEmpty()) return Command.Empty
        val l = t.lowercase()

        // 1. Safety first: all-clear and emergency.
        if (ALL_CLEAR.containsMatchIn(t)) return Command.AllClear
        if (EMERGENCY.containsMatchIn(t) && !NOT_EMERGENCY_LEAD.containsMatchIn(t)) return Command.Emergency

        // 2. Assistant control.
        if (re("^(?:cancel|abort|never ?mind|belay that|don't do it|do not do it|wrong person)(?: that| it| the call| the message)?$").containsMatchIn(t)) return Command.Cancel
        if (SHUTDOWN.containsMatchIn(t)) return Command.Shutdown
        if (ANSWER.containsMatchIn(t)) return Command.AnswerCall
        if (HANGUP.containsMatchIn(t)) return Command.EndCall

        // 3. Calls and messages.
        CALL.find(t)?.let { m ->
            var target = m.groupValues[1].trim()
            target = target.replace(re("\\s+on (?:speaker|loudspeaker|mobile|cell|phone)$"), "").trim()
            if (target.isNotEmpty()) return Command.Call(target)
        }
        if (re("^send(?: it| message| the message)?$").containsMatchIn(t)) return Command.ClickText("Send")
        parseMessage(t)?.let { return it }

        // 4. Alarms, timers.
        if (re("\\balarm\\b|\\bwake me\\b").containsMatchIn(t) && !re("^(?:cancel|stop|delete|turn off)\\b").containsMatchIn(t)) {
            parseAlarm(t)?.let { return it }
        }
        if (re("\\btimer\\b|\\bcountdown\\b|^remind me in\\b").containsMatchIn(t)) {
            parseTimer(t)?.let { return it }
        }

        // 5. Hardware toggles.
        if (re("\\b(?:flash ?light|torch)\\b").containsMatchIn(t)) {
            val off = re("\\b(?:off|disable|stop|kill)\\b").containsMatchIn(t)
            return Command.Flashlight(!off)
        }
        if (re("\\b(?:silent|vibrate|vibration)\\b").containsMatchIn(t) && !l.contains("volume")) {
            return Command.Ringer(
                if (l.contains("vibrat")) Command.RingerMode.VIBRATE else Command.RingerMode.SILENT
            )
        }
        if (re("\\b(?:ring mode|normal mode|ringer on|sound on)\\b").containsMatchIn(t)) return Command.Ringer(Command.RingerMode.NORMAL)
        parseVolume(t)?.let { return it }
        parseBrightness(t)?.let { return it }

        // 6. Media.
        if (re("^(?:pause|stop|halt)(?: the)?(?: music| song| video| playback| playing| media)?$").containsMatchIn(t)) return Command.Media(Command.MediaKey.PAUSE)
        if (re("^(?:resume|continue|unpause)(?: the)?(?: music| song| video| playback| media)?$").containsMatchIn(t)) return Command.Media(Command.MediaKey.PLAY)
        if (re("^play(?: the)?(?: music| song| video| media)?$").containsMatchIn(t)) return Command.Media(Command.MediaKey.PLAY)
        if (re("^(?:next|skip|forward)(?: the)?(?: song| track| video)?$").containsMatchIn(t)) return Command.Media(Command.MediaKey.NEXT)
        if (re("^(?:previous|prev)(?: the)?(?: song| track)?$|^(?:last|play (?:the )?previous) (?:song|track)$").containsMatchIn(t)) return Command.Media(Command.MediaKey.PREVIOUS)
        re("^play\\s+(.+?)(?:\\s+(?:on|in|using|with)\\s+(youtube music|youtube|spotify|gaana|wynk|jiosaavn|saavn|prime music|apple music))?$").find(t)?.let { m ->
            return Command.PlayQuery(m.groupValues[1].trim(), m.groupValues[2].ifEmpty { null })
        }

        // 7. Navigation, information.
        if (re("^take me home$").containsMatchIn(t)) return Command.Navigate("home")
        re("^(?:navigate to|navigate|take me to|directions to|get directions to|give me directions to|drive to|drive me to|how do i get to|how to get to|route to|show route to|show me the way to)\\s*(.*)$").find(t)?.let { m ->
            val dest = m.groupValues[1].trim()
            if (dest.isNotEmpty()) return Command.Navigate(dest)
        }
        if (re("\\b(?:what(?:'s| is)? the time|what time is it|current time|tell me the time|time now)\\b|^time$").containsMatchIn(t)) return Command.Tell(Command.Info.TIME)
        if (re("\\b(?:what(?:'s| is)? the date|today'?s date|what day is (?:it|today)|what is today|current date|tell me the date)\\b|^date$").containsMatchIn(t)) return Command.Tell(Command.Info.DATE)
        if (re("\\bbattery\\b").containsMatchIn(t)) return Command.Tell(Command.Info.BATTERY)
        if (re("^(?:read|check|any|what are|do i have any|tell me)(?: my)?(?: new| latest| unread)?\\s*(?:notifications?|messages?|alerts?)\\b").containsMatchIn(t)) return Command.ReadNotifications

        // 8. Screen control (Accessibility).
        parseGlobal(t)?.let { return it }
        re("^(?:click|tap|press|select|hit|touch)(?: on)?(?: the)?\\s+(.+?)(?: button)?$").find(t)?.let { m ->
            return Command.ClickText(m.groupValues[1].trim())
        }
        re("^(?:type|enter text|input)\\s+(.+)$").find(t)?.let { m -> return Command.TypeText(m.groupValues[1].trim()) }

        // 9. Settings panels, web, apps.
        parsePanel(t)?.let { return it }
        re("^(?:search(?: the web)?(?: for)?|google|look up|find out|search up|bing)\\s+(.+)$").find(t)?.let { m ->
            return Command.WebSearch(m.groupValues[1].trim())
        }
        re("^(?:open|launch|start|run|go to|switch to|bring up)\\s+(?:the\\s+)?(.+?)(?:\\s+app(?:lication)?)?$").find(t)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty()) return Command.OpenApp(name)
        }

        // 10. Small talk and questions.
        if (re("^(?:thanks?|thank you|cheers|good job|well done|nice work)\\b").containsMatchIn(t)) return Command.Thanks
        if (re("^(?:help|commands|what can you do|what do you do|who are you|what are you)\\b").containsMatchIn(t)) return Command.Help
        if (re("^(?:hello|hi|hey|good (?:morning|afternoon|evening|night)|yo|are you there|you there|wake up|status|report|online)\\b").containsMatchIn(t)) return Command.Greeting
        if (re("^(?:who|what|when|where|why|how|which|is|are|can|does|do|did|tell me|explain|define)\\b.+").containsMatchIn(t)) return Command.Question(t)

        return Command.Unknown(t)
    }
}
