package online.ghostnode.tvlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.PlayerActivity
import online.ghostnode.tvlauncher.YouTubePlugin
import org.json.JSONArray
import org.json.JSONObject

/** The plugin's rows ({title, items, more}) as a list. */
fun ytRows(r: JSONObject): List<JSONObject> {
    val a = r.optJSONArray("rows") ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

fun ytItems(row: JSONObject): List<JSONObject> {
    val a = row.optJSONArray("items") ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
}

private fun dur(ms: Long): String {
    val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** A big still for the Home backdrop (720p; every HD video has one). */
fun ytBackdrop(v: JSONObject) = "https://i.ytimg.com/vi/${v.optString("id")}/hq720.jpg"

/** One YouTube video: 16:9 picture (a Short: a tall 9:16 one), title and channel over it, length and watched bar. */
@Composable
fun YtCard(v: JSONObject, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(18.dp)
    val short = v.optBoolean("shorts")
    Box((if (short) Modifier.size(172.dp, 306.dp) else Modifier.size(306.dp, 172.dp)).then(modifier)
        .focusGlow(shape, 1.1f, edge = true) { if (it) onFocus() }
        .background(Surface2)
        .clickable(interactionSource = null, indication = null, onClick = onClick)) {
        // A Short's own tall still (oar2), else the card's picture cropped to fit.
        val thumb = if (short) "https://i.ytimg.com/vi/${v.optString("id")}/oar2.jpg"
            else v.optString("thumb").ifBlank { "https://i.ytimg.com/vi/${v.optString("id")}/hqdefault.jpg" }
        AsyncImage(model = ImageRequest.Builder(ctx).data(thumb).size(if (short) 270 else 480, if (short) 480 else 270).crossfade(200).build(),
            contentDescription = v.optString("title"), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        val badge = when { v.optBoolean("live") -> "LIVE"; v.optLong("durationMs") > 0 -> dur(v.optLong("durationMs")); else -> v.optString("badge") }
        if (badge.isNotBlank()) Text(badge, style = Type.small.copy(fontSize = 14.sp, color = Color.White),
            modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(4.dp))
                .background(if (badge == "LIVE") Color(0xFFCC0000) else Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 1.dp))
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000)))).padding(start = 14.dp, end = 14.dp, top = 26.dp, bottom = 12.dp)) {
            Text(v.optString("title"), style = Type.small.copy(color = TextHi), maxLines = 2, overflow = TextOverflow.Ellipsis)
            v.optString("author").takeIf { it.isNotBlank() && it != "null" }?.let {
                Text(it, style = Type.small.copy(color = TextMid, fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val pct = v.optInt("percentWatched")
            if (pct in 1..100) {
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(pct / 100f).background(Color(0xFFE53935)))
                }
            }
        }
    }
}

/** First card of Home's YouTube row: opens the full YouTube browser. */
@Composable
fun YtBrowseTile(modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.size(306.dp, 172.dp).then(modifier)
        .focusGlow(shape, 1.1f, edge = true) { if (it) onFocus() }
        .background(Brush.linearGradient(listOf(Color(0xFF3A0B0B), Color(0xFF16181D))))
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(64.dp, 46.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFFF0000)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text("Browse YouTube", style = Type.small.copy(color = TextHi, fontSize = 20.sp))
            Text("Subscriptions · Trending · Search", style = Type.small.copy(color = TextMid, fontSize = 14.sp))
        }
    }
}

private enum class YtTab(val label: String, val kind: String) {
    Home("Home", "home"), Subs("Subscriptions", "subscriptions"), Trending("Trending", "trending"),
    Shorts("Shorts", "shorts"), History("History", "history"), Search("Search", "search")
}

