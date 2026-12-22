package com.personal.nova.nlu

import java.time.LocalDateTime
import kotlin.math.roundToInt

/** Spoken clock times and durations. Every input here has already been through [Numbers.digitize]. */
object Times {
    private const val MERIDIEM = "am|pm|in the morning|in the afternoon|in the evening|at night|tonight"
    private val relative = Regex("""\b(half|quarter|\d{1,2})(?: minutes?)? (past|after|to) (\d{1,2})\b(?: ($MERIDIEM)\b)?""")
    private val clock = Regex("""\b(\d{1,2})(?:(?::| )(?:0 )?(\d{1,2}))?(?: (?:o'clock|oclock|o clock))?(?: ($MERIDIEM)\b)?""")
    private val unit = Regex("""\b(\d+(?:\.\d+)?|an?)( and a half)? (hours?|minutes?|seconds?)\b( and a half)?""")

    /** "2 hours and 15 minutes", "half an hour", "an hour and a half", "90 seconds". */
    fun duration(text: String): Int? {
        val t = text.replace("half an hour", "30 minutes").replace("half a minute", "30 seconds")
            .replace(Regex("(a )?quarter of an hour"), "15 minutes").replace("couple of", "2").replace("a 2", "2")
        var seconds = 0.0
        for (m in unit.findAll(t)) {
            var n = m.groupValues[1].toDoubleOrNull() ?: 1.0
            if (m.groupValues[2].isNotEmpty() || m.groupValues[4].isNotEmpty()) n += 0.5
            seconds += n * when (m.groupValues[3][0]) { 'h' -> 3600; 'm' -> 60; else -> 1 }
        }
        return seconds.roundToInt().takeIf { it in 1..86_400 }
    }

    /** Resolves to a real hour. With no am/pm it takes the next time that hour comes round. */
    fun clock(text: String, now: LocalDateTime, morning: Boolean = false): Pair<Int, Int>? {
        val t = text.replace(Regex("""\boh\b"""), "0")
        if (Regex("""\b(noon|midday)\b""").containsMatchIn(t)) return 12 to 0
        if ("midnight" in t) return 0 to 0

        val rel = relative.find(t)
        val hour: Int
        val minute: Int
        val part: String
        if (rel != null) {
            val shift = when (val s = rel.groupValues[1]) { "half" -> 30; "quarter" -> 15; else -> s.toInt() }
            val base = rel.groupValues[3].toInt()
            if (rel.groupValues[2] == "to") { hour = if (base == 1) 12 else base - 1; minute = 60 - shift } else { hour = base; minute = shift }
            part = rel.groupValues[4]
        } else {
            val m = clock.find(t) ?: return null
            hour = m.groupValues[1].toInt()
            minute = m.groupValues[2].toIntOrNull() ?: 0
            part = m.groupValues[3]
        }
        if (hour > 23 || minute > 59) return null
        val pm = part == "pm" || part.endsWith("afternoon") || part.endsWith("evening") || part.endsWith("night")
        if (hour > 12 || hour == 0) return hour to minute
        if (part.isNotEmpty()) return (if (pm) hour % 12 + 12 else hour % 12) to minute
        if (morning) return hour % 12 to minute
        if ("tomorrow" in t) return (if (hour in 5..11) hour else hour % 12 + 12) to minute
        val options = listOf(hour % 12, hour % 12 + 12)
        return options.minBy { h ->
            val gap = (h * 60 + minute) - (now.hour * 60 + now.minute)
            if (gap <= 0) gap + 1440 else gap
        } to minute
    }

    /** "in 10 minutes", "at 7 pm", "tomorrow at 9", "tonight". */
    fun moment(text: String, now: LocalDateTime): LocalDateTime? {
        val t = text.trim()
        if (t.startsWith("in ") || t.startsWith("after ")) duration(t)?.let { return now.plusSeconds(it.toLong()) }
        val hm = clock(t, now) ?: when {
            "tonight" in t || "this evening" in t -> 20 to 0
            "tomorrow" in t -> 9 to 0
            else -> return duration(t)?.let { now.plusSeconds(it.toLong()) }
        }
        val today = now.withHour(hm.first).withMinute(hm.second).withSecond(0).withNano(0)
        return if ("tomorrow" in t || !today.isAfter(now)) today.plusDays(1) else today
    }

    fun spoken(hour: Int, minute: Int): String {
        val h = if (hour % 12 == 0) 12 else hour % 12
        val suffix = if (hour < 12) "AM" else "PM"
        return if (minute == 0) "$h $suffix" else "$h:%02d $suffix".format(minute)
    }

    fun spokenDuration(seconds: Int): String {
        val parts = listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second")
        return parts.filter { it.first > 0 }.joinToString(" and ") { (n, u) -> "$n $u" + if (n == 1) "" else "s" }
    }
}
