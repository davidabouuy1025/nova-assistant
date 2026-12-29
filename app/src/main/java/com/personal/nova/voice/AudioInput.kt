package com.personal.nova.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

const val SAMPLE_RATE = 16_000

interface AudioInput : AutoCloseable {
    /** Fills [buffer], blocking until there is enough. Returns the number of samples, or a negative error. */
    fun read(buffer: ShortArray): Int
}

/** Where sound comes from. Debug builds swap this to play test recordings into the app. */
object AudioInputs {
    @Volatile var open: () -> AudioInput = ::Microphone
}

@SuppressLint("MissingPermission") // The service checks for the microphone permission before it starts listening.
class Microphone : AudioInput {
    private val record = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), SAMPLE_RATE * 2 * 4), // Four seconds, so nothing is lost while a sentence is being written down.
    )

    init {
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("The microphone isn't available.")
        }
        record.startRecording()
    }

    override fun read(buffer: ShortArray) = record.read(buffer, 0, buffer.size)

    override fun close() {
        runCatching { record.stop() }
        record.release()
    }
}
