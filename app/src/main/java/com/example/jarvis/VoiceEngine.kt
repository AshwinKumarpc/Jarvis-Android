package com.example.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Keeps the speech recogniser running back-to-back so JARVIS is always listening.
 * Everything here runs on the main thread (a SpeechRecognizer requirement).
 */
class VoiceEngine(
    private val context: Context,
    private val prefs: Prefs,
    private val listener: Listener,
) {
    interface Listener {
        /** Final transcript alternatives, best first. */
        fun onHeard(alternatives: List<String>)
        fun onPartial(text: String)
        fun onLevel(level: Float)
        fun onStatus(status: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var paused = false
    private var beepGuarded = false
    private var lastLevelAt = 0L

    private val beginRunnable = Runnable { begin() }
    private val unguardRunnable = Runnable { unguardBeep() }

    fun start() {
        if (running) return
        running = true
        paused = false
        schedule(0)
    }

    fun stop() {
        running = false
        main.removeCallbacks(beginRunnable)
        main.removeCallbacks(unguardRunnable)
        unguardBeep()
        destroyRecognizer()
        listener.onStatus("OFFLINE")
    }

    /** Stop listening while JARVIS is speaking. */
    fun pause() {
        paused = true
        main.removeCallbacks(beginRunnable)
        try { recognizer?.cancel() } catch (_: Exception) {}
        unguardBeep()
    }

    fun resume(delayMs: Long = 450) {
        if (!running) return
        paused = false
        schedule(delayMs)
    }

    private fun schedule(delayMs: Long) {
        main.removeCallbacks(beginRunnable)
        main.postDelayed(beginRunnable, delayMs)
    }

    private fun begin() {
        if (!running || paused) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onStatus("MICROPHONE PERMISSION NEEDED")
            schedule(5000)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onStatus("NO SPEECH ENGINE (install Google app)")
            schedule(10_000)
            return
        }
        try {
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
                it.setRecognitionListener(recognitionListener)
                recognizer = it
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                if (prefs.preferOffline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            }
            guardBeep()
            r.startListening(intent)
        } catch (e: Exception) {
            destroyRecognizer()
            listener.onStatus("RESTARTING VOICE ENGINE")
            schedule(1500)
        }
    }

    private fun destroyRecognizer() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    // ---- beep suppression (optional): mute media for a moment as listening begins/ends

    private fun guardBeep() {
        if (!prefs.muteBeep || beepGuarded) return
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            beepGuarded = true
            main.removeCallbacks(unguardRunnable)
            main.postDelayed(unguardRunnable, 900)
        } catch (_: Exception) {}
    }

    private fun unguardBeep() {
        if (!beepGuarded) return
        try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        beepGuarded = false
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            listener.onStatus("LISTENING")
            main.removeCallbacks(unguardRunnable)
            main.postDelayed(unguardRunnable, 250)
        }

        override fun onBeginningOfSpeech() { listener.onStatus("HEARING YOU") }

        override fun onRmsChanged(rmsdB: Float) {
            val now = System.currentTimeMillis()
            if (now - lastLevelAt < 60) return
            lastLevelAt = now
            listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            guardBeep()
            listener.onLevel(0f)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!p.isNullOrBlank()) listener.onPartial(p)
        }

        override fun onResults(results: Bundle?) {
            val alts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                .filter { it.isNotBlank() }
            listener.onLevel(0f)
            // Deliver first: the handler may pause() us (e.g. to speak), which cancels the restart below.
            if (alts.isNotEmpty()) listener.onHeard(alts)
            schedule(200)
        }

        override fun onError(error: Int) {
            listener.onLevel(0f)
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> schedule(250)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { destroyRecognizer(); schedule(1500) }
                SpeechRecognizer.ERROR_CLIENT -> { destroyRecognizer(); schedule(800) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    listener.onStatus("MICROPHONE PERMISSION NEEDED")
                    schedule(5000)
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> {
                    listener.onStatus("NETWORK ISSUE, RETRYING")
                    destroyRecognizer()
                    schedule(2500)
                }
                12, 13 -> { // language not supported / unavailable
                    listener.onStatus("SPEECH LANGUAGE UNAVAILABLE")
                    destroyRecognizer()
                    schedule(8000)
                }
                else -> { destroyRecognizer(); schedule(1200) }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
