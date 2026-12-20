package online.ghostnode.tvlauncher

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * YouTube Music's own plugin: the same SmartTube library build as the YouTube plugin, published
 * apart ("ymplugin-N") and updated the same way. It plays the songs. By default it shares the
 * YouTube plugin's sign-in; with "Separate YouTube Music account" on it keeps its own (signed in
 * on its own, at youtube.com/activate).
 */
object MusicPlugin : PluginHost("ymplugin", "GhostMusic", "YouTube Music plugin") {
    override fun space(ctx: Context): String? = if (Prefs(ctx).ytmSeparate) "ytm" else null
    fun play(ctx: Context, videoId: String) = call(ctx, "play", videoId)
    fun sponsor(ctx: Context, videoId: String, categories: String) = call(ctx, "sponsor", videoId, categories)
    fun history(ctx: Context, videoId: String, positionMs: Long) = call(ctx, "history", videoId, positionMs)
    fun rate(ctx: Context, videoId: String, what: String) = call(ctx, "rate", videoId, what)
}

/**
 * YouTube Music, for Ghost TV's own music screens. Two halves, because Google lets a TV sign-in
 * into YouTube's TV pages only:
 *  - your music (recommendations and mixes, listen again, your playlists, liked songs) comes
 *    from YouTube's TV pages, signed in through the plugin (the token never leaves it);
 *  - everything public (YouTube Music's Home shelves, Explore, charts, moods, search, artists,
 *    albums, the up-next queue and lyrics) comes from YouTube Music itself, without an account.
 * Every call blocks (network): call off the main thread.
 */
object YtMusic {
    private const val TAG = "GhostMusic"

    /** A song, video, album, playlist, artist or mood/genre, as one card or list row. */
    data class Item(
        val kind: String,               // song, video, album, playlist, artist, mood
        val title: String,
        val subtitle: String = "",
        val thumb: String? = null,
        val videoId: String? = null,
        val playlistId: String? = null,
        val browseId: String? = null,
        val params: String? = null,
        val durationMs: Long = 0,
        val artist: String = "",
        val album: String = "",
    ) {
        val playable get() = videoId != null
        fun toJson(): JSONObject = JSONObject().put("kind", kind).put("title", title).put("subtitle", subtitle).put("thumb", thumb)
            .put("videoId", videoId).put("playlistId", playlistId).put("browseId", browseId).put("params", params)
            .put("durationMs", durationMs).put("artist", artist).put("album", album)
        companion object {
            fun of(o: JSONObject) = Item(o.optString("kind"), o.optString("title"), o.optString("subtitle"), o.optString("thumb").n(),
                o.optString("videoId").n(), o.optString("playlistId").n(), o.optString("browseId").n(), o.optString("params").n(),
                o.optLong("durationMs"), o.optString("artist"), o.optString("album"))
            private fun String.n() = takeIf { it.isNotBlank() && it != "null" }
        }
    }

    data class Shelf(val title: String, val items: List<Item>, val subtitle: String = "")

    /** A page: an album, playlist, artist or mood, with its header and shelves. */
    data class Page(val title: String, val subtitle: String, val thumb: String?, val shelves: List<Shelf>,
                    val playlistId: String? = null, val description: String = "")

    // ---- Requests ------------------------------------------------------------------------

