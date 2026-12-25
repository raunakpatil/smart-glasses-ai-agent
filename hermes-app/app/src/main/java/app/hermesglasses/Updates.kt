package app.hermesglasses

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import app.hermesglasses.wrist.SelfUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One of the two apps in a release. */
data class AppFile(val file: String, val sha256: String, val size: Long)

/** What a release says about itself, in its version.json. */
data class Release(val code: Int, val name: String, val tag: String, val notes: String, val phone: AppFile, val watch: AppFile) {
    companion object {
        fun read(text: String): Release {
            val o = JSONObject(text)
            fun app(key: String, file: String) = o.getJSONObject(key).let { AppFile(file, it.getString("sha256").lowercase(), it.getLong("size")) }
            return Release(o.getInt("code"), o.getString("name"), o.getString("tag"), o.optString("notes").trim(), app("phone", "Kish.apk"), app("watch", "Kish-Watch.apk"))
        }
    }
}

/**
 * New versions of Kish, straight from its GitHub releases. It looks when the app is opened and a few times a day, says so, and
 * installs only when the user taps Update, on the phone or on the watch. The watch has no internet of its own, so its file
 * comes through here.
 */
class Updates(private val app: GlassesApp) {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Newest : State
        data class Ready(val release: Release) : State
        /** Android first wants the user to allow Kish to install updates. */
        data class NeedsYes(val release: Release) : State
        data class Loading(val release: Release, val percent: Int) : State
        data class Installing(val release: Release) : State
        data class Failed(val why: String, val release: Release?) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val _latest = MutableStateFlow<Release?>(null)
    /** The newest release, once it has been looked up. */
    val latest: StateFlow<Release?> = _latest
    /** Where the releases are; only the tests change this. Empty in builds made outside GitHub. */
    @Volatile var from = BuildConfig.UPDATES
    private var looked = -LOOK_EVERY
    private var job: Job? = null

    init {
        scope.launch { SelfUpdate.problem.filterNotNull().collect { why -> _state.value = State.Failed(why, _latest.value) } }
    }

    private val busy get() = job?.isActive == true || _state.value is State.Installing

    /** Asks GitHub for the newest release. Null when this phone already has it. */
    suspend fun check(): Release? {
        if (from.isEmpty()) return null
        val r = withContext(Dispatchers.IO) { Release.read(get("latest/download/version.json").use { it.string() }) }
        looked = SystemClock.elapsedRealtime()
        _latest.value = r
        val mine = SelfUpdate.version(app)
        Diag.log("updates: newest ${r.code}, here $mine")
        val newer = r.takeIf { it.code > mine }
        if (!busy) _state.value = if (newer != null) State.Ready(newer) else State.Newest
        return newer
    }

    /** [now]: because the user asked, rather than because the app was opened. */
    fun look(now: Boolean = false) {
        if (from.isEmpty() || busy) return
        (_state.value as? State.NeedsYes)?.let { if (SelfUpdate.allowed(app)) install(it.release); return } // back from the phone's settings
        if (!now && SystemClock.elapsedRealtime() - looked < LOOK_EVERY) return
        looked = SystemClock.elapsedRealtime()
        scope.launch {
            val before = _state.value
            if (now) _state.value = State.Checking
            try {
                check()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("update check: ${e.message}")
                if (!busy) _state.value = if (now) State.Failed("I couldn't check for updates. Is the phone online?", null) else before
            }
        }
    }

    fun install(r: Release) {
        if (busy) return
        if (!SelfUpdate.allowed(app)) { _state.value = State.NeedsYes(r); return }
        job = scope.launch {
            _state.value = State.Loading(r, 0)
            try {
                val file = fetch(r, r.phone) { p -> _state.value = State.Loading(r, p) }
                _state.value = State.Installing(r)
                withContext(Dispatchers.IO) { SelfUpdate.install(app, file) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("update: $e")
                _state.value = State.Failed(if (e is IOException) "The download stopped. Try again." else e.message ?: "The update didn't install.", r)
            }
        }
    }

    /** Downloads one of a release's two apps and makes sure it's exactly the file that was published. */
    suspend fun fetch(r: Release, a: AppFile, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val file = File(app.cacheDir, a.file)
        if (file.length() == a.size && SelfUpdate.sha256(file) == a.sha256) return@withContext file // from an earlier try
        get("download/${r.tag}/${a.file}").use { body ->
            body.byteStream().use { from ->
                file.outputStream().use { to ->
                    val b = ByteArray(65_536)
                    var done = 0L
                    var shown = 0
                    while (true) {
                        val n = from.read(b)
                        if (n < 0) break
                        to.write(b, 0, n)
                        done += n
                        val p = (done * 100 / a.size.coerceAtLeast(1)).toInt().coerceAtMost(100)
                        if (p != shown) { shown = p; progress(p) }
                    }
                }
            }
        }
        if (SelfUpdate.sha256(file) != a.sha256) { file.delete(); throw IOException("damaged download") }
        file
    }

    private fun get(name: String) = http.newCall(Request.Builder().url(from + name).build()).execute().let { r ->
        if (!r.isSuccessful) { r.close(); throw IOException("GitHub answered ${r.code}") }
        r.body ?: throw IOException("GitHub sent nothing")
    }

    // ---------- telling the user ----------

    /** Says once, with a notification, that [r] is ready. */
    fun announce(r: Release) {
        val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
        if (prefs.getInt("told", 0) >= r.code) return
        prefs.edit().putInt("told", r.code).apply()
        note(app, "Kish ${r.name} is ready", "Tap to update.", local = true)
    }

    companion object {
        private const val LOOK_EVERY = 20 * 60_000L
        private const val NOTE = 4

        fun note(context: Context, title: String, text: String, local: Boolean) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(NOTE, Notification.Builder(context, "updates").setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
                .setContentText(text).setContentIntent(open).setAutoCancel(true).setLocalOnly(local).build())
        }

        fun clearNote(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTE)
    }
}

/** Looks for a new version a few times a day. It only asks GitHub, so a sleeping Hermes stays asleep. */
class UpdateJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as GlassesApp
        scope.launch {
            try {
                app.updates.check()?.let(app.updates::announce)
                app.desk.offerUpdate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("update check: ${e.message}")
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { scope.coroutineContext[Job]?.cancel(); return false }

    companion object {
        private const val ID = 1

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (BuildConfig.UPDATES.isEmpty() || jobs.getPendingJob(ID) != null) return
            jobs.schedule(JobInfo.Builder(ID, ComponentName(context, UpdateJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(4 * 60 * 60_000L).setPersisted(true).build())
        }
    }
}

/** Right after an update: Android stopped the microphone, and only opening the app brings it back. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        File(context.cacheDir, "Kish.apk").delete()
        Diag.log("updated to ${BuildConfig.VERSION_NAME}")
        Updates.note(context, "Kish is updated to ${BuildConfig.VERSION_NAME}", "Tap to open it, so it can listen again.", local = false)
    }
}
