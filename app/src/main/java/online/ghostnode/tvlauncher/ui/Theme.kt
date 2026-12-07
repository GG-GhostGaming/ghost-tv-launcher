package online.ghostnode.tvlauncher.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.addOutline
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Bg = Color(0xFF0E0F13)
val Surface1 = Color(0x33FFFFFF)
val Surface2 = Color(0x1FFFFFFF)
val TextHi = Color(0xFFF1F3F4)
val TextMid = Color(0xB3E8EAED)
val TextLo = Color(0x80E8EAED)

val LocalAccent = compositionLocalOf { Color(0xFF8AB4F8) }

/** Look-and-feel options from Settings › Appearance. */
data class UiOpts(val zoom: Float = 1f, val cardTitles: Boolean = true, val bgStyle: Int = 0)
val LocalUi = compositionLocalOf { UiOpts() }
/** True while an overlay is sliding in or out: focus rings inside it hold still meanwhile. */
val LocalRingStill = compositionLocalOf { false }

/** Bumped by Settings whenever an appearance option changes, so the UI re-reads Prefs. */
object UiState {
    var version by mutableStateOf(0)
    fun bump() { version++ }
    fun opts(p: online.ghostnode.tvlauncher.Prefs) =
        UiOpts(zoom = listOf(0f, 0.5f, 1f, 1.6f)[p.focusZoom.coerceIn(0, 3)], cardTitles = p.cardTitles, bgStyle = p.bgStyle)
}

object Type {
    val heroTitle = TextStyle(fontSize = 52.sp, fontWeight = FontWeight.Medium, color = TextHi, lineHeight = 58.sp)
    val heroSub = TextStyle(fontSize = 20.sp, color = TextHi)
    val body = TextStyle(fontSize = 16.sp, color = TextMid, lineHeight = 22.sp)
    val rowTitle = TextStyle(fontSize = 18.sp, color = TextMid, fontWeight = FontWeight.Medium)
    val tab = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium)
    val label = TextStyle(fontSize = 15.sp, color = TextHi)
    val small = TextStyle(fontSize = 13.sp, color = TextMid)
    val clock = TextStyle(fontSize = 26.sp, color = TextMid)
}

@Composable
fun GhostTheme(accent: Color, scale: Float = 1f, ui: UiOpts = UiOpts(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(primary = accent, background = Bg, surface = Color(0xFF1B1C21), onSurface = TextHi),
    ) {
        // Lay out in a fixed 1920-wide design grid whatever the TV's reported
        // density (this G10 reports xhdpi, i.e. only 960 dp wide).
        val w = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp *
            androidx.compose.ui.platform.LocalDensity.current.density
        val d = androidx.compose.ui.unit.Density(w / 1920f * scale.coerceIn(0.7f, 1.3f), 1f)
        androidx.compose.runtime.CompositionLocalProvider(
            LocalAccent provides accent,
            LocalUi provides ui,
            androidx.compose.ui.platform.LocalDensity provides d,
            content = content,
        )
    }
}

/**
 * Focus visuals used everywhere: a gentle spring zoom plus a white ring, the same
 * feel as Google TV. Only animates scale (cheap: a graphics-layer transform,
 * no relayout).
 */
fun Modifier.focusGlow(shape: Shape, scale: Float = 1.08f, edge: Boolean = false, onFocus: (Boolean) -> Unit = {}): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val z = LocalUi.current.zoom
    val s by animateFloatAsState(if (focused) 1f + (scale - 1f) * z else 1f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow), label = "zoom")
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus; onFocus(focused) }
        .graphicsLayer { scaleX = s; scaleY = s }
        // The ring sits outside the item (a small gap, then the line), never over its picture.
        .then(if (focused) Modifier.focusRing(shape) else Modifier)
        .then(if (edge) Modifier.cardEdge(shape) else Modifier)
        .clip(shape)
}

