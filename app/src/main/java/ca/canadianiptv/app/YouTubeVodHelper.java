package ca.canadianiptv.app;

import android.content.Context;
import android.text.TextUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Curated official free YouTube channels & playlists for Free VOD.
 * Playback uses the official YouTube IFrame Player API inside an in-app WebView only.
 */
final class YouTubeVodHelper {

    static final String PREFIX_YT_VIDEO = "yt_video:";
    static final String EMBED_BASE_ORIGIN = "https://canadianiptv.app/";

    static final String COL_YT_ALL = "yt_all";
    static final String COL_YT_FLUFFY = "yt_fluffy";
    static final String COL_YT_WWE_VAULT = "yt_wwe_vault";
    static final String COL_YT_WCW = "yt_wcw";

    private static final long MEM_TTL_MS = 30L * 60L * 1000L;
    private static final long DISK_TTL_MS = 6L * 60L * 60L * 1000L;
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";

    private static final ExecutorService FEED_POOL = Executors.newFixedThreadPool(4);
    private static final ConcurrentHashMap<String, CacheEntry> MEM_CACHE = new ConcurrentHashMap<>();

    private YouTubeVodHelper() {}

    static boolean isYouTubeCollection(String collectionId) {
        return collectionId != null && collectionId.startsWith("yt_");
    }

    static boolean isYouTubeItem(String rawId) {
        if (rawId == null) return false;
        String clean = rawId.trim().replaceFirst("(?i)^archive_item:", "").trim();
        return clean.toLowerCase(Locale.ROOT).startsWith(PREFIX_YT_VIDEO);
    }

    static String extractVideoId(String rawId) {
        if (rawId == null) return "";
        String t = rawId.trim().replaceFirst("(?i)^archive_item:", "").trim();
        if (t.toLowerCase(Locale.ROOT).startsWith(PREFIX_YT_VIDEO)) {
            t = t.substring(PREFIX_YT_VIDEO.length()).trim();
        }
        return t;
    }

    static String toItemId(String videoId) {
        String clean = extractVideoId(videoId);
        return clean.isEmpty() ? "" : PREFIX_YT_VIDEO + clean;
    }

    static String posterUrlForVideoId(String videoId) {
        String clean = extractVideoId(videoId);
        if (clean.isEmpty()) return "";
        return "https://i.ytimg.com/vi/" + clean + "/hqdefault.jpg";
    }

    static String watchUrlForVideoId(String videoId) {
        String clean = extractVideoId(videoId);
        return clean.isEmpty() ? "https://www.youtube.com/" : "https://www.youtube.com/watch?v=" + clean;
    }

    static String collectionTitle(String collectionId) {
        if (COL_YT_FLUFFY.equals(collectionId)) return "🎤 Gabriel Iglesias (@fluffyguy)";
        if (COL_YT_WWE_VAULT.equals(collectionId)) return "🏆 WWE Vault (@WWEVault)";
        if (COL_YT_WCW.equals(collectionId)) return "⚡ WCW Official (@WCW)";
        return "📺 YouTube • Official Free Shows";
    }

    static final class YtEntry {
        final String videoId;
        final String title;
        final String year;
        final String publishedIso;
        final String description;
        final String creator;
        final String sourceLabel;

        YtEntry(String videoId, String title, String year, String publishedIso,
                String description, String creator, String sourceLabel) {
            this.videoId = videoId == null ? "" : videoId.trim();
            this.title = title == null ? "" : title.trim();
            this.year = year == null ? "" : year.trim();
            this.publishedIso = publishedIso == null ? "" : publishedIso.trim();
            this.description = description == null ? "" : description.trim();
            this.creator = creator == null ? "" : creator.trim();
            this.sourceLabel = sourceLabel == null ? "" : sourceLabel.trim();
        }

        ArchiveVodHelper.ArchiveItem toArchiveItem() {
            return new ArchiveVodHelper.ArchiveItem(
                toItemId(videoId),
                title,
                year,
                description,
                creator,
                0L,
                0.0,
                sourceLabel
            );
        }
    }

