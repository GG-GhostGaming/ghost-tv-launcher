package online.ghostnode.tvlauncher.ui

import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Tab(val label: String) { Home("Home"), Apps("Apps"), SmartHome("Smart Home") }

/** Root of the launcher UI. */
@Composable
fun HomeRoot(prefs: Prefs, refreshKey: Int, tabRequest: Pair<String, Long>?, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val jf = remember { Jellyfin(prefs) }
    var tab by remember { mutableStateOf(Tab.Home) }
    var backdrop by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var appsVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(tabRequest) { tabRequest?.first?.let { n -> Tab.entries.firstOrNull { it.name == n }?.let { tab = it } } }

    LaunchedEffect(refreshKey, appsVersion) {
        apps = withContext(Dispatchers.Default) { Apps.ordered(Apps.load(ctx), prefs) }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        // Backdrop: crossfades between items as focus moves. Downsampled to 1280 px.
        Crossfade(backdrop, animationSpec = tween(450), label = "backdrop") { url ->
            if (url != null) AsyncImage(
                model = ImageRequest.Builder(ctx).data(url).size(1280, 720).build(),
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            ) else DefaultBackdrop()
        }
        HeroVideo(preview)
        // Scrims so text stays readable (cheap gradients instead of blur).
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Bg.copy(alpha = 0.92f), 0.55f to Bg.copy(alpha = 0.35f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Bg)))

        Column(Modifier.fillMaxSize()) {
            TopBar(prefs, tab, onTab = { tab = it }, onOpenSettings = onOpenSettings)
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "tab") { t ->
                when (t) {
                    Tab.Home -> HomeTab(prefs, jf, apps, onBackdrop = { backdrop = it }, onPreview = { preview = it }, onAppsChanged = { appsVersion++ }, onOpenSettings = onOpenSettings)
                    Tab.Apps -> AppsTab(prefs, apps, onAppsChanged = { appsVersion++ })
                    Tab.SmartHome -> SmartHomeTab(prefs, onOpenSettings)
                }
            }
        }
    }
}

@Composable
private fun DefaultBackdrop() {
    val a = LocalAccent.current
    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(a.copy(alpha = 0.35f), Bg), center = Offset(1500f, 200f), radius = 1400f)))
}

// ---- Top bar ------------------------------------------------------------------

@Composable
private fun TopBar(prefs: Prefs, tab: Tab, onTab: (Tab) -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val accent = LocalAccent.current
    Row(Modifier.fillMaxWidth().padding(start = 58.dp, end = 58.dp, top = 32.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // Avatar → Google profile chooser
        val initial = prefs.jfUserName.firstOrNull()?.uppercase() ?: "G"
        Box(Modifier.size(52.dp).focusGlow(CircleShape, 1.1f).background(accent.copy(alpha = 0.85f))
            .clickable { SystemActions.openProfiles(ctx) }, contentAlignment = Alignment.Center) {
            Text(initial, style = Type.tab.copy(color = Color.Black))
        }
        Spacer(Modifier.width(20.dp))
        // Tabs pill
        Row(Modifier.clip(RoundedCornerShape(50)).background(Surface2).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(icon = Icons.Rounded.AutoAwesome, label = "Gemini", selected = false) { SystemActions.openGemini(ctx) }
            Tab.entries.forEach { t ->
                PillButton(label = t.label, selected = tab == t, onFocus = { if (it) onTab(t) }) { onTab(t) }
            }
        }
        Spacer(Modifier.width(16.dp))
        Row(Modifier.clip(RoundedCornerShape(50)).background(Surface2).padding(6.dp)) {
            PillIcon(Icons.Rounded.Input, "Inputs") { SystemActions.openInputs(ctx) }
            PillIcon(Icons.Rounded.Shop, "Play Store") { SystemActions.openPlayStore(ctx) }
            PillIcon(Icons.Rounded.Tune, "Ghost settings") { onOpenSettings() }
            PillIcon(Icons.Rounded.Settings, "Quick settings") { SystemActions.openQuickPanel(ctx) }
        }
        Spacer(Modifier.weight(1f))
        Clock(prefs)
    }
}

@Composable
private fun PillButton(label: String, selected: Boolean, icon: ImageVector? = null, onFocus: (Boolean) -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when { focused -> Color.White; selected -> Color(0x40FFFFFF); else -> Color.Transparent }
    val fg = if (focused) Color.Black else TextHi
    Row(Modifier.focusGlow(RoundedCornerShape(50), 1.04f) { focused = it; onFocus(it) }.background(bg)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, tint = fg, modifier = Modifier.size(24.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, style = Type.tab.copy(color = fg))
    }
}

@Composable
private fun PillIcon(icon: ImageVector, desc: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.size(48.dp).focusGlow(CircleShape, 1.08f) { focused = it }.background(if (focused) Color.White else Color.Transparent)
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = if (focused) Color.Black else TextHi, modifier = Modifier.size(26.dp))
    }
}

