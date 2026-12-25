package app.hermesglasses

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One GPT-Live voice call. The voice listens and speaks by itself; whenever it needs a real answer it
 * hands the question over (a "delegation"), this class asks Hermes, and the voice reads the answer out.
 */
class LiveCall(
    private val context: Context,
    private val hermes: HermesClient,
    private val settings: Settings,
    private val tv: TvRemote,
    private val onEnded: (End) -> Unit,
) {
    /** Why the call is over. [again]: open a new one straight away (the mode changed). [problem]: what to tell the user. */
    data class End(val again: Boolean = false, val problem: String? = null, val then: (() -> Unit)? = null)

    private val log: (String) -> Unit = Status::log
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) +
        CoroutineExceptionHandler { _, e -> Diag.log("call: $e") })
    private val ended = AtomicBoolean(false)
    private val events = AtomicInteger()
    private val audio = AudioRoute(context, log)

    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var channel: DataChannel? = null
    private var module: JavaAudioDeviceModule? = null
    private var chat: HermesChat? = null
    private var protocol = "live"
    private var greeting = ""
    private var greeted = false
    private var releaseId: String? = null

    private val utterance = StringBuilder() // what the user has said since the voice last spoke
    private val unasked = StringBuilder() // what the user said since the last question went to Hermes
    private val recent = StringBuilder()  // the last few minutes, so Hermes understands "that one"
    private var speaker = ""
    private val jobs = Jobs(context.applicationContext as GlassesApp, ::ask) { then -> scope.launch { delay(4_500); end(End(then = then)) } }
    private val asking = Mutex() // one question at a time, in order
    private var working = 0
    private var quietAt = 0L // when the last speech will have finished playing
    private var goodbye: Job? = null
    private var settledAt = -10_000L
    private var settledReply = ""
    private var connecting: Job? = null
    private val connected = CompletableDeferred<Unit>()

    fun start() {
        if (ended.get()) return // hung up before it began
        Status.phase(Phase.Connecting)
        connecting = scope.launch {
            try {
                connect()
                withTimeoutOrNull(CONNECT_MS) { connected.await() } ?: throw HermesError("The voice line didn't connect. Check your internet.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = e.message ?: e.javaClass.simpleName
                log("Couldn't start the call: $why")
                end(End(problem = why))
                return@launch
            }
            Status.phase(Phase.Talking)
            Chime.ready()
            quietAt = now()
            scope.launch { hangUpWhenQuiet() }
        }
    }

    /** Hands-free calls must end by themselves: nobody is there to press the button. */
    private suspend fun hangUpWhenQuiet() {
        while (!ended.get()) {
            delay(500)
            settle()
            if (working == 0 && now() - quietAt > QUIET_MS) {
                log("Quiet for a while, so the call ended.")
                end()
            }
        }
    }

    /** Shows what's going on right now: speaking, working or listening. */
    private fun settle() {
        if (ended.get() || !connected.isCompleted) return
        Status.phase(if (speaker == "Assistant" && quietAt > now()) Phase.Speaking else if (working > 0) Phase.Thinking else Phase.Talking)
    }

    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun connect() {
        hermes.wake()
        audio.start()
        // Opened alongside the call, so the first answer doesn't wait for it. If it fails, the first question tries again.
        scope.launch { runCatching { chat = openChat() } }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions()
        )
        val adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true).createAudioDeviceModule()
        module = adm
        val f = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
        factory = f

        val gathered = CompletableDeferred<Unit>()
        val config = PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val pc = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(Unit)
            }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                when (s) {
                    PeerConnection.PeerConnectionState.CONNECTED -> connected.complete(Unit)
                    PeerConnection.PeerConnectionState.FAILED -> { log("The call dropped."); end(End(problem = "The call dropped.")) }
                    else -> Unit
                }
            }
            override fun onSignalingChange(s: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceCandidate(c: IceCandidate) = Unit
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) = Unit
            override fun onAddStream(s: MediaStream) = Unit
            override fun onRemoveStream(s: MediaStream) = Unit
            override fun onDataChannel(c: DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(r: RtpReceiver, s: Array<out MediaStream>) = Unit
        }) ?: throw HermesError("This phone couldn't open a call.")
        peer = pc

        val mic = f.createAudioTrack("mic", f.createAudioSource(MediaConstraints()))
        pc.addTrack(mic, listOf("mic"))
        // Before the offer, so the message channel is part of what both sides agree on.
        val dc = pc.createDataChannel("oai-events", DataChannel.Init())
        channel = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) = Unit
            override fun onStateChange() {
                if (dc.state() == DataChannel.State.OPEN) scope.launch { greet() }
            }
            override fun onMessage(b: DataChannel.Buffer) {
                val bytes = ByteArray(b.data.remaining()).also { b.data.get(it) }
                val event = Wire.decode(String(bytes, Charsets.UTF_8))
                scope.launch { handle(event) }
            }
        })

        val offer = CompletableDeferred<SessionDescription>()
        pc.createOffer(observer(created = { offer.complete(it) }, failed = { offer.completeExceptionally(HermesError(it)) }), MediaConstraints())
        applied { pc.setLocalDescription(it, offer.await()) }
        withTimeoutOrNull(1_500) { gathered.await() }

        // Finished even if the user hangs up now: only the answer says which call to release.
        val answer = withContext(NonCancellable) {
            hermes.openVoiceCall(pc.localDescription.description, Briefing.voice(settings)).also { a ->
                releaseId = a.optString("release_id").takeIf { it.isNotEmpty() && it != "null" }
            }
        }
        protocol = answer.optString("protocol", "live")
        greeting = answer.optString("greeting").trim().replace("Hermes", "Kish")
        if (answer.optJSONObject("auth_fallback") != null) {
            log("ChatGPT voice wasn't available, so Hermes used another account. Check Hermes's voice settings.")
        }
        val sdp = answer.optJSONObject("transport")?.optString("sdp").orEmpty()
        if (sdp.isEmpty()) throw HermesError("Hermes didn't open a voice call.")
        applied { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, sdp)) }
    }

    /** A chat is never left open if the call ended while it was being opened. */
    private suspend fun openChat(): HermesChat {
        val c = hermes.openChat(settings.model.value)
        if (ended.get()) { c.close(); throw CancellationException("The call has ended") }
        return c
    }

    private fun greet() {
        if (greeted || greeting.isEmpty() || protocol.isEmpty()) return
        greeted = true
        say(null, greeting)
    }

    private fun handle(e: Wire.Event) {
        when (e) {
            is Wire.Event.UserSaid -> {
                if (speaker != "User") utterance.clear()
                utterance.append(e.text)
                unasked.append(e.text)
                note("User", e.text)
                Status.heard(Who.You, e.text)
                quietAt = now()
                settle()
                listenForGoodbye()
            }
            is Wire.Event.VoiceSaid -> {
                note("Assistant", e.text)
                Status.heard(Who.Hermes, e.text)
                // The words arrive before they're spoken, at roughly 14 letters a second.
                quietAt = maxOf(now(), quietAt) + e.text.length * 70L
                settle()
            }
            is Wire.Event.Delegation -> scope.launch { answer(e.id) }
            is Wire.Event.Error -> if (e.code != "context_injection_incomplete") log("Voice: ${e.message.ifEmpty { e.code }}")
            is Wire.Event.Closed -> { log("Call ended (${e.reason})."); end(End(problem = if (connected.isCompleted) null else "The voice closed the call.")) }
            Wire.Event.Started -> greet()
            Wire.Event.Ignored -> Unit
        }
    }

    /** The voice answers a goodbye itself and hands nothing over, so it's caught here, once the user has stopped talking. */
    private fun listenForGoodbye() {
        goodbye?.cancel()
        goodbye = scope.launch {
            delay(1_500)
            if (Skills.parse(utterance.toString(), settings.mode.value) == Skill.Goodbye) {
                delay(2_500) // room for the voice's own goodbye
                end()
            } else if (jobs.waitingForYes && working == 0) {
                // The voice sometimes answers a bare "yes" itself instead of handing it over.
                val said = utterance.toString().trim()
                val reply = asking.withLock { jobs.reply(said) } ?: return@launch
                utterance.clear()
                unasked.clear()
                settledAt = now()
                settledReply = reply
                say(null, reply)
            }
        }
    }

    private suspend fun answer(delegation: String) {
        working++
        try {
            delay(700) // the words can arrive just after the hand-over
            val last = utterance.toString().trim()
            val question = unasked.toString().trim()
            utterance.clear()
            unasked.clear()
            if (question.isEmpty() && now() - settledAt < 8_000) {
                say(delegation, settledReply) // the "yes" was dealt with a moment ago
                return
            }
            if (question.isEmpty()) {
                say(delegation, "Sorry, I missed that. Could you say it again?")
                return
            }
            settle()
            val began = now()
            val reply = asking.withLock {
                try {
                    jobs.reply(last.ifEmpty { question }) ?: reply(question, Skills.parse(last.ifEmpty { question }, settings.mode.value))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
                    "Sorry, something went wrong with that."
                }
            }
            Diag.log("answered in ${now() - began} ms")
            if (reply.isNotEmpty()) say(delegation, reply)
            quietAt = now() + reply.length * 70L
        } finally {
            working--
            settle()
        }
    }

    /** What to say: the phone handles its own jobs, Hermes answers the rest. */
    private suspend fun reply(question: String, skill: Skill?): String = when (skill) {
        Skill.Goodbye -> { scope.launch { delay(2_500); end() }; "Bye!" }
        is Skill.SwitchMode -> {
            settings.setMode(skill.mode)
            log("Mode: ${skill.mode.label}")
            scope.launch { delay(3_000); end(End(again = true)) }
            "${skill.mode.label} mode. One moment."
        }
        is Skill.Timer -> { Timers.set(context, skill.seconds); "Timer set for ${Skills.spoken(skill.seconds)}." }
        Skill.CancelTimers -> if (Timers.cancelAll(context) > 0) "Timers cancelled." else "There are no timers running."
        is Skill.Play -> PhoneActions(context).play(skill.what) ?: "Here's ${skill.what}."
        is Skill.Navigate -> PhoneActions(context).navigate(skill.place) ?: "Opening directions to ${skill.place}."
        is Skill.Tv -> TvActions(tv, settings).run(skill)
        null -> jobs.spoken(ask(question, null))
        else -> try {
            if (skill == Skill.Look) look(question) else jobs.run(skill, question)
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) "The glasses' camera took too long. Try again in a moment." else throw e
        } catch (e: CameraException) {
            log("Camera: ${e.message}")
            "I couldn't take a photo. ${e.message}"
        }
    }

    /** What was seen is noted on the phone, so it can be asked about later. */
    private suspend fun look(question: String): String {
        val answer = ask(question, GlassesCamera.takePhoto())
        if (settings.mode.value !in listOf(Mode.Games, Mode.Translator)) (context.applicationContext as GlassesApp).sightings.add("Looked (\"${question.take(120)}\"): $answer")
        return answer
    }

    private suspend fun ask(question: String, photo: ByteArray?): String {
        val text = Briefing.question(settings, question, photo != null)
        repeat(2) { attempt ->
            try {
                val open = chat?.takeIf { !it.closed } ?: openChat().also { chat = it }
                return open.ask(text, recent.toString(), photo)
            } catch (e: TimeoutCancellationException) {
                return "Sorry, that took too long. Please try again."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Hermes: ${e.message ?: e.javaClass.simpleName}")
                // A dropped line gets one more go on a new one. Anything else would only fail again.
                if (attempt == 1 || chat?.closed != true) return "Sorry, I couldn't reach Hermes just now."
            }
        }
        return "Sorry, I couldn't reach Hermes just now."
    }

    private fun note(who: String, text: String) {
        if (who != speaker) {
            recent.append(if (recent.isEmpty()) "" else "\n").append(who).append(": ")
            speaker = who
        }
        recent.append(text)
        if (recent.length > 8_000) recent.delete(0, recent.length - 6_000)
    }

    private fun say(delegation: String?, text: String) =
        Wire.say(protocol, delegation, text, "say_${events.incrementAndGet()}").forEach(::send)

    private fun send(text: String) {
        val dc = channel ?: return
        if (dc.state() == DataChannel.State.OPEN) dc.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false))
    }

    fun hangUp() = end()

    private fun end(how: End = End()) {
        if (!ended.compareAndSet(false, true)) return
        Status.phase(Phase.Ending)
        scope.launch {
            withContext(NonCancellable) {
                connecting?.cancelAndJoin() // nothing may still be building the call while it's taken apart
                runCatching { send(Wire.close()) }
                delay(200)
                chat?.close()
                // The channel belongs to the call: closing the call first would leave it dangling.
                runCatching { channel?.unregisterObserver(); channel?.dispose() }
                runCatching { peer?.dispose() }
                runCatching { factory?.dispose() }
                runCatching { module?.release() }
                audio.stop()
                releaseId?.let { runCatching { hermes.releaseVoiceCall(it) } }
                onEnded(how)
            }
            scope.cancel()
        }
    }

    private companion object {
        const val CONNECT_MS = 20_000L
        const val QUIET_MS = 25_000L
    }

    /** Waits for a set-description call to finish. */
    private suspend fun applied(run: suspend (SdpObserver) -> Unit) {
        val done = CompletableDeferred<Unit>()
        run(observer(set = { done.complete(Unit) }, failed = { done.completeExceptionally(HermesError(it)) }))
        done.await()
    }

    private fun observer(created: (SessionDescription) -> Unit = {}, set: () -> Unit = {}, failed: (String) -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) = created(d)
        override fun onSetSuccess() = set()
        override fun onCreateFailure(e: String?) = failed("Call setup failed: $e")
        override fun onSetFailure(e: String?) = failed("Call setup failed: $e")
    }
}

