package online.ghostnode.tvlauncher.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.HomeAssistant
import online.ghostnode.tvlauncher.Prefs
import online.ghostnode.tvlauncher.SystemActions
import org.json.JSONObject

/**
 * Smart Home tab: Ghost TV's own tiles for the devices you picked (Settings › Smart
 * home), grouped by room, and the Home Assistant dashboards you picked, side by side.
 */
@Composable
fun SmartHomeTab(prefs: Prefs, onOpenSettings: () -> Unit, onManage: () -> Unit = onOpenSettings) {
    val ha = remember { HomeAssistant(prefs) }
    val dashboards = remember { prefs.haDashboards }
    val titles = remember { prefs.haDashboardTitles }
    var view by remember { mutableStateOf(prefs.haStartView.takeIf { it in dashboards } ?: "") }
    val chipFocus = remember { FocusRequester() }

    Column(Modifier.fillMaxSize()) {
        if (ha.configured) Row(Modifier.padding(start = 58.dp, top = 24.dp, end = 58.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Chip(Icons.Rounded.GridView, "Devices", view == "", if (view == "") Modifier.focusRequester(chipFocus) else Modifier) { view = "" }
            dashboards.forEach { d ->
                Chip(Icons.Rounded.Dashboard, titles[d] ?: d, view == d, if (view == d) Modifier.focusRequester(chipFocus) else Modifier) { view = d }
            }
            Spacer(Modifier.weight(1f))
            Chip(Icons.Rounded.Tune, "Manage", false, Modifier, onManage)
        }
        Box(Modifier.weight(1f)) {
            if (view == "") Devices(prefs, ha, onOpenSettings, onManage)
            else key(view) { Dashboard(prefs, view) { runCatching { chipFocus.requestFocus() } } }
        }
    }
}

@Composable
private fun Chip(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val accent = LocalAccent.current
    val bg = when { focused -> online.ghostnode.tvlauncher.ui.Palette.highlight; selected -> accent.copy(alpha = 0.3f); else -> Surface2 }
    val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
    Row(modifier.focusGlow(shape, 1.05f) { focused = it }.clip(shape).background(bg)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = Type.label.copy(color = fg))
    }
}

// ---- Devices -------------------------------------------------------------------------

@Composable
private fun Devices(prefs: Prefs, ha: HomeAssistant, onOpenSettings: () -> Unit, onManage: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entities by remember { mutableStateOf<List<HomeAssistant.Entity>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<String?>(null) }
    val shown = remember { prefs.haShown }

    suspend fun refresh() {
        val all = withContext(Dispatchers.IO) { ha.states(withAreas = prefs.haGroupRooms) }
        if (all == null) { error = "Couldn't reach Home Assistant at ${prefs.haUrl}"; return }
        error = null
        entities = all.filter { prefs.haOnTab(it.id) }
    }
    LaunchedEffect(ha.configured) {
        if (!ha.configured) return@LaunchedEffect
        while (true) { refresh(); delay(10_000) } // keep tile states fresh while visible
    }
    fun press(e: HomeAssistant.Entity) {
        if (e.domain in HomeAssistant.DISPLAY) { detail = e.id; return }
        // Show the change straight away; the next refresh corrects it if it didn't happen.
        val flipped = when (e.state) { "on" -> "off"; "off" -> "on"; "locked" -> "unlocked"; "unlocked" -> "locked"; "open" -> "closed"; "closed" -> "open"; else -> e.state }
        entities = entities?.map { if (it.id == e.id) it.copy(state = flipped) else it }
        scope.launch { withContext(Dispatchers.IO) { ha.press(e) }; delay(600); refresh() }
    }

    val list = entities.orEmpty()
    LazyVerticalGrid(GridCells.Fixed(5), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 58.dp, end = 58.dp, top = 24.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        if (!ha.configured) {
            item { Tile(Icons.Rounded.Home, "Google Home", "Device controls panel", on = false) { SystemActions.openQuickPanel(ctx) } }
            item { Tile(Icons.Rounded.AddLink, "Connect Home Assistant", "Settings › Smart home", on = false) { onManage() } }
        }
        error?.let { e -> item { Tile(Icons.Rounded.ErrorOutline, "Offline", e, on = false) { scope.launch { refresh() } } } }
        if (ha.configured && entities != null && list.isEmpty() && error == null) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(if (shown.isEmpty()) "Nothing picked yet. Devices from Home Assistant stay hidden until you turn them on."
                    else "None of the devices you picked are on the Smart Home tab (they may be quick panel only).", style = Type.body)
                Box(Modifier.width(300.dp)) { Tile(Icons.Rounded.Tune, "Pick devices", "Settings › Smart home", on = false) { onManage() } }
            }
        }
        val groups = if (prefs.haGroupRooms) list.groupBy { it.area ?: "Other" } else mapOf("" to list)
        groups.forEach { (room, items) ->
            if (room.isNotEmpty() && groups.size > 1) item(span = { GridItemSpan(maxLineSpan) }, key = "room:$room") {
                Text(room, style = Type.rowTitle, modifier = Modifier.padding(top = 6.dp))
            }
            items(items, key = { it.id }) { e ->
                Tile(iconFor(e), e.name, e.summary, on = e.isOn && e.domain !in HomeAssistant.DISPLAY, dim = e.unavailable,
                    onLong = { detail = e.id }) { press(e) }
            }
        }
    }

    val d = detail?.let { id -> list.firstOrNull { it.id == id } }
    if (d != null) HaDetailDialog(ha, d, onDone = { detail = null }, onChanged = { scope.launch { delay(500); refresh() } })
}

