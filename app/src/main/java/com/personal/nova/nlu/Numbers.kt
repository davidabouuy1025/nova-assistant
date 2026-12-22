package com.personal.nova.nlu

/** Turns spoken numbers into digits. The speech model writes "twenty five", never "25". */
object Numbers {
    private val small = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    ).withIndex().associate { it.value to it.index }
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        .withIndex().associate { it.value to (it.index + 2) * 10 }

    /** "set it to twenty five" -> "set it to 25"; "seven thirty" -> "7 30"; "three point five" -> "3.5". */
    fun digitize(text: String): String {
        val t = text.split(" ").filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < t.size) {
            val hit = read(t, i)
            if (hit == null) {
                out += t[i++]
                continue
            }
            var (value, next) = hit
            var word = value.toString()
            if (next + 1 < t.size && t[next] == "point" && digit(t[next + 1]) != null) {
                next++
                val decimals = StringBuilder()
                while (next < t.size) decimals.append(digit(t[next]) ?: break).also { next++ }
                word += ".$decimals"
            }
            out += word
            i = next
        }
        return out.joinToString(" ")
    }

    /** "oh one two double three" -> "01233". Null unless every word is part of a phone number. */
    fun phoneNumber(text: String): String? {
        val out = StringBuilder()
        var repeat = 1
        for (word in text.split(" ", "-").filter { it.isNotEmpty() }) {
            val digits = when {
                word == "double" -> { repeat = 2; continue }
                word == "triple" -> { repeat = 3; continue }
                word == "plus" && out.isEmpty() -> "+"
                word == "oh" || word == "o" -> "0"
                word.trimStart('+').isNotEmpty() && word.trimStart('+').all(Char::isDigit) -> word
                word == "hundred" && out.isNotEmpty() -> "00"
                else -> (small[word] ?: tens[word] ?: return null).toString()
            }
            repeat(repeat) { out.append(digits) }
            repeat = 1
        }
        return out.toString().takeIf { it.count(Char::isDigit) >= 2 }
    }

    private fun digit(word: String): Int? = small[word]?.takeIf { it < 10 } ?: word.toIntOrNull()?.takeIf { it in 0..9 }

    private fun underHundred(t: List<String>, i: Int): Pair<Int, Int>? {
        val word = t.getOrNull(i) ?: return null
        tens[word]?.let { ten ->
            val unit = t.getOrNull(i + 1)?.let { small[it] }?.takeIf { it in 1..9 }
            return if (unit != null) ten + unit to i + 2 else ten to i + 1
        }
        small[word]?.let { return it to i + 1 }
        return word.toIntOrNull()?.let { it to i + 1 }
    }

    private fun underThousand(t: List<String>, i: Int): Pair<Int, Int>? {
        val (head, next) = if (t[i] == "a" && t.getOrNull(i + 1) == "hundred") 1 to i + 1 else underHundred(t, i) ?: return null
        if (t.getOrNull(next) != "hundred") return head to next
        val afterAnd = if (t.getOrNull(next + 1) == "and") next + 2 else next + 1
        val rest = underHundred(t, afterAnd) ?: return head * 100 to next + 1
        return head * 100 + rest.first to rest.second
    }

    private fun read(t: List<String>, i: Int): Pair<Int, Int>? {
        val (head, next) = if (t[i] == "a" && t.getOrNull(i + 1) == "thousand") 1 to i + 1 else underThousand(t, i) ?: return null
        if (t.getOrNull(next) != "thousand" || head > 999) return head to next
        val rest = if (next + 1 < t.size) underThousand(t, next + 1) else null
        return if (rest != null) head * 1000 + rest.first to rest.second else head * 1000 to next + 1
    }
}
