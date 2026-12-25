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
    /** Listens only while a button on the watch is held (or until it goes quiet), and answers after that. */
    private val button: Boolean,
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
    private var protocol = "live"
    private var greeting = ""
    private var greeted = false
    private var releaseId: String? = null

    private val utterance = StringBuilder() // what the user has said since the voice last spoke
    private val unasked = StringBuilder() // what the user said since the last question went to Hermes
    private val recent = StringBuilder()  // the last few minutes, so Hermes understands "that one"
    private var speaker = ""
    private val app = context.applicationContext as GlassesApp
    private val answers = Answers(app, aloud = true, { recent.toString() }, ::endThen)
    private val asking = Mutex() // one question at a time, in order
    private var working = 0
    private var quietAt = 0L // when the last speech will have finished playing
    private var goodbye: Job? = null
    private var settledAt = -10_000L
    private var settledReply = ""
    private var connecting: Job? = null
    private val connected = CompletableDeferred<Unit>()

    // Button mode, or a button held during a conversation. While [held], the voice is silent and nothing is answered yet.
    private val mic = HeldMic(onQuiet = { release() }).also { it.conversation = !button }
    private var held = false
    private var handed: String? = null
    private var heldAnsweredAt = -10_000L
    private var voice: org.webrtc.AudioTrack? = null
    val listening get() = mic.holding
    val isButton get() = button

    fun start() {
        if (ended.get()) return // hung up before it began
        if (Status.phase.value != Phase.Hearing) Status.phase(Phase.Connecting)
        if (button) scope.launch { recordEarly() }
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
            if (button) settle() else { Status.phase(Phase.Talking); Chime.ready() }
            quietAt = now()
            scope.launch { hangUpWhenQuiet() }
        }
    }

    /** Hands-free calls must end by themselves: nobody is there to press the button. */
    private suspend fun hangUpWhenQuiet() {
        while (!ended.get()) {
            delay(500)
            settle()
            if (held) quietAt = now()
            if (working == 0 && now() - quietAt > QUIET_MS) {
                log("Quiet for a while, so the call ended.")
                end()
            }
        }
    }

    /** Shows what's going on right now: speaking, working or listening. */
    private fun settle() {
        if (ended.get()) return
        if (held) { Status.phase(if (mic.holding) Phase.Hearing else Phase.Thinking); return }
        if (!connected.isCompleted) return
        Status.phase(if (speaker == "Assistant" && quietAt > now()) Phase.Speaking else if (working > 0) Phase.Thinking else Phase.Talking)
    }

    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun connect() {
        hermes.wake()
        audio.start()
        // Opened alongside the call, so the first answer doesn't wait for it. If it fails, the first question tries again.
        scope.launch { runCatching { answers.open() } }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions()
        )
        val adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true)
            .setAudioBufferCallback { buffer, _, _, sampleRate, bytes, at -> mic.pass(buffer, bytes, sampleRate); at }.createAudioDeviceModule()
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
            override fun onAddTrack(r: RtpReceiver, s: Array<out MediaStream>) {
                val track = r.track() as? org.webrtc.AudioTrack ?: return
                scope.launch { voice = track; if (held) track.setVolume(0.0) }
            }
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
            hermes.openVoiceCall(pc.localDescription.description, Briefing.voice(settings, button)).also { a ->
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

    private fun greet() {
        if (button || greeted || greeting.isEmpty() || protocol.isEmpty()) return
        greeted = true
        say(null, greeting)
    }

    private fun handle(e: Wire.Event) {
        when (e) {
            is Wire.Event.UserSaid -> {
                if (speaker != "User" && !held) utterance.clear()
                utterance.append(e.text)
                unasked.append(e.text)
                note("User", e.text)
                Status.heard(Who.You, e.text)
                quietAt = now()
                settle()
                if (!button && !held) listenForGoodbye()
            }
            is Wire.Event.VoiceSaid -> if (!held) { // while listening it is silent, whatever it says
                note("Assistant", e.text)
                Status.heard(Who.Hermes, e.text)
                // The words arrive before they're spoken, at roughly 14 letters a second.
                quietAt = maxOf(now(), quietAt) + e.text.length * 70L
                settle()
            }
            is Wire.Event.Delegation -> when {
                held -> handed = e.id
                // Handed over late, after the answer was already given.
                button && now() - heldAnsweredAt < 10_000 -> Wire.quietly(protocol, e.id, "Already answered.", "say_${events.incrementAndGet()}").forEach(::send)
                else -> scope.launch { answer(e.id) }
            }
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
            } else if (answers.jobs.waitingForYes && working == 0) {
                // The voice sometimes answers a bare "yes" itself instead of handing it over.
                val said = utterance.toString().trim()
                val reply = asking.withLock { answers.confirm(said) } ?: return@launch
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
                    answers.confirm(last.ifEmpty { question }) ?: reply(question, Skills.parse(last.ifEmpty { question }, settings.mode.value))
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

    // ---------- hold to listen ----------

    /** Starts listening. [auto]: until it goes quiet, for when nothing is held. */
    fun hold(auto: Boolean) {
        mic.hold(auto) // at once: the first words shouldn't wait for anything
        scope.launch {
            if (ended.get()) return@launch
            held = true
            handed = null
            utterance.clear()
            unasked.clear()
            goodbye?.cancel()
            voice?.setVolume(0.0)
            quietAt = now()
            if (mic.lineOpen || !button) { settle(); Chime.heard() }
        }
    }

    /** Let go: answer what was heard. */
    fun release() {
        if (!mic.holding) return
        mic.release()
        scope.launch { if (held && !ended.get()) finish() }
    }

    /** The line takes a few seconds to open. Until then the sound is recorded here, so nothing said meanwhile is lost. */
    @android.annotation.SuppressLint("MissingPermission") // the service only starts once the microphone is allowed
    private suspend fun recordEarly() {
        audio.start()
        val manager = context.getSystemService(AudioManager::class.java)
        if (findGlasses(manager.availableCommunicationDevices) != null) delay(1_200) // Bluetooth brings the glasses' microphone up
        if (mic.lineOpen || ended.get()) return
        withContext(Dispatchers.IO) {
            val rate = manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48_000
            val format = android.media.AudioFormat.ENCODING_PCM_16BIT
            val mono = android.media.AudioFormat.CHANNEL_IN_MONO
            val size = maxOf(android.media.AudioRecord.getMinBufferSize(rate, mono, format), rate / 5)
            val r = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, mono, format, size)
            try {
                r.startRecording()
                scope.launch { if (mic.holding) { settle(); Chime.heard() } }
                while (!mic.lineOpen && !ended.get()) {
                    val frame = ShortArray(rate / 100)
                    if (r.read(frame, 0, frame.size) < frame.size) break
                    mic.early(frame, rate)
                }
            } catch (e: IllegalStateException) {
                Diag.log("early microphone: ${e.message}")
            } finally {
                runCatching { r.stop() }
                r.release()
            }
        }
    }

    private suspend fun finish() {
        working++
        try {
            settle()
            connected.await()
            while (!mic.drained) delay(50)
            // The words arrive a little after the sound. Wait for the voice to hand them over, or for them to stop coming.
            var length = -1
            var steady = 0
            var waited = 0
            val patience = if (mic.heard) 4_000 else 1_500
            while (handed == null && waited < patience && !(utterance.isNotBlank() && steady >= 1_200)) {
                delay(100)
                waited += 100
                steady = if (utterance.length == length) steady + 100 else 0
                length = utterance.length
            }
            if (mic.holding) return // pressed again meanwhile: that one counts
            val question = unasked.toString().trim()
            val (sound, rate) = mic.recording()
            val sounds = withContext(Dispatchers.Default) { if (sound.isEmpty()) emptyList() else app.sounds.name(sound, rate) }
            Diag.log("held: ${question.length} letters, ${sound.size / maxOf(rate, 1)} s, sounds ${sounds.joinToString { "${it.first} ${(it.second * 100).toInt()}" }}")
            utterance.clear()
            unasked.clear()
            val reply = if (question.isEmpty() && sounds.isEmpty()) { app.desk.tell("I didn't hear anything."); "" } else asking.withLock {
                try {
                    if (question.isEmpty()) answers.reply("What was that sound?", null, Briefing.sound(sounds))
                    else answers.confirm(question) ?: reply(question, Skills.parse(question, settings.mode.value), Briefing.heard(sounds))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
                    "Sorry, something went wrong with that."
                }
            }
            if (mic.holding) return
            held = false
            heldAnsweredAt = now()
            voice?.setVolume(1.0)
            val to = handed
            handed = null
            if (reply.isNotEmpty()) say(to, reply) else if (to != null) Wire.quietly(protocol, to, "Nothing was heard.", "say_${events.incrementAndGet()}").forEach(::send)
            quietAt = now() + reply.length * 70L
            speaker = "Assistant"
            // Nothing to follow up on: give the glasses' microphone back straight away.
            if (reply.isEmpty()) end()
        } finally {
            working--
            settle()
        }
    }

    /** From listening on a button to an ordinary conversation, which the voice has to be told about from the start. */
    fun converse() = end(End(again = true))

    // ---------- answers ----------

    /** Two things only a call can do; everything else is the same wherever it was asked. */
    private suspend fun reply(question: String, skill: Skill?, note: String = ""): String = answers.reply(question, skill, note).also {
        when (skill) {
            Skill.Goodbye -> scope.launch { delay(2_500); end() }
            is Skill.SwitchMode -> scope.launch { delay(3_000); end(End(again = !button)) }
            else -> Unit
        }
    } + if (skill is Skill.SwitchMode) " One moment." else ""

    /** Something was decided on the watch: say how it went. */
    fun tell(text: String) { scope.launch { if (!ended.get()) { say(null, text); quietAt = now() + text.length * 70L } } }

    fun endThen(then: () -> Unit) { scope.launch { delay(4_500); end(End(then = then)) } }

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
                answers.close()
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
    fun voice(settings: Settings, button: Boolean = false): String = listOf(
        "Your name is Kish. Call yourself Kish, never Hermes." +
            (settings.name.value.takeIf { it.isNotEmpty() }?.let { " The user's name is $it." } ?: ""),
        "The user is wearing smart glasses with a camera and talks to you hands-free. You can see through the glasses: when they ask about " +
            "something in front of them, hand it to Hermes like any other request. Never say you can't see.",
        "These are requests too, always hand them over: timers, music, directions, calls, texts, bookings, naming a song, watching for something, " +
            "where they left things, the TV, the laptop or a screen, and changing mode ('cooking mode', 'chess mode').",
        "When Hermes's answer ends by asking for a yes or a choice, hand over whatever the user says next, even a single word. Never say something was sent or done unless Hermes said so.",
        "Keep everything short. When the user says goodbye, answer with one word.",
        settings.language.value.voice, settings.mode.value.briefing,
        if (button) "BUTTON MODE. The user presses a button when you should listen: to them, to someone else speaking, or to a sound. Never answer on " +
            "your own and never comment on what you hear. Hand over everything you hear, whoever said it, and say only what Hermes gives you." else "",
    ).filter { it.isNotEmpty() }.joinToString("\n")

    /** For Hermes, with words heard while the listen button was held. */
    fun heard(sounds: List<Pair<String, Float>>): String = "\n\n[Heard through the glasses while the user held the listen button. It may be the user asking " +
        "you, or someone else talking to them. If there's a question, answer it. If someone is telling or asking the user something, say in one or two short " +
        "sentences what they mean, translated if it isn't in the user's language, and suggest a reply if that helps.${if (sounds.isEmpty()) "" else " Also heard: ${list(sounds)}."}]"

    /** For Hermes, when there were no words, only sounds. */
    fun sound(sounds: List<Pair<String, Float>>): String = "\n\n[No words were heard. The phone's sound recogniser noticed: ${list(sounds)}. In one or two short " +
        "sentences, say what it probably was and, only if it matters, what to do. If it was music, say they can ask \"what song is this\".]"

    private fun list(sounds: List<Pair<String, Float>>) = sounds.joinToString(", ") { "${it.first} (${(it.second * 100).toInt()}% sure)" }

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
