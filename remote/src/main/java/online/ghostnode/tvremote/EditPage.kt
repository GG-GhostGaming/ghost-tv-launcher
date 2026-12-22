package online.ghostnode.tvremote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The remote on its grid, to change: tap a part to pick it, drag it (or hold any other and drag),
 * pull its corner to resize it. Spacers keep a space open. Everything snaps to the squares.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditPage(onClose: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    var picked by remember { mutableStateOf<String?>(null) }
    BackHandler { if (picked != null) picked = null else onClose() }
    // The part being moved or resized, as it would land.
    var live by remember { mutableStateOf<Cell?>(null) }
    var sizing by remember { mutableStateOf(false) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grip by remember { mutableStateOf(Offset.Zero) }
    var view by remember { mutableIntStateOf(0) }
    val past = remember { mutableStateListOf<List<Cell>>() }
    fun change(f: () -> Unit) {
        val was = RemoteLayout.cells
        f()
        if (RemoteLayout.cells != was) { past += was; if (past.size > 50) past.removeAt(0) }
    }

    val cells = RemoteLayout.cells
    val shown = live?.let { if (sizing) RemoteLayout.resize(cells, it) else RemoteLayout.put(cells, it) } ?: cells
    val pick = cells.firstOrNull { it.id == picked }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Edit buttons", style = MaterialTheme.typography.titleLarge)
                Text(if (pick == null) "Tap one to change it, or hold and drag" else "Drag to move, pull the corner to resize",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ if (past.isNotEmpty()) RemoteLayout.set(past.removeAt(past.size - 1)) }, enabled = past.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.Undo, "Undo") }
            Button(onClose) { Text("Done") }
        }
        Column(Modifier.weight(1f).fillMaxWidth().onSizeChanged { view = it.height }.verticalScroll(scroll).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
                val sq = constraints.maxWidth.toFloat() / RemoteLayout.COLS
                val nub = with(density) { 6.dp.toPx() }
                val reach = with(density) { 24.dp.toPx() }
                fun rect(c: Cell) = Rect(c.x * sq, c.y * sq, c.r * sq, c.b * sq)
                fun corner(c: Cell) = rect(c).bottomRight + Offset(nub, nub)
                fun follow() {
                    val c = RemoteLayout.cells.firstOrNull { it.id == picked } ?: return
                    val at = (finger - grip) / sq
                    val n = RemoteLayout.limit(
                        if (sizing) c.copy(w = (at.x - c.x).roundToInt().coerceAtMost(RemoteLayout.COLS - c.x), h = (at.y - c.y).roundToInt())
                        else c.copy(x = at.x.roundToInt(), y = at.y.roundToInt()))
                    if (n != live) { if (live != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); live = n }
                }
                // Near the top or bottom edge while dragging: scroll along.
                LaunchedEffect(live != null) {
                    val edge = with(density) { 70.dp.toPx() }
                    while (live != null) {
                        val y = finger.y - scroll.value
                        val by = if (y < edge) -12f else if (y > view - edge) 12f else 0f
                        if (by != 0f) { val did = scroll.scrollBy(by); if (did != 0f) { finger += Offset(0f, did); follow() } }
                        delay(16)
                    }
                }
                suspend fun AwaitPointerEventScope.drag(id: PointerId) {
                    try {
                        while (true) {
                            val ch = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: break
                            ch.consume()
                            if (!ch.pressed) {
                                live?.let { l -> change { RemoteLayout.set(RemoteLayout.cells.let { if (sizing) RemoteLayout.resize(it, l) else RemoteLayout.put(it, l) }) } }
                                break
                            }
                            finger = ch.position; follow()
                        }
                    } finally { live = null; sizing = false }
                }
                val line = MaterialTheme.colorScheme.onSurface
                val mark = MaterialTheme.colorScheme.primary
                val rows = (shown.maxOfOrNull { it.b } ?: 0) + if (live != null) 8 else 2
                Box(Modifier.fillMaxWidth().height(with(density) { (rows * sq).toDp() })
                    .drawBehind {
                        fun shade(i: Int) = line.copy(alpha = if (i % 4 == 0) 0.38f else 0.17f)
                        for (i in 0..RemoteLayout.COLS) drawLine(shade(i), Offset(i * sq, 0f), Offset(i * sq, size.height))
                        for (i in 0..rows) drawLine(shade(i), Offset(0f, i * sq), Offset(size.width, i * sq))
                        // Where it lands.
                        live?.let { rect(it) }?.let { r ->
                            drawRoundRect(mark.copy(alpha = 0.25f), r.topLeft, r.size, CornerRadius(sq / 2))
                            drawRoundRect(mark, r.topLeft, r.size, CornerRadius(sq / 2), Stroke(2.dp.toPx()))
                        }
                    }
                    .pointerInput(sq) {
                        awaitEachGesture {
                            val d = awaitFirstDown(requireUnconsumed = false)
                            val now = RemoteLayout.cells
                            val sel = now.firstOrNull { it.id == picked }
                            finger = d.position
                            if (sel != null && (d.position - corner(sel)).getDistance() < reach) {
                                d.consume(); grip = d.position - rect(sel).bottomRight; sizing = true; follow(); drag(d.id)
                                return@awaitEachGesture
                            }
                            val hit = now.firstOrNull { rect(it).contains(d.position) }
                            if (hit != null && hit.id == picked) {
                                d.consume(); grip = d.position - rect(hit).topLeft; follow(); drag(d.id)
                                return@awaitEachGesture
                            }
                            // Another part: hold to move it, tap to pick it; anything else scrolls the page.
                            if (awaitLongPressOrCancellation(d.id) != null) {
                                if (hit != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    picked = hit.id; grip = d.position - rect(hit).topLeft; follow(); drag(d.id)
                                }
                            } else currentEvent.changes.firstOrNull { it.id == d.id }?.let {
                                if (!it.pressed && !it.isConsumed && (it.position - d.position).getDistance() < viewConfiguration.touchSlop) picked = hit?.id
                            }
                        }
                    }) {
                    shown.forEach { c -> key(c.id) {
                        val held = live?.id == c.id && !sizing
                        val r = rect(c)
                        val to by animateIntOffsetAsState(IntOffset(r.left.roundToInt(), r.top.roundToInt()), label = "place")
                        Box(Modifier.zIndex(if (held) 2f else if (picked == c.id) 1f else 0f)
                            .offset { if (held) (finger - grip).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } else to }
                            .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() }).graphicsLayer { alpha = if (held) 0.85f else 1f }) {
                            Part(c)
                            if (picked == c.id) {
                                Box(Modifier.fillMaxSize().border(2.dp, mark, RoundedCornerShape(8.dp)))
                                Box(Modifier.align(Alignment.BottomEnd).offset(17.dp, 17.dp).requiredSize(22.dp).background(mark, CircleShape)
                                    .border(2.dp, MaterialTheme.colorScheme.background, CircleShape), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.OpenInFull, "Resize", Modifier.size(11.dp).graphicsLayer { scaleX = -1f }, tint = MaterialTheme.colorScheme.onPrimary)
                                }
                            }
                        }
                    } }
                }
            }
            val off = keys.map { it.id }.filter { it !in RemoteLayout } + blocks.keys.filter { it !in RemoteLayout }
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (off.isNotEmpty()) {
                    Text("Tap to put on the remote", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        off.forEach { id ->
                            AssistChip({ change { picked = RemoteLayout.add(id).id } }, { Text(blocks[id] ?: keyById[id]!!.label) },
                                leadingIcon = { Icon(keyById[id]?.icon ?: Icons.Rounded.Add, null, Modifier.size(18.dp)) })
                        }
                    }
                }
                Text("To make a button for a TV app: hold the app in the TV apps list.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(24.dp))
            }
        }
        // What can be done now: with the picked part, else with the whole remote.
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (pick != null) {
                    fun size(w: Int, h: Int) = change { RemoteLayout.set(RemoteLayout.resize(RemoteLayout.cells, RemoteLayout.limit(pick.copy(w = pick.w + w, h = pick.h + h)))) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (pick.gap) "Spacer" else blocks[pick.id] ?: labelOf(pick.id), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        val both = pick.gap || pick.button
                        Step(if (both) "Width" else "Size", (live ?: pick).w, { size(-1, 0) }) { size(1, 0) }
                        if (both) { Spacer(Modifier.width(10.dp)); Step("Height", (live ?: pick).h, { size(0, -1) }) { size(0, 1) } }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tool(if (pick == null) "Add spacer" else "Spacer below", Icons.Rounded.Expand) { change { picked = RemoteLayout.addGap(pick).id } }
                    if (pick != null) {
                        if (pick.button) Tool("All buttons this size", Icons.Rounded.SelectAll) { change { RemoteLayout.sameSize(pick) } }
                        Tool("Remove", Icons.Rounded.Close) { change { RemoteLayout.remove(pick.id) }; picked = null }
                    } else {
                        Tool("Close empty rows", Icons.Rounded.Compress) { change { RemoteLayout.closeUp() } }
                        Tool("Reset", Icons.Rounded.RestartAlt) { change { RemoteLayout.reset() } }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tool(name: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) =
    AssistChip(onClick, { Text(name) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })

@Composable
private fun Step(what: String, n: Int, less: () -> Unit, more: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(what, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(less, Modifier.size(40.dp)) { Icon(Icons.Rounded.Remove, "$what smaller") }
            Text("$n", style = MaterialTheme.typography.titleMedium)
            IconButton(more, Modifier.size(40.dp)) { Icon(Icons.Rounded.Add, "$what bigger") }
        }
    }
}

/** A part as it looks on the remote; the big ones and spacers as a named frame. */
@Composable
private fun Part(c: Cell) {
    if (c.button) { ButtonFrame(c.id, MaterialTheme.colorScheme.surfaceVariant, onButton()); return }
    val shape = if (c.id == "#pad") CircleShape else RoundedCornerShape(if (c.gap) 6.dp else 16.dp)
    Box(Modifier.fillMaxSize().padding(1.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (c.gap) 0.35f else 0.6f))
        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), shape), contentAlignment = Alignment.Center) {
        if (!c.gap || c.w >= 5) Text(if (c.gap) "Spacer" else blocks[c.id]!!, style = if (c.gap) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}
