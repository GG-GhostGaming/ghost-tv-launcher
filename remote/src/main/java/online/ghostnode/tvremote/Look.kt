package online.ghostnode.tvremote

import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import kotlin.math.roundToInt

/** How the remote looks: the same choices as Ghost TV's Settings > Appearance. Kept on the phone. */
object Look {
    private lateinit var app: Context
    private val p by lazy { app.getSharedPreferences("look", Context.MODE_PRIVATE) }
    private var version by mutableIntStateOf(0)   // read by every getter, so a change redraws

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun long(k: String, d: Long): Long { version; return p.getLong(k, d) }
    private fun int(k: String, d: Int): Int { version; return p.getInt(k, d) }
    private fun bool(k: String, d: Boolean): Boolean { version; return p.getBoolean(k, d) }
    private fun put(f: android.content.SharedPreferences.Editor.() -> Unit) { p.edit().apply(f).apply(); version++ }

    /** 0 = the phone's wallpaper colours. */
    var accent: Long get() = long("accent", 0L); set(v) = put { putLong("accent", v) }
    var highlight: Long get() = long("highlight", 0xFFFFFFFF); set(v) = put { putLong("highlight", v) }
    /** 0 = a dark tint of the accent. */
    var button: Long get() = long("button", 0L); set(v) = put { putLong("button", v) }
    /** 0 = the accent. */
    var glow: Long get() = long("glow", 0L); set(v) = put { putLong("glow", v) }
    /** 0 accent glow, 1 dark, 2 black (as on the TV). */
    var bg: Int get() = int("bg", 2); set(v) = put { putInt("bg", v) }
    var size: Int get() = int("size", 100); set(v) = put { putInt("size", v) }
    /** 0 round, 1 rounded, 2 square. */
    var shape: Int get() = int("shape", 0); set(v) = put { putInt("shape", v) }
    var labels: Boolean get() = bool("labels", true); set(v) = put { putBoolean("labels", v) }
    /** Colours and background from Ghost TV's own settings. */
    var likeTv: Boolean get() = bool("like_tv", false); set(v) = put { putBoolean("like_tv", v) }

    /** What the TV said its colours are; kept for when it's away. */
    fun fromTv(m: JSONObject) = put {
        putLong("tv_accent", m.optLong("accent", 0xFF8AB4F8)); putLong("tv_highlight", m.optLong("highlight", 0xFFFFFFFF))
        putLong("tv_glow", m.optLong("glow", 0L)); putInt("tv_bg", m.optInt("bg", 0))
    }

    fun reset() = put { clear() }

    val nowAccent: Long get() = if (likeTv) long("tv_accent", 0xFF8AB4F8) else accent
    val nowHighlight: Color get() = Color(if (likeTv) long("tv_highlight", 0xFFFFFFFF) else highlight)
    val nowGlow: Long get() = if (likeTv) long("tv_glow", 0L) else glow
    val nowBg: Int get() = if (likeTv) int("tv_bg", 0) else bg
    val buttonShape: Shape get() = when (shape) { 1 -> RoundedCornerShape(30); 2 -> RoundedCornerShape(12); else -> CircleShape }
}

private fun on(c: Color) = if (c.luminance() > 0.45f) Color.Black else Color.White

@Composable
fun GhostRemoteTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val a = Look.nowAccent
    val base = if (a == 0L && Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(ctx)
        else darkColorScheme(primary = Color(if (a == 0L) 0xFF8AB4FF else a))
    val accent = base.primary
    val back = if (Look.nowBg == 2) Color.Black else Color(0xFF101114)
    val btn = if (Look.button != 0L) Color(Look.button) else if (a == 0L) base.surfaceVariant else lerp(Color(0xFF24262B), accent, 0.12f)
    val card = lerp(back, Color(0xFF2A2C32), 0.7f)
    val scheme = base.copy(primary = accent, onPrimary = on(accent), background = back, onBackground = Color(0xFFE8EAED),
        surface = back, onSurface = Color(0xFFE8EAED), surfaceVariant = btn, onSurfaceVariant = Color(0xFFBDC1C6), surfaceContainerHighest = card,
        secondaryContainer = lerp(btn, accent, 0.25f), onSecondaryContainer = Color(0xFFE8EAED))
    MaterialTheme(colorScheme = scheme) {
        val glow = Look.nowGlow.let { if (it == 0L) accent else Color(it) }
        Surface(Modifier.fillMaxSize(), color = back) {
            Box(Modifier.fillMaxSize().then(if (Look.nowBg == 0)
                Modifier.background(Brush.radialGradient(listOf(glow.copy(alpha = 0.34f), Color.Transparent), center = androidx.compose.ui.geometry.Offset(0f, 0f), radius = 1600f)) else Modifier)) { content() }
        }
    }
}

