package app.hermesglasses

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.os.SystemClock
import app.hermesglasses.wrist.Paths
import app.hermesglasses.wrist.WristAsk
import app.hermesglasses.wrist.WristCard
import app.hermesglasses.wrist.WristDo
import app.hermesglasses.wrist.WristDo.Act
import app.hermesglasses.wrist.WristDo.Companion.OPENED
import app.hermesglasses.wrist.WristState
import app.hermesglasses.wrist.WristTimer
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.UUID

/** How messages reach the watch. Test builds swap in a plain connection, because simulated watches can't be paired. */
interface WatchLine {
    suspend fun reachable(): Boolean
    suspend fun send(path: String, body: ByteArray): Boolean
}

/** The link Android keeps between a phone and its watch. Google only passes messages between apps with the same name and signature. */
class PairedWatch(private val context: Context) : WatchLine {
    /** The watch that last sent something: it can always be answered, even before the phone has looked it up. */
    @Volatile var heardFrom: String? = null
    private suspend fun nodes() = Wearable.getCapabilityClient(context).getCapability(Paths.ON_WATCH, CapabilityClient.FILTER_REACHABLE).await().nodes

    override suspend fun reachable() = quietly { nodes().isNotEmpty() } ?: false
    override suspend fun send(path: String, body: ByteArray) = quietly {
        val to = (nodes().map { it.id } + listOfNotNull(heardFrom)).distinct()
        to.count { quietly { Wearable.getMessageClient(context).sendMessage(it, path, body).await() } != null } > 0
    } ?: false

