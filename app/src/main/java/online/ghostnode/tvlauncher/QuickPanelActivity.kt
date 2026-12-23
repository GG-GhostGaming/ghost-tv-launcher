@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package online.ghostnode.tvlauncher

import android.app.ActivityOptions
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.ui.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ghost TV quick settings: a side panel over whatever is on screen, like Google
 * TV's. Opened from the gear on Home or a remote button (Settings → Remote buttons).
 * Built from scratch in Compose; tiles, side, width and sections are customisable.
 */
class QuickPanelActivity : ComponentActivity() {
    private var closing by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        val prefs = Prefs(this)
        if (prefs.qsNotifications) ensureNotificationAccess(this, true)
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f, online.ghostnode.tvlauncher.ui.UiState.opts(prefs)) {
                QuickPanel(prefs, closing, onClose = { closing = true }, onClosed = { finishQuiet() }, onLaunched = { finishQuiet() },
                    // Only one overlay at a time: this closes the app switcher if it's up (once we're drawn and about to slide in).
                    onEntering = { Overlays.shown(this) { closing = true } })
            }
        }
    }

    /** Every key the panel's window gets (Compose only sees them while something in it is focused). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            android.util.Log.d("GhostPanel", "window key ${event.keyCode} viewFocus=${currentFocus?.javaClass?.simpleName}")
        return super.dispatchKeyEvent(event)
    }

    /** Opened again (same button pressed while showing): close, like a toggle. */
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); closing = true }

    /** Anything else came to the front: don't linger behind it. */
    override fun onStop() { super.onStop(); if (!isFinishing) finishQuiet() }

    override fun onDestroy() { Overlays.gone(this); super.onDestroy() }

    private fun finishQuiet() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, QuickPanelActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        /** Grant/revoke our notification listener via the shell (no settings page needed). */
        fun ensureNotificationAccess(ctx: Context, on: Boolean) {
            val cn = ComponentName(ctx, GhostNotifications::class.java).flattenToString()
            val granted = ctx.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(ctx, GhostNotifications::class.java))
            if (granted == on) return
            Thread {
                try { if (ShizukuShell.hasPermission()) ShizukuShell.exec("cmd notification ${if (on) "allow" else "disallow"}_listener $cn") }
                catch (_: Throwable) {}
            }.start()
        }
    }
}

private val PanelBg = Color(0xFF1E2329)
private val TileBg = Color(0xFF2A3038)

@Composable
private fun QuickPanel(prefs: Prefs, closing: Boolean, onClose: () -> Unit, onClosed: () -> Unit, onLaunched: () -> Unit, onEntering: () -> Boolean) {
    val left = prefs.qsLeft
    // Over Ghost TV's player: no dimming; the video moves aside into the space left beside the panel.
    val overPlayer = remember { PlayerRoom.active }
    val dim = prefs.qsDim && !overPlayer
    var mine by remember { mutableStateOf<PlayerRoom.Room?>(null) }
    fun claim() {
        // Panel 544 (or 790) wide, 48 from the edge; keep 32 clear of it and 48 from the other edge.
        val covered = ((if (prefs.qsWide) 790f else 544f) + 48f + 32f) / 1920f
        val edge = 48f / 1920f
        mine = PlayerRoom.claim(if (left) PlayerRoom.Room(l = covered, r = edge) else PlayerRoom.Room(l = edge, r = covered))
    }
    DisposableEffect(Unit) { onDispose { mine?.let { PlayerRoom.release(it) } } }

    // Built and drawn (hidden) first, then slid in; data shows once it's in place. The slide
    // is an Animatable read only while drawing, so nothing is rebuilt while it runs, and the
    // focus ring holds still until it's over (else the panel's picture is redone each frame).
    val p = remember { androidx.compose.animation.core.Animatable(0f) }
    var still by remember { mutableStateOf(true) }
    var gone by remember { mutableStateOf(false) }
    val entered = remember { Entrance.newSignal() }
    val ease = androidx.compose.animation.core.FastOutSlowInEasing
    LaunchedEffect(Unit) {
        Entrance.awaitDrawn(); if (onEntering()) delay(Entrance.OUT_MS + 40L)
        Entrance.mark("panel-in") { if (overPlayer) claim(); p.animateTo(1f, tween(Entrance.IN_MS, easing = ease)) }
        still = false; entered.complete(Unit)
    }
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        still = true
        Entrance.mark("panel-out") {
            val released = mine?.let { PlayerRoom.release(it); true } == true
            p.animateTo(0f, tween(Entrance.OUT_MS, easing = ease))
            // Over the player: stay (invisible) until the video has grown back, so this
            // window isn't torn down in the middle of that.
            gone = true   // not drawn at all from here (the 1/255 pre-draw is only for coming in)
            if (released) delay((Entrance.GLIDE_MS - Entrance.OUT_MS + 60).toLong())
        }
        onClosed()
    }

    CompositionLocalProvider(online.ghostnode.tvlauncher.ui.LocalRingStill provides still) {
    Box(Modifier.fillMaxSize().drawBehind { if (dim) drawRect(Color.Black.copy(alpha = 0.6f * p.value)) }) {
        Box(Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
            .graphicsLayer { val v = p.value; translationX = (1f - v) * size.width * (if (left) -1f else 1f); alpha = if (gone) 0f else (v * 1.6f).coerceIn(Entrance.HIDDEN_ALPHA, 1f)
                // Drawn once into its own layer, then only that picture moves and fades: the
                // panel's tiles aren't re-drawn every frame of the slide (this TV's GPU is slow).
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }) {
            // Google TV: a floating card 544 wide, 32 from top/bottom, 48 from the edge.
            val shape = RoundedCornerShape(32.dp)
            Box(Modifier.padding(start = if (left) 48.dp else 0.dp, end = if (left) 0.dp else 48.dp, top = 32.dp, bottom = 32.dp)
                .width(if (prefs.qsWide) 790.dp else 544.dp).fillMaxHeight().clip(shape).background(PanelBg)) {
                PanelContent(prefs, entered, onClose, onLaunched)
            }
        }
    }
    }
}

