package app.hermesglasses.ui

import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.IconButton
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.hermesglasses.*
import com.meta.wearable.dat.core.types.RegistrationState
import kotlinx.coroutines.launch

// Kish's screens (MIT, this repository), connected to Hermes.

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Outlined.Home),
    Modes("Modes", Icons.Outlined.GridView),
    Memory("Memory", Icons.Outlined.Psychology),
    Devices("Devices", Icons.Outlined.Devices),
    Keys("AI", Icons.Outlined.AutoAwesome),
}

/** What the voice is doing, as the screens show it. */
enum class VoiceStatus { Off, Starting, Waiting, Listening, Speaking }

val Phase.voice get() = when (this) {
    Phase.Off, Phase.Ready, Phase.Ending -> VoiceStatus.Off
    Phase.Preparing, Phase.Connecting -> VoiceStatus.Starting
    Phase.Waiting, Phase.Watching, Phase.Resting -> VoiceStatus.Waiting
    Phase.Hearing, Phase.Talking, Phase.Thinking -> VoiceStatus.Listening
    Phase.Speaking -> VoiceStatus.Speaking
}

val Mode.icon: ImageVector get() = when (this) {
    Mode.Assistant -> Icons.Outlined.AutoAwesome
    Mode.Translator -> Icons.Outlined.Translate
    Mode.Games -> Icons.Outlined.SportsEsports
    Mode.Cooking -> Icons.Outlined.Restaurant
    Mode.Interview -> Icons.Outlined.RecordVoiceOver
    Mode.Coding -> Icons.Outlined.Code
    Mode.Fitness -> Icons.Outlined.FitnessCenter
    Mode.Tour -> Icons.Outlined.TravelExplore
    Mode.Focus -> Icons.Outlined.SelfImprovement
}

@Composable
fun KishUi(app: GlassesApp, screen: MainActivity, act: Actions) = KishTheme {
    val calm by app.energy.calm.collectAsState()
    val phase by Status.phase.collectAsState()
    var untouched by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { snapshotFlow { screen.touches }.collectLatest { untouched = false; delay(20_000); untouched = true } }
    // Stands still when the phone is warm or saving battery, and after 20 seconds without a touch unless you're talking.
    Moving(!calm && (!untouched || phase.inCall)) {
    val signedIn = remember(screen.version, screen.signInBusy) { app.hermes.signedIn }
    val ready by app.settings.ready.collectAsState()
    if (!signedIn || !ready) Onboarding(app, screen, act, signedIn) else KishApp(app, screen, act)
    }
}

@Composable
private fun KishApp(app: GlassesApp, screen: MainActivity, act: Actions) {
    val mode by app.settings.mode.collectAsState()
    val link by app.link.collectAsState()
    val tab = screen.tab
    Box(Modifier.fillMaxSize().background(Look.ink.page)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            AppHeader(link, Modifier.padding(horizontal = 16.dp))
            screen.notice?.let { NoticeCard(it) { screen.notice = null } }
            AnimatedContent(
                tab,
                transitionSpec = {
                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (fadeIn(tween(320, delayMillis = 60, easing = EaseOutSoft)) + slideInHorizontally(tween(420, easing = EaseOutSoft)) { it / 10 * dir })
                        .togetherWith(fadeOut(tween(160)) + slideOutHorizontally(tween(260)) { -it / 14 * dir })
                },
                label = "tab",
            ) { shownTab ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    val firstScreen = maxHeight - navInset - 100.dp // what's visible above the floating tab bar
                    RevealScope {
                        Column(
                            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                                .padding(top = 4.dp, bottom = 120.dp).navigationBarsPadding(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when (shownTab) {
                                Tab.Home -> HomeScreen(app, mode, act, onOpenModes = { screen.tab = Tab.Modes }, firstScreen = firstScreen,
                                    onOpenMemory = { screen.tab = Tab.Memory })
                                Tab.Modes -> ModesScreen(mode, app.settings::setMode)
                                Tab.Memory -> MemoryScreen(app)
                                Tab.Devices -> {
                                    ScreenTitle("Devices", "Your glasses, phone, TV and the Hermes they all talk to.")
                                    ListeningSection(app, screen, act)
                                    GlassesCameraSection(screen, act)
                                    WatchSection(app, act)
                                    PhoneSection(screen, act)
                                    PeopleSection(screen, act)
                                    LaptopSection(app)
                                    TvRemoteSection(app)
                                    SongSection(app)
                                    HermesSection(app, act)
                                    UpdateSection(app)
                                }
                                Tab.Keys -> AiScreen(app)
                            }
                        }
                    }
                }
            }
        }
        // Fade the page out under the floating bar.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(140.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Look.ink.page.copy(alpha = 0.92f), Look.ink.page))))
        FloatingNav(tab, { screen.tab = it }, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 10.dp))
        UpdatePopup(app, act)
    }
}

