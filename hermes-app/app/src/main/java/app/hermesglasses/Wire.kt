package app.hermesglasses

import org.json.JSONArray
import org.json.JSONObject

/**
 * GPT-Live's two message dialects. A ChatGPT sign-in uses "frameless_bidi"; an API key uses "live".
 * Follows voice-live-wire.ts in NousResearch/hermes-agent (MIT).
 */
object Wire {
    const val FRAMELESS = "frameless_bidi"
    private const val MAX_BYTES = 500

    sealed interface Event {
        data class UserSaid(val text: String) : Event
        data class VoiceSaid(val text: String) : Event
        data class Delegation(val id: String) : Event
        data class Error(val code: String, val message: String) : Event
        data class Closed(val reason: String) : Event
        data object Started : Event
        data object Ignored : Event
    }

    fun decode(raw: String): Event {
        val e = runCatching { JSONObject(raw) }.getOrNull() ?: return Event.Ignored
        val item = e.optJSONObject("item")
        return when (e.optString("type")) {
            "session.started" -> Event.Started
            "session.input_transcript.delta" -> Event.UserSaid(e.optString("delta"))
            "session.output_transcript.delta" -> Event.VoiceSaid(e.optString("delta"))
            "input_transcript.added" -> Event.UserSaid(item?.optString("text").orEmpty())
            "output_transcript.added" -> Event.VoiceSaid(item?.optString("text").orEmpty())
            "session.delegation.created" ->
                e.optJSONObject("delegation")?.optString("id")?.takeIf { it.isNotEmpty() }?.let { Event.Delegation(it) } ?: Event.Ignored
            "delegation.created" ->
                if (item != null && item.optString("type") == "delegation" && item.optString("target") == "client" &&
                    item.optString("id").isNotEmpty()
                ) Event.Delegation(item.getString("id")) else Event.Ignored
            "error" -> e.optJSONObject("error").let { Event.Error(it?.optString("code").orEmpty(), it?.optString("message").orEmpty()) }
            "session.closed" -> Event.Closed(e.optString("reason", "closed"))
            else -> Event.Ignored
        }
    }

    /** Messages that make the voice say [text], as the answer to [delegation]. */
    fun say(protocol: String, delegation: String?, text: String, eventId: String): List<String> =
        chunks(text).mapIndexed { i, piece ->
            val id = if (i == 0) eventId else "${eventId}_$i"
            if (protocol == FRAMELESS) {
                JSONObject().put("event_id", id)
                    .put("type", if (delegation != null) "delegation.context.append" else "session.context.append")
                    .put("channel", "speakable")
                    .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", piece)))
                    .apply { if (delegation != null) put("delegation_item_id", delegation) }
            } else {
                JSONObject().put("event_id", id).put("type", "session.commentary.append")
                    .put("content", piece).put("delegation_id", delegation ?: JSONObject.NULL)
            }.toString()
        }

    /** Closes a [delegation] without anything being said aloud. */
    fun quietly(protocol: String, delegation: String, text: String, eventId: String): List<String> = listOf(
        if (protocol == FRAMELESS) JSONObject().put("event_id", eventId).put("type", "delegation.context.append").put("channel", "commentary")
            .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", text))).put("delegation_item_id", delegation).toString()
        else JSONObject().put("event_id", eventId).put("type", "session.thinking.append").put("content", text).put("delegation_id", delegation).toString())

    fun close(): String = JSONObject().put("type", "session.close").toString()

    /** Splits on whole characters into pieces of at most [limit] UTF-8 bytes (Kannada is 3 bytes a letter). */
    fun chunks(text: String, limit: Int = MAX_BYTES): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val s = String(Character.toChars(cp))
            val size = s.toByteArray(Charsets.UTF_8).size
            if (bytes + size > limit && current.isNotEmpty()) {
                out += current.toString()
                current.clear()
                bytes = 0
            }
            current.append(s)
            bytes += size
            i += s.length
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }
}
