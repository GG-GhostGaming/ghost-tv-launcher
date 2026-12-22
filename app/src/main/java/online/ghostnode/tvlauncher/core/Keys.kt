package online.ghostnode.tvlauncher.core

import online.ghostnode.tvlauncher.Typing
import online.ghostnode.tvlauncher.VirtualKeys

/**
 * Remote buttons and typing. Presses go through a virtual remote, so Android and Ghost TV's
 * own key handling treat them like the real remote's.
 *
 * Button names: up down left right ok back home menu volup voldown mute power
 * playpause next prev ff rew del enter chup chdown guide info n0-n9 red green yellow blue.
 */
object Keys {
    fun press(button: String) = VirtualKeys.press(button)
    fun hold(button: String) = VirtualKeys.press(button, long = true)

    /** Types [text] into the focused field (adds to what's there); [enter] presses Enter after. */
    fun type(text: String, enter: Boolean = false) = Typing.append(text, enter)

    /** Live typing: the field shows what it had plus [text]; [liveDone] ends it. */
    fun live(text: String) = Typing.live(text)
    fun liveDone(enter: Boolean = false) = Typing.endLive(enter)
}
