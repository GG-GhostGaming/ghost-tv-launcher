@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.ui.*

/**
 * App switcher (this TV never had one): the apps you opened, newest first, plus apps
 * running in the background. OK switches to one; Down then OK, or hold OK, closes it
 * (it leaves Recents and stops). "Close all" at the top right.
 */
class AppSwitcherActivity : ComponentActivity() {
    private var closing by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        val prefs = Prefs(this)
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f, UiState.opts(prefs)) {
                Switcher(closing, onDone = { closing = true }, onClosed = { finishQuiet() },
                    // Only one overlay at a time: this closes quick settings if they're up (once we're drawn and about to fade in).
                    onEntering = { Overlays.shown(this) { closing = true } })
            }
        }
    }

    /** Pressed again while showing: close, like a toggle. */
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); closing = true }
    override fun onStop() { super.onStop(); if (!isFinishing) finishQuiet() }
    override fun onDestroy() { Overlays.gone(this); super.onDestroy() }

    private fun finishQuiet() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, AppSwitcherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun Switcher(closing: Boolean, onDone: () -> Unit, onClosed: () -> Unit, onEntering: () -> Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<RunningApps.App>?>(null) }
    val entered = remember { Entrance.newSignal() }
    var entries by remember { mutableStateOf<Map<String, AppEntry>>(emptyMap()) }
    var msg by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val closeAll = remember { FocusRequester() }
    val listState = rememberLazyListState()

    suspend fun load() {
        if (!ShizukuShell.hasPermission()) { msg = "Needs Shizuku running"; apps = emptyList(); return }
        val e = if (entries.isEmpty()) withContext(Dispatchers.Default) { Apps.load(ctx).associateBy { it.pkg } } else entries
        entries = e
        val l = withContext(Dispatchers.IO) { RunningApps.list(ctx, e.keys) }
        entered.await(); apps = l
    }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(apps == null) { if (apps != null) { delay(60); runCatching { if (apps!!.isEmpty()) closeAll.requestFocus() else first.requestFocus() } } }
    BackHandler { onDone() }

    // Focus per card and per Close button, so closing one keeps you in the same row on the next app.
    val cardReq = remember { HashMap<String, FocusRequester>() }
    val closeReq = remember { HashMap<String, FocusRequester>() }
    var focusNext by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // pkg, on its Close button
    fun close(a: RunningApps.App, fromButton: Boolean) {
        val list = apps.orEmpty()
        val i = list.indexOfFirst { it.pkg == a.pkg }
        val next = list.getOrNull(i + 1) ?: list.getOrNull(i - 1)
        apps = list.filter { it.pkg != a.pkg }
        focusNext = next?.let { it.pkg to fromButton } ?: ("" to false)
        scope.launch(Dispatchers.IO) { RunningApps.close(a) }
    }
    LaunchedEffect(focusNext) {
        val (pkg, onButton) = focusNext ?: return@LaunchedEffect
        delay(30)
        runCatching { if (pkg.isEmpty()) closeAll.requestFocus() else (if (onButton) closeReq else cardReq)[pkg]?.requestFocus() }
    }

    // Over Ghost TV's player: the video keeps playing in the top part of the screen,
    // undimmed, and the switcher takes only the bottom.
    val overPlayer = remember { PlayerRoom.active }
    // Fades in with the cards rising a little; closing plays it backwards, then finishes.
    // Built and drawn (hidden) first, then faded in; the app list shows once it's in place.
    // The fade is an Animatable read only while drawing, so nothing is rebuilt while it runs,
    // and focus rings hold still until it's over.
    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    var mine by remember { mutableStateOf<PlayerRoom.Room?>(null) }
    DisposableEffect(Unit) { onDispose { mine?.let { PlayerRoom.release(it) } } }
    val p = remember { androidx.compose.animation.core.Animatable(0f) }
    var still by remember { mutableStateOf(true) }
    var gone by remember { mutableStateOf(false) }
    val ease = androidx.compose.animation.core.FastOutSlowInEasing
    LaunchedEffect(Unit) {
        Entrance.awaitDrawn(); if (onEntering()) delay(Entrance.OUT_MS + 40L)
        Entrance.mark("switcher-in") {
            if (overPlayer) mine = PlayerRoom.claim(PlayerRoom.Room(t = 0.04f, b = 0.45f))
            p.animateTo(1f, androidx.compose.animation.core.tween(Entrance.IN_MS, easing = ease))
        }
        still = false; entered.complete(Unit)
    }
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        still = true
        Entrance.mark("switcher-out") {
            val released = mine?.let { PlayerRoom.release(it); true } == true
            p.animateTo(0f, androidx.compose.animation.core.tween(Entrance.OUT_MS, easing = ease))
            // Over the player: stay (invisible) until the video has grown back, so this
            // window isn't torn down in the middle of that.
            gone = true   // not drawn at all from here (the 1/255 pre-draw is only for coming in)
            if (released) delay((Entrance.GLIDE_MS - Entrance.OUT_MS + 60).toLong())
        }
        onClosed()
    }
    // Drawn once into its own layer, then only that picture fades and moves: the cards
    // aren't re-drawn every frame of the animation (this TV's GPU is slow).
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (gone) 0f else p.value.coerceAtLeast(Entrance.HIDDEN_ALPHA); compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.then(if (overPlayer) Modifier else Modifier.background(Brush.verticalGradient(listOf(Color(0xE60B0C10), Color(0xF20B0C10)))))) {
        Column((if (overPlayer) Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.43f)
                .background(Brush.verticalGradient(listOf(Color(0xCC0B0C10), Color(0xF20B0C10)))).padding(top = 22.dp)
            else Modifier.fillMaxSize().padding(top = 70.dp)).graphicsLayer { translationY = (1f - p.value) * rise }) {
            Row(Modifier.padding(horizontal = 96.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Recent apps", style = Type.heroTitle.copy(fontSize = Type.heroTitle.fontSize * 0.7f))
                    val list = apps
                    val running = list?.count { it.running } ?: 0
                    val mb = (list?.sumOf { it.memKb } ?: 0) / 1024
                    Text(when {
                        msg != null -> msg!!
                        list == null -> "Loading…"
                        list.isEmpty() -> "Nothing open"
                        else -> "${list.size} apps · $running running · ${mb} MB in use · OK to switch · hold OK or Down to close"
                    }, style = Type.body)
                }
                Pill(Icons.Rounded.ClearAll, "Close all", Modifier.focusRequester(closeAll)) {
                    val all = apps.orEmpty(); apps = emptyList()
                    scope.launch(Dispatchers.IO) { all.forEach { RunningApps.close(it) } }
                }
            }
            Spacer(Modifier.height(if (overPlayer) 20.dp else 48.dp))
            LazyRow(state = listState, contentPadding = PaddingValues(horizontal = 96.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                itemsIndexed(apps.orEmpty(), key = { _, a -> a.pkg }) { i, a ->
                    val e = entries[a.pkg]
                    Column(Modifier.width(300.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        val cr = cardReq.getOrPut(a.pkg) { FocusRequester() }
                        val br = closeReq.getOrPut(a.pkg) { FocusRequester() }
                        Card(a, e, (if (i == 0) Modifier.focusRequester(first) else Modifier).focusRequester(cr),
                            onClick = { RunningApps.switchTo(ctx, a, e?.launch); onDone() },
                            onLong = { close(a, fromButton = false) })
                        Pill(Icons.Rounded.Close, "Close", Modifier.focusRequester(br)) { close(a, fromButton = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Card(a: RunningApps.App, e: AppEntry?, modifier: Modifier, onClick: () -> Unit, onLong: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.fillMaxWidth().focusGlow(shape, 1.08f).clip(shape).background(Surface1)
        .onHoldOk(onLong).clickable(interactionSource = null, indication = null, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().height(169.dp).background(Color(0xFF22242B)), contentAlignment = Alignment.Center) {
            when {
                e?.banner != null -> Image(e.banner, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                e != null -> Image(e.icon, null, Modifier.size(96.dp))
                else -> Icon(Icons.Rounded.Android, null, tint = TextMid, modifier = Modifier.size(72.dp))
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(e?.label ?: a.pkg, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val status = listOfNotNull(
                if (a.running) "Running" else "Stopped",
                a.memKb.takeIf { it > 0 }?.let { "${it / 1024} MB" },
                if (a.tasks.isEmpty()) "background" else a.inactiveSec?.let { ago(it) },
            ).joinToString(" · ")
            Text(status, style = Type.small.copy(color = if (a.running) LocalAccent.current else TextMid), maxLines = 1)
            // Not opened by you from Ghost TV: says which app did.
            a.openedBy?.let { by ->
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val name = remember(by) { if (by == "android" || by == "com.android.systemui") "the TV" else runCatching {
                    ctx.packageManager.run { getApplicationLabel(getApplicationInfo(by, 0)).toString() } }.getOrDefault(by) }
                Text("Opened by $name", style = Type.small.copy(color = TextMid), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun ago(s: Long) = when {
    s < 60 -> "just now"; s < 3600 -> "${s / 60} min ago"; s < 86400 -> "${s / 3600} h ago"; else -> "${s / 86400} d ago"
}

@Composable
private fun Pill(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
    Row(modifier.focusGlow(shape, 1.05f) { focused = it }.clip(shape).background(if (focused) online.ghostnode.tvlauncher.ui.Palette.highlight else Surface2)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = Type.label.copy(color = fg))
    }
}
