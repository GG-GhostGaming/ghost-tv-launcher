package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.util.Log

/**
 * Picture in picture (TV mode only, never in Multiview): an HDMI input full screen and
 * Ghost TV's player small in a corner over it (PlayerActivity's pip mode).
 *
 * The TV can't put HDMI into an app's window (tv-video-limits): HDMI stays on the hardware
 * video plane, full screen, under the player's see-through window, and the video is decoded
 * to a TextureView (the GPU), like the Multiview pane player. One player, as always.
 *
 * Which players may do it is a setting: only Ghost TV's own player for now. Other video apps
 * are listed there but can't be turned on yet.
 */
object Pip {
    private const val TAG = "GhostPip"

    /** Corners, clockwise: Down on the remote moves to the next one. */
    val CORNERS = listOf("Top left", "Top right", "Bottom right", "Bottom left")

    data class Input(val id: String, val label: String, val on: Boolean)

    /** The HDMI inputs; [Input.on]: something is connected and awake. */
    fun inputs(ctx: Context): List<Input> = try {
        val tim = ctx.getSystemService(TvInputManager::class.java)
        tim.tvInputList.filter { it.type == TvInputInfo.TYPE_HDMI }.sortedBy { it.id }.map {
            Input(it.id, (it.loadCustomLabel(ctx) ?: it.loadLabel(ctx)).toString(),
                runCatching { tim.getInputState(it.id) }.getOrDefault(2) == TvInputManager.INPUT_STATE_CONNECTED)
        }
    } catch (t: Throwable) { Log.w(TAG, "inputs", t); emptyList() }

    /** The input full screen in the TV's own app (picture in picture closed, HDMI goes on). */
    fun openFull(ctx: Context, id: String) {
        // TCL's TV app (a plain VIEW of the passthrough URI goes to TCL's browser).
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(TvContract.buildChannelUriForPassthroughInput(id), "vnd.android.cursor.item/channel")
            .setPackage("com.tcl.tv").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }.onFailure { Log.w(TAG, "open $id full screen", it) }
    }

    /** Video apps that could do it later (listed in Settings, off). */
    private val KNOWN_VIDEO = setOf(
        "com.google.android.youtube.tv", "com.google.android.youtube.tvunplugged", "org.smarttube.stable", "app.morphe.android.youtube",
        "com.netflix.ninja", "com.hulu.livingroomplus", "com.wbd.stream", "com.hbo.hbonow", "com.amazon.amazonvideo.livingroom",
        "com.disney.disneyplus", "com.tubitv", "com.plexapp.android", "org.jellyfin.androidtv", "com.tcl.tvplus")

    fun videoApps(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        return runCatching {
            pm.getInstalledApplications(0).filter { a ->
                a.packageName != ctx.packageName &&
                    (pm.getLeanbackLaunchIntentForPackage(a.packageName) ?: pm.getLaunchIntentForPackage(a.packageName)) != null &&
                    (a.category == android.content.pm.ApplicationInfo.CATEGORY_VIDEO || a.packageName in KNOWN_VIDEO)
            }.map { it.packageName to pm.getApplicationLabel(it).toString() }.sortedBy { it.second.lowercase() }
        }.getOrDefault(emptyList())
    }
}
