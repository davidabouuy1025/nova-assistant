package com.personal.nova.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.random.Random

/**
 * The three models bundled with the app, all of which run on the phone:
 *  - a tiny one that only spots the wake phrase, and runs all the time;
 *  - one that tells speech from other noise, to know when a sentence has ended;
 *  - one that writes down what was said. It was trained on Malaysian speech: English, Malay, Mandarin and Tamil, mixed freely.
 */
class SpeechModels(context: Context) {
    private val assets = context.applicationContext.assets

    private val writer = OfflineRecognizer(
        assets,
        OfflineRecognizerConfig(
            featConfig = FeatureConfig(SAMPLE_RATE, 80, 0f),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig("speech/encoder.onnx", "speech/decoder.onnx", "speech/joiner.onnx"),
                tokens = "speech/tokens.txt", numThreads = 2, modelingUnit = "bpe", bpeVocab = "speech/bpe.vocab",
            ),
            // Slower than taking the likeliest word each time, but it can take hints.
            decodingMethod = "modified_beam_search", hotwordsFile = "speech/hints.txt", hotwordsScore = 1.5f,
        ),
    )

    /** Extra words to expect, such as the names of the user's apps and contacts. */
    @Volatile var hints: String = ""
        private set

    fun expect(phrases: List<String>) {
        hints = phrases.map { p -> p.filter { it.isLetterOrDigit() || it == ' ' || it == '\'' || it == '-' }.trim() }
            .filter { it.length > 2 }.distinct().joinToString("/")
    }

    /** What was said in [audio]. Safe to call from several threads. */
    fun transcribe(audio: ShortArray): String {
        // Short sentences come out more reliably with a moment of near-silence on both sides. Now and then that makes the
        // model write nothing at all, and then it usually does better without.
        return transcribe(audio, MARGIN).ifEmpty { transcribe(audio, 0) }
    }

    private fun transcribe(audio: ShortArray, margin: Int): String {
        val padded = FloatArray(audio.size + 2 * margin) { i ->
            (audio.getOrNull(i - margin)?.toFloat() ?: 0f) / 32_768f + (Random.nextFloat() - 0.5f) * 0.001f
        }
        val stream = hints.let { if (it.isEmpty()) writer.createStream() else writer.createStream(it) }
        try {
            stream.acceptWaveform(padded, SAMPLE_RATE)
            writer.decode(stream)
            return writer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    internal fun spotter(phrase: String) = KeywordSpotter(
        assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(SAMPLE_RATE, 80, 0f),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig("speech/wake/encoder.onnx", "speech/wake/decoder.onnx", "speech/wake/joiner.onnx"),
                tokens = "speech/wake/tokens.txt", numThreads = 1,
            ),
            // Many spellings of the phrase, so that an accent doesn't matter, each with how sure to be about it.
            keywordsFile = "speech/wake/${phrase.replace(' ', '_')}.txt",
            // How much quiet must follow the phrase. The least there is, because a command may follow at once.
            numTrailingBlanks = 1,
        ),
    )

    internal fun voiceDetector() = Vad(
        assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = "speech/vad.onnx", windowSize = VoiceDetector.WINDOW), sampleRate = SAMPLE_RATE, numThreads = 1),
    )

    fun close() = writer.release()

    private companion object { const val MARGIN = SAMPLE_RATE * 3 / 10 }
}

/** Tells speech from silence, music and other noise. */
internal class VoiceDetector(private val vad: Vad) : AutoCloseable {
    private var left = FloatArray(0)
    private var speaking = false

    fun reset() {
        vad.reset()
        left = FloatArray(0)
        speaking = false
    }

    /** Whether somebody is speaking during this stretch of sound. */
    fun hears(frame: ShortArray, n: Int): Boolean {
        val sound = left + FloatArray(n) { frame[it] / 32_768f }
        var at = 0
        var heard = false
        while (at + WINDOW <= sound.size) {
            // Harder to start than to keep going, so a soft end of a word doesn't count as a pause.
            speaking = vad.compute(sound.copyOfRange(at, at + WINDOW)) > if (speaking) 0.3f else 0.5f
            heard = heard || speaking
            at += WINDOW
        }
        left = sound.copyOfRange(at, sound.size)
        return heard
    }

    override fun close() = vad.release()

    companion object { const val WINDOW = 512 }
}
