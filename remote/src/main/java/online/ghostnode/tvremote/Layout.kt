package online.ghostnode.tvremote

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONArray
import kotlin.math.roundToInt

/** One button of the remote. */
class Key(val id: String, val label: String, val icon: ImageVector)

/** Every button there is; which ones show, and where, is [RemoteLayout]. */
val keys: List<Key> = listOf(
    Key("power", "Power", Icons.Rounded.PowerSettingsNew), Key("panel", "Quick panel", Icons.Rounded.Tune),
    Key("keyboard", "Keyboard", Icons.Rounded.Keyboard), Key("clip", "Clipboard", Icons.Rounded.ContentPaste),
    Key("input", "Input", Icons.AutoMirrored.Rounded.Input), Key("voice", "Voice", Icons.Rounded.Mic),
    Key("tv", "TV", Icons.Rounded.LiveTv), Key("123", "123", Icons.Rounded.Dialpad),
    Key("back", "Back", Icons.AutoMirrored.Rounded.ArrowBack), Key("home", "Home", Icons.Rounded.Home),
    Key("menu", "Menu", Icons.Rounded.Menu), Key("info", "Info", Icons.Rounded.Info),
    Key("voldown", "Volume down", Icons.AutoMirrored.Rounded.VolumeDown), Key("mute", "Mute", Icons.AutoMirrored.Rounded.VolumeOff),
    Key("volup", "Volume up", Icons.AutoMirrored.Rounded.VolumeUp),
    Key("chdown", "Channel down", Icons.Rounded.KeyboardArrowDown), Key("guide", "Guide", Icons.Rounded.GridView),
    Key("chup", "Channel up", Icons.Rounded.KeyboardArrowUp),
    Key("settings", "TV settings", Icons.Rounded.Settings), Key("playpause", "Play / pause", Icons.Rounded.PlayArrow),
    Key("rew", "Rewind", Icons.Rounded.FastRewind), Key("ff", "Fast forward", Icons.Rounded.FastForward),
)
val keyById = keys.associateBy { it.id }

/** The wide parts, each on a line of its own. */
val blocks = mapOf("#media" to "Now playing", "#pad" to "Arrows and OK", "#apps" to "TV apps")

/** What's on the remote: lines of up to [MAX] buttons ("app:<package>" opens an app), or one wide part. */
object RemoteLayout {
    const val MAX = 5
    private val standard = listOf(listOf("#media"), listOf("power", "panel", "keyboard", "clip"), listOf("input", "voice", "tv", "123"), listOf("#pad"),
        listOf("back", "home", "menu", "info"), listOf("voldown", "mute", "volup"), listOf("#apps"), listOf("chdown", "guide", "chup"))
    private lateinit var app: Context
    private val p by lazy { app.getSharedPreferences("layout", Context.MODE_PRIVATE) }
    var rows by mutableStateOf(standard); private set

    fun init(ctx: Context) {
        app = ctx.applicationContext
        p.getString("rows", null)?.let { s -> runCatching {
            val a = JSONArray(s)
            clean((0 until a.length()).map { r -> a.getJSONArray(r).let { l -> (0 until l.length()).map { l.getString(it) } } })
        }.getOrNull()?.let { rows = it } }
    }

    /** Known things only, each once, wide parts alone, no empty lines. */
    private fun clean(r: List<List<String>>): List<List<String>> {
        val seen = HashSet<String>()
        return r.map { l -> l.filter { (it in keyById || it in blocks || it.startsWith("app:")) && seen.add(it) } }.filter { it.isNotEmpty() }
    }

    fun set(r: List<List<String>>) {
        rows = clean(r)
        p.edit().putString("rows", JSONArray(rows.map { JSONArray(it) }).toString()).apply()
    }
    fun reset() { rows = standard; p.edit().clear().apply() }

    operator fun contains(id: String) = rows.any { id in it }
    fun remove(id: String) = set(rows.map { it - id })
    /** On the last line of buttons when there's room, else a new line at the end. */
    fun add(id: String) {
        val last = rows.lastOrNull()
        set(if (id !in blocks && last != null && last.size < 4 && last[0] !in blocks) rows.dropLast(1) + listOf(last + id) else rows + listOf(listOf(id)))
    }
    fun move(id: String, to: Spot) {
        val target = rows.toMutableList()
        if (to.at < 0) target.add(to.row.coerceIn(0, target.size), listOf(MOVED))
        else target[to.row] = (target[to.row] - id).toMutableList().also { it.add(to.at.coerceIn(0, it.size), MOVED) }
        set(target.map { l -> l.filter { it != id }.map { if (it == MOVED) id else it } })
    }
    private const val MOVED = "*"
}

/** Where a dragged part would land: place [at] in line [row], or (at = -1) a new line before [row]. */
data class Spot(val row: Int, val at: Int, val from: Offset, val to: Offset)

