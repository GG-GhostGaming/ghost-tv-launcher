package online.ghostnode.ytplugin;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.ServiceManager;
import com.liskovsoft.mediaserviceinterfaces.SignInService;
import com.liskovsoft.mediaserviceinterfaces.data.ChapterItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle;
import com.liskovsoft.mediaserviceinterfaces.data.SponsorSegment;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.liskovsoft.youtubeapi.service.internal.MediaServiceData;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Ghost TV's door into SmartTube's YouTube library. Ghost TV loads this class from the plugin
 * file in its own sealed class loader and calls these static methods by reflection, so only
 * plain types cross: a Context in, JSON text out. Every call blocks (network): call off the
 * main thread. Errors come back as {"error": "..."}; nothing is thrown across.
 *
 * Keep the method names and the JSON fields stable: Ghost TV and the plugin update separately.
 */
public final class Entry {
    /** Bumped when a method or field Ghost TV relies on changes. */
    public static final int API = 5;
    private static volatile boolean ready;

    private Entry() {}

    /**
     * Context for the library: Ghost TV's, but with the plugin file's assets and resources
     * (YouTube's JS for stream links and tokens lives in the plugin's assets).
     */
    private static final class PluginContext extends ContextWrapper {
        private final Resources res;
        /** Null: the library's usual settings and files. A name: its own (a second account). */
        private final String space;
        PluginContext(Context base, Resources res, String space) { super(base); this.res = res; this.space = space; }
        @Override public Resources getResources() { return res; }
        @Override public AssetManager getAssets() { return res.getAssets(); }
        // The library keeps getApplicationContext(): it has to stay this one.
        @Override public Context getApplicationContext() { return this; }
        @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences(space == null ? name : space + "_" + name, mode);
        }
        @Override public java.io.File getFilesDir() { return sub(super.getFilesDir()); }
        @Override public java.io.File getCacheDir() { return sub(super.getCacheDir()); }
        private java.io.File sub(java.io.File f) {
            if (space == null) return f;
            java.io.File d = new java.io.File(f, "space_" + space); d.mkdirs(); return d;
        }
    }

    public static String init(Context ctx, String apkPath) { return initSpace(ctx, apkPath, null); }

    /**
     * API 5: as init, but the library keeps its account and settings apart, under [space]
     * (YouTube Music signed in with another account). Null: shared with the YouTube plugin.
     */
    public static String initSpace(Context ctx, String apkPath, String space) {
        try {
            if (ready) return ok().toString();
            Context app = ctx.getApplicationContext();
            PackageInfo pi = app.getPackageManager().getPackageArchiveInfo(apkPath, 0);
            ApplicationInfo ai = pi.applicationInfo;
            ai.sourceDir = apkPath; ai.publicSourceDir = apkPath;
            Resources res = app.getPackageManager().getResourcesForApplication(ai);
            GlobalPreferences.instance(new PluginContext(app, res, space));
            ready = true;
            return ok().put("api", API).put("version", pi.versionName).toString();
        } catch (Throwable t) { return err(t); }
    }

    private static ServiceManager yt() { return YouTubeServiceManager.instance(); }
    private static MediaItemService items() { return yt().getMediaItemService(); }

    /** What to play: a DASH manifest (text) or HLS / DASH links, and the headers YouTube expects. */
    public static String play(String videoId) {
        try {
            MediaItemFormatInfo f = items().getFormatInfo(videoId);
            // Ghost TV's player reads DASH and HLS, not SABR (YouTube's newest stream format):
            // answers with only SABR move to the library's next YouTube client (the one that
            // works is remembered for next time), as SmartTube's own error fixer does.
            JSONArray tried = new JSONArray();
            for (int i = 0; i < 12 && f != null && !f.isUnplayable() && !usable(f); i++) {
                tried.put(f.getClientInfo() == null ? "?" : f.getClientInfo().getClientName());
                yt().switchNextClientNow();
                f = items().getFormatInfo(videoId);
            }
            if (f == null) return new JSONObject().put("error", "no answer from YouTube").toString();
            JSONObject o = ok()
                .put("videoId", f.getVideoId()).put("title", f.getTitle()).put("author", f.getAuthor())
                .put("channelId", f.getChannelId()).put("description", f.getDescription())
                .put("live", f.isLive()).put("liveContent", f.isLiveContent()).put("dvr", f.isLiveDvrEnabled())
                .put("durationMs", f.getMediaDurationMs()).put("startMs", f.getStartTimeMs())
                .put("unplayable", f.isUnplayable()).put("reason", f.getPlayabilityReason())
                .put("userAgent", f.getClientInfo() == null ? null : f.getClientInfo().getUserAgent()).put("poToken", f.getPoToken()).put("visitor", f.getVisitorCookie())
                .put("client", f.getClientInfo() == null ? null : f.getClientInfo().getClientName()).put("expiresMs", f.getStreamsExpireTimeMs())
                .put("volume", f.getVolumeLevel())
                // What SmartTube's player sends when it fetches the streams.
                .put("httpUserAgent", com.liskovsoft.googlecommon.common.helpers.DefaultHeaders.APP_USER_AGENT)
                .put("sabrOnly", f.containsSabrFormats() && !f.containsDashFormats() && !f.containsHlsUrl());
            if (f.containsHlsUrl()) o.put("hls", f.getHlsManifestUrl());
            if (f.containsDashUrl()) o.put("dashUrl", f.getDashManifestUrl());
            if (f.containsDashFormats() && !f.isLive()) o.put("mpd", read(f.createMpdStream()));
            if (f.containsUrlFormats()) o.put("urls", new JSONArray(f.createUrlList()));
            JSONArray subs = new JSONArray();
            List<MediaSubtitle> ss = f.getSubtitles();
            if (ss != null) for (MediaSubtitle s : ss) subs.put(new JSONObject()
                .put("url", s.getBaseUrl()).put("lang", s.getLanguageCode()).put("name", s.getName())
                .put("mime", s.getMimeType()).put("kind", s.getType()).put("translatable", s.isTranslatable()));
            o.put("subtitles", subs);
            o.put("skippedClients", tried);
            // The audio to default to: the original track's language (YouTube tags the original
            // audio with track id ".4"); dubs are separate languages that ExoPlayer would otherwise
            // pick from the manifest at random (its audio adaptation sets aren't ordered).
            java.util.LinkedHashSet<String> langs = new java.util.LinkedHashSet<>();
            String originalLang = null;
            java.util.List<com.liskovsoft.mediaserviceinterfaces.data.MediaFormat> fmts = f.getAdaptiveFormats();
            if (fmts != null) for (com.liskovsoft.mediaserviceinterfaces.data.MediaFormat m : fmts) {
                if (m.getMimeType() == null || !m.getMimeType().contains("audio")) continue;
                String lang = m.getLanguage();
                if (lang != null) langs.add(lang);
                String tid = m.getAudioTrackId();
                if (tid != null && lang != null) {
                    String[] parts = tid.split("\\.");
                    if (parts.length == 2 && "4".equals(parts[1])) originalLang = lang;
                }
            }
            if (originalLang != null) o.put("audioLanguage", originalLang);
            if (langs.size() > 1) o.put("audioLanguages", new JSONArray(langs));
            return o.toString();
        } catch (Throwable t) { return err(t); }
    }

    private static boolean usable(MediaItemFormatInfo f) {
        return f.containsDashFormats() || f.containsHlsUrl() || f.containsDashUrl();
    }

    /**
     * The streams stopped working (403 and the like): the next play() asks as another YouTube
     * client, as SmartTube does on playback errors.
     */
    public static String failed(String videoId) {
        try { yt().switchNextClientNow(); return ok().toString(); }
        catch (Throwable t) { return err(t); }
    }

    /** The video's page: counts, chapters, the next video and the "more videos" rows. */
    public static String details(String videoId) {
        try {
            MediaItemMetadata m = items().getMetadata(videoId);
            if (m == null) return new JSONObject().put("error", "no details").toString();
            JSONObject o = ok()
                .put("title", m.getTitle()).put("author", m.getAuthor()).put("authorImage", m.getAuthorImageUrl())
                .put("channelId", m.getChannelId()).put("description", m.getDescription())
                .put("views", m.getViewCount()).put("likes", m.getLikeCount()).put("dislikes", m.getDislikeCount())
                .put("subscribers", m.getSubscriberCount()).put("published", m.getPublishedDate())
                .put("subscribed", m.isSubscribed()).put("likeStatus", m.getLikeStatus())
                .put("live", m.isLive()).put("percentWatched", m.getPercentWatched());
            if (m.getNextVideo() != null) o.put("next", item(m.getNextVideo()));
            JSONArray ch = new JSONArray();
            if (m.getChapters() != null) for (ChapterItem c : m.getChapters())
                ch.put(new JSONObject().put("title", c.getTitle()).put("startMs", c.getStartTimeMs()).put("image", c.getCardImageUrl()));
            o.put("chapters", ch);
            JSONArray rows = new JSONArray();
            if (m.getSuggestions() != null) for (MediaGroup g : m.getSuggestions()) {
                if (g == null || g.getMediaItems() == null) continue;
                JSONArray its = new JSONArray();
                for (MediaItem i : g.getMediaItems()) if (i.getVideoId() != null) its.put(item(i));
                if (its.length() > 0) rows.put(new JSONObject().put("title", g.getTitle()).put("items", its));
            }
            o.put("rows", rows);
            return o.toString();
        } catch (Throwable t) { return err(t); }
    }

    /** SponsorBlock segments (all categories unless some are given, comma separated). */
    public static String sponsor(String videoId, String categories) {
        try {
            List<SponsorSegment> ss;
            if (categories == null || categories.isEmpty()) ss = items().getSponsorSegments(videoId);
            else {
                Set<String> cats = new HashSet<>();
                for (String c : categories.split(",")) if (!c.trim().isEmpty()) cats.add(c.trim());
                ss = items().getSponsorSegments(videoId, cats);
            }
            JSONArray a = new JSONArray();
            if (ss != null) for (SponsorSegment s : ss)
                a.put(new JSONObject().put("startMs", s.getStartMs()).put("endMs", s.getEndMs()).put("category", s.getCategory()).put("action", s.getAction()));
            return ok().put("segments", a).toString();
        } catch (Throwable t) { return err(t); }
    }

    /** Watch history on the signed-in account (where you left off). */
    public static String history(String videoId, long positionMs) {
        try { items().updateHistoryPosition(videoId, positionMs / 1000f); return ok().toString(); }
        catch (Throwable t) { return err(t); }
    }

    // ---- Sign in: a code to enter at youtube.com/activate (on your phone) ----------------
    private static volatile String code;
    private static volatile String signInError;
    private static io.reactivex.disposables.Disposable signIn;

    public static synchronized String signInStart() {
        try {
            SignInService s = yt().getSignInService();
            // Already signed in: don't start a new device-code flow (that's what made it
            // ask for a code every time). Just report the signed-in state.
            if (s.isSigned()) { code = null; return signInState(); }
            if (signIn != null && !signIn.isDisposed()) return signInState();
            code = null; signInError = null;
            signIn = s.signInObserve().subscribeOn(io.reactivex.schedulers.Schedulers.io()).subscribe(
                c -> code = c, e -> signInError = String.valueOf(e.getMessage()), () -> code = null);
            return signInState();
        } catch (Throwable t) { return err(t); }
    }

    public static String signInState() {
        try {
            SignInService s = yt().getSignInService();
            JSONObject o = ok().put("signedIn", s.isSigned()).put("url", "https://youtube.com/activate");
            if (code != null) o.put("code", code);
            if (signInError != null) o.put("error", signInError);
            if (s.getSelectedAccount() != null) o.put("account", s.getSelectedAccount().getName());
            return o.toString();
        } catch (Throwable t) { return err(t); }
    }

    /**
     * API 4: a YouTube API request through the library's own HTTP client, so it's signed in as
     * the library's account (its auth header is added there; Ghost TV never sees the token).
     * [url] must be a YouTube API address (https://www.youtube.com/youtubei/v1/...); [body] JSON.
     * For YouTube Music (the music plugin and its probes). {"code": http code, "body": text}.
     */
    public static String raw(String url, String body) {
        try {
            if (!url.startsWith("https://www.youtube.com/youtubei/v1/") && !url.startsWith("https://music.youtube.com/youtubei/v1/"))
                throw new IllegalArgumentException("not a YouTube API address");
            yt().getSignInService().isSigned();   // loads the account (and its auth header)
            okhttp3.OkHttpClient client = null;
            Class<?> h = Class.forName("com.liskovsoft.googlecommon.common.helpers.RetrofitOkHttpHelper");
            for (java.lang.reflect.Method m : h.getDeclaredMethods())
                if (m.getName().startsWith("getClient") && m.getParameterTypes().length == 0 && java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    m.setAccessible(true); client = (okhttp3.OkHttpClient) m.invoke(null); break; }
            if (client == null) throw new IllegalStateException("the library's HTTP client wasn't found");
            okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(url)
                .post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), body));
            if (url.startsWith("https://music.youtube.com/")) {
                rb.header("Origin", "https://music.youtube.com").header("Referer", "https://music.youtube.com/");
                // The library signs only youtube.com / googleapis addresses: sign this one the same way.
                java.lang.reflect.Method ah = null;
                for (java.lang.reflect.Method m : h.getDeclaredMethods()) if (m.getName().equals("getAuthHeaders") && m.getParameterTypes().length == 0) ah = m;
                if (ah != null) { ah.setAccessible(true); java.util.Map<?, ?> hs = (java.util.Map<?, ?>) ah.invoke(null);
                    if (hs != null) for (java.util.Map.Entry<?, ?> e : hs.entrySet()) if (e.getValue() != null) rb.header(String.valueOf(e.getKey()), String.valueOf(e.getValue())); }
            }
            okhttp3.Response r = client.newCall(rb.build()).execute();
            String text = r.body() != null ? r.body().string() : "";
            return ok().put("code", r.code()).put("body", text).toString();
        } catch (Throwable t) { return err(t); }
    }

    public static String signOut() {
        try {
            SignInService s = yt().getSignInService();
            if (s.getSelectedAccount() != null) s.removeAccount(s.getSelectedAccount());
            return ok().toString();
        } catch (Throwable t) { return err(t); }
    }

    // ---- Browse: Home, Subscriptions, Trending, History, Search; "more" continues a row ----
    private static final java.util.Map<String, MediaGroup> pages = new java.util.LinkedHashMap<String, MediaGroup>() {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, MediaGroup> e) { return size() > 80; }
    };
    private static int pageSeq;

    public static String browse(String kind, String query) {
        try {
            com.liskovsoft.mediaserviceinterfaces.ContentService cs = yt().getContentService();
            List<MediaGroup> groups = new java.util.ArrayList<>();
            switch (kind) {
                case "home": addAll(groups, cs.getHome()); break;
                case "subscriptions": add(groups, cs.getSubscriptions()); break;
                case "history": add(groups, cs.getHistory()); break;
                case "trending": addAll(groups, cs.getTrendingObserve().blockingFirst()); break;
                case "shorts": add(groups, cs.getShortsObserve().blockingFirst()); break;
                case "search": addAll(groups, cs.getSearch(query)); break;
                case "more": {
                    MediaGroup g; synchronized (pages) { g = pages.get(query); }
                    if (g != null) add(groups, cs.continueGroup(g));
                    break;
                }
                default: return new JSONObject().put("error", "unknown feed " + kind).toString();
            }
            JSONArray rows = new JSONArray();
            for (MediaGroup g : groups) {
                if (g == null || g.getMediaItems() == null) continue;
                JSONArray its = new JSONArray();
                for (MediaItem i : g.getMediaItems()) if (i.getVideoId() != null) its.put(item(i));
                if (its.length() == 0) continue;
                JSONObject row = new JSONObject().put("title", g.getTitle() == null ? "" : g.getTitle()).put("items", its);
                if (g.getNextPageKey() != null) {
                    String key; synchronized (pages) { key = "p" + (++pageSeq); pages.put(key, g); }
                    row.put("more", key);
                }
                rows.put(row);
            }
            return ok().put("rows", rows).put("signedIn", yt().getSignInService().isSigned()).toString();
        } catch (Throwable t) { return err(t); }
    }

    private static void add(List<MediaGroup> to, MediaGroup g) { if (g != null) to.add(g); }
    private static void addAll(List<MediaGroup> to, List<MediaGroup> gs) { if (gs != null) to.addAll(gs); }

    // ---- Like / dislike / subscribe (needs sign-in) --------------------------------------
    /** what: like, unlike, dislike, undislike. */
    public static String rate(String videoId, String what) {
        try {
            MediaItem it = idItem(videoId);
            switch (what) {
                case "like": items().setLike(it); break;
                case "unlike": items().removeLike(it); break;
                case "dislike": items().setDislike(it); break;
                case "undislike": items().removeDislike(it); break;
                default: return new JSONObject().put("error", "unknown rating " + what).toString();
            }
            return ok().toString();
        } catch (Throwable t) { return err(t); }
    }

    public static String subscribe(String channelId, String on) {
        try {
            if ("true".equals(on)) items().subscribe(channelId); else items().unsubscribe(channelId);
            return ok().toString();
        } catch (Throwable t) { return err(t); }
    }

    /** A MediaItem that only knows its video id (all the rating calls read). */
    private static MediaItem idItem(final String videoId) {
        return (MediaItem) java.lang.reflect.Proxy.newProxyInstance(MediaItem.class.getClassLoader(), new Class<?>[]{MediaItem.class},
            (p, m, a) -> {
                String n = m.getName();
                if (n.equals("getVideoId")) return videoId;
                if (n.equals("hashCode")) return videoId.hashCode();
                if (n.equals("equals")) return a != null && a.length == 1 && p == a[0];
                if (n.equals("toString")) return "MediaItem(" + videoId + ")";
                Class<?> r = m.getReturnType();
                if (r == boolean.class) return false;
                if (r == int.class) return 0;
                if (r == long.class) return 0L;
                if (r == float.class) return 0f;
                if (r == double.class) return 0d;
                return null;
            });
    }

    // ---- SmartTube's own content settings (kept by the library, persisted) ---------------
    private static final int UPCOMING = MediaServiceData.CONTENT_UPCOMING_HOME | MediaServiceData.CONTENT_UPCOMING_SUBSCRIPTIONS
        | MediaServiceData.CONTENT_UPCOMING_CHANNEL;

    private static int flag(String key) {
        switch (key) {
            case "hideShorts": return MediaServiceData.CONTENT_SHORTS_ALL;
            case "hideWatchedHome": return MediaServiceData.CONTENT_WATCHED_HOME;
            case "hideWatchedSubs": return MediaServiceData.CONTENT_WATCHED_SUBSCRIPTIONS;
            case "hideUpcoming": return UPCOMING;
            case "hideMixes": return MediaServiceData.CONTENT_MIXES;
            default: return 0;
        }
    }

    public static String settings() {
        try {
            MediaServiceData d = MediaServiceData.instance();
            JSONObject o = ok();
            for (String k : new String[]{"hideShorts", "hideWatchedHome", "hideWatchedSubs", "hideUpcoming", "hideMixes"})
                o.put(k, d.isContentHidden(flag(k)));
            o.put("moreSubtitles", d.isMoreSubtitlesUnlocked());
            return o.toString();
        } catch (Throwable t) { return err(t); }
    }

    /** key: one of settings()'s, or pauseHistory; value "true"/"false". Also clearHistory / clearSearchHistory. */
    public static String setSetting(String key, String value) {
        try {
            boolean on = "true".equals(value);
            MediaServiceData d = MediaServiceData.instance();
            switch (key) {
                case "moreSubtitles": d.setMoreSubtitlesUnlocked(on); break;
                case "pauseHistory": yt().getContentService().enableHistory(!on); break;
                case "clearHistory": yt().getContentService().clearHistory(); break;
                case "clearSearchHistory": yt().getContentService().clearSearchHistory(); break;
                default: {
                    int f = flag(key);
                    if (f == 0) return new JSONObject().put("error", "unknown setting " + key).toString();
                    d.setContentHidden(f, on);
                }
            }
            return settings();
        } catch (Throwable t) { return err(t); }
    }

    // ---- helpers -------------------------------------------------------------------------
    private static JSONObject item(MediaItem i) throws Exception {
        return new JSONObject().put("id", i.getVideoId()).put("title", i.getTitle())
            .put("author", i.getAuthor()).put("second", i.getSecondTitle() == null ? null : i.getSecondTitle().toString())
            .put("thumb", i.getCardImageUrl()).put("durationMs", i.getDurationMs()).put("live", i.isLive())
            .put("percentWatched", i.getPercentWatched()).put("badge", i.getBadgeText()).put("shorts", i.isShorts())
            .put("channelId", i.getChannelId());
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return null;
        try (InputStream s = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384]; int n;
            while ((n = s.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }

    private static JSONObject ok() throws Exception { return new JSONObject().put("ok", true); }

    private static String err(Throwable t) {
        try { return new JSONObject().put("error", t.getClass().getSimpleName() + ": " + t.getMessage()).toString(); }
        catch (Exception e) { return "{\"error\":\"?\"}"; }
    }
}
