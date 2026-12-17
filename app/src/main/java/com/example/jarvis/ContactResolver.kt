package com.example.jarvis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** Finds people in the phone's contacts (plus the trusted emergency contacts) by spoken name. */
class ContactResolver(private val context: Context, private val prefs: Prefs) {

    data class Entry(val name: String, val number: String)
    data class Match(val entry: Entry, val score: Int)

    companion object {
        /** Below this a match is considered "not found" rather than risk calling the wrong person. */
        const val MIN_SCORE = 60
    }

    private var cache: List<Entry>? = null
    private var cachedAt = 0L

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun all(): List<Entry> {
        val now = System.currentTimeMillis()
        val c = cache
        if (c != null && now - cachedAt < 5 * 60_000L) return c
        val list = ArrayList<Entry>()
        // Trusted contacts first, so "mom" resolves to the number you configured for emergencies too.
        prefs.contacts.forEach { list.add(Entry(it.name, it.number)) }
        if (hasPermission()) {
            try {
                val byName = LinkedHashMap<String, Pair<Entry, Boolean>>() // name -> (entry, isMobile)
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.TYPE,
                    ),
                    null, null, null,
                )?.use { cur ->
                    while (cur.moveToNext()) {
                        val name = cur.getString(0) ?: continue
                        val number = cur.getString(1) ?: continue
                        val mobile = cur.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                        val key = name.lowercase()
                        val existing = byName[key]
                        if (existing == null || (!existing.second && mobile)) byName[key] = Pair(Entry(name, number), mobile)
                    }
                }
                byName.values.forEach { list.add(it.first) }
            } catch (_: Exception) {
            }
        }
        cache = list
        cachedAt = now
        return list
    }

    fun refresh() { cache = null }

    fun best(query: String): Match? {
        var top: Match? = null
        for (e in all()) {
            val s = Fuzzy.score(query, e.name)
            if (s >= MIN_SCORE && (top == null || s > top.score)) top = Match(e, s)
        }
        return top
    }

    /**
     * "mom I'll be late" -> (Mom, "I'll be late"). Tries the first 1 to 4 words as the name and
     * keeps the split that matches a contact best.
     */
    fun splitNameAndBody(rest: String): Pair<Match, String>? {
        val words = rest.trim().split(Regex("\\s+"))
        var bestMatch: Match? = null
        var bestLen = 0
        for (k in 1..minOf(4, words.size)) {
            val m = best(words.subList(0, k).joinToString(" ")) ?: continue
            if (bestMatch == null || m.score > bestMatch.score) { bestMatch = m; bestLen = k }
        }
        val match = bestMatch ?: return null
        val body = words.drop(bestLen).joinToString(" ").trim()
        return Pair(match, body)
    }

    /** Email address for a spoken name, or null. */
    fun emailFor(name: String): String? {
        if (!hasPermission()) return null
        var bestAddr: String? = null
        var bestScore = 0
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                ),
                null, null, null,
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val n = cur.getString(0) ?: continue
                    val a = cur.getString(1) ?: continue
                    val s = Fuzzy.score(name, n)
                    if (s >= MIN_SCORE && s > bestScore) { bestScore = s; bestAddr = a }
                }
            }
        } catch (_: Exception) {
        }
        return bestAddr
    }
}
