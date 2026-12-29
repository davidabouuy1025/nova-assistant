package com.personal.nova.voice

/**
 * The wake phrase as text. The speech model rarely spells "Claude" correctly ("cloud", "clot", "Lord"), and an accent
 * changes how it goes wrong, so this accepts anything that sounds close. It is only used once the sound itself has
 * already been recognised as the wake phrase.
 */
class WakePhrase(phrase: String) {
    private val name = phrase.split(" ").last()
    private val like = SOUNDS_LIKE.getValue(name)
    private val exact = EXACT.getValue(name)

    /** Whether this was clearly something else, such as "Hey Claudia". */
    fun denies(text: String): Boolean = NOT_THE_PHRASE[name]?.containsMatchIn(words(text).take(5).joinToString(" ") { plain(it) }) == true

    /**
     * Whether [text] could be somebody saying the phrase, however badly it was spelled. "Hey look" might still turn out
     * to be "Hey look at that", so it only counts once [ended].
     */
    fun resembles(text: String, ended: Boolean = true): Boolean {
        val w = words(text).take(4).map(::plain)
        if (!ended && w.lastOrNull()?.startsWith("look") == true) return false
        return !denies(text) && w.indices.any { i ->
            (i == 0 && exact.matches(w[i])) || (JOINED.matches(w[i]) && w[i] !in GREETINGS && like.containsMatchIn(w[i])) ||
                (i > 0 && (w[i - 1] in GREETINGS || w[i - 1] in MISHEARD_GREETINGS) && like.matches(w[i]))
        }
    }

    /**
     * Whether [text] is the phrase as some accents come out: "He got open YouTube". Real sentences start like that too,
     * so it only counts at the very start, and with a command or, once [ended], nothing at all after it.
     */
    fun mayBe(text: String, ended: Boolean): Boolean {
        // The speech model also knows Mandarin, where "hey" is a syllable: a short 黑川 is only ever the phrase on its own.
        if (text.isNotEmpty() && text[0] in "黑嘿嗨" && text.length <= 5) return ended
        val w = words(text).map(::plain)
        if (w.size < 2 || w[0] !in GREETINGS && w[0] !in MISHEARD_GREETINGS || WEAK[name]?.contains(w[1]) != true) return false
        return if (w.size == 2) ended else (w[2] in STARTERS && w[2] != "i") || w[2] == "said" || (w[2] in SET && w.getOrNull(3) in ARTICLES)
    }

    /** Whether [text] starts with the phrase, for when it is repeated out of habit. Stricter than [remove]. */
    fun opens(text: String): Boolean {
        val (first, second) = words(text).map(::plain).let { (it.getOrNull(0) ?: return false) to (it.getOrNull(1) ?: return false) }
        return first in GREETINGS && exact.matches(second)
    }

    /** What follows the phrase in [text], which is known to start with it, however it was spelled. */
    fun remove(text: String): String {
        if (text.isNotEmpty() && text[0] in "黑嘿嗨" && text.length <= 5) return ""
        val list = words(text)
        val plain = list.map(::plain)
        return list.drop(length(plain)).joinToString(" ").trim(' ', ',', '.', '!', '?').let { if (it.isEmpty()) "" else it }
    }

    private fun length(w: List<String>): Int {
        if (w.isEmpty()) return 0
        if (JOINED.matches(w[0]) && w[0] !in GREETINGS) return 1
        if (exact.matches(w[0])) return 1
        for (i in 1..2) {
            val word = w.getOrNull(i) ?: break
            if (word in STARTERS && !(word in ALSO_NAMES && w.getOrNull(i + 1) !in AFTER_VERB)) return i
            if (like.matches(word)) return i + 1
        }
        if (w[0] in STARTERS) return 0
        return if (w[0] in GREETINGS || w[0] in MISHEARD_GREETINGS) minOf(2, w.size) else 0
    }

