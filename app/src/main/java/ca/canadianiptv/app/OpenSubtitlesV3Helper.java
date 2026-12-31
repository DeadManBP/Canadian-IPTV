package ca.canadianiptv.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.TypedValue;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

final class OpenSubtitlesV3Helper {
    static final String PREF_SUB_LANG = "sub_pref_lang";
    static final String PREF_SUB_TEXT_SP = "sub_text_sp";
    static final String PREF_SUB_STYLE = "sub_style_mode";

    static final String[] LANG_CODES = {"eng", "fre", "spa", "por", "ger", "ita", "ara", "all"};
    static final String[] LANG_LABELS = {
        "English", "French", "Spanish", "Portuguese", "German", "Italian", "Arabic", "All Languages"
    };

    static final int[] TEXT_SP_VALUES = {18, 24, 30, 36};
    static final String[] TEXT_SP_LABELS = {
        "Small (18sp)", "Medium (24sp)", "Large (30sp)", "Extra Large (36sp)"
    };

    static final String[] STYLE_LABELS = {
        "Outline Cinema (Clean)", "Dark Box Background", "Yellow Cinema"
    };

    private static final String USER_AGENT = "CanadianIPTV/1.0";
    private static final String CINEMETA_BASE = "https://v3-cinemeta.strem.io";
    private static final String IMDB_SUGGEST_BASE = "https://v3.sg.media-imdb.com/suggestion";
    private static final String OPENSUB_V3_BASE = "https://opensubtitles-v3.strem.io";
    private static final int MAX_SUBTITLE_BYTES = 4 * 1024 * 1024;

