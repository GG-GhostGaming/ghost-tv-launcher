package online.ghostnode.tvlauncher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Lets Ghost TV's own overlays (quick settings, app switcher) make room for a playing
 * video instead of dimming over it: the overlay says which part of the screen it
 * covers, and the player fits the picture into what's left.
 */
object PlayerRoom {
    /** Space the video must leave free on each side, as fractions of the screen. */
    data class Room(val l: Float = 0f, val t: Float = 0f, val r: Float = 0f, val b: Float = 0f)
    val FULL = Room()

    /** True while Ghost TV's player is on screen (started). */
    var active by mutableStateOf(false)
    var room by mutableStateOf(FULL)

    /** Returns the claimed room, to hand back to [release]. */
    fun claim(r: Room): Room { if (active) room = r; return r }
    /** Give the screen back, unless another overlay has claimed it since [mine]. */
    fun release(mine: Room) { if (room === mine) room = FULL }
    fun release() { room = FULL }
}

/**
 * Quick settings and the app switcher: only one on screen at a time. Opening one
 * closes the other (with its own closing animation).
 */
object Overlays {
    private var closeCurrent: (() -> Unit)? = null
    private var owner: Any? = null

    /** [who] is now showing; the previous overlay, if any, is asked to close. */
    fun shown(who: Any, close: () -> Unit) {
        val prev = closeCurrent.takeIf { owner !== who }
        owner = who; closeCurrent = close
        prev?.invoke()
    }

    fun gone(who: Any) { if (owner === who) { owner = null; closeCurrent = null } }
}

/**
 * Smooth overlay entrances. Building an overlay (its first composition, layout and
 * draw) takes this TV's main thread well over a frame; animating at the same time
 * stutters. So: build it invisible, wait for those first frames, then animate, and
 * hold back data that arrives meanwhile until the animation is over ([entered]).
 */
object Entrance {
    /**
     * Waits until frames come on time again (3 in a row under 20 ms apart) after the
     * overlay's first, heavy frames; gives up waiting after 700 ms.
     */
    suspend fun awaitDrawn() {
        var last = androidx.compose.runtime.withFrameNanos { it }
        val start = last; var calm = 0
        while (calm < 3 && last - start < 700_000_000L) {
            val t = androidx.compose.runtime.withFrameNanos { it }
            calm = if (t - last < 20_000_000L) calm + 1 else 0
            last = t
        }
    }
    /** Signalled once the entrance animation has finished. */
    fun newSignal() = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** Runs [block] inside a named section of a system trace (for checking smoothness with atrace). */
    suspend fun mark(name: String, block: suspend () -> Unit) {
        val c = name.hashCode()
        android.os.Trace.beginAsyncSection("ghost-$name", c)
        try { block() } finally { android.os.Trace.endAsyncSection("ghost-$name", c) }
    }
    const val IN_MS = 260
    const val OUT_MS = 200
}