    static final class FetchResult {
        final ArrayList<ArchiveVodHelper.ArchiveItem> items;
        final int totalCount;
        final boolean fromCache;

        FetchResult(ArrayList<ArchiveVodHelper.ArchiveItem> items, int totalCount, boolean fromCache) {
            this.items = items;
            this.totalCount = totalCount;
            this.fromCache = fromCache;
        }
    }

    private static final class CacheEntry {
        final long fetchedAt;
        final ArrayList<YtEntry> entries;

        CacheEntry(long fetchedAt, ArrayList<YtEntry> entries) {
            this.fetchedAt = fetchedAt;
            this.entries = entries;
        }
    }

    private static final class FeedSource {
        final String url;
        final String defaultCreator;
        final String label;

        FeedSource(String url, String defaultCreator, String label) {
            this.url = url;
            this.defaultCreator = defaultCreator;
            this.label = label;
        }
    }

    private static String channelFeed(String channelId) {
        return "https://www.youtube.com/feeds/videos.xml?channel_id=" + channelId;
    }

    private static String playlistFeed(String playlistId) {
        return "https://www.youtube.com/feeds/videos.xml?playlist_id=" + playlistId;
    }

    private static List<YtEntry> pinnedFluffySpecials() {
        List<YtEntry> pinned = new ArrayList<>();
        pinned.add(new YtEntry(
            "vRgD2XaAzzQ",
            "Aloha Fluffy - Full Special | Gabriel Iglesias",
            "2013",
            "2023-07-01T00:00:00+00:00",
            "Official full-length comedy special filmed live in Hawaii by Gabriel Iglesias (@fluffyguy).",
            "Gabriel Iglesias",
            "Gabriel Iglesias • Full Special"
        ));
        pinned.add(new YtEntry(
            "HMGd3rZjh0k",
            "Hot and Fluffy - Full Special | Gabriel Iglesias",
            "2007",
            "2022-05-01T00:00:00+00:00",
            "Official full-length stand-up special by Gabriel Iglesias (@fluffyguy).",
            "Gabriel Iglesias",
            "Gabriel Iglesias • Full Special"
        ));
        pinned.add(new YtEntry(
            "wIXkKHni5uw",
            "Fast & Fluffy | Gabriel Iglesias",
            "2022",
            "2022-11-01T00:00:00+00:00",
            "Official Gabriel Iglesias special presentation streamed free on @fluffyguy.",
            "Gabriel Iglesias",
            "Gabriel Iglesias • Special"
        ));
        pinned.add(new YtEntry(
            "yJD0HkJ1YPs",
            "Fluffy’s Guide to Living Your Best Life | Gabriel Iglesias",
            "2024",
            "2024-06-01T00:00:00+00:00",
            "Official full episode & stand-up compilation from Gabriel Iglesias (@fluffyguy).",
            "Gabriel Iglesias",
            "Gabriel Iglesias • Official"
        ));
        pinned.add(new YtEntry(
            "Js8hSsF-T-M",
            "Thanksgiving With Fluffy! Laugh Until You’re Stuffed! | Gabriel Iglesias",
            "2023",
            "2023-11-20T00:00:00+00:00",
            "Official holiday comedy special compilation on Gabriel Iglesias (@fluffyguy).",
            "Gabriel Iglesias",
            "Gabriel Iglesias • Official"
        ));
        pinned.add(new YtEntry(
            "_NHYLqAlf7U",
            "Trick or Treat with Fluffy | Gabriel Iglesias",
            "2023",
            "2023-10-25T00:00:00+00:00",
            "Official Halloween comedy special from Gabriel Iglesias (@fluffyguy).",
            "Gabriel Iglesias",
            "Gabriel Iglesias • Official"
        ));
        return pinned;
    }

