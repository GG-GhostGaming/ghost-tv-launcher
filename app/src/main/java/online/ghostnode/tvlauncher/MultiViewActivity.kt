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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import kotlinx.coroutines.launch
import androidx.compose.animation.core.animateFloat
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
        /** On screen (started): a Home pane may take play requests. */
        @Volatile var foreground = false
        var instance: MultiViewActivity? = null
            private set
        /** Resumed (has the keys): an app pane you were in gave them back. */
        val resumedState = mutableStateOf(false)
        /** Multiview is the activity with the keys. */
        val topState = mutableStateOf(false)
        /** Some pane shows another app: Multiview is see-through, and Home behind it draws nothing. */
        val hasApps = mutableStateOf(false)
        /** You are in an app pane (the app has the keys): Back is the app's own; the Multiview (TV) button comes back. */
        @Volatile var inAppPane = false
        /** Full Home came up: Multiview, left behind an app, ends (Home restores the picture). */
        fun closeIfOpen(ctx: Context) {
            PlayerActivity.closePane(); homeApp.value = null; endApps()
            instance?.let { if (!it.isFinishing) it.finish() }; instance = null; running = false
            AppWindows.endSession(ctx)   // and whatever else it opened
        }
        /**
         * Multiview to the front. [quiet]: Ghost TV's own doing (an app pane finished opening, a
         * nudge): you stay where you are. Otherwise (the Multiview button) you come out of any
         * pane you're in, a Home pane included, back to choosing panes.
         */
        fun open(ctx: Context, quiet: Boolean = false) = ctx.startActivity(Intent(ctx, MultiViewActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("quiet", quiet))
        /** Bumped by the Multiview button: out of any pane. */
        val outTick = mutableIntStateOf(0)
        /** The Home pane (slot) whose player is playing in its own window over it, or null. */
        val panePlayer = mutableStateOf<Int?>(null)
        /** The app the Home pane opened (it's in that pane, under a hole), or null. */
        val homeApp = mutableStateOf<String?>(null)
    }

    /** App panes' windows close with Multiview (the apps themselves keep running). */
    private fun endAppsHere() = endApps()

    /** False while we're not on screen: panels let go of the HDMI input meanwhile. */
    private var shown by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        running = true; instance = this
        // A mode of its own: nothing from TV mode carries over (its player, its apps).
        PlayerActivity.stopAll(); homeApp.value = null; panePlayer.value = null
        AppWindows.beginSession(this, taskId)
        val prefs = Prefs(this)
        // See-through window: the HDMI picture lives on the hardware video plane under
        // every app window, so the HDMI panel is a hole cut through to it.
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        setContent {
            // The same theme as Home, so a Home pane looks just like Home.
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f, online.ghostnode.tvlauncher.ui.UiState.opts(prefs)) {
                // Always to Home: whatever was behind Multiview, Home is what puts the picture
                // settings back (PqRestore).
                MultiView(prefs, shown) {
                    startActivity(Intent(this, MainActivity::class.java).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    finish()
                }
            }
        }
    }

    override fun onStart() { super.onStart(); shown = true; foreground = true }
    // Multiview stands in for Home while it's open: an app opened from it comes back here on
    // Back (HDMI let go meanwhile). The Home button ends it (MainActivity: closeIfOpen), and
    // Home puts the picture settings back (PqRestore).
    // Not running from the moment it's leaving: Home resumes (and restores) before onDestroy.
    override fun onStop() { super.onStop(); foreground = false; shown = false; HdmiWindow.full() }
    override fun onResume() { super.onResume(); resumedState.value = true }
    /**
     * Multiview has the keys again (not just "resumed": with app windows up Android keeps every
     * visible activity resumed, so that fired while you were still in an app pane, e.g. when
     * its player was moved into the pane, and pulled Multiview over the app).
     */
    override fun onTopResumedActivityChanged(isTop: Boolean) {
        super.onTopResumedActivityChanged(isTop)
        topState.value = isTop
        if (isTop) { inAppPane = false; AppWindows.active = null; FocusRing.clear() }
    }
    /** Multiview (TV) button while in an app pane: back on top (it may still count as resumed). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); inAppPane = false; AppWindows.active = null; FocusRing.clear(); topState.value = true
        if (!intent.getBooleanExtra("quiet", false)) outTick.intValue++
    }
    override fun onPause() { resumedState.value = false; if (isFinishing) running = false; super.onPause() }
    override fun onDestroy() {
        HdmiWindow.full(); running = false; endAppsHere(); if (instance === this) instance = null
        if (isFinishing) { PlayerActivity.closePane(); homeApp.value = null; AppWindows.endSession(this) }
        super.onDestroy()
    }
}

/** Closes the app panes' windows and stops hiding Home. */
private fun endApps() {
    MultiViewActivity.hasApps.value = false; MultiViewActivity.inAppPane = false
    kotlin.concurrent.thread { runCatching { AppWindows.closeAll() } }
}

