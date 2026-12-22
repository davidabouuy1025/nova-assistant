package com.personal.nova.voice

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Listens to the microphone on its own thread.
 *
 * While waiting it only looks for the wake phrase, and skips silence completely to save battery. After the wake
 * phrase the same audio goes to the full recogniser, phrase included, so "hey claude turn on the flashlight" works
 * in one breath. The phrase is then removed from the text, which is more reliable than cutting the sound.
 */
class SpeechEngine(
    private val model: Model,
    wakePhrase: String,
    private val events: Events,
    private val openInput: () -> AudioInput = { AudioInputs.open() },
) {
    interface Events {
        fun onWake()
        fun onPartial(text: String)
        /** Nothing has been said yet, so the user is probably waiting for a cue. [called] when they only said the wake phrase. */
        fun onReady(called: Boolean)
        fun onHeard(text: String)
        fun onSilence()
        fun onMicrophoneProblem(message: String)
    }

    enum class Listening { COMMAND, YES_NO, DICTATION }

    private sealed interface Mode {
        data object Wake : Mode
        data object Muted : Mode
        data class Active(val kind: Listening, val cue: Boolean = true) : Mode
    }

    private val wake = WakeWord(model, wakePhrase)
    private val gate = SoundGate()
    @Volatile private var running = true
    @Volatile private var requested: Mode? = null
    @Volatile private var suspended = false
    private var mode: Mode = Mode.Wake
    private var active: Recognizer? = null
    private var samplesActive = 0
    private var heardAnything = false
    private var cueGiven = false
    private var quietFrames = 0
    private var framesSinceStart = 0
    /** The wake phrase, kept back while it isn't clear yet whether a command follows. */
    private var held: ShortArray? = null
    private var startsWithPhrase = false
    private val firstSentence = mutableListOf<ShortArray>()
    private var phraseLength = 0
    private val thread = Thread(::loop, "nova-ears")

    fun start() = thread.start()

    /** Wait for the wake phrase. */
    fun waitForWake() { requested = Mode.Wake }

    /** Ignore everything, used while Nova itself is talking. */
    fun mute() { requested = Mode.Muted }

    /** Take a command straight away, without the wake phrase. [cue] asks for [Events.onReady] if nothing is said. */
    fun listen(kind: Listening, cue: Boolean = true) { requested = Mode.Active(kind, cue) }

    /** Lets go of the microphone completely, for phone calls and when the screen is off. */
    fun suspendMicrophone(suspend: Boolean) { suspended = suspend }

    fun close() {
        running = false
        if (Thread.currentThread() !== thread) thread.join(2_000)
    }

    private fun loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val frame = ShortArray(SAMPLE_RATE / 10)
        var input: AudioInput? = null
        var failures = 0
        while (running) {
            if (suspended) {
                input?.close()
                input = null
                wake.reset()
                Thread.sleep(200)
                continue
            }
            if (input == null) {
                input = runCatching { openInput() }.onFailure { Log.w(TAG, "Microphone", it) }.getOrNull()
                if (input == null) {
                    if (++failures == 3) events.onMicrophoneProblem("The microphone isn't available. Another app may be using it.")
                    Thread.sleep(minOf(500L * failures, 5_000L))
                    continue
                }
                failures = 0
            }
            val n = input.read(frame)
            if (n <= 0) {
                input.close()
                input = null
                Thread.sleep(200)
                continue
            }
            requested?.let { requested = null; enter(it) }
            when (mode) {
                Mode.Muted -> Unit
                Mode.Wake -> waitStep(frame, n)
                is Mode.Active -> commandStep(frame, n)
            }
        }
        input?.close()
        active?.close()
        wake.close()
    }

    private fun enter(next: Mode) {
        mode = next
        active?.close()
        active = null
        wake.reset()
        gate.reset()
        if (next is Mode.Active) begin(next)
    }

    private fun begin(next: Mode.Active) {
        val kind = next.kind
        active = when (kind) {
            Listening.YES_NO -> Recognizer(model, SAMPLE_RATE.toFloat(), YES_NO)
            else -> Recognizer(model, SAMPLE_RATE.toFloat())
        }.apply {
            // Seconds of silence that end a sentence. Dictation leaves more room to think.
            if (kind == Listening.DICTATION) setEndpointerDelays(8f, 1.4f, 30f) else setEndpointerDelays(8f, 0.7f, 20f)
        }
        samplesActive = 0
        heardAnything = false
        cueGiven = !next.cue
        quietFrames = 0
        framesSinceStart = 0
        held = null
        startsWithPhrase = false
        firstSentence.clear()
    }

    private fun waitStep(frame: ShortArray, n: Int) {
        for (chunk in gate.filter(frame, n) ?: return wake.reset()) {
            val hit = wake.accept(chunk) ?: continue
            Log.i(TAG, "Wake phrase heard")
            enter(Mode.Active(Listening.COMMAND))
            events.onWake()
            startsWithPhrase = true
            phraseLength = hit.phraseLength
            // The phrase may already be followed by silence, or by a whole short command and then silence.
            for (from in hit.audio.indices step TENTH) {
                quietFrames = if (gate.isLoud(hit.audio, minOf(from + TENTH, hit.audio.size), from)) 0 else quietFrames + 1
            }
            val sinceThePhrase = (hit.audio.size - hit.phraseLength) / TENTH
            if (quietFrames >= 2 && quietFrames >= sinceThePhrase - 2) held = hit.audio else activeStep(hit.audio, hit.audio.size)
            return
        }
    }

    /** One tenth of a second from the microphone, while taking a command. */
    private fun commandStep(frame: ShortArray, n: Int) {
        framesSinceStart++
        val loud = gate.isLoud(frame, n)
        quietFrames = if (loud) 0 else quietFrames + 1
        val phrase = held ?: return activeStep(frame, n)
        val sound = phrase + frame.copyOf(n)
        // Still quiet, so this may be the phrase on its own. Answering that needs no recognition at all.
        if (!loud && quietFrames < HOLD_BACK) {
            held = sound
            if (cueDue()) giveCue()
        } else {
            held = null
            activeStep(sound, sound.size)
        }
    }

    /** Goes by the sound as well as the words, which arrive late. Otherwise the cue would talk over the command. */
    private fun cueDue() = !heardAnything && !cueGiven && (quietFrames >= CUE_AFTER || framesSinceStart >= CUE_ANYWAY)

    private fun giveCue() {
        cueGiven = true
        events.onReady(startsWithPhrase)
    }

    private fun activeStep(frame: ShortArray, n: Int) {
        val recognizer = active ?: return
        samplesActive += n
        if (startsWithPhrase) firstSentence += frame.copyOf(n)
        val seconds = samplesActive / SAMPLE_RATE.toFloat()
        if (recognizer.acceptWaveForm(frame, n)) {
            val text = sentence(JSONObject(recognizer.result).optString("text"))
            if (text.isNotEmpty()) return finish(text)
            heardAnything = false
        } else {
            val partial = words(JSONObject(recognizer.partialResult).optString("partial"))
            if (partial.isNotEmpty()) {
                heardAnything = true
                events.onPartial(partial)
            }
        }
        if (cueDue()) giveCue()
        if ((!heardAnything && seconds > 7f) || seconds > 40f) {
            val text = sentence(JSONObject(recognizer.finalResult).optString("text"))
            if (text.isNotEmpty()) finish(text) else {
                enter(Mode.Muted)
                events.onSilence()
            }
        }
    }

    private fun finish(text: String) {
        enter(Mode.Muted)
        events.onHeard(text)
    }

    private fun words(text: String) = tidy(if (startsWithPhrase) wake.removePhrase(text) else text)

    private fun sentence(text: String): String {
        // Only the first sentence can contain the wake phrase.
        // It may also be said again out of habit, when a command was already expected.
        if (!startsWithPhrase) return tidy(if (wake.opens(text)) wake.removePhrase(text) else text)
        startsWithPhrase = false
        if (text.isBlank() || wake.contains(text)) return tidy(wake.removePhrase(text))
        // Said quickly, "nova text sam" can come out as "no vertex sam". Listen again from where the phrase ended.
        val all = firstSentence.flatMap { it.asIterable() }.toShortArray()
        val command = all.copyOfRange(phraseLength.coerceAtMost(all.size), all.size)
        return tidy(transcribe(model, command))
    }

    /** The model writes "huh" or "the" for breaths and clicks. */
    private fun tidy(text: String) = text.replace("[unk]", " ").replace(Regex("\\s+"), " ").trim()
        .let { if (it in setOf("huh", "the", "a", "uh", "hm", "hmm")) "" else it }

    companion object {
        private const val TAG = "NovaSpeech"
        private const val TENTH = SAMPLE_RATE / 10
        /** In tenths of a second. In a noisy room it never gets quiet, so the cue then comes after a fixed time. */
        private const val CUE_AFTER = 8
        private const val CUE_ANYWAY = 18
        private const val HOLD_BACK = 12
        private val YES_NO = JSONArray(
            listOf(
                "yes", "yeah", "yep", "yes please", "sure", "okay", "correct", "do it", "send it", "go ahead", "call",
                "no", "nope", "no thanks", "don't", "stop", "cancel", "never mind", "change it", "[unk]",
            )
        ).toString()

        /** Unpacks the bundled speech model on first run, then loads it. Slow, so call it off the main thread. */
        fun loadModel(context: Context): Model {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
            val dir = File(context.filesDir, "model")
            val marker = File(context.filesDir, "model.ready")
            if (!marker.exists() || marker.readText() != version) {
                marker.delete()
                dir.deleteRecursively()
                copy(context, "model", dir)
                marker.writeText(version)
            }
            return Model(dir.absolutePath)
        }

        private fun copy(context: Context, from: String, to: File) {
            val children = context.assets.list(from).orEmpty()
            if (children.isEmpty()) {
                context.assets.open(from).use { source -> to.outputStream().use { source.copyTo(it) } }
            } else {
                to.mkdirs()
                children.forEach { copy(context, "$from/$it", File(to, it)) }
            }
        }
    }
}

