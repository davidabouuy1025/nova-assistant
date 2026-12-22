package com.personal.nova

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.personal.nova.net.Claude
import com.personal.nova.voice.AssistantService
import com.personal.nova.voice.AudioInput
import com.personal.nova.voice.AudioInputs
import com.personal.nova.voice.SAMPLE_RATE
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random

/** Debug builds only. Plays a 16 kHz mono WAV from the app's files folder as if it came from the microphone, takes a typed command, or points Claude at a pretend server. */
class TestAudioReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("server")?.let {
            Claude.testServer = it
            (context.applicationContext as NovaApp).store.claudeKey.save(intent.getStringExtra("key"))
            return
        }
        intent.getStringExtra("text")?.let { AssistantService.type(it); return }
        AudioInputs.open = { FakeMicrophone }
        val name = intent.getStringExtra("file") ?: return AssistantService.send(context, AssistantService.RELOAD)
        val bytes = File(context.filesDir, name).readBytes()
        val samples = ShortArray((bytes.size - 44) / 2)
        ByteBuffer.wrap(bytes, 44, samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        FakeMicrophone.queue.addAll(samples.toList())
    }
}

private object FakeMicrophone : AudioInput {
    val queue = ConcurrentLinkedQueue<Short>()
    override fun read(buffer: ShortArray): Int {
        Thread.sleep(buffer.size * 1000L / SAMPLE_RATE)
        for (i in buffer.indices) buffer[i] = ((queue.poll() ?: 0) + Random.nextInt(-15, 16)).coerceIn(-32768, 32767).toShort()
        return buffer.size
    }
    override fun close() = Unit
}
