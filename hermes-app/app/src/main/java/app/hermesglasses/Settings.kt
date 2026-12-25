package app.hermesglasses

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** [alike]: words that sound close. Listening for them too stops "hey kids" from waking the app. */
enum class WakePhrase(val label: String, val word: String, val alike: List<String> = emptyList()) {
    Kish("Hey Kish", "kish", listOf("keith", "chris", "kids", "kick", "keys", "cash", "fish")),
    Hermes("Hey Hermes", "hermes"), Computer("Hey Computer", "computer"), Jarvis("Hey Jarvis", "jarvis")
}

/** How answers should sound. */
enum class Language(val label: String, val voice: String, val hermes: String) {
    Bengaluru("Bengaluru mix (Kannada + English)",
        "Speak the way people in Bengaluru do: easy, everyday Kannada mixed with English. Never Hindi or Hinglish unless asked to translate.",
        "Answer in everyday Bengaluru style, casual Kannada (in Kannada script) mixed with common English words. No Hindi unless asked."),
    English("English", "Speak English.", "Answer in English."),
    Kannada("Kannada", "Speak everyday spoken Kannada.", "Answer in everyday spoken Kannada, in Kannada script."),
    Hinglish("Hindi + English", "Speak casual Hindi mixed with English.", "Answer in casual Hindi mixed with English."),
    Match("Whatever I speak", "Reply in the language the user just spoke.", "Answer in the language the user just used."),
}

enum class Ear(val label: String) { Glasses("Glasses"), Phone("Phone") }

/** The user's choices. Nothing secret here: the sign-in is in [SecureStore]. */
class Settings(context: Context, private val secure: Store) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(read("mode", Mode.Assistant))
    private val _wake = MutableStateFlow(prefs.getBoolean("wake", false))
    private val _phrase = MutableStateFlow(read("phrase", WakePhrase.Kish))
    private val _language = MutableStateFlow(read("language", Language.Bengaluru))
    private val _ear = MutableStateFlow(read("ear", Ear.Glasses))
    private val _name = MutableStateFlow(prefs.getString("name", "").orEmpty())
    private val _ready = MutableStateFlow(prefs.getBoolean("ready", false))
    /** What Kish calls the user. */
    val name: StateFlow<String> = _name
    /** Whether the first-run steps are done. */
    val ready: StateFlow<Boolean> = _ready
    val mode: StateFlow<Mode> = _mode
    val language: StateFlow<Language> = _language
    /** Which microphone waits for the wake phrase. */
    val ear: StateFlow<Ear> = _ear
    /** Whether the app waits for the wake phrase. */
    val wake: StateFlow<Boolean> = _wake
    val phrase: StateFlow<WakePhrase> = _phrase

    fun setMode(m: Mode) { _mode.value = m; prefs.edit().putString("mode", m.name).apply() }
    fun setWake(on: Boolean) { _wake.value = on; prefs.edit().putBoolean("wake", on).apply() }
    fun setPhrase(p: WakePhrase) { _phrase.value = p; prefs.edit().putString("phrase", p.name).apply() }
    fun setLanguage(l: Language) { _language.value = l; prefs.edit().putString("language", l.name).apply() }
    fun setEar(e: Ear) { _ear.value = e; prefs.edit().putString("ear", e.name).apply() }
    fun setName(n: String) { _name.value = n.trim(); prefs.edit().putString("name", n.trim()).apply() }
    private val _model = MutableStateFlow(prefs.getString("model", "").orEmpty())
    /** "provider|model" for Kish's own questions, or empty for whatever Hermes uses. */
    val model: StateFlow<String> = _model
    private val _consolePort = MutableStateFlow(prefs.getInt("console", 0))
    /** Which HDMI port the PlayStation or Xbox is on; 0 when not set. */
    val consolePort: StateFlow<Int> = _consolePort
    private val _pc = MutableStateFlow(prefs.getString("pc", "").orEmpty())
    /** The paired PC's address; its pairing code is in [SecureStore]. */
    val pc: StateFlow<String> = _pc

    private val _watch = MutableStateFlow(prefs.getBoolean("watch", true))
    /** Whether the watch's talk button should always work, which needs the app to stay running. */
    val watch: StateFlow<Boolean> = _watch
    private val _watchSeen = MutableStateFlow(prefs.getBoolean("watchSeen", false))
    /** Whether Kish has ever been found on a watch. */
    val watchSeen: StateFlow<Boolean> = _watchSeen

    /** The version of Kish last seen on the watch; 0 when it never said. */
    var watchVersion: Int
        get() = prefs.getInt("watchVersion", 0)
        set(v) { prefs.edit().putInt("watchVersion", v).apply() }

    fun setWatch(on: Boolean) { _watch.value = on; prefs.edit().putBoolean("watch", on).apply() }
    fun setWatchSeen() { if (!_watchSeen.value) { _watchSeen.value = true; prefs.edit().putBoolean("watchSeen", true).apply() } }
    fun setModel(m: String) { _model.value = m; prefs.edit().putString("model", m).apply() }
    fun setConsolePort(n: Int) { _consolePort.value = n; prefs.edit().putInt("console", n).apply() }
    fun setPc(host: String, code: String) { secure["pc_code"] = code.ifEmpty { null }; _pc.value = host; prefs.edit().putString("pc", host).apply() }
    fun laptop(): Laptop? = _pc.value.takeIf { it.isNotEmpty() }?.let { h -> secure["pc_code"]?.let { Laptop(h, it) } }
    fun setReady() { _ready.value = true; prefs.edit().putBoolean("ready", true).apply() }

    private inline fun <reified T : Enum<T>> read(name: String, otherwise: T): T =
        enumValues<T>().firstOrNull { it.name == prefs.getString(name, null) } ?: otherwise
}

/** [Ready]: not listening, but there for the watch's talk button. [Hearing]: listening while a button is held. */
enum class Phase {
    Off, Ready, Preparing, Waiting, Resting, Watching, Connecting, Hearing, Talking, Speaking, Thinking, Ending;
    val inCall get() = this !in listOf(Off, Ready, Preparing, Waiting, Resting, Watching)
}

/** Whether the user's Hermes answers. */
enum class Link { Connecting, Online, Offline }

data class Line(val who: Who, val text: String)
enum class Who { You, Hermes, App }

/** What the screen shows. Kept in memory only: what you say is never written to the phone. */
object Status {
    private val _phase = MutableStateFlow(Phase.Off)
    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    val phase: StateFlow<Phase> = _phase
    val lines: StateFlow<List<Line>> = _lines

    fun phase(p: Phase) {
        if (_phase.value != p) Diag.log("phase: $p")
        _phase.value = p
    }
    fun log(text: String) = add(Who.App, text)
    fun add(who: Who, text: String) = _lines.update { (it + Line(who, text)).takeLast(100) }

    /** Speech arrives a few words at a time: keep adding to the same bubble while one side talks. */
    fun heard(who: Who, piece: String) = _lines.update { all ->
        val last = all.lastOrNull()
        if (last?.who == who) all.dropLast(1) + last.copy(text = last.text + piece)
        else if (piece.isBlank()) all else (all + Line(who, piece.trimStart())).takeLast(100)
    }
    fun clear() { _lines.value = emptyList() }
}

/** Technical notes for the phone's own log. Never what was said. */
object Diag {
    fun log(text: String) { Log.i("HermesGlasses", text) }
}
