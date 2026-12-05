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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
                QuickPanel(prefs, closing, onClose = { closing = true }, onClosed = { finishQuiet() }, onLaunched = { finishQuiet() })
            }
        }
    }

    /** Opened again (same button pressed while showing): close, like a toggle. */
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); closing = true }

    /** Anything else came to the front: don't linger behind it. */
    override fun onStop() { super.onStop(); if (!isFinishing) finishQuiet() }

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
private fun QuickPanel(prefs: Prefs, closing: Boolean, onClose: () -> Unit, onClosed: () -> Unit, onLaunched: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    LaunchedEffect(closing) { if (closing) { shown = false; delay(200); onClosed() } }
    val left = prefs.qsLeft
    val scrim by animateFloatAsState(if (shown && prefs.qsDim) 0.6f else 0f, tween(200), label = "scrim")

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim))) {
        AnimatedVisibility(
            visible = shown,
            modifier = Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd),
            enter = slideInHorizontally(tween(220)) { if (left) -it else it } + fadeIn(tween(160)),
            exit = slideOutHorizontally(tween(180)) { if (left) -it else it } + fadeOut(tween(160)),
        ) {
            // Google TV: a floating card 544 wide, 32 from top/bottom, 48 from the edge.
            val shape = RoundedCornerShape(32.dp)
            Box(Modifier.padding(start = if (left) 48.dp else 0.dp, end = if (left) 0.dp else 48.dp, top = 32.dp, bottom = 32.dp)
                .width(if (prefs.qsWide) 790.dp else 544.dp).fillMaxHeight().clip(shape).background(PanelBg)) {
                PanelContent(prefs, onClose, onLaunched)
            }
        }
    }
}

@Composable
private fun PanelContent(prefs: Prefs, onClose: () -> Unit, onLaunched: () -> Unit) {
    val ctx = LocalContext.current
    val accent = LocalAccent.current
    val cols = if (prefs.qsWide) 3 else 2

    val tiles = remember { mutableStateListOf<String>().apply { addAll(prefs.qsTiles) } }
    fun save() { prefs.qsTiles = tiles.toList() }
    var editing by remember { mutableStateOf(false) }
    var lifted by remember { mutableStateOf<String?>(null) }
    val reqs = remember { HashMap<String, FocusRequester>() }
    fun req(id: String) = reqs.getOrPut(id) { FocusRequester() }
    var focusTarget by remember { mutableStateOf<Pair<String, Long>?>(null) }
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

    LaunchedEffect(Unit) { net = withContext(Dispatchers.IO) { QuickTiles.networkStatus(ctx) } }
    LaunchedEffect(Unit) { while (true) { sleep = QuickTiles.sleepLeft(prefs); btOn = QuickTiles.bluetoothOn(ctx); delay(2000) } }
    LaunchedEffect(editing) {
        if (editing || tiles.any { it.startsWith("app:") })
            apps = withContext(Dispatchers.Default) { Apps.load(ctx).associateBy { it.pkg } }
    }
    LaunchedEffect(editing) {
        if (editing || tiles.any { it.startsWith("qs:") })
            appTiles = withContext(Dispatchers.Default) {
                QuickTiles.appTiles(ctx).associate { t ->
                    "qs:${t.component}" to TileInfo(t.label, if (t.icon == null) Icons.Rounded.Extension else null,
                        t.icon?.let { d -> runCatching { d.toBitmap(96, 96).asImageBitmap() }.getOrNull() },
                        ctx.packageManager.let { pm -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(t.component.substringBefore('/'), 0)).toString() }.getOrNull() },
                        null, mono = true)
                }
            }
    }
    LaunchedEffect(editing) {
        if (haClient.configured && (editing || tiles.any { it.startsWith("ha:") }))
            ha = withContext(Dispatchers.IO) { haClient.states().associateBy { it.id } }
    }
    LaunchedEffect(Unit) { delay(240); runCatching { firstReq.requestFocus() } }
    LaunchedEffect(focusTarget) { focusTarget?.let { delay(16); runCatching { req(it.first).requestFocus() } } }

    BackHandler {
        when {
            lifted != null -> lifted = null
            editing -> editing = false
            else -> onClose()
        }
    }

    fun press(id: String) {
        if (editing) { lifted = if (lifted == id) null else id; return }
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
            TileInfo(e?.name ?: id.removePrefix("ha:"), Icons.Rounded.Lightbulb, null, e?.state?.replaceFirstChar { it.uppercase() },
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

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {

        Header(prefs, net, sleep, firstReq,
            onSettings = { SystemActions.openSettings(ctx); onLaunched() },
            onGhost = { QuickTiles.run(ctx, prefs, "ghost"); onLaunched() })

        if (prefs.qsVolume && !editing) VolumeRow()

        // ---- Tiles ----
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (editing) Text("Edit tiles", style = Type.rowTitle, modifier = Modifier.weight(1f))
            }
            if (editing) Text(if (lifted != null) "Move with the arrows, OK to drop" else "OK picks a tile up to move it. Hold OK to remove it.", style = Type.small)
            Column(Modifier.onPreviewKeyEvent { e ->
                val id = lifted ?: return@onPreviewKeyEvent false
                val i = tiles.indexOf(id)
                val j = when (e.key) {
                    Key.DirectionLeft -> i - 1; Key.DirectionRight -> i + 1
                    Key.DirectionUp -> i - cols; Key.DirectionDown -> i + cols
                    else -> return@onPreviewKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown) {
                    val t = j.coerceIn(0, tiles.lastIndex)
                    if (t != i) { tiles.removeAt(i); tiles.add(t, id); save(); focusTarget = id to System.nanoTime() }
                }
                true
            }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                tiles.chunked(cols).forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEachIndexed { c, id ->
                            key(id) {
                                val info = tileInfo(id) ?: TileInfo(id, Icons.Rounded.HelpOutline, null, null, null)
                                val m = Modifier.weight(1f).focusRequester(req(id))
                                Tile(info, lifted = lifted == id, editing = editing, modifier = m,
                                    onClick = { press(id) },
                                    onLong = {
                                        if (editing) { tiles.remove(id); save(); lifted = null; tiles.firstOrNull()?.let { focusTarget = it to System.nanoTime() } }
                                        else if (id == "sleep") { QuickTiles.setSleep(ctx, prefs, 0); sleep = 0 }
                                        else { editing = true; focusTarget = id to System.nanoTime() }
                                    })
                            }
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (tiles.isEmpty()) Text("No tiles. Add some below.", style = Type.body)
            }
        }

        if (editing) AddTiles(tiles, cols, apps, appTiles, ha, haClient.configured) { id ->
            tiles.add(id); save()
        }

        if (prefs.qsNotifications && !editing) Notifications(onLaunched)

        // ---- Footer: wordmark left, edit / options right (Google TV: logo + help) ----
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ghost TV", style = Type.label.copy(fontSize = 24.sp, color = TextMid), modifier = Modifier.weight(1f).padding(start = 12.dp))
            Chip(if (editing) Icons.Rounded.Check else Icons.Rounded.Edit, if (editing) "Done" else "Edit tiles") {
                editing = !editing; lifted = null
                if (!editing) tiles.firstOrNull()?.let { focusTarget = it to System.nanoTime() }
            }
            if (!editing) Chip(Icons.Rounded.Tune, "Panel options") {
                ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", "Settings").putExtra("settings_page", "QuickPanel")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                onLaunched()
            }
        }
    }
}

