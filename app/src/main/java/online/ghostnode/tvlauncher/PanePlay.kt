package online.ghostnode.tvlauncher


/**
 * Play requests from inside a Multiview pane. While a Home pane is the one you're in,
 * [handler] is set and [PlayerActivity.start] hands the item to it: the player then opens
 * at that pane's size ([PlayerActivity.startInPane]).
 */
object PanePlay {
    /** One thing to play: a Jellyfin item, or ([testUrl]) a local test clip nothing is reported for. */
    data class Req(val id: String, val startTicks: Long, val testUrl: String? = null)
    /** Returns true if a pane took it. */
    @Volatile var handler: ((Req) -> Boolean)? = null
    /** Opening an app (package) from a Home pane: it opens in that pane. Returns true if a pane took it. */
    @Volatile var launch: ((String) -> Boolean)? = null

    /** An app from Home: in the Home pane you're in (Multiview), else as usual, full screen. */
    fun openApp(ctx: android.content.Context, i: android.content.Intent) {
        val pkg = i.component?.packageName ?: i.`package`
        if (pkg != null && launch?.invoke(pkg) == true) return
        ctx.startActivity(i)
    }
}
