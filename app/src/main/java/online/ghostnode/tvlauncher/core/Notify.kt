package online.ghostnode.tvlauncher.core

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import online.ghostnode.tvlauncher.HeadsUp

/** Telling the person at the TV something. */
object Notify {
    private val ui = Handler(Looper.getMainLooper())

    fun toast(text: String, long: Boolean = false) = ui.post { Toast.makeText(Ghost.app, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }

    /** The heads-up card at the top right (a question, a pairing code...) until [dismiss]. */
    fun prompt(title: String, text: String, hint: String) = HeadsUp.prompt(title, text, hint)
    fun dismiss() = HeadsUp.dismissPrompt()
}
