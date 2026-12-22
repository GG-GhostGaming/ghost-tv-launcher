package online.ghostnode.tvremote

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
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

/** The big parts. */
val blocks = mapOf("#media" to "Now playing", "#pad" to "Arrows and OK", "#apps" to "TV apps")

/** One part of the remote on the grid: where, and how many squares wide and high. "gap:<n>" is a spacer. */
data class Cell(val id: String, val x: Int, val y: Int, val w: Int, val h: Int) {
    val r get() = x + w
    val b get() = y + h
    val gap get() = id.startsWith("gap:")
    val button get() = !gap && id !in blocks
    fun hits(o: Cell) = x < o.r && o.x < r && y < o.b && o.y < b
    fun sharesRows(o: Cell) = y < o.b && o.y < b
}

/** What's on the remote, on a grid [COLS] squares wide ("app:<package>" opens an app). */
object RemoteLayout {
    const val COLS = 24
    private val standard = listOf(listOf("#media"), listOf("power", "panel", "keyboard", "clip"), listOf("input", "voice", "tv", "123"), listOf("#pad"),
        listOf("back", "home", "menu", "info"), listOf("voldown", "mute", "volup"), listOf("#apps"), listOf("chdown", "guide", "chup"))
    private lateinit var app: Context
    private val p by lazy { app.getSharedPreferences("layout", Context.MODE_PRIVATE) }
    var cells by mutableStateOf(fromRows(standard)); private set

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val grid = p.getString("grid", null)?.let { s -> runCatching {
            val a = JSONArray(s)
            clean((0 until a.length()).map { a.getJSONArray(it) }.map { Cell(it.getString(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4)) })
        }.getOrNull() }
        // Before the grid it was lines of buttons: the same lines, on the grid.
        cells = grid ?: p.getString("rows", null)?.let { s -> runCatching {
            val a = JSONArray(s)
            clean(fromRows((0 until a.length()).map { r -> a.getJSONArray(r).let { l -> (0 until l.length()).map { l.getString(it) } } }))
        }.getOrNull() } ?: fromRows(standard)
    }

    private fun size(id: String) = when (id) { "#media" -> 24 to 14; "#pad" -> 16 to 16; "#apps" -> 24 to 11; else -> 4 to 5 }

    private fun fromRows(rows: List<List<String>>): List<Cell> {
        var y = 0
        return rows.filter { it.isNotEmpty() }.flatMap { l ->
            val (w, h) = size(l[0]); val at = y; y += h + 1
            if (l[0] in blocks) listOf(Cell(l[0], (COLS - w) / 2, at, w, h))
            else l.take(5).mapIndexed { i, id -> Cell(id, when (l.size) { 1 -> 10; 2 -> 6 + 8 * i; 3 -> 2 + 8 * i; 4 -> 1 + 6 * i; else -> 2 + 4 * i }, at, 4, 5) }
        }
    }

    /** The size a part can have. Now playing and the apps are as high as what's in them; the arrows stay round. */
    fun limit(c: Cell): Cell {
        val s = when {
            c.id == "#media" || c.id == "#apps" -> c.copy(w = c.w.coerceIn(14, COLS), h = size(c.id).second)
            c.id == "#pad" -> c.w.coerceIn(10, COLS).let { c.copy(w = it, h = it) }
            c.gap -> c.copy(w = c.w.coerceIn(1, COLS), h = c.h.coerceIn(1, 40))
            else -> c.copy(w = c.w.coerceIn(3, COLS), h = c.h.coerceIn(3, 16))
        }
        return s.copy(x = s.x.coerceIn(0, COLS - s.w), y = s.y.coerceIn(0, 2000))
    }

    /** Known things only, each once, none over another. */
    private fun clean(l: List<Cell>): List<Cell> {
        val seen = HashSet<String>()
        return l.filter { (it.id in keyById || it.id in blocks || it.id.startsWith("app:") || it.gap) && seen.add(it.id) }.map { limit(it) }.apart()
    }

    private fun List<Cell>.apart(first: List<Cell> = emptyList()): List<Cell> {
        val out = ArrayList(first)
        sortedWith(compareBy({ it.y }, { it.x })).forEach { out += below(it, out) }
        return out
    }

    /** [c], moved down until it's free of all of [taken]. */
    private fun below(c: Cell, taken: List<Cell>): Cell {
        var n = c
        while (true) n = n.copy(y = taken.filter { it.hits(n) }.maxOfOrNull { it.b } ?: return n)
    }

    /**
     * [all] with [c] put where it says. Dropped on one other part that fits where [c] was: they
     * swap. Otherwise what's in the way moves down.
     */
    fun put(all: List<Cell>, c: Cell): List<Cell> {
        val from = all.firstOrNull { it.id == c.id }
        val others = all.filter { it.id != c.id }
        val hit = others.filter { it.hits(c) }
        if (from != null && hit.size == 1 && from.w == c.w && from.h == c.h) {
            val swapped = limit(hit[0].copy(x = from.x + (from.w - hit[0].w) / 2, y = from.y))
            if (!swapped.hits(c) && others.none { it !== hit[0] && it.hits(swapped) }) return others - hit[0] + swapped + c
        }
        return others.apart(listOf(c))
    }

    /** [c] with a new size. A spacer with its rows to itself moves everything under it along, up as well as down. */
    fun resize(all: List<Cell>, c: Cell): List<Cell> {
        val was = all.firstOrNull { it.id == c.id } ?: return all
        return if (c.gap && all.none { it !== was && it.sharesRows(was) }) all.map { when { it === was -> c; it.y >= was.b -> it.copy(y = it.y + c.h - was.h); else -> it } }
        else put(all, c)
    }

    fun set(l: List<Cell>) {
        cells = clean(l)
        p.edit().putString("grid", JSONArray(cells.map { JSONArray(listOf(it.id, it.x, it.y, it.w, it.h)) }).toString()).apply()
    }
    fun reset() { cells = fromRows(standard); p.edit().clear().apply() }

    operator fun contains(id: String) = cells.any { it.id == id }

    fun remove(id: String) {
        val c = cells.firstOrNull { it.id == id } ?: return
        val rest = cells - c
        set(if (c.gap && rest.none { it.sharesRows(c) }) rest.map { if (it.y >= c.b) it.copy(y = it.y - c.h) else it } else rest)
    }

    /** In a free place beside the lowest buttons, else on a new line at the end. */
    fun add(id: String): Cell {
        val end = cells.maxOfOrNull { it.b } ?: 0
        val (w, h) = size(id)
        val new = if (id in blocks) Cell(id, (COLS - w) / 2, end + 1, w, h)
            else listOf(1, 7, 13, 19).map { Cell(id, it, (end - h).coerceAtLeast(0), w, h) }.firstOrNull { c -> cells.none { it.hits(c) } } ?: Cell(id, 1, end + 1, w, h)
        set(cells + new); return new
    }

    /** A spacer as wide as the remote, under [after] (or at the end): what's below makes room. */
    fun addGap(after: Cell?): Cell {
        val n = (cells.filter { it.gap }.mapNotNull { it.id.removePrefix("gap:").toIntOrNull() }.maxOrNull() ?: 0) + 1
        val y = if (after == null) (cells.maxOfOrNull { it.b } ?: 0) else cutUnder(cells, after.b)
        val g = Cell("gap:$n", 0, y, COLS, 2)
        set(cells.map { if (it.y >= y) it.copy(y = it.y + g.h) else it } + g); return g
    }

    /** All buttons as big as [c]; the lines spread out to fit. */
    fun sameSize(c: Cell) = set(cells.map { o -> if (o.button) limit(o.copy(x = o.x + (o.w - c.w) / 2, w = c.w, h = c.h)) else o })

    /** Empty rows between parts closed to one (a spacer isn't empty: it stays). */
    fun closeUp() {
        val used = cells.flatMap { it.y until it.b }.toSet()
        var y = -1; var free = 1
        val to = HashMap<Int, Int>()
        for (row in 0..(cells.maxOfOrNull { it.b } ?: 0)) { if (row in used) { y++; free = 0 } else if (free++ == 0) y++; to[row] = y.coerceAtLeast(0) }
        set(cells.map { it.copy(y = to[it.y]!!) })
    }

    /** The first line at or under [row] that no part stands across. */
    fun cutUnder(all: List<Cell>, row: Int): Int {
        var cut = row
        while (true) cut = all.filter { it.y < cut && it.b > cut }.maxOfOrNull { it.b } ?: return cut
    }
}

