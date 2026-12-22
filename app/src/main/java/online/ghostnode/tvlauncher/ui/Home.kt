@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package online.ghostnode.tvlauncher.ui

import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Tab(val label: String) { Gemini("Gemini"), Home("Home"), Apps("Apps"), SmartHome("Smart Home") }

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

/**
 * Home tab state kept while another tab is open, so coming back doesn't reload
 * every row from scratch (that was the pop-in after switching tabs).
 */
private class HomeCache {
    var rows by mutableStateOf<List<HomeRow>?>(null)
    /** The rows each layout entry gave, last time. */
    var parts: Map<String, List<HomeRow>> = emptyMap()
    var hero by mutableStateOf<Jellyfin.Item?>(null)
    var focusedRow by mutableIntStateOf(0)
    val list = androidx.compose.foundation.lazy.LazyListState()
    /** When the remote last moved focus anywhere on Home (top bar included). */
    var lastKeyAt = 0L
    /** Home was asked for (Home button, back from an app, start): first item once rows are ready. */
    var wantFirstAt = android.os.SystemClock.elapsedRealtime()
    /** The last Home press already acted on (the Home tab is recreated each time you move onto it). */
    var handledTop = 0L
}

/** Root of the launcher UI. */
@Composable
fun HomeRoot(prefs: Prefs, refreshKey: Int, tabRequest: Pair<String, Long>?, onOpenSettings: () -> Unit, onOpenSettingsPage: (String) -> Unit = { onOpenSettings() },
             /** Shown in a Multiview pane: no background trailers (the TV's one video plane is the HDMI pane's). */
             mini: Boolean = false) {
    val ctx = LocalContext.current
    val jf = remember { Jellyfin(prefs) }
    val homeCache = remember { HomeCache() }
    var tab by remember { mutableStateOf(Tab.Home) }
    var backdrop by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Jellyfin.Preview?>(null) }
    var playing by remember { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var appsVersion by remember { mutableIntStateOf(0) }
    val homeTabFocus = remember { FocusRequester() }
    var toTop by remember { mutableLongStateOf(0L) }
    LaunchedEffect(tabRequest) {
        val n = tabRequest?.first ?: return@LaunchedEffect
        if (n == "Home!") {
            // Home button / coming back: Home tab, back at the top, focus on the
            // first item of the first row (HomeTab does the focusing).
            tab = Tab.Home; toTop = tabRequest.second; collapsed = false
        } else Tab.entries.firstOrNull { it.name == n }?.let { tab = it }
    }
    LaunchedEffect(tab) { if (tab != Tab.Home) { collapsed = false; preview = null } }

    LaunchedEffect(refreshKey, appsVersion) {
        apps = withContext(Dispatchers.Default) { Apps.ordered(Apps.load(ctx), prefs) }
    }

    // Scrims lighten while a preview plays, like Google TV's billboard.
    // Theater: while a Home preview plays, everything but the focused row goes away
    // and that row slides to the bottom (Google TV's billboard autoplay).
    val theater = playing && preview != null && tab == Tab.Home
    val scrim by androidx.compose.animation.core.animateFloatAsState(if (theater) 0.35f else 1f, tween(600), label = "scrim")
    Box(Modifier.fillMaxSize().background(Bg)) {
        // Backdrop: crossfades between items as focus moves. Downsampled to 1280 px.
        Crossfade(backdrop, animationSpec = tween(450), label = "backdrop") { url ->
            if (url != null) AsyncImage(
                model = ImageRequest.Builder(ctx).data(url).size(1280, 720).build(),
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            ) else DefaultBackdrop()
        }
        if (prefs.previews && !mini) HeroVideo(preview, onPlaying = { playing = it })
        // Scrims so text stays readable (cheap gradients instead of blur).
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = scrim }.background(Brush.horizontalGradient(0f to Bg.copy(alpha = 0.92f), 0.55f to Bg.copy(alpha = 0.35f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Bg)))

        Column(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) homeCache.lastKeyAt = android.os.SystemClock.elapsedRealtime()
            false
        }) {
            // Google TV: the top bar slides away once you move below the first row.
            androidx.compose.animation.AnimatedVisibility(!collapsed && !theater,
                enter = androidx.compose.animation.expandVertically(tween(260)) + fadeIn(tween(260)),
                exit = androidx.compose.animation.shrinkVertically(tween(260)) + fadeOut(tween(180))) {
                TopBar(prefs, jf, tab, homeTabFocus, onTab = { tab = it }, onOpenSettings = onOpenSettings)
            }
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "tab") { t ->
                when (t) {
                    Tab.Gemini -> GeminiTab(prefs, jf)
                    Tab.Home -> HomeTab(prefs, jf, homeCache, refreshKey, apps, toTop, theater, collapsed,
                        onCollapsed = { collapsed = it }, onBackdrop = { backdrop = it }, onPreview = { preview = it; if (it == null) playing = false },
                        onAppsChanged = { appsVersion++ }, onOpenSettings = onOpenSettings)
                    Tab.Apps -> AppsTab(prefs, apps, onAppsChanged = { appsVersion++ })
                    Tab.SmartHome -> SmartHomeTab(prefs, onOpenSettings, onManage = { onOpenSettingsPage("HomeAssistant") })
                }
            }
        }
        JellyfinPopupHost()
    }
}

@Composable
private fun DefaultBackdrop() {
    val a = Palette.glow ?: LocalAccent.current
    when (LocalUi.current.bgStyle) {
        1 -> Box(Modifier.fillMaxSize().background(Bg))
        2 -> Box(Modifier.fillMaxSize().background(Color.Black))
        else -> Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(a.copy(alpha = 0.35f), Bg), center = Offset(1500f, 200f), radius = 1400f)))
    }
}

