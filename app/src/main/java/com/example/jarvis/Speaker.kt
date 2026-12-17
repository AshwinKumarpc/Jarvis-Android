package com.example.jarvis

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * JARVIS's voice. Call every method from the main thread.
 * [onSpeakingChanged] fires true when speech starts and false when the queue is empty, so the
 * microphone can be paused while JARVIS talks (otherwise it would hear itself).
 */
class Speaker(
    context: Context,
    private val prefs: Prefs,
    private val onSpeakingChanged: (Boolean) -> Unit,
) : TextToSpeech.OnInitListener {

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private val backlog = ArrayList<String>()
    private var pending = 0
    private var counter = 0

    /** While true nothing is spoken (silent emergency mode). */
    var muted = false

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        val r = t.setLanguage(Locale.getDefault())
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) t.setLanguage(Locale.US)
        t.setPitch(0.88f)
        t.setSpeechRate(1.0f)
        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finished() }
            @Deprecated("Required by the abstract base class")
            override fun onError(utteranceId: String?) { finished() }
        })
        ready = true
        main.post {
            val queued = ArrayList(backlog)
            backlog.clear()
            queued.forEach { speakNow(it) }
        }
    }

    private fun finished() {
        main.post {
            if (pending > 0) pending--
            if (pending == 0) onSpeakingChanged(false)
        }
    }

    fun say(text: String) {
        if (muted || !prefs.speakReplies || text.isBlank()) return
        if (!ready) { backlog.add(text); return }
        speakNow(text)
    }

    private fun speakNow(text: String) {
        val t = tts ?: return
        if (pending == 0) onSpeakingChanged(true)
        pending++
        counter++
        val rc = t.speak(text, TextToSpeech.QUEUE_ADD, null, "jarvis_$counter")
        if (rc != TextToSpeech.SUCCESS) finished()
    }

    fun stopNow() {
        tts?.stop()
        backlog.clear()
        if (pending > 0) { pending = 0; onSpeakingChanged(false) }
    }

    fun shutdown() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }
}
