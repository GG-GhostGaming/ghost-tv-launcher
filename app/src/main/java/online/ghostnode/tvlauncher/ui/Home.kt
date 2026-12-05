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
import androidx.compose.foundation.border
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.key.*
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

/** Google TV's layout grid (1920 x 1080 design pixels), measured from the stock launcher. */
private object G {
    val keyline = 116.dp          // left/right content edge
    val barTop = 64.dp            // top bar y
    val barH = 88.dp              // tab pill height
    val heroTop = 238.dp          // first hero line
    val listTop = 576.dp          // where the rows start
    val cardW = 306.dp; val cardH = 172.dp; val cardGap = 40.dp
    val appSize = 152.dp; val appGap = 30.dp
}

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
    val homeTabFocus = remember { FocusRequester() }
    var toTop by remember { mutableLongStateOf(0L) }
    LaunchedEffect(tabRequest) {
        val n = tabRequest?.first ?: return@LaunchedEffect
        if (n == "Home!") {
            // Home button: Home tab, back at the top, focus on the Home tab.
            tab = Tab.Home; toTop = tabRequest.second
            delay(60); runCatching { homeTabFocus.requestFocus() }
        } else Tab.entries.firstOrNull { it.name == n }?.let { tab = it }
    }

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
            TopBar(prefs, tab, homeTabFocus, onTab = { tab = it })
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "tab") { t ->
                when (t) {
                    Tab.Home -> HomeTab(prefs, jf, apps, toTop, onBackdrop = { backdrop = it }, onPreview = { preview = it }, onAppsChanged = { appsVersion++ }, onOpenSettings = onOpenSettings)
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

// ---- Top bar (Google TV geometry) ---------------------------------------------

@Composable
private fun TopBar(prefs: Prefs, tab: Tab, homeTabFocus: FocusRequester, onTab: (Tab) -> Unit) {
    val ctx = LocalContext.current
    val accent = LocalAccent.current
    val notes by GhostNotifications.list.collectAsState()
    Row(Modifier.fillMaxWidth().padding(start = G.keyline, end = G.keyline, top = G.barTop).height(G.barH),
        verticalAlignment = Alignment.CenterVertically) {
        // Avatar (80) → profiles (falls back to Settings while Google TV is off)
        val initial = prefs.jfUserName.firstOrNull()?.uppercase() ?: "G"
        Box(Modifier.size(80.dp).focusGlow(CircleShape, 1.08f).background(accent.copy(alpha = 0.85f))
            .clickable { SystemActions.openProfiles(ctx) }, contentAlignment = Alignment.Center) {
            Text(initial, style = Type.tab.copy(color = Color.Black, fontSize = 34.sp))
        }
        Spacer(Modifier.width(24.dp))
        // Tabs pill: 88 tall, 8 padding, 72-tall items
        Row(Modifier.height(G.barH).clip(RoundedCornerShape(50)).background(Surface2).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(icon = Icons.Rounded.AutoAwesome, label = "Gemini", selected = false) { SystemActions.openGemini(ctx) }
            Tab.entries.forEach { t ->
                PillButton(label = t.label, selected = tab == t, modifier = if (t == Tab.Home) Modifier.focusRequester(homeTabFocus) else Modifier,
                    onFocus = { if (it) onTab(t) }) { onTab(t) }
            }
        }
        Spacer(Modifier.width(24.dp))
        // Icon pill: Screensaver, Quick settings (with notification count), like Google TV
        Row(Modifier.height(G.barH).clip(RoundedCornerShape(50)).background(Surface2).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            PillIcon(Icons.Rounded.Wallpaper, "Screensaver") { SystemActions.startScreensaverNow() }
            Box {
                PillIcon(Icons.Rounded.Settings, "Quick settings") { SystemActions.openQuickPanel(ctx) }
                if (notes.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).size(28.dp).clip(CircleShape).background(accent),
                    contentAlignment = Alignment.Center) { Text("${notes.size}", style = Type.small.copy(color = Color.Black, fontSize = 16.sp)) }
            }
        }
        Spacer(Modifier.weight(1f))
        Clock(prefs)
    }
}

@Composable
private fun PillButton(label: String, selected: Boolean, icon: ImageVector? = null, modifier: Modifier = Modifier, onFocus: (Boolean) -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when { focused -> Color.White; selected -> Color(0x40FFFFFF); else -> Color.Transparent }
    val fg = if (focused) Color.Black else TextHi
    Row(modifier.height(72.dp).focusGlow(RoundedCornerShape(50), 1.04f) { focused = it; onFocus(it) }.background(bg)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = if (icon != null) 28.dp else 32.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, tint = fg, modifier = Modifier.size(40.dp)); Spacer(Modifier.width(4.dp)) }
        Text(label, style = Type.tab.copy(color = fg, fontSize = 32.sp))
    }
}