// ---- Layouts and panels -------------------------------------------------------------

/** A slot, as fractions of the screen (left, top, right, bottom). */
private data class Slot(val l: Float, val t: Float, val r: Float, val b: Float) {
    /**
     * Big enough for a TV app: TV apps assume a whole 16:9 screen and are scaled into the pane,
     * which looks and works well in a 16:9 pane (full screen, the four corners) or a big one
     * (the main pane), and cramped in small or tall ones (side panes, halves). Those take phone
     * and tablet apps only: they lay themselves out for any shape.
     */
    val fitsTvApp: Boolean get() {
        val w = (r - l) * 1920f; val h = (b - t) * 1080f
        val shape = (w / h) / (16f / 9f)
        return kotlin.math.abs(shape - 1f) < 0.2f || (r - l) * (b - t) >= 0.6f
    }
}

private enum class MvLayout(val label: String, val icon: ImageVector, val slots: List<Slot>) {
    FULL("Full screen", Icons.Rounded.CropSquare, listOf(Slot(0f, 0f, 1f, 1f))),
    HALVES("Half and half", Icons.Rounded.VerticalSplit, listOf(Slot(0f, 0f, .5f, 1f), Slot(.5f, 0f, 1f, 1f))),
    CORNERS("Four corners", Icons.Rounded.GridView, listOf(
        Slot(0f, 0f, .5f, .5f), Slot(.5f, 0f, 1f, .5f), Slot(0f, .5f, .5f, 1f), Slot(.5f, .5f, 1f, 1f))),
    MAIN_SIDE("Main and side", Icons.Rounded.SpaceDashboard, listOf(
        Slot(0f, 0f, 2f / 3f, 1f), Slot(2f / 3f, 0f, 1f, .5f), Slot(2f / 3f, .5f, 1f, 1f))),
}

