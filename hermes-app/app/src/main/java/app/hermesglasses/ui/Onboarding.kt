package app.hermesglasses.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.hermesglasses.Actions
import app.hermesglasses.GlassesApp
import app.hermesglasses.GlassesCamera
import app.hermesglasses.MainActivity
import com.meta.wearable.dat.core.types.RegistrationState

private enum class Step { Welcome, Name, Hermes, Glasses, Done }

/**
 * First run: welcome, your name, signing in to your own Hermes, the glasses, done.
 * Everything here can also be changed later from the app's tabs;
 */
@Composable
fun Onboarding(app: GlassesApp, screen: MainActivity, act: Actions, signedIn: Boolean) {
    val ready by app.settings.ready.collectAsState()
    // Someone who only signed out goes straight back to signing in.
    var step by remember { mutableStateOf(if (ready) Step.Hermes else if (signedIn) Step.Glasses else Step.Welcome) }
    BackHandler(enabled = step != Step.Welcome) { step = Step.entries[step.ordinal - 1] }

    Box(Modifier.fillMaxSize().background(Look.ink.page)) {
        AnimatedContent(step, transitionSpec = {
            // Forward slides in from the right, back from the left, like turning pages.
            val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
            (fadeIn(tween(360, 80, EaseOutSoft)) + slideInHorizontally(tween(480, easing = EaseOutSoft)) { it / 6 * dir })
                .togetherWith(fadeOut(tween(180)) + slideOutHorizontally(tween(300)) { -it / 10 * dir })
        }, label = "step") { s ->
            RevealScope {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
                if (s != Step.Welcome && s != Step.Done) StepHeader(s.ordinal, Step.entries.size - 2) { step = Step.entries[s.ordinal - 1] }
                when (s) {
                    Step.Welcome -> Welcome { step = Step.Name }
                    Step.Name -> NameStep(app.settings.name.value) { app.settings.setName(it); step = Step.Hermes }
                    Step.Hermes -> HermesStep(app, screen, act, signedIn) { step = Step.Glasses }
                    Step.Glasses -> GlassesStep(act.connectGlasses) { step = Step.Done }
                    Step.Done -> DoneStep { app.settings.setReady() }
                }
                Spacer(Modifier.height(32.dp))
            }
            }
        }
    }
}

@Composable
private fun StepHeader(index: Int, total: Int, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        RoundIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(total) { i ->
                val on = i < index
                val w by animateDpAsState(if (i == index - 1) 22.dp else 6.dp, spring(dampingRatio = 0.7f, stiffness = 400f), label = "dotW")
                val c by animateColorAsState(if (on) Look.ink.onCard else Look.ink.line, tween(300), label = "dotC")
                Box(Modifier.size(width = w, height = 6.dp).clip(CircleShape).background(c))
            }
        }
        Spacer(Modifier.size(48.dp))
    }
}

@Composable
private fun Title(text: String, sub: String) {
    Text(text, style = MaterialTheme.typography.displaySmall, color = Look.ink.onCard, modifier = Modifier.reveal())
    Spacer(Modifier.height(10.dp))
    Text(sub, style = MaterialTheme.typography.bodyLarge, color = Look.ink.onCard2, modifier = Modifier.reveal())
    Spacer(Modifier.height(28.dp))
}

/** The breathing glow orb, used on the welcome and done screens. */
@Composable
fun GlowOrb(glow: Glow, modifier: Modifier = Modifier, breathing: Boolean = true) {
    val t = rememberInfiniteTransition(label = "orb")
    val k by t.animateFloat(0.82f, if (breathing) 1f else 0.82f, infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "k")
    Box(modifier.drawBehind {
        val r = size.minDimension / 2 * k
        drawCircle(Brush.radialGradient(
            0f to glow.core, 0.35f to glow.edge, 0.7f to glow.edge.copy(alpha = 0.25f), 1f to Color.Transparent,
            center = Offset(size.width / 2, size.height / 2), radius = r,
        ), radius = r)
    })
}

@Composable
private fun Welcome(onNext: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.Start) {
        Box(Modifier.fillMaxWidth().height(340.dp), contentAlignment = Alignment.Center) {
            GlowOrb(Glows.Magenta, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(16.dp))
        Text(buildAnnotatedString {
            append("Kish")
            withStyle(SpanStyle(color = Look.ink.live)) { append(".") }
        }, style = MaterialTheme.typography.displayLarge, color = Look.ink.onCard)
        Spacer(Modifier.height(8.dp))
        Text("Your Ray-Ban Metas, finally smart.", style = MaterialTheme.typography.headlineSmall, color = Look.ink.onCard)
        Spacer(Modifier.height(12.dp))
        Text("Setup takes a few minutes, once. You'll sign in to your own Hermes and connect your glasses.",
            style = MaterialTheme.typography.bodyLarge, color = Look.ink.onCard2)
        Spacer(Modifier.height(32.dp))
        PillAction("Get started", onNext, Modifier.fillMaxWidth(), light = true)
    }
}

