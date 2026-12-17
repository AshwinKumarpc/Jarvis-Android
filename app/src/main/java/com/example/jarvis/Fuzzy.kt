package com.example.jarvis

/**
 * Forgiving name matching. Speech recognition mangles names ("Mummy" -> "mommy", "Rahul" -> "rahool"),
 * so contact and app lookups use this score (0..100) instead of exact comparison.
 * Pure Kotlin so it can be unit-tested on a JVM.
 */
object Fuzzy {

    fun norm(s: String): String =
        s.lowercase()
            .replace(Regex("[^\\p{L}\\p{Nd} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Edit distance. */
    fun lev(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[b.length]
    }

    /** Words people use interchangeably for the same contact. */
    private val ALIAS_GROUPS: List<Set<String>> = listOf(
        setOf("mom", "mother", "mummy", "mommy", "mama", "maa", "amma", "mum", "mumma", "mummi", "mataji"),
        setOf("dad", "father", "papa", "pappa", "daddy", "appa", "baba", "pitaji", "pa"),
        setOf("brother", "bro", "bhai", "bhaiya", "bhaiyya", "anna"),
        setOf("sister", "sis", "didi", "behen", "behan", "akka"),
        setOf("grandma", "grandmother", "granny", "nani", "dadi", "nanny"),
        setOf("grandpa", "grandfather", "nana", "dada", "nanu"),
        setOf("wife", "wifey", "biwi"),
        setOf("husband", "hubby"),
    )

    private fun aliasVariants(q: String): Set<String> {
        for (g in ALIAS_GROUPS) if (q in g) return g - q
        return emptySet()
    }

    /** 0..100, how well [query] (what the user said) matches [candidate] (a contact name or app label). */
    fun score(query: String, candidate: String): Int {
        val q = norm(query)
        val c = norm(candidate)
        if (q.length < 2 || c.isEmpty()) return 0
        var best = base(q, c)
        for (v in aliasVariants(q)) best = maxOf(best, base(v, c) - 3)
        return best
    }

    private fun base(q: String, c: String): Int {
        if (q == c) return 100
        val ct = c.split(" ")
        val qt = q.split(" ")
        var s = 0
        if (ct.contains(q)) s = maxOf(s, 90)
        if (c.startsWith(q)) s = maxOf(s, 80)
        if (qt.all { qk -> ct.any { it.startsWith(qk) } }) s = maxOf(s, 72)
        if (c.contains(q) && q.length >= 3) s = maxOf(s, 62)
        if (q.contains(c) && c.length >= 3) s = maxOf(s, 58)
        val longest = maxOf(q.length, c.length)
        if (longest >= 4) {
            val d = lev(q, c)
            if (d <= maxOf(1, longest / 3)) s = maxOf(s, 75 - d * 6)
        }
        if (q.length >= 4) {
            for (t in ct) {
                if (t.length >= 4) {
                    val d = lev(q, t)
                    if (d <= maxOf(1, t.length / 3)) s = maxOf(s, 70 - d * 6)
                }
            }
        }
        return s
    }
}