/** The remote laid out for moving: hold and drag, x to take off, tap below to put back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditPage(onClose: () -> Unit) {
    BackHandler { onClose() }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val rows = RemoteLayout.rows
    val spots = remember { HashMap<String, LayoutCoordinates>() }   // each part, and "row:<n>"
    var content by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var held by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var view by remember { mutableIntStateOf(0) }

    fun place(k: String): Rect? {
        val c = content?.takeIf { it.isAttached } ?: return null
        return spots[k]?.takeIf { it.isAttached }?.let { c.localBoundingBoxOf(it, clipBounds = false) }
    }
    fun target(): Spot? {
        val id = held ?: return null
        val now = RemoteLayout.rows
        val at = now.indices.map { place("row:$it") ?: return null }
        if (id !in blocks) now.forEachIndexed { r, l ->
            val b = at[r]; val inset = b.height * 0.12f
            if (l[0] !in blocks && finger.y in (b.top + inset)..(b.bottom - inset)) {
                val others = l - id
                if (others.size >= RemoteLayout.MAX) return null
                val places = others.mapNotNull { place(it) }
                val i = places.count { it.center.x < finger.x }
                val x = when { places.isEmpty() -> b.center.x; i == 0 -> places[0].left - 6f; i == places.size -> places.last().right + 6f; else -> (places[i - 1].right + places[i].left) / 2 }
                return Spot(r, i, Offset(x, b.top), Offset(x, b.bottom))
            }
        }
        val r = at.count { it.center.y < finger.y }
        val y = when { at.isEmpty() -> 0f; r == 0 -> at[0].top - 8f; r == at.size -> at.last().bottom + 8f; else -> (at[r - 1].bottom + at[r].top) / 2 }
        return Spot(r, -1, Offset(0f, y), Offset((content?.size?.width ?: 0).toFloat(), y))
    }
    // Near the top or bottom edge while dragging: scroll along.
    LaunchedEffect(held) {
        val edge = with(density) { 90.dp.toPx() }
        while (held != null) {
            val y = finger.y - scroll.value
            val by = if (y < edge) -14f else if (y > view - edge) 14f else 0f
            if (by != 0f) finger += Offset(0f, scroll.scrollBy(by))
            delay(16)
        }
    }
    val spot = if (held != null) target() else null
    val mark = MaterialTheme.colorScheme.primary

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Move buttons", style = MaterialTheme.typography.titleLarge)
                Text("Hold one and drag it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton({ RemoteLayout.reset() }) { Text("Reset") }
            Button(onClose) { Text("Done") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { view = it.size.height }.verticalScroll(scroll)
            .onGloballyPositioned { content = it }
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { at ->
                        finger = at
                        held = RemoteLayout.rows.flatten().firstOrNull { place(it)?.contains(at) == true }
                        if (held != null) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDrag = { c, by -> c.consume(); finger += by },
                    onDragEnd = { target()?.let { t -> held?.let { RemoteLayout.move(it, t) } }; held = null },
                    onDragCancel = { held = null })
            }
            .drawWithContent {
                drawContent()
                spot?.let { drawLine(mark, it.from, it.to, 4.dp.toPx(), StrokeCap.Round) }
            }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                rows.forEachIndexed { r, line ->
                    Row(Modifier.fillMaxWidth().onGloballyPositioned { spots["row:$r"] = it }, horizontalArrangement = Arrangement.SpaceEvenly) {
                        line.forEach { id -> key(id) {
                            Tile(id, dim = held == id, Modifier.onGloballyPositioned { spots[id] = it }, onRemove = { RemoteLayout.remove(id) })
                        } }
                    }
                }
                val off = keys.map { it.id }.filter { it !in RemoteLayout } + blocks.keys.filter { it !in RemoteLayout }
                if (off.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    Text("Tap to put on the remote", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        off.forEach { id -> AssistChip({ RemoteLayout.add(id) }, { Text(blocks[id] ?: keyById[id]!!.label) }, leadingIcon = { Icon(keyById[id]?.icon ?: Icons.Rounded.Add, null, Modifier.size(18.dp)) }) }
                    }
                }
                Text("To make a button for a TV app: hold the app in the TV apps list.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(40.dp))
            }
            held?.takeIf { it !in blocks }?.let { id ->
                val half = with(density) { 32.dp.toPx() }
                Box(Modifier.offset { IntOffset((finger.x - half).roundToInt(), (finger.y - half * 1.6f).roundToInt()) }.size(64.dp).clip(Look.buttonShape).background(mark), contentAlignment = Alignment.Center) { Face(id, MaterialTheme.colorScheme.onPrimary) }
            }
        }
    }
}

@Composable
private fun Tile(id: String, dim: Boolean, m: Modifier, onRemove: () -> Unit) {
    val x: @Composable BoxScope.() -> Unit = {
        Box(Modifier.align(Alignment.TopEnd).size(28.dp).clip(CircleShape).clickable(onClickLabel = "Remove", onClick = onRemove).padding(3.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Close, "Remove", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.background)
        }
    }
    val fade = if (dim) 0.3f else 1f
    if (id in blocks) Box(m.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, end = 6.dp).height(64.dp).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f * fade), RoundedCornerShape(16.dp)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.DragHandle, null); Spacer(Modifier.width(12.dp)); Text(blocks[id]!!)
        }
        x()
    } else Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(Modifier.padding(top = 6.dp, end = 6.dp).size(54.dp).clip(Look.buttonShape).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = fade)), contentAlignment = Alignment.Center) { Face(id, onButton()) }
            x()
        }
        Text(labelOf(id), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 76.dp))
    }
}
