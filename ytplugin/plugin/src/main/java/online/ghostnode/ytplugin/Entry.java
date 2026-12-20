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
    public static final int API = 2;
    private static volatile boolean ready;

    private Entry() {}

    /**
     * Context for the library: Ghost TV's, but with the plugin file's assets and resources
     * (YouTube's JS for stream links and tokens lives in the plugin's assets).
     */
    private static final class PluginContext extends ContextWrapper {
        private final Resources res;
        PluginContext(Context base, Resources res) { super(base); this.res = res; }
        @Override public Resources getResources() { return res; }
        @Override public AssetManager getAssets() { return res.getAssets(); }
        // The library keeps getApplicationContext(): it has to stay this one.
        @Override public Context getApplicationContext() { return this; }
    }

    public static String init(Context ctx, String apkPath) {
        try {
            if (ready) return ok().toString();
            Context app = ctx.getApplicationContext();
            PackageInfo pi = app.getPackageManager().getPackageArchiveInfo(apkPath, 0);
            ApplicationInfo ai = pi.applicationInfo;
            ai.sourceDir = apkPath; ai.publicSourceDir = apkPath;
            Resources res = app.getPackageManager().getResourcesForApplication(ai);
            GlobalPreferences.instance(new PluginContext(app, res));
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

    public static String signOut() {
        try {
            SignInService s = yt().getSignInService();
            if (s.getSelectedAccount() != null) s.removeAccount(s.getSelectedAccount());
            return ok().toString();
        } catch (Throwable t) { return err(t); }
    }

    // ---- helpers -------------------------------------------------------------------------
    private static JSONObject item(MediaItem i) throws Exception {
        return new JSONObject().put("id", i.getVideoId()).put("title", i.getTitle())
            .put("author", i.getAuthor()).put("second", i.getSecondTitle() == null ? null : i.getSecondTitle().toString())
            .put("thumb", i.getCardImageUrl()).put("durationMs", i.getDurationMs()).put("live", i.isLive())
            .put("percentWatched", i.getPercentWatched()).put("badge", i.getBadgeText()).put("shorts", i.isShorts());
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
