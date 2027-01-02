package ca.canadianiptv.app;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ArchiveVodHelper {

    static final String[][] COLLECTIONS = {
        {"all", "🎬  All Classics (Featured)", "(collection:feature_films OR collection:SciFi_Horror OR collection:Film_Noir OR collection:Comedy_Films OR collection:silent_films OR collection:classic_tv)"},
        {"feature_films", "🎞  Feature Films", "collection:feature_films"},
        {"SciFi_Horror", "👽  Sci-Fi & Horror", "collection:SciFi_Horror"},
        {"Film_Noir", "🕶  Film Noir", "collection:Film_Noir"},
        {"Comedy_Films", "😂  Comedy Classics", "collection:Comedy_Films"},
        {"silent_films", "🎹  Silent Cinema", "collection:silent_films"},
        {"cartoons", "📺  Classic Cartoons", "(collection:classic_cartoons OR collection:more_animation)"},
        {"classic_tv", "📡  Vintage TV & Serials", "collection:classic_tv"},
        {"classic_sitcoms", "🎭  Classic Sitcoms", "(collection:classic_tv AND (licenseurl:*publicdomain* OR licenseurl:*zero*) AND (subject:sitcom OR subject:\"situation comedy\" OR title:(\"Beverly Hillbillies\" OR \"The Lucy Show\" OR \"Lucy\" OR \"Andy Griffith\" OR \"Ozzie\" OR \"Burns and Allen\" OR \"Jack Benny\" OR \"Dick Van Dyke\" OR \"Petticoat Junction\" OR \"My Little Margie\" OR \"Life with Elizabeth\" OR \"Date with the Angels\" OR \"Abbott and Costello\" OR \"I Married Joan\" OR \"Steptoe\" OR \"Topper\" OR \"Beulah\" OR \"Dusty's Trail\" OR \"Make Room for Daddy\" OR \"McHale\" OR \"Green Acres\" OR \"Dennis the Menace\" OR \"Mister Ed\" OR \"Bachelor Father\" OR \"Our Miss Brooks\")) AND NOT year:[1978 TO 2030] AND NOT title:promo)"},
        {"pd_wrestling", "🏆  PD & Indie Wrestling", "(identifier:(GMoWV2-Digiview-PDDisc OR sportsbeamswrestlingthrills OR 88064-wrestling-vwr OR \"the-fat-and-lean-wrestling-match-1900-nouvelles-luttes-extravagantes-directed-by-georges-melies\" OR \"the-wrestler-1974\" OR RacketGirls1951 OR TheManlyArts OR 621211TheJackBennyProgramS13e11JackRefereesAWrestlingMatch OR 6msIyPuUrODjuTSo6hNPFylXQkli5v OR yaIkY59TRTpSBnQfg7al9vpIlG1iMg OR \"doctor-of-doom-1963-full-movie\" OR \"el-santo-vs-la-invasion-de-los-marcianos-1967-pelicula-completa\") OR (collection:community_media AND (title:\"Powerhouse Wrestling\" OR title:\"Championship Wrestling\" OR title:\"New World Wrestling\" OR title:\"Wrestling From Japan\" OR subject:\"pro wrestling\" OR subject:\"professional wrestling\") AND (licenseurl:*creativecommons* OR licenseurl:*publicdomain* OR licenseurl:*zero*)))"},
        {"prelinger", "📽  Documentaries & Retro", "collection:prelinger"},
        {"yt_all", "📺  YouTube • All Free Shows", "yt_all"},
        {"yt_fluffy", "🎤  Gabriel Iglesias (Fluffy)", "yt_fluffy"},
        {"yt_wwe_vault", "🏆  WWE Vault (Full Matches)", "yt_wwe_vault"},
        {"yt_wcw", "⚡  WCW Official (PPVs & Nitro)", "yt_wcw"}
    };

    static final String[][] SORT_OPTIONS = {
        {"popular", "Most Downloaded", "Popular", "downloads desc"},
        {"top_rated", "Top Rated (★)", "Top ★", "avg_rating desc"},
        {"newest", "Year (Newest)", "Newest", "year desc"},
        {"oldest", "Year (Oldest)", "Oldest", "year asc"},
        {"az", "Title (A–Z)", "A–Z", "titleSorter asc"}
    };

    private static final long SEARCH_TTL_MS = 4L * 60L * 60L * 1000L;
    private static final long META_TTL_MS = 30L * 60L * 1000L;
    private static final Pattern YEAR_PATTERN = Pattern.compile("\\b(18\\d\\d|19\\d\\d|20\\d\\d)\\b");

    private static final ConcurrentHashMap<String, CachedSearch> searchMemoryCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CachedMeta> metaMemoryCache = new ConcurrentHashMap<>();

    static final class ArchiveItem {
        final String identifier;
        final String title;
        final String year;
        final String description;
        final String creator;
        final long downloads;
        final double avgRating;
        final String collectionLabel;
        final String posterUrl;

        ArchiveItem(String identifier, String title, String year, String description,
                String creator, long downloads, double avgRating, String collectionLabel) {
            this.identifier = identifier;
            this.title = title;
            this.year = year;
            this.description = description;
            this.creator = creator;
            this.downloads = downloads;
            this.avgRating = avgRating;
            this.collectionLabel = collectionLabel;
            this.posterUrl = posterUrlFor(identifier);
        }
    }

    static final class SearchResult {
        final ArrayList<ArchiveItem> items;
        final int numFound;
        final int start;

        SearchResult(ArrayList<ArchiveItem> items, int numFound, int start) {
            this.items = items;
            this.numFound = numFound;
            this.start = start;
        }
    }

    static final class PlayableFile {
        final String name;
        final String label;
        final String url;
        final long sizeBytes;
        final int durationSec;
        final String format;

        PlayableFile(String name, String label, String url, long sizeBytes, int durationSec, String format) {
            this.name = name;
            this.label = label;
            this.url = url;
            this.sizeBytes = sizeBytes;
            this.durationSec = durationSec;
            this.format = format;
        }
    }

    static final class ItemMetadata {
        final String identifier;
        final String title;
        final String year;
        final String description;
        final String posterUrl;
        final ArrayList<PlayableFile> files;

        ItemMetadata(String identifier, String title, String year, String description, ArrayList<PlayableFile> files) {
            this.identifier = identifier;
            this.title = title;
            this.year = year;
            this.description = description;
            this.posterUrl = posterUrlFor(identifier);
            this.files = files;
        }
    }

    private static final class CachedSearch {
        final long savedAt;
        final SearchResult result;
        CachedSearch(long savedAt, SearchResult result) { this.savedAt = savedAt; this.result = result; }
    }

    private static final class CachedMeta {
        final long savedAt;
        final ItemMetadata meta;
        CachedMeta(long savedAt, ItemMetadata meta) { this.savedAt = savedAt; this.meta = meta; }
    }

    static void clearCaches(Context ctx) {
        searchMemoryCache.clear();
        metaMemoryCache.clear();
        if (ctx != null) {
            try {
                File dir = new File(ctx.getCacheDir(), "archive_vod");
                if (dir.exists() && dir.isDirectory()) {
                    File[] files = dir.listFiles();
                    if (files != null) for (File f : files) f.delete();
                }
            } catch (Exception ignored) { }
        }
    }

    static String posterUrlFor(String identifier) {
        if (YouTubeVodHelper.isYouTubeItem(identifier)) {
            return YouTubeVodHelper.posterUrlForVideoId(identifier);
        }
        try {
            return "https://archive.org/services/img/" + URLEncoder.encode(identifier, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "https://archive.org/services/img/" + identifier;
        }
    }

    static boolean isYouTubeItem(String rawId) {
        return YouTubeVodHelper.isYouTubeItem(rawId);
    }

    static boolean isArchiveFavourite(String url, String sourceLabel) {
        String u = url == null ? "" : url.toLowerCase(Locale.ROOT);
        String s = sourceLabel == null ? "" : sourceLabel.toLowerCase(Locale.ROOT);
        return u.startsWith("archive_item:") || u.startsWith("yt_video:")
            || u.contains("archive.org/download/")
            || s.contains("free vod") || s.contains("archive") || s.contains("youtube");
    }

    static String sortLabel(String key, boolean shortForm) {
        for (String[] opt : SORT_OPTIONS) {
            if (opt[0].equals(key)) return opt[shortForm ? 2 : 1];
        }
        return shortForm ? "Popular" : "Most Downloaded";
    }

    static String collectionTitle(String id) {
        if ("__FAV__".equals(id)) return "★ My List (Free VOD)";
        for (String[] c : COLLECTIONS) {
            if (c[0].equals(id)) return c[1].replaceAll("\\s+", " ");
        }
        return "All Classics";
    }

    private static String httpGet(String address) throws Exception {
        HttpURLConnection conn = null;
        try {
            String cur = address;
            for (int hop = 0; hop < 5; hop++) {
                conn = (HttpURLConnection) new URL(cur).openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(25000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "CanadianIPTV/0.6 AndroidTV");
                conn.setRequestProperty("Accept", "application/json,*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String next = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (next == null || next.isEmpty()) throw new java.io.IOException("Empty redirect");
                    cur = new URL(new URL(cur), next).toString();
                    continue;
                }
                if (code < 200 || code >= 300) throw new java.io.IOException("HTTP " + code);
                try (InputStream is = new BufferedInputStream(conn.getInputStream());
                     ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
                    return bos.toString("UTF-8");
                }
            }
            throw new java.io.IOException("Too many redirects");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String firstString(Object val) {
        if (val == null || val == JSONObject.NULL) return "";
        if (val instanceof JSONArray) {
            JSONArray arr = (JSONArray) val;
            return arr.length() > 0 ? firstString(arr.opt(0)) : "";
        }
        return String.valueOf(val);
    }

    private static String stripHtml(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return raw.replaceAll("<[^>]+>", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replaceAll("\\s+", " ")
            .trim();
    }

    private static String parseYear(String rawYear, String rawDate) {
        String combined = (rawYear == null ? "" : rawYear) + " " + (rawDate == null ? "" : rawDate);
        Matcher m = YEAR_PATTERN.matcher(combined);
        return m.find() ? m.group(1) : "";
    }

    private static String[] findCollection(String colId) {
        for (String[] c : COLLECTIONS) {
            if (c[0].equals(colId)) return c;
        }
        return COLLECTIONS[0];
    }

    private static String cleanLabelOf(String[] spec) {
        return spec[1].replaceFirst("^[^\\p{L}\\p{N}]+", "").replaceAll("\\s+", " ").trim();
    }

    private static String collectionLabelFromDoc(Object rawCol, String fallback, String selectedColId) {
        if ("classic_sitcoms".equals(selectedColId) || "pd_wrestling".equals(selectedColId)) {
            return fallback;
        }
        ArrayList<String> cols = new ArrayList<>();
        if (rawCol instanceof JSONArray) {
            JSONArray a = (JSONArray) rawCol;
            for (int i = 0; i < a.length(); i++) cols.add(String.valueOf(a.opt(i)));
        } else if (rawCol != null && rawCol != JSONObject.NULL) {
            cols.add(String.valueOf(rawCol));
        }
        for (String[] spec : COLLECTIONS) {
            if ("all".equals(spec[0]) || "classic_sitcoms".equals(spec[0]) || "pd_wrestling".equals(spec[0])) continue;
            for (String c : cols) {
                String low = c.toLowerCase(Locale.ROOT);
                if (low.equals(spec[0].toLowerCase(Locale.ROOT))
                        || ("cartoons".equals(spec[0]) && ("classic_cartoons".equals(low) || "more_animation".equals(low)))) {
                    return cleanLabelOf(spec);
                }
            }
        }
        return fallback;
    }

    private static String apiSortFor(String sortKey) {
        for (String[] s : SORT_OPTIONS) {
            if (s[0].equals(sortKey)) return s[3];
        }
        return "downloads desc";
    }

    static SearchResult search(Context ctx, String collectionId, String sortKey, String query,
            int start, int rows, boolean forceRefresh) throws Exception {
        if (YouTubeVodHelper.isYouTubeCollection(collectionId)) {
            YouTubeVodHelper.FetchResult yr = YouTubeVodHelper.search(
                ctx, collectionId, sortKey, query, start, rows, forceRefresh);
            return new SearchResult(yr.items, yr.totalCount, start);
        }
        String cleanQ = query == null ? "" : query.trim();
        String cacheKey = collectionId + "|" + sortKey + "|" + cleanQ.toLowerCase(Locale.ROOT) + "|" + start + "|" + rows;
        CachedSearch mem = searchMemoryCache.get(cacheKey);
        if (!forceRefresh && mem != null && System.currentTimeMillis() - mem.savedAt < SEARCH_TTL_MS) {
            return mem.result;
        }

        File dir = new File(ctx.getCacheDir(), "archive_vod");
        if (!dir.exists()) dir.mkdirs();
        File diskFile = new File(dir,
            "arc_" + collectionId.replaceAll("[^a-zA-Z0-9_]", "_") + "_" + sortKey + "_" + start + ".json");
        if (!forceRefresh && cleanQ.isEmpty() && start == 0 && diskFile.exists() && diskFile.length() > 80
                && System.currentTimeMillis() - diskFile.lastModified() < SEARCH_TTL_MS) {
            try {
                byte[] bytes = new byte[(int) diskFile.length()];
                try (FileInputStream fis = new FileInputStream(diskFile)) {
                    int off = 0;
                    while (off < bytes.length) {
                        int n = fis.read(bytes, off, bytes.length - off);
                        if (n <= 0) break;
                        off += n;
                    }
                }
                JSONObject cachedObj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                SearchResult parsed = parseSearchJson(cachedObj, cleanLabelOf(findCollection(collectionId)), start, collectionId);
                searchMemoryCache.put(cacheKey, new CachedSearch(diskFile.lastModified(), parsed));
                return parsed;
            } catch (Exception ignored) { }
        }

        String[] spec = findCollection(collectionId);
        StringBuilder qBuilder = new StringBuilder(spec[2])
            .append(" AND mediatype:movies AND NOT collection:test_collection");
        String sanitized = cleanQ.replaceAll("[^\\w\\s\\-'\"]", " ").replaceAll("\\s+", " ").trim();
        if (!sanitized.isEmpty()) {
            String safePhrase = sanitized.replace("\"", "");
            qBuilder.append(" AND (title:(\"").append(safePhrase)
                .append("\") OR subject:(\"").append(safePhrase)
                .append("\") OR description:(\"").append(safePhrase).append("\"))");
        }

        int pageNum = (start / Math.max(1, rows)) + 1;
        String url = "https://archive.org/advancedsearch.php?q="
            + URLEncoder.encode(qBuilder.toString(), "UTF-8")
            + "&fl[]=identifier&fl[]=title&fl[]=year&fl[]=date&fl[]=description&fl[]=creator&fl[]=downloads&fl[]=avg_rating&fl[]=collection"
            + "&sort[]=" + URLEncoder.encode(apiSortFor(sortKey), "UTF-8")
            + "&rows=" + rows
            + "&page=" + pageNum
            + "&output=json";

        String raw = httpGet(url);
        JSONObject root = new JSONObject(raw);
        SearchResult res = parseSearchJson(root, cleanLabelOf(spec), start, collectionId);
        searchMemoryCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), res));

        if (cleanQ.isEmpty() && start == 0) {
            try (FileOutputStream fos = new FileOutputStream(diskFile)) {
                fos.write(raw.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
        }
        return res;
    }

    private static SearchResult parseSearchJson(JSONObject root, String colFallback, int start, String selectedColId) {
        JSONObject resp = root.optJSONObject("response");
        int numFound = resp != null ? resp.optInt("numFound", 0) : 0;
        JSONArray docs = resp != null ? resp.optJSONArray("docs") : null;
        ArrayList<ArchiveItem> items = new ArrayList<>();
        if (docs != null) {
            for (int i = 0; i < docs.length(); i++) {
                JSONObject d = docs.optJSONObject(i);
                if (d == null) continue;
                String id = firstString(d.opt("identifier")).trim();
                if (id.isEmpty()) continue;
                String title = stripHtml(firstString(d.opt("title")));
                if (title.isEmpty()) title = id;
                String year = parseYear(firstString(d.opt("year")), firstString(d.opt("date")));
                String desc = stripHtml(firstString(d.opt("description")));
                String creator = stripHtml(firstString(d.opt("creator")));
                long downloads = d.optLong("downloads", 0L);
                double rating = d.optDouble("avg_rating", 0.0);
                if (Double.isNaN(rating)) rating = 0.0;
                String colLabel = collectionLabelFromDoc(d.opt("collection"), colFallback, selectedColId);
                items.add(new ArchiveItem(id, title, year, desc, creator, downloads, rating, colLabel));
            }
        }
        return new SearchResult(items, numFound, start);
    }

    private static int formatRank(String formatLow, String nameLow) {
        if ("h.264".equals(formatLow)) return 4;
        if ("mpeg4".equals(formatLow)) return 3;
        if ("h.264 ia".equals(formatLow)) return 2;
        if ("512kb mpeg4".equals(formatLow) || nameLow.contains("_512kb.mp4")) return 1;
        return 0;
    }

    private static String encodePath(String fileName) {
        String[] parts = fileName.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            try {
                sb.append(URLEncoder.encode(parts[i], "UTF-8").replace("+", "%20"));
            } catch (Exception e) {
                sb.append(parts[i]);
            }
        }
        return sb.toString();
    }

    private static int naturalCompare(String a, String b) {
        String sa = a == null ? "" : a.toLowerCase(Locale.ROOT);
        String sb = b == null ? "" : b.toLowerCase(Locale.ROOT);
        int ia = 0, ib = 0, la = sa.length(), lb = sb.length();
        while (ia < la && ib < lb) {
            char ca = sa.charAt(ia), cb = sb.charAt(ib);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                while (ia < la && sa.charAt(ia) == '0') ia++;
                while (ib < lb && sb.charAt(ib) == '0') ib++;
                int ea = ia, eb = ib;
                while (ea < la && Character.isDigit(sa.charAt(ea))) ea++;
                while (eb < lb && Character.isDigit(sb.charAt(eb))) eb++;
                int da = ea - ia, db = eb - ib;
                if (da != db) return Integer.compare(da, db);
                while (ia < ea) {
                    int cmp = Character.compare(sa.charAt(ia++), sb.charAt(ib++));
                    if (cmp != 0) return cmp;
                }
            } else {
                if (ca != cb) return Character.compare(ca, cb);
                ia++;
                ib++;
            }
        }
        return Integer.compare(la - ia, lb - ib);
    }

    static ItemMetadata fetchItemMetadata(String rawIdentifier) throws Exception {
        String cleanId = (rawIdentifier == null ? "" : rawIdentifier).replaceFirst("(?i)^archive_item:", "").trim();
        if (cleanId.isEmpty()) throw new IllegalArgumentException("Missing Archive.org item identifier");

        CachedMeta mem = metaMemoryCache.get(cleanId);
        if (mem != null && System.currentTimeMillis() - mem.savedAt < META_TTL_MS) {
            return mem.meta;
        }

        String raw = httpGet("https://archive.org/metadata/" + URLEncoder.encode(cleanId, "UTF-8").replace("+", "%20"));
        JSONObject root = new JSONObject(raw);
        JSONObject meta = root.optJSONObject("metadata");
        if (meta == null) throw new java.io.IOException("Archive.org item metadata unavailable or removed.");
        if ("true".equalsIgnoreCase(firstString(meta.opt("access-restricted-item")))) {
            throw new java.io.IOException("This Archive.org item requires borrowing and is not direct-streamable.");
        }

        String title = stripHtml(firstString(meta.opt("title")));
        if (title.isEmpty()) title = cleanId;
        String year = parseYear(firstString(meta.opt("year")), firstString(meta.opt("date")));
        String description = stripHtml(firstString(meta.opt("description")));
        String server = firstString(root.opt("server")).trim();
        String dir = firstString(root.opt("dir")).trim();

        JSONArray rawFiles = root.optJSONArray("files");
        LinkedHashMap<String, PlayableFile> bestByStem = new LinkedHashMap<>();
        HashMap<String, Integer> rankByStem = new HashMap<>();

        if (rawFiles != null) {
            for (int i = 0; i < rawFiles.length(); i++) {
                JSONObject f = rawFiles.optJSONObject(i);
                if (f == null) continue;
                String name = firstString(f.opt("name")).trim();
                if (name.isEmpty()) continue;
                String nameLow = name.toLowerCase(Locale.ROOT);
                if (!nameLow.endsWith(".mp4")) continue;
                if (nameLow.contains("__ia_thumb") || nameLow.contains(".thumbs/")) continue;

                String format = firstString(f.opt("format")).trim();
                int rank = formatRank(format.toLowerCase(Locale.ROOT), nameLow);
                if (rank <= 0) continue;

                long sizeBytes = 0L;
                try { sizeBytes = Long.parseLong(firstString(f.opt("size"))); } catch (Exception ignored) { }
                if (sizeBytes <= 0L) continue;

                int durSec = 0;
                try { durSec = (int) Math.round(Double.parseDouble(firstString(f.opt("length")))); } catch (Exception ignored) { }

                String stem = nameLow.replaceAll("(?i)_512kb\\.mp4$", "").replaceAll("(?i)\\.mp4$", "");
                String label = stripHtml(firstString(f.opt("title")));
                if (label.isEmpty()) {
                    int slash = name.lastIndexOf('/');
                    String base = slash >= 0 ? name.substring(slash + 1) : name;
                    label = base.replaceAll("(?i)_512kb\\.mp4$", "")
                        .replaceAll("(?i)\\.mp4$", "")
                        .replace('_', ' ')
                        .trim();
                }

                String streamUrl = (!server.isEmpty() && !dir.isEmpty())
                    ? "https://" + server + dir + "/" + encodePath(name)
                    : "https://archive.org/download/" + URLEncoder.encode(cleanId, "UTF-8").replace("+", "%20") + "/" + encodePath(name);

                Integer prevRank = rankByStem.get(stem);
                PlayableFile prevFile = bestByStem.get(stem);
                if (prevRank == null || rank > prevRank || (rank == prevRank && prevFile != null && sizeBytes > prevFile.sizeBytes)) {
                    rankByStem.put(stem, rank);
                    bestByStem.put(stem, new PlayableFile(name, label.isEmpty() ? title : label, streamUrl, sizeBytes, durSec, format.isEmpty() ? "MP4" : format));
                }
            }
        }

        ArrayList<PlayableFile> files = new ArrayList<>(bestByStem.values());
        ArrayList<PlayableFile> substantial = new ArrayList<>();
        for (PlayableFile pf : files) {
            if (pf.sizeBytes >= 256L * 1024L) substantial.add(pf);
        }
        if (!substantial.isEmpty()) files = substantial;
        files.sort((a, b) -> naturalCompare(a.name, b.name));

        ItemMetadata out = new ItemMetadata(cleanId, title, year, description, files);
        metaMemoryCache.put(cleanId, new CachedMeta(System.currentTimeMillis(), out));
        return out;
    }

    static String formatFileMeta(PlayableFile pf) {
        StringBuilder sb = new StringBuilder();
        if (pf.durationSec > 0) {
            sb.append(PlaylistStore.formatDurationMs(pf.durationSec * 1000L));
        }
        if (pf.sizeBytes > 0L) {
            if (sb.length() > 0) sb.append(" • ");
            if (pf.sizeBytes >= 1024L * 1024L * 1024L) {
                sb.append(String.format(Locale.ROOT, "%.2f GB", pf.sizeBytes / (1024.0 * 1024.0 * 1024.0)));
            } else {
                sb.append(Math.max(1L, Math.round(pf.sizeBytes / (1024.0 * 1024.0)))).append(" MB");
            }
        }
        if (!pf.format.isEmpty()) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(pf.format);
        }
        return sb.toString();
    }

    static String formatPlays(long downloads) {
        if (downloads <= 0L) return "";
        if (downloads >= 1_000_000L) return String.format(Locale.ROOT, "%.1fM plays", downloads / 1_000_000.0);
        if (downloads >= 1_000L) return (downloads / 1_000L) + "K plays";
        return downloads + " plays";
    }
}
