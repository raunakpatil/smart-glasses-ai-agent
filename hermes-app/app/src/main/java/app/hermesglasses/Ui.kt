package app.hermesglasses

import android.graphics.BitmapFactory
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.wearable.dat.core.types.RegistrationState
import kotlinx.coroutines.launch

private val Plum = Color(0xFF17121F)
private val Raised = Color(0xFF231C2E)
private val Edge = Color(0xFF3A3048)
private val Cream = Color(0xFFF6EFE4)
private val Muted = Color(0xFFB3A7BF)
private val Turmeric = Color(0xFFF5B82E)
private val Kumkum = Color(0xFFE4572E)

private val Inter = FontFamily(Font(R.font.inter_tight_400, FontWeight.Normal), Font(R.font.inter_tight_500, FontWeight.Medium),
    Font(R.font.inter_tight_600, FontWeight.SemiBold))

private fun style(size: Int, line: Int, weight: FontWeight) = TextStyle(fontFamily = Inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)
private val Type = Typography(
    headlineMedium = style(28, 34, FontWeight.SemiBold), titleMedium = style(17, 24, FontWeight.SemiBold),
    bodyLarge = style(16, 24, FontWeight.Normal), bodyMedium = style(15, 22, FontWeight.Normal),
    bodySmall = style(13, 19, FontWeight.Normal), labelLarge = style(15, 20, FontWeight.Medium),
)

enum class Tab(val label: String) { Talk("Talk"), Modes("Modes"), Setup("Setup") }

@Composable
fun HermesUi(app: GlassesApp, screen: MainActivity, act: Actions) {
    MaterialTheme(darkColorScheme(primary = Turmeric, onPrimary = Plum, secondary = Kumkum, background = Plum, surface = Plum,
        onBackground = Cream, onSurface = Cream, onSurfaceVariant = Muted, outline = Edge, surfaceContainerHighest = Raised), typography = Type) {
        Surface(Modifier.fillMaxSize(), color = Plum) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                val signedIn = remember(screen.version, screen.signInBusy) { app.hermes.signedIn }
                screen.notice?.let { Notice(it) { screen.notice = null } }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        !signedIn -> SignIn(app, screen, act)
                        screen.tab == Tab.Talk -> TalkScreen(app, act)
                        screen.tab == Tab.Modes -> ModesScreen(app)
                        else -> SetupScreen(app, screen, act)
                    }
                }
                if (signedIn) Tabs(screen.tab) { screen.tab = it }
            }
        }
    }
}

@Composable
private fun Tabs(current: Tab, pick: (Tab) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
    .clip(RoundedCornerShape(18.dp)).background(Raised).padding(4.dp)) {
    Tab.entries.forEach { t ->
        val on = t == current
        Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (on) Turmeric else Color.Transparent)
            .clickable(role = Role.Tab) { pick(t) }.padding(vertical = 14.dp), Alignment.Center) {
            Text(t.label, color = if (on) Plum else Muted, style = Type.labelLarge)
        }
    }
}

@Composable
private fun Notice(text: String, close: () -> Unit) = Row(Modifier.fillMaxWidth().padding(20.dp, 10.dp, 20.dp, 0.dp).clip(RoundedCornerShape(14.dp))
    .background(Color(0xFF4A2219)).clickable(onClickLabel = "Dismiss", onClick = close).padding(16.dp)) {
    Text(text, Modifier.weight(1f), style = Type.bodyMedium)
    Text("Close", Modifier.padding(start = 12.dp), color = Turmeric, style = Type.labelLarge)
}

// ---------- first run ----------

@Composable
private fun SignIn(app: GlassesApp, screen: MainActivity, act: Actions) {
    var address by rememberSaveable { mutableStateOf(app.hermes.address.removePrefix("https://")) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        Arrangement.spacedBy(18.dp)) {
        Glasses(Phase.Off, Modifier.fillMaxWidth().height(110.dp))
        Text("Your Hermes, on your glasses", style = Type.headlineMedium)
        Text("Enter your Hermes address and sign in. The sign-in page opens in your browser, so this app never sees your password.",
            color = Muted, style = Type.bodyLarge)
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Hermes address") },
            supportingText = { Text("The part before .agents.nousresearch.com is enough. It's in your browser's address bar when Hermes is open.") },
            singleLine = true, enabled = !screen.signInBusy, shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
        if (screen.signInBusy) {
            Text("Waking Hermes and waiting for you to sign in. A sleeping Hermes can take a minute.", color = Muted, style = Type.bodyMedium)
            Quiet("Cancel", act.cancelSignIn)
        } else Main("Sign in with Hermes", enabled = address.isNotBlank()) { act.signIn(address) }
    }
}

