package app.hermesglasses.watch

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.BasicSwipeToDismissBox
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rememberSwipeToDismissBoxState
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.scrollAway
import app.hermesglasses.wrist.WristAsk
import app.hermesglasses.wrist.WristCard
import app.hermesglasses.wrist.WristDo.Act
import app.hermesglasses.wrist.WristState
import kotlinx.coroutines.delay

@Composable
fun KishOnWatch(watch: MainActivity) {
    val state by Phone.state.collectAsState()
    val lost by Phone.lost.collectAsState()
    val fresh by Phone.fresh.collectAsState()
    val note by Phone.note.collectAsState()
    val now = state ?: WristState()
    LaunchedEffect(fresh) { fresh?.let { watch.page = Page.Answer(it); Phone.seen() } } // a new answer comes to the front by itself
    LaunchedEffect(note) { if (note.isNotEmpty()) { delay(3_500); Phone.noteSeen() } }
    // A new version comes up by itself once. After that it waits on the front page.
    LaunchedEffect(now.update, now.inCall) {
        if (now.update.isEmpty() || now.inCall) return@LaunchedEffect
        delay(2_500)
        if (watch.page == Page.Home && now.cards.firstOrNull()?.ask == null && Alerts.firstTime(watch, "offered", now.update)) watch.page = Page.Update
    }
    val page = watch.page
    val view = LocalView.current
    val listening = now.button && now.phase in listOf("Connecting", "Hearing", "Thinking", "Speaking")
    DisposableEffect(listening) { view.keepScreenOn = listening; onDispose { view.keepScreenOn = false } }
    BackHandler(page != Page.Home) { watch.page = Page.Home }
    Box(Modifier.fillMaxSize().background(Ink.page)) {
        BasicSwipeToDismissBox(
            onDismissed = { if (watch.page == Page.Home) watch.finish() else watch.page = Page.Home },
            state = rememberSwipeToDismissBoxState(), backgroundKey = if (page == Page.Home) "leave" else Page.Home, contentKey = page,
        ) { behind ->
            when {
                behind && page == Page.Home -> Box(Modifier.fillMaxSize().background(Ink.page))
                behind || page == Page.Home -> Home(watch, now, found = state != null, lost)
                page == Page.Modes -> Modes(watch, now)
                page == Page.Update -> Update(watch, now)
                page is Page.Answer -> Answer(watch, now, now.cards.firstOrNull { it.id == page.id } ?: now.cards.firstOrNull())
            }
        }
        AnimatedVisibility(note.isNotEmpty(), Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxWidth().background(Ink.page.copy(alpha = 0.94f)).padding(start = 40.dp, end = 40.dp, top = 12.dp, bottom = 26.dp), contentAlignment = Alignment.Center) {
                Words(note, 13.sp, weight = Weight.Medium, lines = 3)
            }
        }
    }
}

/** A list that turns with the bezel, with the time on top. */
@Composable
private fun Page(top: Int = 34, spacing: Int = 8, glow: Glow? = null, content: ScalingLazyListScope.() -> Unit) {
    val list = rememberScalingLazyListState(initialCenterItemIndex = 0)
    // The light belongs to the front page: it fades as the list moves on.
    val shown by remember { derivedStateOf { if (list.centerItemIndex == 0) 0.6f else 0.2f } }
    val light by animateFloatAsState(shown, tween(300), label = "light")
    Scaffold(if (glow != null) Modifier.glow(glow, light, { w, h -> Offset(w * 0.5f, h * 1.04f) }, 0.72f) else Modifier,
        timeText = { TimeText(Modifier.scrollAway(list)) }, positionIndicator = { PositionIndicator(list) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = list, autoCentering = null, verticalArrangement = Arrangement.spacedBy(spacing.dp),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = top.dp, bottom = 44.dp), content = content)
    }
}

private fun title(s: WristState) = when {
    s.busy -> "Asking Hermes"
    else -> when (s.phase) { "Connecting" -> "Connecting"; "Speaking" -> "Speaking"; "Thinking" -> "Thinking"; "Ending" -> "Bye"; else -> "Listening" }
}

private fun energy(s: WristState) = when { s.phase == "Speaking" -> 1f; s.phase == "Hearing" || s.busy || s.inCall && !s.button -> 0.45f; else -> 0.05f }

