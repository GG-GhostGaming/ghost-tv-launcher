package online.ghostnode.tvlauncher

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder

/** Minimal Jellyfin REST client (no SDK: keeps the APK small and start fast). All calls block. */
class Jellyfin(private val prefs: Prefs) {
    companion object { private const val TAG = "GhostJellyfin" }

    data class Trickplay(val width: Int, val height: Int, val tileW: Int, val tileH: Int, val count: Int, val intervalMs: Int, val sourceId: String)

    data class Item(
        val id: String, val name: String, val type: String,
        val seriesName: String?, val overview: String?, val year: Int?,
        val runTimeTicks: Long, val positionTicks: Long, val played: Boolean,
        val season: Int?, val episode: Int?,
        val primaryTag: String?, val thumbTag: String?, val backdropTag: String?,
        val seriesId: String?, val parentBackdropId: String?, val parentBackdropTag: String?,
        val parentThumbId: String?, val parentThumbTag: String?,
        val trickplay: Trickplay?,
        val localTrailers: Int = 0,
        val rating: Float? = null,
        val favorite: Boolean = false,
        val chapters: List<Chapter> = emptyList(),
        val logoTag: String? = null, val parentLogoId: String? = null, val parentLogoTag: String? = null,
        val officialRating: String? = null, val criticRating: Int? = null,
        val genres: List<String> = emptyList(),
        val lastPlayed: Long = 0,   // epoch ms, 0 = never
    ) {
        val title: String get() = seriesName ?: name
        val subtitle: String get() = when {
            type == "Episode" && season != null && episode != null -> "S$season:E$episode · $name"
            year != null -> year.toString()
            else -> type
        }
        val progress: Float get() = if (runTimeTicks > 0) (positionTicks.toFloat() / runTimeTicks).coerceIn(0f, 1f) else 0f
    }

    data class Server(val name: String, val address: String)
    data class Chapter(val name: String, val startMs: Long)
    /** A library ("view") on the server: Movies, Shows, ... */
    data class Library(val id: String, val name: String, val type: String, val primaryTag: String?)

    val server get() = prefs.jfServer
    val signedIn get() = prefs.jfServer.isNotBlank() && prefs.jfToken.isNotBlank() && prefs.jfUserId.isNotBlank()

    /** "MediaBrowser ..., Token=" header. This server rejects ?api_key= on most endpoints (HLS included). */
    fun authHeader(): String {
        val base = "MediaBrowser Client=\"Ghost TV\", Device=\"TCL G10\", DeviceId=\"${prefs.deviceId}\", Version=\"0.3\""
        return if (prefs.jfToken.isNotBlank()) "$base, Token=\"${prefs.jfToken}\"" else base
    }

