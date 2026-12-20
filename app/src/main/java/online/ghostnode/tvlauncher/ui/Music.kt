package online.ghostnode.tvlauncher.ui

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.MusicPlayerActivity
import online.ghostnode.tvlauncher.MusicSession
import online.ghostnode.tvlauncher.YtMusic
import online.ghostnode.tvlauncher.YtMusic.Item

private val YtmRed = Color(0xFFFF0033)

private fun msTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** First card of Home's YouTube Music row: opens YouTube Music. */
@Composable
fun YtmBrowseTile(modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.size(230.dp, 230.dp).then(modifier)
        .focusGlow(shape, 1.1f, edge = true) { if (it) onFocus() }
        .background(Brush.linearGradient(listOf(Color(0xFF3A0714), Color(0xFF101014))))
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            YtmLogo(60)
            Spacer(Modifier.height(14.dp))
            Text("Browse YouTube Music", style = Type.small.copy(color = TextHi, fontSize = 19.sp), textAlign = TextAlign.Center)
            Text("Your music · Explore · Search", style = Type.small.copy(color = TextMid, fontSize = 14.sp))
        }
    }
}

/** On Home, after Browse: the song playing; OK opens its player (it carries on). */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun YtmNowPlayingTile(onFocus: () -> Unit = {}) {
    val ctx = LocalContext.current
    val cur = MusicSession.current ?: return
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.size(230.dp, 230.dp).focusGlow(shape, 1.1f, edge = true) { if (it) onFocus() }.background(Color(0xFF101014))
        .clickable(interactionSource = null, indication = null) { MusicPlayerActivity.start(ctx) }) {
        AsyncImage(model = ImageRequest.Builder(ctx).data(YtMusic.big(cur.thumb, 480) ?: "https://i.ytimg.com/vi/${cur.videoId}/hqdefault.jpg").size(480).build(),
            contentDescription = cur.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xE6000000))))
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (MusicSession.playing) Icons.Rounded.GraphicEq else Icons.Rounded.Pause, null, tint = YtmRed, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (MusicSession.playing) "Now playing" else "Paused", style = Type.small.copy(color = TextHi, fontSize = 14.sp))
            }
            Text(cur.title, style = Type.small.copy(color = TextHi, fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun YtmLogo(size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(YtmRed), contentAlignment = Alignment.Center) {
        Box(Modifier.size((size * 0.62f).dp).clip(CircleShape).border((size / 22f).coerceAtLeast(2f).dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size((size * 0.42f).dp))
        }
    }
}

/** A song, album, playlist or artist: square art (round for an artist), title and line under it. */
@Composable
fun MusicCard(v: Item, modifier: Modifier = Modifier, size: Int = 230, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val ctx = LocalContext.current
    if (v.kind == "mood") {
        val stripe = v.album.toLongOrNull()?.let { Color(it.toInt()) } ?: LocalAccent.current
        val shape = RoundedCornerShape(12.dp)
        Box(Modifier.size(260.dp, 76.dp).then(modifier).focusGlow(shape, 1.06f, edge = true) { if (it) onFocus() }.background(Surface2)
            .clickable(interactionSource = null, indication = null, onClick = onClick)) {
            Box(Modifier.width(8.dp).fillMaxHeight().background(stripe))
            Text(v.title, style = Type.label.copy(fontSize = 19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 24.dp, end = 12.dp))
        }
        return
    }
    val round = v.kind == "artist"
    val wide = v.kind == "video"
    val shape = if (round) CircleShape else RoundedCornerShape(12.dp)
    val w = if (wide) (size * 16 / 9) else size
    Column(modifier.width(w.dp)) {
        Box(Modifier.size(w.dp, size.dp).focusGlow(shape, 1.08f, edge = true) { if (it) onFocus() }.background(Surface2)
            .clickable(interactionSource = null, indication = null, onClick = onClick)) {
            AsyncImage(model = ImageRequest.Builder(ctx).data(YtMusic.big(v.thumb, 544) ?: v.videoId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" })
                .size(if (wide) 640 else 400, 400).crossfade(200).build(),
                contentDescription = v.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (v.durationMs > 0 && wide) Text(msTime(v.durationMs), style = Type.small.copy(fontSize = 13.sp, color = Color.White),
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 1.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(v.title, style = Type.label.copy(fontSize = 17.sp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = if (round) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth())
        val sub = v.subtitle.ifBlank { v.artist }
        if (sub.isNotBlank()) Text(sub, style = Type.small.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (round) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth())
    }
}

/** One row of a song list: number or art, title, artist · album, length. */
@Composable
private fun TrackRow(n: Int, v: Item, playingNow: Boolean, showArt: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    var f by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(modifier.fillMaxWidth().clip(shape).background(if (f) Palette.highlight else Color.Transparent)
        .onFocusChanged { f = it.isFocused }.clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (f) Palette.onHighlight else TextHi
        val fg2 = if (f) Palette.onHighlight.copy(alpha = 0.75f) else TextMid
        if (showArt) AsyncImage(model = ImageRequest.Builder(ctx).data(YtMusic.big(v.thumb, 120) ?: "https://i.ytimg.com/vi/${v.videoId}/default.jpg").size(120).build(),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)))
        else Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
            if (playingNow) Icon(Icons.Rounded.GraphicEq, null, tint = if (f) fg else YtmRed, modifier = Modifier.size(24.dp))
            else Text("$n", style = Type.label.copy(color = fg2, fontSize = 17.sp))
        }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(v.title, style = Type.label.copy(color = if (playingNow && !f) YtmRed else fg, fontSize = 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(v.artist, v.album).filter { it.isNotBlank() }.joinToString(" • ").ifBlank { v.subtitle }
            if (sub.isNotBlank()) Text(sub, style = Type.small.copy(color = fg2, fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (v.durationMs > 0) Text(msTime(v.durationMs), style = Type.small.copy(color = fg2, fontSize = 15.sp))
    }
}

private enum class MTab(val label: String, val key: String, val icon: ImageVector) {
    Home("Home", "home", Icons.Rounded.Home), Explore("Explore", "explore", Icons.Rounded.Explore),
    Library("Library", "library", Icons.Rounded.LibraryMusic), Search("Search", "search", Icons.Rounded.Search)
}

/** Where a card leads: a song plays (and the player opens); the rest open their page. */
@OptIn(UnstableApi::class)
private fun open(ctx: android.content.Context, v: Item, list: List<Item>?, playlistId: String?, push: (String, String?) -> Unit) {
    if (v.playable) {
        MusicSession.play(ctx, v, list, playlistId)
        MusicPlayerActivity.start(ctx)
    } else v.browseId?.let { push(it, v.params) }
}

/** YouTube Music: Home, Explore, Library, Search; albums, playlists, artists and moods as pages. */
@OptIn(UnstableApi::class)
@Composable
fun MusicBrowseScreen(startTab: String?, startPage: String?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { online.ghostnode.tvlauncher.Prefs(ctx) }
    var tab by remember { mutableStateOf(MTab.entries.firstOrNull { it.key == (startTab ?: prefs.ytmStart) } ?: MTab.Home) }
    val stack = remember { mutableStateListOf<Pair<String, String?>>().apply { startPage?.let { add(it to null) } } }
    val tabFocus = remember { MTab.entries.associateWith { FocusRequester() } }
    var backdrop by remember { mutableStateOf<String?>(null) }
    // Focus first lands on the first tab: only once the asked-for tab has focus does focus pick tabs.
    var tabsReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(150); if (stack.isEmpty()) runCatching { tabFocus.getValue(tab).requestFocus() }; delay(100); tabsReady = true }
    MusicSession.init(ctx)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (backdrop != null) AsyncImage(model = ImageRequest.Builder(ctx).data(backdrop).size(640).build(), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), alpha = 0.22f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.5f), 0.55f to Color.Black.copy(alpha = 0.9f), 1f to Color.Black)))
        if (stack.isNotEmpty()) {
            val (id, params) = stack.last()
            key(stack.size, id) {
                MusicPageView(id, params, onBackdrop = { backdrop = it }) { b, p -> stack.add(b to p) }
            }
        } else Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(start = 96.dp, top = 36.dp, end = 96.dp), verticalAlignment = Alignment.CenterVertically) {
                YtmLogo(42)
                Spacer(Modifier.width(14.dp))
                Text("Music", style = Type.rowTitle.copy(fontSize = 30.sp, color = TextHi, fontWeight = FontWeight.SemiBold))
                Spacer(Modifier.width(40.dp))
                MTab.entries.forEach { t ->
                    var f by remember { mutableStateOf(false) }
                    val sel = t == tab
                    Row(Modifier.padding(end = 10.dp).focusRequester(tabFocus.getValue(t))
                        .onFocusChanged { f = it.isFocused; if (it.isFocused && t != MTab.Search && tabsReady) tab = t }
                        .clip(RoundedCornerShape(50)).background(if (f) Palette.highlight else if (sel) Color(0x33FFFFFF) else Color.Transparent)
                        .clickable(interactionSource = null, indication = null) { tab = t }
                        .padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(t.icon, null, tint = if (f) Palette.onHighlight else TextHi, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(t.label, style = Type.body.copy(fontSize = 21.sp, color = if (f) Palette.onHighlight else TextHi))
                    }
                }
            }
            MusicTabContent(tab, onBackdrop = { backdrop = it }) { b, p -> stack.add(b to p) }
        }
        NowPlayingBar(Modifier.align(Alignment.TopEnd).padding(top = 26.dp, end = 60.dp))
    }
    androidx.activity.compose.BackHandler { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else onBack() }
}

