package ca.canadianiptv.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

final class AppUpdater {
    static final String OWNER_REPO = "DeadManBP/Canadian-IPTV";
    static final String VERSION_JSON_URL = "https://github.com/" + OWNER_REPO + "/releases/latest/download/version.json";
    static final String RELEASES_API_URL = "https://api.github.com/repos/" + OWNER_REPO + "/releases/latest";

    static final String PREF_AUTO_CHECK_UPDATES = "auto_check_updates";
    private static final String PREF_LAST_CHECK_AT = "last_update_check_at";
    private static final String PREF_SKIP_VERSION = "skip_update_version";
    private static final long AUTO_CHECK_MIN_INTERVAL_MS = 6L * 3600_000L;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static File pendingApkFile;
    private static long pendingApkVersionCode = 0L;

    interface HostState {
        boolean isBusy();
    }

    static final class ReleaseInfo {
        final long versionCode;
        final String versionName;
        final String tagName;
        final String apkUrl;
        final long sizeBytes;
        final String sha256;
        final String notes;

        ReleaseInfo(long versionCode, String versionName, String tagName, String apkUrl,
                long sizeBytes, String sha256, String notes) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.tagName = tagName;
            this.apkUrl = apkUrl;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256 == null ? "" : sha256.trim().toLowerCase(Locale.ROOT);
            this.notes = notes == null ? "" : notes.trim();
        }
    }

    private AppUpdater() {}

    static long getVersionCode(Activity activity) {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : (long) info.versionCode;
        } catch (Exception e) {
            return 1L;
        }
    }

    static String getVersionName(Activity activity) {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return info.versionName == null || info.versionName.isEmpty() ? "0.1" : info.versionName;
        } catch (Exception e) {
            return "0.1";
        }
    }

    private static boolean isDebugBuild(Activity activity) {
        try {
            return (activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    static void cleanupOldApks(Activity activity) {
        EXECUTOR.execute(() -> {
            try {
                File dir = new File(activity.getCacheDir(), "updates");
                if (!dir.exists() || !dir.isDirectory()) return;
                long installed = getVersionCode(activity);
                File[] files = dir.listFiles();
                if (files == null) return;
                for (File f : files) {
                    if (!f.isFile()) continue;
                    if (pendingApkFile != null && pendingApkFile.getAbsolutePath().equals(f.getAbsolutePath())) continue;
                    String name = f.getName();
                    if (name.endsWith(".part") || System.currentTimeMillis() - f.lastModified() > 24L * 3600_000L) {
                        f.delete();
                        continue;
                    }
                    long ver = extractVersionFromFilename(name);
                    if (ver > 0 && ver <= installed) {
                        f.delete();
                    }
                }
            } catch (Exception ignored) { }
        });
    }

    static void onHostResume(Activity activity) {
        if (pendingApkFile == null || !pendingApkFile.exists()) return;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (activity.getPackageManager().canRequestPackageInstalls()) {
                File apk = pendingApkFile;
                pendingApkFile = null;
                pendingApkVersionCode = 0L;
                launchApkInstaller(activity, apk);
            }
        }
    }

    static void checkForUpdates(Activity activity, boolean silentOnStartup, HostState hostState) {
        SharedPreferences prefs = activity.getSharedPreferences("canadian_iptv", Activity.MODE_PRIVATE);
        if (silentOnStartup) {
            if (!prefs.getBoolean(PREF_AUTO_CHECK_UPDATES, true)) return;
            long last = prefs.getLong(PREF_LAST_CHECK_AT, 0L);
            if (System.currentTimeMillis() - last < AUTO_CHECK_MIN_INTERVAL_MS) return;
        }

        final Dialog[] loadingHolder = {null};
        if (!silentOnStartup) {
            loadingHolder[0] = ThemeDialogs.showLoading(activity, "Checking for Updates",
                "Checking GitHub Releases for the latest Canadian IPTV build…");
        }

        EXECUTOR.execute(() -> {
            long installedCode = getVersionCode(activity);
            String installedName = getVersionName(activity);
            ReleaseInfo remote = null;
            Exception error = null;
            try {
                remote = fetchLatestRelease();
                prefs.edit().putLong(PREF_LAST_CHECK_AT, System.currentTimeMillis()).apply();
            } catch (Exception e) {
                error = e;
            }

            final ReleaseInfo finalRemote = remote;
            final Exception finalError = error;
            MAIN.post(() -> {
                if (loadingHolder[0] != null) {
                    try { loadingHolder[0].dismiss(); } catch (Exception ignored) { }
                }
                if (activity.isFinishing() || activity.isDestroyed()) return;

                if (finalRemote == null) {
                    if (!silentOnStartup) {
                        String msg = finalError != null && finalError.getMessage() != null
                            ? finalError.getMessage()
                            : "Could not reach GitHub Releases.";
                        ThemeDialogs.showMessage(activity, "!", "Update Check Failed",
                            msg + "\n\nNo public release APK may be published yet, or the TV could not reach github.com.",
                            "RETRY", () -> checkForUpdates(activity, false, hostState),
                            null, null,
                            "CLOSE", null);
                    }
                    return;
                }

                if (finalRemote.versionCode <= installedCode) {
                    if (!silentOnStartup) {
                        ThemeDialogs.showMessage(activity, "✓", "Up to Date",
                            "You are running the latest release of Canadian IPTV.\n\n"
                                + "Installed: v" + installedName + " (build " + installedCode + ")\n"
                                + "Latest Release: v" + finalRemote.versionName + " (build " + finalRemote.versionCode + ")",
                            "OK", null);
                    }
                    return;
                }

                if (silentOnStartup) {
                    if (hostState != null && hostState.isBusy()) return;
                    long skipped = prefs.getLong(PREF_SKIP_VERSION, 0L);
                    if (skipped == finalRemote.versionCode) return;
                }

                showUpdatePrompt(activity, installedCode, installedName, finalRemote, silentOnStartup, prefs);
            });
        });
    }

    private static void showUpdatePrompt(Activity activity, long installedCode, String installedName,
            ReleaseInfo remote, boolean offerSkip, SharedPreferences prefs) {
        StringBuilder body = new StringBuilder();
        body.append("A new Canadian IPTV update is ready to download and install directly on your TV.\n\n");
        body.append("Installed: v").append(installedName).append(" (build ").append(installedCode).append(")\n");
        body.append("New Version: v").append(remote.versionName).append(" (build ").append(remote.versionCode).append(")");
        if (remote.sizeBytes > 0L) {
            body.append("\nDownload Size: ").append(formatSizeMb(remote.sizeBytes));
        }
        if (!remote.notes.isEmpty()) {
            body.append("\n\nWhat's New:\n").append(remote.notes);
        }
        if (isDebugBuild(activity)) {
            body.append("\n\nNote: This TV is running a local debug build. Android requires uninstalling a debug build once before installing the signed GitHub release APK.");
        }

        if (offerSkip) {
            ThemeDialogs.showMessage(activity, "⬇", "Update Available", body.toString(),
                "⬇  UPDATE NOW", () -> downloadAndInstall(activity, remote),
                "LATER", null,
                "SKIP VERSION", () -> prefs.edit().putLong(PREF_SKIP_VERSION, remote.versionCode).apply());
        } else {
            ThemeDialogs.showMessage(activity, "⬇", "Update Available", body.toString(),
                "⬇  UPDATE NOW", () -> downloadAndInstall(activity, remote),
                null, null,
                "LATER", null);
        }
    }

    private static void downloadAndInstall(Activity activity, ReleaseInfo remote) {
        if (remote.apkUrl == null || remote.apkUrl.isEmpty()) {
            ThemeDialogs.showMessage(activity, "!", "Missing APK Asset",
                "The latest release (" + remote.tagName + ") did not include a downloadable APK file.",
                "OK", null);
            return;
        }

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView statusText = ThemeDialogs.text(activity,
            "Connecting to GitHub Releases…", 13, ThemeDialogs.WHITE, true);
        box.addView(statusText, new LinearLayout.LayoutParams(-1, -2));

        ProgressBar progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setIndeterminate(true);
        GradientDrawable track = ThemeDialogs.round(activity, ThemeDialogs.PANEL, 6);
        GradientDrawable fill = ThemeDialogs.round(activity, ThemeDialogs.RED, 6);
        ClipDrawable clip = new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable layer = new LayerDrawable(new android.graphics.drawable.Drawable[]{track, clip});
        layer.setId(0, android.R.id.background);
        layer.setId(1, android.R.id.progress);
        progressBar.setProgressDrawable(layer);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(-1, ThemeDialogs.dp(activity, 12));
        pbLp.topMargin = ThemeDialogs.dp(activity, 12);
        pbLp.bottomMargin = ThemeDialogs.dp(activity, 10);
        box.addView(progressBar, pbLp);

        TextView detailText = ThemeDialogs.text(activity,
            remote.sha256.isEmpty()
                ? "Downloading " + remote.tagName + "…"
                : "Downloading " + remote.tagName + " (SHA-256 verified)…",
            11, ThemeDialogs.MUTED, false);
        box.addView(detailText, new LinearLayout.LayoutParams(-1, -2));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicBoolean completed = new AtomicBoolean(false);
        Dialog dlg = ThemeDialogs.showCustom(activity, "⬇", "Downloading Update",
            "RELEASE v" + remote.versionName, box, "CANCEL",
            d -> {
                if (!completed.get()) cancelled.set(true);
            }, null);

        EXECUTOR.execute(() -> {
            HttpURLConnection conn = null;
            File updatesDir = new File(activity.getCacheDir(), "updates");
            updatesDir.mkdirs();
            File partFile = new File(updatesDir, "canadian-iptv-update-v" + remote.versionCode + ".apk.part");
            File finalFile = new File(updatesDir, "canadian-iptv-update-v" + remote.versionCode + ".apk");
            if (partFile.exists()) partFile.delete();
            if (finalFile.exists()) finalFile.delete();

            Exception downloadError = null;
            try {
                conn = openWithRedirects(remote.apkUrl, "application/octet-stream", 15000, 30000);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new java.io.IOException("Server returned HTTP " + code);
                }
                long expectedBytes = conn.getContentLengthLong();
                if (expectedBytes <= 0L) expectedBytes = remote.sizeBytes;

                MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                long totalRead = 0L;
                byte[] buf = new byte[32768];
                byte[] magic = new byte[2];
                int magicRead = 0;
                long lastUiUpdate = 0L;

                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(partFile))) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelled.get()) throw new java.io.InterruptedIOException("Cancelled");
                        if (magicRead < 2) {
                            int need = Math.min(2 - magicRead, n);
                            System.arraycopy(buf, 0, magic, magicRead, need);
                            magicRead += need;
                        }
                        out.write(buf, 0, n);
                        sha256.update(buf, 0, n);
                        totalRead += n;

                        long now = System.currentTimeMillis();
                        if (now - lastUiUpdate >= 100L) {
                            lastUiUpdate = now;
                            final long fRead = totalRead;
                            final long fExp = expectedBytes;
                            MAIN.post(() -> {
                                if (!dlg.isShowing() || cancelled.get()) return;
                                if (fExp > 0L) {
                                    int pct = (int) Math.min(100L, (fRead * 100L) / fExp);
                                    progressBar.setIndeterminate(false);
                                    progressBar.setProgress(pct);
                                    statusText.setText("Downloading… " + pct + "% ("
                                        + formatSizeMb(fRead) + " / " + formatSizeMb(fExp) + ")");
                                } else {
                                    progressBar.setIndeterminate(true);
                                    statusText.setText("Downloading… " + formatSizeMb(fRead));
                                }
                            });
                        }
                    }
                    out.flush();
                }

                if (totalRead < 100_000L || magicRead < 2 || magic[0] != 0x50 || magic[1] != 0x4B) {
                    throw new java.io.IOException("Downloaded file is not a valid Android APK package.");
                }
                if (!remote.sha256.isEmpty()) {
                    String actualHash = bytesToHex(sha256.digest());
                    if (!remote.sha256.equalsIgnoreCase(actualHash)) {
                        throw new java.io.IOException("Checksum mismatch — download may be corrupted.");
                    }
                }
                if (!partFile.renameTo(finalFile)) {
                    throw new java.io.IOException("Could not finalize update file.");
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    finalFile.setReadable(true, false);
                }
            } catch (Exception e) {
                downloadError = e;
                if (partFile.exists()) partFile.delete();
                if (finalFile.exists()) finalFile.delete();
            } finally {
                if (conn != null) conn.disconnect();
            }

            final Exception fErr = downloadError;
            MAIN.post(() -> {
                completed.set(true);
                try { dlg.dismiss(); } catch (Exception ignored) { }
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (cancelled.get()) {
                    Toast.makeText(activity, "Update download cancelled", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (fErr != null) {
                    String errMsg = fErr.getMessage() == null ? "Download failed." : fErr.getMessage();
                    ThemeDialogs.showMessage(activity, "!", "Update Download Failed",
                        errMsg,
                        "RETRY", () -> downloadAndInstall(activity, remote),
                        null, null,
                        "CANCEL", null);
                    return;
                }
                installOrRequestPermission(activity, finalFile, remote.versionCode);
            });
        });
    }

    private static void installOrRequestPermission(Activity activity, File apkFile, long versionCode) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            pendingApkFile = apkFile;
            pendingApkVersionCode = versionCode;
            ThemeDialogs.showMessage(activity, "⚙", "Allow App Installs",
                "Android requires one-time permission for Canadian IPTV to install app updates.\n\n"
                    + "1. Select ALLOW IN SETTINGS below.\n"
                    + "2. Turn ON \"Allow from this source\".\n"
                    + "3. Press Back — installation will launch automatically.",
                "ALLOW IN SETTINGS", () -> openUnknownSourcesSettings(activity),
                null, null,
                "CANCEL", () -> {
                    pendingApkFile = null;
                    pendingApkVersionCode = 0L;
                });
            return;
        }
        pendingApkFile = null;
        pendingApkVersionCode = 0L;
        launchApkInstaller(activity, apkFile);
    }

    private static void openUnknownSourcesSettings(Activity activity) {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(intent);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(fallback);
            } catch (Exception ignored) {
                Toast.makeText(activity, "Open Android Settings -> Apps -> Special app access -> Install unknown apps",
                    Toast.LENGTH_LONG).show();
            }
        }
    }

    private static void launchApkInstaller(Activity activity, File apkFile) {
        try {
            Uri uri;
            Intent intent = new Intent(Intent.ACTION_VIEW);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".fileprovider", apkFile);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                uri = Uri.fromFile(apkFile);
            }
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception e) {
            ThemeDialogs.showMessage(activity, "!", "Could Not Open Installer",
                "Failed to launch Android package installer: "
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                "OK", null);
        }
    }

    private static ReleaseInfo fetchLatestRelease() throws Exception {
        // Primary: version.json attached directly to GitHub Releases Latest (bypasses REST API rate limits)
        try {
            String rawJson = httpGetString(VERSION_JSON_URL, "application/json");
            JSONObject obj = new JSONObject(rawJson);
            long verCode = obj.optLong("versionCode", 0L);
            String verName = obj.optString("versionName", "");
            String tag = obj.optString("tagName", verName.isEmpty() ? "" : "v" + verName);
            String apkUrl = obj.optString("apkUrl", "");
            long size = obj.optLong("size", 0L);
            String sha = obj.optString("sha256", "");
            String notes = obj.optString("notes", "");
            if (verCode > 0L && !apkUrl.isEmpty()) {
                return new ReleaseInfo(verCode, verName, tag, apkUrl, size, sha, notes);
            }
        } catch (Exception ignored) {
            // Fall through to GitHub REST Releases API fallback
        }

        String apiRaw = httpGetString(RELEASES_API_URL, "application/vnd.github+json");
        JSONObject rel = new JSONObject(apiRaw);
        String tag = rel.optString("tag_name", "");
        String verName = tag.startsWith("v") ? tag.substring(1) : tag;
        long verCode = parseVersionCodeFromTag(tag);
        String notes = rel.optString("body", "");
        String apkUrl = "";
        long apkSize = 0L;
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    apkUrl = a.optString("browser_download_url", "");
                    apkSize = a.optLong("size", 0L);
                    break;
                }
            }
        }
        if (verCode <= 0L || apkUrl.isEmpty()) {
            throw new java.io.IOException("No release APK found on GitHub yet.");
        }
        return new ReleaseInfo(verCode, verName, tag, apkUrl, apkSize, "", notes);
    }

    private static long parseVersionCodeFromTag(String tag) {
        if (tag == null || tag.isEmpty()) return 0L;
        int dot = tag.lastIndexOf('.');
        String tail = dot >= 0 && dot + 1 < tag.length() ? tag.substring(dot + 1) : tag;
        String digits = tail.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0L;
        try { return Long.parseLong(digits); }
        catch (Exception e) { return 0L; }
    }

    private static long extractVersionFromFilename(String filename) {
        int idx = filename.indexOf("-v");
        int end = filename.indexOf(".apk");
        if (idx >= 0 && end > idx + 2) {
            String digits = filename.substring(idx + 2, end).replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                try { return Long.parseLong(digits); }
                catch (Exception ignored) { }
            }
        }
        return 0L;
    }

    private static String httpGetString(String urlStr, String acceptHeader) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = openWithRedirects(urlStr, acceptHeader, 12000, 15000);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try (InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static HttpURLConnection openWithRedirects(String urlStr, String acceptHeader,
            int connectMs, int readMs) throws Exception {
        String currentUrl = urlStr;
        for (int hop = 0; hop < 8; hop++) {
            URL url = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("User-Agent", "CanadianIPTV-Updater/1.0");
            conn.setRequestProperty("Cache-Control", "no-cache");
            if (acceptHeader != null && !acceptHeader.isEmpty()) {
                conn.setRequestProperty("Accept", acceptHeader);
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new java.io.IOException("Empty redirect location");
                }
                currentUrl = new URL(url, location.trim()).toString();
                continue;
            }
            return conn;
        }
        throw new java.io.IOException("Too many redirects");
    }

    private static String bytesToHex(byte[] digest) {
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            int v = b & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private static String formatSizeMb(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