@Composable
private fun PanelContent(prefs: Prefs, entered: kotlinx.coroutines.Deferred<Unit>, onClose: () -> Unit, onLaunched: () -> Unit) {
    val ctx = LocalContext.current
    val cols = if (prefs.qsWide) 3 else 2

    // Home Assistant tiles show only while that device is allowed in the panel (Settings › Smart home);
    // the others are kept (in place) for when it's allowed again.
    val hiddenHa = remember { prefs.qsTiles.filter { it.startsWith("ha:") && !prefs.haOnPanel(it.removePrefix("ha:")) } }
    val tiles = remember { mutableStateListOf<String>().apply { addAll(prefs.qsTiles - hiddenHa.toSet()) } }
    // New in build 46: the app switcher tile, added once for panels set up before it existed.
    LaunchedEffect(Unit) { if (!prefs.qsRecentsAdded) { prefs.qsRecentsAdded = true; if ("recents" !in tiles) { tiles.add("recents"); prefs.qsTiles = tiles.toList() + hiddenHa } } }
    var haDetail by remember { mutableStateOf<String?>(null) }
    val panelScope = rememberCoroutineScope()
    fun save() { prefs.qsTiles = tiles.toList() + hiddenHa }
    var editing by remember { mutableStateOf(false) }
    var lifted by remember { mutableStateOf<String?>(null) }
    // The lifted tile has been moved down past the last row, onto the Remove box: OK removes it.
    var toRemove by remember { mutableStateOf(false) }
    LaunchedEffect(lifted) { if (lifted == null) toRemove = false }
    var detail by remember { mutableStateOf<StatusBarNotification?>(null) }
    val reqs = remember { HashMap<String, FocusRequester>() }
    fun req(id: String) = reqs.getOrPut(id) { FocusRequester() }
    var focusTarget by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var focusedId by remember { mutableStateOf<String?>(null) }   // tile (or "add:" option) that has focus
    var gearFocused by remember { mutableStateOf(false) }
    var keyed by remember { mutableStateOf(false) }   // a key was pressed here: stop steering first focus
    fun tracked(id: String) = Modifier.focusRequester(req(id))
        .onFocusChanged {
            if (it.isFocused) { focusedId = id; android.util.Log.d("GhostPanel", "focus -> $id") }
            else if (focusedId == id) focusedId = null
        }
    val firstReq = remember { FocusRequester() }   // "All settings", focused first like Google TV

    // Live state for the tiles.
    var net by remember { mutableStateOf("…") }
    var btOn by remember { mutableStateOf(QuickTiles.bluetoothOn(ctx)) }
    var sleep by remember { mutableIntStateOf(QuickTiles.sleepLeft(prefs)) }
    var apps by remember { mutableStateOf<Map<String, AppEntry>>(emptyMap()) }
    var appTiles by remember { mutableStateOf<Map<String, TileInfo>>(emptyMap()) }
    var ha by remember { mutableStateOf<Map<String, HomeAssistant.Entity>>(emptyMap()) }
    var restartArmed by remember { mutableLongStateOf(0L) }
    val haClient = remember { HomeAssistant(prefs) }

    LaunchedEffect(Unit) { val n = withContext(Dispatchers.IO) { QuickTiles.networkStatus(ctx) }; entered.await(); net = n }
    LaunchedEffect(Unit) { while (true) { sleep = QuickTiles.sleepLeft(prefs); btOn = QuickTiles.bluetoothOn(ctx); delay(2000) } }
    LaunchedEffect(editing) {
        if (editing || tiles.any { it.startsWith("app:") })
            withContext(Dispatchers.Default) { Apps.load(ctx).associateBy { it.pkg } }.let { entered.await(); apps = it }
    }
    LaunchedEffect(editing) {
        if (editing || tiles.any { it.startsWith("qs:") })
            withContext(Dispatchers.Default) {
                QuickTiles.appTiles(ctx).associate { t ->
                    "qs:${t.component}" to TileInfo(t.label, if (t.icon == null) Icons.Rounded.Extension else null,
                        t.icon?.let { d -> runCatching { d.toBitmap(96, 96).asImageBitmap() }.getOrNull() },
                        ctx.packageManager.let { pm -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(t.component.substringBefore('/'), 0)).toString() }.getOrNull() },
                        null, mono = true)
                }
            }.let { entered.await(); appTiles = it }
    }
    LaunchedEffect(editing) {
        if (haClient.configured && (editing || tiles.any { it.startsWith("ha:") }))
            withContext(Dispatchers.IO) { haClient.states(withAreas = false).orEmpty().filter { prefs.haOnPanel(it.id) }.associateBy { it.id } }
                .let { entered.await(); ha = it }
    }
    // Focus while still hidden, so the focus change isn't redrawn during the slide.
    // Retried until it takes: on this slow TV one frame isn't always enough, and with
    // nothing focused the first Down went nowhere (it took an Up to get focus in).
    LaunchedEffect(Unit) {
        // (Android also gives the window a first focus of its own, the volume row: overridden.)
        repeat(90) { androidx.compose.runtime.withFrameNanos { }; if (gearFocused || keyed) return@LaunchedEffect; runCatching { firstReq.requestFocus() } }
    }
    LaunchedEffect(focusTarget) {
        val id = focusTarget?.first ?: return@LaunchedEffect
        repeat(30) { androidx.compose.runtime.withFrameNanos { }; if (focusedId == id) return@LaunchedEffect; runCatching { req(id).requestFocus() } }
    }

    BackHandler {
        when {
            detail != null -> detail = null
            toRemove -> toRemove = false
            lifted != null -> lifted = null
            editing -> editing = false
            else -> onClose()
        }
    }

    fun removeTile(id: String) {
        // Focus goes to its neighbour first, then it's removed: focus is never without a home.
        val at = tiles.indexOf(id)
        val next = tiles.getOrNull(at + 1) ?: tiles.getOrNull(at - 1)
        next?.let { runCatching { req(it).requestFocus() } }
        tiles.remove(id); save(); lifted = null; toRemove = false
        next?.let { focusTarget = it to System.nanoTime() }
    }

    fun press(id: String) {
        if (editing) {
            if (lifted == id && toRemove) { removeTile(id); return }
            lifted = if (lifted == id) null else id; return
        }
        if (id == "restart") {
            val now = System.currentTimeMillis()
            if (now - restartArmed > 4000) { restartArmed = now; return }
        }
        if (id.startsWith("ha:")) {
            ha[id.removePrefix("ha:")]?.let { e ->
                val flipped = when (e.state) { "on" -> "off"; "off" -> "on"; "locked" -> "unlocked"; "unlocked" -> "locked"; else -> e.state }
                ha = ha + (e.id to e.copy(state = flipped))
            }
        }
        if (QuickTiles.run(ctx, prefs, id)) onLaunched() else sleep = QuickTiles.sleepLeft(prefs)
    }

    fun tileInfo(id: String): TileInfo? = when {
        id.startsWith("app:") -> apps[id.removePrefix("app:")]?.let { TileInfo(it.label, null, it.icon, null, null) }
            ?: TileInfo(id.removePrefix("app:").substringAfterLast('.'), Icons.Rounded.Apps, null, null, null)
        id.startsWith("qs:") -> appTiles[id] ?: TileInfo(id.substringAfterLast('.'), Icons.Rounded.Extension, null, null, null)
        id.startsWith("ha:") -> {
            val e = ha[id.removePrefix("ha:")]
            TileInfo(e?.name ?: id.removePrefix("ha:"), e?.let { online.ghostnode.tvlauncher.ui.iconFor(it) } ?: Icons.Rounded.Lightbulb, null, e?.summary,
                e?.let { it.isOn })
        }
        else -> QuickTiles.def(id)?.let { d ->
            when (id) {
                "sleep" -> TileInfo(d.label, d.icon, null, if (sleep > 0) "$sleep min" else "Off", sleep > 0)
                "network" -> TileInfo(d.label, if (net == "Offline") Icons.Rounded.WifiOff else d.icon, null, net.removePrefix("Wi-Fi · ").takeIf { it != "Wi-Fi" && it != "…" }, null)
                "bluetooth" -> TileInfo(d.label, if (btOn) d.icon else Icons.Rounded.BluetoothDisabled, null, if (btOn) null else "Off", null)
                "restart" -> TileInfo(d.label, d.icon, null,
                    if (System.currentTimeMillis() - restartArmed < 4000) "Press again" else null, if (System.currentTimeMillis() - restartArmed < 4000) true else null)
                else -> TileInfo(d.label, d.icon, null, null, null)
            }
        }
    }

    detail?.let { n ->
        NotificationDetail(ctx, n, onClose = { detail = null }, onLaunched = onLaunched)
        return
    }

    Column(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        keyed = true
        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0)
            android.util.Log.d("GhostPanel", "key ${e.key.keyCode} focus=${focusedId ?: (if (gearFocused) "gear" else "other")} editing=$editing lifted=$lifted tiles=${tiles.size}")
        false
    }.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {

        Header(prefs, net, sleep, firstReq, { gearFocused = it },
            onSettings = { SystemActions.openSettings(ctx); onLaunched() },
            onGhost = { QuickTiles.run(ctx, prefs, "ghost"); onLaunched() })

        if (prefs.qsVolume && !editing) VolumeRow()
        if (prefs.qsBrightness && !editing) BrightnessRow()
        if (!editing) NowPlaying(entered, onLaunched)

        // ---- Tiles ----
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (editing) Text("Edit tiles", style = Type.rowTitle, modifier = Modifier.weight(1f))
            }
            if (editing) Text(when {
                toRemove -> "OK removes it. Up puts it back."
                lifted != null -> "Move with the arrows, OK to drop. Down past the last row to remove it."
                else -> "OK picks a tile up to move or remove it."
            }, style = Type.small)
            // One parent for every tile (not a Row per line): a tile moved to another line is
            // the same node, so it keeps focus. With a Row per line it was rebuilt, focus fell
            // out of the panel and the next arrows went astray.
            TileGrid(cols, 12.dp, Modifier.onPreviewKeyEvent { e ->
                val id = lifted ?: return@onPreviewKeyEvent false
                val i = tiles.indexOf(id)
                if (i < 0) { lifted = null; return@onPreviewKeyEvent false }
                if (toRemove) {
                    // On the Remove box: Up puts it back, other arrows do nothing (OK removes it).
                    when (e.key) {
                        Key.DirectionUp -> { if (e.type == KeyEventType.KeyDown) toRemove = false; return@onPreviewKeyEvent true }
                        Key.DirectionLeft, Key.DirectionRight, Key.DirectionDown -> return@onPreviewKeyEvent true
                        else -> return@onPreviewKeyEvent false
                    }
                }
                val j = when (e.key) {
                    Key.DirectionLeft -> i - 1; Key.DirectionRight -> i + 1
                    Key.DirectionUp -> i - cols; Key.DirectionDown -> i + cols
                    else -> return@onPreviewKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown) {
                    // Down into a short last line goes to its end; past the last line, nothing.
                    val t = when {
                        j in tiles.indices -> j
                        j > tiles.lastIndex && e.key == Key.DirectionDown && i / cols < tiles.lastIndex / cols -> tiles.lastIndex
                        else -> i
                    }
                    // Down from the last row: onto the Remove box.
                    if (e.key == Key.DirectionDown && j > tiles.lastIndex && t == i) toRemove = true
                    if (t != i) { tiles.removeAt(i); tiles.add(t, id); save(); focusTarget = id to System.nanoTime() }
                }
                true
            }) {
                tiles.forEach { id ->
                    key(id) {
                        val info = tileInfo(id) ?: TileInfo(id, Icons.Rounded.HelpOutline, null, null, null)
                        Tile(info, lifted = lifted == id, editing = editing, modifier = tracked(id),
                            onClick = { press(id) },
                            onLong = {
                                // In Edit tiles a hold is just OK (picks up / drops): nothing is removed
                                // by holding; removing is moving it onto the Remove box.
                                if (editing) press(id)
                                else if (id == "sleep") { QuickTiles.setSleep(ctx, prefs, 0); sleep = 0 }
                                // Lights etc.: brightness / temperature / volume panel (Edit tiles from there).
                                else if (id.startsWith("ha:") && ha[id.removePrefix("ha:")] != null) haDetail = id.removePrefix("ha:")
                                else { editing = true; focusTarget = id to System.nanoTime() }
                            })
                    }
                }
            }
            if (tiles.isEmpty()) Text("No tiles. Add some below.", style = Type.body)
            if (editing && lifted != null) RemoveBox(toRemove)
        }

        if (editing) AddTiles(tiles, cols, apps, appTiles, ha, haClient.configured, { tracked("add:$it") }) { id, next ->
            // The option being added goes away: focus moves to the next option first, so it's never lost.
            val to = next?.let { "add:$it" } ?: id
            runCatching { req(to).requestFocus() }
            tiles.add(id); save()
            focusTarget = to to System.nanoTime()
        }

        haDetail?.let { hid -> ha[hid]?.let { e ->
            online.ghostnode.tvlauncher.ui.HaDetailDialog(haClient, e, onDone = { haDetail = null },
                onChanged = { panelScope.launch { kotlinx.coroutines.delay(500); ha = kotlinx.coroutines.withContext(Dispatchers.IO) { haClient.states(withAreas = false).orEmpty().filter { prefs.haOnPanel(it.id) }.associateBy { it.id } } } },
                extra = "Edit tiles" to { haDetail = null; editing = true; focusTarget = "ha:$hid" to System.nanoTime() })
        } }
        if (prefs.qsNotifications && !editing) Notifications(onDetail = { detail = it })

        // ---- Footer: wordmark left, edit / options right (Google TV: logo + help) ----
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ghost TV", style = Type.label.copy(fontSize = 24.sp, color = TextMid), modifier = Modifier.weight(1f).padding(start = 12.dp))
            Chip(if (editing) Icons.Rounded.Check else Icons.Rounded.Edit, if (editing) "Done" else "Edit tiles") {
                editing = !editing; lifted = null
                // Either way, onto the first tile. (Into Edit tiles it stayed on this button, which
                // the Add list pushes to the very bottom: Down had nowhere to go until you pressed Up.)
                tiles.firstOrNull()?.let { focusTarget = it to System.nanoTime() }
            }
            if (!editing) Chip(Icons.Rounded.Tune, "Panel options") {
                online.ghostnode.tvlauncher.core.Open.homeTab("Settings", "QuickPanel", ctx)
                onLaunched()
            }
        }
    }
}

