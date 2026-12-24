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
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.view.Gravity;
import android.view.KeyEvent;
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
import android.text.TextUtils;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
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
    private final int BG = Color.rgb(10, 12, 16);
    private final int RAIL_BG = Color.rgb(15, 18, 24);
    private final int GROUP_BG = Color.rgb(19, 23, 30);
    private final int PANEL = Color.rgb(24, 29, 38);
    private final int PANEL_LIGHT = Color.rgb(35, 42, 53);
    private final int DIVIDER = Color.rgb(34, 41, 52);
    private final int RED = Color.rgb(220, 48, 58);
    private final int RED_DARK = Color.rgb(72, 22, 28);
    private final int WHITE = Color.rgb(245, 247, 250);
    private final int MUTED = Color.rgb(157, 167, 181);
    private final int GREEN = Color.rgb(56, 193, 114);
    private final String BBB = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8";
    private final String TEARS = "https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8";
    private final String LIVE_TEST = "https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8";
    private final String CANADA_PLAYLIST = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8";
    private static final String[][] FREE_SOURCES = {
        {"freetv_ca", "Canada (Free-TV)", "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8", "canada"},
        {"reddit_ca", "Canada (Reddit / IPTV-org)", "https://iptv-org.github.io/iptv/countries/ca.m3u", ""},
        {"reddit_news", "News (Reddit / IPTV-org)", "https://iptv-org.github.io/iptv/categories/news.m3u", ""},
        {"reddit_sports", "Sports (Reddit / IPTV-org)", "https://iptv-org.github.io/iptv/categories/sports.m3u", ""},
        {"reddit_movies", "Movies (Reddit / IPTV-org)", "https://iptv-org.github.io/iptv/categories/movies.m3u", ""}
    };
    private final ExecutorService playlistExecutor = Executors.newFixedThreadPool(3);
    private final Set<String> favourites = new LinkedHashSet<>();
    private final java.util.Map<String, String> favouriteUrls = new java.util.LinkedHashMap<>();
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService epgExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService healthExecutor = Executors.newFixedThreadPool(6);
    private final ExecutorService catalogRefreshExecutor = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ConcurrentHashMap<String, Integer> streamHealth = new java.util.concurrent.ConcurrentHashMap<>();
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
    private String freeSelectedCategory = "";
    private String activeBrowseSection = "HOME";
    private int providerCurrentPage = 0;
    private String lastPlayedChannelName = "";
    private String lastPlayedChannelUrl = "";
    private int providerLastChannelIndex = 0;
    private int freeLastChannelIndex = 0;
    private int catalogLastIndex = 0;
    private int vodLastIndex = 0;
    private final ArrayList<String[]> recentChannels = new ArrayList<>();
    private View playerOverlay;
    private View playerOverlayRootFrame;
    private Runnable playerOverlayFocusDefault;
    private Runnable playerOverlayRebuilder;
    private Handler playerOverlayHandler;
    private Runnable playerOverlayAutoHide;
    private boolean ignoreNextOkKeyUp = false;
    private LruCache<String, Bitmap> logoCache;
    private final LruCache<String, String[]> epgCache = new LruCache<>(500);
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern LEADING_NON_ALNUM = Pattern.compile("^[^\\p{L}\\p{N}]+");

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int cacheKb = Math.min(16 * 1024, Math.max(4 * 1024, maxKb / 8));
        logoCache = new LruCache<String, Bitmap>(cacheKb) {
            @Override protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        android.content.SharedPreferences saved = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        providerServer = decrypt(saved.getString("provider_server", ""));
        providerUser = decrypt(saved.getString("provider_user", ""));
        providerPass = decrypt(saved.getString("provider_pass", ""));
        providerSelectedCategory = saved.getString("provider_selected_category", "");
        freeSelectedCategory = saved.getString("free_selected_category", "");
        loadRecentChannels(saved);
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

    private void loadRecentChannels(android.content.SharedPreferences prefs) {
        recentChannels.clear();
        String raw = prefs.getString("recent_channels_json", "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && recentChannels.size() < 5; i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String title = obj.optString("title", "");
                String url = obj.optString("url", "");
                if (!title.isEmpty() && !url.isEmpty()) {
                    recentChannels.add(new String[]{title, url});
                }
            }
        } catch (Exception ignored) { }
    }

    private void saveRecentChannels() {
        try {
            JSONArray arr = new JSONArray();
            for (String[] ch : recentChannels) {
                JSONObject obj = new JSONObject();
                obj.put("title", ch[0]);
                obj.put("url", ch[1]);
                arr.put(obj);
            }
            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                .putString("recent_channels_json", arr.toString())
                .apply();
        } catch (Exception ignored) { }
    }

    private void recordRecentChannel(String title, String url) {
        if (title == null || title.trim().isEmpty() || url == null || url.trim().isEmpty()) return;
        for (int i = recentChannels.size() - 1; i >= 0; i--) {
            if (url.equals(recentChannels.get(i)[1])) {
                recentChannels.remove(i);
            }
        }
        recentChannels.add(0, new String[]{title, url});
        while (recentChannels.size() > 5) {
            recentChannels.remove(recentChannels.size() - 1);
        }
        saveRecentChannels();
    }

    private void clearRecentChannels() {
        recentChannels.clear();
        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
            .remove("recent_channels_json")
            .apply();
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

    private HttpURLConnection openHttpGet(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
        int code = c.getResponseCode();
        if (code < 200 || code >= 400) {
            c.disconnect();
            throw new java.io.IOException("Provider returned HTTP " + code);
        }
        return c;
    }

    private String readJsonScalar(JsonReader reader) throws java.io.IOException {
        JsonToken token = reader.peek();
        if (token == JsonToken.NULL) {
            reader.nextNull();
            return "";
        }
        if (token == JsonToken.STRING || token == JsonToken.NUMBER) {
            return reader.nextString();
        }
        if (token == JsonToken.BOOLEAN) {
            return String.valueOf(reader.nextBoolean());
        }
        reader.skipValue();
        return "";
    }

    private ProviderChannelData downloadProviderChannelData() throws Exception {
        LinkedHashMap<String, String> categories = new LinkedHashMap<>();
        String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
        try {
            HttpURLConnection catConn = openHttpGet(providerServer + "/player_api.php" + credentials + "&action=get_live_categories");
            try (JsonReader reader = new JsonReader(new InputStreamReader(catConn.getInputStream(), StandardCharsets.UTF_8))) {
                reader.setLenient(true);
                if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                            reader.skipValue();
                            continue;
                        }
                        String id = "";
                        String name = "Other";
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String key = reader.nextName();
                            if ("category_id".equals(key)) id = readJsonScalar(reader);
                            else if ("category_name".equals(key)) {
                                String val = readJsonScalar(reader);
                                if (!val.isEmpty()) name = val;
                            } else {
                                reader.skipValue();
                            }
                        }
                        reader.endObject();
                        if (!id.isEmpty()) categories.put(id, name);
                    }
                    reader.endArray();
                }
            } finally {
                catConn.disconnect();
            }
        } catch (Exception ignored) {
            // Some providers omit category metadata; channels can still be shown.
        }

        ArrayList<String[]> channels = new ArrayList<>();
        String encodedUser = pathPart(providerUser);
        String encodedPass = pathPart(providerPass);
        String streamPrefix = providerServer + "/live/" + encodedUser + "/" + encodedPass + "/";
        HttpURLConnection streamConn = openHttpGet(providerServer + "/player_api.php" + credentials + "&action=get_live_streams");
        try (JsonReader reader = new JsonReader(new InputStreamReader(streamConn.getInputStream(), StandardCharsets.UTF_8))) {
            reader.setLenient(true);
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray();
                while (reader.hasNext()) {
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                        reader.skipValue();
                        continue;
                    }
                    String id = "";
                    String name = "Unnamed channel";
                    String ext = "ts";
                    String categoryId = "";
                    String icon = "";
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String key = reader.nextName();
                        if ("stream_id".equals(key)) id = readJsonScalar(reader);
                        else if ("name".equals(key)) {
                            String val = readJsonScalar(reader);
                            if (!val.isEmpty()) name = val;
                        } else if ("container_extension".equals(key)) {
                            String val = readJsonScalar(reader);
                            if (!val.isEmpty() && !"null".equalsIgnoreCase(val)) ext = val;
                        } else if ("category_id".equals(key)) {
                            categoryId = readJsonScalar(reader);
                        } else if ("stream_icon".equals(key)) {
                            icon = readJsonScalar(reader);
                        } else {
                            reader.skipValue();
                        }
                    }
                    reader.endObject();
                    if (id.isEmpty()) continue;
                    if (!categoryId.isEmpty() && !categories.containsKey(categoryId)) categories.put(categoryId, "Other");
                    String url = streamPrefix + id + "." + ext;
                    channels.add(new String[]{name, categoryId, url, icon, id, ext});
                }
                reader.endArray();
            }
        } finally {
            streamConn.disconnect();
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
            try (JsonWriter writer = new JsonWriter(new java.io.BufferedWriter(new java.io.FileWriter(temp)))) {
                writer.beginObject();
                writer.name("categories").beginArray();
                for (java.util.Map.Entry<String, String> entry : data.categories.entrySet()) {
                    writer.beginObject();
                    writer.name("id").value(entry.getKey());
                    writer.name("name").value(entry.getValue());
                    writer.endObject();
                }
                writer.endArray();
                writer.name("channels").beginArray();
                for (String[] channel : data.channels) {
                    writer.beginObject();
                    writer.name("name").value(channel[0]);
                    writer.name("category").value(channel[1]);
                    writer.name("logo").value(channel[3]);
                    writer.name("id").value(channel[4]);
                    writer.name("extension").value(channel.length > 5 ? channel[5] : "ts");
                    writer.endObject();
                }
                writer.endArray();
                writer.endObject();
                writer.flush();
            }
            if (target.exists() && !target.delete()) return false;
            return temp.renameTo(target);
        } catch (Exception ignored) {
            if (temp.exists()) temp.delete();
            return false;
        }
    }

    private ProviderChannelData readProviderChannelCache() {
        java.io.File file = providerCacheFile(); if (!file.exists()) return null;
        try (JsonReader reader = new JsonReader(new java.io.BufferedReader(new java.io.FileReader(file)))) {
            reader.setLenient(true);
            LinkedHashMap<String, String> categories = new LinkedHashMap<>();
            ArrayList<String[]> channels = new ArrayList<>();
            String streamPrefix = providerServer + "/live/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/";
            reader.beginObject();
            while (reader.hasNext()) {
                String rootKey = reader.nextName();
                if ("categories".equals(rootKey) && reader.peek() == JsonToken.BEGIN_ARRAY) {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                        String id = "";
                        String name = "";
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String key = reader.nextName();
                            if ("id".equals(key)) id = readJsonScalar(reader);
                            else if ("name".equals(key)) name = readJsonScalar(reader);
                            else reader.skipValue();
                        }
                        reader.endObject();
                        if (!id.isEmpty()) categories.put(id, name);
                    }
                    reader.endArray();
                } else if ("channels".equals(rootKey) && reader.peek() == JsonToken.BEGIN_ARRAY) {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                        String id = "";
                        String name = "Unnamed channel";
                        String category = "";
                        String logo = "";
                        String ext = "ts";
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String key = reader.nextName();
                            if ("id".equals(key)) id = readJsonScalar(reader);
                            else if ("name".equals(key)) {
                                String val = readJsonScalar(reader);
                                if (!val.isEmpty()) name = val;
                            } else if ("category".equals(key)) category = readJsonScalar(reader);
                            else if ("logo".equals(key)) logo = readJsonScalar(reader);
                            else if ("extension".equals(key)) {
                                String val = readJsonScalar(reader);
                                if (!val.isEmpty()) ext = val;
                            } else reader.skipValue();
                        }
                        reader.endObject();
                        if (id.isEmpty()) continue;
                        channels.add(new String[]{name, category, streamPrefix + id + "." + ext, logo, id, ext});
                    }
                    reader.endArray();
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();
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

    private static class CategoryRowHolder {
        TextView title;
    }

    private static class EpgChannelRowHolder {
        TextView logo;
        TextView name;
        TextView now;
        TextView next;
    }

    private void showProviderLiveTv() {
        showProviderChannelsWorkspace("LIVE TV");
    }

    private void showProviderChannelsWorkspace(String selectedSection) {
        lastOpenedFreeTv = false;
        activeBrowseSection = selectedSection;
        playbackLog("NAV showProviderChannelsWorkspace section=" + selectedSection + " playerOpen=" + playerOpen);
        LinearLayout root = createRoot(selectedSection);

        // Column 2: Vertical Category Sidebar
        LinearLayout categoryPane = new LinearLayout(this);
        categoryPane.setOrientation(LinearLayout.VERTICAL);
        categoryPane.setBackgroundColor(GROUP_BG);
        root.addView(categoryPane, new LinearLayout.LayoutParams(dp(215), -1));

        LinearLayout categoryHeader = new LinearLayout(this);
        categoryHeader.setOrientation(LinearLayout.HORIZONTAL);
        categoryHeader.setGravity(Gravity.CENTER_VERTICAL);
        categoryHeader.setPadding(dp(14), dp(12), dp(10), dp(10));
        categoryPane.addView(categoryHeader, params(-1, -2));

        TextView catHeading = text("CATEGORIES", 12, MUTED, true);
        catHeading.setLetterSpacing(0.12f);
        categoryHeader.addView(catHeading, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView sortChip = text(isSortDescending() ? "Z-A" : "A-Z", 11, WHITE, true);
        sortChip.setPadding(dp(10), dp(5), dp(10), dp(5));
        sortChip.setFocusable(true);
        sortChip.setClickable(true);
        sortChip.setBackground(round(PANEL_LIGHT, 6));
        sortChip.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            sortChip.setBackground(bg);
        });
        categoryHeader.addView(sortChip, params(-2, -2));

        View catTopDiv = new View(this);
        catTopDiv.setBackgroundColor(DIVIDER);
        categoryPane.addView(catTopDiv, params(-1, 1));

        ListView categoryList = new ListView(this);
        categoryList.setDivider(new ColorDrawable(DIVIDER));
        categoryList.setDividerHeight(1);
        categoryList.setItemsCanFocus(false);
        categoryList.setSelector(new ColorDrawable(RED));
        categoryList.setDrawSelectorOnTop(false);
        categoryPane.addView(categoryList, new LinearLayout.LayoutParams(-1, 0, 1f));

        View colDivider = new View(this);
        colDivider.setBackgroundColor(DIVIDER);
        root.addView(colDivider, new LinearLayout.LayoutParams(1, -1));

        // Column 3: Top Programme Info Banner + Compact Channel/EPG Table
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        // Top Info Banner (replaces PiP with clean programme & channel summary)
        LinearLayout infoBanner = new LinearLayout(this);
        infoBanner.setOrientation(LinearLayout.HORIZONTAL);
        infoBanner.setGravity(Gravity.CENTER_VERTICAL);
        infoBanner.setBackgroundColor(PANEL);
        infoBanner.setPadding(dp(16), dp(12), dp(16), dp(12));
        contentPane.addView(infoBanner, params(-1, 102));

        TextView bannerLogo = text("TV", 18, WHITE, true);
        bannerLogo.setGravity(Gravity.CENTER);
        bannerLogo.setBackground(round(PANEL_LIGHT, 8));
        LinearLayout.LayoutParams bLogoParams = params(62, 62);
        bLogoParams.rightMargin = dp(14);
        infoBanner.addView(bannerLogo, bLogoParams);

        LinearLayout bannerCenter = new LinearLayout(this);
        bannerCenter.setOrientation(LinearLayout.VERTICAL);
        infoBanner.addView(bannerCenter, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout bannerTitleRow = new LinearLayout(this);
        bannerTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        bannerTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerCenter.addView(bannerTitleRow, params(-1, -2));

        TextView bannerChannel = text("Loading channels…", 19, WHITE, true);
        bannerChannel.setSingleLine(true);
        bannerChannel.setEllipsize(TextUtils.TruncateAt.END);
        bannerTitleRow.addView(bannerChannel, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView bannerCategory = text("", 11, RED, true);
        bannerCategory.setPadding(dp(8), dp(2), dp(8), dp(2));
        bannerTitleRow.addView(bannerCategory, params(-2, -2));

        TextView bannerNow = text("Select a channel to watch • Long-press OK for options", 14, WHITE, false);
        bannerNow.setSingleLine(true);
        bannerNow.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bnParams = params(-1, -2);
        bnParams.topMargin = dp(4);
        bannerCenter.addView(bannerNow, bnParams);

        TextView bannerNext = text("", 12, MUTED, false);
        bannerNext.setSingleLine(true);
        bannerNext.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bxParams = params(-1, -2);
        bxParams.topMargin = dp(3);
        bannerCenter.addView(bannerNext, bxParams);

        LinearLayout bannerRight = new LinearLayout(this);
        bannerRight.setOrientation(LinearLayout.VERTICAL);
        bannerRight.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brParams = params(-2, -2);
        brParams.leftMargin = dp(12);
        infoBanner.addView(bannerRight, brParams);

        String nowClock = new java.text.SimpleDateFormat("EEE, MMM d • h:mm a", java.util.Locale.getDefault())
            .format(new java.util.Date());
        TextView clockText = text(nowClock, 12, WHITE, true);
        bannerRight.addView(clockText);
        TextView statusText = text("Connecting…", 12, MUTED, false);
        LinearLayout.LayoutParams stParams = params(-2, -2);
        stParams.topMargin = dp(6);
        bannerRight.addView(statusText, stParams);

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        // Column Header Bar
        LinearLayout colHeader = new LinearLayout(this);
        colHeader.setOrientation(LinearLayout.HORIZONTAL);
        colHeader.setGravity(Gravity.CENTER_VERTICAL);
        colHeader.setBackgroundColor(RAIL_BG);
        colHeader.setPadding(dp(14), dp(6), dp(14), dp(6));
        contentPane.addView(colHeader, params(-1, 30));

        colHeader.addView(text("CHANNEL", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1.15f));
        colHeader.addView(text("NOW PLAYING", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1.0f));
        colHeader.addView(text("UP NEXT", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 0.85f));

        View headerDiv = new View(this);
        headerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(headerDiv, params(-1, 1));

        // Channel + EPG ListView
        ListView channelList = new ListView(this);
        channelList.setDivider(new ColorDrawable(DIVIDER));
        channelList.setDividerHeight(1);
        channelList.setItemsCanFocus(false);
        channelList.setSelector(new ColorDrawable(RED_DARK));
        channelList.setDrawSelectorOnTop(false);
        contentPane.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        focusFirst(root);

        if (providerServer.isEmpty() || providerUser.isEmpty() || providerPass.isEmpty()) {
            bannerChannel.setText("No IPTV provider connected");
            bannerNow.setText("Connect your provider in Provider Login, or browse Free TV.");
            statusText.setText("0 channels");
            return;
        }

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
                    // [0]=name, [1]=categoryName, [2]=url, [3]=logoUrl, [4]=categoryId, [5]=streamId
                    channels.add(new String[]{item[0], categoryName, item[2], item[3], categoryId, item[4]});
                }
            } catch (Exception e) { problem = safeError(e); }

            if (problem == null) channels.sort((a, b) -> compareForSort(a[0], b[0]));
            final String error = problem;
            final boolean initialDescending = isSortDescending();
            runOnUiThread(() -> {
                if (isFinishing() || contentPane.getParent() == null) return;
                if (error != null) {
                    bannerChannel.setText("Could not load channels");
                    bannerNow.setText(error);
                    statusText.setText("Error");
                    return;
                }
                if (channels.isEmpty()) {
                    bannerChannel.setText("No live channels");
                    bannerNow.setText("Login worked, but the provider returned no live channels.");
                    statusText.setText("0 channels");
                    return;
                }

                final String FAV_CAT = "__FAVOURITES__";
                final ArrayList<String[]> categoryEntries = new ArrayList<>();
                categoryEntries.add(new String[]{FAV_CAT, "★  Favourites"});
                categoryEntries.add(new String[]{"", "All channels"});
                for (java.util.Map.Entry<String, String> entry : categories.entrySet()) {
                    categoryEntries.add(new String[]{entry.getKey(), entry.getValue()});
                }
                if (categories.isEmpty()) categoryEntries.add(new String[]{"uncategorised", "Other / Uncategorised"});

                String resolvedCat = providerSelectedCategory;
                boolean catExists = false;
                for (String[] ce : categoryEntries) {
                    if (ce[0].equals(resolvedCat)) {
                        catExists = true;
                        break;
                    }
                }
                if (!catExists) resolvedCat = "";
                final String[] selectedCategory = new String[]{resolvedCat};

                final ArrayList<String[]> filtered = new ArrayList<>();
                final boolean[] sortedDescending = {initialDescending};

                final BaseAdapter categoryAdapter = new BaseAdapter() {
                    @Override public int getCount() { return categoryEntries.size(); }
                    @Override public Object getItem(int position) { return categoryEntries.get(position); }
                    @Override public long getItemId(int position) { return position; }

                    @Override public View getView(int position, View convertView, ViewGroup parent) {
                        CategoryRowHolder holder;
                        if (convertView == null) {
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(dp(14), dp(10), dp(10), dp(10));
                            row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(44)));
                            holder = new CategoryRowHolder();
                            holder.title = text("", 13, WHITE, false);
                            holder.title.setSingleLine(true);
                            holder.title.setEllipsize(TextUtils.TruncateAt.END);
                            row.addView(holder.title, params(-1, -2));
                            row.setTag(holder);
                            convertView = row;
                        } else {
                            holder = (CategoryRowHolder) convertView.getTag();
                        }
                        String[] entry = categoryEntries.get(position);
                        boolean active = entry[0].equals(selectedCategory[0]);
                        convertView.setBackgroundColor(active ? RED_DARK : Color.TRANSPARENT);
                        holder.title.setText(entry[1]);
                        holder.title.setTextColor(active ? WHITE : MUTED);
                        holder.title.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
                        return convertView;
                    }
                };
                categoryList.setAdapter(categoryAdapter);

                final int[] focusedChannelPos = {0};

                final BaseAdapter channelAdapter = new BaseAdapter() {
                    @Override public int getCount() { return filtered.size(); }
                    @Override public Object getItem(int position) { return filtered.get(position); }
                    @Override public long getItemId(int position) { return position; }

                    @Override public View getView(int position, View convertView, ViewGroup parent) {
                        EpgChannelRowHolder holder;
                        if (convertView == null) {
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(dp(14), dp(6), dp(14), dp(6));
                            row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(54)));

                            holder = new EpgChannelRowHolder();
                            LinearLayout chCol = new LinearLayout(MainActivity.this);
                            chCol.setOrientation(LinearLayout.HORIZONTAL);
                            chCol.setGravity(Gravity.CENTER_VERTICAL);
                            row.addView(chCol, new LinearLayout.LayoutParams(0, -2, 1.15f));

                            holder.logo = text("", 12, WHITE, true);
                            holder.logo.setGravity(Gravity.CENTER);
                            LinearLayout.LayoutParams lp = params(38, 38);
                            lp.rightMargin = dp(10);
                            chCol.addView(holder.logo, lp);

                            holder.name = text("", 14, WHITE, true);
                            holder.name.setSingleLine(true);
                            holder.name.setEllipsize(TextUtils.TruncateAt.END);
                            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 1f);
                            np.rightMargin = dp(10);
                            chCol.addView(holder.name, np);

                            holder.now = text("", 13, WHITE, false);
                            holder.now.setSingleLine(true);
                            holder.now.setEllipsize(TextUtils.TruncateAt.END);
                            LinearLayout.LayoutParams nowP = new LinearLayout.LayoutParams(0, -2, 1.0f);
                            nowP.rightMargin = dp(10);
                            row.addView(holder.now, nowP);

                            holder.next = text("", 12, MUTED, false);
                            holder.next.setSingleLine(true);
                            holder.next.setEllipsize(TextUtils.TruncateAt.END);
                            row.addView(holder.next, new LinearLayout.LayoutParams(0, -2, 0.85f));

                            row.setTag(holder);
                            convertView = row;
                        } else {
                            holder = (EpgChannelRowHolder) convertView.getTag();
                        }

                        String[] channel = filtered.get(position);
                        String chName = channel[0];
                        boolean isPlaying = (!lastPlayedChannelUrl.isEmpty() && channel[2].equals(lastPlayedChannelUrl))
                            || chName.equals(lastPlayedChannelName);
                        boolean isFav = favourites.contains(chName);
                        String prefix = isPlaying ? "▶ " : "";
                        String suffix = isFav ? "  ★" : "";
                        holder.name.setText(prefix + chName + suffix);
                        holder.name.setTextColor(isPlaying ? RED : WHITE);
                        loadChannelLogo(holder.logo, chName, channel[3], 38);
                        loadGuidePairCompact(holder.now, holder.next, channel[5]);
                        return convertView;
                    }
                };
                channelList.setAdapter(channelAdapter);

                Runnable updateBanner = () -> {
                    int pos = focusedChannelPos[0];
                    if (pos < 0 || pos >= filtered.size()) {
                        bannerChannel.setText(FAV_CAT.equals(selectedCategory[0]) ? "No favourites saved" : "No channels");
                        bannerCategory.setText("");
                        bannerNow.setText(FAV_CAT.equals(selectedCategory[0]) ? "Long-press OK on any channel to add it to Favourites." : "");
                        bannerNext.setText("");
                        loadChannelLogo(bannerLogo, "TV", "", 62);
                        return;
                    }
                    String[] ch = filtered.get(pos);
                    bannerChannel.setText(ch[0]);
                    bannerCategory.setText(ch[1].toUpperCase(Locale.ROOT));
                    loadChannelLogo(bannerLogo, ch[0], ch[3], 62);
                    String[] cachedEpg = epgCache.get(ch[5]);
                    if (cachedEpg != null) {
                        bannerNow.setText("NOW: " + cachedEpg[0] + (cachedEpg[2].isEmpty() ? "" : "  (" + cachedEpg[2] + ")"));
                        bannerNext.setText("NEXT: " + cachedEpg[1]);
                    } else {
                        bannerNow.setText("NOW: Loading programme info…");
                        bannerNext.setText("Long-press OK for Favourite / Details");
                    }
                };

                final java.util.function.BiConsumer<Boolean, Boolean> applyFilter = (restorePosition, focusChannels) -> {
                    filtered.clear();
                    for (String[] channel : channels) {
                        if (FAV_CAT.equals(selectedCategory[0])) {
                            if (favourites.contains(channel[0])) filtered.add(channel);
                        } else if (selectedCategory[0].isEmpty() || selectedCategory[0].equals(channel[4])) {
                            filtered.add(channel);
                        }
                    }
                    channelAdapter.notifyDataSetChanged();
                    categoryAdapter.notifyDataSetChanged();
                    statusText.setText(filtered.size() + " channels");

                    int targetIndex = 0;
                    boolean matched = false;
                    if (!lastPlayedChannelUrl.isEmpty()) {
                        for (int i = 0; i < filtered.size(); i++) {
                            if (filtered.get(i)[2].equals(lastPlayedChannelUrl)) {
                                targetIndex = i;
                                matched = true;
                                break;
                            }
                        }
                    }
                    if (!matched && !lastPlayedChannelName.isEmpty()) {
                        for (int i = 0; i < filtered.size(); i++) {
                            if (filtered.get(i)[0].equals(lastPlayedChannelName)) {
                                targetIndex = i;
                                matched = true;
                                break;
                            }
                        }
                    }
                    if (!matched && restorePosition && providerLastChannelIndex >= 0 && providerLastChannelIndex < filtered.size()) {
                        targetIndex = providerLastChannelIndex;
                    }

                    focusedChannelPos[0] = filtered.isEmpty() ? -1 : targetIndex;
                    updateBanner.run();
                    if (!filtered.isEmpty()) {
                        final int selectIdx = targetIndex;
                        channelList.post(() -> {
                            if (isFinishing() || contentPane.getParent() == null || filtered.isEmpty()) return;
                            int clamped = Math.max(0, Math.min(selectIdx, filtered.size() - 1));
                            channelList.setSelectionFromTop(clamped, dp(140));
                            if (focusChannels) channelList.requestFocus();
                        });
                    }
                };

                categoryList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        if (!categoryList.hasFocus()) return;
                        if (position < 0 || position >= categoryEntries.size()) return;
                        String catId = categoryEntries.get(position)[0];
                        if (catId.equals(selectedCategory[0])) return;
                        selectedCategory[0] = catId;
                        providerSelectedCategory = catId;
                        providerCurrentPage = 0;
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                            .putString("provider_selected_category", catId).apply();
                        applyFilter.accept(false, false);
                    }
                    @Override public void onNothingSelected(AdapterView<?> parent) { }
                });

                categoryList.setOnItemClickListener((parent, view, position, id) -> {
                    String catId = categoryEntries.get(position)[0];
                    selectedCategory[0] = catId;
                    providerSelectedCategory = catId;
                    providerCurrentPage = 0;
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putString("provider_selected_category", catId).apply();
                    applyFilter.accept(false, true);
                });

                channelList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        focusedChannelPos[0] = position;
                        updateBanner.run();
                    }
                    @Override public void onNothingSelected(AdapterView<?> parent) { }
                });

                channelList.setOnItemClickListener((parent, view, position, id) -> {
                    if (position >= 0 && position < filtered.size()) {
                        providerLastChannelIndex = position;
                        String[] ch = filtered.get(position);
                        playDemo(ch[0], ch[2]);
                    }
                });

                channelList.setOnItemLongClickListener((parent, view, position, id) -> {
                    if (position < 0 || position >= filtered.size()) return false;
                    String[] ch = filtered.get(position);
                    String chName = ch[0];
                    String chUrl = ch[2];
                    String streamId = ch[5];
                    boolean isFav = favourites.contains(chName);
                    String[] options = new String[]{
                        "▶  Play " + chName,
                        isFav ? "☆  Remove from Favourites" : "★  Add to Favourites",
                        "ⓘ  Programme Details"
                    };
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(chName)
                        .setItems(options, (dialog, which) -> {
                            if (which == 0) {
                                providerLastChannelIndex = position;
                                playDemo(chName, chUrl);
                            } else if (which == 1) {
                                if (isFav) {
                                    favourites.remove(chName);
                                    favouriteUrls.remove(chName);
                                } else {
                                    favourites.add(chName);
                                    favouriteUrls.put(chName, chUrl);
                                }
                                getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                                    .putStringSet("favourites", new LinkedHashSet<>(favourites))
                                    .putString("url_" + chName, favourites.contains(chName) ? chUrl : "")
                                    .apply();
                                if (FAV_CAT.equals(selectedCategory[0])) applyFilter.accept(true, false);
                                else channelAdapter.notifyDataSetChanged();
                            } else if (which == 2) {
                                loadProgrammeDetails(chName, streamId);
                            }
                        })
                        .setNegativeButton("CLOSE", null)
                        .show();
                    return true;
                });

                // Smooth D-pad navigation between Category Sidebar and Channel List
                categoryList.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !filtered.isEmpty()) {
                        channelList.requestFocus();
                        return true;
                    }
                    return false;
                });
                channelList.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        int catIdx = 0;
                        for (int i = 0; i < categoryEntries.size(); i++) {
                            if (categoryEntries.get(i)[0].equals(selectedCategory[0])) {
                                catIdx = i;
                                break;
                            }
                        }
                        final int targetCatIdx = catIdx;
                        categoryList.setSelectionFromTop(targetCatIdx, dp(140));
                        categoryList.requestFocus();
                        return true;
                    }
                    return false;
                });

                sortChip.setOnClickListener(v -> {
                    boolean descendingNow = !isSortDescending();
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putBoolean("sort_descending", descendingNow).apply();
                    sortChip.setText(descendingNow ? "Z-A" : "A-Z");
                    if (sortedDescending[0] == descendingNow) return;
                    statusText.setText("Sorting…");
                    playlistExecutor.execute(() -> {
                        channels.sort((a, b) -> compareForSort(a[0], b[0]));
                        runOnUiThread(() -> {
                            if (isFinishing() || contentPane.getParent() == null) return;
                            sortedDescending[0] = descendingNow;
                            applyFilter.accept(true, false);
                        });
                    });
                });

                // Highlight and scroll to the currently active category in sidebar
                int initialCatIdx = 0;
                for (int i = 0; i < categoryEntries.size(); i++) {
                    if (categoryEntries.get(i)[0].equals(selectedCategory[0])) {
                        initialCatIdx = i;
                        break;
                    }
                }
                final int scrollCatIdx = initialCatIdx;
                categoryList.post(() -> {
                    if (!isFinishing() && categoryPane.getParent() != null) {
                        categoryList.setSelectionFromTop(scrollCatIdx, dp(140));
                    }
                });
                applyFilter.accept(true, true);
            });
        });
    }

    private String pathPart(String value) {
        try { return URLEncoder.encode(value, "UTF-8").replace("+", "%20"); }
        catch (Exception e) { return value; }
    }

    private void showHome() {
        activeBrowseSection = "HOME";
        boolean providerConnected = !providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty();
        LinearLayout root = createRoot("HOME");
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        // Top Banner matching Live TV / TV Guide / My List
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackgroundColor(PANEL);
        banner.setPadding(dp(18), dp(14), dp(18), dp(14));
        contentPane.addView(banner, params(-1, 86));

        LinearLayout bannerText = new LinearLayout(this);
        bannerText.setOrientation(LinearLayout.VERTICAL);
        banner.addView(bannerText, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerText.addView(titleRow, params(-1, -2));

        titleRow.addView(text("Home", 20, WHITE, true));
        TextView badge = text(providerConnected ? "CONNECTED" : "FREE TV", 10, providerConnected ? RED : MUTED, true);
        badge.setPadding(dp(10), dp(2), dp(8), dp(2));
        titleRow.addView(badge);

        TextView subView = text(providerConnected
            ? "Your IPTV provider and free Canadian channels are ready."
            : "Free Canadian streams, plus provider login for Live TV, Movies and TV Shows.", 12, MUTED, false);
        subView.setSingleLine(true);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp = params(-1, -2);
        sp.topMargin = dp(4);
        bannerText.addView(subView, sp);

        String nowClock = new java.text.SimpleDateFormat("EEE, MMM d • h:mm a", java.util.Locale.getDefault())
            .format(new java.util.Date());
        banner.addView(text(nowClock, 12, WHITE, true), params(-2, -2));

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        // Compact Stats Strip
        LinearLayout statsStrip = new LinearLayout(this);
        statsStrip.setOrientation(LinearLayout.HORIZONTAL);
        statsStrip.setGravity(Gravity.CENTER_VERTICAL);
        statsStrip.setBackgroundColor(RAIL_BG);
        statsStrip.setPadding(dp(18), dp(8), dp(18), dp(8));
        contentPane.addView(statsStrip, params(-1, -2));

        statsStrip.addView(text("SOURCES: " + (providerConnected ? "2" : "1"), 11, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1f));
        statsStrip.addView(text("MY LIST: " + favourites.size() + " saved", 11, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1f));
        statsStrip.addView(text("PROVIDER: " + (providerConnected ? "Active" : "Not connected"), 11, providerConnected ? RED : MUTED, true), new LinearLayout.LayoutParams(0, -2, 1f));

        View statsDiv = new View(this);
        statsDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(statsDiv, params(-1, 1));

        // Quick Actions ListView
        final ArrayList<String[]> actions = new ArrayList<>();
        final ArrayList<Runnable> runners = new ArrayList<>();

        actions.add(new String[]{"▣   Live TV", providerConnected ? "Browse provider channels & EPG" : "Browse free Canadian channels"});
        runners.add(this::openLiveTvTab);

        actions.add(new String[]{"▦   TV Guide", "See what's playing now and up next"});
        runners.add(this::showTvGuide);

        if (providerConnected) {
            actions.add(new String[]{"▤   Movies", "Browse your provider's movie library"});
            runners.add(this::showMovies);
            actions.add(new String[]{"▥   TV Shows", "Browse series & episodes"});
            runners.add(this::showSeries);
        }

        actions.add(new String[]{"★   My List", favourites.size() + " saved channels and videos"});
        runners.add(this::showFavourites);

        actions.add(new String[]{"▶   Free TV", "Reddit & community free streams (auto health check)"});
        runners.add(this::showLiveTv);

        actions.add(new String[]{"⇄   Provider Login", providerConnected ? "Manage your provider server & account" : "Connect your Xtream Codes IPTV provider"});
        runners.add(this::showProviderLogin);

        actions.add(new String[]{"⚙   Settings", "Catalogue refresh interval & manual sync"});
        runners.add(this::showSettings);

        ListView listView = new ListView(this);
        listView.setDivider(new ColorDrawable(DIVIDER));
        listView.setDividerHeight(1);
        listView.setItemsCanFocus(false);
        listView.setSelector(new ColorDrawable(RED_DARK));
        listView.setDrawSelectorOnTop(false);
        contentPane.addView(listView, new LinearLayout.LayoutParams(-1, 0, 1f));

        listView.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return actions.size(); }
            @Override public Object getItem(int position) { return actions.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                EpgChannelRowHolder holder;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(18), dp(6), dp(18), dp(6));
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(54)));

                    holder = new EpgChannelRowHolder();
                    holder.name = text("", 14, WHITE, true);
                    holder.name.setSingleLine(true);
                    holder.name.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(holder.name, new LinearLayout.LayoutParams(0, -2, 0.9f));

                    holder.now = text("", 12, MUTED, false);
                    holder.now.setSingleLine(true);
                    holder.now.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(holder.now, new LinearLayout.LayoutParams(0, -2, 1.1f));

                    row.setTag(holder);
                    convertView = row;
                } else {
                    holder = (EpgChannelRowHolder) convertView.getTag();
                }
                String[] item = actions.get(position);
                holder.name.setText(item[0]);
                holder.now.setText(item[1]);
                return convertView;
            }
        });

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < runners.size()) runners.get(position).run();
        });

        setContentView(root);
        listView.requestFocus();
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
        rail.setPadding(dp(10), dp(14), dp(10), dp(14));
        rail.setBackgroundColor(RAIL_BG);
        root.addView(rail, new LinearLayout.LayoutParams(dp(175), -1));

        android.text.SpannableString brandText = new android.text.SpannableString("CANADIAN IPTV");
        brandText.setSpan(new android.text.style.ForegroundColorSpan(WHITE), 0, 9, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        brandText.setSpan(new android.text.style.ForegroundColorSpan(RED), 9, brandText.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView brand = text("", 14, WHITE, true);
        brand.setText(brandText);
        brand.setSingleLine(true);
        brand.setLetterSpacing(0.03f);
        brand.setPadding(dp(12), dp(2), dp(8), dp(2));
        rail.addView(brand, params(-1, -2));

        View divider = new View(this);
        divider.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams divp = params(-1, 1);
        divp.topMargin = dp(12);
        divp.bottomMargin = dp(10);
        rail.addView(divider, divp);

        addRailItem(rail, "⌂   Home", selected.equals("HOME"), this::showHome);
        addRailItem(rail, "▣   Live TV", selected.equals("LIVE TV"), this::openLiveTvTab);
        addRailItem(rail, "▦   TV Guide", selected.equals("GUIDE"), this::showTvGuide);
        addRailItem(rail, "▶   Free TV", selected.equals("FREE TV") || selected.equals("DEMO"), this::showLiveTv);
        addRailItem(rail, "▤   Movies", selected.equals("MOVIES"), this::showMovies);
        addRailItem(rail, "▥   TV Shows", selected.equals("SERIES"), this::showSeries);
        addRailItem(rail, "★   My List", selected.equals("FAVOURITES"), this::showFavourites);
        addRailItem(rail, "⇄   Provider", selected.equals("PROVIDER"), this::showProviderLogin);
        addRailItem(rail, "⚙   Settings", selected.equals("SETTINGS"), this::showSettings);

        View spacer = new View(this);
        rail.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1));
        addRailItem(rail, "⏻   Exit App", false, this::confirmExitApp);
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

    private LinearLayout pageContainer(LinearLayout root) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(28), dp(16), dp(28), dp(16));
        root.addView(page, new LinearLayout.LayoutParams(0, -1, 1));
        return page;
    }

    private ListView createChannelListView() {
        ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(dp(10));
        listView.setSelector(android.R.color.transparent);
        listView.setItemsCanFocus(true);
        listView.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        listView.setClipToPadding(false);
        listView.setPadding(0, dp(4), 0, dp(12));
        return listView;
    }

    private void loadChannelLogo(TextView logoView, String name, String logoUrl, int sizeDp) {
        String cleanUrl = logoUrl == null ? "" : logoUrl.trim();
        logoView.setTag(cleanUrl);
        logoView.setText(channelInitials(name));
        logoView.setBackground(round(PANEL_LIGHT, sizeDp < 48 ? 7 : 8));
        if (cleanUrl.isEmpty()) return;

        Bitmap cached = logoCache == null ? null : logoCache.get(cleanUrl);
        if (cached != null && !cached.isRecycled()) {
            logoView.setText("");
            logoView.setBackground(new BitmapDrawable(getResources(), cached));
            return;
        }

        final int targetPx = Math.max(32, dp(sizeDp));
        imageExecutor.execute(() -> {
            if (!cleanUrl.equals(logoView.getTag())) return;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(cleanUrl).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 CanadianIPTV/0.4");
                byte[] bytes;
                try (java.io.InputStream stream = conn.getInputStream()) {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int read;
                    int total = 0;
                    final int maxBytes = 2 * 1024 * 1024;
                    while ((read = stream.read(chunk)) != -1) {
                        total += read;
                        if (total > maxBytes) return;
                        buffer.write(chunk, 0, read);
                    }
                    bytes = buffer.toByteArray();
                }
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return;

                int sampleSize = 1;
                while ((bounds.outWidth / sampleSize) > targetPx * 2 || (bounds.outHeight / sampleSize) > targetPx * 2) {
                    sampleSize *= 2;
                }
                BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
                decodeOpts.inSampleSize = sampleSize;
                decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decodeOpts);
                if (bitmap == null) return;
                if (logoCache != null) logoCache.put(cleanUrl, bitmap);
                runOnUiThread(() -> {
                    if (!isFinishing() && cleanUrl.equals(logoView.getTag())) {
                        logoView.setText("");
                        logoView.setBackground(new BitmapDrawable(getResources(), bitmap));
                    }
                });
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private interface MediaRowAction {
        void onPlay(String[] item, TextView playButton);
    }

    private static class MediaRowHolder {
        TextView logo;
        TextView name;
        TextView detail;
        TextView nowNext;
        TextView fav;
        TextView details;
        TextView play;
    }

    private class MediaListAdapter extends BaseAdapter {
        private final ArrayList<String[]> items;
        private final boolean showEpgDetails;
        private final boolean seriesMode;
        private final MediaRowAction customAction;

        MediaListAdapter(ArrayList<String[]> items, boolean showEpgDetails, boolean seriesMode, MediaRowAction customAction) {
            this.items = items;
            this.showEpgDetails = showEpgDetails;
            this.seriesMode = seriesMode;
            this.customAction = customAction;
        }

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            MediaRowHolder holder;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(10), dp(12), dp(10));
                row.setBackground(round(PANEL, 12));
                row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(showEpgDetails ? 100 : 76)));
                row.setFocusable(false);
                row.setClickable(false);

                holder = new MediaRowHolder();
                holder.logo = text("", 17, WHITE, true);
                holder.logo.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams logoParams = params(54, 54);
                logoParams.rightMargin = dp(14);
                row.addView(holder.logo, logoParams);

                LinearLayout info = new LinearLayout(MainActivity.this);
                info.setOrientation(LinearLayout.VERTICAL);
                row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
                holder.name = text("", 16, WHITE, true);
                holder.name.setMaxLines(1);
                info.addView(holder.name);
                holder.detail = text("", 12, MUTED, false);
                holder.detail.setMaxLines(1);
                LinearLayout.LayoutParams subp = params(-1, -2);
                subp.topMargin = dp(4);
                info.addView(holder.detail, subp);

                if (showEpgDetails) {
                    holder.nowNext = text("NOW / NEXT: Open DETAILS for programme information", 11, MUTED, false);
                    holder.nowNext.setMaxLines(1);
                    LinearLayout.LayoutParams ep = params(-1, -2);
                    ep.topMargin = dp(3);
                    info.addView(holder.nowNext, ep);
                }

                holder.fav = actionCard("☆", false);
                holder.fav.setTextSize(23);
                LinearLayout.LayoutParams fp = params(52, 46);
                fp.rightMargin = dp(8);
                row.addView(holder.fav, fp);

                if (showEpgDetails) {
                    holder.details = actionCard("DETAILS", false);
                    holder.details.setTextSize(11);
                    LinearLayout.LayoutParams detailsParams = params(82, 42);
                    detailsParams.rightMargin = dp(6);
                    row.addView(holder.details, detailsParams);
                }

                holder.play = actionCard(seriesMode ? "EPISODES" : "▶  PLAY", true);
                row.addView(holder.play, params(seriesMode ? 112 : 92, 42));

                row.setTag(holder);
                convertView = row;
            } else {
                holder = (MediaRowHolder) convertView.getTag();
            }

            String[] item = items.get(position);
            String name = item[0];
            String detail = item[1];
            String url = item[2];
            String logoUrl = item.length > 3 ? item[3] : "";
            String epgStreamId = (showEpgDetails && item.length > 5) ? item[5] : "";

            holder.name.setText(name);
            holder.detail.setText(detail);
            loadChannelLogo(holder.logo, name, logoUrl, 54);

            holder.fav.setText(favourites.contains(name) ? "★" : "☆");
            holder.fav.setContentDescription("Add " + name + " to favourites");
            holder.fav.setOnClickListener(v -> {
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
                holder.fav.setText(favourites.contains(name) ? "★" : "☆");
            });

            if (holder.details != null) {
                boolean hasStreamId = !epgStreamId.isEmpty();
                holder.details.setVisibility(hasStreamId ? View.VISIBLE : View.GONE);
                if (holder.nowNext != null) {
                    holder.nowNext.setVisibility(hasStreamId ? View.VISIBLE : View.GONE);
                }
                holder.details.setOnClickListener(v -> loadProgrammeDetails(name, epgStreamId));
            }

            if (customAction != null) {
                holder.play.setOnClickListener(v -> customAction.onPlay(item, holder.play));
            } else {
                holder.play.setOnClickListener(v -> playDemo(name, url));
            }
            return convertView;
        }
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

    private boolean lastOpenedFreeTv = false;

    private void showLiveTv() {
        lastOpenedFreeTv = true;
        activeBrowseSection = "FREE TV";
        LinearLayout root = createRoot("FREE TV");

        // Column 2: Free Sources Sidebar
        LinearLayout categoryPane = new LinearLayout(this);
        categoryPane.setOrientation(LinearLayout.VERTICAL);
        categoryPane.setBackgroundColor(GROUP_BG);
        root.addView(categoryPane, new LinearLayout.LayoutParams(dp(215), -1));

        LinearLayout categoryHeader = new LinearLayout(this);
        categoryHeader.setOrientation(LinearLayout.HORIZONTAL);
        categoryHeader.setGravity(Gravity.CENTER_VERTICAL);
        categoryHeader.setPadding(dp(14), dp(12), dp(10), dp(10));
        categoryPane.addView(categoryHeader, params(-1, -2));

        TextView catHeading = text("FREE SOURCES", 12, MUTED, true);
        catHeading.setLetterSpacing(0.10f);
        categoryHeader.addView(catHeading, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView sortChip = text(isSortDescending() ? "Z-A" : "A-Z", 11, WHITE, true);
        sortChip.setPadding(dp(10), dp(5), dp(10), dp(5));
        sortChip.setFocusable(true);
        sortChip.setClickable(true);
        sortChip.setBackground(round(PANEL_LIGHT, 6));
        sortChip.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            sortChip.setBackground(bg);
        });
        categoryHeader.addView(sortChip, params(-2, -2));

        View catTopDiv = new View(this);
        catTopDiv.setBackgroundColor(DIVIDER);
        categoryPane.addView(catTopDiv, params(-1, 1));

        ListView categoryList = new ListView(this);
        categoryList.setDivider(new ColorDrawable(DIVIDER));
        categoryList.setDividerHeight(1);
        categoryList.setItemsCanFocus(false);
        categoryList.setSelector(new ColorDrawable(RED));
        categoryList.setDrawSelectorOnTop(false);
        categoryPane.addView(categoryList, new LinearLayout.LayoutParams(-1, 0, 1f));

        View colDivider = new View(this);
        colDivider.setBackgroundColor(DIVIDER);
        root.addView(colDivider, new LinearLayout.LayoutParams(1, -1));

        // Column 3: Top Health & Channel Info Banner + Channel List
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        LinearLayout infoBanner = new LinearLayout(this);
        infoBanner.setOrientation(LinearLayout.HORIZONTAL);
        infoBanner.setGravity(Gravity.CENTER_VERTICAL);
        infoBanner.setBackgroundColor(PANEL);
        infoBanner.setPadding(dp(16), dp(10), dp(16), dp(10));
        contentPane.addView(infoBanner, params(-1, 102));

        TextView bannerLogo = text("TV", 18, WHITE, true);
        bannerLogo.setGravity(Gravity.CENTER);
        bannerLogo.setBackground(round(PANEL_LIGHT, 8));
        LinearLayout.LayoutParams bLogoParams = params(62, 62);
        bLogoParams.rightMargin = dp(14);
        infoBanner.addView(bannerLogo, bLogoParams);

        LinearLayout bannerCenter = new LinearLayout(this);
        bannerCenter.setOrientation(LinearLayout.VERTICAL);
        infoBanner.addView(bannerCenter, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout bannerTitleRow = new LinearLayout(this);
        bannerTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        bannerTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerCenter.addView(bannerTitleRow, params(-1, -2));

        TextView bannerChannel = text("Loading Free TV…", 18, WHITE, true);
        bannerChannel.setSingleLine(true);
        bannerChannel.setEllipsize(TextUtils.TruncateAt.END);
        bannerTitleRow.addView(bannerChannel, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView bannerSource = text("REDDIT / COMMUNITY", 10, RED, true);
        bannerSource.setPadding(dp(8), dp(2), dp(8), dp(2));
        bannerTitleRow.addView(bannerSource, params(-2, -2));

        TextView bannerHealth = text("Fetching free Canadian & Reddit IPTV playlists…", 13, WHITE, false);
        bannerHealth.setSingleLine(true);
        bannerHealth.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bhParams = params(-1, -2);
        bhParams.topMargin = dp(4);
        bannerCenter.addView(bannerHealth, bhParams);

        TextView statusText = text("Connecting…", 12, MUTED, false);
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stParams = params(-1, -2);
        stParams.topMargin = dp(3);
        bannerCenter.addView(statusText, stParams);

        LinearLayout bannerControls = new LinearLayout(this);
        bannerControls.setOrientation(LinearLayout.VERTICAL);
        bannerControls.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bcParams = params(-2, -2);
        bcParams.leftMargin = dp(12);
        infoBanner.addView(bannerControls, bcParams);

        LinearLayout topBtns = new LinearLayout(this);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        bannerControls.addView(topBtns, params(-2, -2));

        TextView hideInactiveBtn = text("Hide Inactive: ON", 11, WHITE, true);
        hideInactiveBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        hideInactiveBtn.setFocusable(true);
        hideInactiveBtn.setClickable(true);
        hideInactiveBtn.setBackground(round(RED_DARK, 6));
        hideInactiveBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            hideInactiveBtn.setBackground(bg);
        });
        topBtns.addView(hideInactiveBtn, params(-2, -2));

        TextView checkHealthBtn = text("↻  Check Health", 11, WHITE, true);
        checkHealthBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        checkHealthBtn.setFocusable(true);
        checkHealthBtn.setClickable(true);
        checkHealthBtn.setBackground(round(PANEL_LIGHT, 6));
        checkHealthBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            checkHealthBtn.setBackground(bg);
        });
        LinearLayout.LayoutParams chbParams = params(-2, -2);
        chbParams.leftMargin = dp(8);
        topBtns.addView(checkHealthBtn, chbParams);

        TextView demoBtn = text("▶  Demo Streams", 11, MUTED, true);
        demoBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        demoBtn.setFocusable(true);
        demoBtn.setClickable(true);
        demoBtn.setBackground(round(PANEL_LIGHT, 6));
        demoBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            demoBtn.setBackground(bg);
            demoBtn.setTextColor(WHITE);
        });
        LinearLayout.LayoutParams dbParams = params(-2, -2);
        dbParams.topMargin = dp(6);
        bannerControls.addView(demoBtn, dbParams);
        demoBtn.setOnClickListener(v -> showDemoLiveTv());

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        // Column Header Bar
        LinearLayout colHeader = new LinearLayout(this);
        colHeader.setOrientation(LinearLayout.HORIZONTAL);
        colHeader.setGravity(Gravity.CENTER_VERTICAL);
        colHeader.setBackgroundColor(RAIL_BG);
        colHeader.setPadding(dp(14), dp(6), dp(14), dp(6));
        contentPane.addView(colHeader, params(-1, 30));

        colHeader.addView(text("CHANNEL", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1.3f));
        colHeader.addView(text("SOURCE", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 0.9f));
        colHeader.addView(text("HEALTH", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 0.5f));

        View headerDiv = new View(this);
        headerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(headerDiv, params(-1, 1));

        ListView channelList = new ListView(this);
        channelList.setDivider(new ColorDrawable(DIVIDER));
        channelList.setDividerHeight(1);
        channelList.setItemsCanFocus(false);
        channelList.setSelector(new ColorDrawable(RED_DARK));
        channelList.setDrawSelectorOnTop(false);
        contentPane.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        focusFirst(root);

        playlistExecutor.execute(() -> {
            ArrayList<String[]> allChannels = new ArrayList<>();
            java.util.LinkedHashSet<String> seenUrls = new java.util.LinkedHashSet<>();
            int loadedSources = 0;

            for (String[] src : FREE_SOURCES) {
                String srcId = src[0];
                String srcName = src[1];
                String srcUrl = src[2];
                String requiredGroup = src[3];
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) new URL(srcUrl).openConnection();
                    connection.setConnectTimeout(12000);
                    connection.setReadTimeout(15000);
                    connection.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
                    connection.setInstanceFollowRedirects(true);
                    if (connection.getResponseCode() < 200 || connection.getResponseCode() >= 400) continue;
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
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
                                boolean matchesGroup = requiredGroup.isEmpty() || requiredGroup.equalsIgnoreCase(group.trim());
                                if (matchesGroup && !line.isEmpty() && seenUrls.add(line)) {
                                    // [0]=name, [1]=sourceName, [2]=url, [3]=logo, [4]=srcId
                                    allChannels.add(new String[]{name, srcName, line, logo, srcId});
                                }
                                name = null;
                                group = "";
                                logo = "";
                            }
                        }
                    }
                    loadedSources++;
                } catch (Exception ignored) {
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }

            allChannels.sort((a, b) -> compareForSort(a[0], b[0]));
            final int sourceCount = loadedSources;
            runOnUiThread(() -> {
                if (isFinishing() || contentPane.getParent() == null) return;
                if (allChannels.isEmpty()) {
                    bannerChannel.setText("Could not load Free TV playlists");
                    bannerHealth.setText("Check the TV's internet connection and try again.");
                    statusText.setText("0 channels • " + sourceCount + " sources reached");
                    return;
                }

                final String FAV_CAT = "__FAVOURITES__";
                final boolean[] hideInactive = {true};
                final boolean[] sortedDescending = {isSortDescending()};
                final ArrayList<String[]> categoryEntries = new ArrayList<>();
                categoryEntries.add(new String[]{FAV_CAT, "★  Favourites"});
                categoryEntries.add(new String[]{"", "All Free Channels"});
                for (String[] src : FREE_SOURCES) {
                    categoryEntries.add(new String[]{src[0], src[1]});
                }

                String resolvedCat = freeSelectedCategory;
                boolean catExists = false;
                for (String[] ce : categoryEntries) {
                    if (ce[0].equals(resolvedCat)) {
                        catExists = true;
                        break;
                    }
                }
                if (!catExists) resolvedCat = "";
                final String[] selectedCategory = {resolvedCat};

                final ArrayList<String[]> filtered = new ArrayList<>();
                final int[] focusedPos = {0};

                final BaseAdapter categoryAdapter = new BaseAdapter() {
                    @Override public int getCount() { return categoryEntries.size(); }
                    @Override public Object getItem(int position) { return categoryEntries.get(position); }
                    @Override public long getItemId(int position) { return position; }

                    @Override public View getView(int position, View convertView, ViewGroup parent) {
                        CategoryRowHolder holder;
                        if (convertView == null) {
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(dp(14), dp(10), dp(10), dp(10));
                            row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(44)));
                            holder = new CategoryRowHolder();
                            holder.title = text("", 13, WHITE, false);
                            holder.title.setSingleLine(true);
                            holder.title.setEllipsize(TextUtils.TruncateAt.END);
                            row.addView(holder.title, params(-1, -2));
                            row.setTag(holder);
                            convertView = row;
                        } else {
                            holder = (CategoryRowHolder) convertView.getTag();
                        }
                        String[] entry = categoryEntries.get(position);
                        boolean active = entry[0].equals(selectedCategory[0]);
                        convertView.setBackgroundColor(active ? RED_DARK : Color.TRANSPARENT);
                        holder.title.setText(entry[1]);
                        holder.title.setTextColor(active ? WHITE : MUTED);
                        holder.title.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
                        return convertView;
                    }
                };
                categoryList.setAdapter(categoryAdapter);

                final BaseAdapter channelAdapter = new BaseAdapter() {
                    @Override public int getCount() { return filtered.size(); }
                    @Override public Object getItem(int position) { return filtered.get(position); }
                    @Override public long getItemId(int position) { return position; }

                    @Override public View getView(int position, View convertView, ViewGroup parent) {
                        EpgChannelRowHolder holder;
                        if (convertView == null) {
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(dp(14), dp(6), dp(14), dp(6));
                            row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(54)));

                            holder = new EpgChannelRowHolder();
                            LinearLayout chCol = new LinearLayout(MainActivity.this);
                            chCol.setOrientation(LinearLayout.HORIZONTAL);
                            chCol.setGravity(Gravity.CENTER_VERTICAL);
                            row.addView(chCol, new LinearLayout.LayoutParams(0, -2, 1.3f));

                            holder.logo = text("", 12, WHITE, true);
                            holder.logo.setGravity(Gravity.CENTER);
                            LinearLayout.LayoutParams lp = params(38, 38);
                            lp.rightMargin = dp(10);
                            chCol.addView(holder.logo, lp);

                            holder.name = text("", 14, WHITE, true);
                            holder.name.setSingleLine(true);
                            holder.name.setEllipsize(TextUtils.TruncateAt.END);
                            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 1f);
                            np.rightMargin = dp(10);
                            chCol.addView(holder.name, np);

                            holder.now = text("", 12, MUTED, false);
                            holder.now.setSingleLine(true);
                            holder.now.setEllipsize(TextUtils.TruncateAt.END);
                            LinearLayout.LayoutParams srcP = new LinearLayout.LayoutParams(0, -2, 0.9f);
                            srcP.rightMargin = dp(10);
                            row.addView(holder.now, srcP);

                            holder.next = text("", 11, MUTED, true);
                            holder.next.setSingleLine(true);
                            holder.next.setGravity(Gravity.END);
                            row.addView(holder.next, new LinearLayout.LayoutParams(0, -2, 0.5f));

                            row.setTag(holder);
                            convertView = row;
                        } else {
                            holder = (EpgChannelRowHolder) convertView.getTag();
                        }

                        String[] channel = filtered.get(position);
                        String chName = channel[0];
                        String chUrl = channel[2];
                        Integer stateObj = streamHealth.get(chUrl);
                        int health = stateObj == null ? 0 : stateObj;
                        boolean isOffline = health < 0;
                        boolean isPlaying = (!lastPlayedChannelUrl.isEmpty() && chUrl.equals(lastPlayedChannelUrl))
                            || chName.equals(lastPlayedChannelName);
                        boolean isFav = favourites.contains(chName);
                        String prefix = isPlaying ? "▶ " : "";
                        String suffix = isFav ? "  ★" : "";

                        holder.name.setText(prefix + chName + suffix);
                        holder.name.setTextColor(isOffline ? MUTED : (isPlaying ? RED : WHITE));
                        holder.now.setText(channel[1]);
                        if (health > 0) {
                            holder.next.setText("● LIVE");
                            holder.next.setTextColor(GREEN);
                        } else if (health < 0) {
                            holder.next.setText("✕ OFFLINE");
                            holder.next.setTextColor(RED);
                        } else {
                            holder.next.setText("Checking…");
                            holder.next.setTextColor(MUTED);
                        }
                        loadChannelLogo(holder.logo, chName, channel[3], 38);
                        return convertView;
                    }
                };
                channelList.setAdapter(channelAdapter);

                Runnable updateBanner = () -> {
                    int pos = focusedPos[0];
                    if (pos < 0 || pos >= filtered.size()) {
                        bannerChannel.setText("No active channels in this view");
                        bannerSource.setText("");
                        bannerHealth.setText("Try another category or toggle Hide Inactive OFF.");
                        loadChannelLogo(bannerLogo, "TV", "", 62);
                        return;
                    }
                    String[] ch = filtered.get(pos);
                    bannerChannel.setText(ch[0]);
                    bannerSource.setText(ch[1].toUpperCase(Locale.ROOT));
                    loadChannelLogo(bannerLogo, ch[0], ch[3], 62);
                    Integer h = streamHealth.get(ch[2]);
                    if (h != null && h > 0) {
                        bannerHealth.setText("● LIVE — Stream verified active • Press OK to play");
                        bannerHealth.setTextColor(GREEN);
                    } else if (h != null && h < 0) {
                        bannerHealth.setText("✕ OFFLINE — Stream inactive/unreachable (disabled)");
                        bannerHealth.setTextColor(RED);
                    } else {
                        bannerHealth.setText("Checking stream health… • Press OK to play");
                        bannerHealth.setTextColor(MUTED);
                    }
                };

                final java.util.function.BiConsumer<Boolean, Boolean> applyFilter = (restoreSelection, focusChannels) -> {
                    String keepUrl = "";
                    if (!restoreSelection && focusedPos[0] >= 0 && focusedPos[0] < filtered.size()) {
                        keepUrl = filtered.get(focusedPos[0])[2];
                    }
                    filtered.clear();
                    int inactiveInCategory = 0;
                    int activeInCategory = 0;
                    int checkingInCategory = 0;
                    for (String[] channel : allChannels) {
                        boolean matchesCat;
                        if (FAV_CAT.equals(selectedCategory[0])) matchesCat = favourites.contains(channel[0]);
                        else matchesCat = selectedCategory[0].isEmpty() || selectedCategory[0].equals(channel[4]);
                        if (!matchesCat) continue;

                        Integer h = streamHealth.get(channel[2]);
                        if (h != null && h < 0) {
                            inactiveInCategory++;
                            if (hideInactive[0]) continue;
                        } else if (h != null && h > 0) {
                            activeInCategory++;
                        } else {
                            checkingInCategory++;
                        }
                        filtered.add(channel);
                    }
                    channelAdapter.notifyDataSetChanged();
                    categoryAdapter.notifyDataSetChanged();
                    statusText.setText(filtered.size() + " shown • " + activeInCategory + " live • "
                        + inactiveInCategory + (hideInactive[0] ? " inactive removed" : " offline")
                        + (checkingInCategory > 0 ? " • " + checkingInCategory + " checking" : ""));

                    int targetIndex = 0;
                    boolean matched = false;
                    String matchUrl = restoreSelection ? lastPlayedChannelUrl : keepUrl;
                    if (!matchUrl.isEmpty()) {
                        for (int i = 0; i < filtered.size(); i++) {
                            if (filtered.get(i)[2].equals(matchUrl)) {
                                targetIndex = i;
                                matched = true;
                                break;
                            }
                        }
                    }
                    if (!matched && restoreSelection && !lastPlayedChannelName.isEmpty()) {
                        for (int i = 0; i < filtered.size(); i++) {
                            if (filtered.get(i)[0].equals(lastPlayedChannelName)) {
                                targetIndex = i;
                                matched = true;
                                break;
                            }
                        }
                    }
                    if (!matched && restoreSelection && freeLastChannelIndex >= 0 && freeLastChannelIndex < filtered.size()) {
                        targetIndex = freeLastChannelIndex;
                    } else if (!matched && !restoreSelection && focusedPos[0] >= 0 && focusedPos[0] < filtered.size()) {
                        targetIndex = focusedPos[0];
                    }

                    focusedPos[0] = filtered.isEmpty() ? -1 : targetIndex;
                    updateBanner.run();
                    if (!filtered.isEmpty() && (restoreSelection || focusChannels)) {
                        final int selectIdx = targetIndex;
                        channelList.post(() -> {
                            if (isFinishing() || contentPane.getParent() == null || filtered.isEmpty()) return;
                            int clamped = Math.max(0, Math.min(selectIdx, filtered.size() - 1));
                            channelList.setSelectionFromTop(clamped, dp(140));
                            if (focusChannels) channelList.requestFocus();
                        });
                    }
                };

                final Handler uiRefreshHandler = new Handler(Looper.getMainLooper());
                final boolean[] refreshScheduled = {false};
                Runnable scheduleRefresh = () -> {
                    if (refreshScheduled[0]) return;
                    refreshScheduled[0] = true;
                    uiRefreshHandler.postDelayed(() -> {
                        refreshScheduled[0] = false;
                        if (!isFinishing() && contentPane.getParent() != null) applyFilter.accept(false, false);
                    }, 350);
                };

                Runnable runHealthMonitor = () -> {
                    ArrayList<String> toCheck = new ArrayList<>();
                    for (String[] channel : allChannels) {
                        if (!streamHealth.containsKey(channel[2])) toCheck.add(channel[2]);
                    }
                    for (String url : toCheck) {
                        healthExecutor.execute(() -> {
                            boolean ok = probeStreamHealth(url);
                            streamHealth.put(url, ok ? 1 : -1);
                            runOnUiThread(scheduleRefresh);
                        });
                    }
                };

                categoryList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        if (!categoryList.hasFocus()) return;
                        if (position < 0 || position >= categoryEntries.size()) return;
                        String catId = categoryEntries.get(position)[0];
                        if (catId.equals(selectedCategory[0])) return;
                        selectedCategory[0] = catId;
                        freeSelectedCategory = catId;
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                            .putString("free_selected_category", catId).apply();
                        focusedPos[0] = 0;
                        applyFilter.accept(false, false);
                    }
                    @Override public void onNothingSelected(AdapterView<?> parent) { }
                });

                categoryList.setOnItemClickListener((parent, view, position, id) -> {
                    String catId = categoryEntries.get(position)[0];
                    selectedCategory[0] = catId;
                    freeSelectedCategory = catId;
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putString("free_selected_category", catId).apply();
                    focusedPos[0] = 0;
                    applyFilter.accept(false, true);
                });

                channelList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        focusedPos[0] = position;
                        updateBanner.run();
                    }
                    @Override public void onNothingSelected(AdapterView<?> parent) { }
                });

                channelList.setOnItemClickListener((parent, view, position, id) -> {
                    if (position < 0 || position >= filtered.size()) return;
                    String[] ch = filtered.get(position);
                    Integer h = streamHealth.get(ch[2]);
                    if (h != null && h < 0) {
                        Toast.makeText(MainActivity.this, "This stream is currently offline/inactive.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    freeLastChannelIndex = position;
                    playDemo(ch[0], ch[2]);
                });

                channelList.setOnItemLongClickListener((parent, view, position, id) -> {
                    if (position < 0 || position >= filtered.size()) return false;
                    String[] ch = filtered.get(position);
                    String chName = ch[0];
                    String chUrl = ch[2];
                    boolean isFav = favourites.contains(chName);
                    Integer h = streamHealth.get(chUrl);
                    String[] options = new String[]{
                        (h != null && h < 0) ? "▶  Try Playing Anyway" : "▶  Play " + chName,
                        isFav ? "☆  Remove from My List" : "★  Add to My List",
                        "↻  Re-check Stream Health"
                    };
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(chName)
                        .setItems(options, (dialog, which) -> {
                            if (which == 0) {
                                freeLastChannelIndex = position;
                                playDemo(chName, chUrl);
                            } else if (which == 1) {
                                if (isFav) {
                                    favourites.remove(chName);
                                    favouriteUrls.remove(chName);
                                } else {
                                    favourites.add(chName);
                                    favouriteUrls.put(chName, chUrl);
                                }
                                getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                                    .putStringSet("favourites", new LinkedHashSet<>(favourites))
                                    .putString("url_" + chName, favourites.contains(chName) ? chUrl : "")
                                    .apply();
                                applyFilter.accept(false, false);
                            } else if (which == 2) {
                                streamHealth.remove(chUrl);
                                applyFilter.accept(false, false);
                                healthExecutor.execute(() -> {
                                    boolean ok = probeStreamHealth(chUrl);
                                    streamHealth.put(chUrl, ok ? 1 : -1);
                                    runOnUiThread(scheduleRefresh);
                                });
                            }
                        })
                        .setNegativeButton("CLOSE", null)
                        .show();
                    return true;
                });

                categoryList.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !filtered.isEmpty()) {
                        channelList.requestFocus();
                        return true;
                    }
                    return false;
                });
                channelList.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        int catIdx = 0;
                        for (int i = 0; i < categoryEntries.size(); i++) {
                            if (categoryEntries.get(i)[0].equals(selectedCategory[0])) {
                                catIdx = i;
                                break;
                            }
                        }
                        categoryList.setSelectionFromTop(catIdx, dp(140));
                        categoryList.requestFocus();
                        return true;
                    }
                    return false;
                });

                hideInactiveBtn.setOnClickListener(v -> {
                    hideInactive[0] = !hideInactive[0];
                    hideInactiveBtn.setText(hideInactive[0] ? "Hide Inactive: ON" : "Hide Inactive: OFF");
                    applyFilter.accept(false, false);
                });

                checkHealthBtn.setOnClickListener(v -> {
                    for (String[] ch : allChannels) streamHealth.remove(ch[2]);
                    applyFilter.accept(false, false);
                    runHealthMonitor.run();
                });

                sortChip.setOnClickListener(v -> {
                    boolean descendingNow = !isSortDescending();
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putBoolean("sort_descending", descendingNow).apply();
                    sortChip.setText(descendingNow ? "Z-A" : "A-Z");
                    if (sortedDescending[0] == descendingNow) return;
                    statusText.setText("Sorting…");
                    playlistExecutor.execute(() -> {
                        allChannels.sort((a, b) -> compareForSort(a[0], b[0]));
                        runOnUiThread(() -> {
                            if (isFinishing() || contentPane.getParent() == null) return;
                            sortedDescending[0] = descendingNow;
                            applyFilter.accept(true, false);
                        });
                    });
                });

                int initialCatIdx = 0;
                for (int i = 0; i < categoryEntries.size(); i++) {
                    if (categoryEntries.get(i)[0].equals(selectedCategory[0])) {
                        initialCatIdx = i;
                        break;
                    }
                }
                final int scrollCatIdx = initialCatIdx;
                categoryList.post(() -> {
                    if (!isFinishing() && categoryPane.getParent() != null) {
                        categoryList.setSelectionFromTop(scrollCatIdx, dp(140));
                    }
                });
                applyFilter.accept(true, true);
                runHealthMonitor.run();
            });
        });
    }

    private boolean probeStreamHealth(String streamUrl) {
        if (streamUrl == null || streamUrl.trim().isEmpty()) return false;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(streamUrl).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 400) return true;
            if (code == 403 || code == 405 || code == 501) {
                conn.disconnect();
                conn = (HttpURLConnection) new URL(streamUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(4500);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
                int getCode = conn.getResponseCode();
                if (getCode >= 200 && getCode < 400) {
                    try (java.io.InputStream is = conn.getInputStream()) {
                        return is.read() != -1;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void showDemoLiveTv() {
        showCatalog("DEMO", "Demo channels", "Public playback samples used as a fallback. These are not broadcast TV channels.",
            new String[][] {
                {"Big Buck Bunny • Test Channel", "HLS playback sample • On demand", BBB},
                {"Unified Streaming • Live Test", "Live test signal • Availability may vary", LIVE_TEST}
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
        showProviderChannelsWorkspace("GUIDE");
    }

    private void loadGuidePairCompact(TextView nowView, TextView nextView, String streamId) {
        if (streamId == null || streamId.isEmpty()) {
            nowView.setText("No programme data");
            nextView.setText("");
            return;
        }
        nowView.setTag(streamId);
        nextView.setTag(streamId);
        String[] cached = epgCache.get(streamId);
        if (cached != null) {
            nowView.setText(cached[0]);
            nextView.setText(cached[1]);
            return;
        }
        nowView.setText("Loading…");
        nextView.setText("");
        epgExecutor.execute(() -> {
            if (!streamId.equals(nowView.getTag())) return;
            String nowTitle = "No information";
            String nextTitle = "";
            String nowTime = "";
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
                    if (current != null) {
                        nowTitle = decodeEpgText(current.optString("title", "No information"));
                        String s = epgTime(current, "start", "start_timestamp");
                        String e = epgTime(current, "end", "stop_timestamp");
                        if (!s.isEmpty() || !e.isEmpty()) nowTime = s + (s.isEmpty() || e.isEmpty() ? "" : " - ") + e;
                    }
                    if (next != null) {
                        nextTitle = decodeEpgText(next.optString("title", ""));
                    }
                }
            } catch (Exception ignored) { }
            epgCache.put(streamId, new String[]{nowTitle, nextTitle, nowTime});
            final String nowResult = nowTitle;
            final String nextResult = nextTitle;
            runOnUiThread(() -> {
                if (isFinishing() || !streamId.equals(nowView.getTag())) return;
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
            try (JsonWriter writer = new JsonWriter(new java.io.BufferedWriter(new java.io.FileWriter(temp)))) {
                writer.beginArray();
                for (String[] item : items) {
                    writer.beginObject();
                    writer.name("name").value(item[0]);
                    writer.name("category").value(item[1]);
                    writer.name("logo").value(item[3]);
                    writer.name("extension").value(item[4]);
                    writer.name("id").value(item.length > 5 ? item[5] : (series ? item[2] : ""));
                    writer.endObject();
                }
                writer.endArray();
                writer.flush();
            }
            if (target.exists() && !target.delete()) return false;
            return temp.renameTo(target);
        } catch (Exception ignored) {
            if (temp.exists()) temp.delete();
            return false;
        }
    }

    private boolean readMediaCatalogCache(ArrayList<String[]> items, boolean series) {
        java.io.File file = mediaCatalogCacheFile(series); if (!file.exists()) return false;
        try (JsonReader reader = new JsonReader(new java.io.BufferedReader(new java.io.FileReader(file)))) {
            reader.setLenient(true);
            String moviePrefix = providerServer + "/movie/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/";
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray();
                while (reader.hasNext()) {
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                    String id = "";
                    String name = "Untitled";
                    String category = "";
                    String logo = "";
                    String ext = "mp4";
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String key = reader.nextName();
                        if ("id".equals(key)) id = readJsonScalar(reader);
                        else if ("name".equals(key)) {
                            String val = readJsonScalar(reader);
                            if (!val.isEmpty()) name = val;
                        } else if ("category".equals(key)) category = readJsonScalar(reader);
                        else if ("logo".equals(key)) logo = readJsonScalar(reader);
                        else if ("extension".equals(key)) {
                            String val = readJsonScalar(reader);
                            if (!val.isEmpty()) ext = val;
                        } else reader.skipValue();
                    }
                    reader.endObject();
                    if (id.isEmpty()) continue;
                    String url = series ? id : moviePrefix + id + "." + ext;
                    items.add(new String[]{name, category, url, logo, ext, id});
                }
                reader.endArray();
            }
            return !items.isEmpty();
        } catch (Exception e) { items.clear(); return false; }
    }

    private String lastOpenedSeriesId = "";

    private void loadProviderCatalog(boolean series) {
        String section = series ? "SERIES" : "MOVIES";
        activeBrowseSection = section;
        LinearLayout root = createRoot(section);
        LinearLayout page = pageContainer(root);
        TextView status = text("Loading provider catalogue…", 15, MUTED, false);
        LinearLayout.LayoutParams sp = params(-1, -2);
        sp.topMargin = dp(18);
        page.addView(status, sp);
        setContentView(root);
        focusFirst(root);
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
                    String moviePrefix = providerServer + "/movie/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/";
                    HttpURLConnection conn = openHttpGet(providerServer + "/player_api.php" + credentials + "&action=" + action);
                    try (JsonReader reader = new JsonReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        reader.setLenient(true);
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                            reader.beginArray();
                            while (reader.hasNext()) {
                                if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                                String id = "";
                                String name = series ? "Unnamed series" : "Unnamed movie";
                                String category = "";
                                String logo = "";
                                String ext = "mp4";
                                reader.beginObject();
                                while (reader.hasNext()) {
                                    String key = reader.nextName();
                                    if ((series ? "series_id" : "stream_id").equals(key)) id = readJsonScalar(reader);
                                    else if ("name".equals(key)) {
                                        String val = readJsonScalar(reader);
                                        if (!val.isEmpty()) name = val;
                                    } else if ("category_id".equals(key)) category = readJsonScalar(reader);
                                    else if ((series ? "cover" : "stream_icon").equals(key)) logo = readJsonScalar(reader);
                                    else if ("container_extension".equals(key)) {
                                        String val = readJsonScalar(reader);
                                        if (!val.isEmpty() && !"null".equalsIgnoreCase(val)) ext = val;
                                    } else reader.skipValue();
                                }
                                reader.endObject();
                                if (id.isEmpty()) continue;
                                String url = series ? id : moviePrefix + id + "." + ext;
                                items.add(new String[]{name, category, url, logo, ext, id});
                            }
                            reader.endArray();
                        }
                    } finally {
                        conn.disconnect();
                    }
                    if (writeMediaCatalogCache(items, series)) {
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                            .putLong(series ? "series_catalog_saved_at" : "movies_catalog_saved_at", System.currentTimeMillis()).apply();
                    }
                }
            } catch (Exception e) {
                problem = safeError(e);
            }
            if (problem == null) items.sort((a, b) -> compareForSort(a[0], b[0]));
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

                final ArrayList<String[]> displayItems = new ArrayList<>(items.size());
                for (String[] item : items) {
                    String category = item[1].isEmpty() ? "Provider catalogue" : "Category ID: " + item[1];
                    displayItems.add(new String[]{item[0], category, item[2], item[3]});
                }

                final MediaListAdapter adapter = new MediaListAdapter(displayItems, false, series,
                    series ? (item, btn) -> {
                        lastOpenedSeriesId = item[2];
                        loadSeriesEpisodes(item[0], item[2]);
                    } : null);

                addSortControl(page, () -> {
                    playlistExecutor.execute(() -> {
                        displayItems.sort((a, b) -> compareForSort(a[0], b[0]));
                        runOnUiThread(() -> {
                            if (!isFinishing() && page.getParent() != null) adapter.notifyDataSetChanged();
                        });
                    });
                });

                ListView listView = createChannelListView();
                LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(-1, 0, 1f);
                listParams.topMargin = dp(8);
                page.addView(listView, listParams);
                listView.setAdapter(adapter);

                int targetIdx = 0;
                String matchTarget = series ? lastOpenedSeriesId : lastPlayedChannelUrl;
                if (!matchTarget.isEmpty()) {
                    for (int i = 0; i < displayItems.size(); i++) {
                        if (displayItems.get(i)[2].equals(matchTarget)) {
                            targetIdx = i;
                            break;
                        }
                    }
                }
                final int finalIdx = targetIdx;
                listView.post(() -> {
                    if (!isFinishing() && page.getParent() != null && !displayItems.isEmpty()) {
                        listView.setSelectionFromTop(finalIdx, dp(120));
                        listView.requestFocus();
                    }
                });
            });
        });
    }

    private void loadSeriesEpisodes(String seriesName, String seriesId) {
        lastOpenedSeriesId = seriesId;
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
        showCatalog("FAVOURITES", "My List",
            items.isEmpty() ? "Nothing saved yet. Long-press OK on any channel to add it to My List." : items.size() + " saved channels and videos",
            items.toArray(new String[0][]));
    }

    private void showCatalog(String section, String heading, String subtitle, String[][] initialItems) {
        activeBrowseSection = section;
        LinearLayout root = createRoot(section);
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        final ArrayList<String[]> listItems = new ArrayList<>();
        java.util.Collections.addAll(listItems, initialItems);
        listItems.sort((a, b) -> compareForSort(a[0], b[0]));

        // Compact Top Banner matching the Live TV / TV Guide header
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackgroundColor(PANEL);
        banner.setPadding(dp(18), dp(14), dp(18), dp(14));
        contentPane.addView(banner, params(-1, 86));

        LinearLayout bannerText = new LinearLayout(this);
        bannerText.setOrientation(LinearLayout.VERTICAL);
        banner.addView(bannerText, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerText.addView(titleRow, params(-1, -2));

        TextView titleView = text(heading, 20, WHITE, true);
        titleRow.addView(titleView);
        if (!"FAVOURITES".equals(section)) {
            TextView badge = text("DEMO", 10, RED, true);
            badge.setPadding(dp(10), dp(2), dp(8), dp(2));
            titleRow.addView(badge);
        }

        TextView subView = text(subtitle, 12, MUTED, false);
        subView.setSingleLine(true);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp = params(-1, -2);
        sp.topMargin = dp(4);
        bannerText.addView(subView, sp);

        TextView sortChip = text(isSortDescending() ? "↕  Z-A" : "↕  A-Z", 12, WHITE, true);
        sortChip.setPadding(dp(12), dp(6), dp(12), dp(6));
        sortChip.setFocusable(true);
        sortChip.setClickable(true);
        sortChip.setBackground(round(PANEL_LIGHT, 6));
        sortChip.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            sortChip.setBackground(bg);
        });
        banner.addView(sortChip, params(-2, -2));

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        // Column Header Bar
        LinearLayout colHeader = new LinearLayout(this);
        colHeader.setOrientation(LinearLayout.HORIZONTAL);
        colHeader.setGravity(Gravity.CENTER_VERTICAL);
        colHeader.setBackgroundColor(RAIL_BG);
        colHeader.setPadding(dp(16), dp(6), dp(16), dp(6));
        contentPane.addView(colHeader, params(-1, 30));
        colHeader.addView(text("CHANNEL / TITLE", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1.3f));
        colHeader.addView(text("SOURCE", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 0.7f));

        View headerDiv = new View(this);
        headerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(headerDiv, params(-1, 1));

        if (listItems.isEmpty()) {
            TextView empty = text("Nothing saved yet. Long-press OK on any channel to add it to My List.", 14, MUTED, false);
            empty.setPadding(dp(18), dp(20), dp(18), dp(20));
            contentPane.addView(empty, params(-1, -2));
            setContentView(root);
            focusFirst(root);
            return;
        }

        ListView listView = new ListView(this);
        listView.setDivider(new ColorDrawable(DIVIDER));
        listView.setDividerHeight(1);
        listView.setItemsCanFocus(false);
        listView.setSelector(new ColorDrawable(RED_DARK));
        listView.setDrawSelectorOnTop(false);
        contentPane.addView(listView, new LinearLayout.LayoutParams(-1, 0, 1f));

        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return listItems.size(); }
            @Override public Object getItem(int position) { return listItems.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                EpgChannelRowHolder holder;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(16), dp(6), dp(16), dp(6));
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(54)));

                    holder = new EpgChannelRowHolder();
                    LinearLayout titleCol = new LinearLayout(MainActivity.this);
                    titleCol.setOrientation(LinearLayout.HORIZONTAL);
                    titleCol.setGravity(Gravity.CENTER_VERTICAL);
                    row.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1.3f));

                    holder.logo = text("", 12, WHITE, true);
                    holder.logo.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams lp = params(38, 38);
                    lp.rightMargin = dp(10);
                    titleCol.addView(holder.logo, lp);

                    holder.name = text("", 14, WHITE, true);
                    holder.name.setSingleLine(true);
                    holder.name.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 1f);
                    np.rightMargin = dp(10);
                    titleCol.addView(holder.name, np);

                    holder.now = text("", 12, MUTED, false);
                    holder.now.setSingleLine(true);
                    holder.now.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(holder.now, new LinearLayout.LayoutParams(0, -2, 0.7f));

                    row.setTag(holder);
                    convertView = row;
                } else {
                    holder = (EpgChannelRowHolder) convertView.getTag();
                }

                String[] item = listItems.get(position);
                String name = item[0];
                boolean isPlaying = (!lastPlayedChannelUrl.isEmpty() && item[2].equals(lastPlayedChannelUrl))
                    || name.equals(lastPlayedChannelName);
                boolean isFav = favourites.contains(name);
                String prefix = isPlaying ? "▶ " : "";
                String suffix = isFav ? "  ★" : "";
                holder.name.setText(prefix + name + suffix);
                holder.name.setTextColor(isPlaying ? RED : WHITE);
                holder.now.setText(item[1]);
                loadChannelLogo(holder.logo, name, item.length > 3 ? item[3] : "", 38);
                return convertView;
            }
        };
        listView.setAdapter(adapter);

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < listItems.size()) {
                catalogLastIndex = position;
                String[] item = listItems.get(position);
                playDemo(item[0], item[2]);
            }
        });

        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= listItems.size()) return false;
            String[] item = listItems.get(position);
            String name = item[0];
            String url = item[2];
            boolean isFav = favourites.contains(name);
            String[] options = new String[]{
                "▶  Play " + name,
                isFav ? "☆  Remove from My List" : "★  Add to My List"
            };
            new AlertDialog.Builder(MainActivity.this)
                .setTitle(name)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        catalogLastIndex = position;
                        playDemo(name, url);
                    } else if (which == 1) {
                        if (isFav) {
                            favourites.remove(name);
                            favouriteUrls.remove(name);
                            if ("FAVOURITES".equals(section)) listItems.remove(position);
                        } else {
                            favourites.add(name);
                            favouriteUrls.put(name, url);
                        }
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                            .putStringSet("favourites", new LinkedHashSet<>(favourites))
                            .putString("url_" + name, favourites.contains(name) ? url : "")
                            .apply();
                        if ("FAVOURITES".equals(section)) {
                            subView.setText(listItems.isEmpty()
                                ? "Nothing saved yet. Long-press OK on any channel to add it to My List."
                                : listItems.size() + " saved channels and videos");
                        }
                        adapter.notifyDataSetChanged();
                    }
                })
                .setNegativeButton("CLOSE", null)
                .show();
            return true;
        });

        sortChip.setOnClickListener(v -> {
            boolean descending = !isSortDescending();
            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                .putBoolean("sort_descending", descending).apply();
            sortChip.setText(descending ? "↕  Z-A" : "↕  A-Z");
            listItems.sort((a, b) -> compareForSort(a[0], b[0]));
            adapter.notifyDataSetChanged();
        });

        int targetIdx = 0;
        boolean matched = false;
        if (!lastPlayedChannelUrl.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                if (listItems.get(i)[2].equals(lastPlayedChannelUrl)) {
                    targetIdx = i;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched && !lastPlayedChannelName.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                if (listItems.get(i)[0].equals(lastPlayedChannelName)) {
                    targetIdx = i;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched && catalogLastIndex >= 0 && catalogLastIndex < listItems.size()) {
            targetIdx = catalogLastIndex;
        }
        final int finalTargetIdx = targetIdx;
        setContentView(root);
        listView.post(() -> {
            if (!isFinishing() && contentPane.getParent() != null && !listItems.isEmpty()) {
                listView.setSelectionFromTop(finalTargetIdx, dp(140));
                listView.requestFocus();
            }
        });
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
        loadChannelLogo(logoFallback, name, logoUrl, 54);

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

    private void stopPlayerOverlayAutoHide() {
        if (playerOverlayHandler != null && playerOverlayAutoHide != null) {
            playerOverlayHandler.removeCallbacks(playerOverlayAutoHide);
        }
        playerOverlayAutoHide = null;
        playerOverlayHandler = null;
    }

    private void resetPlayerOverlayAutoHide() {
        stopPlayerOverlayAutoHide();
        if (playerOverlay == null || playerOverlay.getVisibility() != View.VISIBLE) return;
        playerOverlayHandler = new Handler(Looper.getMainLooper());
        playerOverlayAutoHide = this::hidePlayerOverlay;
        playerOverlayHandler.postDelayed(playerOverlayAutoHide, 10000L);
    }

    private void showPlayerOverlay() {
        if (playerOverlay == null) return;
        if (playerOverlayRebuilder != null) playerOverlayRebuilder.run();
        playerOverlay.setVisibility(View.VISIBLE);
        if (playerOverlayFocusDefault != null) playerOverlayFocusDefault.run();
        resetPlayerOverlayAutoHide();
    }

    private void hidePlayerOverlay() {
        stopPlayerOverlayAutoHide();
        if (playerOverlay != null) playerOverlay.setVisibility(View.GONE);
        if (playerOverlayRootFrame != null) playerOverlayRootFrame.requestFocus();
    }

    private TextView overlayPill(String label, int restColor, int strokeColor, int maxWidthDp) {
        TextView view = text(label, 12, WHITE, true);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        if (maxWidthDp > 0) view.setMaxWidth(dp(maxWidthDp));
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(14), dp(8), dp(14), dp(8));
        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setClickable(true);
        GradientDrawable restBg = round(restColor, 8);
        restBg.setStroke(dp(1), strokeColor);
        view.setBackground(restBg);
        view.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable bg = round(focused ? RED : restColor, 8);
            bg.setStroke(dp(focused ? 2 : 1), focused ? WHITE : strokeColor);
            view.setBackground(bg);
            if (focused) resetPlayerOverlayAutoHide();
        });
        return view;
    }

    private void releaseActivePlayer() {
        stopPlaybackWatchdog();
        stopPlayerOverlayAutoHide();
        playbackWatchdogStarter = null;
        playerPausedByLifecycle = false;
        playerOverlay = null;
        playerOverlayRootFrame = null;
        playerOverlayFocusDefault = null;
        playerOverlayRebuilder = null;
        ignoreNextOkKeyUp = false;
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
        exitPlayerToTarget(activeBrowseSection);
    }

    private void exitPlayerToTarget(String targetSection) {
        playerOpen = false;
        releaseActivePlayer();
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if ("HOME".equals(targetSection)) showHome();
        else if ("GUIDE".equals(targetSection)) showTvGuide();
        else if ("FREE TV".equals(targetSection)) showLiveTv();
        else if ("DEMO".equals(targetSection)) showDemoLiveTv();
        else if ("FAVOURITES".equals(targetSection)) showFavourites();
        else if ("MOVIES".equals(targetSection)) showMovies();
        else if ("SERIES".equals(targetSection)) showSeries();
        else if ("LIVE TV".equals(targetSection)) {
            if (!providerServer.isEmpty() && !providerUser.isEmpty()) showProviderLiveTv();
            else showLiveTv();
        } else if (lastOpenedFreeTv) {
            showLiveTv();
        } else if (!providerServer.isEmpty() && !providerUser.isEmpty()) {
            showProviderLiveTv();
        } else {
            showHome();
        }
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
        lastPlayedChannelUrl = url == null ? "" : url;
        if (recoveryStage == 0) recordRecentChannel(title, url);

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
        frame.setFocusable(true);
        frame.setFocusableInTouchMode(true);
        PlayerView playerView;
        if (compatMode) {
            playerView = (PlayerView) getLayoutInflater().inflate(R.layout.player_view_texture, frame, false);
        } else {
            playerView = new PlayerView(this);
        }
        activePlayerView = playerView;
        playerView.setPlayer(player);
        playerView.setUseController(false);
        playerView.setFocusable(false);
        playerView.setFocusableInTouchMode(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
        playerView.setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setBackgroundColor(Color.BLACK);
        playerView.setKeepScreenOn(true);
        frame.addView(playerView, new FrameLayout.LayoutParams(-1, -1));

        // Transparent bottom quick-access menu triggered by OK button
        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable overlayBg = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.argb(170, 10, 12, 16), Color.argb(232, 10, 12, 16)}
        );
        overlay.setBackground(overlayBg);
        overlay.setClickable(true);
        overlay.setVisibility(View.GONE);

        View topAccent = new View(this);
        topAccent.setBackgroundColor(Color.argb(75, 255, 255, 255));
        overlay.addView(topAccent, params(-1, 1));

        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRow.setPadding(dp(18), dp(8), dp(18), dp(4));
        overlay.addView(infoRow, params(-1, -2));

        TextView nowPlayingLabel = text("▶  " + title, 13, WHITE, true);
        nowPlayingLabel.setSingleLine(true);
        nowPlayingLabel.setEllipsize(TextUtils.TruncateAt.END);
        infoRow.addView(nowPlayingLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView hintLabel = text("RECENT CHANNELS  •  BACK TO HIDE", 10, MUTED, true);
        infoRow.addView(hintLabel, params(-2, -2));

        HorizontalScrollView barScroll = new HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setFocusable(false);
        overlay.addView(barScroll, params(-1, -2));

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setPadding(dp(18), dp(6), dp(18), dp(14));
        barScroll.addView(barRow, params(-2, -2));

        int navRest = Color.argb(185, 35, 42, 53);
        int navStroke = Color.argb(80, 255, 255, 255);
        TextView menuBtn = overlayPill("☰  Menu", navRest, navStroke, 0);
        LinearLayout.LayoutParams menuLp = params(-2, 38);
        menuLp.rightMargin = dp(8);
        barRow.addView(menuBtn, menuLp);
        menuBtn.setOnClickListener(v -> exitPlayerToTarget("HOME"));

        TextView guideBtn = overlayPill("▦  TV Guide", navRest, navStroke, 0);
        LinearLayout.LayoutParams guideLp = params(-2, 38);
        guideLp.rightMargin = dp(10);
        barRow.addView(guideBtn, guideLp);
        guideBtn.setOnClickListener(v -> exitPlayerToTarget("GUIDE"));

        View sep = new View(this);
        sep.setBackgroundColor(Color.argb(85, 255, 255, 255));
        LinearLayout.LayoutParams sepLp = params(1, 24);
        sepLp.rightMargin = dp(10);
        barRow.addView(sep, sepLp);

        LinearLayout recentContainer = new LinearLayout(this);
        recentContainer.setOrientation(LinearLayout.HORIZONTAL);
        recentContainer.setGravity(Gravity.CENTER_VERTICAL);
        barRow.addView(recentContainer, params(-2, -2));

        final String currentUrl = url == null ? "" : url;
        Runnable rebuildRecentChips = () -> {
            recentContainer.removeAllViews();
            if (recentChannels.isEmpty()) {
                TextView emptyRecent = text("No recent channels", 12, MUTED, false);
                emptyRecent.setPadding(dp(8), dp(6), dp(8), dp(6));
                recentContainer.addView(emptyRecent, params(-2, -2));
                return;
            }
            for (String[] recent : recentChannels) {
                String rTitle = recent[0];
                String rUrl = recent[1];
                boolean isCurrent = rUrl.equals(currentUrl);
                int rest = isCurrent ? Color.argb(205, 72, 22, 28) : Color.argb(175, 24, 29, 38);
                int stroke = isCurrent ? RED : Color.argb(65, 255, 255, 255);
                TextView chip = overlayPill((isCurrent ? "▶  " : "") + rTitle, rest, stroke, 190);
                LinearLayout.LayoutParams cp = params(-2, 38);
                cp.rightMargin = dp(8);
                recentContainer.addView(chip, cp);
                chip.setOnClickListener(v -> {
                    if (rUrl.equals(currentUrl)) {
                        hidePlayerOverlay();
                    } else {
                        playDemo(rTitle, rUrl, 0);
                    }
                });
            }
            TextView clearBtn = overlayPill("✕  Clear", Color.argb(190, 72, 22, 28), Color.argb(180, 220, 48, 58), 0);
            recentContainer.addView(clearBtn, params(-2, 38));
            clearBtn.setOnClickListener(v -> {
                clearRecentChannels();
                if (playerOverlayRebuilder != null) playerOverlayRebuilder.run();
                menuBtn.requestFocus();
                resetPlayerOverlayAutoHide();
                Toast.makeText(MainActivity.this, "Recent channels cleared", Toast.LENGTH_SHORT).show();
            });
        };

        playerOverlay = overlay;
        playerOverlayRootFrame = frame;
        playerOverlayRebuilder = rebuildRecentChips;
        playerOverlayFocusDefault = () -> menuBtn.post(menuBtn::requestFocus);
        rebuildRecentChips.run();

        frame.addView(overlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        frame.setOnClickListener(v -> {
            if (overlay.getVisibility() == View.VISIBLE) hidePlayerOverlay();
            else showPlayerOverlay();
        });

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
        frame.requestFocus();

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
                if (url != null && !url.isEmpty()) streamHealth.put(url, -1);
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

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (playerOpen && playerOverlay != null) {
            int keyCode = event.getKeyCode();
            boolean isOkOrMenu = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                || keyCode == KeyEvent.KEYCODE_MENU;
            if (ignoreNextOkKeyUp && isOkOrMenu) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    ignoreNextOkKeyUp = false;
                }
                return true;
            }
            if (playerOverlay.getVisibility() != View.VISIBLE) {
                if (isOkOrMenu && event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0) {
                        ignoreNextOkKeyUp = true;
                        showPlayerOverlay();
                    }
                    return true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_DOWN) {
                resetPlayerOverlayAutoHide();
                if (keyCode == KeyEvent.KEYCODE_MENU && event.getRepeatCount() == 0) {
                    hidePlayerOverlay();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        playbackLog("NAV onBackPressed playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null));
        if (playerOpen) {
            if (playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                hidePlayerOverlay();
                return;
            }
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
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(1), dp(1), dp(1), dp(1));
        GradientDrawable cardBg = round(RAIL_BG, 14);
        cardBg.setStroke(dp(1), DIVIDER);
        card.setBackground(cardBg);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(14), dp(20), dp(14));
        GradientDrawable headerBg = new GradientDrawable();
        headerBg.setColor(PANEL);
        float r = dp(13);
        headerBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        header.setBackground(headerBg);
        card.addView(header, params(-1, -2));

        TextView iconBadge = text("⏻", 14, RED, true);
        iconBadge.setGravity(Gravity.CENTER);
        GradientDrawable iconBg = round(RED_DARK, 8);
        iconBg.setStroke(dp(1), RED);
        iconBadge.setBackground(iconBg);
        LinearLayout.LayoutParams iconParams = params(32, 32);
        iconParams.rightMargin = dp(12);
        header.addView(iconBadge, iconParams);

        LinearLayout headerText = new LinearLayout(this);
        headerText.setOrientation(LinearLayout.VERTICAL);
        header.addView(headerText, new LinearLayout.LayoutParams(0, -2, 1f));

        headerText.addView(text("Exit Canadian IPTV?", 17, WHITE, true));

        android.text.SpannableString brandTag = new android.text.SpannableString("CANADIAN IPTV");
        brandTag.setSpan(new android.text.style.ForegroundColorSpan(MUTED), 0, 9, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        brandTag.setSpan(new android.text.style.ForegroundColorSpan(RED), 9, brandTag.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView brandView = text("", 10, MUTED, true);
        brandView.setText(brandTag);
        brandView.setLetterSpacing(0.05f);
        LinearLayout.LayoutParams brandParams = params(-1, -2);
        brandParams.topMargin = dp(2);
        headerText.addView(brandView, brandParams);

        View headerDivider = new View(this);
        headerDivider.setBackgroundColor(DIVIDER);
        card.addView(headerDivider, params(-1, 1));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(16), dp(20), dp(18));
        card.addView(body, params(-1, -2));

        TextView messageView = text("Close the app and stop playback?", 14, WHITE, false);
        body.addView(messageView, params(-1, -2));

        TextView hintView = text("Press Cancel or Back to keep watching.", 12, MUTED, false);
        LinearLayout.LayoutParams hintParams = params(-1, -2);
        hintParams.topMargin = dp(6);
        body.addView(hintView, hintParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actionsParams = params(-1, -2);
        actionsParams.topMargin = dp(18);
        body.addView(actions, actionsParams);

        int cancelId = View.generateViewId();
        int exitId = View.generateViewId();

        TextView cancelBtn = overlayPill("CANCEL", PANEL_LIGHT, DIVIDER, 0);
        cancelBtn.setId(cancelId);
        cancelBtn.setNextFocusRightId(exitId);
        cancelBtn.setMinWidth(dp(108));
        cancelBtn.setPadding(dp(20), dp(10), dp(20), dp(10));
        cancelBtn.setTextSize(13);
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams cancelParams = params(-2, -2);
        cancelParams.rightMargin = dp(10);
        actions.addView(cancelBtn, cancelParams);

        TextView exitBtn = overlayPill("⏻   EXIT", RED_DARK, RED, 0);
        exitBtn.setId(exitId);
        exitBtn.setNextFocusLeftId(cancelId);
        exitBtn.setMinWidth(dp(108));
        exitBtn.setPadding(dp(20), dp(10), dp(20), dp(10));
        exitBtn.setTextSize(13);
        exitBtn.setOnClickListener(v -> {
            dialog.dismiss();
            playerOpen = false;
            releaseActivePlayer();
            finish();
        });
        actions.addView(exitBtn, params(-2, -2));

        dialog.setContentView(card);
        if (dialog.getWindow() != null) {
            int maxWidth = Math.min(dp(440), getResources().getDisplayMetrics().widthPixels - dp(32));
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            dialog.getWindow().setDimAmount(0.75f);
        }
        dialog.setOnShowListener(d -> cancelBtn.requestFocus());
        dialog.show();
    }

    private void setNavigationRailHidden(boolean hidden) {
        if (activeRoot == null || navigationRail == null || navigationRailHidden == hidden) return;
        navigationRailHidden = hidden;
        if (hidden) {
            activeRoot.removeView(navigationRail);
        } else {
            activeRoot.addView(navigationRail, 0, new LinearLayout.LayoutParams(dp(175), -1));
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
        boolean ascii = true;
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) >= 128) {
                ascii = false;
                break;
            }
        }
        if (!ascii) {
            name = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD);
            name = COMBINING_MARKS.matcher(name).replaceAll("");
        }
        name = name.toLowerCase(java.util.Locale.ROOT);
        // Ignore provider-added bullets, brackets, emoji and spacing before the actual name.
        name = LEADING_NON_ALNUM.matcher(name).replaceFirst("");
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
        TextView item = text(label, 14, selected ? WHITE : MUTED, selected);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(12), dp(8), dp(10), dp(8));
        item.setFocusable(true);
        item.setClickable(true);
        item.setBackground(round(selected ? RED_DARK : Color.TRANSPARENT, 6));
        item.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                GradientDrawable bg = round(RED, 6);
                bg.setStroke(dp(1), WHITE);
                item.setBackground(bg);
                item.setTextColor(WHITE);
            } else {
                item.setBackground(round(selected ? RED_DARK : Color.TRANSPARENT, 6));
                item.setTextColor(selected ? WHITE : MUTED);
            }
        });
        LinearLayout.LayoutParams p = params(-1, 40);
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