@OptIn(UnstableApi::class)
@Composable
private fun MusicTabContent(tab: MTab, onBackdrop: (String?) -> Unit, push: (String, String?) -> Unit) {
    val ctx = LocalContext.current
    var shelves by remember(tab) { mutableStateOf<List<YtMusic.Shelf>?>(null) }
    var error by remember(tab) { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var searched by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<String?>(null) }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(tab, searched, filter) {
        shelves = null; error = null
        if (tab == MTab.Search && searched.isBlank()) { shelves = emptyList(); return@LaunchedEffect }
        val r = withContext(Dispatchers.IO) { runCatching {
            when (tab) {
                MTab.Home -> YtMusic.home(ctx)
                MTab.Explore -> YtMusic.explore() + runCatching { YtMusic.moods() }.getOrDefault(emptyList())
                MTab.Library -> YtMusic.library(ctx)
                MTab.Search -> YtMusic.search(searched, filter)
            }
        } }
        shelves = r.getOrNull().orEmpty()
        error = r.exceptionOrNull()?.let { "Couldn't load: ${it.message}" }
            ?: if (shelves.isNullOrEmpty()) when (tab) {
                MTab.Library -> "Sign in (Settings › YouTube Music) to see your playlists and liked songs"
                MTab.Search -> "Nothing found"
                else -> "Nothing here yet"
            } else null
    }
    Column {
        if (tab == MTab.Search) {
            var f by remember { mutableStateOf(false) }
            Row(Modifier.padding(start = 96.dp, top = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.width(760.dp).clip(RoundedCornerShape(14.dp)).background(Color(0x22FFFFFF))
                    .border(2.dp, if (f) LocalAccent.current else Color.Transparent, RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = TextMid, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(query, { query = it }, singleLine = true, textStyle = Type.body.copy(fontSize = 24.sp, color = TextHi),
                        cursorBrush = SolidColor(LocalAccent.current),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { searched = query.trim() }, onDone = { searched = query.trim() }),
                        modifier = Modifier.weight(1f).focusRequester(searchFocus).onFocusChanged { f = it.isFocused },
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text("Songs, albums, artists — OK to type", style = Type.body.copy(fontSize = 24.sp, color = TextLo)); inner() } })
                }
                Spacer(Modifier.width(20.dp))
                listOf(null to "All", "songs" to "Songs", "videos" to "Videos", "albums" to "Albums", "artists" to "Artists", "playlists" to "Playlists").forEach { (k, label) ->
                    var cf by remember { mutableStateOf(false) }
                    Text(label, style = Type.body.copy(fontSize = 18.sp, color = if (cf) Palette.onHighlight else TextHi),
                        modifier = Modifier.padding(end = 8.dp).onFocusChanged { cf = it.isFocused }.clip(RoundedCornerShape(50))
                            .background(if (cf) Palette.highlight else if (filter == k) Color(0x44FFFFFF) else Color(0x14FFFFFF))
                            .clickable(interactionSource = null, indication = null) { filter = k }.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            }
        }
        val shown = shelves
        when {
            shown == null -> Text("Loading…", style = Type.body.copy(color = TextMid, fontSize = 20.sp), modifier = Modifier.padding(start = 96.dp, top = 40.dp))
            error != null -> Text(error ?: "", style = Type.body.copy(color = TextMid, fontSize = 22.sp), modifier = Modifier.padding(start = 96.dp, top = 40.dp))
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp)) {
                itemsIndexed(shown, key = { i, s -> "$i:${s.title}:${tab.key}:$searched:$filter" }) { _, s ->
                    ShelfRow(s, onFocus = { onBackdrop(YtMusic.big(it.thumb, 640)) }) { v -> open(ctx, v, null, null, push) }
                }
            }
        }
    }
}

