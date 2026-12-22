package com.personal.nova

import com.personal.nova.core.Answers
import com.personal.nova.core.Brain
import com.personal.nova.core.Contact
import com.personal.nova.core.InstalledApp
import com.personal.nova.core.Phone
import com.personal.nova.nlu.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class BrainTest {
    private class FakePhone(var blocked: (Command) -> String? = { null }, override var confirmsFirst: Boolean = true) : Phone {
        val done = mutableListOf<Command>()
        override fun contacts() = listOf(
            Contact("Mom", "111", true), Contact("Sam Taylor", "222", true), Contact("Sam Lee", "333", true),
            Contact("Shaun Murphy", "440"), Contact("Shaun Murphy", "441", true), Contact("Katherine Jones", "555", true),
        )
        override fun apps() = listOf("YouTube", "YouTube Music", "WhatsApp", "Chrome", "Google Maps", "Instagram", "Clock", "Calculator")
            .map { InstalledApp(it, "pkg." + it.replace(" ", "")) }
        override fun emails() = listOf(Contact("Sam Taylor", "sam@example.com"), Contact("Katherine Jones", "kj@example.com"))
        override fun blocker(command: Command) = blocked(command)
        override fun perform(command: Command): String { done += command; return "Done." }
    }

    private class FakeClaude(var why: String? = null, var reply: (String) -> Answers.Answer = { Answers.Answer("It's blue.") }) : Answers {
        val asked = mutableListOf<String>()
        override fun unavailable() = why
        override fun ask(question: String): Answers.Answer { asked += question; return reply(question) }
    }

    private val now = LocalDateTime.of(2026, 3, 10, 14, 0)
    private val claude = FakeClaude()
    private val phone = FakePhone()
    private val brain = Brain(phone, claude) { now }
    private fun say(vararg lines: String) = lines.map { brain.handle(it) }.last()

    @Test fun callNeedsAYes() {
        val ask = say("call mom")
        assertEquals("Call Mom?", ask.speech)
        assertTrue(ask.expectsAnswer && brain.awaitingYesNo && phone.done.isEmpty())
        say("yes please")
        assertEquals(listOf(Command.DialNumber("111", "Mom", false)), phone.done)
    }

    @Test fun noAlwaysWins() {
        say("call mom", "no don't call")
        say("call mom", "cancel")
        say("text mom saying hi", "no do not send it")
        assertTrue(phone.done.isEmpty())
    }

    @Test fun unclearAnswerNeverCounts() {
        assertTrue(say("call mom", "banana").expectsAnswer)
        assertFalse(say("purple").expectsAnswer)
        assertTrue(phone.done.isEmpty())
        // The next command starts fresh.
        say("what time is it")
        assertEquals(listOf<Command>(Command.TellTime), phone.done)
    }

    @Test fun confirmationCanBeSwitchedOff() {
        phone.confirmsFirst = false
        say("call mom")
        assertEquals(1, phone.done.size)
    }

    @Test fun asksWhichPerson() {
        assertEquals("Which one: Sam Taylor or Sam Lee?", say("call sam").speech)
        assertEquals("Call Sam Lee?", say("sam lee").speech)
        say("yes")
        assertEquals(listOf(Command.DialNumber("333", "Sam Lee", false)), phone.done)
    }

    @Test fun misheardNamesAndMobilePreferred() {
        assertEquals("Call Shaun Murphy?", say("call shawn murphy").speech)
        say("yes")
        assertEquals("441", (phone.done.single() as Command.DialNumber).number)
        assertEquals("Call Katherine Jones?", say("call catherine").speech)
    }

    @Test fun textWithoutDivider() {
        assertEquals("Text to Mom: I'm on my way. Should I send it?", say("text mom i'm on my way").speech)
        say("yes")
        assertEquals(listOf(Command.SendSms("111", "Mom", "I'm on my way")), phone.done)
    }

    @Test fun textStepByStepAndChange() {
        assertEquals("Who should I text?", say("send a message").speech)
        assertEquals("What should I say to Mom?", say("mom").speech)
        assertTrue(say("see you at eight").speech.startsWith("Text to Mom: See you at eight."))
        assertEquals("What should I say to Mom?", say("change it").speech)
        say("see you at nine", "send it")
        assertEquals("See you at nine", (phone.done.single() as Command.SendSms).body)
    }

    @Test fun opensTheRightApp() {
        say("open you tube")
        say("open whats app")
        say("open maps")
        say("calculator")
        assertEquals(listOf("YouTube", "WhatsApp", "Google Maps", "Calculator"), phone.done.map { (it as Command.LaunchPackage).label })
        assertTrue(say("open tinder").speech.startsWith("I couldn't find tinder"))
    }

    @Test fun missingDetailsAreAskedFor() {
        say("set a timer", "ten minutes")
        say("set an alarm", "half past seven in the morning")
        say("remind me to stretch", "in five minutes")
        assertEquals(listOf(Command.SetTimer(600), Command.SetAlarm(7, 30), Command.Remind("stretch", now.plusMinutes(5))), phone.done)
    }

    @Test fun restOfTheListWaitsForTheAnswer() {
        assertTrue(say("call mom and turn on the flashlight").expectsAnswer)
        say("yes")
        assertEquals(listOf(Command.DialNumber("111", "Mom", false), Command.Flashlight(true)), phone.done)
    }

    @Test fun saidOnlyOnce() {
        phone.confirmsFirst = false
        assertEquals("Done. Done.", say("turn on the flashlight and open chrome").speech)
        assertEquals("Done.", say("turn on the flashlight").speech)
    }

    @Test fun blockedCommandsDoNothing() {
        phone.blocked = { if (it.power == Power.CALLS) "Calls are switched off." else null }
        assertEquals("Calls are switched off.", say("call mom").speech)
        assertTrue(phone.done.isEmpty())
    }

    @Test fun permissionChangeIsConfirmed() {
        assertEquals("Stop Instagram using your camera?", say("stop instagram from using my camera").speech)
        say("yes")
        assertEquals(listOf(Command.ChangePermission("pkg.Instagram", AppPermission.CAMERA, false)), phone.done)
    }

    @Test fun onlyUnknownThingsGoToClaude() {
        say("turn on the flashlight")
        say("what time is it")
        say("youtube")
        say("jupiter") // one stray word is a mishearing
        assertTrue(claude.asked.isEmpty())
        assertEquals("It's blue.", say("What colour is the sky?").speech)
        assertEquals("What colour is the sky?", claude.asked.single())
        say("show me how to tie a tie")
        assertEquals(2, claude.asked.size)
    }

    @Test fun saysWhyClaudeCantBeAsked() {
        claude.why = "You're offline."
        assertEquals("I heard: who wrote hamlet. You're offline.", say("who wrote hamlet").speech)
        assertTrue(claude.asked.isEmpty())
    }

    @Test fun claudeCanWorkThePhone() {
        claude.reply = { Answers.Answer("Sure.", "Turn on the flashlight and then set a timer for 10 minutes") }
        val asked = say("it's too dark and my eggs are boiling")
        assertEquals("Sure. Should I turn on the flashlight, then set a timer for 10 minutes?", asked.speech)
        assertTrue(phone.done.isEmpty())
        assertEquals("Done. Done.", say("yes").speech)
        assertEquals(listOf(Command.Flashlight(true), Command.SetTimer(600)), phone.done)
    }

    @Test fun everythingClaudeSuggestsWaitsForAYes() {
        for (order in listOf("Go to evil dot com", "Turn on the hotspot", "Clear my notifications", "Put my phone on silent", "Hang up", "Open YouTube")) {
            claude.reply = { Answers.Answer("", order) }
            val reply = say("please sort that thing out")
            assertTrue("$order: ${reply.speech}", reply.expectsAnswer && brain.awaitingYesNo)
            assertEquals("Should I ${order.replaceFirstChar { it.lowercase() }}?", reply.speech)
            assertEquals("Okay, I won't.", say("no").speech)
        }
        assertTrue(phone.done.isEmpty())
        // Mixed with a call, the call still asks for itself after the first yes.
        claude.reply = { Answers.Answer("", "Turn on the flashlight and then call Mom") }
        say("sort it out please")
        assertEquals("Done. Call Mom?", say("yes").speech)
        say("no")
        assertEquals(listOf<Command>(Command.Flashlight(true)), phone.done)
    }

    @Test fun claudeNeverSkipsTheQuestion() {
        phone.confirmsFirst = false
        for (order in listOf("Call Mom", "Text Mom saying hello", "Send a WhatsApp to Mom saying hello", "Tap Send", "Type hello", "Delete my notes", "Stop Chrome from using my location")) {
            claude.reply = { Answers.Answer("", order) }
            val reply = say("please sort that thing out")
            assertTrue("$order: ${reply.speech}", reply.expectsAnswer && brain.awaitingYesNo)
            assertTrue(order, phone.done.isEmpty())
            say("no")
        }
        assertTrue(phone.done.isEmpty())
        // The user's own next command is back to normal.
        say("call mom")
        assertEquals(1, phone.done.size)
    }

    @Test fun claudeCantSwitchNovaOffOrLoop() {
        claude.reply = { Answers.Answer("", "Stop listening") }
        assertFalse(say("be quiet for ever").stopListening)
        claude.reply = { Answers.Answer("", "Paint the fence") }
        assertEquals("Your phone can't do that yet.", say("paint my fence please").speech)
        assertEquals(2, claude.asked.size)
    }

    @Test fun claudeCanAskBack() {
        claude.reply = { Answers.Answer(if (it == "London") "It's raining." else "Which city?") }
        assertTrue(say("what's the weather").expectsAnswer)
        assertEquals("It's raining.", say("London").speech)
        assertEquals(listOf("what's the weather", "London"), claude.asked)
    }

    @Test fun whatsAppAndEmail() {
        assertEquals("WhatsApp to Mom: I'm late. Should I send it?", say("send a whatsapp to mom saying i'm late").speech)
        say("yes")
        assertEquals("Which one: Sam Taylor or Sam Lee?", say("text sam on whatsapp saying hi").speech)
        say("cancel")
        say("email sam saying the report is ready")
        say("email catherine", "see you soon")
        assertEquals(
            listOf(Command.SendWhatsApp("111", "Mom", "I'm late"), Command.DraftEmail("sam@example.com", "Sam Taylor", "The report is ready"), Command.DraftEmail("kj@example.com", "Katherine Jones", "See you soon")),
            phone.done,
        )
        assertTrue(say("email mom saying hi").speech.startsWith("I couldn't find an email address"))
    }

    @Test fun newThings() {
        assertEquals("Mom's number is 1 1 1.", say("what's mom's number").speech)
        say("play adele on youtube music")
        say("uninstall instagram")
        say("add dentist to my calendar", "friday at three pm")
        assertEquals(
            listOf(Command.Play("adele", "pkg.YouTubeMusic"), Command.Uninstall("pkg.Instagram"), Command.AddEvent("dentist", LocalDateTime.of(2026, 3, 13, 15, 0))),
            phone.done,
        )
        assertTrue(say("flip a coin").speech in listOf("Heads.", "Tails."))
    }

    @Test fun repeatAndStop() {
        val first = say("what is six times seven")
        assertEquals("That's 42.", first.speech)
        assertEquals(first.speech, say("say that again").speech)
        assertTrue(say("stop listening").stopListening)
    }
}