// ---- Top bar (Google TV geometry) ---------------------------------------------

/**
 * Profile picture. Google TV shows the Google account photo; Ghost TV can't read
 * the account, so the photo is a file on the TV (Android/data/<pkg>/files/avatar.png),
 * else the Jellyfin user picture, else the first letter of the name.
 */
@Composable
fun Avatar(prefs: Prefs, jf: Jellyfin, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val accent = LocalAccent.current
    val src = prefs.avatarSource
    val dir = remember { ctx.getExternalFilesDir(null) }
    val file = remember(src, UiState.version) { dir?.let { java.io.File(it, when (src) { 3 -> "avatar_custom.png"; 4 -> "avatar_ha.png"; else -> "avatar.png" }) } }
    // Home Assistant's picture: fetched (again) once per start, kept as a file.
    var haTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(src) {
        if (src != 4 || file == null) return@LaunchedEffect
        val ok = withContext(Dispatchers.IO) { HomeAssistant(prefs).takeIf { it.configured }?.savePersonPicture(file) == true }
        if (ok) haTick++
    }
    val model: Any? = when {
        (src == 0 || src == 3 || src == 4) && file?.exists() == true -> file
        src <= 1 && jf.signedIn -> jf.userImageUrl()
        else -> null
    }
    var failed by remember(model) { mutableStateOf(false) }
    Box(modifier.size(size).clip(CircleShape).background(accent.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
        val initial = prefs.jfUserName.firstOrNull()?.uppercase() ?: "G"
        Text(initial, style = Type.tab.copy(color = Color.Black, fontSize = (size.value * 0.42f).sp))
        if (model != null && !failed) AsyncImage(model = ImageRequest.Builder(ctx).data(model).size(256)
            .memoryCacheKey("$model#${(model as? java.io.File)?.lastModified()}#$haTick").build(), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), onError = { failed = true })
    }
}