@Composable
private fun ShelfRow(s: YtMusic.Shelf, onFocus: (Item) -> Unit, onClick: (Item) -> Unit) {
    Column {
        if (s.title.isNotBlank()) Text(s.title, style = Type.rowTitle.copy(fontSize = 25.sp, color = TextHi, fontWeight = FontWeight.SemiBold),
            modifier = Modifier.padding(start = 96.dp, top = 22.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 96.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            itemsIndexed(s.items, key = { i, v -> "$i:${v.videoId ?: v.browseId}" }) { _, v ->
                MusicCard(v, size = if (v.kind == "mood") 76 else 210, onFocus = { onFocus(v) }) { onClick(v) }
            }
        }
    }
}

/** An album, playlist, artist or mood: header with art and Play / Shuffle, then its songs and shelves. */
@OptIn(UnstableApi::class)
@Composable
private fun MusicPageView(browseId: String, params: String?, onBackdrop: (String?) -> Unit, push: (String, String?) -> Unit) {
    val ctx = LocalContext.current
    var page by remember { mutableStateOf<YtMusic.Page?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(browseId) {
        val r = withContext(Dispatchers.IO) { runCatching { YtMusic.page(ctx, browseId, params) } }
        page = r.getOrNull(); error = r.exceptionOrNull()?.let { "Couldn't load: ${it.message}" }
        page?.thumb?.let { onBackdrop(YtMusic.big(it, 640)) }
        delay(120); runCatching { playFocus.requestFocus() }
    }
    val p = page
    if (p == null) { Text(error ?: "Loading…", style = Type.body.copy(color = TextMid, fontSize = 22.sp), modifier = Modifier.padding(start = 96.dp, top = 60.dp)); return }
    // The page's songs: its first list of playable songs; the rest stay shelves of cards.
    val songs = p.shelves.firstOrNull { s -> s.items.count { it.playable } >= (s.items.size * 0.6f) && s.items.isNotEmpty() && (browseId.startsWith("MPRE") || browseId.startsWith("VL") || browseId.startsWith("OLAK")) }
        ?: p.shelves.firstOrNull { s -> s.items.isNotEmpty() && s.items.all { it.playable } && s.items.none { it.kind == "video" } && s.title.contains("Song", true) }
    val others = p.shelves.filter { it !== songs }
    val isArtist = browseId.startsWith("UC")
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 120.dp, bottom = 120.dp)) {
        item {
            Row(Modifier.padding(horizontal = 96.dp), verticalAlignment = Alignment.CenterVertically) {
                if (p.thumb != null) AsyncImage(model = ImageRequest.Builder(ctx).data(YtMusic.big(p.thumb, 720)).size(720).crossfade(200).build(),
                    contentDescription = p.title, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(260.dp).clip(if (isArtist) CircleShape else RoundedCornerShape(14.dp)))
                Spacer(Modifier.width(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.title, style = Type.heroTitle.copy(fontSize = 44.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (p.subtitle.isNotBlank()) Text(p.subtitle, style = Type.body.copy(fontSize = 19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (p.description.isNotBlank()) Text(p.description, style = Type.body.copy(fontSize = 16.sp, color = TextLo), maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(20.dp))
                    val all = (songs ?: p.shelves.firstOrNull { s -> s.items.any { it.playable } })?.items.orEmpty()
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        PillButton(Icons.Rounded.PlayArrow, "Play", Modifier.focusRequester(playFocus)) {
                            if (all.isNotEmpty()) { MusicSession.playAll(ctx, all, false, p.playlistId); MusicPlayerActivity.start(ctx) } }
                        PillButton(Icons.Rounded.Shuffle, "Shuffle") {
                            if (all.isNotEmpty()) { MusicSession.playAll(ctx, all, true, p.playlistId); MusicPlayerActivity.start(ctx) } }
                        if (isArtist && all.isNotEmpty()) PillButton(Icons.Rounded.Radio, "Radio") {
                            MusicSession.play(ctx, all.first(), null, null); MusicPlayerActivity.start(ctx) }
                    }
                }
            }
        }
        if (songs != null) {
            if (songs.title.isNotBlank() && isArtist) item { Text(songs.title, style = Type.rowTitle.copy(fontSize = 25.sp, color = TextHi, fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 96.dp, top = 30.dp, bottom = 6.dp)) }
            item { Spacer(Modifier.height(20.dp)) }
            val distinctArt = songs.items.map { it.thumb }.distinct().size > 1
            itemsIndexed(songs.items, key = { i, v -> "s$i:${v.videoId}" }) { i, v ->
                TrackRow(i + 1, v, MusicSession.current?.videoId == v.videoId, distinctArt, Modifier.padding(horizontal = 80.dp)) {
                    open(ctx, v, songs.items, p.playlistId, push)
                }
            }
        }
        itemsIndexed(others, key = { i, s -> "o$i:${s.title}" }) { _, s ->
            ShelfRow(s, onFocus = { }) { v -> open(ctx, v, if (v.playable) s.items else null, null, push) }
        }
    }
}

@Composable
private fun PillButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Row(modifier.onFocusChanged { f = it.isFocused }.clip(RoundedCornerShape(50))
        .background(if (f) Palette.highlight else Color(0x26FFFFFF))
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 26.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (f) Palette.onHighlight else TextHi, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, style = Type.body.copy(fontSize = 20.sp, color = if (f) Palette.onHighlight else TextHi))
    }
}

/** The song playing, at the bottom of YouTube Music's screens; OK opens the player. */
@OptIn(UnstableApi::class)
@Composable
private fun NowPlayingBar(modifier: Modifier) {
    val ctx = LocalContext.current
    val cur = MusicSession.current ?: return
    var f by remember { mutableStateOf(false) }
    Row(modifier.width(440.dp).onFocusChanged { f = it.isFocused }
        .clip(RoundedCornerShape(16.dp)).background(if (f) Palette.highlight else Color(0xF01C1C20))
        .clickable(interactionSource = null, indication = null) { MusicPlayerActivity.start(ctx) }
        .padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(model = ImageRequest.Builder(ctx).data(YtMusic.big(cur.thumb, 120) ?: "https://i.ytimg.com/vi/${cur.videoId}/default.jpg").size(120).build(),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(54.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            val fg = if (f) Palette.onHighlight else TextHi
            Text(cur.title, style = Type.label.copy(fontSize = 18.sp, color = fg), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(cur.artist.ifBlank { cur.subtitle }, style = Type.small.copy(fontSize = 14.sp, color = fg.copy(alpha = 0.7f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(if (MusicSession.playing) Icons.Rounded.GraphicEq else Icons.Rounded.Pause, null,
            tint = if (f) Palette.onHighlight else YtmRed, modifier = Modifier.padding(horizontal = 14.dp).size(28.dp))
    }
}

// ---- The player ------------------------------------------------------------------------------

/**
 * Full screen: cover art on the left with the song, its progress and the controls; lyrics on the
 * right (timed lines follow the song). No lyrics (or lyrics off): plain black. Video on: the video
 * fills the screen and the controls show over it for a few seconds after a key.
 */
@OptIn(UnstableApi::class)
@Composable
fun MusicPlayerScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { online.ghostnode.tvlauncher.Prefs(ctx) }
    val cur = MusicSession.current
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var showQueue by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(prefs.ytmLyrics) }
    var controlsAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { while (true) {
        MusicSession.player?.let { pos = it.currentPosition; dur = it.duration.coerceAtLeast(0) }
        now = System.currentTimeMillis(); delay(200) } }
    LaunchedEffect(Unit) { delay(150); runCatching { playFocus.requestFocus() } }
    val video = MusicSession.video
    // Over a video the controls fade after 4 s of no keys (never while paused or the queue is open),
    // as in Ghost TV's player. They stay in place, just invisible, so focus stays on them.
    var osdHidden by remember { mutableStateOf(false) }
    LaunchedEffect(now) { if (video && MusicSession.playing && !showQueue && now - controlsAt >= 4000) osdHidden = true }
    LaunchedEffect(video, MusicSession.playing, showQueue) { if (!video || !MusicSession.playing || showQueue) osdHidden = false }
    val controlsVisible = !video || !osdHidden
    var seekFlash by remember { mutableStateOf<String?>(null) }
    var seekFlashAt by remember { mutableLongStateOf(0L) }
    fun flashSeek(ms: Long) { MusicSession.seekBy(ms); seekFlash = (if (ms > 0) "+" else "−") + "${kotlin.math.abs(ms) / 1000}s"; seekFlashAt = System.currentTimeMillis() }
    var swallowUp by remember { mutableStateOf<Key?>(null) }
    LaunchedEffect(controlsVisible) { if (controlsVisible) { delay(60); runCatching { playFocus.requestFocus() } } }

    Box(Modifier.fillMaxSize().background(Color.Black)
        .onPreviewKeyEvent { e ->
            // The key that acted while the controls were hidden: its release goes nowhere.
            if (e.type == KeyEventType.KeyUp) return@onPreviewKeyEvent if (swallowUp == e.key) { swallowUp = null; true } else false
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            controlsAt = System.currentTimeMillis()
            val first = e.nativeKeyEvent.repeatCount == 0
            when (e.key) {
                Key.MediaPlayPause -> { if (first) { MusicSession.toggle(); osdHidden = false }; return@onPreviewKeyEvent true }
                Key.MediaPlay -> { if (!MusicSession.playing) MusicSession.toggle(); return@onPreviewKeyEvent true }
                Key.MediaPause -> { if (MusicSession.playing) MusicSession.toggle(); osdHidden = false; return@onPreviewKeyEvent true }
                Key.MediaNext -> { if (first) MusicSession.skip(1); return@onPreviewKeyEvent true }
                Key.MediaPrevious -> { if (first) MusicSession.skip(-1); return@onPreviewKeyEvent true }
                Key.MediaFastForward -> { flashSeek(30_000); return@onPreviewKeyEvent true }
                Key.MediaRewind -> { flashSeek(-10_000); return@onPreviewKeyEvent true }
            }
            // Controls hidden over the video: the same keys as Ghost TV's player. Left / Right seek
            // (10 s back, 30 s on) and leave them hidden; OK plays / pauses and shows them; Up / Down show them.
            if (video && osdHidden) {
                swallowUp = e.key
                when (e.key) {
                    Key.DirectionLeft -> { flashSeek(-10_000); true }
                    Key.DirectionRight -> { flashSeek(30_000); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (first) { MusicSession.toggle(); osdHidden = false }; true }
                    Key.DirectionUp, Key.DirectionDown -> { osdHidden = false; true }
                    else -> { swallowUp = null; false }
                }
            } else false
        }) {
        // The video: with Up next open it moves aside and shrinks into the room the flyout
        // leaves (the view's scale and position, animated; the surface keeps its size), like Ghost TV's player.
        var pv by remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }
        val queueW = 720.dp
        val queueFrac = with(androidx.compose.ui.platform.LocalDensity.current) { queueW.toPx() } /
            ctx.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val room = remember { floatArrayOf(0f) }
        LaunchedEffect(pv, video && showQueue) {
            val v = pv ?: return@LaunchedEffect
            val from = room[0]; val to = if (video && showQueue) queueFrac else 0f
            androidx.compose.animation.core.Animatable(0f).animateTo(1f,
                androidx.compose.animation.core.tween(online.ghostnode.tvlauncher.Entrance.GLIDE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)) {
                room[0] = from + (to - from) * value
                fitRight(v, room[0])
            }
        }
        if (video) AndroidView(factory = { c -> androidx.media3.ui.PlayerView(c).apply {
            useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK)
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT; player = MusicSession.player }.also { pv = it } },
            update = { it.player = MusicSession.player; fitRight(it, room[0]) }, onRelease = { it.player = null; pv = null }, modifier = Modifier.fillMaxSize())

        if (cur == null) {
            Text("Nothing playing", style = Type.body.copy(fontSize = 24.sp), modifier = Modifier.align(Alignment.Center))
        } else if (!video) Row(Modifier.fillMaxSize().padding(start = 90.dp, end = 70.dp, top = 70.dp, bottom = 50.dp)) {
            Column(Modifier.weight(0.46f).fillMaxHeight(), horizontalAlignment = Alignment.Start) {
                // The art and the song's name, centred over the span of the controls row below them
                // (the controls stay as they are, along the bottom).
                val density = androidx.compose.ui.platform.LocalDensity.current
                var ctrlW by remember { mutableStateOf(0.dp) }
                val span = if (ctrlW > 0.dp) Modifier.width(ctrlW) else Modifier.fillMaxWidth()
                Box(span.weight(1f), contentAlignment = Alignment.Center) {
                    AsyncImage(model = ImageRequest.Builder(ctx).data(YtMusic.big(cur.thumb, 1080) ?: "https://i.ytimg.com/vi/${cur.videoId}/maxresdefault.jpg")
                        .size(1080).crossfade(300).build(), contentDescription = cur.title, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxHeight(0.92f).aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Color(0xFF111111)))
                }
                Spacer(Modifier.height(22.dp))
                Column(span, horizontalAlignment = Alignment.CenterHorizontally) { SongInfo(cur, pos, dur, center = true) }
                Spacer(Modifier.height(18.dp))
                Box(Modifier.onSizeChanged { ctrlW = with(density) { it.width.toDp() } }) {
                    Controls(playFocus, showLyrics, showQueue, onLyrics = { showLyrics = !showLyrics; prefs.ytmLyrics = showLyrics; if (showLyrics) MusicSession.reloadLyrics() },
                        onQueue = { showQueue = !showQueue })
                }
            }
            Spacer(Modifier.width(60.dp))
            // Right side: the lyrics, and the playlist / album / radio the song is in, behind a
            // "Lyrics | Up next" switch. No lyrics and nothing else queued: plain black (OLED).
            Box(Modifier.weight(0.54f).fillMaxHeight()) {
                val hasLyrics = showLyrics && (MusicSession.lyrics != null || MusicSession.lyricsState == "loading")
                val hasQueue = MusicSession.queue.size > 1
                // Lyrics off (or none): the queue when there is one, else plain black.
                val tab = when { showQueue && hasQueue -> "queue"; hasLyrics -> "lyrics"; hasQueue -> "queue"; else -> "" }
                if (hasLyrics || hasQueue) Column(Modifier.fillMaxSize()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (showLyrics) SideTab("Lyrics", tab == "lyrics", dim = !hasLyrics) { showQueue = false }
                        if (hasQueue) SideTab("Up next", tab == "queue") { showQueue = true }
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            "queue" -> QueuePanel(title = false) { }
                            "lyrics" -> LyricsPanel(pos)
                        }
                    }
                }
            }
        }
        // Over a video: the controls along the bottom, for a few seconds after a key.
        val controlsAlpha by androidx.compose.animation.core.animateFloatAsState(if (controlsVisible) 1f else 0f, label = "controls")
        if (video && cur != null) VideoOsd(cur, pos, dur, now, playFocus, showQueue, queueW, controlsAlpha,
            onLyrics = { MusicSession.showVideo(false); showLyrics = true; prefs.ytmLyrics = true }, onQueue = { showQueue = !showQueue },
            onSeek = { flashSeek(it) })
        // "+30s" / "−10s" in the middle, as in Ghost TV's player.
        seekFlash?.let { s ->
            LaunchedEffect(s, seekFlashAt) { delay(900); seekFlash = null }
            Text(s, style = TextStyle(color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Medium),
                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 32.dp, vertical = 16.dp))
        }
        AnimatedVisibility(video && showQueue, enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)) {
            Box(Modifier.fillMaxHeight().width(queueW).background(Color.Black).padding(30.dp)) { QueuePanel { showQueue = false } }
        }
        MusicSession.error?.let { Text(it, style = Type.body.copy(color = TextHi, fontSize = 18.sp),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xCC3A0B0B)).padding(horizontal = 18.dp, vertical = 10.dp)) }
        // SponsorBlock: a Skip button over the "non-music" part, when set to ask.
        if (prefs.ytmOfftopic == online.ghostnode.tvlauncher.SB_BUTTON && MusicSession.offtopic.any { pos in it.first until it.second })
            PillButton(Icons.Rounded.FastForward, "Skip non-music part", Modifier.align(Alignment.TopEnd).padding(30.dp)) { MusicSession.skipOfftopic() }
    }
    androidx.activity.compose.BackHandler { if (showQueue) showQueue = false else onBack() }
}

