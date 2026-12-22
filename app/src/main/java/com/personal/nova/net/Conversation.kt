package com.personal.nova.net

import com.anthropic.models.beta.messages.BetaContentBlock
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaStopReason
import com.personal.nova.core.Answers

/**
 * One conversation with Claude: what was said so far, web searches that pause half way, and the rule that nothing
 * from the web may ever work the phone. It has no Android code, so it is tested on the computer.
 */
class Conversation(private val forgetAfterMs: Long = 5 * 60_000L, private val now: () -> Long = System::currentTimeMillis) {
    /** The conversation so far, so "and how tall is it?" works. Forgotten after a few quiet minutes. */
    private val history = mutableListOf<BetaMessageParam>()
    private var setup = ""
    private var askedBack = false
    private var lastAsked = 0L

    /**
     * Whether anything from outside, such as a web page, is in [history]. A page could hold text written to make
     * Claude work the phone, and Claude sees the history with every question, so until the conversation is
     * forgotten, Claude may only talk.
     */
    private var outsideText = false

    /** [setup] names the model and tools: a change starts a new conversation. [send] makes one request. */
    fun ask(question: String, setup: String, send: (List<BetaMessageParam>) -> BetaMessage): Answers.Answer {
        // Claude's earlier thinking is tied to the exact conversation it came from, so start again rather than trim it.
        val long = history.size >= 20 && !askedBack
        if (now() - lastAsked > forgetAfterMs || this.setup != setup || long) forget()
        this.setup = setup
        askedBack = false

        val turn = mutableListOf(BetaMessageParam.ofUser(question))
        var reply = send(history + turn)
        var outside = outsideText || hasOutsideText(reply)
        var continued = 0
        // A long web search can stop half way. Sending it back carries on from there, and the next part holds only
        // what is new, so every part is checked.
        while (reply.stopReason().orElse(null) == BetaStopReason.PAUSE_TURN && continued++ < 3) {
            turn += reply.toParam()
            reply = send(history + turn)
            outside = outside || hasOutsideText(reply)
        }
        lastAsked = now()
        if (reply.stopReason().orElse(null) == BetaStopReason.REFUSAL) return Answers.Answer("Claude can't help with that one.")
        val answer = read(reply, phoneAllowed = !outside)
        // A request to the phone, or an answer cut short, can't be continued from.
        if (reply.stopReason().orElse(null) == BetaStopReason.END_TURN) {
            history += turn
            history += reply.toParam()
            outsideText = outside
        }
        askedBack = answer.speech.endsWith("?")
        return answer
    }

    fun forget() {
        history.clear()
        outsideText = false
    }

    private fun read(reply: BetaMessage, phoneAllowed: Boolean): Answers.Answer {
        val blocks = reply.content()
        // Anything said before a search is only "let me look that up".
        val answer = blocks.drop(blocks.indexOfLast { !it.writtenByClaude() } + 1)
        val texts = answer.mapNotNull { it.text().orElse(null) }
        val sources = texts.flatMap { it.citations().orElse(emptyList()) }.mapNotNull { it.webSearchResultLocation().orElse(null) }
            .map { Answers.Source(it.title().orElse(it.url()), it.url()) }.distinctBy { it.url }.take(5)
        val speech = Claude.speakable(texts.joinToString("") { it.text() })
        val command = blocks.firstNotNullOfOrNull { it.toolUse().orElse(null) }?.takeIf { it.name() == Claude.PHONE_TOOL }
            ?.let { (it._input().convert(Map::class.java) as? Map<*, *>)?.get("command") as? String }?.takeIf { it.isNotBlank() }
        if (command != null && !phoneAllowed) return Answers.Answer(speech.ifBlank { BLOCKED }, sources = sources)
        return Answers.Answer(speech.ifBlank { if (command == null) "Claude didn't have an answer for that." else "" }, command, sources)
    }

    companion object {
        const val BLOCKED = "I can't do that after a web search. Wait a few minutes, then ask me again."

        /** True when the reply holds anything other than Claude's own words: search results, fetched pages and the like. */
        fun hasOutsideText(reply: BetaMessage) = reply.content().any { !it.writtenByClaude() }

        // A list of what is safe rather than of what isn't, so a kind of block added to the API later counts as outside.
        private fun BetaContentBlock.writtenByClaude() =
            text().isPresent || thinking().isPresent || redactedThinking().isPresent || toolUse().isPresent || fallback().isPresent
    }
}
