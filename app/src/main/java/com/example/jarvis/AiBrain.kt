package com.example.jarvis

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional: answers open questions ("who wrote Hamlet?", "explain compound interest") with Claude.
 * Only used when you paste an Anthropic API key in Settings. Only the already-redacted question text is
 * sent, never your passcode, contacts or notifications. Without a key JARVIS falls back to a web search.
 */
object AiBrain {

    private val main = Handler(Looper.getMainLooper())

    fun ask(apiKey: String, model: String, honorific: String, question: String, onReply: (String?) -> Unit) {
        Thread {
            val reply = try {
                call(apiKey, model, honorific, question)
            } catch (e: Exception) {
                null
            }
            main.post { onReply(reply) }
        }.start()
    }

    private fun call(apiKey: String, model: String, honorific: String, question: String): String? {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 220)
            .put(
                "system",
                "You are JARVIS, a calm, dry-witted voice assistant on the user's phone. Your reply will be read aloud: " +
                    "answer in one to three short sentences, plain text only, no markdown, no lists. " +
                    "Address the user as \"$honorific\" occasionally, not every time."
            )
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", question)))

        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 25_000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val content = json.getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") sb.append(block.optString("text"))
            }
            return sb.toString().trim().ifEmpty { null }
        } finally {
            conn.disconnect()
        }
    }
}