// ---------- talk ----------

@Composable
private fun TalkScreen(app: GlassesApp, act: Actions) {
    val phase by Status.phase.collectAsState()
    val lines by Status.lines.collectAsState()
    val mode by app.settings.mode.collectAsState()
    val wake by app.settings.wake.collectAsState()
    val phrase by app.settings.phrase.collectAsState()
    val inCall = phase in listOf(Phase.Connecting, Phase.Talking, Phase.Thinking, Phase.Ending)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Say \"${phrase.label}\"", style = Type.titleMedium)
                Text(if (wake) "Works with the screen off" else "Off. Turn on to talk hands-free", color = Muted, style = Type.bodySmall)
            }
            Switch(wake, act.wake)
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (lines.isEmpty()) Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                listOf("What am I looking at?", "Set a timer for ten minutes", "Cooking mode", "Idu enu, nodi heli").forEach {
                    Text("\"$it\"", color = Muted, style = Type.bodyLarge, textAlign = TextAlign.Center)
                }
            } else Transcript(lines)
        }
        Glasses(phase, Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = if (inCall) "Hang up" else "Talk to Hermes" }
            .clip(RoundedCornerShape(40.dp)).clickable(role = Role.Button, enabled = phase != Phase.Ending) { if (inCall) act.hangUp() else act.talk() })
        Text(when (phase) {
            Phase.Off -> "Tap the glasses to talk"
            Phase.Preparing -> "Getting ready to listen"
            Phase.Waiting -> "Listening for \"${phrase.label}\""
            Phase.Connecting -> "Connecting. The first call can take a minute"
            Phase.Talking -> "Go ahead, I'm listening"
            Phase.Thinking -> "Working on it"
            Phase.Ending -> "Ending the call"
        }, Modifier.padding(top = 4.dp), style = Type.titleMedium, textAlign = TextAlign.Center)
        Text(if (inCall) "Tap to hang up, or say bye" else "Mode: ${mode.label}", Modifier.padding(bottom = 8.dp), color = Muted, style = Type.bodySmall)
    }
}

@Composable
private fun Transcript(lines: List<Line>) {
    val state = rememberLazyListState()
    LaunchedEffect(lines.size, lines.lastOrNull()?.text?.length) { state.scrollToItem(lines.lastIndex, Int.MAX_VALUE / 2) }
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 12.dp), state, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(lines) { l ->
            when (l.who) {
                Who.App -> Text(l.text, Modifier.fillMaxWidth(), color = Muted, style = Type.bodySmall, textAlign = TextAlign.Center)
                else -> Box(Modifier.fillMaxWidth(), if (l.who == Who.You) Alignment.CenterEnd else Alignment.CenterStart) {
                    Text(l.text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp))
                        .background(if (l.who == Who.You) Color(0xFF3B2F1A) else Raised).padding(14.dp, 10.dp), style = Type.bodyLarge)
                }
            }
        }
    }
}