    private static final Pattern SERIES_BULLET_PATTERN = Pattern.compile(
        "^(.*?)\\s*[•|\\-]\\s*S(\\d{1,2})\\s*E(\\d{1,3})(?:\\s*[•|\\-].*)?$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern SERIES_SXEX_PATTERN = Pattern.compile(
        "^(.*?)\\s+S(\\d{1,2})[\\.\\-_ ]?E(\\d{1,3})(?:\\b.*)?$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern SERIES_NXN_PATTERN = Pattern.compile(
        "^(.*?)\\s+(\\d{1,2})x(\\d{1,3})(?:\\b.*)?$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING_TAG_PATTERN = Pattern.compile(
        "^(?:\\[(?:4K|UHD|FHD|HD|SD|CAM|TS|EN|ENG|FR|FRE|CA|US|UK|MULTI|SUB|DUB|HEVC|H265|HDR)[^\\]]*\\]\\s*|"
            + "(?:4K|UHD|FHD|HD|VOD|EN|FR|CA|US|UK|MULTI|NFLX|NF|AMZN|DSNP|ATVP)\\s*[\\|:\\-]\\s*)+",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern BRACKET_YEAR_PATTERN = Pattern.compile("[\\(\\[]\\s*(19\\d{2}|20\\d{2})\\s*[\\)\\]]");
    private static final Pattern ANY_YEAR_PATTERN = Pattern.compile("\\b(19[2-9]\\d|20[0-2]\\d|2030)\\b");
    private static final Pattern TRAILING_YEAR_PATTERN = Pattern.compile("^(.{3,}?)\\s+(19[2-9]\\d|20[0-2]\\d|2030)\\s*$");
    private static final Pattern TRAILING_NOISE_PATTERN = Pattern.compile(
        "(?:\\b(?:2160p|1080p|720p|480p|4k|uhd|fhd|hdr10\\+?|hdr|dovi|web[- ]?dl|webrip|bluray|bdrip|brrip|hdtv|dvdrip|"
            + "x264|x265|h\\.?264|h\\.?265|hevc|10bit|aac|ac3|eac3|dts|ddp5\\.1|multi|dual|vff|truefrench|vostfr|remux|"
            + "mp4|mkv|avi|mov|m3u8)\\b|\\.(?:ts|mp4|mkv|avi|mov|m3u8))$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern XTREAM_MOVIE_ID_PATTERN = Pattern.compile(".*/movie/[^/]+/[^/]+/(\\d+)\\.[a-z0-9]{2,5}(?:\\?.*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMDB_ID_PATTERN = Pattern.compile("^tt\\d{5,}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TIMING_LINE_PATTERN = Pattern.compile(
        "^\\s*((?:\\d{1,3}:)?\\d{2}:\\d{2}[,\\.]\\d{3})\\s*-->\\s*((?:\\d{1,3}:)?\\d{2}:\\d{2}[,\\.]\\d{3})(.*)$");

    private static final Map<String, String> LANG_DISPLAY = buildLangDisplayMap();

    private OpenSubtitlesV3Helper() {}

    static final class VideoContext {
        final String rawTitle;
        final String cleanTitle;
        final boolean isSeries;
        final int season;
        final int episode;
        final int year;
        final String imdbId;
        final String streamId;

        VideoContext(String rawTitle, String cleanTitle, boolean isSeries, int season, int episode,
                int year, String imdbId, String streamId) {
            this.rawTitle = rawTitle == null ? "" : rawTitle;
            this.cleanTitle = cleanTitle == null ? "" : cleanTitle;
            this.isSeries = isSeries;
            this.season = season;
            this.episode = episode;
            this.year = year;
            this.imdbId = imdbId == null ? "" : imdbId;
            this.streamId = streamId == null ? "" : streamId;
        }

        VideoContext withQuery(String newTitle, int newYear, boolean newSeries, int newSeason, int newEpisode, String newImdb) {
            return new VideoContext(rawTitle, newTitle, newSeries, newSeason, newEpisode, newYear, newImdb, streamId);
        }

        String displaySummary() {
            String base = cleanTitle.isEmpty() ? rawTitle : cleanTitle;
            if (isSeries && episode > 0) {
                return String.format(Locale.US, "%s • S%02dE%02d", base, Math.max(0, season), episode);
            }
            if (year > 0) return base + " (" + year + ")";
            return base;
        }
    }

    static final class TitleMatch {
        final String imdbId;
        final String name;
        final int year;
        final String type;
        final int score;

        TitleMatch(String imdbId, String name, int year, String type, int score) {
            this.imdbId = imdbId;
            this.name = name;
            this.year = year;
            this.type = type;
            this.score = score;
        }

        String label() {
            StringBuilder sb = new StringBuilder(name);
            if (year > 0) sb.append(" (").append(year).append(")");
            sb.append(" • ").append(imdbId);
            return sb.toString();
        }
    }

    static final class SubtitleEntry {
        final String id;
        final String url;
        final String langCode;
        final String langName;
        final String detailLabel;

        SubtitleEntry(String id, String url, String langCode, String langName, String detailLabel) {
            this.id = id;
            this.url = url;
            this.langCode = langCode;
            this.langName = langName;
            this.detailLabel = detailLabel;
        }
    }

    static final class SearchBundle {
        final VideoContext queryContext;
        final List<TitleMatch> titleMatches;
        final TitleMatch activeMatch;
        final List<SubtitleEntry> subtitles;
        final String sourceUsed;
        final String errorMessage;

        SearchBundle(VideoContext queryContext, List<TitleMatch> titleMatches, TitleMatch activeMatch,
                List<SubtitleEntry> subtitles, String sourceUsed, String errorMessage) {
            this.queryContext = queryContext;
            this.titleMatches = titleMatches == null ? Collections.emptyList() : titleMatches;
            this.activeMatch = activeMatch;
            this.subtitles = subtitles == null ? Collections.emptyList() : subtitles;
            this.sourceUsed = sourceUsed == null ? "" : sourceUsed;
            this.errorMessage = errorMessage;
        }
    }

    static final class DownloadedSubtitle {
        final SubtitleEntry entry;
        final String rawContent;
        final String formatExt;
        final String mimeType;
        final File localFile;
        final int offsetMs;

        DownloadedSubtitle(SubtitleEntry entry, String rawContent, String formatExt, String mimeType,
                File localFile, int offsetMs) {
            this.entry = entry;
            this.rawContent = rawContent;
            this.formatExt = formatExt;
            this.mimeType = mimeType;
            this.localFile = localFile;
            this.offsetMs = offsetMs;
        }

        MediaItem.SubtitleConfiguration toSubtitleConfiguration() {
            String langTag = toIso6391Tag(entry.langCode);
            String label = "[OSv3] " + entry.langName;
            if (offsetMs != 0) {
                label += String.format(Locale.US, " (%+.1fs)", offsetMs / 1000.0);
            }
            return new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(localFile))
                .setId("osv3_ext")
                .setMimeType(mimeType)
                .setLanguage(langTag)
                .setLabel(label)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build();
        }
    }

    static VideoContext parseContext(String rawTitle, String streamUrl, String yearHint,
            String knownImdbId, boolean forceSeriesHint) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        String probe = (!title.contains(" ") && countSeparatorRunChars(title) >= 2)
            ? title.replace('.', ' ').replace('_', ' ')
            : title;
        boolean isSeries = forceSeriesHint;
        int season = 0;
        int episode = 0;
        String baseTitle = probe;

        Matcher m = SERIES_BULLET_PATTERN.matcher(probe);
        if (m.matches()) {
            baseTitle = m.group(1).trim();
            season = parseIntSafe(m.group(2), 1);
            episode = parseIntSafe(m.group(3), 1);
            isSeries = true;
        } else {
            m = SERIES_SXEX_PATTERN.matcher(probe);
            if (m.matches()) {
                baseTitle = m.group(1).trim();
                season = parseIntSafe(m.group(2), 1);
                episode = parseIntSafe(m.group(3), 1);
                isSeries = true;
            } else {
                m = SERIES_NXN_PATTERN.matcher(probe);
                if (m.matches()) {
                    baseTitle = m.group(1).trim();
                    season = parseIntSafe(m.group(2), 1);
                    episode = parseIntSafe(m.group(3), 1);
                    isSeries = true;
                }
            }
        }

        String working = LEADING_TAG_PATTERN.matcher(baseTitle).replaceAll("").trim();
        if (working.isEmpty()) working = baseTitle;

        if (!working.contains(" ") && countSeparatorRunChars(working) >= 2) {
            working = working.replace('.', ' ').replace('_', ' ');
        }

        int parsedYear = 0;
        Matcher ym = BRACKET_YEAR_PATTERN.matcher(working);
        StringBuffer sb = new StringBuffer();
        while (ym.find()) {
            parsedYear = parseIntSafe(ym.group(1), 0);
            ym.appendReplacement(sb, " ");
        }
        ym.appendTail(sb);
        working = sb.toString().replaceAll("\\s+", " ").trim();

        for (int pass = 0; pass < 10; pass++) {
            String stripped = TRAILING_NOISE_PATTERN.matcher(working).replaceAll("").trim();
            stripped = stripped.replaceAll("\\s*\\[[^\\]]{1,24}\\]\\s*$", "").trim();
            stripped = stripped.replaceAll("[\\-•|\\s]+$", "").trim();
            if (stripped.equals(working) || stripped.isEmpty()) break;
            working = stripped;
        }

        if (parsedYear == 0) {
            Matcher ty = TRAILING_YEAR_PATTERN.matcher(working);
            if (ty.matches()) {
                int candYear = parseIntSafe(ty.group(2), 0);
                if (candYear >= 1920 && candYear <= 2030) {
                    parsedYear = candYear;
                    working = ty.group(1).trim();
                }
            }
        }

        if (parsedYear == 0 && yearHint != null && !yearHint.trim().isEmpty()) {
            Matcher hm = ANY_YEAR_PATTERN.matcher(yearHint);
            if (hm.find()) parsedYear = parseIntSafe(hm.group(1), 0);
        }

        working = working.replaceAll("\\s+", " ").trim();
        if (working.isEmpty()) working = title;

        String validImdb = "";
        if (knownImdbId != null && IMDB_ID_PATTERN.matcher(knownImdbId.trim()).matches()) {
            validImdb = knownImdbId.trim().toLowerCase(Locale.ROOT);
        }

        String streamId = "";
        if (streamUrl != null) {
            Matcher sm = XTREAM_MOVIE_ID_PATTERN.matcher(streamUrl);
            if (sm.matches()) streamId = sm.group(1);
        }

        return new VideoContext(title, working, isSeries, season, episode, parsedYear, validImdb, streamId);
    }

    static SearchBundle searchOpenSubtitles(VideoContext ctx, String prefLang, String xtreamServer,
            String xtreamUser, String xtreamPass, String explicitImdbId) {
        if (ctx == null) {
            return new SearchBundle(null, Collections.emptyList(), null, Collections.emptyList(), "", "Missing video title");
        }
        VideoContext effective = ctx;
        String resolvedImdb = (explicitImdbId != null && IMDB_ID_PATTERN.matcher(explicitImdbId.trim()).matches())
            ? explicitImdbId.trim().toLowerCase(Locale.ROOT)
            : ctx.imdbId;
        String sourceUsed = resolvedImdb.isEmpty() ? "" : "Provider IMDb";

        // Peek Xtream VOD info if this is an Xtream movie without an IMDb ID yet.
        if (resolvedImdb.isEmpty() && !ctx.isSeries && !ctx.streamId.isEmpty()
                && xtreamServer != null && !xtreamServer.isEmpty()
                && xtreamUser != null && !xtreamUser.isEmpty() && xtreamPass != null) {
            VodEnrichment enrich = fetchXtreamVodEnrichment(xtreamServer, xtreamUser, xtreamPass, ctx.streamId);
            if (enrich != null) {
                if (!enrich.imdbId.isEmpty()) {
                    resolvedImdb = enrich.imdbId;
                    sourceUsed = "Xtream IMDb";
                }
                if (effective.year == 0 && enrich.year > 0) {
                    effective = effective.withQuery(effective.cleanTitle, enrich.year, effective.isSeries,
                        effective.season, effective.episode, resolvedImdb);
                }
                if (!enrich.originalName.isEmpty() && effective.cleanTitle.isEmpty()) {
                    effective = effective.withQuery(enrich.originalName, effective.year, effective.isSeries,
                        effective.season, effective.episode, resolvedImdb);
                }
            }
        }

        List<TitleMatch> candidates = new ArrayList<>();
        if (resolvedImdb.isEmpty()) {
            String type = effective.isSeries ? "series" : "movie";
            try {
                String json = httpGetText(CINEMETA_BASE + "/catalog/" + type + "/top/search="
                    + encodeUriSegment(effective.cleanTitle) + ".json", 9000);
                candidates.addAll(parseCinemetaResponse(json, effective.cleanTitle, effective.year, effective.isSeries));
                if (!candidates.isEmpty()) sourceUsed = "Cinemeta";
            } catch (Exception ignored) { }

            if (candidates.isEmpty() && effective.cleanTitle.contains(":")) {
                String beforeColon = effective.cleanTitle.substring(0, effective.cleanTitle.indexOf(':')).trim();
                if (beforeColon.length() >= 3) {
                    try {
                        String json = httpGetText(CINEMETA_BASE + "/catalog/" + type + "/top/search="
                            + encodeUriSegment(beforeColon) + ".json", 9000);
                        candidates.addAll(parseCinemetaResponse(json, beforeColon, effective.year, effective.isSeries));
                        if (!candidates.isEmpty()) sourceUsed = "Cinemeta";
                    } catch (Exception ignored) { }
                }
            }

            if (candidates.isEmpty()) {
                try {
                    String slug = toImdbSuggestSlug(effective.cleanTitle);
                    if (!slug.isEmpty()) {
                        char c0 = Character.isLetterOrDigit(slug.charAt(0)) ? slug.charAt(0) : 'x';
                        String json = httpGetText(IMDB_SUGGEST_BASE + "/" + c0 + "/" + slug + ".json", 9000);
                        candidates.addAll(parseImdbSuggestionResponse(json, effective.cleanTitle, effective.year, effective.isSeries));
                        if (!candidates.isEmpty()) sourceUsed = "IMDb Lookup";
                    }
                } catch (Exception ignored) { }
            }

            if (!candidates.isEmpty()) {
                resolvedImdb = candidates.get(0).imdbId;
            }
        } else {
            candidates.add(new TitleMatch(resolvedImdb,
                effective.cleanTitle.isEmpty() ? resolvedImdb : effective.cleanTitle,
                effective.year,
                effective.isSeries ? "series" : "movie",
                500));
        }

        if (resolvedImdb.isEmpty()) {
            return new SearchBundle(effective, candidates, null, Collections.emptyList(), sourceUsed,
                "Could not match \"" + effective.displaySummary() + "\" to an IMDb title. Tap Edit Search to refine the title.");
        }

        TitleMatch active = null;
        for (TitleMatch tm : candidates) {
            if (tm.imdbId.equalsIgnoreCase(resolvedImdb)) {
                active = tm;
                break;
            }
        }
        if (active == null) {
            active = new TitleMatch(resolvedImdb, effective.cleanTitle, effective.year,
                effective.isSeries ? "series" : "movie", 400);
        }

        String subEndpoint;
        if (effective.isSeries) {
            int sNum = Math.max(0, effective.season);
            int eNum = Math.max(1, effective.episode);
            subEndpoint = OPENSUB_V3_BASE + "/subtitles/series/" + resolvedImdb + ":" + sNum + ":" + eNum + ".json";
        } else {
            subEndpoint = OPENSUB_V3_BASE + "/subtitles/movie/" + resolvedImdb + ".json";
        }

        try {
            String rawSubJson = httpGetText(subEndpoint, 12000);
            List<SubtitleEntry> parsed = parseOpenSubtitlesV3Response(rawSubJson, prefLang);
            if (parsed.isEmpty()) {
                return new SearchBundle(effective, candidates, active, parsed, sourceUsed,
                    "No OpenSubtitles v3 entries returned for " + active.label()
                        + (effective.isSeries ? String.format(Locale.US, " (S%02dE%02d)", effective.season, Math.max(1, effective.episode)) : "") + ".");
            }
            return new SearchBundle(effective, candidates, active, parsed, sourceUsed, null);
        } catch (Exception e) {
            String msg = e.getMessage() == null || e.getMessage().isEmpty() ? e.getClass().getSimpleName() : e.getMessage();
            return new SearchBundle(effective, candidates, active, Collections.emptyList(), sourceUsed,
                "OpenSubtitles v3 request failed: " + msg);
        }
    }

    static List<TitleMatch> parseCinemetaResponse(String rawJson, String queryTitle, int queryYear, boolean isSeries) {
        ArrayList<TitleMatch> list = new ArrayList<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return list;
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONArray metas = root.optJSONArray("metas");
            if (metas == null) return list;
            String qNorm = normalizeTitle(queryTitle);
            Set<String> seenIds = new LinkedHashSet<>();
            for (int i = 0; i < metas.length(); i++) {
                JSONObject obj = metas.optJSONObject(i);
                if (obj == null) continue;
                String id = obj.optString("imdb_id", "").trim();
                if (!IMDB_ID_PATTERN.matcher(id).matches()) {
                    id = obj.optString("id", "").trim();
                }
                if (!IMDB_ID_PATTERN.matcher(id).matches()) continue;
                id = id.toLowerCase(Locale.ROOT);
                if (!seenIds.add(id)) continue;

                String name = obj.optString("name", "").trim();
                if (name.isEmpty()) continue;
                String type = obj.optString("type", isSeries ? "series" : "movie").trim();
                int year = obj.optInt("year", 0);
                if (year == 0) {
                    Matcher ym = ANY_YEAR_PATTERN.matcher(obj.optString("releaseInfo", ""));
                    if (ym.find()) year = parseIntSafe(ym.group(1), 0);
                }
                int score = scoreTitleCandidate(qNorm, queryYear, isSeries, name, year, type, i);
                list.add(new TitleMatch(id, name, year, type, score));
            }
            sortCandidates(list);
            if (list.size() > 6) return new ArrayList<>(list.subList(0, 6));
        } catch (Exception ignored) { }
        return list;
    }

