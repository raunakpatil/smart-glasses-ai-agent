package app.hermesglasses

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Names everyday sounds (a siren, a dog, a kettle) on the phone itself, with Google's YAMNet model. Nothing is sent anywhere. */
class Sounds(private val context: Context) {
    private val labels by lazy { context.assets.open("sounds.txt").bufferedReader().readLines().map { it.trim() }.filter { it.isNotEmpty() } }
    private val model by lazy {
        val bytes = context.assets.open("sounds.tflite").use { it.readBytes() }
        Interpreter(ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }, Interpreter.Options().setNumThreads(2))
    }

    /** The clearest sounds in a recording, surest first, or nothing worth mentioning. */
    @Synchronized fun name(sound: ShortArray, rate: Int): List<Pair<String, Float>> = try {
        val at16k = HeldMic.stretch(sound, (sound.size.toLong() * 16_000 / rate).toInt())
        if (at16k.size < 4_000) emptyList() else best(scores(at16k))
    } catch (e: Throwable) { // a missing native library is an Error, not an Exception
        Diag.log("sounds: $e")
        emptyList()
    }

    private fun scores(s: ShortArray): FloatArray {
        if (model.getInputTensor(0).shape().fold(1) { a, b -> a * b } != WINDOW) model.resizeInput(0, intArrayOf(WINDOW))
        // Quiet recordings are made louder first: a Bluetooth microphone turns everything but the wearer's voice down.
        val gain = (20_000f / s.maxOf { kotlin.math.abs(it.toInt()) }.coerceAtLeast(1)).coerceIn(1f, 12f)
        val most = FloatArray(labels.size)
        var from = 0
        do {
            val input = ByteBuffer.allocateDirect(WINDOW * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until WINDOW) input.putFloat(s.getOrElse(from + i) { 0 } * gain / 32_768f)
            input.rewind()
            val shape = model.getOutputTensor(0).shape()
            val out = ByteBuffer.allocateDirect(shape.fold(4) { a, b -> a * b }).order(ByteOrder.nativeOrder())
            model.run(input, out)
            out.rewind()
            for (i in most.indices) most[i] = maxOf(most[i], out.getFloat(i * 4))
            from += WINDOW / 2
        } while (from + WINDOW / 2 < s.size)
        return most
    }

    private fun best(scores: FloatArray) = scores.indices.filter { scores[it] >= 0.3f && labels[it] !in DULL }.sortedByDescending { scores[it] }
        .take(4).map { labels[it] to scores[it] }

    private companion object {
        const val WINDOW = 15_600
        /** What nearly every recording contains, or what the words already say. */
        val DULL = setOf("Silence", "Speech", "Inside, small room", "Inside, large room or hall", "Inside, public space", "Outside, urban or manmade",
            "Outside, rural or natural", "Male speech, man speaking", "Female speech, woman speaking", "Child speech, kid speaking", "Conversation",
            "Narration, monologue", "Speech synthesizer", "Sound effect", "Static", "Noise", "White noise", "Pink noise", "Environmental noise", "Field recording", "Hum")
    }
}
