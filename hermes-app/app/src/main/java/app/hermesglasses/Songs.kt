package app.hermesglasses

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Names the song that's playing. The clip goes to AudD with the user's own free token; without one, Google's song search opens instead. */
class Songs(private val context: Context, private val store: Store, private val http: OkHttpClient = OkHttpClient()) {
    suspend fun name(): String {
        val token = store["audd"].orEmpty()
        if (token.isEmpty()) return google()
        val clip = withContext(Dispatchers.IO) { record() }
        return withContext(Dispatchers.IO) {
            val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("api_token", token)
                .addFormDataPart("file", "clip.wav", clip.toRequestBody("audio/wav".toMediaType())).build()
            try {
                http.newCall(Request.Builder().url("https://api.audd.io/").post(form).build()).execute().use { read(it.body?.string().orEmpty()) }
            } catch (e: IOException) {
                "I couldn't reach the song service."
            }
        }
    }

    private fun google(): String {
        if (!PhoneActions(context).allowed) return "To name songs, add a free AudD token in Devices, or allow opening other apps."
        val search = Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(search) }.isSuccess) "I've opened Google's song search on your phone. Hold it near the music."
        else "I couldn't open a song search. Add a free AudD token in Devices and I'll tell you myself."
    }

    /** Eight seconds from the phone's own microphone: a Bluetooth call link strips out most of the music. */
    @SuppressLint("MissingPermission") // a call is running, so the microphone is allowed
    private fun record(): ByteArray {
        val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(8_192)
        val mic = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 4)
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let { mic.preferredDevice = it }
        val pcm = ByteArrayOutputStream()
        try {
            mic.startRecording()
            val buffer = ByteArray(size)
            while (pcm.size() < RATE * 2 * SECONDS) {
                val n = mic.read(buffer, 0, buffer.size)
                if (n <= 0) break
                pcm.write(buffer, 0, n)
            }
        } finally {
            runCatching { mic.stop() }
            mic.release()
        }
        return wav(pcm.toByteArray())
    }

    companion object {
        private const val RATE = 44_100
        private const val SECONDS = 8

        fun wav(pcm: ByteArray): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size); put(pcm)
        }.array()

        fun read(answer: String): String {
            val o = runCatching { JSONObject(answer) }.getOrNull() ?: return "The song service didn't answer properly."
            if (o.optString("status") != "success") {
                return "The song service refused: ${o.optJSONObject("error")?.optString("error_message").orEmpty().ifEmpty { "unknown reason" }.take(120)}"
            }
            val r = o.optJSONObject("result") ?: return "I couldn't recognise it. Try again when the music is louder."
            return "That's ${r.optString("title")} by ${r.optString("artist")}."
        }
    }
}