/** Lets sound through and drops silence, keeping a little from just before the sound so no word loses its start. */
class SoundGate {
    private var floor = 200.0
    private var openFor = 0
    private val before = ArrayDeque<ShortArray>()

    fun reset() {
        openFor = 0
        before.clear()
    }

    /** The audio to process, or null when it is quiet. */
    fun filter(frame: ShortArray, n: Int): List<ShortArray>? {
        val chunk = frame.copyOf(n)
        val wasOpen = openFor > 0
        openFor = if (isLoud(frame, n)) HOLD else openFor - 1
        if (openFor <= 0) {
            openFor = 0
            before += chunk
            while (before.size > KEEP) before.removeFirst()
            return null
        }
        if (wasOpen) return listOf(chunk)
        return (before.toList() + listOf(chunk)).also { before.clear() }
    }

    /** Whether this is louder than the room usually is. */
    fun isLoud(frame: ShortArray, to: Int, from: Int = 0): Boolean {
        var sum = 0.0
        for (i in from until to) sum += frame[i].toDouble() * frame[i]
        val loudness = sqrt(sum / (to - from).coerceAtLeast(1))
        // Follows the room: drops quickly to a quieter level, and creeps up slowly in a noisy one.
        floor = if (loudness < floor) floor * 0.7 + loudness * 0.3 else minOf(floor * 1.01 + 0.5, 3_000.0)
        return loudness > floor * 1.6 + 40
    }

