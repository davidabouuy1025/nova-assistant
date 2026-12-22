package com.personal.nova.nlu

/**
 * Matches what was heard against real names. An offline model has never seen your contacts, so it writes the
 * nearest dictionary words ("shaun" as "shawn", "youtube" as "you tube"). Spelling and sound are both compared.
 */
object Fuzzy {
    data class Match<T>(val item: T, val score: Double)

    fun <T> rank(query: String, items: Collection<T>, threshold: Double = 0.72, name: (T) -> String): List<Match<T>> =
        items.map { Match(it, score(query, name(it))) }.filter { it.score >= threshold }.sortedByDescending { it.score }

    fun score(heard: String, name: String): Double {
        val q = words(heard)
        val n = words(name)
        if (q.isEmpty() || n.isEmpty()) return 0.0
        val whole = similar(q.joinToString(""), n.joinToString(""))
        if (whole == 1.0) return 1.0
        // Part of the name: "sam" for "Sam Taylor", "maps" for "Google Maps".
        var part = 0.0
        if (q.size < n.size) {
            for (start in 0..n.size - q.size) {
                val s = similar(q.joinToString(""), n.subList(start, start + q.size).joinToString(""))
                part = maxOf(part, s * if (start == 0) 0.95 else 0.92)
            }
        }
        return maxOf(whole, part)
    }

    private fun similar(a: String, b: String): Double {
        if (a == b) return 1.0
        val spelling = ratio(a, b)
        val sa = sound(a)
        val sb = sound(b)
        // Very short sound codes collide all the time, so they only count when the spelling is also close.
        val soundScore = if (minOf(sa.length, sb.length) >= 3) ratio(sa, sb) * 0.9 else if (sa == sb && spelling >= 0.4) 0.8 else 0.0
        return maxOf(spelling, soundScore * 0.8 + spelling * 0.2)
    }

    private fun words(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").split(" ").filter { it.isNotEmpty() }

    private fun ratio(a: String, b: String) = 1.0 - distance(a, b).toDouble() / maxOf(a.length, b.length, 1)

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) {
                next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            row = next
        }
        return row[b.length]
    }

    /** A small Metaphone-style code: keeps consonant sounds, drops vowels after the first letter. */
    internal fun sound(word: String): String {
        var s = word
        for ((from, to) in rules) s = s.replace(from, to)
        val out = StringBuilder()
        s.forEachIndexed { i, c ->
            val code = if (c in "aeiouy") (if (i == 0) 'a' else null) else c
            if (code != null && out.lastOrNull() != code) out.append(code)
        }
        return out.toString()
    }

    private val rules = listOf(
        Regex("^kn") to "n", Regex("^wr") to "r", Regex("^wh") to "w", Regex("^x") to "s",
        Regex("ph") to "f", Regex("gh(?=[^aeiou]|$)") to "", Regex("tch") to "x", Regex("ch|sh|tio") to "x",
        Regex("ck") to "k", Regex("c(?=[eiy])") to "s", Regex("c|q") to "k",
        Regex("dg(?=[eiy])") to "j", Regex("z") to "s", Regex("v") to "f", Regex("d") to "t", Regex("b") to "p",
        Regex("(?<=[aeiou])h") to "", Regex("th") to "t",
    )
}
