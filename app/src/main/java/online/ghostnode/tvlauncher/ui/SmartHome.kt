package online.ghostnode.tvlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.HomeAssistant
import online.ghostnode.tvlauncher.Prefs
import online.ghostnode.tvlauncher.SystemActions

@Composable
fun SmartHomeTab(prefs: Prefs, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val ha = remember { HomeAssistant(prefs) }
    val scope = rememberCoroutineScope()
    var entities by remember { mutableStateOf<List<HomeAssistant.Entity>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        val all = withContext(Dispatchers.IO) { ha.states() }
        val fav = prefs.haEntities
        entities = if (fav.isEmpty()) all else all.filter { it.id in fav }
        error = if (all.isEmpty()) "Couldn't reach Home Assistant at ${prefs.haUrl}" else null
    }
    LaunchedEffect(ha.configured) {
        if (!ha.configured) return@LaunchedEffect
        while (true) { refresh(); delay(15_000) } // keep tile states fresh while visible
    }

    LazyVerticalGrid(GridCells.Fixed(5), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 58.dp, end = 58.dp, top = 40.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        item { Tile(Icons.Rounded.Home, "Google Home", "Device controls panel", on = false) { SystemActions.openQuickPanel(ctx) } }
        if (!ha.configured) item { Tile(Icons.Rounded.AddLink, "Connect Home Assistant", "Settings → Smart home", on = false) { onOpenSettings() } }
        error?.let { e -> item { Tile(Icons.Rounded.ErrorOutline, "Offline", e, on = false) { scope.launch { refresh() } } } }
        items(entities ?: emptyList(), key = { it.id }) { e ->
            Tile(iconFor(e), e.name, e.state, on = e.isOn) {
                scope.launch {
                    withContext(Dispatchers.IO) { ha.press(e) }
                    delay(400); refresh()
                }
            }
        }
    }
}

private fun iconFor(e: HomeAssistant.Entity): ImageVector = when (e.domain) {
    "light" -> Icons.Rounded.Lightbulb
    "switch", "input_boolean" -> Icons.Rounded.ToggleOn
    "fan" -> Icons.Rounded.Air
    "cover" -> Icons.Rounded.Blinds
    "lock" -> Icons.Rounded.Lock
    "media_player" -> Icons.Rounded.Speaker
    "climate" -> Icons.Rounded.Thermostat
    "scene" -> Icons.Rounded.Palette
    "script", "button" -> Icons.Rounded.PlayCircle
    else -> Icons.Rounded.DeviceHub
}

@Composable
private fun Tile(icon: ImageVector, title: String, sub: String, on: Boolean, onClick: () -> Unit) {
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.height(150.dp).focusGlow(shape, 1.06f)
        .background(if (on) accent.copy(alpha = 0.85f) else Surface1)
        .clickable(interactionSource = null, indication = null, onClick = onClick).padding(18.dp)) {
        Icon(icon, null, tint = if (on) Color.Black else TextHi, modifier = Modifier.size(34.dp))
        Spacer(Modifier.weight(1f))
        Text(title, style = Type.label.copy(color = if (on) Color.Black else TextHi), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(sub, style = Type.small.copy(color = if (on) Color(0xCC000000) else TextMid), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
