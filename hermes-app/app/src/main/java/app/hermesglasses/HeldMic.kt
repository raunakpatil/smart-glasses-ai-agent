package app.hermesglasses

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sits between the microphone and the voice line. In a conversation it passes everything on. In button mode the line hears
 * silence, except for what was said while the button was held. That is kept from the first moment, also while the line is still
 * connecting, and then sent in order; pauses are shortened to catch up.
 */
class HeldMic(private val onQuiet: () -> Unit) {
    @Volatile var conversation = true
    @Volatile var holding = false; private set
    /** True once the voice line records by itself. */
    @Volatile var lineOpen = false; private set

    private val waiting = ArrayDeque<ShortArray>()
    private val clip = ArrayDeque<ShortArray>()
    private var rate = 0
    private var floor = 0.0
    // for stopping by itself
    private var auto = false
    private var gate = SoundGate()
    private val tenth = ShortArray(MOST / 10)
    private var filled = 0
    private var frames = 0
    private var quiet = 0
    /** Whether anything rose above the background while holding. */
    @Volatile var heard = false; private set

    val drained: Boolean @Synchronized get() = waiting.isEmpty()

    /** [auto]: stop when it has gone quiet, for when no button is held. */
    @Synchronized fun hold(auto: Boolean) {
        waiting.clear(); clip.clear()
        this.auto = auto
        gate = SoundGate(); filled = 0; frames = 0; quiet = 0; heard = false
        holding = true
    }

    @Synchronized fun release() { holding = false }

    /** What was heard while holding, at most the last ten seconds, with its sample rate. */
    @Synchronized fun recording(): Pair<ShortArray, Int> {
        val all = ShortArray(clip.sumOf { it.size })
        var at = 0
        clip.forEach { it.copyInto(all, at); at += it.size }
        return all to rate
    }

    /** Ten milliseconds recorded before the line was open. */
    fun early(frame: ShortArray, sampleRate: Int) { if (!lineOpen) add(frame, sampleRate) }

    /** The voice library recorded [bytes] into [buffer]: puts in what the line should hear instead. */
    fun pass(buffer: ByteBuffer, bytes: Int, sampleRate: Int) {
        lineOpen = true
        val sound = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { clear(); limit(bytes) }.asShortBuffer()
        val frame = ShortArray(bytes / 2).also { sound.duplicate().get(it) }
        add(frame, sampleRate)
        if (!conversation) sound.put(next(frame.size, sampleRate))
        else if (testAudio != null) sound.put(frame)
    }

    @Synchronized private fun next(size: Int, sampleRate: Int): ShortArray {
        if (rate != sampleRate) { // recorded early at another rate
            for (i in waiting.indices) waiting[i] = stretch(waiting[i], size)
            rate = sampleRate
        }
        var out = waiting.removeFirstOrNull() ?: return ShortArray(size)
        while (waiting.size > BEHIND && level(out) < maxOf(floor * 1.6, 40.0)) out = waiting.removeFirst()
        return if (out.size == size) out else out.copyOf(size)
    }

    private fun add(frame: ShortArray, sampleRate: Int) {
        if (holding) testAudio?.let { test ->
            val bytes = ByteArray(320)
            val got = synchronized(test) { test.read(bytes) }
            val s = ShortArray(160)
            if (got > 0) ByteBuffer.wrap(bytes, 0, got).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s, 0, got / 2)
            stretch(s, frame.size).copyInto(frame)
        }
        val over = synchronized(this) {
            if (!holding) return
            if (rate == 0 || waiting.isEmpty()) rate = sampleRate
            val now = level(frame)
            floor = if (floor == 0.0 || now < floor) now else floor * 1.002 + 0.01
            if (!conversation) waiting.addLast(frame)
            clip.addLast(frame)
            if (clip.size > 1_000) clip.removeFirst()
            frames++
            val quietNow = wentQuiet(frame)
            frames >= (if (auto) LONGEST_AUTO else LONGEST) || auto && quietNow
        }
        if (over) onQuiet()
    }

    /** Looks at a tenth of a second at a time, like the wake phrase does. */
    private fun wentQuiet(frame: ShortArray): Boolean {
        for (i in frame.indices) if (filled < tenth.size) tenth[filled++] = frame[i]
        if (frames % 10 != 0) return false
        val bytes = ByteArray(filled * 2).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(tenth, 0, filled) }
        filled = 0
        if (gate.next(bytes, bytes.size) == SoundGate.Step.Quiet) quiet++ else { quiet = 0; heard = true }
        return quiet >= if (heard) 5 else 80 // the gate itself stays open for 1.2 s after the last sound
    }

    companion object {
        private const val MOST = 48_000
        private const val BEHIND = 40 // 0.4 s
        private const val LONGEST = 6_000 // a minute, in case letting go never arrives
        private const val LONGEST_AUTO = 2_500
        /** Sound to hear instead of the microphone, 16 kHz. Only ever set by the emulator tests. */
        @Volatile var testAudio: InputStream? = null

        fun level(s: ShortArray): Double = if (s.isEmpty()) 0.0 else kotlin.math.sqrt(s.sumOf { it.toDouble() * it } / s.size)

        /** The same sound in another number of samples. */
        fun stretch(s: ShortArray, size: Int): ShortArray {
            if (s.size == size || s.isEmpty()) return if (s.isEmpty()) ShortArray(size) else s
            return ShortArray(size) { i ->
                val at = i.toDouble() * s.size / size
                val a = at.toInt()
                val b = minOf(a + 1, s.size - 1)
                (s[a] + (s[b] - s[a]) * (at - a)).toInt().toShort()
            }
        }
    }
}