@Composable
fun LookPage(onClose: () -> Unit) {
    BackHandler { onClose() }
    LaunchedEffect(Unit) { TvLink.askLook() }
    val colors = listOf(0xFF8AB4F8, 0xFFA142F4, 0xFFF28B82, 0xFFFDD663, 0xFF81C995, 0xFF78D9EC, 0xFFFF8BCB, 0xFFFFFFFF)
    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Look", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton({ Look.reset(); TvLink.askLook() }) { Text("Reset") }
        }
        SwitchRow("Same colours as the TV", "Accent, highlight, glow and background follow Ghost TV's Settings › Appearance", Look.likeTv) { Look.likeTv = it }
        if (!Look.likeTv) {
            ColorChoice("Accent colour", "OK button, sliders and switches", listOf(0L) + colors, Look.accent, "Your phone's colours") { Look.accent = it }
            ColorChoice("Highlight colour", "A button while you press it", listOf(0xFFFFFFFF) + colors.dropLast(1), Look.highlight) { Look.highlight = it }
        }
        ColorChoice("Button colour", "All the other buttons", listOf(0L, 0xFF24262B, 0xFF3C4043) + colors, Look.button, "Matches the accent") { Look.button = it }
        if (!Look.likeTv) {
            Pick("Background", listOf("Accent glow", "Dark", "Black"), Look.bg) { Look.bg = it }
            if (Look.bg == 0) ColorChoice("Background glow", "The glow at the top", listOf(0L) + colors, Look.glow, "Same as accent") { Look.glow = it }
        }
        Pick("Button shape", listOf("Round", "Rounded", "Square"), Look.shape) { Look.shape = it }
        Column {
            Text("Button size · ${Look.size}%", style = MaterialTheme.typography.titleMedium)
            Slider(Look.size.toFloat(), { v -> ((v / 5).roundToInt() * 5).let { if (it != Look.size) Look.size = it } }, valueRange = 80f..130f)
        }
        SwitchRow("Names under buttons", null, Look.labels) { Look.labels = it }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun SwitchRow(title: String, sub: String?, v: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { set(!v) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(v, set)
    }
}

@Composable
private fun Pick(title: String, options: List<String>, now: Int, set: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, o -> FilterChip(i == now, { set(i) }, { Text(o) }) }
        }
    }
}

/** Swatches and a Custom one (rainbow) with hue, saturation and brightness, as on the TV. 0 = [follow]. */
@Composable
private fun ColorChoice(title: String, sub: String, swatches: List<Long>, now: Long, follow: String? = null, set: (Long) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    val isCustom = now != 0L && now !in swatches
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(sub + when { now == 0L && follow != null -> " · $follow"; isCustom -> " · Custom #%06X".format(now and 0xFFFFFF); else -> "" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            swatches.forEach { c ->
                Box(Modifier.size(46.dp).border(3.dp, if (now == c) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape).padding(5.dp).clip(CircleShape)
                    .background(if (c == 0L) MaterialTheme.colorScheme.surfaceContainerHighest else Color(c)).clickable(onClickLabel = title) { custom = false; set(c) }, contentAlignment = Alignment.Center) {
                    if (c == 0L) Icon(Icons.Rounded.Wallpaper, follow, Modifier.size(20.dp))
                }
            }
            Box(Modifier.size(46.dp).border(3.dp, if (isCustom) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape).padding(5.dp).clip(CircleShape)
                .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                .clickable(onClickLabel = "Custom") { custom = !custom })
        }
        if (custom) {
            val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV((if (now == 0L) 0xFF8AB4F8 else now).toInt(), it) } }
            var h by remember { mutableFloatStateOf(start[0]) }; var s by remember { mutableFloatStateOf(start[1]) }; var v by remember { mutableFloatStateOf(start[2]) }
            fun go() = set(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)).toLong() and 0xFFFFFFFFL)
            Text("Hue", style = MaterialTheme.typography.bodySmall); Slider(h, { h = it; go() }, valueRange = 0f..360f)
            Text("Saturation", style = MaterialTheme.typography.bodySmall); Slider(s, { s = it; go() })
            Text("Brightness", style = MaterialTheme.typography.bodySmall); Slider(v, { v = it; go() })
        }
    }
}