/** What the voice and Hermes are told besides the user's words. */
object Briefing {
    /** For the voice, once, when a call starts. */
    fun voice(settings: Settings): String = listOf(
        "Your name is Kish. Call yourself Kish, never Hermes." +
            (settings.name.value.takeIf { it.isNotEmpty() }?.let { " The user's name is $it." } ?: ""),
        "The user is wearing smart glasses with a camera and talks to you hands-free. You can see through the glasses: when they ask about " +
            "something in front of them, hand it to Hermes like any other request. Never say you can't see.",
        "These are requests too, always hand them over: timers, music, directions, calls, texts, bookings, naming a song, watching for something, " +
            "where they left things, the TV, the laptop or a screen, and changing mode ('cooking mode', 'chess mode').",
        "When Hermes's answer ends by asking for a yes or a choice, hand over whatever the user says next, even a single word. Never say something was sent or done unless Hermes said so.",
        "Keep everything short. When the user says goodbye, answer with one word.",
        settings.language.value.voice, settings.mode.value.briefing,
    ).filter { it.isNotEmpty() }.joinToString("\n")

    /** For Hermes, around each question. */
    fun question(settings: Settings, said: String, photo: Boolean): String = buildString {
        append("[From the user's smart glasses app, where you are called Kish. Local time: ")
        append(ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, h:mm a VV", Locale.ENGLISH))).append(". ")
        append(settings.language.value.hermes).append(' ')
        if (photo) append("The attached photo is what the user sees right now. Describe only what is really there; say so if it's unclear. ")
        append(settings.mode.value.briefing).append("]\n\n").append(said)
    }
}

/** The connected glasses (or another Bluetooth headset) that can carry a conversation, Meta glasses first. */
fun findGlasses(devices: List<AudioDeviceInfo>): AudioDeviceInfo? {
    val headsets = devices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
    return headsets.firstOrNull { d -> listOf("meta", "ray-ban", "rb ").any { d.productName.toString().lowercase().contains(it) } }
        ?: headsets.firstOrNull()
}

/** Puts the call on the glasses (or another Bluetooth headset) when connected, else on the loudspeaker. */
class AudioRoute(context: Context, private val log: (String) -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    @Volatile private var active = false
    /** The glasses can't open their camera while the call holds the Bluetooth link. */
    @Volatile private var paused = false
    private var lastShown = -1
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = choose()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = choose()
    }

