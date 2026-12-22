package online.ghostnode.tvlauncher

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * YouTube Music's player: one for all of Ghost TV, so a song keeps playing while you browse
 * YouTube Music (it pauses when another app takes the sound). Ghost TV keeps the queue itself:
 * each song's streams come from the music plugin when it's its turn (the next one is fetched
 * ahead). Audio only unless the video is switched on, as in YouTube Music.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object MusicSession {
    private const val TAG = "GhostMusic"
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private val prefs by lazy { Prefs(app) }

    var player: ExoPlayer? = null; private set
    private var session: MediaSession? = null

    // State the screens draw from.
    val queue = mutableStateListOf<YtMusic.Item>()
    var index by mutableIntStateOf(-1); private set
    val current get() = queue.getOrNull(index)
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(false); private set
    var video by mutableStateOf(false); private set
    var shuffle by mutableStateOf(false); private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF); private set
    var speed by mutableFloatStateOf(1f); private set
    var error by mutableStateOf<String?>(null); private set
    var lyrics by mutableStateOf<YtMusic.Lyrics?>(null); private set
    var lyricsState by mutableStateOf("")   // "", "loading", "none"
        private set
    /** SponsorBlock "non-music" parts of the current song (start, end ms). */
    var offtopic by mutableStateOf<List<Pair<Long, Long>>>(emptyList()); private set
    var liked by mutableIntStateOf(0); private set   // 1 liked, -1 disliked
    /** Bumped when the video track appears / goes, so the player screen re-attaches its view. */
    var videoSize by mutableStateOf(0 to 0); private set

    private var lyricsId: String? = null
    private var continuation: String? = null
    private var playToken = 0
    private val played = HashSet<Int>()
    private val prefetched = HashMap<String, Pair<Long, JSONObject>>()

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        shuffle = prefs.ytmShuffle; repeat = prefs.ytmRepeat; speed = prefs.ytmSpeed; video = prefs.ytmVideo
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(app, FreshCodecRenderers(app)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER).setEnableDecoderFallback(true))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying; if (isPlaying) sbWake() }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) onEnded()
            }
            override fun onPlayerError(e: PlaybackException) {
                Log.w(TAG, "play error ${e.errorCodeName}", e)
                error = "Couldn't play this song (${e.errorCodeName}); skipping"
                main.postDelayed({ if (queue.size > 1) skip(1) }, 1500)
            }
            override fun onVideoSizeChanged(s: androidx.media3.common.VideoSize) { videoSize = s.width to s.height }
        })
        p.setPlaybackSpeed(speed)
        player = p
        session = runCatching {
            // Stop from outside (the quick panel's close button, a remote's Stop) closes YouTube Music.
            MediaSession.Builder(app, object : androidx.media3.common.ForwardingPlayer(p) {
                override fun stop() { main.post { close() } }
            }).setId("ghost-music")
                .setSessionActivity(android.app.PendingIntent.getActivity(app, 7, android.content.Intent(app, MusicPlayerActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
        }.onFailure { Log.w(TAG, "media session", it) }.getOrNull()
        applyTracks()
        // SponsorBlock: skip "non-music" parts by themselves (when set to).
        sbWake()
        return p
    }

    private fun applyTracks() {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !video)
            .setForceHighestSupportedBitrate(!video && prefs.ytmBestAudio)
            .build()
    }

    // ---- Starting --------------------------------------------------------------------------

    /**
     * Plays [item]: a song starts its queue ([list] when given, else its playlist or its radio);
     * an album or playlist plays from its first song.
     */
    fun play(ctx: Context, item: YtMusic.Item, list: List<YtMusic.Item>? = null, playlistId: String? = null) {
        init(ctx)
        // The song already playing: carry on (its player opens) instead of starting it over.
        if (item.videoId != null && item.videoId == current?.videoId && player != null) return
        if (list != null && list.any { it.playable }) {
            val songs = list.filter { it.playable }
            setQueue(songs, songs.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0), playlistId, fetchMore = false)
            return
        }
        setQueue(listOf(item), 0, playlistId ?: item.playlistId, fetchMore = true)
    }

    /** Plays a whole list (an album, a playlist); [shuffled]: in random order. */
    fun playAll(ctx: Context, list: List<YtMusic.Item>, shuffled: Boolean = false, playlistId: String? = null) {
        init(ctx)
        val songs = list.filter { it.playable }
        if (songs.isEmpty()) return
        if (shuffled != shuffle) toggleShuffle()
        setQueue(songs, if (shuffled) songs.indices.random() else 0, playlistId, fetchMore = false)
    }

    private fun setQueue(items: List<YtMusic.Item>, start: Int, playlistId: String?, fetchMore: Boolean) {
        queue.clear(); queue.addAll(items); played.clear(); continuation = null; lyricsId = null
        index = -1
        startAt(start)
        // The radio / playlist YouTube Music would play after it (titles, art, artist for lyrics).
        val first = items.getOrNull(start) ?: return
        val token = playToken
        bg("music-next") {
            val n = runCatching { YtMusic.next(first.videoId, playlistId) }.onFailure { Log.w(TAG, "next", it) }.getOrNull() ?: return@bg
            main.post {
                if (token != playToken && current?.videoId != first.videoId) return@post
                lyricsId = n.lyricsId
                if (fetchMore) {
                    val q = n.queue
                    val at = q.indexOfFirst { it.videoId == first.videoId }
                    val rest = if (at >= 0) q.drop(at + 1) else q.filter { it.videoId != first.videoId }
                    // The first song as YouTube Music names it (artist, album, length).
                    q.getOrNull(at)?.let { better -> if (index == 0 && queue.isNotEmpty()) { queue[0] = merge(queue[0], better); refreshMeta() } }
                    queue.addAll(rest.filter { r -> queue.none { it.videoId == r.videoId } })
                    continuation = n.continuation
                }
                if (current?.videoId == first.videoId) loadLyrics(current!!)
            }
        }
    }

    /** The song's name came after it started (a shared link): tell the media session, so the
     *  quick panel's now playing and Google Home show it. */
    private fun refreshMeta() {
        val p = player ?: return
        val cur = current ?: return
        val mi = p.currentMediaItem ?: return
        if (mi.mediaId != cur.videoId || cur.title.isBlank()) return
        val meta = mi.mediaMetadata.buildUpon().setTitle(cur.title).setDisplayTitle(cur.title).setArtist(cur.artist).setAlbumTitle(cur.album).build()
        runCatching { p.replaceMediaItem(p.currentMediaItemIndex, mi.buildUpon().setMediaMetadata(meta).build()) }
            .onFailure { Log.w(TAG, "metadata", it) }
    }

    private fun merge(a: YtMusic.Item, b: YtMusic.Item) = a.copy(title = a.title.ifBlank { b.title },
        artist = a.artist.ifBlank { b.artist }, album = a.album.ifBlank { b.album }, durationMs = if (a.durationMs > 0) a.durationMs else b.durationMs,
        thumb = a.thumb ?: b.thumb, subtitle = a.subtitle.ifBlank { b.subtitle })

    // ---- Moving ------------------------------------------------------------------------------

    private fun startAt(i: Int) {
        val item = queue.getOrNull(i) ?: return
        index = i; played += i
        error = null; offtopic = emptyList(); liked = 0
        val token = ++playToken
        // One thing playing at a time: Ghost TV's video player stops for the music.
        runCatching { PlayerActivity.stopForMusic() }
        val p = ensurePlayer()
        p.stop()
        buffering = true
        val id = item.videoId ?: return
        lyrics = null; lyricsState = if (prefs.ytmLyrics) "loading" else ""
        bg("music-play") {
            val r = streams(id)
            main.post {
                if (token != playToken) return@post
                val err = r.optString("error").takeIf { it.isNotBlank() }
                    ?: if (r.optBoolean("unplayable")) r.optString("reason").ifBlank { "YouTube won't play this song" } else null
                if (err != null) { error = err; buffering = false; main.postDelayed({ if (token == playToken && queue.size > 1) skip(1) }, 2500); return@post }
                val named = queue.getOrNull(i)?.takeIf { it.videoId == id } ?: item
                val title = named.title.ifBlank { r.optString("title") }
                val artist = named.artist.ifBlank { r.optString("author") }
                // Keep what YouTube Music already named (the streams answer often has no title).
                if (queue.getOrNull(i)?.videoId == id) queue[i] = queue[i].let { it.copy(title = it.title.ifBlank { title }, artist = it.artist.ifBlank { artist }) }
                val meta = MediaMetadata.Builder().setTitle(title).setDisplayTitle(title).setArtist(artist).setAlbumTitle(item.album)
                    .setArtworkUri(item.thumb?.let { Uri.parse(it) } ?: Uri.parse("https://i.ytimg.com/vi/$id/hqdefault.jpg")).build()
                val src = runCatching { source(r, id, meta) }.onFailure { Log.w(TAG, "source", it) }.getOrNull()
                if (src == null) { error = "Nothing playable for this song"; buffering = false; return@post }
                r.optString("audioLanguage").ifBlank { null }?.let { lang ->
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredAudioLanguage(lang).build() }
                p.setMediaSource(src); p.prepare(); p.play()
                Log.i(TAG, "playing $id: $title — $artist (${index + 1}/${queue.size}, ${if (video) "video" else "audio only"})")
                after(queue.getOrNull(i)?.takeIf { it.videoId == id } ?: item.copy(title = title, artist = artist), token)
            }
        }
    }

    /** Once a song starts: lyrics, SponsorBlock, history, like state, the next song's streams, more radio. */
    private fun after(item: YtMusic.Item, token: Int) {
        val id = item.videoId ?: return
        // Lyrics need the song's name: without it, they come once YouTube Music's queue names it.
        if (item.title.isNotBlank() && (lyricsId != null || queue.size > 1)) loadLyrics(item)
        val c = continuation; val nearEnd = index >= queue.size - 4
        val nextId = nextIndex(1)?.let { queue.getOrNull(it)?.videoId }
        bg("music-after") {
            if (prefs.ytmOfftopic != SB_OFF) {
                val host: PluginHost = if (MusicPlugin.installedCode(app) > 0) MusicPlugin else YouTubePlugin
                val a = host.call(app, "sponsor", id, "music_offtopic").optJSONArray("segments")
                val segs = ArrayList<Pair<Long, Long>>()
                if (a != null) for (k in 0 until a.length()) a.optJSONObject(k)?.let { s ->
                    if (s.optLong("endMs") > s.optLong("startMs")) segs += s.optLong("startMs") to s.optLong("endMs") }
                main.post { if (token == playToken) { offtopic = segs; sbWake() } }
            }
            if (prefs.ytmHistory) runCatching { signer().call(app, "history", id, 0L) }
            runCatching { signer().call(app, "details", id) }.getOrNull()?.let { d -> main.post { if (token == playToken) liked = d.optInt("likeStatus") } }
            // Fetch the next song's streams ahead, so it starts at once.
            nextId?.let { streams(it) }
            // A radio keeps going: more songs as the end comes near.
            if (c != null && nearEnd) runCatching { YtMusic.nextMore(c) }.getOrNull()?.let { m ->
                main.post { queue.addAll(m.queue.filter { r -> queue.none { it.videoId == r.videoId } }); continuation = m.continuation }
            }
        }
    }

    /** Off the main thread; a failure is logged, never brings Ghost TV down. */
    private fun bg(name: String, f: () -> Unit) = thread(name = name) {
        try { f() } catch (t: Throwable) { Log.w(TAG, "$name failed", t) }
    }

    /** The plugin holding the account music uses (for history, likes). */
    private fun signer(): PluginHost = if (!prefs.ytmSeparate && YouTubePlugin.installedCode(app) > 0) YouTubePlugin else MusicPlugin

    private fun streams(id: String): JSONObject {
        synchronized(prefetched) { prefetched[id]?.let { (t, r) -> if (System.currentTimeMillis() - t < 10 * 60_000) return r } }
        // The music plugin plays; until it's installed (it installs itself the first time), the YouTube one.
        if (MusicPlugin.installedCode(app) == 0) Log.i(TAG, "music plugin: ${MusicPlugin.check(app, install = true)}")
        val host: PluginHost = if (MusicPlugin.installedCode(app) > 0) MusicPlugin else YouTubePlugin
        val r = host.call(app, "play", id)
        if (!r.has("error")) synchronized(prefetched) { prefetched[id] = System.currentTimeMillis() to r }
        return r
    }

    private fun loadLyrics(item: YtMusic.Item) {
        if (!prefs.ytmLyrics) { lyrics = null; lyricsState = ""; return }
        val token = playToken; val lid = lyricsId
        lyricsState = "loading"
        val dur = item.durationMs.takeIf { it > 0 } ?: player?.duration?.takeIf { it > 0 } ?: 0   // (the player: main thread only)
        bg("music-lyrics") {
            // The lyrics tab belongs to the song now playing: ask for it when the queue came from elsewhere.
            val id = lid ?: runCatching { YtMusic.next(item.videoId, null).lyricsId }.getOrNull()
            val l = runCatching { YtMusic.lyrics(item, id, dur) }.getOrNull()
            main.post { if (token == playToken) { lyrics = l; lyricsState = if (l == null) "none" else "" } }
        }
    }

    private fun onEnded() {
        if (repeat == Player.REPEAT_MODE_ONE) { player?.seekTo(0); player?.play(); return }
        val n = nextIndex(1)
        if (n != null) startAt(n)
        else if (repeat == Player.REPEAT_MODE_ALL && queue.isNotEmpty()) { played.clear(); startAt(if (shuffle) queue.indices.random() else 0) }
    }

    private fun nextIndex(step: Int): Int? {
        if (queue.isEmpty()) return null
        if (shuffle && step > 0) {
            val left = queue.indices.filter { it !in played }
            return left.randomOrNull()
        }
        val n = index + step
        return n.takeIf { it in queue.indices }
    }

    fun skip(step: Int) {
        val p = player
        // Back: to the start of this song first (after 3 s), as music apps do.
        if (step < 0 && p != null && p.currentPosition > 3000) { p.seekTo(0); return }
        val n = nextIndex(step) ?: if (step > 0 && repeat == Player.REPEAT_MODE_ALL && queue.isNotEmpty()) { played.clear(); 0 } else return
        startAt(n)
    }

    fun jumpTo(i: Int) { if (i in queue.indices) startAt(i) }

    fun toggle() { val p = player ?: return; if (p.isPlaying) p.pause() else { if (p.playbackState == Player.STATE_ENDED) p.seekTo(0); p.play() } }
    fun seekBy(ms: Long) { val p = player ?: return; p.seekTo((p.currentPosition + ms).coerceIn(0, p.duration.coerceAtLeast(0))) }

    fun toggleShuffle() { shuffle = !shuffle; prefs.ytmShuffle = shuffle; played.clear(); played += index }
    fun cycleRepeat() {
        repeat = when (repeat) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
        prefs.ytmRepeat = repeat
    }
    fun cycleSpeed() {
        val steps = listOf(1f, 1.25f, 1.5f, 2f, 0.5f, 0.75f)
        speed = steps[(steps.indexOf(speed).coerceAtLeast(0) + 1) % steps.size]; prefs.ytmSpeed = speed
        player?.setPlaybackSpeed(speed)
    }
    /** Song / Video, as YouTube Music's switch: the video track is fetched only while it shows. */
    fun showVideo(on: Boolean) { video = on; applyTracks() }
    // SponsorBlock: skip "non-music" parts by themselves (when set to). Checks twice a second,
    // but only while a song with such parts plays; playing again or new parts start it again.
    private val sbTick = object : Runnable { override fun run() {
        val pp = player ?: return
        if (!pp.isPlaying || offtopic.isEmpty() || prefs.ytmOfftopic != SB_AUTO) return
        val pos = pp.currentPosition
        offtopic.firstOrNull { pos >= it.first && pos < it.second - 500 }?.let { pp.seekTo(it.second) }
        main.postDelayed(this, 500)
    } }
    fun sbWake() { main.removeCallbacks(sbTick); main.post(sbTick) }

    fun skipOfftopic() { val p = player ?: return; offtopic.firstOrNull { p.currentPosition in it.first until it.second }?.let { p.seekTo(it.second) } }
    fun like(what: String) {
        val id = current?.videoId ?: return
        liked = when (what) { "like" -> if (liked == 1) 0 else 1; "dislike" -> if (liked == -1) 0 else -1; else -> 0 }
        val send = when (liked) { 1 -> "like"; -1 -> "dislike"; else -> "none" }
        bg("music-rate") { signer().call(app, "rate", id, send) }
    }
    fun reloadLyrics() { current?.let { loadLyrics(it) } }

    /** Stops and lets go of the sound (leaving YouTube Music with nothing to come back to). */
    fun stop() {
        playToken++
        player?.stop(); queue.clear(); index = -1; playing = false
    }

    /** Closes YouTube Music: stops, lets go of the player and its media session (gone from
     *  the quick panel and Google Home), and closes its player screen. */
    fun close() {
        if (player == null && queue.isEmpty()) return
        stop()
        runCatching { session?.release() }; session = null
        runCatching { player?.release() }; player = null
        videoSize = 0 to 0
        closing++
    }
    /** Bumped by [close]: an open player screen finishes. */
    var closing by mutableIntStateOf(0); private set

    // ---- Streams -------------------------------------------------------------------------------

    private fun source(r: JSONObject, id: String, meta: MediaMetadata): androidx.media3.exoplayer.source.MediaSource? {
        val ua = r.optString("httpUserAgent").ifBlank { r.optString("userAgent") }.ifBlank { null }
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).apply { if (ua != null) setUserAgent(ua) }
        val ds = androidx.media3.datasource.DefaultDataSource.Factory(app, http)
        val item = MediaItem.Builder().setMediaId(id).setMediaMetadata(meta)
        val mpd = r.optString("mpd").ifBlank { null }
        val hls = r.optString("hls").ifBlank { null }
        val dashUrl = r.optString("dashUrl").ifBlank { null }
        fun fromMpd(text: String): androidx.media3.exoplayer.source.MediaSource {
            val uri = Uri.parse("https://music.youtube.com/watch?v=$id")
            val m = androidx.media3.exoplayer.dash.manifest.DashManifestParser().parse(uri, text.byteInputStream())
            return androidx.media3.exoplayer.dash.DashMediaSource.Factory(ds)
                .createMediaSource(m, item.setUri(uri).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD).build())
        }
        return when {
            mpd != null && !r.optBoolean("live") -> fromMpd(mpd)
            hls != null -> androidx.media3.exoplayer.hls.HlsMediaSource.Factory(ds).createMediaSource(item.setUri(hls).build())
            dashUrl != null -> androidx.media3.exoplayer.dash.DashMediaSource.Factory(ds).createMediaSource(item.setUri(dashUrl).build())
            mpd != null -> fromMpd(mpd)
            else -> null
        }
    }
}