/** What a slot shows: "hdmi:<inputId>", "app:<package>", "home", "info" or "empty". */
private const val EMPTY = "empty"
private const val INFO = "info"
private const val HOME = "home"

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
        // When the Multiview apps list was added: start it with the apps already in panes,
        // and keep them on Home (they were ordinary apps until now).
        if (!prefs.mvSeeded) {
            val inPanes = filter { it.startsWith("app:") }.map { it.removePrefix("app:") }.toSet()
            prefs.mvApps = prefs.mvApps + inPanes; prefs.mvOnHome = prefs.mvOnHome + inPanes; prefs.mvSeeded = true
        }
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
    // Choosing: the arrows move a blinking ring between panes, OK opens the pane's menu,
    // OK twice goes into the pane. In a pane: keys work inside it, Back twice comes out.
    // Choosing, Back does nothing (Multiview stands in for Home); the Home button leaves.
    var sel by remember { mutableIntStateOf(0) }
    var entered by remember { mutableStateOf<Int?>(null) }
    val rootFocus = remember { FocusRequester() }
    var lastBack by remember { mutableLongStateOf(0L) }
    var okJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    /** Where each pane is on screen (left, top, right, bottom fractions), for the player. */
    val rects = remember { mutableStateMapOf<Int, FloatArray>() }
    /** The app the Home pane is opening (package), while it starts. */
    var homeOpening by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // Inputs plugged in / woken up meanwhile.
    LaunchedEffect(Unit) { while (true) { delay(5000); inputs = hdmiInputs(ctx) } }
    // Setting up (each connected input's picture profile made Multiview's, behind a cover),
    // then the layout, then Home puts the user's own settings back.
    var phase by remember { mutableIntStateOf(PREPARING) }
    val mainHdmi = st.panels.firstOrNull { it.startsWith("hdmi:") }?.removePrefix("hdmi:")
    val slots = st.zoomed?.let { listOf(it to Slot(0f, 0f, 1f, 1f)) } ?: st.layout.slots.mapIndexed { i, s -> i to s }
    if (slots.none { it.first == sel }) sel = slots.first().first
    fun back() {
        val now = android.os.SystemClock.uptimeMillis()
        val twice = now - lastBack < 650
        lastBack = if (twice) 0L else now
        when {
            // Twice: out of the pane.
            entered != null -> if (twice) entered = null
            st.zoomed != null -> { st.zoomed = null; lastBack = 0L }
            // Choosing panes: Multiview is Home for now, and Back on Home does nothing.
            // The Home button (or "Leave Multiview" in a pane's menu) leaves.
        }
    }
    // While you're in a Home pane, Ghost TV's player opens in it (PlayerActivity.start): the
    // same full player, drawn at the pane's size over Multiview. Back closes it as usual.
    val enteredHome = entered?.takeIf { st.panels[it] == HOME }
    DisposableEffect(enteredHome) {
        val slot = enteredHome
        PanePlay.handler = if (slot == null) null else { r ->
            val rect = rects[slot]
            if (!MultiViewActivity.foreground || rect == null) false
            else {
                // One thing in the pane: an app it opened goes first.
                MultiViewActivity.homeApp.value?.let { old -> MultiViewActivity.homeApp.value = null; kotlin.concurrent.thread { runCatching { AppWindows.close(old) } } }
                // Its own window over the pane (like an app pane): the Multiview button brings
                // Multiview back over it without closing it, and it keeps playing there.
                MultiViewActivity.panePlayer.value = slot
                MultiViewActivity.inAppPane = true
                PlayerActivity.startInPane(ctx, r, rect); true
            }
        }
        // An app opened there opens in the pane (like TV mode, in miniature), never full screen.
        PanePlay.launch = if (slot == null) null else launch@{ pkg ->
            val rect = rects[slot]
            if (!MultiViewActivity.foreground || rect == null || pkg == ctx.packageName) return@launch false
            // Already in a pane of its own: one window per app.
            if (st.panels.any { it == "app:$pkg" }) {
                android.widget.Toast.makeText(ctx, "That app already has a pane", android.widget.Toast.LENGTH_SHORT).show(); return@launch true
            }
            val dm = ctx.resources.displayMetrics
            val px = intArrayOf((rect[0] * dm.widthPixels).toInt(), (rect[1] * dm.heightPixels).toInt(),
                (rect[2] * dm.widthPixels).toInt(), (rect[3] * dm.heightPixels).toInt())
            PlayerActivity.closePane()
            val old = MultiViewActivity.homeApp.value
            homeOpening = pkg
            scope.launch {
                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    if (old != null && old != pkg) runCatching { AppWindows.close(old) }
                    AppWindows.place(ctx.applicationContext, pkg, px) != null
                }
                homeOpening = null
                if (!ok) {
                    android.widget.Toast.makeText(ctx, AppWindows.errorFor(pkg) ?: "Couldn't open it here", android.widget.Toast.LENGTH_SHORT).show()
                    return@launch
                }
                MultiViewActivity.homeApp.value = pkg
                // Still in that pane: the app takes the keys.
                if (entered == slot) {
                    MultiViewActivity.inAppPane = true; AppWindows.active = pkg
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppWindows.focus(ctx, pkg) }
                    FocusRing.follow(ctx.applicationContext, pkg)
                }
            }
            true
        }
        // Anything else opened from there goes into it too (AppWindows' watcher).
        if (slot != null) rects[slot]?.let { r ->
            val dm = ctx.resources.displayMetrics
            AppWindows.homeRect = intArrayOf((r[0] * dm.widthPixels).toInt(), (r[1] * dm.heightPixels).toInt(),
                (r[2] * dm.widthPixels).toInt(), (r[3] * dm.heightPixels).toInt())
            AppWindows.watch(ctx.applicationContext)
        }
        onDispose { PanePlay.handler = null; PanePlay.launch = null; AppWindows.homeRect = null }
    }
    BackHandler { back() }
    // App panes: Multiview turns see-through (the apps' windows are under it) and Home,
    // under everything, draws nothing (it would cover the HDMI picture).
    val playerSlot by MultiViewActivity.panePlayer
    val homeAppPkg by MultiViewActivity.homeApp
    val homeSlot = st.panels.indexOf(HOME).takeIf { it >= 0 }
    // The Home pane's app: closed by itself (Back out of it) -> Home there again. No Home pane any more -> it goes.
    LaunchedEffect(homeAppPkg, homeSlot) {
        val p = homeAppPkg ?: return@LaunchedEffect
        if (homeSlot == null) { MultiViewActivity.homeApp.value = null; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { AppWindows.close(p) } }; return@LaunchedEffect }
        while (true) {
            delay(2000)
            if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppWindows.alive(p) }) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { AppWindows.close(p) } }
                if (MultiViewActivity.homeApp.value == p) MultiViewActivity.homeApp.value = null
                break
            }
        }
    }
    // The layout changed (2, 3 or 4 panes, a pane full screen): what the Home pane has open
    // goes with it. A layout without the Home pane closes it (nothing runs out of sight).
    val homeShown = homeSlot != null && slots.any { it.first == homeSlot }
    val homeRectF = homeSlot?.let { rects[it] }?.toList()
    LaunchedEffect(homeShown, homeRectF, playerSlot, homeAppPkg, phase) {
        if (phase != READY) return@LaunchedEffect
        if (playerSlot == null) AppWindows.playerPane = null
        if (!homeShown) {
            if (playerSlot != null) PlayerActivity.closePane()
            homeAppPkg?.let { p -> MultiViewActivity.homeApp.value = null; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { AppWindows.close(p) } } }
            return@LaunchedEffect
        }
        val r = homeRectF?.toFloatArray() ?: return@LaunchedEffect
        delay(150)   // the panes settle (a new layout lays out in a few passes)
        val dm = ctx.resources.displayMetrics
        val px = intArrayOf((r[0] * dm.widthPixels).toInt(), (r[1] * dm.heightPixels).toInt(),
            (r[2] * dm.widthPixels).toInt(), (r[3] * dm.heightPixels).toInt())
        if (entered == homeSlot) AppWindows.homeRect = px
        if (playerSlot != null) {
            // (It may still be starting.)
            var pa: PlayerActivity? = null
            for (i in 0 until 40) { pa = PlayerActivity.current?.takeIf { it.inPane }; if (pa != null) break; delay(100) }
            pa?.let { p ->
                p.paneMoved(r)
                val id = p.taskId
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ShizukuShell.exec("am task resize $id ${px[0]} ${px[1]} ${px[2]} ${px[3]}")
                }
                Log.i(MultiViewActivity.TAG, "pane player task $id at ${px.joinToString()}")
                // Kept there (AppWindows' watcher puts it back if it ever leaves the pane).
                AppWindows.playerPane = id to px
                AppWindows.watch(ctx.applicationContext)
            }
        }
        homeAppPkg?.let { p ->
            if (AppWindows.paneOf(p)?.contentEquals(px) == true) return@let
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppWindows.place(ctx.applicationContext, p, px) }
        }
    }
    val anyApp = (st.panels.any { it.startsWith("app:") } || playerSlot != null || homeAppPkg != null) && phase == READY
    val act = ctx as? android.app.Activity
    LaunchedEffect(anyApp) {
        MultiViewActivity.hasApps.value = anyApp
        if (android.os.Build.VERSION.SDK_INT >= 30) act?.setTranslucent(anyApp)
    }
    // Back from an app pane (Back twice there, or the app closed): choosing panes again.
    val resumed by MultiViewActivity.topState
    // (Out of the Home pane's player or app: that's mini Home again, still in that pane.)
    LaunchedEffect(resumed) { if (resumed && entered?.let { st.panels[it].startsWith("app:") } == true) entered = null }
    // The Multiview button: out of whatever pane you're in (a Home pane eats Back itself).
    val out by MultiViewActivity.outTick
    LaunchedEffect(out) { if (out > 0) { entered = null; menuFor = null } }
    // Back into the Home pane that has a player: the player takes the keys again.
    LaunchedEffect(entered, playerSlot) {
        if (entered != null && entered == playerSlot) PlayerActivity.current?.let { p ->
            MultiViewActivity.inAppPane = true
            runCatching { ctx.getSystemService(android.app.ActivityManager::class.java).moveTaskToFront(p.taskId, 0) }
        }
    }
    // Back into the Home pane that has an app open: the app takes the keys again.
    LaunchedEffect(entered, homeAppPkg) {
        val p = homeAppPkg
        if (entered != null && entered == homeSlot && p != null) {
            MultiViewActivity.inAppPane = true; AppWindows.active = p
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppWindows.focus(ctx, p) }
            FocusRing.follow(ctx.applicationContext, p)
        }
    }
    // Choosing: the whole screen holds focus and moves the ring itself, so nothing inside a
    // pane (a Home pane's rows) can take focus until you go in.
    LaunchedEffect(phase, entered, menuFor) {
        if (phase == READY && entered == null && menuFor == null) { delay(80); runCatching { rootFocus.requestFocus() } }
    }

    if (phase == READY) BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)
        // Back is taken here, before Compose turns it into "move focus out of the pane"
        // (which a pane refuses, and the key would be used up there).
        .onPreviewKeyEvent { e ->
            val k = e.nativeKeyEvent
            if (k.keyCode != android.view.KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
            if (k.action == android.view.KeyEvent.ACTION_UP && !k.isCanceled) back()
            true
        }
        .focusRequester(rootFocus).focusable()
        .onKeyEvent { e ->
            if (entered != null) return@onKeyEvent false
            val k = e.nativeKeyEvent
            val down = k.action == android.view.KeyEvent.ACTION_DOWN
            when (k.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down) neighbor(slots, sel, k.keyCode)?.let { sel = it }
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (!down && k.repeatCount == 0) {
                        val pending = okJob
                        if (pending != null && pending.isActive) {
                            pending.cancel(); okJob = null; entered = sel; lastBack = 0L
                        } else okJob = scope.launch { delay(350); okJob = null; menuFor = sel }
                    }
                    true
                }
                else -> false
            }
        }) {
        val gap = if (st.zoomed != null || st.layout == MvLayout.FULL) 0.dp else 12.dp
        for ((idx, s) in slots) {
            val x = maxWidth * s.l; val y = maxHeight * s.t
            val w = maxWidth * (s.r - s.l); val h = maxHeight * (s.b - s.t)
            key(idx) {
                val root = androidx.compose.ui.platform.LocalView.current.rootView
                Panel(prefs, st.panels[idx], inputs, shown, ring = entered == null && sel == idx, inside = entered == idx, playing = playerSlot == idx || (homeAppPkg != null && st.panels[idx] == HOME), opening = homeOpening.takeIf { st.panels[idx] == HOME },
                    Modifier.offset(x + gap / 2, y + gap / 2).size(w - gap, h - gap)
                        .onGloballyPositioned { co ->
                            val b = co.boundsInWindow()
                            if (root.width > 0 && root.height > 0) rects[idx] = floatArrayOf(b.left / root.width, b.top / root.height, b.right / root.width, b.bottom / root.height)
                            // Remembered (as the app pane takes it), so next time its app opens early.
                            if (st.zoomed == null && b.width > 0f) prefs.setMvRect("${st.layout.name}|$idx",
                                intArrayOf(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
                        })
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
                // Apps in panes start opening now, hidden behind Multiview where their pane was
                // last time: their ~10 s start overlaps the picture setup. (When the layout comes
                // up, each pane finds its window already there, or moves it if the pane moved.)
                LaunchedEffect(Unit) {
                    if (st.zoomed != null) return@LaunchedEffect
                    val early = slots.mapNotNull { (idx, _) ->
                        val p = st.panels.getOrNull(idx)?.takeIf { it.startsWith("app:") }?.removePrefix("app:") ?: return@mapNotNull null
                        prefs.mvRect("${st.layout.name}|$idx")?.let { p to it }
                    }
                    if (early.isEmpty()) return@LaunchedEffect
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        if (!AppWindows.supported()) return@withContext
                        for ((p, r) in early) kotlin.concurrent.thread {
                            runCatching { AppWindows.place(ctx, p, r) }.onFailure { android.util.Log.w("GhostAppWin", "early $p", it) }
                        }
                    }
                }
                // The main panel's input last: Multiview then opens it without another switch.
                val todo = remember { connectedHdmi(ctx).sortedBy { it == mainHdmi } }
                PqCover(restore = false, inputs = todo, text = "Setting up Multiview") { phase = READY }
            }
        }
    }
    if (phase == READY) menuFor?.let { slot ->
        PanelMenu(st, slot, inputs, onDone = { menuFor = null }, onLeave = { menuFor = null; onExit() },
            onEnter = { menuFor = null; entered = slot; lastBack = 0L })
    }
}

