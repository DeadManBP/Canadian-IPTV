package ca.canadianiptv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.ImageView;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.EditText;
import android.text.InputType;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import org.json.JSONObject;
import org.json.JSONArray;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import java.security.KeyStore;
import java.nio.charset.StandardCharsets;
import android.util.Base64;
import android.util.Log;

public class MainActivity extends Activity {
    private static final String PLAYBACK_TAG = "CanadianIPTVPlayback";
    private static final long WATCHDOG_INTERVAL_MS = 3000L;
    private static final long VIDEO_STALL_TIMEOUT_MS = 15000L;
    private static final long VIDEO_STARTUP_TIMEOUT_MS = 25000L;
    private static final int HEARTBEAT_EVERY_TICKS = 5;

    private void playbackLog(String message) {
        Log.i(PLAYBACK_TAG, message);
    }

    private void pausePlaybackForLifecycle(String reason) {
        if (playerOpen && activePlayer != null && activePlayer.getPlayWhenReady()) {
            playerPausedByLifecycle = true;
            stopPlaybackWatchdog();
            activePlayer.pause();
            playbackLog("LIFECYCLE paused player reason=" + reason);
        }
    }

    @Override protected void onPause() {
        playbackLog("ACTIVITY onPause playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null));
        pausePlaybackForLifecycle("onPause");
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        playbackLog("ACTIVITY onResume playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null) + " pausedByLifecycle=" + playerPausedByLifecycle);
        if (playerOpen && activePlayer != null && playerPausedByLifecycle) {
            playerPausedByLifecycle = false;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            activePlayer.play();
            if (playbackWatchdogStarter != null) playbackWatchdogStarter.run();
            playbackLog("LIFECYCLE resumed player");
        }
    }

    @Override protected void onStop() {
        playbackLog("ACTIVITY onStop playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null));
        pausePlaybackForLifecycle("onStop");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onStop();
    }

    @Override protected void onDestroy() {
        playbackLog("ACTIVITY onDestroy finishing=" + isFinishing() + " changingConfig=" + isChangingConfigurations());
        playerOpen = false;
        releaseActivePlayer();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        playbackLog("WINDOW focus=" + hasFocus + " playerOpen=" + playerOpen);
    }
    private final int BG = Color.rgb(13, 16, 22);
    private final int PANEL = Color.rgb(25, 30, 39);
    private final int PANEL_LIGHT = Color.rgb(35, 42, 53);
    private final int RED = Color.rgb(220, 48, 58);
    private final int WHITE = Color.rgb(245, 247, 250);
    private final int MUTED = Color.rgb(157, 167, 181);
    private final String BBB = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8";
    private final String TEARS = "https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8";
    private final String LIVE_TEST = "https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8";
    private final String CANADA_PLAYLIST = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8";
    private final ExecutorService playlistExecutor = Executors.newFixedThreadPool(3);
    private final Set<String> favourites = new LinkedHashSet<>();
    private final java.util.Map<String, String> favouriteUrls = new java.util.LinkedHashMap<>();
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService epgExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService catalogRefreshExecutor = Executors.newSingleThreadExecutor();
    private String providerServer = "";
    private String providerUser = "";
    private String providerPass = "";
    private ExoPlayer activePlayer;
    private PlayerView activePlayerView;
    private boolean playerOpen = false;
    private boolean playerPausedByLifecycle = false;
    private Handler playbackWatchdogHandler;
    private Runnable playbackWatchdogRunnable;
    private Runnable playbackWatchdogStarter;
    private LinearLayout activeRoot;
    private LinearLayout navigationRail;
    private boolean navigationRailHidden = false;
    private String providerSelectedCategory = "";
    private int providerCurrentPage = 0;
    private String lastPlayedChannelName = "";

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        android.content.SharedPreferences saved = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        providerServer = decrypt(saved.getString("provider_server", ""));
        providerUser = decrypt(saved.getString("provider_user", ""));
        providerPass = decrypt(saved.getString("provider_pass", ""));
        favourites.addAll(saved.getStringSet("favourites", new LinkedHashSet<>()));
        for (String name : favourites) {
            String url = saved.getString("url_" + name, "");
            if (!url.isEmpty()) favouriteUrls.put(name, url);
        }
        // Automatically resume the saved provider session when the app launches.
        // If no saved credentials are available, show the normal home screen.
        if (!providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty()) {
            showProviderLiveTv();
        } else {
            showHome();
        }
    }


    private static final long[] REFRESH_INTERVALS = {
        60L * 60L * 1000L, 3L * 60L * 60L * 1000L, 6L * 60L * 60L * 1000L,
        12L * 60L * 60L * 1000L, 24L * 60L * 60L * 1000L, Long.MAX_VALUE
    };
    private static final String[] REFRESH_LABELS = {
        "Every 1 hour", "Every 3 hours", "Every 6 hours", "Every 12 hours",
        "Every 24 hours", "Manual refresh only"
    };

    private void showSettings() {
        LinearLayout root = createRoot("SETTINGS");
        LinearLayout page = pageContent(root);
        addPageHeader(page, "APP SETTINGS", "Settings", "Control how often your provider catalogues are checked for changes.");
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        int selected = Math.max(0, Math.min(5, prefs.getInt("catalog_refresh_choice", 2)));
        TextView interval = text("Catalogue refresh: " + REFRESH_LABELS[selected], 16, WHITE, true);
        interval.setPadding(dp(14), dp(16), dp(14), dp(16));
        interval.setBackground(round(PANEL, 10));
        LinearLayout.LayoutParams ip = params(-1, -2); ip.topMargin = dp(18); page.addView(interval, ip);
        interval.setFocusable(true);
        interval.setOnClickListener(v -> {
            int current = Math.max(0, Math.min(5, prefs.getInt("catalog_refresh_choice", 2)));
            new AlertDialog.Builder(this).setTitle("Catalogue refresh interval")
                .setSingleChoiceItems(REFRESH_LABELS, current, (dialog, which) -> {
                    prefs.edit().putInt("catalog_refresh_choice", which).apply();
                    interval.setText("Catalogue refresh: " + REFRESH_LABELS[which]); dialog.dismiss();
                }).setNegativeButton("CANCEL", null).show();
        });
        TextView refresh = actionCard("↻   REFRESH CATALOGUES NOW", true);
        LinearLayout.LayoutParams rp = params(-1, 48); rp.topMargin = dp(14); page.addView(refresh, rp);
        refresh.setOnClickListener(v -> {
            prefs.edit().putLong("live_catalog_saved_at", 0L)
                .putLong("movies_catalog_saved_at", 0L)
                .putLong("series_catalog_saved_at", 0L).apply();
            providerChannelCache = null;
            providerChannelCacheKey = "";
            providerChannelCacheTime = 0L;
            new AlertDialog.Builder(this).setTitle("Catalogues marked for refresh")
                .setMessage("The next time you open Live TV, Movies or Series, the app will download fresh catalogue data.")
                .setPositiveButton("OK", null).show();
        });
        TextView note = text("Saved catalogues stay on this TV between app launches. The default refresh interval is every 6 hours.", 13, MUTED, false);
        LinearLayout.LayoutParams np = params(-1, -2); np.topMargin = dp(14); page.addView(note, np);
        setContentView(root); focusFirst(root);
    }

    private long catalogueRefreshInterval() {
        int choice = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getInt("catalog_refresh_choice", 2);
        return REFRESH_INTERVALS[Math.max(0, Math.min(5, choice))];
    }
    private void showProviderLogin() {
        LinearLayout root = createRoot("PROVIDER");
        LinearLayout page = pageContent(root);
        addPageHeader(page, "XTREAM CODES", "Connect your IPTV provider",
            "Enter the server address, username and password supplied by your provider. Your details are encrypted on this device.");
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        EditText server = inputField("Server address (example: https://provider.com)");
        EditText username = inputField("Username");
        EditText password = inputField("Password");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        String savedServer = decrypt(prefs.getString("provider_server", ""));
        String savedUser = decrypt(prefs.getString("provider_user", ""));
        String savedPass = decrypt(prefs.getString("provider_pass", ""));
        if (!savedServer.isEmpty()) server.setText(savedServer);
        if (!savedUser.isEmpty()) username.setText(savedUser);
        if (!savedPass.isEmpty()) password.setText(savedPass);
        page.addView(server, fieldParams());
        page.addView(username, fieldParams());
        page.addView(password, fieldParams());
        TextView connect = actionCard("CONNECT AND LOAD CHANNELS", true);
        LinearLayout.LayoutParams cp = params(280, 48);
        cp.topMargin = dp(14);
        page.addView(connect, cp);
        TextView status = text("Your provider login is kept on this TV, not sent to Canadian IPTV servers.", 13, MUTED, false);
        LinearLayout.LayoutParams stp = params(-1, -2);
        stp.topMargin = dp(14);
        page.addView(status, stp);
        connect.setOnClickListener(v -> {
            String address = server.getText().toString().trim();
            String user = username.getText().toString().trim();
            String pass = password.getText().toString();
            if (address.isEmpty() || user.isEmpty() || pass.isEmpty()) {
                showInfo("Missing details", "Enter all three details from your IPTV provider.");
                return;
            }
            if (!address.startsWith("http://") && !address.startsWith("https://")) address = "http://" + address;
            while (address.endsWith("/")) address = address.substring(0, address.length() - 1);
            final String finalAddress = address;
            connect.setText("CONNECTING…");
            connect.setEnabled(false);
            status.setText("Checking your provider account…");
            playlistExecutor.execute(() -> {
                String problem = null;
                JSONObject account = null;
                try {
                    String api = finalAddress + "/player_api.php?username=" + enc(user) + "&password=" + enc(pass);
                    account = new JSONObject(httpGet(api));
                    JSONObject info = account.optJSONObject("user_info");
                    if (info == null || info.optInt("auth", 0) != 1) {
                        problem = "The provider did not accept those login details. Check the server address, username and password.";
                    }
                } catch (Exception e) {
                    problem = "Could not connect: " + safeError(e);
                }
                final String error = problem;
                final JSONObject result = account;
                runOnUiThread(() -> {
                    connect.setText("CONNECT AND LOAD CHANNELS");
                    connect.setEnabled(true);
                    if (error != null) {
                        status.setText(error);
                        return;
                    }
                    prefs.edit()
                        .putString("provider_server", encrypt(finalAddress))
                        .putString("provider_user", encrypt(user))
                        .putString("provider_pass", encrypt(pass))
                        .apply();
                    providerServer = finalAddress;
                    providerUser = user;
                    providerPass = pass;
                    JSONObject info = result.optJSONObject("user_info");
                    String expiry = info == null ? "" : info.optString("exp_date", "");
                    status.setText("Connected successfully" + (expiry.isEmpty() || "null".equals(expiry) ? "" : " • Account expiry: " + expiry) + ". Loading your live channels…");
                    showProviderLiveTv();
                });
            });
        });
        setContentView(root);
        focusFirst(root);
    }

    private EditText inputField(String hint) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextColor(WHITE);
        field.setHintTextColor(MUTED);
        field.setHint(hint);
        field.setTextSize(16);
        field.setPadding(dp(14), dp(8), dp(14), dp(8));
        field.setBackground(round(PANEL_LIGHT, 10));
        field.setFocusable(true);
        field.setSelectAllOnFocus(false);
        return field;
    }

    private LinearLayout.LayoutParams fieldParams() {
        LinearLayout.LayoutParams p = params(520, 52);
        p.topMargin = dp(12);
        return p;
    }

    private String httpGet(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
        try {
            int code = c.getResponseCode();
            java.io.InputStream stream = code >= 200 && code < 400 ? c.getInputStream() : c.getErrorStream();
            if (stream == null) throw new java.io.IOException("HTTP " + code);
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) out.append(line);
            }
            if (code < 200 || code >= 400) throw new java.io.IOException("Provider returned HTTP " + code);
            return out.toString();
        } finally { c.disconnect(); }
    }

    private String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private String safeError(Exception e) {
        String message = e.getMessage();
        if (message == null) return "Network or server error";
        return message.replaceAll("(?i)(username|password)=[^& ]+", "$1=[hidden]");
    }

    private SecretKey providerKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        String alias = "CanadianIPTVProviderKey";
        if (store.containsAlias(alias)) return ((SecretKey) store.getKey(alias, null));
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }

    private String encrypt(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, providerKey());
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.encodeToString(combined, Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }

    private String decrypt(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            byte[] combined = Base64.decode(value, Base64.NO_WRAP);
            byte[] iv = java.util.Arrays.copyOfRange(combined, 0, 12);
            byte[] encrypted = java.util.Arrays.copyOfRange(combined, 12, combined.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, providerKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }


    private static class ProviderChannelData {
        final ArrayList<String[]> channels;
        final LinkedHashMap<String, String> categories;
        ProviderChannelData(ArrayList<String[]> channels, LinkedHashMap<String, String> categories) {
            this.channels = channels;
            this.categories = categories;
        }
    }

    private ProviderChannelData providerChannelCache;
    private String providerChannelCacheKey = "";
    private long providerChannelCacheTime = 0L;

    // Return saved channel data immediately. Refresh expired data on a separate worker.
    private volatile boolean providerRefreshRunning = false;

    private ProviderChannelData loadProviderChannelData() throws Exception {
        String cacheKey = providerServer + "|" + providerUser;
        long now = System.currentTimeMillis();
        long refreshInterval = catalogueRefreshInterval();

        synchronized (this) {
            if (providerChannelCache != null && cacheKey.equals(providerChannelCacheKey)) {
                if (now - providerChannelCacheTime >= refreshInterval) {
                    scheduleProviderChannelRefresh(cacheKey);
                }
                return providerChannelCache;
            }

            ProviderChannelData disk = readProviderChannelCache();
            if (disk != null) {
                providerChannelCache = disk;
                providerChannelCacheKey = cacheKey;
                providerChannelCacheTime = getSharedPreferences("canadian_iptv", MODE_PRIVATE)
                    .getLong("live_catalog_saved_at", 0L);
                if (providerChannelCacheTime <= 0L || now - providerChannelCacheTime >= refreshInterval) {
                    scheduleProviderChannelRefresh(cacheKey);
                }
                return disk;
            }
        }

        // First-ever load has no saved catalogue, so it must contact the provider.
        ProviderChannelData downloaded = downloadProviderChannelData();
        synchronized (this) {
            providerChannelCache = downloaded;
            providerChannelCacheKey = cacheKey;
            providerChannelCacheTime = System.currentTimeMillis();
        }
        return downloaded;
    }

    private void scheduleProviderChannelRefresh(String expectedCacheKey) {
        synchronized (this) {
            if (providerRefreshRunning) return;
            providerRefreshRunning = true;
        }
        catalogRefreshExecutor.execute(() -> {
            try {
                if (!(providerServer + "|" + providerUser).equals(expectedCacheKey)) return;
                ProviderChannelData refreshed = downloadProviderChannelData();
                synchronized (MainActivity.this) {
                    if ((providerServer + "|" + providerUser).equals(expectedCacheKey)) {
                        providerChannelCache = refreshed;
                        providerChannelCacheKey = expectedCacheKey;
                        providerChannelCacheTime = System.currentTimeMillis();
                    }
                }
            } catch (Exception ignored) {
                // Keep the last good catalogue if the provider is temporarily unavailable.
            } finally {
                synchronized (MainActivity.this) {
                    providerRefreshRunning = false;
                }
            }
        });
    }

    private ProviderChannelData downloadProviderChannelData() throws Exception {
        LinkedHashMap<String, String> categories = new LinkedHashMap<>();
        String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
        try {
            JSONArray categoryList = new JSONArray(httpGet(providerServer + "/player_api.php" + credentials + "&action=get_live_categories"));
            for (int i = 0; i < categoryList.length(); i++) {
                JSONObject category = categoryList.optJSONObject(i);
                if (category == null) continue;
                String id = category.optString("category_id", "");
                if (!id.isEmpty()) categories.put(id, category.optString("category_name", "Other"));
            }
        } catch (Exception ignored) {
            // Some providers omit category metadata; channels can still be shown.
        }

        JSONArray list = new JSONArray(httpGet(providerServer + "/player_api.php" + credentials + "&action=get_live_streams"));
        ArrayList<String[]> channels = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("stream_id", "");
            if (id.isEmpty()) continue;
            String name = item.optString("name", "Unnamed channel");
            String ext = item.optString("container_extension", "ts");
            if (ext == null || ext.isEmpty() || "null".equalsIgnoreCase(ext)) ext = "ts";
            String categoryId = item.optString("category_id", "");
            if (!categoryId.isEmpty() && !categories.containsKey(categoryId)) categories.put(categoryId, "Other");
            String url = providerServer + "/live/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/" + id + "." + ext;
            channels.add(new String[]{name, categoryId, url, item.optString("stream_icon", ""), id, ext});
        }
        channels.sort((a, b) -> naturalChannelCompare(a[0], b[0]));
        ProviderChannelData data = new ProviderChannelData(channels, categories);
        if (writeProviderChannelCache(data)) {
            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                .putLong("live_catalog_saved_at", System.currentTimeMillis()).apply();
        }
        return data;
    }

    private java.io.File providerCacheFile() {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest((providerServer + "|" + providerUser).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte b : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", b));
            return new java.io.File(getFilesDir(), "live_catalog_" + key + ".json");
        } catch (Exception e) { return new java.io.File(getFilesDir(), "live_catalog.json"); }
    }

    private boolean writeProviderChannelCache(ProviderChannelData data) {
        java.io.File target = providerCacheFile();
        java.io.File temp = new java.io.File(target.getParentFile(), target.getName() + ".tmp");
        try {
            JSONObject root = new JSONObject(); JSONArray categories = new JSONArray(); JSONArray channels = new JSONArray();
            for (java.util.Map.Entry<String, String> entry : data.categories.entrySet()) {
                JSONObject item = new JSONObject(); item.put("id", entry.getKey()); item.put("name", entry.getValue()); categories.put(item);
            }
            for (String[] channel : data.channels) {
                JSONObject item = new JSONObject(); item.put("name", channel[0]); item.put("category", channel[1]);
                item.put("logo", channel[3]); item.put("id", channel[4]); item.put("extension", channel.length > 5 ? channel[5] : "ts"); channels.put(item);
            }
            root.put("categories", categories); root.put("channels", channels);
            try (java.io.FileWriter writer = new java.io.FileWriter(temp)) { writer.write(root.toString()); writer.flush(); }
            if (target.exists() && !target.delete()) return false;
            return temp.renameTo(target);
        } catch (Exception ignored) {
            if (temp.exists()) temp.delete();
            return false;
        }
    }

    private ProviderChannelData readProviderChannelCache() {
        java.io.File file = providerCacheFile(); if (!file.exists()) return null;
        try {
            StringBuilder json = new StringBuilder();
            try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(file))) { String line; while ((line = reader.readLine()) != null) json.append(line); }
            JSONObject root = new JSONObject(json.toString()); LinkedHashMap<String, String> categories = new LinkedHashMap<>();
            JSONArray categoryList = root.optJSONArray("categories");
            if (categoryList != null) for (int i = 0; i < categoryList.length(); i++) { JSONObject item = categoryList.optJSONObject(i); if (item != null) categories.put(item.optString("id"), item.optString("name")); }
            ArrayList<String[]> channels = new ArrayList<>(); JSONArray list = root.optJSONArray("channels");
            if (list != null) for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i); if (item == null) continue; String id = item.optString("id", ""); if (id.isEmpty()) continue;
                String ext = item.optString("extension", "ts"); String url = providerServer + "/live/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/" + id + "." + ext;
                channels.add(new String[]{item.optString("name", "Unnamed channel"), item.optString("category", ""), url, item.optString("logo", ""), id, ext});
            }
            return channels.isEmpty() ? null : new ProviderChannelData(channels, categories);
        } catch (Exception e) { return null; }
    }

    private boolean isSortDescending() {
        return getSharedPreferences("canadian_iptv", MODE_PRIVATE).getBoolean("sort_descending", false);
    }

    private int compareForSort(String first, String second) {
        int result = naturalChannelCompare(first, second);
        return isSortDescending() ? -result : result;
    }

    private TextView addSortControl(LinearLayout page, Runnable onChanged) {
        TextView sort = actionCard("", false);
        sort.setTextSize(12);
        sort.setGravity(Gravity.CENTER_VERTICAL);
        sort.setText("↕   SORT: " + (isSortDescending() ? "Z-A" : "A-Z"));
        LinearLayout.LayoutParams p = params(180, 40);
        p.topMargin = dp(10);
        page.addView(sort, p);
        sort.setOnClickListener(v -> {
            boolean descending = !isSortDescending();
            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                .putBoolean("sort_descending", descending).apply();
            sort.setText("↕   SORT: " + (descending ? "Z-A" : "A-Z"));
            onChanged.run();
        });
        return sort;
    }

    private void showProviderLiveTv() {
        playbackLog("NAV showProviderLiveTv called playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null));
        LinearLayout root = createRoot("LIVE TV");
        LinearLayout page = pageContent(root);
        addPageHeader(page, "YOUR PROVIDER", "Live TV", "Browse every channel from your provider by category. Channels are shown 50 at a time to keep the TV responsive.");

        TextView status = text("Loading your provider categories and channel list…", 14, MUTED, false);
        LinearLayout.LayoutParams sp = params(-1, -2);
        sp.topMargin = dp(14);
        page.addView(status, sp);

        android.widget.HorizontalScrollView categoryScroll = new android.widget.HorizontalScrollView(this);
        categoryScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout categoryBar = new LinearLayout(this);
        categoryBar.setOrientation(LinearLayout.HORIZONTAL);
        categoryScroll.addView(categoryBar);
        LinearLayout.LayoutParams catScrollParams = params(-1, 48);
        catScrollParams.topMargin = dp(12);
        page.addView(categoryScroll, catScrollParams);

        LinearLayout channelContainer = new LinearLayout(this);
        channelContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams channelParams = params(-1, -2);
        channelParams.topMargin = dp(4);
        page.addView(channelContainer, channelParams);

        LinearLayout pager = new LinearLayout(this);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pagerParams = params(-1, 48);
        pagerParams.topMargin = dp(14);
        page.addView(pager, pagerParams);
        TextView previous = actionCard("◀  PREVIOUS", false);
        TextView pageLabel = text("Page 1", 13, MUTED, true);
        pageLabel.setGravity(Gravity.CENTER);
        TextView next = actionCard("NEXT  ▶", true);
        pager.addView(previous, params(150, 42));
        pager.addView(pageLabel, new LinearLayout.LayoutParams(0, -2, 1));
        pager.addView(next, params(150, 42));
        previous.setEnabled(false);
        previous.setAlpha(0.45f);
        next.setEnabled(false);
        next.setAlpha(0.45f);

        setContentView(root);
        focusFirst(root);

        playlistExecutor.execute(() -> {
            ArrayList<String[]> channels = new ArrayList<>();
            java.util.LinkedHashMap<String, String> categories = new java.util.LinkedHashMap<>();
            String problem = null;
            try {
                ProviderChannelData data = loadProviderChannelData();
                categories.putAll(data.categories);
                for (String[] item : data.channels) {
                    String categoryId = item[1];
                    String categoryName = categories.containsKey(categoryId) ? categories.get(categoryId) : "Other / Uncategorised";
                    channels.add(new String[]{item[0], categoryName, item[2], item[3], categoryId, item[4]});
                }
            } catch (Exception e) { problem = safeError(e); }

            if (problem == null) channels.sort((a, b) -> naturalChannelCompare(a[0], b[0]));
            final String error = problem;
            runOnUiThread(() -> {
                if (page.getParent() == null) return;
                if (error != null) {
                    status.setText("Could not load channels: " + error);
                    return;
                }
                if (channels.isEmpty()) {
                    status.setText("Login worked, but the provider returned no live channels.");
                    return;
                }

                final String[] selectedCategory = new String[]{providerSelectedCategory};
                final int[] currentPage = new int[]{providerCurrentPage};
                final int pageSize = 50;
                java.util.LinkedHashMap<String, String> availableCategories = new java.util.LinkedHashMap<>();
                availableCategories.put("", "ALL CHANNELS");
                availableCategories.putAll(categories);
                if (categories.isEmpty()) availableCategories.put("uncategorised", "OTHER / UNCATEGORISED");

                // Sorting is expensive for large provider lists. Only re-sort when the
                // user changes A-Z / Z-A, not every time a category or page is selected.
                final boolean[] sortedDescending = {isSortDescending()};
                if (sortedDescending[0]) channels.sort((a, b) -> compareForSort(a[0], b[0]));
                Runnable render = new Runnable() {
                    @Override public void run() {
                        boolean descendingNow = isSortDescending();
                        if (sortedDescending[0] != descendingNow) {
                            channels.sort((a, b) -> compareForSort(a[0], b[0]));
                            sortedDescending[0] = descendingNow;
                        }
                        ArrayList<String[]> filtered = new ArrayList<>();
                        for (String[] channel : channels) {
                            if (selectedCategory[0].isEmpty() || selectedCategory[0].equals(channel[4])) filtered.add(channel);
                        }
                        int totalPages = Math.max(1, (filtered.size() + pageSize - 1) / pageSize);
                        currentPage[0] = Math.max(0, Math.min(currentPage[0], totalPages - 1));
                        int from = currentPage[0] * pageSize;
                        int to = Math.min(from + pageSize, filtered.size());
                        channelContainer.removeAllViews();
                        for (int i = from; i < to; i++) {
                            String[] channel = filtered.get(i);
                            // Diagnostic: skip channel-logo HTTP requests on category rebuilds to isolate the freeze/crash.
                            TextView playButton = addMediaRowReturningPlay(channelContainer, channel[0], channel[1], channel[2], "", channel[5], false);
                            if (channel[0].equals(lastPlayedChannelName)) playButton.requestFocus();
                        }
                        status.setText(filtered.size() + " channels • " + categories.size() + " provider categories • 50 channels per page");
                        pageLabel.setText("Page " + (currentPage[0] + 1) + " of " + totalPages);
                        previous.setEnabled(currentPage[0] > 0);
                        previous.setAlpha(currentPage[0] > 0 ? 1f : 0.45f);
                        next.setEnabled(currentPage[0] < totalPages - 1);
                        next.setAlpha(currentPage[0] < totalPages - 1 ? 1f : 0.45f);
                    }
                };

                addSortControl(page, render);
                categoryBar.removeAllViews();
                final ArrayList<String> categoryIds = new ArrayList<>(availableCategories.keySet());
                final ArrayList<TextView> categoryChips = new ArrayList<>();
                for (java.util.Map.Entry<String, String> entry : availableCategories.entrySet()) {
                    String categoryId = entry.getKey();
                    TextView chip = actionCard(entry.getValue(), categoryId.equals(selectedCategory[0]));
                    chip.setTextSize(12);
                    LinearLayout.LayoutParams chipParams = params(-2, 40);
                    chipParams.rightMargin = dp(8);
                    categoryBar.addView(chip, chipParams);
                    categoryChips.add(chip);
                    chip.setOnClickListener(v -> {
                        selectedCategory[0] = categoryId;
                        providerSelectedCategory = categoryId;
                        currentPage[0] = 0;
                        providerCurrentPage = 0;
                        for (int j = 0; j < categoryChips.size(); j++) {
                            categoryChips.get(j).setBackground(round(
                                categoryId.equals(categoryIds.get(j)) ? RED : PANEL_LIGHT, 10));
                        }
                        render.run();
                    });
                }
                previous.setOnClickListener(v -> { currentPage[0]--; providerCurrentPage = currentPage[0]; render.run(); });
                next.setOnClickListener(v -> { currentPage[0]++; providerCurrentPage = currentPage[0]; render.run(); });
                render.run();
            });
        });
    }

    private String pathPart(String value) {
        try { return URLEncoder.encode(value, "UTF-8").replace("+", "%20"); }
        catch (Exception e) { return value; }
    }

    private void showHome() {
        boolean providerConnected = !providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty();
        LinearLayout root = createRoot("HOME");
        LinearLayout page = pageContent(root);
        addPageHeader(page, "HOME", "Welcome to Canadian IPTV",
            providerConnected ? "Your IPTV provider and free Canadian channels are ready." : "Free Canadian channels, plus movies and series.");
        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sp = params(-1, 92);
        sp.topMargin = dp(18);
        page.addView(stats, sp);
        addStat(stats, "PLAYLISTS", providerConnected ? "2" : "1",
            providerConnected ? "Provider + free Canadian" : "Free Canadian playlist");
        addStat(stats, "CHANNELS", providerConnected ? "IPTV" : "CAN",
            providerConnected ? "Provider catalogue" : "Canadian channels");
        addStat(stats, "CONNECTION", providerConnected ? "CONNECTED" : "DEMO",
            providerConnected ? "Provider account saved" : "No provider login");

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(22), dp(16), dp(22), dp(16));
        hero.setBackground(round(PANEL, 18));
        LinearLayout.LayoutParams hp = params(-1, -2);
        hp.topMargin = dp(16);
        page.addView(hero, hp);
        TextView eyebrow = text(providerConnected ? "YOUR IPTV PROVIDER" : "FREE CANADIAN TV", 11, RED, true);
        eyebrow.setLetterSpacing(0.14f);
        hero.addView(eyebrow);
        TextView title = text(providerConnected ? "Your provider channels" : "Your Canadian channels", 24, WHITE, true);
        LinearLayout.LayoutParams tp = params(-1, -2);
        tp.topMargin = dp(6);
        hero.addView(title, tp);
        TextView body = text(providerConnected
            ? "Your provider login is saved on this TV. Open Live TV, Movies, Series or the TV Guide to browse your subscription."
            : "Browse free Canadian streams from a community-maintained playlist. Demo streams remain available for playback testing.", 14, MUTED, false);
        LinearLayout.LayoutParams bp = params(-1, -2);
        bp.topMargin = dp(5);
        hero.addView(body, bp);
        TextView live = actionCard(providerConnected ? "▶   OPEN PROVIDER LIVE TV" : "▶   OPEN CANADIAN LIVE TV", true);
        LinearLayout.LayoutParams lp = params(280, 44);
        lp.topMargin = dp(12);
        hero.addView(live, lp);
        live.setOnClickListener(v -> { if (providerConnected) showProviderLiveTv(); else showLiveTv(); });
        TextView provider = actionCard(providerConnected ? "▣   MANAGE PROVIDER LOGIN" : "▣   CONNECT YOUR IPTV PROVIDER", true);
        LinearLayout.LayoutParams providerParams = params(300, 44);
        providerParams.topMargin = dp(14);
        page.addView(provider, providerParams);
        provider.setOnClickListener(v -> showProviderLogin());
        if (providerConnected) {
            TextView free = actionCard("▶   OPEN FREE CANADIAN TV", false);
            LinearLayout.LayoutParams freeParams = params(280, 42);
            freeParams.topMargin = dp(8);
            page.addView(free, freeParams);
            free.setOnClickListener(v -> showLiveTv());
        }
        TextView note = text(providerConnected
            ? "Two sources available: your provider account and the free Canadian playlist."
            : "Free streams can change, go offline or be restricted by location.", 12, MUTED, false);
        LinearLayout.LayoutParams np = params(-1, -2);
        np.topMargin = dp(12);
        page.addView(note, np);
        setContentView(root);
        focusFirst(root);
    }

    private LinearLayout createRoot(String selected) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG);
        activeRoot = root;
        navigationRailHidden = false;
        LinearLayout rail = new LinearLayout(this);
        navigationRail = rail;
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(dp(16), dp(14), dp(16), dp(20));
        rail.setBackgroundColor(Color.rgb(18, 22, 29));
        root.addView(rail, new LinearLayout.LayoutParams(dp(205), -1));
        TextView brand = text("CANADIAN\nIPTV", 23, WHITE, true);
        brand.setLetterSpacing(0.06f);
        rail.addView(brand);
        TextView edition = text("YOUR TV. YOUR WAY.", 10, MUTED, true);
        LinearLayout.LayoutParams ep = params(-2, -2);
        ep.topMargin = dp(8);
        rail.addView(edition, ep);
        View divider = new View(this);
        divider.setBackgroundColor(PANEL_LIGHT);
        LinearLayout.LayoutParams divp = params(-1, 1);
        divp.topMargin = dp(18);
        divp.bottomMargin = dp(14);
        rail.addView(divider, divp);
        addRailItem(rail, "⌂   HOME", selected.equals("HOME"), this::showHome);
        addRailItem(rail, "▣   PROVIDER LOGIN", selected.equals("PROVIDER"), this::showProviderLogin);
        addRailItem(rail, "▣   LIVE TV", selected.equals("LIVE TV"), this::openLiveTvTab);
        addRailItem(rail, "▦   TV GUIDE", selected.equals("GUIDE"), this::showTvGuide);
        addRailItem(rail, "▤   MOVIES", selected.equals("MOVIES"), this::showMovies);
        addRailItem(rail, "▥   SERIES", selected.equals("SERIES"), this::showSeries);
        addRailItem(rail, "★   FAVOURITES", selected.equals("FAVOURITES"), this::showFavourites);
        addRailItem(rail, "⚙   SETTINGS", selected.equals("SETTINGS"), this::showSettings);
        View spacer = new View(this);
        rail.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1));
        addRailItem(rail, "⏻   EXIT APP", false, this::confirmExitApp);
        LinearLayout.LayoutParams footerParams = params(-1, -2);
        footerParams.topMargin = dp(12);
        rail.addView(text("FREE TV  •  0.3 PREVIEW", 9, MUTED, true), footerParams);
        return root;
    }

    private LinearLayout pageContent(LinearLayout root) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(28), dp(16), dp(28), dp(16));
        scroll.addView(page);
        return page;
    }

    private void addPageHeader(LinearLayout page, String section, String heading, String subtitle) {
        TextView top = text(section, 13, MUTED, true);
        top.setLetterSpacing(0.16f);
        page.addView(top);
        TextView title = text(heading, 26, WHITE, true);
        LinearLayout.LayoutParams tp = params(-1, -2);
        tp.topMargin = dp(8);
        page.addView(title, tp);
        TextView sub = text(subtitle, 15, MUTED, false);
        LinearLayout.LayoutParams sp = params(-1, -2);
        sp.topMargin = dp(5);
        page.addView(sub, sp);
    }

    private void showLiveTv() {
        LinearLayout root = createRoot("LIVE TV");
        LinearLayout page = pageContent(root);
        addPageHeader(page, "LIVE TV", "Free Canadian channels", "Official free streams listed by the Free-TV project. Some channels may be geo-blocked or temporarily offline.");
        TextView status = text("Loading Canadian channel list…", 14, MUTED, false);
        LinearLayout.LayoutParams statusParams = params(-1, -2);
        statusParams.topMargin = dp(16);
        page.addView(status, statusParams);
        TextView reload = actionCard("↻  RELOAD CHANNELS", true);
        LinearLayout.LayoutParams reloadParams = params(220, 42);
        reloadParams.topMargin = dp(10);
        page.addView(reload, reloadParams);
        reload.setOnClickListener(v -> loadCanadianChannels(page, status));
        TextView demo = actionCard("▶  OPEN DEMO STREAMS", false);
        LinearLayout.LayoutParams demoParams = params(220, 42);
        demoParams.topMargin = dp(8);
        page.addView(demo, demoParams);
        demo.setOnClickListener(v -> showDemoLiveTv());
        setContentView(root);
        focusFirst(root);
        loadCanadianChannels(page, status);
    }

    private void showDemoLiveTv() {
        showCatalog("LIVE TV", "Demo channels", "Public playback samples used as a fallback. These are not broadcast TV channels.",
            new String[][] {
                {"Big Buck Bunny • Test Channel", "HLS playback sample • On demand", BBB},
                {"Unified Streaming • Live Test", "Live test signal • Availability may vary", LIVE_TEST}
            });
    }

    private void loadCanadianChannels(LinearLayout page, TextView status) {
        status.setText("Loading Canadian channel list…");
        playlistExecutor.execute(() -> {
            ArrayList<String[]> channels = new ArrayList<>();
            String error = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(CANADA_PLAYLIST).openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(20000);
                connection.setRequestProperty("User-Agent", "CanadianIPTV/0.3 AndroidTV");
                connection.setInstanceFollowRedirects(true);
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), "UTF-8"))) {
                    String line;
                    String name = null;
                    String group = "";
                    String logo = "";
                    while ((line = reader.readLine()) != null) {
                        line = line.trim();
                        if (line.startsWith("#EXTINF")) {
                            int comma = line.lastIndexOf(',');
                            name = comma >= 0 ? line.substring(comma + 1).trim() : "Unnamed channel";
                            group = m3uAttribute(line, "group-title");
                            logo = m3uAttribute(line, "tvg-logo");
                        } else if (!line.isEmpty() && !line.startsWith("#") && name != null) {
                            if ("canada".equalsIgnoreCase(group.trim())) {
                                String detail = "Canada";
                                if (!logo.isEmpty()) detail += " • Logo available";
                                channels.add(new String[]{name, detail, line, logo});
                            }
                            name = null;
                            group = "";
                            logo = "";
                        }
                    }
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? "Network error" : e.getMessage();
            } finally {
                if (connection != null) connection.disconnect();
            }
            final String problem = error;
            runOnUiThread(() -> {
                if (page.getParent() == null) return;
                int first = page.indexOfChild(status);
                while (page.getChildCount() > first + 3) page.removeViewAt(first + 3);
                if (problem != null) {
                    status.setText("Could not load playlist: " + problem + ". Check the TV's internet connection and try reload.");
                    return;
                }
                status.setText(channels.size() + " Canadian channels found • Select a channel to play");
                LinearLayout rows = new LinearLayout(this);
                rows.setOrientation(LinearLayout.VERTICAL);
                page.addView(rows, params(-1, -2));
                Runnable render = () -> {
                    channels.sort((a, b) -> compareForSort(a[0], b[0]));
                    rows.removeAllViews();
                    for (String[] channel : channels) addMediaRow(rows, channel[0], channel[1], channel[2], channel.length > 3 ? channel[3] : "");
                };
                addSortControl(page, render);
                render.run();
                if (channels.isEmpty()) status.setText("The playlist loaded, but no entries were tagged Canada.");
            });
        });
    }

    private String m3uAttribute(String line, String key) {
        String marker = key + "=\"";
        int start = line.indexOf(marker);
        if (start < 0) return "";
        start += marker.length();
        int end = line.indexOf('"', start);
        return end < 0 ? "" : line.substring(start, end);
    }

    private void showTvGuide() {
        LinearLayout root = createRoot("GUIDE");
        LinearLayout page = pageContent(root);
        addPageHeader(page, "TV GUIDE", "What's on now and next",
            "Filter the guide by your provider's channel categories.");
        TextView status = text("Loading channel guide…", 14, MUTED, false);
        LinearLayout.LayoutParams statusParams = params(-1, -2);
        statusParams.topMargin = dp(10);
        page.addView(status, statusParams);
        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filters = new LinearLayout(this);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        filterScroll.addView(filters);
        LinearLayout.LayoutParams filterParams = params(-1, 48);
        filterParams.topMargin = dp(10);
        page.addView(filterScroll, filterParams);
        LinearLayout headings = new LinearLayout(this);
        headings.setOrientation(LinearLayout.HORIZONTAL);
        headings.setPadding(dp(12), dp(10), dp(12), dp(10));
        headings.addView(text("CHANNEL", 11, MUTED, true), new LinearLayout.LayoutParams(dp(190), -2));
        headings.addView(text("NOW PLAYING", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
        headings.addView(text("UP NEXT", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(headings, params(-1, -2));
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        page.addView(rows, params(-1, -2));
        LinearLayout pager = new LinearLayout(this);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pagerParams = params(-1, 48);
        pagerParams.topMargin = dp(12);
        page.addView(pager, pagerParams);
        TextView previous = actionCard("◀  PREVIOUS", false);
        TextView pageLabel = text("Page 1", 13, MUTED, true);
        pageLabel.setGravity(Gravity.CENTER);
        TextView next = actionCard("NEXT  ▶", true);
        pager.addView(previous, params(150, 42));
        pager.addView(pageLabel, new LinearLayout.LayoutParams(0, -2, 1));
        pager.addView(next, params(150, 42));
        setContentView(root);
        playlistExecutor.execute(() -> {
            ArrayList<String[]> allChannels = new ArrayList<>();
            LinkedHashMap<String, String> categoryNames = new LinkedHashMap<>();
            String problem = null;
            try {
                ProviderChannelData data = loadProviderChannelData();
                categoryNames.putAll(data.categories);
                for (String[] item : data.channels) {
                    String categoryId = item[1];
                    allChannels.add(new String[]{item[0], item[4], item[2], item[3], categoryId});
                    if (!categoryId.isEmpty() && !categoryNames.containsKey(categoryId)) categoryNames.put(categoryId, "Other");
                }
            } catch (Exception e) { problem = safeError(e); }
            if (problem == null) allChannels.sort((a, b) -> compareForSort(a[0], b[0]));
            final String error = problem;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                status.setText(error == null ? allChannels.size() + " channels in your provider guide" : "Could not load guide: " + error);
                if (error != null || allChannels.isEmpty()) return;
                final int pageSize = 25;
                final String[] selectedCategory = {""};
                final int[] currentPage = {0};
                Runnable render = new Runnable() {
                    @Override public void run() {
                        ArrayList<String[]> filtered = new ArrayList<>();
                        for (String[] channel : allChannels) {
                            if (selectedCategory[0].isEmpty() || selectedCategory[0].equals(channel[4])) filtered.add(channel);
                        }
                        rows.removeAllViews();
                        int totalPages = Math.max(1, (filtered.size() + pageSize - 1) / pageSize);
                        currentPage[0] = Math.max(0, Math.min(currentPage[0], totalPages - 1));
                        int from = currentPage[0] * pageSize;
                        int to = Math.min(filtered.size(), from + pageSize);
                        for (int i = from; i < to; i++) {
                            String[] channel = filtered.get(i);
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(dp(12), dp(9), dp(10), dp(9));
                            row.setBackground(round(PANEL, 9));
                            row.setFocusable(true);
                            row.setClickable(true);
                            row.setOnFocusChangeListener((view, hasFocus) ->
                                view.setBackground(round(hasFocus ? RED : PANEL, 9)));
                            row.setOnClickListener(v -> playDemo(channel[0], channel[2]));
                            LinearLayout.LayoutParams rowParams = params(-1, 76);
                            rowParams.topMargin = dp(5);
                            rows.addView(row, rowParams);
                            LinearLayout channelInfo = new LinearLayout(MainActivity.this);
                            channelInfo.setOrientation(LinearLayout.HORIZONTAL);
                            channelInfo.setGravity(Gravity.CENTER_VERTICAL);
                            row.addView(channelInfo, new LinearLayout.LayoutParams(dp(205), -2));
                            TextView logo = text(channelInitials(channel[0]), 12, WHITE, true);
                            logo.setGravity(Gravity.CENTER);
                            logo.setBackground(round(PANEL_LIGHT, 7));
                            channelInfo.addView(logo, params(42, 42));
                            String logoUrl = channel[3];
                            if (logoUrl != null && !logoUrl.trim().isEmpty()) {
                                logo.setTag(logoUrl);
                                imageExecutor.execute(() -> {
                                    try {
                                        HttpURLConnection conn = (HttpURLConnection) new URL(logoUrl).openConnection();
                                        conn.setConnectTimeout(5000);
                                        conn.setReadTimeout(7000);
                                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 CanadianIPTV/0.4");
                                        Bitmap bitmap;
                                        try (java.io.InputStream stream = conn.getInputStream()) {
                                            bitmap = BitmapFactory.decodeStream(stream);
                                        } finally { conn.disconnect(); }
                                        if (bitmap != null) runOnUiThread(() -> {
                                            if (logoUrl.equals(logo.getTag())) {
                                                logo.setText("");
                                                logo.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(), bitmap));
                                            }
                                        });
                                    } catch (Exception ignored) { }
                                });
                            }
                            LinearLayout channelText = new LinearLayout(MainActivity.this);
                            channelText.setOrientation(LinearLayout.VERTICAL);
                            LinearLayout.LayoutParams channelTextParams = new LinearLayout.LayoutParams(0, -2, 1);
                            channelTextParams.leftMargin = dp(8);
                            channelInfo.addView(channelText, channelTextParams);
                            TextView channelName = text(channel[0], 12, WHITE, true);
                            channelName.setMaxLines(2);
                            channelText.addView(channelName);

                            TextView now = text("Loading…", 12, MUTED, false);
                            TextView upcoming = text("Loading…", 12, MUTED, false);
                            row.addView(now, new LinearLayout.LayoutParams(0, -2, 1));
                            row.addView(upcoming, new LinearLayout.LayoutParams(0, -2, 1));
                            loadGuidePair(now, upcoming, channel[1]);
                        }
                        status.setText(filtered.size() + " channels • " + allChannels.size() + " total");
                        pageLabel.setText("Page " + (currentPage[0] + 1) + " of " + totalPages);
                        previous.setEnabled(currentPage[0] > 0);
                        previous.setAlpha(currentPage[0] > 0 ? 1f : 0.45f);
                        next.setEnabled(currentPage[0] < totalPages - 1);
                        next.setAlpha(currentPage[0] < totalPages - 1 ? 1f : 0.45f);
                    }
                };
                TextView all = actionCard("ALL CHANNELS", true);
                all.setTextSize(11);
                filters.addView(all, params(-2, 38));
                all.setOnClickListener(v -> {
                    selectedCategory[0] = "";
                    currentPage[0] = 0;
                    for (int j = 0; j < filters.getChildCount(); j++) filters.getChildAt(j).setBackground(round(j == 0 ? RED : PANEL_LIGHT, 9));
                    render.run();
                });
                for (java.util.Map.Entry<String, String> entry : categoryNames.entrySet()) {
                    String categoryId = entry.getKey();
                    TextView chip = actionCard(entry.getValue(), false);
                    chip.setTextSize(11);
                    LinearLayout.LayoutParams chipParams = params(-2, 38);
                    chipParams.leftMargin = dp(7);
                    filters.addView(chip, chipParams);
                    chip.setOnClickListener(v -> {
                        selectedCategory[0] = categoryId;
                        currentPage[0] = 0;
                        for (int j = 0; j < filters.getChildCount(); j++) filters.getChildAt(j).setBackground(round(filters.getChildAt(j) == chip ? RED : PANEL_LIGHT, 9));
                        render.run();
                    });
                }
                addSortControl(page, () -> {
                    currentPage[0] = 0;
                    playlistExecutor.execute(() -> {
                        allChannels.sort((a, b) -> compareForSort(a[0], b[0]));
                        runOnUiThread(render::run);
                    });
                });
                previous.setOnClickListener(v -> { currentPage[0]--; render.run(); });
                next.setOnClickListener(v -> { currentPage[0]++; render.run(); });
                render.run();
            });
        });
    }

    private void loadGuidePair(TextView nowView, TextView nextView, String streamId) {
        epgExecutor.execute(() -> {
            String nowText = "No programme data";
            String nextText = "No upcoming data";
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                String address = providerServer + "/player_api.php" + credentials
                    + "&action=get_short_epg&stream_id=" + enc(streamId) + "&limit=2";
                JSONObject response = new JSONObject(httpGet(address));
                JSONArray programmes = response.optJSONArray("epg_list");
                if (programmes == null) programmes = response.optJSONArray("epg");
                if (programmes == null) programmes = response.optJSONArray("epg_listings");
                if (programmes != null && programmes.length() > 0) {
                    JSONObject current = programmes.optJSONObject(0);
                    JSONObject next = programmes.length() > 1 ? programmes.optJSONObject(1) : null;
                    if (current != null) nowText = decodeEpgText(current.optString("title", "Programme unavailable"))
                        + "\n" + epgTime(current, "start", "start_timestamp") + " - " + epgTime(current, "end", "stop_timestamp");
                    if (next != null) nextText = decodeEpgText(next.optString("title", "Programme unavailable"))
                        + "\n" + epgTime(next, "start", "start_timestamp") + " - " + epgTime(next, "end", "stop_timestamp");
                }
            } catch (Exception ignored) { }
            final String nowResult = nowText;
            final String nextResult = nextText;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                nowView.setText(nowResult);
                nextView.setText(nextResult);
            });
        });
    }

    private void showMovies() {
        loadProviderCatalog(false);
    }

    private void showSeries() {
        loadProviderCatalog(true);
    }

    private java.io.File mediaCatalogCacheFile(boolean series) {
        String type = series ? "series" : "movies";
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest((providerServer + "|" + providerUser + "|" + type).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(); for (byte b : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", b));
            return new java.io.File(getFilesDir(), type + "_catalog_" + key + ".json");
        } catch (Exception e) { return new java.io.File(getFilesDir(), type + "_catalog.json"); }
    }

    private boolean writeMediaCatalogCache(ArrayList<String[]> items, boolean series) {
        java.io.File target = mediaCatalogCacheFile(series);
        java.io.File temp = new java.io.File(target.getParentFile(), target.getName() + ".tmp");
        try {
            JSONArray list = new JSONArray();
            for (String[] item : items) {
                JSONObject row = new JSONObject(); row.put("name", item[0]); row.put("category", item[1]);
                row.put("logo", item[3]); row.put("extension", item[4]);
                row.put("id", item.length > 5 ? item[5] : (series ? item[2] : "")); list.put(row);
            }
            try (java.io.FileWriter writer = new java.io.FileWriter(temp)) { writer.write(list.toString()); writer.flush(); }
            if (target.exists() && !target.delete()) return false;
            return temp.renameTo(target);
        } catch (Exception ignored) {
            if (temp.exists()) temp.delete();
            return false;
        }
    }

    private boolean readMediaCatalogCache(ArrayList<String[]> items, boolean series) {
        java.io.File file = mediaCatalogCacheFile(series); if (!file.exists()) return false;
        try {
            StringBuilder json = new StringBuilder();
            try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(file))) { String line; while ((line = reader.readLine()) != null) json.append(line); }
            JSONArray list = new JSONArray(json.toString());
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i); if (row == null) continue;
                String id = row.optString("id", ""); if (id.isEmpty()) continue;
                String ext = row.optString("extension", "mp4");
                String url = series ? id : providerServer + "/movie/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/" + id + "." + ext;
                items.add(new String[]{row.optString("name", "Untitled"), row.optString("category", ""), url, row.optString("logo", ""), ext, id});
            }
            return !items.isEmpty();
        } catch (Exception e) { items.clear(); return false; }
    }
    private void loadProviderCatalog(boolean series) {
        String section = series ? "SERIES" : "MOVIES";
        LinearLayout root = createRoot(section);
        LinearLayout page = pageContent(root);
        TextView status = text("Loading provider catalogue…", 15, MUTED, false);
        LinearLayout.LayoutParams sp = params(-1, -2);
        sp.topMargin = dp(18);
        page.addView(status, sp);
        setContentView(root);
        playlistExecutor.execute(() -> {
            ArrayList<String[]> items = new ArrayList<>();
            String problem = null;
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                String action = series ? "get_series" : "get_vod_streams";
                long savedAt = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getLong(series ? "series_catalog_saved_at" : "movies_catalog_saved_at", 0L);
                boolean hasSavedCache = readMediaCatalogCache(items, series);
                // Use the saved catalogue immediately on every launch. A zero timestamp means
                // the user explicitly requested a manual refresh in Settings.
                boolean loadedFromCache = hasSavedCache && savedAt > 0L;
                if (!loadedFromCache) {
                JSONArray list = new JSONArray(httpGet(providerServer + "/player_api.php" + credentials + "&action=" + action));
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) continue;
                    String id = item.optString(series ? "series_id" : "stream_id", "");
                    if (id.isEmpty()) continue;
                    String name = item.optString("name", series ? "Unnamed series" : "Unnamed movie");
                    String category = item.optString("category_id", "");
                    String logo = item.optString(series ? "cover" : "stream_icon", "");
                    String ext = item.optString("container_extension", "mp4");
                    if (ext.isEmpty() || "null".equalsIgnoreCase(ext)) ext = "mp4";
                    String url = series ? id : providerServer + "/movie/" + pathPart(providerUser) + "/"
                        + pathPart(providerPass) + "/" + id + "." + ext;
                    items.add(new String[]{name, category, url, logo, ext, id});
                }
                if (writeMediaCatalogCache(items, series)) {
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putLong(series ? "series_catalog_saved_at" : "movies_catalog_saved_at", System.currentTimeMillis()).apply();
                }
                }
            } catch (Exception e) {
                problem = safeError(e);
            }
            final String error = problem;
            runOnUiThread(() -> {
                if (isFinishing() || page.getParent() == null) return;
                page.removeView(status);
                if (error != null) {
                    status.setText("Could not load " + section.toLowerCase() + ": " + error);
                    page.addView(status, sp);
                    return;
                }
                if (items.isEmpty()) {
                    status.setText("Your provider returned no " + section.toLowerCase() + ".");
                    page.addView(status, sp);
                    return;
                }
                addPageHeader(page, section, series ? "Your series library" : "Your movie library",
                    items.size() + " titles loaded from your provider.");
                final int pageSize = 50;
                final int[] current = {0};
                LinearLayout rows = new LinearLayout(this);
                rows.setOrientation(LinearLayout.VERTICAL);
                page.addView(rows, params(-1, -2));
                LinearLayout pager = new LinearLayout(this);
                pager.setGravity(Gravity.CENTER_VERTICAL);
                pager.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams pp = params(-1, 48);
                pp.topMargin = dp(14);
                page.addView(pager, pp);
                TextView previous = actionCard("◀  PREVIOUS", false);
                TextView label = text("", 13, MUTED, true);
                label.setGravity(Gravity.CENTER);
                TextView next = actionCard("NEXT  ▶", true);
                pager.addView(previous, params(150, 42));
                pager.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                pager.addView(next, params(150, 42));
                Runnable render = new Runnable() {
                    @Override public void run() {
                        items.sort((a, b) -> compareForSort(a[0], b[0]));
                        rows.removeAllViews();
                        int totalPages = Math.max(1, (items.size() + pageSize - 1) / pageSize);
                        current[0] = Math.max(0, Math.min(current[0], totalPages - 1));
                        int from = current[0] * pageSize;
                        int to = Math.min(items.size(), from + pageSize);
                        for (int i = from; i < to; i++) {
                            String[] item = items.get(i);
                            String category = item[1].isEmpty() ? "Provider catalogue" : "Category ID: " + item[1];
                            if (series) {
                                TextView open = addMediaRowReturningPlay(rows, item[0], category, "", item[3]);
                                open.setText("EPISODES");
                                open.setOnClickListener(v -> loadSeriesEpisodes(item[0], item[2]));
                            } else {
                                addMediaRow(rows, item[0], category, item[2], item[3]);
                            }
                        }
                        label.setText("Page " + (current[0] + 1) + " of " + totalPages);
                        previous.setEnabled(current[0] > 0);
                        previous.setAlpha(current[0] > 0 ? 1f : 0.45f);
                        next.setEnabled(current[0] < totalPages - 1);
                        next.setAlpha(current[0] < totalPages - 1 ? 1f : 0.45f);
                    }
                };
                addSortControl(page, () -> { current[0] = 0; render.run(); });
                previous.setOnClickListener(v -> { current[0]--; render.run(); });
                next.setOnClickListener(v -> { current[0]++; render.run(); });
                render.run();
            });
        });
    }

    private void loadSeriesEpisodes(String seriesName, String seriesId) {
        AlertDialog loading = new AlertDialog.Builder(this)
            .setTitle("Series")
            .setMessage("Loading seasons and episodes for " + seriesName + "…")
            .setCancelable(false)
            .create();
        loading.show();
        playlistExecutor.execute(() -> {
            ArrayList<String> labels = new ArrayList<>();
            ArrayList<String> urls = new ArrayList<>();
            String problem = null;
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                JSONObject response = new JSONObject(httpGet(providerServer + "/player_api.php" + credentials
                    + "&action=get_series_info&series_id=" + enc(seriesId)));
                JSONObject episodes = response.optJSONObject("episodes");
                if (episodes != null) {
                    JSONArray seasons = response.optJSONArray("seasons");
                    if (seasons != null) {
                        for (int s = 0; s < seasons.length(); s++) {
                            JSONObject season = seasons.optJSONObject(s);
                            if (season == null) continue;
                            String seasonNumber = season.optString("season_number", season.optString("name", String.valueOf(s + 1)));
                            JSONArray list = episodes.optJSONArray(seasonNumber);
                            if (list == null) continue;
                            for (int e = 0; e < list.length(); e++) {
                                JSONObject episode = list.optJSONObject(e);
                                if (episode == null) continue;
                                String id = episode.optString("id", "");
                                if (id.isEmpty()) continue;
                                String title = episode.optString("title", episode.optString("name", "Episode " + (e + 1)));
                                String ext = episode.optString("container_extension", "mp4");
                                if (ext.isEmpty() || "null".equalsIgnoreCase(ext)) ext = "mp4";
                                labels.add("Season " + seasonNumber + " • " + title);
                                urls.add(providerServer + "/series/" + pathPart(providerUser) + "/"
                                    + pathPart(providerPass) + "/" + id + "." + ext);
                            }
                        }
                    } else {
                        java.util.Iterator<String> keys = episodes.keys();
                        while (keys.hasNext()) {
                            String seasonNumber = keys.next();
                            JSONArray list = episodes.optJSONArray(seasonNumber);
                            if (list == null) continue;
                            for (int e = 0; e < list.length(); e++) {
                                JSONObject episode = list.optJSONObject(e);
                                if (episode == null) continue;
                                String id = episode.optString("id", "");
                                if (id.isEmpty()) continue;
                                String ext = episode.optString("container_extension", "mp4");
                                labels.add("Season " + seasonNumber + " • " + episode.optString("title", "Episode " + (e + 1)));
                                urls.add(providerServer + "/series/" + pathPart(providerUser) + "/"
                                    + pathPart(providerPass) + "/" + id + "." + ext);
                            }
                        }
                    }
                }
                if (urls.isEmpty()) problem = "Your provider returned no playable episodes for this series.";
            } catch (Exception e) {
                problem = safeError(e);
            }
            final String error = problem;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                loading.dismiss();
                if (error != null) {
                    showInfo(seriesName, error);
                    return;
                }
                String[] choices = labels.toArray(new String[0]);
                new AlertDialog.Builder(this).setTitle(seriesName).setItems(choices, (dialog, which) ->
                    playDemo(labels.get(which), urls.get(which)))
                    .setNegativeButton("CLOSE", null).show();
            });
        });
    }

    private void showFavourites() {
        java.util.ArrayList<String[]> items = new java.util.ArrayList<>();
        for (String name : favourites) {
            String url = favouriteUrls.get(name);
            if (url != null && !url.isEmpty()) items.add(new String[]{name, "Saved favourite", url});
        }
        showCatalog("FAVOURITES", "Your favourites",
            items.isEmpty() ? "Nothing saved yet. Use the star beside a channel or title to save it." : "Your saved channels and videos.",
            items.toArray(new String[0][]));
    }

    private void showCatalog(String section, String heading, String subtitle, String[][] items) {
        LinearLayout root = createRoot(section);
        LinearLayout page = pageContent(root);
        addPageHeader(page, section, heading, subtitle);
        if (!"FAVOURITES".equals(section)) {
            TextView badge = text("DEMO CONTENT", 11, RED, true);
            badge.setLetterSpacing(0.12f);
            LinearLayout.LayoutParams badgeParams = params(-1, -2);
            badgeParams.topMargin = dp(16);
            page.addView(badge, badgeParams);
        }
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        page.addView(rows, params(-1, -2));
        Runnable render = () -> {
            java.util.Arrays.sort(items, (a, b) -> compareForSort(a[0], b[0]));
            rows.removeAllViews();
            if (items.length == 0) {
                TextView empty = text("No favourites yet.", 18, MUTED, true);
                LinearLayout.LayoutParams ep = params(-1, -2);
                ep.topMargin = dp(18);
                rows.addView(empty, ep);
            }
            for (String[] item : items) addMediaRow(rows, item[0], item[1], item[2]);
        };
        addSortControl(page, render);
        render.run();
        setContentView(root);
        focusFirst(root);
    }

    private void addMediaRow(LinearLayout page, String name, String detail, String url) {
        addMediaRow(page, name, detail, url, "");
    }

    private void addMediaRow(LinearLayout page, String name, String detail, String url, String logoUrl) {
        addMediaRowReturningPlay(page, name, detail, url, logoUrl);
    }

    private TextView addMediaRowReturningPlay(LinearLayout page, String name, String detail, String url, String logoUrl) {
        return addMediaRowReturningPlay(page, name, detail, url, logoUrl, "");
    }

    private TextView addMediaRowReturningPlay(LinearLayout page, String name, String detail, String url, String logoUrl, String epgStreamId) {
        return addMediaRowReturningPlay(page, name, detail, url, logoUrl, epgStreamId, true);
    }

    private TextView addMediaRowReturningPlay(LinearLayout page, String name, String detail, String url, String logoUrl, String epgStreamId, boolean loadEpgPreview) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(12), dp(10));
        row.setBackground(round(PANEL, 12));
        LinearLayout.LayoutParams rp = params(-1, (epgStreamId != null && !epgStreamId.isEmpty()) ? 100 : 76);
        rp.topMargin = dp(10);
        page.addView(row, rp);

        TextView logoFallback = text(channelInitials(name), 17, WHITE, true);
        logoFallback.setGravity(Gravity.CENTER);
        logoFallback.setBackground(round(PANEL_LIGHT, 8));
        LinearLayout.LayoutParams logoParams = params(54, 54);
        logoParams.rightMargin = dp(14);
        row.addView(logoFallback, logoParams);

        if (logoUrl != null && !logoUrl.trim().isEmpty()) {
            logoFallback.setTag(logoUrl);
            imageExecutor.execute(() -> {
                try {
                    HttpURLConnection conn = (HttpURLConnection) new URL(logoUrl).openConnection();
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(12000);
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 CanadianIPTV/0.4");
                    android.graphics.Bitmap bitmap;
                    try (java.io.InputStream stream = conn.getInputStream()) {
                        bitmap = BitmapFactory.decodeStream(stream);
                    } finally { conn.disconnect(); }
                    if (bitmap != null) runOnUiThread(() -> {
                        if (logoUrl.equals(logoFallback.getTag())) {
                            logoFallback.setText("");
                            logoFallback.setBackgroundColor(Color.TRANSPARENT);
                            logoFallback.setCompoundDrawables(null, null, null, null);
                            logoFallback.setBackground(round(PANEL_LIGHT, 8));
                            logoFallback.setText("");
                            logoFallback.setCompoundDrawablePadding(0);
                            logoFallback.setPadding(0, 0, 0, 0);
                            logoFallback.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(), bitmap));
                        }
                    });
                } catch (Exception ignored) { }
            });
        }

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        info.addView(text(name, 16, WHITE, true));
        TextView sub = text(detail, 12, MUTED, false);
        LinearLayout.LayoutParams subp = params(-1, -2);
        subp.topMargin = dp(4);
        info.addView(sub, subp);
        if (epgStreamId != null && !epgStreamId.isEmpty()) {
            TextView nowNext = text(loadEpgPreview ? "NOW / NEXT: Loading guide…" : "NOW / NEXT: Open DETAILS for programme information", 11, MUTED, false);
            LinearLayout.LayoutParams ep = params(-1, -2);
            ep.topMargin = dp(3);
            info.addView(nowNext, ep);
            if (loadEpgPreview) loadNowNext(nowNext, epgStreamId);
        }

        TextView fav = actionCard(favourites.contains(name) ? "★" : "☆", false);
        fav.setTextSize(23);
        fav.setContentDescription("Add " + name + " to favourites");
        LinearLayout.LayoutParams fp = params(52, 46);
        fp.rightMargin = dp(8);
        row.addView(fav, fp);
        fav.setOnClickListener(v -> {
            if (favourites.contains(name)) {
                favourites.remove(name);
                favouriteUrls.remove(name);
            } else {
                favourites.add(name);
                favouriteUrls.put(name, url);
            }
            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                .putStringSet("favourites", new LinkedHashSet<>(favourites))
                .putString("url_" + name, favourites.contains(name) ? url : "")
                .apply();
            fav.setText(favourites.contains(name) ? "★" : "☆");
        });

        if (epgStreamId != null && !epgStreamId.isEmpty()) {
            TextView details = actionCard("DETAILS", false);
            details.setTextSize(11);
            LinearLayout.LayoutParams detailsParams = params(82, 42);
            detailsParams.rightMargin = dp(6);
            row.addView(details, detailsParams);
            details.setOnClickListener(v -> loadProgrammeDetails(name, epgStreamId));
        }

        TextView play = actionCard("▶  PLAY", true);
        row.addView(play, params(92, 42));
        play.setOnClickListener(v -> playDemo(name, url));
        row.setFocusable(false);
        row.setClickable(false);
        return play;
    }

    private void loadNowNext(TextView target, String streamId) {
        target.setTag(streamId);
        epgExecutor.execute(() -> {
            String display;
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                String address = providerServer + "/player_api.php" + credentials
                    + "&action=get_short_epg&stream_id=" + enc(streamId) + "&limit=2";
                JSONObject response = new JSONObject(httpGet(address));
                JSONArray programmes = response.optJSONArray("epg_list");
                if (programmes == null) programmes = response.optJSONArray("epg");
                if (programmes == null) programmes = response.optJSONArray("epg_listings");
                if (programmes == null || programmes.length() == 0) {
                    display = "NOW: Guide unavailable";
                } else {
                    JSONObject current = programmes.optJSONObject(0);
                    JSONObject next = programmes.length() > 1 ? programmes.optJSONObject(1) : null;
                    String currentTitle = current == null ? "Unavailable" : decodeEpgText(current.optString("title", "Programme information unavailable"));
                    String nextTitle = next == null ? "Unavailable" : decodeEpgText(next.optString("title", "Programme information unavailable"));
                    display = "NOW: " + currentTitle + "   •   NEXT: " + nextTitle;
                }
            } catch (Exception e) {
                display = "NOW / NEXT: Guide unavailable";
            }
            final String result = display;
            runOnUiThread(() -> {
                if (!isFinishing() && streamId.equals(target.getTag())) target.setText(result);
            });
        });
    }

    private void loadProgrammeDetails(String channelName, String streamId) {
        AlertDialog loading = new AlertDialog.Builder(this)
            .setTitle("Programme details")
            .setMessage("Loading programme information for " + channelName + "…")
            .setCancelable(false)
            .create();
        loading.show();
        playlistExecutor.execute(() -> {
            String heading = null;
            String problem = null;
            StringBuilder details = new StringBuilder();
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                String address = providerServer + "/player_api.php" + credentials
                    + "&action=get_short_epg&stream_id=" + enc(streamId) + "&limit=5";
                JSONObject response = new JSONObject(httpGet(address));
                JSONArray programmes = response.optJSONArray("epg_list");
                if (programmes == null) programmes = response.optJSONArray("epg");
                if (programmes == null) programmes = response.optJSONArray("epg_listings");
                if (programmes == null || programmes.length() == 0) {
                    problem = "Your provider returned no EPG listings for this channel. The channel can still play normally, but programme information may not be included in your IPTV subscription.";
                } else {
                    for (int i = 0; i < programmes.length(); i++) {
                        JSONObject programme = programmes.optJSONObject(i);
                        if (programme == null) continue;
                        String programmeTitle = decodeEpgText(programme.optString("title", "Untitled programme"));
                        String description = decodeEpgText(programme.optString("description", ""));
                        if (description.isEmpty() || "null".equalsIgnoreCase(description)) {
                            description = decodeEpgText(programme.optString("desc", "No description supplied."));
                        }
                        String start = epgTime(programme, "start", "start_timestamp");
                        String end = epgTime(programme, "end", "stop_timestamp");
                        if (details.length() > 0) details.append("\n\n");
                        details.append(programmeTitle);
                        if (!start.isEmpty() || !end.isEmpty()) {
                            details.append("\n").append(start);
                            if (!start.isEmpty() && !end.isEmpty()) details.append(" - ");
                            details.append(end);
                        }
                        details.append("\n").append(description);
                    }
                    heading = channelName;
                    if (details.length() == 0) {
                        problem = "The provider returned EPG data, but it was in an unreadable format.";
                    }
                }
            } catch (Exception e) {
                problem = "Could not retrieve programme information: " + safeError(e);
            }
            final String dialogTitle = heading;
            final String message = problem == null ? details.toString() : problem;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                loading.dismiss();
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle(dialogTitle == null ? "Programme details" : dialogTitle)
                    .setMessage(message)
                    .setPositiveButton("CLOSE", null)
                    .show();
            });
        });
    }

    private String decodeEpgText(String value) {
        if (value == null || value.isEmpty() || "null".equalsIgnoreCase(value)) return "";
        String candidate = value.trim();
        if (!candidate.matches("[A-Za-z0-9+/=_-]+") || candidate.length() < 8) return value;
        try {
            byte[] decoded = android.util.Base64.decode(candidate, android.util.Base64.DEFAULT);
            String text = new String(decoded, java.nio.charset.StandardCharsets.UTF_8);
            if (text.isEmpty()) return value;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (Character.isISOControl(ch) && ch != 10 && ch != 13 && ch != 9) return value;
            }
            return text;
        } catch (Exception ignored) {
            return value;
        }
    }
    private String epgTime(JSONObject programme, String textField, String timestampField) {
        String value = programme.optString(textField, "");
        if (!value.isEmpty() && !"null".equalsIgnoreCase(value)) return value;
        long timestamp = programme.optLong(timestampField, 0L);
        if (timestamp <= 0L) return "";
        if (timestamp < 100000000000L) timestamp *= 1000L;
        return new java.text.SimpleDateFormat("EEE, MMM d • h:mm a", java.util.Locale.getDefault())
            .format(new java.util.Date(timestamp));
    }

    private String channelInitials(String name) {
        String clean = name.replaceAll("[^A-Za-z0-9 ]", " ").trim();
        String[] words = clean.split("\\s+");
        if (words.length == 0 || words[0].isEmpty()) return "TV";
        if (words.length == 1) return words[0].substring(0, Math.min(2, words[0].length())).toUpperCase(java.util.Locale.ROOT);
        return (words[0].substring(0, 1) + words[1].substring(0, 1)).toUpperCase(java.util.Locale.ROOT);
    }

    private void stopPlaybackWatchdog() {
        if (playbackWatchdogHandler != null && playbackWatchdogRunnable != null) {
            playbackWatchdogHandler.removeCallbacks(playbackWatchdogRunnable);
        }
        playbackWatchdogRunnable = null;
        playbackWatchdogHandler = null;
    }

    private void releaseActivePlayer() {
        stopPlaybackWatchdog();
        playbackWatchdogStarter = null;
        playerPausedByLifecycle = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (activePlayerView != null) {
            activePlayerView.setKeepScreenOn(false);
            activePlayerView.setPlayer(null);
            activePlayerView = null;
        }
        if (activePlayer != null) {
            ExoPlayer toRelease = activePlayer;
            activePlayer = null;
            toRelease.pause();
            toRelease.stop();
            toRelease.clearMediaItems();
            toRelease.release();
        }
    }

    private void exitPlayerToChannels() {
        playerOpen = false;
        releaseActivePlayer();
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (!providerServer.isEmpty() && !providerUser.isEmpty()) showProviderLiveTv();
        else showHome();
    }

    private boolean isSoftwareDecoder(MediaCodecInfo info) {
        if (info.softwareOnly) return true;
        String name = info.name == null ? "" : info.name.toLowerCase(Locale.ROOT);
        return name.startsWith("c2.android.") || name.startsWith("omx.google.");
    }

    private MediaCodecSelector buildMediaCodecSelector(boolean preferSoftwareVideo) {
        if (!preferSoftwareVideo) return MediaCodecSelector.DEFAULT;
        return (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
            List<MediaCodecInfo> defaults = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            if (!MimeTypes.isVideo(mimeType) || defaults.isEmpty()) return defaults;
            ArrayList<MediaCodecInfo> software = new ArrayList<>();
            ArrayList<MediaCodecInfo> hardware = new ArrayList<>();
            for (MediaCodecInfo info : defaults) {
                if (isSoftwareDecoder(info)) software.add(info);
                else hardware.add(info);
            }
            if (software.isEmpty()) return defaults;
            software.addAll(hardware);
            return software;
        };
    }

    private boolean hasSelectedVideoTrack(Player player) {
        for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
            if (group.getType() == C.TRACK_TYPE_VIDEO && group.isSelected()) return true;
        }
        return false;
    }

    private String describeSelectedTracks(Tracks tracks) {
        StringBuilder out = new StringBuilder();
        for (Tracks.Group group : tracks.getGroups()) {
            if (!group.isSelected()) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSelected(i)) continue;
                Format f = group.getTrackFormat(i);
                if (out.length() > 0) out.append("; ");
                if (group.getType() == C.TRACK_TYPE_VIDEO) {
                    out.append("V[").append(f.sampleMimeType)
                        .append(" ").append(f.width).append("x").append(f.height)
                        .append(" fps=").append(f.frameRate)
                        .append(" codecs=").append(f.codecs).append("]");
                } else if (group.getType() == C.TRACK_TYPE_AUDIO) {
                    out.append("A[").append(f.sampleMimeType)
                        .append(" ").append(f.sampleRate).append("Hz")
                        .append(" ch=").append(f.channelCount)
                        .append(" codecs=").append(f.codecs).append("]");
                }
            }
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    private void playDemo(String title, String url) {
        playDemo(title, url, 0);
    }

    private void playDemo(String title, String url, int recoveryStage) {
        final boolean compatMode = recoveryStage >= 2;
        final String modeName = compatMode ? "compat(texture+sw)"
            : (recoveryStage == 1 ? "retry(surface+hw)" : "normal(surface+hw)");
        playbackLog("PLAY start channel=" + title + " mode=" + modeName + " oldPlayerPresent=" + (activePlayer != null));
        releaseActivePlayer();
        lastPlayedChannelName = title;

        // Keep hardware acceleration as the normal path, allow decoder fallback,
        // and switch to TextureView + software-preferred video decoding if hardware stalls repeatedly.
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(buildMediaCodecSelector(compatMode));
        DefaultHttpDataSource.Factory httpDataSourceFactory = new DefaultHttpDataSource.Factory()
            .setUserAgent("CanadianIPTV/0.4 AndroidTV")
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true);
        DefaultMediaSourceFactory mediaSourceFactory = new DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpDataSourceFactory);
        androidx.media3.exoplayer.DefaultLoadControl loadControl =
            new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 60000, 2500, 10000)
                .build();
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build();
        ExoPlayer player = new ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build();
        activePlayer = player;

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        PlayerView playerView;
        if (compatMode) {
            playerView = (PlayerView) getLayoutInflater().inflate(R.layout.player_view_texture, frame, false);
        } else {
            playerView = new PlayerView(this);
        }
        activePlayerView = playerView;
        playerView.setPlayer(player);
        playerView.setUseController(true);
        playerView.setControllerAutoShow(true);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
        playerView.setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setBackgroundColor(Color.BLACK);
        playerView.setKeepScreenOn(true);
        frame.addView(playerView, new FrameLayout.LayoutParams(-1, -1));

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        playerOpen = true;
        playerPausedByLifecycle = false;
        playbackLog("PLAY setContentView mode=" + modeName + " surface=" + (compatMode ? "TextureView" : "SurfaceView"));
        playerView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                playbackLog("VIEW PlayerView attached mode=" + modeName);
            }
            @Override public void onViewDetachedFromWindow(View v) {
                playbackLog("VIEW PlayerView detached playerOpen=" + playerOpen + " activePlayerMatches=" + (activePlayer == player));
            }
        });
        setContentView(frame);

        final AtomicLong lastCallbackFrameAt = new AtomicLong(0L);
        final AtomicLong callbackFrameCount = new AtomicLong(0L);
        final boolean[] firstFrameRendered = {false};
        final String[] videoDecoderName = {"none"};
        final String[] audioDecoderName = {"none"};
        final int[] lastVideoSize = {0, 0};
        final int[] lastSurfaceSize = {0, 0};

        player.setVideoFrameMetadataListener((presentationTimeUs, releaseTimeNs, format, mediaFormat) -> {
            lastCallbackFrameAt.set(SystemClock.elapsedRealtime());
            callbackFrameCount.incrementAndGet();
        });

        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                videoDecoderName[0] = decoderName;
                playbackLog("DECODER video init=" + decoderName + " took=" + initializationDurationMs + "ms mode=" + modeName);
            }

            @Override public void onVideoDecoderReleased(EventTime eventTime, String decoderName) {
                playbackLog("DECODER video released=" + decoderName + " mode=" + modeName);
            }

            @Override public void onVideoInputFormatChanged(EventTime eventTime, Format format,
                    DecoderReuseEvaluation decoderReuseEvaluation) {
                String reuse = decoderReuseEvaluation == null ? "none" : String.valueOf(decoderReuseEvaluation.result);
                playbackLog("VIDEO inputFormat mime=" + format.sampleMimeType + " " + format.width + "x" + format.height
                    + " fps=" + format.frameRate + " codecs=" + format.codecs + " reuse=" + reuse);
            }

            @Override public void onDroppedVideoFrames(EventTime eventTime, int droppedFrames, long elapsedMs) {
                playbackLog("VIDEO dropped=" + droppedFrames + " elapsed=" + elapsedMs + "ms decoder=" + videoDecoderName[0]);
            }

            @Override public void onVideoCodecError(EventTime eventTime, Exception videoCodecError) {
                playbackLog("VIDEO codecError decoder=" + videoDecoderName[0] + " error=" + videoCodecError.getMessage());
            }

            @Override public void onAudioDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                audioDecoderName[0] = decoderName;
                playbackLog("DECODER audio init=" + decoderName + " took=" + initializationDurationMs + "ms");
            }

            @Override public void onAudioCodecError(EventTime eventTime, Exception audioCodecError) {
                playbackLog("AUDIO codecError decoder=" + audioDecoderName[0] + " error=" + audioCodecError.getMessage());
            }

            @Override public void onSurfaceSizeChanged(EventTime eventTime, int width, int height) {
                lastSurfaceSize[0] = width;
                lastSurfaceSize[1] = height;
                playbackLog("VIEW surfaceSize=" + width + "x" + height + " mode=" + modeName);
            }
        });

        // Monitor rendered video frames (DecoderCounters + frame-release callbacks) rather
        // than only player.getCurrentPosition(), which follows the audio clock and misses
        // video-only freezes.
        playbackWatchdogStarter = () -> {
            stopPlaybackWatchdog();
            if (activePlayer != player || !playerOpen) return;
            long startNow = SystemClock.elapsedRealtime();
            DecoderCounters initialCounters = player.getVideoDecoderCounters();
            if (initialCounters != null) initialCounters.ensureUpdated();
            final int[] lastRenderedBuffers = {initialCounters == null ? 0 : initialCounters.renderedOutputBufferCount};
            final long[] lastCallbackCount = {callbackFrameCount.get()};
            final long[] lastPosition = {player.getCurrentPosition()};
            final long[] lastVideoProgressAt = {startNow};
            final long[] lastAudioProgressAt = {startNow};
            final int[] heartbeatRendered = {lastRenderedBuffers[0]};
            final int[] heartbeatDropped = {initialCounters == null ? 0 : initialCounters.droppedBufferCount};
            final long[] heartbeatPosition = {lastPosition[0]};
            final int[] tickCount = {0};

            playbackWatchdogHandler = new Handler(Looper.getMainLooper());
            playbackWatchdogRunnable = new Runnable() {
                @Override public void run() {
                    if (activePlayer != player || !playerOpen || playerPausedByLifecycle) return;
                    long now = SystemClock.elapsedRealtime();
                    int state = player.getPlaybackState();
                    boolean isPlaying = player.isPlaying();
                    long pos = player.getCurrentPosition();
                    DecoderCounters counters = player.getVideoDecoderCounters();
                    if (counters != null) counters.ensureUpdated();
                    int rendered = counters == null ? 0 : counters.renderedOutputBufferCount;
                    int dropped = counters == null ? 0 : counters.droppedBufferCount;
                    int maxConsecDropped = counters == null ? 0 : counters.maxConsecutiveDroppedBufferCount;
                    int skipped = counters == null ? 0 : counters.skippedOutputBufferCount;
                    int initCount = counters == null ? 0 : counters.decoderInitCount;
                    int releaseCount = counters == null ? 0 : counters.decoderReleaseCount;
                    long cbCount = callbackFrameCount.get();

                    if (state == Player.STATE_READY && isPlaying) {
                        if (rendered > lastRenderedBuffers[0] || cbCount > lastCallbackCount[0]) {
                            lastRenderedBuffers[0] = rendered;
                            lastCallbackCount[0] = cbCount;
                            lastVideoProgressAt[0] = now;
                        }
                        if (pos > lastPosition[0]) {
                            lastPosition[0] = pos;
                            lastAudioProgressAt[0] = now;
                        }
                    } else {
                        lastRenderedBuffers[0] = rendered;
                        lastCallbackCount[0] = cbCount;
                        lastPosition[0] = pos;
                        lastVideoProgressAt[0] = now;
                        lastAudioProgressAt[0] = now;
                    }

                    tickCount[0]++;
                    if (state == Player.STATE_READY && isPlaying && tickCount[0] % HEARTBEAT_EVERY_TICKS == 0) {
                        int dRendered = rendered - heartbeatRendered[0];
                        int dDropped = dropped - heartbeatDropped[0];
                        long dPos = pos - heartbeatPosition[0];
                        heartbeatRendered[0] = rendered;
                        heartbeatDropped[0] = dropped;
                        heartbeatPosition[0] = pos;
                        playbackLog("HEARTBEAT mode=" + modeName
                            + " pos=" + pos + " (+" + dPos + "ms)"
                            + " rendered=" + rendered + " (+" + dRendered + ")"
                            + " dropped=" + dropped + " (+" + dDropped + ")"
                            + " maxConsecDropped=" + maxConsecDropped
                            + " skipped=" + skipped
                            + " cbFrames=" + cbCount
                            + " vDec=" + videoDecoderName[0]
                            + " aDec=" + audioDecoderName[0]
                            + " surface=" + lastSurfaceSize[0] + "x" + lastSurfaceSize[1]);
                    }

                    boolean hasVideo = hasSelectedVideoTrack(player);
                    long videoIdleMs = now - lastVideoProgressAt[0];
                    long timeoutMs = firstFrameRendered[0] ? VIDEO_STALL_TIMEOUT_MS : VIDEO_STARTUP_TIMEOUT_MS;
                    boolean videoStalled = hasVideo
                        && state == Player.STATE_READY
                        && isPlaying
                        && videoIdleMs >= timeoutMs;
                    if (videoStalled) {
                        boolean audioAdvancing = (now - lastAudioProgressAt[0]) < 10000L;
                        long lastCbAt = lastCallbackFrameAt.get();
                        String lastCbAge = lastCbAt == 0L ? "never" : (now - lastCbAt) + "ms";
                        playbackLog("WATCHDOG VIDEO_STALL mode=" + modeName
                            + " audioAdvancing=" + audioAdvancing
                            + " videoIdle=" + videoIdleMs + "ms"
                            + " pos=" + pos
                            + " rendered=" + rendered
                            + " dropped=" + dropped
                            + " maxConsecDropped=" + maxConsecDropped
                            + " skipped=" + skipped
                            + " cbFrames=" + cbCount
                            + " lastCbAge=" + lastCbAge
                            + " decInit=" + initCount
                            + " decRel=" + releaseCount
                            + " videoSize=" + lastVideoSize[0] + "x" + lastVideoSize[1]
                            + " surface=" + lastSurfaceSize[0] + "x" + lastSurfaceSize[1]
                            + " vDec=" + videoDecoderName[0]
                            + " aDec=" + audioDecoderName[0]);
                        if (recoveryStage < 2) {
                            int nextStage = recoveryStage + 1;
                            Toast.makeText(MainActivity.this,
                                nextStage == 1 ? "Video stalled — reconnecting…"
                                    : "Video stalled — switching to compatibility mode…",
                                Toast.LENGTH_SHORT).show();
                            playDemo(title, url, nextStage);
                            return;
                        } else {
                            releaseActivePlayer();
                            String stallDetail = audioAdvancing
                                ? "The video stopped rendering frames while audio kept playing."
                                : "Playback stopped rendering video frames.";
                            new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Video playback stalled")
                                .setMessage("Channel: " + title + "\n\n" + stallDetail
                                    + " Canadian IPTV tried reconnecting and compatibility mode (TextureView + software video decoding), but the picture did not return.")
                                .setPositiveButton("RETRY", (dialog, which) -> playDemo(title, url, 0))
                                .setNeutralButton("COMPAT MODE", (dialog, which) -> playDemo(title, url, 2))
                                .setNegativeButton("BACK TO CHANNELS", (dialog, which) -> exitPlayerToChannels())
                                .show();
                            return;
                        }
                    }
                    if (playbackWatchdogHandler != null) {
                        playbackWatchdogHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
                    }
                }
            };
            playbackWatchdogHandler.postDelayed(playbackWatchdogRunnable, WATCHDOG_INTERVAL_MS);
        };
        playbackWatchdogStarter.run();

        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                String stateName = state == Player.STATE_IDLE ? "IDLE" : state == Player.STATE_BUFFERING ? "BUFFERING" : state == Player.STATE_READY ? "READY" : state == Player.STATE_ENDED ? "ENDED" : "UNKNOWN";
                playbackLog("PLAYER state=" + stateName + " position=" + player.getCurrentPosition() + " isPlaying=" + player.isPlaying() + " mode=" + modeName);
            }

            @Override public void onIsPlayingChanged(boolean isPlaying) {
                playbackLog("PLAYER isPlaying=" + isPlaying + " state=" + player.getPlaybackState() + " position=" + player.getCurrentPosition());
            }

            @Override public void onTracksChanged(Tracks tracks) {
                playbackLog("PLAYER tracksChanged groups=" + tracks.getGroups().size() + " selected=" + describeSelectedTracks(tracks));
            }

            @Override public void onVideoSizeChanged(VideoSize videoSize) {
                lastVideoSize[0] = videoSize.width;
                lastVideoSize[1] = videoSize.height;
                playbackLog("VIDEO size=" + videoSize.width + "x" + videoSize.height + " pixelRatio=" + videoSize.pixelWidthHeightRatio);
            }

            @Override public void onRenderedFirstFrame() {
                firstFrameRendered[0] = true;
                playbackLog("VIDEO firstFrameRendered position=" + player.getCurrentPosition() + " mode=" + modeName + " vDec=" + videoDecoderName[0]);
            }

            @Override public void onPlayerError(PlaybackException error) {
                playbackLog("PLAYER error code=" + error.getErrorCodeName() + " message=" + error.getMessage() + " mode=" + modeName);
                // A renderer error can leave the audio renderer running. Tear down
                // this failed player before showing the dialog so audio cannot
                // continue behind the error screen.
                if (activePlayer != player) return;
                releaseActivePlayer();

                String detail = error.getMessage();
                if (detail == null || detail.trim().isEmpty()) detail = "No additional decoder or network details were provided.";
                String message = "Channel: " + title
                    + "\nError: " + error.getErrorCodeName()
                    + "\nMode: " + modeName
                    + "\n\n" + detail
                    + "\n\nThis can happen when a stream is damaged, offline, geo-restricted, or uses a video profile the TV cannot decode.";
                AlertDialog.Builder builder = new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Playback issue")
                    .setMessage(message)
                    .setPositiveButton("RETRY", (dialog, which) -> playDemo(title, url, 0))
                    .setNegativeButton("BACK TO CHANNELS", (dialog, which) -> exitPlayerToChannels());
                if (!compatMode) {
                    builder.setNeutralButton("COMPAT MODE", (dialog, which) -> playDemo(title, url, 2));
                }
                builder.show();
            }
        });

        player.setMediaItem(MediaItem.fromUri(Uri.parse(url)));
        player.prepare();
        player.play();
    }

    @Override public void onBackPressed() {
        playbackLog("NAV onBackPressed playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null));
        if (playerOpen) {
            exitPlayerToChannels();
            return;
        }
        if (activeRoot != null && navigationRail != null) {
            setNavigationRailHidden(!navigationRailHidden);
            return;
        }
        super.onBackPressed();
    }

    private void confirmExitApp() {
        new AlertDialog.Builder(this).setTitle("Exit Canadian IPTV?")
            .setMessage("Close the app and stop playback?")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("EXIT", (dialog, which) -> {
                playerOpen = false;
                releaseActivePlayer();
                finish();
            }).show();
    }

    private void setNavigationRailHidden(boolean hidden) {
        if (activeRoot == null || navigationRail == null || navigationRailHidden == hidden) return;
        navigationRailHidden = hidden;
        if (hidden) {
            activeRoot.removeView(navigationRail);
        } else {
            activeRoot.addView(navigationRail, 0, new LinearLayout.LayoutParams(dp(205), -1));
        }
    }

    private void openLiveTvTab() {
        if (!providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty()) {
            showProviderLiveTv();
        } else {
            showLiveTv();
        }
    }

    private String channelSortKey(String value) {
        String name = value == null ? "" : value.trim();
        name = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD)
            .replaceAll("\\p{M}+", "")
            .toLowerCase(java.util.Locale.ROOT);
        // Ignore provider-added bullets, brackets, emoji and spacing before the actual name.
        name = name.replaceFirst("^[^\\p{L}\\p{N}]+", "");
        return name;
    }

    private int naturalChannelCompare(String first, String second) {
        String a = channelSortKey(first);
        String b = channelSortKey(second);
        boolean aNumeric = !a.isEmpty() && Character.isDigit(a.charAt(0));
        boolean bNumeric = !b.isEmpty() && Character.isDigit(b.charAt(0));
        if (aNumeric != bNumeric) return aNumeric ? -1 : 1;

        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int endA = i;
                int endB = j;
                while (endA < a.length() && Character.isDigit(a.charAt(endA))) endA++;
                while (endB < b.length() && Character.isDigit(b.charAt(endB))) endB++;
                int significantA = i;
                int significantB = j;
                while (significantA < endA - 1 && a.charAt(significantA) == '0') significantA++;
                while (significantB < endB - 1 && b.charAt(significantB) == '0') significantB++;
                int lengthA = endA - significantA;
                int lengthB = endB - significantB;
                if (lengthA != lengthB) return Integer.compare(lengthA, lengthB);
                int numberCompare = a.substring(significantA, endA).compareTo(b.substring(significantB, endB));
                if (numberCompare != 0) return numberCompare;
                int zerosCompare = Integer.compare(endA - i, endB - j);
                if (zerosCompare != 0) return zerosCompare;
                i = endA;
                j = endB;
                continue;
            }
            if (ca != cb) return Character.compare(ca, cb);
            i++;
            j++;
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private void addRailItem(LinearLayout rail, String label, boolean selected, Runnable action) {
        TextView item = actionCard(label, selected);
        item.setTextSize(13);
        item.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams p = params(-1, 36);
        p.bottomMargin = dp(4);
        rail.addView(item, p);
        item.setOnClickListener(v -> action.run());
    }

    private void addStat(LinearLayout row, String label, String value, String detail) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(13), dp(12), dp(10));
        card.setBackground(round(PANEL, 14));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -1, 1);
        cp.rightMargin = dp(10);
        row.addView(card, cp);
        card.addView(text(label, 10, MUTED, true));
        TextView val = text(value, 22, WHITE, true);
        LinearLayout.LayoutParams vp = params(-1, -2);
        vp.topMargin = dp(7);
        card.addView(val, vp);
        TextView desc = text(detail, 10, MUTED, false);
        LinearLayout.LayoutParams dp = params(-1, -2);
        dp.topMargin = dp(3);
        card.addView(desc, dp);
    }

    private TextView actionCard(String label, boolean primary) {
        TextView view = text(label, 14, WHITE, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setFocusable(true);
        view.setClickable(true);
        view.setBackground(round(primary ? RED : PANEL_LIGHT, 10));
        view.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable background = round(primary ? RED : (focused ? RED : PANEL_LIGHT), 10);
            if (focused) background.setStroke(dp(3), WHITE);
            view.setBackground(background);
        });
        return view;
    }

    private void showInfo(String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("Got it", null).show();
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width < 0 ? width : dp(width), height < 0 ? height : dp(height));
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void focusFirst(View view) {
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.isFocusable()) {
                    child.requestFocus();
                    return;
                }
                focusFirst(child);
            }
        }
    }
}
