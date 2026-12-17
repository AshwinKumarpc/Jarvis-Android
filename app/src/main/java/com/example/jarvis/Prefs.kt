package com.example.jarvis

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class TrustedContact(val name: String, val number: String)

/** All settings, plus the spoken-passcode check. Stored privately on the phone only. */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)

    companion object {
        /** Nothing needs the passcode. */
        const val LEVEL_NONE = 0
        /** Calls, messages, screen taps, shutdown and "all clear" need the passcode. Default. */
        const val LEVEL_CALLS_AND_MESSAGES = 1
        /** Every command except Emergency needs the passcode. */
        const val LEVEL_EVERYTHING = 2

        private const val PBKDF2_ITERATIONS = 60_000
        private const val FAILS_BEFORE_LOCK = 5
    }

    // ---------------------------------------------------------------- simple settings

    var protectionLevel: Int
        get() = sp.getInt("level", LEVEL_CALLS_AND_MESSAGES)
        set(v) = sp.edit().putInt("level", v).apply()

    var honorific: String
        get() = sp.getString("honorific", "sir") ?: "sir"
        set(v) = sp.edit().putString("honorific", v.trim().ifEmpty { "sir" }).apply()

    /** Country calling code used to turn "98765 43210" into a WhatsApp-ready number. */
    var countryCode: String
        get() = sp.getString("cc", "91") ?: "91"
        set(v) = sp.edit().putString("cc", v.filter { it.isDigit() }.ifEmpty { "91" }).apply()

    /** In an emergency stay completely quiet: no spoken replies, nothing that tells anyone what is happening. */
    var silentEmergency: Boolean
        get() = sp.getBoolean("silent_sos", true)
        set(v) = sp.edit().putBoolean("silent_sos", v).apply()

    var callOnSos: Boolean
        get() = sp.getBoolean("call_sos", true)
        set(v) = sp.edit().putBoolean("call_sos", v).apply()

    var callEmergencyServices: Boolean
        get() = sp.getBoolean("call_112", false)
        set(v) = sp.edit().putBoolean("call_112", v).apply()

    var emergencyNumber: String
        get() = sp.getString("em_number", "112") ?: "112"
        set(v) = sp.edit().putString("em_number", v.filter { it.isDigit() || it == '+' }.ifEmpty { "112" }).apply()

    /** A secret phrase that triggers an emergency without the wake word, e.g. "code blue". Blank = off. */
    var duressPhrase: String
        get() = sp.getString("duress", "") ?: ""
        set(v) = sp.edit().putString("duress", v.trim()).apply()

    var showOrb: Boolean
        get() = sp.getBoolean("orb", true)
        set(v) = sp.edit().putBoolean("orb", v).apply()

    /** Briefly mutes media volume at the moment listening starts, to hide the recogniser's beep. */
    var muteBeep: Boolean
        get() = sp.getBoolean("mute_beep", false)
        set(v) = sp.edit().putBoolean("mute_beep", v).apply()

    var preferOffline: Boolean
        get() = sp.getBoolean("offline", false)
        set(v) = sp.edit().putBoolean("offline", v).apply()

    var speakReplies: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) = sp.edit().putBoolean("speak", v).apply()

    var autoStart: Boolean
        get() = sp.getBoolean("autostart", true)
        set(v) = sp.edit().putBoolean("autostart", v).apply()

    /** True while the user wants JARVIS running (so it can come back after a reboot). */
    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Optional: let JARVIS answer open questions with Claude. Blank = off. */
    var aiKey: String
        get() = sp.getString("ai_key", "") ?: ""
        set(v) = sp.edit().putString("ai_key", v.trim()).apply()

    var aiModel: String
        get() = sp.getString("ai_model", "claude-haiku-5-5") ?: "claude-haiku-5-5"
        set(v) = sp.edit().putString("ai_model", v.trim().ifEmpty { "claude-haiku-5-5" }).apply()

    // ---------------------------------------------------------------- emergency contacts

    var contacts: List<TrustedContact>
        get() {
            val raw = sp.getString("trusted", "[]") ?: "[]"
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).map {
                    val o = arr.getJSONObject(it)
                    TrustedContact(o.getString("name"), o.getString("number"))
                }
            } catch (e: Exception) {
                emptyList()
            }
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(JSONObject().put("name", it.name).put("number", it.number)) }
            sp.edit().putString("trusted", arr.toString()).apply()
        }

    // ---------------------------------------------------------------- spoken passcode

    enum class Status { OK, WRONG, LOCKED, NOT_SET }
    data class VerifyResult(val status: Status, val lockedSeconds: Long = 0)

    val hasPasscode: Boolean get() = sp.contains("pc_hash")

    /** 4 to 12 digits. Stored only as a salted PBKDF2 hash, never in plain text. */
    fun setPasscode(code: String): Boolean {
        if (!code.matches(Regex("\\d{4,12}"))) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        sp.edit()
            .putString("pc_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pc_hash", Base64.encodeToString(hash(code, salt), Base64.NO_WRAP))
            .putInt("fails", 0)
            .putLong("lock_until", 0L)
            .apply()
        return true
    }

    fun clearPasscode() {
        sp.edit().remove("pc_salt").remove("pc_hash").putInt("fails", 0).putLong("lock_until", 0L).apply()
    }

    private fun hash(code: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(code.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    /** Five wrong tries in a row lock passcode commands for 5, 10, 20, ... minutes (max 60). Emergency is never locked. */
    fun verifyPasscode(candidate: String): VerifyResult {
        val saltB64 = sp.getString("pc_salt", null)
        val hashB64 = sp.getString("pc_hash", null)
        if (saltB64 == null || hashB64 == null) return VerifyResult(Status.NOT_SET)

        val now = System.currentTimeMillis()
        val lockUntil = sp.getLong("lock_until", 0L)
        if (now < lockUntil) return VerifyResult(Status.LOCKED, (lockUntil - now + 999) / 1000)

        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val expected = Base64.decode(hashB64, Base64.NO_WRAP)
        val ok = MessageDigest.isEqual(expected, hash(candidate, salt))
        if (ok) {
            sp.edit().putInt("fails", 0).putLong("lock_until", 0L).apply()
            return VerifyResult(Status.OK)
        }
        val fails = sp.getInt("fails", 0) + 1
        val edit = sp.edit().putInt("fails", fails)
        if (fails % FAILS_BEFORE_LOCK == 0) {
            val rounds = fails / FAILS_BEFORE_LOCK
            val minutes = minOf(60L, 5L * (1L shl (rounds - 1).coerceAtMost(4)))
            val until = now + minutes * 60_000L
            edit.putLong("lock_until", until)
            edit.apply()
            return VerifyResult(Status.LOCKED, minutes * 60)
        }
        edit.apply()
        return VerifyResult(Status.WRONG)
    }

    /** Does this command need the passcode at the current protection level? */
    fun needsPasscode(cmd: Command): Boolean = when (cmd.risk()) {
        Command.Risk.NONE -> false
        Command.Risk.HIGH -> protectionLevel >= LEVEL_CALLS_AND_MESSAGES
        Command.Risk.NORMAL -> protectionLevel >= LEVEL_EVERYTHING
    }
}
