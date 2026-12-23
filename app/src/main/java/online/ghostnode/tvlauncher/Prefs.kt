package online.ghostnode.tvlauncher

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/** All user settings. Stored in app-private SharedPreferences. */
class Prefs(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("ghost", Context.MODE_PRIVATE)

    // Appearance
    var accent: Long
        get() = p.getLong("accent", 0xFF8AB4F8)
        set(v) = p.edit().putLong("accent", v).apply()
    /** Focus ring and selected-row fill (white like Google TV). */
    var highlight: Long
        get() = p.getLong("highlight", 0xFFFFFFFF)
        set(v) = p.edit().putLong("highlight", v).apply()
    /** Last light colours used in quick settings, newest first: "h,s" or "k" (kelvin), "|" separated. */
    var haRecentColors: List<String>
        get() = p.getString("ha_recent_colors", "")!!.split('|').filter { it.isNotBlank() }
        set(v) = p.edit().putString("ha_recent_colors", v.take(6).joinToString("|")).apply()
    /** Samsung-style sleep and wake animation. */
    var powerAnim: Boolean
        get() = p.getBoolean("power_anim", true)
        set(v) = p.edit().putBoolean("power_anim", v).apply()
    /** The remote's power button through Ghost TV (sleep animation first); see PowerKey. */
    var powerKey: Boolean
        get() = p.getBoolean("power_key", true)
        set(v) = p.edit().putBoolean("power_key", v).apply()
    /** Ghost TV stays on the network while the TV is off (exempt from Low Power Standby), so
     *  allowed phones can wake it with a share and the phone remote can turn it on. */
    var reachableOff: Boolean
        get() = p.getBoolean("reachable_off", true)
        set(v) = p.edit().putBoolean("reachable_off", v).apply()
    /** Background glow colour; 0 = the accent. */
    var glowColor: Long
        get() = p.getLong("glow_color", 0L)
        set(v) = p.edit().putLong("glow_color", v).apply()
    var clock24h: Boolean
        get() = p.getBoolean("clock24h", false)
        set(v) = p.edit().putBoolean("clock24h", v).apply()

    // Apps row: pinned package order (comma separated); hidden packages
    var pinned: List<String>
        get() = p.getString("pinned", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = p.edit().putString("pinned", v.joinToString(",")).apply()
    var hidden: Set<String>
        get() = p.getStringSet("hidden", emptySet())!!
        set(v) = p.edit().putStringSet("hidden", v).apply()
    /** App channels kept off Home ("package/channel name"). */
    var hiddenChannels: Set<String>
        get() = p.getStringSet("hidden_channels", emptySet())!!
        set(v) = p.edit().putStringSet("hidden_channels", v).apply()

    // Multiview apps: the only apps a pane can show. They're kept off Home and Apps (apart from
    // the normal hidden apps) unless also listed in mvOnHome. mvSeeded: the list was started
    // from the apps already in panes (once, when this list was added).
    var mvApps: Set<String>
        get() = p.getStringSet("mv_apps", emptySet())!!
        set(v) = p.edit().putStringSet("mv_apps", v).apply()
    var mvOnHome: Set<String>
        get() = p.getStringSet("mv_on_home", emptySet())!!
        set(v) = p.edit().putStringSet("mv_on_home", v).apply()
    /**
     * Phone/tablet apps' size in panes, percent: 0 = auto (the default: laid out like a tablet
     * the size of the whole screen, then scaled into the pane like TV apps), 100 = as the app
     * draws itself for the pane, less = smaller.
     */
    fun mvSize(pkg: String): Int = p.getStringSet("mv_sizes2", emptySet())!!
        .firstOrNull { it.startsWith("$pkg=") }?.substringAfter('=')?.toIntOrNull() ?: 0
    fun setMvSize(pkg: String, pct: Int) {
        val rest = p.getStringSet("mv_sizes2", emptySet())!!.filterNot { it.startsWith("$pkg=") }.toSet()
        p.edit().putStringSet("mv_sizes2", if (pct == 0) rest else rest + "$pkg=$pct").apply()
    }
    /** Where a Multiview pane ("layout|slot") was last on screen (px: l, t, r, b), so its app can be opened early. */
    fun mvRect(key: String): IntArray? = p.getStringSet("mv_rects", emptySet())!!.firstOrNull { it.startsWith("$key=") }
        ?.substringAfter('=')?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }?.toIntArray()
    fun setMvRect(key: String, r: IntArray) {
        if (mvRect(key).contentEquals(r)) return
        val rest = p.getStringSet("mv_rects", emptySet())!!.filterNot { it.startsWith("$key=") }.toSet()
        p.edit().putStringSet("mv_rects", rest + "$key=${r.joinToString(",")}").apply()
    }
    /** Soft sounds for moving, OK and Back in Ghost TV, and their level (0-100). */
    var navSounds: Boolean
        get() = p.getBoolean("nav_sounds", true)
        set(v) = p.edit().putBoolean("nav_sounds", v).apply()
    var navSoundLevel: Int
        get() = p.getInt("nav_sound_level", 50)
        set(v) = p.edit().putInt("nav_sound_level", v).apply()
    /** Level (0-100) of a kind of sound (core.SoundLevels.Kind.key), on top of the TV's volume. */
    fun soundLevel(kind: String): Int = p.getInt("sound_$kind", if (kind == "alerts") 50 else 100)
    /** Notification sounds are made loud: they start at half. Once, for a TV that still has the first default. */
    fun softerAlerts() {
        if (p.getBoolean("alerts_softened", false)) return
        p.edit().apply { if (p.getInt("sound_alerts", 100) == 100) remove("sound_alerts") }.putBoolean("alerts_softened", true).apply()
    }
    fun setSoundLevel(kind: String, v: Int) = p.edit().putInt("sound_$kind", v).apply()
    /** Picture in picture: Ghost TV's player may do it (the only one for now). */
    var pipPlayer: Boolean
        get() = p.getBoolean("pip_player", true)
        set(v) = p.edit().putBoolean("pip_player", v).apply()
    /** Its corner: 0 top left, 1 top right, 2 bottom right, 3 bottom left (Pip.CORNERS). */
    var pipCorner: Int
        get() = p.getInt("pip_corner", 2)
        set(v) = p.edit().putInt("pip_corner", v).apply()
    /** Its sound mix: each source's level (0-100) and mute, kept between uses. */
    var pipVideoVol: Int
        get() = p.getInt("pip_video_vol", 100)
        set(v) = p.edit().putInt("pip_video_vol", v).apply()
    var pipHdmiVol: Int
        get() = p.getInt("pip_hdmi_vol", 100)
        set(v) = p.edit().putInt("pip_hdmi_vol", v).apply()
    var pipVideoMute: Boolean
        get() = p.getBoolean("pip_video_mute", false)
        set(v) = p.edit().putBoolean("pip_video_mute", v).apply()
    var pipHdmiMute: Boolean
        get() = p.getBoolean("pip_hdmi_mute", false)
        set(v) = p.edit().putBoolean("pip_hdmi_mute", v).apply()
    /** The HDMI input it last showed. */
    var pipInput: String
        get() = p.getString("pip_input", "") ?: ""
        set(v) = p.edit().putString("pip_input", v).apply()
    /** Multiview is on (or was, when Ghost TV stopped): Home ending it closes what it opened. */
    var mvActive: Boolean
        get() = p.getBoolean("mv_active", false)
        set(v) = p.edit().putBoolean("mv_active", v).commit().let { }
    var mvSeeded: Boolean
        get() = p.getBoolean("mv_seeded", false)
        set(v) = p.edit().putBoolean("mv_seeded", v).apply()

    // Jellyfin
    var jfServer: String
        get() = p.getString("jf_server", "")!!
        set(v) = p.edit().putString("jf_server", v.trimEnd('/')).apply()
    var jfToken: String
        get() = p.getString("jf_token", "")!!
        set(v) = p.edit().putString("jf_token", v).apply()
    var jfUserId: String
        get() = p.getString("jf_user", "")!!
        set(v) = p.edit().putString("jf_user", v).apply()
    var jfUserName: String
        get() = p.getString("jf_user_name", "")!!
        set(v) = p.edit().putString("jf_user_name", v).apply()
    val deviceId: String
        get() = p.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_id", it).apply()
        }

    // Home Assistant
    var haUrl: String
        get() = p.getString("ha_url", "")!!
        set(v) = p.edit().putString("ha_url", v.trimEnd('/')).apply()
    var haToken: String
        get() = p.getString("ha_token", "")!!
        set(v) = p.edit().putString("ha_token", v).apply()
    /**
     * Which Home Assistant entities Ghost TV may show, and where: entity id -> HA_TAB / HA_PANEL bits.
     * Anything not listed (all new ones too) is hidden.
     */
    var haShown: Map<String, Int>
        get() = p.getString("ha_shown", "")!!.split(',').mapNotNull { e ->
            val k = e.substringBeforeLast('='); val v = e.substringAfterLast('=').toIntOrNull()
            if (k.isBlank() || v == null || v == 0) null else k to v
        }.toMap()
        set(v) = p.edit().putString("ha_shown", v.filterValues { it != 0 }.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
    fun haWhere(id: String) = haShown[id] ?: 0
    fun haOnTab(id: String) = haWhere(id) and HA_TAB != 0
    fun haOnPanel(id: String) = haWhere(id) and HA_PANEL != 0
    /** Home Assistant dashboards (url paths) shown on the Smart Home tab, in order. */
    var haDashboards: List<String>
        get() = p.getString("ha_dashboards", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = p.edit().putString("ha_dashboards", v.joinToString(",")).apply()
    /** Dashboard titles, so the tab can label them without asking Home Assistant. */
    var haDashboardTitles: Map<String, String>
        get() = p.getString("ha_dash_titles", "")!!.split('\n').filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        set(v) = p.edit().putString("ha_dash_titles", v.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
    /** What the Smart Home tab opens on: "" = Ghost TV's device tiles, else a dashboard path. */
    var haStartView: String
        get() = p.getString("ha_start_view", "")!!
        set(v) = p.edit().putString("ha_start_view", v).apply()
    var haGroupRooms: Boolean
        get() = p.getBoolean("ha_group_rooms", true)
        set(v) = p.edit().putBoolean("ha_group_rooms", v).apply()

    // Screensaver
    var saverFolder: String
        get() = p.getString("saver_folder", "/sdcard/Movies/GhostSaver")!!
        set(v) = p.edit().putString("saver_folder", v).apply()
    var saverUseJellyfin: Boolean
        get() = p.getBoolean("saver_jf", false)
        set(v) = p.edit().putBoolean("saver_jf", v).apply()
    var saverClock: Boolean
        get() = p.getBoolean("saver_clock", true)
        set(v) = p.edit().putBoolean("saver_clock", v).apply()

    // Quick settings panel
    var qsTiles: List<String>
        get() {
            val saved = p.getString("qs_tiles", null)?.split(',')?.filter { it.isNotBlank() }
            // Build 86 added the Multiview tile: put it next to Inputs once in an existing panel.
            if (saved != null && !p.getBoolean("qs_mv_added", false)) {
                p.edit().putBoolean("qs_mv_added", true).apply()
                if ("multiview" !in saved) {
                    val n = saved.toMutableList().apply { add((indexOf("inputs") + 1).coerceIn(0, size), "multiview") }
                    qsTiles = n; return n
                }
            }
            return saved ?: QuickTiles.defaults
        }
        set(v) = p.edit().putString("qs_tiles", v.joinToString(",")).apply()

    // Multiview (MultiViewActivity): layout name and what each of its 4 slots shows
    var mvLayout: String
        get() = p.getString("mv_layout", "HALVES") ?: "HALVES"
        set(v) = p.edit().putString("mv_layout", v).apply()
    var mvPanels: List<String>
        get() = p.getString("mv_panels", null)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
        set(v) = p.edit().putString("mv_panels", v.joinToString(",")).apply()
    var qsLeft: Boolean
        get() = p.getBoolean("qs_left", false)
        set(v) = p.edit().putBoolean("qs_left", v).apply()
    var qsWide: Boolean
        get() = p.getBoolean("qs_wide", false)
        set(v) = p.edit().putBoolean("qs_wide", v).apply()
    var qsRecentsAdded: Boolean
        get() = p.getBoolean("qs_recents_added", false)
        set(v) = p.edit().putBoolean("qs_recents_added", v).apply()
    var qsVolume: Boolean
        get() = p.getBoolean("qs_volume", true)
        set(v) = p.edit().putBoolean("qs_volume", v).apply()
    /** Brightness slider in the quick panel (the TV menu's own brightness). */
    var qsBrightness: Boolean
        get() = p.getBoolean("qs_brightness", true)
        set(v) = p.edit().putBoolean("qs_brightness", v).apply()
    /** Jellyfin's Live TV isn't shown among My media. */
    var hideLiveTv: Boolean
        get() = p.getBoolean("hide_live_tv", true)
        set(v) = p.edit().putBoolean("hide_live_tv", v).apply()
    /** Jellyfin libraries (ids) kept out of My media; Live TV has [hideLiveTv], hidden from the start. */
    private var hiddenLibraries: Set<String>
        get() = p.getStringSet("hidden_libraries", emptySet())!!
        set(v) = p.edit().putStringSet("hidden_libraries", v).apply()
    fun libraryHidden(l: Jellyfin.Library) = if (l.type == "livetv") hideLiveTv else l.id in hiddenLibraries
    fun hideLibrary(l: Jellyfin.Library, hide: Boolean) {
        if (l.type == "livetv") hideLiveTv = hide else hiddenLibraries = if (hide) hiddenLibraries + l.id else hiddenLibraries - l.id
    }
    /** Google TV's app kept enabled (behind Ghost TV) for Google Home / Cast now playing. */
    var keepGoogleTv: Boolean
        get() = p.getBoolean("keep_google_tv", false)
        set(v) = p.edit().putBoolean("keep_google_tv", v).apply()
    /** Google TV's app may be switched on for as long as Gemini answers (core.GeminiLend); and it is right now. */
    var geminiAnswers: Boolean
        get() = p.getBoolean("gemini_answers", true)
        set(v) = p.edit().putBoolean("gemini_answers", v).apply()
    var gtvLent: Boolean
        get() = p.getBoolean("gtv_lent", false)
        set(v) { p.edit().putBoolean("gtv_lent", v).commit() }
    /** Ghost TV's volume bar and levels over TCL's (VolumePanel). */
    var volumePanel: Boolean
        get() = p.getBoolean("volume_panel", true)
        set(v) = p.edit().putBoolean("volume_panel", v).apply()
    /** Screensaver starts after this many minutes without input; 0 = never (Ghost TV sets the TV's own setting). */
    var saverAfterMin: Int
        get() = p.getInt("saver_after_min", 0)
        set(v) = p.edit().putInt("saver_after_min", v).apply()
    /** TV goes to sleep after this many minutes without input; 0 = never. */
    var sleepAfterMin: Int
        get() = p.getInt("sleep_after_min", 0)
        set(v) = p.edit().putInt("sleep_after_min", v).apply()
    /** Ghost TV manages the screensaver and sleep times (off = the TV's own settings, as they were). */
    var powerManaged: Boolean
        get() = p.getBoolean("power_managed", true)
        set(v) = p.edit().putBoolean("power_managed", v).apply()
    /** The TV's own values from before Ghost TV changed them ("screen_off|sleep|saver_enabled"), for undo. */
    var powerOriginal: String
        get() = p.getString("power_original", "")!!
        set(v) = p.edit().putString("power_original", v).apply()
    /** Size of the page in the Jellyfin pop-up, percent (Jellyfin's TV layout is large for a window). */
    var webZoom: Int
        get() = p.getInt("web_zoom", 80)
        set(v) = p.edit().putInt("web_zoom", v).apply()
    /** Player shows in Google Home's now playing (a silent Cast session on this TV mirrors it). */
    var googleHomeNowPlaying: Boolean
        get() = p.getBoolean("gh_now_playing", true)
        set(v) = p.edit().putBoolean("gh_now_playing", v).apply()
    /** Pop-ups for new notifications (Google TV's Home app drew these). */
    var notifPopups: Boolean
        get() = p.getBoolean("notif_popups", true)
        set(v) = p.edit().putBoolean("notif_popups", v).apply()
    var qsNotifications: Boolean
        get() = p.getBoolean("qs_notif", true)
        set(v) = p.edit().putBoolean("qs_notif", v).apply()
    var qsDim: Boolean
        get() = p.getBoolean("qs_dim", true)
        set(v) = p.edit().putBoolean("qs_dim", v).apply()
    // Home screen layout
    /** Home rows in order. Ids: resume, latest, nextup, apps, favorites, libraries, movies, episodes. */
    var homeRows: List<String>
        get() {
            val saved = p.getString("home_rows", null)?.split(',')?.filter { it.isNotBlank() } ?: return HomeLayout.defaultRows
            // Once: the rows other apps publish join a saved layout, after "Your apps".
            if (!p.getBoolean("rows_app_channels", false)) {
                val add = listOf("watchnext", "appchannels").filter { it !in saved }
                val at = saved.indexOf("apps").let { if (it < 0) saved.size else it + 1 }
                val v = saved.take(at) + add + saved.drop(at)
                p.edit().putString("home_rows", v.joinToString(",")).putBoolean("rows_app_channels", true).apply()
                return v
            }
            // Once: the YouTube Music row joins a saved layout, after YouTube's.
            if (!p.getBoolean("rows_ytmusic", false) && p.getBoolean("rows_youtube", false)) {
                val v = if ("ytmusic" in saved) saved else {
                    val at = saved.indexOf("youtube").let { if (it < 0) saved.size else it + 1 }
                    saved.take(at) + "ytmusic" + saved.drop(at)
                }
                p.edit().putString("home_rows", v.joinToString(",")).putBoolean("rows_ytmusic", true).apply()
                return v
            }
            // Once: the YouTube row joins a saved layout, after your apps' rows.
            if (!p.getBoolean("rows_youtube", false)) {
                val v = if ("youtube" in saved) saved else {
                    val at = listOf("appchannels", "watchnext", "apps").map { saved.indexOf(it) }.firstOrNull { it >= 0 }?.plus(1) ?: saved.size
                    saved.take(at) + "youtube" + saved.drop(at)
                }
                p.edit().putString("home_rows", v.joinToString(",")).putBoolean("rows_youtube", true).apply()
                return v
            }
            return saved
        }
        set(v) = p.edit().putString("home_rows", v.joinToString(",")).apply()
    /** Top bar icons in order. Ids: inputs, playstore, screensaver, ghost, quickpanel. */
    var topIcons: List<String>
        get() = p.getString("top_icons", null)?.split(',')?.filter { it.isNotBlank() } ?: HomeLayout.defaultIcons
        set(v) = p.edit().putString("top_icons", v.joinToString(",")).apply()
    var welcomeBrand: String
        get() = p.getString("welcome_brand", "Ghost TV")!!
        set(v) = p.edit().putString("welcome_brand", v).apply()
    var welcomeTitle: String
        get() = p.getString("welcome_title", "Welcome home")!!
        set(v) = p.edit().putString("welcome_title", v).apply()
    var welcomeSub: String
        get() = p.getString("welcome_sub", "Your apps and your media, no ads.")!!
        set(v) = p.edit().putString("welcome_sub", v).apply()
    /** Whole-UI scale in percent (100 = Google TV size). */
    var uiScale: Int
        get() = p.getInt("ui_scale", 100)
        set(v) = p.edit().putInt("ui_scale", v).apply()
    /** Focus zoom: 0 none, 1 subtle, 2 normal, 3 large. */
    var focusZoom: Int
        get() = p.getInt("focus_zoom", 2)
        set(v) = p.edit().putInt("focus_zoom", v).apply()
    var cardTitles: Boolean
        get() = p.getBoolean("card_titles", true)
        set(v) = p.edit().putBoolean("card_titles", v).apply()
    /** Background when nothing is focused: 0 accent glow, 1 plain dark, 2 black. */
    var bgStyle: Int
        get() = p.getInt("bg_style", 0)
        set(v) = p.edit().putInt("bg_style", v).apply()
    /** Avatar: 0 Google account photo, 1 Jellyfin user picture, 2 initial letter, 3 a picture you chose, 4 Home Assistant profile picture. */
    var avatarSource: Int
        get() = p.getInt("avatar_src", 0)
        set(v) = p.edit().putInt("avatar_src", v).apply()
    /** Player accent, Jellyfin web theme colour (red on this server). */
    var playerAccent: Long
        get() = p.getLong("player_accent", 0xFFFF0000)
        set(v) = p.edit().putLong("player_accent", v).apply()
    // Player settings (cog menu), kept between videos and across updates.
    var playerAspect: Int
        get() = p.getInt("player_aspect", 0)
        set(v) = p.edit().putInt("player_aspect", v).apply()
    var playerQuality: Int
        get() = p.getInt("player_quality", 0)
        set(v) = p.edit().putInt("player_quality", v).apply()
    var playerSpeed: Float
        get() = p.getFloat("player_speed", 1f)
        set(v) = p.edit().putFloat("player_speed", v).apply()
    var playerRepeat: Int
        get() = p.getInt("player_repeat", 0)
        set(v) = p.edit().putInt("player_repeat", v).apply()
    var playerInfo: Boolean
        get() = p.getBoolean("player_info", false)
        set(v) = p.edit().putBoolean("player_info", v).apply()
    /** YouTube only: auto-skip SponsorBlock segments (sponsor, intro, self-promo, etc.). */
    var ytSkipSponsors: Boolean
        get() = p.getBoolean("yt_skip_sponsors", true)
        set(v) = p.edit().putBoolean("yt_skip_sponsors", v).apply()
    /** YouTube autoplay: when a video ends, YouTube's next pick plays after a short countdown. */
    var ytAutoplay: Boolean
        get() = p.getBoolean("yt_autoplay", true)
        set(v) = p.edit().putBoolean("yt_autoplay", v).apply()
    /** YouTube Shorts: when a Short ends, the next one plays (off = it loops, as in the YouTube app). */
    var ytShortsAuto: Boolean
        get() = p.getBoolean("yt_shorts_auto", true)
        set(v) = p.edit().putBoolean("yt_shorts_auto", v).apply()
    // ---- YouTube Music ----
    /** YouTube Music signs in with its own account (off: the YouTube account). */
    var ytmSeparate: Boolean
        get() = p.getBoolean("ytm_separate", false)
        set(v) = p.edit().putBoolean("ytm_separate", v).apply()
    /** Songs start with their video showing (off, as in YouTube Music: audio only, cover art). */
    var ytmVideo: Boolean
        get() = p.getBoolean("ytm_video", false)
        set(v) = p.edit().putBoolean("ytm_video", v).apply()
    /** Lyrics beside the cover art, when the song has them. */
    var ytmLyrics: Boolean
        get() = p.getBoolean("ytm_lyrics", true)
        set(v) = p.edit().putBoolean("ytm_lyrics", v).apply()
    var ytmHome: Boolean
        get() = p.getBoolean("ytm_home", true)
        set(v) = p.edit().putBoolean("ytm_home", v).apply()
    /** SponsorBlock's "non-music" parts of music videos: 0 off, 1 Skip button, 2 skip automatically. */
    var ytmOfftopic: Int
        get() = p.getInt("ytm_offtopic", SB_AUTO)
        set(v) = p.edit().putInt("ytm_offtopic", v).apply()
    /** First tab of YouTube Music: home, explore, library, search. */
    var ytmStart: String
        get() = p.getString("ytm_start", "home") ?: "home"
        set(v) = p.edit().putString("ytm_start", v).apply()
    var ytmShuffle: Boolean
        get() = p.getBoolean("ytm_shuffle", false)
        set(v) = p.edit().putBoolean("ytm_shuffle", v).apply()
    /** 0 off, 1 all, 2 one (Player.REPEAT_MODE_*). */
    var ytmRepeat: Int
        get() = p.getInt("ytm_repeat", 0)
        set(v) = p.edit().putInt("ytm_repeat", v).apply()
    var ytmSpeed: Float
        get() = p.getFloat("ytm_speed", 1f)
        set(v) = p.edit().putFloat("ytm_speed", v).apply()
    /** Always the best audio the song has (off: adapts to the connection). */
    var ytmBestAudio: Boolean
        get() = p.getBoolean("ytm_best_audio", true)
        set(v) = p.edit().putBoolean("ytm_best_audio", v).apply()
    /** Plays count in your YouTube Music history (and recommendations). */
    var ytmHistory: Boolean
        get() = p.getBoolean("ytm_history", true)
        set(v) = p.edit().putBoolean("ytm_history", v).apply()

    /** Show the YouTube row (browse) on Home. */
    var ytHome: Boolean
        get() = p.getBoolean("yt_home", true)
        set(v) = p.edit().putBoolean("yt_home", v).apply()
    /** Mirror of "pause watch history" on your YouTube account (YouTube keeps the real setting). */
    var ytHistoryPaused: Boolean
        get() = p.getBoolean("yt_history_paused", false)
        set(v) = p.edit().putBoolean("yt_history_paused", v).apply()
    /** YouTube only: highest video height to play (0 = Auto). */
    var ytQuality: Int
        get() = p.getInt("yt_quality", 0)
        set(v) = p.edit().putInt("yt_quality", v).apply()
    /**
     * YouTube only: what SponsorBlock does per category ([SB_CATS]), as in SmartTube:
     * [SB_OFF], [SB_BUTTON] (a Skip button for 8 s) or [SB_AUTO] (skipped straight away).
     * Before build 196 a category was either skipped or not ("yt_sponsor_cats"); those keep
     * their setting, except previews, which become a button (often informative).
     */
    fun ytSbAction(cat: String): Int {
        if (p.contains("yt_sb_$cat")) return p.getInt("yt_sb_$cat", SB_OFF)
        val old = p.getString("yt_sponsor_cats", null)?.split(',')
        return when {
            cat == "preview" -> SB_BUTTON
            old != null -> if (cat in old) SB_AUTO else SB_OFF
            else -> SB_DEFAULT[cat] ?: SB_OFF
        }
    }
    fun setYtSbAction(cat: String, v: Int) = p.edit().putInt("yt_sb_$cat", v).apply()
    /** The categories to ask SponsorBlock for (all not off), comma separated. */
    val ytSponsorCats: String get() = SB_CATS.map { it.first }.filter { ytSbAction(it) != SB_OFF }.joinToString(",")

    /** Home previews: play trailers/video behind the hero after resting on an item. */
    var previews: Boolean
        get() = p.getBoolean("previews", true)
        set(v) = p.edit().putBoolean("previews", v).apply()

    /** Persistent diagnostics log in /sdcard/GhostTV/logs (about 470 MB at most). */
    var diagLogging: Boolean
        get() = p.getBoolean("diag_logging", true)
        set(v) = p.edit().putBoolean("diag_logging", v).apply()

    /** Previews as a server-converted 720p H.264 stream (lighter on the TV's video chip). */
    var previewLight: Boolean
        get() = p.getBoolean("preview_light", true)
        set(v) = p.edit().putBoolean("preview_light", v).apply()

    /** Shizuku+ start key ("auth" extra from Shizuku+ › Intents). Stays on the TV. */
    var shizukuKey: String
        get() = p.getString("shizuku_key", "")!!
        set(v) = p.edit().putString("shizuku_key", v.trim()).apply()

    /** Sleep timer: elapsedRealtime when the TV goes to standby, 0 = off. */
    var sleepAt: Long
        get() = p.getLong("sleep_at", 0L)
        set(v) = p.edit().putLong("sleep_at", v).apply()

    /** Raw string values for helpers that keep their own format. Written with commit(): on disk before it returns. */
    fun raw(key: String): String? = p.getString(key, null)
    fun putRaw(key: String, v: String?) { p.edit().apply { if (v == null) remove(key) else putString(key, v) }.commit() }

    companion object {
        const val HA_TAB = 1
        const val HA_PANEL = 2
    }
}

const val SB_OFF = 0
const val SB_BUTTON = 1
const val SB_AUTO = 2
/** SponsorBlock categories (key to the name shown), in SmartTube's order. */
val SB_CATS = listOf("sponsor" to "Sponsors", "selfpromo" to "Self-promotion", "interaction" to "Like/subscribe reminders",
    "intro" to "Intros", "outro" to "End cards / credits", "preview" to "Previews / recaps",
    "music_offtopic" to "Non-music in music videos", "filler" to "Filler / tangents")
private val SB_DEFAULT = mapOf("sponsor" to SB_AUTO, "selfpromo" to SB_AUTO, "interaction" to SB_AUTO, "intro" to SB_AUTO,
    "outro" to SB_AUTO, "preview" to SB_BUTTON, "music_offtopic" to SB_AUTO, "filler" to SB_OFF)
fun sbActionName(a: Int) = when (a) { SB_AUTO -> "Skip automatically"; SB_BUTTON -> "Show a Skip button"; else -> "Off" }
/** Next setting when a row is pressed: automatic -> button -> off -> automatic. */
fun sbNext(a: Int) = when (a) { SB_AUTO -> SB_BUTTON; SB_BUTTON -> SB_OFF; else -> SB_AUTO }
