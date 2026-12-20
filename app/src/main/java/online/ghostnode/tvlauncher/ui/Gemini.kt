package online.ghostnode.tvlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.Jellyfin
import online.ghostnode.tvlauncher.Prefs
import online.ghostnode.tvlauncher.SystemActions

/**
 * Gemini tab, laid out like Google TV's: a "Search or ask Gemini" box, a left
 * column (Ask / Learn / Briefs / Create) and a grid of suggestion cards. Google's
 * suggestions come from its own recommendations; Ghost TV writes them from what's
 * on your Jellyfin server. Questions go to the TV's Google search/Gemini app.
 */
private enum class GemCat(val label: String, val icon: ImageVector) {
    Ask("Ask", Icons.Rounded.ChatBubbleOutline), Learn("Learn", Icons.Rounded.School),
    Briefs("Briefs", Icons.Rounded.Article), Create("Create", Icons.Rounded.Brush)
}

private class Suggestion(val label: String, val question: String, val image: String?)

private fun suggestions(cat: GemCat, items: List<Jellyfin.Item>, jf: Jellyfin): List<Suggestion> {
    val titles = items.distinctBy { it.title }.take(9)
    if (titles.isEmpty()) return when (cat) {
        GemCat.Ask -> listOf("What should I watch tonight?", "Best new sci-fi series", "Funny movies for a family night")
        GemCat.Learn -> listOf("How do black holes form?", "History of the Olympic Games", "Why is the sky blue?")
        GemCat.Briefs -> listOf("Today's top headlines", "Weather this weekend", "Sports scores from last night")
        GemCat.Create -> listOf("Plan a movie marathon", "Write a short bedtime story", "Ideas for a game night")
    }.map { Suggestion(cat.label, it, null) }
    return titles.mapIndexed { n, i ->
        val t = i.title
        val q = when (cat) {
            GemCat.Ask -> listOf("Who's in the cast of $t?", "Is $t worth watching?", "Shows and movies like $t")[n % 3]
            GemCat.Learn -> listOf("Where was $t filmed?", "Behind the scenes of $t", "Is $t based on a true story?")[n % 3]
            GemCat.Briefs -> if (i.type == "Episode" && i.season != null) "Recap $t season ${i.season} so far"
                else listOf("Quick summary of $t, no spoilers", "What critics said about $t", "Fun facts about $t")[n % 3]
            GemCat.Create -> listOf("Plan a $t watch party", "Write a trivia quiz about $t", "Snack ideas for watching $t")[n % 3]
        }
        Suggestion(if (cat == GemCat.Ask) t else cat.label, q, jf.backdropUrl(i, 640))
    }
}

@Composable
fun GeminiTab(prefs: Prefs, jf: Jellyfin) {
    val ctx = LocalContext.current
    val accent = LocalAccent.current
    var cat by remember { mutableStateOf(GemCat.Ask) }
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<Jellyfin.Item>>(emptyList()) }
    LaunchedEffect(jf.signedIn) {
        if (jf.signedIn) items = withContext(Dispatchers.IO) { runCatching { (jf.resume() + jf.recentlyAdded() + jf.nextUp()) }.getOrDefault(emptyList()) }
    }
    val cards = remember(cat, items) { suggestions(cat, items, jf) }

    Column(Modifier.fillMaxSize().padding(start = 116.dp, end = 116.dp, top = 48.dp)) {
        // Search box + mic
        Row(verticalAlignment = Alignment.CenterVertically) {
            var focused by remember { mutableStateOf(false) }
            Row(Modifier.weight(1f).height(88.dp).focusGlow(RoundedCornerShape(50), 1.02f) { focused = it }
                .background(if (focused) Color(0x33FFFFFF) else Surface2).padding(horizontal = 32.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = accent, modifier = Modifier.size(40.dp))
                Spacer(Modifier.width(20.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search or ask Gemini", style = Type.tab.copy(color = TextMid, fontSize = 30.sp))
                    BasicTextField(query, { query = it }, singleLine = true, cursorBrush = SolidColor(accent),
                        textStyle = Type.tab.copy(color = TextHi, fontSize = 30.sp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { SystemActions.askGemini(ctx, query) }),
                        modifier = Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.width(24.dp))
            var micF by remember { mutableStateOf(false) }
            Box(Modifier.size(88.dp).focusGlow(CircleShape, 1.08f) { micF = it }.background(if (micF) Color.White else Surface2)
                .clickable { SystemActions.openGemini(ctx) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Mic, "Talk to Gemini", tint = if (micF) Color.Black else TextHi, modifier = Modifier.size(42.dp))
            }
        }
        Spacer(Modifier.height(40.dp))
        Row(Modifier.weight(1f)) {
            // Left column
            Column(Modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                GemCat.entries.forEach { c ->
                    var f by remember { mutableStateOf(false) }
                    val sel = c == cat
                    Row(Modifier.fillMaxWidth().height(72.dp).focusGlow(RoundedCornerShape(50), 1.03f) { f = it; if (it) cat = c }
                        .background(when { f -> Color.White; sel -> Color(0x40FFFFFF); else -> Color.Transparent })
                        .clickable { cat = c; if (c == GemCat.Ask) SystemActions.openGemini(ctx) }.padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(c.icon, null, tint = if (f) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(c.label, style = Type.tab.copy(color = if (f) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi, fontSize = 28.sp))
                    }
                }
            }
            Spacer(Modifier.width(40.dp))
            // Suggestion cards, 3 columns
            LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                items(cards, key = { it.question }) { s ->
                    val shape = RoundedCornerShape(24.dp)
                    Box(Modifier.fillMaxWidth().height(220.dp).focusGlow(shape, 1.05f).background(Color(0xFF1E2329))
                        .clickable { SystemActions.askGemini(ctx, s.question) }) {
                        if (s.image != null) AsyncImage(ImageRequest.Builder(ctx).data(s.image).size(640, 360).crossfade(200).build(), null,
                            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x33000000), Color(0xE6000000)))))
                        Column(Modifier.align(Alignment.BottomStart).padding(24.dp)) {
                            Text(s.label, style = Type.small.copy(fontSize = 20.sp, color = TextMid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Text(s.question, style = Type.label.copy(fontSize = 28.sp, lineHeight = 34.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Text("Gemini can make mistakes, so double-check it. Questions open in the TV's Google app.",
            style = Type.small.copy(fontSize = 18.sp, color = TextLo), modifier = Modifier.padding(bottom = 24.dp, start = 300.dp))
    }
}
