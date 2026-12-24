package app.hermesglasses

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One GPT-Live voice call. The voice listens and speaks by itself; whenever it needs a real answer it
 * hands the question over (a "delegation"), this class asks Hermes, and the voice reads the answer out.
 */
class LiveCall(
    private val context: Context,
    private val hermes: HermesClient,
    private val log: (String) -> Unit,
    private val onEnded: () -> Unit,
) {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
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

    private val unasked = StringBuilder() // what the user said since the last question went to Hermes
    private val recent = StringBuilder()  // the last few minutes, so Hermes understands "that one"
    private var speaker = ""

    fun start() {
        scope.launch {
            try {
                connect()
            } catch (e: Exception) {
                log("Couldn't start the call: ${e.message ?: e.javaClass.simpleName}")
                end()
            }
        }
    }

    private suspend fun connect() {
        hermes.wake()
        audio.start()
        log("Starting the call…")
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
                    PeerConnection.PeerConnectionState.CONNECTED -> log("Connected. Talk normally.")
                    PeerConnection.PeerConnectionState.FAILED -> { log("The call dropped."); end() }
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

        val answer = hermes.openVoiceCall(pc.localDescription.description)
        releaseId = answer.optString("release_id").takeIf { it.isNotEmpty() && it != "null" }
        protocol = answer.optString("protocol", "live")
        greeting = answer.optString("greeting").trim()
        if (answer.optJSONObject("auth_fallback") != null) {
            log("ChatGPT voice wasn't available, so Hermes used another account. Check Hermes's voice settings.")
        }
        val sdp = answer.optJSONObject("transport")?.optString("sdp").orEmpty()
        if (sdp.isEmpty()) throw HermesError("Hermes didn't open a voice call.")
        applied { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, sdp)) }
        chat = hermes.openChat()
        log("Hermes is ready (web search only).")
    }

    private fun greet() {
        if (greeted || greeting.isEmpty() || protocol.isEmpty()) return
        greeted = true
        say(null, greeting)
    }

    private fun handle(e: Wire.Event) {
        when (e) {
            is Wire.Event.UserSaid -> { unasked.append(e.text); note("User", e.text) }
            is Wire.Event.VoiceSaid -> note("Assistant", e.text)
            is Wire.Event.Delegation -> scope.launch { answer(e.id) }
            is Wire.Event.Error -> if (e.code != "context_injection_incomplete") log("Voice: ${e.message.ifEmpty { e.code }}")
            is Wire.Event.Closed -> { log("Call ended (${e.reason})."); end() }
            Wire.Event.Started -> greet()
            Wire.Event.Ignored -> Unit
        }
    }

    private suspend fun answer(delegation: String) {
        delay(700) // the words can arrive just after the hand-over
        val question = unasked.toString().trim()
        unasked.clear()
        if (question.isEmpty()) {
            say(delegation, "Sorry, I missed that. Could you say it again?")
            return
        }
        log("You: $question")
        val began = System.currentTimeMillis()
        val reply = try {
            val open = chat?.takeIf { !it.closed } ?: hermes.openChat().also { chat = it }
            open.ask(question, recent.toString())
        } catch (e: Exception) {
            if (ended.get()) return
            log("Hermes: ${e.message ?: e.javaClass.simpleName}")
            "Sorry, I couldn't reach Hermes just now."
        }
        log("Hermes (${(System.currentTimeMillis() - began) / 1000.0}s): $reply")
        say(delegation, reply)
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

    private fun end() {
        if (!ended.compareAndSet(false, true)) return
        scope.launch {
            withContext(NonCancellable) {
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
                onEnded()
            }
            scope.cancel()
        }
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

/** Puts the call on the glasses (or another Bluetooth headset) when connected, else on the loudspeaker. */
class AudioRoute(context: Context, private val log: (String) -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = choose()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = choose()
    }

    fun start() {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        choose()
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        am.unregisterAudioDeviceCallback(callback)
        am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
    }

    private fun choose() {
        val devices = am.availableCommunicationDevices
        val headsets = devices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
        val glasses = headsets.firstOrNull { d -> listOf("meta", "ray-ban", "rb ").any { d.productName.toString().lowercase().contains(it) } }
            ?: headsets.firstOrNull()
        val target = glasses ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
        if (am.communicationDevice?.id == target.id) return
        am.setCommunicationDevice(target)
        log(if (glasses != null) "Sound: ${glasses.productName}" else "Sound: phone speaker (no glasses connected)")
    }
}