private data class TileInfo(val label: String, val icon: ImageVector?, val image: ImageBitmap?, val sub: String?, val on: Boolean?, val mono: Boolean = false)

@Composable
private fun Header(prefs: Prefs, net: String, sleep: Int, settingsFocus: FocusRequester, onSettings: () -> Unit, onGhost: () -> Unit) {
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
            Box(Modifier.size(62.dp).focusRequester(settingsFocus).focusGlow(CircleShape, 1.1f) { f = it }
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
    Row(modifier.height(108.dp).focusGlow(shape, if (lifted) 1.08f else 1.04f) { focused = it }.background(bg)
        .then(if (editing && !focused) Modifier.border(1.dp, Color(0x40FFFFFF), shape) else Modifier)
        .onHoldOk(onLong)
        .combinedClickable(interactionSource = null, indication = null, onLongClick = onLong, onClick = onClick)
        .padding(start = 20.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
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
        if (editing) Icon(if (lifted) Icons.Rounded.OpenWith else Icons.Rounded.DragIndicator, null, tint = fg.copy(alpha = 0.6f), modifier = Modifier.size(22.dp))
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
                Key.DirectionLeft -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0); sync(); true }
                Key.DirectionRight -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0); sync(); true }
                else -> false
            }
        }
        .clickable(interactionSource = null, indication = null) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0); sync()
        }
        .padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) Color.Black else TextHi
        Icon(if (muted || vol == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, null, tint = fg, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(if (focused) Color(0x33000000) else Color(0x33FFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (muted) 0f else vol / max.toFloat()).clip(CircleShape)
                .background(if (focused) Color.Black else accent))
        }
        Spacer(Modifier.width(16.dp))
        Text(if (muted) "Muted" else "$vol", style = Type.label.copy(color = fg), modifier = Modifier.widthIn(min = 54.dp))
    }
    if (focused) Text("Left / right to change volume, OK to mute", style = Type.small, modifier = Modifier.padding(start = 8.dp))
}

@Composable
private fun Chip(icon: ImageVector, label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.focusGlow(RoundedCornerShape(50), 1.05f) { focused = it }.background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) Color.Black else TextHi
        Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = Type.label.copy(color = fg))
    }
}

