package app.hermesglasses.watch

import android.Manifest
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.input.RemoteInputIntentHelper
import app.hermesglasses.wrist.WristDo.Act
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the user is: the front page, the modes, or one answer. */
sealed interface Page {
    data object Home : Page
    data object Modes : Page
    data class Answer(val id: String) : Page
}

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("watch", Context.MODE_PRIVATE) }
    var page by mutableStateOf<Page>(Page.Home)
    var talkOnOpen by mutableStateOf(false); private set
    private var typed: (String) -> Unit = {}

    private val input = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.let(RemoteInput::getResultsFromIntent)?.getCharSequence("text")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(typed)
    }
    private val askAlerts = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        talkOnOpen = prefs.getBoolean("talkOnOpen", false)
        setContent { KishLook { KishOnWatch(this) } }
        if (savedInstanceState == null) arrive(intent)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) askAlerts.launch(Manifest.permission.POST_NOTIFICATIONS)
        // While Kish is on the screen the phone sends every change; it forgets about a watch it hasn't heard from.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Phone.onScreen = true
                Alerts.clear(this@MainActivity)
                try {
                    while (true) { press(Act.Hello); delay(if (Phone.lost.value) 5_000 else 60_000) }
                } finally {
                    Phone.onScreen = false
                    press(Act.Bye)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        arrive(intent)
    }

    /** From the tile: talk. From a notification: that answer. From the app list or the watch's key: whatever is newest, else the front page. */
    private fun arrive(intent: Intent) {
        val card = intent.getStringExtra("card").orEmpty()
        val waiting = Phone.fresh.value
        when {
            intent.getBooleanExtra("talk", false) -> { page = Page.Home; press(Act.Talk) }
            card.isNotEmpty() -> page = Page.Answer(card)
            waiting != null -> page = Page.Answer(waiting)
            intent.action == Intent.ACTION_MAIN && talkOnOpen && Phone.state.value?.inCall != true -> press(Act.Talk)
        }
    }

    fun press(act: Act, id: String = "", text: String = "") = Phone.press(this, act, id, text)

    fun setTalkWhenOpened(on: Boolean) { talkOnOpen = on; prefs.edit().putBoolean("talkOnOpen", on).apply() }

    /** The watch's own keyboard and dictation. */
    fun type(label: String, then: (String) -> Unit) {
        typed = then
        val i = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(i, listOf(RemoteInput.Builder("text").setLabel(label).build()))
        runCatching { input.launch(i) }
    }
}