@Composable
private fun TopBar(prefs: Prefs, jf: Jellyfin, tab: Tab, homeTabFocus: FocusRequester, onTab: (Tab) -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val accent = LocalAccent.current
    val notes by GhostNotifications.list.collectAsState()
    val icons = remember(UiState.version) { prefs.topIcons }
    // Coming up from the rows, focus lands on the tab that's already selected, never on
    // whichever pill happens to be above the card you were on (that switched tabs).
    val tabReqs = remember { Tab.entries.associateWith { if (it == Tab.Home) homeTabFocus else FocusRequester() } }
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    Row(Modifier.fillMaxWidth().padding(start = G.keyline, end = G.keyline, top = G.barTop).height(G.barH)
        .focusProperties { enter = { tabReqs[tab] ?: FocusRequester.Default } }.focusGroup(),
        verticalAlignment = Alignment.CenterVertically) {
        // Avatar (80) → Ghost TV settings (the profile chooser lives in the disabled Google TV app)
        Avatar(prefs, jf, 80.dp, Modifier.focusGlow(CircleShape, 1.08f).clickable { onOpenSettings() })
        Spacer(Modifier.width(24.dp))
        // Tabs pill: 88 tall, 8 padding, 72-tall items
        Row(Modifier.height(G.barH).clip(RoundedCornerShape(50)).background(Surface2).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Tab.entries.forEach { t ->
                PillButton(label = t.label, selected = tab == t, icon = if (t == Tab.Gemini) Icons.Rounded.AutoAwesome else null,
                    modifier = Modifier.focusRequester(tabReqs.getValue(t)),
                    onFocus = { if (it) onTab(t) }) { onTab(t) }
            }
        }
        if (icons.isNotEmpty()) {
            Spacer(Modifier.width(24.dp))
            // Icon pill, customisable in Settings › Home screen
            Row(Modifier.height(G.barH).clip(RoundedCornerShape(50)).background(Surface2).padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                icons.forEach { id ->
                    val e = HomeLayout.icon(id) ?: return@forEach
                    Box {
                        PillIcon(e.icon, e.label) {
                            when (id) {
                                "inputs" -> SystemActions.openInputs(ctx)
                                "playstore" -> SystemActions.openPlayStore(ctx)
                                "screensaver" -> SystemActions.startScreensaverNow()
                                "ghost" -> onOpenSettings()
                                "quickpanel" -> SystemActions.openQuickPanel(ctx)
                            }
                        }
                        if (id == "quickpanel" && notes.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).size(28.dp).clip(CircleShape).background(accent),
                            contentAlignment = Alignment.Center) { Text("${notes.size}", style = Type.small.copy(color = Color.Black, fontSize = 16.sp)) }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Clock(prefs)
    }
}

@Composable
private fun PillButton(label: String, selected: Boolean, icon: ImageVector? = null, modifier: Modifier = Modifier, onFocus: (Boolean) -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when { focused -> online.ghostnode.tvlauncher.ui.Palette.highlight; selected -> Color(0x40FFFFFF); else -> Color.Transparent }
    val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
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
    Box(Modifier.size(64.dp).focusGlow(CircleShape, 1.08f) { focused = it }.background(if (focused) online.ghostnode.tvlauncher.ui.Palette.highlight else Color.Transparent)
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi, modifier = Modifier.size(34.dp))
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
        Text(prefs.welcomeBrand.ifBlank { "Ghost TV" }, style = Type.clock.copy(fontSize = 36.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
    }
}

// ---- Home tab -----------------------------------------------------------------

/** One Home row: Jellyfin items, Jellyfin libraries, or the apps row. */
private sealed class HomeRow(val id: String, val title: String) {
    val empty get() = when (this) { is YouTube -> videos.isEmpty(); is Music -> items.isEmpty(); else -> false }
    class Media(id: String, title: String, val items: List<Jellyfin.Item>) : HomeRow(id, title)
    class Libraries(val libs: List<Jellyfin.Library>) : HomeRow("libraries", "My media")
    object AppsRow_ : HomeRow("apps", "Your apps")
    /** YouTube's Home feed through the plugin, after a "Browse YouTube" tile. */
    class YouTube(val videos: List<org.json.JSONObject>) : HomeRow("youtube", "YouTube")
    /** YouTube Music: a "Browse YouTube Music" tile, then your quick picks and mixes. */
    class Music(val items: List<online.ghostnode.tvlauncher.YtMusic.Item>) : HomeRow("ytmusic", "YouTube Music")
    /** A row another app publishes for the TV's Home (a preview channel), or Watch Next from every app. */
    class AppChannel(id: String, title: String, val programs: List<TvChannels.Program>, val showApp: Boolean) : HomeRow(id, title)
}

/** Rows from the internet, not from the TV or your server. */
private val SLOW_ROWS = setOf("youtube", "ytmusic")

/** A Home row id may stand for several rows: "appchannels" is one row per channel other apps publish. */
private fun loadRows(ctx: android.content.Context, prefs: Prefs, jf: Jellyfin, id: String, order: List<String>): List<HomeRow> = when (id) {
    "watchnext" -> runCatching { TvChannels.watchNext(ctx) }.getOrDefault(emptyList()).take(30)
        .takeIf { it.isNotEmpty() }?.let { listOf(HomeRow.AppChannel("watchnext", "Continue in your apps", it, showApp = true)) } ?: emptyList()
    "appchannels" -> {
        val off = prefs.hiddenChannels
        runCatching { TvChannels.channels(ctx) }.getOrDefault(emptyList()).filter { it.key !in off }.map { c ->
            HomeRow.AppChannel("ch:${c.key}", if (c.name.isBlank() || c.name.equals(c.app, true)) c.app else "${c.app} · ${c.name}", c.programs.take(30), showApp = false)
        }
    }
    "youtube" -> if (!prefs.ytHome || online.ghostnode.tvlauncher.YouTubePlugin.installedCode(ctx) <= 0) emptyList() else {
        val r = runCatching { online.ghostnode.tvlauncher.YouTubePlugin.browse(ctx, "home") }.getOrNull()
        val videos = r?.let { ytRows(it).flatMap(::ytItems) }.orEmpty().filter { !it.optBoolean("shorts") }.distinctBy { it.optString("id") }.take(30)
        listOf(HomeRow.YouTube(videos))
    }
    "ytmusic" -> if (!prefs.ytmHome || online.ghostnode.tvlauncher.YouTubePlugin.installedCode(ctx) <= 0 && online.ghostnode.tvlauncher.MusicPlugin.installedCode(ctx) <= 0) emptyList()
        else listOf(HomeRow.Music(runCatching { online.ghostnode.tvlauncher.YtMusic.quickPicks(ctx) }.getOrDefault(emptyList())))
    else -> listOfNotNull(loadRow(prefs, jf, id, order))
}

private fun loadRow(prefs: Prefs, jf: Jellyfin, id: String, order: List<String>): HomeRow? = runCatching {
    val title = HomeLayout.row(id)?.label ?: return null
    when (id) {
        "apps" -> HomeRow.AppsRow_
        "libraries" -> if (jf.signedIn) HomeRow.Libraries(jf.libraries().filter { !prefs.libraryHidden(it) }).takeIf { it.libs.isNotEmpty() } else null
        else -> {
            if (!jf.signedIn) return null
            val items = when (id) {
                // Continue watching includes Next up (as on Jellyfin's Home); a separate
                // Next up row only shows when Continue watching isn't on Home.
                "resume" -> jf.continueWatching()
                "latest" -> jf.recentlyAdded()
                "nextup" -> if ("resume" in order) emptyList() else jf.nextUp()
                "favorites" -> jf.favorites()
                "movies" -> jf.latestMovies()
                "episodes" -> jf.latestShows()
                else -> emptyList()
            }
            if (items.isEmpty()) null else HomeRow.Media(id, title, items)
        }
    }
}.getOrNull()

@Composable
private fun HomeTab(prefs: Prefs, jf: Jellyfin, cache: HomeCache, refreshKey: Int, apps: List<AppEntry>, toTop: Long, previewPlaying: Boolean, collapsed: Boolean,
                    onCollapsed: (Boolean) -> Unit, onBackdrop: (String?) -> Unit, onPreview: (Jellyfin.Preview?) -> Unit,
                    onAppsChanged: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val order = remember(UiState.version) { prefs.homeRows }
    // Until Jellyfin answers the first time, show just the apps row (if it's in the layout).
    val rows = cache.rows ?: if ("apps" in order) listOf(HomeRow.AppsRow_) else emptyList()
    var hero by cache::hero
    var focusedRow by cache::focusedRow
    val list = cache.list
    // Home pressed / back from an app: every row back to its start, focus on the
    // first item of the first row. Rows may still be loading, so keep trying.
    val firstReq = remember { FocusRequester() }
    var resetKey by remember { mutableLongStateOf(0L) }
    // Still waiting for the first item, as long as you haven't moved since Home was asked for
    // (while rows load, focus may sit on the top bar; it moves down once they're there).
    fun stillWanted() = cache.lastKeyAt < cache.wantFirstAt
    suspend fun focusFirst() {
        repeat(40) {
            delay(75)
            if (!stillWanted()) return
            // Rows that arrived above the focused one (Continue watching above "Your apps") aren't
            // composed while the list stays anchored to the focused row: bring the top into view first.
            if (list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0) { list.scrollToItem(0); return@repeat }
            if (runCatching { firstReq.requestFocus() }.isSuccess) return
        }
    }
    LaunchedEffect(toTop) {
        // Only a new Home press; not the Home tab coming back while you move along the top bar.
        if (toTop == 0L || toTop == cache.handledTop) return@LaunchedEffect
        cache.handledTop = toTop
        focusedRow = 0; resetKey = toTop
        cache.wantFirstAt = android.os.SystemClock.elapsedRealtime()
        list.scrollToItem(0)
        focusFirst()
    }

    // Load (first time) or refresh in place (back on Home, Home pressed): the old rows
    // stay on screen until the new ones are ready, so nothing pops in.
    // JellyfinLive.version: the server said something changed (new library, items, progress).
    LaunchedEffect(jf.signedIn, order, refreshKey, JellyfinLive.version) {
        val firstLoad = cache.rows == null
        val t0 = android.os.SystemClock.elapsedRealtime()
        suspend fun show(parts: Map<String, List<HomeRow>>, what: String) {
            val was = cache.rows?.getOrNull(focusedRow)?.id
            val loaded = order.flatMap { parts[it].orEmpty() }
            cache.parts = parts; cache.rows = loaded
            android.util.Log.i("GhostHome", "$what rows after ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            if (!stillWanted()) loaded.indexOfFirst { it.id == was }.let { if (it >= 0) focusedRow = it }
            // The title on show, with its new progress.
            val items = loaded.filterIsInstance<HomeRow.Media>().flatMap { it.items }
            hero?.let { h -> items.firstOrNull { it.id == h.id }?.let { if (it != h) hero = it } }
            val first = items.firstOrNull()
            if (hero == null && first != null) { hero = first; onBackdrop(jf.backdropUrl(first)) }
            // Rows arrive above "Your apps"; the list would stay anchored to the apps row
            // and Continue watching would end up scrolled off the top.
            if (firstLoad || focusedRow == 0) list.scrollToItem(0)
        }
        // All rows load at the same time. YouTube's take longest: on a refresh the rest don't wait for them.
        val parts = kotlinx.coroutines.coroutineScope {
            val jobs = order.associateWith { id -> async(Dispatchers.IO) {
                // What you just watched reaches the server first.
                if (id !in SLOW_ROWS) online.ghostnode.tvlauncher.WatchReports.settle(1500)
                loadRows(ctx, prefs, jf, id, order)
            } }
            if (!firstLoad) {
                val quick = jobs.filterKeys { it !in SLOW_ROWS }.mapValues { it.value.await() }
                show(cache.parts.filterKeys { it in SLOW_ROWS && it in order } + quick, "your")
                if (stillWanted()) { resetKey = System.nanoTime(); launch { focusedRow = 0; focusFirst() } }
            }
            // YouTube didn't answer: its last videos stay.
            jobs.mapValues { (id, j) -> j.await().let { new -> if (id in SLOW_ROWS && new.all { it.empty }) cache.parts[id] ?: new else new } }
        }
        show(parts, "all")
        if (firstLoad && stillWanted()) { focusedRow = 0; focusFirst() }
    }

    // Google TV scrolling: the focused row moves up to the top; past the first row
    // the top bar slides away.
    val offset = if (!jf.signedIn) 1 else 0
    LaunchedEffect(focusedRow) {
        onCollapsed(focusedRow > 0)
        list.animateScrollToItem(focusedRow + if (focusedRow > 0) offset else 0)
    }

    // Debounce backdrop changes so fast scrolling doesn't load every image; after a
    // longer dwell, play the trailer (or the video itself from where you left off)
    // behind the hero text. Previews use a stream URL with no device/session, and
    // never report playback, so they don't touch watch progress on the server.
    var details by remember { mutableStateOf<Jellyfin.Details?>(null) }
    LaunchedEffect(hero) {
        onPreview(null)
        details = null
        delay(250); val h = hero ?: return@LaunchedEffect
        onBackdrop(jf.backdropUrl(h))
        // Ratings, genres, picture and sound for the hero's ratings line.
        details = withContext(Dispatchers.IO) { runCatching { jf.details(h) }.getOrNull() }
    }
    // Preview only while a card in the rows has focus (not from the top bar, where
    // the rows would hide with nothing left on screen to come back to).
    var rowsFocused by remember { mutableStateOf(false) }
    LaunchedEffect(hero, rowsFocused) {
        onPreview(null)
        val h = hero ?: return@LaunchedEffect
        if (!rowsFocused || !prefs.previews) return@LaunchedEffect
        delay(3000)
        onPreview(withContext(Dispatchers.IO) { runCatching { jf.previewSource(h) }.getOrNull() })
    }
    // Leaving for another tab: come back with focus on the tab bar, so start from the top row.
    DisposableEffect(Unit) { onDispose { onPreview(null); cache.focusedRow = 0 } }

    // Hero text fades back while the preview plays (Google TV keeps only the title).
    val textAlpha by androidx.compose.animation.core.animateFloatAsState(if (previewPlaying) 0.0f else 1f, tween(700), label = "heroText")
    val heroH by androidx.compose.animation.core.animateDpAsState(if (collapsed) 300.dp else G.listTop - G.heroTop, tween(260), label = "heroH")
    // Back while a preview plays: stop it and bring the rows back.
    androidx.activity.compose.BackHandler(enabled = previewPlaying) { onPreview(null) }
    // Theater: how far the focused row has to move to sit at the bottom of the screen.
    var screenH by remember { mutableIntStateOf(0) }
    var listTop by remember { mutableIntStateOf(0) }
    val bottomGap = with(androidx.compose.ui.platform.LocalDensity.current) { 36.dp.toPx() }
    val focusedIndex = focusedRow + offset
    val theaterShift by remember(focusedIndex) { derivedStateOf {
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusedIndex }
        if (info == null || screenH == 0) 0f else (screenH - listTop - info.offset - info.size - bottomGap).coerceAtLeast(0f)
    } }
    val shift by androidx.compose.animation.core.animateFloatAsState(if (previewPlaying) theaterShift else 0f, tween(550), label = "theater")
    Column(Modifier.fillMaxSize().onGloballyPositioned { screenH = it.size.height }
        // Up from the first row while the top bar is hidden: end the preview first,
        // which brings the bar back.
        .onPreviewKeyEvent { e ->
            if (previewPlaying && focusedRow == 0 && e.key == Key.DirectionUp) { if (e.type == KeyEventType.KeyDown) onPreview(null); true } else false
        }) {
        HeroText(prefs, jf, hero, details, textAlpha, Modifier.padding(start = G.keyline, top = if (collapsed) 64.dp else G.heroTop - G.barTop - G.barH).height(heroH))
        // Rows move only by our own "focused row to the top" scroll. Compose's TV default
        // (keep the focused item at a pivot) also scrolled the list on every Left/Right
        // and fought it: the whole screen jumped a little. Inside a row the default stays.
        val rowSpec = LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
        LazyColumn(Modifier.fillMaxSize()
            .onGloballyPositioned { listTop = it.positionInParent().y.toInt() }
            .onFocusChanged { rowsFocused = it.hasFocus }
            .graphicsLayer { translationY = shift }, state = list, contentPadding = PaddingValues(top = 8.dp, bottom = 600.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (!jf.signedIn) item {
                val a by androidx.compose.animation.core.animateFloatAsState(if (previewPlaying) 0f else 1f, tween(350), label = "rowA")
                Box(Modifier.graphicsLayer { alpha = a }) { ConnectJellyfinCard(onOpenSettings) }
            }
            rows.forEachIndexed { idx, r ->
                item(key = r.id) { CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                    val a by androidx.compose.animation.core.animateFloatAsState(if (previewPlaying && idx != focusedRow) 0f else 1f, tween(350), label = "rowA")
                    val rowMod = Modifier.graphicsLayer { alpha = a }.onFocusChanged { if (it.hasFocus) focusedRow = idx }
                    val first = if (idx == 0) firstReq else null
                    when (r) {
                        is HomeRow.Media -> MediaRow(r.title, r.items, jf, rowMod, first, resetKey, onFocus = { hero = it },
                            onHold = { item -> JellyfinPopup.details(item.id) }) { item ->
                            // Series, collections...: nothing to play, so their page from your server, in a pop-up.
                            if (item.type in JellyfinPopup.BROWSE_TYPES) JellyfinPopup.details(item.id)
                            else PlayerActivity.start(ctx, item.id, item.positionTicks)
                        }
                        is HomeRow.Libraries -> LibraryRow(r.libs, jf, prefs, rowMod, first, resetKey) { hero = null; onPreview(null) }
                        is HomeRow.AppChannel -> ChannelRow(r.title, r.programs, r.showApp, rowMod, first, resetKey, onFocus = { hero = null; onPreview(null) }) {
                            TvChannels.open(ctx, it)
                        }
                        is HomeRow.Music -> Column(rowMod) {
                            RowTitle(r.title)
                            val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
                            LaunchedEffect(resetKey) { if (resetKey != 0L) rowState.scrollToItem(0) }
                            LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.cardGap)) {
                                item(key = "browse") {
                                    YtmBrowseTile(if (first != null) Modifier.focusRequester(first) else Modifier, onFocus = { hero = null; onPreview(null) }) {
                                        online.ghostnode.tvlauncher.MusicBrowseActivity.start(ctx)
                                    }
                                }
                                if (online.ghostnode.tvlauncher.MusicSession.current != null) item(key = "nowplaying") {
                                    YtmNowPlayingTile(onFocus = { hero = null; onPreview(null) })
                                }
                                items(r.items, key = { "m:" + (it.videoId ?: it.browseId) }) { v ->
                                    MusicCard(v, onFocus = { hero = null; onPreview(null); onBackdrop(online.ghostnode.tvlauncher.YtMusic.big(v.thumb, 640)) }) {
                                        if (v.playable) { online.ghostnode.tvlauncher.MusicSession.play(ctx, v); online.ghostnode.tvlauncher.MusicPlayerActivity.start(ctx) }
                                        else online.ghostnode.tvlauncher.MusicBrowseActivity.start(ctx, page = v.browseId)
                                    }
                                }
                            }
                        }
                        is HomeRow.YouTube -> Column(rowMod) {
                            RowTitle(r.title)
                            val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
                            LaunchedEffect(resetKey) { if (resetKey != 0L) rowState.scrollToItem(0) }
                            LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.cardGap)) {
                                item(key = "browse") {
                                    YtBrowseTile(if (first != null) Modifier.focusRequester(first) else Modifier, onFocus = { hero = null; onPreview(null) }) {
                                        online.ghostnode.tvlauncher.YouTubeBrowseActivity.start(ctx)
                                    }
                                }
                                items(r.videos, key = { it.optString("id") }) { v ->
                                    YtCard(v, onFocus = { hero = null; onPreview(null); onBackdrop(ytBackdrop(v)) }) {
                                        PlayerActivity.startYouTube(ctx, v.optString("id"))
                                    }
                                }
                            }
                        }
                        HomeRow.AppsRow_ -> Box(rowMod) {
                            AppsRow(prefs, apps, first, resetKey, onFocusApp = { hero = null; onPreview(null) }, onAppsChanged = onAppsChanged)
                        }
                    }
                } }
            }
        }
        }
    }
}