@Composable
private fun Home(watch: MainActivity, s: WristState, found: Boolean, lost: Boolean) {
    val screen = LocalConfiguration.current.screenHeightDp
    Page(top = 0, glow = if (s.phase == "Hearing") Glow.Magenta else if (!s.inCall || s.button) Glow.Violet else if (s.phase == "Speaking") Glow.Violet else Glow.Magenta) {
        item { if (s.inCall && !s.button) InCall(watch, s, screen) else Front(watch, s, found, lost, screen) }
        s.cards.firstOrNull()?.ask?.let { item { CardRow(watch, s.cards.first()) } }
        if (s.update.isNotEmpty()) item {
            Card(glow = Glow.Violet, onClick = { watch.page = Page.Update }) {
                Words("Update ready", 15.sp, Modifier.fillMaxWidth(), weight = Weight.Medium)
                Words(if (s.updating >= 0) "Getting it: ${s.updating}%" else "Kish ${s.update}", 12.sp, Modifier.fillMaxWidth(), color = Ink.text2)
            }
        }
        if (s.timers.isNotEmpty()) item { Timers(watch, s) }
        if (s.watching.isNotEmpty()) item {
            Card(glow = Glow.Mint) {
                Words("Watching for", 10.sp, weight = Weight.Mono, color = Ink.text2, align = TextAlign.Start)
                Words(s.watching, 15.sp, lines = 3, align = TextAlign.Start)
                Spacer(Modifier.height(10.dp))
                Pill("Stop watching", { watch.press(Act.StopWatching) })
            }
        }
        items(s.cards.filter { it.ask == null }, key = { it.id }) { CardRow(watch, it) }
        if (found) item { Pill("Mode: ${s.mode}", { watch.page = Page.Modes }) }
        item {
            Card(onClick = { watch.setListenWhenOpened(!watch.listenOnOpen) }) {
                Words("Listen on opening: ${if (watch.listenOnOpen) "on" else "off"}", 14.sp, Modifier.fillMaxWidth(), weight = Weight.Medium)
                Words("For a knock-knock, or a double press of Home", 12.sp, Modifier.fillMaxWidth(), color = Ink.text2)
            }
        }
        if (s.update.isEmpty()) item { Pill("Check for updates", { watch.press(Act.LookForUpdate) }, enabled = found && !lost) }
        item { Words("Kish ${BuildConfig.VERSION_NAME}", 10.sp, weight = Weight.Mono, color = Ink.text2) }
    }
}

@Composable
private fun Front(watch: MainActivity, s: WristState, found: Boolean, lost: Boolean, screen: Int) = Column(
    Modifier.fillMaxWidth().height((screen - 14).dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    val ready = found && !lost
    val hearing = s.phase == "Hearing"
    Spacer(Modifier.height(18.dp))
    if (hearing) Words("Listening", 22.sp, weight = Weight.Light)
    else Row { Words("Kish", 26.sp, weight = Weight.Light); Words(".", 26.sp, weight = Weight.Light, color = Ink.live) }
    Spacer(Modifier.height(10.dp))
    val room = (LocalConfiguration.current.screenWidthDp - 28 - 2 * 46 - 88) / 2 // tighter on the 40 mm watch
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(room.coerceIn(2, 10).dp)) {
        Round(Icons.Outlined.Keyboard, "Ask quietly", { watch.type("Ask Kish") { watch.press(Act.Ask, text = it) } }, 46.dp, enabled = ready && !s.busy)
        MicButton(watch, listening = hearing && !watch.holding, enabled = ready)
        Round(Icons.Outlined.RemoveRedEye, "What am I looking at?", { watch.press(Act.Look) }, 46.dp, enabled = ready && !s.busy)
    }
    Spacer(Modifier.height(10.dp))
    if (s.busy || s.inCall) VoiceLine(energy(s), Modifier.fillMaxWidth(0.6f).height(20.dp))
    Words(when {
        lost -> "Can't reach your phone"
        !found -> "Finding your phone"
        s.busy -> "Asking Hermes"
        hearing -> if (watch.holding) "Let go for the answer" else "Pause or tap when done"
        watch.holding -> "One moment"
        s.phase == "Connecting" -> "Connecting"
        s.phase == "Thinking" -> "Thinking"
        s.phase == "Speaking" -> s.caption.ifEmpty { "Speaking" }.takeLast(70)
        !s.canTalk -> "Open Kish on your phone once to talk"
        s.phase == "Waiting" -> "Hold, tap, or say \"${s.phrase}\""
        else -> "Hold to listen, tap to talk"
    }, 13.sp, Modifier.fillMaxWidth(0.72f), color = if (lost) Ink.bad else Ink.text2, lines = 2)
    if (ready && s.glasses.isNotEmpty() && !s.busy && !s.inCall) Words("Glasses ${s.glasses}", 10.sp, Modifier.padding(top = 4.dp), weight = Weight.Mono, color = Ink.text2)
}

