package online.ghostnode.tvlauncher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import online.ghostnode.tvlauncher.Jellyfin

/**
 * The title as the server's logo image (Google TV shows the show's logo), or as
 * text when the server has no logo or it fails to load.
 */
@Composable
fun TitleLogo(url: String?, title: String, style: TextStyle, height: Dp, maxWidth: Dp, maxLines: Int = 2, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var failed by remember(url) { mutableStateOf(url == null) }
    if (failed || url == null) {
        Text(title, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier)
    } else {
        AsyncImage(model = ImageRequest.Builder(ctx).data(url).size(700, 300).build(), contentDescription = title,
            contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, onError = { failed = true },
            modifier = modifier.height(height).widthIn(max = maxWidth))
    }
}

private val metaText = TextStyle(color = Color(0xFFE8EAED), fontSize = 24.sp, fontWeight = FontWeight.Medium)

/**
 * Google TV's ratings line, from what the Jellyfin server knows: critic score
 * (Rotten Tomatoes' tomato, fresh at 60+), community rating, age rating, genres,
 * year, length, picture and sound.
 */
@Composable
fun MetaLine(d: Jellyfin.Details?, item: Jellyfin.Item?, modifier: Modifier = Modifier, size: Float = 1f) {
    val st = metaText.copy(fontSize = metaText.fontSize * size)
    val icon = (30 * size).dp
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val gap = (18 * size).dp
        var first = true
        @Composable fun sep() { if (!first) Text("  •  ", style = st.copy(color = Color(0x99FFFFFF))); first = false }
        val critic = d?.critic ?: item?.criticRating
        if (critic != null) {
            Tomato(critic >= 60, Modifier.size(icon)); Spacer(Modifier.width(8.dp)); Text("$critic%", style = st); Spacer(Modifier.width(gap))
        }
        val community = d?.community ?: item?.rating
        if (community != null) {
            Icon(Icons.Rounded.Star, null, tint = Color(0xFFF5C518), modifier = Modifier.size(icon)); Spacer(Modifier.width(6.dp))
            Text("%.1f".format(community), style = st); Spacer(Modifier.width(gap))
        }
        (d?.official ?: item?.officialRating)?.let { Badge(it, st); Spacer(Modifier.width(gap - 8.dp)) }
        val genres = (d?.genres ?: item?.genres).orEmpty().take(2)
        if (genres.isNotEmpty()) { sep(); Text(genres.joinToString(", "), style = st, maxLines = 1) }
        (d?.year ?: item?.year)?.let { sep(); Text("$it", style = st) }
        val ms = d?.runtimeMs ?: ((item?.runTimeTicks ?: 0) / 10_000)
        if (d?.status != null) { sep(); Text(if (d.status == "Ended") "Ended" else "Continuing", style = st) }
        else if (ms > 60_000) { sep(); Text(runtime(ms), style = st) }
        if (d != null) {
            val badges = listOfNotNull(d.video, d.hdr, d.audio)
            if (badges.isNotEmpty()) Spacer(Modifier.width(gap))
            badges.forEach { Badge(it, st.copy(fontSize = st.fontSize * 0.8f)); Spacer(Modifier.width(8.dp)) }
        }
    }
}

fun runtime(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} hr ${m % 60} min" else "$m min"
}

@Composable
private fun Badge(text: String, st: TextStyle) =
    Text(text, style = st, maxLines = 1, modifier = Modifier.border(2.dp, Color(0x99FFFFFF), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 1.dp))

/** Fresh tomato (red, green leaves) or rotten splat (green). Drawn, so nothing to download. */
@Composable
private fun Tomato(fresh: Boolean, modifier: Modifier) = Canvas(modifier) {
    val w = size.width; val h = size.height
    if (fresh) {
        drawCircle(Color(0xFFFA320A), radius = w * 0.42f, center = Offset(w / 2, h * 0.56f))
        val leaf = Color(0xFF00912D)
        drawOval(leaf, topLeft = Offset(w * 0.22f, h * 0.06f), size = Size(w * 0.30f, h * 0.20f))
        drawOval(leaf, topLeft = Offset(w * 0.48f, h * 0.06f), size = Size(w * 0.30f, h * 0.20f))
    } else {
        val c = Color(0xFF0AC855)
        val p = Path().apply {
            val cx = w / 2; val cy = h / 2
            for (k in 0 until 16) {
                val r = if (k % 2 == 0) w * 0.48f else w * 0.30f
                val a = Math.PI * 2 * k / 16
                val x = cx + (r * kotlin.math.cos(a)).toFloat(); val y = cy + (r * kotlin.math.sin(a)).toFloat()
                if (k == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        drawPath(p, c)
    }
}