/** Where a lifted tile is moved to be removed: shown only while a tile is lifted, lit while it's on it. */
@Composable
private fun RemoveBox(active: Boolean) {
    val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(active) { if (active) runCatching { bring.bringIntoView() } }
    val shape = RoundedCornerShape(28.dp)
    val red = Color(0xFFE5484D)
    Row(Modifier.fillMaxWidth().height(84.dp).bringIntoViewRequester(bring).clip(shape)
        .background(if (active) red else Color.Transparent)
        .border(2.dp, if (active) red else red.copy(alpha = 0.5f), shape)
        .padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Delete, null, tint = if (active) Color.White else red, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(14.dp))
        Text(if (active) "Press OK to remove" else "Remove (move a tile down here)",
            style = Type.label.copy(color = if (active) Color.White else red.copy(alpha = 0.9f), fontSize = 22.sp))
    }
}

/** Tiles in [cols] equal columns, all children of one layout (so moving one keeps its node and focus). */
@Composable
private fun TileGrid(cols: Int, gap: androidx.compose.ui.unit.Dp, modifier: Modifier, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, modifier) { ms, c ->
        val g = gap.roundToPx()
        val w = ((c.maxWidth - g * (cols - 1)) / cols).coerceAtLeast(0)
        val ps = ms.map { it.measure(androidx.compose.ui.unit.Constraints(minWidth = w, maxWidth = w)) }
        val rows = ps.chunked(cols)
        val hs = rows.map { r -> r.maxOf { it.height } }
        val h = hs.sum() + g * (hs.size - 1).coerceAtLeast(0)
        layout(c.maxWidth, h) {
            var y = 0
            rows.forEachIndexed { r, row -> row.forEachIndexed { k, p -> p.place(k * (w + g), y) }; y += hs[r] + g }
        }
    }
}

