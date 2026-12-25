package app.hermesglasses.wrist

import org.json.JSONArray
import org.json.JSONObject

/*
 * What the phone and the watch tell each other. The phone sends its state and small photos, the watch sends button presses.
 * Everything goes as messages, which are never stored, so answers live only in memory on both sides.
 */
object Paths {
    const val STATE = "/kish/state"
    /** Followed by the card's id; the body is a small JPEG. */
    const val PHOTO = "/kish/photo/"
    const val DO = "/kish/do"
    /** A piece of a newer watch app: followed by version/index/count/sha256. A message holds 100 KB. */
    const val UPDATE = "/kish/update/"
    const val PIECE = 80_000
    const val ON_PHONE = "kish_phone"
    const val ON_WATCH = "kish_watch"
}

/** Something that needs a yes: a text to send, a call to make, or a choice between [options]. */
data class WristAsk(val id: String, val kind: Kind, val to: String, val words: String = "", val options: List<String> = emptyList()) {
    enum class Kind { Text, Call, Choose }
}

/** One answer or alert on the wrist. */
data class WristCard(val id: String, val at: Long, val asked: String, val text: String, val alert: Boolean = false,
                     val link: Boolean = false, val photo: Boolean = false, val ask: WristAsk? = null)

data class WristTimer(val at: Long, val label: String)

data class WristState(
    val phase: String = "Off",
    val inCall: Boolean = false,
    /** The call only listens while a button is held, or until it goes quiet. */
    val button: Boolean = false,
    /** Whether the talk button can work right now. */
    val canTalk: Boolean = false,
    val busy: Boolean = false,
    val handsFree: Boolean = false,
    val phrase: String = "Hey Kish",
    val mode: String = "",
    val modes: List<String> = emptyList(),
    val glasses: String = "",
    val watching: String = "",
    /** What is being said right now, as text. */
    val caption: String = "",
    /** A problem to show once. */
    val note: String = "",
    val timers: List<WristTimer> = emptyList(),
    val cards: List<WristCard> = emptyList(),
    /** The card this message is about, if the watch should tap the wrist for it; [loud] for things that can't wait. */
    val fresh: String = "",
    val loud: Boolean = false,
    /** A newer watch app that can be installed, by its name, and how much of it has arrived in percent (-1: not started). */
    val update: String = "",
    val updating: Int = -1,
) {
    fun toJson(): String = JSONObject().put("phase", phase).put("inCall", inCall).put("button", button).put("canTalk", canTalk).put("busy", busy).put("handsFree", handsFree)
        .put("phrase", phrase).put("mode", mode).put("modes", JSONArray(modes)).put("glasses", glasses).put("watching", watching)
        .put("caption", caption).put("note", note).put("fresh", fresh).put("loud", loud).put("update", update).put("updating", updating)
        .put("timers", JSONArray(timers.map { JSONObject().put("at", it.at).put("label", it.label) }))
        .put("cards", JSONArray(cards.map(::card))).toString()

    /** As a message, without the oldest answers if they'd make it too big: a message holds 100 KB. */
    fun toMessage(): ByteArray {
        var s = this
        while (true) {
            val bytes = s.toJson().toByteArray()
            if (bytes.size < 90_000 || s.cards.size <= 1) return bytes
            s = s.copy(cards = s.cards.dropLast(1))
        }
    }

    companion object {
        private fun card(c: WristCard) = JSONObject().put("id", c.id).put("at", c.at).put("asked", c.asked).put("text", c.text).put("alert", c.alert)
            .put("link", c.link).put("photo", c.photo).apply {
                c.ask?.let { a -> put("ask", JSONObject().put("id", a.id).put("kind", a.kind.name).put("to", a.to).put("words", a.words).put("options", JSONArray(a.options))) }
            }

        fun fromJson(text: String): WristState {
            val o = JSONObject(text)
            return WristState(
                phase = o.optString("phase"), inCall = o.optBoolean("inCall"), button = o.optBoolean("button"), canTalk = o.optBoolean("canTalk"), busy = o.optBoolean("busy"),
                handsFree = o.optBoolean("handsFree"), phrase = o.optString("phrase"), mode = o.optString("mode"), modes = strings(o.optJSONArray("modes")),
                glasses = o.optString("glasses"), watching = o.optString("watching"), caption = o.optString("caption"), note = o.optString("note"),
                timers = objects(o.optJSONArray("timers")).map { WristTimer(it.getLong("at"), it.optString("label")) },
                cards = objects(o.optJSONArray("cards")).map { c ->
                    WristCard(c.getString("id"), c.optLong("at"), c.optString("asked"), c.optString("text"), c.optBoolean("alert"), c.optBoolean("link"), c.optBoolean("photo"),
                        c.optJSONObject("ask")?.let { a ->
                            WristAsk(a.getString("id"), WristAsk.Kind.valueOf(a.getString("kind")), a.optString("to"), a.optString("words"), strings(a.optJSONArray("options")))
                        })
                },
                fresh = o.optString("fresh"), loud = o.optBoolean("loud"),
                update = o.optString("update"), updating = o.optInt("updating", -1),
            )
        }

        private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
        private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }
    }
}

/** A button on the watch. */
data class WristDo(val act: Act, val id: String = "", val text: String = "", /** The watch app's version. */ val version: Int = 0) {
    /** [LookForUpdate] asks GitHub now, [Update] fetches what was found. [Hello] is sent while Kish is on the watch's screen, [Bye] when it leaves: in between the phone sends every change. */
    enum class Act { Hello, Bye, Talk, Hold, Release, Listen, Stop, Ask, Look, Yes, No, Pick, Change, Open, Mode, CancelTimers, StopWatching, LookForUpdate, Update }

    fun toJson(): String = JSONObject().put("act", act.name).put("id", id).put("text", text).put("version", version).toString()

    companion object {
        /** With [Act.Listen]: Kish was just opened, rather than asked again. */
        const val OPENED = "opened"

        fun fromJson(text: String): WristDo? = runCatching {
            val o = JSONObject(text)
            WristDo(Act.valueOf(o.getString("act")), o.optString("id"), o.optString("text"), o.optInt("version"))
        }.getOrNull()
    }
}
