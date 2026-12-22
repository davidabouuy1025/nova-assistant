package com.personal.nova.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What Nova is doing, shared by the service, the app screen and the on-screen pill. */
object AssistantState {
    enum class Phase { OFF, LOADING, WAITING, LISTENING, THINKING, SPEAKING, PAUSED }
    data class Line(val text: String, val fromUser: Boolean, val sources: List<Answers.Source> = emptyList())

    val phase = MutableStateFlow(Phase.OFF)

    /** Words heard so far in the current command. */
    val hearing = MutableStateFlow("")
    val problem = MutableStateFlow<String?>(null)
    val log = MutableStateFlow(emptyList<Line>())

    fun add(text: String, fromUser: Boolean, sources: List<Answers.Source> = emptyList()) {
        if (text.isNotBlank()) log.update { (it + Line(text, fromUser, sources)).takeLast(60) }
    }
}
