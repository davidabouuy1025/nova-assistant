package com.personal.nova.voice

import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineStream
import kotlin.math.sqrt

/**
 * Listens to the microphone on its own thread.
 *
 * While waiting it only looks for the wake phrase, and skips silence completely to save battery. After the wake
 * phrase it records until the speaker pauses, then writes the whole recording down, phrase included, so "hey claude
 * turn on the flashlight" works in one breath. The phrase is then removed from the text, which is more reliable than
 * cutting the sound.
 */
class SpeechEngine(
    private val models: SpeechModels,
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

    /** What is expected, and the tenths of a second of silence that end it. Dictation leaves more room to think. */
    enum class Listening(val pause: Int, val longest: Int) { COMMAND(9, 200), YES_NO(6, 60), DICTATION(15, 280) }

    private sealed interface Mode {
        data object Wake : Mode
        data object Muted : Mode
        data class Active(val kind: Listening, val cue: Boolean = true) : Mode
    }

    private val phrase = WakePhrase(wakePhrase)
    private val wake = WakeWord(models, wakePhrase)
    private val voice = VoiceDetector(models.voiceDetector())
    private val gate = SoundGate()
    @Volatile private var running = true
    @Volatile private var requested: Mode? = null
    @Volatile private var suspended = false
    private var mode: Mode = Mode.Wake

    // All counted in frames, which are tenths of a second.
    private val sound = ArrayList<ShortArray>()
    private var elapsed = 0
    private var quiet = 0
    private var spoken = 0
    /** How much of [sound] is the wake phrase, or 0 when it wasn't said. */
    private var phraseFrames = 0
    private var spokenAfterPhrase = 0
    private var cueGiven = false
    private var nextPartial = 0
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
        val frame = ShortArray(FRAME)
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
            when (val now = mode) {
                Mode.Muted -> Unit
                Mode.Wake -> waitStep(frame, n)
                is Mode.Active -> commandStep(now, frame, n)
            }
        }
        input?.close()
        wake.close()
        voice.close()
    }

    private fun enter(next: Mode) {
        mode = next
        wake.reset()
        gate.reset()
        voice.reset()
        elapsed = 0
        cueGiven = (next as? Mode.Active)?.cue == false
        startOver()
    }

    private fun startOver() {
        sound.clear()
        quiet = 0
        spoken = 0
        phraseFrames = 0
        spokenAfterPhrase = 0
        nextPartial = FIRST_PARTIAL
    }

    private fun waitStep(frame: ShortArray, n: Int) {
        for (chunk in gate.filter(frame, n) ?: return wake.reset()) {
            val hit = wake.accept(chunk) ?: continue
            Log.i(TAG, "Wake phrase heard")
            enter(Mode.Active(Listening.COMMAND))
            events.onWake()
            // The phrase may already be followed by silence, or by the start of a command.
            phraseFrames = hit.phraseLength / FRAME + 1
            for (from in hit.audio.indices step FRAME) take(hit.audio.copyOfRange(from, minOf(from + FRAME, hit.audio.size)))
            return
        }
    }

    private fun take(chunk: ShortArray) {
        sound += chunk
        if (voice.hears(chunk, chunk.size)) {
            quiet = 0
            spoken++
            if (sound.size > phraseFrames + PHRASE_TAIL) spokenAfterPhrase++
        } else quiet++
    }

    /** One tenth of a second from the microphone, while taking a command. */
    private fun commandStep(now: Mode.Active, frame: ShortArray, n: Int) {
        elapsed++
        take(frame.copyOf(n))
        val onlyPhrase = phraseFrames > 0 && spokenAfterPhrase < ENOUGH
        if (spoken < ENOUGH && phraseFrames == 0) {
            // Nobody has spoken yet, so keep just enough that the first word isn't cut off.
            while (sound.size > KEEP) sound.removeAt(0)
            if (elapsed >= CUE_AFTER) giveCue(called = false)
            if (elapsed >= GIVE_UP) {
                enter(Mode.Muted)
                events.onSilence()
            }
            return
        }
        if (quiet >= (if (onlyPhrase) CUE_AFTER else now.kind.pause) || sound.size >= now.kind.longest) return conclude(now, onlyPhrase)
        if (sound.size >= nextPartial && quiet < 2 && !onlyPhrase) {
            val started = System.nanoTime()
            val text = tidy(withoutPhrase(models.transcribe(all())))
            if (text.isNotEmpty()) events.onPartial(text)
            // On a slow phone this shows less often, so that it never falls behind the microphone.
            val took = ((System.nanoTime() - started) / 100_000_000).toInt()
            nextPartial = sound.size + maxOf(BETWEEN_PARTIALS, took * 4)
        }
    }

    private fun conclude(now: Mode.Active, onlyPhrase: Boolean) {
        var text = tidy(withoutPhrase(models.transcribe(all())))
        if (now.kind == Listening.YES_NO) text = yesOrNo(text)
        // The end of the phrase itself, written as a word of its own.
        if (onlyPhrase && !text.contains(' ')) text = ""
        if (text.isNotEmpty()) {
            enter(Mode.Muted)
            return events.onHeard(text)
        }
        val called = phraseFrames > 0
        startOver()
        giveCue(called)
    }

    private fun giveCue(called: Boolean) {
        if (cueGiven) return
        cueGiven = true
        elapsed = 0
        events.onReady(called)
    }

    private fun all(): ShortArray {
        val whole = ShortArray(sound.sumOf { it.size })
        var at = 0
        for (part in sound) { part.copyInto(whole, at); at += part.size }
        return whole
    }

    /** The phrase may also be said again out of habit, when a command was already expected. */
    private fun withoutPhrase(text: String): String {
        // "He got..." may be part of a message being dictated, but not of a command.
        val again = phrase.opens(text) || ((mode as? Mode.Active)?.kind == Listening.COMMAND && phrase.mayBe(text, ended = false))
        return if (phraseFrames > 0 || again) phrase.remove(text) else text
    }

    companion object {
        private const val TAG = "NovaSpeech"
        internal const val FRAME = SAMPLE_RATE / 10
        // In tenths of a second.
        private const val CUE_AFTER = 8
        private const val GIVE_UP = 70
        private const val KEEP = 5
        private const val ENOUGH = 2
        /** The phrase is reported as ending a little before its sound does. */
        private const val PHRASE_TAIL = 4
        private const val FIRST_PARTIAL = 8
        private const val BETWEEN_PARTIALS = 5

        /** Breaths and clicks can come out as one of these. */
        private val noise = setOf("huh", "the", "a", "uh", "um", "hm", "hmm", "mm", "ah", "oh", "eh", "you", "and")

        internal fun tidy(text: String) = text.replace("[unk]", " ").replace("\"", "").replace(Regex("\\s+"), " ").trim()
            .let { if (it.lowercase().trim('.', ',', '!', '?', ' ') in noise || it.none(Char::isLetterOrDigit)) "" else it }

        private val yes = setOf("yes", "ya", "yah", "yeah", "yep", "yup", "yas", "yea", "boleh", "betul")
        private val no = setOf("no", "note", "not", "know", "now", "nor", "noh", "nope", "nah", "tak", "tidak", "taknak", "jangan")

        /** One short word is easy to mishear, but only two answers are likely. Anything longer is left alone. */
        internal fun yesOrNo(text: String): String = when (text.lowercase().filter { it.isLetter() }) {
            in yes -> "yes"
            in no -> "no"
            else -> text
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

    /** Whether this is louder than the room usually is. Kept low, so that speaking softly or from across the room is enough. */
    private fun isLoud(frame: ShortArray, n: Int): Boolean {
        var sum = 0.0
        for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
        val loudness = sqrt(sum / n.coerceAtLeast(1))
        // Follows the room: drops quickly to a quieter level, and creeps up slowly in a noisy one.
        floor = if (loudness < floor) floor * 0.7 + loudness * 0.3 else minOf(floor * 1.01 + 0.5, 3_000.0)
        return loudness > floor * 1.4 + 15
    }

    private companion object {
        const val HOLD = 15 // tenths of a second
        const val KEEP = 6
    }
}

/**
 * Finds the wake phrase in a stream of sound, in two steps. A tiny model that knows only the phrase runs all the time,
 * and is set to speak up at the slightest resemblance. The full speech model then writes down the same moment, which is
 * what stops "Hey Claudia" or "he called" from waking Nova.
 */
class WakeWord(private val models: SpeechModels, phrase: String) : AutoCloseable {
    private val text = WakePhrase(phrase)
    private val spotter = models.spotter(phrase)

    /**
     * The first model hears sound in fixed steps, and can miss a phrase that falls awkwardly across them. So it listens
     * four times over, a quarter of a step apart. This only costs battery while there is sound.
     */
    private val ears = List(4) { Ear(it) }
    private class Ear(val startsAt: Int) { var stream: OnlineStream? = null }

    /** Recent audio, so nothing said right after the phrase is lost. */
    private val recent = ArrayDeque<ShortArray>()
    private var fed = 0L
    private var frames = 0

    /** What may be the phrase, and how many more frames have been heard since. */
    private var maybe: Hit? = null
    private var since = 0

    /** Whether other words could be read at some point, so that a blank later on is no reason to believe it was the phrase. */
    private var readOther = false

    /** [audio] runs from just before the phrase up to now. The phrase itself ends after [phraseLength] samples. */
    class Hit(val audio: ShortArray, val phraseLength: Int, internal val likely: Boolean)

    /** Returns a hit once the phrase is heard, and null until then. */
    fun accept(chunk: ShortArray): Hit? {
        val hit = maybe?.let { Hit(it.audio + chunk, it.phraseLength, it.likely) } ?: spot(chunk) ?: return null
        if (maybe == null) {
            since = 0
            readOther = false
        } else since++
        maybe = hit
        // Often there is too little sound to go by at first, so an unclear answer gets a little more time.
        if (since !in LOOKS) return null
        val heard = models.transcribe(hit.audio)
        val blank = heard.none { it.isLetter() }
        // With nothing written down at all, it is worth waiting longer for something to go by.
        val last = since == LOOKS.last() || (since >= USUALLY_ENOUGH && !blank)
        val denied = text.denies(heard)
        val sure = !denied && (text.resembles(heard, ended = last) || text.mayBe(heard, ended = last))
        if (!sure && heard.split(" ").count { word -> word.any { it in 'a'..'z' || it in 'A'..'Z' } } > 2) readOther = true
        if (!sure && !denied && !last) return null
        maybe = null
        // Nothing readable written down says nothing either way, so then the first model is believed if it was clear.
        if (sure || (!denied && hit.likely && !readOther && heard.none { it in 'a'..'z' || it in 'A'..'Z' })) return hit
        Log.i("NovaSpeech", "Sounded a little like the wake phrase, but wasn't it")
        return null
    }

    private fun spot(chunk: ShortArray): Hit? {
        recent += chunk
        fed += chunk.size
        frames++
        while (recent.sumOf { it.size } > SAMPLE_RATE * 4) recent.removeFirst()
        val sound = FloatArray(chunk.size) { chunk[it] / 32_768f }
        for (ear in ears) if (frames > ear.startsAt) {
            val listening = ear.stream ?: spotter.createStream("").also { ear.stream = it }
            listening.acceptWaveform(sound, SAMPLE_RATE)
            while (spotter.isReady(listening)) {
                spotter.decode(listening)
                val result = spotter.getResult(listening)
                if (result.keyword.isEmpty()) continue
                val all = recent.flatMap { it.asIterable() }.toShortArray()
                // Times count from when this ear began listening.
                val offset = ear.startsAt * SpeechEngine.FRAME - (fed - all.size)
                fun index(seconds: Float) = ((seconds * SAMPLE_RATE).toLong() + offset).coerceIn(0, all.size.toLong()).toInt()
                val from = index((result.timestamps.firstOrNull() ?: 0f) - 0.5f)
                val hit = Hit(all.copyOfRange(from, all.size), index(result.timestamps.lastOrNull() ?: 0f) - from, listOf("weak", "he_", "hate").none(result.keyword::startsWith))
                clear()
                return hit
            }
        }
        return null
    }

    private fun clear() {
        for (ear in ears) {
            ear.stream?.release()
            ear.stream = null
        }
        recent.clear()
        fed = 0
        frames = 0
    }

    fun reset() {
        clear()
        maybe = null
    }

    override fun close() {
        reset()
        spotter.release()
    }

    private companion object {
        /** When to check what was said, in tenths of a second after the first model spoke up. */
        val LOOKS = listOf(0, 2, 4, 6, 9, 12)
        const val USUALLY_ENOUGH = 6
    }
}
