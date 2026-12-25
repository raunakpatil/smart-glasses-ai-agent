package app.hermesglasses

import android.app.Application
import android.os.SystemClock
import com.meta.wearable.dat.core.Wearables
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class GlassesApp : Application() {
    /** One client for the whole app: two of them could both renew the sign-in at once, and the second would be signed out. */
    private val store by lazy { SecureStore(this) }
    val hermes by lazy { HermesClient(store, Status::log) }
    val settings by lazy { Settings(this, store) }
    val songs by lazy { Songs(this, store) }
    val sightings by lazy { Sightings(store) }
    val watcher by lazy { Watcher(this) }
    var songToken: String
        get() = store["audd"].orEmpty()
        set(v) { store["audd"] = v.trim().ifEmpty { null } }
    val tv by lazy { TvRemote(this) }
    val glasses by lazy { GlassesMonitor(this) }
    val energy by lazy { Energy(this) }
    val sounds by lazy { Sounds(this) }
    val updates by lazy { Updates(this) }
    val desk by lazy { WatchDesk(this) }
    /** What is waiting for the user's yes, whoever asked for it. */
    @Volatile var pending: Pending? = null
    /** Why hands-free is resting, for the screens. */
    val resting = MutableStateFlow<Rest?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _link = MutableStateFlow(Link.Connecting)
    private val _memories = MutableStateFlow<List<MemoryFact>?>(null)
    private val _ai = MutableStateFlow<AiModels?>(null)
    val link: StateFlow<Link> = _link
    /** What Hermes remembers; null until it has answered once. */
    val memories: StateFlow<List<MemoryFact>?> = _memories
    val ai: StateFlow<AiModels?> = _ai
    private var refreshing: Job? = null
    private var refreshedAt = 0L

    /**
     * Connects to Hermes and loads what the screens show. Only when the user opens the app or asks, never on a timer:
     * a steady trickle of requests would keep a hosted Hermes from ever going to sleep.
     */
    fun refresh(onlyIfOld: Boolean = false) {
        if (!hermes.signedIn || refreshing?.isActive == true) return
        if (onlyIfOld && _link.value == Link.Online && SystemClock.elapsedRealtime() - refreshedAt < 5 * 60_000) return
        refreshing = scope.launch {
            if (_link.value != Link.Online) _link.value = Link.Connecting
            _link.value = try {
                hermes.wake()
                loadMemories()
                refreshedAt = SystemClock.elapsedRealtime()
                Link.Online
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("refresh: ${e.message}")
                Link.Offline
            }
        }
    }

    suspend fun loadMemories() { _memories.value = hermes.memories() }
    suspend fun loadAi() { runCatching { _ai.value = hermes.models() } }

    fun signedOut() {
        refreshing?.cancel()
        _link.value = Link.Connecting
        _memories.value = null
        _ai.value = null
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { Wearables.initialize(this).onFailure { error, _ -> Diag.log("glasses SDK didn't start: $error") } }
        GlassesCamera.init(this)
    }
}