/** The app's button and its status light: two lenses that glow while it listens, pulse while it talks and chase each other while it thinks. */
@Composable
private fun Glasses(phase: Phase, modifier: Modifier) {
    val speed = when (phase) { Phase.Thinking, Phase.Connecting -> 700; Phase.Talking -> 1100; else -> 2600 }
    val t by key(speed) {
        rememberInfiniteTransition(label = "lenses").animateFloat(0f, 1f, infiniteRepeatable(tween(speed), RepeatMode.Reverse), label = "glow")
    }
    Canvas(modifier) {
        val w = minOf(size.width * 0.30f, 130.dp.toPx())
        val h = w * 0.72f
        val gap = w * 0.20f
        val top = (size.height - h) / 2
        fun lens(left: Float, color: Color, fill: Float) {
            val r = RoundRect(Rect(Offset(left, top), Size(w, h)), CornerRadius(w * .16f), CornerRadius(w * .16f), CornerRadius(w * .42f), CornerRadius(w * .42f))
            val p = Path().apply { addRoundRect(r) }
            if (fill > 0) drawPath(p, color.copy(alpha = fill))
            drawPath(p, color, style = Stroke(3.5.dp.toPx()))
        }
        val still = when (phase) { Phase.Off, Phase.Ending -> 0.08f; Phase.Preparing -> 0.15f; else -> null }
        val chase = phase == Phase.Thinking || phase == Phase.Connecting
        val low = if (phase == Phase.Waiting) 0.12f else 0.25f
        val high = if (phase == Phase.Waiting) 0.35f else 0.95f
        val left = still ?: (low + (high - low) * t)
        val right = still ?: (low + (high - low) * if (chase) 1 - t else t)
        val on = phase != Phase.Off && phase != Phase.Ending
        lens(size.width / 2 - gap / 2 - w, if (on) Turmeric else Muted, left)
        lens(size.width / 2 + gap / 2, if (on) Kumkum else Muted, right)
        val y = top + h * .22f
        val bridge = Path().apply { moveTo(size.width / 2 - gap / 2, y); quadraticTo(size.width / 2, y - h * .14f, size.width / 2 + gap / 2, y) }
        drawPath(bridge, Cream, style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

// ---------- modes ----------

@Composable
private fun ModesScreen(app: GlassesApp) {
    val mode by app.settings.mode.collectAsState()
    val phase by Status.phase.collectAsState()
    Page("Modes", "Pick one here, or just say \"chess mode\" while you're talking.") {
        Mode.entries.forEach { m ->
            val on = m == mode
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (on) Color(0xFF3B2F1A) else Raised)
                .border(1.dp, if (on) Turmeric else Color.Transparent, RoundedCornerShape(16.dp))
                .clickable(role = Role.RadioButton) { app.settings.setMode(m) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.label, style = Type.titleMedium)
                    Text(m.hint, color = Muted, style = Type.bodyMedium)
                }
                if (on) Text("On", color = Turmeric, style = Type.labelLarge)
            }
        }
        if (phase in listOf(Phase.Talking, Phase.Thinking)) Text("Picking a mode here changes Hermes's next answer. To change the voice too, say the mode's name.",
            color = Muted, style = Type.bodySmall)
    }
}

// ---------- setup ----------

@Composable
private fun SetupScreen(app: GlassesApp, screen: MainActivity, act: Actions) = Page("Setup", null) {
    val version = screen.version
    val registration by GlassesCamera.registration.collectAsState()
    val connected = registration == RegistrationState.REGISTERED
    val cameraOk by produceState(false, version, connected) { value = connected && runCatching { GlassesCamera.cameraAllowed() }.getOrDefault(false) }
    val photo by GlassesCamera.latestPhotoFlow.collectAsState()

    Card("Glasses camera", when {
        !connected -> "Not connected. Needs Developer Mode in the Meta AI app."
        !cameraOk -> "Connected. Camera access still needs your OK."
        else -> "Connected and ready"
    }) {
        if (!connected) Main("Connect glasses", onClick = act.connectGlasses)
        else {
            if (!cameraOk) Main("Allow camera", onClick = act.allowCamera)
            Quiet(if (screen.photoBusy) "Taking a photo…" else "Take a test photo", act.testPhoto, enabled = !screen.photoBusy)
            Quiet("Update the glasses' software", act.updateGlasses)
        }
        photo?.let { bytes ->
            val image = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
            image?.let { Image(it, "The latest photo from your glasses", Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))) }
        }
    }

    val phrase by app.settings.phrase.collectAsState()
    val ear by app.settings.ear.collectAsState()
    Card("Wake phrase", "Heard on this phone, never sent anywhere.") {
        WakePhrase.entries.forEach { p -> Choice(p.label, p == phrase) { app.settings.setPhrase(p); act.relisten() } }
        Text("Listen with", Modifier.padding(top = 8.dp), style = Type.labelLarge)
        Choice("The glasses' microphone", ear == Ear.Glasses) { app.settings.setEar(Ear.Glasses); act.relisten() }
        Choice("The phone's microphone", ear == Ear.Phone) { app.settings.setEar(Ear.Phone); act.relisten() }
        Text("While it waits, the glasses' microphone lowers music quality and uses more of their battery. The phone's doesn't, but it has to be out of your pocket.",
            color = Muted, style = Type.bodySmall)
        if (!remember(version) { screen.unrestricted }) {
            Text("Samsung phones may stop the app after a while. Find Hermes Glasses in the list and set it to \"Don't optimise\".", color = Muted, style = Type.bodySmall)
            Quiet("Keep it running in the background", act.allowBackground)
        }
    }

    val language by app.settings.language.collectAsState()
    Card("How Hermes talks", "Used from your next call.") {
        Language.entries.forEach { l -> Choice(l.label, l == language) { app.settings.setLanguage(l) } }
    }

    Card("Music and directions", if (remember(version) { PhoneActions(screen).allowed }) "On. Try \"play Kannada songs\"" else
        "Say \"play…\" or \"take me to…\". Android needs you to switch on \"Appear on top\" first.") {
        Quiet("Open the phone setting", act.allowOpening)
    }

    TvCard(app)

    Card("Hermes", app.hermes.address.removePrefix("https://")) {
        Text("By voice, Hermes can search the web and use its memory. It can't run commands, open your files or send messages, so a misheard word can't do damage.",
            color = Muted, style = Type.bodySmall)
        Quiet("Sign out", act.signOut)
    }
}

