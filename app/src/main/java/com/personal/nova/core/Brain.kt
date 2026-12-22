package com.personal.nova.core

import com.personal.nova.nlu.Command
import com.personal.nova.nlu.CommandParser
import com.personal.nova.nlu.Fuzzy
import com.personal.nova.nlu.Numbers
import com.personal.nova.nlu.Times
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.floor
import kotlin.random.Random

/** Holds the conversation: works out what was meant, asks when unsure, and confirms before anything costly. */
class Brain(private val phone: Phone, private val answers: Answers? = null, private val now: () -> LocalDateTime = LocalDateTime::now) {
    data class Reply(
        val speech: String,
        val expectsAnswer: Boolean = false,
        val stopListening: Boolean = false,
        val sources: List<Answers.Source> = emptyList(),
    )

    /** Called when a question is on its way to Claude, which takes a few seconds. */
    @Volatile var onAsking: () -> Unit = {}

    private class Pending(val question: String, val yesNo: Boolean = false, val answer: (String) -> Step)

    private sealed interface Step {
        data class Done(val speech: String) : Step
        data class Ask(val pending: Pending) : Step
        data class Run(val command: Command) : Step
        data object NotUnderstood : Step
    }

    private val parser = CommandParser(now)
    private var pending: Pending? = null
    private var misses = 0
    private val queue = ArrayDeque<Command>()
    private var lastSpeech = "I haven't said anything yet."

    /** The current sentence as it was heard, before any clean-up. */
    private var raw = ""

    /** Set while running something Claude asked for. Those are always checked with the user if they could cost anything. */
    private var careful = false
    private var sources = emptyList<Answers.Source>()

    /** True while waiting for a yes or no, so the recogniser can listen for just those words. */
    val awaitingYesNo: Boolean get() = pending?.yesNo == true

    fun reset() {
        pending = null
        queue.clear()
        misses = 0
    }

    fun handle(heard: String): Reply {
        val waiting = pending
        raw = heard.trim()
        sources = emptyList()
        if (waiting == null) {
            careful = false
            queue.clear()
            queue += parser.parseAll(heard)
            return run(emptyList())
        }
        if (parser.parse(heard) == Command.Cancel) {
            reset()
            return say("Okay, cancelled.")
        }
        pending = null
        val step = waiting.answer(parser.clean(heard))
        if (step == Step.NotUnderstood) {
            if (++misses >= 2) {
                reset()
                return say("Let's leave that for now.")
            }
            pending = waiting
            return say("Sorry, I didn't get that. ${waiting.question}", expectsAnswer = true)
        }
        misses = 0
        return settle(step, mutableListOf()) ?: run(emptyList())
    }

    private fun run(before: List<String>): Reply {
        val spoken = before.toMutableList()
        while (queue.isNotEmpty()) {
            val command = queue.removeFirst()
            if (command == Command.StopListening) {
                reset()
                val speech = (spoken + "Okay, I'll stop listening. Open the app to start me again.").joinToString(" ")
                return say(speech).copy(stopListening = true)
            }
            settle(start(command), spoken)?.let { return it }
        }
        return say(spoken.filter { it.isNotBlank() }.joinToString(" "))
    }

    /** Follows a step to its end. Returns a reply once there is something to say and nothing left to run. */
    private fun settle(first: Step, spoken: MutableList<String>): Reply? {
        var step = first
        while (step is Step.Run) step = start(step.command)
        if (step is Step.Ask) {
            pending = step.pending
            return say((spoken + step.pending.question).filter { it.isNotBlank() }.joinToString(" "), expectsAnswer = true)
        }
        if (step is Step.Done) spoken += step.speech
        return if (queue.isEmpty()) say(spoken.filter { it.isNotBlank() }.joinToString(" ")) else run(spoken.toList().also { spoken.clear() })
    }

    private fun say(speech: String, expectsAnswer: Boolean = false): Reply {
        if (speech.isNotBlank()) lastSpeech = speech
        return Reply(speech, expectsAnswer, sources = sources)
    }