private data class TileInfo(val label: String, val icon: ImageVector?, val image: ImageBitmap?, val sub: String?, val on: Boolean?, val mono: Boolean = false)

@Composable
private fun Header(prefs: Prefs, net: String, sleep: Int, settingsFocus: FocusRequester, onGearFocus: (Boolean) -> Unit, onSettings: () -> Unit, onGhost: () -> Unit) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(5_000) } }
    val time = remember(prefs.clock24h) { SimpleDateFormat(if (prefs.clock24h) "HH:mm" else "h:mm a", Locale.getDefault()) }
    val date = remember { SimpleDateFormat("EEE, MMM dd", Locale.getDefault()) }
    val accent = LocalAccent.current
    Row(Modifier.padding(start = 6.dp, top = 12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).padding(top = 18.dp)) {
            Text(date.format(now), style = Type.body.copy(fontSize = 26.sp, color = TextMid))
            Text(time.format(now), style = Type.heroTitle.copy(fontSize = 48.sp, lineHeight = 60.sp))
            val extra = listOfNotNull(net.takeIf { it != "…" }, if (sleep > 0) "Sleep in $sleep min" else null).joinToString("  ·  ")
            if (extra.isNotBlank()) Text(extra, style = Type.small.copy(fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // "All settings" gear (focused first) and the avatar (Ghost TV settings), like Google TV.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            var f by remember { mutableStateOf(false) }
            Box(Modifier.size(62.dp).focusRequester(settingsFocus).focusGlow(CircleShape, 1.1f) { f = it; onGearFocus(it) }
                .background(if (f) Color(0xFFE3F1FF) else TileBg)
                .clickable(interactionSource = null, indication = null, onClick = onSettings), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Settings, "All settings", tint = if (f) Color(0xFF0B1A2A) else TextHi, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.height(4.dp))
            Text("All settings", style = Type.small.copy(fontSize = 22.sp, color = TextHi))
        }
        Spacer(Modifier.width(16.dp))
        var g by remember { mutableStateOf(false) }
        Box(Modifier.size(56.dp).focusGlow(CircleShape, 1.1f) { g = it }.background(accent.copy(alpha = 0.85f))
            .clickable(interactionSource = null, indication = null, onClick = onGhost), contentAlignment = Alignment.Center) {
            Text((prefs.jfUserName.firstOrNull()?.uppercase() ?: "G"), style = Type.tab.copy(color = Color.Black, fontSize = 26.sp))
        }
    }
}

