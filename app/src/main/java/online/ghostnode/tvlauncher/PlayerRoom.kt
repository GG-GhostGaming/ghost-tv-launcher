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
    fun claim(r: Room): Room { Overlays.handingOver = false; if (active) room = r; return r }
    /**
     * Give the screen back, unless another overlay has claimed it since [mine], or is
     * taking over (then the video goes straight from one size to the next).
     */
    fun release(mine: Room) { if (room === mine && !Overlays.handingOver) room = FULL }
    fun release() { room = FULL }
}

/**
 * Quick settings and the app switcher: only one on screen at a time. Opening one
 * closes the other (with its own closing animation).
 */
object Overlays {
    private var closeCurrent: (() -> Unit)? = null
    private var owner: Any? = null

    /** True from a hand-over (one overlay closing for another) until the new one takes the screen. */
    @Volatile var handingOver = false

    /**
     * [who] is about to show; the previous overlay, if any, is asked to close. Returns
     * true if one was: then wait for its closing animation before animating in, so the
     * two never animate at once (that stutters on this TV).
     */
    fun shown(who: Any, close: () -> Unit): Boolean {
        val prev = closeCurrent.takeIf { owner !== who }
        owner = who; closeCurrent = close
        if (prev != null) { handingOver = true; prev() }
        return prev != null
    }

    fun gone(who: Any) {
        if (owner !== who) return
        owner = null; closeCurrent = null
        if (handingOver) { handingOver = false; PlayerRoom.release() }
    }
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
        if (android.os.Build.VERSION.SDK_INT < 29) { block(); return }
        android.os.Trace.beginAsyncSection("ghost-$name", c)
        try { block() } finally { android.os.Trace.endAsyncSection("ghost-$name", c) }
    }
    /**
     * "Hidden" is drawn at 1/255 instead of 0: at 0 the system skips drawing it at all,
     * and the overlay's picture would then be made on the first frame of the animation.
     */
    const val HIDDEN_ALPHA = 1f / 255f
    const val IN_MS = 260
    /** How long the video takes to move aside or grow back. */
    const val GLIDE_MS = 300
    const val OUT_MS = 200
}