    private static List<FeedSource> sourcesForChannelCollection(String colId) {
        List<FeedSource> list = new ArrayList<>();
        if (COL_YT_FLUFFY.equals(colId)) {
            list.add(new FeedSource(playlistFeed("PLKTvI-SulrPY"), "Gabriel Iglesias", "Gabriel Iglesias • Full Specials"));
            list.add(new FeedSource(playlistFeed("PLvq0XMapzRtTtlBkEeCty759meYBadLTF"), "Gabriel Iglesias", "Gabriel Iglesias • Fluffy Bits"));
            list.add(new FeedSource(channelFeed("UCUxc0iEpV8wZV4WLOui0RwQ"), "Gabriel Iglesias", "Gabriel Iglesias (@fluffyguy)"));
        } else if (COL_YT_WWE_VAULT.equals(colId)) {
            list.add(new FeedSource(playlistFeed("PLfalIYDZtGGCYmmN1X1UWszBN0n7te7MB"), "WWE Vault", "WWE Vault • Full WrestleMania"));
            list.add(new FeedSource(playlistFeed("PLfalIYDZtGGCXePEjGbDLs9UIK_5zBKOi"), "WWE Vault", "WWE Vault • Full Matches"));
            list.add(new FeedSource(playlistFeed("PLfalIYDZtGGA0p1VdiH594TxuZjuOE-oz"), "WWE Vault", "WWE Vault • King of the Ring"));
            list.add(new FeedSource(playlistFeed("PLfalIYDZtGGAyJp3tqXmsJTjtmAbaO8jq"), "WWE Vault", "WWE Vault • Austin 3:16"));
            list.add(new FeedSource(playlistFeed("PLfalIYDZtGGCbiVVRVuW4VN6EI3e4DS3j"), "WWE Vault", "WWE Vault • Best of Demolition"));
            list.add(new FeedSource(playlistFeed("PLfalIYDZtGGDKtDwmVj6FI7yCkLp1FGTa"), "WWE Vault", "WWE Vault • Attitude Era Docs"));
            list.add(new FeedSource(channelFeed("UCNSnSemXKDc9UEZ7m31wY9Q"), "WWE Vault", "WWE Vault (@WWEVault)"));
        } else if (COL_YT_WCW.equals(colId)) {
            list.add(new FeedSource(playlistFeed("PLqeI_ua6LQHFBDB6i0rJTw4Z2SRUr_Fb4"), "WCW", "WCW • Full Pay-Per-View Events"));
            list.add(new FeedSource(playlistFeed("PLqeI_ua6LQHHSKExkeTqIq2hhqCtFr9jf"), "WCW", "WCW • Clash of the Champions"));
            list.add(new FeedSource(playlistFeed("PLqeI_ua6LQHFR45AlUQEPNjfig3o0W9zx"), "WCW", "WCW • Monday Nitro"));
            list.add(new FeedSource(playlistFeed("PLqeI_ua6LQHEDWz6NKpMkTFOZYVku7e_O"), "WCW", "WCW • Full Matches"));
            list.add(new FeedSource(playlistFeed("PLqeI_ua6LQHGoYBju-bkSXvpXbHr-FR49"), "WCW", "WCW • Thunder"));
            list.add(new FeedSource(playlistFeed("PLqeI_ua6LQHF4w___rh980zXRn1ES83M0"), "WCW", "WCW • Classic Wrestling"));
            list.add(new FeedSource(channelFeed("UCbGG2hv4cWmIrBAIhGiCdSg"), "WCW", "WCW Official (@WCW)"));
        }
        return list;
    }

