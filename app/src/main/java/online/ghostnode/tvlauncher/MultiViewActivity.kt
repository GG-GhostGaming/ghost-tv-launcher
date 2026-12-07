package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import online.ghostnode.tvlauncher.ui.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Multiview: Ghost TV's own multitasking screen. Fixed layouts (full, half and half,
 * four corners, main + side), each slot holding one Ghost TV panel. No Android
 * windowing: every panel is drawn by Ghost TV.
 *
 * Hardware rules (measured on this TV, see docs/STATUS.md build 83-85): one live HDMI
 * at a time (one HDMI receiver, one video plane), so at most one slot shows HDMI.
 *
 * Remote: arrows move between panels, OK opens the panel's menu (what it shows,
 * full screen, layout), Back leaves full screen, then Multiview.
 */
class MultiViewActivity : ComponentActivity() {
    companion object {
        const val TAG = "GhostMulti"
        /** Between create and destroy: Home doesn't restore picture settings meanwhile. */
        @Volatile var running = false
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, MultiViewActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    /** False while we're not on screen: panels let go of the HDMI input meanwhile. */
    private var shown by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        running = true
        val prefs = Prefs(this)
        // See-through window: the HDMI picture lives on the hardware video plane under
        // every app window, so the HDMI panel is a hole cut through to it.
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f) {
                MultiView(prefs, shown) { finish() }
            }
        }
    }

    override fun onStart() { super.onStart(); shown = true }
    // Left without the closing screen (Home, another app): close for good. Home then puts
    // the picture settings back (RestorePqActivity), and coming back sets them up again.
    override fun onStop() { super.onStop(); shown = false; HdmiWindow.full(); if (!isFinishing) finish() }
    override fun onDestroy() { HdmiWindow.full(); running = false; super.onDestroy() }
}

// ---- Layouts and panels -------------------------------------------------------------

/** A slot, as fractions of the screen (left, top, right, bottom). */
private data class Slot(val l: Float, val t: Float, val r: Float, val b: Float)

private enum class MvLayout(val label: String, val icon: ImageVector, val slots: List<Slot>) {
    FULL("Full screen", Icons.Rounded.CropSquare, listOf(Slot(0f, 0f, 1f, 1f))),
    HALVES("Half and half", Icons.Rounded.VerticalSplit, listOf(Slot(0f, 0f, .5f, 1f), Slot(.5f, 0f, 1f, 1f))),
    CORNERS("Four corners", Icons.Rounded.GridView, listOf(
        Slot(0f, 0f, .5f, .5f), Slot(.5f, 0f, 1f, .5f), Slot(0f, .5f, .5f, 1f), Slot(.5f, .5f, 1f, 1f))),
    MAIN_SIDE("Main and side", Icons.Rounded.SpaceDashboard, listOf(
        Slot(0f, 0f, 2f / 3f, 1f), Slot(2f / 3f, 0f, 1f, .5f), Slot(2f / 3f, .5f, 1f, 1f))),
}

/** What a slot shows: "hdmi:<inputId>", "info" or "empty". */
private const val EMPTY = "empty"
private const val INFO = "info"

/** An HDMI input as the TV reports it. state: 0 connected, 1 standby, 2 nothing plugged in. */
private data class Hdmi(val id: String, val label: String, val state: Int) {
    val status get() = when (state) { 0 -> "Connected"; 1 -> "Standby"; else -> "Nothing connected" }
}

private fun hdmiInputs(ctx: Context): List<Hdmi> = try {
    val tim = ctx.getSystemService(TvInputManager::class.java)
    tim.tvInputList.filter { it.type == TvInputInfo.TYPE_HDMI }.sortedBy { it.id }.map {
        Hdmi(it.id, (it.loadCustomLabel(ctx) ?: it.loadLabel(ctx)).toString(), runCatching { tim.getInputState(it.id) }.getOrDefault(2))
    }
} catch (t: Throwable) { Log.w(MultiViewActivity.TAG, "inputs", t); emptyList() }

private class MvState(private val prefs: Prefs, inputs: List<Hdmi>) {
    var layout by mutableStateOf(runCatching { MvLayout.valueOf(prefs.mvLayout) }.getOrDefault(MvLayout.HALVES))
    /** Panel per slot index (always 4 kept, so switching layouts doesn't lose them). */
    val panels = mutableStateListOf<String>().apply {
        val saved = prefs.mvPanels
        if (saved.isEmpty()) {
            // First time: the first connected HDMI next to the clock.
            add(inputs.firstOrNull { it.state == 0 }?.let { "hdmi:${it.id}" } ?: INFO); add(INFO); add(EMPTY); add(EMPTY)
        } else addAll((saved + List(4) { EMPTY }).take(4))
    }
    var zoomed by mutableStateOf<Int?>(null)

