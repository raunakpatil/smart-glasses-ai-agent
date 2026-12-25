package app.hermesglasses

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import app.hermesglasses.ui.KishUi
import app.hermesglasses.ui.Tab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import android.provider.Settings as AndroidSettings

/** What the screens can do. */
class Actions(
    val talk: () -> Unit, val hangUp: () -> Unit, val wake: (Boolean) -> Unit,
    val signIn: (String) -> Unit, val cancelSignIn: () -> Unit, val signOut: () -> Unit,
    val connectGlasses: () -> Unit, val allowCamera: () -> Unit, val updateGlasses: () -> Unit,
    val allowPeople: () -> Unit, val allowOpening: () -> Unit, val allowBackground: () -> Unit, val relisten: () -> Unit, val watch: (Boolean) -> Unit, val allowUpdates: () -> Unit,
)

class MainActivity : ComponentActivity() {
    private val app get() = application as GlassesApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var signingIn: Job? = null
    private var afterMic: (() -> Unit)? = null
    private var findingWatch: Job? = null

    var signInBusy by mutableStateOf(false); private set
    var notice by mutableStateOf<String?>(null)
    /** Bumped whenever something outside the app may have changed (permissions, sign-in), so the screens look again. */
    var version by mutableIntStateOf(0); private set
    var tab by mutableStateOf(Tab.Home)
    var touches by mutableIntStateOf(0); private set

    override fun onUserInteraction() { touches++ }

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = afterMic
        afterMic = null
        if (allowed(Manifest.permission.RECORD_AUDIO)) next?.invoke()
        else notice = "Kish needs the microphone to hear you. Allow it in the phone's settings for this app."
        version++
    }
    private val askNearby = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        GlassesCamera.refreshPermissions()
        if (allowed(Manifest.permission.BLUETOOTH_CONNECT)) register()
        else notice = "Allow Nearby devices so the app can find your glasses."
        version++
    }
    private val askPeople = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { version++ }
    private val askCamera = registerForActivityResult(Wearables.RequestPermissionContract()) { version++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        val clear = SystemBarStyle.dark(Color.TRANSPARENT) // light clock and battery icons on the dark background
        enableEdgeToEdge(clear, clear)
        super.onCreate(savedInstanceState)
        intent.getStringExtra("tab")?.let { name -> Tab.entries.firstOrNull { it.name == name }?.let { tab = it } }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) forTests(intent)
        val actions = Actions(
            talk = { withMic { CallService.talk(this) } },
            hangUp = { CallService.hangUp(this) },
            wake = ::setWake,
            signIn = ::signIn,
            cancelSignIn = { signingIn?.cancel() },
            signOut = { CallService.off(this); app.hermes.signOut(); app.settings.setWake(false); app.signedOut(); Status.clear(); app.desk.clear(); version++ },
            connectGlasses = ::connectGlasses,
            allowCamera = { safely { askCamera.launch(Permission.CAMERA) } },
            updateGlasses = { safely { Wearables.openDATGlassesAppUpdate(this) } },
            allowPeople = {
                safely { askPeople.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS)) }
            },
            allowOpening = { safely { startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } },
            allowBackground = { safely { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } },
            relisten = { if (app.settings.wake.value && Status.phase.value in listOf(Phase.Preparing, Phase.Waiting, Phase.Resting)) CallService.listen(this) },
            watch = { app.settings.setWatch(it); if (it) withMic(::readyForWatch) else readyForWatch() },
            allowUpdates = { safely { startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) } },
        )
        setContent { KishUi(app, this, actions) }
        UpdateJob.schedule(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) forTests(intent)
        safely { Wearables.handleIntent(intent) { } }
    }

    /** Test builds only: a pretend sign-in, so an emulator can try the screens and a call. See tools/e2e/emulator.sh. */
    private fun forTests(intent: Intent) {
        intent.getStringExtra("preview")?.let {
            val store = SecureStore(this)
            store["address"] = it
            listOf("access", "refresh", "provider").forEach { name -> store[name] = "preview" }
            store["expires"] = "99999999999"
            app.settings.setName("Sam")
            app.settings.setReady()
        }
        if (intent.getBooleanExtra("wake", false)) app.settings.setWake(true)
        intent.getStringExtra("updates")?.let { app.updates.from = it; app.updates.look(now = true) }
        if (intent.getBooleanExtra("install", false)) app.updates.latest.value?.let(app.updates::install)
        intent.getStringExtra("ear")?.let { app.settings.setEar(Ear.valueOf(it)) }
        intent.getStringExtra("hear")?.let {
            WakeWord.testAudio = File(filesDir, it)
            CallService.listen(this)
        }
    }

    override fun onResume() {
        super.onResume()
        GlassesCamera.refreshPermissions()
        version++
        app.refresh(onlyIfOld = true)
        app.updates.look()
        Updates.clearNote(this)
        // Android stops the microphone when the phone restarts; opening the app brings listening back.
        if (app.settings.wake.value && app.hermes.signedIn && Status.phase.value == Phase.Off && allowed(Manifest.permission.RECORD_AUDIO)) {
            safely { CallService.listen(this) }
        }
        findingWatch?.cancel()
        findingWatch = scope.launch { app.desk.find(); readyForWatch() }
    }

    override fun onPause() {
        findingWatch?.cancel() // the microphone can only be readied while the app is on screen
        super.onPause()
    }

    /** Keeps Kish running for the watch's talk button, or lets it close if that isn't wanted any more. */
    private fun readyForWatch() {
        val phase = Status.phase.value
        if (!app.hermes.signedIn || !allowed(Manifest.permission.RECORD_AUDIO)) return
        if (app.desk.wanted && phase == Phase.Off || !app.desk.wanted && phase == Phase.Ready) safely { CallService.ready(this) }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    fun allowed(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    val unrestricted get() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun withMic(then: () -> Unit) {
        val wanted = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
            .filterNot(::allowed)
        if (Manifest.permission.RECORD_AUDIO in wanted || Manifest.permission.BLUETOOTH_CONNECT in wanted) {
            afterMic = then
            askMic.launch(wanted.toTypedArray())
        } else safely(then)
    }

    private fun setWake(on: Boolean) {
        if (on) withMic { app.settings.setWake(true); CallService.listen(this) }
        else {
            app.settings.setWake(false)
            if (Status.phase.value in listOf(Phase.Preparing, Phase.Waiting, Phase.Resting)) CallService.ready(this) // closes if nothing else needs it
        }
    }

    private fun signIn(address: String) {
        app.hermes.address = address
        notice = null
        signInBusy = true
        signingIn = scope.launch {
            try {
                app.hermes.signIn { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
                app.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = "Sign-in didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                signInBusy = false
                version++
            }
        }
    }

    private fun connectGlasses() {
        val missing = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN).filterNot(::allowed)
        if (missing.isEmpty()) register() else askNearby.launch(missing.toTypedArray())
    }

    private fun register() = safely { Wearables.startRegistration(this) }

    private fun safely(run: () -> Unit) {
        try { run() } catch (e: Exception) {
            Diag.log("screen: $e")
            notice = "That didn't open: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