    private suspend fun <T> quietly(run: suspend () -> T): T? = try {
        withTimeoutOrNull(8_000) { run() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { // no Google Play services, no watch app, or the watch is out of range
        Diag.log("watch: ${e.message}")
        null
    }
}

/**
 * The watch's side of Kish: puts every answer on the wrist and does what its buttons ask. While Kish is on the watch's screen
 * it hears about every change; otherwise only about new answers, so neither battery pays for screens nobody looks at.
 * Answers are kept in memory only.
 */
class WatchDesk(private val app: GlassesApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var line: WatchLine = PairedWatch(app)

    private val _linked = MutableStateFlow(false)
    /** Whether a watch with Kish on it is in reach. */
    val linked: StateFlow<Boolean> = _linked
    /** Whether the app should stay running for the watch's talk button. */
    val wanted get() = app.settings.watch.value && app.settings.watchSeen.value

    private val cards = MutableStateFlow<List<WristCard>>(emptyList())
    private val links = HashMap<String, String>()
    private val photos = HashMap<String, ByteArray>()
    private val busy = MutableStateFlow(0)
    private var note = ""
    private var watchedUntil = 0L
    private var live: Job? = null
    private val sending = Mutex()
    private val asking = Mutex()
    private var quiet: Answers? = null
    private var closing: Job? = null

    /** How the watch's own app is doing: its version, how much of a newer one has arrived, and what went wrong. */
    data class WatchApp(val version: Int = 0, val percent: Int = -1, val problem: String = "")
    private val _watchApp = MutableStateFlow(WatchApp(app.settings.watchVersion))
    val watchApp: StateFlow<WatchApp> = _watchApp
    private var updating: Job? = null
    /** A release that is newer than the app on the watch. */
    fun newerForWatch(): Release? = app.updates.latest.value?.takeIf { _watchApp.value.version in 1 until it.code }

    init {
        // A call beginning or ending always shows on the watch, so its face can carry the way back to Kish.
        scope.launch { Status.phase.map { it.inCall }.distinctUntilChanged().drop(1).collectLatest { if (_linked.value && live?.isActive != true) push() } }
    }

    /** Looks for the watch; called whenever the app is opened. */
    suspend fun find() {
        _linked.value = line.reachable()
        if (_linked.value) app.settings.setWatchSeen()
    }

    // ---------- to the watch ----------

    /** An answer. What waits for a yes, a photo or a page to open travels with it. */
    fun show(asked: String, text: String, photo: ByteArray? = null, link: String? = null) {
        if (text.isBlank()) return
        val ask = app.pending?.takeIf { p -> cards.value.none { it.ask?.id == p.id } }?.let(::ask)
        add(WristCard(UUID.randomUUID().toString(), System.currentTimeMillis(), asked.trim().take(300), text.trim().take(4_000), ask = ask, link = link != null),
            photo, link, loud = ask != null || !Status.phase.value.inCall)
    }

    /** Something the user should know now: a timer, or what Kish was watching for. */
    fun alert(title: String, text: String) = add(WristCard(UUID.randomUUID().toString(), System.currentTimeMillis(), title, text, alert = true), null, null, loud = true)

    /** A short remark on the watch, not worth a card. */
    fun tell(text: String) { scope.launch { note = text; push() } }

    /** Whether the watch reacts, for the button on the phone. */
    suspend fun test(): Boolean {
        find()
        push() // whether it really arrives, not only whether the watch can be seen
        if (_linked.value) alert("Test", "Your watch and Kish are connected.")
        return _linked.value
    }

    fun clear() { cards.value = emptyList(); links.clear(); photos.clear(); app.pending = null; scope.launch { push() } }

    private fun add(card: WristCard, photo: ByteArray?, link: String?, loud: Boolean) {
        scope.launch {
            val small = photo?.let { withContext(Dispatchers.Default) { shrink(it) } }
            if (small != null) photos[card.id] = small
            if (link != null) links[card.id] = link
            val shown = card.copy(photo = small != null)
            cards.value = (listOf(shown) + cards.value).take(KEEP)
            val kept = cards.value.map { it.id }.toSet()
            photos.keys.retainAll(kept)
            links.keys.retainAll(kept)
            if (!app.settings.watchSeen.value) return@launch
            awake {
                if (small != null) line.send(Paths.PHOTO + card.id, small)
                push(fresh = card.id, loud = loud)
            }
        }
    }

    private fun ask(p: Pending) = when (p) {
        is Pending.Text -> WristAsk(p.id, WristAsk.Kind.Text, p.to.name, p.words)
        is Pending.Call -> WristAsk(p.id, WristAsk.Kind.Call, p.to.name, p.to.number)
        is Pending.Choose -> WristAsk(p.id, WristAsk.Kind.Choose, "", options = p.people.map { it.name })
    }

    private fun state(fresh: String, loud: Boolean): WristState {
        val phase = Status.phase.value
        val open = app.pending?.takeIf { it.isOpen }?.id
        return WristState(
            phase = phase.name, inCall = phase.inCall, button = CallService.isButton, canTalk = CallService.isRunning, busy = busy.value > 0, handsFree = app.settings.wake.value,
            phrase = app.settings.phrase.value.label, mode = app.settings.mode.value.label, modes = Mode.entries.map { it.label },
            glasses = app.glasses.name.value?.let { _ -> Battery.glasses(app)?.second?.takeIf { it >= 0 }?.let { "$it%" } ?: "On" } ?: "",
            watching = app.watcher.doing.value.orEmpty(),
            caption = Status.lines.value.lastOrNull { it.who == Who.Hermes }?.text?.takeLast(280)?.takeIf { phase.inCall }.orEmpty(),
            note = note, timers = Timers.running(app).map { WristTimer(it.first, it.second) },
            cards = cards.value.map { c -> if (c.ask != null && c.ask.id != open) c.copy(ask = null) else c }, fresh = fresh, loud = loud,
            update = newerForWatch()?.name.orEmpty(), updating = _watchApp.value.percent,
        )
    }

    private suspend fun push(fresh: String = "", loud: Boolean = false) = sending.withLock {
        val s = state(fresh, loud)
        note = ""
        _linked.value = line.send(Paths.STATE, s.toMessage())
    }

    /** Sends every change while Kish is on the watch's screen. */
    private fun follow() {
        watchedUntil = SystemClock.elapsedRealtime() + 90_000 // in case the watch leaves without a goodbye
        if (live?.isActive == true) return
        live = scope.launch {
            launch { while (SystemClock.elapsedRealtime() < watchedUntil) delay(2_000); live?.cancel() }
            combine(listOf(Status.phase, Status.lines, app.settings.mode, app.settings.wake, app.glasses.name, app.watcher.doing, busy, app.updates.latest, _watchApp)) { it.toList() }
                .drop(1).conflate().collect { push(); delay(400) } // words arrive many times a second; a few updates are enough
        }
    }

    // ---------- from the watch ----------

    /** A button was pressed. Returns when it has been dealt with. */
    suspend fun receive(path: String, body: ByteArray) {
        val it = (if (path == Paths.DO) WristDo.fromJson(String(body)) else null) ?: return
        withContext(Dispatchers.Main.immediate) {
            app.settings.setWatchSeen()
            _linked.value = true
            Diag.log("watch button: ${it.act}")
            if (it.version > 0 && it.version != _watchApp.value.version) { app.settings.watchVersion = it.version; _watchApp.value = _watchApp.value.copy(version = it.version) }
            awake { act(it) }
            if (it.act == Act.Hello) app.updates.look()
        }
    }

    private suspend fun act(it: WristDo) {
        when (it.act) {
            Act.Hello -> { follow(); push(); return }
            Act.Bye -> { live?.cancel(); return }
            Act.Talk -> note = CallService.talkFromWatch().orEmpty()
            Act.Hold -> note = CallService.holdFromWatch(auto = false).orEmpty()
            Act.Release -> CallService.releaseFromWatch()
            // A knock-knock opens Kish and starts listening; a shake starts or stops it. Opening Kish during a call changes nothing.
            Act.Listen -> if (CallService.listening) { if (it.text != OPENED) CallService.releaseFromWatch() }
                else if (it.text != OPENED || !CallService.inCall || CallService.isButton) note = CallService.holdFromWatch(auto = true).orEmpty()
            Act.Stop -> CallService.stopFromWatch()
            Act.Ask -> answer(it.text)
            Act.Look -> answer("What am I looking at?", Skill.Look)
            Act.Yes -> decide(it.id, true)
            Act.No -> decide(it.id, false)
            Act.Pick -> decide(it.id, true, it.text.toIntOrNull() ?: -1)
            Act.Change -> change(it.id, it.text)
            Act.Open -> note = links[it.id]?.let { url -> if (PhoneActions(app).page(url)) "Open on your phone." else "Tap the notification on your phone to open it." } ?: "That page isn't there any more."
            Act.Mode -> Mode.entries.firstOrNull { m -> m.label == it.text }?.let(app.settings::setMode)
            Act.CancelTimers -> Timers.cancelAll(app)
            Act.StopWatching -> app.watcher.stop()
            Act.LookForUpdate -> note = try { app.updates.check(); if (newerForWatch() == null) "You have the newest version." else "" }
                catch (e: CancellationException) { throw e } catch (e: Exception) { "I couldn't check. Is your phone online?" }
            Act.Update -> updateWatch()
        }
        push()
    }

    // ---------- a newer app for the watch ----------

    /** Tells the watch about a new version even if Kish isn't open there. */
    suspend fun offerUpdate() { if (newerForWatch() != null) push() }

    /** Fetches the newer watch app and passes it on, piece by piece. The watch checks and installs it itself. */
    fun updateWatch() {
        if (updating?.isActive == true) return
        val r = newerForWatch() ?: return
        fun at(percent: Int) { if (percent / 5 != _watchApp.value.percent / 5 || _watchApp.value.percent < 0) _watchApp.value = _watchApp.value.copy(percent = percent, problem = "") }
        updating = scope.launch {
            val problem = try {
                var why = ""
                awake {
                    at(0)
                    val file = app.updates.fetch(r, r.watch) { at(it * 30 / 100) }
                    val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                    val count = (bytes.size + Paths.PIECE - 1) / Paths.PIECE
                    Diag.log("watch update: ${_watchApp.value.version} to ${r.code}, $count pieces")
                    for (i in 0 until count) {
                        val piece = bytes.copyOfRange(i * Paths.PIECE, minOf((i + 1) * Paths.PIECE, bytes.size))
                        val path = "${Paths.UPDATE}${r.code}/$i/$count/${r.watch.sha256}"
                        if (!line.send(path, piece) && !line.send(path, piece)) { why = "The watch went out of reach. Try again."; return@awake }
                        at(30 + (i + 1) * 70 / count)
                    }
                    // The watch reports its new version as soon as it runs.
                    withTimeoutOrNull(90_000) { _watchApp.first { it.version >= r.code } } ?: run { why = "The watch didn't install it. Open Kish on the watch and tap Update there." }
                }
                why
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("watch update: $e")
                "The download stopped. Try again."
            }
            _watchApp.value = _watchApp.value.copy(percent = -1, problem = problem)
            if (problem.isNotEmpty()) { note = problem; push() }
        }
    }

    /** A question typed or dictated on the watch: answered in writing only. */
    private suspend fun answer(said: String, skill: Skill? = Skills.parse(said, app.settings.mode.value)) = work(said) { answers ->
        val reply = answers.reply(said, skill)
        if (skill is Skill.SwitchMode || skill == Skill.Goodbye) note = reply // these have no card of their own
    }

    private suspend fun change(id: String, said: String) {
        val p = app.pending?.takeIf { it.id == id && it.isOpen } as? Pending.Text
        if (p == null) { note = GONE; return }
        work(said) { answers -> show(said, answers.jobs.change(p, said)) }
    }

    private suspend fun work(said: String, run: suspend (Answers) -> Unit) {
        if (said.isBlank()) return
        if (!app.hermes.signedIn) { note = "Sign in to Hermes on your phone first."; return }
        busy.value++
        push()
        try {
            asking.withLock {
                closing?.cancel()
                run(quiet ?: quietAnswers().also { quiet = it })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.log("watch question: $e")
            note = "Something went wrong with that."
        } finally {
            busy.value--
            // Follow-up questions use the same chat for a while.
            closing = scope.launch { delay(3 * 60_000); quiet?.close(); quiet = null }
        }
    }

    private fun quietAnswers() = Answers(app, aloud = false, recent = {
        cards.value.take(3).reversed().joinToString("\n") { "User: ${it.asked}\nAssistant: ${it.text}" }
    }, endThen = CallService::endThen)

    /** Only what the watch was showing can be agreed to: the id has to match what is waiting now. */
    private suspend fun decide(id: String, yes: Boolean, pick: Int = -1) {
        val p = app.pending?.takeIf { it.id == id && it.isOpen }
        if (p == null) { note = GONE; return }
        val answers = quiet ?: quietAnswers().also { quiet = it }
        val said = try { answers.jobs.decide(p, yes, pick) } catch (e: Exception) { Diag.log("watch yes: $e"); "Sorry, that didn't work." }
        if (yes) show("", said) else note = said
        CallService.tell(said)
    }

    /** The phone's processor may be asleep in a pocket: keep it up until the button's work is done. */
    private suspend fun awake(run: suspend () -> Unit) {
        val lock = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hermesglasses:watch")
        lock.acquire(4 * 60_000L)
        try { run() } finally { if (lock.isHeld) lock.release() }
    }

    private fun shrink(jpeg: ByteArray): ByteArray? = runCatching {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, it) }
        var step = 1
        while (maxOf(size.outWidth, size.outHeight) / (step * 2) >= SIDE) step *= 2
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = step })
        val k = SIDE.toFloat() / maxOf(b.width, b.height)
        val small = if (k < 1) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true) else b
        ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray().takeIf { it.size < 90_000 } // a message holds 100 KB
    }.getOrNull()

    private companion object { const val GONE = "That's no longer waiting. Ask again if you still want it."; const val KEEP = 8; const val SIDE = 420 }
}

/** Android starts this when the watch sends something, even if the app isn't running. */
class WatchListener : WearableListenerService() {
    override fun onMessageReceived(m: MessageEvent) {
        val desk = (application as GlassesApp).desk
        (desk.line as? PairedWatch)?.heardFrom = m.sourceNodeId
        // Without the service nothing else keeps the app alive, so stay in here until the answer is out.
        if (CallService.isRunning) CoroutineScope(Dispatchers.Main).launch { // in the order they were pressed
            desk.receive(m.path, m.data) }
        else kotlinx.coroutines.runBlocking { withTimeoutOrNull(100_000) { desk.receive(m.path, m.data) } }
    }
}