@Composable
private fun NameStep(saved: String, onNext: (String) -> Unit) {
    var name by remember { mutableStateOf(saved) }
    Title("What should Kish call you?", "It's how Kish greets you on Home. It stays on this phone.")
    RField(name, { name = it }, "Your first name", leading = Icons.Outlined.Person)
    Spacer(Modifier.height(16.dp))
    PillAction("Continue", { onNext(name) }, Modifier.fillMaxWidth(), light = true, enabled = name.isNotBlank())
    Spacer(Modifier.height(10.dp))
    GhostPill("Skip", { onNext("") }, Modifier.fillMaxWidth())
}

@Composable
private fun HermesStep(app: GlassesApp, screen: MainActivity, act: Actions, signedIn: Boolean, onNext: () -> Unit) {
    var address by remember { mutableStateOf(app.hermes.address.removePrefix("https://")) }
    val busy = screen.signInBusy
    Title("Connect your Hermes.", "The sign-in page opens in your browser, so this app never sees your password.")
    GlowCard(Modifier.fillMaxWidth(), glow = if (signedIn) Glows.Mint else Glows.Violet, from = GlowFrom.Top, strength = if (busy || signedIn) 1f else 0.55f) {
        StatusPill(if (signedIn) "Signed in" else if (busy) "Connecting" else "Not signed in", ok = signedIn, warn = busy && !signedIn)
        Spacer(Modifier.height(16.dp))
        Text(if (signedIn) "You're connected." else if (busy) "Reaching your Hermes…" else "Where is your Hermes?",
            style = MaterialTheme.typography.headlineMedium, color = Look.ink.onCard)
        Spacer(Modifier.height(6.dp))
        Text(if (signedIn) "Next, your glasses." else if (busy) "If it was asleep this takes about a minute. Then sign in in the browser and come back."
            else "It's in your browser's address bar when Hermes is open. The part before .agents.nousresearch.com is enough.",
            style = MaterialTheme.typography.bodyMedium, color = Look.ink.onCard2)
    }
    Spacer(Modifier.height(16.dp))
    if (signedIn) PillAction("Continue", onNext, Modifier.fillMaxWidth(), light = true)
    else {
        RField(address, { address = it }, "Your Hermes address")
        Spacer(Modifier.height(12.dp))
        PillAction("Sign in", { act.signIn(address) }, Modifier.fillMaxWidth(), light = true, enabled = address.isNotBlank(), loading = busy)
        if (busy) { Spacer(Modifier.height(10.dp)); GhostPill("Cancel", act.cancelSignIn, Modifier.fillMaxWidth()) }
    }
    screen.notice?.let { Spacer(Modifier.height(10.dp)); Note(it, Look.status.danger) }
}

@Composable
private fun GlassesStep(connect: () -> Unit, onNext: () -> Unit) {
    val registration by GlassesCamera.registration.collectAsState()
    val done = registration == RegistrationState.REGISTERED
    Title("Now, your glasses.", "Pair your Ray-Ban Metas with your phone in the Meta AI app first. Then let Kish use them.")

    GlowCard(Modifier.fillMaxWidth(), glow = if (done) Glows.Mint else Glows.Rose, from = GlowFrom.Top, strength = 0.85f) {
        listOf(
            "Open the Meta AI app → Settings → App info, and tap the version number five times to turn on Developer Mode.",
            "Tap Connect below and approve Kish in the Meta AI app.",
            "Come back here. Kish can now hear you and see through the glasses.",
        ).forEachIndexed { i, t ->
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DotNumber("${i + 1}", dot = 3.dp, color = Look.ink.onCard)
                Text(t, style = MaterialTheme.typography.bodyMedium, color = Look.ink.onCard)
            }
        }
        Spacer(Modifier.height(8.dp))
        StatusPill(if (done) "Glasses connected" else if (registration == RegistrationState.REGISTERING) "Waiting for Meta AI" else "Not connected", ok = done)
    }
    Spacer(Modifier.height(16.dp))
    if (done) PillAction("Continue", onNext, Modifier.fillMaxWidth(), light = true)
    else {
        PillAction("Connect glasses", connect, Modifier.fillMaxWidth(), light = true, icon = Icons.Outlined.Bluetooth,
            loading = registration == RegistrationState.REGISTERING)
        Spacer(Modifier.height(10.dp))
        GhostPill("Skip, use the phone for now", onNext, Modifier.fillMaxWidth())
    }
}

@Composable
private fun DoneStep(onFinish: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
            GlowOrb(Glows.Mint, Modifier.fillMaxSize())
            Icon48(Icons.Outlined.Check)
        }
        Spacer(Modifier.height(16.dp))
        Text("You're all set.", style = MaterialTheme.typography.displaySmall, color = Look.ink.onCard)
        Spacer(Modifier.height(10.dp))
        Text("Turn on hands-free in Devices, then say \"Hey Kish\". Try \"What am I looking at?\" first.", style = MaterialTheme.typography.bodyLarge, color = Look.ink.onCard2)
        Spacer(Modifier.height(32.dp))
        PillAction("Start using Kish", onFinish, Modifier.fillMaxWidth(), light = true)
    }
}

@Composable
private fun Icon48(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Box(Modifier.size(72.dp).clip(CircleShape).background(Look.ink.onCard), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(icon, contentDescription = null, tint = Color(0xFF0A0A0B), modifier = Modifier.size(34.dp))
    }
}
