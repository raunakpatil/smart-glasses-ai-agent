package app.hermesglasses

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns a request into an answer: the phone handles its own jobs, Hermes answers the rest. Used by voice calls and by quiet
 * questions from the watch. Every answer also goes to the watch.
 *
 * [aloud]: whether this is a voice call. [recent]: what was said lately, so Hermes understands "that one". [endThen]: ends the
 * call, if there is one, and then does something.
 */
class Answers(private val app: GlassesApp, private val aloud: Boolean, private val recent: () -> String, endThen: (() -> Unit) -> Unit) {
    private val settings = app.settings
    private var chat: HermesChat? = null
    @Volatile private var closed = false
    private var photo: ByteArray? = null
    val jobs = Jobs(app, aloud, ::ask, endThen)

    /** Opened ahead of the first question, so that answer doesn't wait for it. */
    suspend fun open() { if (chat == null) chat = openChat() }

    fun close() { closed = true; chat?.close() }

    /** The reply to "Send it?", or null when nothing was waiting for one. */
    suspend fun confirm(said: String): String? = jobs.reply(said)?.also { app.desk.show(said, it) }

    /** [note]: for Hermes only, about how the question was heard. */
    suspend fun reply(question: String, skill: Skill?, note: String = ""): String {
        photo = null
        val text = when (skill) {
            Skill.Goodbye -> return "Bye!"
            is Skill.SwitchMode -> { settings.setMode(skill.mode); Status.log("Mode: ${skill.mode.label}"); return "${skill.mode.label} mode." }
            is Skill.Timer -> { Timers.set(app, skill.seconds); "Timer set for ${Skills.spoken(skill.seconds)}." }
            Skill.CancelTimers -> if (Timers.cancelAll(app) > 0) "Timers cancelled." else "There are no timers running."
            is Skill.Play -> PhoneActions(app).play(skill.what) ?: "Here's ${skill.what}."
            is Skill.Navigate -> PhoneActions(app).navigate(skill.place) ?: "Opening directions to ${skill.place}."
            is Skill.Tv -> TvActions(app.tv, settings).run(skill)
            null -> jobs.spoken(ask(question + note, null))
            else -> try {
                if (skill == Skill.Look) look(question) else jobs.run(skill, question)
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) "The glasses' camera took too long. Try again in a moment." else throw e
            } catch (e: CameraException) {
                Status.log("Camera: ${e.message}")
                "I couldn't take a photo. ${e.message}"
            }
        }
        app.desk.show(question, text, photo, jobs.takeLink())
        return text
    }

    /** What was seen is noted on the phone, so it can be asked about later. */
    private suspend fun look(question: String): String {
        val answer = ask(question, GlassesCamera.takePhoto())
        if (settings.mode.value !in listOf(Mode.Games, Mode.Translator)) app.sightings.add("Looked (\"${question.take(120)}\"): $answer")
        return answer
    }

    private suspend fun ask(question: String, photo: ByteArray?): String {
        if (photo != null) this.photo = photo
        val text = Briefing.question(settings, question, photo != null)
        repeat(2) { attempt ->
            try {
                val open = chat?.takeIf { !it.closed } ?: openChat().also { chat = it }
                return open.ask(text, recent(), photo)
            } catch (e: TimeoutCancellationException) {
                return "Sorry, that took too long. Please try again."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Status.log("Hermes: ${e.message ?: e.javaClass.simpleName}")
                // A dropped line gets one more go on a new one. Anything else would only fail again.
                if (attempt == 1 || chat?.closed != true) return "Sorry, I couldn't reach Hermes just now."
            }
        }
        return "Sorry, I couldn't reach Hermes just now."
    }

    /** A chat is never left open if the call ended while it was being opened. */
    private suspend fun openChat(): HermesChat {
        val c = app.hermes.openChat(settings.model.value)
        if (closed) { c.close(); throw CancellationException("The call has ended") }
        return c
    }
}