@Composable
private fun AddTiles(tiles: List<String>, cols: Int, apps: Map<String, AppEntry>, appTiles: Map<String, TileInfo>, ha: Map<String, HomeAssistant.Entity>, haOn: Boolean, add: (String) -> Unit) {
    val options = buildList {
        QuickTiles.all.filter { it.id !in tiles }.forEach { add(Triple(it.id, TileInfo(it.label, it.icon, null, it.hint, null), "Tiles")) }
        // Tiles that installed apps offer, like a phone's "Add tiles" list.
        appTiles.filter { it.key !in tiles }.forEach { (id, info) -> add(Triple(id, info, "From your apps")) }
        if (haOn) ha.values.filter { "ha:${it.id}" !in tiles }.forEach { add(Triple("ha:${it.id}", TileInfo(it.name, Icons.Rounded.Lightbulb, null, it.domain, null), "Smart home")) }
        apps.values.sortedBy { it.label.lowercase() }.filter { "app:${it.pkg}" !in tiles }
            .forEach { add(Triple("app:${it.pkg}", TileInfo(it.label, null, it.icon, null, null), "Apps")) }
    }
    options.groupBy { it.third }.forEach { (group, list) ->
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Add: $group", style = Type.rowTitle)
            list.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    row.forEach { (id, info, _) ->
                        key(id) {
                            Box(Modifier.weight(1f).graphicsLayer { alpha = 0.85f }) {
                                Tile(info.copy(sub = info.sub ?: "Add"), lifted = false, editing = false, modifier = Modifier.fillMaxWidth(),
                                    onClick = { add(id) }, onLong = { add(id) })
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
private fun Notifications(onLaunched: () -> Unit) {
    val ctx = LocalContext.current
    val list by GhostNotifications.list.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Notifications", style = Type.rowTitle.copy(fontSize = 22.sp), modifier = Modifier.weight(1f).padding(start = 6.dp))
            if (list.isNotEmpty()) Chip(Icons.Rounded.ClearAll, "Clear all") { GhostNotifications.dismissAll() }
        }
        if (GhostNotifications.instance == null) Text("Turning on notification access… (needs Shizuku)", style = Type.small)
        else if (list.isEmpty()) Text("You're all caught up", style = Type.body)
        list.take(12).forEach { n -> key(n.key) { NotificationRow(ctx, n, onLaunched) } }
    }
}

@Composable
private fun NotificationRow(ctx: Context, n: StatusBarNotification, onLaunched: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val icon = remember(n.packageName) {
        try { ctx.packageManager.getApplicationIcon(n.packageName).toBitmap(64, 64).asImageBitmap() } catch (_: Exception) { null }
    }
    val appName = remember(n.packageName) {
        try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(n.packageName, 0)).toString() } catch (_: Exception) { n.packageName }
    }
    val ex = n.notification.extras
    val title = ex.getCharSequence("android.title")?.toString() ?: appName
    val text = (ex.getCharSequence("android.bigText") ?: ex.getCharSequence("android.text"))?.toString()
    val shape = RoundedCornerShape(24.dp)
    Row(Modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.background(if (focused) Color(0xFFE3F1FF) else TileBg)
        .onHoldOk { GhostNotifications.dismiss(n.key) }
        .combinedClickable(interactionSource = null, indication = null,
            onLongClick = { GhostNotifications.dismiss(n.key) },
            onClick = {
                val pi = n.notification.contentIntent
                if (pi != null) {
                    try {
                        val opts = ActivityOptions.makeBasic()
                        if (Build.VERSION.SDK_INT >= 34) opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        pi.send(ctx, 0, null, null, null, null, opts.toBundle())
                        if (n.notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0) GhostNotifications.dismiss(n.key)
                        onLaunched()
                    } catch (_: Exception) {}
                }
            })
        .padding(horizontal = 22.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) Color(0xFF0B1A2A) else TextHi
        if (icon != null) Image(icon, null, Modifier.size(64.dp).clip(CircleShape))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("$appName · ${ago(n.postTime)}", style = Type.small.copy(color = if (focused) Color(0x99000000) else TextLo))
            Text(title, style = Type.label.copy(color = fg), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!text.isNullOrBlank()) Text(text, style = Type.small.copy(color = if (focused) Color(0xCC000000) else TextMid),
                maxLines = if (focused) 4 else 2, overflow = TextOverflow.Ellipsis)
            if (focused) Text("OK to open · hold OK to dismiss", style = Type.small.copy(color = Color(0x80000000), fontSize = 12.sp))
        }
    }
}

private fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000
    return when { m < 1 -> "now"; m < 60 -> "${m}m"; m < 1440 -> "${m / 60}h"; else -> "${m / 1440}d" }
}
