package app.hermesglasses

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech

/** Short sounds in the user's ear, on the same link as the call. */
object Chime {
    fun heard() = play(ToneGenerator.TONE_PROP_BEEP)
    fun ready() = play(ToneGenerator.TONE_PROP_ACK)

    private fun play(tone: Int) {
        runCatching {
            val t = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70)
            t.startTone(tone, 200)
            Handler(Looper.getMainLooper()).postDelayed({ t.release() }, 600)
        }
    }
}

/** The phone's own voice, for when Hermes's voice isn't there yet: with the screen off, a silent failure looks like being ignored. */
class PhoneVoice(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var ready = false
    private var waiting: String? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        waiting?.let(::say)
        waiting = null
    }

    fun say(text: String) {
        if (!ready) { waiting = text; return }
        // On the call link while the app holds it; otherwise like a navigation prompt, which plays over music in the glasses.
        val onCall = audio.mode == AudioManager.MODE_IN_COMMUNICATION
        tts.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(if (onCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "phone")
    }

    fun close() = tts.shutdown()
}