// ---- Over a video: the same on-screen controls as Ghost TV's player ----------------------------

private val osdText = TextStyle(color = Color.White, fontSize = 22.sp)

@OptIn(UnstableApi::class)
@Composable
private fun BoxScope.VideoOsd(cur: Item, pos: Long, dur: Long, now: Long, playFocus: FocusRequester, queueOpen: Boolean, queueW: androidx.compose.ui.unit.Dp,
                              alpha: Float, onLyrics: () -> Unit, onQueue: () -> Unit, onSeek: (Long) -> Unit) {
    val accent = LocalAccent.current
    val endPad = if (queueOpen) queueW else 0.dp
    // Header: song and artist on the left, the clock on the right; dark-to-clear scrim.
    Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(end = endPad).graphicsLayer { this.alpha = alpha }
        .background(Brush.verticalGradient(0f to Color(0xE6000000), 0.55f to Color(0x99000000), 1f to Color.Transparent))
        .padding(start = 40.dp, end = 40.dp, top = 28.dp, bottom = 90.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(cur.title, style = osdText.copy(fontSize = 34.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val by = listOf(cur.artist, cur.album).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { cur.subtitle }
            if (by.isNotBlank()) { Spacer(Modifier.height(8.dp)); Text(by, style = osdText.copy(fontSize = 24.sp, color = Color(0xCCFFFFFF)), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text(java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(now)), style = osdText.copy(color = Color(0xCCFFFFFF)))
    }
    // Bottom: time, seek bar, time left; then the buttons, play / pause in the middle of the transport.
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(end = endPad).graphicsLayer { this.alpha = alpha }
        .background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to Color(0xA6000000), 1f to Color(0xE6000000)))
        .padding(start = 40.dp, end = 40.dp, top = 140.dp, bottom = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(msTime(pos), style = osdText, modifier = Modifier.widthIn(min = 110.dp))
            Spacer(Modifier.width(14.dp))
            OsdSeekBar(pos, dur, Modifier.weight(1f), onSeek)
            Spacer(Modifier.width(14.dp))
            Text("-" + msTime((dur - pos).coerceAtLeast(0)), style = osdText, modifier = Modifier.widthIn(min = 110.dp), textAlign = TextAlign.End)
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsdButton(Icons.Rounded.SkipPrevious, "Previous song") { MusicSession.skip(-1) }
            OsdButton(Icons.Rounded.FastRewind, "Rewind") { onSeek(-10_000) }
            Box(Modifier.focusRequester(playFocus)) {
                OsdButton(if (MusicSession.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/pause", big = true) { MusicSession.toggle() }
            }
            OsdButton(Icons.Rounded.FastForward, "Fast forward") { onSeek(30_000) }
            OsdButton(Icons.Rounded.SkipNext, "Next song") { MusicSession.skip(1) }
            Spacer(Modifier.width(18.dp))
            val sp = MusicSession.speed.coerceAtLeast(0.25f)
            if (dur > 0) Text("Ends at " + java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(now + ((dur - pos) / sp).toLong())),
                style = osdText.copy(color = Color(0xB3FFFFFF)))
            Spacer(Modifier.weight(1f))
            OsdButton(if (MusicSession.liked == 1) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbUpOffAlt, "Like", tint = if (MusicSession.liked == 1) accent else Color.White) { MusicSession.like("like") }
            OsdButton(Icons.Rounded.Shuffle, "Shuffle", tint = if (MusicSession.shuffle) accent else Color.White) { MusicSession.toggleShuffle() }
            OsdButton(if (MusicSession.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat",
                tint = if (MusicSession.repeat != Player.REPEAT_MODE_OFF) accent else Color.White) { MusicSession.cycleRepeat() }
            OsdButton(Icons.Rounded.Lyrics, "Lyrics (song only)") { onLyrics() }
            @Suppress("DEPRECATION")
            OsdButton(Icons.Rounded.QueueMusic, "Up next", tint = if (queueOpen) accent else Color.White) { onQueue() }
            OsdButton(Icons.Rounded.Speed, "Speed", badge = if (MusicSession.speed == 1f) null else "${MusicSession.speed}×") { MusicSession.cycleSpeed() }
            OsdButton(Icons.Rounded.MusicNote, "Song only (no video)") { MusicSession.showVideo(false) }
        }
    }
}

@Composable
private fun OsdButton(icon: ImageVector, desc: String, big: Boolean = false, tint: Color = Color.White, badge: String? = null, onClick: () -> Unit) {
    val accent = LocalAccent.current
    var focused by remember { mutableStateOf(false) }
    val size = if (big) 84.dp else 68.dp
    Box(Modifier.padding(horizontal = 4.dp).size(size).clip(CircleShape).background(if (focused) accent else Color.Transparent)
        .onFocusChanged { focused = it.isFocused }.clickable(interactionSource = null, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = if (focused) Color.White else tint, modifier = Modifier.size(if (big) 56.dp else 38.dp)
            .then(if (badge != null) Modifier.offset(y = (-6).dp) else Modifier))
        if (badge != null) Text(badge, style = TextStyle(color = if (focused) Color.White else accent, fontSize = 13.sp, fontWeight = FontWeight.Bold),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
    }
}

@Composable
private fun OsdSeekBar(pos: Long, dur: Long, modifier: Modifier, onSeek: (Long) -> Unit) {
    val accent = LocalAccent.current
    var focused by remember { mutableStateOf(false) }
    val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    BoxWithConstraints(modifier.height(36.dp).onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) false
        else when (e.key) { Key.DirectionLeft -> { onSeek(-10_000); true }; Key.DirectionRight -> { onSeek(30_000); true }; else -> false }
    }.focusable(), contentAlignment = Alignment.CenterStart) {
        val h = if (focused) 10.dp else 6.dp
        Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(5.dp)).background(Color(0x66FFFFFF)))
        Box(Modifier.fillMaxWidth(frac).height(h).clip(RoundedCornerShape(5.dp)).background(accent))
        if (dur > 0) MusicSession.offtopic.forEach { (a, b) ->
            Box(Modifier.offset(x = maxWidth * (a.toFloat() / dur).coerceIn(0f, 1f)).width(maxWidth * ((b - a).toFloat() / dur).coerceIn(0f, 1f)).height(h).background(Color(0x99FFD600)))
        }
        Box(Modifier.offset(x = maxWidth * frac - (if (focused) 13.dp else 9.dp)).size(if (focused) 26.dp else 18.dp).clip(CircleShape)
            .background(if (focused) Color.White else accent))
    }
}