/**
 * [shape]'s outline grown by [by] on every side, its corners grown by the same amount,
 * so a line drawn around an item stays parallel to the item's own rounded corners.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.outset(shape: Shape, by: Float): androidx.compose.ui.graphics.Outline =
    when (val o = shape.createOutline(size, layoutDirection, this)) {
        is androidx.compose.ui.graphics.Outline.Rounded -> {
            val r = o.roundRect
            fun g(c: androidx.compose.ui.geometry.CornerRadius) = androidx.compose.ui.geometry.CornerRadius(c.x + by, c.y + by)
            androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(r.left - by, r.top - by, r.right + by, r.bottom + by,
                g(r.topLeftCornerRadius), g(r.topRightCornerRadius), g(r.bottomRightCornerRadius), g(r.bottomLeftCornerRadius)))
        }
        is androidx.compose.ui.graphics.Outline.Rectangle -> {
            val r = o.rect
            androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(r.left - by, r.top - by, r.right + by, r.bottom + by,
                androidx.compose.ui.geometry.CornerRadius(by, by)))
        }
        else -> {
            val big = shape.createOutline(androidx.compose.ui.geometry.Size(size.width + 2 * by, size.height + 2 * by), layoutDirection, this)
            val p = androidx.compose.ui.graphics.Path().apply { addOutline(big); translate(androidx.compose.ui.geometry.Offset(-by, -by)) }
            androidx.compose.ui.graphics.Outline.Generic(p)
        }
    }

/** Google TV's focus ring: white, slowly breathing from faint to full and back. */
private fun Modifier.focusRing(shape: Shape): Modifier = composed {
    // Breathes only while this window has the remote: under quick settings or the app
    // switcher it holds still, so Home isn't redrawn every frame behind their animation.
    val active = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val breath = if (!active || LocalRingStill.current) null else {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "ring")
        t.animateFloat(1f, 0.2f, androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(2000, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            androidx.compose.animation.core.RepeatMode.Reverse), label = "ringA")
    }
    this.drawBehind {
        val a = breath?.value ?: 1f   // read while drawing: the breathing only redraws, never recomposes
        val sw = 3.dp.toPx()
        drawOutline(outset(shape, 3.dp.toPx() + sw / 2), Color.White.copy(alpha = a), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
    }
}

/**
 * A permanent, barely-there edge around a card, like the cards on the Jellyfin
 * server's web pages: a faint light line hugging the picture, then a darker band.
 * Unnoticed most of the time; it keeps a card from melting into a backdrop of
 * the same colour. Drawn outside the card, so nothing of the picture is covered.
 */
private fun Modifier.cardEdge(shape: Shape): Modifier = this.drawBehind {
    val inner = 1.dp.toPx(); val outer = 2.dp.toPx()
    drawOutline(outset(shape, inner + outer / 2), Color.Black.copy(alpha = 0.5f), style = androidx.compose.ui.graphics.drawscope.Stroke(outer))
    drawOutline(outset(shape, inner / 2), Color.White.copy(alpha = 0.16f), style = androidx.compose.ui.graphics.drawscope.Stroke(inner))
}


/**
 * Hold OK on the remote. Compose's combinedClickable doesn't see a remote key
 * held down as a long press on this TV, so watch the key repeats ourselves:
 * the first repeat of OK fires [onHold] once, and the matching key-up is eaten
 * so the normal click doesn't also run. Put it before clickable in the chain.
 */
/**
 * After a hold opens a menu or page, OK is still down: its repeats and its release go to
 * that new window, where they would press its first button. A window ignores every OK
 * event of a press that began before it opened (the key's down-time says when the press
 * began), however the hold was detected (key repeats or Compose's own long-press timer).
 */
object HeldOk {
    fun isOk(e: android.view.KeyEvent) = e.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
        e.keyCode == android.view.KeyEvent.KEYCODE_ENTER || e.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
    /** True if this OK event belongs to a press that began before [openedAt] (uptime ms): eat it. */
    fun swallow(e: android.view.KeyEvent, openedAt: Long) = isOk(e) && e.downTime < openedAt
}

/** For a dialog's root: ignore the OK that was held to open it, until it's let go. */
fun Modifier.ignoreHeldOk(): Modifier = composed {
    val openedAt = remember { android.os.SystemClock.uptimeMillis() }
    this.onPreviewKeyEvent { HeldOk.swallow(it.nativeKeyEvent, openedAt) }
}

fun Modifier.onHoldOk(onHold: () -> Unit): Modifier = composed {
    var held by remember { mutableStateOf(false) }
    // Only a press that started here counts. Otherwise, when a hold removes this item and
    // focus moves on, the next item gets the same held key's repeats, takes them as its
    // own hold and goes too, one after another (it emptied the quick panel's tiles).
    var pressedHere by remember { mutableStateOf(false) }
    this.onPreviewKeyEvent { e ->
        val k = e.key
        if (k != androidx.compose.ui.input.key.Key.DirectionCenter && k != androidx.compose.ui.input.key.Key.Enter &&
            k != androidx.compose.ui.input.key.Key.NumPadEnter) return@onPreviewKeyEvent false
        val n = e.nativeKeyEvent
        when (e.type) {
            androidx.compose.ui.input.key.KeyEventType.KeyDown -> {
                if (n.repeatCount == 0) { held = false; pressedHere = true; false }
                else if (!pressedHere) true   // a hold that began elsewhere: swallowed, does nothing
                else { if (!held) { held = true; onHold() }; true }
            }
            androidx.compose.ui.input.key.KeyEventType.KeyUp -> {
                val began = pressedHere; pressedHere = false
                // A release whose press began elsewhere isn't a click here either.
                if (held || !began) { held = false; true } else false
            }
            else -> false
        }
    }
}