    static FetchResult search(Context ctx, String collectionId, String sortKey, String query,
                              int offset, int limit, boolean forceNet) {
        String col = (collectionId == null || collectionId.isEmpty()) ? COL_YT_ALL : collectionId.trim();
        ArrayList<YtEntry> pool;
        boolean usedCache = false;

        if (COL_YT_ALL.equals(col)) {
            ArrayList<YtEntry> fluffy = loadCollectionEntries(ctx, COL_YT_FLUFFY, forceNet);
            ArrayList<YtEntry> wwe = loadCollectionEntries(ctx, COL_YT_WWE_VAULT, forceNet);
            ArrayList<YtEntry> wcw = loadCollectionEntries(ctx, COL_YT_WCW, forceNet);
            pool = interleaveDedupe(fluffy, wwe, wcw);
        } else {
            CacheEntry cached = MEM_CACHE.get(col);
            long now = System.currentTimeMillis();
            if (!forceNet && cached != null && (now - cached.fetchedAt) < MEM_TTL_MS && !cached.entries.isEmpty()) {
                usedCache = true;
            }
            pool = loadCollectionEntries(ctx, col, forceNet);
        }

        String qLow = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        ArrayList<YtEntry> filtered = new ArrayList<>(pool.size());
        if (qLow.isEmpty()) {
            filtered.addAll(pool);
        } else {
            for (YtEntry e : pool) {
                if (e.title.toLowerCase(Locale.ROOT).contains(qLow)
                    || e.creator.toLowerCase(Locale.ROOT).contains(qLow)
                    || e.sourceLabel.toLowerCase(Locale.ROOT).contains(qLow)
                    || e.description.toLowerCase(Locale.ROOT).contains(qLow)
                    || e.videoId.toLowerCase(Locale.ROOT).contains(qLow)) {
                    filtered.add(e);
                }
            }
        }

        sortEntries(filtered, sortKey);

        int safeOff = Math.max(0, offset);
        int safeLim = Math.max(1, limit);
        ArrayList<ArchiveVodHelper.ArchiveItem> page = new ArrayList<>();
        for (int i = safeOff; i < filtered.size() && page.size() < safeLim; i++) {
            page.add(filtered.get(i).toArchiveItem());
        }
        return new FetchResult(page, filtered.size(), usedCache);
    }

    private static ArrayList<YtEntry> interleaveDedupe(List<YtEntry> a, List<YtEntry> b, List<YtEntry> c) {
        ArrayList<YtEntry> out = new ArrayList<>(a.size() + b.size() + c.size());
        HashSet<String> seen = new HashSet<>();
        int max = Math.max(a.size(), Math.max(b.size(), c.size()));
        for (int i = 0; i < max; i++) {
            if (i < a.size() && seen.add(a.get(i).videoId)) out.add(a.get(i));
            if (i < b.size() && seen.add(b.get(i).videoId)) out.add(b.get(i));
            if (i < c.size() && seen.add(c.get(i).videoId)) out.add(c.get(i));
        }
        return out;
    }

    private static void sortEntries(List<YtEntry> list, String sortKey) {
        String s = sortKey == null ? "popular" : sortKey.trim();
        if ("year_desc".equals(s) || "newest".equals(s)) {
            Collections.sort(list, (x, y) -> y.publishedIso.compareTo(x.publishedIso));
        } else if ("year_asc".equals(s) || "oldest".equals(s)) {
            Collections.sort(list, Comparator.comparing(x -> x.publishedIso));
        } else if ("az".equals(s)) {
            Collections.sort(list, (x, y) -> x.title.compareToIgnoreCase(y.title));
        }
        // "popular" (Featured) keeps curated / interleaved feed order.
    }

    private static ArrayList<YtEntry> loadCollectionEntries(Context ctx, String colId, boolean forceNet) {
        long now = System.currentTimeMillis();
        CacheEntry mem = MEM_CACHE.get(colId);
        if (!forceNet && mem != null && (now - mem.fetchedAt) < MEM_TTL_MS && !mem.entries.isEmpty()) {
            return new ArrayList<>(mem.entries);
        }

        if (!forceNet && ctx != null) {
            ArrayList<YtEntry> disk = readDiskCache(ctx, colId, false);
            if (!disk.isEmpty()) {
                MEM_CACHE.put(colId, new CacheEntry(now, disk));
                return new ArrayList<>(disk);
            }
        }

        ArrayList<YtEntry> live = fetchCollectionFromNetwork(colId);
        if (!live.isEmpty()) {
            MEM_CACHE.put(colId, new CacheEntry(now, live));
            if (ctx != null) writeDiskCache(ctx, colId, live);
            return live;
        }

        if (mem != null && !mem.entries.isEmpty()) return new ArrayList<>(mem.entries);
        if (ctx != null) {
            ArrayList<YtEntry> stale = readDiskCache(ctx, colId, true);
            if (!stale.isEmpty()) return stale;
        }

        // Guarantee at least pinned specials for Fluffy if completely offline on cold boot.
        if (COL_YT_FLUFFY.equals(colId)) {
            return new ArrayList<>(pinnedFluffySpecials());
        }
        return new ArrayList<>();
    }