/** Scales and moves [v] so its whole frame fits the screen left of a flyout [right] (fraction of the width) wide. */
private fun fitRight(v: android.view.View, right: Float) {
    val w = v.width.toFloat(); val h = v.height.toFloat()
    if (w == 0f) return
    val sc = (1f - right).coerceIn(0.1f, 1f)
    v.pivotX = w / 2; v.pivotY = h / 2
    v.scaleX = sc; v.scaleY = sc
    v.translationX = w * (1f - right) / 2f - w / 2
    v.translationY = 0f
}

@Composable
private fun SongInfo(cur: Item, pos: Long, dur: Long, center: Boolean = false) {
    val align = if (center) TextAlign.Center else TextAlign.Start
    Text(cur.title, style = Type.heroTitle.copy(fontSize = 34.sp, lineHeight = 40.sp), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = align)
    val by = listOf(cur.artist, cur.album).filter { it.isNotBlank() }.joinToString(" • ").ifBlank { cur.subtitle }
    if (by.isNotBlank()) Text(by, style = Type.body.copy(fontSize = 21.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align)
    Spacer(Modifier.height(18.dp))
    // Progress: focus it and use Left / Right to seek.
    var f by remember { mutableStateOf(false) }
    val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    Column(Modifier.onFocusChanged { f = it.isFocused }.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) false
        else when (e.key) { Key.DirectionLeft -> { MusicSession.seekBy(-10_000); true }; Key.DirectionRight -> { MusicSession.seekBy(10_000); true }; else -> false }
    }.focusable()) {
        Box(Modifier.fillMaxWidth().height(if (f) 10.dp else 6.dp).clip(RoundedCornerShape(5.dp)).background(Color(0x40FFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(if (f) Palette.highlight else Color.White))
            MusicSession.offtopic.forEach { (a, b) -> if (dur > 0) Box(Modifier.fillMaxHeight().fillMaxWidth((b - a).toFloat() / dur)
                .offset(x = 0.dp).padding(start = 0.dp).background(Color(0x66FFD600))) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(msTime(pos), style = Type.small.copy(fontSize = 15.sp))
            Spacer(Modifier.weight(1f))
            Text(if (MusicSession.buffering) "Loading…" else msTime(dur), style = Type.small.copy(fontSize = 15.sp))
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Controls(playFocus: FocusRequester, lyricsOn: Boolean, queueOn: Boolean, onLyrics: () -> Unit, onQueue: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RoundButton(if (MusicSession.liked == 1) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbUpOffAlt, MusicSession.liked == 1) { MusicSession.like("like") }
        RoundButton(Icons.Rounded.SkipPrevious) { MusicSession.skip(-1) }
        RoundButton(if (MusicSession.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, big = true, modifier = Modifier.focusRequester(playFocus)) { MusicSession.toggle() }
        RoundButton(Icons.Rounded.SkipNext) { MusicSession.skip(1) }
        RoundButton(Icons.Rounded.Shuffle, MusicSession.shuffle) { MusicSession.toggleShuffle() }
        RoundButton(if (MusicSession.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, MusicSession.repeat != Player.REPEAT_MODE_OFF) { MusicSession.cycleRepeat() }
        Spacer(Modifier.width(8.dp))
        // Song / Video, as in YouTube Music.
        RoundButton(if (MusicSession.video) Icons.Rounded.Videocam else Icons.Rounded.MusicNote, MusicSession.video) { MusicSession.showVideo(!MusicSession.video) }
        RoundButton(Icons.Rounded.Lyrics, lyricsOn && !MusicSession.video) { onLyrics() }
        @Suppress("DEPRECATION")
        RoundButton(Icons.Rounded.QueueMusic, queueOn) { onQueue() }
        var sf by remember { mutableStateOf(false) }
        Text(if (MusicSession.speed == 1f) "1×" else "${MusicSession.speed}×", style = Type.label.copy(fontSize = 17.sp, color = if (sf) Palette.onHighlight else TextHi),
            modifier = Modifier.onFocusChanged { sf = it.isFocused }.clip(RoundedCornerShape(50)).background(if (sf) Palette.highlight else Color(0x1AFFFFFF))
                .clickable(interactionSource = null, indication = null) { MusicSession.cycleSpeed() }.padding(horizontal = 14.dp, vertical = 12.dp))
    }
}

/** "Lyrics" / "Up next" over the right side: OK (or just moving onto it) switches. */
@Composable
private fun SideTab(label: String, selected: Boolean, dim: Boolean = false, onPick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Text(label, style = Type.body.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
        color = when { f -> Palette.onHighlight; selected -> Color.Black; dim -> Color(0x55FFFFFF); else -> TextHi }),
        modifier = Modifier.onFocusChanged { f = it.isFocused; if (it.isFocused) onPick() }.clip(RoundedCornerShape(50))
            .background(when { f -> Palette.highlight; selected -> Color.White; else -> Color(0x1AFFFFFF) })
            .clickable(interactionSource = null, indication = null, onClick = onPick).padding(horizontal = 22.dp, vertical = 9.dp))
}

@Composable
private fun RoundButton(icon: ImageVector, active: Boolean = false, big: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val s = if (big) 74.dp else 54.dp
    Box(modifier.size(s).onFocusChanged { f = it.isFocused }.clip(CircleShape)
        .background(when { f -> Palette.highlight; big -> Color.White; else -> Color(0x1AFFFFFF) })
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = when { f -> Palette.onHighlight; big -> Color.Black; active -> YtmRed; else -> TextHi }, modifier = Modifier.size(if (big) 42.dp else 28.dp))
    }
}

/** Lyrics: timed lines follow the song (the line being sung bright and kept in the middle); plain ones scroll along. */
@OptIn(UnstableApi::class)
@Composable
private fun LyricsPanel(pos: Long) {
    val l = MusicSession.lyrics
    val state = rememberLazyListState()
    if (l == null) {
        if (MusicSession.lyricsState == "loading") Text("Finding lyrics…", style = Type.body.copy(color = Color(0x55FFFFFF), fontSize = 20.sp), modifier = Modifier.padding(top = 30.dp))
        return   // none: black
    }
    val cur = if (l.timed) l.lines.indexOfLast { it.first <= pos + 300 }.coerceAtLeast(0) else -1
    LaunchedEffect(cur, l) { if (l.timed && cur >= 0) runCatching { state.animateScrollToItem((cur - 3).coerceAtLeast(0)) } }
    val dur = MusicSession.player?.duration?.takeIf { it > 0 } ?: 0
    LaunchedEffect(if (l.timed) 0 else pos / 4000, l) {
        if (!l.timed && dur > 0) runCatching { state.animateScrollToItem(((pos.toFloat() / dur) * l.lines.size).toInt().coerceIn(0, l.lines.lastIndex)) } }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, contentPadding = PaddingValues(top = 40.dp, bottom = 300.dp), userScrollEnabled = false) {
            itemsIndexed(l.lines) { i, (_, line) ->
                val on = l.timed && i == cur
                val past = l.timed && i < cur
                Text(line.ifBlank { "♪" }, style = TextStyleFor(on, past, l.timed), modifier = Modifier.padding(vertical = if (l.timed) 10.dp else 4.dp))
            }
        }
        Text("Lyrics: ${l.source}", style = Type.small.copy(fontSize = 13.sp, color = Color(0x55FFFFFF)))
    }
}

@Composable
private fun TextStyleFor(on: Boolean, past: Boolean, timed: Boolean) = Type.heroTitle.copy(
    fontSize = if (timed) 34.sp else 26.sp, lineHeight = if (timed) 42.sp else 34.sp,
    fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
    color = when { !timed -> Color(0xCCFFFFFF); on -> Color.White; past -> Color(0x66FFFFFF); else -> Color(0x40FFFFFF) })

@OptIn(UnstableApi::class)
@Composable
private fun QueuePanel(title: Boolean = true, onClose: () -> Unit) {
    val state = rememberLazyListState()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { state.scrollToItem((MusicSession.index - 1).coerceAtLeast(0)); if (title) { delay(100); runCatching { first.requestFocus() } } }
    LaunchedEffect(MusicSession.index) { if (!title) runCatching { state.animateScrollToItem((MusicSession.index - 1).coerceAtLeast(0)) } }
    Column {
        if (title) Text("Up next", style = Type.rowTitle.copy(fontSize = 26.sp, color = TextHi, fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(bottom = 12.dp))
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 200.dp)) {
            itemsIndexed(MusicSession.queue, key = { i, v -> "$i:${v.videoId}" }) { i, v ->
                TrackRow(i + 1, v, i == MusicSession.index, true, if (i == MusicSession.index) Modifier.focusRequester(first) else Modifier) {
                    MusicSession.jumpTo(i); onClose()
                }
            }
        }
    }
}