fun iconFor(e: HomeAssistant.Entity): ImageVector = when (e.domain) {
    "light" -> if (e.isOn) Icons.Rounded.Lightbulb else Icons.Rounded.LightbulbCircle
    "switch", "input_boolean" -> if (e.isOn) Icons.Rounded.ToggleOn else Icons.Rounded.ToggleOff
    "fan" -> Icons.Rounded.Air
    "cover" -> Icons.Rounded.Blinds
    "lock" -> if (e.state == "locked") Icons.Rounded.Lock else Icons.Rounded.LockOpen
    "media_player" -> if (e.attrs.optString("device_class") == "tv") Icons.Rounded.Tv else Icons.Rounded.Speaker
    "climate" -> Icons.Rounded.Thermostat
    "humidifier" -> Icons.Rounded.WaterDrop
    "vacuum" -> Icons.Rounded.CleaningServices
    "siren" -> Icons.Rounded.Campaign
    "scene" -> Icons.Rounded.Palette
    "script", "button", "input_button" -> Icons.Rounded.PlayCircle
    "automation" -> Icons.Rounded.AutoMode
    "person" -> Icons.Rounded.Person
    "weather" -> Icons.Rounded.WbSunny
    "binary_sensor" -> when (e.attrs.optString("device_class")) {
        "door", "garage_door", "opening" -> Icons.Rounded.DoorFront; "window" -> Icons.Rounded.Window
        "motion", "occupancy", "presence" -> Icons.Rounded.DirectionsWalk; "moisture" -> Icons.Rounded.WaterDrop
        else -> Icons.Rounded.Sensors }
    "sensor" -> when (e.attrs.optString("device_class")) {
        "temperature" -> Icons.Rounded.DeviceThermostat; "humidity" -> Icons.Rounded.WaterDrop
        "battery" -> Icons.Rounded.BatteryStd; "power", "energy" -> Icons.Rounded.Bolt
        else -> Icons.Rounded.Sensors }
    else -> Icons.Rounded.DeviceHub
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Tile(icon: ImageVector, title: String, sub: String, on: Boolean, dim: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(18.dp)
    var m = Modifier.height(150.dp).focusGlow(shape, 1.06f)
        .background(if (on) accent.copy(alpha = 0.85f) else Surface1)
    m = if (onLong != null) m.onHoldOk(onLong).clickable(interactionSource = null, indication = null, onClick = onClick)
        else m.clickable(interactionSource = null, indication = null, onClick = onClick)
    val fg = if (on) Color.Black else if (dim) TextMid else TextHi
    Column(m.padding(18.dp)) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(34.dp))
        Spacer(Modifier.weight(1f))
        Text(title, style = Type.label.copy(color = fg), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(sub, style = Type.small.copy(color = if (on) Color(0xCC000000) else TextMid), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---- Detail: hold OK on a tile -----------------------------------------------------------

@Composable
fun HaDetailDialog(ha: HomeAssistant, e: HomeAssistant.Entity, onDone: () -> Unit, onChanged: () -> Unit, extra: Pair<String, () -> Unit>? = null) {
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    fun run(block: () -> Boolean) = scope.launch { withContext(Dispatchers.IO) { block() }; onChanged() }
    // Local values, so +/- respond at once.
    var bright by remember(e.id) { mutableIntStateOf(if (e.isOn) e.brightness ?: 100 else 0) }
    var temp by remember(e.id) { mutableDoubleStateOf(e.attrs.optDouble("temperature").takeIf { !it.isNaN() } ?: 20.0) }
    var pos by remember(e.id) { mutableIntStateOf(e.attrs.optInt("current_position", if (e.state == "open") 100 else 0)) }
    var vol by remember(e.id) { mutableDoubleStateOf(e.attrs.optDouble("volume_level").takeIf { !it.isNaN() } ?: 0.3) }
    val step = e.attrs.optDouble("target_temp_step").takeIf { !it.isNaN() && it > 0 } ?: 0.5
    var sendBright by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pendingBright by remember { mutableStateOf<Int?>(null) }
    // Closed before a gathered change went out: send it anyway.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { pendingBright?.let { b -> kotlin.concurrent.thread { ha.setBrightness(e, b) } } } }
    val wide = e.domain == "light" && e.dimmable

    Dialog(onDismissRequest = onDone, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = !wide)) {
        Column(Modifier.ignoreHeldOk().then(if (wide) Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max).widthIn(min = 560.dp) else Modifier.width(560.dp)).clip(RoundedCornerShape(24.dp)).background(Color(0xFF1B1C21)).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(iconFor(e), null, tint = TextHi, modifier = Modifier.size(36.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(e.name, style = Type.heroSub)
                    Text(listOfNotNull(e.area, e.summary).joinToString(" · "), style = Type.body)
                }
            }
            val m = Modifier.focusRequester(first)
            when {
                e.domain == "light" && e.dimmable -> {
                    // − / + move 1% at a time; the outer buttons jump 5% or 10%. Quick presses are
                    // gathered up and sent as one change, so the light isn't sent every step.
                    fun by(d: Int) {
                        bright = (bright + d).coerceIn(0, 100); val b = bright
                        sendBright?.cancel(); pendingBright = b
                        sendBright = scope.launch { delay(250); pendingBright = null; withContext(Dispatchers.IO) { ha.setBrightness(e, b) }; onChanged() }
                    }
                    Text("Brightness", style = Type.label)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StepButton("−10%") { by(-10) }
                        StepButton("−5%") { by(-5) }
                        DialogButton(Icons.Rounded.Remove, null, m) { by(-1) }
                        Text("$bright%", style = Type.heroSub, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.width(86.dp))
                        DialogButton(Icons.Rounded.Add, null, Modifier) { by(1) }
                        StepButton("+5%") { by(5) }
                        StepButton("+10%") { by(10) }
                    }
                    if (e.colorful || e.tunableWhite) LightColors(ha, e, onChanged)
                }
                e.domain == "climate" -> Stepper("Target", "${HomeAssistant.fmt(temp)}°", m,
                    minus = { temp -= step; val t = temp; run { ha.setTemperature(e, t) } },
                    plus = { temp += step; val t = temp; run { ha.setTemperature(e, t) } })
                e.domain == "cover" && e.attrs.has("current_position") -> Stepper("Position", "$pos%", m,
                    minus = { pos = (pos - 10).coerceAtLeast(0); val p = pos; run { ha.setCoverPosition(e, p) } },
                    plus = { pos = (pos + 10).coerceAtMost(100); val p = pos; run { ha.setCoverPosition(e, p) } })
                e.domain == "media_player" -> {
                    Stepper("Volume", "${(vol * 100).toInt()}%", m,
                        minus = { vol = (vol - 0.05).coerceAtLeast(0.0); val v = vol; run { ha.setVolume(e, v) } },
                        plus = { vol = (vol + 0.05).coerceAtMost(1.0); val v = vol; run { ha.setVolume(e, v) } })
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DialogButton(Icons.Rounded.SkipPrevious, "Previous") { run { ha.media(e, "media_previous_track") } }
                        DialogButton(Icons.Rounded.PlayArrow, "Play / pause") { run { ha.media(e, "media_play_pause") } }
                        DialogButton(Icons.Rounded.SkipNext, "Next") { run { ha.media(e, "media_next_track") } }
                    }
                }
                else -> {}
            }
            if (e.domain in HomeAssistant.DISPLAY) {
                // Read-only: a few useful attributes.
                listOf("device_class", "last_changed").forEach { k -> e.attrs.optString(k).takeIf { it.isNotBlank() }?.let { Text("$k: $it", style = Type.small) } }
                DialogButton(Icons.Rounded.Close, "Close", m, onDone)
            } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val noStepper = !(e.domain == "light" && e.dimmable) && e.domain !in setOf("climate", "media_player") && !(e.domain == "cover" && e.attrs.has("current_position"))
                DialogButton(if (e.domain in HomeAssistant.ACTIVATE) Icons.Rounded.PlayArrow else Icons.Rounded.PowerSettingsNew,
                    if (e.domain in HomeAssistant.ACTIVATE) "Run" else "Toggle", if (noStepper) m else Modifier) { run { ha.press(e) } }
                extra?.let { (label, action) -> DialogButton(Icons.Rounded.Edit, label, Modifier, action) }
                DialogButton(Icons.Rounded.Close, "Close", Modifier, onDone)
            }
        }
    }
    LaunchedEffect(e.id) { delay(80); runCatching { first.requestFocus() } }
}