    private fun start(command: Command): Step {
        phone.blocker(command)?.let {
            queue.clear()
            return Step.Done(it)
        }
        return when (command) {
            is Command.Call -> call(command)
            is Command.Text -> text(command)
            is Command.OpenApp ->
                // "show me how to tie a tie" isn't the name of an app.
                if (command.name.count { it == ' ' } >= 2 && Fuzzy.rank(command.name, phone.apps()) { it.label }.isEmpty()) unknown(raw)
                else withApp(command.name) { Step.Run(Command.LaunchPackage(it.packageName, it.label)) }
            is Command.SetAlarm ->
                if (command.hour != null) perform(command)
                else ask("What time should I set the alarm for?") { answer ->
                    Times.clock(Numbers.digitize(answer), now())?.let { Step.Run(command.copy(hour = it.first, minute = it.second)) } ?: Step.NotUnderstood
                }
            is Command.Email -> email(command)
            is Command.TellNumber -> withContact(command.name) { Step.Done("${it.name}'s number is ${it.number.toList().joinToString(" ")}.") }
            is Command.Play -> if (command.app == null) perform(command) else withApp(command.app) { perform(command.copy(app = it.packageName)) }
            is Command.Uninstall -> withApp(command.app) { perform(Command.Uninstall(it.packageName)) }
            is Command.AddEvent -> addEvent(command)
            is Command.Tap -> if (careful) confirm("Should I tap ${command.label}?", "Okay, I won't.") { perform(command) } else perform(command)
            is Command.TypeText -> if (careful) confirm("Should I type: ${command.text}?", "Okay, I won't.") { perform(command) } else perform(command)
            Command.FlipCoin -> Step.Done(if (Random.nextBoolean()) "Heads." else "Tails.")
            is Command.RollDice -> Step.Done("You rolled ${Random.nextInt(1, command.sides + 1)}.")
            is Command.SetTimer ->
                if (command.seconds != null) perform(command)
                else ask("How long should the timer be?") { answer ->
                    Times.duration(Numbers.digitize(answer))?.let { Step.Run(Command.SetTimer(it)) } ?: Step.NotUnderstood
                }
            is Command.Remind -> remind(command)
            is Command.TakeNote ->
                if (command.text != null) perform(command) else ask("What should the note say?") { Step.Run(Command.TakeNote(it)) }
            Command.DeleteNotes -> confirm("Delete all your notes? This can't be undone.", "Okay, I'll keep them.") { perform(command) }
            Command.ClearReminders -> confirm("Delete all your reminders?", "Okay, I'll keep them.") { perform(command) }
            is Command.ShowPermissions ->
                if (command.app == null) perform(command) else withApp(command.app) { perform(Command.ShowPermissions(it.packageName)) }
            is Command.ListPermissions -> withApp(command.app) { perform(Command.ListPermissions(it.packageName)) }
            is Command.ChangePermission -> withApp(command.app) { app ->
                val question = if (command.allow) "Allow ${app.label} to use your ${command.permission.spoken}?"
                else "Stop ${app.label} using your ${command.permission.spoken}?"
                confirm(question, "Okay, I'll leave it.") { perform(command.copy(app = app.packageName)) }
            }
            is Command.Calculate -> Step.Done(command.result?.let { "That's ${tidy(it)}." } ?: "You can't divide by zero.")
            is Command.SmallTalk -> Step.Done(command.reply)
            Command.Repeat -> Step.Done(lastSpeech)
            Command.Cancel -> { queue.clear(); Step.Done("Okay.") }
            Command.Help -> Step.Done(HELP)
            is Command.Unknown -> unknown(command.heard)
            else -> perform(command)
        }
    }

    private fun perform(command: Command): Step = Step.Done(phone.perform(command))

    private fun ask(question: String, answer: (String) -> Step): Step = Step.Ask(Pending(question, answer = answer))

    /** Commands that always check with the user while [careful] is set. */
    private fun asksAnyway(command: Command) = command is Command.Call || command is Command.Text || command is Command.Tap ||
        command is Command.TypeText || command == Command.DeleteNotes || command == Command.ClearReminders || command is Command.ChangePermission

    private fun confirm(question: String, declined: String, action: () -> Step): Step =
        Step.Ask(Pending(question, yesNo = true) { answer ->
            when (yesOrNo(answer)) {
                true -> action()
                false -> { queue.clear(); Step.Done(declined) }
                null -> Step.NotUnderstood
            }
        })

    // Calls and messages

    private fun call(command: Command.Call): Step {
        val target = command.target
            ?: return ask("Who should I call?") { Step.Run(Command.Call(it.replace(Regex("^(call|phone|ring|dial) "), ""), command.speaker)) }
        return withContact(target) { contact ->
            val dial = Command.DialNumber(contact.number, contact.name, command.speaker)
            if (phone.confirmsFirst || careful) confirm("Call ${contact.name}?", "Okay, I won't call.") { perform(dial) } else perform(dial)
        }
    }