/** For the Home list: never scroll by itself to show the focused item. */
@OptIn(ExperimentalFoundationApi::class)
private object NoAutoScroll : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

@Composable
private fun HeroText(prefs: Prefs, jf: Jellyfin, item: Jellyfin.Item?, details: Jellyfin.Details?, bodyAlpha: Float, modifier: Modifier) {
    AnimatedContent(item, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, modifier = modifier, label = "hero") { i ->
        Column(Modifier.widthIn(max = 1100.dp)) {
            if (i == null) {
                Text(prefs.welcomeBrand, style = Type.heroSub.copy(fontSize = 28.sp, color = TextMid,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                Spacer(Modifier.height(16.dp))
                Text(prefs.welcomeTitle, style = Type.heroTitle.copy(fontSize = 76.sp, lineHeight = 91.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(18.dp))
                Text(prefs.welcomeSub, style = Type.heroSub.copy(fontSize = 32.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                // Google TV: the title's logo, else the title in text.
                TitleLogo(jf.logoUrl(i), i.title, Type.heroTitle.copy(fontSize = 72.sp, lineHeight = 84.sp), height = 130.dp, maxWidth = 620.dp, maxLines = 1)
                Column(Modifier.graphicsLayer { alpha = bodyAlpha }) {
                    if (i.type == "Episode") {
                        Spacer(Modifier.height(14.dp))
                        Text(i.subtitle, style = Type.heroSub.copy(fontSize = 28.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (i.overview != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(i.overview, style = Type.body.copy(fontSize = 22.sp, lineHeight = 30.sp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 900.dp))
                    }
                    Spacer(Modifier.height(14.dp))
                    MetaLine(details, i)
                }
            }
        }
    }
}

@Composable
private fun LibraryRow(all: List<Jellyfin.Library>, jf: Jellyfin, prefs: Prefs, modifier: Modifier, first: FocusRequester?, resetKey: Long, onFocus: () -> Unit) {
    val ctx = LocalContext.current
    // Hidden just now: gone before the row is loaded again.
    val libs = remember(all, UiState.version) { all.filter { !prefs.libraryHidden(it) } }
    var menuFor by remember { mutableStateOf<Jellyfin.Library?>(null) }
    // The one beside a hidden one gets the focus.
    var next by remember { mutableStateOf<String?>(null) }
    val nextReq = remember { FocusRequester() }
    LaunchedEffect(next) { if (next != null) { delay(120); runCatching { nextReq.requestFocus() }; next = null } }
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(resetKey) { if (resetKey != 0L) rowState.scrollToItem(0) }
    Column(modifier) {
        RowTitle("My media")
        LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.cardGap)) {
            items(libs, key = { it.id }) { l ->
                val shape = RoundedCornerShape(18.dp)
                Box(Modifier.size(G.cardW, G.cardH).then(if (first != null && l == libs.first()) Modifier.focusRequester(first) else Modifier)
                    .then(if (l.id == next) Modifier.focusRequester(nextReq) else Modifier)
                    .focusGlow(shape, 1.1f, edge = true) { if (it) onFocus() }.background(Surface2)
                    .onHoldOk { menuFor = l }
                    .clickable(interactionSource = null, indication = null) {
                        // The library's page on your server.
                        JellyfinPopup.library(l.id, l.type)
                    }) {
                    AsyncImage(model = ImageRequest.Builder(ctx).data(jf.libraryImageUrl(l)).size(400, 225).crossfade(200).build(),
                        contentDescription = l.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    // The server's library pictures have the name in them already: ours only when there's no picture.
                    if (l.primaryTag == null) Text(l.name, style = Type.label.copy(fontSize = 24.sp), modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(14.dp))
                }
            }
        }
    }
    menuFor?.let { l ->
        HoldMenu(l.name, picture = {
            AsyncImage(model = jf.libraryImageUrl(l), contentDescription = l.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }, onDone = { menuFor = null }) { first ->
            MenuPill("Open", Modifier.focusRequester(first)) { menuFor = null; JellyfinPopup.library(l.id, l.type) }
            MenuPill("Hide", Modifier) {
                val i = libs.indexOf(l)
                next = (libs.getOrNull(i + 1) ?: libs.getOrNull(i - 1))?.id
                prefs.hideLibrary(l, true); menuFor = null; UiState.bump()
                if (libs.size == 1) JellyfinLive.refresh("My media is empty")   // the row goes too
                online.ghostnode.tvlauncher.core.Notify.toast("${l.name} is hidden. Settings › My media shows it again.")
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
private fun MediaRow(title: String, items: List<Jellyfin.Item>, jf: Jellyfin, modifier: Modifier, first: FocusRequester?, resetKey: Long,
                     onFocus: (Jellyfin.Item) -> Unit, onHold: (Jellyfin.Item) -> Unit = {}, onClick: (Jellyfin.Item) -> Unit) {
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    // A row at its start stays there when something new comes first (it would keep the old first card at the edge).
    val firstId = items.firstOrNull()?.id
    val atStart = remember(firstId) { androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { rowState.firstVisibleItemIndex == 0 } }
    LaunchedEffect(firstId) { if (atStart) rowState.scrollToItem(0) }
    LaunchedEffect(resetKey) { if (resetKey != 0L) rowState.scrollToItem(0) }
    Column(modifier) {
        RowTitle(title)
        // Vertical padding leaves room for the focus zoom so nothing gets clipped.
        LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.cardGap)) {
            items(items, key = { it.id }) { item ->
                MediaCard(item, jf, (if (first != null && item === items.first()) Modifier.focusRequester(first) else Modifier)
                    // The remote's info button: the title's page, like holding OK.
                    .onKeyEvent { e -> (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_INFO).also { if (it && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) onHold(item) } }
                    .onHoldOk { onHold(item) }, onFocus, onClick)
            }
        }
    }
}

/** A row from another app (its preview channel, or Watch Next): its own pictures, opened in that app. */
@Composable
private fun ChannelRow(title: String, programs: List<TvChannels.Program>, showApp: Boolean, modifier: Modifier, first: FocusRequester?, resetKey: Long,
                       onFocus: () -> Unit, onClick: (TvChannels.Program) -> Unit) {
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(resetKey) { if (resetKey != 0L) rowState.scrollToItem(0) }
    Column(modifier) {
        RowTitle(title)
        LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = G.keyline, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(G.cardGap)) {
            items(programs, key = { it.pkg + "/" + it.id }) { p ->
                ChannelCard(p, showApp, if (first != null && p === programs.first()) Modifier.focusRequester(first) else Modifier, onFocus, onClick)
            }
        }
    }
}

@Composable
private fun ChannelCard(p: TvChannels.Program, showApp: Boolean, modifier: Modifier, onFocus: () -> Unit, onClick: (TvChannels.Program) -> Unit) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(18.dp)
    // Same height as the other cards; the width follows the app's picture (posters are narrow).
    val w = (G.cardH.value * p.ratio.coerceIn(0.6f, 1.8f)).dp
    val appName = remember(p.pkg, showApp) { if (!showApp) null else runCatching {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(p.pkg, 0)).toString() }.getOrNull() }
    Box(Modifier.size(w, G.cardH).then(modifier)
        .focusGlow(shape, 1.1f, edge = true) { if (it) onFocus() }
        .background(Surface2)
        .clickable(interactionSource = null, indication = null) { onClick(p) }) {
        if (p.poster != null) AsyncImage(
            model = ImageRequest.Builder(ctx).data(p.poster).size(480, 270).crossfade(200).build(),
            contentDescription = p.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(start = 14.dp, end = 14.dp, top = 26.dp, bottom = 12.dp)) {
            if (appName != null) Text(appName, style = Type.small.copy(color = TextMid, fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.title, style = Type.small.copy(color = TextHi), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.sub != null) Text(p.sub, style = Type.small.copy(color = TextMid, fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.progress > 0f) {
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(p.progress).background(Color(0xFFE53935)))
                }
            }
        }
    }
}

@Composable
private fun MediaCard(item: Jellyfin.Item, jf: Jellyfin, modifier: Modifier, onFocus: (Jellyfin.Item) -> Unit, onClick: (Jellyfin.Item) -> Unit) {
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.size(G.cardW, G.cardH).then(modifier)
        .focusGlow(shape, 1.1f, edge = true) { focused = it; if (it) onFocus(item) }
        .background(Surface2)
        .clickable(interactionSource = null, indication = null) { onClick(item) }) {
        AsyncImage(
            model = ImageRequest.Builder(ctx).data(jf.cardUrl(item)).size(400, 225).crossfade(200).build(),
            contentDescription = item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        // Preview: after a short dwell, cycle Jellyfin trickplay frames (pre-made
        // thumbnail sprite sheets, so no video decode is needed for the preview).
        // Off with "Video previews": the card stays a still picture.
        val previews = remember(UiState.version) { Prefs(ctx).previews }
        if (previews && focused && item.trickplay != null) TrickplayPreview(item, jf)
        if (item.progress > 0f) {
            Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 24.dp, vertical = 18.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x66FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(item.progress).background(Color(0xFFE53935)))
            }
        }
        // Card title: the title's logo when the server has one, else text. Not on
        // thumb art, which already has the title printed on it.
        if (LocalUi.current.cardTitles && !jf.cardShowsTitle(item)) Box(Modifier.align(Alignment.TopStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent))).padding(10.dp)) {
            TitleLogo(jf.logoUrl(item, 300), item.title, Type.small.copy(color = TextHi), height = 44.dp, maxWidth = 190.dp, maxLines = 1)
        }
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
private fun AppsRow(prefs: Prefs, apps: List<AppEntry>, first: FocusRequester?, resetKey: Long, onFocusApp: (AppEntry) -> Unit, onAppsChanged: () -> Unit) {
    val ctx = LocalContext.current
    var menuFor by remember { mutableStateOf<AppEntry?>(null) }
    var moving by remember { mutableStateOf<String?>(null) }
    val order = remember(apps) { mutableStateListOf<AppEntry>().apply { addAll(apps) } }
    val reqs = remember { HashMap<String, FocusRequester>() }
    fun req(pkg: String) = reqs.getOrPut(pkg) { FocusRequester() }
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    var refocus by remember { mutableLongStateOf(0L) }
    LaunchedEffect(resetKey) { if (resetKey != 0L) rowState.scrollToItem(0) }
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
                        Box(Modifier.size(G.appSize).focusRequester(req(a.pkg))
                            .then(if (first != null && a.pkg == order.firstOrNull()?.pkg) Modifier.focusRequester(first) else Modifier).focusGlow(CircleShape, 1.1f, edge = true) { if (it) onFocusApp(a) }
                            .background(Surface1)
                            .then(if (isMoving) Modifier.border(4.dp, Color.White, CircleShape) else Modifier)
                            .onHoldOk { if (moving == null) menuFor = a }
                            .combinedClickable(interactionSource = null, indication = null,
                                onLongClick = { if (moving == null) menuFor = a },
                                onClick = { if (moving == null) online.ghostnode.tvlauncher.PanePlay.openApp(ctx, a.launch) }),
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
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusGlow(shape, edge = true)
                    .background(Surface1)
                    .onHoldOk { menuFor = a }
                    .clickable(interactionSource = null, indication = null, onClick = { online.ghostnode.tvlauncher.PanePlay.openApp(ctx, a.launch) }),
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
    HoldMenu(a.label, picture = {
        if (a.banner != null) Image(a.banner, a.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Image(a.icon, a.label, modifier = Modifier.size(140.dp).clip(CircleShape))
    }, onDone) { first ->
        val pinned = a.pkg in prefs.pinned
        var firstUsed = false
        @Composable fun opt(label: String, run: () -> Unit) {
            val m = if (!firstUsed) { firstUsed = true; Modifier.focusRequester(first) } else Modifier
            MenuPill(label, m) { run() }
        }
        if (onMove != null) opt("Move") { onDone(); onMove() }
        opt("Open") { onDone(); online.ghostnode.tvlauncher.PanePlay.openApp(ctx, a.launch) }
        if (onMove == null) opt(if (pinned) "Remove from Your apps front" else "Add to front of Your apps") {
            prefs.pinned = if (pinned) prefs.pinned - a.pkg else listOf(a.pkg) + prefs.pinned; onDone()
        }
        opt("View in Play Store") {
            onDone()
            online.ghostnode.tvlauncher.core.Open.start(android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("market://details?id=${a.pkg}")), ctx)
        }
        opt("Hide") { prefs.hidden = prefs.hidden + a.pkg; onDone() }
        // Removing the app goes through the system's own confirmation. Built-in apps can't
        // be removed; for one that was updated, only its updates can.
        val flags = remember(a.pkg) { runCatching { ctx.packageManager.getApplicationInfo(a.pkg, 0).flags }.getOrDefault(0) }
        val system = flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
        val updated = flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        if (!system || updated) opt(if (system) "Uninstall updates" else "Uninstall") {
            onDone()
            online.ghostnode.tvlauncher.core.Open.start(android.content.Intent(android.content.Intent.ACTION_DELETE,
                android.net.Uri.parse("package:${a.pkg}")), ctx)
        }
        opt("App info") {
            onDone()
            online.ghostnode.tvlauncher.core.Open.start(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                // Its own page only: Back comes here, not to a Settings page left open earlier.
                android.net.Uri.parse("package:${a.pkg}")).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK), ctx)
        }
    }
}

/** A hold-OK menu: the picture and name on the left, the choices ([MenuPill]s; the first takes the requester) on the right. */
@Composable
private fun HoldMenu(name: String, picture: @Composable () -> Unit, onDone: () -> Unit, choices: @Composable (FocusRequester) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
    // A dialog is its own window and gets the TV's density back: re-apply the 1920 grid.
    val grid = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onDone,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides grid) {
        Box(Modifier.fillMaxSize().background(Color(0xFF0E0E0E)).ignoreHeldOk()) {
            Column(Modifier.padding(start = 252.dp, top = 248.dp).width(392.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(392.dp, 220.dp).clip(RoundedCornerShape(20.dp)).background(Surface1), contentAlignment = Alignment.Center) {
                    picture()
                }
                Spacer(Modifier.height(26.dp))
                Text(name, style = Type.label.copy(fontSize = 26.sp, color = TextMid))
            }
            Column(Modifier.padding(start = 1112.dp, top = 246.dp).width(536.dp), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                choices(first)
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
/**
 * Home preview video. One ExoPlayer per preview, released (blocking, decoder
 * freed) whenever the preview ends or Home is left: the G10's video chip has
 * reset itself (watchdog,V1DSP) when the player opened right after a preview.
 */
@Composable
private fun HeroVideo(source: Jellyfin.Preview?, onPlaying: (Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    var active by remember { mutableStateOf<Jellyfin.Preview?>(null) }
    val jf = remember { Jellyfin(Prefs(ctx)) }
    fun releaseNow() {
        val p = player ?: return
        player = null; visible = false; onPlaying(false)
        runCatching { p.pause(); p.clearVideoSurface(); p.stop(); p.release() }
        PreviewGate.releasedAt = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("GhostPreview", "released")
        active?.session?.let { s -> Thread { runCatching { jf.stopPreview(s) } }.start() }
        active = null
    }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        // ON_PAUSE runs before the next activity (the player) is created, so the
        // decoder is gone before the player asks for one.
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) releaseNow()
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); releaseNow() }
    }
    LaunchedEffect(source) {
        releaseNow()
        if (source == null) return@LaunchedEffect
        // Give the chip a moment between decoder sessions.
        val since = android.os.SystemClock.elapsedRealtime() - PreviewGate.releasedAt
        if (since < 1500) delay(1500 - since)
        android.util.Log.i("GhostPreview", "start at ${source.startMs}ms light=${source.session != null}")
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(mapOf("Authorization" to jf.authHeader()))
        player = androidx.media3.exoplayer.ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(ctx, http)))
            .build().apply {
            volume = 0f
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onRenderedFirstFrame() { visible = true; onPlaying(true); android.util.Log.i("GhostPreview", "first frame") }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) { android.util.Log.w("GhostPreview", "error ${error.errorCodeName}") }
            })
            setMediaItem(androidx.media3.common.MediaItem.fromUri(source.url), source.startMs)
            prepare(); play()
        }
        active = source
    }
    val p = player
    if (p != null) key(p) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c -> (android.view.LayoutInflater.from(c).inflate(online.ghostnode.tvlauncher.R.layout.hero_player, null)
                as androidx.media3.ui.PlayerView).apply { this.player = p } },
            onRelease = { v -> v.player = null },
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (visible) 1f else 0f },
        )
    }
}

/** When the last Home preview released its decoder (elapsedRealtime). */
object PreviewGate { @Volatile var releasedAt = 0L }