@Composable
fun NoticeCard(text: String, close: () -> Unit) = Surface(onClick = close, shape = RoundedCornerShape(20.dp), color = Look.status.dangerContainer,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Look.status.onDangerContainer)
        Icon(Icons.Outlined.Close, contentDescription = "Dismiss", tint = Look.status.onDangerContainer, modifier = Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListeningSection(app: GlassesApp, screen: MainActivity, act: Actions) {
    val wake by app.settings.wake.collectAsState()
    val phrase by app.settings.phrase.collectAsState()
    val ear by app.settings.ear.collectAsState()
    val ink = Look.ink
    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        SettingRow(Icons.Outlined.Hearing, "Hands-free", "Say \"${phrase.label}\", even with the screen off. No tapping.") { RSwitch(wake, act.wake) }
        HorizontalDivider(color = ink.line, modifier = Modifier.padding(vertical = 10.dp))
        MonoLabel("Wake phrase")
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WakePhrase.entries.forEach { p -> Chip(p.label, p == phrase, { app.settings.setPhrase(p); act.relisten() }) }
        }
        HorizontalDivider(color = ink.line, modifier = Modifier.padding(vertical = 12.dp))
        SettingRow(Icons.Outlined.GraphicEq, "Wait with the glasses' mic",
            if (ear == Ear.Glasses) "Works with the phone in your pocket, and rests while your glasses are off. Music sounds worse and the glasses drain faster."
            else "Off: the phone's mic waits. Easiest on the glasses' battery and music sounds normal, but the phone can't be in your pocket.") {
            RSwitch(ear == Ear.Glasses, { app.settings.setEar(if (it) Ear.Glasses else Ear.Phone); act.relisten() })
        }
        if (!remember(screen.version) { screen.unrestricted }) {
            HorizontalDivider(color = ink.line, modifier = Modifier.padding(vertical = 10.dp))
            SettingRow(Icons.Outlined.BatteryAlert, "Keep it running", "Samsung may stop the app after a while. Find Kish in the list and choose \"Don't optimise\".")
            Spacer(Modifier.height(10.dp))
            GhostPill("Open battery settings", act.allowBackground, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun WatchSection(app: GlassesApp, act: Actions) {
    val scope = rememberCoroutineScope()
    val linked by app.desk.linked.collectAsState()
    val seen by app.settings.watchSeen.collectAsState()
    val on by app.settings.watch.collectAsState()
    val watchApp by app.desk.watchApp.collectAsState()
    val latest by app.updates.latest.collectAsState()
    val newer = latest?.takeIf { watchApp.version in 1 until it.code }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    SectionLabel("Watch")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Rose, from = GlowFrom.TopRight, strength = if (linked) 0.6f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Watch, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (linked) "Connected" else if (seen) "Not in reach" else "Not set up", ok = linked)
        }
        Spacer(Modifier.height(14.dp))
        Text("Kish on your watch", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
        Text("Answers land on your wrist. Send or cancel a text, pick a contact, ask quietly or start talking there, with the phone in your pocket.",
            style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        if (seen) {
            HorizontalDivider(color = Look.ink.line, modifier = Modifier.padding(vertical = 12.dp))
            SettingRow(Icons.Outlined.Mic, "Talk button always ready", "Kish stays running without listening, so the button on the watch works. Open Kish once after restarting the phone.") {
                RSwitch(on, act.watch)
            }
        }
        Spacer(Modifier.height(14.dp))
        GhostPill(if (busy) "Looking for it…" else "Send a test to the watch", {
            busy = true
            scope.launch {
                note = if (app.desk.test()) "Sent. Your watch should buzz." else "I can't find Kish on a watch. Install it there first, and keep the watch near the phone."
                busy = false
            }
        }, Modifier.fillMaxWidth(), enabled = !busy)
        note?.let { Spacer(Modifier.height(8.dp)); Note(it) }
        if (newer != null) {
            Spacer(Modifier.height(8.dp))
            GhostPill(if (watchApp.percent >= 0) "Updating the watch: ${watchApp.percent}%" else "Update the watch to ${newer.name}", { app.desk.updateWatch() }, Modifier.fillMaxWidth(), enabled = watchApp.percent < 0)
            if (watchApp.problem.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Note(watchApp.problem) }
        }
    }
}

/** Which version's pop-up was put off, until the app is next started. */
private var putOff by mutableIntStateOf(0)

/** Comes up when there's a new version, and stays through the download. */
@Composable
private fun UpdatePopup(app: GlassesApp, act: Actions) {
    val state by app.updates.state.collectAsState()
    val phase by Status.phase.collectAsState()
    val release = when (val s = state) {
        is Updates.State.Ready -> s.release; is Updates.State.NeedsYes -> s.release; is Updates.State.Loading -> s.release
        is Updates.State.Installing -> s.release; is Updates.State.Failed -> s.release; else -> null
    } ?: return
    if (putOff == release.code || phase.inCall) return
    val busy = state is Updates.State.Loading || state is Updates.State.Installing
    val later = { putOff = release.code }
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (!busy) later() }) {
        GlowCard(Modifier.fillMaxWidth(), glow = Glows.Violet, from = GlowFrom.TopRight, strength = 0.6f) {
            IconBadge(Icons.Outlined.SystemUpdate, bg = Color.Black.copy(alpha = 0.35f))
            Spacer(Modifier.height(14.dp))
            Text(if (state is Updates.State.NeedsYes) "Allow updates once" else "Kish ${release.name} is ready", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
            Spacer(Modifier.height(6.dp))
            Text(when (val s = state) {
                is Updates.State.NeedsYes -> "Android wants to know that Kish may install its own updates. Tap Open setting, switch it on for Kish, then come back here."
                is Updates.State.Loading -> "Getting it from GitHub: ${s.percent}%"
                is Updates.State.Installing -> "Installing. Kish closes for a moment. Tap its notification to open it again."
                is Updates.State.Failed -> s.why
                else -> release.notes.ifEmpty { "Small improvements." }
            }, style = MaterialTheme.typography.bodyMedium, color = Look.ink.onCard2, modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()))
            Spacer(Modifier.height(18.dp))
            when (state) {
                is Updates.State.Loading -> LinearProgressIndicator(progress = { (state as? Updates.State.Loading)?.percent?.div(100f) ?: 1f }, modifier = Modifier.fillMaxWidth(), color = Look.ink.onCard, trackColor = Look.ink.line)
                is Updates.State.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = Look.ink.onCard, trackColor = Look.ink.line)
                else -> {
                    if (state is Updates.State.NeedsYes) PillAction("Open setting", act.allowUpdates, Modifier.fillMaxWidth(), light = true)
                    else PillAction(if (state is Updates.State.Failed) "Try again" else "Update", { app.updates.install(release) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Download, light = true)
                    Spacer(Modifier.height(8.dp))
                    GhostPill("Later", later, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun UpdateSection(app: GlassesApp) {
    val state by app.updates.state.collectAsState()
    val latest by app.updates.latest.collectAsState()
    val newer = latest?.takeIf { it.code > BuildConfig.VERSION_CODE }
    SectionLabel("Updates")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Violet, from = GlowFrom.TopRight, strength = if (newer != null) 0.6f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.SystemUpdate, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (newer != null) "Update ready" else if (latest != null) "Up to date" else "Not checked", ok = newer == null && latest != null)
        }
        Spacer(Modifier.height(14.dp))
        Text("Kish ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
        Text(if (newer != null) "Kish ${newer.name} is ready." else "New versions come straight from GitHub and pop up here and on your watch.",
            style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        Spacer(Modifier.height(14.dp))
        if (newer != null) PillAction("Update", { putOff = 0; app.updates.install(newer) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Download, light = true)
        else GhostPill(if (state == Updates.State.Checking) "Checking…" else "Check for updates", { app.updates.look(now = true) }, Modifier.fillMaxWidth(), enabled = state != Updates.State.Checking)
        (state as? Updates.State.Failed)?.takeIf { it.release == null }?.let { Spacer(Modifier.height(8.dp)); Note(it.why) }
    }
}

@Composable
private fun PhoneSection(screen: MainActivity, act: Actions) {
    val on = remember(screen.version) { PhoneActions(screen).allowed }
    SectionLabel("Phone")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Ice, from = GlowFrom.TopRight, strength = if (on) 0.5f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.PhoneAndroid, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (on) "Allowed" else "Not allowed", ok = on)
        }
        Spacer(Modifier.height(14.dp))
        Text("Music and directions", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
        Text("Say \"play Kannada songs\" or \"take me to Lalbagh\". Android needs \"Appear on top\" switched on so Kish can open other apps.",
            style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        Spacer(Modifier.height(14.dp))
        GhostPill("Open the phone setting", act.allowOpening, Modifier.fillMaxWidth())
    }
}

@Composable
private fun HermesSection(app: GlassesApp, act: Actions) {
    val link by app.link.collectAsState()
    val ok = link == Link.Online
    SectionLabel("Hermes")
    GlowCard(Modifier.fillMaxWidth(), glow = if (ok) Glows.Mint else Glows.Coral, from = GlowFrom.Bottom, strength = 0.3f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Dns, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(when (link) { Link.Online -> "Connected"; Link.Connecting -> "Connecting"; Link.Offline -> "Offline" }, ok = ok, warn = !ok)
        }
        Spacer(Modifier.height(14.dp))
        Text("Your Hermes", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
        Text(app.hermes.address.removePrefix("https://"), style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        Spacer(Modifier.height(8.dp))
        Text("By voice it can search the web and use its memory. It can't run commands or open files. Calls and texts are read back to you first and only go after you say yes.",
            style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostPill("Reconnect", { app.refresh() }, Modifier.weight(1f), enabled = link != Link.Connecting)
            GhostPill("Sign out", act.signOut, Modifier.weight(1f))
        }
    }
}

@Composable
private fun AiScreen(app: GlassesApp) {
    val link by app.link.collectAsState()
    val ai by app.ai.collectAsState()
    val language by app.settings.language.collectAsState()
    val ink = Look.ink
    LaunchedEffect(link) { if (link == Link.Online) app.loadAi() }
    val waiting = if (link == Link.Offline) "Offline" else "Checking…"

    ScreenTitle("AI", "The models your Hermes offers. Accounts and keys stay in Hermes.")
    GlowCard(Modifier.fillMaxWidth().height(200.dp), glow = Glows.Violet, from = GlowFrom.TopRight, strength = if (ai?.voiceReady == true) 0.9f else 0.4f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            MonoLabel("Voice model", icon = Icons.Outlined.GraphicEq, color = ink.onCard)
            ai?.let { StatusPill(if (it.voiceReady) "Active" else "Needs a ChatGPT sign-in", ok = it.voiceReady, warn = !it.voiceReady) }
        }
        Spacer(Modifier.weight(1f))
        Text(ai?.voice ?: waiting, style = MaterialTheme.typography.headlineMedium, color = ink.onCard, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("Listens and speaks", style = MaterialTheme.typography.bodySmall, color = ink.onCard.copy(alpha = 0.7f))
    }
    GlowCard(Modifier.fillMaxWidth().height(170.dp), glow = Glows.Coral, from = GlowFrom.BottomLeft, strength = 0.6f) {
        MonoLabel("Thinking model", icon = Icons.Outlined.Psychology, color = ink.onCard)
        Spacer(Modifier.weight(1f))
        Text(ai?.thinking ?: waiting, style = MaterialTheme.typography.headlineSmall, color = ink.onCard, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(ai?.provider?.let { "Through $it. Works out the answers" } ?: "Works out the answers", style = MaterialTheme.typography.bodySmall, color = ink.onCard.copy(alpha = 0.7f))
    }
    ModelPicker(app, link)
    SectionLabel("How Kish talks")
    GlowCard(Modifier.fillMaxWidth(), padding = 6.dp) {
        Language.entries.forEachIndexed { i, l ->
            if (i > 0) HorizontalDivider(color = ink.line, modifier = Modifier.padding(horizontal = 14.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable { app.settings.setLanguage(l) }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(l.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = ink.onCard)
                if (l == language) Icon(Icons.Filled.Check, contentDescription = "Chosen", tint = ink.tick, modifier = Modifier.size(20.dp))
            }
        }
    }
    Note("Used from your next call.")
}

/**
 * The floating tab bar: the current tab is a white ball resting in line with the icons, in a snug pocket pressed into
 * the bar. Tapping another tab lifts the ball out (the pocket closes), carries it across in a smooth arc, and the
 * pocket opens round it as it lands. The first and last tabs sit at the bar's rounded ends, so there the pocket fades
 * away and the ball rests in the bar like a normal button.
 *
 * Everything that moves is read from one animation inside drawing and graphics layers, so the bar never recomposes
 * mid-hop; that keeps it smooth.
 */
@Composable
fun FloatingNav(current: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val ink = Look.ink
    val haptics = rememberHaptics()
    val tabs = Tab.entries
    val travel = remember { Animatable(1f) }   // the hop, 0 → 1
    var from by remember { mutableStateOf(current.ordinal) }
    var to by remember { mutableStateOf(current.ordinal) }
    LaunchedEffect(current) {
        if (current.ordinal == to) return@LaunchedEffect
        from = if (travel.value < 0.5f) from else to // a tap mid-hop starts from the nearer tab
        to = current.ordinal
        travel.snapTo(0f)
        travel.animateTo(1f, tween(340, easing = androidx.compose.animation.core.CubicBezierEasing(0.45f, 0f, 0.2f, 1f)))
    }
    val landed by remember { derivedStateOf { travel.value >= 0.5f } } // which icon the ball shows

    val ballR = 22.dp
    val lift = 22.dp
    val above = 14.dp      // room over the bar for the hop
    val barH = 70.dp
    val inset = 16.dp
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(modifier.padding(horizontal = 22.dp).fillMaxWidth().height(above + barH)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = with(density) { maxWidth.toPx() }
            val ins = with(density) { inset.toPx() }
            val slotPx = (w - 2 * ins) / tabs.size
            fun cx(i: Int) = ins + slotPx * i + slotPx / 2
            fun progress() = travel.value.coerceIn(0f, 1f)
            fun ballX() = cx(from) + (cx(to) - cx(from)) * progress()
            // pocket depth: closes as the ball lifts, opens as it lands; none at the end tabs
            fun pocket(): Float {
                val hop = kotlin.math.sin(progress() * Math.PI.toFloat())
                val open = (1f - 1.7f * hop).coerceIn(0f, 1f)
                val x = ballX()
                val edge = (((x - cx(0)) / slotPx).coerceIn(0f, 1f) * ((cx(tabs.size - 1) - x) / slotPx).coerceIn(0f, 1f))
                    .let { kotlin.math.sqrt(it) }
                return open * edge
            }

            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val top = above.toPx()
                val r = ballR.toPx()
                val gap = 5.dp.toPx()
                val iconY = top + barH.toPx() / 2
                val bar = androidx.compose.ui.graphics.Path().apply {
                    addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, top, size.width, size.height, androidx.compose.ui.geometry.CornerRadius(32.dp.toPx())))
                }
                val shape = pocket().let { k ->
                    if (k <= 0.01f) bar else {
                        // a snug pocket: rounded shoulders at the top edge, straight walls a gap away from the ball,
                        // and a round bottom that wraps it; shallower while it opens or closes
                        val c = ballX()
                        val R = r + gap
                        val fil = 13.dp.toPx() * k
                        val bottom = top + (iconY + R - top) * k
                        val h = minOf(R, (bottom - top).coerceAtLeast(0.01f))
                        val pocketPath = androidx.compose.ui.graphics.Path().apply {
                            moveTo(c - R - fil, top - 1f)
                            quadraticBezierTo(c - R, top - 1f, c - R, top + fil)
                            lineTo(c - R, maxOf(top + fil, bottom - h))
                            arcTo(androidx.compose.ui.geometry.Rect(c - R, bottom - 2 * h, c + R, bottom), 180f, -180f, false)
                            lineTo(c + R, top + fil)
                            quadraticBezierTo(c + R, top - 1f, c + R + fil, top - 1f)
                            lineTo(c + R + fil, 0f); lineTo(c - R - fil, 0f); close()
                        }
                        androidx.compose.ui.graphics.Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, bar, pocketPath)
                    }
                }
                drawPath(shape, ink.raised.copy(alpha = 0.97f))
                drawPath(shape, ink.line, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
            // the icons; the current one lives in the ball instead (faded by the same animation)
            Row(Modifier.fillMaxWidth().height(barH).align(Alignment.BottomStart).padding(horizontal = inset)) {
                tabs.forEach { tab ->
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .clickable(remember { MutableInteractionSource() }, indication = null) { if (tab != current) haptics.tick(); onSelect(tab) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(tab.icon, contentDescription = tab.label, tint = ink.onCard2, modifier = Modifier.size(23.dp).graphicsLayer {
                            val t = progress()
                            alpha = when (tab.ordinal) {
                                to -> if (from == to) 0f else (1f - t * 2f).coerceIn(0f, 1f)
                                from -> (t * 2f - 1f).coerceIn(0f, 1f)
                                else -> 1f
                            }
                        })
                    }
                }
            }
            // the ball: moved by its layer only
            Box(
                Modifier
                    .offset(y = above + barH / 2 - ballR)
                    .size(ballR * 2)
                    .graphicsLayer {
                        val t = progress()
                        val hopK = kotlin.math.sin(t * Math.PI.toFloat())
                        translationX = ballX() - ballR.toPx()
                        translationY = -lift.toPx() * hopK
                        val sq = 1f + 0.04f * hopK
                        scaleY = sq; scaleX = 2f - sq
                    }
                    .clip(CircleShape)
                    .background(ink.onCard),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.animation.Crossfade(tabs[if (landed) to else from], animationSpec = tween(110), label = "ballIcon") {
                    Icon(it.icon, contentDescription = null, tint = Color(0xFF0A0A0B), modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
fun AppHeader(link: Link, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(buildAnnotatedString {
            append("Kish")
            withStyle(SpanStyle(color = Look.ink.live)) { append(".") }
        }, style = MaterialTheme.typography.headlineLarge, color = Look.ink.onCard)
        when (link) {
            Link.Online -> StatusPill("Online", ok = true)
            Link.Connecting -> StatusPill("Connecting", ok = false, warn = true)
                Link.Offline -> StatusPill("Offline", ok = false)
        }
    }
}

@Composable
fun HomeScreen(
    app: GlassesApp, mode: Mode, act: Actions,
    onOpenModes: () -> Unit, firstScreen: androidx.compose.ui.unit.Dp,
    onOpenMemory: () -> Unit,
) {
    val glassesName by app.glasses.name.collectAsState()
    val phase by Status.phase.collectAsState()
    val status = phase.voice
    val lines by Status.lines.collectAsState()
    val phrase by app.settings.phrase.collectAsState()
    val wake by app.settings.wake.collectAsState()
    val link by app.link.collectAsState()
    val resting by app.resting.collectAsState()
    val onTalk = { if (phase.inCall) act.hangUp() else act.talk() }
    val context = LocalContext.current
    val glassesBattery = remember(glassesName) { glassesName?.let { Battery.glasses(context)?.second } ?: -1 }
    val ink = Look.ink

    // 1 + 2: the first screen, exactly what fits above the tab bar: the voice card, then two glance tiles.
    val talking = phase.inCall
    val live = status == VoiceStatus.Listening || status == VoiceStatus.Speaking
    val glow = when (status) {
        VoiceStatus.Listening -> Glows.Magenta
        VoiceStatus.Speaking -> Glows.Violet
        VoiceStatus.Waiting, VoiceStatus.Starting -> Glows.Ice
        VoiceStatus.Off -> Glows.Violet
    }
    Column(Modifier.fillMaxWidth().height(firstScreen.coerceAtLeast(560.dp)), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    GlowCard(
        Modifier.fillMaxWidth().weight(1f), glow = glow, from = GlowFrom.Center,
        strength = when { live -> 1f; status != VoiceStatus.Off -> 0.75f; else -> 0.5f }, padding = 22.dp, driftMs = 36000, orbit = true,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            MonoLabel(when (status) {
                VoiceStatus.Off -> "Standby"
                VoiceStatus.Starting -> "Starting"
                VoiceStatus.Waiting -> if (phase == Phase.Resting) "Hands-free" else "Waiting for its name"
                VoiceStatus.Listening -> "Listening"
                VoiceStatus.Speaking -> "Speaking"
            }, icon = Icons.Outlined.GraphicEq, color = ink.onCard)
            StatusPill(if (glassesName != null) "Glasses" else "Phone", ok = glassesName != null)
        }
        Spacer(Modifier.weight(1f))
        // The centrepiece: what Kish is doing, then the settings you reach for most.
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
            val name by app.settings.name.collectAsState()
            val headline = when (status) {
                VoiceStatus.Off -> greeting(name)
                VoiceStatus.Starting -> "Getting ready"
                VoiceStatus.Waiting -> if (phase == Phase.Resting) "Resting" else if (phase == Phase.Watching) "Watching" else "Say \"${phrase.label}\""
                VoiceStatus.Listening -> if (phase == Phase.Thinking) "Thinking" else "Listening"
                VoiceStatus.Speaking -> "Speaking"
            }
            // The new state rises in as the old one lifts away.
            AnimatedContent(headline, transitionSpec = {
                (fadeIn(tween(320, 60, EaseOutSoft)) + slideInVertically(tween(420, easing = EaseOutSoft)) { it / 3 })
                    .togetherWith(fadeOut(tween(160)) + slideOutVertically(tween(220)) { -it / 4 })
            }, label = "headline", contentAlignment = Alignment.CenterStart) {
                Text(it, style = MaterialTheme.typography.displaySmall, color = ink.onCard)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = when (status) {
                    VoiceStatus.Off -> if (phase == Phase.Ending) "Ending the call" else if (wake) "Tap to talk, or say \"${phrase.label}\"" else "Tap to talk. Turn on hands-free in Devices."
                    VoiceStatus.Starting -> if (phase == Phase.Connecting) "Connecting the voice. If Hermes was asleep, give it a minute" else "Turning the microphone on"
                    VoiceStatus.Waiting -> resting?.label?.takeIf { phase == Phase.Resting } ?: "Kish wakes when you say its name"
                    VoiceStatus.Listening -> when {
                        phase == Phase.Thinking -> "Asking Hermes"
                        phase == Phase.Hearing -> "Let go on the watch, or pause, for the answer"
                        glassesName != null -> "Through your glasses"
                        else -> "Through the phone"
                    }
                    VoiceStatus.Speaking -> "Just talk to interrupt"
                },
                style = MaterialTheme.typography.bodyMedium, color = ink.onCard.copy(alpha = 0.66f), maxLines = 2,
            )
            Spacer(Modifier.height(28.dp))
            KishKnows(app, onOpenMemory)
        }
        Spacer(Modifier.weight(1f))
        VoiceLine(status, Modifier.fillMaxWidth().height(56.dp))
        Spacer(Modifier.height(4.dp))
        AnimatedContent(talking, transitionSpec = {
            (fadeIn(tween(300, 80)) + scaleIn(tween(360, easing = EaseOutSoft), initialScale = 0.85f)).togetherWith(fadeOut(tween(150)))
        }, label = "talkButton", modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { on ->
            if (on) StopButton(onTalk)
            else TalkButton(onTalk, enabled = phase != Phase.Ending)
        }
    }

    Row(Modifier.fillMaxWidth().height(158.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Glasses: a battery ring, like the reference's "Average glucose" dial.
        GlowCard(Modifier.weight(1f).fillMaxHeight(), glow = Glows.Mint, from = GlowFrom.BottomLeft, strength = if (glassesName != null) 0.75f else 0.3f, padding = 18.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                MonoLabel("Glasses", icon = Icons.Outlined.Visibility, color = ink.onCard)
                BatteryRing(glassesBattery.takeIf { it >= 0 }, connected = glassesName != null)
            }
            Spacer(Modifier.weight(1f))
            Text(if (glassesName != null) "Connected" else "Not on", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
            Text(glassesName ?: "Using the phone mic", style = MaterialTheme.typography.bodySmall, color = ink.onCard.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // Mode: its name and a row of dots, one per mode, the current one lit (the reference's "Variability").
        GlowCard(Modifier.weight(1f).fillMaxHeight(), glow = Glows.Magenta, from = GlowFrom.TopRight, strength = 0.6f, onClick = onOpenModes, padding = 18.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                MonoLabel("Mode", icon = Icons.Outlined.GridView, color = ink.onCard)
                Icon(Icons.Outlined.ChevronRight, contentDescription = "Change mode", tint = ink.onCard2, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(10.dp))
            // The current mode's own icon, the same one its card on the Modes tab shows.
            AnimatedContent(mode.icon, transitionSpec = {
                (fadeIn(tween(300)) + scaleIn(tween(400, easing = EaseOutSoft), initialScale = 0.7f)).togetherWith(fadeOut(tween(150)))
            }, label = "modeIcon") { IconBadge(it, bg = Color.Black.copy(alpha = 0.35f), size = 40.dp) }
            Spacer(Modifier.weight(1f))
            Text(mode.label, style = MaterialTheme.typography.titleLarge, color = ink.onCard, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Tap or say \"switch to…\"", style = MaterialTheme.typography.bodySmall, color = ink.onCard.copy(alpha = 0.6f), maxLines = 1)
        }
    }
    }

    // 3. The conversation, newest first
    Spacer(Modifier.height(96.dp)) // starts below the tab bar, so the first screen stays clean until you scroll
    SectionLabel(if (lines.isEmpty()) "Things to try" else "Conversation · ${lines.size}")
    if (lines.isEmpty()) {
        ErrandCards()
        GlowCard(Modifier.fillMaxWidth(), padding = 8.dp) {
            PromptSuggestionItem(Icons.Outlined.Visibility, "\"What am I looking at?\"", "Takes a photo with your glasses")
            PromptSuggestionItem(Icons.Outlined.RemoveRedEye, "\"Idu enu, nodi heli\"", "The same, in Kannada")
            PromptSuggestionItem(Icons.Outlined.Timer, "\"Set a timer for ten minutes\"", "Rings on your phone")
            PromptSuggestionItem(Icons.Outlined.SportsEsports, "\"What's my best move?\"", "Reads the chess board in front of you")
            PromptSuggestionItem(Icons.Outlined.TravelExplore, "\"Who won the F1 race today?\"", "Searches the web and sums it up")
        }
    } else {
        // Frosted glass over a slowly drifting wash of colour (references: the blurred-photo profile and casino cards).
        Box(Modifier.fillMaxWidth().ambientBackdrop()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                lines.takeLast(10).asReversed().forEachIndexed { i, line ->  // newest first, no scrolling needed
                    key(lines.size - i) { // keyed by position in the whole chat, so only new lines rise in
                        Box(Modifier.reveal(0)) { ChatLine(line, newest = i == 0) }
                    }
                }
            }
        }
    }
}

/** One line of the conversation as a glass bubble: Kish's clear on the left, yours tinted on the right. */
@Composable
fun ChatLine(line: Line, newest: Boolean) {
    val ink = Look.ink
    when (line.who) {
        Who.You -> Box(Modifier.fillMaxWidth().padding(start = 48.dp), contentAlignment = Alignment.CenterEnd) {
            Glass(shape = RoundedCornerShape(26.dp, 26.dp, 8.dp, 26.dp), tint = Glows.Magenta, padding = PaddingValues(horizontal = 18.dp, vertical = 13.dp)) {
                Text(line.text, style = MaterialTheme.typography.bodyLarge, color = ink.onCard)
            }
        }
        Who.App -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Glass(shape = PillShape, padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Text(line.text, style = MaterialTheme.typography.bodySmall, color = ink.onCard2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        else -> Box(Modifier.fillMaxWidth().padding(end = 36.dp), contentAlignment = Alignment.CenterStart) {
            Glass(shape = RoundedCornerShape(26.dp, 26.dp, 26.dp, 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KishOrb(live = newest)
                    Text("Kish", style = MaterialTheme.typography.labelLarge, color = ink.onCard)
                }
                Spacer(Modifier.height(8.dp))
                Text(line.text, style = MaterialTheme.typography.bodyLarge, color = ink.onCard.copy(alpha = 0.92f))
            }
        }
    }
}

/** Kish's little avatar: a glowing magenta-violet orb; the newest reply's orb slowly turns. */
@Composable
fun KishOrb(live: Boolean, size: androidx.compose.ui.unit.Dp = 22.dp) {
    val turn = rememberLoop(6_000, 360f, slow = true)
    Box(Modifier.size(size).graphicsLayer { rotationZ = if (live) turn.value else 0f }.clip(CircleShape).background(
        Brush.sweepGradient(listOf(Glows.Magenta.core, Glows.Violet.core, Glows.Ice.core, Glows.Magenta.core)),
    ), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size * 0.45f).clip(CircleShape).background(Color.White.copy(alpha = 0.85f)))
    }
}

@Composable
fun PromptSuggestionItem(icon: ImageVector, prompt: String, desc: String) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBadge(icon)
        Column(Modifier.weight(1f)) {
            Text(prompt, style = MaterialTheme.typography.titleSmall, color = Look.ink.onCard)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        }
    }
}

@Composable
fun ModesScreen(current: Mode, onSelect: (Mode) -> Unit) {
    val ink = Look.ink

    ScreenTitle("Modes", "What Kish helps with. Or just say \"switch to game mode\".")

    Mode.entries.chunked(2).forEachIndexed { row, pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEachIndexed { col, m ->
                val isSelected = m == current
                val glow = Glows.all[(row * 2 + col) % Glows.all.size]
                GlowCard(
                    Modifier.weight(1f).height(184.dp), glow = glow,
                    from = if (col == 0) GlowFrom.BottomLeft else GlowFrom.TopRight,
                    strength = if (isSelected) 1f else 0.35f, selected = isSelected, padding = 18.dp,
                    onClick = { onSelect(m) },
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                        IconBadge(m.icon, bg = Color.Black.copy(alpha = 0.35f), size = 40.dp)
                        AnimatedVisibility(isSelected, enter = scaleIn(spring(dampingRatio = 0.5f, stiffness = 500f)) + fadeIn(), exit = scaleOut() + fadeOut()) {
                            Box(Modifier.size(26.dp).clip(CircleShape).background(ink.onCard), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Check, contentDescription = "Current mode", tint = Color(0xFF0A0A0B), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(m.label, style = MaterialTheme.typography.titleMedium, color = ink.onCard)
                    Spacer(Modifier.height(4.dp))
                    Text(m.hint, style = MaterialTheme.typography.bodySmall, color = ink.onCard.copy(alpha = 0.7f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

}

@Composable
fun MemoryScreen(app: GlassesApp) {
    val scope = rememberCoroutineScope()
    val link by app.link.collectAsState()
    val facts by app.memories.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var factInput by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var editingId by remember { mutableStateOf<String?>(null) } // the memory being corrected, if any
    var editText by remember { mutableStateOf("") }
    val ink = Look.ink

    // The count, big
    GlowCard(Modifier.fillMaxWidth().height(230.dp), glow = Glows.Rose, from = GlowFrom.Center, strength = 0.8f) {
        MonoLabel("Memory", icon = Icons.Outlined.Psychology, color = ink.onCard)
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DotNumber(facts?.size?.toString() ?: "-", dot = 7.dp)
            Text("things Kish knows", style = MaterialTheme.typography.titleMedium, color = ink.onCard.copy(alpha = 0.8f))
        }
        Spacer(Modifier.height(10.dp))
        Text("Kept by your own Hermes and shared with all its chats.", style = MaterialTheme.typography.bodySmall, color = ink.onCard.copy(alpha = 0.7f))
    }

    // What Kish calls you
    val name by app.settings.name.collectAsState()
    var nameInput by remember { mutableStateOf(name) }
    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        SettingRow(Icons.Outlined.Person, "Your name", "How Kish greets you on Home.")
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RField(nameInput, { nameInput = it }, "Your first name", modifier = Modifier.weight(1f))
            GhostPill("Save", { app.settings.setName(nameInput) }, enabled = nameInput.trim() != name)
        }
    }

    // Add one
    GlowCard(Modifier.fillMaxWidth()) {
        Text("Remember something", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Spacer(Modifier.height(12.dp))
        RField(factInput, { factInput = it }, "I prefer dark roast coffee")
        Spacer(Modifier.height(12.dp))
        PillAction("Remember", light = true, icon = Icons.Outlined.Add, modifier = Modifier.fillMaxWidth(),
            loading = busy, enabled = factInput.isNotBlank() && link == Link.Online, onClick = {
                val text = factInput.trim()
                scope.launch {
                    statusMessage = try {
                        busy = true
                        app.hermes.remember(text)
                        factInput = ""
                        app.loadMemories()
                        "Done. It's in the list if Hermes thought it was worth keeping."
                    } catch (e: Exception) {
                        "Couldn't save: ${e.message}"
                    } finally { busy = false }
                }
            })
        statusMessage?.let { Spacer(Modifier.height(8.dp)); Note(it) }
    }

    // What's already saved
    val all = facts
    SectionLabel("Saved" + (all?.let { " · ${it.size}" } ?: ""), "Refresh") { app.refresh() }
    when {
        all == null -> Note(if (link == Link.Online) "Loading…" else "Memories show when Hermes is online.")
        all.isEmpty() -> Note("Nothing saved yet. Say \"remember that…\" or add something above.")
        else -> {
            if (all.size > 5) RField(filter, { filter = it }, "Search memories", leading = Icons.Outlined.Search)
            val shown = all.filter { filter.isBlank() || it.text.contains(filter.trim(), ignoreCase = true) }
            GlowCard(Modifier.fillMaxWidth(), padding = 6.dp) {
                shown.forEachIndexed { i, fact ->
                    if (i > 0) HorizontalDivider(color = ink.line, modifier = Modifier.padding(horizontal = 14.dp))
                    if (editingId == fact.id) {
                        // Correct a memory in place: tap Save, or Cancel to leave it as it was.
                        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                            RField(editText, { editText = it }, fact.text, singleLine = false)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GhostPill("Cancel", { editingId = null }, modifier = Modifier.weight(1f))
                                GhostPill("Save", {
                                    val text = editText.trim()
                                    scope.launch {
                                        statusMessage = try {
                                            app.hermes.correctMemory(fact.id, text)
                                            editingId = null
                                            app.loadMemories()
                                            "Updated."
                                        } catch (e: Exception) {
                                            "Couldn't update: ${e.message}"
                                        }
                                    }
                                }, modifier = Modifier.weight(1f), enabled = editText.isNotBlank() && editText.trim() != fact.text && link == Link.Online)
                            }
                        }
                        return@forEachIndexed
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(fact.text, style = MaterialTheme.typography.bodyMedium, color = ink.onCard, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
                        IconButton(onClick = { editingId = fact.id; editText = fact.text }) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Edit this", tint = ink.onCard3, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = {
                            scope.launch {
                                statusMessage = try {
                                    app.hermes.forgetMemory(fact.id)
                                    app.loadMemories()
                                    "Forgotten."
                                } catch (e: Exception) {
                                    "Couldn't forget: ${e.message}"
                                }
                            }
                        }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Forget this", tint = ink.onCard3, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                if (shown.isEmpty()) Text("No match.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = ink.onCard2)
            }
        }
    }
    SeenSection(app)
}

@Composable
fun GlassesCameraSection(screen: MainActivity, actions: Actions) {
    val registration by GlassesCamera.registration.collectAsState()
    val nearbyGranted by GlassesCamera.nearbyGranted.collectAsState()
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var message by remember { mutableStateOf("") }
    var needsUpdate by remember { mutableStateOf(false) }
    val registered = registration == RegistrationState.REGISTERED
    val ink = Look.ink

    LaunchedEffect(Unit) {
        GlassesCamera.latestPhotoFlow.collect { jpeg ->
            if (jpeg != null) {
                photo = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                message = "Latest photo (${jpeg.size / 1024} KB)"
            }
        }
    }

    SectionLabel("Glasses")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Mint, from = GlowFrom.TopRight, strength = if (registered) 0.55f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.CameraAlt, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (registered) "Connected" else "Not connected", ok = registered, warn = !registered)
        }
        Spacer(Modifier.height(14.dp))
        Text("Glasses camera", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Text("Lets Kish see what you see, through the Meta AI app.", style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        Spacer(Modifier.height(14.dp))

        if (!nearbyGranted) {
            Surface(shape = RoundedCornerShape(20.dp), color = Look.status.warningContainer) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Allow Nearby devices", style = MaterialTheme.typography.titleSmall, color = Look.status.onWarningContainer)
                    Text("Android needs this so Kish can find the glasses again after Bluetooth drops. Without it the camera stops working after a while.",
                        style = MaterialTheme.typography.bodySmall, color = Look.status.onWarningContainer)
                    GhostPill("Allow", actions.connectGlasses)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (!registered) {
            PillAction("Connect glasses", actions.connectGlasses, Modifier.fillMaxWidth(), light = true, icon = Icons.Outlined.Bluetooth,
                loading = registration == RegistrationState.REGISTERING)
            Spacer(Modifier.height(8.dp))
            Note("In the Meta AI app, turn on Developer Mode first: Settings → App info → tap the version 5 times.")
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostPill("Allow camera", actions.allowCamera, Modifier.weight(1f))
                PillAction("Test photo", light = true, icon = Icons.Outlined.CameraAlt, modifier = Modifier.weight(1f), onClick = {
                    message = "Taking a photo…"
                    scope.launch {
                        message = try {
                            val jpeg = GlassesCamera.takePhoto()
                            photo = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                            needsUpdate = false
                            "Took a photo (${jpeg.size / 1024} KB)"
                        } catch (e: CameraException) {
                            needsUpdate = e.needsGlassesUpdate
                            "Error: ${e.message}"
                        } catch (e: Exception) {
                            "Error: ${e.message}"
                        }
                    }
                })
            }
        }

        if (message.isNotEmpty()) { Spacer(Modifier.height(10.dp)); Note(message) }
        val trace by GlassesCamera.trace.collectAsState()
        if (message.startsWith("Error") && trace.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            MonoLabel("What happened")
            Spacer(Modifier.height(4.dp))
            Text(trace.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        }
        if (needsUpdate) { Spacer(Modifier.height(8.dp)); GhostPill("Update the glasses' software", actions.updateGlasses) }
        photo?.let {
            Spacer(Modifier.height(12.dp))
            androidx.compose.foundation.Image(
                bitmap = it.asImageBitmap(), contentDescription = "Latest glasses photo",
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)), contentScale = ContentScale.FillWidth,
            )
        }
    }
}

@Composable
fun TvRemoteSection(app: GlassesApp) {
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf(app.tv.pairedHost ?: "") }
    var code by remember { mutableStateOf("") }
    var note by remember {
        mutableStateOf(app.tv.pairedHost?.let { "Paired with the TV at $it." } ?: "Not paired yet.")
    }
    var pairing by remember { mutableStateOf<TvRemote.Pairing?>(null) }
    val paired = app.tv.pairedHost != null
    val ink = Look.ink

    fun send(label: String, key: Int) {
        scope.launch {
            note = try {
                app.tv.run(host, listOf(TvRemote.Op.Key(key)))
                "Sent $label"
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
        }
    }

    SectionLabel("TV")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Violet, from = GlowFrom.BottomLeft, strength = if (paired) 0.55f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Tv, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (paired) "Paired" else "Not paired", ok = paired)
        }
        Spacer(Modifier.height(14.dp))
        Text("Android / Google TV", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Text("The phone is the remote, so the TV works without a computer.", style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        Spacer(Modifier.height(14.dp))

        if (paired) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                RoundIcon(Icons.Outlined.PowerSettingsNew, "Power", { send("Power", 26) }, size = 56.dp)
                RoundIcon(Icons.Outlined.Home, "Home", { send("Home", 3) }, size = 56.dp)
                RoundIcon(Icons.Outlined.PlayArrow, "Play or pause", { send("Play/Pause", 85) }, size = 56.dp, selected = true)
                RoundIcon(Icons.Outlined.VolumeDown, "Volume down", { send("Volume down", 25) }, size = 56.dp)
                RoundIcon(Icons.Outlined.VolumeUp, "Volume up", { send("Volume up", 24) }, size = 56.dp)
            }
            Spacer(Modifier.height(14.dp))
        }

        val port by app.settings.consolePort.collectAsState()
        MonoLabel("PlayStation or Xbox is on")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (1..4).forEach { n -> Chip("HDMI $n", port == n, { app.settings.setConsolePort(if (port == n) 0 else n) }, Modifier.weight(1f)) }
        }
        Spacer(Modifier.height(14.dp))
        RField(host, { host = it.trim() }, "192.168.1.20", label = "TV's IP address (Settings → Network)")
        Spacer(Modifier.height(10.dp))
        if (pairing == null) {
            (if (paired) GhostPillFn else LightPillFn)(if (paired) "Pair again" else "Pair with TV", host.isNotBlank()) {
                note = "Connecting to the TV…"
                scope.launch {
                    note = try {
                        pairing = app.tv.startPairing(host)
                        "Type the 6-character code shown on the TV."
                    } catch (e: Exception) {
                        "Failed: ${e.message}"
                    }
                }
            }
        } else {
            RField(code, { code = it.uppercase().take(6) }, "A1B2C3", label = "Code on the TV")
            Spacer(Modifier.height(10.dp))
            PillAction("Confirm", light = true, enabled = code.length == 6, modifier = Modifier.fillMaxWidth(), onClick = {
                val p = pairing ?: return@PillAction
                scope.launch {
                    note = try {
                        p.finish(code)
                        "Paired. The phone now controls the TV directly."
                    } catch (e: Exception) {
                        "Pairing failed: ${e.message}"
                    }
                    pairing = null
                    code = ""
                }
            })
        }
        Spacer(Modifier.height(8.dp))
        Note(note)
    }
}

private val LightPillFn: @Composable (String, Boolean, () -> Unit) -> Unit = { text, enabled, onClick ->
    PillAction(text, onClick, Modifier.fillMaxWidth(), light = true, enabled = enabled)
}
private val GhostPillFn: @Composable (String, Boolean, () -> Unit) -> Unit = { text, enabled, onClick ->
    GhostPill(text, onClick, Modifier.fillMaxWidth(), enabled = enabled)
}

/** "Good morning, Sam" by the phone's clock: morning 5–12, afternoon 12–17, evening 17–22, then late night. */
@Composable
fun greeting(name: String): String {
    var hour by remember { mutableStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        }
    }
    val part = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Up late"
    }
    return if (name.isBlank()) "$part." else "$part,\n$name."
}

/** "my dog's name is max" → "Your dog's name is max": memories are saved in the user's words; Home speaks to them. */
fun toSecondPerson(fact: String): String {
    var t = " " + fact.trim().removeSuffix(".") + " "
    // Facts the brain picked up itself say "The user …": "The user lives in Pune" → "You live in Pune".
    t = Regex("""(?i) (?:the )?user's """).replace(t, " your ")
    t = Regex("""(?i) (?:the )?user (is|was|has) """).replace(t) { m ->
        " you " + when (m.groupValues[1].lowercase()) { "is" -> "are"; "was" -> "were"; else -> "have" } + " "
    }
    t = Regex("""(?i) (?:the )?user (\w+) """).replace(t) { m ->
        val v = m.groupValues[1]
        val base = when {
            v.endsWith("ies") -> v.dropLast(3) + "y"                                     // studies → study
            Regex("(sh|ch|x|o|ss)es$").containsMatchIn(v) -> v.dropLast(2)              // watches → watch, goes → go
            v.endsWith("s") && !v.endsWith("ss") -> v.dropLast(1)                         // lives → live
            else -> v
        }
        " you $base "
    }
    t = Regex("""(?i) (?:the )?user """).replace(t, " you ")
    listOf(
        " i am " to " you are ", " i'm " to " you're ", " i've " to " you've ", " i'll " to " you'll ", " i was " to " you were ",
        " i " to " you ", " my " to " your ", " me " to " you ", " mine " to " yours ", " myself " to " yourself ",
    ).forEach { (a, b) -> t = t.replace(a, b, ignoreCase = true) }
    return t.trim().replaceFirstChar { it.uppercase() }
}

/**
 * The heart of Home: what Kish knows about you, one memory at a time, gently cycling. A dot-matrix count of
 * everything it remembers sits on top; tap to open Memory. Loads when the brain is online and every few minutes.
 */
@Composable
fun KishKnows(app: GlassesApp, onOpen: () -> Unit) {
    val ink = Look.ink
    val link by app.link.collectAsState()
    val saved by app.memories.collectAsState()
    val facts = remember(saved) { saved?.map { toSecondPerson(it.text) } }
    val list = facts.orEmpty()
    var i by remember { mutableStateOf(0) }
    val moving = LocalMoving.current
    LaunchedEffect(list) { i = 0 }
    LaunchedEffect(list, moving) {
        while (moving && list.size > 1) {
            kotlinx.coroutines.delay(5200) // long enough to type it out and read it
            i = (i + 1) % list.size
        }
    }
    val line = when {
        link == Link.Offline && facts == null -> "Your memories show when Hermes is online"
        facts == null -> "Remembering…"
        list.isEmpty() -> "Nothing yet. Say \"remember that…\""
        else -> list[i % list.size]
    }
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Surface(
        onClick = { haptics.tick(); onOpen() }, shape = RoundedCornerShape(26.dp), color = Color.Black.copy(alpha = 0.32f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)), interactionSource = source,
        modifier = Modifier.pressScale(source, 0.97f).fillMaxWidth(),
    ) {
        // The sky fills the whole card; the label sits on top and the memory types out in the middle of it.
        Box(Modifier.fillMaxWidth().height(200.dp)) {
            MemoryConstellation(count = maxOf(list.size, 5), active = if (list.isEmpty()) -1 else i % list.size,
                modifier = Modifier.matchParentSize())
            MonoLabel(
                "Kish's brain has identified" + (facts?.let { " · ${it.size}" } ?: ""), icon = Icons.Outlined.Psychology,
                color = ink.onCard.copy(alpha = 0.8f), modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp),
            )
            Box(
                Modifier.align(Alignment.Center).padding(top = 14.dp).fillMaxWidth().height(104.dp).drawBehind {
                    val c = center
                    val r = size.height * 0.62f
                    withTransform({ scale(2.4f, 1f, c) }) {
                        drawCircle(Brush.radialGradient(listOf(Color(0xFF08080B).copy(alpha = 0.88f), Color(0xFF08080B).copy(alpha = 0.6f), Color.Transparent),
                            center = c, radius = r), r, c)
                    }
                },
            )
            TypedLine(line, Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 22.dp).padding(top = 14.dp))
        }
    }
}

/** One point of the brain mesh: where it sits (x back→front is -1…1 left to right, y top -1 → bottom 1), its depth
 * for the gentle 3D rock, its colour by region, and whether it can hold a memory. */
private class BrainPoint(val x: Float, val y: Float, val z: Float, val color: Color, val cortex: Boolean)

private val CORTEX_OUTLINE = listOf( // side view, the front on the left (like the reference)
    -0.92f to 0.14f, -0.99f to -0.12f, -0.91f to -0.46f, -0.71f to -0.73f, -0.41f to -0.91f, -0.06f to -0.98f,
    0.30f to -0.93f, 0.60f to -0.76f, 0.83f to -0.49f, 0.96f to -0.16f, 0.98f to 0.13f, 0.88f to 0.37f,
    0.62f to 0.44f, 0.36f to 0.41f, 0.12f to 0.54f, -0.20f to 0.62f, -0.46f to 0.55f, -0.61f to 0.38f,
    -0.63f to 0.21f, -0.80f to 0.22f,
)

private fun insideOutline(x: Float, y: Float): Boolean {
    var inside = false
    var j = CORTEX_OUTLINE.size - 1
    for (i in CORTEX_OUTLINE.indices) {
        val (xi, yi) = CORTEX_OUTLINE[i]; val (xj, yj) = CORTEX_OUTLINE[j]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

/** How far (x, y) is inside the side-view outline: 0 at the edge, growing toward the middle. */
private fun depthInside(x: Float, y: Float): Float {
    var best = Float.MAX_VALUE
    for (i in CORTEX_OUTLINE.indices) {
        val (x0, y0) = CORTEX_OUTLINE[i]; val (x1, y1) = CORTEX_OUTLINE[(i + 1) % CORTEX_OUTLINE.size]
        val dx = x1 - x0; val dy = y1 - y0
        val t = (((x - x0) * dx + (y - y0) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
        val ex = x0 + t * dx - x; val ey = y0 + t * dy - y
        best = minOf(best, ex * ex + ey * ey)
    }
    return kotlin.math.sqrt(best)
}

/**
 * Builds the brain once, as a 3D shape like the filmed one: two hemispheres, each a domed shell whose width follows
 * how deep a point sits inside the side-view outline (thin at the rim, widest in the middle), a narrow groove where they
 * meet, gentle folds on the surface, a wide cerebellum under the back and a round stem. x = back→front, y = down,
 * z = left/right. Then links each point to its nearest neighbours in 3D.
 */
private fun buildBrain(): Pair<List<BrainPoint>, List<Pair<Int, Int>>> {
    val rnd = java.util.Random(11)
    val pts = mutableListOf<BrainPoint>()
    val yellow = Color(0xFFF7D65A); val orange = Color(0xFFF59E4C); val coral = Color(0xFFFF6A5C)
    val cyan = Color(0xFF4FD1E8); val blue = Color(0xFF6B8BFF)
    fun regionColor(x: Float, y: Float) = when {
        y > 0.22f -> coral                      // temporal lobe
        x < -0.25f -> yellow                    // frontal
        x > 0.62f -> coral.copy(green = 0.55f)  // occipital
        else -> orange                          // parietal
    }
    val groove = 0.035f   // half the gap between the hemispheres
    val half = 0.66f      // a hemisphere's greatest width
    // Top and bottom of the outline at each x, for the cross-section seen from the front.
    val columns = (0..40).associateWith { c ->
        val x = -1f + c * 0.05f
        val ys = (0..200).map { -1f + it * 0.01f }.filter { insideOutline(x, it) }
        if (ys.isEmpty()) null else ys.first() to ys.last()
    }
    // A hemisphere seen from the front (coronal section): curving into the groove at the top, widest a little below
    // the middle, a broad underside; narrower toward the front and back ends; gentle folds on the surface.
    fun width(x: Float, y: Float): Float {
        val (top, bottom) = columns[((x + 1f) / 0.05f).toInt().coerceIn(0, 40)] ?: return 0f
        val v = ((y - top) / (bottom - top).coerceAtLeast(0.05f)).coerceIn(0f, 1f)
        val profile = if (v < 0.6f) 0.32f + 0.68f * kotlin.math.sin(v / 0.6f * 1.5708f).let { Math.pow(it.toDouble(), 0.6).toFloat() }
            else 1f - 0.3f * ((v - 0.6f) / 0.4f).let { it * it }
        val ends = kotlin.math.sqrt((1f - x * x * 0.85f).coerceIn(0.12f, 1f))
        val folds = 1f + 0.05f * kotlin.math.sin(11f * x + 3f * y) * kotlin.math.sin(9f * y - 2f * x)
        return profile * ends * folds
    }
    // the outer (lateral) surface of both hemispheres, a jittered grid over the side outline
    var gy = -1f
    while (gy <= 0.7f) {
        var gx = -1f
        while (gx <= 1f) {
            for (side in listOf(-1f, 1f)) {
                val x = gx + (rnd.nextFloat() - 0.5f) * 0.07f
                val y = gy + (rnd.nextFloat() - 0.5f) * 0.07f
                if (insideOutline(x, y)) pts += BrainPoint(x, y, side * (groove + half * width(x, y)), regionColor(x, y), cortex = true)
            }
            gx += 0.1f
        }
        gy += 0.095f
    }
    // the inner (medial) walls facing each other across the groove, sparser
    gy = -0.95f
    while (gy <= 0.5f) {
        var gx = -0.95f
        while (gx <= 0.95f) {
            for (side in listOf(-1f, 1f)) if (insideOutline(gx, gy) && depthInside(gx, gy) > 0.06f && rnd.nextFloat() < 0.5f)
                pts += BrainPoint(gx, gy, side * groove, regionColor(gx, gy).copy(alpha = 0.35f), cortex = false)
            gx += 0.2f
        }
        gy += 0.2f
    }
    // the dividing groove along the top, a little below the crowns, so from the front it dips between the two halves
    var mx = -0.95f
    while (mx <= 0.95f) {
        val col = columns[((mx + 1f) / 0.05f).toInt().coerceIn(0, 40)]
        if (col != null) for (side in listOf(-1f, 1f)) for (drop in listOf(0.07f, 0.16f)) {
            val y = col.first + drop
            pts += BrainPoint(mx, y, side * (groove + 0.04f * (1 - drop * 3)), regionColor(mx, y).copy(alpha = 0.55f), cortex = false)
        }
        mx += 0.07f
    }
    // the underside: from each hemisphere's broad bottom edge back in to the groove
    var fx = -0.9f
    while (fx <= 0.9f) {
        val col = columns[((fx + 1f) / 0.05f).toInt().coerceIn(0, 40)]
        if (col != null) {
            val y = col.second - 0.02f
            val wide = groove + half * width(fx, y)
            for (side in listOf(-1f, 1f)) for (f in listOf(0.3f, 0.6f))
                pts += BrainPoint(fx, y + 0.02f * f, side * (groove + (wide - groove) * f), regionColor(fx, y), cortex = false)
        }
        fx += 0.1f
    }
    // the cerebellum: a wide, flattened ball under the back
    repeat(70) { k ->
        val yy = 1f - 2f * (k + 0.5f) / 70f; val rr = kotlin.math.sqrt(1f - yy * yy); val a = k * 2.399963f
        pts += BrainPoint(0.6f + kotlin.math.cos(a) * rr * 0.3f, 0.64f + yy * 0.17f, kotlin.math.sin(a) * rr * 0.5f,
            if (k % 3 == 0) blue else cyan, cortex = false)
    }
    // the stem: a short round column
    for (k in 0 until 7) for (a in 0 until 4) {
        val ang = a * 1.5708f + k * 0.6f
        pts += BrainPoint(0.25f + k * 0.012f + kotlin.math.cos(ang) * 0.06f, 0.6f + k * 0.07f, kotlin.math.sin(ang) * 0.08f, blue, cortex = false)
    }

    fun d2(a: Int, b: Int) = (pts[a].x - pts[b].x).let { it * it } + (pts[a].y - pts[b].y).let { it * it } + (pts[a].z - pts[b].z).let { it * it }
    val set = mutableSetOf<Pair<Int, Int>>()
    pts.indices.forEach { a -> pts.indices.filter { it != a }.sortedBy { d2(a, it) }.take(4).forEach { b -> set += minOf(a, b) to maxOf(a, b) } }
    while (true) {
        val seen = BooleanArray(pts.size); val queue = ArrayDeque(listOf(0)); seen[0] = true
        val adj = Array(pts.size) { mutableListOf<Int>() }.also { g -> set.forEach { (a, b) -> g[a] += b; g[b] += a } }
        while (queue.isNotEmpty()) { val n = queue.removeFirst(); adj[n].forEach { if (!seen[it]) { seen[it] = true; queue.addLast(it) } } }
        if (seen.all { it }) break
        val (a, b) = pts.indices.filter { seen[it] }.flatMap { x -> pts.indices.filter { !seen[it] }.map { y -> x to y } }.minBy { (x, y) -> d2(x, y) }
        set += minOf(a, b) to maxOf(a, b)
    }
    return pts to set.toList()
}

private const val DEPTHS = 5

/**
 * Kish's brain: a side-view brain drawn as a mesh of points and links (front on the left, the cerebellum tucked
 * under the back, the stem below), coloured by region and rocking gently in 3D. Some points hold memories. To recall
 * one, a spark runs along the links from the last memory to the next, which then lights up; the line of text arrives
 * with it ([TypedLine] waits for the spark).
 */
@Composable
fun MemoryConstellation(count: Int, active: Int, modifier: Modifier = Modifier) {
    val ink = Look.ink
    val (nodes, links) = remember { buildBrain() }
    val total = nodes.size
    val adjacency = remember { Array(total) { mutableListOf<Int>() }.also { g -> links.forEach { (a, b) -> g[a] += b; g[b] += a } } }
    val memoryNode = remember(count) {
        val cortex = nodes.indices.filter { nodes[it].cortex }
        List(count) { k -> cortex[(k * 53 + 7) % cortex.size] } // spread over the cortex
    }
    // The hop-by-hop route between two points along the links (breadth-first).
    fun route(from: Int, to: Int): List<Int> {
        if (from == to) return listOf(to)
        val prev = IntArray(total) { -1 }.also { it[from] = from }
        val queue = ArrayDeque(listOf(from))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n == to) break
            adjacency[n].forEach { m -> if (prev[m] < 0) { prev[m] = n; queue.addLast(m) } }
        }
        val path = mutableListOf(to)
        while (path.last() != from && prev[path.last()] >= 0) path += prev[path.last()]
        return path.reversed()
    }

    val spin by rememberLoop(20_000, (2 * Math.PI).toFloat())
    val memories = remember(memoryNode) { memoryNode.toSet() }
    val proj = remember { FloatArray(total * 3) }
    val lines = remember { FloatArray(links.size * 4) }
    val colours = remember { IntArray(total) { nodes[it].color.toArgb() } }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val target = if (active >= 0) memoryNode[active % memoryNode.size] else -1
    var path by remember { mutableStateOf(listOf<Int>()) }
    val travel = remember { Animatable(1f) }   // the spark's progress along the route
    val trail = remember { Animatable(0f) }    // the route's light, fading after arrival
    val arrive = remember { Animatable(1f) }   // the new point's glow, building up while its text types
    var lit by remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        if (target < 0) return@LaunchedEffect
        val from = if (lit >= 0) lit else target
        // Reset everything before the new route is drawn, so the old one never flashes.
        travel.snapTo(0f); trail.snapTo(1f); arrive.snapTo(0f)
        path = route(from, target)
        lit = target
        // Always one second, whatever the number of hops, so the text (which waits ~1.1 s) starts as it lands.
        travel.animateTo(1f, tween(1000, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        launch { trail.animateTo(0f, tween(900)) }
        arrive.animateTo(1f, tween(1400, easing = EaseOutSoft))
    }
    val glowing by rememberLoop(1_800)

    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sc = minOf(w * 0.30f, h * 0.36f)
        val cx = w / 2
        val cy = h * 0.56f
        // a full turn about the vertical axis every 20 s
        val yaw = spin
        val glow = 0.85f - 0.15f * kotlin.math.cos(glowing * 2 * Math.PI.toFloat())
        val cosY = kotlin.math.cos(yaw); val sinY = kotlin.math.sin(yaw)
        val pitch = 0.22f // looking down a little, so the top of the brain shows as it turns
        val cosP = kotlin.math.cos(pitch); val sinP = kotlin.math.sin(pitch)
        nodes.forEachIndexed { i, n ->
            val x1 = n.x * cosY + n.z * sinY
            val z1 = -n.x * sinY + n.z * cosY
            val y2 = n.y * cosP + z1 * sinP
            val z2 = -n.y * sinP + z1 * cosP
            val k = 1f / (2.8f - z2) * 2.8f
            proj[i * 3] = cx + x1 * sc * 1.12f * k
            proj[i * 3 + 1] = cy + y2 * sc * k
            proj[i * 3 + 2] = z2
        }
        fun at(n: Int) = Offset(proj[n * 3], proj[n * 3 + 1])
        fun depth(n: Int) = ((proj[n * 3 + 2] + 0.8f) / 1.6f).coerceIn(0f, 1f) // 0 = far, 1 = near
        val canvas = drawContext.canvas.nativeCanvas

        // the links, in a few steps of depth, each step drawn in one go
        for (step in 0 until DEPTHS) {
            var used = 0
            for (l in links.indices) {
                val (a, b) = links[l]
                val d = (depth(a) + depth(b)) / 2
                if (minOf((d * DEPTHS).toInt(), DEPTHS - 1) != step) continue
                lines[used++] = proj[a * 3]; lines[used++] = proj[a * 3 + 1]; lines[used++] = proj[b * 3]; lines[used++] = proj[b * 3 + 1]
            }
            val d = (step + 0.5f) / DEPTHS
            paint.color = Color(0xFF9DB4D8).copy(alpha = 0.04f + 0.12f * d).toArgb()
            paint.strokeWidth = (0.4f + 0.4f * d).dp.toPx()
            canvas.drawLines(lines, 0, used, paint)
        }
        // the spark's trail along the route
        if (path.size > 1) {
            val segs = path.size - 1
            val pos = travel.value * segs
            for (sIdx in 0 until segs) {
                val f = (pos - sIdx).coerceIn(0f, 1f)
                if (f <= 0f) break
                val a = at(path[sIdx]); val b = at(path[sIdx + 1])
                drawLine(ink.tick.copy(alpha = 0.7f * trail.value), a, a + (b - a) * f, strokeWidth = 1.6.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            if (travel.value < 1f) {
                val sIdx = pos.toInt().coerceAtMost(segs - 1)
                val a = at(path[sIdx]); val b = at(path[sIdx + 1])
                val head = a + (b - a) * (pos - sIdx).coerceIn(0f, 1f)
                drawCircle(Brush.radialGradient(listOf(Color.White, ink.tick.copy(alpha = 0.6f), ink.tick.copy(alpha = 0f)), center = head, radius = 9.dp.toPx()), 9.dp.toPx(), head)
            }
        }
        // points, far ones first, in their region's colour
        for (near in 0..1) for (n in nodes.indices) { // far half first
            if ((proj[n * 3 + 2] >= 0f) != (near == 1)) continue
            if (n == lit && travel.value >= 1f) {
                val p = at(n)
                val g = arrive.value
                val r = (10f + 14f * g).dp.toPx()
                drawCircle(Brush.radialGradient(listOf(ink.tick.copy(alpha = 0.6f * g * glow), Color.Transparent), center = p, radius = r), r, p)
                drawCircle(Color.White, (2.4f + 1.6f * g).dp.toPx(), p)
            } else {
                val d = depth(n)
                paint.color = (colours[n] and 0xFFFFFF) or (((0.35f + 0.6f * d) * 255).toInt() shl 24)
                canvas.drawCircle(proj[n * 3], proj[n * 3 + 1], ((if (n in memories) 2.0f else 1.0f) + 0.7f * d).dp.toPx(), paint)
            }
        }
    }
}

/** Types the line out letter by letter; a new line wipes the old one first. */
@Composable
fun TypedLine(text: String, modifier: Modifier = Modifier) {
    val ink = Look.ink
    var shown by remember { mutableStateOf(0) }
    var current by remember { mutableStateOf("") }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(text) {
        // the old line fades out gently, then the new one types in as the spark lands
        if (current.isNotEmpty() && shown > 0) fade.animateTo(0f, tween(420, easing = EaseOutSoft))
        current = text
        shown = 0
        fade.snapTo(1f)
        kotlinx.coroutines.delay(680) // with the fade, ~1.1 s: the spark reaches its node first
        while (shown < text.length) {
            kotlinx.coroutines.delay(if (text[shown] == ' ') 18 else 28)
            shown++
        }
    }
    Text(
        current.take(shown),
        style = MaterialTheme.typography.titleLarge.copy(
            shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.9f), blurRadius = 18f), // stays crisp over the cluster
        ),
        color = ink.onCard, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier.graphicsLayer { alpha = fade.value },
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/**
 * The voice line: a wave across the whole card, tapered at both ends. A calm, thin line on standby, a slow swell
 * while waiting for its name, a steady ripple while listening, and full, quick waves while Kish speaks. Two softer
 * echoes run out of phase behind it. It shows the state, not the actual sound level.
 */
@Composable
fun VoiceLine(status: VoiceStatus, modifier: Modifier = Modifier) {
    val ink = Look.ink
    val energy by animateFloatAsState(when (status) {
        VoiceStatus.Speaking -> 1f
        VoiceStatus.Listening -> 0.45f
        VoiceStatus.Waiting, VoiceStatus.Starting -> 0.22f
        else -> 0.05f
    }, tween(700, easing = EaseOutSoft), label = "energy")
    val speed = if (status == VoiceStatus.Speaking) 900 else if (status == VoiceStatus.Listening) 1500 else 4200
    val t by rememberLoop(speed, (2 * Math.PI).toFloat())
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val mid = size.height / 2
        val amp = size.height * 0.46f * energy
        fun wave(phase: Float, scale: Float, freq: Float): androidx.compose.ui.graphics.Path {
            val path = androidx.compose.ui.graphics.Path()
            var x = 0f
            while (x <= w) {
                val env = kotlin.math.sin(x / w * Math.PI.toFloat()).let { it * it } // tapered ends
                val y = mid + amp * scale * env * (kotlin.math.sin(x / w * freq - t * 2f + phase) * 0.75f + kotlin.math.sin(x / w * freq * 0.45f + t + phase) * 0.25f)
                if (x == 0f) path.moveTo(x, y) else path.lineTo(x, y)
                x += 3f
            }
            return path
        }
        val round = androidx.compose.ui.graphics.StrokeCap.Round
        drawPath(wave(2.1f, 0.6f, 14f), ink.live.copy(alpha = 0.35f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.4.dp.toPx(), cap = round))
        drawPath(wave(4.2f, 0.4f, 22f), Glows.Violet.core.copy(alpha = 0.4f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx(), cap = round))
        drawPath(wave(0f, 1f, 18f), Brush.horizontalGradient(listOf(ink.tick.copy(alpha = 0.2f), ink.tick, ink.onCard, ink.tick, ink.tick.copy(alpha = 0.2f))),
            style = androidx.compose.ui.graphics.drawscope.Stroke(2.2.dp.toPx(), cap = round))
    }
}

/**
 * The voice card's button: a compact centred capsule with an icon and a word, so it reads as a button, not a slider.
 * "Talk to Kish" is white; while Kish is on it becomes a glassy "Stop". A soft ring breathes out of it.
 */
@Composable
private fun VoiceButton(label: String, icon: @Composable () -> Unit, light: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val ink = Look.ink
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    val breathe by rememberLoop(2_000)
    Box(Modifier.height(84.dp), contentAlignment = Alignment.Center) {
        Surface(
            onClick = { haptics.click(); onClick() }, enabled = enabled, shape = PillShape,
            color = if (light) ink.onCard.copy(alpha = if (enabled) 1f else 0.3f) else Color.White.copy(alpha = 0.1f),
            border = if (light) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)), interactionSource = source,
            modifier = Modifier.pressScale(source, 0.94f).height(52.dp).drawBehind {
                if (!enabled) return@drawBehind
                // the breathing ring, a capsule a little larger each beat
                val grow = 12.dp.toPx() * breathe
                drawRoundRect(Color.White.copy(alpha = 0.26f * (1 - breathe)), topLeft = Offset(-grow, -grow),
                    size = androidx.compose.ui.geometry.Size(size.width + grow * 2, size.height + grow * 2),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2 + grow),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            },
        ) {
            Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                icon()
                Text(label, style = MaterialTheme.typography.labelLarge, color = if (light) Color(0xFF0A0A0B) else ink.onCard)
            }
        }
    }
}

@Composable
fun TalkButton(onClick: () -> Unit, enabled: Boolean) = VoiceButton("Talk to Kish", {
    Icon(Icons.Outlined.Mic, contentDescription = null, tint = Color(0xFF0A0A0B), modifier = Modifier.size(20.dp))
}, light = true, enabled = enabled, onClick = onClick)

@Composable
fun StopButton(onClick: () -> Unit) = VoiceButton("Stop", {
    Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(Look.ink.onCard))
}, light = false, enabled = true, onClick = onClick)

/** A thin ring that fills to the glasses' battery level; dashed and empty when they aren't connected. */
@Composable
fun BatteryRing(percent: Int?, connected: Boolean) {
    val ink = Look.ink
    val sweep by animateFloatAsState((percent ?: 0) / 100f, tween(1100, easing = EaseOutSoft), label = "battery")
    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            val inset = stroke / 2
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            drawArc(ink.onCard.copy(alpha = 0.16f), 0f, 360f, false, Offset(inset, inset), arcSize,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, pathEffect = if (connected) null else androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4f, 8f))))
            if (percent != null) drawArc(ink.tick, -90f, 360f * sweep, false, Offset(inset, inset), arcSize,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
        Text(percent?.let { "$it" } ?: "–", style = MaterialTheme.typography.labelLarge, color = ink.onCard)
    }
}

