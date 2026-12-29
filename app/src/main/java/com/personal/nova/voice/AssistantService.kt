package com.personal.nova.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.personal.nova.NovaApp
import com.personal.nova.R
import com.personal.nova.core.AssistantState
import com.personal.nova.core.AssistantState.Phase
import com.personal.nova.core.Store
import com.personal.nova.phone.Access
import com.personal.nova.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps Nova listening in the background, with the app closed and the screen off. */
class AssistantService : Service(), SpeechEngine.Events {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as NovaApp
    private val assistant get() = app.assistant
    private var engine: SpeechEngine? = null
    private var loading = false
    private var listenWhenLoaded = false
    private var paused = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        scope.launch { AssistantState.phase.collect { if (it != Phase.OFF) notifyNow(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIFICATION, notification(AssistantState.phase.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Android refuses the microphone to apps started from the background without the assistant role.
            Log.w(TAG, "Couldn't start listening", e)
            askToReopen(this)
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            STOP -> { shutDown(); return START_NOT_STICKY }
            LISTEN -> if (engine != null) listenNow() else { listenWhenLoaded = true; load() }
            RELOAD -> { closeEngine(); load() }
            else -> if (engine == null) load()
        }
        return START_STICKY
    }

    /** Closing waits for the listening thread, so it must not hold up the app. */
    private fun closeEngine() {
        val ears = engine ?: return
        engine = null
        Thread { ears.close() }.start()
    }

    private fun load() {
        if (loading) return
        loading = true
        AssistantState.phase.value = Phase.LOADING
        AssistantState.problem.value = null
        scope.launch {
            try {
                val model = withContext(Dispatchers.IO) { models ?: SpeechModels(this@AssistantService).also { models = it } }
                if (!assistant.speaker.prepare()) {
                    AssistantState.problem.value = "No offline English voice is installed, so I may be silent. Add one in your phone's text-to-speech settings."
                }
                engine = SpeechEngine(model, app.store.wakePhrase, this@AssistantService).also { it.start() }
                AssistantState.phase.value = Phase.WAITING
                // Looking these up can be slow, and it works without them.
                scope.launch(Dispatchers.IO) { runCatching { model.expect(assistant.names()) }.onFailure { Log.w(TAG, "No hints", it) } }
                Log.i(TAG, "Listening for \"${app.store.wakePhrase}\"")
                if (listenWhenLoaded) listenNow()
                listenWhenLoaded = false
                // Separate, because it runs for as long as this engine does.
                scope.launch { watchForInterruptions() }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't load", e)
                AssistantState.problem.value = "I couldn't load the speech model. Check that your phone has free space."
                AssistantState.phase.value = Phase.OFF
                stopSelf()
            } finally {
                loading = false
            }
        }
    }

    /** Gives up the microphone during phone and video calls, and with the screen off if the user prefers that. */
    private suspend fun watchForInterruptions() {
        val audio = getSystemService(AudioManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        val mine = engine
        paused = false
        while (scope.isActive && engine === mine) {
            val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
            val pause = inCall || (app.store.pauseWhenScreenOff && !power.isInteractive)
            if (pause != paused) {
                paused = pause
                engine?.suspendMicrophone(pause)
                if (pause) AssistantState.phase.value = Phase.PAUSED else backToWaiting()
            }
            delay(1_000)
        }
    }

    private fun listenNow() {
        assistant.speaker.stop()
        assistant.brain.reset()
        AssistantState.hearing.value = ""
        AssistantState.phase.value = Phase.LISTENING
        engine?.listen(SpeechEngine.Listening.COMMAND)
    }

    // These arrive on the listening thread.

    override fun onWake() { scope.launch {
        assistant.brain.reset()
        AssistantState.hearing.value = ""
        AssistantState.phase.value = Phase.LISTENING
        getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
    } }

    override fun onReady(called: Boolean) { scope.launch {
        if (!called) { assistant.speaker.cue(); return@launch }
        // Only the wake phrase was said, so answer it, then listen. Muted meanwhile, or Nova would hear itself.
        engine?.mute()
        Log.i(TAG, "Answering the wake phrase")
        assistant.speaker.say("Yes?")
        Log.i(TAG, "Answered")
        if (AssistantState.phase.value == Phase.LISTENING) engine?.listen(SpeechEngine.Listening.COMMAND, cue = false)
    } }

    override fun onPartial(text: String) { AssistantState.hearing.value = text }

    override fun onHeard(text: String) { scope.launch {
        Log.i(TAG, "Heard ${text.split(" ").size} words")
        AssistantState.hearing.value = ""
        val reply = assistant.respond(text)
        when {
            reply.stopListening -> { app.store.listening = false; shutDown() }
            reply.expectsAnswer -> {
                AssistantState.phase.value = Phase.LISTENING
                engine?.listen(if (assistant.brain.awaitingYesNo) SpeechEngine.Listening.YES_NO else SpeechEngine.Listening.DICTATION)
            }
            else -> backToWaiting()
        }
    } }

    override fun onSilence() { scope.launch {
        assistant.brain.reset()
        AssistantState.hearing.value = ""
        backToWaiting()
    } }

    override fun onMicrophoneProblem(message: String) { AssistantState.problem.value = message }

    private fun backToWaiting() {
        AssistantState.phase.value = if (paused) Phase.PAUSED else Phase.WAITING
        engine?.waitForWake()
    }

    private fun say(text: String) { scope.launch {
        engine?.mute()
        assistant.announce(text)
        backToWaiting()
    } }

    private fun shutDown() {
        AssistantState.phase.value = Phase.OFF
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        closeEngine()
        scope.cancel()
        AssistantState.phase.value = Phase.OFF
        super.onDestroy()
    }

    private fun notifyNow(phase: Phase) = getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(phase))

    private fun notification(phase: Phase): Notification {
        val title = when (phase) {
            Phase.OFF, Phase.LOADING -> "Getting ready…"
            Phase.WAITING -> "Say \"${Store.written(app.store.wakePhrase)}\""
            Phase.LISTENING -> "Listening…"
            Phase.THINKING -> "Working on it…"
            Phase.SPEAKING -> "Speaking"
            Phase.PAUSED -> "Paused"
        }
        fun action(name: String, code: Int) = PendingIntent.getForegroundService(
            this, code, Intent(this, AssistantService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_nova).setContentTitle(title)
            .setContentText(if (app.store.askClaude && app.store.claudeKey.exists) "Questions I can't answer go to Claude." else "Everything stays on this phone.").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior31()
            .addAction(Notification.Action.Builder(null, "Listen now", action(LISTEN, 1)).build())
            .addAction(Notification.Action.Builder(null, "Pause until I reopen", action(STOP, 2)).build()).build()
    }

    private fun Notification.Builder.setForegroundServiceBehavior31() = apply {
        if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }

    companion object {
        const val START = "start"
        const val STOP = "stop"
        const val LISTEN = "listen"
        const val RELOAD = "reload"
        private const val TAG = "NovaService"
        private const val CHANNEL = "listening"
        private const val NOTIFICATION = 1

        /** Loading takes a few seconds, so the model is kept while the app is alive. */
        @Volatile private var models: SpeechModels? = null
        @Volatile private var instance: AssistantService? = null

        val running get() = instance != null

        fun send(context: Context, action: String) {
            if (!Access.MICROPHONE.granted(context)) return
            context.startForegroundService(Intent(context, AssistantService::class.java).setAction(action))
        }

        /** Used after a restart or an update. Does nothing if the user has switched listening off. */
        fun startIfWanted(context: Context) {
            if (running || !Store(context).listening || !Access.MICROPHONE.granted(context)) return
            val allowed = Build.VERSION.SDK_INT < 34 || Access.ASSISTANT.granted(context) || Access.SCREEN.granted(context)
            if (!allowed) return askToReopen(context)
            runCatching { send(context, START) }.onFailure { Log.w(TAG, "Couldn't start", it); askToReopen(context) }
        }

        fun announce(text: String) { instance?.say(text) }

        /** A typed command. Returns false when the service isn't running to take it. */
        fun type(text: String): Boolean {
            val service = instance ?: return false
            service.engine?.mute()
            service.onHeard(text)
            return true
        }

        private fun askToReopen(context: Context) {
            val open = PendingIntent.getActivity(context, 9, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(NotificationManager::class.java).notify(
                3, Notification.Builder(context, "reminders").setSmallIcon(R.drawable.ic_nova).setContentTitle("Nova isn't listening")
                    .setContentText("Tap to start. Make Nova your default assistant and it will start by itself.")
                    .setContentIntent(open).setAutoCancel(true).build()
            )
        }
    }
}
