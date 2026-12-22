package com.personal.nova

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.personal.nova.core.Store
import com.personal.nova.nlu.Command
import com.personal.nova.nlu.CommandParser
import com.personal.nova.nlu.Fuzzy
import com.personal.nova.voice.AudioInput
import com.personal.nova.voice.SoundGate
import com.personal.nova.voice.SpeechEngine
import com.personal.nova.voice.WakeWord
import com.personal.nova.voice.transcribe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.vosk.Model
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Plays recordings through the real listening engine, faster than real time. */
@RunWith(AndroidJUnit4::class)
class SpeechEngineTest {
    private val test = InstrumentationRegistry.getInstrumentation()

    private class Recording(val samples: ShortArray, val quietSeconds: Int, val onEnd: () -> Unit) : AudioInput {
        private var at = 0
        private val random = Random(1)
        override fun read(buffer: ShortArray): Int {
            // The recording, wrapped in quiet room noise, then a long silence.
            for (i in buffer.indices) {
                val s = samples.getOrElse(at++ - LEAD) { 0 }
                buffer[i] = (s + random.nextInt(-15, 16)).coerceIn(-32768, 32767).toShort()
            }
            if (at > LEAD + samples.size + 16_000 * quietSeconds) { onEnd(); Thread.sleep(20) }
            return buffer.size
        }
        override fun close() = Unit
        private companion object { const val LEAD = 12_000 }
    }