/** Something between the remote's lines for now (the keyboard, the numbers), under part [under]. */
class Popup(val under: String, val content: @Composable () -> Unit)

/**
 * The remote: every part on its squares. Now playing takes no room while nothing plays; parts that
 * grow (all the TV's apps, a [Popup]) push down what's under them.
 */
@Composable
fun RemoteGrid(cells: List<Cell>, hidden: Set<String>, popups: List<Popup>, part: @Composable (Cell) -> Unit) {
    val shown = cells.filter { !it.gap && it.id !in hidden }
    val pops = popups.filter { p -> cells.any { it.id == p.under } }
    Layout(modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(), content = {
        shown.forEach { c -> key(c.id) { Box(contentAlignment = Alignment.Center) { part(c) } } }
        pops.forEach { p -> key("pop:" + p.under) { Box { p.content() } } }
    }) { ms, cons ->
        val sq = cons.maxWidth.toFloat() / RemoteLayout.COLS
        fun px(n: Int) = (n * sq).roundToInt()
        val placed = shown.mapIndexed { i, c ->
            val w = px(c.r) - px(c.x)
            ms[i].measure(if (c.id == "#media" || c.id == "#apps") Constraints(minWidth = w, maxWidth = w) else Constraints.fixed(w, px(c.b) - px(c.y)))
        }
        val popped = pops.indices.map { ms[shown.size + it].measure(Constraints(minWidth = cons.maxWidth, maxWidth = cons.maxWidth)) }
        // Lines under which everything shifts, and by how much.
        val shifts = ArrayList<Pair<Int, Int>>()
        shown.forEachIndexed { i, c -> (placed[i].height - (px(c.b) - px(c.y))).let { if (it > 0) shifts += RemoteLayout.cutUnder(cells, c.b) to it } }
        cells.filter { it.id in hidden }.forEach { c -> if (cells.none { it.id != c.id && it.sharesRows(c) }) {
            // With the empty rows under it.
            val next = cells.filter { it.y >= c.b }.minOfOrNull { it.y } ?: c.b
            shifts += c.b to -(px(next) - px(c.y))
        } }
        val popAt = pops.map { p -> RemoteLayout.cutUnder(cells, cells.first { it.id == p.under }.b) }
        val air = 8.dp.roundToPx()
        fun shift(row: Int) = shifts.sumOf { (cut, by) -> if (row >= cut) by else 0 }
        // Popups one after the other, each just above what it pushed down.
        val popY = popAt.mapIndexed { i, cut -> (px(cut) + shift(cut) + air).also { shifts += cut to popped[i].height + 2 * air } }
        fun top(row: Int) = px(row) + shift(row)
        val bottom = maxOf(shown.indices.maxOfOrNull { top(shown[it].y) + placed[it].height } ?: 0, cells.filter { it.gap }.maxOfOrNull { top(it.y) + px(it.h) } ?: 0,
            popY.indices.maxOfOrNull { popY[it] + popped[it].height } ?: 0)
        layout(cons.maxWidth, bottom) {
            shown.forEachIndexed { i, c -> placed[i].place(px(c.x), top(c.y)) }
            popY.forEachIndexed { i, y -> popped[i].place(0, y) }
        }
    }
}
