package online.ghostnode.tvlauncher.core

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import online.ghostnode.tvlauncher.Prefs
import online.ghostnode.tvlauncher.SystemActions

/**
 * Lends Google TV's home app to Gemini. Google's assistant opens most answers in a chat screen
 * inside that app, and with it switched off (Ghost TV is Home) says it can't process the request.
 *
 * So it's switched on when the assistant comes up (the mic button: seconds before an answer) and
 * off again once neither the assistant nor the chat is in front, or the TV goes off. Ghost TV
 * stays Home meanwhile. That it's lent is kept in the settings, so a restart in between puts it
 * back too.
 */
object GeminiLend {
    private const val TAG = "GhostGemini"
    private const val ASSISTANT = "com.google.android.katniss"
    private const val BACK_AFTER_MS = 20_000L

    private lateinit var app: Context
    private val worker by lazy { Handler(HandlerThread(TAG).apply { start() }.looper) }
    private val giveBack = Runnable { back() }

    fun start(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        Events.frontApp.watch("GeminiLend") { front ->
            if (front == ASSISTANT) worker.post { lend() }
            else if (Prefs(app).gtvLent) later()
        }
        Events.awake.watch("GeminiLend") { on -> if (!on && Prefs(app).gtvLent) worker.post { back(force = true) } }
        // Left on by a restart.
        Events.shellReady.watch("GeminiLend", now = true) { if (it && Prefs(app).gtvLent) later() }
    }

    private fun later() { worker.removeCallbacks(giveBack); worker.postDelayed(giveBack, BACK_AFTER_MS) }

    private fun lend() {
        worker.removeCallbacks(giveBack)
        val p = Prefs(app)
        if (p.gtvLent) { later(); return }
        if (!p.geminiAnswers || !SystemActions.isGoogleHomeDisabled(app)) return
        p.gtvLent = true   // first, so everyone still sees Ghost TV as Home
        val ok = Shell.ok("pm enable ${SystemActions.GTV}")
        Log.i(TAG, "Google TV on for the assistant: $ok")
        if (ok) later() else p.gtvLent = false
    }

    private fun back(force: Boolean = false) {
        worker.removeCallbacks(giveBack)
        val p = Prefs(app)
        if (!p.gtvLent) return
        if (!force) {
            // What's really in front, not the last window event.
            val top = Shell.run("dumpsys activity activities | grep topResumed")?.out.orEmpty()
            if (Events.frontApp.value == ASSISTANT || ASSISTANT in top || SystemActions.GTV in top) { later(); return }
        }
        val ok = Shell.ok("pm disable-user --user 0 ${SystemActions.GTV}")
        Log.i(TAG, "Google TV off again: $ok")
        if (ok) p.gtvLent = false else later()
    }
}
