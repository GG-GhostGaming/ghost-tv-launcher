package online.ghostnode.tvlauncher.core

import android.content.Context

/** Ghost TV's process: the core knows the app before any screen, service or timer runs. */
class GhostApp : android.app.Application() {
    override fun onCreate() { super.onCreate(); Ghost.init(this) }
}

/**
 * Ghost TV's core: small, stable modules that new features call instead of reaching into
 * the screens and services that implement them. Each module is a thin front door onto
 * code that already works (nothing here changes behaviour); see docs/ARCHITECTURE.md.
 *
 *   Shell      shell commands as the shell user (Shizuku)
 *   Power      is the TV on, wake, sleep (with the animation), restart
 *   Keys       remote button presses and typing into the focused text field
 *   Media      what plays, and play / pause / skip / seek on it
 *   Clipboard  the TV's clipboard
 *   Open       open things: YouTube, YouTube Music, links, apps, Home, panels, Settings
 *   Notify     toasts and the heads-up prompt
 *
 * Modules use the app context from here ([GhostApp] sets it), so callers needn't pass one.
 */
object Ghost {
    @Volatile private var ctx: Context? = null
    val app: Context get() = ctx ?: error("Ghost.init not called")
    val ready get() = ctx != null
    fun init(c: Context) { if (ctx == null) ctx = c.applicationContext }
}
