package com.personal.nova.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.personal.nova.phone.Reminders

/**
 * Being the phone's default assistant is what lets Nova run hands-free: Android itself starts this after a restart
 * and allows it to use the microphone and open apps from the background.
 */
class NovaInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        AssistantService.startIfWanted(this)
    }
}

class NovaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = object : VoiceInteractionSession(this) {
        override fun onPrepareShow(args: Bundle?, showFlags: Int) { setUiEnabled(false) }

        /** Holding the power button, or swiping from a corner, works like saying the wake phrase. */
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            AssistantService.send(context, AssistantService.LISTEN)
            finish()
        }
    }
}

/** Android insists that an assistant declares a recogniser. Nova uses its own directly, so this one just declines. */
class NovaRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, callback: Callback?) { callback?.error(SpeechRecognizer.ERROR_CLIENT) }
    override fun onCancel(callback: Callback?) = Unit
    override fun onStopListening(callback: Callback?) = Unit
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Reminders.restore(context)
        AssistantService.startIfWanted(context)
    }
}
