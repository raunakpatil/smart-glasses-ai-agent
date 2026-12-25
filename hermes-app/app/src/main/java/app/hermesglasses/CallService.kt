package app.hermesglasses

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Waits for the wake phrase, holds the call, then goes back to waiting, all with the screen off. Android only lets the
 * microphone start while the app is open, so this stays running between calls instead of starting again for each one.
 */
class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as GlassesApp
    private var call: LiveCall? = null
    private var ear: WakeWord? = null
    private var waiting: Job? = null
    private var route: AudioRoute? = null
    private var voice: PhoneVoice? = null
    private var awake: PowerManager.WakeLock? = null
    private var handsFree = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        voice = PhoneVoice(this)
        getSystemService(AudioManager::class.java).addOnModeChangedListener(mainExecutor, modeListener)
        app.watcher.onDone = { scope.launch { if (Status.phase.value == Phase.Watching) rest() else keepAwake(Status.phase.value) } }
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hermesglasses:listening").apply { setReferenceCounted(false) }
        // Glasses put away or put on, heat and battery decide whether listening is worth its power.
        combine(app.glasses.name.map { it != null }, app.energy.rest, app.settings.ear) { _, _, _ -> restReason() }.distinctUntilChanged().drop(1).onEach {
            delay(2_000) // Bluetooth drops out for a moment now and then
            if (call == null && !onPhone && app.settings.wake.value && restReason() != app.resting.value) listen()
        }.launchIn(scope)
        Status.phase.onEach { keepAwake(it); if (it != Phase.Off) getSystemService(NotificationManager::class.java).notify(ID, notification(it)) }.launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            TALK, LISTEN -> {
                try {
                    startForeground(ID, notification(Status.phase.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } catch (e: Exception) { // Android refuses the microphone unless the app is on screen
                    Status.log("Open the app once so it can use the microphone.")
                    off()
                    return START_NOT_STICKY
                }
                if (intent.action == TALK) talk(byVoice = false) else if (call == null) listen()
            }
            WATCH -> try {
                startForeground(ID, notification(Status.phase.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                app.watcher.journal()
                if (call == null && ear == null) rest()
            } catch (e: Exception) { off() }
            // Also when hands-free or the watch's button was switched off: whatever is still wanted decides what happens next.
            READY -> try {
                startForeground(ID, notification(Status.phase.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                if (call == null) { val before = waiting; waiting = scope.launch { before?.cancel(); before?.join(); stopEar(); rest() } }
            } catch (e: Exception) { off() }
            HANG_UP -> if (call != null) call?.hangUp() else off()
            else -> off()
        }
        return START_NOT_STICKY
    }

    /** Waits for the wake phrase. */
    private fun listen(afterMs: Long = 0) {
        val before = waiting
        waiting = scope.launch {
            before?.cancel()
            before?.join()
            stopEar()
            Status.phase(Phase.Preparing)
            delay(afterMs)
            if (onPhone) return@launch // picks up again when the phone call ends
            val reason = restReason()
            app.resting.value = reason
            if (reason != null) {
                Diag.log("resting: $reason")
                Status.phase(Phase.Resting)
                return@launch
            }
            val onGlasses = app.settings.ear.value == Ear.Glasses
            if (onGlasses) {
                route = AudioRoute(this@CallService, Status::log).also { it.start() }
                delay(1_200) // Bluetooth needs a moment to bring the glasses' microphone up
            }
            val phrase = app.settings.phrase.value
            ear = WakeWord(applicationContext, phrase,
                if (onGlasses) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                onReady = { Status.phase(Phase.Waiting) },
                onWake = { scope.launch { if (call == null) { Chime.heard(); talk(byVoice = true) } } },
                onError = { why ->
                    Diag.log("wake word: $why")
                    scope.launch { if (call == null && app.settings.wake.value) listen(afterMs = 5_000) }
                }).also { it.start() }
        }
    }

    private fun restReason(): Rest? = app.energy.rest.value
        ?: Rest.NoGlasses.takeIf { app.settings.ear.value == Ear.Glasses && app.glasses.name.value == null }

    /** The processor may only be kept awake while there is something to hear, say or look for. */
    private fun keepAwake(phase: Phase) {
        val needed = phase !in listOf(Phase.Off, Phase.Ready, Phase.Resting) || app.watcher.active
        awake?.let { if (needed && !it.isHeld) it.acquire() else if (!needed && it.isHeld) it.release() }
    }

    private suspend fun stopEar() {
        val old = ear
        ear = null
        withContext(Dispatchers.IO) { old?.stop() }
        route?.stop()
        route = null
    }

    /** [hold]: listen on a button instead of having a conversation; true to stop when it goes quiet. */
    private fun talk(byVoice: Boolean, hold: Boolean? = null) {
        if (call != null) return
        handsFree = byVoice
        val c = LiveCall(this, app.hermes, app.settings, button = hold != null, onEnded = { end -> scope.launch { ended(end) } })
        call = c
        if (hold != null) c.hold(auto = hold)
        val before = waiting
        waiting = scope.launch {
            before?.cancel()
            before?.join()
            stopEar() // the call needs the microphone
            c.start()
            if (byVoice) launch { sayIfSlow(c) }
        }
    }

    /** Hermes Cloud can take a minute to wake up. Say so once, rather than leave the user in silence. */
    private suspend fun sayIfSlow(c: LiveCall) {
        delay(9_000)
        if (call === c && Status.phase.value == Phase.Connecting) voice?.say("Hermes is waking up. This can take a minute.")
    }

    private fun ended(end: LiveCall.End) {
        call = null
        if (end.problem != null && handsFree) voice?.say("Sorry. ${end.problem}")
        when {
            end.again -> talk(handsFree)
            end.then != null -> { end.then.invoke(); rest(afterMs = 6_000) }
            else -> rest(afterMs = if (end.problem != null) 4_000 else 500)
        }
    }

    /** Between calls: listen, just keep watching, stay ready for the watch, or close. */
    private fun rest(afterMs: Long = 0) = when {
        app.settings.wake.value -> listen(afterMs)
        app.watcher.active -> Status.phase(Phase.Watching)
        app.desk.wanted -> Status.phase(Phase.Ready)
        else -> off()
    }

    /** A phone call needs the glasses' microphone more than the wake phrase does. */
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        val busy = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
        if (busy && !onPhone) {
            onPhone = true
            if (call == null) { waiting?.cancel(); waiting = scope.launch { stopEar(); Status.phase(Phase.Preparing) } }
        } else if (!busy && onPhone) {
            onPhone = false
            if (call == null) rest(afterMs = 1_500)
        }
    }
    private var onPhone = false

    private fun off() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = null
        getSystemService(AudioManager::class.java).removeOnModeChangedListener(modeListener)
        app.watcher.onDone = null
        app.watcher.stop()
        waiting?.cancel()
        call?.hangUp()
        val old = ear
        ear = null
        Thread { old?.stop() }.start()
        route?.stop()
        voice?.close()
        scope.cancel()
        awake?.let { if (it.isHeld) it.release() }
        app.resting.value = null
        Status.phase(Phase.Off)
        super.onDestroy()
    }

    private fun notification(phase: Phase): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Listening and calls", NotificationManager.IMPORTANCE_LOW))
        val inCall = phase.inCall
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(label: String, name: String) = Notification.Action.Builder(null, label, PendingIntent.getService(this, name.hashCode(),
            Intent(this, CallService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)).build()
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentIntent(open).setOngoing(true)
            .setContentTitle(if (inCall) "Talking to Kish" else if (phase == Phase.Watching) "Watching for you" else if (phase == Phase.Resting) "Hands-free is resting" else if (phase == Phase.Ready) "Ready for your watch" else "Say \"${app.settings.phrase.value.label}\"")
            .setContentText(if (inCall) "The microphone is on" else app.watcher.doing.value?.let { if (it == Watcher.JOURNAL) "Remembering what you see" else "Watching: $it" } ?: app.resting.value?.takeIf { phase == Phase.Resting }?.label ?: if (phase == Phase.Ready) "Not listening. Press talk on the watch to start" else "Listening on this phone only")
            .addAction(if (inCall) action("Hang up", HANG_UP) else action("Talk", TALK))
            .addAction(action("Turn off", OFF)).build()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "call"
        private const val TALK = "app.hermesglasses.TALK"
        private const val LISTEN = "app.hermesglasses.LISTEN"
        private const val HANG_UP = "app.hermesglasses.HANG_UP"
        private const val OFF = "app.hermesglasses.OFF"
        private const val WATCH = "app.hermesglasses.WATCH"
        private const val READY = "app.hermesglasses.READY"
        private var running: CallService? = null
        val isRunning get() = running != null

        /** From the watch: starts talking if the app is already running. Android doesn't let it start by itself. Null when it worked. */
        fun talkFromWatch(): String? {
            val s = running ?: return "Open Kish on your phone once. After that this button works."
            if (s.onPhone) return "You're on a phone call."
            if (s.call?.isButton == true) s.call?.converse() else s.talk(byVoice = true)
            return null
        }
        /** From the watch: listens until [releaseFromWatch], or with [auto] until it goes quiet. Null when it worked. */
        fun holdFromWatch(auto: Boolean): String? {
            val s = running ?: return "Open Kish on your phone once. After that this works."
            if (s.onPhone) return "You're on a phone call."
            s.call?.hold(auto) ?: s.talk(byVoice = true, hold = auto)
            return null
        }
        fun releaseFromWatch() { running?.call?.release() }
        val inCall get() = running?.call != null
        val isButton get() = running?.call?.isButton == true
        val listening get() = running?.call?.listening == true
        fun stopFromWatch() { running?.call?.hangUp() }
        /** Says it in the call that's going on, if there is one. */
        fun tell(text: String) { running?.call?.tell(text) }
        /** Ends the call that's going on, if any, and then does something. */
        fun endThen(then: () -> Unit) {
            running?.call?.let { return it.endThen(then) }
            then()
            running?.keepAwake(Status.phase.value) // it may have started watching for something
        }
        /** Stays running without listening, or closes if nothing needs it. */
        fun ready(c: Context) { c.startForegroundService(intent(c, READY)) }
        fun remember(c: Context) { c.startForegroundService(intent(c, WATCH)) }
        private fun intent(c: Context, action: String) = Intent(c, CallService::class.java).setAction(action)
        fun talk(c: Context) { c.startForegroundService(intent(c, TALK)) }
        fun listen(c: Context) { c.startForegroundService(intent(c, LISTEN)) }
        fun hangUp(c: Context) { runCatching { c.startService(intent(c, HANG_UP)) } }
        fun off(c: Context) { c.stopService(Intent(c, CallService::class.java)) }
    }
}