    private fun words(text: String) = text.split(" ", "\n").filter { it.isNotBlank() }
    private fun plain(word: String) = word.lowercase().filter { it.isLetter() || it == '\'' }

    private companion object {
        val GREETINGS = setOf("hey", "hay", "he", "hi", "a", "ok", "okay", "hei", "eh", "ey")
        val MISHEARD_GREETINGS = setOf("pay", "take", "fake", "pake", "pak", "hake", "hak", "they", "say", "hate", "make", "kay", "head")
        val JOINED = Regex("(hey|hay|hake?|ok|okay)[a-z]{2,8}")

        /** Close enough to count straight after a greeting. */
        val SOUNDS_LIKE = mapOf(
            "claude" to Regex("([ckgb]?l|qu|[ckg]r|kel)(a|o|u)[a-z']{0,6}"),
            "nova" to Regex("n?o(v|b|f)[a-z']{0,4}"),
            "computer" to Regex("com?pu[a-z']*|commuter"),
            "jarvis" to Regex("[jc]h?[ae]r?v[a-z']*|service"),
            "buddy" to Regex("b[aiou]r?d?d(y|ie|i|ies)|bud"),
        )

        /** What is left of the name when its "l" and "d" are barely sounded. These are ordinary words, so see [mayBe]. */
        val WEAK = mapOf(
            "claude" to setOf(
                "got", "god", "gott", "gods", "gut", "caught", "cut", "cot", "court", "cord", "card", "cart", "thought", "taught", "fought", "goat", "guard",
                "plot", "gaught", "cod", "gout", "gots", "girl",
            ),
            "nova" to setOf("never", "over", "knows"),
        )

        /** Safe even with no greeting before it. */
        val EXACT = mapOf(
            "claude" to Regex("clau?d?e?|claw(ed|d)?|cl(ou|o|au|aw)(d|t|gh|ght)s?|clau?d'?s"),
            "nova" to Regex("nova'?s?|novel"),
            "computer" to Regex("computer'?s?"),
            "jarvis" to Regex("j[ae]r?v[ie]s"),
            "buddy" to Regex("budd(y|ie)"),
        )
        val NOT_THE_PHRASE = mapOf(
            "claude" to Regex("\\b([ck]?l(au|ou|a|o)d[iy][a-z]{0,3})\\b|^(hey|he|they) (closed?|called) (the|my|a)\\b" +
                "|^(hey|hay|he|they|a) look(s|ed|ing)? (at|like|for|up|out|over|here|there)\\b|^(he|they) (loves?|loved|laughed) (that|this|the|his|her|it|my|to|at)\\b"),
            "nova" to Regex("\\b(noah?|villanova|casanova|casinova)\\b"),
        )

        /** "Set a", as it comes out after a badly spelled name: "He got sad her timer". */
        val SET = setOf("at", "sad", "sat")
        val ARTICLES = setOf("a", "an", "her", "the")

        /** Words commands begin with, which must not be taken for a badly spelled name. */
        val STARTERS = setOf(
            "call", "text", "open", "set", "turn", "what", "what's", "who", "who's", "when", "where", "why", "how", "which", "read", "remind", "play",
            "pause", "stop", "send", "search", "go", "take", "lock", "launch", "close", "clear", "scroll", "tap", "type", "tell", "show", "add", "cancel",
            "louder", "lower", "look", "list", "load", "locate", "increase", "decrease", "mute", "unmute", "can", "could", "is", "are", "do", "does",
            "put", "switch", "start", "email", "navigate", "next", "previous", "skip", "roll", "flip", "answer", "hang", "please", "i", "make", "note", "was", "weather", "record", "find", "enable", "disable", "reply", "write", "message", "translate", "setting",
        )
        /** Command words that are also common spellings of "Claude". They are commands when followed by one of these. */
        val ALSO_NAMES = setOf("close", "lock", "look", "load")
        val AFTER_VERB = setOf("the", "my", "this", "that", "it", "all", "app", "for", "up", "at", "phone", "screen")
    }
}
