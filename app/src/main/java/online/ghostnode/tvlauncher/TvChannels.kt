package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.tv.TvContract
import android.net.Uri
import android.util.Log

/**
 * Rows other apps publish for the Android TV / Google TV home screen: their "preview channels"
 * (Netflix's Top picks, YouTube's Recommended, Plex's On deck...) and their Watch Next items
 * ("Continue watching" across apps). They live in the system TV provider; Ghost TV reads them
 * with READ_EPG_DATA (a normal permission). The provider allows no selection to apps without
 * Google's privileged permission, so everything is read whole and sorted out here.
 */
object TvChannels {
    private const val TAG = "GhostChannels"

    class Program(
        val id: Long, val pkg: String, val title: String, val sub: String?, val description: String?,
        val poster: String?, /** width / height of the picture */ val ratio: Float,
        val intent: String?, val progress: Float, val weight: Int, val lastUsed: Long,
    )

    class Channel(val id: Long, val pkg: String, val app: String, val name: String, val appLink: String?, val programs: List<Program>) {
        /** Settings key; stays the same across reboots (channel ids can change if the app re-publishes). */
        val key get() = "$pkg/$name"
    }

    private fun Cursor.str(c: String) = getColumnIndex(c).takeIf { it >= 0 && !isNull(it) }?.let { getString(it) }
    private fun Cursor.long(c: String) = getColumnIndex(c).takeIf { it >= 0 && !isNull(it) }?.let { getLong(it) }
    private fun Cursor.int(c: String) = getColumnIndex(c).takeIf { it >= 0 && !isNull(it) }?.let { getInt(it) }

    private fun ratioOf(code: Int?) = when (code) {
        TvContract.PreviewPrograms.ASPECT_RATIO_16_9 -> 16f / 9f
        TvContract.PreviewPrograms.ASPECT_RATIO_3_2 -> 3f / 2f
        TvContract.PreviewPrograms.ASPECT_RATIO_4_3 -> 4f / 3f
        TvContract.PreviewPrograms.ASPECT_RATIO_1_1 -> 1f
        TvContract.PreviewPrograms.ASPECT_RATIO_2_3 -> 2f / 3f
        5 /* movie poster */ -> 1f / 1.441f
        else -> 16f / 9f
    }

    private fun programs(ctx: Context, uri: Uri): List<Pair<Long, Program>> {
        val out = ArrayList<Pair<Long, Program>>()
        runCatching {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.int(TvContract.PreviewPrograms.COLUMN_BROWSABLE) == 0) continue
                    val title = c.str(TvContract.PreviewPrograms.COLUMN_TITLE) ?: continue
                    val dur = c.long(TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS) ?: 0L
                    val pos = c.long(TvContract.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS) ?: 0L
                    val ep = c.str(TvContract.PreviewPrograms.COLUMN_EPISODE_TITLE)
                    val season = c.str(TvContract.PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER)
                    val epNo = c.str(TvContract.PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER)
                    val sub = listOfNotNull(
                        if (season != null && epNo != null) "S$season E$epNo" else null, ep,
                    ).joinToString(" · ").ifBlank { null }
                    out += (c.long(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID) ?: -1L) to Program(
                        id = c.long(TvContract.PreviewPrograms._ID) ?: continue,
                        pkg = c.str(TvContract.PreviewPrograms.COLUMN_PACKAGE_NAME) ?: "",
                        title = title, sub = sub,
                        description = c.str(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION),
                        poster = c.str(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI) ?: c.str(TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI),
                        ratio = ratioOf(c.int(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO)),
                        intent = c.str(TvContract.PreviewPrograms.COLUMN_INTENT_URI),
                        progress = if (dur > 0 && pos > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                        weight = c.int(TvContract.PreviewPrograms.COLUMN_WEIGHT) ?: 0,
                        lastUsed = c.long(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS) ?: 0L,
                    )
                }
            }
        }.onFailure { Log.w(TAG, "read $uri: $it") }
        return out
    }

    private fun label(ctx: Context, pkg: String) = runCatching {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** Every app's preview channels that have something in them, grouped by app (A to Z), the app's own order inside. */
    fun channels(ctx: Context): List<Channel> {
        val progs = programs(ctx, TvContract.PreviewPrograms.CONTENT_URI).groupBy({ it.first }, { it.second })
        val out = ArrayList<Channel>()
        runCatching {
            ctx.contentResolver.query(TvContract.Channels.CONTENT_URI, null, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.str(TvContract.Channels.COLUMN_TYPE) != TvContract.Channels.TYPE_PREVIEW) continue
                    val id = c.long(TvContract.Channels._ID) ?: continue
                    val pkg = c.str(TvContract.Channels.COLUMN_PACKAGE_NAME) ?: continue
                    if (pkg == ctx.packageName) continue
                    val list = progs[id]?.sortedByDescending { it.weight } ?: continue
                    if (list.isEmpty()) continue
                    out += Channel(id, pkg, label(ctx, pkg), c.str(TvContract.Channels.COLUMN_DISPLAY_NAME) ?: "", c.str(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI), list)
                }
            }
        }.onFailure { Log.w(TAG, "channels: $it") }
        Log.i(TAG, "${out.size} channels from ${out.map { it.pkg }.distinct().size} apps (${progs.values.sumOf { it.size }} programs)")
        // Stable order: by app name, then the order the app made them in.
        return out.sortedWith(compareBy<Channel>({ it.app.lowercase() }, { it.id }))
    }

    /** "Continue watching" from every app (Watch Next), most recent first. */
    fun watchNext(ctx: Context): List<Program> =
        programs(ctx, TvContract.WatchNextPrograms.CONTENT_URI).map { it.second }
            .filter { it.pkg != ctx.packageName }
            .sortedByDescending { it.lastUsed }
            .also { Log.i(TAG, "watch next: ${it.size}") }

    /** The apps that publish something (for Settings), with their channels. */
    fun byApp(ctx: Context) = channels(ctx).groupBy { it.pkg }

    /** Opens a program in its app (its own intent), else the app. */
    fun open(ctx: Context, p: Program) {
        val i = p.intent?.let { runCatching { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }.getOrNull() }
            ?: ctx.packageManager.getLeanbackLaunchIntentForPackage(p.pkg) ?: ctx.packageManager.getLaunchIntentForPackage(p.pkg)
            ?: return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { PanePlay.openApp(ctx, i) }.onFailure {
            Log.w(TAG, "open ${p.title}: $it")
            runCatching { ctx.startActivity(i) }
        }
    }
}
