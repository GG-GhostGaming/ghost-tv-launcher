package online.ghostnode.tvremote

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The TV's apps, in Home's order. Tap opens one on the TV; hold makes it a button (or takes that off). */
@Composable
fun AppsCard() {
    val apps by TvLink.apps.collectAsState()
    var all by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Open on the TV", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (apps.isNotEmpty()) TextButton({ all = !all }) { Text(if (all) "Less" else "All apps") }
            }
            if (apps.isEmpty()) Text("The TV's apps show here once connected.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            else if (!all) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(apps, key = { it.pkg }) { AppTile(it, Modifier.width(120.dp)) }
            } else Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                apps.chunked(3).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        line.forEach { AppTile(it, Modifier.weight(1f)) }
                        repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(a: TvApp, m: Modifier) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    Column(m.combinedClickable(onLongClickLabel = "Add or remove its button", onLongClick = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val id = "app:${a.pkg}"
        if (id in RemoteLayout) { RemoteLayout.remove(id); Toast.makeText(ctx, "${a.name} button removed", Toast.LENGTH_SHORT).show() }
        else { RemoteLayout.add(id); Toast.makeText(ctx, "${a.name} is now a button at the bottom", Toast.LENGTH_SHORT).show() }
    }) { TvLink.launch(a.pkg) }, horizontalAlignment = Alignment.CenterHorizontally) {
        val pic = TvLink.icons[a.pkg]
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            if (pic != null) {
                val wide = pic.width > pic.height
                Image(pic.asImageBitmap(), null, if (wide) Modifier.fillMaxSize() else Modifier.size(46.dp), contentScale = if (wide) ContentScale.Crop else ContentScale.Fit)
            } else Text(a.name.take(1), style = MaterialTheme.typography.titleLarge)
        }
        Text(a.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    }
}