    fun set(slot: Int, what: String) {
        // One live HDMI at a time (this TV has one HDMI receiver): it moves here.
        if (what.startsWith("hdmi:")) for (i in panels.indices) if (i != slot && panels[i].startsWith("hdmi:")) panels[i] = EMPTY
        panels[slot] = what; save()
    }
    fun layout(l: MvLayout) { layout = l; zoomed = null; save() }
    private fun save() { prefs.mvLayout = layout.name; prefs.mvPanels = panels.toList() }
}

@Composable
private fun MultiView(prefs: Prefs, shown: Boolean, onExit: () -> Unit) {
    val ctx = LocalContext.current
    var inputs by remember { mutableStateOf(hdmiInputs(ctx)) }
    val st = remember { MvState(prefs, inputs) }
    var menuFor by remember { mutableStateOf<Int?>(null) }
    val first = remember { FocusRequester() }
    // Inputs plugged in / woken up meanwhile.
    LaunchedEffect(Unit) { while (true) { delay(5000); inputs = hdmiInputs(ctx) } }
    // Setting up (each connected input's picture profile made Multiview's, behind a cover),
    // then the layout, then closing (the user's own settings put back, behind the cover).
    var phase by remember { mutableIntStateOf(PREPARING) }
    val mainHdmi = st.panels.firstOrNull { it.startsWith("hdmi:") }?.removePrefix("hdmi:")
    BackHandler {
        when {
            phase == CLOSING -> {}
            st.zoomed != null -> st.zoomed = null
            else -> { menuFor = null; phase = CLOSING }
        }
    }
    LaunchedEffect(phase) { if (phase == READY) { delay(150); runCatching { first.requestFocus() } } }

    if (phase == READY) BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val gap = if (st.zoomed != null || st.layout == MvLayout.FULL) 0.dp else 12.dp
        val slots = st.zoomed?.let { listOf(it to Slot(0f, 0f, 1f, 1f)) } ?: st.layout.slots.mapIndexed { i, s -> i to s }
        for ((idx, s) in slots) {
            val x = maxWidth * s.l; val y = maxHeight * s.t
            val w = maxWidth * (s.r - s.l); val h = maxHeight * (s.b - s.t)
            key(idx) {
                Panel(st.panels[idx], inputs, shown,
                    Modifier.offset(x + gap / 2, y + gap / 2).size(w - gap, h - gap)
                        .then(if (idx == slots.first().first) Modifier.focusRequester(first) else Modifier),
                    onOk = { menuFor = idx })
            }
        }
    }

    // The layout fades in from the cover.
    val reveal = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(phase) { if (phase == READY) reveal.animateTo(0f, androidx.compose.animation.core.tween(400)) else reveal.snapTo(1f) }
    if (phase == READY && reveal.value > 0f) Box(Modifier.fillMaxSize().background(Bg.copy(alpha = reveal.value)))

    key(phase) {
        when (phase) {
            PREPARING -> {
                // The main panel's input last: Multiview then opens it without another switch.
                val todo = remember { connectedHdmi(ctx).sortedBy { it == mainHdmi } }
                PqCover(restore = false, inputs = todo, text = "Setting up Multiview") { phase = READY }
            }
            CLOSING -> {
                val todo = remember { PqProfile.pending(ctx).intersect(connectedHdmi(ctx).toSet()).toList() }
                PqCover(restore = true, inputs = todo, text = "Closing Multiview") { onExit() }
            }
        }
    }

    if (phase == READY) menuFor?.let { slot ->
        PanelMenu(st, slot, inputs, onDone = { menuFor = null })
    }
}

private const val PREPARING = 0
private const val READY = 1
private const val CLOSING = 2

/** One slot: a focusable frame around its content. */
@Composable
private fun Panel(what: String, inputs: List<Hdmi>, shown: Boolean, modifier: Modifier, onOk: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.focusGlow(shape, 1f).background(Color(0xFF111318))
        .clickable(interactionSource = null, indication = null, onClick = onOk)) {
        when {
            what.startsWith("hdmi:") -> {
                val id = what.removePrefix("hdmi:")
                // A new input is a new TvView: an AndroidView never re-runs its factory.
                key(id) { HdmiPanel(id, inputs.firstOrNull { it.id == id }, shown) }
            }
            what == INFO -> InfoPanel(inputs)
            else -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.AddBox, null, tint = TextLo, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text("Press OK to choose what goes here", style = Type.body)
            }
        }
    }
}