private const val PREPARING = 0
private const val READY = 1

/** The pane next to [from] in the arrow's direction (nearest centre that way), if any. */
private fun neighbor(slots: List<Pair<Int, Slot>>, from: Int, keyCode: Int): Int? {
    val a = slots.firstOrNull { it.first == from }?.second ?: return null
    val ax = (a.l + a.r) / 2; val ay = (a.t + a.b) / 2
    return slots.filter { it.first != from }.mapNotNull { (i, b) ->
        val dx = (b.l + b.r) / 2 - ax; val dy = (b.t + b.b) / 2 - ay
        val ok = when (keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> b.r <= a.l + 0.001f
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> b.l >= a.r - 0.001f
            android.view.KeyEvent.KEYCODE_DPAD_UP -> b.b <= a.t + 0.001f
            else -> b.t >= a.b - 0.001f
        }
        // Along the arrow counts once, across it twice: right from a big pane goes to the side pane level with it.
        val along = if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT || keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) Math.abs(dx) + 2 * Math.abs(dy) else Math.abs(dy) + 2 * Math.abs(dx)
        if (ok) i to along else null
    }.minByOrNull { it.second }?.first
}

/** One slot. [ring]: the pane being chosen (blinks). [inside]: keys go into this pane. */
@Composable
private fun Panel(prefs: Prefs, what: String, inputs: List<Hdmi>, shown: Boolean, ring: Boolean, inside: Boolean, playing: Boolean = false, opening: String? = null, modifier: Modifier) {
    val shape = RoundedCornerShape(14.dp)
    val accent = LocalAccent.current
    val blink by androidx.compose.animation.core.rememberInfiniteTransition(label = "ring").animateFloat(0.25f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(600), androidx.compose.animation.core.RepeatMode.Reverse), label = "ring")
    Box(modifier.background(Color(0xFF111318))
        .drawWithContent {
            drawContent()
            if (ring) drawRoundRect(accent.copy(alpha = blink), cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()),
                style = androidx.compose.ui.graphics.drawscope.Stroke(5.dp.toPx()))
        }) {
        when {
            // Its player's window is under this pane: cut through to it.
            what == HOME && playing -> Box(Modifier.fillMaxSize().drawBehind {
                drawRoundRect(Color.Transparent, cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()),
                    blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
            })
            what == HOME -> Box(Modifier.fillMaxSize().clip(shape)) {
                HomePane(prefs, inside)
                // An app it opened is starting (it comes up right here).
                if (opening != null) Box(Modifier.fillMaxSize().background(Color(0xCC0B0C10)), contentAlignment = Alignment.Center) {
                    val ctx = LocalContext.current
                    val label = remember(opening) { runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(opening, 0)).toString() }.getOrDefault(opening) }
                    Text("Opening $label…", style = Type.heroSub)
                }
            }
            what.startsWith("app:") -> key(what) { AppPanel(what.removePrefix("app:"), shown, inside) }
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
            // Rounded like the pane's frame: the corners keep the pane's colour over the picture.
            val cr = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx())
            drawRoundRect(Color.Transparent, cornerRadius = cr, blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
            val c = cover.value
            if (c > 0f) drawRoundRect(Color.Black.copy(alpha = c), cornerRadius = cr)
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
                    // Its sound on (an input opened muted elsewhere, e.g. Home's picture-settings restore, stays muted).
                    override fun onVideoAvailable(inputId: String) { live = true; runCatching { setStreamVolume(1f) }; Log.i(MultiViewActivity.TAG, "$inputId live") }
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
                setStreamVolume(1f)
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

/**
 * Home itself (the same composable as the Home screen, so every change to Home shows here
 * too), laid out at full-screen width and drawn smaller: the pane is a scaled-down Home,
 * taller than 16:9 in a tall pane. Nothing in it takes focus until you go in ([inside]);
 * then focus can't leave it. Apps opened from it open full screen (Android can't put
 * another app inside a pane), which closes Multiview.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun HomePane(prefs: Prefs, inside: Boolean) {
    val ctx = LocalContext.current
    var req by remember { mutableStateOf<Pair<String, Long>?>(null) }
    // Going in: the Home button's behaviour (Home tab, top, first item focused).
    LaunchedEffect(inside) { if (inside) req = "Home!" to System.nanoTime() }
    val rootW = androidx.compose.ui.platform.LocalView.current.rootView.width
    BoxWithConstraints(Modifier.fillMaxSize()
        .focusProperties {
            enter = { if (inside) FocusRequester.Default else FocusRequester.Cancel }
            exit = { if (inside) FocusRequester.Cancel else FocusRequester.Default }
        }.focusGroup()) {
        val s = if (rootW > 0) (constraints.maxWidth.toFloat() / rootW).coerceIn(0.2f, 1f) else 0.5f
        val d = androidx.compose.ui.platform.LocalDensity.current
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * s, d.fontScale)) {
            HomeRoot(prefs, 0, req, onOpenSettings = { Remaps.perform(ctx, "ghost:Settings") }, mini = true)
        }
    }
}

/**
 * Another app in this pane: its own window (AppWindows) placed exactly under the pane,
 * seen through a hole. Going in brings the app to the front: it takes the keys (Back included);
 * the remote's Multiview (TV) button comes back out.
 */
@Composable
private fun AppPanel(pkg: String, shown: Boolean, inside: Boolean) {
    val ctx = LocalContext.current.applicationContext
    val root = androidx.compose.ui.platform.LocalView.current.rootView
    var rect by remember { mutableStateOf<IntArray?>(null) }
    var open by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Opening…") }
    val label = remember(pkg) { runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
    LaunchedEffect(shown, rect) {
        val r = rect ?: return@LaunchedEffect
        if (!shown) return@LaunchedEffect
        val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (!AppWindows.supported()) { status = "Apps in panes need the TV's freeform windows setting"; return@withContext false }
            (AppWindows.place(ctx, pkg, r) != null).also { if (!it) AppWindows.errorFor(pkg)?.let { e -> status = e } }
        }
        open = ok
        if (!ok && status == "Opening…") status = "Couldn't open $label"
        // If opening it took the keys (an app that wouldn't open behind): back to choosing,
        // unless you're in this pane or another app pane.
        if (ok && !inside && !MultiViewActivity.inAppPane) MultiViewActivity.open(ctx, quiet = true)
        // Closed by itself (Back out of the app): show that, and open again on the way in.
        while (open) { delay(4000); open = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppWindows.alive(pkg) } }
        status = "$label closed · OK twice to open it again"
    }
    LaunchedEffect(inside) {
        if (!inside) return@LaunchedEffect
        val r = rect ?: return@LaunchedEffect
        MultiViewActivity.inAppPane = true
        AppWindows.active = pkg
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (!AppWindows.alive(pkg)) { if (AppWindows.place(ctx, pkg, r) != null) open = true }
            AppWindows.focus(ctx, pkg)
        }
        FocusRing.follow(ctx, pkg)
    }
    DisposableEffect(pkg) { onDispose { kotlin.concurrent.thread { runCatching { AppWindows.close(pkg) } } } }
    Box(Modifier.fillMaxSize()
        .onGloballyPositioned { co ->
            val b = co.boundsInWindow()
            if (root.width > 0 && b.width > 0f) {
                val r = intArrayOf(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                if (!r.contentEquals(rect)) rect = r
            }
        }
        .then(if (open) Modifier.drawBehind {
            // The app's window fills the pane (AppWindows): cut it out, with the selector's
            // rounded corners.
            drawRoundRect(Color.Transparent, cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()),
                blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
        } else Modifier),
        contentAlignment = Alignment.Center) {
        if (!open) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.Apps, null, tint = TextMid, modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(12.dp))
            Text(label, style = Type.heroSub)
            Text(status, style = Type.body)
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
private fun PanelMenu(st: MvState, slot: Int, inputs: List<Hdmi>, onDone: () -> Unit, onLeave: () -> Unit, onEnter: () -> Unit) {
    val mctx = LocalContext.current
    // Only the Multiview apps (Settings > Multiview apps), phone and tablet apps first.
    val mvApps = remember { Prefs(mctx).mvApps }
    // Small and tall panes: phone and tablet apps only (see Slot.fitsTvApp).
    val tvOk = st.zoomed != null || st.layout.slots.getOrNull(slot)?.fitsTvApp != false
    val apps = remember { runCatching { Apps.load(mctx) }.getOrDefault(emptyList())
        .filter { it.pkg != mctx.packageName && it.pkg in mvApps && (tvOk || !it.tv) }.sortedBy { it.tv } }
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
                // First (focused) row: going into the pane, so a slow "OK twice" (the second OK
                // landing on this menu) still does what was meant. Full screen used to be first,
                // and it closes the other app panes.
                val here = st.panels[slot]
                if (here.startsWith("app:") || here == HOME)
                    opt(Icons.Rounded.Login, "Use this pane", "Same as OK twice · the Multiview button comes back out") { onEnter() }
                opt(if (st.zoomed == null) Icons.Rounded.Fullscreen else Icons.Rounded.FullscreenExit,
                    if (st.zoomed == null) "Full screen" else "Back to the layout") {
                    st.zoomed = if (st.zoomed == null) slot else null; onDone()
                }
                Text("Show here", style = Type.rowTitle, modifier = Modifier.padding(top = 10.dp))
                for (i in inputs) opt(Icons.Rounded.SettingsInputHdmi, i.label,
                    i.status + if (st.panels.any { it == "hdmi:${i.id}" } && st.panels[slot] != "hdmi:${i.id}") " · moves here (one HDMI at a time)" else "",
                    selected = st.panels[slot] == "hdmi:${i.id}") { st.set(slot, "hdmi:${i.id}"); onDone() }
                opt(Icons.Rounded.Home, "Home screen", "Your Home, scaled to fit", selected = st.panels[slot] == HOME) { st.set(slot, HOME); onDone() }
                Text("Apps", style = Type.rowTitle, modifier = Modifier.padding(top = 10.dp))
                if (!tvOk) Text("A small pane: phone and tablet apps only (TV apps go in big panes).", style = Type.body)
                if (apps.isEmpty()) Text(if (tvOk) "No Multiview apps yet. Add them in Ghost TV Settings > Multiview."
                    else "No phone or tablet apps in Multiview yet. Add them in Ghost TV Settings > Multiview.", style = Type.body)
                for (a in apps) opt(if (a.tv) Icons.Rounded.Tv else Icons.Rounded.TabletAndroid, a.label,
                    if (a.tv) "TV version · scaled to fit the pane" else "Phone/tablet version · fits itself to the pane",
                    selected = st.panels[slot] == "app:${a.pkg}") {
                    // One window per app.
                    for (i in st.panels.indices) if (i != slot && st.panels[i] == "app:${a.pkg}") st.panels[i] = EMPTY
                    st.set(slot, "app:${a.pkg}"); onDone()
                }
                opt(Icons.Rounded.Schedule, "Clock and inputs", selected = st.panels[slot] == INFO) { st.set(slot, INFO); onDone() }
                opt(Icons.Rounded.CheckBoxOutlineBlank, "Nothing", selected = st.panels[slot] == EMPTY) { st.set(slot, EMPTY); onDone() }
                Text("Layout", style = Type.rowTitle, modifier = Modifier.padding(top = 10.dp))
                for (l in MvLayout.values()) opt(l.icon, l.label, "${l.slots.size} panel${if (l.slots.size > 1) "s" else ""}",
                    selected = st.layout == l) { st.layout(l); onDone() }
                Spacer(Modifier.height(6.dp))
                opt(Icons.Rounded.ExitToApp, "Leave Multiview", "Back to Home (the Home button does the same)") { onLeave() }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, sub: String?, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
    Row(modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.clip(shape)
        .background(if (focused) online.ghostnode.tvlauncher.ui.Palette.highlight else Color(0x14FFFFFF))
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