private class Errand(val icon: ImageVector, val title: String, val say: String, val result: String)

private val ERRANDS = listOf(
    Errand(Icons.Outlined.Phone, "It makes the call", "\u201cCall the dentist.\u201d", "Asks you first"),
    Errand(Icons.Outlined.ChatBubbleOutline, "It says it for you", "\u201cTell the landlord rent's two days late. Be nice.\u201d", "Reads it back"),
    Errand(Icons.Outlined.Train, "It finds the trip", "\u201cBook the 7 am to Mumbai tomorrow.\u201d", "Finish on phone"),
    Errand(Icons.Outlined.MusicNote, "It names the song", "\u201cWhat's this song?\u201d", "Listens 8 seconds"),
    Errand(Icons.Outlined.Visibility, "It watches for you", "\u201cTell me when my bus shows up.\u201d", "For 20 minutes"),
    Errand(Icons.Outlined.VpnKey, "It remembers what you saw", "\u201cWhere did I leave my keys?\u201d", "From your glasses"),
)

/** What Kish can do for you, with one card lit up at a time. */
@Composable
private fun ErrandCards() {
    var lit by remember { mutableStateOf(0) }
    val moving = LocalMoving.current
    LaunchedEffect(moving) { while (moving) { delay(2_600); lit = (lit + 1) % ERRANDS.size } }
    ERRANDS.withIndex().chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEach { (i, e) ->
                val on = i == lit
                val fade by animateFloatAsState(if (on) 1f else 0.55f, tween(500), label = "errand")
                GlowCard(Modifier.weight(1f).fillMaxHeight(), glow = Glows.Magenta, from = GlowFrom.Top, strength = if (on) 0.55f else 0f, selected = on, padding = 16.dp) {
                    Icon(e.icon, contentDescription = null, tint = Look.ink.onCard.copy(alpha = fade), modifier = Modifier.size(24.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(e.title, style = MaterialTheme.typography.titleMedium, color = Look.ink.onCard.copy(alpha = fade))
                    Spacer(Modifier.height(4.dp))
                    Text(e.say, style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
                    Spacer(Modifier.weight(1f))
                    Spacer(Modifier.height(12.dp))
                    Text(e.result, Modifier.clip(PillShape).background(if (on) Color(0xFFE879F9) else Color.Transparent).padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall, color = if (on) Color(0xFF0A0A0B) else Look.ink.onCard2)
                }
            }
        }
    }
}

@Composable
private fun PeopleSection(screen: MainActivity, act: Actions) {
    val book = remember(screen.version) { Phonebook(screen) }
    val on = remember(screen.version) { book.canCall && book.canText }
    SectionLabel("Calls and texts")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Mint, from = GlowFrom.TopRight, strength = if (on) 0.5f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Phone, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (on) "Allowed" else "Not allowed", ok = on)
        }
        Spacer(Modifier.height(14.dp))
        Text("Call and text by voice", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
        Text("Kish reads back who and what, and waits for your yes. Your contacts stay on the phone. Texts are ordinary SMS and may cost what your plan charges.",
            style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        if (!on) {
            Spacer(Modifier.height(14.dp))
            GhostPill("Allow", act.allowPeople, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Note("Greyed out or \"restricted\"? Open the phone's app info for Kish, tap the three dots, then \"Allow restricted settings\", and try again.")
        }
    }
}

@Composable
private fun LaptopSection(app: GlassesApp) {
    val scope = rememberCoroutineScope()
    val pc by app.settings.pc.collectAsState()
    var host by remember { mutableStateOf(pc) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val paired = pc.isNotEmpty()
    SectionLabel("Laptop")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Ice, from = GlowFrom.BottomLeft, strength = if (paired) 0.55f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Laptop, bg = Color.Black.copy(alpha = 0.35f))
            StatusPill(if (paired) "Paired" else "Not paired", ok = paired)
        }
        Spacer(Modifier.height(14.dp))
        Text("Windows laptop and monitor", style = MaterialTheme.typography.titleLarge, color = Look.ink.onCard)
        Text("Say \"play the trailer on my monitor\", \"show the recipe on both screens\" or \"show it on the screen I'm facing\". Run Kish for PC on the laptop first; it shows the address and code.",
            style = MaterialTheme.typography.bodySmall, color = Look.ink.onCard2)
        Spacer(Modifier.height(14.dp))
        RField(host, { host = it.trim() }, "192.168.1.30", label = "Address")
        Spacer(Modifier.height(10.dp))
        RField(code, { code = it.uppercase().take(19) }, if (paired) "Saved" else "ABCD-EFGH-JKLM-NPQR", label = "Code")
        Spacer(Modifier.height(10.dp))
        PillAction(if (paired) "Pair again" else "Pair", light = !paired, loading = busy, enabled = host.isNotBlank() && Laptop.clean(code).length == 16,
            modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true
                scope.launch {
                    note = try {
                        val r = Laptop(host, code).send(org.json.JSONObject().put("do", "hello"))
                        app.settings.setPc(host, Laptop.clean(code))
                        code = ""
                        "Paired with ${r.optString("name")}, ${r.optInt("screens")} screen${if (r.optInt("screens") == 1) "" else "s"}."
                    } catch (e: Exception) { e.message } finally { busy = false }
                }
            })
        if (paired) { Spacer(Modifier.height(8.dp)); GhostPill("Forget this laptop", { app.settings.setPc("", ""); host = "" }, Modifier.fillMaxWidth()) }
        note?.let { Spacer(Modifier.height(8.dp)); Note(it) }
    }
}