/** A live HDMI input on the TV's video plane (not decoded: drawn by the display hardware). */
@Composable
private fun HdmiPanel(id: String, input: Hdmi?, shown: Boolean) {
    var status by remember(id) { mutableStateOf("Connecting…") }
    var live by remember(id) { mutableStateOf(false) }
    // The TV stretches the input to whatever box it gets: keep the picture's own shape.
    var aspect by remember(id) { mutableFloatStateOf(16f / 9f) }
    // This TV never composites HDMI into an app's TvView (see HdmiWindow): the TvView only
    // opens the input, the hardware draws the picture under our window, and TCL's display
    // service is told where this panel is. The panel itself is a hole through to it.
    val root = androidx.compose.ui.platform.LocalView.current.rootView
    var rect by remember(id) { mutableStateOf<IntArray?>(null) }
    LaunchedEffect(rect) { rect?.let { HdmiWindow.set(it[0], it[1], it[2], it[3]) } }
    // Multiview's picture profile (PqProfile): inputs were prepared behind the setup screen;
    // one that woke up since is prepared now. Then, while it shows, anything that changes
    // those settings (the TV's picture menu, the TV itself) is set back.
    val appCtx = LocalContext.current.applicationContext
    LaunchedEffect(live) {
        if (!live) return@LaunchedEffect
        delay(900)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { PqProfile.prepareCurrent(appCtx, id) } }
        while (true) {
            delay(2000)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { PqProfile.enforce() } }
        }
    }
    // The picture is covered until the hardware window has moved to this panel, then fades
    // in: otherwise a full-screen frame shows through the hole first and then snaps to size.
    // The same on every move (layout change, full screen).
    val cover = remember(id) { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(live, rect) {
        val r = rect
        if (!live || r == null) { cover.snapTo(1f); return@LaunchedEffect }
        if (cover.value < 1f) cover.animateTo(1f, androidx.compose.animation.core.tween(120))
        HdmiWindow.set(r[0], r[1], r[2], r[3], force = true)
        delay(450)
        HdmiWindow.set(r[0], r[1], r[2], r[3], force = true)
        delay(150)
        cover.animateTo(0f, androidx.compose.animation.core.tween(320))
        for (d in longArrayOf(1500, 4000)) { delay(d); HdmiWindow.set(r[0], r[1], r[2], r[3], force = true) }
    }
    // Leaving puts the picture back full screen (MultiViewActivity.onStop); switching inputs
    // doesn't, or the new input would open full screen for a moment.
    Box(Modifier.fillMaxSize().then(if (live) Modifier.drawBehind {
            drawRect(Color.Transparent, blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
            val c = cover.value
            if (c > 0f) drawRect(Color.Black.copy(alpha = c))
        } else Modifier.background(Color.Black)), contentAlignment = Alignment.Center) {
        // Only an input with something on it is opened: while an input with no signal is held
        // open, TCL's no-signal power saving turns the whole backlight down to ~30% (any
        // brightness setting). It opens by itself once the device wakes (inputs are re-read
        // every few seconds) and closes again when it goes to standby.
        if (shown && input?.state == 0) AndroidView(factory = { c ->
            TvView(c).apply {
                // On top and never given a picture: no black backdrop layer under it.
                setZOrderOnTop(true)
                isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setCallback(object : TvView.TvInputCallback() {
                    override fun onVideoAvailable(inputId: String) { live = true; Log.i(MultiViewActivity.TAG, "$inputId live") }
                    override fun onVideoUnavailable(inputId: String, reason: Int) {
                        live = false
                        status = when (reason) {
                            TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING -> "Switching…"
                            TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL -> "No signal"
                            TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING -> "Loading…"
                            else -> "Waiting for a picture…"
                        }
                    }
                    override fun onVideoSizeChanged(inputId: String, width: Int, height: Int) { if (width > 0 && height > 0) aspect = width.toFloat() / height }
                    override fun onConnectionFailed(inputId: String) { live = false; status = "Couldn't open this input" }
                    override fun onDisconnected(inputId: String) { live = false; status = "Input closed" }
                })
                Log.i(MultiViewActivity.TAG, "tune $id")
                tune(id, TvContract.buildChannelUriForPassthroughInput(id))
            }
        }, onRelease = { runCatching { it.reset() } }, modifier = Modifier.aspectRatio(aspect, matchHeightConstraintsFirst = false).fillMaxSize()
            .onGloballyPositioned { co ->
                val b = co.boundsInWindow()
                if (root.width > 0 && root.height > 0 && b.width > 0f) {
                    val kx = HdmiWindow.PANEL_W.toFloat() / root.width; val ky = HdmiWindow.PANEL_H.toFloat() / root.height
                    val r = intArrayOf((b.left * kx).toInt(), (b.top * ky).toInt(), (b.width * kx).toInt(), (b.height * ky).toInt())
                    if (!r.contentEquals(rect)) rect = r
                }
            })
        if (!live) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.SettingsInputHdmi, null, tint = TextMid, modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(12.dp))
            Text(input?.label ?: "HDMI", style = Type.heroSub)
            Text(if (input != null && input.state != 0) input.status else status, style = Type.body)
        }
    }
}

