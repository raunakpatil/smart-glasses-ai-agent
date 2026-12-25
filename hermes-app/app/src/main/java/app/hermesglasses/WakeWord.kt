package app.hermesglasses

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Waits for the wake phrase on the phone itself (Vosk, offline). Nothing it hears leaves the phone or is saved.
 * The phrase must be said with "hey" (or hi / hello / ok): the name alone also turns up in ordinary speech.
 * tools/wake_check.py measures how reliably each phrase is heard.
 */
class WakeWord(private val context: Context, private val phrase: WakePhrase, private val source: Int,
    private val onReady: () -> Unit, private val onWake: () -> Unit, private val onError: (String) -> Unit) {
    private val stopped = AtomicBoolean(false)
    private var worker: Thread? = null

    fun start() {
        worker = thread(name = "wake-word") {
            try {
                listen()
            } catch (e: Throwable) { // a missing native library is an Error, not an Exception
                if (!stopped.get()) onError(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Stops and waits, so the microphone is free for the call. Don't call on the main thread. */
    fun stop() {
        stopped.set(true)
        if (Thread.currentThread() !== worker) worker?.join(3_000)
    }

    @SuppressLint("MissingPermission") // the service only starts once the microphone is allowed
    private fun listen() {
        val model = model(context)
        val recognizer = Recognizer(model, RATE.toFloat(), grammar(phrase)).apply { setWords(true) }
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), CHUNK * 4)
        val mic = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        var woke = false
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "The microphone is busy in another app." }
            mic.startRecording()
            if (!stopped.get()) onReady()
            val buffer = ByteArray(CHUNK)
            val gate = SoundGate()
            val before = ArrayDeque<ByteArray>()
            val recording = testAudio?.inputStream()
            testAudio = null
            while (!stopped.get() && !woke) {
                val n = mic.read(buffer, 0, buffer.size)
                if (recording != null) { // test builds: the recording first, then silence
                    val got = recording.read(buffer)
                    buffer.fill(0, maxOf(got, 0), buffer.size)
                }
                if (n < 0) throw IllegalStateException("The microphone stopped ($n).")
                if (n == 0) continue
                val step = gate.next(buffer, n)
                if (step == SoundGate.Step.Quiet) {
                    if (before.size == SoundGate.BEFORE) before.removeFirst()
                    before.addLast(buffer.copyOf(n))
                    continue
                }
                if (step == SoundGate.Step.Opens) {
                    before.forEach { recognizer.acceptWaveForm(it, it.size) }
                    before.clear()
                }
                if (recognizer.acceptWaveForm(buffer, n)) woke = isWake(recognizer.result, phrase.word)
                else if (step == SoundGate.Step.Closes) woke = isWake(recognizer.finalResult, phrase.word)
                if (step == SoundGate.Step.Closes) recognizer.reset()
            }
        } finally {
            runCatching { mic.stop() }
            mic.release()
            recognizer.close()
        }
        if (woke && !stopped.get()) onWake()
    }

    companion object {
        private const val RATE = 16_000
        private const val CHUNK = 3_200 // 0.1 s
        private const val ASSET = "wake-model"
        private const val CONFIDENCE = 0.45
        val CALLS = listOf("hey", "hi", "hello", "ok", "okay")
        /** A recording to hear instead of the microphone. Only ever set by the emulator tests. */
        @Volatile var testAudio: File? = null
        @Volatile private var loaded: Model? = null

        fun grammar(phrase: WakePhrase) = ((listOf(phrase.word) + phrase.alike).flatMap { w -> CALLS.map { "$it $w" } + w } + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }

        /** True when a recognised sentence has the wake word right after a calling word, heard clearly enough. */
        fun isWake(result: String, word: String): Boolean {
            val words = runCatching { JSONObject(result).optJSONArray("result") }.getOrNull() ?: return false
            return (1 until words.length()).any { i ->
                val w = words.getJSONObject(i)
                w.optString("word") == word && w.optDouble("conf", 0.0) >= CONFIDENCE && words.getJSONObject(i - 1).optString("word") in CALLS
            }
        }

        /** The speech model ships inside the app; Vosk needs it as real files, so it's unpacked once. */
        @Synchronized
        private fun model(context: Context): Model {
            loaded?.let { return it }
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val dir = File(context.filesDir, ASSET)
            val done = File(dir, ".complete")
            if (!done.exists()) {
                dir.deleteRecursively()
                copy(context, ASSET, dir)
                done.createNewFile()
            }
            return Model(dir.absolutePath).also { loaded = it }
        }

        private fun copy(context: Context, asset: String, to: File) {
            val children = context.assets.list(asset).orEmpty()
            if (children.isEmpty()) {
                to.parentFile?.mkdirs()
                context.assets.open(asset).use { input -> to.outputStream().use { input.copyTo(it) } }
            } else {
                to.mkdirs()
                children.forEach { copy(context, "$asset/$it", File(to, it)) }
            }
        }
    }
}
