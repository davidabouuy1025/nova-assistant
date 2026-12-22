package com.personal.nova.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** Nova's voice. Uses the phone's own text-to-speech, and only voices that work with no internet. */
class Speaker(context: Context) {
    private val ready = CompletableDeferred<Boolean>()
    private var finished: CompletableDeferred<Unit>? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
    private val tts = TextToSpeech(context) { status -> ready.complete(status == TextToSpeech.SUCCESS) }

    suspend fun prepare(): Boolean {
        if (withTimeoutOrNull(10_000) { ready.await() } != true) return false
        tts.setAudioAttributes(attributes)
        val offline = runCatching {
            tts.voices.orEmpty().filter {
                it.locale.language == "en" && !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }
        }.getOrDefault(emptyList())
        val home = Locale.getDefault().country
        offline.maxWithOrNull(compareBy({ it.locale.country == home }, { it.quality }))?.let { tts.voice = it } ?: tts.setLanguage(Locale.US)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { finished?.complete(Unit) }
            override fun onStop(id: String?, interrupted: Boolean) { finished?.complete(Unit) }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { finished?.complete(Unit) }
            override fun onError(id: String?, code: Int) {
                Log.w("NovaSpeaker", "Speech error $code")
                finished?.complete(Unit)
            }
        })
        return offline.isNotEmpty()
    }

    /** Speaks, and returns when finished. */
    suspend fun say(text: String) {
        if (text.isBlank() || !ready.isCompleted || !ready.await()) return
        val done = CompletableDeferred<Unit>()
        finished = done
        audio.requestAudioFocus(focus)
        try {
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nova") != TextToSpeech.SUCCESS) return
            // Never hang if the speech engine forgets to report back.
            withTimeoutOrNull(5_000L + text.length * 120L) { done.await() }
        } finally {
            audio.abandonAudioFocusRequest(focus)
        }
    }

    fun stop() { tts.stop() }

    /** The short "go ahead" sound. */
    fun cue() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 55)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tone.release() }, 300)
        }
    }

    fun close() = tts.shutdown()
}