@Composable
private fun TvCard(app: GlassesApp) {
    val scope = rememberCoroutineScope()
    var host by rememberSaveable { mutableStateOf(app.settings.tvHost.value) }
    var code by rememberSaveable { mutableStateOf("") }
    var pairing by remember { mutableStateOf<TvRemote.Pairing?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun run(work: suspend () -> Unit) {
        busy = true
        message = null
        scope.launch {
            try { work() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                message = "Didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally { busy = false }
        }
    }
    Card("Android TV or Google TV", app.tv.pairedHost?.let { "Paired with $it" } ?: "Not paired. The phone must be on the same Wi-Fi as the TV.") {
        OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("The TV's IP address") }, singleLine = true,
            supportingText = { Text("On the TV: Settings, Network, your Wi-Fi") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        val open = pairing
        if (open == null) Quiet(if (busy) "Connecting…" else "Pair", {
            run { app.settings.setTvHost(host); pairing = app.tv.startPairing(host.trim()); message = "Type the 6-character code from the TV." }
        }, enabled = !busy && host.isNotBlank())
        else {
            OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Code on the TV") }, singleLine = true,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false))
            Main("Finish pairing", enabled = !busy && code.trim().length == 6) {
                run {
                    try { open.finish(code); message = "Paired. Try \"turn the TV volume up\"." } finally { pairing = null; code = "" }
                }
            }
        }
        message?.let { Text(it, color = Muted, style = Type.bodyMedium) }
    }
}

// ---------- pieces ----------

@Composable
private fun Page(title: String, intro: String?, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), Arrangement.spacedBy(12.dp)) {
        Text(title, style = Type.headlineMedium)
        intro?.let { Text(it, color = Muted, style = Type.bodyLarge) }
        content()
        Spacer(Modifier.height(8.dp))
    }

@Composable
private fun Card(title: String, state: String, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Raised).padding(18.dp), Arrangement.spacedBy(10.dp)) {
        Column {
            Text(title, style = Type.titleMedium)
            Text(state, color = Muted, style = Type.bodyMedium)
        }
        content()
    }

@Composable
private fun Choice(label: String, on: Boolean, pick: () -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
    .clickable(role = Role.RadioButton, onClick = pick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    RadioButton(on, null, Modifier.size(24.dp))
    Text(label, Modifier.padding(start = 12.dp), style = Type.bodyLarge)
}

@Composable
private fun Main(label: String, enabled: Boolean = true, onClick: () -> Unit) = Button(onClick, Modifier.fillMaxWidth().height(52.dp), enabled,
    RoundedCornerShape(14.dp), ButtonDefaults.buttonColors(disabledContainerColor = Edge, disabledContentColor = Muted)) { Text(label, style = Type.labelLarge) }

@Composable
private fun Quiet(label: String, onClick: () -> Unit, enabled: Boolean = true) = OutlinedButton(onClick, Modifier.fillMaxWidth().height(50.dp), enabled,
    RoundedCornerShape(14.dp), ButtonDefaults.outlinedButtonColors(contentColor = Cream)) { Text(label, style = Type.labelLarge) }