/** Full-screen YouTube: Home, Subscriptions, Trending, History, Search; rows load more at their end. */
@Composable
fun YouTubeBrowseScreen(startTab: String?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(YtTab.entries.firstOrNull { it.kind == startTab } ?: YtTab.Home) }
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var searched by remember { mutableStateOf("") }
    var backdrop by remember { mutableStateOf<String?>(null) }
    val tabFocus = remember { YtTab.entries.associateWith { FocusRequester() } }
    val searchFocus = remember { FocusRequester() }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(Unit) { delay(120); runCatching { tabFocus.getValue(tab).requestFocus() } }

    fun load(kind: String, q: String = "") {
        rows = null; error = null
        // Only the newest tab's answer counts: an older, slower one must not land on this tab.
        job?.cancel()
        job = scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { YouTubePlugin.browse(ctx, kind, q) }.getOrElse { JSONObject().put("error", it.message) } }
            val err = r.optString("error").takeIf { it.isNotBlank() }
            val got = if (err != null) emptyList() else ytRows(r).filter { ytItems(it).isNotEmpty() }
            rows = got
            error = when {
                err == null && got.isEmpty() -> if (kind == "search") "Nothing found" else "Nothing here yet"
                err == null -> null
                err.contains("method", true) || err.contains("NoSuchMethod") -> "Update the YouTube plugin (Settings › YouTube) to browse"
                kind != "home" && kind != "search" && !r.optBoolean("signedIn", false) -> "Sign in to YouTube (Settings › YouTube) to see this"
                else -> "Couldn't load: $err"
            }
        }
    }
    LaunchedEffect(tab, searched) {
        if (tab == YtTab.Search) { if (searched.isNotBlank()) load("search", searched) else { rows = emptyList(); error = null } }
        else load(tab.kind)
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        if (backdrop != null) AsyncImage(model = ImageRequest.Builder(ctx).data(backdrop).size(1280, 720).build(), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), alpha = 0.35f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Bg.copy(alpha = 0.6f), 0.5f to Bg.copy(alpha = 0.85f), 1f to Bg)))
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(start = 116.dp, top = 40.dp, end = 116.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp, 38.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFFF0000)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(14.dp))
                Text("YouTube", style = Type.rowTitle.copy(fontSize = 30.sp, color = TextHi))
                Spacer(Modifier.width(40.dp))
                YtTab.entries.forEach { t ->
                    var f by remember { mutableStateOf(false) }
                    val sel = t == tab
                    Text(t.label, style = Type.body.copy(fontSize = 22.sp, color = if (f || sel) Color.Black else TextHi),
                        modifier = Modifier.padding(end = 10.dp).focusRequester(tabFocus.getValue(t))
                            .onFocusChanged { f = it.isFocused; if (it.isFocused && t != YtTab.Search) tab = t }
                            .clip(RoundedCornerShape(50)).background(if (f) LocalAccent.current else if (sel) Color(0xCCFFFFFF) else Color.Transparent)
                            .clickable(interactionSource = null, indication = null) {
                                tab = t; if (t == YtTab.Search) runCatching { searchFocus.requestFocus() }
                            }.padding(horizontal = 22.dp, vertical = 10.dp))
                }
            }
            if (tab == YtTab.Search) {
                var f by remember { mutableStateOf(false) }
                Row(Modifier.padding(start = 116.dp, top = 24.dp).width(820.dp).clip(RoundedCornerShape(14.dp))
                    .background(Color(0x22FFFFFF)).border(2.dp, if (f) LocalAccent.current else Color.Transparent, RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = TextMid, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(query, { query = it }, singleLine = true, textStyle = Type.body.copy(fontSize = 24.sp, color = TextHi),
                        cursorBrush = SolidColor(LocalAccent.current),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { searched = query.trim() }, onDone = { searched = query.trim() }),
                        modifier = Modifier.weight(1f).focusRequester(searchFocus).onFocusChanged { f = it.isFocused },
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search YouTube — OK to type", style = Type.body.copy(fontSize = 24.sp, color = TextLo)); inner() } })
                }
            }
            // Read once: the list below is built later, when rows may already be cleared for the next tab.
            val shown = rows
            when {
                shown == null -> Text("Loading…", style = Type.body.copy(color = TextMid), modifier = Modifier.padding(start = 116.dp, top = 40.dp))
                error != null -> Text(error ?: "", style = Type.body.copy(color = TextMid, fontSize = 22.sp), modifier = Modifier.padding(start = 116.dp, top = 40.dp))
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 300.dp)) {
                    itemsIndexed(shown, key = { i, r -> "$i:${r.optString("title")}:${tab.kind}:$searched" }) { _, row ->
                        YtRow(row, allShorts = tab == YtTab.Shorts, onFocusVideo = { backdrop = ytBackdrop(it) }) { v, list ->
                            // A Short opens the Shorts player with the row's Shorts to swipe through (the feed follows).
                            if (v.optBoolean("shorts") || tab == YtTab.Shorts) {
                                val ss = list.filter { it.optBoolean("shorts") || tab == YtTab.Shorts }.map { JSONObject(it.toString()).put("shorts", true) }
                                PlayerActivity.startShorts(ctx, ss, ss.indexOfFirst { it.optString("id") == v.optString("id") }.coerceAtLeast(0))
                            } else PlayerActivity.startYouTube(ctx, v.optString("id"))
                        }
                    }
                }
            }
        }
    }
    androidx.activity.compose.BackHandler { onBack() }
}

/** A row of videos; at its end, "More" loads the next page of the same row. */
@Composable
private fun YtRow(row: JSONObject, allShorts: Boolean = false, onFocusVideo: (JSONObject) -> Unit, onPlay: (JSONObject, List<JSONObject>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember(row) { mutableStateOf(ytItems(row)) }
    var more by remember(row) { mutableStateOf(row.optString("more").takeIf { it.isNotBlank() }) }
    var loading by remember { mutableStateOf(false) }
    Column {
        val title = row.optString("title")
        if (title.isNotBlank()) Text(title, style = Type.rowTitle.copy(fontSize = 24.sp, color = TextHi), modifier = Modifier.padding(start = 116.dp, top = 18.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 116.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            itemsIndexed(items, key = { i, v -> "$i:${v.optString("id")}" }) { _, v ->
                YtCard(if (allShorts) v.put("shorts", true) else v, onFocus = { onFocusVideo(v) }) { onPlay(v, items) }
            }
            more?.let { key ->
                item(key = "more") {
                    val shape = RoundedCornerShape(18.dp)
                    Box(Modifier.size(172.dp, 172.dp).focusGlow(shape, 1.1f, edge = true) { focused ->
                        // Reaching the end loads the next page by itself.
                        if (focused && !loading) { loading = true; scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { YouTubePlugin.browse(ctx, "more", key) }.getOrNull() }
                            val next = r?.let { ytRows(it).firstOrNull() }
                            if (next != null) { items = items + ytItems(next); more = next.optString("more").takeIf { it.isNotBlank() } } else more = null
                            loading = false
                        } }
                    }.background(Surface2), contentAlignment = Alignment.Center) {
                        Text(if (loading) "Loading…" else "More", style = Type.small.copy(color = TextHi))
                    }
                }
            }
        }
    }
}
