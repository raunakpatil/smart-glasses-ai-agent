package app.hermesglasses.watch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.hermesglasses.wrist.Paths
import app.hermesglasses.wrist.SelfUpdate
import app.hermesglasses.wrist.WristDo
import app.hermesglasses.wrist.WristState
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/** Kish on the phone, as the watch knows it. Kept in memory only. */
object Phone {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val inOrder = Mutex()
    private val _state = MutableStateFlow<WristState?>(null)
    private val _photos = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    private val _lost = MutableStateFlow(false)
    private val _note = MutableStateFlow("")
    /** The newest card, until it has been looked at. */
    private val _fresh = MutableStateFlow<String?>(null)
    val state: StateFlow<WristState?> = _state
    val photos: StateFlow<Map<String, Bitmap>> = _photos
    /** True when the phone couldn't be reached last time. */
    val lost: StateFlow<Boolean> = _lost
    val note: StateFlow<String> = _note
    val fresh: StateFlow<String?> = _fresh
    /** Whether Kish is on the watch's screen. */
    @Volatile var onScreen = false
    /** Test builds only: a plain connection in place of Google's, because simulated watches can't be paired. */
    @Volatile var testLine: (suspend (String, ByteArray) -> Boolean)? = null

    fun press(context: Context, act: WristDo.Act, id: String = "", text: String = "") {
        val app = context.applicationContext
        scope.launch {
            // One after the other: letting go must never overtake pressing.
            val sent = inOrder.withLock { send(app, WristDo(act, id, text, SelfUpdate.version(app)).toJson().toByteArray()) }
            if (act != WristDo.Act.Bye) _lost.value = !sent
        }
    }

    private suspend fun send(context: Context, body: ByteArray): Boolean = try {
        withTimeoutOrNull(8_000) {
            testLine?.let { return@withTimeoutOrNull it(Paths.DO, body) }
            val to = Wearable.getCapabilityClient(context).getCapability(Paths.ON_PHONE, CapabilityClient.FILTER_REACHABLE).await().nodes
            to.forEach { Wearable.getMessageClient(context).sendMessage(it.id, Paths.DO, body).await() }
            to.isNotEmpty()
        } ?: false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    fun receive(context: Context, path: String, body: ByteArray) {
        val app = context.applicationContext
        if (path.startsWith(Paths.UPDATE)) return piece(app, path.removePrefix(Paths.UPDATE).split("/"), body)
        scope.launch {
            if (path.startsWith(Paths.PHOTO)) {
                BitmapFactory.decodeByteArray(body, 0, body.size)?.let { _photos.value += path.removePrefix(Paths.PHOTO) to it }
            } else if (path == Paths.STATE) {
                val before = _state.value
                val s = runCatching { WristState.fromJson(String(body)) }.getOrNull() ?: return@launch
                _lost.value = false
                _state.value = s
                if (s.note.isNotEmpty()) _note.value = s.note
                val ids = s.cards.map { it.id }.toSet()
                _photos.value = _photos.value.filterKeys { it in ids }
                if (s.fresh.isNotEmpty()) _fresh.value = s.fresh
                Alerts.update(app, before, s)
            }
        }
    }

    // ---------- a newer version of this app, sent by the phone ----------

    private var got = java.util.BitSet()
    private var sha = ""

    /** One at a time, on the thread the message came in on, so Android keeps the app awake for it. */
    @Synchronized private fun piece(app: Context, about: List<String>, body: ByteArray) {
        val version = about.getOrNull(0)?.toIntOrNull() ?: return
        val index = about.getOrNull(1)?.toIntOrNull() ?: return
        val count = about.getOrNull(2)?.toIntOrNull() ?: return
        val sum = about.getOrNull(3) ?: return
        if (version <= SelfUpdate.version(app) || index !in 0 until count || count > 1_000 || body.size > Paths.PIECE || !SelfUpdate.allowed(app)) return
        val file = java.io.File(app.cacheDir, "update.apk")
        if (sum != sha) { sha = sum; got = java.util.BitSet(); file.delete() }
        java.io.RandomAccessFile(file, "rw").use { it.seek(index.toLong() * Paths.PIECE); it.write(body) }
        got.set(index)
        if (got.cardinality() < count) return
        sha = ""
        if (SelfUpdate.sha256(file) != sum) { file.delete(); _note.value = "The update arrived damaged. Try again."; return }
        _note.value = "Installing. Kish closes for a moment"
        runCatching { SelfUpdate.install(app, file) }.onFailure { _note.value = "The update didn't install." }
    }

    fun seen() { _fresh.value = null }
    fun noteSeen() { _note.value = "" }
    fun tell(text: String) { _note.value = text }
}

/** Tells the phone which version is here now, right after an update. */
class UpdatedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        if (intent.action != android.content.Intent.ACTION_MY_PACKAGE_REPLACED) return
        java.io.File(context.cacheDir, "update.apk").delete()
        Phone.press(context, WristDo.Act.Bye)
        val done = goAsync()
        android.os.Handler(context.mainLooper).postDelayed({ done.finish() }, 5_000)
    }
}

/** Android starts this when the phone sends something, even if Kish isn't open on the watch. */
class PhoneListener : WearableListenerService() {
    override fun onMessageReceived(m: MessageEvent) = Phone.receive(this, m.path, m.data)
}