/** Google TV style tile: 108 tall, icon on the left, label beside it. */
@Composable
private fun Tile(info: TileInfo, lifted: Boolean, editing: Boolean, modifier: Modifier, onClick: () -> Unit, onLong: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(28.dp)
    val bg = when {
        lifted -> accent
        focused -> Color(0xFFE3F1FF)
        info.on == true -> accent.copy(alpha = 0.35f)
        else -> TileBg
    }
    val fg = if (focused || lifted) Color(0xFF0B1A2A) else TextHi
    Box(modifier.height(108.dp).focusGlow(shape, if (lifted) 1.08f else 1.04f) { focused = it }.background(bg)
        .then(if (editing && !focused) Modifier.border(1.dp, Color(0x40FFFFFF), shape) else Modifier)
        // Hold OK is handled once, here. (combinedClickable's onLongClick fired it a second
        // time: hold to start editing, and the second call, now editing, removed the tile.)
        .onHoldOk(onLong)
        .clickable(interactionSource = null, indication = null, onClick = onClick)) {
    Row(Modifier.fillMaxSize().padding(start = 20.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            info.image != null && info.mono -> Icon(androidx.compose.ui.graphics.painter.BitmapPainter(info.image), null, tint = fg, modifier = Modifier.size(40.dp))
            info.image != null -> Image(info.image, null, Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
            info.icon != null -> Icon(info.icon, null, tint = if (info.on == true && !focused && !lifted) accent else fg, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(info.label, style = Type.label.copy(color = fg, fontSize = 26.sp), maxLines = if (info.sub == null) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (info.sub != null) Text(info.sub, style = Type.small.copy(fontSize = 17.sp, color = if (focused || lifted) Color(0x990B1A2A) else TextMid),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    // In a corner, not beside the label (there it squeezed labels into breaking mid-word).
    if (editing) Icon(if (lifted) Icons.Rounded.OpenWith else Icons.Rounded.DragIndicator, null, tint = fg.copy(alpha = 0.6f),
        modifier = Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 12.dp).size(18.dp))
    }
}

@Composable
private fun VolumeRow() {
    val ctx = LocalContext.current
    val am = remember { ctx.getSystemService(AudioManager::class.java) }
    val max = remember { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var vol by remember { mutableIntStateOf(am.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    var muted by remember { mutableStateOf(am.isStreamMute(AudioManager.STREAM_MUSIC)) }
    var focused by remember { mutableStateOf(false) }
    val accent = LocalAccent.current
    fun sync() { vol = am.getStreamVolume(AudioManager.STREAM_MUSIC); muted = am.isStreamMute(AudioManager.STREAM_MUSIC) }
    LaunchedEffect(Unit) { while (true) { delay(1500); sync() } }
    val shape = RoundedCornerShape(50)
    Row(Modifier.fillMaxWidth().height(64.dp).focusGlow(shape, 1.02f) { focused = it }
        .background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent e.key == Key.DirectionLeft || e.key == Key.DirectionRight
            when (e.key) {
                Key.DirectionLeft -> { VolumePanel.quiet(); am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0); sync(); true }
                Key.DirectionRight -> { VolumePanel.quiet(); am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0); sync(); true }
                else -> false
            }
        }
        .clickable(interactionSource = null, indication = null) {
            VolumePanel.quiet(); am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0); sync()
        }
        .padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
        Icon(if (muted || vol == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, null, tint = fg, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(if (focused) Color(0x33000000) else Color(0x33FFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (muted) 0f else vol / max.toFloat()).clip(CircleShape)
                .background(if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else accent))
        }
        Spacer(Modifier.width(16.dp))
        Text(if (muted) "Muted" else "$vol", style = Type.label.copy(color = fg), modifier = Modifier.widthIn(min = 54.dp))
    }
    if (focused) Text("Left / right to change volume, OK to mute", style = Type.small, modifier = Modifier.padding(start = 8.dp))
}

/** The TV menu's brightness, in steps of 5. Not shown when the TV doesn't give its value. */
@Composable
private fun BrightnessRow() {
    var level by remember { mutableStateOf<Int?>(null) }
    var changedAt by remember { mutableLongStateOf(0L) }
    var focused by remember { mutableStateOf(false) }
    // Read again now and then: the remote's menu button can change it too.
    LaunchedEffect(Unit) {
        while (true) {
            val v = withContext(Dispatchers.IO) { online.ghostnode.tvlauncher.core.Picture.brightness() }
            if (android.os.SystemClock.uptimeMillis() - changedAt > 1500) level = v
            delay(2000)
        }
    }
    val v = level ?: return
    fun step(by: Int) {
        val n = (v + by).coerceIn(0, 100)
        if (n != v) { level = n; changedAt = android.os.SystemClock.uptimeMillis(); online.ghostnode.tvlauncher.core.Picture.setBrightness(n) }
    }
    val shape = RoundedCornerShape(50)
    Row(Modifier.fillMaxWidth().height(64.dp).focusGlow(shape, 1.02f) { focused = it }
        .background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .onKeyEvent { e ->
            val by = when (e.key) { Key.DirectionLeft -> -5; Key.DirectionRight -> 5; else -> return@onKeyEvent false }
            if (e.type == KeyEventType.KeyDown) step(by)
            true
        }
        .focusable()
        .padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
        Icon(Icons.Rounded.LightMode, "Brightness", tint = fg, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(if (focused) Color(0x33000000) else Color(0x33FFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(v / 100f).clip(CircleShape)
                .background(if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else LocalAccent.current))
        }
        Spacer(Modifier.width(16.dp))
        Text("$v", style = Type.label.copy(color = fg), modifier = Modifier.widthIn(min = 54.dp))
    }
    if (focused) Text("Left / right to change the TV's brightness", style = Type.small, modifier = Modifier.padding(start = 8.dp))
}

@Composable
private fun Chip(icon: ImageVector, label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.focusGlow(RoundedCornerShape(50), 1.05f) { focused = it }.background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
        Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = Type.label.copy(color = fg))
    }
}

@Composable
private fun AddTiles(tiles: List<String>, cols: Int, apps: Map<String, AppEntry>, appTiles: Map<String, TileInfo>, ha: Map<String, HomeAssistant.Entity>, haOn: Boolean,
                     mod: (String) -> Modifier, add: (id: String, next: String?) -> Unit) {
    val options = buildList {
        QuickTiles.all.filter { it.id !in tiles }.forEach { add(Triple(it.id, TileInfo(it.label, it.icon, null, it.hint, null), "Tiles")) }
        // Tiles that installed apps offer, like a phone's "Add tiles" list.
        appTiles.filter { it.key !in tiles }.forEach { (id, info) -> add(Triple(id, info, "From your apps")) }
        if (haOn) ha.values.filter { "ha:${it.id}" !in tiles }.forEach { add(Triple("ha:${it.id}", TileInfo(it.name, online.ghostnode.tvlauncher.ui.iconFor(it), null, it.summary, null), "Smart home")) }
        apps.values.sortedBy { it.label.lowercase() }.filter { "app:${it.pkg}" !in tiles }
            .forEach { add(Triple("app:${it.pkg}", TileInfo(it.label, null, it.icon, null, null), "Apps")) }
    }
    val order = options.map { it.first }
    fun pick(id: String) { val k = order.indexOf(id); add(id, order.getOrNull(k + 1) ?: order.getOrNull(k - 1)) }
    options.groupBy { it.third }.forEach { (group, list) ->
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Add: $group", style = Type.rowTitle)
            list.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    row.forEach { (id, info, _) ->
                        key(id) {
                            Box(Modifier.weight(1f).graphicsLayer { alpha = 0.85f }) {
                                Tile(info.copy(sub = info.sub ?: "Add"), lifted = false, editing = false, modifier = mod(id).fillMaxWidth(),
                                    onClick = { pick(id) }, onLong = { pick(id) })
                            }
                        }
                    }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun Notifications(onDetail: (StatusBarNotification) -> Unit) {
    val ctx = LocalContext.current
    val list by GhostNotifications.list.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Notifications", style = Type.rowTitle.copy(fontSize = 22.sp), modifier = Modifier.weight(1f).padding(start = 6.dp))
            if (list.isNotEmpty()) Chip(Icons.Rounded.ClearAll, "Clear all") { GhostNotifications.dismissAll() }
        }
        if (GhostNotifications.instance == null) Text("Turning on notification access… (needs Shizuku)", style = Type.small)
        else if (list.isEmpty()) Text("You're all caught up", style = Type.body)
        list.take(12).forEach { n -> key(n.key) { NotificationRow(ctx, n, onDetail) } }
    }
}

private fun appIcon(ctx: Context, pkg: String) =
    try { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() } catch (_: Exception) { null }
private fun appName(ctx: Context, pkg: String) =
    try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }

/** Sends a notification's PendingIntent the way SystemUI does (allowed to start an activity). */
private fun sendPending(ctx: Context, pi: android.app.PendingIntent?, fill: Intent? = null): Boolean {
    if (pi == null) return false
    return try {
        val opts = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= 34) opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        pi.send(ctx, 0, fill, null, null, null, opts.toBundle()); true
    } catch (_: Exception) { false }
}

/** Panel row. OK opens the notification's detail page, like Google TV; hold OK dismisses it. */
@Composable
private fun NotificationRow(ctx: Context, n: StatusBarNotification, onDetail: (StatusBarNotification) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val icon = remember(n.packageName) { appIcon(ctx, n.packageName) }
    val app = remember(n.packageName) { appName(ctx, n.packageName) }
    val ex = n.notification.extras
    val title = ex.getCharSequence("android.title")?.toString() ?: app
    val text = (ex.getCharSequence("android.text") ?: ex.getCharSequence("android.bigText"))?.toString()
    val shape = RoundedCornerShape(24.dp)
    Row(Modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .onHoldOk { GhostNotifications.dismiss(n.key) }
        .clickable(interactionSource = null, indication = null, onClick = { onDetail(n) })
        .padding(horizontal = 22.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) Color(0xFF0B1A2A) else TextHi
        if (icon != null) Image(icon, null, Modifier.size(64.dp).clip(CircleShape))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("$app · ${ago(n.postTime)}", style = Type.small.copy(color = if (focused) Color(0x99000000) else TextLo))
            Text(title, style = Type.label.copy(color = fg), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!text.isNullOrBlank()) Text(text, style = Type.small.copy(color = if (focused) Color(0xCC000000) else TextMid),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (focused) Text("OK for details · hold OK to dismiss", style = Type.small.copy(color = Color(0x80000000), fontSize = 12.sp))
        }
    }
}

/**
 * Notification detail page (Google TV's NotificationDetailActivity): app, time,
 * title, the full text, a picture if the notification has one, then the
 * notification's own action buttons, Open and Dismiss.
 */
@Composable
private fun NotificationDetail(ctx: Context, n: StatusBarNotification, onClose: () -> Unit, onLaunched: () -> Unit) {
    val ex = n.notification.extras
    val app = remember(n.packageName) { appName(ctx, n.packageName) }
    val icon = remember(n.packageName) { appIcon(ctx, n.packageName) }
    val title = ex.getCharSequence("android.title")?.toString() ?: app
    val body = (ex.getCharSequence("android.bigText") ?: ex.getCharSequence("android.text"))?.toString()
    val lines = ex.getCharSequenceArray("android.textLines")?.joinToString("\n")
    val picture = remember(n.key) {
        runCatching {
            @Suppress("DEPRECATION") (ex.getParcelable("android.picture") as? android.graphics.Bitmap)?.asImageBitmap()
        }.getOrNull()
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(n.key) { delay(60); runCatching { first.requestFocus() } }
    // Close if the app removes it while we're looking at it.
    val list by GhostNotifications.list.collectAsState()
    LaunchedEffect(list) { if (GhostNotifications.instance != null && list.none { it.key == n.key }) onClose() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Image(icon, null, Modifier.size(56.dp).clip(CircleShape))
            Spacer(Modifier.width(16.dp))
            Column {
                Text(app, style = Type.label.copy(fontSize = 24.sp))
                Text(SimpleDateFormat("EEE, MMM d · h:mm a", Locale.getDefault()).format(Date(n.postTime)), style = Type.small.copy(fontSize = 18.sp))
            }
        }
        Text(title, style = Type.heroTitle.copy(fontSize = 40.sp, lineHeight = 48.sp))
        if (!body.isNullOrBlank()) Text(body, style = Type.body.copy(fontSize = 24.sp, lineHeight = 34.sp, color = TextHi))
        if (!lines.isNullOrBlank() && lines != body) Text(lines, style = Type.body.copy(fontSize = 22.sp, lineHeight = 32.sp))
        if (picture != null) Image(picture, null, Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)), contentScale = androidx.compose.ui.layout.ContentScale.FillWidth)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (n.notification.contentIntent != null) Box(Modifier.focusRequester(first)) {
                DetailButton(Icons.Rounded.OpenInNew, "Open") {
                    if (sendPending(ctx, n.notification.contentIntent)) {
                        if (n.notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0) GhostNotifications.dismiss(n.key)
                        onLaunched()
                    }
                }
            }
            n.notification.actions.orEmpty().filter { it.remoteInputs.isNullOrEmpty() }.forEach { a ->
                DetailButton(Icons.Rounded.TouchApp, a.title?.toString() ?: "Action") {
                    sendPending(ctx, a.actionIntent); onClose()
                }
            }
            Box(if (n.notification.contentIntent == null) Modifier.focusRequester(first) else Modifier) {
                DetailButton(Icons.Rounded.Close, "Dismiss") { GhostNotifications.dismiss(n.key); onClose() }
            }
        }
    }
}