@Composable
private fun Clock(prefs: Prefs) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(10_000) } }
    val fmt = remember(prefs.clock24h) { SimpleDateFormat(if (prefs.clock24h) "HH:mm" else "h:mm", Locale.getDefault()) }
    Text("${fmt.format(now)}  |  Ghost TV", style = Type.clock)
}

// ---- Home tab -----------------------------------------------------------------

private data class Row_(val title: String, val items: List<Jellyfin.Item>)

@Composable
private fun HomeTab(prefs: Prefs, jf: Jellyfin, apps: List<AppEntry>, onBackdrop: (String?) -> Unit, onPreview: (Pair<String, Long>?) -> Unit, onAppsChanged: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf<List<Row_>?>(null) }
    var hero by remember { mutableStateOf<Jellyfin.Item?>(null) }

    LaunchedEffect(jf.signedIn) {
        if (!jf.signedIn) { rows = emptyList(); return@LaunchedEffect }
        rows = withContext(Dispatchers.IO) {
            listOf(
                Row_("Continue watching", jf.resume()),
                Row_("Next up", jf.nextUp()),
                Row_("Latest movies", jf.latestMovies()),
                Row_("Latest episodes", jf.latestShows()),
            ).filter { it.items.isNotEmpty() }
        }
        val first = rows?.firstOrNull()?.items?.firstOrNull()
        if (hero == null && first != null) { hero = first; onBackdrop(jf.backdropUrl(first)) }
    }

    // Debounce backdrop changes so fast scrolling doesn't load every image; after a
    // longer dwell, play the trailer (or the video itself) behind the hero text.
    LaunchedEffect(hero) {
        onPreview(null)
        delay(250); val h = hero ?: return@LaunchedEffect
        onBackdrop(jf.backdropUrl(h))
        delay(2750)
        onPreview(withContext(Dispatchers.IO) { runCatching { jf.previewSource(h) }.getOrNull() })
    }
    DisposableEffect(Unit) { onDispose { onPreview(null) } }

    Column(Modifier.fillMaxSize()) {
        HeroText(hero, Modifier.padding(start = 58.dp, top = 40.dp).height(250.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (!jf.signedIn) item {
                ConnectJellyfinCard(onOpenSettings)
            }
            rows?.forEach { r ->
                item(key = r.title) {
                    MediaRow(r.title, r.items, jf, onFocus = { hero = it }) { item ->
                        PlayerActivity.start(ctx, item.id, item.positionTicks)
                    }
                }
            }
            item(key = "apps") { AppsRow(prefs, apps, onFocusApp = { hero = null; onPreview(null) }, onAppsChanged = onAppsChanged) }
        }
    }
}

