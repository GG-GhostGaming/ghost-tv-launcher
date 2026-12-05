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

    fun claim(r: Room) { if (active) room = r }
    fun release() { room = FULL }
}