/**
 * Colour for a light that has one (as in Home Assistant's light card): your last colours,
 * presets, then hue and saturation (colour lights) and warm-to-cool white (tunable whites),
 * each changed with Left/Right. Changes go out a quarter second after the last press.
 */
@Composable
private fun LightColors(ha: HomeAssistant, e: HomeAssistant.Entity, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { online.ghostnode.tvlauncher.Prefs(ctx) }
    val scope = rememberCoroutineScope()
    var hue by remember(e.id) { mutableFloatStateOf(e.hs?.first ?: 30f) }
    var sat by remember(e.id) { mutableFloatStateOf(e.hs?.second ?: 80f) }
    var k by remember(e.id) { mutableIntStateOf(e.kelvin ?: ((e.minKelvin + e.maxKelvin) / 2)) }
    var recent by remember { mutableStateOf(prefs.haRecentColors) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun remember(code: String) { recent = (listOf(code) + recent.filter { it != code }).take(6); prefs.haRecentColors = recent }
    fun send(code: String, now: Boolean = false) {
        job?.cancel()
        job = scope.launch {
            if (!now) delay(250)
            withContext(Dispatchers.IO) {
                if (code.contains(',')) { val (h, s) = code.split(',').map { it.toFloat() }; ha.setHs(e, h, s) } else ha.setKelvin(e, code.toInt())
            }
            remember(code); onChanged()
        }
    }
    fun colorOf(code: String): Color = if (code.contains(',')) { val (h, s) = code.split(',').map { it.toFloat() }; Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s / 100f, 1f))) }
        else kelvinColor(code.toInt())
    fun apply(code: String) {
        if (code.contains(',')) { val (h, s) = code.split(',').map { it.toFloat() }; hue = h; sat = s } else k = code.toInt()
        send(code, now = true)
    }
    val presets = buildList {
        if (e.colorful) addAll(listOf("0,100", "30,100", "55,100", "120,100", "180,100", "230,100", "275,100", "320,80"))
        if (e.tunableWhite) addAll(listOf(e.minKelvin, (e.minKelvin + e.maxKelvin) / 2, e.maxKelvin).map { it.toString() })
    }
    val usable = recent.filter { (it.contains(',') && e.colorful) || (!it.contains(',') && e.tunableWhite) }
    Text("Colour", style = Type.label)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        (usable + presets.filter { it !in usable }).take(12).forEachIndexed { i, code ->
            Swatch(colorOf(code), recent = i < usable.size) { apply(code) }
        }
    }
    if (e.colorful) {
        LightSlider("Hue", "${hue.toInt()}°", hue / 360f, androidx.compose.ui.graphics.Brush.horizontalGradient(
            listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red))) { d ->
            hue = ((hue + d * 10f) % 360f + 360f) % 360f; send("${hue.toInt()},${sat.toInt()}") }
        LightSlider("Saturation", "${sat.toInt()}%", sat / 100f, androidx.compose.ui.graphics.Brush.horizontalGradient(
            listOf(Color.White, Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f)))))) { d ->
            sat = (sat + d * 5f).coerceIn(0f, 100f); send("${hue.toInt()},${sat.toInt()}") }
    }
    if (e.tunableWhite) {
        val span = (e.maxKelvin - e.minKelvin).coerceAtLeast(1)
        LightSlider("White", "${k}K", (k - e.minKelvin).toFloat() / span, androidx.compose.ui.graphics.Brush.horizontalGradient(
            listOf(kelvinColor(e.minKelvin), kelvinColor(e.maxKelvin)))) { d ->
            k = (k + d * 100).coerceIn(e.minKelvin, e.maxKelvin); send(k.toString()) }
    }
}