    private fun text(command: Command.Text): Step {
        val target = command.target ?: return ask("Who should I ${if (command.whatsApp) "message" else "text"}?") { Step.Run(command.copy(target = it)) }
        if (command.body != null) return withContact(target) { compose(it, command.body, command.whatsApp) }
        // "text sam i'm running late" has no divider, so find where the name stops.
        val split = splitName(target)
        return if (split != null) withContact(split.first) { compose(it, split.second, command.whatsApp) } else withContact(target) { askBody(it, command.whatsApp) }
    }

    private fun askBody(contact: Contact, whatsApp: Boolean): Step = ask("What should I say to ${contact.name}?") { compose(contact, it, whatsApp) }

    private fun written(body: String) = body.replaceFirstChar { it.uppercase() }.replace(Regex("\\bi\\b"), "I")

    private fun compose(contact: Contact, body: String, whatsApp: Boolean): Step {
        val message = written(body)
        val send = if (whatsApp) Command.SendWhatsApp(contact.number, contact.name, message) else Command.SendSms(contact.number, contact.name, message)
        if (!phone.confirmsFirst && !careful) return perform(send)
        return Step.Ask(Pending("${if (whatsApp) "WhatsApp" else "Text"} to ${contact.name}: $message. Should I send it?", yesNo = true) { answer ->
            when {
                Regex("\\b(change|again|edit|redo|different)\\b").containsMatchIn(answer) -> askBody(contact, whatsApp)
                yesOrNo(answer) == true -> perform(send)
                yesOrNo(answer) == false -> { queue.clear(); Step.Done("Okay, I won't send it.") }
                else -> Step.NotUnderstood
            }
        })
    }

    /** Nova only writes the draft. The user looks it over and sends it from their email app. */
    private fun email(command: Command.Email): Step {
        val target = command.target ?: return ask("Who should I email?") { Step.Run(Command.Email(it, null)) }
        val people = phone.emails()
        val split = if (command.body == null) splitName(target, people) else target to command.body
        val name = split?.first ?: target
        if (Fuzzy.rank(name, people) { it.name }.isEmpty()) return Step.Done("I couldn't find an email address for $name in your contacts.")
        return choose(name, people.distinctBy { it.name }, "contacts", { it.name }) { person ->
            if (split != null) perform(Command.DraftEmail(person.number, person.name, written(split.second)))
            else ask("What should the email say?") { perform(Command.DraftEmail(person.number, person.name, written(it))) }
        }
    }

    private fun addEvent(command: Command.AddEvent): Step = when {
        command.what == null -> ask("What should I add?") { Step.Run(command.copy(what = it)) }
        command.at == null -> ask("When is it?") { answer -> parser.eventTime(Numbers.digitize(answer))?.let { Step.Run(command.copy(at = it)) } ?: Step.NotUnderstood }
        else -> perform(command)
    }

    private fun splitName(words: String, contacts: List<Contact> = phone.contacts()): Pair<String, String>? {
        val parts = words.split(" ")
        if (parts.size < 2) return null
        // All of it is a name, so there is no message yet.
        if (contacts.any { Fuzzy.score(words, it.name) >= 0.85 }) return null
        return (1..minOf(3, parts.size - 1)).mapNotNull { n ->
            val name = parts.take(n).joinToString(" ")
            val score = contacts.maxOfOrNull { Fuzzy.score(name, it.name) } ?: 0.0
            if (score >= 0.8) Triple(name, parts.drop(n).joinToString(" "), score) else null
        }.maxByOrNull { it.third }?.let { it.first to it.second }
    }

    private fun withContact(heard: String, then: (Contact) -> Step): Step {
        Numbers.phoneNumber(heard)?.let { return then(Contact(it.toList().joinToString(" "), it)) }
        val contacts = phone.contacts()
        if (contacts.isEmpty()) return Step.Done("I don't see any contacts on this phone.")
        // One person can have several numbers. Prefer the mobile one.
        val people = contacts.groupBy { it.name }.values.map { numbers -> numbers.firstOrNull { it.isMobile } ?: numbers.first() }
        return choose(heard, people, "contacts", { it.name }, then)
    }

    private fun withApp(heard: String, then: (InstalledApp) -> Step): Step = choose(heard, phone.apps(), "apps", { it.label }, then)