    private const val WEB_VERSION = "1.20241211.01.00"
    private fun webContext() = JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", WEB_VERSION)
        .put("hl", java.util.Locale.getDefault().language.ifBlank { "en" }).put("gl", java.util.Locale.getDefault().country.ifBlank { "US" }))
    private fun tvContext() = JSONObject().put("client", JSONObject().put("clientName", "TVHTML5").put("clientVersion", "7.20241211.14.00")
        .put("hl", java.util.Locale.getDefault().language.ifBlank { "en" }).put("gl", java.util.Locale.getDefault().country.ifBlank { "US" }))

    /** YouTube Music's public API (no account, no token). */
    private fun web(endpoint: String, body: JSONObject): JSONObject {
        body.put("context", webContext())
        val c = URL("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false").openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000; c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Origin", "https://music.youtube.com"); c.setRequestProperty("Referer", "https://music.youtube.com/")
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
        c.setRequestProperty("X-YouTube-Client-Name", "67"); c.setRequestProperty("X-YouTube-Client-Version", WEB_VERSION)
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) error("YouTube Music answered $code")
            return JSONObject(text)
        } finally { c.disconnect() }
    }

    /**
     * YouTube's TV pages, signed in with your account (through the plugin that holds it: the
     * YouTube plugin when the accounts are shared, the music plugin when they're separate).
     */
    private fun tv(ctx: Context, endpoint: String, body: JSONObject): JSONObject {
        body.put("context", tvContext())
        val host: PluginHost = if (!Prefs(ctx).ytmSeparate && YouTubePlugin.installedCode(ctx) > 0) YouTubePlugin else MusicPlugin
        val r = host.raw(ctx, "https://www.youtube.com/youtubei/v1/$endpoint", body.toString())
        r.optString("error").takeIf { it.isNotBlank() }?.let { error(it) }
        if (r.optInt("code") !in 200..299) error("YouTube answered ${r.optInt("code")}")
        return JSONObject(r.optString("body"))
    }

    /** The plugin that signs music requests, and whether it's signed in. */
    fun account(ctx: Context): JSONObject {
        val host: PluginHost = if (!Prefs(ctx).ytmSeparate && YouTubePlugin.installedCode(ctx) > 0) YouTubePlugin else MusicPlugin
        return host.signInState(ctx)
    }

    // ---- Pages ---------------------------------------------------------------------------

    /** Home: your recommendations, mixes and listen again (signed in), then YouTube Music's own shelves. */
    fun home(ctx: Context): List<Shelf> {
        val out = ArrayList<Shelf>()
        runCatching { tvShelves(tv(ctx, "browse", JSONObject().put("browseId", "FEtopics_music"))) }
            .onSuccess { s -> s.forEachIndexed { i, sh -> out += if (sh.title.isBlank()) sh.copy(title = if (i == 0) "Quick picks" else "For you") else sh } }
            .onFailure { Log.i(TAG, "home (signed): ${it.message}") }
        runCatching { tvShelves(tv(ctx, "browse", JSONObject().put("browseId", "FEmusic_last_played"))) }
            .onSuccess { s -> s.flatMap { it.items }.distinctBy { it.videoId ?: it.browseId }.takeIf { it.isNotEmpty() }?.let { out += Shelf("Listen again", it.take(40)) } }
        runCatching { webShelves(web("browse", JSONObject().put("browseId", "FEmusic_home"))) }
            .onSuccess { out += it }.onFailure { Log.w(TAG, "home (public)", it) }
        return out.filter { it.items.isNotEmpty() }
    }

    /** Quick picks for Home's YouTube Music row: songs first. */
    fun quickPicks(ctx: Context): List<Item> = home(ctx).flatMap { it.items }.distinctBy { it.videoId ?: it.browseId }.take(30)

    fun explore(): List<Shelf> = webShelves(web("browse", JSONObject().put("browseId", "FEmusic_explore"))).filter { it.items.isNotEmpty() }
    fun charts(): List<Shelf> = webShelves(web("browse", JSONObject().put("browseId", "FEmusic_charts"))).filter { it.items.isNotEmpty() }
    fun moods(): List<Shelf> = webShelves(web("browse", JSONObject().put("browseId", "FEmusic_moods_and_genres"))).filter { it.items.isNotEmpty() }

    /** Your library: playlists (Liked Music first), then what you played lately. */
    fun library(ctx: Context): List<Shelf> {
        val out = ArrayList<Shelf>()
        runCatching { tvShelves(tv(ctx, "browse", JSONObject().put("browseId", "FEmusic_liked_playlists"))) }
            .onSuccess { s -> s.flatMap { it.items }.takeIf { it.isNotEmpty() }?.let { out += Shelf("Playlists", it) } }
            .onFailure { Log.i(TAG, "library: ${it.message}") }
        runCatching { tvShelves(tv(ctx, "browse", JSONObject().put("browseId", "VLLM"))) }
            .onSuccess { s -> s.flatMap { it.items }.filter { it.playable }.takeIf { it.isNotEmpty() }?.let { out += Shelf("Liked songs", it) } }
        runCatching { tvShelves(tv(ctx, "browse", JSONObject().put("browseId", "FEmusic_last_played"))) }
            .onSuccess { s -> s.flatMap { it.items }.takeIf { it.isNotEmpty() }?.let { out += Shelf("Recently played", it) } }
        return out
    }

    /** Search: YouTube Music's own results (top result, songs, videos, albums, artists, playlists). */
    fun search(query: String, filter: String? = null): List<Shelf> {
        val params = when (filter) {
            "songs" -> "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"; "videos" -> "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"
            "albums" -> "EgWKAQIYAWoKEAkQAxAEEAoQBQ%3D%3D"; "artists" -> "EgWKAQIgAWoKEAkQAxAEEAoQBQ%3D%3D"
            "playlists" -> "EgeKAQQoAEABagoQAxAEEAoQCRAF"; else -> null
        }
        val b = JSONObject().put("query", query); if (params != null) b.put("params", java.net.URLDecoder.decode(params, "UTF-8"))
        return webShelves(web("search", b)).filter { it.items.isNotEmpty() }
    }

    /** An album, playlist, artist or mood page. Your own playlists (and Liked Music) come signed in. */
    fun page(ctx: Context, browseId: String, params: String? = null): Page {
        val mine = browseId == "VLLM" || (browseId.startsWith("VLPL") || browseId.startsWith("VLLR") || browseId.startsWith("VLRD") || browseId.startsWith("VLSE"))
        if (mine) {
            runCatching {
                val r = tv(ctx, "browse", JSONObject().put("browseId", browseId))
                val shelves = tvShelves(r)
                if (shelves.any { it.items.isNotEmpty() }) {
                    val t = Regex("\"title\":\\{\"simpleText\":\"([^\"]+)\"").find(r.toString())?.groupValues?.get(1) ?: if (browseId == "VLLM") "Liked Music" else ""
                    return Page(t, "", shelves.flatMap { it.items }.firstOrNull()?.thumb, listOf(Shelf("", shelves.flatMap { it.items }.filter { it.playable })),
                        playlistId = browseId.removePrefix("VL"))
                }
            }.onFailure { Log.i(TAG, "page $browseId (signed): ${it.message}") }
        }
        val b = JSONObject().put("browseId", browseId); if (params != null) b.put("params", params)
        val r = web("browse", b)
        val hdr = findFirst(r, setOf("musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer", "musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer", "musicHeaderRenderer"))
        val title = hdr?.let { text(it.optJSONObject("title")) }.orEmpty()
        val sub = hdr?.let { listOf(text(it.optJSONObject("subtitle")), text(it.optJSONObject("straplineTextOne")), text(it.optJSONObject("secondSubtitle"))).filter { s -> s.isNotBlank() }.joinToString(" · ") }.orEmpty()
        val desc = hdr?.let { h -> h.optJSONObject("description")?.let { d -> findFirst(d, setOf("musicDescriptionShelfRenderer"))?.let { text(it.optJSONObject("description")) } ?: text(d) } }.orEmpty()
        val thumb = hdr?.let { bestThumb(it) }
        val shelves = webShelves(r).filter { it.items.isNotEmpty() }
        // Albums list their songs without art: give them the album's.
        val fixed = shelves.map { s -> s.copy(items = s.items.map { if (it.thumb == null && thumb != null) it.copy(thumb = thumb, album = it.album.ifBlank { title }) else it }) }
        val pl = Regex("\"playlistId\":\"((?:OLAK5uy_|PL|RD|VL)[A-Za-z0-9_-]+)\"").find(r.toString())?.groupValues?.get(1)?.removePrefix("VL")
        return Page(title, sub, thumb, fixed, pl, desc)
    }

    // ---- Playing -------------------------------------------------------------------------

    class Next(val queue: List<Item>, val lyricsId: String?, val relatedId: String?, val continuation: String?)

    /**
     * The queue YouTube Music plays for [videoId]: the playlist / album it's in ([playlistId]),
     * or its radio (a mix of songs like it). Also the ids of its lyrics and related pages.
     */
    fun next(videoId: String?, playlistId: String?, params: String? = null): Next {
        val b = JSONObject().put("enablePersistentPlaylistPanel", true).put("isAudioOnly", true).put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        if (videoId != null) b.put("videoId", videoId)
        b.put("playlistId", playlistId ?: ("RDAMVM" + (videoId ?: "")))
        if (params != null) b.put("params", params)
        val r = web("next", b)
        val panel = findFirst(r, setOf("playlistPanelRenderer"))
        val queue = panel?.optJSONArray("contents")?.let { panelItems(it) }.orEmpty()
        val tabs = findFirst(r, setOf("watchNextTabbedResultsRenderer"))?.optJSONArray("tabs")
        var lyrics: String? = null; var related: String? = null
        if (tabs != null) for (i in 0 until tabs.length()) {
            val t = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
            val id = t.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("browseId") ?: continue
            if (t.optBoolean("unselectable")) continue
            if (id.startsWith("MPLY")) lyrics = id else if (id.startsWith("MPTRt")) related = id
        }
        val cont = panel?.optJSONArray("continuations")?.optJSONObject(0)?.let {
            it.optJSONObject("nextRadioContinuationData") ?: it.optJSONObject("nextContinuationData") }?.optString("continuation")
        return Next(queue, lyrics, related, cont?.takeIf { it.isNotBlank() })
    }

    /** More of a radio queue. */
    fun nextMore(continuation: String): Next {
        val r = web("next", JSONObject().put("continuation", continuation).put("enablePersistentPlaylistPanel", true).put("isAudioOnly", true))
        val panel = findFirst(r, setOf("playlistPanelContinuation", "playlistPanelRenderer"))
        val queue = panel?.optJSONArray("contents")?.let { panelItems(it) }.orEmpty()
        val cont = panel?.optJSONArray("continuations")?.optJSONObject(0)?.let {
            it.optJSONObject("nextRadioContinuationData") ?: it.optJSONObject("nextContinuationData") }?.optString("continuation")
        return Next(queue, null, null, cont?.takeIf { it.isNotBlank() })
    }

    /** The lyrics lines: timed (ms, line) when found, else plain lines with ms = -1. And where they're from. */
    class Lyrics(val lines: List<Pair<Long, String>>, val timed: Boolean, val source: String)

    /**
     * Lyrics for a song: timed ones from LRCLIB (the open lyrics database) when it has the song,
     * else YouTube Music's own (plain, as YouTube Music shows them). Null: none.
     */
    fun lyrics(item: Item, lyricsId: String?, durationMs: Long): Lyrics? {
        runCatching { lrclib(item, durationMs) }.onFailure { Log.i(TAG, "lrclib: ${it.message}") }.getOrNull()?.let { return it }
        if (lyricsId == null) return null
        return runCatching {
            val r = web("browse", JSONObject().put("browseId", lyricsId))
            val shelf = findFirst(r, setOf("musicDescriptionShelfRenderer")) ?: return null
            val t = text(shelf.optJSONObject("description")).takeIf { it.isNotBlank() } ?: return null
            Lyrics(t.lines().map { -1L to it }, false, text(shelf.optJSONObject("footer")).ifBlank { "YouTube Music" })
        }.getOrNull()
    }

    private fun lrclib(item: Item, durationMs: Long): Lyrics? {
        val artist = item.artist.ifBlank { item.subtitle.substringBefore(" • ").substringBefore(" · ") }
        val title = item.title.replace(Regex("\\s*[\\(\\[](official|lyric|audio|video|visualizer|hd|4k)[^\\)\\]]*[\\)\\]]", RegexOption.IGNORE_CASE), "").trim()
        fun get(u: String): String? {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "GhostTV (https://github.com/GG-GhostGaming/ghost-tv-launcher)")
            return try { if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null } finally { c.disconnect() }
        }
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val secs = durationMs / 1000
        var synced: String? = null; var plain: String? = null
        get("https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(title)}" + (if (secs > 0) "&duration=$secs" else ""))?.let { t ->
            val o = JSONObject(t); synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }; plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        }
        if (synced == null) get("https://lrclib.net/api/search?track_name=${enc(title)}&artist_name=${enc(artist)}")?.let { t ->
            val a = JSONArray(t)
            val best = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .filter { it.optString("syncedLyrics").let { s -> s.isNotBlank() && s != "null" } }
                .minByOrNull { if (secs > 0) kotlin.math.abs(it.optDouble("duration", 0.0) - secs) else 0.0 }
            if (best != null && (secs <= 0 || kotlin.math.abs(best.optDouble("duration", 0.0) - secs) < 6)) synced = best.optString("syncedLyrics")
        }
        synced?.let { s ->
            val re = Regex("^\\[(\\d+):(\\d+)(?:[.:](\\d+))?\\](.*)$")
            val lines = s.lines().mapNotNull { l -> re.find(l.trim())?.destructured?.let { (m, sec, frac, txt) ->
                val f = frac.ifBlank { "0" }; val fracMs = (f.padEnd(3, '0').take(3)).toLong()
                (m.toLong() * 60_000 + sec.toLong() * 1000 + fracMs) to txt.trim() } }
            if (lines.isNotEmpty()) return Lyrics(lines, true, "LRCLIB")
        }
        plain?.let { return Lyrics(it.lines().map { l -> -1L to l }, false, "LRCLIB") }
        return null
    }

    // ---- Parsing: YouTube Music (web) ------------------------------------------------------

    private val SHELF_KEYS = setOf("musicCarouselShelfRenderer", "musicShelfRenderer", "musicPlaylistShelfRenderer", "gridRenderer",
        "musicCardShelfRenderer", "musicImmersiveCarouselShelfRenderer")

    private fun webShelves(root: JSONObject): List<Shelf> {
        val out = ArrayList<Shelf>()
        walk(root) { key, o ->
            if (key !in SHELF_KEYS) return@walk false
            val hdr = o.optJSONObject("header")
            var title = hdr?.let { h -> findFirst(h, setOf("musicCarouselShelfBasicHeaderRenderer", "gridHeaderRenderer", "musicCardShelfHeaderBasicRenderer"))?.let { text(it.optJSONObject("title")) } }
                ?: text(o.optJSONObject("title"))
            val items = ArrayList<Item>()
            if (key == "musicCardShelfRenderer") {   // search's top result
                title = title.ifBlank { "Top result" }
                cardItem(o)?.let { items += it }
            }
            val list = o.optJSONArray("contents") ?: o.optJSONArray("items")
            if (list != null) for (i in 0 until list.length()) list.optJSONObject(i)?.let { webItem(it) }?.let { items += it }
            out += Shelf(title, items)
            true
        }
        return out
    }

    private fun webItem(w: JSONObject): Item? {
        w.optJSONObject("musicTwoRowItemRenderer")?.let { r ->
            val nav = r.optJSONObject("navigationEndpoint")
            val title = text(r.optJSONObject("title")); val sub = text(r.optJSONObject("subtitle"))
            val thumb = bestThumb(r.optJSONObject("thumbnailRenderer") ?: r)
            nav?.optJSONObject("watchEndpoint")?.let { we ->
                return Item(if (sub.startsWith("Video") || r.optString("aspectRatio").contains("16")) "video" else "song", title, sub, thumb,
                    videoId = we.optString("videoId").ifBlank { null }, playlistId = we.optString("playlistId").ifBlank { null }, artist = sub.substringAfter(" • ").substringBefore(" • "))
            }
            nav?.optJSONObject("browseEndpoint")?.let { be ->
                val id = be.optString("browseId")
                val type = be.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                return Item(kindOf(type, id), title, sub, thumb, browseId = id, params = be.optString("params").ifBlank { null })
            }
            return null
        }
        w.optJSONObject("musicResponsiveListItemRenderer")?.let { r ->
            val cols = r.optJSONArray("flexColumns")
            fun col(i: Int) = cols?.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
            val title = text(col(0))
            val c1 = col(1)
            val subParts = (1 until (cols?.length() ?: 1)).map { text(col(it)) }.filter { it.isNotBlank() }
            val sub = subParts.joinToString(" • ")
            val thumb = bestThumb(r.optJSONObject("thumbnail") ?: r)
            val vid = r.optJSONObject("playlistItemData")?.optString("videoId")?.ifBlank { null }
                ?: findFirst(r.optJSONObject("overlay") ?: JSONObject(), setOf("watchEndpoint"))?.optString("videoId")?.ifBlank { null }
            val fixed = r.optJSONArray("fixedColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.optJSONObject("text")
            val dur = parseDuration(text(fixed).ifBlank { subParts.lastOrNull { Regex("^\\d+:\\d{2}(:\\d{2})?$").matches(it) }.orEmpty() })
            // Artist and album out of the runs that link to them.
            var artist = ""; var album = ""
            c1?.optJSONArray("runs")?.let { runs -> for (i in 0 until runs.length()) {
                val run = runs.optJSONObject(i) ?: continue
                val pt = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                if (pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL") { if (artist.isBlank()) artist = run.optString("text") }
                else if (pt == "MUSIC_PAGE_TYPE_ALBUM") album = run.optString("text")
            } }
            for (i in 2 until (cols?.length() ?: 0)) col(i)?.optJSONArray("runs")?.optJSONObject(0)?.let { run ->
                val pt = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                if (pt == "MUSIC_PAGE_TYPE_ALBUM") album = run.optString("text")
            }
            if (artist.isBlank()) artist = subParts.firstOrNull { !it.startsWith("Song") && !it.startsWith("Video") }.orEmpty().substringBefore(" • ")
            if (vid != null) {
                val isVideo = sub.startsWith("Video") || r.optJSONObject("thumbnail")?.toString()?.contains("i.ytimg.com") == true
                return Item(if (isVideo) "video" else "song", title, sub, thumb, videoId = vid, durationMs = dur, artist = artist, album = album)
            }
            r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.let { be ->
                val id = be.optString("browseId")
                val type = be.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                return Item(kindOf(type, id), title, sub, thumb, browseId = id, params = be.optString("params").ifBlank { null })
            }
            return null
        }
        w.optJSONObject("musicNavigationButtonRenderer")?.let { r ->
            val be = r.optJSONObject("clickCommand")?.optJSONObject("browseEndpoint") ?: return null
            val color = r.optJSONObject("solid")?.optLong("leftStripeColor") ?: 0L
            return Item("mood", text(r.optJSONObject("buttonText")), "", null, browseId = be.optString("browseId"), params = be.optString("params").ifBlank { null },
                album = if (color != 0L) color.toString() else "")
        }
        return null
    }

    private fun cardItem(r: JSONObject): Item? {
        val title = text(r.optJSONObject("title")); val sub = text(r.optJSONObject("subtitle"))
        val thumb = bestThumb(r.optJSONObject("thumbnail") ?: r)
        val nav = r.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
            ?: r.optJSONObject("onTap")
        nav?.optJSONObject("watchEndpoint")?.let { return Item(if (sub.startsWith("Video")) "video" else "song", title, sub, thumb, videoId = it.optString("videoId"),
            artist = sub.split(" • ").getOrNull(1).orEmpty()) }
        nav?.optJSONObject("browseEndpoint")?.let { be ->
            val type = be.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
            return Item(kindOf(type, be.optString("browseId")), title, sub, thumb, browseId = be.optString("browseId"))
        }
        return null
    }

    private fun panelItems(a: JSONArray): List<Item> = (0 until a.length()).mapNotNull { i ->
        val w = a.optJSONObject(i) ?: return@mapNotNull null
        val r = w.optJSONObject("playlistPanelVideoRenderer")
            ?: w.optJSONObject("playlistPanelVideoWrapperRenderer")?.optJSONObject("primaryRenderer")?.optJSONObject("playlistPanelVideoRenderer")
            ?: return@mapNotNull null
        val by = r.optJSONObject("longBylineText")
        var artist = ""; var album = ""
        by?.optJSONArray("runs")?.let { runs -> for (k in 0 until runs.length()) {
            val run = runs.optJSONObject(k) ?: continue
            val pt = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
            if (pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL") { if (artist.isBlank()) artist = run.optString("text") }
            else if (pt == "MUSIC_PAGE_TYPE_ALBUM") album = run.optString("text")
        } }
        val sub = text(by)
        if (artist.isBlank()) artist = sub.substringBefore(" • ")
        val vid = r.optString("videoId").ifBlank { return@mapNotNull null }
        Item("song", text(r.optJSONObject("title")), sub, bestThumb(r), videoId = vid,
            playlistId = r.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("playlistId")?.ifBlank { null },
            durationMs = parseDuration(text(r.optJSONObject("lengthText"))), artist = artist, album = album)
    }

    private fun kindOf(pageType: String, id: String) = when {
        pageType.contains("ALBUM") || id.startsWith("MPRE") -> "album"
        pageType.contains("ARTIST") || pageType.contains("USER_CHANNEL") || id.startsWith("UC") -> "artist"
        pageType.contains("PLAYLIST") || id.startsWith("VL") -> "playlist"
        id.startsWith("FEmusic_moods") || pageType.contains("CATEGORY") -> "mood"
        else -> "playlist"
    }

    // ---- Parsing: YouTube's TV pages (your music) ------------------------------------------

    private fun tvShelves(root: JSONObject): List<Shelf> {
        val out = ArrayList<Shelf>()
        walk(root) { key, o ->
            if (key != "shelfRenderer" && key != "gridRenderer" && key != "playlistVideoListRenderer") return@walk false
            val title = o.optJSONObject("headerRenderer")?.let { h -> findFirst(h, setOf("shelfHeaderRenderer"))?.let { text(it.optJSONObject("title")) } }
                ?: o.optJSONObject("header")?.let { h -> text(findFirst(h, setOf("gridHeaderRenderer"))?.optJSONObject("title")) } ?: ""
            val items = ArrayList<Item>()
            walk(o) { k, t -> if (k == "tileRenderer") { tvItem(t)?.let { items += it }; true } else false }
            out += Shelf(title, items)
            true
        }
        return out
    }

    private fun tvItem(t: JSONObject): Item? {
        val md = t.optJSONObject("metadata")?.optJSONObject("tileMetadataRenderer")
        val title = text(md?.optJSONObject("title"))
        val lines = ArrayList<String>()
        md?.optJSONArray("lines")?.let { ls -> for (i in 0 until ls.length()) {
            val items = ls.optJSONObject(i)?.optJSONObject("lineRenderer")?.optJSONArray("items") ?: continue
            for (k in 0 until items.length()) text(items.optJSONObject(k)?.optJSONObject("lineItemRenderer")?.optJSONObject("text")).trim()
                .takeIf { it.isNotBlank() && it != "•" }?.let { lines += it }
        } }
        val header = t.optJSONObject("header")?.optJSONObject("tileHeaderRenderer")
        val thumb = header?.let { bestThumb(it) }
        val time = header?.optJSONArray("thumbnailOverlays")?.let { ov -> (0 until ov.length()).firstNotNullOfOrNull {
            ov.optJSONObject(it)?.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let { s -> text(s.optJSONObject("text")) } } }.orEmpty()
        val cmd = t.optJSONObject("onSelectCommand") ?: return null
        val we = findFirst(cmd, setOf("watchEndpoint"))
        val be = findFirst(cmd, setOf("browseEndpoint"))
        val sub = lines.joinToString(" • ")
        val artist = lines.firstOrNull { !Regex("^[\\d.,]+[KMB]? (views|songs|plays)|^\\d+:\\d{2}").containsMatchIn(it) }.orEmpty()
        if (we != null && we.optString("videoId").isNotBlank())
            return Item("song", title, sub, thumb, videoId = we.optString("videoId"), playlistId = we.optString("playlistId").ifBlank { null },
                durationMs = parseDuration(time), artist = artist)
        if (be != null) {
            val id = be.optString("browseId")
            val type = be.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
            return Item(kindOf(type, id), title, sub, thumb, browseId = id)
        }
        if (t.optString("contentType") == "TILE_CONTENT_TYPE_VIDEO") return Item("song", title, sub, thumb, videoId = t.optString("contentId"), artist = artist)
        return null
    }

    // ---- Helpers ----------------------------------------------------------------------------

    /** Depth-first walk over JSON objects; [f] returns true when it handled a node (don't descend). */
    private fun walk(o: Any?, f: (String, JSONObject) -> Boolean) {
        when (o) {
            is JSONObject -> { val keys = o.keys(); while (keys.hasNext()) { val k = keys.next(); val v = o.opt(k)
                if (v is JSONObject && f(k, v)) continue
                walk(v, f) } }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), f)
        }
    }

    private fun findFirst(o: Any?, keys: Set<String>): JSONObject? {
        var hit: JSONObject? = null
        walk(o) { k, v -> if (hit == null && k in keys) { hit = v; true } else hit != null }
        return hit
    }

    /** A text object's words: simpleText, or its runs joined. */
    fun text(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    /** The largest picture under [o]; YouTube Music's own art asked for big. */
    private fun bestThumb(o: JSONObject): String? {
        val a = findFirst(o, setOf("thumbnail", "musicThumbnailRenderer", "croppedSquareThumbnailRenderer"))?.let { t -> t.optJSONArray("thumbnails") ?: t.optJSONObject("thumbnail")?.optJSONArray("thumbnails") }
            ?: o.optJSONArray("thumbnails") ?: return null
        val url = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.maxByOrNull { it.optInt("width") }?.optString("url") ?: return null
        return big(url)
    }

    /** Ask YouTube Music's picture server for a big square (its URLs carry the size). */
    fun big(url: String?, px: Int = 1080): String? {
        if (url == null) return null
        val u = if (url.startsWith("//")) "https:$url" else url
        return if (u.contains("googleusercontent.com") || u.contains("ggpht.com")) u.replace(Regex("=w\\d+-h\\d+.*$|=s\\d+.*$"), "=w$px-h$px-l90-rj") else u
    }

    private fun parseDuration(s: String): Long {
        val p = s.trim().split(':').mapNotNull { it.toLongOrNull() }
        if (p.isEmpty() || p.size > 3 || !s.contains(':')) return 0
        return p.fold(0L) { acc, v -> acc * 60 + v } * 1000
    }

    // ---- Links -------------------------------------------------------------------------------

    /** What a music.youtube.com link opens: ("play", videoId, list) or ("page", browseId, null). Null: not a music link. */
    fun link(link: String?): Triple<String, String, String?>? {
        val u = runCatching { android.net.Uri.parse(link?.trim() ?: return null) }.getOrNull() ?: return null
        if (u.host?.lowercase() != "music.youtube.com") return null
        val seg = u.pathSegments ?: emptyList()
        val list = u.getQueryParameter("list")
        return when (seg.firstOrNull()) {
            "watch" -> u.getQueryParameter("v")?.let { Triple("play", it, list) } ?: list?.let { Triple("page", "VL$it", null) }
            "playlist" -> list?.let { Triple("page", "VL$it", null) }
            "browse" -> seg.getOrNull(1)?.let { Triple("page", it, null) }
            "channel" -> seg.getOrNull(1)?.let { Triple("page", it, null) }
            else -> null
        }
    }
}
