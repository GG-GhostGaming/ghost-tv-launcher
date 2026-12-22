package online.ghostnode.tvlauncher.core

import online.ghostnode.tvlauncher.HdmiWindow
import java.util.concurrent.Executors

/** The TV's picture. Calls go to TCL's own display service, the one its menu uses. */
object Picture {
    // tcl_tv_display (ITvDisplayManagerService): setBacklight(apply, value, act), getBacklight().
    private const val SET_BACKLIGHT = 100
    private const val GET_BACKLIGHT = 101
    private const val EXEC_SAVE = 2   // now, and kept (what the menu does)
    private val work = Executors.newSingleThreadExecutor { Thread(it, "brightness") }
    @Volatile private var want = -1

    /** Brightness 0-100, as in the TV's menu; null when the TV doesn't say. Blocking. */
    fun brightness(): Int? = HdmiWindow.call(GET_BACKLIGHT)?.takeIf { it in 0..100 }

    /** Sets it. Quick steps in a row: only the last one is sent. */
    fun setBrightness(v: Int) {
        want = v.coerceIn(0, 100)
        work.execute { val n = want; if (n >= 0) { want = -1; HdmiWindow.call(SET_BACKLIGHT, 0, n, EXEC_SAVE) } }
    }
}
