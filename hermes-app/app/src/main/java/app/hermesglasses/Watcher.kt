package app.hermesglasses

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Something Kish saw: words only, the photo isn't kept. */
data class Sighting(val at: Long, val what: String)

/** What the user's glasses have seen, encrypted on this phone, so "where did I leave my keys?" has an answer. */
class Sightings(private val store: Store) {
    private val _all = MutableStateFlow(load())
    val all: StateFlow<List<Sighting>> = _all

    @Synchronized fun add(what: String) = save((_all.value + Sighting(System.currentTimeMillis(), what.trim().take(600))).takeLast(MAX))
    @Synchronized fun forget(s: Sighting) = save(_all.value - s)
    @Synchronized fun clear() = save(emptyList())

    private fun save(list: List<Sighting>) {
        _all.value = list
        store["sightings"] = JSONArray(list.map { JSONObject().put("at", it.at).put("what", it.what) }).toString()
    }

    private fun load(): List<Sighting> = runCatching {
        val a = JSONArray(store["sightings"] ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { Sighting(it.getLong("at"), it.getString("what")) }
    }.getOrDefault(emptyList())

    private companion object { const val MAX = 250 }
}

/**
 * Looks through the glasses now and then, between calls: for one thing ("tell me when my bus shows up"), or to remember what
 * was seen. Always with an end, because every look uses the glasses' battery, lights their LED and costs a Hermes answer.
 */
class Watcher(private val app: GlassesApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _doing = MutableStateFlow<String?>(null)
    /** What it's watching for, or null. */
    val doing: StateFlow<String?> = _doing
    val active get() = _doing.value != null
    private var job: Job? = null
    /** Told when it stops, so the service can close if nothing else needs it. */
    var onDone: (() -> Unit)? = null

    fun lookFor(what: String) = run(what) {
        looks(every = 15_000, forMs = 20 * 60_000L) { chat, photo ->
            val answer = chat.ask("[Automatic check from the user's smart glasses. They asked: \"$what\". Look at the photo. Answer NO if it isn't " +
                "clearly there yet. Answer YES followed by one short sentence for them if it is. Nothing else.]", "", photo)
            val seen = answer.trim().startsWith("YES", ignoreCase = true)
            Diag.log("watch: ${if (seen) "seen" else "not yet"}")
            if (seen) announce(answer.trim().drop(3).trimStart('.', ',', ':', ' ', '-', '!').ifEmpty { "I can see it now." })
            seen
        }.let { found -> if (!found) announce("I've stopped watching. I didn't see it.") }
    }

    fun journal() = run(JOURNAL) {
        looks(every = 3 * 60_000L, forMs = 2 * 60 * 60_000L) { chat, photo ->
            app.sightings.add(chat.ask(DESCRIBE, "", photo))
            false
        }
        announce("I've stopped remembering what you see. You can start it again in Memory.")
    }

    fun stop() {
        job?.cancel()
        finished()
    }

    private fun run(what: String, work: suspend () -> Unit) {
        job?.cancel()
        _doing.value = what
        job = scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("watch: $e")
                announce("I had to stop watching. ${e.message ?: ""}")
            }
            finished()
        }
    }

    private fun finished() {
        _doing.value = null
        onDone?.invoke()
    }

    /** True as soon as [look] is satisfied, false when time runs out. */
    private suspend fun looks(every: Long, forMs: Long, look: suspend (HermesChat, ByteArray) -> Boolean): Boolean {
        val until = System.currentTimeMillis() + forMs
        var chat: HermesChat? = null
        var misses = 0
        try {
            while (System.currentTimeMillis() < until) {
                // Never during a call: a photo takes the glasses' microphone away for a few seconds.
                if (Status.phase.value.inCall) { delay(3_000); continue }
                try {
                    val photo = GlassesCamera.takePhoto(maxSide = 768)
                    val open = chat?.takeIf { !it.closed } ?: app.hermes.openChat(app.settings.model.value).also { chat = it }
                    if (look(open, photo)) return true
                    misses = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (++misses >= 4) throw e
                    chat?.close()
                }
                delay(every)
            }
            return false
        } finally {
            chat?.close()
        }
    }

    private fun announce(text: String) {
        scope.launch(Dispatchers.Main) {
            Chime.heard()
            val voice = PhoneVoice(app)
            voice.say(text)
            delay(20_000)
            voice.close()
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("watch", "Watching for you", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(3, Notification.Builder(app, "watch").setSmallIcon(R.drawable.ic_notification).setContentTitle("Kish").setContentText(text)
            .setContentIntent(open).setAutoCancel(true).setLocalOnly(app.desk.linked.value).build())
        app.desk.alert("", text)
        Status.log(text)
    }

    companion object {
        const val JOURNAL = "remembering what you see"
        const val DESCRIBE = "[Automatic note from the user's smart glasses, to help them find things later. In at most two plain sentences, say where this " +
            "is and which belongings (keys, wallet, phone, bag, car, documents) are visible and exactly where. Don't describe or identify people, and " +
            "don't copy private text such as card numbers or messages.]"
    }
}
