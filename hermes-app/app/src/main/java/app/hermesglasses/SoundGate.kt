package app.hermesglasses

import kotlin.math.sqrt

/**
 * Decides whether a tenth of a second of sound is worth running speech recognition on. Recognition is by far the heaviest
 * thing the app does while it waits, and most of a day is quiet or steady noise.
 *
 * It follows the background level (quickly down, slowly up) and opens for anything clearly above it. Measured with the wake
 * phrase in quiet, noise, a car and far away, it heard at least as many as recognising everything.
 */
class SoundGate {
    private var floor = -1.0
    private var left = 0

    enum class Step { Quiet, Opens, Open, Closes }

    fun next(chunk: ByteArray, bytes: Int): Step {
        val level = level(chunk, bytes)
        floor = when {
            floor < 0 -> level
            level < floor -> floor + (level - floor) * 0.3
            else -> minOf(floor * 1.01 + 0.05, level)
        }
        val wasOpen = left > 0
        if (level > maxOf(floor * RATIO, LEAST)) left = HANG
        if (left == 0) return Step.Quiet
        left--
        return if (!wasOpen) Step.Opens else if (left == 0) Step.Closes else Step.Open
    }

    companion object {
        private const val RATIO = 1.5
        private const val LEAST = 35.0
        private const val HANG = 12 // 1.2 s, so the end of a sentence is always heard
        /** How much sound from just before it opened to recognise as well, so the "h" of "hey" isn't cut off. */
        const val BEFORE = 5

        /** Loudness of 16-bit sound, ignoring any constant offset. */
        fun level(chunk: ByteArray, bytes: Int): Double {
            val n = bytes / 2
            if (n == 0) return 0.0
            var sum = 0L
            var squares = 0L
            for (i in 0 until n) {
                val v = (chunk[i * 2].toInt() and 0xFF) or (chunk[i * 2 + 1].toInt() shl 8)
                sum += v
                squares += v.toLong() * v
            }
            val mean = sum.toDouble() / n
            return sqrt((squares.toDouble() / n - mean * mean).coerceAtLeast(0.0))
        }
    }
}