/** Hold: the glasses listen until you let go. Tap: a conversation. While it listens by itself, a tap says you're done. */
@Composable
private fun MicButton(watch: MainActivity, listening: Boolean, enabled: Boolean) {
    val done by rememberUpdatedState(listening)
    val size by animateFloatAsState(if (watch.holding) 88f else 80f, tween(160), label = "mic")
    Box(Modifier.size(88.dp).semantics { contentDescription = "Talk"; role = Role.Button }.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            var lifted: Boolean? = null // false: the finger is scrolling the page, which isn't a press
            withTimeoutOrNull(320) {
                while (lifted == null) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (c == null || c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) lifted = false
                    else if (!c.pressed) { c.consume(); lifted = true }
                }
            }
            if (lifted == false) return@awaitEachGesture
            if (lifted == true) { watch.press(if (done) Act.Listen else Act.Talk); return@awaitEachGesture }
            watch.hold(true)
            try { awaitUp() } finally { watch.hold(false) }
        }
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(size.dp).clip(CircleShape).background(if (watch.holding || listening) Ink.live else Ink.text.copy(alpha = if (enabled) 1f else 0.35f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Mic, contentDescription = null, tint = Ink.dark, modifier = Modifier.size(36.dp))
        }
    }
}

/** Waits for the finger to lift. Every move belongs to the button meanwhile, so a small slip doesn't scroll the page and end it. */
private suspend fun AwaitPointerEventScope.awaitUp(): Boolean {
    while (true) {
        val e = awaitPointerEvent()
        e.changes.forEach { it.consume() }
        if (e.changes.none { it.pressed }) return true
    }
}

@Composable
private fun InCall(watch: MainActivity, s: WristState, screen: Int) = Column(
    Modifier.fillMaxWidth().height((screen - 14).dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    Spacer(Modifier.height(22.dp))
    Words(title(s), 22.sp, weight = Weight.Light)
    VoiceLine(energy(s), Modifier.fillMaxWidth(0.8f).height(34.dp))
    Words(s.caption.ifEmpty { if (s.phase == "Connecting") "If Hermes was asleep, give it a minute" else "Speak through your glasses" }.takeLast(110), 13.sp, Modifier.fillMaxWidth(0.84f), color = Ink.text2, lines = 3)
    Spacer(Modifier.height(10.dp))
    Round(Icons.Filled.Stop, "Stop", { watch.press(Act.Stop) }, 52.dp)
}

@Composable
private fun CardRow(watch: MainActivity, c: WristCard) = Card(glow = if (c.ask != null) Glow.Coral else if (c.alert) Glow.Mint else null, onClick = { watch.page = Page.Answer(c.id) }) {
    if (c.asked.isNotEmpty() || c.ask != null) Words(Alerts.title(c), 10.sp, weight = Weight.Mono, color = Ink.text2, lines = 1, align = TextAlign.Start)
    Words(c.ask?.words?.ifEmpty { null } ?: c.text, 15.sp, lines = 3, align = TextAlign.Start)
}

@Composable
private fun Timers(watch: MainActivity, s: WristState) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
    Card(glow = Glow.Ice) {
        s.timers.forEach { t ->
            val left = ((t.at - now) / 1000).coerceAtLeast(0)
            Words(if (left >= 3600) "%d:%02d:%02d".format(left / 3600, left / 60 % 60, left % 60) else "%d:%02d".format(left / 60, left % 60), 28.sp, Modifier.fillMaxWidth(), weight = Weight.Light)
            Words("${t.label} timer", 12.sp, Modifier.fillMaxWidth(), color = Ink.text2)
        }
        Spacer(Modifier.height(10.dp))
        Pill(if (s.timers.size > 1) "Cancel all" else "Cancel", { watch.press(Act.CancelTimers) })
    }
}