/** Rough colour of white light at [k] kelvin, for swatches. */
private fun kelvinColor(k: Int): Color {
    val t = ((k - 2000f) / 4500f).coerceIn(0f, 1f)
    return androidx.compose.ui.graphics.lerp(Color(0xFFFFB46B), Color(0xFFDCE8FF), t)
}

@Composable
private fun Swatch(c: Color, recent: Boolean, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.CircleShape
    Box(Modifier.size(46.dp).focusGlow(shape, 1.15f).clip(shape).background(c)
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        if (recent) Icon(Icons.Rounded.History, null, tint = Color(0x88000000), modifier = Modifier.size(20.dp))
    }
}

/** A value changed with Left/Right (onStep gets -1 or +1), drawn as a bar over [track]. */
@Composable
private fun LightSlider(label: String, value: String, frac: Float, track: androidx.compose.ui.graphics.Brush, onStep: (Int) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.clip(shape).background(Surface2)
        .onPreviewKeyEvent { ev ->
            if (ev.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (ev.key) {
                androidx.compose.ui.input.key.Key.DirectionLeft -> { onStep(-1); true }
                androidx.compose.ui.input.key.Key.DirectionRight -> { onStep(1); true }
                else -> false
            }
        }
        .clickable(interactionSource = null, indication = null) {}
        .padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.label, modifier = Modifier.width(120.dp))
        Row(Modifier.weight(1f).height(24.dp).clip(RoundedCornerShape(8.dp)).background(track), verticalAlignment = Alignment.CenterVertically) {
            val v = frac.coerceIn(0.001f, 0.999f)
            Spacer(Modifier.weight(v))
            Box(Modifier.width(6.dp).fillMaxHeight().background(Color.White))
            Spacer(Modifier.weight(1f - v))
        }
        Text(value, style = Type.small, modifier = Modifier.padding(start = 14.dp).width(70.dp))
        if (focused) Text("◀ ▶", style = Type.small)
    }
}

