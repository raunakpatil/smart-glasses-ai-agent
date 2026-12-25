package app.hermesglasses.watch

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily as SystemFamily
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/* The phone app's look, on a wrist: black page, near-black cards with a soft glow, light headlines, white pills. */
object Ink {
    val page = Color(0xFF000000)
    val card = Color(0xFF111113)
    val raised = Color(0xFF1C1C1F)
    val line = Color(0xFF2A2A2E)
    val text = Color(0xFFF5F5F7)
    val text2 = Color(0xFFA1A1A8)
    val dark = Color(0xFF0A0A0B)
    val live = Color(0xFFE879F9)
    val tick = Color(0xFFD9F55B)
    val bad = Color(0xFFFF7A5C)
}

enum class Glow(val core: Color, val edge: Color) {
    Magenta(Color(0xFFF062C8), Color(0xFF6E1A5C)), Violet(Color(0xFF6B6BFF), Color(0xFF231C6E)), Coral(Color(0xFFFF6A3D), Color(0xFF6E2414)),
    Mint(Color(0xFF8FD8BE), Color(0xFF1D4F45)), Ice(Color(0xFF9CC9FF), Color(0xFF1C3756)),
}

/** Inter Tight, with Noto Sans for Kannada, so mixed answers look right whatever fonts the watch has. */
class Fonts(private val context: Context) {
    private fun mix(latin: Int, kannada: Int): FontFamily {
        fun family(id: Int) = SystemFamily.Builder(Font.Builder(context.resources, id).build()).build()
        return FontFamily(Typeface.CustomFallbackBuilder(family(latin)).addCustomFallback(family(kannada)).setSystemFallback("sans-serif").build())
    }
    val light = mix(R.font.inter_tight_300, R.font.noto_kannada_300)
    val regular = mix(R.font.inter_tight_400, R.font.noto_kannada_400)
    val medium = mix(R.font.inter_tight_500, R.font.noto_kannada_500)
    val mono = mix(R.font.jetbrains_mono_500, R.font.noto_kannada_500)
}

private val LocalFonts = staticCompositionLocalOf<Fonts> { error("no fonts") }

@Composable
fun KishLook(content: @Composable () -> Unit) {
    val context = LocalContext.current
    CompositionLocalProvider(LocalFonts provides remember { Fonts(context.applicationContext) }, content = content)
}

enum class Weight { Light, Regular, Medium, Mono }

@Composable
fun Words(text: String, size: TextUnit, modifier: Modifier = Modifier, weight: Weight = Weight.Regular, color: Color = Ink.text, lines: Int = Int.MAX_VALUE,
          align: TextAlign = TextAlign.Center) {
    val f = LocalFonts.current
    Text(if (weight == Weight.Mono) text.uppercase() else text, modifier, maxLines = lines, overflow = TextOverflow.Ellipsis, style = TextStyle(
        color = color, fontSize = size, lineHeight = size * 1.32f, textAlign = align, letterSpacing = when (weight) { Weight.Light -> (-0.5).sp; Weight.Mono -> 0.8.sp; else -> 0.sp },
        fontFamily = when (weight) { Weight.Light -> f.light; Weight.Regular -> f.regular; Weight.Medium -> f.medium; Weight.Mono -> f.mono }))
}

/** A soft light from the top of a card, as on the phone, standing still to spare the battery. */
fun Modifier.glow(glow: Glow, strength: Float, center: (Float, Float) -> Offset = { w, _ -> Offset(w / 2, 0f) }, reach: Float = 0.95f) = drawBehind {
    val c = center(size.width, size.height)
    val r = maxOf(size.width, size.height) * reach
    drawRect(Brush.radialGradient(0f to glow.core.copy(alpha = 0.9f * strength), 0.38f to glow.edge.copy(alpha = 0.85f * strength), 1f to Color.Transparent, center = c, radius = r))
}

@Composable
fun Card(modifier: Modifier = Modifier, glow: Glow? = null, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Ink.card).then(if (glow != null) Modifier.glow(glow, 0.45f) else Modifier)
        .border(1.dp, Ink.line, RoundedCornerShape(24.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 14.dp),
    content = content)

@Composable
fun Pill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, light: Boolean = false, enabled: Boolean = true) {
    val on = if (light) Ink.dark else Ink.text
    Row(modifier.fillMaxWidth().heightIn(min = 50.dp).clip(CircleShape).background(if (light) Ink.text else Ink.raised)
        .then(if (light) Modifier else Modifier.border(1.dp, Ink.line, CircleShape)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        if (icon != null) Icon(icon, contentDescription = null, tint = on, modifier = Modifier.size(20.dp))
        Words(label, 15.sp, weight = Weight.Medium, color = on, lines = 2)
    }
}

@Composable
fun Round(icon: ImageVector, label: String, onClick: () -> Unit, size: Dp, light: Boolean = false, enabled: Boolean = true) = Box(
    Modifier.size(size).clip(CircleShape).background(if (light) Ink.text.copy(alpha = if (enabled) 1f else 0.35f) else Ink.raised.copy(alpha = 0.92f))
        .then(if (light) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)).clickable(enabled = enabled, onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center) {
    Icon(icon, contentDescription = label, tint = if (light) Ink.dark else Ink.text.copy(alpha = if (enabled) 1f else 0.4f), modifier = Modifier.size(size * 0.44f))
}

/** The phone's voice line. It only moves while something is going on, 20 times a second. */
@Composable
fun VoiceLine(energy: Float, modifier: Modifier = Modifier) {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(energy > 0.1f) {
        if (energy <= 0.1f) return@LaunchedEffect
        while (true) { withFrameMillis { t = (it % 62_832) / 1000f * 3f }; delay(44) }
    }
    Box(modifier.drawBehind {
        val mid = size.height / 2
        val amp = size.height * 0.46f * energy
        fun wave(phase: Float, scale: Float, freq: Float) = Path().apply {
            var x = 0f
            while (x <= size.width) {
                val env = sin(x / size.width * PI.toFloat()).let { it * it }
                val y = mid + amp * scale * env * sin(x / size.width * freq - t * 2f + phase)
                if (x == 0f) moveTo(x, y) else lineTo(x, y)
                x += 4f
            }
        }
        drawPath(wave(2.1f, 0.6f, 12f), Ink.live.copy(alpha = 0.4f), style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round))
        drawPath(wave(0f, 1f, 15f), Brush.horizontalGradient(listOf(Ink.tick.copy(alpha = 0.1f), Ink.tick, Ink.text, Ink.tick, Ink.tick.copy(alpha = 0.1f))), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    })
}