    private fun <T> choose(heard: String, items: List<T>, kind: String, name: (T) -> String, then: (T) -> Step): Step {
        val ranked = Fuzzy.rank(heard, items, name = name)
        if (ranked.isEmpty()) {
            queue.clear()
            return Step.Done("I couldn't find $heard in your $kind.")
        }
        val close = ranked.filter { ranked[0].score - it.score < 0.02 }.map { it.item }
        if (close.size == 1) return then(close[0])
        val options = close.take(3)
        val names = options.map(name)
        return ask("Which one: ${names.dropLast(1).joinToString(", ")} or ${names.last()}?") { answer ->
            val picked = when (Regex("\\b(first|second|third|last)\\b").find(answer)?.value) {
                "first" -> options[0]
                "second" -> options[1]
                "third" -> options.getOrNull(2)
                "last" -> options.last()
                else -> {
                    // "taylor" picks Sam Taylor. Saying just "sam" again settles nothing.
                    val best = Fuzzy.rank(answer, options, 0.6, name)
                    best.firstOrNull()?.takeIf { best.size == 1 || it.score - best[1].score >= 0.02 }?.item
                }
            }
            picked?.let(then) ?: Step.NotUnderstood
        }
    }

    private fun remind(command: Command.Remind): Step = when {
        command.what == null -> ask("What should I remind you about?") { Step.Run(command.copy(what = it.removePrefix("to "))) }
        command.at == null -> ask("When should I remind you?") { answer ->
            Times.moment(Numbers.digitize(answer), now())?.let { Step.Run(command.copy(at = it)) } ?: Step.NotUnderstood
        }
        else -> perform(command)
    }

    private fun unknown(heard: String): Step {
        if (heard.isBlank()) return Step.Done("I didn't catch that.")
        // Just saying an app's name is enough to open it, but only when it is a clear match.
        phone.apps().filter { Fuzzy.score(heard, it.label) >= 0.93 }.singleOrNull()?.let { app ->
            return Step.Run(Command.LaunchPackage(app.packageName, app.label))
        }
        queue.clear()
        val notMine = "I don't know how to do that yet."
        // A lone word is nearly always a mishearing, and not worth sending anywhere.
        val claude = answers?.takeIf { ' ' in heard.trim() } ?: return Step.Done("I heard: $heard. $notMine")
        claude.unavailable()?.let { return Step.Done("I heard: $heard. $it") }
        return askClaude(claude, raw.ifBlank { heard })
    }

    private fun askClaude(claude: Answers, question: String): Step {
        onAsking()
        val answer = claude.ask(question)
        sources = answer.sources
        if (answer.command != null) {
            val commands = parser.parseAll(answer.command)
            if (commands.any { it is Command.Unknown || it == Command.StopListening }) return Step.Done(answer.speech.ifBlank { "Your phone can't do that yet." })
            careful = true
            // Claude only suggests. The user hears what will happen and says yes first, unless every step already asks
            // on its own, so a call isn't questioned twice.
            if (commands.all(::asksAnyway)) {
                queue += commands
                return Step.Done(answer.speech)
            }
            val plan = answer.command.trim().trimEnd('.').replace(Regex("(?i)\\s+and then\\s+"), ", then ").replaceFirstChar { it.lowercase() }
            return confirm("${answer.speech} Should I $plan?".trim(), "Okay, I won't.") {
                queue += commands
                Step.Done("")
            }
        }
        // Claude asked something back, so keep listening.
        if (answer.speech.endsWith("?")) return ask(answer.speech) { askClaude(claude, raw) }
        return Step.Done(answer.speech)
    }

    companion object {
        const val HELP = "You can say things like: call Mum, text Sam I'm on my way, open the camera, set a timer for ten minutes, " +
            "remind me at six to buy milk, turn on the flashlight, read my notifications, go back, or which apps can use my microphone. With a Claude key, you can also ask me anything else."

        private val no = Regex("\\b(no|nope|nah|don't|do not|not|never|wrong|negative|stop|cancel)\\b")
        private val yes = Regex("\\b(yes|yeah|yep|yup|sure|okay|ok|correct|right|confirm|confirmed|affirmative|absolutely|do it|go ahead|call|please do|send)\\b")

        /** "No" always wins, so "no don't send it" can never count as a yes. */
        fun yesOrNo(answer: String): Boolean? = when {
            no.containsMatchIn(answer) -> false
            yes.containsMatchIn(answer) -> true
            else -> null
        }

        private fun tidy(x: Double): String =
            if (x == floor(x) && abs(x) < 1e15) x.toLong().toString() else "%.2f".format(x).trimEnd('0').trimEnd('.')
    }
}
