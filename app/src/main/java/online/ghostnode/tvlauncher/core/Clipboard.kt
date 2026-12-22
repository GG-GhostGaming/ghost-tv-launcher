package online.ghostnode.tvlauncher.core

import android.content.ClipboardManager
import online.ghostnode.tvlauncher.RemoteServer

/** The TV's clipboard. */
object Clipboard {
    /** Puts [text] on the clipboard and shows "Copied from [from]". */
    fun set(text: String, from: String = "Ghost TV") = RemoteServer.setClip(text, from)

    /** What's on it (only while Ghost TV is in front, Android's rule). */
    fun get(): String? = Ghost.app.getSystemService(ClipboardManager::class.java)?.primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(Ghost.app)?.toString()
}
