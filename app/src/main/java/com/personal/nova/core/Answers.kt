package com.personal.nova.core

/** Somewhere to send questions the command engine can't answer. Tests replace it with a fake. */
interface Answers {
    data class Source(val title: String, val url: String)

    /** [command] is something for the phone to do, in words the command engine knows. */
    data class Answer(val speech: String, val command: String? = null, val sources: List<Source> = emptyList())

    /** Why it can't be asked right now, as a sentence to speak. Null when it can. */
    fun unavailable(): String?

    /** Blocks until there is an answer. Problems come back as a sentence too, never as an exception. */
    fun ask(question: String): Answer
}