    static List<TitleMatch> parseImdbSuggestionResponse(String rawJson, String queryTitle, int queryYear, boolean isSeries) {
        ArrayList<TitleMatch> list = new ArrayList<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return list;
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONArray dArr = root.optJSONArray("d");
            if (dArr == null) return list;
            String qNorm = normalizeTitle(queryTitle);
            Set<String> seenIds = new LinkedHashSet<>();
            for (int i = 0; i < dArr.length(); i++) {
                JSONObject obj = dArr.optJSONObject(i);
                if (obj == null) continue;
                String id = obj.optString("id", "").trim();
                if (!IMDB_ID_PATTERN.matcher(id).matches()) continue;
                id = id.toLowerCase(Locale.ROOT);
                if (!seenIds.add(id)) continue;

                String qid = obj.optString("qid", "").toLowerCase(Locale.ROOT);
                String q = obj.optString("q", "").toLowerCase(Locale.ROOT);
                boolean looksSeries = qid.contains("series") || q.contains("series");
                boolean looksMovie = qid.equals("movie") || qid.equals("tvmovie") || q.contains("feature");
                if (isSeries && !looksSeries && looksMovie) continue;
                if (!isSeries && looksSeries && !looksMovie) continue;
                if (qid.equals("videogame") || qid.equals("podcastseries")) continue;

                String name = obj.optString("l", "").trim();
                if (name.isEmpty()) continue;
                int year = obj.optInt("y", 0);
                String type = looksSeries ? "series" : "movie";
                int score = scoreTitleCandidate(qNorm, queryYear, isSeries, name, year, type, i);
                list.add(new TitleMatch(id, name, year, type, score));
            }
            sortCandidates(list);
            if (list.size() > 6) return new ArrayList<>(list.subList(0, 6));
        } catch (Exception ignored) { }
        return list;
    }

    static List<SubtitleEntry> parseOpenSubtitlesV3Response(String rawJson, String prefLang) {
        ArrayList<SubtitleEntry> prefList = new ArrayList<>();
        ArrayList<SubtitleEntry> otherList = new ArrayList<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return prefList;
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONArray arr = root.optJSONArray("subtitles");
            if (arr == null) return prefList;
            Set<String> seenUrls = new LinkedHashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String url = obj.optString("url", "").trim();
                if (url.isEmpty()) continue;
                if (url.startsWith("/")) url = OPENSUB_V3_BASE + url;
                if (!url.startsWith("http://") && !url.startsWith("https://")) continue;
                if (!seenUrls.add(url)) continue;

                String id = obj.optString("id", String.valueOf(i + 1)).trim();
                String langRaw = obj.optString("lang", "").trim().toLowerCase(Locale.ROOT);
                String langName = mapLanguageName(langRaw);
                String detail = obj.optString("label", "").trim();
                if (detail.isEmpty()) detail = extractUrlReleaseHint(url);
                SubtitleEntry entry = new SubtitleEntry(id, url, langRaw, langName, detail);

                if (prefLang == null || prefLang.isEmpty() || "all".equals(prefLang) || matchesPreferredLanguage(langRaw, prefLang)) {
                    prefList.add(entry);
                } else {
                    otherList.add(entry);
                }
            }
        } catch (Exception ignored) { }
        prefList.addAll(otherList);
        return prefList;
    }

    static DownloadedSubtitle downloadSubtitleToCache(Context ctx, SubtitleEntry entry, int offsetMs) throws IOException {
        if (entry == null || entry.url.isEmpty()) throw new IOException("Empty subtitle URL");
        byte[] rawBytes = httpGetBytes(entry.url, 15000, MAX_SUBTITLE_BYTES);
        if (rawBytes.length == 0) throw new IOException("Empty subtitle response");

        byte[] unpacked = decompressIfNeeded(rawBytes);
        String text = decodeSubtitleBytes(unpacked);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');

        String trimmedLower = text.trim().toLowerCase(Locale.ROOT);
        if (trimmedLower.startsWith("<!doctype html") || trimmedLower.startsWith("<html")) {
            throw new IOException("Subtitle host returned an HTML page instead of subtitles");
        }
        if (trimmedLower.isEmpty()) {
            throw new IOException("Downloaded subtitle file is blank");
        }

        String formatExt = detectSubtitleFormat(text, entry.url);
        String mimeType = "vtt".equals(formatExt)
            ? MimeTypes.TEXT_VTT
            : ("ass".equals(formatExt) ? MimeTypes.TEXT_SSA : MimeTypes.APPLICATION_SUBRIP);

        File cacheDir = new File(ctx.getCacheDir(), "subtitles_v3");
        File outFile = writeShiftedSubtitleFile(cacheDir, entry.id + "_" + Math.abs(entry.url.hashCode()),
            text, formatExt, offsetMs);
        return new DownloadedSubtitle(entry, text, formatExt, mimeType, outFile, offsetMs);
    }

    static File writeShiftedSubtitleFile(File cacheDir, String cacheKey, String rawContent,
            String formatExt, int offsetMs) throws IOException {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw new IOException("Cannot create subtitle cache directory");
        }
        pruneCacheDir(cacheDir, 20);
        String safeKey = (cacheKey == null ? "sub" : cacheKey).replaceAll("[^A-Za-z0-9_\\-]", "_");
        if (safeKey.length() > 48) safeKey = safeKey.substring(0, 48);
        File out = new File(cacheDir, "sub_" + safeKey + "_" + offsetMs + "." + formatExt);
        String outputText = (offsetMs == 0 || "ass".equals(formatExt))
            ? rawContent
            : shiftSubtitleTimestamps(rawContent, offsetMs);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(outputText.getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    static String shiftSubtitleTimestamps(String content, int offsetMs) {
        if (content == null || offsetMs == 0) return content == null ? "" : content;
        String[] lines = content.split("\n", -1);
        StringBuilder out = new StringBuilder(content.length() + 64);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = TIMING_LINE_PATTERN.matcher(line);
            if (m.matches()) {
                String startStr = m.group(1);
                String endStr = m.group(2);
                String tail = m.group(3) == null ? "" : m.group(3);
                long startMs = parseTimestampMs(startStr);
                long endMs = parseTimestampMs(endStr);
                if (startMs >= 0L && endMs >= 0L) {
                    long shiftedStart = Math.max(0L, startMs + offsetMs);
                    long shiftedEnd = Math.max(shiftedStart, endMs + offsetMs);
                    char sep = startStr.indexOf(',') >= 0 ? ',' : '.';
                    out.append(formatTimestampMs(shiftedStart, sep))
                        .append(" --> ")
                        .append(formatTimestampMs(shiftedEnd, sep))
                        .append(tail);
                } else {
                    out.append(line);
                }
            } else {
                out.append(line);
            }
            if (i + 1 < lines.length) out.append('\n');
        }
        return out.toString();
    }

    static String detectSubtitleFormat(String text, String urlHint) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.regionMatches(true, 0, "WEBVTT", 0, 6)) return "vtt";
        if (trimmed.contains("[Script Info]") && trimmed.contains("[Events]")) return "ass";
        if (urlHint != null && urlHint.toLowerCase(Locale.ROOT).endsWith(".vtt") && !trimmed.contains("-->")) return "vtt";
        return "srt";
    }

    static boolean matchesPreferredLanguage(String langRaw, String prefLang) {
        if (prefLang == null || prefLang.isEmpty() || "all".equalsIgnoreCase(prefLang)) return true;
        String code = langRaw == null ? "" : langRaw.trim().toLowerCase(Locale.ROOT);
        String pref = prefLang.trim().toLowerCase(Locale.ROOT);
        if (code.equals(pref)) return true;
        switch (pref) {
            case "eng": return "en".equals(code);
            case "fre": return "fra".equals(code) || "fr".equals(code);
            case "spa": return "es".equals(code);
            case "por": return "pob".equals(code) || "pt".equals(code) || "pt-br".equals(code);
            case "ger": return "deu".equals(code) || "de".equals(code);
            case "ita": return "it".equals(code);
            case "ara": return "ar".equals(code);
            default: return false;
        }
    }

    static String mapLanguageName(String codeRaw) {
        if (codeRaw == null || codeRaw.trim().isEmpty()) return "Unknown";
        String clean = codeRaw.trim().toLowerCase(Locale.ROOT);
        String mapped = LANG_DISPLAY.get(clean);
        if (mapped != null) return mapped;
        return clean.toUpperCase(Locale.ROOT);
    }

    static String getLanguageLabel(String code) {
        for (int i = 0; i < LANG_CODES.length; i++) {
            if (LANG_CODES[i].equalsIgnoreCase(code)) return LANG_LABELS[i];
        }
        return mapLanguageName(code);
    }

    static String toIso6391Tag(String codeRaw) {
        if (codeRaw == null) return "und";
        String c = codeRaw.trim().toLowerCase(Locale.ROOT);
        switch (c) {
            case "eng": case "en": return "en";
            case "fre": case "fra": case "fr": return "fr";
            case "spa": case "es": return "es";
            case "por": case "pob": case "pt": return "pt";
            case "ger": case "deu": case "de": return "de";
            case "ita": case "it": return "it";
            case "ara": case "ar": return "ar";
            case "dut": case "nld": case "nl": return "nl";
            case "rus": case "ru": return "ru";
            case "ukr": case "uk": return "uk";
            case "pol": case "pl": return "pl";
            case "tur": case "tr": return "tr";
            case "gre": case "ell": case "el": return "el";
            case "heb": case "he": return "he";
            case "hin": case "hi": return "hi";
            case "chi": case "zho": case "zh": return "zh";
            case "jpn": case "ja": return "ja";
            case "kor": case "ko": return "ko";
            default: return c.isEmpty() ? "und" : c;
        }
    }

    static void applySubtitleViewStyle(PlayerView playerView, SharedPreferences prefs, int overscanDp) {
        if (playerView == null || prefs == null) return;
        SubtitleView sv = playerView.getSubtitleView();
        if (sv == null) return;

        int textSp = prefs.getInt(PREF_SUB_TEXT_SP, 24);
        int styleMode = prefs.getInt(PREF_SUB_STYLE, 0);

        CaptionStyleCompat style;
        if (styleMode == 1) {
            style = new CaptionStyleCompat(
                Color.WHITE,
                Color.argb(180, 10, 12, 16),
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                Color.BLACK,
                Typeface.DEFAULT
            );
        } else if (styleMode == 2) {
            style = new CaptionStyleCompat(
                Color.rgb(255, 224, 102),
                Color.argb(115, 0, 0, 0),
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                Typeface.DEFAULT_BOLD
            );
        } else {
            style = new CaptionStyleCompat(
                Color.WHITE,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                Typeface.DEFAULT_BOLD
            );
        }

        sv.setApplyEmbeddedStyles(false);
        sv.setApplyEmbeddedFontSizes(false);
        sv.setStyle(style);
        sv.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(14, Math.min(44, textSp)));
        sv.setBottomPaddingFraction(0.08f + Math.min(0.06f, Math.max(0, overscanDp) / 500f));
    }

    static int scoreTitleCandidate(String queryNorm, int queryYear, boolean expectSeries,
            String candidateName, int candidateYear, String candidateType, int apiRank) {
        String cNorm = normalizeTitle(candidateName);
        int score = Math.max(0, 80 - apiRank * 6);

        if (!queryNorm.isEmpty() && cNorm.equals(queryNorm)) {
            score += 320;
        } else if (!queryNorm.isEmpty() && stripLeadingArticle(cNorm).equals(stripLeadingArticle(queryNorm))) {
            score += 260;
        } else if (!queryNorm.isEmpty() && (cNorm.startsWith(queryNorm) || queryNorm.startsWith(cNorm))) {
            score += 140;
        } else if (!queryNorm.isEmpty()) {
            Set<String> qWords = new LinkedHashSet<>(Arrays.asList(queryNorm.split(" ")));
            Set<String> cWords = new LinkedHashSet<>(Arrays.asList(cNorm.split(" ")));
            qWords.remove("");
            cWords.remove("");
            int hits = 0;
            for (String w : qWords) if (cWords.contains(w)) hits++;
            int denom = Math.max(1, Math.max(qWords.size(), cWords.size()));
            score += (int) (130.0 * hits / denom);
        }

        if (queryYear > 0 && candidateYear > 0) {
            int diff = Math.abs(queryYear - candidateYear);
            if (diff == 0) score += 140;
            else if (diff == 1) score += 70;
            else if (diff > 2) score -= 70;
        }

        boolean candIsSeries = "series".equalsIgnoreCase(candidateType);
        if (candIsSeries == expectSeries) score += 45;
        return score;
    }

    static String normalizeTitle(String input) {
        if (input == null) return "";
        String nfd = Normalizer.normalize(input, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
        nfd = nfd.replace("&", " and ");
        nfd = nfd.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
        return nfd;
    }

    private static String stripLeadingArticle(String s) {
        if (s.startsWith("the ")) return s.substring(4);
        if (s.startsWith("an ")) return s.substring(3);
        if (s.startsWith("a ")) return s.substring(2);
        return s;
    }

    private static void sortCandidates(List<TitleMatch> list) {
        Collections.sort(list, new Comparator<TitleMatch>() {
            @Override public int compare(TitleMatch a, TitleMatch b) {
                return Integer.compare(b.score, a.score);
            }
        });
    }

    private static int countSeparatorRunChars(String s) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '.' || ch == '_') c++;
        }
        return c;
    }

    private static String toImdbSuggestSlug(String title) {
        String norm = normalizeTitle(title);
        return norm.replace(' ', '_');
    }

    private static String encodeUriSegment(String text) {
        try {
            return URLEncoder.encode(text == null ? "" : text, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "";
        }
    }

    private static String extractUrlReleaseHint(String url) {
        try {
            int q = url.indexOf('?');
            String path = q >= 0 ? url.substring(0, q) : url;
            int slash = path.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < path.length()) {
                String tail = path.substring(slash + 1).trim();
                if ((tail.endsWith(".srt") || tail.endsWith(".vtt")) && tail.length() > 8 && !tail.matches("^\\d+\\.(?:srt|vtt)$")) {
                    return tail;
                }
            }
        } catch (Exception ignored) { }
        return "";
    }

    private static long parseTimestampMs(String ts) {
        if (ts == null) return -1L;
        String clean = ts.trim().replace(',', '.');
        String[] hmsp = clean.split(":");
        try {
            long h = 0L;
            int mIdx;
            if (hmsp.length == 3) {
                h = Long.parseLong(hmsp[0]);
                mIdx = 1;
            } else if (hmsp.length == 2) {
                mIdx = 0;
            } else {
                return -1L;
            }
            long m = Long.parseLong(hmsp[mIdx]);
            String secPart = hmsp[mIdx + 1];
            int dot = secPart.indexOf('.');
            long s = Long.parseLong(dot >= 0 ? secPart.substring(0, dot) : secPart);
            long ms = 0L;
            if (dot >= 0 && dot + 1 < secPart.length()) {
                String msStr = secPart.substring(dot + 1);
                if (msStr.length() > 3) msStr = msStr.substring(0, 3);
                while (msStr.length() < 3) msStr += "0";
                ms = Long.parseLong(msStr);
            }
            return ((h * 3600L + m * 60L + s) * 1000L) + ms;
        } catch (Exception e) {
            return -1L;
        }
    }

    private static String formatTimestampMs(long totalMs, char msSep) {
        long clamped = Math.max(0L, totalMs);
        long ms = clamped % 1000L;
        long totalSec = clamped / 1000L;
        long s = totalSec % 60L;
        long totalMin = totalSec / 60L;
        long m = totalMin % 60L;
        long h = totalMin / 60L;
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", h, m, s, msSep, ms);
    }

    static byte[] decompressIfNeeded(byte[] rawBytes) throws IOException {
        if (rawBytes.length >= 2 && (rawBytes[0] & 0xFF) == 0x1F && (rawBytes[1] & 0xFF) == 0x8B) {
            try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(rawBytes))) {
                return readBoundedStream(gis, MAX_SUBTITLE_BYTES);
            }
        }
        if (rawBytes.length >= 2 && (rawBytes[0] & 0xFF) == 0x50 && (rawBytes[1] & 0xFF) == 0x4B) {
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(rawBytes))) {
                byte[] fallback = null;
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    if (ze.isDirectory()) continue;
                    String n = ze.getName() == null ? "" : ze.getName().toLowerCase(Locale.ROOT);
                    byte[] data = readBoundedStream(zis, MAX_SUBTITLE_BYTES);
                    if (n.endsWith(".srt") || n.endsWith(".vtt") || n.endsWith(".ass") || n.endsWith(".ssa")) {
                        return data;
                    }
                    if (fallback == null && data.length > 0) fallback = data;
                }
                if (fallback != null) return fallback;
            }
        }
        return rawBytes;
    }

    static String decodeSubtitleBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        if (bytes.length >= 2) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0xFE && b1 == 0xFF) return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
            if (b0 == 0xFF && b1 == 0xFE) return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return utf8.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(bytes, Charset.forName("windows-1252"));
            } catch (Exception ex) {
                return new String(bytes, StandardCharsets.ISO_8859_1);
            }
        }
    }

    private static byte[] readBoundedStream(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) throw new IOException("Subtitle file too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void pruneCacheDir(File dir, int maxFiles) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= maxFiles) return;
        Arrays.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        int toDelete = files.length - maxFiles;
        for (int i = 0; i < toDelete; i++) {
            files[i].delete();
        }
    }

    private static final class VodEnrichment {
        String imdbId = "";
        String originalName = "";
        int year = 0;
    }

    private static VodEnrichment fetchXtreamVodEnrichment(String server, String user, String pass, String streamId) {
        try {
            String url = server + "/player_api.php?username=" + URLEncoder.encode(user, "UTF-8")
                + "&password=" + URLEncoder.encode(pass, "UTF-8")
                + "&action=get_vod_info&vod_id=" + URLEncoder.encode(streamId, "UTF-8");
            String body = httpGetText(url, 4500);
            JSONObject root = new JSONObject(body);
            JSONObject info = root.optJSONObject("info");
            if (info == null) return null;
            VodEnrichment out = new VodEnrichment();
            String imdb = info.optString("imdb_id", "").trim();
            if (IMDB_ID_PATTERN.matcher(imdb).matches()) {
                out.imdbId = imdb.toLowerCase(Locale.ROOT);
            }
            String oName = info.optString("o_name", info.optString("name", "")).trim();
            if (!oName.isEmpty() && !"null".equalsIgnoreCase(oName)) {
                out.originalName = oName;
            }
            Matcher ym = ANY_YEAR_PATTERN.matcher(info.optString("releasedate", info.optString("releaseDate", "")));
            if (ym.find()) out.year = parseIntSafe(ym.group(1), 0);
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String httpGetText(String address, int timeoutMs) throws IOException {
        byte[] data = httpGetBytes(address, timeoutMs, MAX_SUBTITLE_BYTES);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static byte[] httpGetBytes(String address, int timeoutMs, int maxBytes) throws IOException {
        String current = address;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            try {
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        throw new IOException("Redirect without Location header");
                    }
                    current = new URL(new URL(current), loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream()) {
                    return readBoundedStream(in, maxBytes);
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    private static int parseIntSafe(String s, int fallback) {
        if (s == null) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Map<String, String> buildLangDisplayMap() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("eng", "English"); m.put("en", "English");
        m.put("fre", "French"); m.put("fra", "French"); m.put("fr", "French");
        m.put("spa", "Spanish"); m.put("es", "Spanish");
        m.put("por", "Portuguese"); m.put("pob", "Portuguese (BR)"); m.put("pt", "Portuguese");
        m.put("ger", "German"); m.put("deu", "German"); m.put("de", "German");
        m.put("ita", "Italian"); m.put("it", "Italian");
        m.put("ara", "Arabic"); m.put("ar", "Arabic");
        m.put("dut", "Dutch"); m.put("nld", "Dutch"); m.put("nl", "Dutch");
        m.put("rus", "Russian"); m.put("ru", "Russian");
        m.put("ukr", "Ukrainian"); m.put("uk", "Ukrainian");
        m.put("pol", "Polish"); m.put("pl", "Polish");
        m.put("tur", "Turkish"); m.put("tr", "Turkish");
        m.put("gre", "Greek"); m.put("ell", "Greek"); m.put("el", "Greek");
        m.put("heb", "Hebrew"); m.put("he", "Hebrew");
        m.put("hin", "Hindi"); m.put("hi", "Hindi");
        m.put("chi", "Chinese"); m.put("zho", "Chinese"); m.put("zh", "Chinese");
        m.put("jpn", "Japanese"); m.put("ja", "Japanese");
        m.put("kor", "Korean"); m.put("ko", "Korean");
        m.put("rum", "Romanian"); m.put("ron", "Romanian"); m.put("ro", "Romanian");
        m.put("hun", "Hungarian"); m.put("hu", "Hungarian");
        m.put("cze", "Czech"); m.put("ces", "Czech"); m.put("cs", "Czech");
        m.put("swe", "Swedish"); m.put("sv", "Swedish");
        m.put("nor", "Norwegian"); m.put("no", "Norwegian");
        m.put("dan", "Danish"); m.put("da", "Danish");
        m.put("fin", "Finnish"); m.put("fi", "Finnish");
        m.put("per", "Persian"); m.put("fas", "Persian"); m.put("fa", "Persian");
        m.put("vie", "Vietnamese"); m.put("vi", "Vietnamese");
        m.put("ind", "Indonesian"); m.put("id", "Indonesian");
        m.put("tha", "Thai"); m.put("th", "Thai");
        m.put("hrv", "Croatian"); m.put("hr", "Croatian");
        m.put("srp", "Serbian"); m.put("scc", "Serbian"); m.put("sr", "Serbian");
        m.put("bul", "Bulgarian"); m.put("bg", "Bulgarian");
        return Collections.unmodifiableMap(m);
    }
}