@Composable
private fun Stepper(label: String, value: String, modifier: Modifier, minus: () -> Unit, plus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(label, style = Type.label, modifier = Modifier.width(110.dp))
        DialogButton(Icons.Rounded.Remove, null, modifier, minus)
        Text(value, style = Type.heroSub, modifier = Modifier.width(110.dp))
        DialogButton(Icons.Rounded.Add, null, Modifier, plus)
    }
}

/** A text button for a bigger step (e.g. "+10%"). */
@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Box(Modifier.focusGlow(shape, 1.05f) { focused = it }.clip(shape).background(if (focused) online.ghostnode.tvlauncher.ui.Palette.highlight else Surface2)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, style = Type.label.copy(color = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi))
    }
}

@Composable
private fun DialogButton(icon: ImageVector, label: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
    Row(modifier.focusGlow(shape, 1.05f) { focused = it }.clip(shape).background(if (focused) online.ghostnode.tvlauncher.ui.Palette.highlight else Surface2)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
        if (label != null) { Spacer(Modifier.width(8.dp)); Text(label, style = Type.label.copy(color = fg)) }
    }
}

// ---- Home Assistant dashboard --------------------------------------------------------------

/**
 * A Home Assistant dashboard, signed in with the token from Settings the way Home
 * Assistant's own app does it (external auth), so there's no login page. Only pages on
 * your Home Assistant open in it, and only they get the token. Freed when you leave it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Dashboard(prefs: Prefs, path: String, onExit: () -> Unit) {
    val base = remember { Uri.parse(prefs.haUrl) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var inside by remember { mutableStateOf(false) }
    // Back while in the dashboard: up to the chips (then Back as usual).
    BackHandler(enabled = inside) { web?.clearFocus(); onExit() }

    AndroidView(factory = { ctx ->
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            isFocusable = true; isFocusableInTouchMode = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            val view = this
            fun ours(url: String?) = url?.let { Uri.parse(it) }?.let { it.scheme == base.scheme && it.host == base.host && it.port == base.port } == true
            addJavascriptInterface(object {
                private fun reply(js: String) = view.post { if (ours(view.url)) view.evaluateJavascript(js, null) }
                @JavascriptInterface fun getExternalAuth(payload: String) {
                    val cb = runCatching { JSONObject(payload).getString("callback") }.getOrNull() ?: return
                    if (!cb.matches(Regex("[A-Za-z0-9_$.]+"))) return
                    reply("$cb(true, {access_token: ${JSONObject.quote(prefs.haToken)}, expires_in: 1800});")
                }
                @JavascriptInterface fun revokeExternalAuth(payload: String) {
                    val cb = runCatching { JSONObject(payload).getString("callback") }.getOrNull() ?: return
                    if (cb.matches(Regex("[A-Za-z0-9_$.]+"))) reply("$cb(true);")
                }
                @JavascriptInterface fun externalBus(message: String) {
                    val m = runCatching { JSONObject(message) }.getOrNull() ?: return
                    if (m.optString("type") == "config/get") {
                        val r = JSONObject().put("id", m.optInt("id")).put("type", "result").put("success", true)
                            .put("result", JSONObject().put("hasSettingsScreen", false).put("canWriteTag", false)
                                .put("hasExoPlayer", false).put("canCommissionMatter", false).put("hasAssist", false))
                        reply("window.externalBus(${r});")
                    }
                }
            }, "externalApp")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !ours(r.url.toString())
                override fun onPageFinished(v: WebView, url: String?) {
                    // No sidebar on the TV (Home Assistant remembers this per browser).
                    v.evaluateJavascript("(function(){if(localStorage.getItem('dockedSidebar')!=='\"always_hidden\"'){" +
                        "localStorage.setItem('dockedSidebar','\"always_hidden\"');location.reload();}})()", null)
                }
            }
            setOnFocusChangeListener { _, f -> inside = f }
            loadUrl(base.buildUpon().path(base.path.orEmpty().trimEnd('/') + "/" + path)
                .appendQueryParameter("external_auth", "1").build().toString())
            web = this
        }
    }, modifier = Modifier.fillMaxSize().padding(start = 58.dp, end = 58.dp, top = 16.dp, bottom = 24.dp).clip(RoundedCornerShape(18.dp))
        .onFocusChanged { if (it.hasFocus) web?.requestFocus() },
        onRelease = { it.stopLoading(); it.destroy() })
}
