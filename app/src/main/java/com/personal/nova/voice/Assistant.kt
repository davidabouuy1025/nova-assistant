package com.personal.nova.voice

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.personal.nova.core.AssistantState
import com.personal.nova.core.AssistantState.Phase
import com.personal.nova.core.Brain
import com.personal.nova.core.Store
import com.personal.nova.net.Claude
import com.personal.nova.phone.AndroidPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One conversation, shared by the background service and the typing box in the app. */
class Assistant(context: Context, store: Store) {
    /** What is said is only ever written to the log in test builds. */
    private val logs = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val claude = Claude(context, store)
    private val phone = AndroidPhone(context, store)
    val brain = Brain(phone, claude)
    val speaker = Speaker(context)
    private val turn = Mutex()

    /** Works out what was said, does it, and speaks the answer. */
    suspend fun respond(heard: String): Brain.Reply = turn.withLock {
        AssistantState.add(heard, fromUser = true)
        AssistantState.phase.value = Phase.THINKING
        val asking = CompletableDeferred<Unit>()
        brain.onAsking = { asking.complete(Unit) }
        val reply = coroutineScope {
            // Claude can take several seconds, and silence would sound like Nova hadn't heard.
            val filler = launch {
                asking.await()
                delay(1_500)
                withContext(NonCancellable) { speaker.say("One moment.") }
            }
            withContext(Dispatchers.IO) { brain.handle(heard) }.also { filler.cancelAndJoin() }
        }
        AssistantState.add(reply.speech, fromUser = false, sources = reply.sources)
        if (logs) Log.d("NovaTalk", "\"$heard\" -> \"${reply.speech}\"")
        AssistantState.phase.value = Phase.SPEAKING
        speaker.say(reply.speech)
        if (logs) Log.d("NovaTalk", if (reply.expectsAnswer) "(expects an answer)" else "(final)")
        reply
    }

    /** Names the speech model should expect. They are only ever used on the phone. */
    fun names(): List<String> = phone.apps().take(150).map { "open ${it.label}" } +
        runCatching { phone.contacts() }.getOrDefault(emptyList()).map { it.name }.distinct().take(200).flatMap { listOf("call $it", "text $it") }

    suspend fun announce(text: String) = turn.withLock {
        AssistantState.add(text, fromUser = false)
        speaker.say(text)
    }
}