/** One answer in full, with whatever can be done about it. */
@Composable
private fun Answer(watch: MainActivity, s: WristState, c: WristCard?) {
    if (c == null) { LaunchedEffect(Unit) { watch.page = Page.Home }; return }
    val photos by Phone.photos.collectAsState()
    val ask = c.ask
    Page {
        item { Words(Alerts.title(c), if (ask != null) 20.sp else 11.sp, Modifier.fillMaxWidth(0.76f), weight = if (ask != null) Weight.Light else Weight.Mono, color = if (ask != null) Ink.text else Ink.text2, lines = if (ask != null) 3 else 2) }
        photos[c.id]?.let { p ->
            item { Image(p.asImageBitmap(), contentDescription = "What the glasses saw", Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(22.dp)), contentScale = ContentScale.Crop) }
        }
        if (ask?.kind == WristAsk.Kind.Choose) items(ask.options.size) { i -> Pill(ask.options[i], { watch.press(Act.Pick, ask.id, i.toString()) }) }
        else item { Words(ask?.words?.ifEmpty { null } ?: c.text, 17.sp, Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) }
        if (ask != null) {
            if (ask.kind != WristAsk.Kind.Choose) item { Pill(Alerts.verb(ask), { watch.press(Act.Yes, ask.id) }, icon = Icons.Outlined.Check, light = true) }
            if (ask.kind == WristAsk.Kind.Text) item { Pill("Change", { watch.type("What should change?") { watch.press(Act.Change, ask.id, it) } }, icon = Icons.Outlined.Edit) }
            item { Pill("Cancel", { watch.press(Act.No, ask.id); watch.page = Page.Home }, icon = Icons.Outlined.Close) }
        } else {
            if (c.link) item { Pill("Open on phone", { watch.press(Act.Open, c.id) }, icon = Icons.Outlined.PhoneAndroid, light = true) }
            if (s.busy) item { Words("Asking Hermes", 13.sp, color = Ink.text2) }
            else item { Pill("Ask more", { watch.type("Ask Kish") { watch.press(Act.Ask, text = it) } }, icon = Icons.Outlined.Keyboard) }
            item {
                if (s.inCall && !s.button) Pill("Stop talking", { watch.press(Act.Stop) }, icon = Icons.Filled.Stop)
                else Pill("Talk", { watch.press(Act.Talk); watch.page = Page.Home }, icon = Icons.Filled.Mic)
            }
        }
    }
}

@Composable
private fun Update(watch: MainActivity, s: WristState) {
    val note by Phone.note.collectAsState()
    Page(glow = Glow.Violet) {
        item { Words(if (s.update.isEmpty()) "Up to date" else "Update ready", 22.sp, weight = Weight.Light) }
        item { Words(if (s.update.isEmpty()) "Kish ${BuildConfig.VERSION_NAME}" else "Kish ${s.update} for your watch", 13.sp, color = Ink.text2) }
        when {
            s.update.isEmpty() -> item { Pill("Done", { watch.page = Page.Home }) }
            s.updating >= 0 -> item { Words(if (s.updating < 100) "Getting it: ${s.updating}%" else note.ifEmpty { "Installing" }, 17.sp, Modifier.padding(vertical = 10.dp), weight = Weight.Medium) }
            else -> {
                item { Pill("Update", { watch.update() }, icon = Icons.Outlined.Download, light = true) }
                item { Pill("Later", { watch.page = Page.Home }) }
            }
        }
        if (s.updating >= 0) item { Words("Keep the watch near your phone. Kish closes for a moment at the end.", 12.sp, Modifier.fillMaxWidth(0.9f), color = Ink.text2) }
    }
}

@Composable
private fun Modes(watch: MainActivity, s: WristState) = Page {
    item { Words("Mode", 22.sp, weight = Weight.Light) }
    items(s.modes.size) { i -> Pill(s.modes[i], { watch.press(Act.Mode, text = s.modes[i]); watch.page = Page.Home }, light = s.modes[i] == s.mode) }
}
