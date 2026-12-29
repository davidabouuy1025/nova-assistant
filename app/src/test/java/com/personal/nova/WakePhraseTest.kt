package com.personal.nova

import com.personal.nova.voice.SpeechEngine
import com.personal.nova.voice.WakePhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The left-hand sides are what the speech model really wrote for recordings of "Hey Claude ...". */
class WakePhraseTest {
    private val claude = WakePhrase("hey claude")

    @Test fun removesHoweverItWasSpelled() {
        for ((heard, command) in listOf(
            "Hey Cloud what time is it?" to "what time is it", "Hey clot open TikTok." to "open TikTok", "Hey quot open YouTube." to "open YouTube", "Fake Lord Go back." to "Go back",
            "Pay Club set the volume to 50%." to "set the volume to 50%", "Hey Claug turned on the flashlight." to "turned on the flashlight",
            "Hey, Claude, open YouTube." to "open YouTube", "Hey Lodge scroll down." to "scroll down", "Hey clothes scroll down." to "scroll down",
            "He lock turned off Wi-Fi." to "turned off Wi-Fi", "Heylaught turned on the flashlight." to "turned on the flashlight",
            "Hey Text Sam saying hello." to "Text Sam saying hello", "Claude lock my phone" to "lock my phone", "Hey cloud lock my phone" to "lock my phone",
            "Hey Claude." to "", "Hey clot." to "", "Heylog." to "", "Hake Lord." to "", "Hey" to "",
        )) assertEquals(heard, command, claude.remove(heard))
        assertEquals("what time is it", WakePhrase("okay buddy").remove("ok body, what time is it?"))
        assertEquals("what time is it", WakePhrase("hey nova").remove("Hey, novel what time is it?"))
        assertEquals("what time is it", WakePhrase("hey jarvis").remove("Hey Jarvis, what time is it?"))
        assertEquals("what time is it", WakePhrase("hey computer").remove("Hey computer what time is it?"))
    }

    @Test fun turnsAwayOtherNames() {
        assertTrue(claude.denies("Hey Claudia are you coming to dinner?"))
        assertTrue(claude.denies("Hey Laudier are you coming"))
        assertTrue(claude.denies("Hey Claudien are you?"))
        for (talk in listOf("He look at those dark.", "He looked at those dark cloud.", "Hey look at that", "He loves that song"))
            assertFalse(talk, claude.resembles(talk))
        assertFalse(claude.resembles("Hey look", ended = false))
        val nova = WakePhrase("hey nova")
        assertTrue(nova.mayBe("He never what time is it?", ended = false))
        assertEquals("what time is it", nova.remove("He never what time is it?"))
        assertFalse(nova.mayBe("He never told me", ended = true))
        for (heard in listOf("He loved turned", "He loved text Sam.", "He clock turned off Wi-Fi."))
            assertTrue(heard, claude.resembles(heard, ended = false))
        for (heard in listOf("Hakelod.", "Hakelord.", "Heylord.", "Hak Lord.")) {
            assertTrue(heard, claude.resembles(heard))
            assertEquals(heard, "", claude.remove(heard))
        }
        assertTrue(claude.denies("Hey close the door it is cold"))
        for (real in listOf("Hey Claude", "Hey clothes scroll down", "Hey cloud", "Fake Lord", "Take lot.", "He lost at eight.", "Heylaught turned on", "Hey quot open YouTube.")) assertTrue(real, claude.resembles(real))
        for (other in listOf("Hey Claudia", "He called the plumber because", "I was over at the house", "They closed the shop", "Hey now that is", "look at those dark clouds", "my uncle Claude lives in France")) assertFalse(other, claude.resembles(other))
    }

    /** From recordings of a Malaysian speaker, whose "Claude" has a light "l" and "d". */
    @Test fun allowsForAccents() {
        for ((heard, command) in listOf(
            "He got open WhatsApp." to "open WhatsApp", "eh got what time is it?" to "what time is it", "Hey God, what time is it?" to "what time is it",
            "He caught remind me to buy milk at 6pm." to "remind me to buy milk at 6pm", "He glaught turned on the flashlight." to "turned on the flashlight",
            "He gots at a timer for ten minutes" to "at a timer for ten minutes", "Hey girl what time is it?" to "what time is it", "Hey got sad her timer" to "sad her timer",
        )) {
            assertTrue(heard, claude.resembles(heard) || claude.mayBe(heard, ended = false))
            assertEquals(command, claude.remove(heard))
        }
        assertTrue(claude.mayBe("He got.", ended = true))
        assertEquals("", claude.remove("He got."))
        assertTrue(claude.mayBe("黑川。", ended = true))
        assertEquals("", claude.remove("黑川。"))
        assertFalse(claude.mayBe("He got.", ended = false))
        for (talk in listOf("He got a new car", "He thought that was funny", "He caught the ball", "Then he got set up", "He called me", "Hey guys", "Oh my god", "He got it", "He got sad", "He got sad about it"))
            assertFalse(talk, claude.mayBe(talk, ended = true) || claude.resembles(talk))
    }

    @Test fun leavesCommandsAloneWhenThePhraseWasNotExpected() {
        for (command in listOf("Close the app", "Lock my phone", "He lost the game", "Hey Siri")) assertFalse(command, claude.opens(command))
        assertTrue(claude.opens("Hey Claude open YouTube"))
    }

    @Test fun understandsShortAnswers() {
        for (yes in listOf("Yes.", "Yeah", "Ya", "Boleh")) assertEquals("yes", SpeechEngine.yesOrNo(yes))
        for (no in listOf("No.", "Note.", "Not", "Tak")) assertEquals("no", SpeechEngine.yesOrNo(no))
        assertEquals("Change it to ten", SpeechEngine.yesOrNo("Change it to ten"))
    }
}
