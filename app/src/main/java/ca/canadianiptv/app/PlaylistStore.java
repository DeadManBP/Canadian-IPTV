package ca.canadianiptv.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PlaylistStore {
    static final String PREF_PLAYLISTS_ENC = "playlists_enc_v1";
    static final String PREF_VOD_PROGRESS = "vod_progress_json";
    static final String PREF_HIDDEN_GROUPS = "hidden_groups_set";

    private static final Pattern PREFIX_STRIP = Pattern.compile("^(?:\\[[A-Za-z0-9]{1,5}\\]|[A-Za-z]{2,4}\\s*[|:\\-•]|##+)\\s*");
    private static final Pattern QUALITY_TAG = Pattern.compile(
        "(?i)(?:\\[(?:fhd|uhd|hd|sd|4k|8k|hevc|h\\.?265|60fps|50fps|raw|vip|backup|bk)[^\\]]*\\]"
        + "|\\((?:fhd|uhd|hd|sd|4k|8k|hevc|h\\.?265|60fps|50fps|raw|vip|backup|bk)[^)]*\\)"
        + "|\\b(?:fhd|uhd|hd|sd|4k|8k|hevc|h\\.?265|60fps|50fps|raw|vip|backup|bk)\\b)"
    );
    private static final Pattern ADULT_GROUP = Pattern.compile("(?i)(?:^|[^a-z0-9])(adult|xxx|18\\+|\\+18|porn|erotic|hentai|nsfw|sex)(?:[^a-z0-9]|$)");

    static final class PlaylistSource {
        String id;
        String name;
        String type; // "xtream" or "m3u"
        boolean enabled = true;
        String server = "";
        String user = "";
        String pass = "";
        String outputFormat = "ts"; // "ts" or "m3u8"
        String m3uUrl = "";
        String epgUrl = "";
        String expiryDisplay = "";
        String activeCons = "";
        String maxCons = "";
        String accountStatus = "";
        long lastVerifiedAt = 0L;

        boolean isXtream() { return "xtream".equals(type); }
        boolean isM3u() { return "m3u".equals(type); }

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id == null || id.isEmpty() ? UUID.randomUUID().toString() : id);
                obj.put("name", name == null ? "" : name);
                obj.put("type", type == null ? "xtream" : type);
                obj.put("enabled", enabled);
                obj.put("server", server == null ? "" : server);
                obj.put("user", user == null ? "" : user);
                obj.put("pass", pass == null ? "" : pass);
                obj.put("outputFormat", "m3u8".equalsIgnoreCase(outputFormat) ? "m3u8" : "ts");
                obj.put("m3uUrl", m3uUrl == null ? "" : m3uUrl);
                obj.put("epgUrl", epgUrl == null ? "" : epgUrl);
                obj.put("expiryDisplay", expiryDisplay == null ? "" : expiryDisplay);
                obj.put("activeCons", activeCons == null ? "" : activeCons);
                obj.put("maxCons", maxCons == null ? "" : maxCons);
                obj.put("accountStatus", accountStatus == null ? "" : accountStatus);
                obj.put("lastVerifiedAt", lastVerifiedAt);
            } catch (Exception ignored) { }
            return obj;
        }

        static PlaylistSource fromJson(JSONObject obj) {
            PlaylistSource s = new PlaylistSource();
            s.id = obj.optString("id", "");
            if (s.id.isEmpty()) s.id = UUID.randomUUID().toString();
            s.name = obj.optString("name", "");
            s.type = "m3u".equalsIgnoreCase(obj.optString("type", "xtream")) ? "m3u" : "xtream";
            s.enabled = obj.optBoolean("enabled", true);
            s.server = normalizeServerUrl(obj.optString("server", ""));
            s.user = obj.optString("user", "");
            s.pass = obj.optString("pass", "");
            s.outputFormat = "m3u8".equalsIgnoreCase(obj.optString("outputFormat", "ts")) ? "m3u8" : "ts";
            s.m3uUrl = obj.optString("m3uUrl", "").trim();
            s.epgUrl = obj.optString("epgUrl", "").trim();
            s.expiryDisplay = obj.optString("expiryDisplay", "");
            s.activeCons = obj.optString("activeCons", "");
            s.maxCons = obj.optString("maxCons", "");
            s.accountStatus = obj.optString("accountStatus", "");
            s.lastVerifiedAt = obj.optLong("lastVerifiedAt", 0L);
            if (s.name.isEmpty()) {
                s.name = s.isXtream() ? "Xtream Provider" : "M3U Playlist";
            }
            return s;
        }
    }

    static final class VodProgress {
        final long positionMs;
        final long durationMs;
        final long updatedAtMs;
        final boolean watched;

        VodProgress(long positionMs, long durationMs, long updatedAtMs, boolean watched) {
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.updatedAtMs = updatedAtMs;
            this.watched = watched;
        }

        boolean hasResumePoint() {
            return !watched && positionMs >= 15000L && (durationMs <= 0L || positionMs < (durationMs * 9L) / 10L);
        }
    }

    private PlaylistStore() {}

    static String normalizeServerUrl(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return "";
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed = "http://" + trimmed;
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    static ArrayList<PlaylistSource> loadPlaylists(SharedPreferences prefs, Function<String, String> decrypt) {
        ArrayList<PlaylistSource> list = new ArrayList<>();
        String encJson = prefs.getString(PREF_PLAYLISTS_ENC, "");
        if (!encJson.isEmpty()) {
            String raw = decrypt.apply(encJson);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JSONArray arr = new JSONArray(raw);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject obj = arr.optJSONObject(i);
                        if (obj != null) list.add(PlaylistSource.fromJson(obj));
                    }
                } catch (Exception ignored) { }
            }
        }
        // Automatic one-time migration from legacy single Xtream credentials
        if (list.isEmpty()) {
            String legacyServer = decrypt.apply(prefs.getString("provider_server", ""));
            String legacyUser = decrypt.apply(prefs.getString("provider_user", ""));
            String legacyPass = decrypt.apply(prefs.getString("provider_pass", ""));
            if (!legacyServer.isEmpty() && !legacyUser.isEmpty() && !legacyPass.isEmpty()) {
                PlaylistSource migrated = new PlaylistSource();
                migrated.id = "legacy_xtream_1";
                migrated.name = "Main Xtream";
                migrated.type = "xtream";
                migrated.enabled = true;
                migrated.server = normalizeServerUrl(legacyServer);
                migrated.user = legacyUser;
                migrated.pass = legacyPass;
                migrated.outputFormat = prefs.getString("live_output_format", "ts");
                list.add(migrated);
            }
        }
        return list;
    }

    static PlaylistSource savePlaylists(SharedPreferences prefs, ArrayList<PlaylistSource> list,
            Function<String, String> encrypt) {
        JSONArray arr = new JSONArray();
        PlaylistSource primaryXtream = null;
        for (PlaylistSource src : list) {
            if (src == null) continue;
            arr.put(src.toJson());
            if (primaryXtream == null && src.enabled && src.isXtream()
                    && !src.server.isEmpty() && !src.user.isEmpty() && !src.pass.isEmpty()) {
                primaryXtream = src;
            }
        }
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(PREF_PLAYLISTS_ENC, encrypt.apply(arr.toString()));
        if (primaryXtream != null) {
            ed.putString("provider_server", encrypt.apply(primaryXtream.server))
              .putString("provider_user", encrypt.apply(primaryXtream.user))
              .putString("provider_pass", encrypt.apply(primaryXtream.pass));
        } else {
            ed.putString("provider_server", "")
              .putString("provider_user", "")
              .putString("provider_pass", "");
        }
        ed.apply();
        return primaryXtream;
    }

    static String formatXtreamExpiry(String expRaw) {
        if (expRaw == null) return "Unknown";
        String val = expRaw.trim();
        if (val.isEmpty() || "null".equalsIgnoreCase(val) || "0".equals(val)) return "Unlimited";
        try {
            long ts = Long.parseLong(val);
            if (ts <= 0L) return "Unlimited";
            if (ts < 100000000000L) ts *= 1000L;
            return new SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(new Date(ts));
        } catch (NumberFormatException e) {
            return val;
        }
    }

    static void populateUserInfo(PlaylistSource source, JSONObject accountJson) {
        if (source == null || accountJson == null) return;
        JSONObject info = accountJson.optJSONObject("user_info");
        if (info == null) return;
        source.expiryDisplay = formatXtreamExpiry(info.optString("exp_date", ""));
        source.activeCons = info.optString("active_cons", "");
        source.maxCons = info.optString("max_connections", "");
        source.accountStatus = info.optString("status", "");
        source.lastVerifiedAt = System.currentTimeMillis();
    }

    static String stripGroupPrefix(String rawName) {
        if (rawName == null) return "";
        String result = PREFIX_STRIP.matcher(rawName.trim()).replaceFirst("").trim();
        return result.isEmpty() ? rawName.trim() : result;
    }

    static boolean isAdultGroup(String groupName) {
        if (groupName == null || groupName.isEmpty()) return false;
        return ADULT_GROUP.matcher(groupName).find();
    }

    static String normalizeChannelName(String name) {
        if (name == null) return "";
        String cleaned = name.trim();
        cleaned = PREFIX_STRIP.matcher(cleaned).replaceFirst("");
        cleaned = QUALITY_TAG.matcher(cleaned).replaceAll(" ");
        cleaned = cleaned.replaceAll("[^\\p{L}\\p{N}]+", " ").trim().toLowerCase(Locale.ROOT);
        return cleaned;
    }

    static String rewriteLiveOutputFormat(String url, String format) {
        if (url == null || url.isEmpty()) return url;
        String cleanFmt = "m3u8".equalsIgnoreCase(format) ? "m3u8" : "ts";
        if (url.contains("/live/") && (url.endsWith(".ts") || url.endsWith(".m3u8"))) {
            int dot = url.lastIndexOf('.');
            return url.substring(0, dot + 1) + cleanFmt;
        }
        return url;
    }

    private static final Pattern M3U_VOD_EXT = Pattern.compile("\\.(mkv|mp4|avi|mov|flv|wmv|m4v)(?:\\?.*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern M3U_SXEX = Pattern.compile("^(.*?)\\bS(\\d{1,2})\\s*[-._ ]*E(\\d{1,3})\\b(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern M3U_XX_EP = Pattern.compile("^(.*?)\\b(\\d{1,2})x(\\d{1,3})\\b(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern M3U_WORD_EP = Pattern.compile("^(.*?)\\bSeason\\s*(\\d{1,2})\\b.*?\\b(?:Episode|Ep\\.?)\\s*(\\d{1,3})\\b(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern M3U_SERIES_GRP = Pattern.compile("\\b(?:series|tv\\s*shows?)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern M3U_MOVIE_GRP = Pattern.compile("\\b(?:vod|movies?|films?|cinema)\\b", Pattern.CASE_INSENSITIVE);

    static final class M3uEpisodeMatch {
        final String seriesName;
        final int seasonNum;
        final int episodeNum;
        final String episodeTitle;
        final String ext;

        M3uEpisodeMatch(String seriesName, int seasonNum, int episodeNum, String episodeTitle, String ext) {
            this.seriesName = seriesName;
            this.seasonNum = seasonNum;
            this.episodeNum = episodeNum;
            this.episodeTitle = episodeTitle;
            this.ext = ext;
        }
    }

    private static String extractVodExt(String url) {
        if (url == null) return "mp4";
        Matcher m = M3U_VOD_EXT.matcher(url);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "mp4";
    }

    private static String trimSepEdges(String raw, boolean trailing) {
        if (raw == null) return "";
        return trailing
            ? raw.replaceAll("[-:|•._\\s]+$", "").trim()
            : raw.replaceAll("^[-:|•._\\s]+", "").trim();
    }

    static M3uEpisodeMatch classifyM3uEpisode(String name, String group, String url) {
        String safeName = name == null ? "" : name.trim();
        String safeGroup = group == null ? "" : group.trim();
        String safeUrl = url == null ? "" : url.trim();
        String ext = extractVodExt(safeUrl);

        Matcher m1 = M3U_SXEX.matcher(safeName);
        if (m1.matches()) {
            String base = trimSepEdges(m1.group(1), true);
            if (base.isEmpty()) base = safeName;
            int sn = parsePosInt(m1.group(2), 1);
            int en = parsePosInt(m1.group(3), 1);
            String tail = trimSepEdges(m1.group(4), false);
            return new M3uEpisodeMatch(base, sn, en, tail.isEmpty() ? ("Episode " + en) : tail, ext);
        }

        Matcher m2 = M3U_XX_EP.matcher(safeName);
        if (m2.matches()) {
            String base = trimSepEdges(m2.group(1), true);
            if (base.isEmpty()) base = safeName;
            int sn = parsePosInt(m2.group(2), 1);
            int en = parsePosInt(m2.group(3), 1);
            String tail = trimSepEdges(m2.group(4), false);
            return new M3uEpisodeMatch(base, sn, en, tail.isEmpty() ? ("Episode " + en) : tail, ext);
        }

        Matcher m3 = M3U_WORD_EP.matcher(safeName);
        if (m3.matches()) {
            String base = trimSepEdges(m3.group(1), true);
            if (base.isEmpty()) base = safeName;
            int sn = parsePosInt(m3.group(2), 1);
            int en = parsePosInt(m3.group(3), 1);
            String tail = trimSepEdges(m3.group(4), false);
            return new M3uEpisodeMatch(base, sn, en, tail.isEmpty() ? ("Episode " + en) : tail, ext);
        }

        String lowerUrl = safeUrl.toLowerCase(Locale.ROOT);
        if (lowerUrl.contains("/series/") || (M3U_SERIES_GRP.matcher(safeGroup).find() && M3U_VOD_EXT.matcher(safeUrl).find())) {
            return new M3uEpisodeMatch(safeName, 1, 1, safeName, ext);
        }
        return null;
    }

    static boolean isM3uMovieEntry(String group, String url) {
        String safeUrl = url == null ? "" : url.trim();
        if (safeUrl.toLowerCase(Locale.ROOT).contains("/movie/")) return true;
        String safeGroup = group == null ? "" : group.trim();
        return M3U_MOVIE_GRP.matcher(safeGroup).find() && M3U_VOD_EXT.matcher(safeUrl).find();
    }

    private static int parsePosInt(String raw, int fallback) {
        try {
            int v = Integer.parseInt(raw.trim());
            return v > 0 ? v : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    static String formatDurationMs(long ms) {
        if (ms <= 0L) return "0:00";
        long totalSec = ms / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.ROOT, "%d:%02d", m, s);
    }

    static Map<String, VodProgress> loadAllVodProgress(SharedPreferences prefs) {
        LinkedHashMap<String, VodProgress> map = new LinkedHashMap<>();
        String raw = prefs.getString(PREF_VOD_PROGRESS, "");
        if (raw.isEmpty()) return map;
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray keys = obj.names();
            if (keys == null) return map;
            for (int i = 0; i < keys.length(); i++) {
                String k = keys.getString(i);
                JSONObject entry = obj.optJSONObject(k);
                if (entry == null) continue;
                map.put(k, new VodProgress(
                    entry.optLong("pos", 0L),
                    entry.optLong("dur", 0L),
                    entry.optLong("ts", 0L),
                    entry.optBoolean("watched", false)
                ));
            }
        } catch (Exception ignored) { }
        return map;
    }

    static VodProgress getVodProgress(SharedPreferences prefs, String url) {
        if (url == null || url.isEmpty()) return null;
        return loadAllVodProgress(prefs).get(url);
    }

    static void saveVodProgress(SharedPreferences prefs, String url, long positionMs, long durationMs, boolean forceWatched) {
        if (url == null || url.isEmpty()) return;
        Map<String, VodProgress> all = loadAllVodProgress(prefs);
        VodProgress existing = all.get(url);
        long resolvedDur = Math.max(durationMs, existing != null ? existing.durationMs : 0L);
        boolean watched = forceWatched || (resolvedDur > 60000L && positionMs >= (resolvedDur * 9L) / 10L);
        if (!watched && positionMs < 15000L) {
            all.remove(url);
        } else {
            long storedDur = watched ? Math.max(resolvedDur, 60000L) : Math.max(0L, resolvedDur);
            all.put(url, new VodProgress(watched ? storedDur : positionMs, storedDur, System.currentTimeMillis(), watched));
        }
        persistVodProgressMap(prefs, all);
    }

    static void markVodWatched(SharedPreferences prefs, String url, boolean watched, long knownDurMs) {
        if (url == null || url.isEmpty()) return;
        Map<String, VodProgress> all = loadAllVodProgress(prefs);
        VodProgress existing = all.get(url);
        if (watched) {
            long dur = Math.max(knownDurMs, Math.max(existing != null ? existing.durationMs : 0L, 60000L));
            all.put(url, new VodProgress(dur, dur, System.currentTimeMillis(), true));
        } else {
            all.remove(url);
        }
        persistVodProgressMap(prefs, all);
    }

    private static void persistVodProgressMap(SharedPreferences prefs, Map<String, VodProgress> all) {
        // Keep newest 500 entries to stay lightweight
        while (all.size() > 500) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, VodProgress> e : all.entrySet()) {
                if (e.getValue().updatedAtMs < oldestTs) {
                    oldestTs = e.getValue().updatedAtMs;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey != null) all.remove(oldestKey);
            else break;
        }
        JSONObject root = new JSONObject();
        try {
            for (Map.Entry<String, VodProgress> e : all.entrySet()) {
                JSONObject item = new JSONObject();
                item.put("pos", e.getValue().positionMs);
                item.put("dur", e.getValue().durationMs);
                item.put("ts", e.getValue().updatedAtMs);
                item.put("watched", e.getValue().watched);
                root.put(e.getKey(), item);
            }
        } catch (Exception ignored) { }
        prefs.edit().putString(PREF_VOD_PROGRESS, root.toString()).apply();
    }

    static Set<String> loadHiddenGroups(SharedPreferences prefs) {
        return new LinkedHashSet<>(prefs.getStringSet(PREF_HIDDEN_GROUPS, new LinkedHashSet<>()));
    }

    static void saveHiddenGroups(SharedPreferences prefs, Set<String> hidden) {
        prefs.edit().putStringSet(PREF_HIDDEN_GROUPS, new LinkedHashSet<>(hidden)).apply();
    }

    static ArrayList<String[]> loadM3uSource(Context ctx, PlaylistSource src, long maxAgeMs, boolean forceRefresh) throws Exception {
        ArrayList<String[]> cached = readM3uCache(ctx, src, maxAgeMs);
        if (!forceRefresh && cached != null && !cached.isEmpty()) {
            return cached;
        }
        ArrayList<String[]> fresh = new ArrayList<>();
        HttpURLConnection conn = (HttpURLConnection) new URL(src.m3uUrl).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(25000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) {
                if (cached != null && !cached.isEmpty()) return cached;
                throw new java.io.IOException("M3U server returned HTTP " + code);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                String name = null;
                String group = "";
                String logo = "";
                String tvgId = "";
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("#EXTM3U")) {
                        if (src.epgUrl == null || src.epgUrl.isEmpty()) {
                            String foundEpg = m3uAttr(line, "url-tvg");
                            if (foundEpg.isEmpty()) foundEpg = m3uAttr(line, "x-tvg-url");
                            if (!foundEpg.isEmpty()) src.epgUrl = foundEpg;
                        }
                    } else if (line.startsWith("#EXTINF")) {
                        int comma = line.lastIndexOf(',');
                        name = comma >= 0 ? line.substring(comma + 1).trim() : "Unnamed channel";
                        if (name.isEmpty()) name = "Unnamed channel";
                        group = m3uAttr(line, "group-title");
                        logo = m3uAttr(line, "tvg-logo");
                        tvgId = m3uAttr(line, "tvg-id");
                    } else if (!line.isEmpty() && !line.startsWith("#") && name != null) {
                        String gName = group.isEmpty() ? "M3U Channels" : group.trim();
                        String gKey = "m3u_" + src.id + "_" + gName;
                        // [0]=name, [1]=groupName, [2]=url, [3]=logo, [4]=groupKey, [5]=tvgId/streamId, [6]=sourceName
                        fresh.add(new String[]{name, gName, line, logo, gKey, tvgId, src.name});
                        name = null;
                        group = "";
                        logo = "";
                        tvgId = "";
                    }
                }
            }
        } catch (Exception e) {
            if (cached != null && !cached.isEmpty()) return cached;
            throw e;
        } finally {
            conn.disconnect();
        }
        writeM3uCache(ctx, src, fresh);
        return fresh;
    }

    static String m3uAttr(String line, String key) {
        String marker = key + "=\"";
        int idx = line.indexOf(marker);
        if (idx < 0) return "";
        int start = idx + marker.length();
        int end = line.indexOf('"', start);
        return end < 0 ? "" : line.substring(start, end);
    }

    private static File m3uCacheFile(Context ctx, PlaylistSource src) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((src.id + "|" + src.m3uUrl).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return new File(ctx.getFilesDir(), "m3u_cache_" + sb + ".json");
        } catch (Exception e) {
            return new File(ctx.getFilesDir(), "m3u_cache_" + Math.abs(src.m3uUrl.hashCode()) + ".json");
        }
    }

    private static void writeM3uCache(Context ctx, PlaylistSource src, ArrayList<String[]> rows) {
        File target = m3uCacheFile(ctx, src);
        File temp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (JsonWriter writer = new JsonWriter(new BufferedWriter(new FileWriter(temp)))) {
            writer.beginArray();
            for (String[] row : rows) {
                writer.beginObject();
                writer.name("n").value(row[0]);
                writer.name("g").value(row[1]);
                writer.name("u").value(row[2]);
                writer.name("l").value(row[3]);
                writer.name("k").value(row[4]);
                writer.name("t").value(row[5]);
                writer.endObject();
            }
            writer.endArray();
            writer.flush();
            if (target.exists()) target.delete();
            temp.renameTo(target);
        } catch (Exception ignored) {
            if (temp.exists()) temp.delete();
        }
    }

    private static ArrayList<String[]> readM3uCache(Context ctx, PlaylistSource src, long maxAgeMs) {
        File f = m3uCacheFile(ctx, src);
        if (!f.exists()) return null;
        if (maxAgeMs != Long.MAX_VALUE && System.currentTimeMillis() - f.lastModified() >= maxAgeMs) {
            return null;
        }
        ArrayList<String[]> rows = new ArrayList<>();
        try (JsonReader reader = new JsonReader(new BufferedReader(new FileReader(f)))) {
            reader.setLenient(true);
            if (reader.peek() != JsonToken.BEGIN_ARRAY) return null;
            reader.beginArray();
            while (reader.hasNext()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                String n = "", g = "M3U Channels", u = "", l = "", k = "", t = "";
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if ("n".equals(key)) n = nextScalar(reader);
                    else if ("g".equals(key)) g = nextScalar(reader);
                    else if ("u".equals(key)) u = nextScalar(reader);
                    else if ("l".equals(key)) l = nextScalar(reader);
                    else if ("k".equals(key)) k = nextScalar(reader);
                    else if ("t".equals(key)) t = nextScalar(reader);
                    else reader.skipValue();
                }
                reader.endObject();
                if (!u.isEmpty()) {
                    if (k.isEmpty()) k = "m3u_" + src.id + "_" + g;
                    rows.add(new String[]{n, g, u, l, k, t, src.name});
                }
            }
            reader.endArray();
            return rows.isEmpty() ? null : rows;
        } catch (Exception e) {
            return null;
        }
    }

    private static String nextScalar(JsonReader r) throws java.io.IOException {
        JsonToken t = r.peek();
        if (t == JsonToken.NULL) { r.nextNull(); return ""; }
        if (t == JsonToken.STRING || t == JsonToken.NUMBER) return r.nextString();
        if (t == JsonToken.BOOLEAN) return String.valueOf(r.nextBoolean());
        r.skipValue();
        return "";
    }

    static String exportBackupJson(SharedPreferences prefs, Function<String, String> decrypt) {
        JSONObject root = new JSONObject();
        try {
            root.put("app", "Canadian IPTV");
            root.put("backupVersion", 1);
            root.put("exportedAt", System.currentTimeMillis());

            ArrayList<PlaylistSource> playlists = loadPlaylists(prefs, decrypt);
            JSONArray pArr = new JSONArray();
            for (PlaylistSource s : playlists) pArr.put(s.toJson());
            root.put("playlists", pArr);

            JSONArray favArr = new JSONArray();
            Set<String> favs = prefs.getStringSet("favourites", new LinkedHashSet<>());
            for (String name : favs) {
                JSONObject f = new JSONObject();
                f.put("name", name);
                f.put("url", prefs.getString("url_" + name, ""));
                String logo = prefs.getString("fav_logo_" + name, "");
                String sid = prefs.getString("fav_id_" + name, "");
                String src = prefs.getString("fav_src_" + name, "");
                if (!logo.isEmpty()) f.put("logoUrl", logo);
                if (!sid.isEmpty()) f.put("streamId", sid);
                if (!src.isEmpty()) f.put("sourceLabel", src);
                favArr.put(f);
            }
            root.put("favourites", favArr);
            root.put("recentChannelsJson", prefs.getString("recent_channels_json", ""));
            root.put("vodProgressJson", prefs.getString(PREF_VOD_PROGRESS, ""));

            JSONArray hgArr = new JSONArray();
            for (String g : loadHiddenGroups(prefs)) hgArr.put(g);
            root.put("hiddenGroups", hgArr);

            JSONObject settings = new JSONObject();
            settings.put("catalog_refresh_choice", prefs.getInt("catalog_refresh_choice", 2));
            settings.put("sort_descending", prefs.getBoolean("sort_descending", false));
            settings.put("fav_sort_mode", prefs.getString("fav_sort_mode", prefs.getBoolean("sort_descending", false) ? "za" : "az"));
            settings.put("startup_mode", prefs.getString("startup_mode", "HOME"));
            settings.put("screen_margin_dp", prefs.getInt("screen_margin_dp", 0));
            settings.put("live_output_format", prefs.getString("live_output_format", "ts"));
            settings.put("stream_user_agent", prefs.getString("stream_user_agent", "default"));
            settings.put("default_compat_decoder", prefs.getBoolean("default_compat_decoder", false));
            settings.put("auto_frame_rate", prefs.getBoolean("auto_frame_rate", true));
            settings.put("inactivity_stop_hours", prefs.getInt("inactivity_stop_hours", 4));
            settings.put("hide_adult_groups", prefs.getBoolean("hide_adult_groups", false));
            settings.put("strip_group_prefixes", prefs.getBoolean("strip_group_prefixes", false));
            settings.put("show_player_clock_date", prefs.getBoolean("show_player_clock_date", true));
            settings.put("auto_check_updates", prefs.getBoolean(AppUpdater.PREF_AUTO_CHECK_UPDATES, true));
            settings.put("include_fast_free_sources", prefs.getBoolean("include_fast_free_sources", false));
            settings.put("free_streams_notice_accepted", prefs.getBoolean("free_streams_notice_accepted", false));
            settings.put("sub_pref_lang", prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng"));
            settings.put("sub_text_sp", prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_TEXT_SP, 24));
            settings.put("sub_style_mode", prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_STYLE, 0));
            settings.put("parental_enabled", prefs.getBoolean("parental_enabled", false));
            settings.put("parental_lock_startup", prefs.getBoolean("parental_lock_startup", false));
            settings.put("parental_lock_settings", prefs.getBoolean("parental_lock_settings", false));
            settings.put("parental_pin", prefs.getString("parental_pin", ""));
            root.put("settings", settings);
        } catch (Exception ignored) { }
        return root.toString();
    }

    static boolean importBackupJson(SharedPreferences prefs, String rawJson, Function<String, String> encrypt) {
        if (rawJson == null || rawJson.trim().isEmpty()) return false;
        try {
            JSONObject root = new JSONObject(rawJson);
            if (!root.has("playlists") && !root.has("settings") && !root.has("favourites")) return false;

            if (root.has("playlists")) {
                JSONArray arr = root.getJSONArray("playlists");
                ArrayList<PlaylistSource> list = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) list.add(PlaylistSource.fromJson(o));
                }
                savePlaylists(prefs, list, encrypt);
            }

            SharedPreferences.Editor ed = prefs.edit();
            if (root.has("favourites")) {
                JSONArray favArr = root.getJSONArray("favourites");
                LinkedHashSet<String> favNames = new LinkedHashSet<>();
                for (int i = 0; i < favArr.length(); i++) {
                    JSONObject f = favArr.optJSONObject(i);
                    if (f == null) continue;
                    String n = f.optString("name", "");
                    String u = f.optString("url", "");
                    if (!n.isEmpty() && !u.isEmpty()) {
                        favNames.add(n);
                        ed.putString("url_" + n, u);
                        String logo = f.optString("logoUrl", "");
                        String sid = f.optString("streamId", "");
                        String src = f.optString("sourceLabel", "");
                        String trimmed = u.trim();
                        if (src.isEmpty()) {
                            String low = trimmed.toLowerCase(Locale.ROOT);
                            if (!low.startsWith("http://") && !low.startsWith("https://")) {
                                src = "TV Show";
                                if (sid.isEmpty()) sid = trimmed;
                            } else if (low.contains("/movie/")) {
                                src = "Movie";
                            }
                        }
                        if (!logo.isEmpty()) ed.putString("fav_logo_" + n, logo);
                        if (!sid.isEmpty()) ed.putString("fav_id_" + n, sid);
                        if (!src.isEmpty()) ed.putString("fav_src_" + n, src);
                    }
                }
                ed.putStringSet("favourites", favNames);
            }
            if (root.has("recentChannelsJson")) {
                ed.putString("recent_channels_json", root.optString("recentChannelsJson", ""));
            }
            if (root.has("vodProgressJson")) {
                ed.putString(PREF_VOD_PROGRESS, root.optString("vodProgressJson", ""));
            }
            if (root.has("hiddenGroups")) {
                JSONArray hg = root.getJSONArray("hiddenGroups");
                LinkedHashSet<String> hSet = new LinkedHashSet<>();
                for (int i = 0; i < hg.length(); i++) {
                    String g = hg.optString(i, "");
                    if (!g.isEmpty()) hSet.add(g);
                }
                ed.putStringSet(PREF_HIDDEN_GROUPS, hSet);
            }
            JSONObject s = root.optJSONObject("settings");
            if (s != null) {
                if (s.has("catalog_refresh_choice")) ed.putInt("catalog_refresh_choice", s.optInt("catalog_refresh_choice", 2));
                if (s.has("sort_descending")) ed.putBoolean("sort_descending", s.optBoolean("sort_descending", false));
                if (s.has("fav_sort_mode")) {
                    String fm = s.optString("fav_sort_mode", "");
                    if ("category".equals(fm) || "az".equals(fm) || "za".equals(fm)) ed.putString("fav_sort_mode", fm);
                }
                if (s.has("startup_mode")) ed.putString("startup_mode", s.optString("startup_mode", "HOME"));
                if (s.has("screen_margin_dp")) ed.putInt("screen_margin_dp", s.optInt("screen_margin_dp", 0));
                if (s.has("live_output_format")) ed.putString("live_output_format", s.optString("live_output_format", "ts"));
                if (s.has("stream_user_agent")) {
                    String ua = s.optString("stream_user_agent", "default");
                    if ("default".equals(ua) || "vlc".equals(ua) || "tivimate".equals(ua) || "exoplayer".equals(ua)) {
                        ed.putString("stream_user_agent", ua);
                    }
                }
                if (s.has("default_compat_decoder")) ed.putBoolean("default_compat_decoder", s.optBoolean("default_compat_decoder", false));
                if (s.has("auto_frame_rate")) ed.putBoolean("auto_frame_rate", s.optBoolean("auto_frame_rate", true));
                if (s.has("inactivity_stop_hours")) ed.putInt("inactivity_stop_hours", s.optInt("inactivity_stop_hours", 4));
                if (s.has("hide_adult_groups")) ed.putBoolean("hide_adult_groups", s.optBoolean("hide_adult_groups", false));
                if (s.has("strip_group_prefixes")) ed.putBoolean("strip_group_prefixes", s.optBoolean("strip_group_prefixes", false));
                if (s.has("show_player_clock_date")) ed.putBoolean("show_player_clock_date", s.optBoolean("show_player_clock_date", true));
                if (s.has("auto_check_updates")) ed.putBoolean(AppUpdater.PREF_AUTO_CHECK_UPDATES, s.optBoolean("auto_check_updates", true));
                if (s.has("include_fast_free_sources")) ed.putBoolean("include_fast_free_sources", s.optBoolean("include_fast_free_sources", false));
                if (s.has("free_streams_notice_accepted")) ed.putBoolean("free_streams_notice_accepted", s.optBoolean("free_streams_notice_accepted", false));
                if (s.has("sub_pref_lang")) ed.putString(OpenSubtitlesV3Helper.PREF_SUB_LANG, s.optString("sub_pref_lang", "eng"));
                if (s.has("sub_text_sp")) ed.putInt(OpenSubtitlesV3Helper.PREF_SUB_TEXT_SP, s.optInt("sub_text_sp", 24));
                if (s.has("sub_style_mode")) ed.putInt(OpenSubtitlesV3Helper.PREF_SUB_STYLE, s.optInt("sub_style_mode", 0));
                if (s.has("parental_enabled")) ed.putBoolean("parental_enabled", s.optBoolean("parental_enabled", false));
                if (s.has("parental_lock_startup")) ed.putBoolean("parental_lock_startup", s.optBoolean("parental_lock_startup", false));
                if (s.has("parental_lock_settings")) ed.putBoolean("parental_lock_settings", s.optBoolean("parental_lock_settings", false));
                if (s.has("parental_pin")) ed.putString("parental_pin", s.optString("parental_pin", ""));
            }
            ed.putLong("live_catalog_saved_at", 0L);
            ed.putLong("movies_catalog_saved_at", 0L);
            ed.putLong("series_catalog_saved_at", 0L);
            ed.apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