@Composable
private fun SongSection(app: GlassesApp) {
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(app.songToken.isNotEmpty()) }
    SectionLabel("Songs")
    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        SettingRow(Icons.Outlined.MusicNote, "Name that song", if (saved) "Kish tells you the song itself, using AudD."
            else "Opens Google's song search on the phone. To hear the answer in your glasses, paste a token from dashboard.audd.io.")
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RField(token, { token = it.trim() }, if (saved) "Token saved" else "AudD token", modifier = Modifier.weight(1f), secret = true)
            GhostPill(if (saved && token.isEmpty()) "Remove" else "Save", { app.songToken = token; saved = token.isNotEmpty(); token = "" }, enabled = saved || token.isNotEmpty())
        }
    }
}

@Composable
private fun ModelPicker(app: GlassesApp, link: Link) {
    val chosen by app.settings.model.collectAsState()
    var groups by remember { mutableStateOf<List<ModelGroup>?>(null) }
    var group by remember { mutableStateOf(chosen.substringBefore("|", "")) }
    var filter by remember { mutableStateOf("") }
    val ink = Look.ink
    LaunchedEffect(link) { if (link == Link.Online) groups = runCatching { app.hermes.choices() }.getOrDefault(emptyList()) }
    SectionLabel("Pick your model")
    GlowCard(Modifier.fillMaxWidth(), padding = 14.dp) {
        val list = groups
        if (list == null) { Note(if (link == Link.Offline) "Your models show when Hermes is online." else "Loading\u2026"); return@GlowCard }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Same as Hermes", chosen.isEmpty(), { app.settings.setModel(""); group = "" })
            list.forEach { g -> Chip(g.name, g.provider == group, { group = g.provider; filter = "" }) }
        }
        val models = list.firstOrNull { it.provider == group }?.models.orEmpty()
        if (models.size > 8) { Spacer(Modifier.height(10.dp)); RField(filter, { filter = it }, "Search models", leading = Icons.Outlined.Search) }
        Spacer(Modifier.height(6.dp))
        val shown = models.filter { it.contains(filter.trim(), ignoreCase = true) }
        shown.take(30).forEach { m ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { app.settings.setModel("$group|$m") }.padding(horizontal = 10.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(m.substringAfterLast('/'), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = ink.onCard)
                if (chosen == "$group|$m") Icon(Icons.Filled.Check, contentDescription = "Chosen", tint = ink.tick, modifier = Modifier.size(20.dp))
            }
        }
        if (shown.size > 30) Note("${shown.size - 30} more. Search to find them.")
    }
    Note("Only for Kish, from your next call. Your other Hermes chats keep their model. Bigger models are slower and use more of your plan.")
}