@Composable
private fun DetailButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(80.dp).focusGlow(RoundedCornerShape(50), 1.02f) { focused = it }
        .background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .clickable(interactionSource = null, indication = null, onClick = onClick).padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
        Icon(icon, null, tint = fg, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = Type.label.copy(color = fg, fontSize = 26.sp))
    }
}

private fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000
    return when { m < 1 -> "now"; m < 60 -> "${m}m"; m < 1440 -> "${m / 60}h"; else -> "${m / 1440}d" }
}

// ---- Now playing (Google TV's media card): any app's active media session ----------

internal data class Playing(val c: android.media.session.MediaController, val title: String, val sub: String?,
                      val art: ImageBitmap?, val artUri: String?, val playing: Boolean,
                      val pos: Long, val dur: Long, val actions: Long)

internal fun currentMedia(ctx: Context): Playing? {
    val msm = ctx.getSystemService(android.media.session.MediaSessionManager::class.java) ?: return null
    val sessions = try { msm.getActiveSessions(ComponentName(ctx, GhostNotifications::class.java)) }
        catch (_: SecurityException) { return null }
    val live = sessions.filter { c ->
        val st = c.playbackState?.state ?: return@filter false
        c.metadata != null && st in setOf(android.media.session.PlaybackState.STATE_PLAYING, android.media.session.PlaybackState.STATE_PAUSED,
            android.media.session.PlaybackState.STATE_BUFFERING, android.media.session.PlaybackState.STATE_FAST_FORWARDING,
            android.media.session.PlaybackState.STATE_REWINDING)
    }
    // Ghost TV's own Cast session (Google Home now playing) mirrors the player: skip it when the real one is there.
    val real = live.filter { it.packageName != "com.google.android.apps.mediashell" }.ifEmpty { live }
    val c = real.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING } ?: real.firstOrNull() ?: return null
    val m = c.metadata!!; val st = c.playbackState!!
    fun t(k: String) = m.getString(k)?.takeIf { it.isNotBlank() }
    // Ghost TV's own YouTube Music: its song's name even before the session has it.
    val own = c.packageName == ctx.packageName && MusicSession.current != null
    val title = t(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: t(android.media.MediaMetadata.METADATA_KEY_TITLE)
        ?: MusicSession.current?.title?.takeIf { own && it.isNotBlank() } ?: return null
    val sub = t(android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: t(android.media.MediaMetadata.METADATA_KEY_ARTIST)
        ?: t(android.media.MediaMetadata.METADATA_KEY_ALBUM)
    val bmp = m.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART) ?: m.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART)
        ?: m.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON)
    val uri = t(android.media.MediaMetadata.METADATA_KEY_ART_URI) ?: t(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
        ?: t(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
    val playing = st.state == android.media.session.PlaybackState.STATE_PLAYING
    // Position now, from the last update and the playback speed.
    var pos = st.position
    if (playing && st.lastPositionUpdateTime > 0)
        pos += ((android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
    val dur = m.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)
    return Playing(c, title, sub, bmp?.asImageBitmap(), uri, playing, pos.coerceIn(0, if (dur > 0) dur else Long.MAX_VALUE), dur, st.actions)
}

@Composable
private fun NowPlaying(entered: kotlinx.coroutines.Deferred<Unit>, onLaunched: () -> Unit) {
    val ctx = LocalContext.current
    var p by remember { mutableStateOf<Playing?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            var r = withContext(Dispatchers.Default) { runCatching { currentMedia(ctx) }.getOrNull() }
            // Shown once the panel has slid in (it changes the panel's height), then kept
            // up to date; the same picture is kept instead of re-uploading it every second.
            entered.await()
            val old = p
            if (r != null && old != null && r.title == old.title && r.c.packageName == old.c.packageName && r.artUri == old.artUri) r = r.copy(art = old.art)
            p = r
            delay(1000)
        }
    }
    val m = p ?: return
    val tc = m.c.transportControls
    fun has(a: Long) = m.actions and a != 0L
    var cardFocus by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(TileBg).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Art + title: OK opens the app that's playing.
        Row(Modifier.fillMaxWidth().focusGlow(RoundedCornerShape(14.dp), 1.02f) { cardFocus = it }
            .clickable(interactionSource = null, indication = null) {
                val pi = m.c.sessionActivity
                if (m.c.packageName == ctx.packageName && MusicSession.current == null && PlayerActivity.resume()) onLaunched()
                else if (pi != null && sendPending(ctx, pi)) onLaunched()
                else ctx.packageManager.getLeanbackLaunchIntentForPackage(m.c.packageName)?.let {
                    if (online.ghostnode.tvlauncher.core.Open.start(it, ctx)) onLaunched()
                }
            }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 112.dp, height = 63.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1B1F25))) {
                when {
                    m.art != null -> Image(m.art, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    m.artUri != null -> coil.compose.AsyncImage(m.artUri, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else -> appIcon(ctx, m.c.packageName)?.let { Image(it, null, modifier = Modifier.align(Alignment.Center).size(40.dp)) }
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(m.title, style = Type.label.copy(color = TextHi, fontSize = 20.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                m.sub?.let { Text(it, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(appName(ctx, m.c.packageName), style = Type.small.copy(fontSize = 13.sp), maxLines = 1)
            }
        }
        if (m.dur > 0) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(clock(m.pos), style = Type.small.copy(fontSize = 13.sp))
            Box(Modifier.weight(1f).padding(horizontal = 10.dp).height(4.dp).clip(CircleShape).background(Color(0x33FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((m.pos.toFloat() / m.dur).coerceIn(0f, 1f)).clip(CircleShape).background(LocalAccent.current))
            }
            Text(clock(m.dur), style = Type.small.copy(fontSize = 13.sp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            if (has(android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS)) MediaButton(Icons.Rounded.SkipPrevious, "Previous") { tc.skipToPrevious() }
            MediaButton(Icons.Rounded.Replay10, "Back 10 seconds") { if (has(android.media.session.PlaybackState.ACTION_SEEK_TO)) tc.seekTo((m.pos - 10_000).coerceAtLeast(0)) else tc.rewind() }
            MediaButton(if (m.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (m.playing) "Pause" else "Play", big = true) {
                if (m.playing) tc.pause() else tc.play()
            }
            MediaButton(Icons.Rounded.Forward30, "Forward 30 seconds") { if (has(android.media.session.PlaybackState.ACTION_SEEK_TO)) tc.seekTo(m.pos + 30_000) else tc.fastForward() }
            if (has(android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT)) MediaButton(Icons.Rounded.SkipNext, "Next") { tc.skipToNext() }
            // Close: stops it for good (YouTube Music and Ghost TV's player close; other apps stop).
            MediaButton(Icons.Rounded.Close, "Stop and close") {
                if (m.c.packageName == ctx.packageName) { MusicSession.close(); PlayerActivity.current?.takeIf { !it.inPane }?.finish() }
                else tc.stop()
                p = null
            }
        }
    }
}

@Composable
private fun MediaButton(icon: ImageVector, label: String, big: Boolean = false, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val size = if (big) 60.dp else 50.dp
    Box(Modifier.size(size).focusGlow(CircleShape, 1.1f) { f = it }.background(if (f) Color(0xFFE3F1FF) else Color(0xFF3A414B))
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = if (f) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi, modifier = Modifier.size(if (big) 34.dp else 28.dp))
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