    private fun call(method: String, path: String, body: JSONObject? = null, base: String = server): String? {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 5000; c.readTimeout = 10000
        c.setRequestProperty("Authorization", authHeader())
        c.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            if (code !in 200..299) { Log.w(TAG, "$method $path -> $code"); return null }
            return c.inputStream.bufferedReader().readText()
        } catch (t: Throwable) {
            Log.w(TAG, "$method $path failed: ${t.message}"); return null
        } finally { c.disconnect() }
    }

    // ---- Discovery + login -------------------------------------------------

    /** UDP broadcast on port 7359, the standard Jellyfin discovery protocol. */
    fun discover(timeoutMs: Int = 2500): List<Server> {
        val found = LinkedHashMap<String, Server>()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = timeoutMs
                val msg = "Who is JellyfinServer?".toByteArray()
                s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), 7359))
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { break }
                    val o = JSONObject(String(p.data, 0, p.length))
                    val addr = o.optString("Address").trimEnd('/')
                    if (addr.isNotBlank()) found[addr] = Server(o.optString("Name", addr), addr)
                }
            }
        } catch (t: Throwable) { Log.w(TAG, "discover failed", t) }
        return found.values.toList()
    }

    private fun saveAuth(base: String, json: String?): Boolean {
        val o = JSONObject(json ?: return false)
        val token = o.optString("AccessToken"); val user = o.optJSONObject("User") ?: return false
        if (token.isBlank()) return false
        prefs.jfServer = base; prefs.jfToken = token
        prefs.jfUserId = user.optString("Id"); prefs.jfUserName = user.optString("Name")
        return true
    }

    fun login(base: String, user: String, pw: String): Boolean {
        prefs.jfToken = ""
        val b = base.trimEnd('/')
        return saveAuth(b, call("POST", "/Users/AuthenticateByName", JSONObject().put("Username", user).put("Pw", pw), base = b))
    }

    /** Quick Connect: returns (secret, code) to show on screen, or null if disabled on the server. */
    fun quickConnectStart(base: String): Pair<String, String>? {
        prefs.jfToken = ""
        val o = JSONObject(call("POST", "/QuickConnect/Initiate", base = base.trimEnd('/')) ?: return null)
        return o.optString("Secret") to o.optString("Code")
    }

    /** Poll until the user approves on another device. */
    fun quickConnectPoll(base: String, secret: String): Boolean {
        val b = base.trimEnd('/')
        val st = JSONObject(call("GET", "/QuickConnect/Connect?secret=$secret", base = b) ?: return false)
        if (!st.optBoolean("Authenticated")) return false
        return saveAuth(b, call("POST", "/Users/AuthenticateWithQuickConnect", JSONObject().put("Secret", secret), base = b))
    }

    fun signOut() { prefs.jfToken = ""; prefs.jfUserId = "" }

    // ---- Content -----------------------------------------------------------

    private val fields = "Overview,ProductionYear,Trickplay,PrimaryImageAspectRatio,LocalTrailerCount,CommunityRating,Genres"

    private fun parse(o: JSONObject): Item {
        val ud = o.optJSONObject("UserData")
        val tags = o.optJSONObject("ImageTags")
        val bd = o.optJSONArray("BackdropImageTags")
        val pbd = o.optJSONArray("ParentBackdropImageTags")
        var tp: Trickplay? = null
        o.optJSONObject("Trickplay")?.let { all ->
            val src = all.keys().asSequence().firstOrNull()
            val byW = src?.let { all.optJSONObject(it) }
            val w = byW?.keys()?.asSequence()?.mapNotNull { it.toIntOrNull() }?.minOrNull()
            val t = w?.let { byW.optJSONObject(it.toString()) }
            if (t != null) tp = Trickplay(t.optInt("Width"), t.optInt("Height"), t.optInt("TileWidth"), t.optInt("TileHeight"),
                t.optInt("ThumbnailCount"), t.optInt("Interval", 10000), src)
        }
        return Item(
            id = o.optString("Id"), name = o.optString("Name"), type = o.optString("Type"),
            seriesName = o.optString("SeriesName").ifBlank { null }, overview = o.optString("Overview").ifBlank { null },
            year = o.optInt("ProductionYear").takeIf { it > 0 },
            runTimeTicks = o.optLong("RunTimeTicks"), positionTicks = ud?.optLong("PlaybackPositionTicks") ?: 0,
            played = ud?.optBoolean("Played") ?: false,
            season = o.optInt("ParentIndexNumber", -1).takeIf { it >= 0 }, episode = o.optInt("IndexNumber", -1).takeIf { it >= 0 },
            primaryTag = tags?.optString("Primary")?.ifBlank { null }, thumbTag = tags?.optString("Thumb")?.ifBlank { null },
            backdropTag = if (bd != null && bd.length() > 0) bd.getString(0) else null,
            seriesId = o.optString("SeriesId").ifBlank { null },
            parentBackdropId = o.optString("ParentBackdropItemId").ifBlank { null },
            parentBackdropTag = if (pbd != null && pbd.length() > 0) pbd.getString(0) else null,
            parentThumbId = o.optString("ParentThumbItemId").ifBlank { null },
            parentThumbTag = o.optString("ParentThumbImageTag").ifBlank { null },
            trickplay = tp,
            localTrailers = o.optInt("LocalTrailerCount"),
            rating = o.optDouble("CommunityRating", Double.NaN).takeIf { !it.isNaN() }?.toFloat(),
            favorite = ud?.optBoolean("IsFavorite") ?: false,
            chapters = o.optJSONArray("Chapters")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                .map { Chapter(it.optString("Name"), it.optLong("StartPositionTicks") / 10_000) } } ?: emptyList(),
            logoTag = tags?.optString("Logo")?.ifBlank { null },
            parentLogoId = o.optString("ParentLogoItemId").ifBlank { null },
            parentLogoTag = o.optString("ParentLogoImageTag").ifBlank { null },
            officialRating = o.optString("OfficialRating").ifBlank { null },
            criticRating = o.optInt("CriticRating", -1).takeIf { it >= 0 },
            genres = o.optJSONArray("Genres")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            lastPlayed = ud?.optString("LastPlayedDate")?.ifBlank { null }?.let { d -> runCatching { java.time.Instant.parse(d).toEpochMilli() }.getOrNull() } ?: 0,
        )
    }

    private fun items(json: String?): List<Item> {
        if (json == null) return emptyList()
        val arr: JSONArray = if (json.trimStart().startsWith("[")) JSONArray(json) else JSONObject(json).optJSONArray("Items") ?: JSONArray()
        return (0 until arr.length()).map { parse(arr.getJSONObject(it)) }
    }

    fun resume() = items(call("GET", "/Users/${prefs.jfUserId}/Items/Resume?Limit=20&MediaTypes=Video&Fields=$fields&EnableImageTypes=Primary,Backdrop,Thumb,Logo"))
    fun nextUp() = items(call("GET", "/Shows/NextUp?UserId=${prefs.jfUserId}&Limit=30&Fields=$fields&EnableResumable=false&EnableRewatching=false"))

    /**
     * Continue watching, the way Jellyfin's Home combines it: things you're part way
     * through, plus the next episode of every show you're watching (Next Up), newest
     * first. A show already in the list with a half-watched episode isn't repeated.
     */
    fun continueWatching(): List<Item> {
        // The three questions at once: Home waits for the slowest, not for all of them in turn.
        fun <T> soon(f: () -> T) = java.util.concurrent.FutureTask(f).also { Thread(it).start() }
        val nextSoon = soon { nextUp() }
        val playedSoon = soon { items(call("GET", "/Users/${prefs.jfUserId}/Items?Recursive=true&IncludeItemTypes=Episode&Filters=IsPlayed" +
            "&SortBy=DatePlayed&SortOrder=Descending&Limit=200&EnableImageTypes=None")) }
        val resume = resume()
        val next = nextSoon.get()
        // When was each show last watched? (Next Up episodes themselves were never played.)
        val lastBySeries = HashMap<String, Long>()
        playedSoon.get()
            .forEach { e -> e.seriesId?.let { sid -> if (e.lastPlayed > (lastBySeries[sid] ?: 0)) lastBySeries[sid] = e.lastPlayed } }
        val inProgress = resume.mapNotNull { it.seriesId }.toSet()
        val ups = next.filter { it.seriesId !in inProgress }.map { it.copy(lastPlayed = lastBySeries[it.seriesId] ?: 0) }
        return (resume + ups).sortedByDescending { it.lastPlayed }.take(40)
    }
    fun latestMovies() = items(call("GET", "/Users/${prefs.jfUserId}/Items/Latest?Limit=20&IncludeItemTypes=Movie&Fields=$fields"))
    fun latestShows() = items(call("GET", "/Users/${prefs.jfUserId}/Items/Latest?Limit=20&IncludeItemTypes=Episode&GroupItems=true&Fields=$fields"))
    /** Recently added, all types (episodes grouped by show), newest first. */
    fun recentlyAdded() = items(call("GET", "/Users/${prefs.jfUserId}/Items/Latest?Limit=24&GroupItems=true&Fields=$fields"))
    fun favorites() = items(call("GET", "/Users/${prefs.jfUserId}/Items?Recursive=true&Filters=IsFavorite&IncludeItemTypes=Movie,Series,Episode&SortBy=DateCreated&SortOrder=Descending&Limit=24&Fields=$fields"))
    fun libraries(): List<Library> {
        val o = JSONObject(call("GET", "/Users/${prefs.jfUserId}/Views") ?: return emptyList())
        val a = o.optJSONArray("Items") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
            .filter { !prefs.hideLiveTv || it.optString("CollectionType") != "livetv" }.map {
            Library(it.optString("Id"), it.optString("Name"), it.optString("CollectionType"), it.optJSONObject("ImageTags")?.optString("Primary")?.ifBlank { null })
        }
    }
    fun libraryImageUrl(l: Library, w: Int = 400) = l.primaryTag?.let { "$server/Items/${l.id}/Images/Primary?maxWidth=$w&tag=$it&quality=85" }
    fun userImageUrl(w: Int = 256) = "$server/Users/${prefs.jfUserId}/Images/Primary?maxWidth=$w&quality=90"

    /** Previous and next episode around [i] (null when none or not an episode). */
    /** A media segment: Intro, Outro (credits), Recap, Preview or Commercial. */
    data class Segment(val type: String, val startMs: Long, val endMs: Long)

    /**
     * The item's media segments, from the server's Media Segments API (Jellyfin
     * 10.10+). Plugins such as Intro Skipper fill these in; the web player's
     * "Skip" button uses the same data.
     */
    fun segments(id: String): List<Segment> = runCatching {
        val a = JSONObject(call("GET", "/MediaSegments/$id") ?: return emptyList()).optJSONArray("Items") ?: return emptyList()
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { Segment(it.optString("Type"), it.optLong("StartTicks") / 10_000, it.optLong("EndTicks") / 10_000) }
            .filter { it.endMs > it.startMs }.sortedBy { it.startMs }
    }.getOrDefault(emptyList())

    fun adjacent(i: Item): Pair<Item?, Item?> {
        val sid = i.seriesId ?: return null to null
        val list = items(call("GET", "/Shows/$sid/Episodes?UserId=${prefs.jfUserId}&AdjacentTo=${i.id}&Fields=$fields"))
        val idx = list.indexOfFirst { it.id == i.id }
        if (idx < 0) return null to null
        return list.getOrNull(idx - 1) to list.getOrNull(idx + 1)
    }

    fun setFavorite(id: String, fav: Boolean) =
        call(if (fav) "POST" else "DELETE", "/Users/${prefs.jfUserId}/FavoriteItems/$id") != null

    fun randomVideos(limit: Int = 30) = items(call("GET",
        "/Users/${prefs.jfUserId}/Items?Recursive=true&IncludeItemTypes=Movie,Episode&SortBy=Random&Limit=$limit&Fields=$fields"))

    // ---- Images --------------------------------------------------------------

    fun backdropUrl(i: Item, w: Int = 1280): String? = when {
        i.backdropTag != null -> "$server/Items/${i.id}/Images/Backdrop?maxWidth=$w&tag=${i.backdropTag}&quality=80"
        i.parentBackdropId != null && i.parentBackdropTag != null ->
            "$server/Items/${i.parentBackdropId}/Images/Backdrop?maxWidth=$w&tag=${i.parentBackdropTag}&quality=80"
        else -> null
    }

    /** 16:9 card image: episode still / thumb / backdrop, falling back to primary. */
    fun cardUrl(i: Item, w: Int = 400): String? = when {
        i.type == "Episode" && i.primaryTag != null -> "$server/Items/${i.id}/Images/Primary?maxWidth=$w&tag=${i.primaryTag}&quality=85"
        i.thumbTag != null -> "$server/Items/${i.id}/Images/Thumb?maxWidth=$w&tag=${i.thumbTag}&quality=85"
        i.parentThumbId != null && i.parentThumbTag != null -> "$server/Items/${i.parentThumbId}/Images/Thumb?maxWidth=$w&tag=${i.parentThumbTag}&quality=85"
        else -> backdropUrl(i, w) ?: i.primaryTag?.let { "$server/Items/${i.id}/Images/Primary?maxWidth=$w&tag=$it&quality=85" }
    }

    /** Does [cardUrl] pick thumb art (which has the title printed on it already)? */
    fun cardShowsTitle(i: Item): Boolean = !(i.type == "Episode" && i.primaryTag != null) &&
        (i.thumbTag != null || (i.parentThumbId != null && i.parentThumbTag != null))

    /** The title's logo (transparent PNG), the show's for an episode; null when the server has none. */
    fun logoUrl(i: Item, w: Int = 700): String? = when {
        i.logoTag != null -> "$server/Items/${i.id}/Images/Logo?maxWidth=$w&tag=${i.logoTag}&quality=90"
        i.parentLogoId != null && i.parentLogoTag != null -> "$server/Items/${i.parentLogoId}/Images/Logo?maxWidth=$w&tag=${i.parentLogoTag}&quality=90"
        else -> null
    }

    /** What the Home hero and the player show under the title (Google TV's ratings line). */
    data class Details(
        val official: String?, val critic: Int?, val community: Float?, val genres: List<String>,
        val year: Int?, val runtimeMs: Long, val video: String?, val hdr: String?, val audio: String?,
        val languages: List<String>, val status: String?,
    )
    /** The rest about [i], for the player's info panel. */
    data class About(val tagline: String?, val aired: String?, val directors: List<String>, val cast: List<Pair<String, String?>>,
                     val studios: List<String>, val audio: List<String>, val subtitles: List<String>, val showOverview: String?)

    /** Blocking. */
    fun about(i: Item): About? {
        val o = call("GET", "/Users/${prefs.jfUserId}/Items/${i.id}")?.let { JSONObject(it) } ?: return null
        val show = i.seriesId?.takeIf { i.type == "Episode" }?.let { call("GET", "/Users/${prefs.jfUserId}/Items/$it") }?.let { JSONObject(it) }
        fun objs(j: JSONObject?, k: String) = j?.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        val people = objs(o, "People").ifEmpty { objs(show, "People") }
        val streams = objs(o, "MediaStreams")
        fun tracks(t: String) = streams.filter { it.optString("Type") == t }.map { it.optString("DisplayTitle").ifBlank { it.optString("Language") } }.filter { it.isNotBlank() }.distinct()
        val aired = o.optString("PremiereDate").take(10).takeIf { it.length == 10 }?.let { d ->
            runCatching { java.time.LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofPattern("MMMM d, yyyy")) }.getOrNull() }
        return About(
            tagline = o.optJSONArray("Taglines")?.optString(0)?.ifBlank { null },
            aired = aired,
            directors = people.filter { it.optString("Type") == "Director" }.map { it.optString("Name") }.distinct().take(3),
            cast = people.filter { it.optString("Type") in setOf("Actor", "GuestStar") }.take(8).map { it.optString("Name") to it.optString("Role").ifBlank { null } },
            studios = (objs(o, "Studios").ifEmpty { objs(show, "Studios") }).map { it.optString("Name") }.take(3),
            audio = tracks("Audio"), subtitles = tracks("Subtitle"),
            showOverview = show?.optString("Overview")?.ifBlank { null },
        )
    }

    private val detailCache = java.util.Collections.synchronizedMap(HashMap<String, Details>())

    /** Full item (plus its show, for an episode's rating and genres). Blocking; cached. */
    fun details(i: Item): Details? {
        detailCache[i.id]?.let { return it }
        val o = call("GET", "/Users/${prefs.jfUserId}/Items/${i.id}")?.let { JSONObject(it) } ?: return null
        val show = i.seriesId?.takeIf { i.type == "Episode" || i.type == "Season" }
            ?.let { call("GET", "/Users/${prefs.jfUserId}/Items/$it") }?.let { JSONObject(it) }
        fun str(k: String) = o.optString(k).ifBlank { null } ?: show?.optString(k)?.ifBlank { null }
        fun genres(j: JSONObject?) = j?.optJSONArray("Genres")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val streams = o.optJSONArray("MediaStreams")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        val v = streams.firstOrNull { it.optString("Type") == "Video" }
        val audios = streams.filter { it.optString("Type") == "Audio" }
        val a = audios.firstOrNull { it.optBoolean("IsDefault") } ?: audios.firstOrNull()
        val video = v?.let {
            val w = it.optInt("Width"); val h = it.optInt("Height")
            when { w >= 3800 || h >= 2100 -> "4K"; w >= 1900 || h >= 1000 -> "HD"; h > 0 -> "SD"; else -> null }
        }
        val hdr = when (v?.optString("VideoRangeType").orEmpty().uppercase()) {
            "", "SDR", "UNKNOWN" -> null
            "DOVI", "DOVIWITHHDR10", "DOVIWITHHLG", "DOVIWITHSDR" -> "Dolby Vision"
            "HLG" -> "HLG"
            else -> "HDR"
        }
        val audio = a?.let {
            val prof = (it.optString("Profile") + " " + it.optString("DisplayTitle")).lowercase()
            when {
                "atmos" in prof -> "Dolby Atmos"
                it.optInt("Channels") >= 8 -> "7.1"
                it.optInt("Channels") >= 6 -> "5.1"
                else -> null
            }
        }
        val langs = audios.mapNotNull { it.optString("Language").ifBlank { null } }
            .map { runCatching { java.util.Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }.getOrDefault(it) }.distinct()
        val d = Details(
            official = str("OfficialRating"),
            critic = o.optInt("CriticRating", -1).takeIf { it >= 0 } ?: show?.optInt("CriticRating", -1)?.takeIf { it >= 0 },
            community = (o.optDouble("CommunityRating", Double.NaN).takeIf { !it.isNaN() } ?: show?.optDouble("CommunityRating", Double.NaN)?.takeIf { !it.isNaN() })?.toFloat(),
            genres = genres(o).ifEmpty { genres(show) },
            year = o.optInt("ProductionYear").takeIf { it > 0 },
            runtimeMs = o.optLong("RunTimeTicks") / 10_000,
            video = video, hdr = hdr, audio = audio, languages = langs,
            status = if (i.type == "Series") o.optString("Status").ifBlank { null } else null,
        )
        detailCache[i.id] = d
        return d
    }

    fun trickplaySheetUrl(i: Item, sheet: Int): String? {
        val t = i.trickplay ?: return null
        return "$server/Videos/${i.id}/Trickplay/${t.width}/$sheet.jpg?MediaSourceId=${t.sourceId}&api_key=${prefs.jfToken}"
    }

    /** Coil needs the token on image requests for servers that require auth on images. */
    val token get() = prefs.jfToken

    // ---- Playback ------------------------------------------------------------

    /**
     * Home-screen preview stream. No DeviceId and no PlaySessionId, and nothing is
     * ever reported to /Sessions, so previews never touch watch progress.
     */
    fun previewStreamUrl(id: String) = "$server/Videos/$id/stream?static=true&api_key=${prefs.jfToken}"

    fun directStreamUrl(id: String) = "$server/Videos/$id/stream?static=true&api_key=${prefs.jfToken}&DeviceId=${prefs.deviceId}"

    fun hlsUrl(id: String, session: String, maxBitrate: Int = 60_000_000, maxW: Int = 0, maxH: Int = 0) =
        "$server/Videos/$id/master.m3u8?DeviceId=${prefs.deviceId}&MediaSourceId=$id&PlaySessionId=$session" +
        (if (maxW > 0 && maxH > 0) "&MaxWidth=$maxW&MaxHeight=$maxH" else "") +
        "&VideoCodec=h264,hevc&AudioCodec=aac,ac3,eac3&TranscodingMaxAudioChannels=6&SegmentContainer=ts&MaxStreamingBitrate=$maxBitrate" +
        (if (maxBitrate < 60_000_000) "&VideoBitrate=${maxBitrate - 192_000}&AudioBitrate=192000" else "")

    fun reportStart(id: String, posTicks: Long, method: String, session: String) {
        call("POST", "/Sessions/Playing", JSONObject().put("ItemId", id).put("PositionTicks", posTicks)
            .put("PlayMethod", method).put("PlaySessionId", session).put("CanSeek", true))
    }

    fun reportProgress(id: String, posTicks: Long, paused: Boolean, session: String) {
        call("POST", "/Sessions/Playing/Progress", JSONObject().put("ItemId", id).put("PositionTicks", posTicks)
            .put("IsPaused", paused).put("PlaySessionId", session))
    }

    fun reportStopped(id: String, posTicks: Long, session: String) {
        call("POST", "/Sessions/Playing/Stopped", JSONObject().put("ItemId", id).put("PositionTicks", posTicks).put("PlaySessionId", session))
    }

    /**
     * What to play as a hover preview: a local trailer if the item (or its series)
     * has one, otherwise the video itself, muted, from the resume point or ~10% in.
     * Returns (url, startMs).
     */
    /**
     * Light preview stream: the server converts to 720p H.264 (about 2.5 Mbps), so
     * previews never use the TV's HEVC/10-bit decoder path. Uses its own device id
     * and play session, and is never reported to /Sessions, so it can't touch
     * watch progress. [startMs] is applied by the server (the stream starts there).
     */
    // Auth goes in the Authorization header (see authHeader); StartTimeTicks and
    // BreakOnNonKeyFrames made segment requests fail with 400, so the player seeks instead.
    fun previewLightUrl(id: String, playSession: String) =
        "$server/Videos/$id/master.m3u8?DeviceId=${prefs.deviceId}" +
        "&MediaSourceId=$id&PlaySessionId=$playSession&VideoCodec=h264&AudioCodec=aac&MaxAudioChannels=2" +
        "&MaxWidth=1280&MaxHeight=720&VideoBitrate=2500000&AudioBitrate=64000&MaxStreamingBitrate=2600000&SegmentContainer=ts"

    /** Stops the server-side conversion for a preview. */
    fun stopPreview(playSession: String) {
        call("DELETE", "/Videos/ActiveEncodings?DeviceId=${prefs.deviceId}&PlaySessionId=$playSession")
    }

    /** (url, start position in the stream ms, play session or null for direct). */
    data class Preview(val url: String, val startMs: Long, val session: String?)

    fun previewSource(i: Item): Preview {
        val owner = if (i.type == "Episode") i.seriesId else i.id
        var id = i.id
        var start = if (i.positionTicks > 0) i.positionTicks / 10_000 else i.runTimeTicks / 10_000 / 10
        if (owner != null) {
            val trailers = items(call("GET", "/Users/${prefs.jfUserId}/Items/$owner/LocalTrailers"))
            trailers.firstOrNull()?.let { id = it.id; start = 0L }
        }
        if (!prefs.previewLight) return Preview(previewStreamUrl(id), start, null)
        val session = "preview" + java.util.UUID.randomUUID().toString().replace("-", "").take(20)
        return Preview(previewLightUrl(id, session), start, session)
    }

    fun item(id: String): Item? = call("GET", "/Users/${prefs.jfUserId}/Items/$id?Fields=$fields,Chapters")?.let { parse(JSONObject(it)) }
}