    private fun load(file: String): ShortArray {
        val bytes = test.context.assets.open("speech/$file.wav").readBytes()
        return ShortArray((bytes.size - 44) / 2).also { ByteBuffer.wrap(bytes, 44, it.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    /** What the engine reported: null if it never woke, "" if it woke and then heard nothing. */
    private fun hear(model: Model, phrase: String, samples: ShortArray, direct: SpeechEngine.Listening? = null, quietSeconds: Int = 3): String? {
        val results = LinkedBlockingQueue<String>()
        val engine = SpeechEngine(model, phrase, object : SpeechEngine.Events {
            override fun onWake() = Unit
            override fun onPartial(text: String) = Unit
            override fun onReady(called: Boolean) = Unit
            override fun onHeard(text: String) { results.offer(text) }
            override fun onSilence() { results.offer("") }
            override fun onMicrophoneProblem(message: String) = Unit
        }) { Recording(samples, quietSeconds) { results.offer(ASLEEP) } }
        direct?.let(engine::listen)
        engine.start()
        val result = results.poll(90, TimeUnit.SECONDS)
        engine.close()
        return result.takeIf { it != ASLEEP }
    }

    @Test fun hearsCommandsAndIgnoresChatter() {
        val lines = test.context.assets.open("speech/lines.txt").bufferedReader().readLines().filter { it.isNotBlank() }.associate { it.split("\t").let { (k, v) -> k to v } }
        val model = SpeechEngine.loadModel(test.targetContext)
        val apps = listOf("YouTube", "YouTube Music", "WhatsApp", "Instagram", "TikTok", "Chrome", "Clock", "Telegram")
        val parser = CommandParser { LocalDateTime.of(2026, 3, 10, 14, 0) }
        // An app name counts as heard when it would open the right app.
        fun meaning(text: String) = parser.parseAll(text).map { c ->
            if (c is Command.OpenApp) Command.OpenApp(Fuzzy.rank(c.name, apps) { it }.firstOrNull()?.item ?: c.name) else c
        }
        val right = AtomicInteger()
        val total = AtomicInteger()
        val falseWakes = ConcurrentLinkedQueue<String>()
        val threads = InstrumentationRegistry.getArguments().getString("threads", "1").toInt()
        val pool = Executors.newFixedThreadPool(threads)
        // All the chatter from one voice, played as one conversation.
        for (voice in 1..3) for (p in Store.WAKE_PHRASES) pool.execute {
            val chatter = lines.keys.filter { it.startsWith("neg") }.flatMap { load("$it-$voice").asIterable() + List(16_000) { 0.toShort() } }.toShortArray()
            Log.i(TAG, "start chatter $voice $p")
            hear(model, p, chatter)?.let { falseWakes += "$p, voice $voice -> \"$it\"" }
        }
        for (voice in 1..3) for ((key, said) in lines) if (!key.startsWith("neg")) pool.execute {
            val phrase = when (key) { "computer" -> "hey computer"; "jarvis" -> "hey jarvis"; "buddy" -> "okay buddy"; "nova" -> "hey nova"; else -> "hey claude" }
            val direct = when (key) { "yes", "no" -> SpeechEngine.Listening.YES_NO; "cmd" -> SpeechEngine.Listening.COMMAND; else -> null }
            Log.i(TAG, "start $key $voice")
            // The engine needs seven quiet seconds to give up when only the wake phrase was said.
            val heard = hear(model, phrase, load("$key-$voice"), direct, if (key.startsWith("wake")) 9 else 3)
            val want = said.removePrefix(phrase).trim()
            val ok = heard != null && (if (want.isEmpty()) heard.isEmpty() else meaning(heard) == meaning(want))
            if (voice < 3) { total.incrementAndGet(); if (ok) right.incrementAndGet() }
            if (!ok) Log.i(TAG, "voice $voice MISS said \"$want\" heard ${heard?.let { "\"$it\"" } ?: "nothing, never woke"}")
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.MINUTES))
        model.close()
        falseWakes.forEach { Log.i(TAG, "FALSE WAKE $it") }
        Log.i(TAG, "RESULT $right of $total understood, ${falseWakes.size} false wakes")
        assertTrue("Woke by mistake: $falseWakes", falseWakes.isEmpty())
        assertTrue("Only $right of $total understood", right.get() >= total.get() * 0.9)
    }

    /** One engine has to keep working, command after command, with chatter in between. */
    @Test fun keepsListening() {
        val model = SpeechEngine.loadModel(test.targetContext)
        val order = listOf("torch-1", "neg4-1", "time-2", "neg1-1", "back-1", "neg3-2", "torch-2", "scroll-1", "neg6-1", "time-1")
        // Long gaps, because commands are answered before the next one starts.
        val audio = (1..3).flatMap { order }.flatMap { load(it).asIterable() + List(16_000 * 2) { 0.toShort() } }.toShortArray()
        val heard = ConcurrentLinkedQueue<String>()
        val end = java.util.concurrent.CountDownLatch(1)
        lateinit var engine: SpeechEngine
        engine = SpeechEngine(model, "hey claude", object : SpeechEngine.Events {
            override fun onWake() = Unit
            override fun onPartial(text: String) = Unit
            override fun onReady(called: Boolean) = Unit
            override fun onHeard(text: String) { heard += text; engine.waitForWake() }
            override fun onSilence() { heard += "(silence)"; engine.waitForWake() }
            override fun onMicrophoneProblem(message: String) = Unit
        }) { Recording(audio, 3) { end.countDown() } }
        engine.start()
        assertTrue(end.await(4, TimeUnit.MINUTES))
        engine.close()
        model.close()
        Log.i(TAG, "SEQUENCE $heard")
        val once = listOf("turn on the flashlight", "what time is it", "go back", "turn on the flashlight", "scroll down", "what time is it")
        assertEquals(once + once + once, heard.toList())
    }

    /** How often the wake phrase is caught, with quiet and louder background noise. */
    @Test fun wakeRate() {
        val model = SpeechEngine.loadModel(test.targetContext)
        val keys = listOf("wake", "wakefast", "wakeslow", "torchfast", "timeslow", "torch", "time", "call", "youtube", "timer", "alarm", "volume", "perm", "deny", "sms", "back", "notif", "remind", "wifi", "scroll")
        var woke = 0
        var total = 0
        for (noise in listOf(15, 120)) for (voice in 1..2) for (key in keys) {
            val wake = WakeWord(model, "hey claude")
            val gate = SoundGate()
            val speech = load("$key-$voice")
            val random = Random(total)
            var at = -12_000
            var hit = false
            while (!hit && at < speech.size + 16_000) {
                val frame = ShortArray(1_600) { (speech.getOrElse(at++) { 0 } + random.nextInt(-noise, noise + 1)).coerceIn(-32768, 32767).toShort() }
                val chunks = gate.filter(frame, frame.size)
                if (chunks == null) wake.reset() else for (c in chunks) if (!hit && wake.accept(c) != null) hit = true
            }
            wake.close()
            total++
            if (hit) woke++ else Log.i(TAG, "NO WAKE noise $noise $key-$voice, sounds like \"${transcribe(model, speech)}\"")
        }
        model.close()
        Log.i(TAG, "WAKE RATE $woke of $total")
        assertTrue("Woke $woke of $total times", woke >= total * 0.95)
    }

    private companion object { const val TAG = "NovaTest"; const val ASLEEP = "\u0000" }
}