@Composable
private fun HeroText(item: Jellyfin.Item?, modifier: Modifier) {
    AnimatedContent(item, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, modifier = modifier, label = "hero") { i ->
        Column(Modifier.widthIn(max = 900.dp), verticalArrangement = Arrangement.Bottom) {
            if (i == null) {
                Text("Welcome", style = Type.heroTitle)
                Text("Your apps and your media, no ads.", style = Type.heroSub)
            } else {
                Text(i.title, style = Type.heroTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Text(i.subtitle, style = Type.heroSub)
                if (i.overview != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(i.overview, style = Type.body, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ConnectJellyfinCard(onOpenSettings: () -> Unit) {
    val accent = LocalAccent.current
    Row(Modifier.padding(horizontal = 58.dp).focusGlow(RoundedCornerShape(16.dp), 1.03f)
        .background(Surface1).clickable { onOpenSettings() }.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.VideoLibrary, null, tint = accent, modifier = Modifier.size(40.dp))
        Spacer(Modifier.width(18.dp))
        Column {
            Text("Connect your Jellyfin server", style = Type.tab.copy(color = TextHi))
            Text("Continue watching, next up and your libraries show up here", style = Type.small)
        }
    }
}

@Composable
private fun MediaRow(title: String, items: List<Jellyfin.Item>, jf: Jellyfin, onFocus: (Jellyfin.Item) -> Unit, onClick: (Jellyfin.Item) -> Unit) {
    Column {
        Text(title, style = Type.rowTitle, modifier = Modifier.padding(start = 58.dp, bottom = 10.dp))
        // Vertical padding leaves room for the focus zoom so nothing gets clipped.
        LazyRow(contentPadding = PaddingValues(horizontal = 58.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            items(items, key = { it.id }) { item -> MediaCard(item, jf, onFocus, onClick) }
        }
    }
}

@Composable
private fun MediaCard(item: Jellyfin.Item, jf: Jellyfin, onFocus: (Jellyfin.Item) -> Unit, onClick: (Jellyfin.Item) -> Unit) {
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Box(Modifier.width(300.dp).aspectRatio(16f / 9f).clip(shape)
        .focusGlow(shape) { focused = it; if (it) onFocus(item) }
        .background(Surface2)
        .clickable(interactionSource = null, indication = null) { onClick(item) }) {
        AsyncImage(
            model = ImageRequest.Builder(ctx).data(jf.cardUrl(item)).size(400, 225).crossfade(200).build(),
            contentDescription = item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        // Preview: after a short dwell, cycle Jellyfin trickplay frames (pre-made
        // thumbnail sprite sheets, so no video decode is needed for the preview).
        if (focused && item.trickplay != null) TrickplayPreview(item, jf)
        if (item.progress > 0f) {
            Box(Modifier.align(Alignment.BottomStart).padding(12.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x66FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(item.progress).background(Color(0xFFE53935)))
            }
        }
        Text(item.title, style = Type.small.copy(color = TextHi), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent))).fillMaxWidth().padding(10.dp))
    }
}

@Composable
private fun TrickplayPreview(item: Jellyfin.Item, jf: Jellyfin) {
    val ctx = LocalContext.current
    val t = item.trickplay ?: return
    var sheet by remember { mutableStateOf<ImageBitmap?>(null) }
    var frame by remember { mutableIntStateOf(0) }
    val perSheet = t.tileW * t.tileH
    // Start where the viewer left off, otherwise ~10% in.
    val startFrame = remember { (((item.positionTicks / 10_000) / t.intervalMs).toInt()).let { if (it > 0) it else t.count / 10 } }
    LaunchedEffect(item.id) {
        delay(900) // dwell before starting the preview
        var f = startFrame
        var loadedSheet = -1
        while (true) {
            val s = f / perSheet
            if (s != loadedSheet) {
                val url = jf.trickplaySheetUrl(item, s) ?: return@LaunchedEffect
                val res = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).allowHardware(false).build())
                sheet = ((res as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap?.asImageBitmap() ?: return@LaunchedEffect
                loadedSheet = s
            }
            frame = f % perSheet
            delay(650)
            f = (f + 1) % t.count
        }
    }
    val img = sheet ?: return
    Canvas(Modifier.fillMaxSize()) {
        val col = frame % t.tileW; val row = frame / t.tileW
        drawImage(img, srcOffset = IntOffset(col * t.width, row * t.height), srcSize = IntSize(t.width, t.height),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}

// ---- Apps ---------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppsRow(prefs: Prefs, apps: List<AppEntry>, onFocusApp: (AppEntry) -> Unit, onAppsChanged: () -> Unit) {
    val ctx = LocalContext.current
    var menuFor by remember { mutableStateOf<AppEntry?>(null) }
    Column {
        Text("Your apps", style = Type.rowTitle, modifier = Modifier.padding(start = 58.dp, bottom = 10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 58.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            items(apps.take(20), key = { it.pkg }) { a ->
                Box(Modifier.size(132.dp).focusGlow(CircleShape, 1.12f) { if (it) onFocusApp(a) }
                    .background(Surface1)
                    .combinedClickable(interactionSource = null, indication = null,
                        onLongClick = { menuFor = a }, onClick = { ctx.startActivity(a.launch) }),
                    contentAlignment = Alignment.Center) {
                    Image(a.icon, a.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
    menuFor?.let { a -> AppMenu(a, prefs, onDone = { menuFor = null; onAppsChanged() }) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppsTab(prefs: Prefs, apps: List<AppEntry>, onAppsChanged: () -> Unit) {
    val ctx = LocalContext.current
    var menuFor by remember { mutableStateOf<AppEntry?>(null) }
    LazyVerticalGrid(GridCells.Fixed(5), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 58.dp, end = 58.dp, top = 40.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(26.dp), verticalArrangement = Arrangement.spacedBy(30.dp)) {
        items(apps, key = { it.pkg }) { a ->
            val shape = RoundedCornerShape(14.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusGlow(shape)
                    .background(Surface1)
                    .combinedClickable(interactionSource = null, indication = null, onLongClick = { menuFor = a }, onClick = { ctx.startActivity(a.launch) }),
                    contentAlignment = Alignment.Center) {
                    if (a.banner != null) Image(a.banner, a.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Image(a.icon, a.label, modifier = Modifier.size(72.dp))
                }
                Spacer(Modifier.height(8.dp))
                Text(a.label, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    menuFor?.let { a -> AppMenu(a, prefs, onDone = { menuFor = null; onAppsChanged() }) }
}

@Composable
private fun AppMenu(a: AppEntry, prefs: Prefs, onDone: () -> Unit) {
    val pinned = a.pkg in prefs.pinned
    AlertDialog(onDismissRequest = onDone, title = { Text(a.label) },
        text = { Text("Hold OK on any app for this menu.") },
        confirmButton = {
            Column {
                TextButton(onClick = {
                    prefs.pinned = if (pinned) prefs.pinned - a.pkg else listOf(a.pkg) + prefs.pinned; onDone()
                }) { Text(if (pinned) "Unpin from front" else "Pin to front") }
                if (pinned) TextButton(onClick = {
                    val l = prefs.pinned.toMutableList(); val i = l.indexOf(a.pkg)
                    if (i > 0) { l.removeAt(i); l.add(i - 1, a.pkg) }; prefs.pinned = l; onDone()
                }) { Text("Move left") }
                if (pinned) TextButton(onClick = {
                    val l = prefs.pinned.toMutableList(); val i = l.indexOf(a.pkg)
                    if (i in 0 until l.size - 1) { l.removeAt(i); l.add(i + 1, a.pkg) }; prefs.pinned = l; onDone()
                }) { Text("Move right") }
                TextButton(onClick = { prefs.hidden = prefs.hidden + a.pkg; onDone() }) { Text("Hide app") }
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } })
}

/** Muted preview video behind the hero. One player, reused; stopped when we leave Home. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun HeroVideo(source: Pair<String, Long>?) {
    val ctx = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    val player = remember {
        androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onRenderedFirstFrame() { visible = true }
            })
        }
    }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { player.stop(); visible = false }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); player.release() }
    }
    LaunchedEffect(source) {
        visible = false
        if (source == null) { player.stop(); player.clearMediaItems(); return@LaunchedEffect }
        player.setMediaItem(androidx.media3.common.MediaItem.fromUri(source.first), source.second)
        player.prepare(); player.play()
    }
    if (source != null) androidx.compose.ui.viewinterop.AndroidView(
        factory = { c -> androidx.media3.ui.PlayerView(c).apply {
            useController = false
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            this.player = player
        } },
        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (visible) 1f else 0f },
    )
}