    private companion object {
        const val HOLD = 12 // tenths of a second
        const val KEEP = 5
    }
}

/**
 * Finds the wake phrase in a stream of sound, in two steps. A tiny recogniser that knows only the phrase and some
 * sound-alikes runs all the time. When it thinks it heard the phrase, the full recogniser listens to the same
 * moment again and has to agree, which is what stops "hey Noah" or "they know" from waking Nova.
 */
class WakeWord(private val model: Model, phrase: String) : AutoCloseable {
    private val words = phrase.split(" ")
    /** The phrase, and what the small recogniser may take it for. */
    private val variants = (listOf(words.last()) + VARIANTS[words.last()].orEmpty()).map { words.dropLast(1) + it }
    private val recognizer = Recognizer(
        model, SAMPLE_RATE.toFloat(), JSONArray(variants.map { it.joinToString(" ") } + DECOYS.filter { it != phrase } + "[unk]").toString(),
    ).apply {
        setWords(true)
        setPartialWords(true)
        // A short silence ends the phrase, so the answer comes quickly.
        setEndpointerDelays(5f, 0.25f, 20f)
    }

    /** Recent audio, so nothing said right after the phrase is lost. */
    private val recent = ArrayDeque<ShortArray>()

    /** Every sample since the recogniser was made. Its word times keep counting through a reset, so this must too. */
    private var fed = 0L
    private var dirty = false
    private var seenFor = 0
    private var rejectedAt = NEVER

    /** [audio] runs from just before the phrase up to now. The phrase itself ends after [phraseLength] samples. */
    class Hit(val audio: ShortArray, val phraseLength: Int)