@Composable
private fun InfoPanel(inputs: List<Hdmi>) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000L - System.currentTimeMillis() % 1000) } }
    val time = remember { SimpleDateFormat("h:mm", Locale.getDefault()) }
    val date = remember { SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()) }
    Column(Modifier.fillMaxSize().padding(40.dp), verticalArrangement = Arrangement.Center) {
        Text(time.format(now), style = Type.heroTitle.copy(fontSize = 96.sp, fontWeight = FontWeight.Light))
        Text(date.format(now), style = Type.heroSub.copy(color = TextMid))
        Spacer(Modifier.height(32.dp))
        for (i in inputs) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(when (i.state) { 0 -> Color(0xFF5BD37A); 1 -> Color(0xFFE8B84A); else -> Color(0xFF55585F) }))
            Spacer(Modifier.width(12.dp))
            Text("${i.label} · ${i.status}", style = Type.body)
        }
    }
}

// ---- Panel menu -----------------------------------------------------------------------

@Composable
private fun PanelMenu(st: MvState, slot: Int, inputs: List<Hdmi>, onDone: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
    val grid = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onDone,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides grid) {
            Column(Modifier.ignoreHeldOk().width(620.dp).heightIn(max = 980.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF1B1C21))
                .verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var firstUsed = false
                @Composable fun opt(icon: ImageVector, label: String, sub: String? = null, selected: Boolean = false, run: () -> Unit) {
                    val m = if (!firstUsed) { firstUsed = true; Modifier.focusRequester(first) } else Modifier
                    MenuRow(icon, label, sub, selected, m) { run() }
                }
                Text(if (st.zoomed != null) "Full screen" else "Panel ${slot + 1} of ${st.layout.slots.size}", style = Type.heroSub)
                opt(if (st.zoomed == null) Icons.Rounded.Fullscreen else Icons.Rounded.FullscreenExit,
                    if (st.zoomed == null) "Full screen" else "Back to the layout") {
                    st.zoomed = if (st.zoomed == null) slot else null; onDone()
                }
                Text("Show here", style = Type.rowTitle, modifier = Modifier.padding(top = 10.dp))
                for (i in inputs) opt(Icons.Rounded.SettingsInputHdmi, i.label,
                    i.status + if (st.panels.any { it == "hdmi:${i.id}" } && st.panels[slot] != "hdmi:${i.id}") " · moves here (one HDMI at a time)" else "",
                    selected = st.panels[slot] == "hdmi:${i.id}") { st.set(slot, "hdmi:${i.id}"); onDone() }
                opt(Icons.Rounded.Schedule, "Clock and inputs", selected = st.panels[slot] == INFO) { st.set(slot, INFO); onDone() }
                opt(Icons.Rounded.CheckBoxOutlineBlank, "Nothing", selected = st.panels[slot] == EMPTY) { st.set(slot, EMPTY); onDone() }
                Text("Layout", style = Type.rowTitle, modifier = Modifier.padding(top = 10.dp))
                for (l in MvLayout.values()) opt(l.icon, l.label, "${l.slots.size} panel${if (l.slots.size > 1) "s" else ""}",
                    selected = st.layout == l) { st.layout(l); onDone() }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, sub: String?, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val fg = if (focused) Color.Black else TextHi
    Row(modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.clip(shape)
        .background(if (focused) Color.White else Color(0x14FFFFFF))
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = Type.label.copy(fontSize = 20.sp, color = fg))
            if (sub != null) Text(sub, style = Type.small.copy(color = if (focused) Color(0xFF333333) else TextMid))
        }
        if (selected) Icon(Icons.Rounded.Check, null, tint = fg, modifier = Modifier.size(26.dp))
    }
}