@Composable
private fun PillIcon(icon: ImageVector, desc: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.size(64.dp).focusGlow(CircleShape, 1.08f) { focused = it }.background(if (focused) Color.White else Color.Transparent)
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = if (focused) Color.Black else TextHi, modifier = Modifier.size(34.dp))
    }
}

@Composable
private fun Clock(prefs: Prefs) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(10_000) } }
    val fmt = remember(prefs.clock24h) { SimpleDateFormat(if (prefs.clock24h) "HH:mm" else "h:mm", Locale.getDefault()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(fmt.format(now), style = Type.clock.copy(fontSize = 38.sp))
        Spacer(Modifier.width(20.dp))
        Box(Modifier.width(4.dp).height(24.dp).background(TextMid))
        Spacer(Modifier.width(20.dp))
        Text("Ghost TV", style = Type.clock.copy(fontSize = 36.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
    }
}

// ---- Home tab -----------------------------------------------------------------

private data class Row_(val title: String, val items: List<Jellyfin.Item>)

@Composable
private fun HomeTab(prefs: Prefs, jf: Jellyfin, apps: List<AppEntry>, toTop: Long, onBackdrop: (String?) -> Unit, onPreview: (Pair<String, Long>?) -> Unit, onAppsChanged: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf<List<Row_>?>(null) }
    var hero by remember { mutableStateOf<Jellyfin.Item?>(null) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(toTop) { if (toTop != 0L) list.scrollToItem(0) }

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
        // Rows arrive above "Your apps"; the list would stay anchored to the apps row.
        list.scrollToItem(0)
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

    // The top bar ends at 152; hero from 238 to 576; rows below, two visible at rest.
    Column(Modifier.fillMaxSize()) {
        HeroText(hero, Modifier.padding(start = G.keyline, top = G.heroTop - G.barTop - G.barH).height(G.listTop - G.heroTop))
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 8.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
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
        Column(Modifier.widthIn(max = 1000.dp)) {
            // Source line (Google TV shows the provider's logo here).
            Text(if (i == null) "Ghost TV" else "Jellyfin", style = Type.heroSub.copy(fontSize = 28.sp, color = TextMid,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
            Spacer(Modifier.height(16.dp))
            if (i == null) {
                Text("Welcome home", style = Type.heroTitle.copy(fontSize = 76.sp, lineHeight = 91.sp))
                Spacer(Modifier.height(18.dp))
                Text("Your apps and your media, no ads.", style = Type.heroSub.copy(fontSize = 32.sp))
            } else {
                Text(i.title, style = Type.heroTitle.copy(fontSize = 76.sp, lineHeight = 91.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(18.dp))
                Text(i.subtitle, style = Type.heroSub.copy(fontSize = 32.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (i.overview != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(i.overview, style = Type.body.copy(fontSize = 22.sp, lineHeight = 30.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ConnectJellyfinCard(onOpenSettings: () -> Unit) {
    val accent = LocalAccent.current
    Row(Modifier.padding(horizontal = G.keyline, vertical = 16.dp).focusGlow(RoundedCornerShape(20.dp), 1.03f)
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
private fun RowTitle(text: String) =
    Text(text, style = Type.rowTitle.copy(fontSize = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
        modifier = Modifier.padding(start = G.keyline, top = 16.dp))

@Composable
private fun MediaRow(title: String, items: List<Jellyfin.Item>, jf: Jellyfin, onFocus: (Jellyfin.Item) -> Unit, onClick: (Jellyfin.Item) -> Unit) {
    Column {
        RowTitle(title)
        // Vertical padding leaves room for the focus zoom so nothing gets clipped.
        LazyRow(contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.cardGap)) {
            items(items, key = { it.id }) { item -> MediaCard(item, jf, onFocus, onClick) }
        }
    }
}

@Composable
private fun MediaCard(item: Jellyfin.Item, jf: Jellyfin, onFocus: (Jellyfin.Item) -> Unit, onClick: (Jellyfin.Item) -> Unit) {
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.size(G.cardW, G.cardH)
        .focusGlow(shape, 1.1f) { focused = it; if (it) onFocus(item) }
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
            Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 24.dp, vertical = 18.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x66FFFFFF))) {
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

/**
 * "Your apps" row. Hold OK on an app for its menu (Move / Open / Play Store / ...).
 * Move works like Google TV: the app gets arrows, left/right moves it, OK places it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppsRow(prefs: Prefs, apps: List<AppEntry>, onFocusApp: (AppEntry) -> Unit, onAppsChanged: () -> Unit) {
    val ctx = LocalContext.current
    var menuFor by remember { mutableStateOf<AppEntry?>(null) }
    var moving by remember { mutableStateOf<String?>(null) }
    val order = remember(apps) { mutableStateListOf<AppEntry>().apply { addAll(apps) } }
    val reqs = remember { HashMap<String, FocusRequester>() }
    fun req(pkg: String) = reqs.getOrPut(pkg) { FocusRequester() }
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    var refocus by remember { mutableLongStateOf(0L) }
    LaunchedEffect(refocus) { moving?.let { delay(30); runCatching { req(it).requestFocus() } } }

    fun place() {
        // Save the whole order: every app keeps the place it has now.
        prefs.pinned = order.map { it.pkg }
        moving = null; onAppsChanged()
    }
    androidx.activity.compose.BackHandler(enabled = moving != null) { place() }

    Column {
        RowTitle(if (moving != null) "Arrange your apps" else "Your apps")
        LazyRow(state = rowState,
            modifier = Modifier.onPreviewKeyEvent { e ->
                val m = moving ?: return@onPreviewKeyEvent false
                val i = order.indexOfFirst { it.pkg == m }
                when (e.key) {
                    Key.DirectionLeft, Key.DirectionRight -> {
                        if (e.type == KeyEventType.KeyDown) {
                            val j = (if (e.key == Key.DirectionLeft) i - 1 else i + 1).coerceIn(0, order.lastIndex)
                            if (j != i) { order.add(j, order.removeAt(i)); refocus = System.nanoTime() }
                        }
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown -> true // stay in the row while moving
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (e.type == KeyEventType.KeyUp) place(); true }
                    else -> false
                }
            },
            contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.appGap)) {
            items(order.take(40), key = { it.pkg }) { a ->
                val isMoving = moving == a.pkg
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(G.appSize)) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(Modifier.size(G.appSize).focusRequester(req(a.pkg)).focusGlow(CircleShape, 1.1f) { if (it) onFocusApp(a) }
                            .background(Surface1)
                            .then(if (isMoving) Modifier.border(4.dp, Color.White, CircleShape) else Modifier)
                            .onHoldOk { if (moving == null) menuFor = a }
                            .combinedClickable(interactionSource = null, indication = null,
                                onLongClick = { if (moving == null) menuFor = a },
                                onClick = { if (moving == null) ctx.startActivity(a.launch) }),
                            contentAlignment = Alignment.Center) {
                            Image(a.icon, a.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        if (isMoving) {
                            Icon(Icons.Rounded.ArrowLeft, null, tint = TextHi, modifier = Modifier.align(Alignment.CenterStart).offset(x = (-34).dp).size(40.dp))
                            Icon(Icons.Rounded.ArrowRight, null, tint = TextHi, modifier = Modifier.align(Alignment.CenterEnd).offset(x = 34.dp).size(40.dp))
                        }
                    }
                    if (moving != null) {
                        Spacer(Modifier.height(14.dp))
                        Text(a.label, style = Type.label.copy(fontSize = 22.sp, color = if (isMoving) TextHi else TextMid), maxLines = 2,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis)
                        if (isMoving) Text("Press OK to place", style = Type.small.copy(fontSize = 20.sp), maxLines = 1, softWrap = false,
                            modifier = Modifier.wrapContentWidth(unbounded = true))
                    }
                }
            }
        }
    }
    menuFor?.let { a ->
        AppMenu(a, prefs, onMove = { moving = a.pkg; refocus = System.nanoTime() }, onDone = { menuFor = null; onAppsChanged() })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppsTab(prefs: Prefs, apps: List<AppEntry>, onAppsChanged: () -> Unit) {
    val ctx = LocalContext.current
    var menuFor by remember { mutableStateOf<AppEntry?>(null) }
    LazyVerticalGrid(GridCells.Fixed(5), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = G.keyline, end = G.keyline, top = 60.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(G.cardGap), verticalArrangement = Arrangement.spacedBy(36.dp)) {
        items(apps, key = { it.pkg }) { a ->
            val shape = RoundedCornerShape(18.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusGlow(shape)
                    .background(Surface1)
                    .onHoldOk { menuFor = a }
                    .combinedClickable(interactionSource = null, indication = null, onLongClick = { menuFor = a }, onClick = { ctx.startActivity(a.launch) }),
                    contentAlignment = Alignment.Center) {
                    if (a.banner != null) Image(a.banner, a.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Image(a.icon, a.label, modifier = Modifier.size(72.dp))
                }
                Spacer(Modifier.height(10.dp))
                Text(a.label, style = Type.label.copy(fontSize = 20.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    menuFor?.let { a -> AppMenu(a, prefs, onMove = null, onDone = { menuFor = null; onAppsChanged() }) }
}

/**
 * Hold-OK menu for an app, laid out like Google TV's: the app's banner on the
 * left, big pill buttons on the right.
 */
@Composable
private fun AppMenu(a: AppEntry, prefs: Prefs, onMove: (() -> Unit)?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
    // A dialog is its own window and gets the TV's density back: re-apply the 1920 grid.
    val grid = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onDone,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides grid) {
        Box(Modifier.fillMaxSize().background(Color(0xFF0E0E0E))) {
            Column(Modifier.padding(start = 252.dp, top = 248.dp).width(392.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(392.dp, 220.dp).clip(RoundedCornerShape(20.dp)).background(Surface1), contentAlignment = Alignment.Center) {
                    if (a.banner != null) Image(a.banner, a.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Image(a.icon, a.label, modifier = Modifier.size(140.dp).clip(CircleShape))
                }
                Spacer(Modifier.height(26.dp))
                Text(a.label, style = Type.label.copy(fontSize = 26.sp, color = TextMid))
            }
            Column(Modifier.padding(start = 1112.dp, top = 246.dp).width(536.dp), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                val pinned = a.pkg in prefs.pinned
                var firstUsed = false
                @Composable fun opt(label: String, run: () -> Unit) {
                    val m = if (!firstUsed) { firstUsed = true; Modifier.focusRequester(first) } else Modifier
                    MenuPill(label, m) { run() }
                }
                if (onMove != null) opt("Move") { onDone(); onMove() }
                opt("Open") { onDone(); ctx.startActivity(a.launch) }
                if (onMove == null) opt(if (pinned) "Remove from Your apps front" else "Add to front of Your apps") {
                    prefs.pinned = if (pinned) prefs.pinned - a.pkg else listOf(a.pkg) + prefs.pinned; onDone()
                }
                opt("View in Play Store") {
                    onDone()
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("market://details?id=${a.pkg}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                opt("Hide") { prefs.hidden = prefs.hidden + a.pkg; onDone() }
                opt("App info") {
                    onDone()
                    runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${a.pkg}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }      }
    }
}

@Composable
private fun MenuPill(label: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().height(104.dp).focusGlow(RoundedCornerShape(50), 1.04f) { focused = it }
        .background(if (focused) Color(0xFFE3F1FF) else Color(0xFF1B1D20))
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 48.dp), contentAlignment = Alignment.CenterStart) {
        Text(label, style = Type.tab.copy(fontSize = 34.sp, color = if (focused) Color(0xFF0B1A2A) else TextHi))
    }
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
        factory = { c -> (android.view.LayoutInflater.from(c).inflate(online.ghostnode.tvlauncher.R.layout.hero_player, null)
            as androidx.media3.ui.PlayerView).apply { this.player = player } },
        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (visible) 1f else 0f },
    )
}