    /** Returns a hit once the phrase is heard, and null until then. */
    fun accept(chunk: ShortArray): Hit? {
        dirty = true
        recent += chunk
        fed += chunk.size
        while (recent.sumOf { it.size } > SAMPLE_RATE * 3) recent.removeFirst()

        val ended = recognizer.acceptWaveForm(chunk, chunk.size)
        val json = JSONObject(if (ended) recognizer.result else recognizer.partialResult)
        val span = json.optJSONArray(if (ended) "result" else "partial_result")?.let(::phraseSpan)
        seenFor = if (span == null) 0 else seenFor + 1
        // Wait for a little more sound, so the second check hears how the last word really ends.
        val settled = ended || seenFor >= SETTLE
        if (span == null || !settled || abs(span.first - rejectedAt) < 0.3) {
            if (ended) reset()
            return null
        }
        val all = recent.flatMap { it.asIterable() }.toShortArray()
        fun index(seconds: Double) = ((seconds * SAMPLE_RATE).toLong() - (fed - all.size)).coerceIn(0, all.size.toLong()).toInt()
        val fromPhrase = all.copyOfRange(index(span.first - 0.4), all.size)
        val phraseLength = index(span.second) - index(span.first - 0.4)
        // Speech that runs straight on can blur the phrase, so it also counts if it is clear on its own.
        val alone = fromPhrase.copyOf(minOf(phraseLength + SAMPLE_RATE / 12, fromPhrase.size))
        if (!contains(transcribe(model, fromPhrase)) && !contains(transcribe(model, alone))) {
            rejectedAt = span.first
            if (ended) reset()
            return null
        }
        reset()
        return Hit(fromPhrase, phraseLength)
    }

    fun contains(text: String) = phraseIndex(text.split(" ")) >= 0

    /** Where the phrase ends in [text], allowing for the usual ways the full recogniser spells it mid-sentence. */
    private fun phraseIndex(text: List<String>): Int {
        val start = text.take(6)
        val last = words.last()
        val clear = start.indexOfFirst { it == last || it in SPELLINGS[last].orEmpty() }
        if (clear >= 0) return clear
        // These words are too ordinary to count alone, only straight after something like "hey".
        val pair = start.zipWithNext().indexOfFirst { (a, b) -> a in HEYS && b in AFTER_HEY[last].orEmpty() && "$a $b" != "a lot" }
        return if (pair >= 0) pair + 1 else -1
    }

    /** Whether [text] begins with the phrase, rather than just containing it. */
    fun opens(text: String) = text.split(" ").let { it.first() == words.first() && phraseIndex(it.take(words.size)) >= 0 }

    fun removePhrase(text: String): String {
        val list = text.split(" ").filter { it.isNotEmpty() }
        val end = phraseIndex(list)
        // If this pass spelled it some other way, drop as many words as the phrase has.
        return list.drop(if (end >= 0) end + 1 else words.size).joinToString(" ")
    }

    private fun phraseSpan(heard: JSONArray): Pair<Double, Double>? {
        val list = List(heard.length()) { heard.getJSONObject(it) }
        for (i in 0..list.size - words.size) {
            val part = list.subList(i, i + words.size)
            val confidence = part.map { it.optDouble("conf", 0.0) }
            // Variants of one word share its confidence between them, so each of them gets less.
            val enough = if (variants.size > 1) SHARED_CONFIDENCE else MIN_CONFIDENCE
            if (part.map { it.optString("word") } in variants && confidence.dropLast(1).all { it >= MIN_CONFIDENCE } && confidence.last() >= enough) {
                return part.first().optDouble("start") to part.last().optDouble("end")
            }
        }
        return null
    }

    fun reset() {
        rejectedAt = NEVER
        seenFor = 0
        if (!dirty) return
        recognizer.reset()
        recent.clear()
        dirty = false
    }

    override fun close() = recognizer.close()

    private companion object {
        const val MIN_CONFIDENCE = 0.75
        const val SHARED_CONFIDENCE = 0.2
        const val SETTLE = 3 // tenths of a second
        const val NEVER = -100.0
        val VARIANTS = mapOf("claude" to setOf("clod", "clog", "clot", "cloud", "clawed"))
        val SPELLINGS = mapOf(
            "claude" to setOf("claud", "claude's", "claudes"),
            "nova" to setOf("novas", "nova's", "novus", "novice", "nov"),
            "computer" to setOf("computers", "computer's"),
            "jarvis" to setOf("jervis"),
            "buddy" to setOf("buddies", "buddy's"),
        )
        val HEYS = setOf("hey", "he", "hay", "take", "a")
        val AFTER_HEY = mapOf(
            "claude" to setOf(
                "clawed", "clod", "clog", "clogged", "clot", "cloth", "clock", "cloud", "glock", "gloves", "called", "laud", "lot", "law", "love",
            ),
        )
        val DECOYS = listOf(
            "hey", "hey no", "hey noah", "hey now", "they know", "say no", "no", "know", "over", "hey there", "hey everybody",
            "computer", "the computer", "okay", "okay but", "okay but he", "hey you", "hey service",
            "claude", "the cloud", "clouds", "loud", "a lot", "hey look", "hey claudia", "hey close", "hey call", "he called", "they called", "the clock",
        )
    }
}

internal fun transcribe(model: Model, audio: ShortArray): String = Recognizer(model, SAMPLE_RATE.toFloat()).use {
    it.acceptWaveForm(audio, audio.size)
    JSONObject(it.finalResult).optString("text")
}
