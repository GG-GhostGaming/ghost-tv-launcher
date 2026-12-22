package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.view.KeyEvent

/**
 * Remote button → action mappings. Action strings:
 *   app:<package>     launch an app
 *   ghost:<tab>       open Ghost TV on Home / Apps / SmartHome / Settings
 *   sys:inputs | sys:quickpanel | sys:googlepanel | sys:gemini | sys:googletv
 *   block             swallow the button (do nothing)
 */
class Remaps(ctx: Context) {
    private val p = ctx.getSharedPreferences("remaps", Context.MODE_PRIVATE)

    fun get(code: Int): String? = p.getString(code.toString(), null)
    fun set(code: Int, action: String?) = p.edit().apply { if (action == null) remove(code.toString()) else putString(code.toString(), action) }.apply()
    fun all(): Map<Int, String> = p.all.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v.toString() } }.toMap()

    companion object {
        val builtIn = listOf(
            "ghost:Home" to "Ghost TV: Home",
            "ghost:Apps" to "Ghost TV: Apps",
            "ghost:SmartHome" to "Ghost TV: Smart Home",
            "ghost:Settings" to "Ghost TV: Settings",
            "sys:inputs" to "Inputs",
            "sys:multiview" to "Multiview",
            "sys:quickpanel" to "Ghost TV quick settings panel",
            "sys:recents" to "Recent apps (app switcher)",
            "sys:googlepanel" to "Google TV quick settings panel (needs Google TV on)",
            "sys:gemini" to "Gemini / Assistant",
            "sys:googletv" to "Google TV home",
            "block" to "Do nothing (block button)",
        )

        fun keyName(code: Int): String = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
            .lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

        fun label(ctx: Context, action: String): String = builtIn.firstOrNull { it.first == action }?.second
            ?: if (action.startsWith("app:")) {
                val pkg = action.removePrefix("app:")
                try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
            } else action

        fun perform(ctx: Context, action: String) {
            when {
                action == "block" -> {}
                action.startsWith("app:") -> online.ghostnode.tvlauncher.core.Open.app(action.removePrefix("app:"), ctx)
                action.startsWith("ghost:") -> online.ghostnode.tvlauncher.core.Open.homeTab(action.removePrefix("ghost:"), from = ctx)
                action == "sys:inputs" -> SystemActions.openInputs(ctx)
                action == "sys:multiview" -> MultiViewActivity.open(ctx)
                action == "sys:quickpanel" -> SystemActions.openQuickPanel(ctx)
                action == "sys:recents" -> AppSwitcherActivity.open(ctx)
                action == "sys:googlepanel" -> SystemActions.openGooglePanel(ctx)
                action == "sys:gemini" -> SystemActions.openGemini(ctx)
                action == "sys:googletv" -> SystemActions.openGoogleTv(ctx)
            }
        }
    }
}