@Composable
private fun SeenSection(app: GlassesApp) {
    val context = LocalContext.current
    val seen by app.sightings.all.collectAsState()
    val doing by app.watcher.doing.collectAsState()
    val ink = Look.ink
    SectionLabel("What you saw" + if (seen.isEmpty()) "" else " \u00b7 ${seen.size}", if (seen.isEmpty()) null else "Clear all") { app.sightings.clear() }
    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        SettingRow(Icons.Outlined.RemoveRedEye, "Remember as I go", "A look every 3 minutes for 2 hours, between calls. Uses the glasses' battery and your Hermes plan, and their light shows. Turn it off around people who haven't agreed.") {
            RSwitch(doing == Watcher.JOURNAL, { on -> if (on) CallService.remember(context) else app.watcher.stop() })
        }
        if (doing != null && doing != Watcher.JOURNAL) { Spacer(Modifier.height(10.dp)); GhostPill("Stop watching", { app.watcher.stop() }, Modifier.fillMaxWidth()) }
        if (seen.isEmpty()) { Spacer(Modifier.height(8.dp)); Note("Or say \"remember where I put my keys\" while looking at them. Only words are kept, encrypted on this phone. Photos aren't.") }
        val time = remember { java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.ENGLISH) }
        seen.takeLast(15).asReversed().forEach { s ->
            HorizontalDivider(color = ink.line, modifier = Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    MonoLabel(time.format(java.util.Date(s.at)))
                    Text(s.what, style = MaterialTheme.typography.bodyMedium, color = ink.onCard, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { app.sightings.forget(s) }) { Icon(Icons.Outlined.Close, contentDescription = "Forget this", tint = ink.onCard3, modifier = Modifier.size(18.dp)) }
            }
        }
    }
}