    private static ArrayList<YtEntry> fetchCollectionFromNetwork(String colId) {
        Map<String, YtEntry> byId = new LinkedHashMap<>();
        if (COL_YT_FLUFFY.equals(colId)) {
            for (YtEntry pinned : pinnedFluffySpecials()) {
                byId.put(pinned.videoId, pinned);
            }
        }

        List<FeedSource> sources = sourcesForChannelCollection(colId);
        List<Future<List<YtEntry>>> futures = new ArrayList<>(sources.size());
        for (FeedSource src : sources) {
            futures.add(FEED_POOL.submit((Callable<List<YtEntry>>) () -> fetchAndParseRss(src)));
        }
        for (Future<List<YtEntry>> fut : futures) {
            try {
                List<YtEntry> got = fut.get();
                if (got == null) continue;
                for (YtEntry e : got) {
                    if (!e.videoId.isEmpty() && !byId.containsKey(e.videoId)) {
                        byId.put(e.videoId, e);
                    }
                }
            } catch (Exception ignored) { }
        }
        return new ArrayList<>(byId.values());
    }

    static List<YtEntry> parseAtomXml(String xml, String defaultCreator, String sourceLabel) throws Exception {
        ArrayList<YtEntry> out = new ArrayList<>();
        if (xml == null || xml.isEmpty()) return out;

        XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(false);
        XmlPullParser parser = factory.newPullParser();
        parser.setInput(new StringReader(xml));

        boolean inEntry = false;
        boolean inAuthor = false;
        String currentTag = "";
        String videoId = "";
        String title = "";
        String published = "";
        String authorName = "";
        String linkHref = "";
        String description = "";

        int eventType = parser.getEventType();
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG) {
                currentTag = parser.getName() == null ? "" : parser.getName();
                if ("entry".equals(currentTag)) {
                    inEntry = true;
                    inAuthor = false;
                    videoId = "";
                    title = "";
                    published = "";
                    authorName = "";
                    linkHref = "";
                    description = "";
                } else if (inEntry) {
                    if ("author".equals(currentTag)) {
                        inAuthor = true;
                    } else if ("link".equals(currentTag)) {
                        String rel = parser.getAttributeValue(null, "rel");
                        String href = parser.getAttributeValue(null, "href");
                        if ((rel == null || "alternate".equals(rel)) && href != null && !href.isEmpty()) {
                            linkHref = href;
                        }
                    }
                }
            } else if (eventType == XmlPullParser.TEXT) {
                if (inEntry) {
                    String txt = parser.getText();
                    if (txt != null) {
                        if ("yt:videoId".equals(currentTag) || "videoId".equals(currentTag)) {
                            videoId += txt;
                        } else if ("title".equals(currentTag)) {
                            title += txt;
                        } else if ("published".equals(currentTag)) {
                            published += txt;
                        } else if (inAuthor && "name".equals(currentTag)) {
                            authorName += txt;
                        } else if ("media:description".equals(currentTag) || "description".equals(currentTag)) {
                            description += txt;
                        }
                    }
                }
            } else if (eventType == XmlPullParser.END_TAG) {
                String tag = parser.getName() == null ? "" : parser.getName();
                if ("author".equals(tag)) {
                    inAuthor = false;
                } else if ("entry".equals(tag) && inEntry) {
                    inEntry = false;
                    String cleanId = videoId.trim();
                    String cleanTitle = title.trim();
                    String cleanHref = linkHref.trim().toLowerCase(Locale.ROOT);
                    String titleLow = cleanTitle.toLowerCase(Locale.ROOT);
                    boolean isShort = cleanHref.contains("/shorts/")
                        || titleLow.contains("#shorts")
                        || titleLow.contains("#short");
                    if (!cleanId.isEmpty() && !cleanTitle.isEmpty() && !isShort) {
                        String pub = published.trim();
                        String yr = pub.length() >= 4 && Character.isDigit(pub.charAt(0))
                            ? pub.substring(0, 4) : "";
                        String cr = authorName.trim().isEmpty() ? defaultCreator : authorName.trim();
                        String desc = sanitizeDescription(description);
                        out.add(new YtEntry(cleanId, cleanTitle, yr, pub, desc, cr, sourceLabel));
                    }
                }
                currentTag = "";
            }
            eventType = parser.next();
        }
        return out;
    }

    private static String sanitizeDescription(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s{2,}", " ").trim();
        if (s.length() > 360) {
            s = s.substring(0, 357).trim() + "…";
        }
        return s;
    }

    private static List<YtEntry> fetchAndParseRss(FeedSource src) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(src.url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return Collections.emptyList();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int r;
                while ((r = br.read(buf)) != -1) {
                    sb.append(buf, 0, r);
                }
            }
            return parseAtomXml(sb.toString(), src.defaultCreator, src.label);
        } catch (Exception ignored) {
            return Collections.emptyList();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static File diskCacheFile(Context ctx, String colId) {
        return new File(ctx.getCacheDir(), "yt_vod_cache_" + colId + ".json");
    }

    private static ArrayList<YtEntry> readDiskCache(Context ctx, String colId, boolean allowStale) {
        ArrayList<YtEntry> out = new ArrayList<>();
        try {
            File f = diskCacheFile(ctx, colId);
            if (!f.exists() || f.length() <= 2L) return out;
            if (!allowStale && (System.currentTimeMillis() - f.lastModified()) > DISK_TTL_MS) {
                return out;
            }
            byte[] data = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int off = 0;
                while (off < data.length) {
                    int n = fis.read(data, off, data.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            JSONObject root = new JSONObject(new String(data, StandardCharsets.UTF_8));
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String vid = o.optString("id", "");
                String title = o.optString("t", "");
                if (vid.isEmpty() || title.isEmpty()) continue;
                out.add(new YtEntry(
                    vid,
                    title,
                    o.optString("y", ""),
                    o.optString("p", ""),
                    o.optString("d", ""),
                    o.optString("c", ""),
                    o.optString("s", "")
                ));
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void writeDiskCache(Context ctx, String colId, List<YtEntry> items) {
        try {
            JSONArray arr = new JSONArray();
            for (YtEntry e : items) {
                JSONObject o = new JSONObject();
                o.put("id", e.videoId);
                o.put("t", e.title);
                o.put("y", e.year);
                o.put("p", e.publishedIso);
                o.put("d", e.description);
                o.put("c", e.creator);
                o.put("s", e.sourceLabel);
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("items", arr);
            File tmp = new File(ctx.getCacheDir(), "yt_vod_cache_" + colId + ".tmp");
            File dst = diskCacheFile(ctx, colId);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (dst.exists()) dst.delete();
            tmp.renameTo(dst);
        } catch (Exception ignored) { }
    }

    /**
     * Generates clean HTML using the official YouTube IFrame Player API.
     * Loaded via loadDataWithBaseURL(EMBED_BASE_ORIGIN, ...) so YouTube gets a valid HTTP Referer/Origin.
     */
    static String buildEmbedPlayerHtml(String rawVideoId) {
        String vid = extractVideoId(rawVideoId).replaceAll("[^A-Za-z0-9_-]", "");
        String safeOrigin;
        try {
            safeOrigin = URLEncoder.encode("https://canadianiptv.app", "UTF-8");
        } catch (Exception e) {
            safeOrigin = "https%3A%2F%2Fcanadianiptv.app";
        }
        String fallbackUrl = "https://www.youtube.com/embed/" + vid
            + "?autoplay=1&playsinline=1&rel=0&fs=1&enablejsapi=1&iv_load_policy=3&origin=" + safeOrigin;
        return "<!DOCTYPE html><html><head>"
            + "<meta charset='utf-8'/>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no'/>"
            + "<style>"
            + "html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;font-family:sans-serif;}"
            + "#player,#fallbackFrame{position:fixed;inset:0;width:100%;height:100%;border:0;background:#000;}"
            + "#status{position:fixed;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;"
            + "color:#cbd5e1;font-size:15px;pointer-events:none;z-index:1;background:#05070b;}"
            + "#spinner{width:32px;height:32px;border:3px solid #2b3444;border-top-color:#dc303a;"
            + "border-radius:50%;animation:spin .85s linear infinite;margin-bottom:12px;}"
            + "@keyframes spin{to{transform:rotate(360deg);}}"
            + "</style></head><body>"
            + "<div id='status'><div id='spinner'></div><div id='statusMsg'>Loading official YouTube player…</div></div>"
            + "<div id='player'></div>"
            + "<script>"
            + "var ytPlayer=null;var ytReady=false;var vid='" + vid + "';var fallbackLoaded=false;"
            + "function hideStatus(){var s=document.getElementById('status');if(s)s.style.display='none';}"
            + "function notifyReady(){try{if(window.AndroidYt&&AndroidYt.onYtReady)AndroidYt.onYtReady();}catch(e){}}"
            + "function notifyState(st){try{if(window.AndroidYt&&AndroidYt.onYtState)AndroidYt.onYtState(st);}catch(e){}}"
            + "function notifyError(c){try{if(window.AndroidYt&&AndroidYt.onYtError)AndroidYt.onYtError(c);}catch(e){}}"
            + "window.ytTogglePlay=function(){try{if(!ytPlayer)return;var st=ytPlayer.getPlayerState();"
            + "if(st===1){ytPlayer.pauseVideo();}else{ytPlayer.playVideo();}}catch(e){}};"
            + "window.ytPause=function(){try{if(ytPlayer&&ytPlayer.pauseVideo)ytPlayer.pauseVideo();}catch(e){}};"
            + "window.ytPlay=function(){try{if(ytPlayer&&ytPlayer.playVideo)ytPlayer.playVideo();}catch(e){}};"
            + "window.ytSeekBy=function(sec){try{if(!ytPlayer||!ytPlayer.getCurrentTime)return;"
            + "var t=ytPlayer.getCurrentTime()+sec;ytPlayer.seekTo(t<0?0:t,true);}catch(e){}};"
            + "function loadFallbackIframe(){"
            + "if(fallbackLoaded||ytReady)return;fallbackLoaded=true;hideStatus();"
            + "var p=document.getElementById('player');if(p){"
            + "p.innerHTML=\"<iframe id='fallbackFrame' src='" + fallbackUrl + "' "
            + "allow='autoplay; encrypted-media; fullscreen; picture-in-picture' allowfullscreen></iframe>\";"
            + "}notifyReady();}"
            + "function onYouTubeIframeAPIReady(){"
            + "try{"
            + "ytPlayer=new YT.Player('player',{host:'https://www.youtube.com',width:'100%',height:'100%',videoId:vid,"
            + "playerVars:{autoplay:1,playsinline:1,rel:0,fs:1,controls:1,iv_load_policy:3,enablejsapi:1,origin:'https://canadianiptv.app'},"
            + "events:{onReady:function(e){ytReady=true;hideStatus();try{e.target.playVideo();}catch(err){}notifyReady();},"
            + "onStateChange:function(e){if(e&&typeof e.data==='number')notifyState(e.data);},"
            + "onError:function(e){hideStatus();notifyError(e&&e.data?e.data:150);}}});"
            + "}catch(e){loadFallbackIframe();}}"
            + "setTimeout(function(){if(!ytReady&&!fallbackLoaded){loadFallbackIframe();}},9000);"
            + "</script>"
            + "<script src='https://www.youtube.com/iframe_api' onerror='loadFallbackIframe()'></script>"
            + "</body></html>";
    }
}
