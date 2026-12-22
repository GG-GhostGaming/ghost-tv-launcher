package online.ghostnode.tvlauncher.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The focus ring as a layer of its own over the window. It's drawn once; its slow breathing only
 * changes how see-through the layer is, so the screen under it is never drawn again for it.
 * (Breathing inside the window redrew Home about 34 times a second: with the TV putting the screen
 * together each time, 45% of a processor core, with nobody touching the remote.)
 *
 * Only over a full-screen activity window, and only while the item holds still and is wholly
 * visible: otherwise [show] says no and the ring is drawn in the window, as before.
 */
class RingLayer(private val view: View) {
    private var sc: SurfaceControl? = null
    private var surface: Surface? = null

    /** Draws [ring] (the line's path in the item's own pixels) at [at], the item's place in the window. */
    fun show(ring: Path, stroke: Float, color: Int, itemWidth: Float, at: Rect): Boolean {
        hide()
        val root = view.rootSurfaceControl ?: return false
        if (itemWidth <= 0f || !fullWindow()) return false
        val scale = at.width / itemWidth
        val pad = ceil(stroke * scale * 3f) + 2f
        val x = floor(at.left - pad); val y = floor(at.top - pad)
        val w = ceil(at.width + 2 * pad).toInt() + 1; val h = ceil(at.height + 2 * pad).toInt() + 1
        return runCatching {
            val s = SurfaceControl.Builder().setName("GhostRing").setBufferSize(w, h).setFormat(PixelFormat.RGBA_8888).build()
            sc = s
            val out = Surface(s); surface = out
            val c = out.lockCanvas(null)
            c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
            c.concat(Matrix().apply { setScale(scale, scale); postTranslate(at.left - x, at.top - y) })
            c.drawPath(ring, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; this.color = color })
            out.unlockCanvasAndPost(c)
            val t = root.buildReparentTransaction(s) ?: error("no window surface")
            t.setLayer(s, 1).setPosition(s, x, y).setAlpha(s, 1f).setVisibility(s, true).apply()
            true
        }.getOrElse { Log.w("GhostRing", "drawn in the window instead: ${it.message}"); hide(); false }
    }

    fun alpha(a: Float) { sc?.let { s -> runCatching { SurfaceControl.Transaction().setAlpha(s, a).apply() } } }

    fun hide() {
        sc?.let { s -> runCatching { SurfaceControl.Transaction().setVisibility(s, false).reparent(s, null).apply() }; s.release() }
        surface?.release()
        sc = null; surface = null
    }

    /** A dialog's window can sit offset in its surface; only an activity's whole-screen window is certain. */
    private fun fullWindow(): Boolean {
        var c: Context? = view.context
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        val a = c as? Activity ?: return false
        return a.window.decorView === view.rootView && !a.isInMultiWindowMode
    }

    companion object {
        /** For measuring (adb hook): "layer", "window" (steps, drawn in the window), "old" (every frame), "still". */
        @Volatile var mode = "layer"
        /** The smallest change of brightness worth showing, as a share of the ring's present one. */
        @Volatile var step = 0.03f

        /** Where the item is in its window, zoom included; null when part of it is cut off. */
        fun place(c: LayoutCoordinates?): Rect? {
            if (c == null || !c.isAttached) return null
            val a = c.localToWindow(Offset.Zero)
            val b = c.localToWindow(Offset(c.size.width.toFloat(), c.size.height.toFloat()))
            val seen = c.boundsInWindow()
            if (abs(seen.width - (b.x - a.x)) > 1f || abs(seen.height - (b.y - a.y)) > 1f) return null
            return Rect(a, b)
        }
    }
}