    fun start() {
        if (active) return
        active = true
        // Whoever holds the glasses' microphone, a call or the wake phrase, has to let go of it for a photo.
        GlassesCamera.pauseCallAudio = ::pauseForCamera
        GlassesCamera.resumeCallAudio = ::resumeAfterCamera
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        choose()
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun pauseForCamera() {
        if (!active) return
        paused = true
        am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL // in call mode, Android would keep or reopen the glasses' microphone link
    }

    fun resumeAfterCamera() {
        paused = false
        if (!active) return
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        choose()
    }

    fun stop() {
        if (!active) return // stopping twice would take the sound from whoever has it now
        active = false
        paused = false
        GlassesCamera.pauseCallAudio = null
        GlassesCamera.resumeCallAudio = null
        am.unregisterAudioDeviceCallback(callback)
        am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
    }

    private fun choose() {
        if (!active || paused) return
        val devices = am.availableCommunicationDevices
        val glasses = findGlasses(devices)
        val target = glasses ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
        if (am.communicationDevice?.id == target.id) return
        val moved = target.id != lastShown
        lastShown = target.id
        am.setCommunicationDevice(target)
        if (moved) log(if (glasses != null) "Sound: ${glasses.productName}" else "Sound: phone speaker (no glasses connected)")
    }
}
