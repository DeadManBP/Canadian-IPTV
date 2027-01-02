package ca.canadianiptv.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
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
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.ProgressBar;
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
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioCapabilities;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider;
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.hls.SampleQueueMappingException;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.BehindLiveWindowException;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;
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
    private static final int MAX_LIVE_RECONNECTS_PER_SESSION = 24;
    private static final long HEALTHY_PLAYBACK_RESET_MS = 45_000L;
    private static final long SESSION_RECONNECT_RESET_MS = 300_000L;

    private void playbackLog(String message) {
        Log.i(PLAYBACK_TAG, message);
        String ts = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date());
        synchronized (recentPlaybackLogs) {
            recentPlaybackLogs.addLast("[" + ts + "] " + message);
            while (recentPlaybackLogs.size() > 60) {
                recentPlaybackLogs.removeFirst();
            }
        }
    }

    private void pausePlaybackForLifecycle(String reason) {
        cancelPendingLiveReconnect();
        if (playerOpen && activePlayer != null && activePlayer.getPlayWhenReady()) {
            playerPausedByLifecycle = true;
            stopPlaybackWatchdog();
            activePlayer.pause();
            playbackLog("LIFECYCLE paused player reason=" + reason);
        }
        if (playerOpen && activeNativeMediaPlayer != null) {
            try {
                if (activeNativeMediaPlayer.isPlaying()) {
                    playerPausedByLifecycle = true;
                    activeNativeMediaPlayer.pause();
                    playbackLog("LIFECYCLE paused native MediaPlayer reason=" + reason);
                }
            } catch (Throwable ignored) { }
        }
    }

    @Override protected void onPause() {
        playbackLog("ACTIVITY onPause playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null || activeNativeMediaPlayer != null));
        pausePlaybackForLifecycle("onPause");
        pauseYouTubeWebViewIfOpen();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        AppUpdater.onHostResume(this);
        resumeYouTubeWebViewIfOpen();
        playbackLog("ACTIVITY onResume playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null || activeNativeMediaPlayer != null) + " pausedByLifecycle=" + playerPausedByLifecycle);
        if (playerOpen && lifecycleReleasedInStop && activePlayer == null && activeNativeMediaPlayer == null
                && liveReconnectRunnable == null && !lastPlayedPlaybackUrl.isEmpty()) {
            lifecycleReleasedInStop = false;
            playerPausedByLifecycle = false;
            boolean resumeNative = lifecycleStoppedNativePlayer;
            lifecycleStoppedNativePlayer = false;
            long seekPos = currentPlaybackIsVod ? lifecycleStoppedVodResumePosMs : 0L;
            playbackLog("LIFECYCLE restoring stream released in onStop native=" + resumeNative + " vod=" + currentPlaybackIsVod);
            if (resumeNative) {
                playWithNativeMediaPlayer(lastPlayedPlaybackTitle, lastPlayedPlaybackUrl, seekPos,
                    currentPlaybackIsVod, currentVodExpectedDurMs, false);
            } else {
                playStreamInternal(lastPlayedPlaybackTitle, lastPlayedPlaybackUrl, 0, seekPos,
                    currentPlaybackIsVod, currentVodExpectedDurMs, currentPlaybackIsVod, true);
            }
        } else if (playerOpen && activePlayer != null && playerPausedByLifecycle) {
            playerPausedByLifecycle = false;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            activePlayer.play();
            if (playbackWatchdogStarter != null) playbackWatchdogStarter.run();
            playbackLog("LIFECYCLE resumed player");
        } else if (playerOpen && activeNativeMediaPlayer != null && playerPausedByLifecycle) {
            playerPausedByLifecycle = false;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            try { activeNativeMediaPlayer.start(); } catch (Throwable ignored) { }
            playbackLog("LIFECYCLE resumed native MediaPlayer");
        } else if (playerOpen && activePlayer == null && activeNativeMediaPlayer == null && liveReconnectRunnable == null
                && !currentPlaybackIsVod && !lastPlayedPlaybackUrl.isEmpty()) {
            playbackLog("LIFECYCLE reconnecting live channel cleared during pause");
            playStreamInternal(lastPlayedPlaybackTitle, lastPlayedPlaybackUrl, 0, 0L, false, 0L, false, true);
        }
    }

    @Override protected void onStop() {
        playbackLog("ACTIVITY onStop playerOpen=" + playerOpen + " playerPresent=" + (activePlayer != null || activeNativeMediaPlayer != null));
        if (playerOpen && !isChangingConfigurations()) {
            cancelPendingLiveReconnect();
            stopPlaybackWatchdog();
            boolean wasVod = currentPlaybackIsVod;
            long wasDur = currentVodExpectedDurMs;
            boolean wasNative = activeNativeMediaPlayer != null;
            long resumePos = 0L;
            if (wasVod) {
                try {
                    if (activePlayer != null && activePlayer.isCurrentMediaItemSeekable()) {
                        resumePos = Math.max(0L, activePlayer.getCurrentPosition());
                    } else if (activeNativeMediaPlayer != null) {
                        resumePos = Math.max(0L, activeNativeMediaPlayer.getCurrentPosition());
                    }
                } catch (Throwable ignored) { }
            }
            lifecycleStoppedVodResumePosMs = resumePos;
            lifecycleStoppedNativePlayer = wasNative;
            lifecycleReleasedInStop = true;
            // Release open AudioTrack and MediaCodec handles when backgrounded so Shield never orphans PID tracks.
            releaseActivePlayer(true);
            currentPlaybackIsVod = wasVod;
            currentVodExpectedDurMs = wasDur;
            playbackLog("LIFECYCLE released active tracks onStop vod=" + wasVod + " pos=" + resumePos + " native=" + wasNative);
        } else {
            pausePlaybackForLifecycle("onStop");
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onStop();
    }

    @Override protected void onDestroy() {
        playbackLog("ACTIVITY onDestroy finishing=" + isFinishing() + " changingConfig=" + isChangingConfigurations());
        closeYouTubeWebViewIfOpen();
        stopSleepTimer();
        stopInactivityTimer();
        if (activeQrServer != null) {
            activeQrServer.stop();
            activeQrServer = null;
        }
        playerOpen = false;
        lifecycleReleasedInStop = false;
        releaseActivePlayer(false);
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
    private static final String IPTV_ORG_CATEGORY_URL = "https://iptv-org.github.io/iptv/index.category.m3u";
    private static final String IPTV_ORG_LANGUAGE_URL = "https://iptv-org.github.io/iptv/index.language.m3u";
    private static final String FREE_TV_CANADA_MD_URL = "https://raw.githubusercontent.com/Free-TV/IPTV/master/lists/canada.md";
    private static final String[][] FREE_SOURCES = {
        {"freetv_ca", "🇨🇦 Canada (Free-TV & Public)", "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8", "canada"},
        {"iptvorg_ca", "🇨🇦 Canada (Public iptv-org)", "https://iptv-org.github.io/iptv/countries/ca.m3u", ""},
        {"iptvorg_us", "🇺🇸 USA (Public iptv-org)", "https://iptv-org.github.io/iptv/countries/us.m3u", ""}
    };
    private static final String[][] FAST_FREE_SOURCES = {
        {"fast_pluto_ca", "🇨🇦 Pluto TV (Canada)", "https://iptv-org.github.io/iptv/sources/ca_pluto.m3u", ""},
        {"fast_pluto_us", "🇺🇸 Pluto TV (USA)", "https://iptv-org.github.io/iptv/sources/us_pluto.m3u", ""},
        {"fast_samsung_ca", "🇨🇦 Samsung TV Plus (Canada)", "https://iptv-org.github.io/iptv/sources/ca_samsung.m3u", ""},
        {"fast_samsung_us", "🇺🇸 Samsung TV Plus (USA)", "https://iptv-org.github.io/iptv/sources/us_samsung.m3u", ""},
        {"fast_plex_us", "🇺🇸 Plex Live TV (USA)", "https://iptv-org.github.io/iptv/sources/us_plex.m3u", ""},
        {"fast_roku_us", "🇺🇸 Roku Channel (USA)", "https://iptv-org.github.io/iptv/sources/us_roku.m3u", ""},
        {"fast_xumo_us", "🇺🇸 Xumo (USA)", "https://iptv-org.github.io/iptv/sources/us_xumo.m3u", ""}
    };
    private final ExecutorService playlistExecutor = Executors.newFixedThreadPool(3);
    private final Set<String> favourites = new LinkedHashSet<>();
    private final java.util.Map<String, String> favouriteUrls = new java.util.LinkedHashMap<>();
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService epgExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService healthExecutor = Executors.newFixedThreadPool(6);
    private final ExecutorService catalogRefreshExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService searchExecutor = Executors.newFixedThreadPool(4);
    private final ExecutorService subtitleExecutor = Executors.newFixedThreadPool(2);
    private final java.util.concurrent.ConcurrentHashMap<String, String> vodImdbHintByUrl =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, String> vodYearHintByUrl =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, Boolean> vodSeriesHintByUrl =
        new java.util.concurrent.ConcurrentHashMap<>();
    private OpenSubtitlesV3Helper.DownloadedSubtitle activeExternalSub;
    private String activeExternalSubUrl = "";
    private boolean pendingSelectExternalSub = false;
    private OpenSubtitlesV3Helper.SearchBundle lastOpenSubBundle;
    private String lastOpenSubBundleUrl = "";
    private OpenSubtitlesV3Helper.VideoContext lastOpenSubQueryOverride;
    private String lastOpenSubQueryOverrideUrl = "";
    private final java.util.concurrent.ConcurrentHashMap<String, Integer> streamHealth = new java.util.concurrent.ConcurrentHashMap<>();
    private ArrayList<PlaylistStore.PlaylistSource> playlists = new ArrayList<>();
    private String providerServer = "";
    private String providerUser = "";
    private String providerPass = "";
    private String providerExpiryDisplay = "";
    private String providerActiveCons = "";
    private String providerMaxCons = "";
    private ExoPlayer activePlayer;
    private ExoPlayer persistentPlayer;
    private String persistentPlayerProfileKey = "";
    private Player.Listener activePlayerListener;
    private AnalyticsListener activeAnalyticsListener;
    private androidx.media3.exoplayer.video.VideoFrameMetadataListener activeFrameMetadataListener;
    private android.media.MediaPlayer activeNativeMediaPlayer;
    private PlayerView activePlayerView;
    private boolean playerOpen = false;
    private boolean playerPausedByLifecycle = false;
    private boolean lifecycleReleasedInStop = false;
    private boolean lifecycleStoppedNativePlayer = false;
    private long lifecycleStoppedVodResumePosMs = 0L;
    private Handler playbackWatchdogHandler;
    private Runnable playbackWatchdogRunnable;
    private Runnable playbackWatchdogStarter;
    private Handler liveReconnectHandler;
    private Runnable liveReconnectRunnable;
    private int liveAutoReconnectAttempts = 0;
    private int liveSessionReconnectTotal = 0;
    private String lastLiveReconnectUrl = "";
    private long livePlaySessionId = 0L;
    private volatile long lastAudioTeardownAtMs = 0L;
    private boolean safeAudioModeForUrl = false;
    private int audioRecoveryAttemptsForUrl = 0;
    private volatile String lastAudioTrackDiag = "";
    private final java.util.Set<String> hlsDisableChunklessUrls =
        java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private final java.util.ArrayDeque<String> recentPlaybackLogs = new java.util.ArrayDeque<>();
    private LinearLayout activeRoot;
    private LinearLayout navigationRail;
    private boolean navigationRailHidden = false;
    private String providerSelectedCategory = "";
    private String freeSelectedCategory = "";
    private String freeSelectedLanguage = "";
    private String freeSubmenuParent = "";
    private Runnable freeSubmenuBackHandler = null;
    private String activeBrowseSection = "HOME";
    private int providerCurrentPage = 0;
    private String lastPlayedChannelName = "";
    private String lastPlayedChannelUrl = "";
    private boolean currentPlaybackIsVod = false;
    private long currentVodExpectedDurMs = 0L;
    private boolean currentPlaybackCompleted = false;
    private String currentPlaybackCompletedUrl = "";
    private String lastPlayedPlaybackTitle = "";
    private String lastPlayedPlaybackUrl = "";
    private String lastOpenedVodUrl = "";
    private String lastOpenedSeriesBack = "SERIES";
    private String lastInteractedMediaKey = "";
    private String savedSearchScope = "ALL";
    private String savedSearchSelectedKey = "";
    private String freeVodCol = "all";
    private String freeVodSort = "popular";
    private String freeVodQuery = "";
    private final ArrayList<ArchiveVodHelper.ArchiveItem> freeVodItems = new ArrayList<>();
    private int freeVodTotalFound = 0;
    private volatile VodCatalogResult moviesCatalogMemoryCache;
    private volatile VodCatalogResult seriesCatalogMemoryCache;
    private final java.util.concurrent.ConcurrentHashMap<String, SeriesDetailData> seriesDetailMemoryCache =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, SeriesDetailData> m3uSeriesDetailMap =
        new java.util.concurrent.ConcurrentHashMap<>();
    private int providerLastChannelIndex = 0;
    private int freeLastChannelIndex = 0;
    private int catalogLastIndex = 0;
    private int vodLastIndex = 0;
    private boolean parentalUnlocked = false;
    private final ArrayList<String[]> recentChannels = new ArrayList<>();
    private final java.util.concurrent.ConcurrentHashMap<String, Boolean> channelArchiveSupport = new java.util.concurrent.ConcurrentHashMap<>();
    private final LinkedHashMap<String, ArrayList<String[]>> normalizedChannelVersions = new LinkedHashMap<>();
    private final ArrayList<String[]> currentSeriesEpisodes = new ArrayList<>();
    private int currentSeriesEpisodeIndex = -1;
    private String currentPlaybackSearchQuery = "";
    private View playerOverlay;
    private View playerOverlayRootFrame;
    private Runnable playerOverlayFocusDefault;
    private Runnable playerOverlayRebuilder;
    private Handler playerOverlayHandler;
    private Runnable playerOverlayAutoHide;
    private Handler sleepTimerHandler;
    private Runnable sleepTimerRunnable;
    private long sleepTimerEndAtMs = 0L;
    private String sleepTimerLabel = "";
    private Handler inactivityHandler;
    private Runnable inactivityRunnable;
    private LocalQrSetupServer activeQrServer;
    private boolean ignoreNextOkKeyUp = false;
    private Dialog ytWebDialog;
    private android.webkit.WebView ytWebView;
    private FrameLayout ytFullscreenSlot;
    private View ytTopBar;
    private View ytErrorBanner;
    private TextView ytErrorMsgView;
    private View ytCustomView;
    private android.webkit.WebChromeClient.CustomViewCallback ytCustomViewCallback;
    private TextView ytFavBtn;
    private String ytCurrentVideoId = "";
    private String ytCurrentTitle = "";
    private String ytCurrentYear = "";
    private boolean ytWasPausedByLifecycle = false;
    private LruCache<String, Bitmap> logoCache;
    private final LruCache<String, String[]> epgCache = new LruCache<>(500);
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern LEADING_NON_ALNUM = Pattern.compile("^[^\\p{L}\\p{N}]+");

    private void invalidateRuntimeCatalogCaches() {
        providerChannelCache = null;
        providerChannelCacheKey = "";
        providerChannelCacheTime = 0L;
        moviesCatalogMemoryCache = null;
        seriesCatalogMemoryCache = null;
        m3uSeriesDetailMap.clear();
        seriesDetailMemoryCache.clear();
    }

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
        reloadAppStateFromPrefs();
        AppUpdater.cleanupOldApks(this);
        refreshPrimaryXtreamAccountSilent();

        android.content.SharedPreferences saved = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        boolean lockStartup = saved.getBoolean("parental_enabled", false)
            && saved.getBoolean("parental_lock_startup", false)
            && !saved.getString("parental_pin", "").isEmpty();
        if (lockStartup && !parentalUnlocked) {
            verifyParentalPin("Unlock Canadian IPTV", "Enter your 4-digit PIN to start watching.", () -> maybeShowFreeNoticeThenLaunch(saved), this::finish);
        } else {
            maybeShowFreeNoticeThenLaunch(saved);
        }
    }

    private boolean includeFastFreeSources() {
        return getSharedPreferences("canadian_iptv", MODE_PRIVATE)
            .getBoolean("include_fast_free_sources", false);
    }

    private void maybeShowFreeNoticeThenLaunch(android.content.SharedPreferences saved) {
        if (!saved.getBoolean("free_streams_notice_accepted", false)) {
            openFreeStreamsNoticeDialog(true, () -> {
                if (!isFinishing()) launchInitialSection(saved);
            });
        } else {
            launchInitialSection(saved);
        }
    }

    private void openFreeStreamsNoticeDialog(boolean startupMode, Runnable onComplete) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        boolean currentFast = prefs.getBoolean("include_fast_free_sources", false);
        StringBuilder msg = new StringBuilder();
        msg.append("Canadian IPTV does not host, upload, or guarantee broadcast rights for any Free TV streams. ");
        msg.append("It only aggregates known open and free US & Canada sources indexed by public community projects (Free-TV/IPTV and iptv-org).\n\n");
        msg.append("• Public / FTA Only: Direct US & Canadian public broadcasters only (e.g., CBC, CPAC, TVO, Knowledge Network, PBS, NASA TV).\n");
        msg.append("• Community FAST Sources: Categorized US & Canadian Pluto TV, Samsung TV Plus, Plex, Roku & Xumo feeds by service and country. ");
        msg.append("These rely on third-party redirects, may be geo-restricted, or can stop working under provider Terms of Use.\n");
        msg.append("• Excluded: Tubi TV is excluded because its streams use DRM/token protection. Public-domain movies & shows live in Free VOD (Archive.org).\n\n");
        msg.append(startupMode
            ? "Choose which Free TV sources to load (you can change this anytime in Settings):"
            : ("Current mode: " + (currentFast ? "All Open + FAST Sources" : "Public / FTA Broadcasters Only")));

        final boolean[] finished = {false};
        Runnable fireDone = () -> {
            if (!finished[0]) {
                finished[0] = true;
                if (onComplete != null) onComplete.run();
            }
        };
        android.app.Dialog dlg = ThemeDialogs.showMessagePrimaryFocus(
            this,
            "ⓘ",
            "Free Streams & Open Sources",
            msg.toString(),
            "ALL OPEN + FAST",
            () -> {
                prefs.edit()
                    .putBoolean("free_streams_notice_accepted", true)
                    .putBoolean("include_fast_free_sources", true)
                    .apply();
                freeTvCatalogCache = null;
                Toast.makeText(this, "Free TV: All Open + FAST sources enabled", Toast.LENGTH_SHORT).show();
                fireDone.run();
            },
            "PUBLIC / FTA ONLY",
            () -> {
                prefs.edit()
                    .putBoolean("free_streams_notice_accepted", true)
                    .putBoolean("include_fast_free_sources", false)
                    .apply();
                freeTvCatalogCache = null;
                Toast.makeText(this, "Free TV: Public / FTA broadcasters only", Toast.LENGTH_SHORT).show();
                fireDone.run();
            },
            null,
            null
        );
        dlg.setOnCancelListener(d -> {
            if (!finished[0]) {
                finished[0] = true;
                if (startupMode && onComplete != null) onComplete.run();
            }
        });
    }

    private void reloadAppStateFromPrefs() {
        android.content.SharedPreferences saved = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        playlists = PlaylistStore.loadPlaylists(saved, this::decrypt);
        syncActiveCredentialsFromPlaylists(saved, !saved.contains(PlaylistStore.PREF_PLAYLISTS_ENC) && !playlists.isEmpty());
        providerSelectedCategory = saved.getString("provider_selected_category", "");
        freeSelectedCategory = saved.getString("free_selected_category", "");
        freeSelectedLanguage = saved.getString("free_selected_language", "");
        freeSubmenuParent = saved.getString("free_submenu_parent", "");
        lastPlayedChannelName = saved.getString("last_played_name", "");
        lastPlayedChannelUrl = saved.getString("last_played_url", "");
        lastOpenedVodUrl = saved.getString("last_opened_vod_url", "");
        lastOpenedSeriesId = saved.getString("last_opened_series_id", "");
        lastOpenedSeriesName = saved.getString("last_opened_series_name", "");
        lastOpenedSeriesSeason = saved.getString("last_opened_series_season", "");
        lastOpenedSeriesBack = saved.getString("last_opened_series_back", "SERIES");
        loadRecentChannels(saved);
        favourites.clear();
        favouriteUrls.clear();
        favourites.addAll(saved.getStringSet("favourites", new LinkedHashSet<>()));
        for (String name : favourites) {
            String url = saved.getString("url_" + name, "");
            if (!url.isEmpty()) favouriteUrls.put(name, url);
        }
    }

    private void syncActiveCredentialsFromPlaylists(android.content.SharedPreferences saved, boolean persistPlaylists) {
        PlaylistStore.PlaylistSource primary = persistPlaylists
            ? PlaylistStore.savePlaylists(saved, playlists, this::encrypt)
            : findPrimaryXtreamPlaylist();
        if (primary != null) {
            providerServer = primary.server;
            providerUser = primary.user;
            providerPass = primary.pass;
            providerExpiryDisplay = primary.expiryDisplay;
            providerActiveCons = primary.activeCons;
            providerMaxCons = primary.maxCons;
        } else {
            providerServer = "";
            providerUser = "";
            providerPass = "";
            providerExpiryDisplay = "";
            providerActiveCons = "";
            providerMaxCons = "";
        }
    }

    private PlaylistStore.PlaylistSource findPrimaryXtreamPlaylist() {
        for (PlaylistStore.PlaylistSource s : playlists) {
            if (s.enabled && s.isXtream() && !s.server.isEmpty() && !s.user.isEmpty() && !s.pass.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    private boolean hasAnyEnabledPlaylist() {
        for (PlaylistStore.PlaylistSource s : playlists) {
            if (!s.enabled) continue;
            if (s.isXtream() && !s.server.isEmpty() && !s.user.isEmpty() && !s.pass.isEmpty()) return true;
            if (s.isM3u() && !s.m3uUrl.isEmpty()) return true;
        }
        return false;
    }

    private int enabledPlaylistCount() {
        int c = 0;
        for (PlaylistStore.PlaylistSource s : playlists) {
            if (s.enabled) c++;
        }
        return c;
    }

    private void refreshPrimaryXtreamAccountSilent() {
        PlaylistStore.PlaylistSource primary = findPrimaryXtreamPlaylist();
        if (primary == null) return;
        playlistExecutor.execute(() -> {
            try {
                String api = primary.server + "/player_api.php?username=" + enc(primary.user) + "&password=" + enc(primary.pass);
                JSONObject res = new JSONObject(httpGet(api));
                PlaylistStore.populateUserInfo(primary, res);
                android.content.SharedPreferences saved = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
                PlaylistStore.savePlaylists(saved, playlists, this::encrypt);
                providerExpiryDisplay = primary.expiryDisplay;
                providerActiveCons = primary.activeCons;
                providerMaxCons = primary.maxCons;
            } catch (Exception ignored) { }
        });
    }

    private void launchInitialSection(android.content.SharedPreferences saved) {
        String startupMode = saved.getString("startup_mode", "HOME");
        if ("RESUME_CHANNEL".equals(startupMode) && !lastPlayedChannelUrl.isEmpty() && !lastPlayedChannelName.isEmpty()) {
            String rawLast = saved.getString("last_section", "");
            boolean liveTarget = "GUIDE".equals(rawLast) || "LIVE TV".equals(rawLast)
                || "FREE TV".equals(rawLast) || "DEMO".equals(rawLast) || "FAVOURITES".equals(rawLast);
            String resolved = "LIVE TV".equals(rawLast) ? "GUIDE" : rawLast;
            activeBrowseSection = liveTarget ? resolved : (hasAnyEnabledPlaylist() ? "GUIDE" : "FREE TV");
            playDemo(lastPlayedChannelName, lastPlayedChannelUrl);
            return;
        }
        boolean opened = false;
        if ("LAST_SECTION".equals(startupMode)) {
            String lastSection = saved.getString("last_section", "HOME");
            if (("GUIDE".equals(lastSection) || "LIVE TV".equals(lastSection)) && hasAnyEnabledPlaylist()) {
                showTvGuide();
                opened = true;
            }
            else if ("FREE TV".equals(lastSection)) { showLiveTv(); opened = true; }
            else if ("FREE VOD".equals(lastSection)) { showFreeVod(); opened = true; }
            else if ("MOVIES".equals(lastSection) && (hasAnyEnabledPlaylist() || !providerServer.isEmpty())) { showMovies(); opened = true; }
            else if ("SERIES".equals(lastSection) && (hasAnyEnabledPlaylist() || !providerServer.isEmpty())) { showSeries(); opened = true; }
            else if ("FAVOURITES".equals(lastSection)) { showFavourites(); opened = true; }
        }
        if (!opened) {
            if ("HOME".equals(startupMode) && hasAnyEnabledPlaylist() && !saved.contains("startup_mode")) {
                showTvGuide();
            } else if ("HOME".equals(startupMode)) {
                showHome();
            } else if (hasAnyEnabledPlaylist()) {
                showTvGuide();
            } else {
                showHome();
            }
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!isFinishing() && !isDestroyed() && !playerOpen) {
                AppUpdater.checkForUpdates(MainActivity.this, true, () -> playerOpen);
            }
        }, 1500L);
    }

    private void verifyParentalPin(String title, String subtitle, Runnable onSuccess, Runnable onCancel) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        String storedPin = prefs.getString("parental_pin", "");
        if (!prefs.getBoolean("parental_enabled", false) || storedPin.isEmpty() || parentalUnlocked) {
            onSuccess.run();
            return;
        }
        ThemeDialogs.showPinDialog(this, title, subtitle, false, entered -> {
            if (storedPin.equals(entered)) {
                parentalUnlocked = true;
                onSuccess.run();
            } else {
                Toast.makeText(this, "Incorrect PIN", Toast.LENGTH_SHORT).show();
                if (onCancel != null) onCancel.run();
            }
        }, onCancel);
    }

    private void stopSleepTimer() {
        if (sleepTimerHandler != null && sleepTimerRunnable != null) {
            sleepTimerHandler.removeCallbacks(sleepTimerRunnable);
        }
        sleepTimerRunnable = null;
        sleepTimerHandler = null;
        sleepTimerEndAtMs = 0L;
        sleepTimerLabel = "";
    }

    private void startSleepTimerMinutes(int minutes, String label) {
        stopSleepTimer();
        if (minutes <= 0) {
            Toast.makeText(this, "Sleep timer turned off", Toast.LENGTH_SHORT).show();
            return;
        }
        sleepTimerEndAtMs = System.currentTimeMillis() + minutes * 60_000L;
        sleepTimerLabel = label;
        sleepTimerHandler = new Handler(Looper.getMainLooper());
        sleepTimerRunnable = () -> {
            sleepTimerEndAtMs = 0L;
            sleepTimerLabel = "";
            if (playerOpen) {
                Toast.makeText(MainActivity.this, "Sleep timer finished — stopping playback", Toast.LENGTH_LONG).show();
                exitPlayerToChannels();
            }
        };
        sleepTimerHandler.postDelayed(sleepTimerRunnable, minutes * 60_000L);
        Toast.makeText(this, "Sleep timer set: " + label, Toast.LENGTH_SHORT).show();
    }

    private void stopInactivityTimer() {
        if (inactivityHandler != null && inactivityRunnable != null) {
            inactivityHandler.removeCallbacks(inactivityRunnable);
        }
        inactivityRunnable = null;
        inactivityHandler = null;
    }

    private void resetInactivityTimer() {
        stopInactivityTimer();
        if (!playerOpen) return;
        int hours = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getInt("inactivity_stop_hours", 4);
        if (hours <= 0) return;
        inactivityHandler = new Handler(Looper.getMainLooper());
        inactivityRunnable = () -> {
            if (playerOpen) {
                Toast.makeText(MainActivity.this, "Stopped playback after " + hours + "h of inactivity", Toast.LENGTH_LONG).show();
                exitPlayerToChannels();
            }
        };
        inactivityHandler.postDelayed(inactivityRunnable, hours * 3_600_000L);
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
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        if (prefs.getBoolean("parental_enabled", false) && prefs.getBoolean("parental_lock_settings", false)
                && !prefs.getString("parental_pin", "").isEmpty() && !parentalUnlocked) {
            verifyParentalPin("Unlock Settings", "Enter your 4-digit PIN to open Settings.", this::renderSettingsScreen, null);
            return;
        }
        renderSettingsScreen();
    }

    private void renderSettingsScreen() {
        LinearLayout root = createRoot("SETTINGS");
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);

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
        titleRow.addView(text("Settings", 20, WHITE, true));
        TextView badge = text("v" + AppUpdater.getVersionName(this) + " • UPDATES • PLAYBACK • PIN", 10, RED, true);
        badge.setPadding(dp(10), dp(2), dp(8), dp(2));
        titleRow.addView(badge);

        TextView subView = text("Check for APK updates, configure startup, decoder, group cleanup, PIN locks, and JSON backup.", 12, MUTED, false);
        subView.setSingleLine(true);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subP = params(-1, -2);
        subP.topMargin = dp(4);
        bannerText.addView(subView, subP);

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        final ArrayList<String[]> rows = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();

        final Runnable buildRows = () -> {
            rows.clear();
            actions.clear();

            String startup = prefs.getString("startup_mode", "HOME");
            String startupVal = "RESUME_CHANNEL".equals(startup) ? "Resume Last Channel"
                : ("LAST_SECTION".equals(startup) ? "Last Visited Section" : "Home Screen");
            int marginDp = prefs.getInt("screen_margin_dp", 0);
            boolean clockDate = prefs.getBoolean("show_player_clock_date", true);
            String liveFmt = prefs.getString("live_output_format", "ts");
            boolean forceCompat = prefs.getBoolean("default_compat_decoder", false);
            boolean afr = prefs.getBoolean("auto_frame_rate", true);
            int idleHours = prefs.getInt("inactivity_stop_hours", 4);
            int refreshChoice = Math.max(0, Math.min(5, prefs.getInt("catalog_refresh_choice", 2)));
            boolean hideAdult = prefs.getBoolean("hide_adult_groups", false);
            boolean stripPrefixes = prefs.getBoolean("strip_group_prefixes", false);
            int hiddenCount = PlaylistStore.loadHiddenGroups(prefs).size();
            boolean pinEnabled = prefs.getBoolean("parental_enabled", false) && !prefs.getString("parental_pin", "").isEmpty();
            boolean lockAdult = prefs.getBoolean("parental_lock_adult", false);
            boolean lockStartup = prefs.getBoolean("parental_lock_startup", false);
            boolean lockSettings = prefs.getBoolean("parental_lock_settings", false);
            boolean autoCheckUpdates = prefs.getBoolean(AppUpdater.PREF_AUTO_CHECK_UPDATES, true);
            String installedVerLabel = "v" + AppUpdater.getVersionName(this) + " (build " + AppUpdater.getVersionCode(this) + ")";

            rows.add(new String[]{"H", "APP UPDATES", ""});
            actions.add(null);
            rows.add(new String[]{"I", "⬇   Check for App Updates", "Installed: " + installedVerLabel + " • Downloads & installs directly on TV", "CHECK NOW"});
            actions.add(() -> AppUpdater.checkForUpdates(this, false, () -> playerOpen));
            rows.add(new String[]{"I", "Auto-Check Updates on Launch", "Prompt when a newer release APK is available on GitHub", autoCheckUpdates ? "ON" : "OFF"});
            actions.add(() -> {
                prefs.edit().putBoolean(AppUpdater.PREF_AUTO_CHECK_UPDATES, !autoCheckUpdates).apply();
                renderSettingsScreen();
            });

            rows.add(new String[]{"H", "STARTUP & DISPLAY", ""});
            actions.add(null);
            rows.add(new String[]{"I", "On App Start", "Choose what opens when Canadian IPTV launches", startupVal});
            actions.add(() -> {
                String[] opts = {"Home Screen", "Last Visited Section", "Resume Last Channel"};
                String[] vals = {"HOME", "LAST_SECTION", "RESUME_CHANNEL"};
                int cur = "RESUME_CHANNEL".equals(startup) ? 2 : ("LAST_SECTION".equals(startup) ? 1 : 0);
                ThemeDialogs.showMenu(this, "⌂", "On App Start", opts, cur, idx -> {
                    prefs.edit().putString("startup_mode", vals[idx]).apply();
                    renderSettingsScreen();
                }, "CANCEL");
            });
            rows.add(new String[]{"I", "Screen Margins (Overscan)", "Add outer padding if your TV clips screen edges", marginDp + " dp"});
            actions.add(() -> {
                String[] opts = {"0 dp (Full Edge)", "8 dp (Small)", "16 dp (Medium)", "24 dp (Large)", "32 dp (Extra Large)"};
                int[] vals = {0, 8, 16, 24, 32};
                int cur = 0;
                for (int i = 0; i < vals.length; i++) if (vals[i] == marginDp) cur = i;
                ThemeDialogs.showMenu(this, "⛶", "Screen Margins", opts, cur, idx -> {
                    prefs.edit().putInt("screen_margin_dp", vals[idx]).apply();
                    renderSettingsScreen();
                }, "CANCEL");
            });
            rows.add(new String[]{"I", "Date & Clock in Player Overlay", "Show live date & time inside the player bar", clockDate ? "ON" : "OFF"});
            actions.add(() -> {
                prefs.edit().putBoolean("show_player_clock_date", !clockDate).apply();
                renderSettingsScreen();
            });

            rows.add(new String[]{"H", "PLAYBACK & DECODER", ""});
            actions.add(null);
            rows.add(new String[]{"I", "Default Live Stream Format", "Applies to Xtream live TV (.ts or HLS .m3u8)", "m3u8".equals(liveFmt) ? "HLS (.m3u8)" : "MPEG-TS (.ts)"});
            actions.add(() -> {
                String next = "m3u8".equals(liveFmt) ? "ts" : "m3u8";
                prefs.edit().putString("live_output_format", next)
                    .putLong("live_catalog_saved_at", 0L).apply();
                for (PlaylistStore.PlaylistSource s : playlists) {
                    if (s != null && s.isXtream()) s.outputFormat = next;
                }
                syncActiveCredentialsFromPlaylists(prefs, true);
                invalidateRuntimeCatalogCaches();
                Toast.makeText(this, "Live TV format set to " + ("m3u8".equals(next) ? "HLS (.m3u8)" : "MPEG-TS (.ts)"), Toast.LENGTH_SHORT).show();
                renderSettingsScreen();
            });
            String streamUaKey = prefs.getString("stream_user_agent", "default");
            String streamUaLabel = "vlc".equals(streamUaKey) ? "VLC/3.0"
                : ("tivimate".equals(streamUaKey) ? "TiviMate"
                : ("exoplayer".equals(streamUaKey) ? "Media3" : "Default"));
            rows.add(new String[]{"I", "Stream User-Agent", "Try VLC or TiviMate if your provider throttles custom User-Agents", streamUaLabel});
            actions.add(() -> {
                String[] opts = {"Default (CanadianIPTV)", "VLC Media Player (VLC/3.0.21)", "TiviMate Compatible", "AndroidX Media3 Default"};
                String[] vals = {"default", "vlc", "tivimate", "exoplayer"};
                int cur = "vlc".equals(streamUaKey) ? 1 : ("tivimate".equals(streamUaKey) ? 2 : ("exoplayer".equals(streamUaKey) ? 3 : 0));
                ThemeDialogs.showMenu(this, "🌐", "Stream User-Agent", opts, cur, idx -> {
                    prefs.edit().putString("stream_user_agent", vals[idx]).apply();
                    renderSettingsScreen();
                }, "CANCEL");
            });
            rows.add(new String[]{"I", "Default Video Decoder", "Choose hardware-first or TextureView compatibility mode", forceCompat ? "Compat (SW)" : "Auto (Hardware)"});
            actions.add(() -> {
                prefs.edit().putBoolean("default_compat_decoder", !forceCompat).apply();
                renderSettingsScreen();
            });
            rows.add(new String[]{"I", "Auto Frame Rate (AFR)", "Match TV refresh rate smoothly when supported", afr ? "Seamless" : "OFF"});
            actions.add(() -> {
                prefs.edit().putBoolean("auto_frame_rate", !afr).apply();
                renderSettingsScreen();
            });
            rows.add(new String[]{"I", "Inactivity Auto-Stop", "Automatically stop playback if remote is idle", idleHours <= 0 ? "OFF" : idleHours + " Hours"});
            actions.add(() -> {
                String[] opts = {"Off", "After 2 hours", "After 4 hours", "After 6 hours"};
                int[] vals = {0, 2, 4, 6};
                int cur = 2;
                for (int i = 0; i < vals.length; i++) if (vals[i] == idleHours) cur = i;
                ThemeDialogs.showMenu(this, "⏱", "Inactivity Auto-Stop", opts, cur, idx -> {
                    prefs.edit().putInt("inactivity_stop_hours", vals[idx]).apply();
                    renderSettingsScreen();
                }, "CANCEL");
            });
            rows.add(new String[]{"I", "Recent Playback Log", "Inspect recent disconnect reasons, HTTP codes & decoder events", "VIEW LOG"});
            actions.add(this::showPlaybackDiagnosticsDialog);

            String subPrefLang = prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng");
            int subTextSp = prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_TEXT_SP, 24);
            int subStyleMode = Math.max(0, Math.min(OpenSubtitlesV3Helper.STYLE_LABELS.length - 1,
                prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_STYLE, 0)));
            rows.add(new String[]{"H", "SUBTITLES (OPENSUBTITLES V3)", ""});
            actions.add(null);
            rows.add(new String[]{"I", "Preferred Subtitle Language",
                "Prioritized first when searching OpenSubtitles v3 (no account required)",
                OpenSubtitlesV3Helper.getLanguageLabel(subPrefLang)});
            actions.add(() -> showSubtitleLanguageDialog(this::renderSettingsScreen));
            rows.add(new String[]{"I", "Subtitle Text Size",
                "Caption font size on TV screen during playback",
                subTextSp + " sp"});
            actions.add(() -> showSubtitleSizeDialog(this::renderSettingsScreen));
            rows.add(new String[]{"I", "Subtitle Appearance Style",
                "Contrast & background box style for captions",
                OpenSubtitlesV3Helper.STYLE_LABELS[subStyleMode]});
            actions.add(() -> showSubtitleStyleDialog(this::renderSettingsScreen));

            rows.add(new String[]{"H", "CATALOGUES & GROUPS", ""});
            actions.add(null);
            rows.add(new String[]{"I", "Catalogue Refresh Interval", "How often saved playlists check for updates", REFRESH_LABELS[refreshChoice]});
            actions.add(() -> ThemeDialogs.showMenu(this, "↻", "Catalogue Refresh Interval", REFRESH_LABELS, refreshChoice, idx -> {
                prefs.edit().putInt("catalog_refresh_choice", idx).apply();
                renderSettingsScreen();
            }, "CANCEL"));
            rows.add(new String[]{"I", "↻   Refresh Catalogues Now", "Clear cached TV Guide, Free TV, Movies, Series & M3U lists", "FORCE SYNC"});
            actions.add(() -> {
                prefs.edit().putLong("live_catalog_saved_at", 0L)
                    .putLong("movies_catalog_saved_at", 0L)
                    .putLong("series_catalog_saved_at", 0L).apply();
                invalidateRuntimeCatalogCaches();
                freeTvCatalogCache = null;
                ArchiveVodHelper.clearCaches(this);
                for (String freeDirName : new String[]{"freetv_m3u", "freetv_m3u_v4"}) {
                    java.io.File freeCacheDir = new java.io.File(getCacheDir(), freeDirName);
                    if (freeCacheDir.exists() && freeCacheDir.isDirectory()) {
                        java.io.File[] fFiles = freeCacheDir.listFiles();
                        if (fFiles != null) for (java.io.File ff : fFiles) ff.delete();
                    }
                }
                ThemeDialogs.showMessage(this, "↻", "Catalogues marked for refresh",
                    "The next time you open TV Guide, Free TV, Movies, or TV Shows, fresh catalogue data will be downloaded.",
                    "OK", null);
            });
            rows.add(new String[]{"I", "Hide Adult Groups", "Filter out 18+ / XXX channel groups", hideAdult ? "ON" : "OFF"});
            actions.add(() -> {
                prefs.edit().putBoolean("hide_adult_groups", !hideAdult).apply();
                freeTvCatalogCache = null;
                renderSettingsScreen();
            });
            rows.add(new String[]{"I", "Strip Country/Tag Prefixes", "Clean prefixes like CA|, US:, [EN] from group names", stripPrefixes ? "ON" : "OFF"});
            actions.add(() -> {
                prefs.edit().putBoolean("strip_group_prefixes", !stripPrefixes).apply();
                renderSettingsScreen();
            });
            boolean includeFastFree = prefs.getBoolean("include_fast_free_sources", false);
            rows.add(new String[]{"I", "Free TV Community FAST Sources", "Include categorized Pluto TV, Samsung TV Plus, Plex, Roku & Xumo (Excludes DRM Tubi)", includeFastFree ? "ALL OPEN + FAST" : "PUBLIC / FTA ONLY"});
            actions.add(() -> {
                prefs.edit()
                    .putBoolean("include_fast_free_sources", !includeFastFree)
                    .putBoolean("free_streams_notice_accepted", true)
                    .apply();
                freeTvCatalogCache = null;
                Toast.makeText(this, !includeFastFree ? "Free TV: All Open + FAST enabled" : "Free TV: Public / FTA only", Toast.LENGTH_SHORT).show();
                renderSettingsScreen();
            });
            rows.add(new String[]{"I", "Free Streams & Open Sources Notice", "View disclaimer on open/free sources & FAST Terms of Use", "VIEW NOTICE"});
            actions.add(() -> openFreeStreamsNoticeDialog(false, this::renderSettingsScreen));
            rows.add(new String[]{"I", "Manage Hidden Groups", "Restore groups you manually hid in TV Guide", hiddenCount == 0 ? "None hidden" : hiddenCount + " hidden"});
            actions.add(this::openManageHiddenGroupsDialog);

            rows.add(new String[]{"H", "PARENTAL CONTROLS", ""});
            actions.add(null);
            rows.add(new String[]{"I", "Parental PIN Protection", "Set, change, or turn off your 4-digit PIN", pinEnabled ? "ENABLED" : "OFF"});
            actions.add(() -> configureParentalPin(pinEnabled));
            rows.add(new String[]{"I", "Require PIN on App Start", "Ask for PIN before opening the app", lockStartup && pinEnabled ? "ON" : "OFF"});
            actions.add(() -> {
                if (!pinEnabled) {
                    Toast.makeText(this, "Set a Parental PIN first", Toast.LENGTH_SHORT).show();
                    return;
                }
                prefs.edit().putBoolean("parental_lock_startup", !lockStartup).apply();
                renderSettingsScreen();
            });
            rows.add(new String[]{"I", "Require PIN for Settings", "Lock Settings behind your 4-digit PIN", lockSettings && pinEnabled ? "ON" : "OFF"});
            actions.add(() -> {
                if (!pinEnabled) {
                    Toast.makeText(this, "Set a Parental PIN first", Toast.LENGTH_SHORT).show();
                    return;
                }
                prefs.edit().putBoolean("parental_lock_settings", !lockSettings).apply();
                renderSettingsScreen();
            });
            rows.add(new String[]{"I", "Require PIN for Adult Groups", "Prompt for PIN if unhiding or viewing adult groups", lockAdult && pinEnabled ? "ON" : "OFF"});
            actions.add(() -> {
                if (!pinEnabled) {
                    Toast.makeText(this, "Set a Parental PIN first", Toast.LENGTH_SHORT).show();
                    return;
                }
                prefs.edit().putBoolean("parental_lock_adult", !lockAdult).apply();
                renderSettingsScreen();
            });

            rows.add(new String[]{"H", "BACKUP & RESTORE", ""});
            actions.add(null);
            rows.add(new String[]{"I", "📱  Phone Web Backup / Restore (QR)", "Download or upload backup JSON from your phone browser", "OPEN QR"});
            actions.add(() -> openQrPhoneSetupDialog(this::renderSettingsScreen));
            rows.add(new String[]{"I", "💾  Save Backup to Device", "Export playlists, favourites, progress & settings JSON", "EXPORT"});
            actions.add(this::backupToDevice);
            rows.add(new String[]{"I", "📥  Restore Backup from Device", "Load saved canadian-iptv-backup.json on this TV", "IMPORT"});
            actions.add(this::restoreFromDevice);
        };
        buildRows.run();

        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(DIVIDER));
        list.setDividerHeight(1);
        list.setItemsCanFocus(false);
        list.setSelector(new ColorDrawable(RED_DARK));
        list.setDrawSelectorOnTop(false);
        contentPane.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));

        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int position) { return rows.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public boolean isEnabled(int position) { return !"H".equals(rows.get(position)[0]); }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                String[] rowData = rows.get(position);
                if ("H".equals(rowData[0])) {
                    LinearLayout headerRow = new LinearLayout(MainActivity.this);
                    headerRow.setBackgroundColor(RAIL_BG);
                    headerRow.setPadding(dp(18), dp(10), dp(18), dp(6));
                    TextView hText = text(rowData[1], 11, RED, true);
                    hText.setLetterSpacing(0.10f);
                    headerRow.addView(hText);
                    return headerRow;
                }
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(18), dp(10), dp(18), dp(10));
                row.setMinimumHeight(dp(54));

                LinearLayout left = new LinearLayout(MainActivity.this);
                left.setOrientation(LinearLayout.VERTICAL);
                row.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
                left.addView(text(rowData[1], 14, WHITE, true));
                TextView sub = text(rowData[2], 11, MUTED, false);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams sp = params(-1, -2);
                sp.topMargin = dp(2);
                left.addView(sub, sp);

                TextView val = text(rowData[3], 12, "ON".equals(rowData[3]) || "ENABLED".equals(rowData[3]) ? GREEN : WHITE, true);
                val.setPadding(dp(12), dp(6), dp(12), dp(6));
                val.setBackground(round(PANEL_LIGHT, 6));
                LinearLayout.LayoutParams vp = params(-2, -2);
                vp.leftMargin = dp(12);
                row.addView(val, vp);
                return row;
            }
        });

        list.setOnItemClickListener((parent, view, position, id) -> {
            Runnable action = actions.get(position);
            if (action != null) action.run();
        });

        setContentView(root);
        list.requestFocus();
    }

    private void showSubtitleLanguageDialog(Runnable onUpdated) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        String cur = prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng");
        int curIdx = 0;
        for (int i = 0; i < OpenSubtitlesV3Helper.LANG_CODES.length; i++) {
            if (OpenSubtitlesV3Helper.LANG_CODES[i].equalsIgnoreCase(cur)) {
                curIdx = i;
                break;
            }
        }
        Dialog d = ThemeDialogs.showMenu(this, "🌐", "Preferred Subtitle Language",
            OpenSubtitlesV3Helper.LANG_LABELS, curIdx, idx -> {
                prefs.edit().putString(OpenSubtitlesV3Helper.PREF_SUB_LANG, OpenSubtitlesV3Helper.LANG_CODES[idx]).apply();
                if (lastOpenSubBundle != null && !lastOpenSubBundleUrl.isEmpty()) {
                    lastOpenSubBundle = null;
                    lastOpenSubBundleUrl = "";
                }
                if (onUpdated != null) onUpdated.run();
            }, "CANCEL");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void showSubtitleSizeDialog(Runnable onUpdated) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        int curSp = prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_TEXT_SP, 24);
        int curIdx = 1;
        for (int i = 0; i < OpenSubtitlesV3Helper.TEXT_SP_VALUES.length; i++) {
            if (OpenSubtitlesV3Helper.TEXT_SP_VALUES[i] == curSp) {
                curIdx = i;
                break;
            }
        }
        Dialog d = ThemeDialogs.showMenu(this, "Aa", "Subtitle Text Size",
            OpenSubtitlesV3Helper.TEXT_SP_LABELS, curIdx, idx -> {
                prefs.edit().putInt(OpenSubtitlesV3Helper.PREF_SUB_TEXT_SP, OpenSubtitlesV3Helper.TEXT_SP_VALUES[idx]).apply();
                if (playerOpen && activePlayerView != null) {
                    OpenSubtitlesV3Helper.applySubtitleViewStyle(activePlayerView, prefs, prefs.getInt("screen_margin_dp", 0));
                }
                if (onUpdated != null) onUpdated.run();
            }, "CANCEL");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void showSubtitleStyleDialog(Runnable onUpdated) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        int curStyle = Math.max(0, Math.min(OpenSubtitlesV3Helper.STYLE_LABELS.length - 1,
            prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_STYLE, 0)));
        Dialog d = ThemeDialogs.showMenu(this, "🎨", "Subtitle Appearance Style",
            OpenSubtitlesV3Helper.STYLE_LABELS, curStyle, idx -> {
                prefs.edit().putInt(OpenSubtitlesV3Helper.PREF_SUB_STYLE, idx).apply();
                if (playerOpen && activePlayerView != null) {
                    OpenSubtitlesV3Helper.applySubtitleViewStyle(activePlayerView, prefs, prefs.getInt("screen_margin_dp", 0));
                }
                if (onUpdated != null) onUpdated.run();
            }, "CANCEL");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void configureParentalPin(boolean currentlyEnabled) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        if (!currentlyEnabled) {
            ThemeDialogs.showPinDialog(this, "Set 4-Digit PIN", "Enter a new 4-digit Parental PIN", true, pin -> {
                prefs.edit().putString("parental_pin", pin).putBoolean("parental_enabled", true).apply();
                parentalUnlocked = true;
                Toast.makeText(this, "Parental PIN enabled", Toast.LENGTH_SHORT).show();
                renderSettingsScreen();
            }, null);
        } else {
            String[] opts = {"Change 4-Digit PIN", "Disable Parental PIN"};
            ThemeDialogs.showMenu(this, "🔒", "Parental PIN Options", opts, -1, idx -> {
                if (idx == 0) {
                    ThemeDialogs.showPinDialog(this, "New 4-Digit PIN", "Enter your new 4-digit PIN", true, pin -> {
                        prefs.edit().putString("parental_pin", pin).putBoolean("parental_enabled", true).apply();
                        Toast.makeText(this, "PIN updated", Toast.LENGTH_SHORT).show();
                        renderSettingsScreen();
                    }, null);
                } else {
                    prefs.edit().putBoolean("parental_enabled", false)
                        .putBoolean("parental_lock_startup", false)
                        .putBoolean("parental_lock_settings", false)
                        .putBoolean("parental_lock_adult", false).apply();
                    Toast.makeText(this, "Parental PIN disabled", Toast.LENGTH_SHORT).show();
                    renderSettingsScreen();
                }
            }, "CANCEL");
        }
    }

    private void openManageHiddenGroupsDialog() {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        Set<String> hidden = PlaylistStore.loadHiddenGroups(prefs);
        if (hidden.isEmpty()) {
            ThemeDialogs.showMessage(this, "☰", "Hidden Groups", "No groups are currently hidden. Long-press a category in TV Guide to hide it.", "OK", null);
            return;
        }
        ArrayList<String> items = new ArrayList<>();
        ArrayList<String> keys = new ArrayList<>(hidden);
        for (String g : keys) items.add("Unhide: " + g);
        items.add("✓   Unhide All Groups");
        ThemeDialogs.showMenu(this, "☰", "Hidden Groups (" + keys.size() + ")", items.toArray(new String[0]), -1, idx -> {
            if (idx == keys.size()) {
                hidden.clear();
                PlaylistStore.saveHiddenGroups(prefs, hidden);
                Toast.makeText(this, "All groups unhidden", Toast.LENGTH_SHORT).show();
            } else if (idx >= 0 && idx < keys.size()) {
                hidden.remove(keys.get(idx));
                PlaylistStore.saveHiddenGroups(prefs, hidden);
                Toast.makeText(this, "Unhid " + keys.get(idx), Toast.LENGTH_SHORT).show();
            }
            renderSettingsScreen();
        }, "CLOSE");
    }

    private java.io.File deviceBackupFile() {
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        return new java.io.File(dir, "canadian-iptv-backup.json");
    }

    private void backupToDevice() {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        java.io.File target = deviceBackupFile();
        try (java.io.BufferedWriter w = new java.io.BufferedWriter(new java.io.FileWriter(target))) {
            w.write(PlaylistStore.exportBackupJson(prefs, this::decrypt));
            w.flush();
            ThemeDialogs.showMessage(this, "💾", "Backup Saved",
                "Exported playlists, favourites, recent channels, watch progress, and settings.\n\nLocation:\n" + target.getAbsolutePath()
                + "\n\nTip: Use Phone Web Backup (QR) to download a copy straight to your phone.",
                "OK", null);
        } catch (Exception e) {
            ThemeDialogs.showMessage(this, "!", "Backup Failed", "Could not save backup: " + safeError(e), "OK", null);
        }
    }

    private void restoreFromDevice() {
        java.io.File target = deviceBackupFile();
        if (!target.exists()) {
            ThemeDialogs.showMessage(this, "📥", "No Device Backup Found",
                "No backup file was found at:\n" + target.getAbsolutePath() + "\n\nYou can also upload a JSON backup using Phone Web Backup / Restore (QR).",
                "OK", null);
            return;
        }
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(target))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            boolean ok = PlaylistStore.importBackupJson(getSharedPreferences("canadian_iptv", MODE_PRIVATE), sb.toString(), this::encrypt);
            if (ok) {
                reloadAppStateFromPrefs();
                invalidateRuntimeCatalogCaches();
                Toast.makeText(this, "Backup restored successfully!", Toast.LENGTH_LONG).show();
                renderSettingsScreen();
            } else {
                ThemeDialogs.showMessage(this, "!", "Restore Failed", "The backup file could not be read.", "OK", null);
            }
        } catch (Exception e) {
            ThemeDialogs.showMessage(this, "!", "Restore Failed", "Could not restore backup: " + safeError(e), "OK", null);
        }
    }

    private void openQrPhoneSetupDialog(Runnable onUpdated) {
        if (activeQrServer != null) {
            activeQrServer.stop();
            activeQrServer = null;
        }
        LocalQrSetupServer server = new LocalQrSetupServer(new LocalQrSetupServer.Listener() {
            @Override public void onPlaylistSubmitted(PlaylistStore.PlaylistSource source) {
                runOnUiThread(() -> {
                    android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
                    playlists.add(source);
                    syncActiveCredentialsFromPlaylists(prefs, true);
                    invalidateRuntimeCatalogCaches();
                    prefs.edit().putLong("live_catalog_saved_at", 0L)
                        .putLong("movies_catalog_saved_at", 0L)
                        .putLong("series_catalog_saved_at", 0L).apply();
                    Toast.makeText(MainActivity.this, "Added playlist: " + source.name, Toast.LENGTH_LONG).show();
                    if (onUpdated != null) onUpdated.run();
                });
            }

            @Override public String onExportBackupJson() {
                return PlaylistStore.exportBackupJson(getSharedPreferences("canadian_iptv", MODE_PRIVATE), MainActivity.this::decrypt);
            }

            @Override public boolean onRestoreBackupJson(String json) {
                boolean ok = PlaylistStore.importBackupJson(getSharedPreferences("canadian_iptv", MODE_PRIVATE), json, MainActivity.this::encrypt);
                if (ok) {
                    runOnUiThread(() -> {
                        reloadAppStateFromPrefs();
                        invalidateRuntimeCatalogCaches();
                        Toast.makeText(MainActivity.this, "Backup restored from phone!", Toast.LENGTH_LONG).show();
                        if (onUpdated != null) onUpdated.run();
                    });
                }
                return ok;
            }
        });
        try {
            String url = server.start();
            activeQrServer = server;
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setGravity(Gravity.CENTER_HORIZONTAL);

            TextView hint = text("Scan with your phone camera (on the same Wi-Fi network) to enter Xtream Codes, M3U URLs, or transfer JSON backups:", 13, WHITE, false);
            content.addView(hint, params(-1, -2));

            Bitmap qrBmp = LocalQrSetupServer.generateQrBitmap(url, dp(210));
            if (qrBmp != null) {
                LinearLayout qrFrame = new LinearLayout(this);
                qrFrame.setBackground(round(Color.WHITE, 12));
                qrFrame.setPadding(dp(12), dp(12), dp(12), dp(12));
                qrFrame.setGravity(Gravity.CENTER);
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qrBmp);
                qrFrame.addView(iv, new LinearLayout.LayoutParams(dp(200), dp(200)));
                LinearLayout.LayoutParams qfp = params(-2, -2);
                qfp.topMargin = dp(14);
                content.addView(qrFrame, qfp);
            }

            TextView urlView = text(url, 14, RED, true);
            urlView.setGravity(Gravity.CENTER);
            urlView.setPadding(dp(12), dp(10), dp(12), dp(10));
            urlView.setBackground(round(PANEL, 8));
            LinearLayout.LayoutParams up = params(-1, -2);
            up.topMargin = dp(12);
            content.addView(urlView, up);

            ThemeDialogs.showCustom(this, "📱", "Setup via Phone Browser", "LOCAL WI-FI QR", content, "CLOSE", d -> {
                if (activeQrServer != null) {
                    activeQrServer.stop();
                    activeQrServer = null;
                }
            }, null);
        } catch (Exception e) {
            server.stop();
            ThemeDialogs.showMessage(this, "!", "Phone Setup Unavailable", "Could not start local Wi-Fi server: " + safeError(e), "OK", null);
        }
    }

    private long catalogueRefreshInterval() {
        int choice = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getInt("catalog_refresh_choice", 2);
        return REFRESH_INTERVALS[Math.max(0, Math.min(5, choice))];
    }

    private void showProviderLogin() {
        showProviderLogin(playlists.isEmpty() ? null : playlists.get(0).id, null);
    }

    private void showProviderLogin(String editPlaylistId, String newModeType) {
        activeBrowseSection = "PROVIDER";
        LinearLayout root = createRoot("PROVIDER");
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);

        // Top Banner matching Home / Live TV / My List
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackgroundColor(PANEL);
        banner.setPadding(dp(18), dp(12), dp(18), dp(12));
        contentPane.addView(banner, params(-1, 92));

        LinearLayout bannerLeft = new LinearLayout(this);
        bannerLeft.setOrientation(LinearLayout.VERTICAL);
        banner.addView(bannerLeft, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerLeft.addView(titleRow, params(-1, -2));
        titleRow.addView(text("Sources & Playlists", 20, WHITE, true));
        TextView badge = text("XTREAM + M3U", 10, RED, true);
        badge.setPadding(dp(10), dp(2), dp(8), dp(2));
        titleRow.addView(badge);

        String acctSummary;
        PlaylistStore.PlaylistSource primary = findPrimaryXtreamPlaylist();
        if (primary != null) {
            String exp = primary.expiryDisplay.isEmpty() ? "Unknown expiry" : "Exp " + primary.expiryDisplay;
            String conns = (!primary.activeCons.isEmpty() && !primary.maxCons.isEmpty())
                ? " • Conns " + primary.activeCons + "/" + primary.maxCons : "";
            acctSummary = enabledPlaylistCount() + " active playlist" + (enabledPlaylistCount() == 1 ? "" : "s")
                + " • " + primary.name + " (" + exp + conns + ")";
        } else {
            acctSummary = playlists.isEmpty()
                ? "Add an Xtream Codes account or M3U playlist — or scan QR from your phone."
                : enabledPlaylistCount() + " of " + playlists.size() + " playlist(s) enabled";
        }
        TextView summaryView = text(acctSummary, 12, MUTED, false);
        summaryView.setSingleLine(true);
        summaryView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sumLp = params(-1, -2);
        sumLp.topMargin = dp(4);
        bannerLeft.addView(summaryView, sumLp);

        LinearLayout bannerBtns = new LinearLayout(this);
        bannerBtns.setOrientation(LinearLayout.HORIZONTAL);
        banner.addView(bannerBtns, params(-2, -2));

        TextView qrBtn = ThemeDialogs.pill(this, "📱  Phone QR", PANEL_LIGHT, DIVIDER);
        qrBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        qrBtn.setOnClickListener(v -> openQrPhoneSetupDialog(this::showProviderLogin));
        LinearLayout.LayoutParams qbp = params(-2, -2);
        qbp.rightMargin = dp(8);
        bannerBtns.addView(qrBtn, qbp);

        TextView addXtreamBtn = ThemeDialogs.pill(this, "+ Xtream", RED_DARK, RED);
        addXtreamBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        addXtreamBtn.setOnClickListener(v -> showProviderLogin(null, "xtream"));
        LinearLayout.LayoutParams axb = params(-2, -2);
        axb.rightMargin = dp(8);
        bannerBtns.addView(addXtreamBtn, axb);

        TextView addM3uBtn = ThemeDialogs.pill(this, "+ M3U", PANEL_LIGHT, DIVIDER);
        addM3uBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        addM3uBtn.setOnClickListener(v -> showProviderLogin(null, "m3u"));
        bannerBtns.addView(addM3uBtn, params(-2, -2));

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        // 2-Column Workspace: Saved Playlists (Left) + Playlist Editor Card (Right)
        LinearLayout workspace = new LinearLayout(this);
        workspace.setOrientation(LinearLayout.HORIZONTAL);
        contentPane.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout listPane = new LinearLayout(this);
        listPane.setOrientation(LinearLayout.VERTICAL);
        listPane.setBackgroundColor(GROUP_BG);
        workspace.addView(listPane, new LinearLayout.LayoutParams(dp(265), -1));

        LinearLayout listHeader = new LinearLayout(this);
        listHeader.setOrientation(LinearLayout.HORIZONTAL);
        listHeader.setGravity(Gravity.CENTER_VERTICAL);
        listHeader.setPadding(dp(14), dp(10), dp(14), dp(10));
        listPane.addView(listHeader, params(-1, -2));
        TextView listHeading = text("SAVED SOURCES", 11, MUTED, true);
        listHeading.setLetterSpacing(0.10f);
        listHeader.addView(listHeading, new LinearLayout.LayoutParams(0, -2, 1f));
        listHeader.addView(text(playlists.size() + " saved", 11, MUTED, false));

        View lhDiv = new View(this);
        lhDiv.setBackgroundColor(DIVIDER);
        listPane.addView(lhDiv, params(-1, 1));

        PlaylistStore.PlaylistSource foundEdit = null;
        if (editPlaylistId != null && newModeType == null) {
            for (PlaylistStore.PlaylistSource s : playlists) {
                if (editPlaylistId.equals(s.id)) { foundEdit = s; break; }
            }
        }
        final PlaylistStore.PlaylistSource editingSource = foundEdit;

        ListView savedList = new ListView(this);
        savedList.setDivider(new ColorDrawable(DIVIDER));
        savedList.setDividerHeight(1);
        savedList.setItemsCanFocus(false);
        savedList.setSelector(new ColorDrawable(RED));
        savedList.setDrawSelectorOnTop(false);
        listPane.addView(savedList, new LinearLayout.LayoutParams(-1, 0, 1f));

        savedList.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return Math.max(1, playlists.size()); }
            @Override public Object getItem(int position) { return playlists.isEmpty() ? null : playlists.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public boolean isEnabled(int position) { return !playlists.isEmpty(); }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                if (playlists.isEmpty()) {
                    TextView empty = text("No playlists yet.\nUse + Xtream, + M3U, or Phone QR.", 12, MUTED, false);
                    empty.setPadding(dp(14), dp(18), dp(14), dp(18));
                    return empty;
                }
                PlaylistStore.PlaylistSource src = playlists.get(position);
                boolean selected = editingSource != null && src.id.equals(editingSource.id);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(10), dp(12), dp(10));
                row.setBackgroundColor(selected ? RED_DARK : Color.TRANSPARENT);

                LinearLayout top = new LinearLayout(MainActivity.this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                row.addView(top, params(-1, -2));

                TextView dot = text("● ", 11, src.enabled ? GREEN : MUTED, true);
                top.addView(dot, params(-2, -2));

                TextView nm = text(src.name, 13, WHITE, true);
                nm.setSingleLine(true);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView tp = text(src.isM3u() ? "M3U" : "XTREAM", 9, src.isM3u() ? MUTED : RED, true);
                tp.setPadding(dp(6), dp(2), dp(6), dp(2));
                tp.setBackground(round(PANEL_LIGHT, 4));
                top.addView(tp, params(-2, -2));

                String subLine;
                if (src.isM3u()) {
                    subLine = src.m3uUrl;
                } else {
                    String exp = src.expiryDisplay.isEmpty() ? "" : " • Exp " + src.expiryDisplay;
                    subLine = src.server.replaceFirst("^https?://", "") + exp;
                }
                TextView sub = text(subLine, 11, MUTED, false);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subP = params(-1, -2);
                subP.topMargin = dp(3);
                row.addView(sub, subP);
                return row;
            }
        });

        savedList.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < playlists.size()) {
                showProviderLogin(playlists.get(position).id, null);
            }
        });

        savedList.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= playlists.size()) return false;
            PlaylistStore.PlaylistSource src = playlists.get(position);
            String[] opts = {
                src.enabled ? "⏸  Pause / Disable Playlist" : "▶  Enable Playlist",
                "✎  Edit Playlist Details",
                "✕  Delete Playlist"
            };
            ThemeDialogs.showMenu(this, "⇄", src.name, opts, -1, idx -> {
                if (idx == 0) {
                    src.enabled = !src.enabled;
                    syncActiveCredentialsFromPlaylists(prefs, true);
                    invalidateRuntimeCatalogCaches();
                    prefs.edit().putLong("live_catalog_saved_at", 0L)
                        .putLong("movies_catalog_saved_at", 0L)
                        .putLong("series_catalog_saved_at", 0L).apply();
                    showProviderLogin(src.id, null);
                } else if (idx == 1) {
                    showProviderLogin(src.id, null);
                } else if (idx == 2) {
                    playlists.remove(position);
                    syncActiveCredentialsFromPlaylists(prefs, true);
                    invalidateRuntimeCatalogCaches();
                    prefs.edit().putLong("live_catalog_saved_at", 0L)
                        .putLong("movies_catalog_saved_at", 0L)
                        .putLong("series_catalog_saved_at", 0L).apply();
                    showProviderLogin(playlists.isEmpty() ? null : playlists.get(0).id, null);
                }
            }, "CANCEL");
            return true;
        });

        View colDiv = new View(this);
        colDiv.setBackgroundColor(DIVIDER);
        workspace.addView(colDiv, params(1, -1));

        // Right Column: Sleek Editor Form
        ScrollView formScroll = new ScrollView(this);
        formScroll.setFillViewport(true);
        workspace.addView(formScroll, new LinearLayout.LayoutParams(0, -1, 1f));

        LinearLayout formContainer = new LinearLayout(this);
        formContainer.setOrientation(LinearLayout.VERTICAL);
        formContainer.setPadding(dp(20), dp(16), dp(20), dp(20));
        formScroll.addView(formContainer, params(-1, -2));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(18));
        GradientDrawable cardBg = round(PANEL, 12);
        cardBg.setStroke(dp(1), DIVIDER);
        card.setBackground(cardBg);
        formContainer.addView(card, params(-1, -2));

        final String[] formType = {newModeType != null ? newModeType : (editingSource != null ? editingSource.type : "xtream")};
        final String[] formFormat = {editingSource != null ? editingSource.outputFormat : prefs.getString("live_output_format", "ts")};

        LinearLayout cardTop = new LinearLayout(this);
        cardTop.setOrientation(LinearLayout.HORIZONTAL);
        cardTop.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(cardTop, params(-1, -2));
        cardTop.addView(text(editingSource != null ? "Edit Playlist" : "Add New Playlist", 16, WHITE, true),
            new LinearLayout.LayoutParams(0, -2, 1f));

        TextView modeXtreamPill = ThemeDialogs.pill(this, "XTREAM CODES",
            "xtream".equals(formType[0]) ? RED_DARK : PANEL_LIGHT, "xtream".equals(formType[0]) ? RED : DIVIDER);
        modeXtreamPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams mxp = params(-2, -2);
        mxp.rightMargin = dp(8);
        cardTop.addView(modeXtreamPill, mxp);

        TextView modeM3uPill = ThemeDialogs.pill(this, "M3U PLAYLIST",
            "m3u".equals(formType[0]) ? RED_DARK : PANEL_LIGHT, "m3u".equals(formType[0]) ? RED : DIVIDER);
        modeM3uPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        cardTop.addView(modeM3uPill, params(-2, -2));

        EditText nameField = inputField("Playlist Name (e.g. Canadian IPTV Main)");
        EditText serverField = inputField("Xtream Server URL (http://provider.com:8080)");
        EditText userField = inputField("Username");
        EditText passField = inputField("Password");
        passField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText m3uUrlField = inputField("M3U / M3U8 Playlist URL (https://example.com/list.m3u)");
        EditText m3uEpgField = inputField("Optional XMLTV EPG URL (leave blank if built into M3U)");

        if (editingSource != null) {
            nameField.setText(editingSource.name);
            serverField.setText(editingSource.server);
            userField.setText(editingSource.user);
            passField.setText(editingSource.pass);
            m3uUrlField.setText(editingSource.m3uUrl);
            m3uEpgField.setText(editingSource.epgUrl);
        }

        LinearLayout.LayoutParams nameLp = fieldParams();
        nameLp.width = -1;
        card.addView(nameField, nameLp);

        // Xtream section container
        LinearLayout xtreamBox = new LinearLayout(this);
        xtreamBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(xtreamBox, params(-1, -2));

        LinearLayout.LayoutParams srvLp = fieldParams(); srvLp.width = -1; xtreamBox.addView(serverField, srvLp);
        LinearLayout.LayoutParams usrLp = fieldParams(); usrLp.width = -1; xtreamBox.addView(userField, usrLp);

        LinearLayout passRow = new LinearLayout(this);
        passRow.setOrientation(LinearLayout.HORIZONTAL);
        passRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prLp = params(-1, 48);
        prLp.topMargin = dp(10);
        xtreamBox.addView(passRow, prLp);
        passRow.addView(passField, new LinearLayout.LayoutParams(0, -1, 1f));

        final boolean[] passVisible = {false};
        TextView showPassBtn = ThemeDialogs.pill(this, "SHOW", PANEL_LIGHT, DIVIDER);
        showPassBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams spbLp = params(-2, 46);
        spbLp.leftMargin = dp(8);
        passRow.addView(showPassBtn, spbLp);
        showPassBtn.setOnClickListener(v -> {
            passVisible[0] = !passVisible[0];
            passField.setInputType(InputType.TYPE_CLASS_TEXT | (passVisible[0]
                ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            passField.setSelection(passField.getText().length());
            showPassBtn.setText(passVisible[0] ? "HIDE" : "SHOW");
        });

        LinearLayout fmtRow = new LinearLayout(this);
        fmtRow.setOrientation(LinearLayout.HORIZONTAL);
        fmtRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fmp = params(-1, -2);
        fmp.topMargin = dp(10);
        xtreamBox.addView(fmtRow, fmp);
        fmtRow.addView(text("Live Output Format:", 12, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView fmtToggle = ThemeDialogs.pill(this, "m3u8".equals(formFormat[0]) ? "HLS (.m3u8)" : "MPEG-TS (.ts)", PANEL_LIGHT, DIVIDER);
        fmtToggle.setPadding(dp(12), dp(6), dp(12), dp(6));
        fmtRow.addView(fmtToggle, params(-2, -2));
        fmtToggle.setOnClickListener(v -> {
            formFormat[0] = "m3u8".equals(formFormat[0]) ? "ts" : "m3u8";
            fmtToggle.setText("m3u8".equals(formFormat[0]) ? "HLS (.m3u8)" : "MPEG-TS (.ts)");
        });

        // M3U section container
        LinearLayout m3uBox = new LinearLayout(this);
        m3uBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(m3uBox, params(-1, -2));
        LinearLayout.LayoutParams muLp = fieldParams(); muLp.width = -1; m3uBox.addView(m3uUrlField, muLp);
        LinearLayout.LayoutParams meLp = fieldParams(); meLp.width = -1; m3uBox.addView(m3uEpgField, meLp);

        Runnable applyModeVisibility = () -> {
            boolean isM3u = "m3u".equals(formType[0]);
            xtreamBox.setVisibility(isM3u ? View.GONE : View.VISIBLE);
            m3uBox.setVisibility(isM3u ? View.VISIBLE : View.GONE);
            modeXtreamPill.setBackground(round(!isM3u ? RED_DARK : PANEL_LIGHT, 8));
            modeM3uPill.setBackground(round(isM3u ? RED_DARK : PANEL_LIGHT, 8));
        };
        applyModeVisibility.run();

        modeXtreamPill.setOnClickListener(v -> {
            formType[0] = "xtream";
            applyModeVisibility.run();
        });
        modeM3uPill.setOnClickListener(v -> {
            formType[0] = "m3u";
            applyModeVisibility.run();
        });

        // Account Expiry / Connection Stats Strip if Xtream source has verified metadata
        if (editingSource != null && editingSource.isXtream() && !editingSource.expiryDisplay.isEmpty()) {
            LinearLayout acctCard = new LinearLayout(this);
            acctCard.setOrientation(LinearLayout.HORIZONTAL);
            acctCard.setBackground(round(RAIL_BG, 8));
            acctCard.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout.LayoutParams acp = params(-1, -2);
            acp.topMargin = dp(10);
            card.addView(acctCard, acp);
            String st = editingSource.accountStatus.isEmpty() ? "Active" : editingSource.accountStatus;
            String conns = (!editingSource.activeCons.isEmpty() && !editingSource.maxCons.isEmpty())
                ? "  •  Conns: " + editingSource.activeCons + "/" + editingSource.maxCons : "";
            acctCard.addView(text("Status: " + st + "  •  Expires: " + editingSource.expiryDisplay + conns, 11, GREEN, true));
        }

        TextView statusView = text("Credentials & playlists stay encrypted locally on this device.", 12, MUTED, false);
        LinearLayout.LayoutParams stLp = params(-1, -2);
        stLp.topMargin = dp(10);
        card.addView(statusView, stLp);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arLp = params(-1, -2);
        arLp.topMargin = dp(12);
        card.addView(actionRow, arLp);

        TextView connectBtn = ThemeDialogs.pill(this, "SAVE & LOAD CHANNELS", RED_DARK, RED);
        connectBtn.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams cbp = params(-2, -2);
        cbp.rightMargin = dp(8);
        actionRow.addView(connectBtn, cbp);

        TextView saveOnlyBtn = ThemeDialogs.pill(this, "SAVE ONLY", PANEL_LIGHT, DIVIDER);
        saveOnlyBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams sop = params(-2, -2);
        sop.rightMargin = dp(8);
        actionRow.addView(saveOnlyBtn, sop);

        if (editingSource != null) {
            TextView toggleBtn = ThemeDialogs.pill(this, editingSource.enabled ? "PAUSE" : "ENABLE", PANEL_LIGHT, DIVIDER);
            toggleBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams tbp = params(-2, -2);
            tbp.rightMargin = dp(8);
            actionRow.addView(toggleBtn, tbp);
            toggleBtn.setOnClickListener(v -> {
                editingSource.enabled = !editingSource.enabled;
                syncActiveCredentialsFromPlaylists(prefs, true);
                providerChannelCache = null;
                showProviderLogin(editingSource.id, null);
            });

            TextView delBtn = ThemeDialogs.pill(this, "DELETE", RED_DARK, RED);
            delBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            actionRow.addView(delBtn, params(-2, -2));
            delBtn.setOnClickListener(v -> ThemeDialogs.showMessage(this, "✕", "Delete Playlist?",
                "Remove \"" + editingSource.name + "\" from Canadian IPTV?", "DELETE", () -> {
                    playlists.remove(editingSource);
                    syncActiveCredentialsFromPlaylists(prefs, true);
                    providerChannelCache = null;
                    showProviderLogin(playlists.isEmpty() ? null : playlists.get(0).id, null);
                }, null, null, "CANCEL", null));
        }

        java.util.function.Consumer<Boolean> submitHandler = openLiveAfter -> {
            String pName = nameField.getText().toString().trim();
            if ("m3u".equals(formType[0])) {
                String mUrl = m3uUrlField.getText().toString().trim();
                String epg = m3uEpgField.getText().toString().trim();
                if (mUrl.isEmpty()) {
                    showInfo("Missing M3U URL", "Enter the full M3U or M3U8 playlist URL.");
                    return;
                }
                if (pName.isEmpty()) pName = "M3U Playlist";
                PlaylistStore.PlaylistSource target = editingSource != null ? editingSource : new PlaylistStore.PlaylistSource();
                if (target.id == null || target.id.isEmpty()) target.id = java.util.UUID.randomUUID().toString();
                target.name = pName;
                target.type = "m3u";
                target.enabled = true;
                target.m3uUrl = mUrl;
                target.epgUrl = epg;
                statusView.setText("Validating M3U playlist…");
                connectBtn.setEnabled(false);
                playlistExecutor.execute(() -> {
                    String err = null;
                    int count = 0;
                    try {
                        ArrayList<String[]> parsed = PlaylistStore.loadM3uSource(this, target, 0L, true);
                        count = parsed.size();
                        if (count == 0) err = "The M3U playlist loaded, but contained 0 playable channels.";
                    } catch (Exception e) {
                        err = "Could not load M3U: " + safeError(e);
                    }
                    final String fErr = err;
                    final int fCount = count;
                    runOnUiThread(() -> {
                        connectBtn.setEnabled(true);
                        if (fErr != null) {
                            statusView.setText(fErr);
                            statusView.setTextColor(RED);
                            return;
                        }
                        if (!playlists.contains(target)) playlists.add(target);
                        syncActiveCredentialsFromPlaylists(prefs, true);
                        providerChannelCache = null;
                        Toast.makeText(MainActivity.this, "Saved M3U \"" + target.name + "\" (" + fCount + " channels)", Toast.LENGTH_SHORT).show();
                        if (openLiveAfter) showTvGuide();
                        else showProviderLogin(target.id, null);
                    });
                });
            } else {
                String srv = PlaylistStore.normalizeServerUrl(serverField.getText().toString());
                String usr = userField.getText().toString().trim();
                String pwd = passField.getText().toString();
                if (srv.isEmpty() || usr.isEmpty() || pwd.isEmpty()) {
                    showInfo("Missing details", "Enter Server URL, Username, and Password from your IPTV provider.");
                    return;
                }
                if (pName.isEmpty()) pName = "Xtream Provider";
                PlaylistStore.PlaylistSource target = editingSource != null ? editingSource : new PlaylistStore.PlaylistSource();
                if (target.id == null || target.id.isEmpty()) target.id = java.util.UUID.randomUUID().toString();
                target.name = pName;
                target.type = "xtream";
                target.enabled = true;
                target.server = srv;
                target.user = usr;
                target.pass = pwd;
                target.outputFormat = formFormat[0];

                connectBtn.setText("CONNECTING…");
                connectBtn.setEnabled(false);
                statusView.setText("Verifying Xtream account…");
                statusView.setTextColor(MUTED);
                playlistExecutor.execute(() -> {
                    String err = null;
                    JSONObject account = null;
                    try {
                        String api = srv + "/player_api.php?username=" + enc(usr) + "&password=" + enc(pwd);
                        account = new JSONObject(httpGet(api));
                        JSONObject info = account.optJSONObject("user_info");
                        if (info == null || info.optInt("auth", 0) != 1) {
                            err = "The provider rejected those credentials. Check server URL, username, and password.";
                        } else {
                            PlaylistStore.populateUserInfo(target, account);
                        }
                    } catch (Exception e) {
                        err = "Could not connect: " + safeError(e);
                    }
                    final String fErr = err;
                    runOnUiThread(() -> {
                        connectBtn.setText("SAVE & LOAD CHANNELS");
                        connectBtn.setEnabled(true);
                        if (fErr != null) {
                            statusView.setText(fErr);
                            statusView.setTextColor(RED);
                            return;
                        }
                        if (!playlists.contains(target)) playlists.add(target);
                        syncActiveCredentialsFromPlaylists(prefs, true);
                        invalidateRuntimeCatalogCaches();
                        prefs.edit().putLong("live_catalog_saved_at", 0L)
                            .putLong("movies_catalog_saved_at", 0L)
                            .putLong("series_catalog_saved_at", 0L).apply();
                        if (openLiveAfter) showTvGuide();
                        else showProviderLogin(target.id, null);
                    });
                });
            }
        };

        connectBtn.setOnClickListener(v -> submitHandler.accept(true));
        saveOnlyBtn.setOnClickListener(v -> submitHandler.accept(false));

        setContentView(root);
        focusFirst(root);
    }

    private EditText inputField(String hint) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextColor(WHITE);
        field.setHintTextColor(MUTED);
        field.setHint(hint);
        field.setTextSize(14);
        field.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable rest = round(PANEL_LIGHT, 8);
        rest.setStroke(dp(1), DIVIDER);
        field.setBackground(rest);
        field.setFocusable(true);
        field.setSelectAllOnFocus(false);
        field.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable bg = round(PANEL_LIGHT, 8);
            bg.setStroke(dp(focused ? 2 : 1), focused ? RED : DIVIDER);
            field.setBackground(bg);
        });
        return field;
    }

    private LinearLayout.LayoutParams fieldParams() {
        LinearLayout.LayoutParams p = params(520, 46);
        p.topMargin = dp(10);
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

    private String buildLiveCatalogCacheKey() {
        StringBuilder sb = new StringBuilder();
        String fmt = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getString("live_output_format", "ts");
        sb.append(fmt);
        for (PlaylistStore.PlaylistSource s : playlists) {
            if (!s.enabled) continue;
            sb.append('|').append(s.id).append(':').append(s.type).append(':').append(s.server)
              .append(':').append(s.user).append(':').append(s.m3uUrl).append(':').append(s.outputFormat);
        }
        return sb.toString();
    }

    private ProviderChannelData loadProviderChannelData() throws Exception {
        String cacheKey = buildLiveCatalogCacheKey();
        long now = System.currentTimeMillis();
        long refreshInterval = catalogueRefreshInterval();

        synchronized (this) {
            if (providerChannelCache != null && cacheKey.equals(providerChannelCacheKey)) {
                if (now - providerChannelCacheTime >= refreshInterval) {
                    scheduleProviderChannelRefresh(cacheKey);
                }
                return providerChannelCache;
            }
        }

        ProviderChannelData merged = loadAllSourcesInternal(refreshInterval, false);
        synchronized (this) {
            providerChannelCache = merged;
            providerChannelCacheKey = cacheKey;
            providerChannelCacheTime = System.currentTimeMillis();
        }
        return merged;
    }

    private ProviderChannelData loadAllSourcesInternal(long refreshInterval, boolean forceNetwork) throws Exception {
        LinkedHashMap<String, String> mergedCategories = new LinkedHashMap<>();
        ArrayList<String[]> mergedChannels = new ArrayList<>();
        ArrayList<PlaylistStore.PlaylistSource> activeSources = new ArrayList<>();
        for (PlaylistStore.PlaylistSource s : playlists) {
            if (!s.enabled) continue;
            if (s.isXtream() && !s.server.isEmpty() && !s.user.isEmpty() && !s.pass.isEmpty()) activeSources.add(s);
            else if (s.isM3u() && !s.m3uUrl.isEmpty()) activeSources.add(s);
        }
        boolean multiMode = activeSources.size() > 1;
        String globalFmt = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getString("live_output_format", "ts");
        Exception lastError = null;

        for (PlaylistStore.PlaylistSource src : activeSources) {
            try {
                if (src.isXtream()) {
                    ProviderChannelData xt = loadSingleXtreamSource(src, refreshInterval, forceNetwork);
                    String fmt = !src.outputFormat.isEmpty() ? src.outputFormat : globalFmt;
                    for (java.util.Map.Entry<String, String> ce : xt.categories.entrySet()) {
                        String key = multiMode ? ("xt_" + src.id + "_" + ce.getKey()) : ce.getKey();
                        String label = multiMode ? (src.name + " • " + ce.getValue()) : ce.getValue();
                        mergedCategories.put(key, label);
                    }
                    for (String[] ch : xt.channels) {
                        String rawCatId = ch[1];
                        String key = multiMode ? ("xt_" + src.id + "_" + rawCatId) : rawCatId;
                        String rewrittenUrl = PlaylistStore.rewriteLiveOutputFormat(ch[2], fmt);
                        if (ch.length > 6 && "1".equals(ch[6]) && !ch[4].isEmpty()) {
                            channelArchiveSupport.put(ch[4], Boolean.TRUE);
                        }
                        // [0]=name, [1]=catKey, [2]=url, [3]=logo, [4]=streamId, [5]=ext, [6]=archiveFlag, [7]=sourceName
                        mergedChannels.add(new String[]{
                            ch[0], key, rewrittenUrl, ch[3], ch[4], fmt,
                            ch.length > 6 ? ch[6] : "0", src.name
                        });
                    }
                } else if (src.isM3u()) {
                    ArrayList<String[]> m3uRows = PlaylistStore.loadM3uSource(this, src, refreshInterval, forceNetwork);
                    for (String[] row : m3uRows) {
                        String entryName = row[0] == null ? "" : row[0];
                        String rawGroup = row[1] == null ? "" : row[1];
                        String streamUrl = row[2] == null ? "" : row[2];
                        if (PlaylistStore.classifyM3uEpisode(entryName, rawGroup, streamUrl) != null
                                || PlaylistStore.isM3uMovieEntry(rawGroup, streamUrl)) {
                            continue;
                        }
                        String groupKey = row[4];
                        String label = multiMode ? (src.name + " • " + rawGroup) : rawGroup;
                        if (!mergedCategories.containsKey(groupKey)) mergedCategories.put(groupKey, label);
                        mergedChannels.add(new String[]{
                            entryName, groupKey, streamUrl, row[3], row[5], "m3u8", "0", src.name
                        });
                    }
                }
            } catch (Exception e) {
                lastError = e;
            }
        }
        if (mergedChannels.isEmpty() && lastError != null) throw lastError;
        mergedChannels.sort((a, b) -> naturalChannelCompare(a[0], b[0]));
        indexNormalizedChannelVersions(mergedChannels);
        return new ProviderChannelData(mergedChannels, mergedCategories);
    }

    private ProviderChannelData loadSingleXtreamSource(PlaylistStore.PlaylistSource src, long refreshInterval, boolean forceNetwork) throws Exception {
        long now = System.currentTimeMillis();
        String timePrefKey = "live_saved_at_" + Math.abs((src.server + "|" + src.user).hashCode());
        if (!forceNetwork) {
            ProviderChannelData disk = readProviderChannelCache(src);
            if (disk != null) {
                long savedAt = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getLong(timePrefKey, 0L);
                if (savedAt <= 0L) {
                    savedAt = getSharedPreferences("canadian_iptv", MODE_PRIVATE).getLong("live_catalog_saved_at", 0L);
                }
                if (savedAt <= 0L || now - savedAt >= refreshInterval) {
                    scheduleProviderChannelRefresh(buildLiveCatalogCacheKey());
                }
                return disk;
            }
        }
        return downloadSingleXtreamSource(src);
    }

    private void scheduleProviderChannelRefresh(String expectedCacheKey) {
        synchronized (this) {
            if (providerRefreshRunning) return;
            providerRefreshRunning = true;
        }
        catalogRefreshExecutor.execute(() -> {
            try {
                if (!buildLiveCatalogCacheKey().equals(expectedCacheKey)) return;
                ProviderChannelData refreshed = loadAllSourcesInternal(0L, true);
                synchronized (MainActivity.this) {
                    if (buildLiveCatalogCacheKey().equals(expectedCacheKey)) {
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

    private ProviderChannelData downloadSingleXtreamSource(PlaylistStore.PlaylistSource src) throws Exception {
        LinkedHashMap<String, String> categories = new LinkedHashMap<>();
        String credentials = "?username=" + enc(src.user) + "&password=" + enc(src.pass);
        try {
            HttpURLConnection catConn = openHttpGet(src.server + "/player_api.php" + credentials + "&action=get_live_categories");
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
        String encodedUser = pathPart(src.user);
        String encodedPass = pathPart(src.pass);
        String streamPrefix = src.server + "/live/" + encodedUser + "/" + encodedPass + "/";
        HttpURLConnection streamConn = openHttpGet(src.server + "/player_api.php" + credentials + "&action=get_live_streams");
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
                    String ext = !src.outputFormat.isEmpty() ? src.outputFormat : "ts";
                    String categoryId = "";
                    String icon = "";
                    String tvArchive = "0";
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
                        } else if ("tv_archive".equals(key)) {
                            String val = readJsonScalar(reader);
                            if ("1".equals(val) || "true".equalsIgnoreCase(val)) tvArchive = "1";
                        } else {
                            reader.skipValue();
                        }
                    }
                    reader.endObject();
                    if (id.isEmpty()) continue;
                    if (!categoryId.isEmpty() && !categories.containsKey(categoryId)) categories.put(categoryId, "Other");
                    String url = streamPrefix + id + "." + ext;
                    channels.add(new String[]{name, categoryId, url, icon, id, ext, tvArchive});
                }
                reader.endArray();
            }
        } finally {
            streamConn.disconnect();
        }
        channels.sort((a, b) -> naturalChannelCompare(a[0], b[0]));
        ProviderChannelData data = new ProviderChannelData(channels, categories);
        if (writeProviderChannelCache(src, data)) {
            long savedAt = System.currentTimeMillis();
            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                .putLong("live_saved_at_" + Math.abs((src.server + "|" + src.user).hashCode()), savedAt)
                .putLong("live_catalog_saved_at", savedAt).apply();
        }
        return data;
    }

    private java.io.File providerCacheFile(PlaylistStore.PlaylistSource src) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest((src.server + "|" + src.user).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte b : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", b));
            return new java.io.File(getFilesDir(), "live_catalog_" + key + ".json");
        } catch (Exception e) { return new java.io.File(getFilesDir(), "live_catalog.json"); }
    }

    private boolean writeProviderChannelCache(PlaylistStore.PlaylistSource src, ProviderChannelData data) {
        java.io.File target = providerCacheFile(src);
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
                    writer.name("archive").value(channel.length > 6 ? channel[6] : "0");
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

    private ProviderChannelData readProviderChannelCache(PlaylistStore.PlaylistSource src) {
        java.io.File file = providerCacheFile(src); if (!file.exists()) return null;
        try (JsonReader reader = new JsonReader(new java.io.BufferedReader(new java.io.FileReader(file)))) {
            reader.setLenient(true);
            LinkedHashMap<String, String> categories = new LinkedHashMap<>();
            ArrayList<String[]> channels = new ArrayList<>();
            String streamPrefix = src.server + "/live/" + pathPart(src.user) + "/" + pathPart(src.pass) + "/";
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
                        String archive = "0";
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
                            } else if ("archive".equals(key)) {
                                String val = readJsonScalar(reader);
                                if (!val.isEmpty()) archive = val;
                            } else reader.skipValue();
                        }
                        reader.endObject();
                        if (id.isEmpty()) continue;
                        channels.add(new String[]{name, category, streamPrefix + id + "." + ext, logo, id, ext, archive});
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

    private void indexNormalizedChannelVersions(List<String[]> rows) {
        synchronized (normalizedChannelVersions) {
            normalizedChannelVersions.clear();
            for (String[] ch : rows) {
                if (ch.length < 3) continue;
                String norm = PlaylistStore.normalizeChannelName(ch[0]);
                if (norm.isEmpty()) continue;
                ArrayList<String[]> bucket = normalizedChannelVersions.get(norm);
                if (bucket == null) {
                    bucket = new ArrayList<>();
                    normalizedChannelVersions.put(norm, bucket);
                }
                boolean seenUrl = false;
                for (String[] existing : bucket) {
                    if (existing[1].equals(ch[2])) { seenUrl = true; break; }
                }
                if (!seenUrl) {
                    String srcName = ch.length > 7 ? ch[7] : "";
                    bucket.add(new String[]{ch[0], ch[2], srcName});
                }
            }
        }
    }

    private ArrayList<String[]> findOtherChannelVersions(String channelTitle, String currentUrl) {
        String norm = PlaylistStore.normalizeChannelName(channelTitle);
        ArrayList<String[]> results = new ArrayList<>();
        if (norm.isEmpty()) return results;
        synchronized (normalizedChannelVersions) {
            ArrayList<String[]> bucket = normalizedChannelVersions.get(norm);
            if (bucket != null) {
                for (String[] entry : bucket) {
                    results.add(entry);
                }
            }
        }
        return results;
    }

    private void showChannelVersionsDialog(String channelTitle, String currentUrl) {
        ArrayList<String[]> versions = findOtherChannelVersions(channelTitle, currentUrl);
        if (versions.isEmpty()) {
            ThemeDialogs.showMessage(this, "⇄", "Other Channel Versions",
                "No other feeds matched \"" + channelTitle + "\" in the loaded playlists yet.\n\nOpen TV Guide or Free TV first, or add an additional playlist to combine feeds.",
                "OK", null);
            return;
        }
        String[] labels = new String[versions.size()];
        int currentIdx = -1;
        for (int i = 0; i < versions.size(); i++) {
            String[] v = versions.get(i);
            boolean isCurrent = v[1].equals(currentUrl);
            if (isCurrent) currentIdx = i;
            String src = v[2].isEmpty() ? "" : "  [" + v[2] + "]";
            labels[i] = (isCurrent ? "▶  " : "") + v[0] + src;
        }
        ThemeDialogs.showMenu(this, "⇄", "Switch Channel Version (" + versions.size() + ")", labels, currentIdx, idx -> {
            String[] picked = versions.get(idx);
            if (!picked[1].equals(currentUrl)) {
                playDemo(picked[0], picked[1], 0);
            }
        }, "CANCEL");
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

    private static final String VOD_SORT_LATEST = "latest_releases";
    private static final String VOD_SORT_RECENTLY_ADDED = "recently_added";
    private static final String VOD_SORT_POPULAR = "most_popular";
    private static final String VOD_SORT_TOP_RATED = "top_rated";
    private static final String VOD_SORT_AZ = "a_z";
    private static final String VOD_SORT_ZA = "z_a";
    private static final String VOD_SORT_DEFAULT = "provider_order";

    private static final String[][] VOD_SORT_OPTIONS = {
        {VOD_SORT_LATEST, "Latest Releases", "Latest"},
        {VOD_SORT_RECENTLY_ADDED, "Recently Added", "Added"},
        {VOD_SORT_POPULAR, "Most Popular", "Popular"},
        {VOD_SORT_TOP_RATED, "Top Rated (★)", "Top ★"},
        {VOD_SORT_AZ, "Title (A–Z)", "A–Z"},
        {VOD_SORT_ZA, "Title (Z–A)", "Z–A"},
        {VOD_SORT_DEFAULT, "Provider Order", "Default"}
    };

    private static final Pattern VOD_ISO_DATE = Pattern.compile("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})");
    private static final Pattern VOD_DMY_DATE = Pattern.compile("(\\d{1,2})[-/.](\\d{1,2})[-/.]((?:19|20)\\d{2})");
    private static final Pattern VOD_BRACKET_YEAR = Pattern.compile("[(\\[]((?:19|20)\\d{2})[)\\]]");
    private static final Pattern VOD_LOOSE_YEAR = Pattern.compile("(?:^|[^\\d])((?:19|20)\\d{2})(?:$|[^\\d])");
    private static final Pattern VOD_FLOAT_NUM = Pattern.compile("(\\d+(?:[.,]\\d+)?)");

    private static final class VodSortEntry {
        final String[] raw;
        final long addedTs;
        final int releaseKey;
        final int releaseYear;
        final double rating10;
        final double popularityScore;
        final int providerOrder;
        final long numericId;
        final String normKey;
        final String displaySubtitle;

        VodSortEntry(String[] raw, long addedTs, int releaseKey, int releaseYear, double rating10,
                double popularityScore, int providerOrder, long numericId, String normKey, String displaySubtitle) {
            this.raw = raw;
            this.addedTs = addedTs;
            this.releaseKey = releaseKey;
            this.releaseYear = releaseYear;
            this.rating10 = rating10;
            this.popularityScore = popularityScore;
            this.providerOrder = providerOrder;
            this.numericId = numericId;
            this.normKey = normKey;
            this.displaySubtitle = displaySubtitle;
        }
    }

    private String loadVodSortMode(android.content.SharedPreferences prefs, boolean series) {
        String key = series ? "series_sort_mode" : "movies_sort_mode";
        String saved = prefs.getString(key, "");
        for (String[] opt : VOD_SORT_OPTIONS) {
            if (opt[0].equals(saved)) return saved;
        }
        return isSortDescending() ? VOD_SORT_ZA : VOD_SORT_AZ;
    }

    private void saveVodSortMode(android.content.SharedPreferences prefs, boolean series, String mode) {
        prefs.edit().putString(series ? "series_sort_mode" : "movies_sort_mode", mode).apply();
    }

    private String vodSortLabel(String mode) {
        for (String[] opt : VOD_SORT_OPTIONS) {
            if (opt[0].equals(mode)) return opt[1];
        }
        return "Title (A–Z)";
    }

    private int vodSortIndex(String mode) {
        for (int i = 0; i < VOD_SORT_OPTIONS.length; i++) {
            if (VOD_SORT_OPTIONS[i][0].equals(mode)) return i;
        }
        return 4;
    }

    private static long parseUnixSecondsSafe(String raw) {
        if (raw == null) return 0L;
        String s = raw.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return 0L;
        try {
            int dot = s.indexOf('.');
            String whole = dot > 0 ? s.substring(0, dot) : s;
            boolean allDigits = !whole.isEmpty();
            for (int i = 0; i < whole.length(); i++) {
                if (!Character.isDigit(whole.charAt(i))) { allDigits = false; break; }
            }
            if (allDigits) {
                long v = Long.parseLong(whole);
                if (v > 10_000_000_000L) v /= 1000L;
                return Math.max(0L, v);
            }
        } catch (Exception ignored) { }
        java.util.regex.Matcher m = VOD_ISO_DATE.matcher(s);
        if (m.find()) {
            try {
                int y = Integer.parseInt(m.group(1));
                int mo = Integer.parseInt(m.group(2));
                int d = Integer.parseInt(m.group(3));
                if (y >= 1970 && y <= 2100 && mo >= 1 && mo <= 12 && d >= 1 && d <= 31) {
                    java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
                    cal.clear();
                    cal.set(y, mo - 1, d, 12, 0, 0);
                    return Math.max(0L, cal.getTimeInMillis() / 1000L);
                }
            } catch (Exception ignored) { }
        }
        return 0L;
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.isEmpty()) return fallback;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String normalizeRating10(String ratingRaw, String rating5Raw) {
        double r = extractFirstDouble(ratingRaw);
        if (r <= 0.0) {
            double r5 = extractFirstDouble(rating5Raw);
            if (r5 > 0.0) r = r5 * 2.0;
        }
        if (r <= 0.0) return "";
        if (r > 10.0 && r <= 100.0) r /= 10.0;
        if (r > 10.0) r = 10.0;
        return String.format(Locale.US, "%.1f", r);
    }

    private static double extractFirstDouble(String raw) {
        if (raw == null) return 0.0;
        String s = raw.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s) || "n/a".equalsIgnoreCase(s)) return 0.0;
        java.util.regex.Matcher m = VOD_FLOAT_NUM.matcher(s);
        if (!m.find()) return 0.0;
        try {
            return Double.parseDouble(m.group(1).replace(',', '.'));
        } catch (Exception e) {
            return 0.0;
        }
    }

    private static int[] extractReleaseKeyAndYear(String releaseDate, String title, int maxYear) {
        if (releaseDate != null && !releaseDate.trim().isEmpty()) {
            String rd = releaseDate.trim();
            java.util.regex.Matcher iso = VOD_ISO_DATE.matcher(rd);
            if (iso.find()) {
                try {
                    int y = Integer.parseInt(iso.group(1));
                    int m = Integer.parseInt(iso.group(2));
                    int d = Integer.parseInt(iso.group(3));
                    if (y >= 1920 && y <= maxYear && m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                        return new int[]{y * 10000 + m * 100 + d, y};
                    }
                } catch (Exception ignored) { }
            }
            java.util.regex.Matcher dmy = VOD_DMY_DATE.matcher(rd);
            if (dmy.find()) {
                try {
                    int a = Integer.parseInt(dmy.group(1));
                    int b = Integer.parseInt(dmy.group(2));
                    int y = Integer.parseInt(dmy.group(3));
                    int m = b > 12 ? a : b;
                    int d = b > 12 ? b : a;
                    if (y >= 1920 && y <= maxYear && m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                        return new int[]{y * 10000 + m * 100 + d, y};
                    }
                } catch (Exception ignored) { }
            }
            java.util.regex.Matcher loose = VOD_LOOSE_YEAR.matcher(rd);
            int foundYear = 0;
            while (loose.find()) {
                try {
                    int y = Integer.parseInt(loose.group(1));
                    if (y >= 1920 && y <= maxYear) foundYear = y;
                } catch (Exception ignored) { }
            }
            if (foundYear > 0) return new int[]{foundYear * 10000, foundYear};
        }
        if (title != null && !title.isEmpty()) {
            java.util.regex.Matcher br = VOD_BRACKET_YEAR.matcher(title);
            int foundYear = 0;
            while (br.find()) {
                try {
                    int y = Integer.parseInt(br.group(1));
                    if (y >= 1920 && y <= maxYear) foundYear = y;
                } catch (Exception ignored) { }
            }
            if (foundYear > 0) return new int[]{foundYear * 10000, foundYear};
            java.util.regex.Matcher loose = VOD_LOOSE_YEAR.matcher(title);
            while (loose.find()) {
                try {
                    int y = Integer.parseInt(loose.group(1));
                    if (y >= 1920 && y <= maxYear) foundYear = y;
                } catch (Exception ignored) { }
            }
            if (foundYear > 0) return new int[]{foundYear * 10000, foundYear};
        }
        return new int[]{0, 0};
    }

    private ArrayList<VodSortEntry> buildVodSortEntries(ArrayList<String[]> items,
            LinkedHashMap<String, String> catNames, boolean series) {
        int curYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        int maxYear = curYear + 2;
        long[] parsedAdded = new long[items.size()];
        long maxAdded = System.currentTimeMillis() / 1000L;
        for (int i = 0; i < items.size(); i++) {
            String[] it = items.get(i);
            long ts = it.length > 6 ? parseUnixSecondsSafe(it[6]) : 0L;
            parsedAdded[i] = ts;
            if (ts > maxAdded) maxAdded = ts;
        }
        java.text.SimpleDateFormat thisYearFmt = new java.text.SimpleDateFormat("MMM d", Locale.US);
        java.text.SimpleDateFormat oldYearFmt = new java.text.SimpleDateFormat("MMM d, yyyy", Locale.US);
        java.util.Calendar calTmp = java.util.Calendar.getInstance();

        ArrayList<VodSortEntry> entries = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            String[] it = items.get(i);
            String title = it[0];
            String catId = it[1];
            String idStr = it.length > 5 ? it[5] : (series ? it[2] : "");
            String relStr = it.length > 7 ? it[7] : "";
            String ratingStr = it.length > 8 ? it[8] : "";
            String orderStr = it.length > 9 ? it[9] : "";
            String genreStr = it.length > 10 ? it[10] : "";

            long addedTs = parsedAdded[i];
            int[] rel = extractReleaseKeyAndYear(relStr, title, maxYear);
            int relKey = rel[0];
            int relYear = rel[1];
            double rating10 = extractFirstDouble(ratingStr);
            if (rating10 > 10.0 && rating10 <= 100.0) rating10 /= 10.0;
            if (rating10 > 10.0) rating10 = 10.0;

            double recencyBoost = 0.0;
            if (relYear >= curYear - 1) recencyBoost = 14.0;
            else if (relYear >= curYear - 3) recencyBoost = 10.0;
            else if (relYear >= curYear - 7) recencyBoost = 6.0;
            else if (relYear >= 2000) recencyBoost = 2.0;

            double addedBoost = 0.0;
            if (addedTs > 946684800L) {
                long ageDays = Math.max(0L, (maxAdded - addedTs) / 86400L);
                if (ageDays <= 45L) addedBoost = 5.0;
                else if (ageDays <= 180L) addedBoost = 3.0;
                else if (ageDays <= 365L) addedBoost = 1.0;
            }
            double popularity = (rating10 > 0.0 ? (rating10 * 10.0) : -1000.0) + recencyBoost + addedBoost;

            int order = (int) parseLongSafe(orderStr, i + 1);
            if (order <= 0) order = i + 1;
            long numericId = parseLongSafe(idStr, i + 1);

            String catDisplay = catId.isEmpty() ? "" : catNames.getOrDefault(catId, "");
            if (catDisplay.isEmpty()) {
                catDisplay = !genreStr.isEmpty() ? genreStr
                    : (catId.isEmpty() ? (series ? "TV Show" : "Movie") : ("Group " + catId));
            }
            StringBuilder sub = new StringBuilder(catDisplay);
            if (rating10 > 0.0) {
                sub.append("  •  ★ ").append(String.format(Locale.US, "%.1f", rating10));
            }
            if (relYear > 0 && !title.contains(String.valueOf(relYear))) {
                sub.append("  •  ").append(relYear);
            }
            if (addedTs > 946684800L) {
                java.util.Date dt = new java.util.Date(addedTs * 1000L);
                calTmp.setTime(dt);
                int addedYear = calTmp.get(java.util.Calendar.YEAR);
                sub.append("  •  Added ").append(addedYear == curYear ? thisYearFmt.format(dt) : oldYearFmt.format(dt));
            }

            entries.add(new VodSortEntry(
                it, addedTs, relKey, relYear, rating10, popularity, order, numericId,
                channelSortKey(title), sub.toString()
            ));
        }
        return entries;
    }

    private void sortVodEntries(ArrayList<VodSortEntry> list, String mode) {
        if (VOD_SORT_LATEST.equals(mode)) {
            list.sort((a, b) -> {
                int c = Integer.compare(b.releaseKey, a.releaseKey);
                if (c != 0) return c;
                c = Long.compare(b.addedTs, a.addedTs);
                if (c != 0) return c;
                c = Long.compare(b.numericId, a.numericId);
                if (c != 0) return c;
                return compareNormalizedKeys(a.normKey, b.normKey);
            });
        } else if (VOD_SORT_RECENTLY_ADDED.equals(mode)) {
            list.sort((a, b) -> {
                int c = Long.compare(b.addedTs, a.addedTs);
                if (c != 0) return c;
                c = Long.compare(b.numericId, a.numericId);
                if (c != 0) return c;
                c = Integer.compare(b.releaseKey, a.releaseKey);
                if (c != 0) return c;
                return compareNormalizedKeys(a.normKey, b.normKey);
            });
        } else if (VOD_SORT_POPULAR.equals(mode)) {
            list.sort((a, b) -> {
                int c = Double.compare(b.popularityScore, a.popularityScore);
                if (c != 0) return c;
                c = Double.compare(b.rating10, a.rating10);
                if (c != 0) return c;
                c = Integer.compare(b.releaseKey, a.releaseKey);
                if (c != 0) return c;
                c = Long.compare(b.addedTs, a.addedTs);
                if (c != 0) return c;
                return Integer.compare(a.providerOrder, b.providerOrder);
            });
        } else if (VOD_SORT_TOP_RATED.equals(mode)) {
            list.sort((a, b) -> {
                int c = Double.compare(b.rating10, a.rating10);
                if (c != 0) return c;
                c = Integer.compare(b.releaseKey, a.releaseKey);
                if (c != 0) return c;
                c = Long.compare(b.addedTs, a.addedTs);
                if (c != 0) return c;
                return compareNormalizedKeys(a.normKey, b.normKey);
            });
        } else if (VOD_SORT_ZA.equals(mode)) {
            list.sort((a, b) -> compareNormalizedKeys(b.normKey, a.normKey));
        } else if (VOD_SORT_DEFAULT.equals(mode)) {
            list.sort((a, b) -> {
                int c = Integer.compare(a.providerOrder, b.providerOrder);
                if (c != 0) return c;
                return Long.compare(a.numericId, b.numericId);
            });
        } else {
            list.sort((a, b) -> compareNormalizedKeys(a.normKey, b.normKey));
        }
    }

    private static class CategoryRowHolder {
        TextView title;
        TextView count;
    }

    private static class EpgChannelRowHolder {
        TextView logo;
        TextView name;
        TextView now;
        TextView next;
        TextView catBadge;
    }

    private void showProviderLiveTv() {
        showTvGuide();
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

        TextView bannerNow = text("Select a channel to watch • Hold OK, ▶ or ★ Options", 14, WHITE, false);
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

        final java.util.function.IntConsumer[] channelOptionsAction = {null};
        final int[] currentChannelPos = {0};
        final ListView[] channelListRef = {null};

        LinearLayout topRightRow = new LinearLayout(this);
        topRightRow.setOrientation(LinearLayout.HORIZONTAL);
        topRightRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerRight.addView(topRightRow, params(-2, -2));

        String nowClock = new java.text.SimpleDateFormat("EEE, MMM d • h:mm a", java.util.Locale.getDefault())
            .format(new java.util.Date());
        TextView clockText = text(nowClock, 12, WHITE, true);
        topRightRow.addView(clockText, params(-2, -2));

        TextView quickSearchChip = text("🔍 Search", 11, WHITE, true);
        quickSearchChip.setPadding(dp(10), dp(4), dp(10), dp(4));
        quickSearchChip.setFocusable(true);
        quickSearchChip.setClickable(true);
        quickSearchChip.setBackground(round(PANEL_LIGHT, 6));
        quickSearchChip.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            quickSearchChip.setBackground(bg);
        });
        quickSearchChip.setOnClickListener(v -> showSearch("TV GUIDE"));
        LinearLayout.LayoutParams qsp = params(-2, -2);
        qsp.leftMargin = dp(10);
        topRightRow.addView(quickSearchChip, qsp);

        TextView quickOptionsChip = text("★ Options", 11, WHITE, true);
        quickOptionsChip.setPadding(dp(10), dp(4), dp(10), dp(4));
        quickOptionsChip.setFocusable(true);
        quickOptionsChip.setClickable(true);
        quickOptionsChip.setBackground(round(PANEL_LIGHT, 6));
        quickOptionsChip.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            quickOptionsChip.setBackground(bg);
        });
        quickOptionsChip.setOnClickListener(v -> {
            if (channelOptionsAction[0] == null || channelListRef[0] == null || channelListRef[0].getCount() == 0) {
                Toast.makeText(MainActivity.this, "Select a channel first", Toast.LENGTH_SHORT).show();
                return;
            }
            int pos = channelListRef[0].getSelectedItemPosition();
            if (pos < 0) pos = currentChannelPos[0];
            if (pos < 0 || pos >= channelListRef[0].getCount()) {
                pos = Math.max(0, channelListRef[0].getFirstVisiblePosition());
            }
            channelOptionsAction[0].accept(Math.min(pos, channelListRef[0].getCount() - 1));
        });
        LinearLayout.LayoutParams qop = params(-2, -2);
        qop.leftMargin = dp(8);
        topRightRow.addView(quickOptionsChip, qop);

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
        channelListRef[0] = channelList;
        channelList.setDivider(new ColorDrawable(DIVIDER));
        channelList.setDividerHeight(1);
        channelList.setItemsCanFocus(false);
        channelList.setSelector(new ColorDrawable(RED_DARK));
        channelList.setDrawSelectorOnTop(false);
        contentPane.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        focusFirst(root);

        if (!hasAnyEnabledPlaylist()) {
            bannerChannel.setText("No playlist connected");
            bannerNow.setText("Add an Xtream Codes account or M3U playlist in Sources, or browse Free TV.");
            statusText.setText("0 channels");
            return;
        }

        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final boolean hideAdult = prefs.getBoolean("hide_adult_groups", false);
        final boolean stripPrefixes = prefs.getBoolean("strip_group_prefixes", false);
        final Set<String> hiddenGroups = PlaylistStore.loadHiddenGroups(prefs);

        playlistExecutor.execute(() -> {
            ArrayList<String[]> channels = new ArrayList<>();
            java.util.LinkedHashMap<String, String> categories = new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String, Integer> catCounts = new java.util.LinkedHashMap<>();
            String problem = null;
            try {
                ProviderChannelData data = loadProviderChannelData();
                categories.putAll(data.categories);
                for (String[] item : data.channels) {
                    String categoryId = item[1];
                    String rawCategoryName = categories.containsKey(categoryId) ? categories.get(categoryId) : "Other / Uncategorised";
                    if (hiddenGroups.contains(rawCategoryName)) continue;
                    if (hideAdult && PlaylistStore.isAdultGroup(rawCategoryName)) continue;
                    String displayCat = stripPrefixes ? PlaylistStore.stripGroupPrefix(rawCategoryName) : rawCategoryName;
                    catCounts.put(categoryId, catCounts.getOrDefault(categoryId, 0) + 1);
                    String srcName = item.length > 7 ? item[7] : "";
                    // [0]=name, [1]=displayCategoryName, [2]=url, [3]=logoUrl, [4]=categoryId, [5]=streamId, [6]=rawCatName, [7]=sourceName
                    channels.add(new String[]{item[0], displayCat, item[2], item[3], categoryId, item[4], rawCategoryName, srcName});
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
                    bannerNow.setText("Connected, but no visible channels matched your active playlists/filters.");
                    statusText.setText("0 channels");
                    return;
                }

                int favCount = 0;
                for (String[] ch : channels) {
                    if (favourites.contains(ch[0])) favCount++;
                }

                final String FAV_CAT = "__FAVOURITES__";
                final ArrayList<String[]> categoryEntries = new ArrayList<>();
                // [0]=catId, [1]=displayName, [2]=rawName, [3]=countStr
                categoryEntries.add(new String[]{FAV_CAT, "★  Favourites", "__FAVOURITES__", String.valueOf(favCount)});
                categoryEntries.add(new String[]{"", "All channels", "", String.valueOf(channels.size())});
                for (java.util.Map.Entry<String, String> entry : categories.entrySet()) {
                    String cid = entry.getKey();
                    String rawName = entry.getValue();
                    if (hiddenGroups.contains(rawName)) continue;
                    if (hideAdult && PlaylistStore.isAdultGroup(rawName)) continue;
                    int cnt = catCounts.getOrDefault(cid, 0);
                    if (cnt == 0) continue;
                    String disp = stripPrefixes ? PlaylistStore.stripGroupPrefix(rawName) : rawName;
                    categoryEntries.add(new String[]{cid, disp, rawName, String.valueOf(cnt)});
                }
                if (categories.isEmpty()) {
                    categoryEntries.add(new String[]{"uncategorised", "Other / Uncategorised", "Other / Uncategorised", String.valueOf(channels.size())});
                }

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
                            row.setPadding(dp(12), dp(10), dp(10), dp(10));
                            row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(44)));
                            holder = new CategoryRowHolder();
                            holder.title = text("", 13, WHITE, false);
                            holder.title.setSingleLine(true);
                            holder.title.setEllipsize(TextUtils.TruncateAt.END);
                            row.addView(holder.title, new LinearLayout.LayoutParams(0, -2, 1f));
                            holder.count = text("", 10, MUTED, true);
                            holder.count.setPadding(dp(6), dp(2), dp(2), dp(2));
                            row.addView(holder.count, params(-2, -2));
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
                        holder.count.setText(entry.length > 3 ? entry[3] : "");
                        holder.count.setTextColor(active ? WHITE : MUTED);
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
                        if (channel[5].isEmpty()) {
                            holder.now.setText(channel.length > 7 && !channel[7].isEmpty() ? channel[7] : "M3U Stream");
                            holder.next.setText(channel[1]);
                        } else {
                            loadGuidePairCompact(holder.now, holder.next, channel[5]);
                        }
                        return convertView;
                    }
                };
                channelList.setAdapter(channelAdapter);

                Runnable updateBanner = () -> {
                    int pos = focusedChannelPos[0];
                    currentChannelPos[0] = pos;
                    if (pos < 0 || pos >= filtered.size()) {
                        bannerChannel.setText(FAV_CAT.equals(selectedCategory[0]) ? "No favourites saved" : "No channels");
                        bannerCategory.setText("");
                        bannerNow.setText(FAV_CAT.equals(selectedCategory[0]) ? "Hold OK, press ▶, or ★ Options on any channel to save it." : "");
                        bannerNext.setText("");
                        loadChannelLogo(bannerLogo, "TV", "", 62);
                        return;
                    }
                    String[] ch = filtered.get(pos);
                    bannerChannel.setText(ch[0]);
                    bannerCategory.setText(ch[1].toUpperCase(Locale.ROOT));
                    loadChannelLogo(bannerLogo, ch[0], ch[3], 62);
                    if (ch[5].isEmpty()) {
                        bannerNow.setText((ch.length > 7 && !ch[7].isEmpty() ? ch[7] : "M3U Stream") + " • Live Feed");
                        bannerNext.setText("Hold OK, ▶ or ★ Options for My List / Versions / Hide");
                        return;
                    }
                    String[] cachedEpg = epgCache.get(ch[5]);
                    if (cachedEpg != null) {
                        bannerNow.setText("NOW: " + cachedEpg[0] + (cachedEpg[2].isEmpty() ? "" : "  (" + cachedEpg[2] + ")"));
                        bannerNext.setText("NEXT: " + cachedEpg[1]);
                    } else {
                        bannerNow.setText("NOW: Loading programme info…");
                        bannerNext.setText("Hold OK, ▶ or ★ Options for My List / Versions / Details");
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
                    if (!categoryEntries.isEmpty() && FAV_CAT.equals(categoryEntries.get(0)[0])) {
                        int fv = 0;
                        for (String[] c : channels) if (favourites.contains(c[0])) fv++;
                        categoryEntries.get(0)[3] = String.valueOf(fv);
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

                categoryList.setOnItemLongClickListener((parent, view, position, id) -> {
                    if (position < 0 || position >= categoryEntries.size()) return false;
                    String[] ce = categoryEntries.get(position);
                    if (ce[0].isEmpty() || FAV_CAT.equals(ce[0]) || ce[2].isEmpty()) return false;
                    String rawGroup = ce[2];
                    String[] opts = {"✕  Hide \"" + ce[1] + "\"", "⚙  Manage Hidden Groups"};
                    ThemeDialogs.showMenu(MainActivity.this, "☰", ce[1], opts, -1, idx -> {
                        if (idx == 0) {
                            Set<String> hidden = PlaylistStore.loadHiddenGroups(prefs);
                            hidden.add(rawGroup);
                            PlaylistStore.saveHiddenGroups(prefs, hidden);
                            if (ce[0].equals(providerSelectedCategory)) {
                                providerSelectedCategory = "";
                                prefs.edit().putString("provider_selected_category", "").apply();
                            }
                            Toast.makeText(MainActivity.this, "Hidden group: " + ce[1], Toast.LENGTH_SHORT).show();
                            showProviderChannelsWorkspace(selectedSection);
                        } else if (idx == 1) {
                            openManageHiddenGroupsDialog();
                        }
                    }, "CANCEL");
                    return true;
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

                final java.util.function.IntConsumer openChannelOptions = position -> {
                    if (position < 0 || position >= filtered.size()) return;
                    String[] ch = filtered.get(position);
                    String chName = ch[0];
                    String chUrl = ch[2];
                    String chLogo = ch[3];
                    String streamId = ch[5];
                    String rawCat = ch.length > 6 ? ch[6] : "";
                    String srcName = ch.length > 7 ? ch[7] : "";
                    boolean isFav = favourites.contains(chName);
                    int verCount = findOtherChannelVersions(chName, chUrl).size();

                    ArrayList<String> optList = new ArrayList<>();
                    ArrayList<Runnable> optActions = new ArrayList<>();

                    optList.add(isFav ? "☆  Remove from My List" : "★  Add to My List");
                    optActions.add(() -> {
                        setChannelFavourite(chName, chUrl, chLogo, streamId, srcName, !isFav);
                        if (FAV_CAT.equals(selectedCategory[0])) {
                            applyFilter.accept(true, false);
                        } else {
                            if (!categoryEntries.isEmpty() && FAV_CAT.equals(categoryEntries.get(0)[0])) {
                                int fv = 0;
                                for (String[] c : channels) if (favourites.contains(c[0])) fv++;
                                categoryEntries.get(0)[3] = String.valueOf(fv);
                            }
                            channelAdapter.notifyDataSetChanged();
                            categoryAdapter.notifyDataSetChanged();
                        }
                        Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                    });

                    optList.add("▶  Play " + chName);
                    optActions.add(() -> {
                        providerLastChannelIndex = position;
                        playDemo(chName, chUrl);
                    });

                    optList.add("⇄  Other Versions (" + verCount + ")");
                    optActions.add(() -> showChannelVersionsDialog(chName, chUrl));

                    if (!streamId.isEmpty()) {
                        optList.add("ⓘ  Programme & Catch-up Details");
                        optActions.add(() -> loadProgrammeDetails(chName, streamId));
                    }

                    if (!rawCat.isEmpty()) {
                        optList.add("✕  Hide Group: " + ch[1]);
                        optActions.add(() -> {
                            Set<String> hidden = PlaylistStore.loadHiddenGroups(prefs);
                            hidden.add(rawCat);
                            PlaylistStore.saveHiddenGroups(prefs, hidden);
                            showProviderChannelsWorkspace(selectedSection);
                        });
                    }

                    ThemeDialogs.showMenu(MainActivity.this, "GUIDE".equals(selectedSection) ? "▦" : "▣",
                        chName, optList.toArray(new String[0]), -1,
                        which -> optActions.get(which).run(), "CLOSE");
                };
                channelOptionsAction[0] = openChannelOptions;

                attachTvListLongPressAndLeftNav(channelList, () -> {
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
                }, () -> focusedChannelPos[0], true, openChannelOptions);

                // Smooth D-pad navigation from Category Sidebar to Channel List
                categoryList.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !filtered.isEmpty()) {
                        channelList.requestFocus();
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
        boolean hasSources = hasAnyEnabledPlaylist();
        boolean providerConnected = !providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty();
        PlaylistStore.PlaylistSource primary = findPrimaryXtreamPlaylist();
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
        TextView badge = text(hasSources ? "CONNECTED" : "FREE TV", 10, hasSources ? RED : MUTED, true);
        badge.setPadding(dp(10), dp(2), dp(8), dp(2));
        titleRow.addView(badge);

        TextView subView = text(hasSources
            ? "Your playlists and free Canadian channels are ready."
            : "Free Canadian streams, plus Sources setup for Xtream & M3U playlists.", 12, MUTED, false);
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

        int totalSources = enabledPlaylistCount() + 1;
        statsStrip.addView(text("SOURCES: " + totalSources + " active", 11, WHITE, true), new LinearLayout.LayoutParams(0, -2, 0.85f));
        statsStrip.addView(text("MY LIST: " + favourites.size() + " saved", 11, WHITE, true), new LinearLayout.LayoutParams(0, -2, 0.85f));
        String accountLabel;
        if (primary != null) {
            String exp = primary.expiryDisplay.isEmpty() ? "Active" : "Exp " + primary.expiryDisplay;
            String conns = (!primary.activeCons.isEmpty() && !primary.maxCons.isEmpty())
                ? " • Conns " + primary.activeCons + "/" + primary.maxCons : "";
            accountLabel = "ACCOUNT: " + exp + conns;
        } else if (hasSources) {
            accountLabel = "ACCOUNT: M3U Playlist Active";
        } else {
            accountLabel = "ACCOUNT: Not connected";
        }
        statsStrip.addView(text(accountLabel, 11, hasSources ? GREEN : MUTED, true), new LinearLayout.LayoutParams(0, -2, 1.3f));

        View statsDiv = new View(this);
        statsDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(statsDiv, params(-1, 1));

        // Quick Actions ListView
        final ArrayList<String[]> actions = new ArrayList<>();
        final ArrayList<Runnable> runners = new ArrayList<>();

        actions.add(new String[]{"🔍   Search All", "Find TV Guide, Free TV (iptv-org), movies & series"});
        runners.add(this::showSearch);

        actions.add(new String[]{"▦   TV Guide", hasSources ? "Live channels, Now/Next programmes, catch-up & versions" : "Connect Xtream or M3U in Sources for TV Guide"});
        runners.add(this::showTvGuide);

        if (hasSources) {
            actions.add(new String[]{"▤   Movies", "Browse movies with resume & watched tracking"});
            runners.add(this::showMovies);
            actions.add(new String[]{"▥   TV Shows", "Browse series, season tabs & episodes"});
            runners.add(this::showSeries);
        }

        actions.add(new String[]{"★   My List", favourites.size() + " saved titles with live programmes, Movies & Shows"});
        runners.add(this::showFavourites);

        actions.add(new String[]{"▶   Free TV", "Canada & US public channels & FAST feeds (auto health check)"});
        runners.add(this::showLiveTv);

        actions.add(new String[]{"🎬   Free VOD (Archive)", "Public-domain movies, vintage TV & classics via Archive.org"});
        runners.add(this::showFreeVod);

        actions.add(new String[]{"⇄   Sources & Playlists", hasSources ? "Manage Xtream, M3U playlists & Phone QR setup" : "Add Xtream Codes or M3U playlist"});
        runners.add(this::showProviderLogin);

        actions.add(new String[]{"⬇   App Updates", "Installed v" + AppUpdater.getVersionName(this) + " • Check & install latest APK on TV"});
        runners.add(() -> AppUpdater.checkForUpdates(this, false, () -> playerOpen));

        actions.add(new String[]{"⚙   Settings", "Startup, overscan, decoder, parental PIN & backup"});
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
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(52)));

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

    private static String normalizeSearchText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String nfd = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD);
        String noMarks = COMBINING_MARKS.matcher(nfd).replaceAll("");
        return noMarks.toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9\\s]", " ")
            .replaceAll("\\s+", " ")
            .trim();
    }

    private static int scoreSearchMatch(String normQuery, String[] tokens, String rawTitle, String rawExtra) {
        String nt = normalizeSearchText(rawTitle);
        String ne = normalizeSearchText(rawExtra);
        String combined = ne.isEmpty() ? nt : (nt + " " + ne);
        if (normQuery.isEmpty() || combined.isEmpty()) return 0;
        for (String tok : tokens) {
            if (!tok.isEmpty() && !combined.contains(tok)) return 0;
        }
        int score = 0;
        if (nt.equals(normQuery)) score += 100;
        else if (nt.startsWith(normQuery)) score += 70;
        else if (nt.contains(normQuery)) score += 45;
        else if (tokens.length > 1) {
            boolean allInTitle = true;
            for (String tok : tokens) {
                if (!tok.isEmpty() && !nt.contains(tok)) { allInTitle = false; break; }
            }
            score += allInTitle ? 30 : 12;
        } else {
            score += 10;
        }
        return score;
    }

    private void clearSavedSearchState() {
        savedSearchScope = "ALL";
        savedSearchSelectedKey = "";
        currentPlaybackSearchQuery = "";
    }

    private void showSearch() {
        showSearch("ALL");
    }

    private void showSearch(String initialScope) {
        activeBrowseSection = "SEARCH";
        final android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final java.util.Map<String, PlaylistStore.VodProgress> vodProgressMap =
            new LinkedHashMap<>(PlaylistStore.loadAllVodProgress(prefs));

        LinearLayout root = createRoot("SEARCH");
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setBackgroundColor(PANEL);
        banner.setPadding(dp(18), dp(12), dp(18), dp(12));
        contentPane.addView(banner, params(-1, -2));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        banner.addView(topRow, params(-1, -2));

        topRow.addView(text("Search", 19, WHITE, true), params(-2, -2));
        TextView badge = text("TV GUIDE • FREE TV • FREE VOD • MOVIES • SERIES", 10, RED, true);
        badge.setPadding(dp(10), dp(2), dp(8), dp(2));
        topRow.addView(badge, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView countStatus = text("Type a channel, show, or movie title", 12, MUTED, false);
        topRow.addView(countStatus, params(-2, -2));

        LinearLayout searchBarRow = new LinearLayout(this);
        searchBarRow.setOrientation(LinearLayout.HORIZONTAL);
        searchBarRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sbrP = params(-1, -2);
        sbrP.topMargin = dp(8);
        banner.addView(searchBarRow, sbrP);

        EditText queryInput = inputField("Search TV Guide, Free TV (CA/US), Free VOD, movies, or shows…");
        if (!currentPlaybackSearchQuery.isEmpty()) queryInput.setText(currentPlaybackSearchQuery);
        searchBarRow.addView(queryInput, new LinearLayout.LayoutParams(0, dp(44), 1f));

        TextView goBtn = ThemeDialogs.pill(this, "🔍  FIND", RED_DARK, RED);
        goBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams gbp = params(-2, 44);
        gbp.leftMargin = dp(8);
        searchBarRow.addView(goBtn, gbp);

        // Scope filter pills
        LinearLayout scopeRow = new LinearLayout(this);
        scopeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srp = params(-1, -2);
        srp.topMargin = dp(8);
        banner.addView(scopeRow, srp);

        String[] scopes = {"ALL", "TV GUIDE", "FREE TV", "FREE VOD", "MOVIES", "SERIES"};
        String resolvedInitial = "ALL";
        for (String sc : scopes) {
            if (sc.equals(initialScope)) { resolvedInitial = sc; break; }
        }
        final String[] activeScope = {resolvedInitial};
        savedSearchScope = resolvedInitial;
        final ArrayList<TextView> scopeButtons = new ArrayList<>();

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        ListView resultsList = new ListView(this);
        resultsList.setDivider(new ColorDrawable(DIVIDER));
        resultsList.setDividerHeight(1);
        resultsList.setItemsCanFocus(false);
        resultsList.setSelector(new ColorDrawable(RED_DARK));
        resultsList.setDrawSelectorOnTop(false);
        contentPane.addView(resultsList, new LinearLayout.LayoutParams(-1, 0, 1f));

        // [0]=name, [1]=detail, [2]=urlOrId, [3]=logo, [4]=kind(HEADER/GUIDE/FREE/MOVIE/SERIES), [5]=streamId, [6]=sourceLabel
        final ArrayList<String[]> searchResults = new ArrayList<>();
        final BaseAdapter resultsAdapter = new BaseAdapter() {
            private static final int VIEW_TYPE_HEADER = 0;
            private static final int VIEW_TYPE_ITEM = 1;

            @Override public int getCount() { return searchResults.size(); }
            @Override public Object getItem(int position) { return searchResults.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int position) {
                return (position >= 0 && position < searchResults.size()
                    && "HEADER".equals(searchResults.get(position)[4])) ? VIEW_TYPE_HEADER : VIEW_TYPE_ITEM;
            }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) {
                return position >= 0 && position < searchResults.size()
                    && !"HEADER".equals(searchResults.get(position)[4]);
            }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                if (getItemViewType(position) == VIEW_TYPE_HEADER) {
                    EpgChannelRowHolder hdr;
                    if (convertView == null) {
                        LinearLayout hRow = new LinearLayout(MainActivity.this);
                        hRow.setOrientation(LinearLayout.HORIZONTAL);
                        hRow.setGravity(Gravity.CENTER_VERTICAL);
                        hRow.setBackgroundColor(GROUP_BG);
                        hRow.setPadding(dp(16), dp(6), dp(16), dp(6));
                        hRow.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(34)));
                        hRow.setFocusable(false);
                        hRow.setClickable(false);

                        hdr = new EpgChannelRowHolder();
                        hdr.name = text("", 11, RED, true);
                        hdr.name.setLetterSpacing(0.08f);
                        hdr.name.setSingleLine(true);
                        hRow.addView(hdr.name, new LinearLayout.LayoutParams(0, -2, 1f));

                        hdr.now = text("", 11, MUTED, true);
                        hdr.now.setSingleLine(true);
                        hRow.addView(hdr.now, params(-2, -2));

                        hRow.setTag(hdr);
                        convertView = hRow;
                    } else {
                        hdr = (EpgChannelRowHolder) convertView.getTag();
                    }
                    String[] hItem = searchResults.get(position);
                    hdr.name.setText(hItem[0]);
                    hdr.now.setText(hItem[1]);
                    return convertView;
                }

                EpgChannelRowHolder holder;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(16), dp(6), dp(16), dp(6));
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(54)));

                    holder = new EpgChannelRowHolder();
                    holder.logo = text("", 12, WHITE, true);
                    holder.logo.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams lp = params(38, 38);
                    lp.rightMargin = dp(10);
                    row.addView(holder.logo, lp);

                    holder.name = text("", 14, WHITE, true);
                    holder.name.setSingleLine(true);
                    holder.name.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(holder.name, new LinearLayout.LayoutParams(0, -2, 1.1f));

                    holder.now = text("", 12, MUTED, false);
                    holder.now.setSingleLine(true);
                    holder.now.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 0.9f);
                    np.leftMargin = dp(10);
                    row.addView(holder.now, np);

                    row.setTag(holder);
                    convertView = row;
                } else {
                    holder = (EpgChannelRowHolder) convertView.getTag();
                }
                String[] item = searchResults.get(position);
                boolean isFav = favourites.contains(item[0]);
                String nameDisplay = item[0] + (isFav ? "  ★" : "");
                String detailDisplay = item[1];
                int nameColor = WHITE;
                int detailColor = MUTED;
                if ("MOVIE".equals(item[4])) {
                    PlaylistStore.VodProgress prog = vodProgressMap.get(item[2]);
                    if (prog != null && prog.watched) {
                        nameDisplay = "✓  " + nameDisplay;
                        detailDisplay = detailDisplay + "  •  WATCHED";
                        detailColor = GREEN;
                    } else if (prog != null && prog.hasResumePoint()) {
                        nameDisplay = "▶  " + nameDisplay;
                        detailDisplay = detailDisplay + "  •  Resume " + PlaylistStore.formatDurationMs(prog.positionMs);
                        detailColor = RED;
                    }
                }
                holder.name.setText(nameDisplay);
                holder.name.setTextColor(nameColor);
                holder.now.setText(detailDisplay);
                holder.now.setTextColor(detailColor);
                loadChannelLogo(holder.logo, item[0], item[3], 38);
                return convertView;
            }
        };
        resultsList.setAdapter(resultsAdapter);

        final int[] focusedSearchPos = {0};
        final boolean[] restorePendingFocus = {!savedSearchSelectedKey.isEmpty() && !currentPlaybackSearchQuery.trim().isEmpty()};
        final AtomicLong searchSeq = new AtomicLong(0L);
        Runnable runQuery = () -> {
            final String rawQuery = queryInput.getText().toString().trim();
            final String normQ = normalizeSearchText(rawQuery);
            currentPlaybackSearchQuery = rawQuery;
            final long seq = searchSeq.incrementAndGet();
            final String scope = activeScope[0];
            savedSearchScope = scope;
            if (rawQuery.isEmpty() || normQ.isEmpty()) {
                searchResults.clear();
                resultsAdapter.notifyDataSetChanged();
                countStatus.setText(rawQuery.isEmpty() ? "Type a channel, show, or movie title" : "0 results");
                return;
            }
            final String[] tokens = normQ.split("\\s+");
            countStatus.setText("Searching…");

            playlistExecutor.execute(() -> {
                if (searchSeq.get() != seq) return;
                boolean needGuide = ("ALL".equals(scope) || "TV GUIDE".equals(scope)) && hasAnyEnabledPlaylist();
                boolean needFree = "ALL".equals(scope) || "FREE TV".equals(scope);
                boolean needArchive = "ALL".equals(scope) || "FREE VOD".equals(scope);
                boolean hasVodSources = hasAnyEnabledPlaylist() || !providerServer.isEmpty();
                boolean needMovies = ("ALL".equals(scope) || "MOVIES".equals(scope)) && hasVodSources;
                boolean needSeries = ("ALL".equals(scope) || "SERIES".equals(scope)) && hasVodSources;

                java.util.concurrent.CompletableFuture<ProviderChannelData> guideFut = !needGuide ? null
                    : (providerChannelCache != null
                        ? java.util.concurrent.CompletableFuture.completedFuture(providerChannelCache)
                        : java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                            try { return loadProviderChannelData(); } catch (Exception e) { return null; }
                        }, searchExecutor));

                java.util.concurrent.CompletableFuture<FreeTvCatalogData> freeFut = !needFree ? null
                    : (freeTvCatalogCache != null && freeTvCatalogCache.includeFast == includeFastFreeSources()
                        ? java.util.concurrent.CompletableFuture.completedFuture(freeTvCatalogCache)
                        : java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                            try { return loadFreeTvCatalog(false); } catch (Exception e) { return null; }
                        }, searchExecutor));

                java.util.concurrent.CompletableFuture<ArchiveVodHelper.SearchResult> archiveFut = !needArchive ? null
                    : java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                        ArchiveVodHelper.SearchResult ar = null;
                        YouTubeVodHelper.FetchResult yr = null;
                        try {
                            ar = ArchiveVodHelper.search(MainActivity.this, "all", "popular",
                                rawQuery, 0, "FREE VOD".equals(scope) ? 40 : 12, false);
                        } catch (Exception ignored) { }
                        try {
                            yr = YouTubeVodHelper.search(MainActivity.this, YouTubeVodHelper.COL_YT_ALL,
                                "popular", rawQuery, 0, "FREE VOD".equals(scope) ? 30 : 10, false);
                        } catch (Exception ignored) { }
                        if (yr == null || yr.items.isEmpty()) return ar;
                        if (ar == null || ar.items.isEmpty()) {
                            return new ArchiveVodHelper.SearchResult(yr.items, yr.totalCount, 0);
                        }
                        ArrayList<ArchiveVodHelper.ArchiveItem> merged = new ArrayList<>();
                        int max = Math.max(ar.items.size(), yr.items.size());
                        for (int i = 0; i < max; i++) {
                            if (i < yr.items.size()) merged.add(yr.items.get(i));
                            if (i < ar.items.size()) merged.add(ar.items.get(i));
                        }
                        return new ArchiveVodHelper.SearchResult(merged, ar.numFound + yr.totalCount, 0);
                    }, searchExecutor);

                java.util.concurrent.CompletableFuture<VodCatalogResult> moviesFut = !needMovies ? null
                    : (moviesCatalogMemoryCache != null
                        ? java.util.concurrent.CompletableFuture.completedFuture(moviesCatalogMemoryCache)
                        : java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                            try {
                                VodCatalogResult r = fetchCombinedVodCatalogData(false, false);
                                if (r != null && !r.items.isEmpty()) moviesCatalogMemoryCache = r;
                                return r;
                            } catch (Exception e) { return null; }
                        }, searchExecutor));

                java.util.concurrent.CompletableFuture<VodCatalogResult> seriesFut = !needSeries ? null
                    : (seriesCatalogMemoryCache != null
                        ? java.util.concurrent.CompletableFuture.completedFuture(seriesCatalogMemoryCache)
                        : java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                            try {
                                VodCatalogResult r = fetchCombinedVodCatalogData(true, false);
                                if (r != null && !r.items.isEmpty()) seriesCatalogMemoryCache = r;
                                return r;
                            } catch (Exception e) { return null; }
                        }, searchExecutor));

                ProviderChannelData guideData = null;
                FreeTvCatalogData freeData = null;
                ArchiveVodHelper.SearchResult archiveData = null;
                VodCatalogResult moviesData = null;
                VodCatalogResult seriesData = null;
                try { if (guideFut != null) guideData = guideFut.join(); } catch (Exception ignored) { }
                try { if (freeFut != null) freeData = freeFut.join(); } catch (Exception ignored) { }
                try { if (archiveFut != null) archiveData = archiveFut.join(); } catch (Exception ignored) { }
                try { if (moviesFut != null) moviesData = moviesFut.join(); } catch (Exception ignored) { }
                try { if (seriesFut != null) seriesData = seriesFut.join(); } catch (Exception ignored) { }
                if (searchSeq.get() != seq) return;

                boolean hideAdult = prefs.getBoolean("hide_adult_groups", false);
                boolean stripPrefixes = prefs.getBoolean("strip_group_prefixes", false);
                Set<String> hidden = PlaylistStore.loadHiddenGroups(prefs);

                ArrayList<Object[]> seriesHits = new ArrayList<>();
                ArrayList<Object[]> movieHits = new ArrayList<>();
                ArrayList<Object[]> archiveHits = new ArrayList<>();
                ArrayList<Object[]> channelHits = new ArrayList<>();
                ArrayList<Object[]> programmeHits = new ArrayList<>();
                ArrayList<Object[]> freeHits = new ArrayList<>();

                if (seriesData != null && seriesData.items != null) {
                    for (String[] s : seriesData.items) {
                        String rawGroup = seriesData.rawCatNames.getOrDefault(s[1], "");
                        if (hideAdult && PlaylistStore.isAdultGroup(rawGroup)) continue;
                        String cleanCat = stripPrefixes ? PlaylistStore.stripGroupPrefix(rawGroup) : rawGroup;
                        String genre = s.length > 10 ? s[10] : "";
                        int score = scoreSearchMatch(normQ, tokens, s[0], cleanCat + " " + genre);
                        if (score > 0) {
                            String year = s.length > 7 ? s[7] : "";
                            StringBuilder det = new StringBuilder("TV SERIES");
                            if (!cleanCat.isEmpty()) det.append(" • ").append(cleanCat);
                            if (!year.isEmpty() && year.length() >= 4) det.append(" • ").append(year.substring(0, 4));
                            seriesHits.add(new Object[]{score, new String[]{s[0], det.toString(), s[2], s[3], "SERIES", s[2], "TV Show"}});
                        }
                    }
                }

                if (moviesData != null && moviesData.items != null) {
                    for (String[] m : moviesData.items) {
                        String rawGroup = moviesData.rawCatNames.getOrDefault(m[1], "");
                        if (hideAdult && PlaylistStore.isAdultGroup(rawGroup)) continue;
                        String cleanCat = stripPrefixes ? PlaylistStore.stripGroupPrefix(rawGroup) : rawGroup;
                        String genre = m.length > 10 ? m[10] : "";
                        int score = scoreSearchMatch(normQ, tokens, m[0], cleanCat + " " + genre);
                        if (score > 0) {
                            String year = m.length > 7 ? m[7] : "";
                            StringBuilder det = new StringBuilder("MOVIE");
                            if (!cleanCat.isEmpty()) det.append(" • ").append(cleanCat);
                            if (!year.isEmpty() && year.length() >= 4) det.append(" • ").append(year.substring(0, 4));
                            movieHits.add(new Object[]{score, new String[]{m[0], det.toString(), m[2], m[3], "MOVIE", "", "Movie"}});
                        }
                    }
                }

                java.util.HashSet<String> seenGuideUrls = new java.util.HashSet<>();
                if (guideData != null && guideData.channels != null) {
                    for (String[] ch : guideData.channels) {
                        String rawGroup = guideData.categories.getOrDefault(ch[1], "");
                        if (hidden.contains(rawGroup)) continue;
                        if (hideAdult && PlaylistStore.isAdultGroup(rawGroup)) continue;
                        String[] epg = (!ch[4].isEmpty()) ? epgCache.get(ch[4]) : null;
                        String nowShow = epg != null ? epg[0] : "";
                        String nextShow = epg != null ? epg[1] : "";
                        String srcTag = ch.length > 7 && !ch[7].isEmpty() ? ch[7] : "TV Guide";
                        int chScore = scoreSearchMatch(normQ, tokens, ch[0], srcTag);
                        int progScore = (nowShow.isEmpty() && nextShow.isEmpty()) ? 0
                            : scoreSearchMatch(normQ, tokens, nowShow + " " + nextShow, ch[0]);
                        if (chScore > 0) {
                            seenGuideUrls.add(ch[2]);
                            String detail = "TV GUIDE • " + srcTag + (hasMeaningfulProgram(nowShow) ? " • " + nowShow : "");
                            channelHits.add(new Object[]{chScore, new String[]{ch[0], detail, ch[2], ch[3], "GUIDE", ch[4], srcTag}});
                        } else if (progScore > 0) {
                            seenGuideUrls.add(ch[2]);
                            String detail = "ON NOW: " + nowShow + (nextShow.isEmpty() ? "" : " • Next: " + nextShow);
                            programmeHits.add(new Object[]{progScore, new String[]{ch[0], detail, ch[2], ch[3], "GUIDE", ch[4], srcTag}});
                        }
                    }
                }

                if ("ALL".equals(scope)) {
                    for (String[] recent : recentChannels) {
                        if (seenGuideUrls.contains(recent[1])) continue;
                        int sc = scoreSearchMatch(normQ, tokens, recent[0], "Recent");
                        if (sc > 0) {
                            seenGuideUrls.add(recent[1]);
                            channelHits.add(new Object[]{sc, new String[]{recent[0], "RECENT CHANNEL", recent[1], "", "GUIDE", "", "Recent"}});
                        }
                    }
                }

                if (freeData != null && freeData.channels != null) {
                    for (String[] fch : freeData.channels) {
                        int sc = scoreSearchMatch(normQ, tokens, fch[0], fch[1]);
                        if (sc > 0) {
                            freeHits.add(new Object[]{sc, new String[]{fch[0], "FREE TV • " + fch[1], fch[2], fch[3], "FREE", "", fch[1]}});
                        }
                    }
                }

                if (archiveData != null && archiveData.items != null) {
                    for (int ai = 0; ai < archiveData.items.size(); ai++) {
                        ArchiveVodHelper.ArchiveItem ar = archiveData.items.get(ai);
                        boolean isYt = YouTubeVodHelper.isYouTubeItem(ar.identifier);
                        String arDetail = "FREE VOD • " + (ar.year.isEmpty() ? ar.collectionLabel : (ar.year + " • " + ar.collectionLabel));
                        String arUrl = isYt ? YouTubeVodHelper.toItemId(ar.identifier) : ("archive_item:" + ar.identifier);
                        String arSrc = isYt ? "Free VOD • YouTube" : "Free VOD";
                        archiveHits.add(new Object[]{100 - ai, new String[]{
                            ar.title, arDetail, arUrl, ar.posterUrl, "ARCHIVE", ar.year, arSrc
                        }});
                    }
                }

                java.util.Comparator<Object[]> hitCmp = (a, b) -> {
                    int c = Integer.compare((Integer) b[0], (Integer) a[0]);
                    if (c != 0) return c;
                    return naturalChannelCompare(((String[]) a[1])[0], ((String[]) b[1])[0]);
                };
                seriesHits.sort(hitCmp);
                movieHits.sort(hitCmp);
                channelHits.sort(hitCmp);
                programmeHits.sort(hitCmp);
                freeHits.sort(hitCmp);

                ArrayList<String[]> grouped = new ArrayList<>();
                int totalCount = 0;
                int sCount = Math.min(seriesHits.size(), 60);
                if (sCount > 0) {
                    totalCount += sCount;
                    grouped.add(new String[]{"📺  TV SHOWS", seriesHits.size() + (seriesHits.size() > 60 ? " (top 60)" : ""), "", "", "HEADER", "", ""});
                    for (int i = 0; i < sCount; i++) grouped.add((String[]) seriesHits.get(i)[1]);
                }
                int mCount = Math.min(movieHits.size(), 60);
                if (mCount > 0) {
                    totalCount += mCount;
                    grouped.add(new String[]{"🎬  MOVIES", movieHits.size() + (movieHits.size() > 60 ? " (top 60)" : ""), "", "", "HEADER", "", ""});
                    for (int i = 0; i < mCount; i++) grouped.add((String[]) movieHits.get(i)[1]);
                }
                int aCount = Math.min(archiveHits.size(), 40);
                if (aCount > 0) {
                    totalCount += aCount;
                    grouped.add(new String[]{"🎞  FREE VOD (ARCHIVE)", archiveHits.size() + " public domain", "", "", "HEADER", "", ""});
                    for (int i = 0; i < aCount; i++) grouped.add((String[]) archiveHits.get(i)[1]);
                }
                int cCount = Math.min(channelHits.size(), 60);
                if (cCount > 0) {
                    totalCount += cCount;
                    grouped.add(new String[]{"📡  CHANNELS", channelHits.size() + (channelHits.size() > 60 ? " (top 60)" : ""), "", "", "HEADER", "", ""});
                    for (int i = 0; i < cCount; i++) grouped.add((String[]) channelHits.get(i)[1]);
                }
                int pCount = Math.min(programmeHits.size(), 40);
                if (pCount > 0) {
                    totalCount += pCount;
                    grouped.add(new String[]{"🕒  PROGRAMMES", programmeHits.size() + (programmeHits.size() > 40 ? " (top 40)" : ""), "", "", "HEADER", "", ""});
                    for (int i = 0; i < pCount; i++) grouped.add((String[]) programmeHits.get(i)[1]);
                }
                int fCount = Math.min(freeHits.size(), 60);
                if (fCount > 0) {
                    totalCount += fCount;
                    grouped.add(new String[]{"🛰  FREE TV", freeHits.size() + (freeHits.size() > 60 ? " (top 60)" : ""), "", "", "HEADER", "", ""});
                    for (int i = 0; i < fCount; i++) grouped.add((String[]) freeHits.get(i)[1]);
                }

                final int finalTotal = totalCount;
                final java.util.Map<String, PlaylistStore.VodProgress> freshProgress = PlaylistStore.loadAllVodProgress(prefs);
                runOnUiThread(() -> {
                    if (isFinishing() || searchSeq.get() != seq || contentPane.getParent() == null) return;
                    vodProgressMap.clear();
                    vodProgressMap.putAll(freshProgress);
                    searchResults.clear();
                    searchResults.addAll(grouped);
                    resultsAdapter.notifyDataSetChanged();
                    countStatus.setText(finalTotal + " result" + (finalTotal == 1 ? "" : "s"));

                    int matchedIdx = -1;
                    int firstItemIdx = -1;
                    for (int i = 0; i < searchResults.size(); i++) {
                        String[] row = searchResults.get(i);
                        if ("HEADER".equals(row[4])) continue;
                        if (firstItemIdx < 0) firstItemIdx = i;
                        if (!savedSearchSelectedKey.isEmpty()
                                && savedSearchSelectedKey.equals(row[4] + "|" + row[2] + "|" + row[0])) {
                            matchedIdx = i;
                            break;
                        }
                    }
                    int selectIdx = matchedIdx >= 0 ? matchedIdx : Math.max(0, firstItemIdx);
                    if (!searchResults.isEmpty()) {
                        focusedSearchPos[0] = selectIdx;
                        resultsList.setSelectionFromTop(selectIdx, dp(120));
                        if (restorePendingFocus[0] && matchedIdx >= 0) {
                            restorePendingFocus[0] = false;
                            final int finalMatchedIdx = matchedIdx;
                            resultsList.post(() -> {
                                if (!isFinishing() && contentPane.getParent() != null) {
                                    resultsList.setSelectionFromTop(finalMatchedIdx, dp(120));
                                    resultsList.requestFocus();
                                }
                            });
                        }
                    }
                });
            });
        };

        final Handler debounceHandler = new Handler(Looper.getMainLooper());
        final Runnable[] pendingDebounce = {null};
        final Runnable triggerImmediateSearch = () -> {
            if (pendingDebounce[0] != null) debounceHandler.removeCallbacks(pendingDebounce[0]);
            runQuery.run();
        };

        for (String sc : scopes) {
            TextView pill = ThemeDialogs.pill(this, sc, sc.equals(activeScope[0]) ? RED_DARK : PANEL_LIGHT, sc.equals(activeScope[0]) ? RED : DIVIDER);
            pill.setTextSize(11);
            pill.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams sp = params(-2, -2);
            sp.rightMargin = dp(8);
            scopeRow.addView(pill, sp);
            scopeButtons.add(pill);
            pill.setOnClickListener(v -> {
                activeScope[0] = sc;
                savedSearchScope = sc;
                savedSearchSelectedKey = "";
                restorePendingFocus[0] = false;
                for (TextView b : scopeButtons) {
                    boolean active = b.getText().toString().equals(sc);
                    GradientDrawable bg = round(active ? RED_DARK : PANEL_LIGHT, 8);
                    bg.setStroke(dp(1), active ? RED : DIVIDER);
                    b.setBackground(bg);
                }
                triggerImmediateSearch.run();
            });
        }

        final String[] lastWatchedText = {currentPlaybackSearchQuery.trim()};
        queryInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                String trimmed = s == null ? "" : s.toString().trim();
                if (trimmed.equals(lastWatchedText[0])) return;
                lastWatchedText[0] = trimmed;
                savedSearchSelectedKey = "";
                restorePendingFocus[0] = false;
                if (pendingDebounce[0] != null) debounceHandler.removeCallbacks(pendingDebounce[0]);
                pendingDebounce[0] = runQuery;
                debounceHandler.postDelayed(pendingDebounce[0], 350L);
            }
        });

        goBtn.setOnClickListener(v -> {
            savedSearchSelectedKey = "";
            restorePendingFocus[0] = false;
            triggerImmediateSearch.run();
        });
        queryInput.setOnEditorActionListener((v, actionId, event) -> {
            savedSearchSelectedKey = "";
            restorePendingFocus[0] = false;
            triggerImmediateSearch.run();
            return true;
        });

        resultsList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < searchResults.size()
                        && !"HEADER".equals(searchResults.get(position)[4])) {
                    focusedSearchPos[0] = position;
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });

        final java.util.function.Consumer<String[]> rememberSearchSelection = hit -> {
            savedSearchScope = activeScope[0];
            currentPlaybackSearchQuery = queryInput.getText().toString().trim();
            savedSearchSelectedKey = hit[4] + "|" + hit[2] + "|" + hit[0];
        };

        resultsList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= searchResults.size()) return;
            String[] hit = searchResults.get(position);
            if ("HEADER".equals(hit[4])) return;
            focusedSearchPos[0] = position;
            rememberSearchSelection.accept(hit);
            if ("SERIES".equals(hit[4])) {
                loadSeriesEpisodes(hit[0], hit[2], "SEARCH");
            } else if ("ARCHIVE".equals(hit[4])) {
                openArchiveItemAndPlay(hit[0], hit[2], hit.length > 5 ? hit[5] : "", "SEARCH");
            } else if ("MOVIE".equals(hit[4])) {
                currentSeriesEpisodes.clear();
                currentSeriesEpisodeIndex = -1;
                playMediaWithResumeCheck(hit[0], hit[2], 0L, false);
            } else {
                playDemo(hit[0], hit[2]);
            }
        });

        attachTvListLongPressAndLeftNav(resultsList, null, () -> focusedSearchPos[0], true, position -> {
            if (position < 0 || position >= searchResults.size()) return;
            String[] hit = searchResults.get(position);
            if ("HEADER".equals(hit[4])) return;
            rememberSearchSelection.accept(hit);
            String name = hit[0];
            String urlOrId = hit[2];
            String logoUrl = hit[3];
            String kind = hit[4];
            String streamId = hit.length > 5 ? hit[5] : "";
            String srcLabel = hit.length > 6 ? hit[6] : "";
            boolean isFav = favourites.contains(name);

            ArrayList<String> optList = new ArrayList<>();
            ArrayList<Runnable> optActions = new ArrayList<>();

            if ("SERIES".equals(kind)) {
                optList.add("📺  Open Seasons & Episodes");
                optActions.add(() -> loadSeriesEpisodes(name, urlOrId, "SEARCH"));
                optList.add(isFav ? "☆  Remove from My List" : "★  Add to My List");
                optActions.add(() -> {
                    setChannelFavourite(name, urlOrId, logoUrl, urlOrId, "TV Show", !isFav);
                    resultsAdapter.notifyDataSetChanged();
                    Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                });
            } else if ("ARCHIVE".equals(kind)) {
                boolean isYtSearch = YouTubeVodHelper.isYouTubeItem(urlOrId);
                optList.add(isYtSearch ? "▶  Watch in YouTube WebView" : "▶  Play / Select Video Files");
                optActions.add(() -> openArchiveItemAndPlay(name, urlOrId, streamId, "SEARCH"));
                optList.add(isFav ? "☆  Remove from My List" : "★  Add to My List");
                optActions.add(() -> {
                    String favUrl = isYtSearch ? YouTubeVodHelper.toItemId(urlOrId) : urlOrId;
                    String favSrc = isYtSearch ? "Free VOD • YouTube" : "Free VOD";
                    setChannelFavourite(name, favUrl, logoUrl, streamId, favSrc, !isFav);
                    resultsAdapter.notifyDataSetChanged();
                    Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                });
            } else if ("MOVIE".equals(kind)) {
                optList.add("▶  Play / Resume Movie");
                optActions.add(() -> {
                    currentSeriesEpisodes.clear();
                    currentSeriesEpisodeIndex = -1;
                    playMediaWithResumeCheck(name, urlOrId, 0L, false);
                });
                optList.add("↻  Start Over");
                optActions.add(() -> {
                    currentSeriesEpisodes.clear();
                    currentSeriesEpisodeIndex = -1;
                    playVodStreamWithSeek(name, urlOrId, 0, 0L, 0L, false);
                });
                optList.add(isFav ? "☆  Remove from My List" : "★  Add to My List");
                optActions.add(() -> {
                    setChannelFavourite(name, urlOrId, logoUrl, "", "Movie", !isFav);
                    resultsAdapter.notifyDataSetChanged();
                    Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                });
                PlaylistStore.VodProgress prog = PlaylistStore.getVodProgress(prefs, urlOrId);
                boolean isWatched = prog != null && prog.watched;
                optList.add(isWatched ? "○  Mark Unwatched" : "✓  Mark Watched");
                optActions.add(() -> {
                    PlaylistStore.markVodWatched(prefs, urlOrId, !isWatched, prog != null ? prog.durationMs : 60000L);
                    vodProgressMap.clear();
                    vodProgressMap.putAll(PlaylistStore.loadAllVodProgress(prefs));
                    resultsAdapter.notifyDataSetChanged();
                    Toast.makeText(MainActivity.this, !isWatched ? "Marked watched" : "Marked unwatched", Toast.LENGTH_SHORT).show();
                });
            } else {
                int verCount = findOtherChannelVersions(name, urlOrId).size();
                optList.add(isFav ? "☆  Remove from My List" : "★  Add to My List");
                optActions.add(() -> {
                    setChannelFavourite(name, urlOrId, logoUrl, streamId, srcLabel, !isFav);
                    resultsAdapter.notifyDataSetChanged();
                    Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                });
                optList.add("▶  Play " + name);
                optActions.add(() -> playDemo(name, urlOrId));
                optList.add("⇄  Other Versions (" + verCount + ")");
                optActions.add(() -> showChannelVersionsDialog(name, urlOrId));
                if (!streamId.isEmpty()) {
                    optList.add("ⓘ  Programme & Catch-up Details");
                    optActions.add(() -> loadProgrammeDetails(name, streamId));
                }
            }
            ThemeDialogs.showMenu(MainActivity.this, "🔍", name, optList.toArray(new String[0]), -1, which -> {
                if (which >= 0 && which < optActions.size()) optActions.get(which).run();
            }, "CLOSE");
        });

        setContentView(root);
        if (!currentPlaybackSearchQuery.isEmpty()) {
            triggerImmediateSearch.run();
        }
        if (!restorePendingFocus[0]) {
            queryInput.requestFocus();
        }
    }

    private LinearLayout createRoot(String selected) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        if (!"SEARCH".equals(selected) && !"PROVIDER".equals(selected) && !"SETTINGS".equals(selected)) {
            prefs.edit().putString("last_section", selected).apply();
        }
        int marginDp = prefs.getInt("screen_margin_dp", 0);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG);
        if (marginDp > 0) {
            int m = dp(marginDp);
            root.setPadding(m, m, m, m);
        }
        activeRoot = root;
        navigationRailHidden = false;
        LinearLayout rail = new LinearLayout(this);
        navigationRail = rail;
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(dp(10), dp(12), dp(10), dp(12));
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
        divp.topMargin = dp(10);
        divp.bottomMargin = dp(8);
        rail.addView(divider, divp);

        addRailItem(rail, "⌂   Home", selected.equals("HOME"), () -> { clearSavedSearchState(); showHome(); });
        addRailItem(rail, "🔍   Search", selected.equals("SEARCH"), this::showSearch);
        addRailItem(rail, "▦   TV Guide", selected.equals("GUIDE") || selected.equals("LIVE TV"), () -> { clearSavedSearchState(); showTvGuide(); });
        addRailItem(rail, "▶   Free TV", selected.equals("FREE TV") || selected.equals("DEMO"), () -> { clearSavedSearchState(); showLiveTv(); });
        addRailItem(rail, "🎬   Free VOD", selected.equals("FREE VOD"), () -> { clearSavedSearchState(); showFreeVod(); });
        addRailItem(rail, "▤   Movies", selected.equals("MOVIES"), () -> { clearSavedSearchState(); showMovies(); });
        addRailItem(rail, "▥   TV Shows", selected.equals("SERIES"), () -> { clearSavedSearchState(); showSeries(); });
        addRailItem(rail, "★   My List", selected.equals("FAVOURITES"), () -> { clearSavedSearchState(); showFavourites(); });
        addRailItem(rail, "⇄   Sources", selected.equals("PROVIDER"), () -> { clearSavedSearchState(); showProviderLogin(); });
        addRailItem(rail, "⚙   Settings", selected.equals("SETTINGS"), () -> { clearSavedSearchState(); showSettings(); });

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
        private final MediaRowAction optionsAction;
        private final java.util.Map<String, PlaylistStore.VodProgress> vodProgress;

        MediaListAdapter(ArrayList<String[]> items, boolean showEpgDetails, boolean seriesMode, MediaRowAction customAction) {
            this(items, showEpgDetails, seriesMode, customAction, null);
        }

        MediaListAdapter(ArrayList<String[]> items, boolean showEpgDetails, boolean seriesMode,
                MediaRowAction customAction, MediaRowAction optionsAction) {
            this.items = items;
            this.showEpgDetails = showEpgDetails;
            this.seriesMode = seriesMode;
            this.customAction = customAction;
            this.optionsAction = optionsAction;
            this.vodProgress = PlaylistStore.loadAllVodProgress(getSharedPreferences("canadian_iptv", MODE_PRIVATE));
        }

        void reloadVodProgress() {
            this.vodProgress.clear();
            this.vodProgress.putAll(PlaylistStore.loadAllVodProgress(getSharedPreferences("canadian_iptv", MODE_PRIVATE)));
            notifyDataSetChanged();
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
                row.addView(holder.play, params(seriesMode ? 116 : 112, 42));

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

            PlaylistStore.VodProgress prog = !seriesMode ? vodProgress.get(url) : null;
            String displayName = (prog != null && prog.watched) ? ("✓  " + name) : name;
            String displayDetail = detail;
            String playLabel = seriesMode ? "EPISODES" : "▶  PLAY";
            int detailColor = MUTED;
            if (prog != null && prog.watched) {
                displayDetail = detail + "  •  ✓ WATCHED";
                playLabel = "↻  REPLAY";
                detailColor = GREEN;
            } else if (prog != null && prog.hasResumePoint()) {
                displayDetail = detail + "  •  ▶ Resume " + PlaylistStore.formatDurationMs(prog.positionMs);
                playLabel = "▶  RESUME";
            }

            holder.name.setText(displayName);
            holder.detail.setText(displayDetail);
            holder.detail.setTextColor(detailColor);
            holder.play.setText(playLabel);
            loadChannelLogo(holder.logo, name, logoUrl, 54);

            holder.fav.setText(favourites.contains(name) ? "★" : "☆");
            holder.fav.setContentDescription("Add " + name + " to favourites");
            holder.fav.setOnClickListener(v -> {
                boolean adding = !favourites.contains(name);
                String favId = (!epgStreamId.isEmpty() ? epgStreamId : (seriesMode ? url : ""));
                String favSrc = showEpgDetails ? "" : (seriesMode ? "TV Show" : "Movie");
                setChannelFavourite(name, url, logoUrl, favId, favSrc, adding);
                holder.fav.setText(favourites.contains(name) ? "★" : "☆");
                Toast.makeText(MainActivity.this, adding ? "Added to My List ★" : "Removed from My List", Toast.LENGTH_SHORT).show();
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
                holder.play.setOnClickListener(v -> {
                    currentSeriesEpisodes.clear();
                    currentSeriesEpisodeIndex = -1;
                    playMediaWithResumeCheck(name, url, 0L, false);
                });
            }

            if (optionsAction != null) {
                View.OnLongClickListener longOpt = v -> {
                    optionsAction.onPlay(item, holder.play);
                    return true;
                };
                holder.play.setLongClickable(true);
                holder.fav.setLongClickable(true);
                convertView.setLongClickable(true);
                holder.play.setOnLongClickListener(longOpt);
                holder.fav.setOnLongClickListener(longOpt);
                convertView.setOnLongClickListener(longOpt);
                holder.play.setOnKeyListener((v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.getAction() == KeyEvent.ACTION_DOWN) {
                        optionsAction.onPlay(item, holder.play);
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
                        optionsAction.onPlay(item, holder.play);
                        return true;
                    }
                    return false;
                });
                holder.fav.setOnKeyListener((v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
                        optionsAction.onPlay(item, holder.play);
                        return true;
                    }
                    return false;
                });
            } else {
                holder.play.setOnLongClickListener(null);
                holder.fav.setOnLongClickListener(null);
                convertView.setOnLongClickListener(null);
                holder.play.setOnKeyListener(null);
                holder.fav.setOnKeyListener(null);
            }
            return convertView;
        }
    }

    private TextView addPageHeader(LinearLayout page, String section, String heading, String subtitle) {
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
        return sub;
    }

    private boolean lastOpenedFreeTv = false;

    private static final String[] IPTV_ORG_CATEGORY_ORDER = {
        "News", "Sports", "Movies", "Entertainment", "Documentary", "Comedy", "Classic",
        "Kids", "Animation", "Series", "Music", "Science", "Cooking", "Lifestyle",
        "Travel", "Weather", "Business", "Education", "Culture", "Family",
        "Outdoor", "Auto", "Public", "Relax", "Legislative", "Shop", "General"
    };

    private static class FreeTvCatalogData {
        final ArrayList<String[]> channels; // [0]=name, [1]=sourceLabel, [2]=url, [3]=logo, [4]=primaryCatId
        final java.util.HashMap<String, Set<String>> catMembership;
        final LinkedHashMap<String, String> categories; // catId -> title
        final java.util.HashMap<String, Integer> catCounts;
        final int reachedSources;
        final boolean includeFast;
        final java.util.HashMap<String, Set<String>> channelLanguages;
        final java.util.HashMap<String, LinkedHashMap<String, Integer>> catLangCounts;

        FreeTvCatalogData(ArrayList<String[]> channels,
                java.util.HashMap<String, Set<String>> catMembership,
                LinkedHashMap<String, String> categories,
                java.util.HashMap<String, Integer> catCounts,
                int reachedSources,
                boolean includeFast,
                java.util.HashMap<String, Set<String>> channelLanguages,
                java.util.HashMap<String, LinkedHashMap<String, Integer>> catLangCounts) {
            this.channels = channels;
            this.catMembership = catMembership;
            this.categories = categories;
            this.catCounts = catCounts;
            this.reachedSources = reachedSources;
            this.includeFast = includeFast;
            this.channelLanguages = channelLanguages;
            this.catLangCounts = catLangCounts;
        }
    }

    private volatile FreeTvCatalogData freeTvCatalogCache;

    private java.io.File freeTvCacheFile(String url) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8 && i < digest.length; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            java.io.File dir = new java.io.File(getCacheDir(), "freetv_m3u_v4");
            if (!dir.exists()) dir.mkdirs();
            return new java.io.File(dir, "list_" + hex + ".m3u");
        } catch (Exception e) {
            return new java.io.File(getCacheDir(), "freetv_fallback.m3u");
        }
    }

    private java.io.BufferedReader openFreeM3uReader(String srcUrl, boolean forceRefresh) throws Exception {
        java.io.File cacheFile = freeTvCacheFile(srcUrl);
        long now = System.currentTimeMillis();
        long ttlMs = 2L * 3600_000L;
        if (!forceRefresh && cacheFile.exists() && cacheFile.length() > 64L && (now - cacheFile.lastModified() < ttlMs)) {
            return new java.io.BufferedReader(new java.io.FileReader(cacheFile));
        }

        java.io.File tmp = new java.io.File(cacheFile.getParentFile(), cacheFile.getName() + ".tmp");
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(srcUrl).openConnection();
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(18000);
            connection.setRequestProperty("User-Agent", "CanadianIPTV/0.4 AndroidTV");
            connection.setInstanceFollowRedirects(true);
            int code = connection.getResponseCode();
            if (code >= 200 && code < 400) {
                try (java.io.InputStream in = new java.io.BufferedInputStream(connection.getInputStream());
                     java.io.BufferedOutputStream out = new java.io.BufferedOutputStream(new java.io.FileOutputStream(tmp))) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.flush();
                }
                if (tmp.length() > 64L) {
                    if (cacheFile.exists()) cacheFile.delete();
                    tmp.renameTo(cacheFile);
                    return new java.io.BufferedReader(new java.io.FileReader(cacheFile));
                }
            }
        } catch (Exception networkErr) {
            if (tmp.exists()) tmp.delete();
            if (cacheFile.exists() && cacheFile.length() > 64L) {
                return new java.io.BufferedReader(new java.io.FileReader(cacheFile));
            }
            throw networkErr;
        } finally {
            if (tmp.exists()) tmp.delete();
            if (connection != null) connection.disconnect();
        }
        if (cacheFile.exists() && cacheFile.length() > 64L) {
            return new java.io.BufferedReader(new java.io.FileReader(cacheFile));
        }
        throw new java.io.IOException("Failed to fetch " + srcUrl);
    }

    private ArrayList<String[]> parseFreeM3uSource(String srcId, String srcName, String srcUrl,
            String requiredGroup, boolean dynamicGroups, boolean hideAdult, boolean forceRefresh) throws Exception {
        ArrayList<String[]> parsed = new ArrayList<>();
        try (BufferedReader reader = openFreeM3uReader(srcUrl, forceRefresh)) {
            String line;
            String name = null;
            String group = "";
            String logo = "";
            String lang = "";
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("#EXTINF")) {
                    int comma = line.lastIndexOf(',');
                    name = comma >= 0 ? line.substring(comma + 1).trim() : "Unnamed channel";
                    if (name.isEmpty()) name = "Unnamed channel";
                    group = m3uAttribute(line, "group-title");
                    logo = m3uAttribute(line, "tvg-logo");
                    lang = m3uAttribute(line, "tvg-language");
                } else if (!line.isEmpty() && !line.startsWith("#") && name != null) {
                    String gClean = group.trim();
                    if (!requiredGroup.isEmpty() && !requiredGroup.equalsIgnoreCase(gClean)) {
                        name = null;
                        group = "";
                        logo = "";
                        lang = "";
                        continue;
                    }
                    if (hideAdult && PlaylistStore.isAdultGroup(gClean)) {
                        name = null;
                        group = "";
                        logo = "";
                        lang = "";
                        continue;
                    }
                    if (dynamicGroups && ("XXX".equalsIgnoreCase(gClean) || "Woman".equalsIgnoreCase(gClean))) {
                        name = null;
                        group = "";
                        logo = "";
                        lang = "";
                        continue;
                    }
                    String targetCatId = srcId;
                    String displaySource = srcName;
                    String catDisplay = gClean;
                    if (dynamicGroups) {
                        if (gClean.isEmpty() || "Undefined".equalsIgnoreCase(gClean)) {
                            catDisplay = "Other / Undefined";
                            targetCatId = "iptvorg_cat_other";
                        } else {
                            targetCatId = "iptvorg_cat_" + gClean.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
                        }
                        displaySource = catDisplay + " (iptv-org)";
                    }
                    String langHint = lang.trim();
                    if (langHint.isEmpty() && "iptvorg_eng".equals(srcId)) {
                        langHint = "English";
                    }
                    if (isWebPageStreamUrl(name, line)) {
                        name = null;
                        group = "";
                        logo = "";
                        lang = "";
                        continue;
                    }
                    // [0]=name, [1]=sourceLabel, [2]=streamUrl, [3]=logo, [4]=catId, [5]=catDisplay, [6]=langHint
                    parsed.add(new String[]{name, displaySource, line, logo, targetCatId, catDisplay, langHint});
                    name = null;
                    group = "";
                    logo = "";
                    lang = "";
                }
            }
        }
        return parsed;
    }

    private static boolean isWebPageStreamUrl(String name, String url) {
        if (name != null && name.contains("Ⓨ")) return true;
        if (url == null) return false;
        String low = url.toLowerCase(Locale.ROOT);
        return low.contains("youtube.com/") || low.contains("youtu.be/")
            || low.contains("twitch.tv/") || low.contains("dailymotion.com/");
    }

    private ArrayList<String[]> parseFreeTvMarkdownSource(String srcId, String srcName,
            String mdUrl, boolean forceRefresh) throws Exception {
        ArrayList<String[]> parsed = new ArrayList<>();
        java.util.regex.Pattern linkPat = java.util.regex.Pattern.compile("\\[[^\\]]*\\]\\((https?://[^)\\s]+)\\)");
        java.util.regex.Pattern logoPat = java.util.regex.Pattern.compile("src=[\"']([^\"']+)[\"']");
        try (BufferedReader reader = openFreeM3uReader(mdUrl, forceRefresh)) {
            String line;
            String subGroup = "";
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (lower.startsWith("<h2")) {
                    String heading = trimmed.replaceAll("<[^>]+>", "").trim();
                    if (!heading.isEmpty()) subGroup = heading;
                    continue;
                }
                if (!trimmed.startsWith("|")) continue;
                String[] cols = trimmed.split("\\|", -1);
                if (cols.length < 4) continue;
                String colIdx = cols[1].trim();
                if ("#".equals(colIdx) || colIdx.startsWith(":---") || colIdx.startsWith("---")) continue;
                String chName = cols[2].replaceAll("<[^>]+>", "").trim();
                if (chName.isEmpty() || "Channel".equalsIgnoreCase(chName)) continue;
                java.util.regex.Matcher lm = linkPat.matcher(cols[3]);
                if (!lm.find()) continue;
                String streamUrl = lm.group(1).trim();
                if (streamUrl.isEmpty() || isWebPageStreamUrl(chName, streamUrl)) continue;
                String logo = "";
                if (cols.length > 4) {
                    java.util.regex.Matcher im = logoPat.matcher(cols[4]);
                    if (im.find()) {
                        logo = im.group(1).trim();
                    }
                }
                String dispSrc = subGroup.isEmpty() ? srcName : (srcName + " • " + subGroup);
                parsed.add(new String[]{chName, dispSrc, streamUrl, logo, srcId, subGroup, subGroup});
            }
        }
        return parsed;
    }

    private static boolean isTubiStreamUrl(String lowerUrl) {
        return lowerUrl.contains("tubi.io")
            || lowerUrl.contains("tubi.video")
            || lowerUrl.contains("tubitv.com");
    }

    private static String[] classifyFastFreeStream(String streamUrl, String chName, String fallbackSrcId) {
        if (streamUrl == null || streamUrl.isEmpty()) return null;
        String low = streamUrl.toLowerCase(Locale.ROOT);
        if (isTubiStreamUrl(low)) {
            return new String[]{"BLOCKED_TUBI", ""};
        }
        if (fallbackSrcId != null && fallbackSrcId.startsWith("fast_")) {
            for (String[] fsrc : FAST_FREE_SOURCES) {
                if (fsrc[0].equals(fallbackSrcId)) {
                    return new String[]{fsrc[0], fsrc[1]};
                }
            }
        }
        String nameLow = chName == null ? "" : (" " + chName.toLowerCase(Locale.ROOT) + " ");
        String region = "";
        if ("iptvorg_ca".equals(fallbackSrcId) || "freetv_ca".equals(fallbackSrcId)
                || low.contains("-ca.") || low.contains("-ca/")
                || low.contains("samsungca") || nameLow.contains(" canada") || nameLow.contains(" (ca)")) {
            region = "ca";
        } else if (low.contains("-uk.") || low.contains("-gb.") || low.contains("-uk/")
                || low.contains("samsunguk") || low.contains("-au.") || low.contains("-au/")
                || low.contains("samsungau") || nameLow.contains(" (uk)") || nameLow.contains(" uk ")
                || nameLow.contains(" australia") || nameLow.contains(" (au)")) {
            return new String[]{"BLOCKED_FOREIGN", ""};
        } else if ("iptvorg_us".equals(fallbackSrcId) || low.contains("-us.") || low.contains("-us-")
                || low.contains("-us/") || low.contains("samsungus") || low.contains("rokuus")
                || nameLow.contains(" usa") || nameLow.contains(" (us)")) {
            region = "us";
        }
        String effectiveRegion = !region.isEmpty() ? region
            : (fallbackSrcId != null && fallbackSrcId.contains("ca") ? "ca" : "us");

        if (low.contains("jmp2.uk/plu-") || low.contains("pluto.tv/")
                || low.contains("i.mjh.nz/plutotv") || low.contains("-pluto.") || low.contains("-pluto/")) {
            return "ca".equals(effectiveRegion)
                ? new String[]{"fast_pluto_ca", "🇨🇦 Pluto TV (Canada)"}
                : new String[]{"fast_pluto_us", "🇺🇸 Pluto TV (USA)"};
        }
        if (low.contains("samsung.wurl.tv") || low.contains("jmp2.uk/stvp-")
                || low.contains("samsungca") || low.contains("samsungus")
                || low.contains("samsungheadend") || low.contains("-samsung.")) {
            return "ca".equals(effectiveRegion)
                ? new String[]{"fast_samsung_ca", "🇨🇦 Samsung TV Plus (Canada)"}
                : new String[]{"fast_samsung_us", "🇺🇸 Samsung TV Plus (USA)"};
        }
        if (low.contains(".plex.wurl.tv") || low.contains("/dist/plex/")
                || low.contains("-plex/") || low.contains("-plex.") || low.contains("-plex-us")
                || low.contains("-plex-ca")) {
            return new String[]{"fast_plex_us", "🇺🇸 Plex Live TV (USA)"};
        }
        if (low.contains(".roku.wurl.tv") || low.contains("/dist/roku/")
                || low.contains("-roku/") || low.contains("-roku.") || low.contains("circle-roku")) {
            return new String[]{"fast_roku_us", "🇺🇸 Roku Channel (USA)"};
        }
        if (low.contains(".xumo.wurl.tv") || low.contains("/dist/xumo/")
                || low.contains("-xumo-") || low.contains("-xumo.") || low.contains("-xumo/")) {
            return new String[]{"fast_xumo_us", "🇺🇸 Xumo (USA)"};
        }
        return null;
    }

    private static boolean isClassicTvOrGameShowFreeChannel(String chName, String groupTitle, String sourceLabel) {
        String hay = ((chName == null ? "" : chName) + " "
            + (groupTitle == null ? "" : groupTitle) + " "
            + (sourceLabel == null ? "" : sourceLabel)).toLowerCase(Locale.ROOT);
        if (hay.contains("stingray") || hay.contains("vevo") || hay.contains("mtv classic")
                || hay.contains("classic rock") || hay.contains("classical") || hay.contains("classica (")) {
            return false;
        }
        if (groupTitle != null && groupTitle.toLowerCase(Locale.ROOT).contains("music")) {
            return false;
        }
        return hay.contains("game show") || hay.contains("price is right") || hay.contains("barker era")
            || hay.contains("jeopardy") || hay.contains("wheel of fortune") || hay.contains("family feud")
            || hay.contains("sitcom") || hay.contains("tv land") || hay.contains("cheers")
            || hay.contains("frasier") || hay.contains("married with children") || hay.contains("family ties")
            || hay.contains("three's company") || hay.contains("happy days") || hay.contains("90210")
            || hay.contains("degrassi") || hay.contains("i love lucy") || hay.contains("beverly hillbillies")
            || hay.contains("andy griffith") || hay.contains("hogan's heroes") || hay.contains("love boat")
            || hay.contains("matlock") || hay.contains("perry mason") || hay.contains("twilight zone")
            || hay.contains("doctor who classic") || hay.contains("midsomer murders") || hay.contains("johnny carson")
            || hay.contains("carol burnett") || hay.contains("pbs retro")
            || hay.contains("classic tv") || hay.contains("retro action") || hay.contains("retro crime")
            || hay.contains("retro kid") || hay.contains("90s kids") || hay.contains("90's kids")
            || hay.contains("90s throwback") || hay.contains("80s rewind") || hay.contains("70s cinema")
            || hay.contains("bet classics") || hay.contains("bet throwbacks") || hay.contains("cinevault 80s")
            || hay.contains("cinevault westerns") || hay.contains("classic movie") || hay.contains("classic cinema");
    }

    private java.util.HashMap<String, Set<String>> parseFreeLanguageIndex(String langUrl, boolean forceRefresh) throws Exception {
        java.util.HashMap<String, Set<String>> out = new java.util.HashMap<>();
        try (BufferedReader reader = openFreeM3uReader(langUrl, forceRefresh)) {
            String line;
            String group = "";
            boolean sawExtinf = false;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("#EXTINF")) {
                    group = m3uAttribute(line, "group-title");
                    sawExtinf = true;
                } else if (!line.isEmpty() && !line.startsWith("#") && sawExtinf) {
                    if (!group.isEmpty()) {
                        Set<String> set = out.get(line);
                        if (set == null) {
                            set = new LinkedHashSet<>();
                            out.put(line, set);
                        }
                        for (String part : group.split(";")) {
                            String clean = part.trim();
                            if (!clean.isEmpty() && !"Undefined".equalsIgnoreCase(clean)) {
                                set.add(clean);
                            }
                        }
                    }
                    group = "";
                    sawExtinf = false;
                }
            }
        }
        return out;
    }

    private synchronized FreeTvCatalogData loadFreeTvCatalog(boolean forceRefresh) {
        final boolean includeFast = includeFastFreeSources();
        if (!forceRefresh && freeTvCatalogCache != null && freeTvCatalogCache.includeFast == includeFast) {
            return freeTvCatalogCache;
        }
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final boolean hideAdult = prefs.getBoolean("hide_adult_groups", false);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        ArrayList<java.util.concurrent.Future<ArrayList<String[]>>> futures = new ArrayList<>();
        try {
            java.util.concurrent.Future<java.util.HashMap<String, Set<String>>> langFuture =
                pool.submit(() -> parseFreeLanguageIndex(IPTV_ORG_LANGUAGE_URL, forceRefresh));

            futures.add(pool.submit(() -> parseFreeTvMarkdownSource(
                FREE_SOURCES[0][0], FREE_SOURCES[0][1], FREE_TV_CANADA_MD_URL, forceRefresh)));
            futures.add(pool.submit(() -> parseFreeM3uSource(
                FREE_SOURCES[0][0], FREE_SOURCES[0][1], FREE_SOURCES[0][2], FREE_SOURCES[0][3], false, hideAdult, forceRefresh)));
            if (includeFast) {
                for (String[] fsrc : FAST_FREE_SOURCES) {
                    futures.add(pool.submit(() -> parseFreeM3uSource(
                        fsrc[0], fsrc[1], fsrc[2], fsrc[3], false, hideAdult, forceRefresh)));
                }
            }
            for (int si = 1; si < FREE_SOURCES.length; si++) {
                final String[] src = FREE_SOURCES[si];
                futures.add(pool.submit(() -> parseFreeM3uSource(
                    src[0], src[1], src[2], src[3], false, hideAdult, forceRefresh)));
            }
            futures.add(pool.submit(() -> parseFreeM3uSource(
                "iptvorg_cat", "iptv-org", IPTV_ORG_CATEGORY_URL, "", true, hideAdult, forceRefresh)));

            ArrayList<String[]> mergedChannels = new ArrayList<>();
            LinkedHashMap<String, String[]> byUrl = new LinkedHashMap<>();
            java.util.HashMap<String, Set<String>> membership = new java.util.HashMap<>();
            java.util.HashMap<String, Set<String>> channelLanguages = new java.util.HashMap<>();
            LinkedHashMap<String, String> discoveredDynamicCats = new LinkedHashMap<>();
            int reached = 0;

            for (int fIdx = 0; fIdx < futures.size(); fIdx++) {
                try {
                    ArrayList<String[]> chunk = futures.get(fIdx).get();
                    if (!chunk.isEmpty()) reached++;
                    for (String[] row : chunk) {
                        String chName = row[0];
                        String dispSource = row[1];
                        String streamUrl = row[2];
                        String logo = row[3];
                        String catId = row[4];
                        String catTitle = row[5];
                        String langHint = row.length > 6 ? row[6] : "";

                        String[] fastInfo = classifyFastFreeStream(streamUrl, chName, catId);
                        if (fastInfo != null) {
                            if ("BLOCKED_TUBI".equals(fastInfo[0]) || "BLOCKED_FOREIGN".equals(fastInfo[0]) || !includeFast) {
                                continue;
                            }
                        }

                        boolean isGenreCat = catId.startsWith("iptvorg_cat_");
                        String primaryCat = (!isGenreCat && fastInfo != null) ? fastInfo[0] : catId;
                        String primarySource = (!isGenreCat && fastInfo != null) ? fastInfo[1] : dispSource;
                        if (isGenreCat && fastInfo != null) {
                            primarySource = fastInfo[1];
                        }

                        String[] existing = byUrl.get(streamUrl);
                        if (existing == null) {
                            if (isGenreCat) continue;
                            String initialCat = fastInfo != null ? fastInfo[0] : primaryCat;
                            String[] stored = new String[]{chName, primarySource, streamUrl, logo, initialCat};
                            byUrl.put(streamUrl, stored);
                            mergedChannels.add(stored);
                            Set<String> set = new java.util.HashSet<>();
                            set.add(primaryCat);
                            if (fastInfo != null) set.add(fastInfo[0]);
                            if (isClassicTvOrGameShowFreeChannel(chName, catTitle, primarySource)) {
                                set.add("classic_tv_games");
                            }
                            membership.put(streamUrl, set);
                        } else {
                            if (isGenreCat && !discoveredDynamicCats.containsKey(catId)) {
                                discoveredDynamicCats.put(catId, catTitle);
                            }
                            if (existing[3].isEmpty() && !logo.isEmpty()) existing[3] = logo;
                            Set<String> set = membership.get(streamUrl);
                            if (set != null) {
                                set.add(primaryCat);
                                if (fastInfo != null) set.add(fastInfo[0]);
                                if (isClassicTvOrGameShowFreeChannel(chName, catTitle, existing[1])) {
                                    set.add("classic_tv_games");
                                }
                            }
                        }
                        if (!langHint.isEmpty()) {
                            Set<String> lSet = channelLanguages.computeIfAbsent(streamUrl, k -> new LinkedHashSet<>());
                            for (String part : langHint.split(";")) {
                                String clean = part.trim();
                                if (!clean.isEmpty() && !"Undefined".equalsIgnoreCase(clean)) {
                                    lSet.add(clean);
                                }
                            }
                        }
                    }
                } catch (Exception ignored) { }
            }

            java.util.HashMap<String, Set<String>> langIndex = new java.util.HashMap<>();
            try {
                langIndex = langFuture.get();
            } catch (Exception ignored) { }
            for (String[] ch : mergedChannels) {
                Set<String> idxLangs = langIndex.get(ch[2]);
                if (idxLangs != null && !idxLangs.isEmpty()) {
                    channelLanguages.computeIfAbsent(ch[2], k -> new LinkedHashSet<>()).addAll(idxLangs);
                }
            }

            java.util.HashMap<String, Integer> catCounts = new java.util.HashMap<>();
            for (Set<String> m : membership.values()) {
                for (String cid : m) {
                    catCounts.put(cid, catCounts.getOrDefault(cid, 0) + 1);
                }
            }

            java.util.HashMap<String, java.util.HashMap<String, Integer>> rawCatLangs = new java.util.HashMap<>();
            for (String[] ch : mergedChannels) {
                Set<String> cids = membership.get(ch[2]);
                if (cids == null) continue;
                Set<String> chLangs = channelLanguages.get(ch[2]);
                java.util.Collection<String> effectiveLangs = (chLangs == null || chLangs.isEmpty())
                    ? java.util.Collections.singleton("Other / Unspecified")
                    : chLangs;
                for (String cid : cids) {
                    java.util.HashMap<String, Integer> lc = rawCatLangs.computeIfAbsent(cid, k -> new java.util.HashMap<>());
                    for (String lName : effectiveLangs) {
                        lc.put(lName, lc.getOrDefault(lName, 0) + 1);
                    }
                }
            }
            java.util.HashMap<String, LinkedHashMap<String, Integer>> catLangCounts = new java.util.HashMap<>();
            for (java.util.Map.Entry<String, java.util.HashMap<String, Integer>> entry : rawCatLangs.entrySet()) {
                ArrayList<java.util.Map.Entry<String, Integer>> list = new ArrayList<>(entry.getValue().entrySet());
                list.sort((a, b) -> {
                    boolean aOther = "Other / Unspecified".equals(a.getKey());
                    boolean bOther = "Other / Unspecified".equals(b.getKey());
                    if (aOther != bOther) return aOther ? 1 : -1;
                    int cntCmp = Integer.compare(b.getValue(), a.getValue());
                    return cntCmp != 0 ? cntCmp : a.getKey().compareToIgnoreCase(b.getKey());
                });
                LinkedHashMap<String, Integer> sortedMap = new LinkedHashMap<>();
                for (java.util.Map.Entry<String, Integer> le : list) {
                    sortedMap.put(le.getKey(), le.getValue());
                }
                catLangCounts.put(entry.getKey(), sortedMap);
            }

            LinkedHashMap<String, String> orderedCategories = new LinkedHashMap<>();
            for (String[] src : FREE_SOURCES) {
                orderedCategories.put(src[0], src[1]);
            }
            if (includeFast) {
                for (String[] fsrc : FAST_FREE_SOURCES) {
                    if (catCounts.getOrDefault(fsrc[0], 0) > 0) {
                        orderedCategories.put(fsrc[0], fsrc[1]);
                    }
                }
            }
            if (catCounts.getOrDefault("classic_tv_games", 0) > 0) {
                orderedCategories.put("classic_tv_games", "📺  Classic TV & Game Shows");
            }
            for (String prefCat : IPTV_ORG_CATEGORY_ORDER) {
                String cid = "iptvorg_cat_" + prefCat.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
                if (catCounts.getOrDefault(cid, 0) > 0) {
                    orderedCategories.put(cid, prefCat);
                }
            }
            ArrayList<java.util.Map.Entry<String, String>> remaining = new ArrayList<>();
            for (java.util.Map.Entry<String, String> e : discoveredDynamicCats.entrySet()) {
                if (!orderedCategories.containsKey(e.getKey()) && catCounts.getOrDefault(e.getKey(), 0) > 0) {
                    remaining.add(e);
                }
            }
            remaining.sort((a, b) -> a.getValue().compareToIgnoreCase(b.getValue()));
            for (java.util.Map.Entry<String, String> e : remaining) {
                orderedCategories.put(e.getKey(), e.getValue());
            }

            mergedChannels.sort((a, b) -> compareForSort(a[0], b[0]));
            FreeTvCatalogData data = new FreeTvCatalogData(
                mergedChannels, membership, orderedCategories, catCounts, reached, includeFast, channelLanguages, catLangCounts);
            freeTvCatalogCache = data;
            return data;
        } finally {
            pool.shutdownNow();
        }
    }

    private void showLiveTv() {
        showLiveTv(false);
    }

    private void showLiveTv(boolean forceRefresh) {
        lastOpenedFreeTv = true;
        activeBrowseSection = "FREE TV";
        freeSubmenuBackHandler = null;
        LinearLayout root = createRoot("FREE TV");

        // Column 2: Free Sources & iptv-org Categories Sidebar
        LinearLayout categoryPane = new LinearLayout(this);
        categoryPane.setOrientation(LinearLayout.VERTICAL);
        categoryPane.setBackgroundColor(GROUP_BG);
        root.addView(categoryPane, new LinearLayout.LayoutParams(dp(215), -1));

        LinearLayout categoryHeader = new LinearLayout(this);
        categoryHeader.setOrientation(LinearLayout.HORIZONTAL);
        categoryHeader.setGravity(Gravity.CENTER_VERTICAL);
        categoryHeader.setPadding(dp(14), dp(12), dp(10), dp(10));
        categoryPane.addView(categoryHeader, params(-1, -2));

        TextView catHeading = text("FREE TV / IPTV-ORG", 11, MUTED, true);
        catHeading.setLetterSpacing(0.08f);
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

        TextView bannerSource = text("FREE-TV + IPTV-ORG", 10, RED, true);
        bannerSource.setPadding(dp(8), dp(2), dp(8), dp(2));
        bannerTitleRow.addView(bannerSource, params(-2, -2));

        TextView bannerHealth = text("Fetching Free-TV & iptv-org streams from GitHub…", 13, WHITE, false);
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

        TextView searchBtn = text("🔍 Search", 11, WHITE, true);
        searchBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        searchBtn.setFocusable(true);
        searchBtn.setClickable(true);
        searchBtn.setBackground(round(PANEL_LIGHT, 6));
        searchBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            searchBtn.setBackground(bg);
        });
        topBtns.addView(searchBtn, params(-2, -2));
        searchBtn.setOnClickListener(v -> showSearch("FREE TV"));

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
        LinearLayout.LayoutParams hiParams = params(-2, -2);
        hiParams.leftMargin = dp(6);
        topBtns.addView(hideInactiveBtn, hiParams);

        TextView checkHealthBtn = text("↻  Health", 11, WHITE, true);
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
        chbParams.leftMargin = dp(6);
        topBtns.addView(checkHealthBtn, chbParams);

        final java.util.function.IntConsumer[] freeOptionsAction = {null};
        final int[] currentFreePos = {0};
        final ListView[] freeListRef = {null};

        LinearLayout botBtns = new LinearLayout(this);
        botBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bbParams = params(-2, -2);
        bbParams.topMargin = dp(6);
        bannerControls.addView(botBtns, bbParams);

        TextView optionsBtn = text("★  Options", 11, WHITE, true);
        optionsBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        optionsBtn.setFocusable(true);
        optionsBtn.setClickable(true);
        optionsBtn.setBackground(round(PANEL_LIGHT, 6));
        optionsBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            optionsBtn.setBackground(bg);
        });
        optionsBtn.setOnClickListener(v -> {
            if (freeOptionsAction[0] == null || freeListRef[0] == null || freeListRef[0].getCount() == 0) {
                Toast.makeText(MainActivity.this, "Select a loaded channel first", Toast.LENGTH_SHORT).show();
                return;
            }
            int pos = freeListRef[0].getSelectedItemPosition();
            if (pos < 0) pos = currentFreePos[0];
            if (pos < 0 || pos >= freeListRef[0].getCount()) {
                pos = Math.max(0, freeListRef[0].getFirstVisiblePosition());
            }
            freeOptionsAction[0].accept(Math.min(pos, freeListRef[0].getCount() - 1));
        });
        botBtns.addView(optionsBtn, params(-2, -2));

        TextView reloadBtn = text("↻  Reload iptv-org", 11, MUTED, true);
        reloadBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        reloadBtn.setFocusable(true);
        reloadBtn.setClickable(true);
        reloadBtn.setBackground(round(PANEL_LIGHT, 6));
        reloadBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            reloadBtn.setBackground(bg);
            reloadBtn.setTextColor(f ? WHITE : MUTED);
        });
        LinearLayout.LayoutParams rlParams = params(-2, -2);
        rlParams.leftMargin = dp(6);
        botBtns.addView(reloadBtn, rlParams);
        reloadBtn.setOnClickListener(v -> showLiveTv(true));

        TextView demoBtn = text("▶  Demo Streams", 11, MUTED, true);
        demoBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        demoBtn.setFocusable(true);
        demoBtn.setClickable(true);
        demoBtn.setBackground(round(PANEL_LIGHT, 6));
        demoBtn.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            demoBtn.setBackground(bg);
            demoBtn.setTextColor(f ? WHITE : MUTED);
        });
        LinearLayout.LayoutParams dbParams = params(-2, -2);
        dbParams.leftMargin = dp(6);
        botBtns.addView(demoBtn, dbParams);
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
        colHeader.addView(text("SOURCE / CATEGORY", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 0.9f));
        colHeader.addView(text("HEALTH", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 0.5f));

        View headerDiv = new View(this);
        headerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(headerDiv, params(-1, 1));

        ListView channelList = new ListView(this);
        freeListRef[0] = channelList;
        channelList.setDivider(new ColorDrawable(DIVIDER));
        channelList.setDividerHeight(1);
        channelList.setItemsCanFocus(false);
        channelList.setSelector(new ColorDrawable(RED_DARK));
        channelList.setDrawSelectorOnTop(false);
        contentPane.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        focusFirst(root);

        playlistExecutor.execute(() -> {
            FreeTvCatalogData data = loadFreeTvCatalog(forceRefresh);
            ArrayList<String[]> allChannels = data.channels;
            java.util.HashMap<String, Set<String>> catMembership = data.catMembership;

            runOnUiThread(() -> {
                if (isFinishing() || contentPane.getParent() == null) return;
                if (allChannels.isEmpty()) {
                    bannerChannel.setText("Could not load Free TV playlists");
                    bannerHealth.setText("Check the TV's internet connection and try Reload iptv-org.");
                    statusText.setText("0 channels • " + data.reachedSources + " sources reached");
                    return;
                }

                synchronized (normalizedChannelVersions) {
                    for (String[] ch : allChannels) {
                        String norm = PlaylistStore.normalizeChannelName(ch[0]);
                        if (norm.isEmpty()) continue;
                        ArrayList<String[]> bucket = normalizedChannelVersions.get(norm);
                        if (bucket == null) {
                            bucket = new ArrayList<>();
                            normalizedChannelVersions.put(norm, bucket);
                        }
                        boolean seen = false;
                        for (String[] ex : bucket) if (ex[1].equals(ch[2])) { seen = true; break; }
                        if (!seen) bucket.add(new String[]{ch[0], ch[2], ch[1]});
                    }
                }

                int favFreeCount = 0;
                for (String[] ch : allChannels) {
                    if (favourites.contains(ch[0])) favFreeCount++;
                }

                final String FAV_CAT = "__FAVOURITES__";
                final String BACK_CAT = "__BACK_COUNTRIES__";
                final String LANG_ALL_CAT = "__LANG_ALL__";
                final String LANG_PREFIX = "__LANG__:";
                final boolean[] hideInactive = {true};
                final boolean[] sortedDescending = {isSortDescending()};
                final ArrayList<String[]> categoryEntries = new ArrayList<>();
                final Runnable[] exitSubmenuRef = {null};
                final java.util.function.Predicate<String> isDrillableCountryCat = cid -> {
                    if (cid == null || cid.isEmpty() || FAV_CAT.equals(cid)) return false;
                    if (cid.startsWith("iptvorg_cat_") || "classic_tv_games".equals(cid)) return false;
                    LinkedHashMap<String, Integer> lm = data.catLangCounts.get(cid);
                    return lm != null && lm.size() > 1;
                };

                String resolvedCat = freeSelectedCategory;
                boolean catExists = FAV_CAT.equals(resolvedCat) || resolvedCat.isEmpty() || data.categories.containsKey(resolvedCat);
                if (!catExists) resolvedCat = "iptvorg_ca";
                String resolvedSubParent = freeSubmenuParent;
                String resolvedLang = freeSelectedLanguage;
                if (resolvedSubParent.isEmpty()
                        || !resolvedSubParent.equals(resolvedCat)
                        || !isDrillableCountryCat.test(resolvedSubParent)) {
                    resolvedSubParent = "";
                    resolvedLang = "";
                } else if (!resolvedLang.isEmpty()) {
                    LinkedHashMap<String, Integer> lm = data.catLangCounts.get(resolvedSubParent);
                    if (lm == null || !lm.containsKey(resolvedLang)) {
                        resolvedLang = "";
                    }
                }
                final String[] selectedCategory = {resolvedCat};
                final String[] selectedLanguage = {resolvedLang};
                final String[] submenuParent = {resolvedSubParent};
                final int[] favCountHolder = {favFreeCount};

                final Runnable rebuildCategoryEntries = () -> {
                    categoryEntries.clear();
                    if (submenuParent[0].isEmpty()) {
                        catHeading.setText("FREE TV / COUNTRIES");
                        freeSubmenuBackHandler = null;
                        categoryEntries.add(new String[]{FAV_CAT, "★  Favourites", String.valueOf(favCountHolder[0]), "0"});
                        categoryEntries.add(new String[]{"", "All Free Channels", String.valueOf(allChannels.size()), "0"});
                        for (java.util.Map.Entry<String, String> ce : data.categories.entrySet()) {
                            int cnt = data.catCounts.getOrDefault(ce.getKey(), 0);
                            boolean drill = isDrillableCountryCat.test(ce.getKey());
                            String badge = (drill ? "›  " : "") + cnt;
                            categoryEntries.add(new String[]{ce.getKey(), ce.getValue(), badge, drill ? "1" : "0"});
                        }
                    } else {
                        String pLabel = data.categories.getOrDefault(submenuParent[0], "Country");
                        catHeading.setText(pLabel.toUpperCase(Locale.ROOT));
                        freeSubmenuBackHandler = () -> {
                            if (exitSubmenuRef[0] != null) exitSubmenuRef[0].run();
                        };
                        categoryEntries.add(new String[]{BACK_CAT, "←  Back to Countries", "", "BACK"});
                        int totalForParent = data.catCounts.getOrDefault(submenuParent[0], 0);
                        categoryEntries.add(new String[]{LANG_ALL_CAT, "All Languages", String.valueOf(totalForParent), "LANG"});
                        LinkedHashMap<String, Integer> lm = data.catLangCounts.get(submenuParent[0]);
                        if (lm != null) {
                            for (java.util.Map.Entry<String, Integer> le : lm.entrySet()) {
                                categoryEntries.add(new String[]{
                                    LANG_PREFIX + le.getKey(),
                                    le.getKey(),
                                    String.valueOf(le.getValue()),
                                    "LANG"
                                });
                            }
                        }
                    }
                };
                rebuildCategoryEntries.run();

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
                            row.setPadding(dp(12), dp(10), dp(10), dp(10));
                            row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(44)));
                            holder = new CategoryRowHolder();
                            holder.title = text("", 13, WHITE, false);
                            holder.title.setSingleLine(true);
                            holder.title.setEllipsize(TextUtils.TruncateAt.END);
                            row.addView(holder.title, new LinearLayout.LayoutParams(0, -2, 1f));
                            holder.count = text("", 10, MUTED, true);
                            holder.count.setPadding(dp(6), dp(2), dp(2), dp(2));
                            row.addView(holder.count, params(-2, -2));
                            row.setTag(holder);
                            convertView = row;
                        } else {
                            holder = (CategoryRowHolder) convertView.getTag();
                        }
                        String[] entry = categoryEntries.get(position);
                        boolean isBackRow = BACK_CAT.equals(entry[0]);
                        boolean active;
                        if (isBackRow) {
                            active = false;
                        } else if (!submenuParent[0].isEmpty()) {
                            active = LANG_ALL_CAT.equals(entry[0])
                                ? selectedLanguage[0].isEmpty()
                                : (LANG_PREFIX + selectedLanguage[0]).equals(entry[0]);
                        } else {
                            active = entry[0].equals(selectedCategory[0]);
                        }
                        convertView.setBackgroundColor(active ? RED_DARK : Color.TRANSPARENT);
                        holder.title.setText(entry[1]);
                        holder.title.setTextColor(active || isBackRow ? WHITE : MUTED);
                        holder.title.setTypeface(Typeface.DEFAULT, active || isBackRow ? Typeface.BOLD : Typeface.NORMAL);
                        holder.count.setText(entry.length > 2 ? entry[2] : "");
                        holder.count.setTextColor(active ? WHITE : MUTED);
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
                            holder.next.setText("Unchecked");
                            holder.next.setTextColor(MUTED);
                        }
                        loadChannelLogo(holder.logo, chName, channel[3], 38);
                        return convertView;
                    }
                };
                channelList.setAdapter(channelAdapter);

                Runnable updateBanner = () -> {
                    int pos = focusedPos[0];
                    currentFreePos[0] = pos;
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
                        bannerHealth.setText("● LIVE — Active • Hold OK, ▶ or ★ Options for My List");
                        bannerHealth.setTextColor(GREEN);
                    } else if (h != null && h < 0) {
                        bannerHealth.setText("✕ OFFLINE — Unreachable • Hold OK, ▶ or ★ Options to re-check");
                        bannerHealth.setTextColor(RED);
                    } else {
                        bannerHealth.setText("Press OK to play • Hold OK, ▶ or ★ Options for My List");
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
                    int uncheckedInCategory = 0;
                    int fvCount = 0;
                    for (String[] channel : allChannels) {
                        if (favourites.contains(channel[0])) fvCount++;
                        boolean matchesCat;
                        if (FAV_CAT.equals(selectedCategory[0])) {
                            matchesCat = favourites.contains(channel[0]);
                        } else if (selectedCategory[0].isEmpty()) {
                            matchesCat = true;
                        } else {
                            Set<String> cids = catMembership.get(channel[2]);
                            matchesCat = (cids != null && cids.contains(selectedCategory[0])) || selectedCategory[0].equals(channel[4]);
                            if (matchesCat && !selectedLanguage[0].isEmpty()) {
                                Set<String> langs = data.channelLanguages.get(channel[2]);
                                if (langs == null || langs.isEmpty()) {
                                    matchesCat = "Other / Unspecified".equals(selectedLanguage[0]);
                                } else {
                                    matchesCat = langs.contains(selectedLanguage[0]);
                                }
                            }
                        }
                        if (!matchesCat) continue;

                        Integer h = streamHealth.get(channel[2]);
                        if (h != null && h < 0) {
                            inactiveInCategory++;
                            if (hideInactive[0]) continue;
                        } else if (h != null && h > 0) {
                            activeInCategory++;
                        } else {
                            uncheckedInCategory++;
                        }
                        filtered.add(channel);
                    }
                    favCountHolder[0] = fvCount;
                    if (!categoryEntries.isEmpty() && FAV_CAT.equals(categoryEntries.get(0)[0])) {
                        categoryEntries.get(0)[2] = String.valueOf(fvCount);
                    }
                    channelAdapter.notifyDataSetChanged();
                    categoryAdapter.notifyDataSetChanged();
                    statusText.setText(filtered.size() + " shown • " + activeInCategory + " live • "
                        + inactiveInCategory + (hideInactive[0] ? " offline hidden" : " offline")
                        + (uncheckedInCategory > 0 ? " • " + allChannels.size() + " total" : "")
                        + (!selectedLanguage[0].isEmpty() ? " • " + selectedLanguage[0] : "")
                        + " • " + (includeFastFreeSources() ? "Open + FAST" : "Public/FTA Only"));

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

                final java.util.concurrent.atomic.AtomicInteger healthGen = new java.util.concurrent.atomic.AtomicInteger(0);
                final Set<String> activeHealthUrls = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

                Runnable runHealthMonitorForCategory = () -> {
                    int myGen = healthGen.incrementAndGet();
                    ArrayList<String> toCheck = new ArrayList<>();
                    int start = Math.max(0, focusedPos[0]);
                    for (int offset = 0; offset < filtered.size() && toCheck.size() < 90; offset++) {
                        int idx = (start + offset) % filtered.size();
                        String url = filtered.get(idx)[2];
                        if (!streamHealth.containsKey(url) && !activeHealthUrls.contains(url)) {
                            toCheck.add(url);
                        }
                    }
                    for (String url : toCheck) {
                        activeHealthUrls.add(url);
                        healthExecutor.execute(() -> {
                            try {
                                if (healthGen.get() != myGen || isFinishing() || contentPane.getParent() == null) return;
                                boolean ok = probeStreamHealth(url);
                                streamHealth.put(url, ok ? 1 : -1);
                                runOnUiThread(scheduleRefresh);
                            } finally {
                                activeHealthUrls.remove(url);
                            }
                        });
                    }
                };

                java.util.function.IntConsumer probeFocusedWindow = centerIdx -> {
                    if (centerIdx < 0 || centerIdx >= filtered.size()) return;
                    int myGen = healthGen.get();
                    int end = Math.min(filtered.size(), centerIdx + 8);
                    for (int i = centerIdx; i < end; i++) {
                        String url = filtered.get(i)[2];
                        if (!streamHealth.containsKey(url) && activeHealthUrls.add(url)) {
                            healthExecutor.execute(() -> {
                                try {
                                    if (healthGen.get() != myGen || isFinishing() || contentPane.getParent() == null) return;
                                    boolean ok = probeStreamHealth(url);
                                    streamHealth.put(url, ok ? 1 : -1);
                                    runOnUiThread(scheduleRefresh);
                                } finally {
                                    activeHealthUrls.remove(url);
                                }
                            });
                        }
                    }
                };

                exitSubmenuRef[0] = () -> {
                    String prevParent = submenuParent[0];
                    submenuParent[0] = "";
                    freeSubmenuParent = "";
                    selectedLanguage[0] = "";
                    freeSelectedLanguage = "";
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putString("free_selected_category", selectedCategory[0])
                        .putString("free_selected_language", "")
                        .putString("free_submenu_parent", "")
                        .apply();
                    rebuildCategoryEntries.run();
                    categoryAdapter.notifyDataSetChanged();
                    int restoreIdx = 0;
                    for (int i = 0; i < categoryEntries.size(); i++) {
                        if (categoryEntries.get(i)[0].equals(prevParent) || categoryEntries.get(i)[0].equals(selectedCategory[0])) {
                            restoreIdx = i;
                            break;
                        }
                    }
                    final int targetCatIdx = restoreIdx;
                    categoryList.post(() -> {
                        if (isFinishing() || categoryPane.getParent() == null) return;
                        categoryList.setSelectionFromTop(targetCatIdx, dp(140));
                        categoryList.requestFocus();
                    });
                    focusedPos[0] = 0;
                    applyFilter.accept(false, false);
                    runHealthMonitorForCategory.run();
                };

                final java.util.function.Consumer<String> enterSubmenu = catId -> {
                    submenuParent[0] = catId;
                    freeSubmenuParent = catId;
                    selectedCategory[0] = catId;
                    freeSelectedCategory = catId;
                    selectedLanguage[0] = "";
                    freeSelectedLanguage = "";
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putString("free_selected_category", catId)
                        .putString("free_selected_language", "")
                        .putString("free_submenu_parent", catId)
                        .apply();
                    rebuildCategoryEntries.run();
                    categoryAdapter.notifyDataSetChanged();
                    final int focusRow = Math.min(1, Math.max(0, categoryEntries.size() - 1));
                    categoryList.post(() -> {
                        if (isFinishing() || categoryPane.getParent() == null) return;
                        categoryList.setSelectionFromTop(focusRow, dp(140));
                        categoryList.requestFocus();
                    });
                    focusedPos[0] = 0;
                    applyFilter.accept(false, false);
                    runHealthMonitorForCategory.run();
                };

                categoryList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        if (!categoryList.hasFocus()) return;
                        if (position < 0 || position >= categoryEntries.size()) return;
                        String rowId = categoryEntries.get(position)[0];
                        if (!submenuParent[0].isEmpty()) {
                            if (BACK_CAT.equals(rowId)) return;
                            String newLang = LANG_ALL_CAT.equals(rowId) ? "" : rowId.substring(LANG_PREFIX.length());
                            if (newLang.equals(selectedLanguage[0])) return;
                            selectedLanguage[0] = newLang;
                            freeSelectedLanguage = newLang;
                            getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                                .putString("free_selected_language", newLang).apply();
                            focusedPos[0] = 0;
                            applyFilter.accept(false, false);
                            runHealthMonitorForCategory.run();
                            return;
                        }
                        if (rowId.equals(selectedCategory[0]) && selectedLanguage[0].isEmpty()) return;
                        selectedCategory[0] = rowId;
                        freeSelectedCategory = rowId;
                        selectedLanguage[0] = "";
                        freeSelectedLanguage = "";
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                            .putString("free_selected_category", rowId)
                            .putString("free_selected_language", "")
                            .putString("free_submenu_parent", "")
                            .apply();
                        focusedPos[0] = 0;
                        applyFilter.accept(false, false);
                        runHealthMonitorForCategory.run();
                    }
                    @Override public void onNothingSelected(AdapterView<?> parent) { }
                });

                categoryList.setOnItemClickListener((parent, view, position, id) -> {
                    if (position < 0 || position >= categoryEntries.size()) return;
                    String[] entry = categoryEntries.get(position);
                    String rowId = entry[0];
                    if (!submenuParent[0].isEmpty()) {
                        if (BACK_CAT.equals(rowId)) {
                            exitSubmenuRef[0].run();
                            return;
                        }
                        String newLang = LANG_ALL_CAT.equals(rowId) ? "" : rowId.substring(LANG_PREFIX.length());
                        selectedLanguage[0] = newLang;
                        freeSelectedLanguage = newLang;
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                            .putString("free_selected_language", newLang).apply();
                        focusedPos[0] = 0;
                        applyFilter.accept(false, true);
                        runHealthMonitorForCategory.run();
                        return;
                    }
                    if (entry.length > 3 && "1".equals(entry[3])) {
                        enterSubmenu.accept(rowId);
                        return;
                    }
                    selectedCategory[0] = rowId;
                    freeSelectedCategory = rowId;
                    selectedLanguage[0] = "";
                    freeSelectedLanguage = "";
                    submenuParent[0] = "";
                    freeSubmenuParent = "";
                    getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
                        .putString("free_selected_category", rowId)
                        .putString("free_selected_language", "")
                        .putString("free_submenu_parent", "")
                        .apply();
                    focusedPos[0] = 0;
                    applyFilter.accept(false, true);
                    runHealthMonitorForCategory.run();
                });

                channelList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        focusedPos[0] = position;
                        updateBanner.run();
                        probeFocusedWindow.accept(position);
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

                final java.util.function.IntConsumer openFreeOptions = position -> {
                    if (position < 0 || position >= filtered.size()) return;
                    String[] ch = filtered.get(position);
                    String chName = ch[0];
                    String chUrl = ch[2];
                    String chLogo = ch.length > 3 ? ch[3] : "";
                    boolean isFav = favourites.contains(chName);
                    Integer h = streamHealth.get(chUrl);
                    int verCount = findOtherChannelVersions(chName, chUrl).size();
                    String[] options = new String[]{
                        isFav ? "☆  Remove from My List" : "★  Add to My List",
                        (h != null && h < 0) ? "▶  Try Playing Anyway" : "▶  Play " + chName,
                        "⇄  Other Versions (" + verCount + ")",
                        "↻  Re-check Stream Health",
                        "⚡  Free Sources: " + (includeFastFreeSources() ? "All Open + FAST" : "Public / FTA Only")
                    };
                    ThemeDialogs.showMenu(MainActivity.this, "▶", chName, options, -1, which -> {
                        if (which == 0) {
                            setChannelFavourite(chName, chUrl, chLogo, "", ch[1], !isFav);
                            applyFilter.accept(false, false);
                            Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                        } else if (which == 1) {
                            freeLastChannelIndex = position;
                            playDemo(chName, chUrl);
                        } else if (which == 2) {
                            showChannelVersionsDialog(chName, chUrl);
                        } else if (which == 3) {
                            streamHealth.remove(chUrl);
                            applyFilter.accept(false, false);
                            healthExecutor.execute(() -> {
                                boolean ok = probeStreamHealth(chUrl);
                                streamHealth.put(chUrl, ok ? 1 : -1);
                                runOnUiThread(scheduleRefresh);
                            });
                        } else if (which == 4) {
                            openFreeStreamsNoticeDialog(false, () -> {
                                freeTvCatalogCache = null;
                                showLiveTv(true);
                            });
                        }
                    }, "CLOSE");
                };
                freeOptionsAction[0] = openFreeOptions;

                attachTvListLongPressAndLeftNav(channelList, () -> {
                    String targetRowId = !submenuParent[0].isEmpty()
                        ? (selectedLanguage[0].isEmpty() ? LANG_ALL_CAT : (LANG_PREFIX + selectedLanguage[0]))
                        : selectedCategory[0];
                    int catIdx = 0;
                    for (int i = 0; i < categoryEntries.size(); i++) {
                        if (categoryEntries.get(i)[0].equals(targetRowId)) {
                            catIdx = i;
                            break;
                        }
                    }
                    categoryList.setSelectionFromTop(catIdx, dp(140));
                    categoryList.requestFocus();
                }, () -> focusedPos[0], true, openFreeOptions);

                categoryList.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !filtered.isEmpty()) {
                        channelList.requestFocus();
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
                    ArrayList<String[]> snapshot = new ArrayList<>(filtered);
                    for (String[] ch : snapshot) streamHealth.remove(ch[2]);
                    applyFilter.accept(false, false);
                    runHealthMonitorForCategory.run();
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

                String initialTargetId = !submenuParent[0].isEmpty()
                    ? (selectedLanguage[0].isEmpty() ? LANG_ALL_CAT : (LANG_PREFIX + selectedLanguage[0]))
                    : selectedCategory[0];
                int initialCatIdx = 0;
                for (int i = 0; i < categoryEntries.size(); i++) {
                    if (categoryEntries.get(i)[0].equals(initialTargetId)) {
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
                runHealthMonitorForCategory.run();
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
            String[] pair = fetchShortEpgPair(providerServer, providerUser, providerPass, streamId);
            if (pair == null) pair = new String[]{"No information", "", ""};
            epgCache.put(streamId, pair);
            final String nowResult = pair[0];
            final String nextResult = pair[1];
            runOnUiThread(() -> {
                if (isFinishing() || !streamId.equals(nowView.getTag())) return;
                nowView.setText(nowResult);
                nextView.setText(nextResult);
            });
        });
    }

    private void showArchiveNoticeDialog() {
        ThemeDialogs.showMessage(this, "🎞", "Free VOD • Archive & YouTube",
            "Canadian IPTV streams Free VOD titles from curated Public Domain & Open-Access collections at Archive.org alongside official free YouTube channels "
                + "(Gabriel Iglesias @fluffyguy, WWE Vault @WWEVault, WCW Official @WCW).\n\n"
                + "• Archive.org: H.264 / MPEG4 (.mp4) streams play natively with OpenSubtitles v3 captions.\n"
                + "• YouTube Official: Plays directly via YouTube’s official IFrame Player inside an in-app WebView.\n"
                + "• Controls: Use D-pad Back to close, Menu for playback bar, or Open in YouTube App anytime.",
            "OK", null);
    }

    private TextView buildYtOverlayControlBtn(String label, boolean accent) {
        TextView btn = text(label, 12, WHITE, true);
        btn.setPadding(dp(12), dp(7), dp(12), dp(7));
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(true);
        btn.setClickable(true);
        GradientDrawable idle = ThemeDialogs.round(this, accent ? RED_DARK : PANEL_LIGHT, 8);
        idle.setStroke(dp(1), accent ? RED : DIVIDER);
        GradientDrawable foc = ThemeDialogs.round(this, RED, 8);
        foc.setStroke(dp(2), WHITE);
        btn.setBackground(idle);
        btn.setOnFocusChangeListener((v, hasFocus) -> {
            btn.setBackground(hasFocus ? foc : idle);
            btn.setScaleX(hasFocus ? 1.04f : 1.0f);
            btn.setScaleY(hasFocus ? 1.04f : 1.0f);
        });
        return btn;
    }

    private void ytEvalJs(String jsCall) {
        if (ytWebView == null) return;
        try {
            ytWebView.evaluateJavascript("try{" + jsCall + ";}catch(e){}", null);
        } catch (Throwable ignored) { }
    }

    private void pauseYouTubeWebViewIfOpen() {
        if (ytWebDialog != null && ytWebDialog.isShowing() && ytWebView != null) {
            ytWasPausedByLifecycle = true;
            ytEvalJs("window.ytPause&&window.ytPause()");
            try { ytWebView.onPause(); } catch (Throwable ignored) { }
        }
    }

    private void resumeYouTubeWebViewIfOpen() {
        if (ytWebDialog != null && ytWebDialog.isShowing() && ytWebView != null) {
            try { ytWebView.onResume(); } catch (Throwable ignored) { }
            ytWasPausedByLifecycle = false;
        }
    }

    private void closeYouTubeWebViewIfOpen() {
        Dialog dlg = ytWebDialog;
        ytWebDialog = null;
        if (dlg != null) {
            try {
                if (dlg.isShowing()) dlg.dismiss();
            } catch (Throwable ignored) { }
        }
        destroyYouTubeWebViewResources();
    }

    private void destroyYouTubeWebViewResources() {
        if (ytCustomViewCallback != null) {
            try { ytCustomViewCallback.onCustomViewHidden(); } catch (Throwable ignored) { }
            ytCustomViewCallback = null;
        }
        ytCustomView = null;
        android.webkit.WebView wv = ytWebView;
        ytWebView = null;
        ytFullscreenSlot = null;
        ytErrorBanner = null;
        ytErrorMsgView = null;
        ytTopBar = null;
        ytFavBtn = null;
        ytWasPausedByLifecycle = false;
        if (wv != null) {
            try { wv.stopLoading(); } catch (Throwable ignored) { }
            try { wv.evaluateJavascript("try{if(window.ytPause)window.ytPause();}catch(e){}", null); } catch (Throwable ignored) { }
            try { wv.onPause(); } catch (Throwable ignored) { }
            try { wv.loadUrl("about:blank"); } catch (Throwable ignored) { }
            try {
                ViewGroup p = (ViewGroup) wv.getParent();
                if (p != null) p.removeView(wv);
            } catch (Throwable ignored) { }
            try { wv.removeAllViews(); } catch (Throwable ignored) { }
            try { wv.destroy(); } catch (Throwable ignored) { }
        }
    }

    private void openYouTubeWebViewPlayer(String title, String rawVideoId, String yearHint, String backSection) {
        String vid = YouTubeVodHelper.extractVideoId(rawVideoId).replaceAll("[^A-Za-z0-9_-]", "");
        if (vid.isEmpty()) {
            Toast.makeText(this, "Invalid YouTube video ID", Toast.LENGTH_SHORT).show();
            return;
        }
        activeBrowseSection = (backSection != null && !backSection.isEmpty()) ? backSection : "FREE VOD";
        lastOpenedFreeTv = false;

        cancelPendingLiveReconnect();
        releaseActivePlayer(false);
        closeYouTubeWebViewIfOpen();

        ytCurrentVideoId = vid;
        ytCurrentTitle = (title == null || title.trim().isEmpty()) ? "YouTube Video" : title.trim();
        ytCurrentYear = yearHint == null ? "" : yearHint.trim();
        String itemId = YouTubeVodHelper.toItemId(vid);

        final TextView[] focusControls = new TextView[6];
        Dialog dlg = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                int code = event.getKeyCode();
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        if (ytCustomView != null && ytCustomViewCallback != null) {
                            try { ytCustomViewCallback.onCustomViewHidden(); } catch (Throwable ignored) { }
                        } else {
                            closeYouTubeWebViewIfOpen();
                        }
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    if (event.getAction() == KeyEvent.ACTION_UP) ytEvalJs("window.ytTogglePlay&&window.ytTogglePlay()");
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY) {
                    if (event.getAction() == KeyEvent.ACTION_UP) ytEvalJs("window.ytPlay&&window.ytPlay()");
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                    if (event.getAction() == KeyEvent.ACTION_UP) ytEvalJs("window.ytPause&&window.ytPause()");
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                    if (event.getAction() == KeyEvent.ACTION_UP) ytEvalJs("window.ytSeekBy&&window.ytSeekBy(-10)");
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                    if (event.getAction() == KeyEvent.ACTION_UP) ytEvalJs("window.ytSeekBy&&window.ytSeekBy(10)");
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MENU) {
                    if (event.getAction() == KeyEvent.ACTION_UP && focusControls[1] != null) {
                        focusControls[1].requestFocus();
                    }
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        ytWebDialog = dlg;
        if (dlg.getWindow() != null) {
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout playerCol = new LinearLayout(this);
        playerCol.setOrientation(LinearLayout.VERTICAL);
        playerCol.setBackgroundColor(Color.BLACK);
        root.addView(playerCol, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.rgb(16, 19, 25));
        topBar.setPadding(dp(14), dp(8), dp(14), dp(8));
        ytTopBar = topBar;
        playerCol.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        TextView backBtn = buildYtOverlayControlBtn("← Back", false);
        backBtn.setOnClickListener(v -> closeYouTubeWebViewIfOpen());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-2, -2);
        backLp.rightMargin = dp(10);
        topBar.addView(backBtn, backLp);
        focusControls[0] = backBtn;

        TextView titleTv = text(ytCurrentTitle
            + (ytCurrentYear.isEmpty() ? "" : " (" + ytCurrentYear + ")")
            + " • YouTube Official", 14, WHITE, true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.rightMargin = dp(10);
        topBar.addView(titleTv, titleLp);

        TextView playBtn = buildYtOverlayControlBtn("▶/⏸ Play", true);
        playBtn.setOnClickListener(v -> ytEvalJs("window.ytTogglePlay&&window.ytTogglePlay()"));
        LinearLayout.LayoutParams ctrlLp = new LinearLayout.LayoutParams(-2, -2);
        ctrlLp.rightMargin = dp(6);
        topBar.addView(playBtn, ctrlLp);
        focusControls[1] = playBtn;

        TextView rwBtn = buildYtOverlayControlBtn("⏪ -10s", false);
        rwBtn.setOnClickListener(v -> ytEvalJs("window.ytSeekBy&&window.ytSeekBy(-10)"));
        LinearLayout.LayoutParams rwLp = new LinearLayout.LayoutParams(-2, -2);
        rwLp.rightMargin = dp(6);
        topBar.addView(rwBtn, rwLp);
        focusControls[2] = rwBtn;

        TextView ffBtn = buildYtOverlayControlBtn("⏩ +10s", false);
        ffBtn.setOnClickListener(v -> ytEvalJs("window.ytSeekBy&&window.ytSeekBy(10)"));
        LinearLayout.LayoutParams ffLp = new LinearLayout.LayoutParams(-2, -2);
        ffLp.rightMargin = dp(6);
        topBar.addView(ffBtn, ffLp);
        focusControls[3] = ffBtn;

        boolean initFav = favourites.contains(ytCurrentTitle);
        TextView favBtn = buildYtOverlayControlBtn(initFav ? "★ Saved" : "☆ My List", false);
        ytFavBtn = favBtn;
        favBtn.setOnClickListener(v -> {
            boolean nowFav = !favourites.contains(ytCurrentTitle);
            setChannelFavourite(ytCurrentTitle, itemId, YouTubeVodHelper.posterUrlForVideoId(vid),
                ytCurrentYear, "Free VOD • YouTube", nowFav);
            favBtn.setText(nowFav ? "★ Saved" : "☆ My List");
            Toast.makeText(this, nowFav ? "Added to My List ★" : "Removed from My List", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(-2, -2);
        favLp.rightMargin = dp(6);
        topBar.addView(favBtn, favLp);
        focusControls[4] = favBtn;

        TextView openExtBtn = buildYtOverlayControlBtn("↗ YouTube App", false);
        openExtBtn.setOnClickListener(v -> {
            try {
                Intent ext = new Intent(Intent.ACTION_VIEW, Uri.parse(YouTubeVodHelper.watchUrlForVideoId(vid)));
                closeYouTubeWebViewIfOpen();
                startActivity(ext);
            } catch (Exception e) {
                Toast.makeText(this, "Could not open YouTube app", Toast.LENGTH_SHORT).show();
            }
        });
        topBar.addView(openExtBtn, new LinearLayout.LayoutParams(-2, -2));
        focusControls[5] = openExtBtn;

        View topDiv = new View(this);
        topDiv.setBackgroundColor(DIVIDER);
        playerCol.addView(topDiv, new LinearLayout.LayoutParams(-1, 1));

        FrameLayout webWrap = new FrameLayout(this);
        webWrap.setBackgroundColor(Color.BLACK);
        playerCol.addView(webWrap, new LinearLayout.LayoutParams(-1, 0, 1f));

        android.webkit.WebView wv = new android.webkit.WebView(this);
        ytWebView = wv;
        wv.setId(View.generateViewId());
        wv.setBackgroundColor(Color.BLACK);
        wv.setFocusable(true);
        wv.setFocusableInTouchMode(true);
        android.webkit.WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setSupportZoom(false);
        ws.setBuiltInZoomControls(false);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            ws.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            cm.setAcceptCookie(true);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                cm.setAcceptThirdPartyCookies(wv, true);
            }
        } catch (Throwable ignored) { }

        LinearLayout errBanner = new LinearLayout(this);
        errBanner.setOrientation(LinearLayout.VERTICAL);
        errBanner.setGravity(Gravity.CENTER);
        errBanner.setPadding(dp(24), dp(20), dp(24), dp(20));
        GradientDrawable errBg = ThemeDialogs.round(this, PANEL, 12);
        errBg.setStroke(dp(2), RED);
        errBanner.setBackground(errBg);
        errBanner.setVisibility(View.GONE);
        ytErrorBanner = errBanner;

        TextView errTitle = text("YouTube Embed Unavailable", 16, WHITE, true);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(-2, -2);
        etLp.bottomMargin = dp(6);
        errBanner.addView(errTitle, etLp);
        TextView errMsg = text("", 13, MUTED, false);
        errMsg.setGravity(Gravity.CENTER);
        ytErrorMsgView = errMsg;
        LinearLayout.LayoutParams emLp = new LinearLayout.LayoutParams(-2, -2);
        emLp.bottomMargin = dp(14);
        errBanner.addView(errMsg, emLp);

        LinearLayout errBtns = new LinearLayout(this);
        errBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView errOpenYt = buildYtOverlayControlBtn("↗ Open in YouTube App", true);
        errOpenYt.setOnClickListener(v -> openExtBtn.performClick());
        LinearLayout.LayoutParams eoLp = new LinearLayout.LayoutParams(-2, -2);
        eoLp.rightMargin = dp(10);
        errBtns.addView(errOpenYt, eoLp);
        TextView errRetry = buildYtOverlayControlBtn("↺ Reload", false);
        errRetry.setOnClickListener(v -> {
            errBanner.setVisibility(View.GONE);
            wv.loadDataWithBaseURL(YouTubeVodHelper.EMBED_BASE_ORIGIN,
                YouTubeVodHelper.buildEmbedPlayerHtml(vid), "text/html", "utf-8", null);
        });
        LinearLayout.LayoutParams erLp = new LinearLayout.LayoutParams(-2, -2);
        erLp.rightMargin = dp(10);
        errBtns.addView(errRetry, erLp);
        TextView errClose = buildYtOverlayControlBtn("✕ Close", false);
        errClose.setOnClickListener(v -> closeYouTubeWebViewIfOpen());
        errBtns.addView(errClose);
        errBanner.addView(errBtns);

        class YtBridge {
            @android.webkit.JavascriptInterface public void onYtReady() {
                runOnUiThread(() -> {
                    if (ytErrorBanner != null) ytErrorBanner.setVisibility(View.GONE);
                });
            }
            @android.webkit.JavascriptInterface public void onYtState(int state) { }
            @android.webkit.JavascriptInterface public void onYtError(int errCode) {
                runOnUiThread(() -> {
                    if (ytErrorBanner == null || ytErrorMsgView == null) return;
                    ytErrorMsgView.setText("YouTube player reported Error " + errCode
                        + ". You can reload or open this official video in the YouTube app.");
                    ytErrorBanner.setVisibility(View.VISIBLE);
                    errOpenYt.requestFocus();
                });
            }
        }
        wv.addJavascriptInterface(new YtBridge(), "AndroidYt");
        wv.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView view, android.webkit.WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                if (uri == null) return false;
                String s = uri.toString().toLowerCase(Locale.ROOT);
                if (s.contains("/embed/") || s.contains("canadianiptv.app") || s.contains("accounts.google.")) {
                    return false;
                }
                if (s.startsWith("http://") || s.startsWith("https://")) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                        return true;
                    } catch (Throwable ignored) { }
                }
                return false;
            }
        });

        FrameLayout fullSlot = new FrameLayout(this);
        fullSlot.setBackgroundColor(Color.BLACK);
        fullSlot.setVisibility(View.GONE);
        ytFullscreenSlot = fullSlot;

        wv.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (ytCustomView != null) {
                    onHideCustomView();
                    return;
                }
                ytCustomView = view;
                ytCustomViewCallback = callback;
                fullSlot.removeAllViews();
                fullSlot.addView(view, new FrameLayout.LayoutParams(-1, -1));
                fullSlot.setVisibility(View.VISIBLE);
                playerCol.setVisibility(View.GONE);
            }
            @Override public void onHideCustomView() {
                if (ytCustomView == null) return;
                fullSlot.removeAllViews();
                fullSlot.setVisibility(View.GONE);
                playerCol.setVisibility(View.VISIBLE);
                if (ytCustomViewCallback != null) {
                    try { ytCustomViewCallback.onCustomViewHidden(); } catch (Throwable ignored) { }
                    ytCustomViewCallback = null;
                }
                ytCustomView = null;
            }
        });

        webWrap.addView(wv, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams errLp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        errLp.leftMargin = dp(24);
        errLp.rightMargin = dp(24);
        webWrap.addView(errBanner, errLp);
        root.addView(fullSlot, new FrameLayout.LayoutParams(-1, -1));

        for (TextView b : focusControls) {
            if (b != null) b.setNextFocusDownId(wv.getId());
        }

        dlg.setContentView(root);
        dlg.setOnDismissListener(d -> destroyYouTubeWebViewResources());
        dlg.show();
        playBtn.requestFocus();
        wv.loadDataWithBaseURL(YouTubeVodHelper.EMBED_BASE_ORIGIN,
            YouTubeVodHelper.buildEmbedPlayerHtml(vid), "text/html", "utf-8", null);
    }

    private void openArchiveItemAndPlay(String title, String rawId, String yearHint, String backSection) {
        if (YouTubeVodHelper.isYouTubeItem(rawId)) {
            openYouTubeWebViewPlayer(title, YouTubeVodHelper.extractVideoId(rawId), yearHint, backSection);
            return;
        }
        String cleanId = (rawId == null ? "" : rawId).replaceFirst("(?i)^archive_item:", "").trim();
        if (cleanId.isEmpty()) {
            Toast.makeText(this, "Missing Archive.org item ID", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Resolving playable MP4 from Archive.org…", Toast.LENGTH_SHORT).show();
        playlistExecutor.execute(() -> {
            try {
                ArchiveVodHelper.ItemMetadata meta = ArchiveVodHelper.fetchItemMetadata(cleanId);
                String resolvedTitle = (meta.title != null && !meta.title.isEmpty()) ? meta.title : title;
                String resolvedYear = (meta.year != null && !meta.year.isEmpty()) ? meta.year : (yearHint == null ? "" : yearHint);
                for (ArchiveVodHelper.PlayableFile pf : meta.files) {
                    if (!resolvedYear.isEmpty()) {
                        vodYearHintByUrl.put(pf.url, resolvedYear);
                    }
                }
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    activeBrowseSection = (backSection != null && !backSection.isEmpty()) ? backSection : "FREE VOD";
                    lastOpenedFreeTv = false;
                    if (meta.files.isEmpty()) {
                        ThemeDialogs.showMessage(this, "🎞", resolvedTitle,
                            "No compatible H.264 / MPEG4 (.mp4) video files were found in this Archive.org item.",
                            "OK", null);
                        return;
                    }
                    if (meta.files.size() == 1) {
                        ArchiveVodHelper.PlayableFile only = meta.files.get(0);
                        currentSeriesEpisodes.clear();
                        currentSeriesEpisodeIndex = -1;
                        playMediaWithResumeCheck(resolvedTitle, only.url,
                            only.durationSec > 0 ? only.durationSec * 1000L : 0L, false);
                        return;
                    }
                    android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
                    String[] labels = new String[meta.files.size()];
                    for (int i = 0; i < meta.files.size(); i++) {
                        ArchiveVodHelper.PlayableFile pf = meta.files.get(i);
                        String extra = ArchiveVodHelper.formatFileMeta(pf);
                        PlaylistStore.VodProgress vp = PlaylistStore.getVodProgress(prefs, pf.url);
                        String tag = "";
                        if (vp != null && vp.watched) tag = " [✓ Watched]";
                        else if (vp != null && vp.hasResumePoint()) tag = " [▶ " + PlaylistStore.formatDurationMs(vp.positionMs) + "]";
                        labels[i] = (i + 1) + ". " + pf.label + tag + (extra.isEmpty() ? "" : " • " + extra);
                    }
                    ThemeDialogs.showMenu(this, "🎞", resolvedTitle + " (" + meta.files.size() + " files)", labels, -1, idx -> {
                        if (idx < 0 || idx >= meta.files.size()) return;
                        ArchiveVodHelper.PlayableFile chosen = meta.files.get(idx);
                        currentSeriesEpisodes.clear();
                        for (int q = 0; q < meta.files.size(); q++) {
                            ArchiveVodHelper.PlayableFile f = meta.files.get(q);
                            long dMs = f.durationSec > 0 ? f.durationSec * 1000L : 0L;
                            currentSeriesEpisodes.add(new String[]{
                                f.label, extraOrYear(resolvedYear), f.url, meta.posterUrl,
                                resolvedTitle + " • " + f.label, String.valueOf(dMs)
                            });
                        }
                        currentSeriesEpisodeIndex = idx;
                        playMediaWithResumeCheck(resolvedTitle + " • " + chosen.label, chosen.url,
                            chosen.durationSec > 0 ? chosen.durationSec * 1000L : 0L, true);
                    }, "CANCEL");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    ThemeDialogs.showMessage(this, "🎞", title,
                        e.getMessage() != null ? e.getMessage() : "Could not load Archive.org item metadata.",
                        "OK", null);
                });
            }
        });
    }

    private static String extraOrYear(String year) {
        return (year != null && !year.isEmpty()) ? (year + " • Internet Archive") : "Internet Archive";
    }

    private void showArchiveItemOptions(ArchiveVodHelper.ArchiveItem item, Runnable onFavChanged) {
        boolean isFav = favourites.contains(item.title);
        boolean isYt = YouTubeVodHelper.isYouTubeItem(item.identifier);
        String[] opts = {
            isYt ? "▶  Watch in YouTube WebView" : "▶  Play / Select Video Files",
            isFav ? "☆  Remove from My List" : "★  Add to My List",
            isYt ? "ⓘ  Channel & Video Details" : "ⓘ  Synopsis & Archive Details"
        };
        ThemeDialogs.showMenu(this, isYt ? "▶" : "🎞", item.title + (item.year.isEmpty() ? "" : " (" + item.year + ")"), opts, -1, idx -> {
            if (idx == 0) {
                openArchiveItemAndPlay(item.title, item.identifier, item.year, "FREE VOD");
            } else if (idx == 1) {
                String favUrl = isYt ? YouTubeVodHelper.toItemId(item.identifier) : ("archive_item:" + item.identifier);
                String favSrc = isYt ? "Free VOD • YouTube" : "Free VOD";
                setChannelFavourite(item.title, favUrl, item.posterUrl, item.year, favSrc, !isFav);
                Toast.makeText(this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                if (onFavChanged != null) onFavChanged.run();
            } else if (idx == 2) {
                StringBuilder sb = new StringBuilder();
                if (!item.year.isEmpty()) sb.append("Year: ").append(item.year).append("\n");
                if (!item.collectionLabel.isEmpty()) sb.append("Collection: ").append(item.collectionLabel).append("\n");
                if (!item.creator.isEmpty()) sb.append("Creator: ").append(item.creator).append("\n");
                if (item.downloads > 0L) sb.append("Downloads: ").append(item.downloads).append("\n");
                if (item.avgRating > 0.05) sb.append("Rating: ★ ").append(String.format(Locale.US, "%.1f", item.avgRating)).append("\n");
                if (isYt) {
                    String vid = YouTubeVodHelper.extractVideoId(item.identifier);
                    sb.append("YouTube ID: ").append(vid).append("\n");
                    sb.append("Playback: Official YouTube IFrame WebView\n\n");
                    sb.append(item.description.isEmpty() ? "Official free upload hosted on YouTube." : item.description);
                } else {
                    sb.append("Item ID: ").append(item.identifier).append("\n\n");
                    sb.append(item.description.isEmpty() ? "Public domain / open-access media hosted by Archive.org." : item.description);
                }
                ThemeDialogs.showMessage(this, "ⓘ", item.title, sb.toString(), "OK", null);
            }
        }, "CLOSE");
    }

    private void showFreeVod() {
        activeBrowseSection = "FREE VOD";
        lastOpenedFreeTv = false;
        LinearLayout root = createRoot("FREE VOD");

        // Column 2: Curated Collections Pane
        LinearLayout categoryPane = new LinearLayout(this);
        categoryPane.setOrientation(LinearLayout.VERTICAL);
        categoryPane.setBackgroundColor(GROUP_BG);
        root.addView(categoryPane, new LinearLayout.LayoutParams(dp(230), -1));

        LinearLayout categoryHeader = new LinearLayout(this);
        categoryHeader.setOrientation(LinearLayout.HORIZONTAL);
        categoryHeader.setGravity(Gravity.CENTER_VERTICAL);
        categoryHeader.setPadding(dp(14), dp(12), dp(10), dp(10));
        categoryPane.addView(categoryHeader, params(-1, -2));

        TextView catHeading = text("FREE VOD", 11, MUTED, true);
        catHeading.setLetterSpacing(0.08f);
        categoryHeader.addView(catHeading, new LinearLayout.LayoutParams(0, -2, 1f));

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

        // Column 3: Header Banner, Search/Sort Bar, Item List
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        LinearLayout infoBanner = new LinearLayout(this);
        infoBanner.setOrientation(LinearLayout.HORIZONTAL);
        infoBanner.setGravity(Gravity.CENTER_VERTICAL);
        infoBanner.setBackgroundColor(PANEL);
        infoBanner.setPadding(dp(16), dp(10), dp(16), dp(10));
        contentPane.addView(infoBanner, params(-1, -2));

        LinearLayout bannerCenter = new LinearLayout(this);
        bannerCenter.setOrientation(LinearLayout.VERTICAL);
        infoBanner.addView(bannerCenter, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerCenter.addView(titleRow, params(-1, -2));

        TextView bannerTitle = text("Free VOD • Public Domain Classics", 18, WHITE, true);
        bannerTitle.setSingleLine(true);
        bannerTitle.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(bannerTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView bannerTag = text("ARCHIVE.ORG", 10, RED, true);
        bannerTag.setPadding(dp(8), dp(2), dp(8), dp(2));
        titleRow.addView(bannerTag, params(-2, -2));

        TextView statusText = text("Loading Archive.org catalogue…", 12, MUTED, false);
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stP = params(-1, -2);
        stP.topMargin = dp(4);
        bannerCenter.addView(statusText, stP);

        LinearLayout topBtns = new LinearLayout(this);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        topBtns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tbP = params(-2, -2);
        tbP.leftMargin = dp(12);
        infoBanner.addView(topBtns, tbP);

        java.util.function.Function<String, TextView> makeCtrlBtn = lbl -> {
            TextView b = text(lbl, 11, WHITE, true);
            b.setPadding(dp(10), dp(6), dp(10), dp(6));
            b.setFocusable(true);
            b.setClickable(true);
            b.setBackground(round(PANEL_LIGHT, 6));
            b.setOnFocusChangeListener((v, f) -> {
                GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
                if (f) bg.setStroke(dp(1), WHITE);
                b.setBackground(bg);
            });
            LinearLayout.LayoutParams lp = params(-2, -2);
            lp.leftMargin = dp(6);
            topBtns.addView(b, lp);
            return b;
        };

        TextView sortBtn = makeCtrlBtn.apply("↕ " + ArchiveVodHelper.sortLabel(freeVodSort, true));
        TextView infoBtn = makeCtrlBtn.apply("ⓘ Info");
        TextView refreshBtn = makeCtrlBtn.apply("↻ Refresh");

        // Search & Quick Sort Bar
        LinearLayout toolsBar = new LinearLayout(this);
        toolsBar.setOrientation(LinearLayout.HORIZONTAL);
        toolsBar.setGravity(Gravity.CENTER_VERTICAL);
        toolsBar.setBackgroundColor(GROUP_BG);
        toolsBar.setPadding(dp(16), dp(8), dp(16), dp(8));
        contentPane.addView(toolsBar, params(-1, -2));

        EditText searchEt = inputField("Search Archive.org titles (e.g. Chaplin, Lucy, Hillbillies, Wrestling)…");
        searchEt.setText(freeVodQuery);
        toolsBar.addView(searchEt, new LinearLayout.LayoutParams(0, dp(38), 1f));

        TextView findBtn = ThemeDialogs.pill(this, "🔍 Find", RED_DARK, RED);
        findBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams fp = params(-2, 38);
        fp.leftMargin = dp(8);
        toolsBar.addView(findBtn, fp);

        TextView clearBtn = ThemeDialogs.pill(this, "✕ Clear", PANEL_LIGHT, DIVIDER);
        clearBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams cp = params(-2, 38);
        cp.leftMargin = dp(6);
        toolsBar.addView(clearBtn, cp);

        View toolsDiv = new View(this);
        toolsDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(toolsDiv, params(-1, 1));

        ListView itemList = new ListView(this);
        itemList.setDivider(new ColorDrawable(DIVIDER));
        itemList.setDividerHeight(1);
        itemList.setItemsCanFocus(false);
        itemList.setSelector(new ColorDrawable(RED_DARK));
        itemList.setDrawSelectorOnTop(false);
        contentPane.addView(itemList, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);

        // Prepare collection sidebar data
        final ArrayList<String[]> catRows = new ArrayList<>(); // [id, title, count]
        final Runnable rebuildCats = () -> {
            catRows.clear();
            int savedCount = 0;
            android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
            for (String fn : favourites) {
                if (ArchiveVodHelper.isArchiveFavourite(prefs.getString("url_" + fn, ""), prefs.getString("fav_src_" + fn, ""))) {
                    savedCount++;
                }
            }
            catRows.add(new String[]{"__FAV__", "★  My List", String.valueOf(savedCount)});
            for (String[] spec : ArchiveVodHelper.COLLECTIONS) {
                catRows.add(new String[]{
                    spec[0], spec[1],
                    (spec[0].equals(freeVodCol) && freeVodTotalFound > 0) ? String.valueOf(freeVodTotalFound) : ""
                });
            }
        };
        rebuildCats.run();

        final BaseAdapter catAdapter = new BaseAdapter() {
            @Override public int getCount() { return catRows.size(); }
            @Override public Object getItem(int pos) { return catRows.get(pos); }
            @Override public long getItemId(int pos) { return pos; }
            @Override public View getView(int pos, View convertView, ViewGroup parent) {
                CategoryRowHolder h;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(14), dp(10), dp(10), dp(10));
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(44)));
                    h = new CategoryRowHolder();
                    h.title = text("", 12, MUTED, false);
                    h.title.setSingleLine(true);
                    h.title.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(h.title, new LinearLayout.LayoutParams(0, -2, 1f));
                    h.count = text("", 11, MUTED, false);
                    row.addView(h.count, params(-2, -2));
                    row.setTag(h);
                    convertView = row;
                } else {
                    h = (CategoryRowHolder) convertView.getTag();
                }
                String[] r = catRows.get(pos);
                boolean act = r[0].equals(freeVodCol);
                convertView.setBackgroundColor(act ? RED_DARK : Color.TRANSPARENT);
                h.title.setText(r[1]);
                h.title.setTextColor(act ? WHITE : MUTED);
                h.title.setTypeface(Typeface.DEFAULT, act ? Typeface.BOLD : Typeface.NORMAL);
                h.count.setText(r[2]);
                h.count.setTextColor(act ? WHITE : MUTED);
                return convertView;
            }
        };
        categoryList.setAdapter(catAdapter);

        // Item List Adapter (+1 final Load More row when more pages exist)
        final BaseAdapter itemsAdapter = new BaseAdapter() {
            private boolean hasMore() {
                return !"__FAV__".equals(freeVodCol) && freeVodItems.size() < freeVodTotalFound;
            }
            @Override public int getCount() { return freeVodItems.size() + (hasMore() ? 1 : 0); }
            @Override public Object getItem(int pos) { return pos < freeVodItems.size() ? freeVodItems.get(pos) : null; }
            @Override public long getItemId(int pos) { return pos; }
            @Override public View getView(int pos, View convertView, ViewGroup parent) {
                EpgChannelRowHolder h;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(14), dp(8), dp(14), dp(8));
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(64)));
                    h = new EpgChannelRowHolder();
                    h.logo = text("", 12, WHITE, true);
                    h.logo.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams lp = params(44, 48);
                    lp.rightMargin = dp(12);
                    row.addView(h.logo, lp);

                    LinearLayout txtCol = new LinearLayout(MainActivity.this);
                    txtCol.setOrientation(LinearLayout.VERTICAL);
                    row.addView(txtCol, new LinearLayout.LayoutParams(0, -2, 1f));
                    h.name = text("", 14, WHITE, true);
                    h.name.setSingleLine(true);
                    h.name.setEllipsize(TextUtils.TruncateAt.END);
                    txtCol.addView(h.name, params(-1, -2));

                    h.now = text("", 12, MUTED, false);
                    h.now.setSingleLine(true);
                    h.now.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams np = params(-1, -2);
                    np.topMargin = dp(2);
                    txtCol.addView(h.now, np);

                    h.next = text("▶ WATCH", 11, RED, true);
                    h.next.setPadding(dp(10), dp(4), dp(10), dp(4));
                    h.next.setBackground(round(PANEL_LIGHT, 6));
                    LinearLayout.LayoutParams bp = params(-2, -2);
                    bp.leftMargin = dp(10);
                    row.addView(h.next, bp);
                    row.setTag(h);
                    convertView = row;
                } else {
                    h = (EpgChannelRowHolder) convertView.getTag();
                }

                if (pos >= freeVodItems.size()) {
                    h.logo.setBackground(round(RED_DARK, 6));
                    h.logo.setText("⬇");
                    h.name.setText("Load More Free VOD Titles");
                    h.now.setText("Showing " + freeVodItems.size() + " of " + freeVodTotalFound + " Internet Archive items");
                    h.next.setText("+60 MORE");
                    return convertView;
                }
                ArchiveVodHelper.ArchiveItem it = freeVodItems.get(pos);
                boolean isFav = favourites.contains(it.title);
                loadChannelLogo(h.logo, it.title, it.posterUrl, 44);
                String yrPart = (!it.year.isEmpty() && !it.title.contains(it.year)) ? (" (" + it.year + ")") : "";
                h.name.setText(it.title + yrPart + (isFav ? "  ★" : ""));

                StringBuilder sub = new StringBuilder();
                if (!it.year.isEmpty()) sub.append(it.year);
                if (!it.collectionLabel.isEmpty()) {
                    if (sub.length() > 0) sub.append(" • ");
                    sub.append(it.collectionLabel);
                }
                if (it.avgRating > 0.1) {
                    if (sub.length() > 0) sub.append(" • ");
                    sub.append("★ ").append(String.format(Locale.US, "%.1f", it.avgRating));
                }
                String plays = ArchiveVodHelper.formatPlays(it.downloads);
                if (!plays.isEmpty()) {
                    if (sub.length() > 0) sub.append(" • ");
                    sub.append(plays);
                }
                if (!it.description.isEmpty()) {
                    if (sub.length() > 0) sub.append(" — ");
                    sub.append(it.description.length() > 80 ? it.description.substring(0, 77) + "…" : it.description);
                }
                h.now.setText(sub.toString());
                h.next.setText("▶ WATCH");
                return convertView;
            }
        };
        itemList.setAdapter(itemsAdapter);

        final int[] reqSeq = {0};
        final int[] focusedItemPos = {0};
        final java.util.function.BiConsumer<Boolean, Boolean> loadArchive = (append, forceNet) -> {
            int seq = ++reqSeq[0];
            rebuildCats.run();
            catAdapter.notifyDataSetChanged();
            if ("__FAV__".equals(freeVodCol)) {
                android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
                String qLow = freeVodQuery.trim().toLowerCase(Locale.ROOT);
                freeVodItems.clear();
                for (String name : favourites) {
                    String u = prefs.getString("url_" + name, "");
                    String src = prefs.getString("fav_src_" + name, "");
                    if (!ArchiveVodHelper.isArchiveFavourite(u, src)) continue;
                    boolean isYt = YouTubeVodHelper.isYouTubeItem(u);
                    String id = isYt
                        ? YouTubeVodHelper.toItemId(u)
                        : u.replaceFirst("(?i)^archive_item:", "").trim();
                    if (!qLow.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(qLow)
                            && !id.toLowerCase(Locale.ROOT).contains(qLow)) continue;
                    String yr = prefs.getString("fav_id_" + name, "");
                    freeVodItems.add(new ArchiveVodHelper.ArchiveItem(id, name, yr,
                        isYt ? "Saved official YouTube channel video in My List" : "Saved in My List from Internet Archive",
                        "", 0L, 0.0, isYt ? "YouTube Official • Saved" : "Saved Free VOD"));
                }
                freeVodTotalFound = freeVodItems.size();
                itemsAdapter.notifyDataSetChanged();
                bannerTitle.setText("★ My List (Free VOD)");
                statusText.setText(freeVodItems.isEmpty()
                    ? "No Free VOD titles saved yet. Hold OK or press ▸ on any title to save it."
                    : freeVodItems.size() + " saved Free VOD titles");
                return;
            }

            boolean isYtCol = YouTubeVodHelper.isYouTubeCollection(freeVodCol);
            bannerTitle.setText(ArchiveVodHelper.collectionTitle(freeVodCol));
            statusText.setText(isYtCol
                ? (append ? "Loading more YouTube videos…" : "Loading official YouTube channels & playlists…")
                : (append ? "Loading more titles from Archive.org…" : "Fetching Archive.org catalogue (" + ArchiveVodHelper.sortLabel(freeVodSort, false) + ")…"));
            int offset = append ? freeVodItems.size() : 0;
            playlistExecutor.execute(() -> {
                try {
                    ArchiveVodHelper.SearchResult res = ArchiveVodHelper.search(
                        MainActivity.this, freeVodCol, freeVodSort, freeVodQuery, offset, 60, forceNet);
                    runOnUiThread(() -> {
                        if (isFinishing() || contentPane.getParent() == null || seq != reqSeq[0]) return;
                        if (!append) freeVodItems.clear();
                        java.util.HashSet<String> seen = new java.util.HashSet<>();
                        for (ArchiveVodHelper.ArchiveItem cur : freeVodItems) seen.add(cur.identifier);
                        for (ArchiveVodHelper.ArchiveItem it : res.items) {
                            if (seen.add(it.identifier)) freeVodItems.add(it);
                        }
                        freeVodTotalFound = res.numFound;
                        rebuildCats.run();
                        catAdapter.notifyDataSetChanged();
                        itemsAdapter.notifyDataSetChanged();
                        if (freeVodItems.isEmpty()) {
                            statusText.setText(isYtCol ? "No matching YouTube videos found." : "No matching Internet Archive items found.");
                        } else {
                            statusText.setText("Showing " + freeVodItems.size()
                                + (freeVodTotalFound > freeVodItems.size() ? " of " + freeVodTotalFound : "")
                                + " • " + (isYtCol ? "YouTube Official" : ArchiveVodHelper.sortLabel(freeVodSort, false))
                                + (freeVodQuery.isEmpty() ? "" : " • Query: \"" + freeVodQuery + "\""));
                        }
                        if (!append && !freeVodItems.isEmpty()) {
                            itemList.setSelection(0);
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (isFinishing() || contentPane.getParent() == null || seq != reqSeq[0]) return;
                        statusText.setText((isYtCol ? "YouTube feed error: " : "Archive.org error: ")
                            + (e.getMessage() != null ? e.getMessage() : "network unavailable"));
                    });
                }
            });
        };

        categoryList.setOnItemClickListener((p, v, pos, id) -> {
            if (pos < 0 || pos >= catRows.size()) return;
            freeVodCol = catRows.get(pos)[0];
            loadArchive.accept(false, false);
            itemList.post(() -> { if (!freeVodItems.isEmpty()) itemList.requestFocus(); });
        });
        attachTvListLongPressAndLeftNav(categoryList, () -> navigationRail.requestFocus(), null);

        itemList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                focusedItemPos[0] = pos;
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        itemList.setOnItemClickListener((p, v, pos, id) -> {
            if (pos < 0) return;
            if (pos >= freeVodItems.size()) {
                loadArchive.accept(true, false);
                return;
            }
            ArchiveVodHelper.ArchiveItem it = freeVodItems.get(pos);
            openArchiveItemAndPlay(it.title, it.identifier, it.year, "FREE VOD");
        });
        attachTvListLongPressAndLeftNav(itemList, () -> categoryList.requestFocus(), () -> focusedItemPos[0], true, pos -> {
            if (pos < 0 || pos >= freeVodItems.size()) return;
            ArchiveVodHelper.ArchiveItem it = freeVodItems.get(pos);
            showArchiveItemOptions(it, () -> {
                if ("__FAV__".equals(freeVodCol)) loadArchive.accept(false, false);
                else {
                    rebuildCats.run();
                    catAdapter.notifyDataSetChanged();
                    itemsAdapter.notifyDataSetChanged();
                }
            });
        });

        Runnable submitSearch = () -> {
            freeVodQuery = searchEt.getText().toString().trim();
            loadArchive.accept(false, false);
        };
        findBtn.setOnClickListener(v -> submitSearch.run());
        clearBtn.setOnClickListener(v -> {
            searchEt.setText("");
            freeVodQuery = "";
            loadArchive.accept(false, false);
        });
        searchEt.setOnEditorActionListener((v, actId, ev) -> {
            if (actId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || actId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                submitSearch.run();
                return true;
            }
            return false;
        });

        sortBtn.setOnClickListener(v -> {
            String[] labels = new String[ArchiveVodHelper.SORT_OPTIONS.length];
            int curIdx = 0;
            for (int i = 0; i < ArchiveVodHelper.SORT_OPTIONS.length; i++) {
                labels[i] = ArchiveVodHelper.SORT_OPTIONS[i][1];
                if (ArchiveVodHelper.SORT_OPTIONS[i][0].equals(freeVodSort)) curIdx = i;
            }
            ThemeDialogs.showMenu(this, "↕", "Sort Free VOD", labels, curIdx, idx -> {
                freeVodSort = ArchiveVodHelper.SORT_OPTIONS[idx][0];
                sortBtn.setText("↕ " + ArchiveVodHelper.sortLabel(freeVodSort, true));
                loadArchive.accept(false, false);
            }, "CANCEL");
        });
        infoBtn.setOnClickListener(v -> showArchiveNoticeDialog());
        refreshBtn.setOnClickListener(v -> {
            ArchiveVodHelper.clearCaches(this);
            loadArchive.accept(false, true);
        });

        loadArchive.accept(false, false);
    }

    private void showMovies() {
        loadProviderCatalog(false);
    }

    private void showSeries() {
        loadProviderCatalog(true);
    }

    private java.io.File mediaCategoryCacheFile(boolean series) {
        String type = series ? "series_cats" : "movies_cats";
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest((providerServer + "|" + providerUser + "|" + type).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(); for (byte b : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", b));
            return new java.io.File(getFilesDir(), type + "_" + key + ".json");
        } catch (Exception e) { return new java.io.File(getFilesDir(), type + ".json"); }
    }

    private boolean writeMediaCategoryCache(LinkedHashMap<String, String> cats, boolean series) {
        java.io.File target = mediaCategoryCacheFile(series);
        java.io.File temp = new java.io.File(target.getParentFile(), target.getName() + ".tmp");
        try {
            try (JsonWriter writer = new JsonWriter(new java.io.BufferedWriter(new java.io.FileWriter(temp)))) {
                writer.beginArray();
                for (java.util.Map.Entry<String, String> entry : cats.entrySet()) {
                    writer.beginObject();
                    writer.name("id").value(entry.getKey());
                    writer.name("name").value(entry.getValue());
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

    private boolean readMediaCategoryCache(LinkedHashMap<String, String> cats, boolean series) {
        java.io.File file = mediaCategoryCacheFile(series);
        if (!file.exists()) return false;
        try (JsonReader reader = new JsonReader(new java.io.BufferedReader(new java.io.FileReader(file)))) {
            reader.setLenient(true);
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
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
                    if (!id.isEmpty() && !name.isEmpty()) cats.put(id, name);
                }
                reader.endArray();
            }
            return true;
        } catch (Exception e) {
            cats.clear();
            return false;
        }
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
                    if (item.length > 6 && !item[6].isEmpty()) writer.name("added").value(item[6]);
                    if (item.length > 7 && !item[7].isEmpty()) writer.name("releaseDate").value(item[7]);
                    if (item.length > 8 && !item[8].isEmpty()) writer.name("rating").value(item[8]);
                    if (item.length > 9 && !item[9].isEmpty()) writer.name("order").value(item[9]);
                    if (item.length > 10 && !item[10].isEmpty()) writer.name("genre").value(item[10]);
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
                    String added = "";
                    String releaseDate = "";
                    String rating = "";
                    String orderStr = "";
                    String genre = "";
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
                        } else if ("added".equals(key)) added = readJsonScalar(reader);
                        else if ("releaseDate".equals(key)) releaseDate = readJsonScalar(reader);
                        else if ("rating".equals(key)) rating = readJsonScalar(reader);
                        else if ("order".equals(key)) orderStr = readJsonScalar(reader);
                        else if ("genre".equals(key)) genre = readJsonScalar(reader);
                        else reader.skipValue();
                    }
                    reader.endObject();
                    if (id.isEmpty()) continue;
                    String url = series ? id : moviePrefix + id + "." + ext;
                    items.add(new String[]{name, category, url, logo, ext, id, added, releaseDate, rating, orderStr, genre});
                }
                reader.endArray();
            }
            return !items.isEmpty();
        } catch (Exception e) { items.clear(); return false; }
    }

    private String lastOpenedSeriesId = "";

    private static final class VodCatalogResult {
        final ArrayList<String[]> items = new ArrayList<>();
        final LinkedHashMap<String, String> rawCatNames = new LinkedHashMap<>();
        String problem;
    }

    private static final class SeriesDetailData {
        String coverUrl = "";
        String plot = "";
        String imdbId = "";
        LinkedHashMap<String, ArrayList<String[]>> seasonsMap = new LinkedHashMap<>();
        ArrayList<String[]> allFlattened = new ArrayList<>();
        long fetchedAtMs = 0L;
    }

    private VodCatalogResult fetchCombinedVodCatalogData(boolean series, boolean forceRefresh) {
        VodCatalogResult mem = !forceRefresh ? (series ? seriesCatalogMemoryCache : moviesCatalogMemoryCache) : null;
        if (mem != null && !mem.items.isEmpty()) return mem;
        final android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final int catalogSchemaVersion = 2;
        VodCatalogResult res = new VodCatalogResult();
        String xtreamProblem = null;

        if (!providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty()) {
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                String action = series ? "get_series" : "get_vod_streams";
                String catAction = series ? "get_series_categories" : "get_vod_categories";
                long savedAt = prefs.getLong(series ? "series_catalog_saved_at" : "movies_catalog_saved_at", 0L);
                int cachedSchema = prefs.getInt(series ? "series_catalog_schema" : "movies_catalog_schema", 1);
                boolean canUseCache = !forceRefresh && savedAt > 0L && cachedSchema >= catalogSchemaVersion
                    && readMediaCategoryCache(res.rawCatNames, series)
                    && readMediaCatalogCache(res.items, series);
                if (!canUseCache) {
                    res.items.clear();
                    res.rawCatNames.clear();
                    try {
                        HttpURLConnection catConn = openHttpGet(providerServer + "/player_api.php" + credentials + "&action=" + catAction);
                        try (JsonReader catReader = new JsonReader(new InputStreamReader(catConn.getInputStream(), StandardCharsets.UTF_8))) {
                            catReader.setLenient(true);
                            if (catReader.peek() == JsonToken.BEGIN_ARRAY) {
                                catReader.beginArray();
                                while (catReader.hasNext()) {
                                    if (catReader.peek() != JsonToken.BEGIN_OBJECT) { catReader.skipValue(); continue; }
                                    String cid = "";
                                    String cname = "";
                                    catReader.beginObject();
                                    while (catReader.hasNext()) {
                                        String key = catReader.nextName();
                                        if ("category_id".equals(key)) cid = readJsonScalar(catReader);
                                        else if ("category_name".equals(key)) cname = readJsonScalar(catReader);
                                        else catReader.skipValue();
                                    }
                                    catReader.endObject();
                                    if (!cid.isEmpty() && !cname.isEmpty()) res.rawCatNames.put(cid, cname);
                                }
                                catReader.endArray();
                            }
                        } finally {
                            catConn.disconnect();
                        }
                    } catch (Exception ignored) { }
                    writeMediaCategoryCache(res.rawCatNames, series);

                    String moviePrefix = providerServer + "/movie/" + pathPart(providerUser) + "/" + pathPart(providerPass) + "/";
                    HttpURLConnection conn = openHttpGet(providerServer + "/player_api.php" + credentials + "&action=" + action);
                    try (JsonReader reader = new JsonReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        reader.setLenient(true);
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                            reader.beginArray();
                            int seqIdx = 0;
                            while (reader.hasNext()) {
                                if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                                seqIdx++;
                                String id = "";
                                String name = series ? "Unnamed series" : "Unnamed movie";
                                String category = "";
                                String logo = "";
                                String ext = "mp4";
                                String addedRaw = "";
                                String lastModRaw = "";
                                String releaseDate = "";
                                String ratingRaw = "";
                                String rating5Raw = "";
                                String numStr = "";
                                String genre = "";
                                reader.beginObject();
                                while (reader.hasNext()) {
                                    String key = reader.nextName();
                                    if ((series ? "series_id" : "stream_id").equals(key)) id = readJsonScalar(reader);
                                    else if ("name".equals(key)) {
                                        String val = readJsonScalar(reader);
                                        if (!val.isEmpty()) name = val;
                                    } else if ("category_id".equals(key)) category = readJsonScalar(reader);
                                    else if ((series ? "cover" : "stream_icon").equals(key)) logo = readJsonScalar(reader);
                                    else if (logo.isEmpty() && ("movie_image".equals(key) || "cover".equals(key))) logo = readJsonScalar(reader);
                                    else if ("container_extension".equals(key)) {
                                        String val = readJsonScalar(reader);
                                        if (!val.isEmpty() && !"null".equalsIgnoreCase(val)) ext = val;
                                    } else if ("added".equals(key)) addedRaw = readJsonScalar(reader);
                                    else if ("last_modified".equals(key)) lastModRaw = readJsonScalar(reader);
                                    else if ("releaseDate".equals(key) || "release_date".equals(key) || "releasedate".equals(key) || ("year".equals(key) && releaseDate.isEmpty())) {
                                        String val = readJsonScalar(reader);
                                        if (!val.isEmpty() && !"null".equalsIgnoreCase(val)) releaseDate = val;
                                    } else if ("rating".equals(key)) ratingRaw = readJsonScalar(reader);
                                    else if ("rating_5based".equals(key)) rating5Raw = readJsonScalar(reader);
                                    else if ("num".equals(key)) numStr = readJsonScalar(reader);
                                    else if ("genre".equals(key)) genre = readJsonScalar(reader);
                                    else reader.skipValue();
                                }
                                reader.endObject();
                                if (id.isEmpty()) continue;
                                String url = series ? id : moviePrefix + id + "." + ext;
                                String addedTs = series ? (!lastModRaw.isEmpty() ? lastModRaw : addedRaw) : (!addedRaw.isEmpty() ? addedRaw : lastModRaw);
                                String rating10 = normalizeRating10(ratingRaw, rating5Raw);
                                String orderStr = numStr.isEmpty() ? String.valueOf(seqIdx) : numStr;
                                res.items.add(new String[]{name, category, url, logo, ext, id, addedTs, releaseDate, rating10, orderStr, genre});
                            }
                            reader.endArray();
                        }
                    } finally {
                        conn.disconnect();
                    }
                    if (writeMediaCatalogCache(res.items, series)) {
                        prefs.edit()
                            .putLong(series ? "series_catalog_saved_at" : "movies_catalog_saved_at", System.currentTimeMillis())
                            .putInt(series ? "series_catalog_schema" : "movies_catalog_schema", catalogSchemaVersion)
                            .apply();
                    }
                }
            } catch (Exception e) {
                if (res.items.isEmpty()) {
                    readMediaCategoryCache(res.rawCatNames, series);
                    readMediaCatalogCache(res.items, series);
                }
                if (res.items.isEmpty()) xtreamProblem = safeError(e);
            }
        }

        boolean hasM3uSource = false;
        LinkedHashMap<String, java.util.TreeMap<Integer, ArrayList<String[]>>> m3uShowBuckets = new LinkedHashMap<>();
        LinkedHashMap<String, String> m3uSeriesCat = new LinkedHashMap<>();
        LinkedHashMap<String, String> m3uSeriesLogo = new LinkedHashMap<>();
        LinkedHashMap<String, String> m3uSeriesTitle = new LinkedHashMap<>();
        int seqIdx = res.items.size();

        for (PlaylistStore.PlaylistSource src : playlists) {
            if (!src.enabled || !src.isM3u() || src.m3uUrl.isEmpty()) continue;
            hasM3uSource = true;
            try {
                ArrayList<String[]> m3uRows = PlaylistStore.loadM3uSource(this, src, 24L * 3600L * 1000L, forceRefresh);
                for (String[] row : m3uRows) {
                    String entryName = row[0] == null ? "" : row[0].trim();
                    String rawGroup = row.length > 1 && row[1] != null ? row[1].trim() : "";
                    String streamUrl = row.length > 2 && row[2] != null ? row[2].trim() : "";
                    String logo = row.length > 3 && row[3] != null ? row[3].trim() : "";
                    if (streamUrl.isEmpty() || entryName.isEmpty()) continue;

                    PlaylistStore.M3uEpisodeMatch epMatch = PlaylistStore.classifyM3uEpisode(entryName, rawGroup, streamUrl);
                    if (epMatch != null) {
                        if (series) {
                            String showTitle = (epMatch.seriesName == null || epMatch.seriesName.trim().isEmpty())
                                ? entryName : epMatch.seriesName.trim();
                            String normKey = normalizeSearchText(showTitle);
                            String sid = "m3u_series:" + (normKey.isEmpty() ? Integer.toHexString(showTitle.hashCode()) : normKey);
                            String grp = rawGroup.isEmpty() ? (src.name + " • TV Shows") : rawGroup;
                            String cid = "m3u_cat:" + grp;
                            if (!res.rawCatNames.containsKey(cid)) res.rawCatNames.put(cid, grp);
                            m3uSeriesCat.putIfAbsent(sid, cid);
                            if (!logo.isEmpty() && !m3uSeriesLogo.containsKey(sid)) m3uSeriesLogo.put(sid, logo);
                            m3uSeriesTitle.putIfAbsent(sid, showTitle);
                            m3uShowBuckets
                                .computeIfAbsent(sid, k -> new java.util.TreeMap<>())
                                .computeIfAbsent(epMatch.seasonNum, k -> new ArrayList<>())
                                .add(new String[]{
                                    String.valueOf(epMatch.episodeNum),
                                    epMatch.episodeTitle,
                                    streamUrl,
                                    epMatch.ext
                                });
                        }
                    } else if (!series && PlaylistStore.isM3uMovieEntry(rawGroup, streamUrl)) {
                        seqIdx++;
                        String grp = rawGroup.isEmpty() ? (src.name + " • Movies") : rawGroup;
                        String cid = "m3u_cat:" + grp;
                        if (!res.rawCatNames.containsKey(cid)) res.rawCatNames.put(cid, grp);
                        String ext = "mp4";
                        int dot = streamUrl.lastIndexOf('.');
                        int q = streamUrl.indexOf('?', Math.max(0, dot));
                        if (dot > 0) {
                            String rawExt = (q > dot ? streamUrl.substring(dot + 1, q) : streamUrl.substring(dot + 1)).toLowerCase(Locale.ROOT);
                            if (rawExt.length() >= 2 && rawExt.length() <= 5) ext = rawExt;
                        }
                        String mid = "m3u_mov_" + Math.abs(streamUrl.hashCode());
                        res.items.add(new String[]{entryName, cid, streamUrl, logo, ext, mid, "", "", "", String.valueOf(seqIdx), ""});
                    }
                }
            } catch (Exception e) {
                if (res.items.isEmpty() && xtreamProblem == null) xtreamProblem = safeError(e);
            }
        }

        if (series && !m3uShowBuckets.isEmpty()) {
            LinkedHashMap<String, SeriesDetailData> builtSeriesMap = new LinkedHashMap<>();
            for (java.util.Map.Entry<String, java.util.TreeMap<Integer, ArrayList<String[]>>> se : m3uShowBuckets.entrySet()) {
                String sid = se.getKey();
                String showTitle = m3uSeriesTitle.getOrDefault(sid, "TV Show");
                String cover = m3uSeriesLogo.getOrDefault(sid, "");
                String cid = m3uSeriesCat.getOrDefault(sid, "");
                SeriesDetailData data = new SeriesDetailData();
                data.coverUrl = cover;
                data.fetchedAtMs = System.currentTimeMillis();
                for (java.util.Map.Entry<Integer, ArrayList<String[]>> seasonEntry : se.getValue().entrySet()) {
                    String seasonKey = String.valueOf(seasonEntry.getKey());
                    ArrayList<String[]> rawEps = seasonEntry.getValue();
                    rawEps.sort((a, b) -> Integer.compare(
                        (int) parseLongSafe(a[0], 0L),
                        (int) parseLongSafe(b[0], 0L)));
                    ArrayList<String[]> epRows = new ArrayList<>(rawEps.size());
                    for (String[] rawEp : rawEps) {
                        String epNum = rawEp[0];
                        String epTitle = rawEp[1];
                        String epUrl = rawEp[2];
                        String epExt = rawEp[3];
                        String fullLabel = showTitle + " • S" + seasonKey + "E" + epNum + " • " + epTitle;
                        String subMeta = epExt.toUpperCase(Locale.ROOT);
                        int flatIdx = data.allFlattened.size();
                        data.allFlattened.add(new String[]{epNum, epTitle, epUrl, subMeta, fullLabel, "0"});
                        epRows.add(new String[]{epNum, epTitle, epUrl, subMeta, fullLabel, String.valueOf(flatIdx), "0", seasonKey});
                    }
                    if (!epRows.isEmpty()) data.seasonsMap.put(seasonKey, epRows);
                }
                if (!data.allFlattened.isEmpty()) {
                    builtSeriesMap.put(sid, data);
                    seqIdx++;
                    res.items.add(new String[]{showTitle, cid, sid, cover, "mp4", sid, "", "", "", String.valueOf(seqIdx), ""});
                }
            }
            m3uSeriesDetailMap.putAll(builtSeriesMap);
        }

        if (res.items.isEmpty()) {
            if (xtreamProblem != null) {
                res.problem = xtreamProblem;
            } else if (providerServer.isEmpty() && !hasM3uSource) {
                res.problem = "Connect an Xtream Codes or M3U playlist in Sources to browse "
                    + (series ? "series" : "movies") + ".";
            }
        } else {
            if (series) seriesCatalogMemoryCache = res;
            else moviesCatalogMemoryCache = res;
        }
        return res;
    }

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
        final android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final boolean hideAdult = prefs.getBoolean("hide_adult_groups", false);
        final boolean stripPrefixes = prefs.getBoolean("strip_group_prefixes", false);

        playlistExecutor.execute(() -> {
            VodCatalogResult catalog = fetchCombinedVodCatalogData(series, false);
            ArrayList<String[]> items = catalog.items;
            LinkedHashMap<String, String> rawCatNames = catalog.rawCatNames;
            String problem = catalog.problem;

            LinkedHashMap<String, String> cleanCatNames = new LinkedHashMap<>();
            for (java.util.Map.Entry<String, String> ce : rawCatNames.entrySet()) {
                if (hideAdult && PlaylistStore.isAdultGroup(ce.getValue())) continue;
                String cname = stripPrefixes ? PlaylistStore.stripGroupPrefix(ce.getValue()) : ce.getValue();
                cleanCatNames.put(ce.getKey(), cname);
            }
            ArrayList<String[]> visibleItems = items;
            if (hideAdult && !rawCatNames.isEmpty()) {
                visibleItems = new ArrayList<>(items.size());
                for (String[] it : items) {
                    String rawGroup = rawCatNames.getOrDefault(it[1], "");
                    if (!rawGroup.isEmpty() && PlaylistStore.isAdultGroup(rawGroup)) continue;
                    visibleItems.add(it);
                }
            }

            final ArrayList<VodSortEntry> allEntries = buildVodSortEntries(visibleItems, cleanCatNames, series);
            final LinkedHashMap<String, Integer> catCounts = new LinkedHashMap<>();
            int favCount = 0;
            for (VodSortEntry e : allEntries) {
                if (favourites.contains(e.raw[0])) favCount++;
                String cid = e.raw[1];
                if (!cid.isEmpty()) {
                    catCounts.put(cid, catCounts.getOrDefault(cid, 0) + 1);
                }
            }
            final ArrayList<String> catMenuIds = new ArrayList<>();
            final ArrayList<String> catMenuLabels = new ArrayList<>();
            final ArrayList<String> catShortLabels = new ArrayList<>();
            catMenuIds.add("");
            catMenuLabels.add("All Categories (" + allEntries.size() + ")");
            catShortLabels.add("All Categories");
            catMenuIds.add("__FAV__");
            catMenuLabels.add("★ My List (" + favCount + ")");
            catShortLabels.add("★ My List");
            for (java.util.Map.Entry<String, String> ce : cleanCatNames.entrySet()) {
                int cnt = catCounts.getOrDefault(ce.getKey(), 0);
                if (cnt > 0) {
                    catMenuIds.add(ce.getKey());
                    catMenuLabels.add(ce.getValue() + " (" + cnt + ")");
                    catShortLabels.add(ce.getValue());
                }
            }
            for (java.util.Map.Entry<String, Integer> ce : catCounts.entrySet()) {
                if (!cleanCatNames.containsKey(ce.getKey()) && ce.getValue() > 0) {
                    catMenuIds.add(ce.getKey());
                    String fallbackLabel = "Group " + ce.getKey();
                    catMenuLabels.add(fallbackLabel + " (" + ce.getValue() + ")");
                    catShortLabels.add(fallbackLabel);
                }
            }

            String initSort = loadVodSortMode(prefs, series);
            String savedCat = prefs.getString(series ? "series_selected_cat" : "movies_selected_cat", "");
            String initCat = catMenuIds.contains(savedCat) ? savedCat : "";

            ArrayList<VodSortEntry> initialFiltered = new ArrayList<>(allEntries.size());
            for (VodSortEntry e : allEntries) {
                if (!series && e.raw.length > 2 && !e.raw[2].isEmpty() && e.releaseYear > 0) {
                    vodYearHintByUrl.put(e.raw[2], String.valueOf(e.releaseYear));
                }
                if ("__FAV__".equals(initCat)) {
                    if (favourites.contains(e.raw[0])) initialFiltered.add(e);
                } else if (initCat.isEmpty() || initCat.equals(e.raw[1])) {
                    initialFiltered.add(e);
                }
            }
            sortVodEntries(initialFiltered, initSort);
            final ArrayList<String[]> initialDisplay = new ArrayList<>(initialFiltered.size());
            for (VodSortEntry e : initialFiltered) {
                initialDisplay.add(new String[]{e.raw[0], e.displaySubtitle, e.raw[2], e.raw[3]});
            }

            final String error = problem;
            final String startSort = initSort;
            final String startCat = initCat;
            runOnUiThread(() -> {
                if (isFinishing() || page.getParent() == null) return;
                page.removeView(status);
                if (error != null) {
                    status.setText("Could not load " + section.toLowerCase(Locale.ROOT) + ": " + error);
                    page.addView(status, sp);
                    return;
                }
                if (allEntries.isEmpty()) {
                    status.setText("Your playlists returned no " + section.toLowerCase(Locale.ROOT) + ".");
                    page.addView(status, sp);
                    return;
                }

                final String[] currentSort = {startSort};
                final String[] currentCat = {startCat};
                final java.util.concurrent.atomic.AtomicInteger sortGen = new java.util.concurrent.atomic.AtomicInteger(0);

                final TextView subTitleView = addPageHeader(page, section, series ? "Your series library" : "Your movie library", "");
                subTitleView.setSingleLine(true);
                subTitleView.setEllipsize(TextUtils.TruncateAt.END);

                // Row 1: Primary Sort Picker + Category Filter
                LinearLayout primaryControls = new LinearLayout(this);
                primaryControls.setOrientation(LinearLayout.HORIZONTAL);
                primaryControls.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams pcp = params(-1, -2);
                pcp.topMargin = dp(10);
                page.addView(primaryControls, pcp);

                TextView sortMenuBtn = text("", 12, WHITE, true);
                sortMenuBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
                sortMenuBtn.setSingleLine(true);
                sortMenuBtn.setEllipsize(TextUtils.TruncateAt.END);
                sortMenuBtn.setFocusable(true);
                sortMenuBtn.setClickable(true);
                sortMenuBtn.setBackground(round(PANEL_LIGHT, 8));
                sortMenuBtn.setOnFocusChangeListener((v, f) -> {
                    GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 8);
                    bg.setStroke(dp(1), f ? WHITE : RED);
                    sortMenuBtn.setBackground(bg);
                });
                primaryControls.addView(sortMenuBtn, params(-2, -2));

                TextView catMenuBtn = text("", 12, WHITE, true);
                catMenuBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
                catMenuBtn.setSingleLine(true);
                catMenuBtn.setEllipsize(TextUtils.TruncateAt.END);
                catMenuBtn.setMaxWidth(dp(230));
                catMenuBtn.setFocusable(true);
                catMenuBtn.setClickable(true);
                catMenuBtn.setBackground(round(PANEL_LIGHT, 8));
                catMenuBtn.setOnFocusChangeListener((v, f) -> {
                    boolean active = !currentCat[0].isEmpty();
                    GradientDrawable bg = round(f ? RED : (active ? RED_DARK : PANEL_LIGHT), 8);
                    bg.setStroke(dp(1), f ? WHITE : (active ? RED : DIVIDER));
                    catMenuBtn.setBackground(bg);
                });
                LinearLayout.LayoutParams cmp = params(-2, -2);
                cmp.leftMargin = dp(8);
                primaryControls.addView(catMenuBtn, cmp);

                // Row 2: 1-Click Quick Sort Chips
                LinearLayout quickSortRow = new LinearLayout(this);
                quickSortRow.setOrientation(LinearLayout.HORIZONTAL);
                quickSortRow.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams qrp = params(-1, -2);
                qrp.topMargin = dp(7);
                page.addView(quickSortRow, qrp);

                final String[][] quickPillsSpec = {
                    {VOD_SORT_LATEST, "Latest"},
                    {VOD_SORT_POPULAR, "Popular"},
                    {VOD_SORT_RECENTLY_ADDED, "Added"},
                    {VOD_SORT_TOP_RATED, "Top ★"},
                    {VOD_SORT_AZ, "A–Z"},
                    {VOD_SORT_ZA, "Z–A"}
                };
                final ArrayList<TextView> quickChips = new ArrayList<>();
                final Runnable syncControlsUi = () -> {
                    sortMenuBtn.setText("↕  Sort: " + vodSortLabel(currentSort[0]) + " ▾");
                    int cIdx = Math.max(0, catMenuIds.indexOf(currentCat[0]));
                    String shortCat = catShortLabels.get(cIdx);
                    catMenuBtn.setText("☰  " + shortCat + " ▾");
                    if (!catMenuBtn.hasFocus()) {
                        boolean catActive = !currentCat[0].isEmpty();
                        GradientDrawable cBg = round(catActive ? RED_DARK : PANEL_LIGHT, 8);
                        cBg.setStroke(dp(1), catActive ? RED : DIVIDER);
                        catMenuBtn.setBackground(cBg);
                    }
                    for (int qi = 0; qi < quickChips.size(); qi++) {
                        TextView chip = quickChips.get(qi);
                        boolean active = quickPillsSpec[qi][0].equals(currentSort[0]);
                        if (!chip.hasFocus()) {
                            GradientDrawable qBg = round(active ? RED_DARK : PANEL_LIGHT, 7);
                            qBg.setStroke(dp(1), active ? RED : DIVIDER);
                            chip.setBackground(qBg);
                        }
                        chip.setTextColor(active || chip.hasFocus() ? WHITE : MUTED);
                    }
                };

                final ArrayList<String[]> displayItems = new ArrayList<>(initialDisplay);
                final MediaListAdapter[] adapterRef = new MediaListAdapter[1];
                final MediaRowAction vodRowOptions = (item, btn) -> {
                    String name = item[0];
                    String url = item[2];
                    String logoUrl = item.length > 3 ? item[3] : "";
                    boolean isFav = favourites.contains(name);
                    if (series) {
                        String[] opts = {
                            "📺  Open Seasons & Episodes",
                            isFav ? "☆  Remove from My List" : "★  Add to My List"
                        };
                        ThemeDialogs.showMenu(MainActivity.this, "📺", name, opts, -1, which -> {
                            if (which == 0) {
                                loadSeriesEpisodes(name, url, "SERIES");
                            } else if (which == 1) {
                                setChannelFavourite(name, url, logoUrl, url, "TV Show", !isFav);
                                if (adapterRef[0] != null) adapterRef[0].notifyDataSetChanged();
                                Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                            }
                        }, "CLOSE");
                    } else {
                        PlaylistStore.VodProgress prog = PlaylistStore.getVodProgress(prefs, url);
                        boolean isWatched = prog != null && prog.watched;
                        String[] opts = {
                            "▶  Play / Resume",
                            "↻  Start Over",
                            isFav ? "☆  Remove from My List" : "★  Add to My List",
                            isWatched ? "○  Mark Unwatched" : "✓  Mark Watched"
                        };
                        ThemeDialogs.showMenu(MainActivity.this, "🎬", name, opts, -1, which -> {
                            if (which == 0) {
                                currentSeriesEpisodes.clear();
                                currentSeriesEpisodeIndex = -1;
                                playMediaWithResumeCheck(name, url, 0L, false);
                            } else if (which == 1) {
                                currentSeriesEpisodes.clear();
                                currentSeriesEpisodeIndex = -1;
                                playVodStreamWithSeek(name, url, 0, 0L, 0L, false);
                            } else if (which == 2) {
                                setChannelFavourite(name, url, logoUrl, "", "Movie", !isFav);
                                if (adapterRef[0] != null) adapterRef[0].notifyDataSetChanged();
                                Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
                            } else if (which == 3) {
                                PlaylistStore.markVodWatched(prefs, url, !isWatched, prog != null ? prog.durationMs : 60000L);
                                if (adapterRef[0] != null) adapterRef[0].reloadVodProgress();
                                Toast.makeText(MainActivity.this, !isWatched ? "Marked watched" : "Marked unwatched", Toast.LENGTH_SHORT).show();
                            }
                        }, "CLOSE");
                    }
                };
                final MediaListAdapter adapter = new MediaListAdapter(displayItems, false, series,
                    series ? (item, btn) -> {
                        lastOpenedSeriesId = item[2];
                        loadSeriesEpisodes(item[0], item[2], "SERIES");
                    } : null,
                    vodRowOptions);
                adapterRef[0] = adapter;

                ListView listView = createChannelListView();
                LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(-1, 0, 1f);
                listParams.topMargin = dp(8);

                final Runnable updateSubtitle = () -> {
                    int cIdx = Math.max(0, catMenuIds.indexOf(currentCat[0]));
                    String scope = cIdx == 0 ? "" : (" • " + catShortLabels.get(cIdx));
                    subTitleView.setText(displayItems.size() + " of " + allEntries.size() + " titles • " + vodSortLabel(currentSort[0]) + scope);
                };

                final java.util.function.BiConsumer<String, String> applyCatalogSortAndFilter = (newSort, newCat) -> {
                    currentSort[0] = newSort;
                    currentCat[0] = newCat;
                    saveVodSortMode(prefs, series, newSort);
                    prefs.edit().putString(series ? "series_selected_cat" : "movies_selected_cat", newCat).apply();
                    syncControlsUi.run();
                    subTitleView.setText("Sorting " + (series ? "TV shows" : "movies") + " by " + vodSortLabel(newSort) + "…");
                    final int gen = sortGen.incrementAndGet();
                    playlistExecutor.execute(() -> {
                        ArrayList<VodSortEntry> filtered = new ArrayList<>();
                        for (VodSortEntry e : allEntries) {
                            if ("__FAV__".equals(newCat)) {
                                if (favourites.contains(e.raw[0])) filtered.add(e);
                            } else if (newCat.isEmpty() || newCat.equals(e.raw[1])) {
                                filtered.add(e);
                            }
                        }
                        sortVodEntries(filtered, newSort);
                        ArrayList<String[]> nextDisplay = new ArrayList<>(filtered.size());
                        for (VodSortEntry e : filtered) {
                            nextDisplay.add(new String[]{e.raw[0], e.displaySubtitle, e.raw[2], e.raw[3]});
                        }
                        runOnUiThread(() -> {
                            if (isFinishing() || page.getParent() == null || sortGen.get() != gen) return;
                            displayItems.clear();
                            displayItems.addAll(nextDisplay);
                            adapter.notifyDataSetChanged();
                            updateSubtitle.run();
                            if (!displayItems.isEmpty()) {
                                listView.setSelectionFromTop(0, 0);
                            }
                        });
                    });
                };

                for (int qi = 0; qi < quickPillsSpec.length; qi++) {
                    final String modeKey = quickPillsSpec[qi][0];
                    final TextView chip = text(quickPillsSpec[qi][1], 11, WHITE, true);
                    chip.setPadding(dp(11), dp(5), dp(11), dp(5));
                    chip.setSingleLine(true);
                    chip.setFocusable(true);
                    chip.setClickable(true);
                    chip.setOnFocusChangeListener((v, f) -> {
                        boolean active = modeKey.equals(currentSort[0]);
                        GradientDrawable bg = round(f ? RED : (active ? RED_DARK : PANEL_LIGHT), 7);
                        bg.setStroke(dp(1), f ? WHITE : (active ? RED : DIVIDER));
                        chip.setBackground(bg);
                        chip.setTextColor(f || active ? WHITE : MUTED);
                    });
                    chip.setOnClickListener(v -> {
                        if (!modeKey.equals(currentSort[0])) {
                            applyCatalogSortAndFilter.accept(modeKey, currentCat[0]);
                        }
                    });
                    LinearLayout.LayoutParams qcp = params(-2, -2);
                    if (qi > 0) qcp.leftMargin = dp(6);
                    quickSortRow.addView(chip, qcp);
                    quickChips.add(chip);
                }

                sortMenuBtn.setOnClickListener(v -> {
                    String[] sortLabels = new String[VOD_SORT_OPTIONS.length];
                    for (int i = 0; i < VOD_SORT_OPTIONS.length; i++) sortLabels[i] = VOD_SORT_OPTIONS[i][1];
                    ThemeDialogs.showMenu(MainActivity.this, "↕", series ? "Sort TV Shows" : "Sort Movies",
                        sortLabels, vodSortIndex(currentSort[0]),
                        idx -> applyCatalogSortAndFilter.accept(VOD_SORT_OPTIONS[idx][0], currentCat[0]),
                        "CANCEL");
                });

                catMenuBtn.setOnClickListener(v -> {
                    int checked = Math.max(0, catMenuIds.indexOf(currentCat[0]));
                    ThemeDialogs.showMenu(MainActivity.this, "☰", series ? "TV Show Categories" : "Movie Categories",
                        catMenuLabels.toArray(new String[0]), checked,
                        idx -> applyCatalogSortAndFilter.accept(currentSort[0], catMenuIds.get(idx)),
                        "CANCEL");
                });

                syncControlsUi.run();
                updateSubtitle.run();
                page.addView(listView, listParams);
                listView.setAdapter(adapter);

                int targetIdx = 0;
                String matchTarget = series ? lastOpenedSeriesId : lastOpenedVodUrl;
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

    private String lastOpenedSeriesName = "";
    private String lastOpenedSeriesSeason = "";

    private void playMediaWithResumeCheck(String title, String url) {
        playMediaWithResumeCheck(title, url, 0L, false);
    }

    private void playMediaWithResumeCheck(String title, String url, long expectedDurMs) {
        playMediaWithResumeCheck(title, url, expectedDurMs, false);
    }

    private void playMediaWithResumeCheck(String title, String url, long expectedDurMs, boolean keepSeriesQueue) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        PlaylistStore.VodProgress prog = PlaylistStore.getVodProgress(prefs, url);
        if (prog != null && prog.hasResumePoint()) {
            ThemeDialogs.showResumePrompt(this, title,
                "Continue watching from " + PlaylistStore.formatDurationMs(prog.positionMs)
                + (prog.durationMs > 0 ? " / " + PlaylistStore.formatDurationMs(prog.durationMs) : "") + "?",
                "RESUME", () -> playVodStreamWithSeek(title, url, 0, prog.positionMs, expectedDurMs, keepSeriesQueue),
                "START OVER", () -> playVodStreamWithSeek(title, url, 0, 0L, expectedDurMs, keepSeriesQueue));
        } else {
            playVodStreamWithSeek(title, url, 0, 0L, expectedDurMs, keepSeriesQueue);
        }
    }

    private long parseVodDurationMs(JSONObject epInfo, String durStr) {
        if (epInfo != null) {
            long secs = epInfo.optLong("duration_secs", 0L);
            if (secs > 0L) return secs * 1000L;
        }
        if (durStr == null) return 0L;
        String clean = durStr.trim();
        if (clean.isEmpty()) return 0L;
        try {
            if (clean.contains(":")) {
                String[] parts = clean.split(":");
                if (parts.length == 3) {
                    long h = Long.parseLong(parts[0].trim());
                    long m = Long.parseLong(parts[1].trim());
                    long s = Long.parseLong(parts[2].trim());
                    return Math.max(0L, (h * 3600L + m * 60L + s) * 1000L);
                } else if (parts.length == 2) {
                    long m = Long.parseLong(parts[0].trim());
                    long s = Long.parseLong(parts[1].trim());
                    return Math.max(0L, (m * 60L + s) * 1000L);
                }
            }
            String digits = clean.replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                long v = Long.parseLong(digits);
                if (v > 0L) return v <= 300L ? v * 60000L : v * 1000L;
            }
        } catch (Exception ignored) { }
        return 0L;
    }

    private void loadSeriesEpisodes(String seriesName, String seriesId) {
        String back = ("SERIES_DETAIL".equals(activeBrowseSection) && !lastOpenedSeriesBack.isEmpty())
            ? lastOpenedSeriesBack
            : ("SEARCH".equals(activeBrowseSection) || "FAVOURITES".equals(activeBrowseSection) ? activeBrowseSection : "SERIES");
        loadSeriesEpisodes(seriesName, seriesId, back);
    }

    private void loadSeriesEpisodes(String seriesName, String seriesId, String returnSection) {
        final String safeName = seriesName == null ? "" : seriesName;
        final String safeId = seriesId == null ? "" : seriesId;
        final String backTarget = (returnSection == null || returnSection.isEmpty() || "SERIES_DETAIL".equals(returnSection))
            ? "SERIES" : returnSection;
        lastOpenedSeriesId = safeId;
        lastOpenedSeriesName = safeName;
        lastOpenedSeriesBack = backTarget;
        lastInteractedMediaKey = "S:" + safeId + "|" + safeName;
        getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit()
            .putString("last_opened_series_id", safeId)
            .putString("last_opened_series_name", safeName)
            .putString("last_opened_series_back", backTarget)
            .apply();

        final boolean isM3uSeries = safeId.startsWith("m3u_series:");
        if (isM3uSeries) {
            SeriesDetailData cachedM3u = m3uSeriesDetailMap.get(safeId);
            if (cachedM3u != null) {
                cacheSeriesSubtitleHints(cachedM3u.imdbId, cachedM3u.allFlattened);
                showSeriesDetailScreen(safeName, safeId, cachedM3u.coverUrl, cachedM3u.plot,
                    backTarget, cachedM3u.seasonsMap, cachedM3u.allFlattened);
                return;
            }
        } else {
            String detailKey = providerServer + "|" + safeId;
            SeriesDetailData cached = seriesDetailMemoryCache.get(detailKey);
            if (cached != null && (System.currentTimeMillis() - cached.fetchedAtMs) < 15L * 60L * 1000L) {
                cacheSeriesSubtitleHints(cached.imdbId, cached.allFlattened);
                showSeriesDetailScreen(safeName, safeId, cached.coverUrl, cached.plot,
                    backTarget, cached.seasonsMap, cached.allFlattened);
                return;
            }
        }

        Dialog loading = ThemeDialogs.showLoading(this, safeName, "Loading seasons and episodes…");
        playlistExecutor.execute(() -> {
            LinkedHashMap<String, ArrayList<String[]>> seasonsMap = new LinkedHashMap<>();
            ArrayList<String[]> allFlattened = new ArrayList<>();
            String coverUrl = "";
            String seriesPlot = "";
            String seriesImdb = "";
            String problem = null;
            try {
                if (isM3uSeries) {
                    SeriesDetailData built = m3uSeriesDetailMap.get(safeId);
                    if (built == null) {
                        fetchCombinedVodCatalogData(true, false);
                        built = m3uSeriesDetailMap.get(safeId);
                    }
                    if (built == null || built.allFlattened.isEmpty()) {
                        problem = "No playable episodes found for this M3U TV show. Try refreshing playlists.";
                    } else {
                        coverUrl = built.coverUrl;
                        seriesPlot = built.plot;
                        seriesImdb = built.imdbId;
                        seasonsMap.putAll(built.seasonsMap);
                        allFlattened.addAll(built.allFlattened);
                        cacheSeriesSubtitleHints(seriesImdb, allFlattened);
                    }
                } else {
                    String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                    JSONObject response = new JSONObject(httpGet(providerServer + "/player_api.php" + credentials
                        + "&action=get_series_info&series_id=" + enc(safeId)));
                    JSONObject infoObj = response.optJSONObject("info");
                    if (infoObj != null) {
                        coverUrl = infoObj.optString("cover", "");
                        seriesPlot = infoObj.optString("plot", "");
                        seriesImdb = infoObj.optString("imdb_id", "").trim();
                    }
                    JSONObject episodes = response.optJSONObject("episodes");
                    if (episodes != null) {
                        ArrayList<String> seasonOrder = new ArrayList<>();
                        JSONArray seasons = response.optJSONArray("seasons");
                        if (seasons != null) {
                            for (int s = 0; s < seasons.length(); s++) {
                                JSONObject season = seasons.optJSONObject(s);
                                if (season == null) continue;
                                String sn = season.optString("season_number", season.optString("name", String.valueOf(s + 1)));
                                if (episodes.has(sn) && !seasonOrder.contains(sn)) seasonOrder.add(sn);
                            }
                        }
                        java.util.Iterator<String> keys = episodes.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            if (!seasonOrder.contains(k)) seasonOrder.add(k);
                        }
                        for (String seasonNum : seasonOrder) {
                            JSONArray list = episodes.optJSONArray(seasonNum);
                            if (list == null) continue;
                            ArrayList<String[]> epRows = new ArrayList<>();
                            for (int e = 0; e < list.length(); e++) {
                                JSONObject ep = list.optJSONObject(e);
                                if (ep == null) continue;
                                String id = ep.optString("id", "");
                                if (id.isEmpty()) continue;
                                String epNum = ep.optString("episode_num", String.valueOf(e + 1));
                                String title = ep.optString("title", ep.optString("name", "Episode " + epNum));
                                String ext = ep.optString("container_extension", "mp4");
                                if (ext.isEmpty() || "null".equalsIgnoreCase(ext)) ext = "mp4";
                                JSONObject epInfo = ep.optJSONObject("info");
                                String dur = epInfo != null ? epInfo.optString("duration", "") : "";
                                long epDurMs = parseVodDurationMs(epInfo, dur);
                                String durMeta = dur.isEmpty() && epDurMs > 0L ? PlaylistStore.formatDurationMs(epDurMs) : dur;
                                String url = providerServer + "/series/" + pathPart(providerUser) + "/"
                                    + pathPart(providerPass) + "/" + id + "." + ext;
                                String fullLabel = safeName + " • S" + seasonNum + "E" + epNum + " • " + title;
                                String subMeta = durMeta.isEmpty()
                                    ? ext.toUpperCase(Locale.ROOT)
                                    : durMeta + " • " + ext.toUpperCase(Locale.ROOT);
                                int flatIdx = allFlattened.size();
                                allFlattened.add(new String[]{epNum, title, url, subMeta, fullLabel, String.valueOf(epDurMs)});
                                epRows.add(new String[]{epNum, title, url, subMeta, fullLabel, String.valueOf(flatIdx), String.valueOf(epDurMs), seasonNum});
                            }
                            if (!epRows.isEmpty()) seasonsMap.put(seasonNum, epRows);
                        }
                    }
                    if (allFlattened.isEmpty()) {
                        problem = "Your provider returned no playable episodes for this series.";
                    } else {
                        SeriesDetailData detailData = new SeriesDetailData();
                        detailData.coverUrl = coverUrl;
                        detailData.plot = seriesPlot;
                        detailData.imdbId = seriesImdb;
                        detailData.seasonsMap = seasonsMap;
                        detailData.allFlattened = allFlattened;
                        detailData.fetchedAtMs = System.currentTimeMillis();
                        seriesDetailMemoryCache.put(providerServer + "|" + safeId, detailData);
                        cacheSeriesSubtitleHints(seriesImdb, allFlattened);
                    }
                }
            } catch (Exception e) {
                problem = safeError(e);
            }
            final String error = problem;
            final String finalCover = coverUrl;
            final String finalPlot = seriesPlot;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                loading.dismiss();
                if (error != null) {
                    showInfo(safeName, error);
                    return;
                }
                showSeriesDetailScreen(safeName, safeId, finalCover, finalPlot, backTarget, seasonsMap, allFlattened);
            });
        });
    }

    private void cacheSeriesSubtitleHints(String imdbId, ArrayList<String[]> flattened) {
        if (flattened == null || flattened.isEmpty()) return;
        String cleanImdb = imdbId == null ? "" : imdbId.trim();
        for (String[] row : flattened) {
            if (row == null || row.length <= 2) continue;
            String url = row[2];
            if (url == null || url.isEmpty()) continue;
            vodSeriesHintByUrl.put(url, Boolean.TRUE);
            if (!cleanImdb.isEmpty()) vodImdbHintByUrl.put(url, cleanImdb);
        }
    }

    private void showSeriesDetailScreen(String seriesName, String seriesId, String coverUrl,
            String seriesPlot, String returnSection,
            LinkedHashMap<String, ArrayList<String[]>> seasonsMap, ArrayList<String[]> allFlattened) {
        activeBrowseSection = "SERIES_DETAIL";
        final String backTarget = (returnSection == null || returnSection.isEmpty() || "SERIES_DETAIL".equals(returnSection))
            ? "SERIES" : returnSection;
        lastOpenedSeriesBack = backTarget;

        LinearLayout root = createRoot("SEARCH".equals(backTarget) ? "SEARCH" : ("FAVOURITES".equals(backTarget) ? "FAVOURITES" : "SERIES"));
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        java.util.Map<String, PlaylistStore.VodProgress> progressMap = PlaylistStore.loadAllVodProgress(prefs);

        // Banner
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackgroundColor(PANEL);
        banner.setPadding(dp(18), dp(12), dp(18), dp(12));
        contentPane.addView(banner, params(-1, 92));

        TextView poster = text(channelInitials(seriesName), 18, WHITE, true);
        poster.setGravity(Gravity.CENTER);
        poster.setBackground(round(PANEL_LIGHT, 8));
        LinearLayout.LayoutParams pLp = params(58, 58);
        pLp.rightMargin = dp(14);
        banner.addView(poster, pLp);
        loadChannelLogo(poster, seriesName, coverUrl, 58);

        LinearLayout bText = new LinearLayout(this);
        bText.setOrientation(LinearLayout.VERTICAL);
        banner.addView(bText, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView titleV = text(seriesName, 19, WHITE, true);
        titleV.setSingleLine(true);
        titleV.setEllipsize(TextUtils.TruncateAt.END);
        bText.addView(titleV);

        String subLine = seasonsMap.size() + " Season" + (seasonsMap.size() == 1 ? "" : "s")
            + "  •  " + allFlattened.size() + " Episode" + (allFlattened.size() == 1 ? "" : "s")
            + (seriesPlot != null && !seriesPlot.trim().isEmpty() ? "  •  " + seriesPlot.trim() : "");
        TextView subV = text(subLine, 12, MUTED, false);
        subV.setSingleLine(true);
        subV.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams svLp = params(-1, -2);
        svLp.topMargin = dp(4);
        bText.addView(subV, svLp);

        final boolean[] inMyList = {favourites.contains(seriesName)};
        TextView favBtn = ThemeDialogs.pill(this,
            inMyList[0] ? "★  In My List" : "☆  Add to My List",
            inMyList[0] ? RED_DARK : PANEL_LIGHT,
            inMyList[0] ? RED : DIVIDER);
        favBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        favBtn.setOnFocusChangeListener((v, hasFocus) -> {
            GradientDrawable bg = round(hasFocus ? RED : (inMyList[0] ? RED_DARK : PANEL_LIGHT), 8);
            bg.setStroke(dp(hasFocus ? 2 : 1), hasFocus ? WHITE : (inMyList[0] ? RED : DIVIDER));
            favBtn.setBackground(bg);
        });
        favBtn.setOnClickListener(v -> {
            boolean nextFav = !inMyList[0];
            inMyList[0] = nextFav;
            setChannelFavourite(seriesName, seriesId, coverUrl, seriesId, "TV Show", nextFav);
            favBtn.setText(nextFav ? "★  In My List" : "☆  Add to My List");
            GradientDrawable bg = round(favBtn.hasFocus() ? RED : (nextFav ? RED_DARK : PANEL_LIGHT), 8);
            bg.setStroke(dp(favBtn.hasFocus() ? 2 : 1), favBtn.hasFocus() ? WHITE : (nextFav ? RED : DIVIDER));
            favBtn.setBackground(bg);
            Toast.makeText(MainActivity.this, nextFav ? "Added to My List ★" : "Removed from My List", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams favLp = params(-2, -2);
        favLp.rightMargin = dp(8);
        banner.addView(favBtn, favLp);

        String backLabel;
        if ("SEARCH".equals(backTarget)) backLabel = "◀  Back to Search";
        else if ("FAVOURITES".equals(backTarget)) backLabel = "◀  Back to My List";
        else backLabel = "◀  Back to TV Shows";
        TextView backBtn = ThemeDialogs.pill(this, backLabel, PANEL_LIGHT, DIVIDER);
        backBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        backBtn.setOnClickListener(v -> exitSeriesDetailBack());
        banner.addView(backBtn, params(-2, -2));

        View bannerDiv = new View(this);
        bannerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(bannerDiv, params(-1, 1));

        // Season Tabs strip
        HorizontalScrollView seasonScroll = new HorizontalScrollView(this);
        seasonScroll.setHorizontalScrollBarEnabled(false);
        seasonScroll.setBackgroundColor(RAIL_BG);
        seasonScroll.setPadding(dp(16), dp(8), dp(16), dp(8));
        contentPane.addView(seasonScroll, params(-1, -2));

        LinearLayout seasonRow = new LinearLayout(this);
        seasonRow.setOrientation(LinearLayout.HORIZONTAL);
        seasonScroll.addView(seasonRow, params(-2, -2));

        View tabDiv = new View(this);
        tabDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(tabDiv, params(-1, 1));

        ArrayList<String> seasonKeys = new ArrayList<>(seasonsMap.keySet());
        String seasonFromVod = "";
        if (!lastOpenedVodUrl.isEmpty()) {
            for (String sk : seasonKeys) {
                ArrayList<String[]> eps = seasonsMap.get(sk);
                if (eps == null) continue;
                for (String[] ep : eps) {
                    if (lastOpenedVodUrl.equals(ep[2])) {
                        seasonFromVod = sk;
                        break;
                    }
                }
                if (!seasonFromVod.isEmpty()) break;
            }
        }
        String initialSeason = !seasonFromVod.isEmpty()
            ? seasonFromVod
            : ((!lastOpenedSeriesSeason.isEmpty() && seasonsMap.containsKey(lastOpenedSeriesSeason))
                ? lastOpenedSeriesSeason : seasonKeys.get(0));
        lastOpenedSeriesSeason = initialSeason;
        prefs.edit().putString("last_opened_series_season", initialSeason).apply();
        final String[] activeSeason = {initialSeason};
        final ArrayList<String[]> visibleEpisodes = new ArrayList<>(seasonsMap.get(initialSeason));

        ListView epList = new ListView(this);
        epList.setDivider(new ColorDrawable(DIVIDER));
        epList.setDividerHeight(1);
        epList.setItemsCanFocus(false);
        epList.setSelector(new ColorDrawable(RED_DARK));
        epList.setDrawSelectorOnTop(false);
        contentPane.addView(epList, new LinearLayout.LayoutParams(-1, 0, 1f));

        final BaseAdapter epAdapter = new BaseAdapter() {
            @Override public int getCount() { return visibleEpisodes.size(); }
            @Override public Object getItem(int position) { return visibleEpisodes.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                EpgChannelRowHolder holder;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(18), dp(8), dp(18), dp(8));
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(56)));

                    holder = new EpgChannelRowHolder();
                    holder.logo = text("", 12, WHITE, true);
                    holder.logo.setGravity(Gravity.CENTER);
                    holder.logo.setBackground(round(PANEL_LIGHT, 8));
                    LinearLayout.LayoutParams lp = params(42, 36);
                    lp.rightMargin = dp(12);
                    row.addView(holder.logo, lp);

                    holder.name = text("", 14, WHITE, true);
                    holder.name.setSingleLine(true);
                    holder.name.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(holder.name, new LinearLayout.LayoutParams(0, -2, 1.3f));

                    holder.now = text("", 12, MUTED, true);
                    holder.now.setSingleLine(true);
                    holder.now.setGravity(Gravity.END);
                    row.addView(holder.now, new LinearLayout.LayoutParams(0, -2, 0.7f));

                    row.setTag(holder);
                    convertView = row;
                } else {
                    holder = (EpgChannelRowHolder) convertView.getTag();
                }

                String[] ep = visibleEpisodes.get(position);
                String url = ep[2];
                PlaylistStore.VodProgress prog = progressMap.get(url);
                holder.logo.setText("E" + ep[0]);
                if (prog != null && prog.watched) {
                    holder.name.setText("✓  " + ep[1]);
                    holder.name.setTextColor(MUTED);
                    holder.now.setText("WATCHED • " + ep[3]);
                    holder.now.setTextColor(GREEN);
                } else if (prog != null && prog.hasResumePoint()) {
                    holder.name.setText("▶  " + ep[1]);
                    holder.name.setTextColor(WHITE);
                    holder.now.setText("RESUME " + PlaylistStore.formatDurationMs(prog.positionMs) + " • " + ep[3]);
                    holder.now.setTextColor(RED);
                } else {
                    holder.name.setText(ep[1]);
                    holder.name.setTextColor(WHITE);
                    holder.now.setText(ep[3]);
                    holder.now.setTextColor(MUTED);
                }
                return convertView;
            }
        };
        epList.setAdapter(epAdapter);

        final ArrayList<TextView> tabButtons = new ArrayList<>();
        final Runnable refreshSeasonTabs = () -> {
            for (TextView tb : tabButtons) {
                String sk = String.valueOf(tb.getTag());
                boolean act = sk.equals(activeSeason[0]);
                ArrayList<String[]> sEps = seasonsMap.get(sk);
                int total = sEps == null ? 0 : sEps.size();
                int watchedCount = 0;
                if (sEps != null) {
                    for (String[] sEp : sEps) {
                        PlaylistStore.VodProgress p = progressMap.get(sEp[2]);
                        if (p != null && p.watched) watchedCount++;
                    }
                }
                String label = "Season " + sk;
                if (total > 0 && watchedCount == total) {
                    label += "  (" + total + " ✓)";
                } else if (watchedCount > 0) {
                    label += "  (" + watchedCount + "/" + total + ")";
                } else if (total > 0) {
                    label += "  (" + total + ")";
                }
                tb.setText(label);
                GradientDrawable bg = round(tb.hasFocus() ? RED : (act ? RED_DARK : PANEL_LIGHT), 8);
                bg.setStroke(dp(tb.hasFocus() ? 2 : 1), tb.hasFocus() ? WHITE : (act ? RED : DIVIDER));
                tb.setBackground(bg);
            }
        };

        for (String sk : seasonKeys) {
            boolean active = sk.equals(activeSeason[0]);
            TextView tab = ThemeDialogs.pill(this, "Season " + sk, active ? RED_DARK : PANEL_LIGHT, active ? RED : DIVIDER);
            tab.setTextSize(12);
            tab.setPadding(dp(14), dp(7), dp(14), dp(7));
            LinearLayout.LayoutParams tp = params(-2, -2);
            tp.rightMargin = dp(8);
            seasonRow.addView(tab, tp);
            tab.setTag(sk);
            tabButtons.add(tab);
            tab.setOnFocusChangeListener((v, hasFocus) -> {
                boolean act = sk.equals(activeSeason[0]);
                GradientDrawable bg = round(hasFocus ? RED : (act ? RED_DARK : PANEL_LIGHT), 8);
                bg.setStroke(dp(hasFocus ? 2 : 1), hasFocus ? WHITE : (act ? RED : DIVIDER));
                tab.setBackground(bg);
            });
            tab.setOnClickListener(v -> {
                activeSeason[0] = sk;
                lastOpenedSeriesSeason = sk;
                prefs.edit().putString("last_opened_series_season", sk).apply();
                refreshSeasonTabs.run();
                visibleEpisodes.clear();
                visibleEpisodes.addAll(seasonsMap.get(sk));
                epAdapter.notifyDataSetChanged();
                epList.setSelection(0);
            });
        }
        refreshSeasonTabs.run();

        final int[] focusedEpPos = {0};
        epList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                focusedEpPos[0] = position;
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });

        epList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleEpisodes.size()) return;
            focusedEpPos[0] = position;
            String[] ep = visibleEpisodes.get(position);
            lastOpenedSeriesSeason = activeSeason[0];
            prefs.edit().putString("last_opened_series_season", activeSeason[0]).apply();
            currentSeriesEpisodes.clear();
            currentSeriesEpisodes.addAll(allFlattened);
            try { currentSeriesEpisodeIndex = Integer.parseInt(ep[5]); }
            catch (Exception ignored) { currentSeriesEpisodeIndex = -1; }
            long epDurMs = 0L;
            if (ep.length > 6 && ep[6] != null && !ep[6].isEmpty()) {
                try { epDurMs = Long.parseLong(ep[6]); } catch (Exception ignored) { }
            }
            playMediaWithResumeCheck(ep[4], ep[2], epDurMs, true);
        });

        final java.util.function.IntConsumer openEpOptions = position -> {
            if (position < 0 || position >= visibleEpisodes.size()) return;
            final int epPos = position;
            String[] ep = visibleEpisodes.get(epPos);
            String epUrl = ep[2];
            long epDurMs = 0L;
            if (ep.length > 6 && ep[6] != null && !ep[6].isEmpty()) {
                try { epDurMs = Long.parseLong(ep[6]); } catch (Exception ignored) { }
            }
            final long finalEpDurMs = epDurMs;
            PlaylistStore.VodProgress prog = progressMap.get(epUrl);
            boolean isWatched = prog != null && prog.watched;

            ArrayList<String[]> curSeasonEps = seasonsMap.get(activeSeason[0]);
            boolean allSeasonWatched = curSeasonEps != null && !curSeasonEps.isEmpty();
            if (allSeasonWatched) {
                for (String[] sEp : curSeasonEps) {
                    PlaylistStore.VodProgress sp = progressMap.get(sEp[2]);
                    if (sp == null || !sp.watched) {
                        allSeasonWatched = false;
                        break;
                    }
                }
            }
            final boolean markSeasonWatched = !allSeasonWatched;
            String[] opts = {
                "▶  Play Episode",
                "↻  Play from Beginning",
                isWatched ? "○  Mark Episode Unwatched" : "✓  Mark Episode Watched",
                markSeasonWatched
                    ? "✓  Mark Season " + activeSeason[0] + " Watched"
                    : "○  Mark Season " + activeSeason[0] + " Unwatched"
            };
            ThemeDialogs.showMenu(this, "▥", ep[1], opts, -1, which -> {
                if (which == 0) {
                    lastOpenedSeriesSeason = activeSeason[0];
                    prefs.edit().putString("last_opened_series_season", activeSeason[0]).apply();
                    currentSeriesEpisodes.clear();
                    currentSeriesEpisodes.addAll(allFlattened);
                    try { currentSeriesEpisodeIndex = Integer.parseInt(ep[5]); } catch (Exception ignored) { }
                    playMediaWithResumeCheck(ep[4], epUrl, finalEpDurMs, true);
                } else if (which == 1) {
                    lastOpenedSeriesSeason = activeSeason[0];
                    prefs.edit().putString("last_opened_series_season", activeSeason[0]).apply();
                    currentSeriesEpisodes.clear();
                    currentSeriesEpisodes.addAll(allFlattened);
                    try { currentSeriesEpisodeIndex = Integer.parseInt(ep[5]); } catch (Exception ignored) { }
                    playVodStreamWithSeek(ep[4], epUrl, 0, 0L, finalEpDurMs, true);
                } else if (which == 2) {
                    long knownDur = Math.max(finalEpDurMs, prog != null ? prog.durationMs : 0L);
                    PlaylistStore.markVodWatched(prefs, epUrl, !isWatched, knownDur);
                    progressMap.clear();
                    progressMap.putAll(PlaylistStore.loadAllVodProgress(prefs));
                    epAdapter.notifyDataSetChanged();
                    refreshSeasonTabs.run();
                    epList.post(() -> {
                        if (epPos >= 0 && epPos < visibleEpisodes.size()) {
                            epList.setSelectionFromTop(epPos, dp(120));
                            epList.requestFocus();
                        }
                    });
                } else if (which == 3 && curSeasonEps != null) {
                    for (String[] sEp : curSeasonEps) {
                        long sDur = 0L;
                        if (sEp.length > 6 && sEp[6] != null && !sEp[6].isEmpty()) {
                            try { sDur = Long.parseLong(sEp[6]); } catch (Exception ignored) { }
                        }
                        PlaylistStore.VodProgress existing = progressMap.get(sEp[2]);
                        long knownDur = Math.max(sDur, existing != null ? existing.durationMs : 0L);
                        PlaylistStore.markVodWatched(prefs, sEp[2], markSeasonWatched, knownDur);
                    }
                    progressMap.clear();
                    progressMap.putAll(PlaylistStore.loadAllVodProgress(prefs));
                    epAdapter.notifyDataSetChanged();
                    refreshSeasonTabs.run();
                    Toast.makeText(MainActivity.this,
                        markSeasonWatched ? "Season " + activeSeason[0] + " marked watched" : "Season " + activeSeason[0] + " marked unwatched",
                        Toast.LENGTH_SHORT).show();
                    epList.post(() -> {
                        if (epPos >= 0 && epPos < visibleEpisodes.size()) {
                            epList.setSelectionFromTop(epPos, dp(120));
                            epList.requestFocus();
                        }
                    });
                }
            }, "CANCEL");
        };

        attachTvListLongPressAndLeftNav(epList, null, () -> focusedEpPos[0], true, openEpOptions);

        setContentView(root);
        int restoreEpIdx = 0;
        if (!lastOpenedVodUrl.isEmpty()) {
            for (int i = 0; i < visibleEpisodes.size(); i++) {
                if (visibleEpisodes.get(i)[2].equals(lastOpenedVodUrl)) {
                    restoreEpIdx = i;
                    break;
                }
            }
        }
        focusedEpPos[0] = restoreEpIdx;
        final int targetEp = restoreEpIdx;
        epList.post(() -> {
            if (!isFinishing() && contentPane.getParent() != null && !visibleEpisodes.isEmpty()) {
                epList.setSelectionFromTop(targetEp, dp(120));
                epList.requestFocus();
            }
        });
    }

    private boolean hasMeaningfulProgram(String title) {
        if (title == null) return false;
        String t = title.trim();
        return !t.isEmpty()
            && !"No information".equalsIgnoreCase(t)
            && !"No programme data".equalsIgnoreCase(t)
            && !"Programme information unavailable".equalsIgnoreCase(t)
            && !"Loading…".equals(t);
    }

    private void setChannelFavourite(String name, String url, String logoUrl, String streamId, String sourceLabel, boolean add) {
        if (name == null || name.isEmpty()) return;
        android.content.SharedPreferences.Editor ed = getSharedPreferences("canadian_iptv", MODE_PRIVATE).edit();
        if (add && url != null && !url.isEmpty()) {
            favourites.add(name);
            favouriteUrls.put(name, url);
            ed.putString("url_" + name, url);
            if (logoUrl != null && !logoUrl.isEmpty()) ed.putString("fav_logo_" + name, logoUrl);
            if (streamId != null && !streamId.isEmpty()) ed.putString("fav_id_" + name, streamId);
            if (sourceLabel != null && !sourceLabel.isEmpty()) ed.putString("fav_src_" + name, sourceLabel);
        } else {
            favourites.remove(name);
            favouriteUrls.remove(name);
            ed.remove("url_" + name)
                .remove("fav_logo_" + name)
                .remove("fav_id_" + name)
                .remove("fav_src_" + name);
        }
        ed.putStringSet("favourites", new LinkedHashSet<>(favourites)).apply();
    }

    private String[] parseXtreamLiveCredentialsFromUrl(String url) {
        if (url == null || url.isEmpty()) return null;
        int liveIdx = url.indexOf("/live/");
        if (liveIdx <= 0) return null;
        String srv = url.substring(0, liveIdx);
        String tail = url.substring(liveIdx + 6);
        String[] parts = tail.split("/");
        if (parts.length < 3) return null;
        String rawId = parts[2];
        int q = rawId.indexOf('?');
        if (q >= 0) rawId = rawId.substring(0, q);
        int dot = rawId.lastIndexOf('.');
        if (dot > 0) rawId = rawId.substring(0, dot);
        if (rawId.isEmpty()) return null;
        for (int i = 0; i < rawId.length(); i++) {
            if (!Character.isDigit(rawId.charAt(i))) return null;
        }
        try {
            String u = java.net.URLDecoder.decode(parts[0], "UTF-8");
            String p = java.net.URLDecoder.decode(parts[1], "UTF-8");
            return new String[]{srv, u, p, rawId};
        } catch (Exception e) {
            return new String[]{srv, parts[0], parts[1], rawId};
        }
    }

    private String[] fetchShortEpgPair(String server, String user, String pass, String streamId) {
        if (server == null || server.isEmpty() || user == null || user.isEmpty()
                || pass == null || pass.isEmpty() || streamId == null || streamId.isEmpty()) {
            return null;
        }
        try {
            String credentials = "?username=" + enc(user) + "&password=" + enc(pass);
            String address = server + "/player_api.php" + credentials
                + "&action=get_short_epg&stream_id=" + enc(streamId) + "&limit=2";
            JSONObject response = new JSONObject(httpGet(address));
            JSONArray programmes = response.optJSONArray("epg_list");
            if (programmes == null) programmes = response.optJSONArray("epg");
            if (programmes == null) programmes = response.optJSONArray("epg_listings");
            String nowTitle = "No information";
            String nextTitle = "";
            String nowTime = "";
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
            return new String[]{nowTitle, nextTitle, nowTime};
        } catch (Exception ignored) {
            return null;
        }
    }

    private String[] resolveFavouriteMeta(String name, String url, android.content.SharedPreferences prefs) {
        String logoUrl = prefs.getString("fav_logo_" + name, "");
        String streamId = prefs.getString("fav_id_" + name, "");
        String sourceLabel = prefs.getString("fav_src_" + name, "");

        String srcLower = sourceLabel == null ? "" : sourceLabel.trim().toLowerCase(Locale.ROOT);
        boolean isArchiveFav = ArchiveVodHelper.isArchiveFavourite(url, sourceLabel);
        boolean looksLikeSeriesUrl = !isArchiveFav && url != null && (url.startsWith("m3u_series:") || (!url.isEmpty() && !url.contains("://")));
        boolean looksLikeMovieUrl = url != null && (url.contains("/movie/") || PlaylistStore.isM3uMovieEntry("", url));
        boolean isSeriesFav = !isArchiveFav && ("tv show".equals(srcLower) || "series".equals(srcLower) || looksLikeSeriesUrl);
        boolean isMovieFav = isArchiveFav || (!isSeriesFav && ("movie".equals(srcLower) || "vod".equals(srcLower) || looksLikeMovieUrl));
        String favType = isSeriesFav ? "SERIES" : (isMovieFav ? "MOVIE" : "LIVE");

        if (!isSeriesFav && !isMovieFav) {
            ProviderChannelData cache = providerChannelCache;
            if (cache != null && cache.channels != null) {
                String[] byUrl = null;
                String[] byName = null;
                for (String[] ch : cache.channels) {
                    if (ch[2].equals(url)) { byUrl = ch; break; }
                    if (byName == null && ch[0].equals(name)) byName = ch;
                }
                String[] hit = byUrl != null ? byUrl : byName;
                if (hit != null) {
                    if (logoUrl.isEmpty() && hit.length > 3) logoUrl = hit[3];
                    if (streamId.isEmpty() && hit.length > 4) streamId = hit[4];
                    if (sourceLabel.isEmpty() && hit.length > 7) sourceLabel = hit[7];
                }
            }
        } else if (isSeriesFav && streamId.isEmpty() && url != null) {
            streamId = url;
        }

        String xtServer = "";
        String xtUser = "";
        String xtPass = "";
        if (!isSeriesFav && !isMovieFav) {
            String[] parsed = parseXtreamLiveCredentialsFromUrl(url);
            if (parsed != null) {
                xtServer = parsed[0];
                xtUser = parsed[1];
                xtPass = parsed[2];
                if (streamId.isEmpty()) streamId = parsed[3];
            } else if (!streamId.isEmpty() && !providerServer.isEmpty() && !providerUser.isEmpty() && !providerPass.isEmpty()) {
                xtServer = providerServer;
                xtUser = providerUser;
                xtPass = providerPass;
            }
        }

        String fallbackNow;
        if (isSeriesFav) {
            if (!sourceLabel.isEmpty() && !"TV Show".equalsIgnoreCase(sourceLabel)) {
                fallbackNow = "TV Show • " + sourceLabel;
            } else {
                fallbackNow = "TV Show • Seasons & Episodes";
            }
        } else if (isArchiveFav) {
            String prov = YouTubeVodHelper.isYouTubeItem(url) ? "YouTube Official" : "Internet Archive";
            fallbackNow = "Free VOD" + (streamId.isEmpty() ? "" : " • " + streamId) + " • " + prov;
        } else if (isMovieFav) {
            PlaylistStore.VodProgress prog = PlaylistStore.getVodProgress(prefs, url);
            if (prog != null && prog.watched) {
                fallbackNow = "Movie • ✓ Watched";
            } else if (prog != null && prog.hasResumePoint()) {
                fallbackNow = "Movie • ▶ Resume " + PlaylistStore.formatDurationMs(prog.positionMs);
            } else if (!sourceLabel.isEmpty() && !"Movie".equalsIgnoreCase(sourceLabel)) {
                fallbackNow = "Movie • " + sourceLabel;
            } else {
                fallbackNow = "Movie • On Demand";
            }
        } else {
            if (!sourceLabel.isEmpty()) {
                fallbackNow = "Live • " + sourceLabel;
            } else if (!streamId.isEmpty()) {
                fallbackNow = "Live TV • No guide listed";
            } else {
                fallbackNow = "Saved favourite";
            }
        }
        return new String[]{logoUrl, streamId, sourceLabel, fallbackNow, xtServer, xtUser, xtPass, favType};
    }

    private void attachTvListLongPressAndLeftNav(ListView listView, Runnable onDpadLeft,
            java.util.function.IntConsumer onLongPressOk) {
        attachTvListLongPressAndLeftNav(listView, onDpadLeft, null, false, onLongPressOk);
    }

    private void attachTvListLongPressAndLeftNav(ListView listView, Runnable onDpadLeft,
            java.util.function.IntSupplier fallbackPos, boolean dpadRightOpensOptions,
            java.util.function.IntConsumer onLongPressOk) {
        listView.setLongClickable(true);
        final Handler lpHandler = new Handler(Looper.getMainLooper());
        final boolean[] lpTriggered = {false};
        final int[] lpTargetPos = {-1};
        final long[] lastPopupAt = {0L};
        final java.util.function.IntSupplier resolvePos = () -> {
            int sel = listView.getSelectedItemPosition();
            if (sel >= 0 && sel < listView.getCount()) return sel;
            if (fallbackPos != null) {
                int fb = fallbackPos.getAsInt();
                if (fb >= 0 && fb < listView.getCount()) return fb;
            }
            int first = listView.getFirstVisiblePosition();
            return (first >= 0 && first < listView.getCount()) ? first : -1;
        };
        final java.util.function.IntConsumer triggerSafe = pos -> {
            if (pos < 0 || pos >= listView.getCount() || onLongPressOk == null) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastPopupAt[0] < 350L) return;
            lastPopupAt[0] = now;
            onLongPressOk.accept(pos);
        };
        final Runnable lpRunnable = () -> {
            int pos = lpTargetPos[0];
            if (pos < 0) pos = resolvePos.getAsInt();
            if (pos >= 0 && listView.isAttachedToWindow()) {
                lpTriggered[0] = true;
                listView.setPressed(false);
                triggerSafe.accept(pos);
            }
        };
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            lpHandler.removeCallbacks(lpRunnable);
            lpTriggered[0] = true;
            triggerSafe.accept(position);
            return true;
        });
        listView.setOnKeyListener((v, keyCode, event) -> {
            int action = event.getAction();
            if (action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT && onDpadLeft != null) {
                lpHandler.removeCallbacks(lpRunnable);
                lpTriggered[0] = false;
                onDpadLeft.run();
                return true;
            }
            if (dpadRightOpensOptions && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    lpHandler.removeCallbacks(lpRunnable);
                    lpTriggered[0] = false;
                    int pos = resolvePos.getAsInt();
                    if (pos >= 0) {
                        triggerSafe.accept(pos);
                        return true;
                    }
                }
                return action == KeyEvent.ACTION_UP;
            }
            boolean isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                || keyCode == KeyEvent.KEYCODE_BUTTON_A
                || keyCode == KeyEvent.KEYCODE_BUTTON_SELECT;
            if (isOk) {
                if (action == KeyEvent.ACTION_DOWN) {
                    boolean isExplicitLongPress = (event.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0
                        || event.isLongPress();
                    if (isExplicitLongPress || (!lpTriggered[0] && event.getRepeatCount() >= 4)) {
                        lpHandler.removeCallbacks(lpRunnable);
                        int pos = lpTargetPos[0] >= 0 ? lpTargetPos[0] : resolvePos.getAsInt();
                        if (pos >= 0) {
                            lpTriggered[0] = true;
                            listView.setPressed(false);
                            triggerSafe.accept(pos);
                        }
                        return true;
                    }
                    if (event.getRepeatCount() == 0) {
                        lpTriggered[0] = false;
                        lpTargetPos[0] = resolvePos.getAsInt();
                        lpHandler.removeCallbacks(lpRunnable);
                        if (lpTargetPos[0] >= 0) {
                            lpHandler.postDelayed(lpRunnable, 450L);
                        }
                        return false;
                    }
                    return lpTriggered[0];
                } else if (action == KeyEvent.ACTION_UP) {
                    lpHandler.removeCallbacks(lpRunnable);
                    if (lpTriggered[0]) {
                        lpTriggered[0] = false;
                        return true;
                    }
                }
                return false;
            }
            boolean isOptionsKey = keyCode == KeyEvent.KEYCODE_MENU
                || keyCode == KeyEvent.KEYCODE_INFO
                || keyCode == KeyEvent.KEYCODE_BOOKMARK;
            if (action == KeyEvent.ACTION_DOWN && isOptionsKey && event.getRepeatCount() == 0) {
                lpHandler.removeCallbacks(lpRunnable);
                int pos = resolvePos.getAsInt();
                if (pos >= 0) {
                    triggerSafe.accept(pos);
                    return true;
                }
            }
            if (action == KeyEvent.ACTION_DOWN) {
                lpHandler.removeCallbacks(lpRunnable);
                lpTriggered[0] = false;
            }
            return false;
        });
    }

    private static final String FAV_SORT_CATEGORY = "category";
    private static final String FAV_SORT_AZ = "az";
    private static final String FAV_SORT_ZA = "za";

    private String loadFavSortMode(android.content.SharedPreferences prefs) {
        String saved = prefs.getString("fav_sort_mode", "");
        if (FAV_SORT_CATEGORY.equals(saved) || FAV_SORT_AZ.equals(saved) || FAV_SORT_ZA.equals(saved)) {
            return saved;
        }
        return isSortDescending() ? FAV_SORT_ZA : FAV_SORT_AZ;
    }

    private String favSortChipLabel(String mode) {
        if (FAV_SORT_CATEGORY.equals(mode)) return "↕  Sort: Category";
        if (FAV_SORT_ZA.equals(mode)) return "↕  Sort: Z–A";
        return "↕  Sort: A–Z";
    }

    private int favTypeRank(String favType) {
        if ("SERIES".equals(favType)) return 0;
        if ("MOVIE".equals(favType)) return 1;
        return 2;
    }

    private String buildFavouritesSubtitle(List<String[]> rows, android.content.SharedPreferences prefs) {
        if (rows == null || rows.isEmpty()) {
            return "Nothing saved yet. Hold OK, ▶ or ★ Options on any channel, movie or show to save it.";
        }
        int seriesCnt = 0, movieCnt = 0, liveCnt = 0;
        for (String[] row : rows) {
            String[] m = resolveFavouriteMeta(row[0], row[2], prefs);
            String t = m[7];
            if ("SERIES".equals(t)) seriesCnt++;
            else if ("MOVIE".equals(t)) movieCnt++;
            else liveCnt++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(rows.size()).append(rows.size() == 1 ? " saved title" : " saved titles");
        if (seriesCnt > 0) sb.append(" • ").append(seriesCnt).append(seriesCnt == 1 ? " TV Show" : " TV Shows");
        if (movieCnt > 0) sb.append(" • ").append(movieCnt).append(movieCnt == 1 ? " Movie" : " Movies");
        if (liveCnt > 0) sb.append(" • ").append(liveCnt).append(" Live TV");
        return sb.toString();
    }

    private void sortFavouriteRows(List<String[]> rows, android.content.SharedPreferences prefs, String mode) {
        if (FAV_SORT_CATEGORY.equals(mode)) {
            java.util.HashMap<String, Integer> rankByUrlName = new java.util.HashMap<>();
            for (String[] row : rows) {
                String[] m = resolveFavouriteMeta(row[0], row[2], prefs);
                rankByUrlName.put(row[0] + "\0" + row[2], favTypeRank(m[7]));
            }
            rows.sort((a, b) -> {
                Integer ra = rankByUrlName.get(a[0] + "\0" + a[2]);
                Integer rb = rankByUrlName.get(b[0] + "\0" + b[2]);
                int cmpRank = Integer.compare(ra != null ? ra : 2, rb != null ? rb : 2);
                if (cmpRank != 0) return cmpRank;
                return naturalChannelCompare(a[0], b[0]);
            });
        } else if (FAV_SORT_ZA.equals(mode)) {
            rows.sort((a, b) -> naturalChannelCompare(b[0], a[0]));
        } else {
            rows.sort((a, b) -> naturalChannelCompare(a[0], b[0]));
        }
    }

    private void showFavourites() {
        java.util.ArrayList<String[]> items = new java.util.ArrayList<>();
        for (String name : favourites) {
            String url = favouriteUrls.get(name);
            if (url != null && !url.isEmpty()) items.add(new String[]{name, "Saved favourite", url});
        }
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        showCatalog("FAVOURITES", "My List",
            buildFavouritesSubtitle(items, prefs),
            items.toArray(new String[0][]));
    }

    private void showCatalog(String section, String heading, String subtitle, String[][] initialItems) {
        activeBrowseSection = section;
        final boolean isFavouritesScreen = "FAVOURITES".equals(section);
        final android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final String[] favSortMode = {isFavouritesScreen ? loadFavSortMode(prefs) : ""};
        LinearLayout root = createRoot(section);
        LinearLayout contentPane = new LinearLayout(this);
        contentPane.setOrientation(LinearLayout.VERTICAL);
        contentPane.setBackgroundColor(BG);
        root.addView(contentPane, new LinearLayout.LayoutParams(0, -1, 1f));

        final ArrayList<String[]> listItems = new ArrayList<>();
        java.util.Collections.addAll(listItems, initialItems);
        if (isFavouritesScreen) {
            sortFavouriteRows(listItems, prefs, favSortMode[0]);
        } else {
            listItems.sort((a, b) -> compareForSort(a[0], b[0]));
        }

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
        if (!isFavouritesScreen) {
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

        TextView optionsChip = text("★  Options", 12, WHITE, true);
        optionsChip.setPadding(dp(12), dp(6), dp(12), dp(6));
        optionsChip.setFocusable(true);
        optionsChip.setClickable(true);
        optionsChip.setBackground(round(PANEL_LIGHT, 6));
        optionsChip.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = round(f ? RED : PANEL_LIGHT, 6);
            if (f) bg.setStroke(dp(1), WHITE);
            optionsChip.setBackground(bg);
        });
        optionsChip.setOnClickListener(v -> Toast.makeText(MainActivity.this, "No channels in this list yet", Toast.LENGTH_SHORT).show());
        LinearLayout.LayoutParams ocp = params(-2, -2);
        ocp.rightMargin = dp(8);
        banner.addView(optionsChip, ocp);

        TextView sortChip = text(
            isFavouritesScreen ? favSortChipLabel(favSortMode[0]) : (isSortDescending() ? "↕  Z-A" : "↕  A-Z"),
            12, WHITE, true);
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
        colHeader.addView(text("CHANNEL / TITLE", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, isFavouritesScreen ? 1.05f : 1.3f));
        colHeader.addView(text(isFavouritesScreen ? "WHAT'S PLAYING" : "SOURCE", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, isFavouritesScreen ? 1.15f : 0.7f));

        View headerDiv = new View(this);
        headerDiv.setBackgroundColor(DIVIDER);
        contentPane.addView(headerDiv, params(-1, 1));

        if (listItems.isEmpty()) {
            TextView empty = text("Nothing saved yet. Hold OK, ▶ or ★ Options on any channel to save it to My List.", 14, MUTED, false);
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
                    row.addView(titleCol, new LinearLayout.LayoutParams(0, -2, isFavouritesScreen ? 1.05f : 1.3f));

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
                    row.addView(holder.now, new LinearLayout.LayoutParams(0, -2, isFavouritesScreen ? 1.15f : 0.7f));

                    if (isFavouritesScreen) {
                        holder.catBadge = text("", 10, WHITE, true);
                        holder.catBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
                        holder.catBadge.setSingleLine(true);
                        LinearLayout.LayoutParams cbp = params(-2, -2);
                        cbp.leftMargin = dp(10);
                        row.addView(holder.catBadge, cbp);
                    }

                    row.setTag(holder);
                    convertView = row;
                } else {
                    holder = (EpgChannelRowHolder) convertView.getTag();
                }

                String[] item = listItems.get(position);
                String name = item[0];
                String url = item[2];
                String[] meta = isFavouritesScreen ? resolveFavouriteMeta(name, url, prefs) : null;
                String favType = meta != null ? meta[7] : "LIVE";
                boolean isPlaying;
                if ("SERIES".equals(favType)) {
                    isPlaying = (!lastOpenedSeriesId.isEmpty() && url.equals(lastOpenedSeriesId))
                        || (!lastOpenedSeriesName.isEmpty() && name.equals(lastOpenedSeriesName));
                } else if ("MOVIE".equals(favType)) {
                    isPlaying = !lastOpenedVodUrl.isEmpty() && url.equals(lastOpenedVodUrl);
                } else {
                    isPlaying = (!lastPlayedChannelUrl.isEmpty() && url.equals(lastPlayedChannelUrl))
                        || name.equals(lastPlayedChannelName);
                }
                boolean isFav = favourites.contains(name);
                String prefix = isPlaying ? "▶ " : "";
                String suffix = isFav ? "  ★" : "";
                holder.name.setText(prefix + name + suffix);
                holder.name.setTextColor(isPlaying ? RED : WHITE);

                if (holder.catBadge != null) {
                    if ("SERIES".equals(favType)) {
                        holder.catBadge.setText("📺 TV SHOW");
                        GradientDrawable cbg = round(RED_DARK, 5);
                        cbg.setStroke(dp(1), RED);
                        holder.catBadge.setBackground(cbg);
                        holder.catBadge.setTextColor(WHITE);
                    } else if ("MOVIE".equals(favType)) {
                        boolean isArch = ArchiveVodHelper.isArchiveFavourite(url, meta[2]);
                        holder.catBadge.setText(isArch ? "🎬 FREE VOD" : "🎬 MOVIE");
                        GradientDrawable cbg = round(PANEL_LIGHT, 5);
                        cbg.setStroke(dp(1), DIVIDER);
                        holder.catBadge.setBackground(cbg);
                        holder.catBadge.setTextColor(WHITE);
                    } else {
                        holder.catBadge.setText("📡 LIVE TV");
                        GradientDrawable cbg = round(BG, 5);
                        cbg.setStroke(dp(1), DIVIDER);
                        holder.catBadge.setBackground(cbg);
                        holder.catBadge.setTextColor(MUTED);
                    }
                }

                if (isFavouritesScreen) {
                    String logoUrl = meta[0];
                    String streamId = meta[1];
                    String fallbackNow = meta[3];
                    String xtServer = meta[4];
                    String xtUser = meta[5];
                    String xtPass = meta[6];
                    loadChannelLogo(holder.logo, name, logoUrl, 38);
                    holder.now.setTag(url);

                    if ("LIVE".equals(favType) && !streamId.isEmpty()
                            && !xtServer.isEmpty() && !xtUser.isEmpty() && !xtPass.isEmpty()) {
                        String cacheKey = xtServer.equals(providerServer) ? streamId : (xtServer + "|" + streamId);
                        String[] cached = epgCache.get(cacheKey);
                        if (cached != null) {
                            if (hasMeaningfulProgram(cached[0])) {
                                String line = cached[0] + (cached[1].isEmpty() ? "" : "  • Next: " + cached[1]);
                                holder.now.setText(line);
                                holder.now.setTextColor(WHITE);
                            } else {
                                holder.now.setText(fallbackNow);
                                holder.now.setTextColor(MUTED);
                            }
                        } else {
                            holder.now.setText("Checking now playing…");
                            holder.now.setTextColor(MUTED);
                            final TextView targetNow = holder.now;
                            final String fFallback = fallbackNow;
                            epgExecutor.execute(() -> {
                                String[] pair = fetchShortEpgPair(xtServer, xtUser, xtPass, streamId);
                                if (pair == null) pair = new String[]{"No information", "", ""};
                                epgCache.put(cacheKey, pair);
                                final String[] result = pair;
                                runOnUiThread(() -> {
                                    if (isFinishing() || contentPane.getParent() == null || !url.equals(targetNow.getTag())) return;
                                    if (hasMeaningfulProgram(result[0])) {
                                        String line = result[0] + (result[1].isEmpty() ? "" : "  • Next: " + result[1]);
                                        targetNow.setText(line);
                                        targetNow.setTextColor(WHITE);
                                    } else {
                                        targetNow.setText(fFallback);
                                        targetNow.setTextColor(MUTED);
                                    }
                                });
                            });
                        }
                    } else {
                        holder.now.setText(fallbackNow);
                        holder.now.setTextColor(MUTED);
                    }
                } else {
                    holder.now.setTag(null);
                    holder.now.setText(item[1]);
                    holder.now.setTextColor(MUTED);
                    loadChannelLogo(holder.logo, name, item.length > 3 ? item[3] : "", 38);
                }
                return convertView;
            }
        };
        listView.setAdapter(adapter);

        if (isFavouritesScreen && hasAnyEnabledPlaylist() && providerChannelCache == null) {
            playlistExecutor.execute(() -> {
                try {
                    loadProviderChannelData();
                    runOnUiThread(() -> {
                        if (!isFinishing() && contentPane.getParent() != null) adapter.notifyDataSetChanged();
                    });
                } catch (Exception ignored) { }
            });
        }

        final int[] focusedCatalogPos = {0};
        listView.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                focusedCatalogPos[0] = position;
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < listItems.size()) {
                focusedCatalogPos[0] = position;
                catalogLastIndex = position;
                String[] item = listItems.get(position);
                String name = item[0];
                String url = item[2];
                String[] meta = isFavouritesScreen ? resolveFavouriteMeta(name, url, prefs) : null;
                String favType = meta != null ? meta[7] : "LIVE";
                if ("SERIES".equals(favType)) {
                    loadSeriesEpisodes(name, url, "FAVOURITES");
                } else if ("MOVIE".equals(favType) && ArchiveVodHelper.isArchiveFavourite(url, meta != null ? meta[2] : "")) {
                    openArchiveItemAndPlay(name, url, meta != null ? meta[1] : "", "FAVOURITES");
                } else if ("MOVIE".equals(favType)) {
                    playMediaWithResumeCheck(name, url, 0L);
                } else {
                    playDemo(name, url);
                }
            }
        });

        final java.util.function.IntConsumer openCatalogOptions = position -> {
            if (position < 0 || position >= listItems.size()) return;
            String[] item = listItems.get(position);
            String name = item[0];
            String url = item[2];
            String[] meta = isFavouritesScreen ? resolveFavouriteMeta(name, url, prefs) : null;
            String logoUrl = meta != null ? meta[0] : (item.length > 3 ? item[3] : "");
            String streamId = meta != null ? meta[1] : "";
            String srcLabel = meta != null ? meta[2] : "";
            String favType = meta != null ? meta[7] : "LIVE";
            boolean isSeriesFav = "SERIES".equals(favType);
            boolean isMovieFav = "MOVIE".equals(favType);
            boolean isArchiveFav = isMovieFav && ArchiveVodHelper.isArchiveFavourite(url, srcLabel);
            boolean isFav = favourites.contains(name);
            int verCount = (isSeriesFav || isMovieFav) ? 0 : findOtherChannelVersions(name, url).size();

            ArrayList<String> optList = new ArrayList<>();
            ArrayList<Runnable> optActions = new ArrayList<>();
            optList.add(isFav ? "☆  Remove from My List" : "★  Add to My List");
            optActions.add(() -> {
                setChannelFavourite(name, url, logoUrl, streamId, srcLabel, !isFav);
                if (isFav && isFavouritesScreen) listItems.remove(position);
                if (isFavouritesScreen) {
                    subView.setText(buildFavouritesSubtitle(listItems, prefs));
                }
                adapter.notifyDataSetChanged();
                Toast.makeText(MainActivity.this, isFav ? "Removed from My List" : "Added to My List ★", Toast.LENGTH_SHORT).show();
            });

            if (isSeriesFav) {
                optList.add("📺  Open Seasons & Episodes");
                optActions.add(() -> {
                    catalogLastIndex = position;
                    loadSeriesEpisodes(name, url, "FAVOURITES");
                });
            } else if (isArchiveFav) {
                optList.add("▶  Play / Select Video Files");
                optActions.add(() -> {
                    catalogLastIndex = position;
                    openArchiveItemAndPlay(name, url, streamId, "FAVOURITES");
                });
            } else if (isMovieFav) {
                optList.add("▶  Watch Movie");
                optActions.add(() -> {
                    catalogLastIndex = position;
                    playMediaWithResumeCheck(name, url, 0L);
                });
                PlaylistStore.VodProgress curProg = PlaylistStore.getVodProgress(prefs, url);
                boolean isWatched = curProg != null && curProg.watched;
                optList.add(isWatched ? "↺  Mark Unwatched" : "✓  Mark Watched");
                optActions.add(() -> {
                    PlaylistStore.markVodWatched(prefs, url, !isWatched, curProg != null ? curProg.durationMs : 60000L);
                    adapter.notifyDataSetChanged();
                    Toast.makeText(MainActivity.this, !isWatched ? "Marked watched" : "Marked unwatched", Toast.LENGTH_SHORT).show();
                });
            } else {
                optList.add("▶  Play " + name);
                optActions.add(() -> {
                    catalogLastIndex = position;
                    playDemo(name, url);
                });
                optList.add("⇄  Other Versions (" + verCount + ")");
                optActions.add(() -> showChannelVersionsDialog(name, url));
                if (!streamId.isEmpty()) {
                    optList.add("ⓘ  Programme & Catch-up Details");
                    optActions.add(() -> loadProgrammeDetails(name, streamId));
                }
            }

            ThemeDialogs.showMenu(MainActivity.this, "★", name, optList.toArray(new String[0]), -1, which -> {
                if (which >= 0 && which < optActions.size()) optActions.get(which).run();
            }, "CLOSE");
        };

        optionsChip.setOnClickListener(v -> {
            if (listItems.isEmpty()) {
                Toast.makeText(MainActivity.this, "No channels in this list yet", Toast.LENGTH_SHORT).show();
                return;
            }
            int pos = listView.getSelectedItemPosition();
            if (pos < 0) pos = focusedCatalogPos[0];
            if (pos < 0 || pos >= listItems.size()) pos = Math.max(0, listView.getFirstVisiblePosition());
            openCatalogOptions.accept(Math.min(pos, listItems.size() - 1));
        });

        attachTvListLongPressAndLeftNav(listView, null, () -> focusedCatalogPos[0], true, openCatalogOptions);

        sortChip.setOnClickListener(v -> {
            if (isFavouritesScreen) {
                String[] sortLabels = {
                    "📂  By Category (TV Shows → Movies → Live TV)",
                    "Title (A–Z)",
                    "Title (Z–A)"
                };
                String[] sortModes = {FAV_SORT_CATEGORY, FAV_SORT_AZ, FAV_SORT_ZA};
                int curSortIdx = FAV_SORT_CATEGORY.equals(favSortMode[0]) ? 0
                    : (FAV_SORT_ZA.equals(favSortMode[0]) ? 2 : 1);
                ThemeDialogs.showMenu(MainActivity.this, "↕", "Sort My List", sortLabels, curSortIdx, idx -> {
                    String nextMode = sortModes[idx];
                    favSortMode[0] = nextMode;
                    prefs.edit().putString("fav_sort_mode", nextMode).apply();
                    sortChip.setText(favSortChipLabel(nextMode));
                    sortFavouriteRows(listItems, prefs, nextMode);
                    subView.setText(buildFavouritesSubtitle(listItems, prefs));
                    adapter.notifyDataSetChanged();
                    if (!listItems.isEmpty()) listView.setSelection(0);
                }, "CANCEL");
            } else {
                boolean descending = !isSortDescending();
                prefs.edit().putBoolean("sort_descending", descending).apply();
                sortChip.setText(descending ? "↕  Z-A" : "↕  A-Z");
                listItems.sort((a, b) -> compareForSort(a[0], b[0]));
                adapter.notifyDataSetChanged();
            }
        });

        int targetIdx = 0;
        boolean matched = false;
        if (!lastInteractedMediaKey.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                String[] row = listItems.get(i);
                String rowKeyLiveVod = row[2];
                String rowKeySeries = row[2] + "|" + row[0];
                if (("L:" + rowKeyLiveVod).equals(lastInteractedMediaKey)
                        || ("V:" + rowKeyLiveVod).equals(lastInteractedMediaKey)
                        || ("S:" + rowKeySeries).equals(lastInteractedMediaKey)) {
                    targetIdx = i;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched && !lastOpenedVodUrl.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                if (listItems.get(i)[2].equals(lastOpenedVodUrl)) {
                    targetIdx = i;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched && !lastPlayedChannelUrl.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                if (listItems.get(i)[2].equals(lastPlayedChannelUrl)) {
                    targetIdx = i;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched && !lastOpenedSeriesId.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                if (listItems.get(i)[2].equals(lastOpenedSeriesId)) {
                    targetIdx = i;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched && !lastOpenedSeriesName.isEmpty()) {
            for (int i = 0; i < listItems.size(); i++) {
                if (listItems.get(i)[0].equals(lastOpenedSeriesName)) {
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
            boolean adding = !favourites.contains(name);
            setChannelFavourite(name, url, logoUrl, epgStreamId, "", adding);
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
            String[] pair = fetchShortEpgPair(providerServer, providerUser, providerPass, streamId);
            String display;
            if (pair == null || !hasMeaningfulProgram(pair[0])) {
                display = "NOW: Guide unavailable";
            } else {
                display = "NOW: " + pair[0] + "   •   NEXT: " + (pair[1].isEmpty() ? "Unavailable" : pair[1]);
            }
            final String result = display;
            runOnUiThread(() -> {
                if (!isFinishing() && streamId.equals(target.getTag())) target.setText(result);
            });
        });
    }

    private void loadProgrammeDetails(String channelName, String streamId) {
        Dialog loading = ThemeDialogs.showLoading(this, "Programme details", "Loading EPG & catch-up for " + channelName + "…");
        playlistExecutor.execute(() -> {
            String heading = null;
            String problem = null;
            StringBuilder details = new StringBuilder();
            ArrayList<String[]> catchupEntries = new ArrayList<>(); // [label, timeshiftUrl]
            try {
                String credentials = "?username=" + enc(providerUser) + "&password=" + enc(providerPass);
                boolean tryArchive = Boolean.TRUE.equals(channelArchiveSupport.get(streamId));
                JSONArray programmes = null;
                if (tryArchive) {
                    try {
                        String archiveAddr = providerServer + "/player_api.php" + credentials
                            + "&action=get_simple_data_table&stream_id=" + enc(streamId);
                        JSONObject archResp = new JSONObject(httpGet(archiveAddr));
                        programmes = archResp.optJSONArray("epg_listings");
                    } catch (Exception ignored) { }
                }
                if (programmes == null || programmes.length() == 0) {
                    String address = providerServer + "/player_api.php" + credentials
                        + "&action=get_short_epg&stream_id=" + enc(streamId) + "&limit=8";
                    JSONObject response = new JSONObject(httpGet(address));
                    programmes = response.optJSONArray("epg_list");
                    if (programmes == null) programmes = response.optJSONArray("epg");
                    if (programmes == null) programmes = response.optJSONArray("epg_listings");
                }
                if (programmes == null || programmes.length() == 0) {
                    problem = "Your provider returned no EPG listings for this channel. The channel can still play normally, but programme information may not be included in your IPTV subscription.";
                } else {
                    long nowSec = System.currentTimeMillis() / 1000L;
                    java.text.SimpleDateFormat tsFmt = new java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.ROOT);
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
                        long startTs = programme.optLong("start_timestamp", 0L);
                        long stopTs = programme.optLong("stop_timestamp", 0L);
                        if (startTs > 100000000000L) startTs /= 1000L;
                        if (stopTs > 100000000000L) stopTs /= 1000L;
                        boolean hasArchive = programme.optInt("has_archive", 0) == 1 || (tryArchive && startTs > 0 && stopTs > startTs && stopTs < nowSec);
                        if (hasArchive && startTs > 0 && stopTs > startTs && startTs < nowSec && catchupEntries.size() < 25) {
                            long durMin = Math.max(5L, (stopTs - startTs + 59L) / 60L);
                            String startDateArg = tsFmt.format(new java.util.Date(startTs * 1000L));
                            String tsUrl = providerServer + "/timeshift/" + pathPart(providerUser) + "/" + pathPart(providerPass)
                                + "/" + durMin + "/" + startDateArg + "/" + streamId + ".ts";
                            catchupEntries.add(new String[]{start + " • " + programmeTitle, tsUrl, programmeTitle});
                        }
                        if (i >= programmes.length() - 8 || catchupEntries.isEmpty()) {
                            if (details.length() > 0) details.append("\n\n");
                            details.append(programmeTitle).append(hasArchive ? " [Catch-up]" : "");
                            if (!start.isEmpty() || !end.isEmpty()) {
                                details.append("\n").append(start);
                                if (!start.isEmpty() && !end.isEmpty()) details.append(" - ");
                                details.append(end);
                            }
                            if (!description.isEmpty()) details.append("\n").append(description);
                        }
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
                if (!catchupEntries.isEmpty()) {
                    ThemeDialogs.showMessage(MainActivity.this, "ⓘ",
                        dialogTitle == null ? "Programme details" : dialogTitle,
                        message,
                        "↺  CATCH-UP (" + catchupEntries.size() + ")", () -> {
                            String[] cuLabels = new String[catchupEntries.size()];
                            for (int i = 0; i < catchupEntries.size(); i++) cuLabels[i] = catchupEntries.get(i)[0];
                            ThemeDialogs.showMenu(MainActivity.this, "↺", channelName + " Catch-up", cuLabels, -1, idx -> {
                                String[] picked = catchupEntries.get(idx);
                                playDemo(channelName + " (Catch-up: " + picked[2] + ")", picked[1]);
                            }, "CLOSE");
                        },
                        null, null,
                        "CLOSE", null);
                } else {
                    ThemeDialogs.showMessage(MainActivity.this, "ⓘ",
                        dialogTitle == null ? "Programme details" : dialogTitle,
                        message, "CLOSE", null);
                }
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

    private void cancelPendingLiveReconnect() {
        if (liveReconnectHandler != null && liveReconnectRunnable != null) {
            liveReconnectHandler.removeCallbacks(liveReconnectRunnable);
        }
        liveReconnectRunnable = null;
    }

    private boolean isHlsStreamUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains(".m3u8") || lower.contains("/hls/")) return true;
        try {
            String path = Uri.parse(url).getPath();
            return path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8");
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean isBehindLiveWindowError(Throwable throwable) {
        Throwable t = throwable;
        for (int depth = 0; t != null && depth < 10; depth++) {
            if (t instanceof BehindLiveWindowException) return true;
            t = t.getCause();
        }
        return false;
    }

    private boolean isSampleQueueMappingError(Throwable throwable) {
        Throwable t = throwable;
        for (int depth = 0; t != null && depth < 10; depth++) {
            if (t instanceof SampleQueueMappingException) return true;
            String m = t.getMessage();
            if (m != null && (m.contains("SampleQueueMappingException") || m.contains("Unable to bind a sample queue"))) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private String summarizePlaybackErrorReason(PlaybackException error) {
        if (error == null) return "Playback error";
        if (isSampleQueueMappingError(error)) return "HLS track map";
        if (isBehindLiveWindowError(error)) return "Live edge";
        Throwable t = error;
        for (int depth = 0; t != null && depth < 6; depth++) {
            if (t instanceof HttpDataSource.InvalidResponseCodeException) {
                return "HTTP " + ((HttpDataSource.InvalidResponseCodeException) t).responseCode;
            }
            if (t instanceof java.net.UnknownHostException) return "DNS failed";
            if (t instanceof java.net.SocketTimeoutException) return "Timeout";
            if (t instanceof java.net.ConnectException) return "Connect failed";
            if (t instanceof javax.net.ssl.SSLException) return "TLS error";
            if (t instanceof java.io.EOFException || t instanceof java.net.SocketException) return "Connection reset";
            t = t.getCause();
        }
        if (isDecoderOrSurfaceFailure(error)) return "Decoder";
        if (isAudioTrackFailure(error)) return "Audio init";
        int code = error.errorCode;
        if (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) return "Timeout";
        if (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) return "Network failed";
        if (code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return "HTTP error";
        if (code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) return "Not found";
        if (code == PlaybackException.ERROR_CODE_IO_NO_PERMISSION) return "Denied";
        if (code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED) return "IO error";
        if (code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED) return "Stream parse";
        return "Playback error";
    }

    private long computeLiveReconnectBackoffMs(boolean isHls, String reasonTag, int attempt) {
        int n = Math.max(1, attempt);
        boolean socketOrHttpLimit = !isHls
            || (reasonTag != null && (reasonTag.startsWith("HTTP ") || "Connection reset".equals(reasonTag)));
        if (socketOrHttpLimit) {
            // Give 1-connection Xtream servers enough time (~1.8s+) to reap the interrupted socket.
            return Math.min(6000L, 1800L + 1200L * (n - 1));
        }
        return Math.min(4000L, 900L * n);
    }

    private String resolveStreamUserAgent(android.content.SharedPreferences prefs) {
        String key = prefs == null ? "default" : prefs.getString("stream_user_agent", "default");
        if ("vlc".equals(key)) return "VLC/3.0.21 LibVLC/3.0.21";
        if ("tivimate".equals(key)) return "TiviMate/5.1.0";
        if ("exoplayer".equals(key)) return "AndroidXMedia3/1.6.1";
        return "CanadianIPTV/0.4 AndroidTV";
    }

    private void showPlaybackDiagnosticsDialog() {
        StringBuilder sb = new StringBuilder();
        synchronized (recentPlaybackLogs) {
            if (recentPlaybackLogs.isEmpty()) {
                sb.append("No playback events recorded yet in this session.\n\nPlay a Live TV channel first, then check back here after a reconnect or error to inspect the exact HTTP code, timeout, or decoder event.");
            } else {
                ArrayList<String> snap = new ArrayList<>(recentPlaybackLogs);
                int shown = 0;
                for (int i = snap.size() - 1; i >= 0 && shown < 30; i--, shown++) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(snap.get(i));
                }
            }
        }
        ThemeDialogs.showMessage(this, "📊", "Recent Playback Log (Newest First)", sb.toString(),
            "CLOSE", null,
            "CLEAR LOG", () -> {
                synchronized (recentPlaybackLogs) { recentPlaybackLogs.clear(); }
                Toast.makeText(this, "Playback log cleared", Toast.LENGTH_SHORT).show();
            },
            null, null);
    }

    private boolean isAudioTrackFailure(PlaybackException error) {
        if (error == null) return false;
        int code = error.errorCode;
        if (code == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
                || code == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
                || code == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED
                || code == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED) {
            return true;
        }
        Throwable t = error;
        for (int i = 0; t != null && i < 6; i++) {
            if (t instanceof AudioSink.InitializationException || t instanceof AudioSink.ConfigurationException) {
                return true;
            }
            String m = t.getMessage();
            if (m != null && (m.contains("MediaCodecAudioRenderer") || m.contains("AudioTrack init failed"))) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private String buildPlaybackErrorDetail(PlaybackException error) {
        StringBuilder sb = new StringBuilder();
        boolean hasDiag = isAudioTrackFailure(error) && lastAudioTrackDiag != null && !lastAudioTrackDiag.isEmpty();
        if (hasDiag) {
            sb.append("Diag: ").append(lastAudioTrackDiag);
        }
        String msg = error == null ? null : error.getMessage();
        if (msg != null && !msg.trim().isEmpty()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(msg.trim());
        } else if (sb.length() == 0) {
            sb.append("No additional decoder or network details were provided.");
        }
        Throwable c = error == null ? null : error.getCause();
        int depth = 0;
        while (c != null && depth < 3) {
            String cm = c.getMessage();
            if (!(hasDiag && cm != null && cm.contains("AudioTrack init failed:"))) {
                sb.append("\nCause: ").append(c.getClass().getSimpleName());
                if (cm != null && !cm.trim().isEmpty()) {
                    sb.append(": ").append(cm.trim());
                }
            }
            c = c.getCause();
            depth++;
        }
        return sb.toString();
    }

    private static int resolvePreferredOutputSampleRate() {
        try {
            int r = android.media.AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC);
            if (r == 48000 || r == 44100 || r == 96000) return r;
        } catch (Throwable ignored) { }
        return 48000;
    }

    private static final class StereoFoldAudioProcessor extends androidx.media3.common.audio.BaseAudioProcessor {
        @Override protected AudioFormat onConfigure(AudioFormat inputAudioFormat) {
            if (inputAudioFormat != null && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
                    && inputAudioFormat.channelCount > 0 && inputAudioFormat.channelCount != 2) {
                return new AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT);
            }
            return AudioFormat.NOT_SET;
        }

        @Override public void queueInput(java.nio.ByteBuffer inputBuffer) {
            int ch = inputAudioFormat.channelCount;
            int frameBytes = ch * 2;
            int frames = frameBytes > 0 ? inputBuffer.remaining() / frameBytes : 0;
            if (frames <= 0) return;
            java.nio.ByteBuffer out = replaceOutputBuffer(frames * 4);
            int pos = inputBuffer.position();
            for (int i = 0; i < frames; i++) {
                int base = pos + i * frameBytes;
                short left = inputBuffer.getShort(base);
                short right = ch >= 2 ? inputBuffer.getShort(base + 2) : left;
                out.putShort(left);
                out.putShort(right);
            }
            inputBuffer.position(pos + frames * frameBytes);
            out.flip();
        }
    }

    private static final class Normalize48kAudioProcessor implements AudioProcessor {
        private final SonicAudioProcessor sonic = new SonicAudioProcessor();
        private final int targetSampleRateHz;
        private boolean active = false;

        Normalize48kAudioProcessor(int targetSampleRateHz) {
            this.targetSampleRateHz = targetSampleRateHz;
        }

        @Override public AudioFormat configure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException {
            if (targetSampleRateHz > 0 && inputAudioFormat != null && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
                    && inputAudioFormat.sampleRate > 0 && inputAudioFormat.sampleRate != targetSampleRateHz) {
                sonic.setOutputSampleRateHz(targetSampleRateHz);
                AudioFormat out = sonic.configure(inputAudioFormat);
                active = sonic.isActive();
                return out;
            }
            sonic.reset();
            active = false;
            return AudioFormat.NOT_SET;
        }

        @Override public boolean isActive() { return active; }
        @Override public void queueInput(java.nio.ByteBuffer inputBuffer) { if (active) sonic.queueInput(inputBuffer); }
        @Override public void queueEndOfStream() { if (active) sonic.queueEndOfStream(); }
        @Override public java.nio.ByteBuffer getOutput() { return active ? sonic.getOutput() : EMPTY_BUFFER; }
        @Override public boolean isEnded() { return !active || sonic.isEnded(); }
        @Override public void flush() { if (active) sonic.flush(); }
        @Override public void reset() { active = false; sonic.reset(); }
        @Override public long getDurationAfterProcessorApplied(long durationUs) {
            return active ? sonic.getDurationAfterProcessorApplied(durationUs) : durationUs;
        }
    }

    private final class ShieldSafeAudioTrackProvider implements DefaultAudioSink.AudioTrackProvider {
        private int alignFrameBytes(int bytes, int frameBytes) {
            int f = Math.max(2, frameBytes);
            int b = Math.max(f, bytes);
            return ((b + f - 1) / f) * f;
        }

        private android.media.AudioTrack validateTrack(android.media.AudioTrack t, String tag, StringBuilder diag) {
            if (t == null) {
                diag.append(tag).append(":null; ");
                return null;
            }
            int st;
            try {
                st = t.getState();
            } catch (Throwable err) {
                diag.append(tag).append(":stErr=").append(err.getClass().getSimpleName()).append("; ");
                try { t.release(); } catch (Throwable ignored) { }
                return null;
            }
            if (st == android.media.AudioTrack.STATE_INITIALIZED) {
                return t;
            }
            diag.append(tag).append(":state=").append(st).append("; ");
            try { t.release(); } catch (Throwable ignored) { }
            return null;
        }

        private android.media.AudioTrack buildPcmBuilderTrack(
                AudioSink.AudioTrackConfig config,
                android.media.AudioAttributes attrs,
                int bufSize,
                String tag,
                StringBuilder diag) {
            try {
                android.media.AudioFormat fmt = androidx.media3.common.util.Util.getAudioFormat(
                    config.sampleRate, config.channelConfig, config.encoding);
                android.media.AudioTrack.Builder b = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufSize);
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    b.setPerformanceMode(android.media.AudioTrack.PERFORMANCE_MODE_NONE);
                }
                return validateTrack(b.build(), tag, diag);
            } catch (Throwable t) {
                diag.append(tag).append(":").append(t.getClass().getSimpleName());
                if (t.getMessage() != null) diag.append("(").append(t.getMessage()).append(")");
                diag.append("; ");
                return null;
            }
        }

        @SuppressWarnings("deprecation")
        private android.media.AudioTrack buildLegacyStreamMusicTrack(
                AudioSink.AudioTrackConfig config,
                int bufSize,
                String tag,
                StringBuilder diag) {
            try {
                android.media.AudioTrack t = new android.media.AudioTrack(
                    android.media.AudioManager.STREAM_MUSIC,
                    config.sampleRate,
                    config.channelConfig,
                    config.encoding,
                    bufSize,
                    android.media.AudioTrack.MODE_STREAM);
                return validateTrack(t, tag, diag);
            } catch (Throwable t) {
                diag.append(tag).append(":").append(t.getClass().getSimpleName());
                if (t.getMessage() != null) diag.append("(").append(t.getMessage()).append(")");
                diag.append("; ");
                return null;
            }
        }

        private android.media.AudioTrack tryPcmFallbacks(
                AudioSink.AudioTrackConfig config,
                android.media.AudioAttributes safeAttrs,
                int bufSize,
                String prefix,
                StringBuilder diag) {
            android.media.AudioTrack t = buildPcmBuilderTrack(config, safeAttrs, bufSize, prefix + "B1x", diag);
            if (t != null) return t;
            return buildLegacyStreamMusicTrack(config, bufSize, prefix + "L1x", diag);
        }

        @Override public android.media.AudioTrack getAudioTrack(
                AudioSink.AudioTrackConfig config,
                androidx.media3.common.AudioAttributes audioAttributes,
                int audioSessionId) {
            long sinceTeardownMs = SystemClock.elapsedRealtime() - lastAudioTeardownAtMs;
            if (lastAudioTeardownAtMs > 0L && sinceTeardownMs >= 0L && sinceTeardownMs < 65L) {
                try { Thread.sleep(65L - sinceTeardownMs); } catch (InterruptedException ignored) { }
            }

            StringBuilder diag = new StringBuilder();
            diag.append("cfg(").append(config.sampleRate)
                .append(",chCfg=").append(config.channelConfig)
                .append(",enc=").append(config.encoding)
                .append(",buf=").append(config.bufferSize)
                .append(",off=").append(config.offload)
                .append(",sid=").append(audioSessionId).append(") ");

            android.media.AudioTrack primary = null;
            RuntimeException primaryErr = null;
            try {
                primary = DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(
                    config, audioAttributes, audioSessionId);
                primary = validateTrack(primary, "T1", diag);
            } catch (RuntimeException re) {
                primaryErr = re;
                diag.append("T1:").append(re.getClass().getSimpleName());
                if (re.getMessage() != null) diag.append("(").append(re.getMessage()).append(")");
                diag.append("; ");
            }
            if (primary != null) {
                lastAudioTrackDiag = "";
                return primary;
            }

            if (config.offload || !androidx.media3.common.util.Util.isEncodingLinearPcm(config.encoding)) {
                diag.append("devs=").append(describeOutputDevices());
                lastAudioTrackDiag = diag.toString();
                if (primaryErr != null) throw primaryErr;
                throw new UnsupportedOperationException("AudioTrack init failed: " + lastAudioTrackDiag);
            }

            int minBuf = android.media.AudioTrack.getMinBufferSize(
                config.sampleRate, config.channelConfig, config.encoding);
            diag.append("minBuf=").append(minBuf).append(" ");
            int chCount = Math.max(1, Integer.bitCount(config.channelConfig));
            int frameBytes = Math.max(2, androidx.media3.common.util.Util.getPcmFrameSize(config.encoding, chCount));
            int buf1x = minBuf > 0
                ? alignFrameBytes(minBuf, frameBytes)
                : alignFrameBytes(Math.max(16_384, Math.min(config.bufferSize > 0 ? config.bufferSize : 32_768, 32_768)), frameBytes);

            android.media.AudioAttributes safeAttrs = new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_UNKNOWN)
                .build();

            android.media.AudioTrack recovered = tryPcmFallbacks(config, safeAttrs, buf1x, "T2-", diag);
            if (recovered != null) {
                lastAudioTrackDiag = "";
                playbackLog("AUDIO-TRACK RECOVERED " + diag);
                return recovered;
            }

            try { Thread.sleep(150L); } catch (InterruptedException ignored) { }
            recovered = tryPcmFallbacks(config, safeAttrs, buf1x, "T5-", diag);
            if (recovered != null) {
                lastAudioTrackDiag = "";
                playbackLog("AUDIO-TRACK RECOVERED(delay) " + diag);
                return recovered;
            }

            diag.append("devs=").append(describeOutputDevices());
            lastAudioTrackDiag = diag.toString();
            playbackLog("AUDIO-TRACK EXHAUSTED " + lastAudioTrackDiag);
            throw new UnsupportedOperationException("AudioTrack init failed: " + lastAudioTrackDiag);
        }

        private String describeOutputDevices() {
            try {
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(android.content.Context.AUDIO_SERVICE);
                if (am == null) return "none";
                android.media.AudioDeviceInfo[] infos = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS);
                if (infos == null || infos.length == 0) return "empty";
                StringBuilder out = new StringBuilder("[");
                int added = 0;
                for (android.media.AudioDeviceInfo d : infos) {
                    if (d == null) continue;
                    int tp = d.getType();
                    if (tp == 18 || tp == 7) continue;
                    if (added > 0) out.append(",");
                    String name = tp == 9 ? "HDMI" : tp == 10 ? "ARC" : tp == 29 ? "eARC"
                        : tp == 8 ? "BT" : tp == 2 ? "SPK" : tp == 11 ? "USB" : ("T" + tp);
                    out.append(name).append("(r=").append(java.util.Arrays.toString(d.getSampleRates()))
                        .append(",e=").append(java.util.Arrays.toString(d.getEncodings())).append(")");
                    added++;
                    if (added >= 3 || out.length() > 160) break;
                }
                return out.append("]").toString();
            } catch (Throwable t) {
                return "err:" + t.getClass().getSimpleName();
            }
        }
    }

    private boolean isDecoderOrSurfaceFailure(PlaybackException error) {
        if (error == null) return false;
        int code = error.errorCode;
        return code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            || code == PlaybackException.ERROR_CODE_DECODING_FAILED
            || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
            || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
            || code == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
            || code == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED
            || code == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED;
    }

    private void scheduleLiveReconnect(String title, String url, int nextStage, String reasonToast, long delayMs) {
        cancelPendingLiveReconnect();
        final long sessionToken = ++livePlaySessionId;
        releaseActivePlayer(true);
        if (!playerOpen || isFinishing()) return;
        if (reasonToast != null && !reasonToast.isEmpty()) {
            Toast.makeText(MainActivity.this, reasonToast, Toast.LENGTH_SHORT).show();
        }
        if (liveReconnectHandler == null) liveReconnectHandler = new Handler(Looper.getMainLooper());
        liveReconnectRunnable = () -> {
            liveReconnectRunnable = null;
            if (isFinishing() || !playerOpen || playerPausedByLifecycle || sessionToken != livePlaySessionId) {
                return;
            }
            playStreamInternal(title, url, nextStage, 0L, false, 0L, false, true);
        };
        liveReconnectHandler.postDelayed(liveReconnectRunnable, delayMs);
    }

    private void releaseActivePlayer() {
        releaseActivePlayer(false);
    }

    private void releaseActivePlayer(boolean keepReusablePlayer) {
        cancelPendingLiveReconnect();
        stopPlaybackWatchdog();
        stopPlayerOverlayAutoHide();
        stopStatsHudUpdater();
        stopInactivityTimer();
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
            ExoPlayer toStop = activePlayer;
            try {
                long rawDur = toStop.getDuration();
                long pos = toStop.getCurrentPosition();
                long dur = Math.max(rawDur != C.TIME_UNSET && rawDur > 0L ? rawDur : 0L, currentVodExpectedDurMs);
                if (currentPlaybackIsVod && !lastPlayedPlaybackUrl.isEmpty()
                        && !(currentPlaybackCompleted && lastPlayedPlaybackUrl.equals(currentPlaybackCompletedUrl))
                        && dur > 60000L && toStop.isCurrentMediaItemSeekable()) {
                    PlaylistStore.saveVodProgress(
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE),
                        lastPlayedPlaybackUrl,
                        pos,
                        dur,
                        pos >= (long) (dur * 0.92));
                }
            } catch (Exception ignored) { }
            currentPlaybackIsVod = false;
            currentVodExpectedDurMs = 0L;
            activePlayer = null;
            if (activePlayerListener != null) {
                try { toStop.removeListener(activePlayerListener); } catch (Throwable ignored) { }
                activePlayerListener = null;
            }
            if (activeAnalyticsListener != null) {
                try { toStop.removeAnalyticsListener(activeAnalyticsListener); } catch (Throwable ignored) { }
                activeAnalyticsListener = null;
            }
            if (activeFrameMetadataListener != null) {
                try { toStop.clearVideoFrameMetadataListener(activeFrameMetadataListener); } catch (Throwable ignored) { }
                activeFrameMetadataListener = null;
            }
            try {
                toStop.setPlayWhenReady(false);
                toStop.pause();
                toStop.stop();
                toStop.clearMediaItems();
                toStop.clearVideoSurface();
                toStop.setPlaybackParameters(androidx.media3.common.PlaybackParameters.DEFAULT);
            } catch (Throwable ignored) { }
            lastAudioTeardownAtMs = SystemClock.elapsedRealtime();
            if (!keepReusablePlayer) {
                if (persistentPlayer == toStop) {
                    persistentPlayer = null;
                    persistentPlayerProfileKey = "";
                }
                try { toStop.release(); } catch (Throwable ignored) { }
            }
        } else {
            activePlayerListener = null;
            activeAnalyticsListener = null;
            activeFrameMetadataListener = null;
        }
        if (!keepReusablePlayer && persistentPlayer != null) {
            ExoPlayer cached = persistentPlayer;
            persistentPlayer = null;
            persistentPlayerProfileKey = "";
            try {
                cached.setPlayWhenReady(false);
                cached.stop();
                cached.clearMediaItems();
                cached.clearVideoSurface();
                cached.release();
            } catch (Throwable ignored) { }
            lastAudioTeardownAtMs = SystemClock.elapsedRealtime();
        }
        if (activeNativeMediaPlayer != null) {
            android.media.MediaPlayer mpToRelease = activeNativeMediaPlayer;
            try {
                long rawDur = Math.max(0L, mpToRelease.getDuration());
                long pos = Math.max(0L, mpToRelease.getCurrentPosition());
                long dur = Math.max(rawDur, currentVodExpectedDurMs);
                if (currentPlaybackIsVod && !lastPlayedPlaybackUrl.isEmpty()
                        && !(currentPlaybackCompleted && lastPlayedPlaybackUrl.equals(currentPlaybackCompletedUrl))
                        && dur > 60000L) {
                    PlaylistStore.saveVodProgress(
                        getSharedPreferences("canadian_iptv", MODE_PRIVATE),
                        lastPlayedPlaybackUrl,
                        pos,
                        dur,
                        pos >= (long) (dur * 0.92));
                }
            } catch (Exception ignored) { }
            currentPlaybackIsVod = false;
            currentVodExpectedDurMs = 0L;
            activeNativeMediaPlayer = null;
            try { mpToRelease.setDisplay(null); } catch (Throwable ignored) { }
            try { mpToRelease.stop(); } catch (Throwable ignored) { }
            try { mpToRelease.reset(); } catch (Throwable ignored) { }
            try { mpToRelease.release(); } catch (Throwable ignored) { }
            lastAudioTeardownAtMs = SystemClock.elapsedRealtime();
        }
    }

    private void exitPlayerToChannels() {
        exitPlayerToTarget(activeBrowseSection);
    }

    private void exitPlayerToTarget(String targetSection) {
        livePlaySessionId++;
        playerOpen = false;
        lifecycleReleasedInStop = false;
        releaseActivePlayer(true);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (!"SEARCH".equals(targetSection) && !"SERIES_DETAIL".equals(targetSection)) {
            clearSavedSearchState();
        }
        if ("HOME".equals(targetSection)) showHome();
        else if ("GUIDE".equals(targetSection)) showTvGuide();
        else if ("SEARCH".equals(targetSection)) showSearch(savedSearchScope);
        else if ("SETTINGS".equals(targetSection)) showSettings();
        else if ("PROVIDER".equals(targetSection)) showProviderLogin();
        else if ("FREE TV".equals(targetSection)) showLiveTv();
        else if ("FREE VOD".equals(targetSection)) showFreeVod();
        else if ("DEMO".equals(targetSection)) showDemoLiveTv();
        else if ("FAVOURITES".equals(targetSection)) showFavourites();
        else if ("MOVIES".equals(targetSection)) showMovies();
        else if ("SERIES".equals(targetSection)) showSeries();
        else if ("SERIES_DETAIL".equals(targetSection)) {
            if (!lastOpenedSeriesId.isEmpty() && !lastOpenedSeriesName.isEmpty()) {
                loadSeriesEpisodes(lastOpenedSeriesName, lastOpenedSeriesId, lastOpenedSeriesBack);
            } else {
                showSeries();
            }
        } else if ("LIVE TV".equals(targetSection)) {
            if (hasAnyEnabledPlaylist()) showTvGuide();
            else showLiveTv();
        } else if (lastOpenedFreeTv) {
            showLiveTv();
        } else if (hasAnyEnabledPlaylist()) {
            showTvGuide();
        } else {
            showHome();
        }
    }

    private void exitSeriesDetailBack() {
        String target = lastOpenedSeriesBack;
        if ("SEARCH".equals(target)) {
            showSearch(savedSearchScope);
        } else if ("FAVOURITES".equals(target)) {
            showFavourites();
        } else {
            showSeries();
        }
    }

    private boolean isSoftwareDecoder(MediaCodecInfo info) {
        if (info.softwareOnly) return true;
        String name = info.name == null ? "" : info.name.toLowerCase(Locale.ROOT);
        return name.startsWith("c2.android.") || name.startsWith("omx.google.");
    }

    private MediaCodecSelector buildMediaCodecSelector(boolean preferSoftwareVideo) {
        return buildMediaCodecSelector(preferSoftwareVideo, false);
    }

    private MediaCodecSelector buildMediaCodecSelector(boolean preferSoftwareVideo, boolean preferSoftwareAudio) {
        if (!preferSoftwareVideo && !preferSoftwareAudio) return MediaCodecSelector.DEFAULT;
        return (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
            List<MediaCodecInfo> defaults = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            boolean preferSw = (preferSoftwareVideo && MimeTypes.isVideo(mimeType))
                || (preferSoftwareAudio && MimeTypes.isAudio(mimeType));
            if (!preferSw || defaults.isEmpty()) return defaults;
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

    private Handler statsHudHandler;
    private Runnable statsHudRunnable;

    private void stopStatsHudUpdater() {
        if (statsHudHandler != null && statsHudRunnable != null) {
            statsHudHandler.removeCallbacks(statsHudRunnable);
        }
        statsHudRunnable = null;
        statsHudHandler = null;
    }

    private boolean isDescendant(ViewGroup parent, View child) {
        if (parent == null || child == null) return false;
        View current = child;
        while (current != null) {
            if (current == parent) return true;
            if (current.getParent() instanceof View) current = (View) current.getParent();
            else break;
        }
        return false;
    }

    private String formatStatsBitrate(long bps) {
        if (bps <= 0L) return "—";
        if (bps >= 1_000_000L) return String.format(Locale.US, "%.1f Mbps", bps / 1_000_000.0);
        return (bps / 1000L) + " kbps";
    }

    private void showSleepTimerDialog(Runnable onUpdated) {
        stopPlayerOverlayAutoHide();
        String[] labels = {
            "Off (No Sleep Timer)",
            "15 Minutes",
            "30 Minutes",
            "60 Minutes",
            "90 Minutes",
            "120 Minutes"
        };
        int[] mins = {0, 15, 30, 60, 90, 120};
        String[] shortLabels = {"", "15m", "30m", "60m", "90m", "120m"};
        int curIdx = 0;
        if (sleepTimerEndAtMs > System.currentTimeMillis()) {
            for (int i = 1; i < shortLabels.length; i++) {
                if (shortLabels[i].equals(sleepTimerLabel)) { curIdx = i; break; }
            }
        }
        Dialog d = ThemeDialogs.showMenu(this, "⏰", "Sleep Timer", labels, curIdx, idx -> {
            startSleepTimerMinutes(mins[idx], shortLabels[idx]);
            if (onUpdated != null) onUpdated.run();
        }, "CANCEL");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void showTrackSelectionDialog(ExoPlayer player, int trackType, Runnable onUpdated) {
        stopPlayerOverlayAutoHide();
        boolean isText = trackType == C.TRACK_TYPE_TEXT;
        Tracks tracks = player.getCurrentTracks();
        ArrayList<Tracks.Group> matchingGroups = new ArrayList<>();
        ArrayList<Integer> matchingIndices = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        if (isText) labels.add("Off (Disable Subtitles)");
        boolean anySelected = false;
        int checkedIdx = -1;

        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != trackType) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format f = group.getTrackFormat(i);
                boolean selected = group.isTrackSelected(i);
                if (selected) {
                    anySelected = true;
                    checkedIdx = labels.size();
                }
                StringBuilder desc = new StringBuilder();
                if (f.label != null && !f.label.trim().isEmpty()) desc.append(f.label.trim());
                String lang = (f.language != null && !f.language.trim().isEmpty()
                    && !"und".equalsIgnoreCase(f.language.trim()))
                    ? f.language.trim().toUpperCase(Locale.ROOT) : "";
                if (!lang.isEmpty()) {
                    if (desc.length() > 0) desc.append(" (").append(lang).append(")");
                    else desc.append(lang);
                }
                if (desc.length() == 0) {
                    desc.append((isText ? "Subtitle #" : "Audio #") + (matchingGroups.size() + 1));
                }
                if (!isText && f.channelCount > 0) {
                    desc.append(" • ").append(f.channelCount).append("ch");
                }
                if (f.sampleRate > 0 && !isText) {
                    desc.append(" ").append(f.sampleRate / 1000).append("kHz");
                }
                if (f.sampleMimeType != null) {
                    String mimeShort = f.sampleMimeType
                        .replace("audio/", "")
                        .replace("text/", "")
                        .replace("application/", "")
                        .toUpperCase(Locale.ROOT);
                    desc.append(" • ").append(mimeShort);
                }
                if (selected) desc.insert(0, "▶  ");
                matchingGroups.add(group);
                matchingIndices.add(i);
                labels.add(desc.toString());
            }
        }
        if (isText && !anySelected) checkedIdx = 0;

        if (!isText) {
            if (matchingGroups.isEmpty()) {
                Dialog d = ThemeDialogs.showMessage(this, "♫", "Audio Tracks",
                    "No alternate audio tracks were provided by this stream.", "OK", null);
                d.setOnDismissListener(dlg -> {
                    if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                        resetPlayerOverlayAutoHide();
                    }
                });
                return;
            }
            Dialog d = ThemeDialogs.showMenu(this, "♫",
                "Audio Tracks (" + matchingGroups.size() + ")",
                labels.toArray(new String[0]), checkedIdx, idx -> {
                    if (idx >= 0 && idx < matchingGroups.size()) {
                        Tracks.Group grp = matchingGroups.get(idx);
                        int trackIdx = matchingIndices.get(idx);
                        TrackSelectionOverride override =
                            new TrackSelectionOverride(grp.getMediaTrackGroup(), trackIdx);
                        player.setTrackSelectionParameters(
                            player.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(trackType, false)
                                .setOverrideForType(override)
                                .build()
                        );
                    }
                    if (onUpdated != null) onUpdated.run();
                }, "CANCEL");
            d.setOnDismissListener(dlg -> {
                if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                    resetPlayerOverlayAutoHide();
                }
            });
            return;
        }

        final String curUrl = lastPlayedPlaybackUrl == null ? "" : lastPlayedPlaybackUrl;
        final String curTitle = lastPlayedPlaybackTitle == null ? "" : lastPlayedPlaybackTitle;
        final boolean hasExternalActive = activeExternalSub != null && curUrl.equals(activeExternalSubUrl);

        if (matchingGroups.isEmpty() && !hasExternalActive) {
            if (currentPlaybackIsVod) {
                openOpenSubtitlesDialog(player, curTitle, curUrl, onUpdated);
                return;
            }
            Dialog d = ThemeDialogs.showMessagePrimaryFocus(this, "CC", "Subtitles",
                "This stream has no embedded subtitles.\n\nSearch OpenSubtitles v3 manually by movie or TV show title?",
                "🔍  SEARCH OPENSUBTITLES",
                () -> openOpenSubtitlesDialog(player, curTitle, curUrl, onUpdated),
                null, null,
                "CANCEL", null);
            d.setOnDismissListener(dlg -> {
                if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                    resetPlayerOverlayAutoHide();
                }
            });
            return;
        }

        final int trackOptionCount = labels.size();
        final int openSubSearchRow = labels.size();
        labels.add("🌐  Search OpenSubtitles v3…");
        final int syncRow = hasExternalActive ? labels.size() : -1;
        if (hasExternalActive) {
            String offTxt = activeExternalSub.offsetMs == 0
                ? "0.0s"
                : String.format(Locale.US, "%+.1fs", activeExternalSub.offsetMs / 1000.0);
            labels.add("⏱  Subtitle Timing Sync (" + offTxt + ")…");
        }
        final int appearanceRow = labels.size();
        labels.add("Aa  Subtitle Size, Style & Language…");

        Dialog d = ThemeDialogs.showMenu(this, "CC",
            "Subtitles (" + matchingGroups.size() + ")",
            labels.toArray(new String[0]), checkedIdx, idx -> {
                if (idx == 0) {
                    pendingSelectExternalSub = false;
                    player.setTrackSelectionParameters(
                        player.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .build()
                    );
                    if (onUpdated != null) onUpdated.run();
                } else if (idx > 0 && idx < trackOptionCount) {
                    pendingSelectExternalSub = false;
                    int trackPos = idx - 1;
                    Tracks.Group grp = matchingGroups.get(trackPos);
                    int trackIdx = matchingIndices.get(trackPos);
                    TrackSelectionOverride override =
                        new TrackSelectionOverride(grp.getMediaTrackGroup(), trackIdx);
                    player.setTrackSelectionParameters(
                        player.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(override)
                            .build()
                    );
                    if (onUpdated != null) onUpdated.run();
                } else if (idx == openSubSearchRow) {
                    openOpenSubtitlesDialog(player, curTitle, curUrl, onUpdated);
                } else if (syncRow >= 0 && idx == syncRow) {
                    showSubtitleSyncDialog(player, curUrl, onUpdated);
                } else if (idx == appearanceRow) {
                    showSubtitleAppearanceMenu(onUpdated);
                }
            }, "CANCEL");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void showSubtitleAppearanceMenu(Runnable onUpdated) {
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        String prefLang = OpenSubtitlesV3Helper.getLanguageLabel(
            prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng"));
        int textSp = prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_TEXT_SP, 24);
        int styleIdx = Math.max(0, Math.min(OpenSubtitlesV3Helper.STYLE_LABELS.length - 1,
            prefs.getInt(OpenSubtitlesV3Helper.PREF_SUB_STYLE, 0)));
        String[] opts = {
            "🌐  Preferred Language: " + prefLang,
            "Aa  Text Size: " + textSp + " sp",
            "🎨  Style: " + OpenSubtitlesV3Helper.STYLE_LABELS[styleIdx]
        };
        Dialog d = ThemeDialogs.showMenu(this, "Aa", "Subtitle Settings", opts, -1, idx -> {
            if (idx == 0) showSubtitleLanguageDialog(onUpdated);
            else if (idx == 1) showSubtitleSizeDialog(onUpdated);
            else if (idx == 2) showSubtitleStyleDialog(onUpdated);
        }, "CLOSE");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void showSubtitleSyncDialog(ExoPlayer player, String currentUrl, Runnable onUpdated) {
        if (activePlayer != player || !playerOpen || activeExternalSub == null || !currentUrl.equals(activeExternalSubUrl)) {
            return;
        }
        stopPlayerOverlayAutoHide();
        final OpenSubtitlesV3Helper.DownloadedSubtitle curSub = activeExternalSub;
        String offStr = curSub.offsetMs == 0
            ? "0.0s (Default)"
            : String.format(Locale.US, "%+.1fs", curSub.offsetMs / 1000.0);
        String[] opts = {
            "⏪  Earlier  -2.0s",
            "⏪  Earlier  -0.5s",
            "↺   Reset Sync  (0.0s)",
            "⏩  Later    +0.5s",
            "⏩  Later    +2.0s"
        };
        final int[] deltas = {-2000, -500, 0, 500, 2000};
        final boolean[] reopenLoop = {false};
        Dialog d = ThemeDialogs.showMenu(this, "⏱", "Subtitle Sync  •  " + offStr, opts, 2, idx -> {
            int nextOffset = idx == 2 ? 0 : (curSub.offsetMs + deltas[idx]);
            reopenLoop[0] = true;
            applyExternalSubtitleOffset(player, currentUrl, curSub, nextOffset, () -> {
                if (onUpdated != null) onUpdated.run();
                if (playerOpen && activePlayer == player) {
                    showSubtitleSyncDialog(player, currentUrl, onUpdated);
                }
            });
        }, "DONE");
        d.setOnDismissListener(dlg -> {
            if (!reopenLoop[0] && playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void applyExternalSubtitleOffset(ExoPlayer player, String currentUrl,
            OpenSubtitlesV3Helper.DownloadedSubtitle sourceSub, int newOffsetMs, Runnable onDone) {
        subtitleExecutor.execute(() -> {
            try {
                java.io.File cacheDir = new java.io.File(getCacheDir(), "subtitles_v3");
                java.io.File shiftedFile = OpenSubtitlesV3Helper.writeShiftedSubtitleFile(
                    cacheDir,
                    sourceSub.entry.id + "_" + Math.abs(sourceSub.entry.url.hashCode()),
                    sourceSub.rawContent,
                    sourceSub.formatExt,
                    newOffsetMs);
                OpenSubtitlesV3Helper.DownloadedSubtitle shiftedSub =
                    new OpenSubtitlesV3Helper.DownloadedSubtitle(
                        sourceSub.entry, sourceSub.rawContent, sourceSub.formatExt,
                        sourceSub.mimeType, shiftedFile, newOffsetMs);
                runOnUiThread(() -> {
                    if (isFinishing() || !playerOpen || activePlayer != player
                            || !currentUrl.equals(lastPlayedPlaybackUrl)) {
                        return;
                    }
                    attachExternalSubtitleInPlace(player, currentUrl, shiftedSub);
                    Toast.makeText(MainActivity.this,
                        "Subtitle sync: " + String.format(Locale.US, "%+.1fs", newOffsetMs / 1000.0),
                        Toast.LENGTH_SHORT).show();
                    if (onDone != null) onDone.run();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        Toast.makeText(MainActivity.this, "Sync update failed: " + safeError(e), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void attachExternalSubtitleInPlace(ExoPlayer player, String currentUrl,
            OpenSubtitlesV3Helper.DownloadedSubtitle downloaded) {
        if (player == null || !playerOpen || activePlayer != player) return;
        boolean seekable = player.isCurrentMediaItemSeekable();
        long curPos = seekable ? Math.max(0L, player.getCurrentPosition()) : 0L;
        boolean wasPlaying = player.getPlayWhenReady();

        activeExternalSub = downloaded;
        activeExternalSubUrl = currentUrl;
        pendingSelectExternalSub = downloaded != null;

        MediaItem.Builder mib = new MediaItem.Builder().setUri(Uri.parse(currentUrl));
        if (isHlsStreamUrl(currentUrl)) mib.setMimeType(MimeTypes.APPLICATION_M3U8);
        if (downloaded != null) {
            mib.setSubtitleConfigurations(java.util.Collections.singletonList(downloaded.toSubtitleConfiguration()));
        }
        MediaItem updated = mib.build();

        player.setTrackSelectionParameters(
            player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, downloaded == null)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
        );
        if (seekable && curPos > 0L) {
            player.setMediaItem(updated, curPos);
        } else {
            player.setMediaItem(updated);
        }
        player.prepare();
        player.setPlayWhenReady(wasPlaying);
        if (activePlayerView != null) {
            android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
            OpenSubtitlesV3Helper.applySubtitleViewStyle(activePlayerView, prefs, prefs.getInt("screen_margin_dp", 0));
        }
    }

    private void openOpenSubtitlesDialog(ExoPlayer player, String streamTitle, String currentUrl, Runnable onUpdated) {
        stopPlayerOverlayAutoHide();
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        final String prefLang = prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng");

        OpenSubtitlesV3Helper.VideoContext initialCtx;
        if (lastOpenSubQueryOverride != null && currentUrl.equals(lastOpenSubQueryOverrideUrl)) {
            initialCtx = lastOpenSubQueryOverride;
        } else {
            String yearHint = vodYearHintByUrl.get(currentUrl);
            String imdbHint = vodImdbHintByUrl.get(currentUrl);
            boolean seriesHint = Boolean.TRUE.equals(vodSeriesHintByUrl.get(currentUrl));
            initialCtx = OpenSubtitlesV3Helper.parseContext(streamTitle, currentUrl, yearHint, imdbHint, seriesHint);
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        TextView matchSummary = text("Searching for " + initialCtx.displaySummary() + "…", 12, MUTED, false);
        matchSummary.setSingleLine(true);
        matchSummary.setEllipsize(TextUtils.TruncateAt.END);
        content.addView(matchSummary, params(-1, -2));

        HorizontalScrollView actionScroll = new HorizontalScrollView(this);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.setFocusable(false);
        LinearLayout.LayoutParams arp = params(-1, -2);
        arp.topMargin = dp(10);
        content.addView(actionScroll, arp);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionScroll.addView(actionRow, params(-2, -2));

        TextView editSearchBtn = ThemeDialogs.pill(this, "🔍 Edit Search", PANEL_LIGHT, DIVIDER);
        editSearchBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        editSearchBtn.setTextSize(12);
        LinearLayout.LayoutParams abp1 = params(-2, -2);
        abp1.rightMargin = dp(6);
        actionRow.addView(editSearchBtn, abp1);

        TextView switchTitleBtn = ThemeDialogs.pill(this, "⇄ Switch Match", PANEL_LIGHT, DIVIDER);
        switchTitleBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        switchTitleBtn.setTextSize(12);
        switchTitleBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams abp2 = params(-2, -2);
        abp2.rightMargin = dp(6);
        actionRow.addView(switchTitleBtn, abp2);

        TextView filterBtn = ThemeDialogs.pill(this,
            "all".equals(prefLang) ? "🌐 All Langs" : "🌐 " + OpenSubtitlesV3Helper.getLanguageLabel(prefLang),
            PANEL_LIGHT, DIVIDER);
        filterBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        filterBtn.setTextSize(12);
        filterBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams abp3 = params(-2, -2);
        abp3.rightMargin = dp(6);
        actionRow.addView(filterBtn, abp3);

        TextView styleBtn = ThemeDialogs.pill(this, "Aa Style", PANEL_LIGHT, DIVIDER);
        styleBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        styleBtn.setTextSize(12);
        actionRow.addView(styleBtn, params(-2, -2));

        LinearLayout statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.HORIZONTAL);
        statusBox.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sbp = params(-1, -2);
        sbp.topMargin = dp(14);
        content.addView(statusBox, sbp);

        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminate(true);
        spinner.getIndeterminateDrawable().setColorFilter(RED, android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams spp = new LinearLayout.LayoutParams(dp(26), dp(26));
        spp.rightMargin = dp(12);
        statusBox.addView(spinner, spp);

        TextView statusMsg = text("Matching IMDb & querying OpenSubtitles v3…", 13, WHITE, false);
        statusBox.addView(statusMsg, new LinearLayout.LayoutParams(0, -2, 1f));

        ListView resultList = new ListView(this);
        resultList.setDivider(new ColorDrawable(DIVIDER));
        resultList.setDividerHeight(1);
        resultList.setSelector(new ColorDrawable(RED_DARK));
        resultList.setDrawSelectorOnTop(false);
        resultList.setVisibility(View.GONE);
        int maxListPx = Math.max(dp(160), Math.min(dp(250), (int) (getResources().getDisplayMetrics().heightPixels * 0.40f)));
        LinearLayout.LayoutParams lpList = new LinearLayout.LayoutParams(-1, maxListPx);
        lpList.topMargin = dp(10);
        content.addView(resultList, lpList);

        final OpenSubtitlesV3Helper.SearchBundle[] bundleRef = {null};
        final boolean[] prefOnlyFilter = {!"all".equals(prefLang)};
        final boolean[] destroyed = {false};
        final ArrayList<OpenSubtitlesV3Helper.SubtitleEntry> visibleSubs = new ArrayList<>();

        final android.widget.BaseAdapter subAdapter = new android.widget.BaseAdapter() {
            @Override public int getCount() { return visibleSubs.size(); }
            @Override public Object getItem(int position) { return visibleSubs.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row;
                if (convertView instanceof TextView) {
                    row = (TextView) convertView;
                } else {
                    row = text("", 13, WHITE, false);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(12), dp(9), dp(12), dp(9));
                    row.setSingleLine(true);
                    row.setEllipsize(TextUtils.TruncateAt.END);
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(44)));
                }
                OpenSubtitlesV3Helper.SubtitleEntry sub = visibleSubs.get(position);
                boolean isCur = activeExternalSub != null && currentUrl.equals(activeExternalSubUrl)
                    && sub.url.equals(activeExternalSub.entry.url);
                String line = (isCur ? "✓  " : "")
                    + sub.langName
                    + (sub.detailLabel != null && !sub.detailLabel.isEmpty()
                        ? "  •  " + sub.detailLabel
                        : "  •  Track #" + (position + 1));
                row.setText(line);
                row.setTextColor(WHITE);
                row.setTypeface(Typeface.DEFAULT, isCur ? Typeface.BOLD : Typeface.NORMAL);
                row.setBackgroundColor(isCur ? RED_DARK : Color.TRANSPARENT);
                return row;
            }
        };
        resultList.setAdapter(subAdapter);

        final Runnable applyFilterAndRender = () -> {
            OpenSubtitlesV3Helper.SearchBundle b = bundleRef[0];
            if (b == null || destroyed[0]) return;
            spinner.setVisibility(View.GONE);

            if (b.activeMatch != null) {
                String srcNote = b.sourceUsed.isEmpty() ? "" : "  •  " + b.sourceUsed;
                String epNote = (b.queryContext != null && b.queryContext.isSeries && b.queryContext.episode > 0)
                    ? String.format(Locale.US, "  •  S%02dE%02d", b.queryContext.season, b.queryContext.episode) : "";
                matchSummary.setText("Match: " + b.activeMatch.label() + epNote + srcNote);
                matchSummary.setTextColor(GREEN);
            } else {
                matchSummary.setText("Title: " + (b.queryContext != null ? b.queryContext.displaySummary() : streamTitle));
                matchSummary.setTextColor(MUTED);
            }

            if (b.titleMatches.size() > 1) {
                switchTitleBtn.setVisibility(View.VISIBLE);
                switchTitleBtn.setText("⇄ Match (" + b.titleMatches.size() + ")");
            } else {
                switchTitleBtn.setVisibility(View.GONE);
            }

            String curPrefLang = prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng");
            ArrayList<OpenSubtitlesV3Helper.SubtitleEntry> prefMatched = new ArrayList<>();
            ArrayList<OpenSubtitlesV3Helper.SubtitleEntry> otherLangs = new ArrayList<>();
            for (OpenSubtitlesV3Helper.SubtitleEntry s : b.subtitles) {
                if (!"all".equals(curPrefLang) && OpenSubtitlesV3Helper.matchesPreferredLanguage(s.langCode, curPrefLang)) {
                    prefMatched.add(s);
                } else {
                    otherLangs.add(s);
                }
            }
            if (prefOnlyFilter[0] && prefMatched.isEmpty() && !b.subtitles.isEmpty()) {
                prefOnlyFilter[0] = false;
            }
            visibleSubs.clear();
            if ("all".equals(curPrefLang)) {
                visibleSubs.addAll(b.subtitles);
            } else if (prefOnlyFilter[0]) {
                visibleSubs.addAll(prefMatched);
            } else {
                visibleSubs.addAll(prefMatched);
                visibleSubs.addAll(otherLangs);
            }
            subAdapter.notifyDataSetChanged();

            if (!"all".equals(curPrefLang) && !b.subtitles.isEmpty()) {
                filterBtn.setVisibility(View.VISIBLE);
                filterBtn.setText(prefOnlyFilter[0]
                    ? "🌐 " + OpenSubtitlesV3Helper.getLanguageLabel(curPrefLang) + " (" + prefMatched.size() + ")"
                    : "🌐 All (" + b.subtitles.size() + ")");
            } else {
                filterBtn.setVisibility(View.GONE);
            }

            if (visibleSubs.isEmpty()) {
                resultList.setVisibility(View.GONE);
                statusBox.setVisibility(View.VISIBLE);
                statusMsg.setText(b.errorMessage != null && !b.errorMessage.isEmpty()
                    ? b.errorMessage
                    : "No OpenSubtitles v3 entries found for this title.");
                editSearchBtn.requestFocus();
            } else {
                statusBox.setVisibility(View.GONE);
                resultList.setVisibility(View.VISIBLE);
                resultList.requestFocus();
            }
        };

        final Dialog dialog = ThemeDialogs.showCustom(this, "🌐", "OpenSubtitles v3",
            "ZERO-LOGIN", content, "CLOSE", dlg -> {
                destroyed[0] = true;
                if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                    resetPlayerOverlayAutoHide();
                }
            }, editSearchBtn);

        final java.util.function.BiConsumer<OpenSubtitlesV3Helper.VideoContext, String> runSearch = (queryCtx, explicitImdb) -> {
            spinner.setVisibility(View.VISIBLE);
            statusBox.setVisibility(View.VISIBLE);
            resultList.setVisibility(View.GONE);
            matchSummary.setText("Searching OpenSubtitles v3 for " + queryCtx.displaySummary() + "…");
            matchSummary.setTextColor(MUTED);
            statusMsg.setText("Matching IMDb & fetching available tracks…");
            final String searchPrefLang = prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng");

            subtitleExecutor.execute(() -> {
                OpenSubtitlesV3Helper.SearchBundle bundle = OpenSubtitlesV3Helper.searchOpenSubtitles(
                    queryCtx, searchPrefLang, providerServer, providerUser, providerPass, explicitImdb);
                runOnUiThread(() -> {
                    if (destroyed[0] || isFinishing() || !playerOpen || activePlayer != player
                            || !currentUrl.equals(lastPlayedPlaybackUrl)) {
                        return;
                    }
                    bundleRef[0] = bundle;
                    if (bundle.errorMessage == null && !bundle.subtitles.isEmpty()) {
                        lastOpenSubBundle = bundle;
                        lastOpenSubBundleUrl = currentUrl;
                    }
                    applyFilterAndRender.run();
                });
            });
        };

        filterBtn.setOnClickListener(v -> {
            if (bundleRef[0] == null || bundleRef[0].subtitles.isEmpty()) return;
            prefOnlyFilter[0] = !prefOnlyFilter[0];
            applyFilterAndRender.run();
        });

        styleBtn.setOnClickListener(v -> showSubtitleAppearanceMenu(() -> {
            if (!destroyed[0]) {
                prefOnlyFilter[0] = !"all".equals(prefs.getString(OpenSubtitlesV3Helper.PREF_SUB_LANG, "eng"));
                applyFilterAndRender.run();
            }
            if (onUpdated != null) onUpdated.run();
        }));

        editSearchBtn.setOnClickListener(v -> {
            OpenSubtitlesV3Helper.VideoContext baseCtx =
                bundleRef[0] != null && bundleRef[0].queryContext != null ? bundleRef[0].queryContext : initialCtx;
            dialog.dismiss();
            openOpenSubtitlesEditSearchDialog(player, streamTitle, currentUrl, baseCtx, onUpdated);
        });

        switchTitleBtn.setOnClickListener(v -> {
            OpenSubtitlesV3Helper.SearchBundle curB = bundleRef[0];
            if (curB == null || curB.titleMatches.size() < 2) return;
            String[] mLabels = new String[curB.titleMatches.size()];
            int curMIdx = 0;
            for (int i = 0; i < curB.titleMatches.size(); i++) {
                OpenSubtitlesV3Helper.TitleMatch tm = curB.titleMatches.get(i);
                mLabels[i] = tm.label();
                if (curB.activeMatch != null && tm.imdbId.equalsIgnoreCase(curB.activeMatch.imdbId)) {
                    curMIdx = i;
                }
            }
            ThemeDialogs.showMenu(MainActivity.this, "🎞", "Select Matching Title", mLabels, curMIdx, mIdx -> {
                OpenSubtitlesV3Helper.TitleMatch picked = curB.titleMatches.get(mIdx);
                OpenSubtitlesV3Helper.VideoContext baseCtx =
                    curB.queryContext != null ? curB.queryContext : initialCtx;
                lastOpenSubQueryOverride = baseCtx.withQuery(picked.name, picked.year,
                    "series".equalsIgnoreCase(picked.type), baseCtx.season, baseCtx.episode, picked.imdbId);
                lastOpenSubQueryOverrideUrl = currentUrl;
                lastOpenSubBundle = null;
                lastOpenSubBundleUrl = "";
                runSearch.accept(lastOpenSubQueryOverride, picked.imdbId);
            }, "CANCEL");
        });

        resultList.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= visibleSubs.size()) return;
            OpenSubtitlesV3Helper.SubtitleEntry chosen = visibleSubs.get(pos);
            resultList.setVisibility(View.GONE);
            statusBox.setVisibility(View.VISIBLE);
            spinner.setVisibility(View.VISIBLE);
            statusMsg.setText("Downloading " + chosen.langName + " subtitle…");

            subtitleExecutor.execute(() -> {
                try {
                    OpenSubtitlesV3Helper.DownloadedSubtitle downloaded =
                        OpenSubtitlesV3Helper.downloadSubtitleToCache(MainActivity.this, chosen, 0);
                    runOnUiThread(() -> {
                        if (isFinishing() || !playerOpen || activePlayer != player
                                || !currentUrl.equals(lastPlayedPlaybackUrl)) {
                            return;
                        }
                        if (dialog.isShowing()) dialog.dismiss();
                        attachExternalSubtitleInPlace(player, currentUrl, downloaded);
                        Toast.makeText(MainActivity.this,
                            "Subtitle loaded: " + chosen.langName, Toast.LENGTH_SHORT).show();
                        if (onUpdated != null) onUpdated.run();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (destroyed[0] || isFinishing()) return;
                        spinner.setVisibility(View.GONE);
                        resultList.setVisibility(View.VISIBLE);
                        statusBox.setVisibility(View.GONE);
                        Toast.makeText(MainActivity.this,
                            "Download failed: " + safeError(e), Toast.LENGTH_LONG).show();
                    });
                }
            });
        });

        if (lastOpenSubBundle != null && currentUrl.equals(lastOpenSubBundleUrl) && lastOpenSubBundle.errorMessage == null) {
            bundleRef[0] = lastOpenSubBundle;
            applyFilterAndRender.run();
        } else {
            runSearch.accept(initialCtx, initialCtx.imdbId);
        }
    }

    private void openOpenSubtitlesEditSearchDialog(ExoPlayer player, String streamTitle, String currentUrl,
            OpenSubtitlesV3Helper.VideoContext curCtx, Runnable onUpdated) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);

        form.addView(text("Movie or TV Show Title", 12, MUTED, true), params(-1, -2));
        EditText titleInput = inputField("e.g. Inception");
        titleInput.setText(curCtx.cleanTitle.isEmpty() ? streamTitle : curCtx.cleanTitle);
        LinearLayout.LayoutParams tip = params(-1, 44);
        tip.topMargin = dp(4);
        form.addView(titleInput, tip);

        LinearLayout numRow = new LinearLayout(this);
        numRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams nrp = params(-1, -2);
        nrp.topMargin = dp(10);
        form.addView(numRow, nrp);

        LinearLayout yearCol = new LinearLayout(this);
        yearCol.setOrientation(LinearLayout.VERTICAL);
        yearCol.addView(text("Year (opt)", 11, MUTED, true), params(-1, -2));
        EditText yearInput = inputField("2010");
        yearInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (curCtx.year > 0) yearInput.setText(String.valueOf(curCtx.year));
        LinearLayout.LayoutParams yip = params(-1, 44);
        yip.topMargin = dp(4);
        yearCol.addView(yearInput, yip);
        LinearLayout.LayoutParams c1p = new LinearLayout.LayoutParams(0, -2, 1f);
        c1p.rightMargin = dp(8);
        numRow.addView(yearCol, c1p);

        LinearLayout seasonCol = new LinearLayout(this);
        seasonCol.setOrientation(LinearLayout.VERTICAL);
        seasonCol.addView(text("Season (TV)", 11, MUTED, true), params(-1, -2));
        EditText seasonInput = inputField("1");
        seasonInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (curCtx.isSeries) seasonInput.setText(String.valueOf(Math.max(1, curCtx.season)));
        LinearLayout.LayoutParams sip = params(-1, 44);
        sip.topMargin = dp(4);
        seasonCol.addView(seasonInput, sip);
        LinearLayout.LayoutParams c2p = new LinearLayout.LayoutParams(0, -2, 1f);
        c2p.rightMargin = dp(8);
        numRow.addView(seasonCol, c2p);

        LinearLayout epCol = new LinearLayout(this);
        epCol.setOrientation(LinearLayout.VERTICAL);
        epCol.addView(text("Episode (TV)", 11, MUTED, true), params(-1, -2));
        EditText epInput = inputField("1");
        epInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (curCtx.isSeries && curCtx.episode > 0) epInput.setText(String.valueOf(curCtx.episode));
        LinearLayout.LayoutParams eip = params(-1, 44);
        eip.topMargin = dp(4);
        epCol.addView(epInput, eip);
        numRow.addView(epCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView searchBtn = ThemeDialogs.pill(this, "🔍  SEARCH OPENSUBTITLES", RED_DARK, RED);
        LinearLayout.LayoutParams sbp = params(-1, 44);
        sbp.topMargin = dp(14);
        form.addView(searchBtn, sbp);

        final boolean[] launchedSearch = {false};
        Dialog editDlg = ThemeDialogs.showCustom(this, "🔍", "Edit OpenSubtitles Search",
            "MOVIE OR TV EPISODE", form, "CANCEL", dlg -> {
                if (!launchedSearch[0] && playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                    resetPlayerOverlayAutoHide();
                }
            }, titleInput);

        searchBtn.setOnClickListener(v -> {
            String newTitle = titleInput.getText() == null ? "" : titleInput.getText().toString().trim();
            if (newTitle.isEmpty()) {
                Toast.makeText(MainActivity.this, "Enter a title to search", Toast.LENGTH_SHORT).show();
                return;
            }
            int newYear = 0;
            try {
                String ys = yearInput.getText() == null ? "" : yearInput.getText().toString().trim();
                if (!ys.isEmpty()) newYear = Integer.parseInt(ys);
            } catch (Exception ignored) { }
            int newSeason = 0;
            int newEp = 0;
            try {
                String ss = seasonInput.getText() == null ? "" : seasonInput.getText().toString().trim();
                String es = epInput.getText() == null ? "" : epInput.getText().toString().trim();
                if (!es.isEmpty()) {
                    newEp = Math.max(1, Integer.parseInt(es));
                    newSeason = ss.isEmpty() ? 1 : Math.max(0, Integer.parseInt(ss));
                }
            } catch (Exception ignored) { }
            boolean isTv = newEp > 0;
            launchedSearch[0] = true;
            lastOpenSubQueryOverride = curCtx.withQuery(newTitle, newYear, isTv, newSeason, newEp, "");
            lastOpenSubQueryOverrideUrl = currentUrl;
            lastOpenSubBundle = null;
            lastOpenSubBundleUrl = "";
            editDlg.dismiss();
            openOpenSubtitlesDialog(player, streamTitle, currentUrl, onUpdated);
        });
    }

    private void showDecoderFormatDialog(ExoPlayer player, String title, String currentUrl,
            int recoveryStage, boolean compatMode, boolean isVod, long expectedDurMs, Runnable onUpdated) {
        stopPlayerOverlayAutoHide();
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        boolean seekable = player.isCurrentMediaItemSeekable()
            && player.getDuration() > 0 && player.getDuration() != C.TIME_UNSET;
        long resumePos = seekable ? Math.max(0L, player.getCurrentPosition()) : 0L;

        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> actions = new ArrayList<>();

        labels.add(compatMode
            ? "⚡  Switch Stream to Hardware Decoder (SurfaceView)"
            : "🛡  Switch Stream to Compatibility Decoder (SW + TextureView)");
        actions.add(() -> playStreamInternal(title, currentUrl, compatMode ? 1 : 2, resumePos, isVod, expectedDurMs, true));

        labels.add("🎬  Switch Stream to Native System Player (MediaPlayer)");
        actions.add(() -> playWithNativeMediaPlayer(title, currentUrl, resumePos, isVod, expectedDurMs, false));

        String tsUrl = PlaylistStore.rewriteLiveOutputFormat(currentUrl, "ts");
        String m3u8Url = PlaylistStore.rewriteLiveOutputFormat(currentUrl, "m3u8");
        if (!isVod && !tsUrl.equals(m3u8Url)) {
            boolean isHls = currentUrl.equals(m3u8Url);
            labels.add("📺  Live Format: MPEG-TS (.ts)" + (!isHls ? " [Active]" : ""));
            actions.add(() -> {
                prefs.edit().putString("live_output_format", "ts")
                    .putLong("live_catalog_saved_at", 0L).apply();
                for (PlaylistStore.PlaylistSource s : playlists) {
                    if (s != null && s.isXtream()) s.outputFormat = "ts";
                }
                syncActiveCredentialsFromPlaylists(prefs, true);
                invalidateRuntimeCatalogCaches();
                if (!currentUrl.equals(tsUrl)) playStreamInternal(title, tsUrl, recoveryStage, 0L, false, 0L, false);
            });
            labels.add("📺  Live Format: HLS (.m3u8)" + (isHls ? " [Active]" : ""));
            actions.add(() -> {
                prefs.edit().putString("live_output_format", "m3u8")
                    .putLong("live_catalog_saved_at", 0L).apply();
                for (PlaylistStore.PlaylistSource s : playlists) {
                    if (s != null && s.isXtream()) s.outputFormat = "m3u8";
                }
                syncActiveCredentialsFromPlaylists(prefs, true);
                invalidateRuntimeCatalogCaches();
                if (!currentUrl.equals(m3u8Url)) playStreamInternal(title, m3u8Url, recoveryStage, 0L, false, 0L, false);
            });
        }

        boolean defaultCompat = prefs.getBoolean("default_compat_decoder", false);
        labels.add("⚙  Default Decoder Preference: " + (defaultCompat ? "Compatibility (SW)" : "Hardware (Auto)"));
        actions.add(() -> {
            boolean nextCompat = !defaultCompat;
            prefs.edit().putBoolean("default_compat_decoder", nextCompat).apply();
            Toast.makeText(this, "Default decoder set to " + (nextCompat ? "Compatibility (SW)" : "Hardware"), Toast.LENGTH_SHORT).show();
            if (onUpdated != null) onUpdated.run();
        });

        boolean afr = prefs.getBoolean("auto_frame_rate", true);
        labels.add("🎞  Auto Frame Rate (AFR): " + (afr ? "ON" : "OFF"));
        actions.add(() -> {
            boolean nextAfr = !afr;
            prefs.edit().putBoolean("auto_frame_rate", nextAfr).apply();
            try {
                player.setVideoChangeFrameRateStrategy(
                    nextAfr
                        ? C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                        : C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                );
            } catch (Throwable ignored) { }
            Toast.makeText(this, "Auto Frame Rate: " + (nextAfr ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
            if (onUpdated != null) onUpdated.run();
        });

        Dialog d = ThemeDialogs.showMenu(this, "⚙", "Decoder & Stream Format",
            labels.toArray(new String[0]), 0, idx -> actions.get(idx).run(), "CLOSE");
        d.setOnDismissListener(dlg -> {
            if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                resetPlayerOverlayAutoHide();
            }
        });
    }

    private void advanceOrCompletePlayback(String currentUrl, long curPos, long knownDurMs, boolean isVod, boolean userInitiated) {
        if (!isVod) {
            exitPlayerToChannels();
            return;
        }
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        String targetUrl = currentUrl == null ? "" : currentUrl;
        long saveDur = knownDurMs > 0L ? knownDurMs : 60000L;
        if (!targetUrl.isEmpty()) {
            if (!userInitiated) {
                currentPlaybackCompleted = true;
                currentPlaybackCompletedUrl = targetUrl;
                PlaylistStore.markVodWatched(prefs, targetUrl, true, saveDur);
            } else if (curPos > 0L && saveDur > 60000L) {
                currentPlaybackCompleted = true;
                currentPlaybackCompletedUrl = targetUrl;
                PlaylistStore.saveVodProgress(prefs, targetUrl, curPos, saveDur, curPos >= (long) (saveDur * 0.92));
            }
        }
        int nextIdx = currentSeriesEpisodeIndex + 1;
        if (nextIdx >= 0 && nextIdx < currentSeriesEpisodes.size()) {
            String[] nextEp = currentSeriesEpisodes.get(nextIdx);
            currentSeriesEpisodeIndex = nextIdx;
            long nextDurMs = 0L;
            if (nextEp.length > 5 && nextEp[5] != null && !nextEp[5].isEmpty()) {
                try { nextDurMs = Long.parseLong(nextEp[5]); } catch (Exception ignored) { }
            }
            String nextTitle = nextEp.length > 4 && !nextEp[4].isEmpty() ? nextEp[4]
                : (nextEp.length > 0 ? nextEp[0] : lastPlayedPlaybackTitle);
            Toast.makeText(this, "▶  Next Episode: " + nextTitle, Toast.LENGTH_SHORT).show();
            playVodStreamWithSeek(nextTitle, nextEp[2], 0, 0L, nextDurMs, true);
            return;
        }
        if (!currentSeriesEpisodes.isEmpty() && !userInitiated) {
            Toast.makeText(this, "✓  Series playback completed", Toast.LENGTH_SHORT).show();
        }
        exitPlayerToChannels();
    }

    private void playDemo(String title, String url) {
        playDemo(title, url, 0);
    }

    private void playDemo(String title, String url, int recoveryStage) {
        playDemoWithSeek(title, url, recoveryStage, 0L);
    }

    private void playDemoWithSeek(String title, String url, int recoveryStage, long resumeSeekMs) {
        playStreamInternal(title, url, recoveryStage, resumeSeekMs, false, 0L, false);
    }

    private void playVodStreamWithSeek(String title, String url, int recoveryStage, long resumeSeekMs,
            long expectedDurMs, boolean keepSeriesQueue) {
        playStreamInternal(title, url, recoveryStage, resumeSeekMs, true, expectedDurMs, keepSeriesQueue);
    }

    private void playStreamInternal(String title, String url, int recoveryStage, long resumeSeekMs,
            final boolean isVod, final long expectedDurMs, boolean keepSeriesQueue) {
        playStreamInternal(title, url, recoveryStage, resumeSeekMs, isVod, expectedDurMs, keepSeriesQueue, false);
    }

    private void playStreamInternal(String title, String url, int recoveryStage, long resumeSeekMs,
            final boolean isVod, final long expectedDurMs, boolean keepSeriesQueue, boolean isReconnect) {
        cancelPendingLiveReconnect();
        lifecycleReleasedInStop = false;
        final long sessionToken = ++livePlaySessionId;
        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        boolean defaultCompatPref = prefs.getBoolean("default_compat_decoder", false);
        final boolean compatMode = recoveryStage >= 2 || (recoveryStage == 0 && defaultCompatPref);
        final String modeName = compatMode ? "compat(texture+sw)"
            : (recoveryStage == 1 ? "retry(surface+hw)" : "normal(surface+hw)");
        final String streamTitle = title == null ? "" : title;
        final String currentUrl = url == null ? "" : url;
        if (!isReconnect && (recoveryStage == 0 || !currentUrl.equals(lastLiveReconnectUrl))) {
            liveAutoReconnectAttempts = 0;
            liveSessionReconnectTotal = 0;
            safeAudioModeForUrl = false;
            audioRecoveryAttemptsForUrl = 0;
            lastAudioTrackDiag = "";
        }
        if (!currentUrl.equals(activeExternalSubUrl)) {
            activeExternalSub = null;
            activeExternalSubUrl = "";
            pendingSelectExternalSub = false;
        }
        if (!currentUrl.equals(lastOpenSubBundleUrl)) {
            lastOpenSubBundle = null;
            lastOpenSubBundleUrl = "";
        }
        if (!currentUrl.equals(lastOpenSubQueryOverrideUrl)) {
            lastOpenSubQueryOverride = null;
            lastOpenSubQueryOverrideUrl = "";
        }
        final boolean useSafeAudio = safeAudioModeForUrl || recoveryStage >= 2;
        final int primaryRateHz = resolvePreferredOutputSampleRate();
        final int targetSampleRateHz = audioRecoveryAttemptsForUrl >= 2
            ? 0
            : (audioRecoveryAttemptsForUrl == 1 ? (primaryRateHz == 48000 ? 44100 : 48000) : primaryRateHz);
        final String requestedProfileKey = compatMode + ":" + useSafeAudio + ":" + targetSampleRateHz + ":" + isVod;
        String fmtTag = (isHlsStreamUrl(currentUrl) || hlsDisableChunklessUrls.contains(currentUrl)) ? "HLS" : "TS";
        playbackLog("PLAY start title=" + title + " vod=" + isVod + " fmt=" + fmtTag + " mode=" + modeName
            + " seekMs=" + resumeSeekMs + " reconnect=" + isReconnect
            + " attempt=" + liveAutoReconnectAttempts + " totalReconnects=" + liveSessionReconnectTotal
            + " reuseMatch=" + (persistentPlayer != null && requestedProfileKey.equals(persistentPlayerProfileKey)));
        releaseActivePlayer(persistentPlayer != null && requestedProfileKey.equals(persistentPlayerProfileKey));
        currentPlaybackIsVod = isVod;
        currentVodExpectedDurMs = expectedDurMs;
        currentPlaybackCompleted = false;
        currentPlaybackCompletedUrl = "";
        if (!keepSeriesQueue) {
            currentSeriesEpisodes.clear();
            currentSeriesEpisodeIndex = -1;
        }
        lastLiveReconnectUrl = currentUrl;
        lastPlayedPlaybackTitle = streamTitle;
        lastPlayedPlaybackUrl = currentUrl;
        if (isVod) {
            lastOpenedVodUrl = currentUrl;
            if (!keepSeriesQueue) lastInteractedMediaKey = "V:" + currentUrl;
            prefs.edit().putString("last_opened_vod_url", currentUrl).apply();
        } else {
            lastInteractedMediaKey = "L:" + currentUrl;
            lastPlayedChannelName = streamTitle;
            lastPlayedChannelUrl = currentUrl;
            prefs.edit()
                .putString("last_played_name", lastPlayedChannelName)
                .putString("last_played_url", currentUrl)
                .apply();
            if (recoveryStage == 0 && !isReconnect) recordRecentChannel(lastPlayedChannelName, currentUrl);
        }

        // Keep hardware acceleration as the normal path unless user opted into Compatibility,
        // and switch to TextureView + software-preferred video decoding on stall/compat mode.
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override
            protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(
                    android.content.Context context,
                    boolean enableFloatOutput,
                    boolean enableAudioTrackPlaybackParams) {
                androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider bufferProvider =
                    new androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
                        .setMinPcmBufferDurationUs(useSafeAudio ? 150_000 : 200_000)
                        .setMaxPcmBufferDurationUs(400_000)
                        .build();
                AudioProcessor[] processors = useSafeAudio
                    ? new AudioProcessor[]{ new StereoFoldAudioProcessor(), new Normalize48kAudioProcessor(targetSampleRateHz) }
                    : new AudioProcessor[]{ new Normalize48kAudioProcessor(targetSampleRateHz) };
                DefaultAudioSink.Builder builder = (useSafeAudio
                    ? new DefaultAudioSink.Builder().setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                    : new DefaultAudioSink.Builder(context))
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(!useSafeAudio && enableAudioTrackPlaybackParams)
                    .setAudioProcessors(processors)
                    .setAudioTrackBufferSizeProvider(bufferProvider)
                    .setAudioTrackProvider(new ShieldSafeAudioTrackProvider());
                return builder.build();
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(buildMediaCodecSelector(compatMode, useSafeAudio));
        DefaultHttpDataSource.Factory httpDataSourceFactory = new DefaultHttpDataSource.Factory()
            .setUserAgent(resolveStreamUserAgent(prefs))
            .setConnectTimeoutMs(isVod ? 20000 : 12000)
            .setReadTimeoutMs(isVod ? 20000 : 12000)
            .setAllowCrossProtocolRedirects(true)
            .setKeepPostFor302Redirects(true);
        final int tsFlags = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
            | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            | DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS;
        DefaultExtractorsFactory extractorsFactory = new DefaultExtractorsFactory()
            .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
            .setTsExtractorFlags(tsFlags)
            .setTsExtractorTimestampSearchBytes(isVod ? 2 * 1024 * 1024 : TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES);
        LoadErrorHandlingPolicy liveAwareErrorPolicy = new DefaultLoadErrorHandlingPolicy() {
            @Override public int getMinimumLoadableRetryCount(int dataType) {
                if (!isVod && dataType == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE) {
                    // Prevent ProgressiveMediaPeriod from silently re-fetching byte 0 (Xtream
                    // pre-buffer loop) on mid-stream disconnect; reconnect cleanly instead.
                    return 0;
                }
                return super.getMinimumLoadableRetryCount(dataType);
            }

            @Override public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
                if (!isVod) {
                    String errDesc = loadErrorInfo.exception == null ? "null"
                        : (loadErrorInfo.exception.getClass().getSimpleName()
                            + (loadErrorInfo.exception instanceof HttpDataSource.InvalidResponseCodeException
                                ? (" HTTP " + ((HttpDataSource.InvalidResponseCodeException) loadErrorInfo.exception).responseCode)
                                : ""));
                    playbackLog("LOAD_ERROR dt=" + (loadErrorInfo.mediaLoadData != null ? loadErrorInfo.mediaLoadData.dataType : -1)
                        + " cnt=" + loadErrorInfo.errorCount + " " + errDesc);
                    if (isBehindLiveWindowError(loadErrorInfo.exception)) {
                        return C.TIME_UNSET;
                    }
                    if (loadErrorInfo.mediaLoadData != null
                            && loadErrorInfo.mediaLoadData.dataType == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE) {
                        return C.TIME_UNSET;
                    }
                    if (loadErrorInfo.exception instanceof HttpDataSource.InvalidResponseCodeException) {
                        int code = ((HttpDataSource.InvalidResponseCodeException) loadErrorInfo.exception).responseCode;
                        if (code == 404 || code == 410) {
                            return C.TIME_UNSET;
                        }
                    }
                    return loadErrorInfo.errorCount <= 3
                        ? Math.min(1500L, Math.max(300L, (loadErrorInfo.errorCount - 1) * 500L))
                        : C.TIME_UNSET;
                }
                return super.getRetryDelayMsFor(loadErrorInfo);
            }
        };
        DefaultDataSource.Factory dataSourceFactory = new DefaultDataSource.Factory(this, httpDataSourceFactory);
        DefaultMediaSourceFactory mediaSourceFactory = new DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(liveAwareErrorPolicy);
        androidx.media3.exoplayer.DefaultLoadControl loadControl = isVod
            ? new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 60000, 2500, 10000)
                .build()
            : new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(6000, 20000, 1500, 3500)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(useSafeAudio ? C.AUDIO_CONTENT_TYPE_UNKNOWN : C.AUDIO_CONTENT_TYPE_MOVIE)
            .build();
        ExoPlayer player;
        if (persistentPlayer != null && requestedProfileKey.equals(persistentPlayerProfileKey)) {
            player = persistentPlayer;
            player.setAudioAttributes(audioAttributes, true);
            player.setPlaybackParameters(androidx.media3.common.PlaybackParameters.DEFAULT);
            playbackLog("PLAYER reusing persistent ExoPlayer profile=" + requestedProfileKey);
        } else {
            if (persistentPlayer != null) {
                try { persistentPlayer.release(); } catch (Throwable ignored) { }
                persistentPlayer = null;
                persistentPlayerProfileKey = "";
                lastAudioTeardownAtMs = SystemClock.elapsedRealtime();
            }
            player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();
            persistentPlayer = player;
            persistentPlayerProfileKey = requestedProfileKey;
        }
        player.setTrackSelectionParameters(
            player.getTrackSelectionParameters().buildUpon()
                .clearOverrides()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setMaxAudioChannelCount(useSafeAudio ? 2 : Integer.MAX_VALUE)
                .build());
        player.setPlayWhenReady(true);
        boolean autoFrameRate = prefs.getBoolean("auto_frame_rate", true) && !useSafeAudio && !compatMode;
        try {
            player.setVideoChangeFrameRateStrategy(
                autoFrameRate
                    ? C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                    : C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            );
        } catch (Throwable ignored) { }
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
        OpenSubtitlesV3Helper.applySubtitleViewStyle(playerView, prefs, prefs.getInt("screen_margin_dp", 0));
        frame.addView(playerView, new FrameLayout.LayoutParams(-1, -1));

        final AtomicLong lastCallbackFrameAt = new AtomicLong(0L);
        final AtomicLong callbackFrameCount = new AtomicLong(0L);
        final boolean[] firstFrameRendered = {false};
        final String[] videoDecoderName = {"none"};
        final String[] audioDecoderName = {"none"};
        final int[] lastVideoSize = {0, 0};
        final int[] lastSurfaceSize = {0, 0};
        final float[] lastVideoFps = {0f};
        final long[] lastBandwidthEstimateBps = {0L};

        // Top-left transparent Stream Stats HUD
        int overscanDp = prefs.getInt("screen_margin_dp", 0);
        int overscanPx = dp(overscanDp);
        LinearLayout statsHud = new LinearLayout(this);
        statsHud.setOrientation(LinearLayout.VERTICAL);
        statsHud.setFocusable(false);
        statsHud.setClickable(false);
        statsHud.setPadding(dp(12), dp(8), dp(14), dp(9));
        GradientDrawable statsBg = round(Color.argb(195, 13, 16, 22), 8);
        statsBg.setStroke(dp(1), Color.argb(130, 220, 48, 58));
        statsHud.setBackground(statsBg);
        TextView statsTitle = text("STREAM STATS", 10, RED, true);
        statsTitle.setLetterSpacing(0.06f);
        statsHud.addView(statsTitle, params(-2, -2));
        TextView statsBody = text("Loading stream telemetry…", 11, WHITE, false);
        statsBody.setLineSpacing(dp(2), 1.0f);
        LinearLayout.LayoutParams statsBodyLp = params(-2, -2);
        statsBodyLp.topMargin = dp(4);
        statsHud.addView(statsBody, statsBodyLp);
        boolean statsInitiallyVisible = prefs.getBoolean("show_stats_hud", false);
        statsHud.setVisibility(statsInitiallyVisible ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams statsLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        statsLp.setMargins(dp(Math.max(14, overscanDp + 12)), dp(Math.max(12, overscanDp + 10)), dp(14), 0);
        frame.addView(statsHud, statsLp);

        Runnable updateStatsHud = () -> {
            if (activePlayer != player || !playerOpen || statsHud.getVisibility() != View.VISIBLE) return;
            Format vFmt = null;
            Format aFmt = null;
            for (Tracks.Group grp : player.getCurrentTracks().getGroups()) {
                if (!grp.isSelected()) continue;
                for (int i = 0; i < grp.length; i++) {
                    if (!grp.isTrackSelected(i)) continue;
                    Format f = grp.getTrackFormat(i);
                    if (grp.getType() == C.TRACK_TYPE_VIDEO && vFmt == null) vFmt = f;
                    else if (grp.getType() == C.TRACK_TYPE_AUDIO && aFmt == null) aFmt = f;
                }
            }
            int vw = lastVideoSize[0] > 0 ? lastVideoSize[0] : (vFmt != null ? Math.max(0, vFmt.width) : 0);
            int vh = lastVideoSize[1] > 0 ? lastVideoSize[1] : (vFmt != null ? Math.max(0, vFmt.height) : 0);
            float fps = lastVideoFps[0] > 0f ? lastVideoFps[0]
                : (vFmt != null && vFmt.frameRate > 0f ? vFmt.frameRate : 0f);
            String resLine = (vw > 0 && vh > 0)
                ? vw + "×" + vh + (fps > 0f ? String.format(Locale.US, " @ %.2f fps", fps) : "")
                : "Audio / Buffering";
            String vCodec = vFmt != null && vFmt.sampleMimeType != null
                ? vFmt.sampleMimeType.replace("video/", "").toUpperCase(Locale.ROOT)
                + (vFmt.codecs != null ? " (" + vFmt.codecs + ")" : "") : "—";
            String aCodec = aFmt != null && aFmt.sampleMimeType != null
                ? aFmt.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT)
                + (aFmt.channelCount > 0 ? " " + aFmt.channelCount + "ch" : "")
                + (aFmt.sampleRate > 0 ? " " + (aFmt.sampleRate / 1000) + "kHz" : "") : "—";
            String decName = videoDecoderName[0];
            String decLower = decName == null ? "" : decName.toLowerCase(Locale.ROOT);
            boolean sw = compatMode || decLower.startsWith("c2.android.") || decLower.startsWith("omx.google.");
            long trackBitrate = 0L;
            if (vFmt != null && vFmt.bitrate > 0) trackBitrate += vFmt.bitrate;
            if (aFmt != null && aFmt.bitrate > 0) trackBitrate += aFmt.bitrate;
            long effectiveBitrate = trackBitrate > 0L ? trackBitrate : lastBandwidthEstimateBps[0];
            DecoderCounters dc = player.getVideoDecoderCounters();
            if (dc != null) dc.ensureUpdated();
            int rendered = dc == null ? 0 : dc.renderedOutputBufferCount;
            int dropped = dc == null ? 0 : dc.droppedBufferCount;

            statsTitle.setText("STREAM STATS  •  " + (compatMode ? "COMPAT SW" : "HW PATH"));
            statsBody.setText(
                "Video: " + resLine + "  •  " + vCodec + "\n"
                + "Audio: " + aCodec + "\n"
                + "Decoder: " + (decName == null || "none".equals(decName) ? "Initializing…" : decName)
                + " (" + (sw ? "SW" : "HW") + ")\n"
                + "Bitrate: " + formatStatsBitrate(effectiveBitrate)
                + "  •  Dropped: " + dropped + " / Rendered: " + rendered
            );
        };

        Runnable ensureStatsUpdaterState = () -> {
            stopStatsHudUpdater();
            if (activePlayer != player || !playerOpen || statsHud.getVisibility() != View.VISIBLE) return;
            updateStatsHud.run();
            statsHudHandler = new Handler(Looper.getMainLooper());
            statsHudRunnable = new Runnable() {
                @Override public void run() {
                    if (activePlayer != player || !playerOpen || statsHud.getVisibility() != View.VISIBLE) return;
                    updateStatsHud.run();
                    if (statsHudHandler != null) statsHudHandler.postDelayed(this, 1000L);
                }
            };
            statsHudHandler.postDelayed(statsHudRunnable, 1000L);
        };

        // Transparent bottom 2-row quick-access menu triggered by OK button
        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable overlayBg = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.argb(182, 10, 12, 16), Color.argb(238, 10, 12, 16)}
        );
        if (overscanPx > 0) {
            overlayBg.setCornerRadius(dp(10));
            overlayBg.setStroke(dp(1), DIVIDER);
        }
        overlay.setBackground(overlayBg);
        overlay.setClickable(true);
        overlay.setVisibility(View.GONE);

        if (overscanPx == 0) {
            View topAccent = new View(this);
            topAccent.setBackgroundColor(Color.argb(85, 255, 255, 255));
            overlay.addView(topAccent, params(-1, 1));
        }

        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRow.setPadding(dp(18), dp(8), dp(18), dp(4));
        overlay.addView(infoRow, params(-1, -2));

        TextView nowPlayingLabel = text("▶  " + lastPlayedChannelName, 13, WHITE, true);
        nowPlayingLabel.setSingleLine(true);
        nowPlayingLabel.setEllipsize(TextUtils.TruncateAt.END);
        infoRow.addView(nowPlayingLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView infoRightLabel = text("", 10, MUTED, true);
        infoRightLabel.setSingleLine(true);
        infoRow.addView(infoRightLabel, params(-2, -2));

        // Row 1: Primary Playback & Feature Controls
        HorizontalScrollView barScroll = new HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setFocusable(false);
        overlay.addView(barScroll, params(-1, -2));

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setPadding(dp(18), dp(6), dp(18), dp(8));
        barScroll.addView(barRow, params(-2, -2));

        int navRest = Color.argb(190, 28, 34, 44);
        int navStroke = Color.argb(80, 255, 255, 255);
        int activeRest = Color.argb(210, 72, 22, 28);
        int activeStroke = RED;

        TextView menuBtn = overlayPill("☰  Menu", navRest, navStroke, 0);
        LinearLayout.LayoutParams btnLp = params(-2, 36);
        btnLp.rightMargin = dp(8);
        barRow.addView(menuBtn, btnLp);
        menuBtn.setOnClickListener(v -> exitPlayerToTarget("HOME"));

        TextView guideBtn = overlayPill("▦  TV Guide", navRest, navStroke, 0);
        barRow.addView(guideBtn, btnLp);
        guideBtn.setOnClickListener(v -> exitPlayerToTarget("GUIDE"));

        TextView versionsBtn = overlayPill("⇄  Versions", navRest, navStroke, 0);
        barRow.addView(versionsBtn, btnLp);
        versionsBtn.setOnClickListener(v -> {
            stopPlayerOverlayAutoHide();
            showChannelVersionsDialog(streamTitle, currentUrl);
        });

        TextView playPauseBtn = overlayPill("⏸  Pause", navRest, navStroke, 0);
        barRow.addView(playPauseBtn, btnLp);

        TextView rewBtn = overlayPill("⏪ -15s", navRest, navStroke, 0);
        barRow.addView(rewBtn, btnLp);

        TextView fwdBtn = overlayPill("+15s ⏩", navRest, navStroke, 0);
        barRow.addView(fwdBtn, btnLp);

        TextView nextEpBtn = overlayPill("⏭  Next Ep", activeRest, activeStroke, 0);
        barRow.addView(nextEpBtn, btnLp);

        TextView audioBtn = overlayPill("♫  Audio", navRest, navStroke, 0);
        barRow.addView(audioBtn, btnLp);

        TextView subsBtn = overlayPill("CC  Subs", navRest, navStroke, 0);
        barRow.addView(subsBtn, btnLp);

        TextView speedBtn = overlayPill("⚡  1.0x", navRest, navStroke, 0);
        barRow.addView(speedBtn, btnLp);

        TextView statsBtn = overlayPill("📊  Stats", navRest, navStroke, 0);
        barRow.addView(statsBtn, btnLp);

        TextView sleepBtn = overlayPill("⏰  Sleep", navRest, navStroke, 0);
        barRow.addView(sleepBtn, btnLp);

        TextView formatBtn = overlayPill("⚙  Decoder", navRest, navStroke, 0);
        barRow.addView(formatBtn, params(-2, 36));

        View rowSep = new View(this);
        rowSep.setBackgroundColor(Color.argb(40, 255, 255, 255));
        LinearLayout.LayoutParams rowSepLp = params(-1, 1);
        rowSepLp.leftMargin = dp(18);
        rowSepLp.rightMargin = dp(18);
        overlay.addView(rowSep, rowSepLp);

        // Row 2: 5 Most Recent Channels + Clear
        HorizontalScrollView recentScroll = new HorizontalScrollView(this);
        recentScroll.setHorizontalScrollBarEnabled(false);
        recentScroll.setFocusable(false);
        overlay.addView(recentScroll, params(-1, -2));

        LinearLayout recentContainer = new LinearLayout(this);
        recentContainer.setOrientation(LinearLayout.HORIZONTAL);
        recentContainer.setGravity(Gravity.CENTER_VERTICAL);
        recentContainer.setPadding(dp(18), dp(8), dp(18), dp(12));
        recentScroll.addView(recentContainer, params(-2, -2));

        final float[] speedValues = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
        final String[] speedLabels = {"0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x"};
        final String[] speedShort = {"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};

        Runnable rebuildOverlayControls = () -> {
            if (activePlayer != player || !playerOpen) return;
            boolean seekable = player.isCurrentMediaItemSeekable()
                && player.getDuration() > 0L && player.getDuration() != C.TIME_UNSET;
            long pos = Math.max(0L, player.getCurrentPosition());
            long dur = Math.max(player.getDuration() != C.TIME_UNSET ? Math.max(0L, player.getDuration()) : 0L,
                isVod ? expectedDurMs : 0L);
            if (seekable && dur > 0L) {
                nowPlayingLabel.setText("▶  " + streamTitle
                    + "   [" + PlaylistStore.formatDurationMs(pos)
                    + " / " + PlaylistStore.formatDurationMs(dur) + "]");
            } else {
                nowPlayingLabel.setText("▶  " + streamTitle);
            }

            boolean showClockDate = prefs.getBoolean("show_player_clock_date", true);
            StringBuilder rightMeta = new StringBuilder();
            if (showClockDate) {
                rightMeta.append(new java.text.SimpleDateFormat("EEE, MMM d • h:mm a", Locale.getDefault())
                    .format(new java.util.Date()));
            }
            if (sleepTimerEndAtMs > System.currentTimeMillis() && !sleepTimerLabel.isEmpty()) {
                long remMin = Math.max(1L, (sleepTimerEndAtMs - System.currentTimeMillis() + 59999L) / 60000L);
                if (rightMeta.length() > 0) rightMeta.append("   •   ");
                rightMeta.append("⏰ ").append(remMin).append("m");
            }
            if (rightMeta.length() > 0) rightMeta.append("   •   ");
            rightMeta.append("BACK TO HIDE");
            infoRightLabel.setText(rightMeta.toString());

            ArrayList<String[]> versions = isVod ? new ArrayList<>() : findOtherChannelVersions(streamTitle, currentUrl);
            if (versions.size() > 1) {
                versionsBtn.setVisibility(View.VISIBLE);
                versionsBtn.setText("⇄  Versions (" + versions.size() + ")");
            } else {
                versionsBtn.setVisibility(View.GONE);
            }

            playPauseBtn.setText(player.getPlayWhenReady() ? "⏸  Pause" : "▶  Play");
            rewBtn.setVisibility(seekable ? View.VISIBLE : View.GONE);
            fwdBtn.setVisibility(seekable ? View.VISIBLE : View.GONE);
            speedBtn.setVisibility(seekable ? View.VISIBLE : View.GONE);
            if (seekable) {
                float curSpeed = player.getPlaybackParameters().speed;
                String sTxt = String.format(Locale.US, "%.2fx", curSpeed).replace(".00x", ".0x");
                if ("1.50x".equals(sTxt)) sTxt = "1.5x";
                speedBtn.setText("⚡  " + sTxt);
            }

            boolean hasNextEp = currentSeriesEpisodeIndex >= 0
                && currentSeriesEpisodeIndex + 1 < currentSeriesEpisodes.size();
            nextEpBtn.setVisibility(hasNextEp ? View.VISIBLE : View.GONE);

            boolean statsOn = statsHud.getVisibility() == View.VISIBLE;
            statsBtn.setText(statsOn ? "📊  Stats [ON]" : "📊  Stats");
            GradientDrawable statsBtnBg = round(statsBtn.hasFocus() ? RED : (statsOn ? activeRest : navRest), 8);
            statsBtnBg.setStroke(dp(statsBtn.hasFocus() ? 2 : 1), statsBtn.hasFocus() ? WHITE : (statsOn ? activeStroke : navStroke));
            statsBtn.setBackground(statsBtnBg);

            boolean textDisabled = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
            boolean textTrackActive = false;
            if (!textDisabled) {
                for (Tracks.Group grp : player.getCurrentTracks().getGroups()) {
                    if (grp.getType() == C.TRACK_TYPE_TEXT && grp.isSelected()) {
                        textTrackActive = true;
                        break;
                    }
                }
            }
            boolean extSubReady = activeExternalSub != null && currentUrl.equals(activeExternalSubUrl) && !textDisabled;
            String subsLabel = "CC  Subs";
            if (extSubReady && textTrackActive) {
                subsLabel = activeExternalSub.offsetMs == 0
                    ? "CC  Subs [OSv3]"
                    : "CC  Subs [" + String.format(Locale.US, "%+.1fs", activeExternalSub.offsetMs / 1000.0) + "]";
            } else if (textTrackActive) {
                subsLabel = "CC  Subs [ON]";
            }
            boolean subHighlight = textTrackActive || extSubReady;
            subsBtn.setText(subsLabel);
            GradientDrawable subsBtnBg = round(subsBtn.hasFocus() ? RED : (subHighlight ? activeRest : navRest), 8);
            subsBtnBg.setStroke(dp(subsBtn.hasFocus() ? 2 : 1), subsBtn.hasFocus() ? WHITE : (subHighlight ? activeStroke : navStroke));
            subsBtn.setBackground(subsBtnBg);

            boolean sleepOn = sleepTimerEndAtMs > System.currentTimeMillis() && !sleepTimerLabel.isEmpty();
            sleepBtn.setText(sleepOn ? "⏰  " + sleepTimerLabel : "⏰  Sleep");

            // Rebuild Row 2 Recent Channels
            recentContainer.removeAllViews();
            TextView recLabel = text("RECENT:", 10, MUTED, true);
            recLabel.setLetterSpacing(0.05f);
            LinearLayout.LayoutParams rlLp = params(-2, -2);
            rlLp.rightMargin = dp(10);
            recentContainer.addView(recLabel, rlLp);

            if (recentChannels.isEmpty()) {
                TextView emptyRecent = text("No recent channels", 12, MUTED, false);
                emptyRecent.setPadding(dp(4), dp(6), dp(8), dp(6));
                recentContainer.addView(emptyRecent, params(-2, -2));
            } else {
                for (String[] recent : recentChannels) {
                    String rTitle = recent[0];
                    String rUrl = recent[1];
                    boolean isCurrent = rUrl.equals(currentUrl);
                    int rest = isCurrent ? activeRest : Color.argb(175, 24, 29, 38);
                    int stroke = isCurrent ? activeStroke : Color.argb(65, 255, 255, 255);
                    TextView chip = overlayPill((isCurrent ? "▶  " : "") + rTitle, rest, stroke, 190);
                    LinearLayout.LayoutParams cp = params(-2, 36);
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
                TextView clearBtn = overlayPill("✕  Clear", activeRest, activeStroke, 0);
                recentContainer.addView(clearBtn, params(-2, 36));
                clearBtn.setOnClickListener(v -> {
                    clearRecentChannels();
                    if (playerOverlayRebuilder != null) playerOverlayRebuilder.run();
                    menuBtn.requestFocus();
                    resetPlayerOverlayAutoHide();
                    Toast.makeText(MainActivity.this, "Recent channels cleared", Toast.LENGTH_SHORT).show();
                });
            }
        };

        playPauseBtn.setOnClickListener(v -> {
            if (player.getPlayWhenReady()) player.pause();
            else player.play();
            rebuildOverlayControls.run();
            resetPlayerOverlayAutoHide();
        });
        rewBtn.setOnClickListener(v -> {
            long target = Math.max(0L, player.getCurrentPosition() - 15_000L);
            player.seekTo(target);
            rebuildOverlayControls.run();
            resetPlayerOverlayAutoHide();
        });
        fwdBtn.setOnClickListener(v -> {
            long dur = player.getDuration();
            long target = player.getCurrentPosition() + 15_000L;
            if (dur > 0L && dur != C.TIME_UNSET) target = Math.min(dur, target);
            player.seekTo(target);
            rebuildOverlayControls.run();
            resetPlayerOverlayAutoHide();
        });
        nextEpBtn.setOnClickListener(v -> {
            long curPos = 0L;
            long dur = expectedDurMs;
            try {
                curPos = Math.max(0L, player.getCurrentPosition());
                long rawDur = player.getDuration();
                if (rawDur != C.TIME_UNSET && rawDur > 0L) dur = Math.max(dur, rawDur);
            } catch (Exception ignored) { }
            advanceOrCompletePlayback(currentUrl, curPos, dur, isVod, true);
        });
        audioBtn.setOnClickListener(v -> showTrackSelectionDialog(player, C.TRACK_TYPE_AUDIO, rebuildOverlayControls));
        subsBtn.setOnClickListener(v -> showTrackSelectionDialog(player, C.TRACK_TYPE_TEXT, rebuildOverlayControls));
        speedBtn.setOnClickListener(v -> {
            stopPlayerOverlayAutoHide();
            float curSpeed = player.getPlaybackParameters().speed;
            int curSpeedIdx = 2;
            for (int i = 0; i < speedValues.length; i++) {
                if (Math.abs(speedValues[i] - curSpeed) < 0.05f) { curSpeedIdx = i; break; }
            }
            Dialog d = ThemeDialogs.showMenu(MainActivity.this, "⚡", "Playback Speed", speedLabels, curSpeedIdx, idx -> {
                player.setPlaybackParameters(new androidx.media3.common.PlaybackParameters(speedValues[idx]));
                speedBtn.setText("⚡  " + speedShort[idx]);
                rebuildOverlayControls.run();
            }, "CANCEL");
            d.setOnDismissListener(dlg -> {
                if (playerOpen && playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
                    resetPlayerOverlayAutoHide();
                }
            });
        });
        statsBtn.setOnClickListener(v -> {
            boolean nextVisible = statsHud.getVisibility() != View.VISIBLE;
            prefs.edit().putBoolean("show_stats_hud", nextVisible).apply();
            statsHud.setVisibility(nextVisible ? View.VISIBLE : View.GONE);
            ensureStatsUpdaterState.run();
            rebuildOverlayControls.run();
            resetPlayerOverlayAutoHide();
        });
        sleepBtn.setOnClickListener(v -> showSleepTimerDialog(rebuildOverlayControls));
        formatBtn.setOnClickListener(v ->
            showDecoderFormatDialog(player, streamTitle, currentUrl, recoveryStage, compatMode, isVod, expectedDurMs, rebuildOverlayControls));

        playerOverlay = overlay;
        playerOverlayRootFrame = frame;
        playerOverlayRebuilder = rebuildOverlayControls;
        playerOverlayFocusDefault = () -> menuBtn.post(menuBtn::requestFocus);

        FrameLayout.LayoutParams overlayLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        if (overscanPx > 0) overlayLp.setMargins(overscanPx, 0, overscanPx, overscanPx);
        frame.addView(overlay, overlayLp);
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
        resetInactivityTimer();
        rebuildOverlayControls.run();
        if (statsInitiallyVisible) ensureStatsUpdaterState.run();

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

        androidx.media3.exoplayer.video.VideoFrameMetadataListener frameMetaListener =
            (presentationTimeUs, releaseTimeNs, format, mediaFormat) -> {
                lastCallbackFrameAt.set(SystemClock.elapsedRealtime());
                callbackFrameCount.incrementAndGet();
                if (format != null && format.frameRate > 0f) lastVideoFps[0] = format.frameRate;
            };
        activeFrameMetadataListener = frameMetaListener;
        player.setVideoFrameMetadataListener(frameMetaListener);

        AnalyticsListener analyticsListener = new AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                if (sessionToken != livePlaySessionId) return;
                videoDecoderName[0] = decoderName;
                playbackLog("DECODER video init=" + decoderName + " took=" + initializationDurationMs + "ms mode=" + modeName);
            }

            @Override public void onVideoDecoderReleased(EventTime eventTime, String decoderName) {
                playbackLog("DECODER video released=" + decoderName + " mode=" + modeName);
            }

            @Override public void onVideoInputFormatChanged(EventTime eventTime, Format format,
                    DecoderReuseEvaluation decoderReuseEvaluation) {
                if (sessionToken != livePlaySessionId) return;
                if (format != null && format.frameRate > 0f) lastVideoFps[0] = format.frameRate;
                String reuse = decoderReuseEvaluation == null ? "none" : String.valueOf(decoderReuseEvaluation.result);
                playbackLog("VIDEO inputFormat mime=" + format.sampleMimeType + " " + format.width + "x" + format.height
                    + " fps=" + format.frameRate + " codecs=" + format.codecs + " reuse=" + reuse);
            }

            @Override public void onDroppedVideoFrames(EventTime eventTime, int droppedFrames, long elapsedMs) {
                if (sessionToken != livePlaySessionId) return;
                playbackLog("VIDEO dropped=" + droppedFrames + " elapsed=" + elapsedMs + "ms decoder=" + videoDecoderName[0]);
            }

            @Override public void onVideoCodecError(EventTime eventTime, Exception videoCodecError) {
                if (sessionToken != livePlaySessionId) return;
                playbackLog("VIDEO codecError decoder=" + videoDecoderName[0] + " error=" + videoCodecError.getMessage());
            }

            @Override public void onAudioDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                if (sessionToken != livePlaySessionId) return;
                audioDecoderName[0] = decoderName;
                playbackLog("DECODER audio init=" + decoderName + " took=" + initializationDurationMs + "ms");
            }

            @Override public void onAudioCodecError(EventTime eventTime, Exception audioCodecError) {
                if (sessionToken != livePlaySessionId) return;
                playbackLog("AUDIO codecError decoder=" + audioDecoderName[0] + " error=" + audioCodecError.getMessage());
            }

            @Override public void onSurfaceSizeChanged(EventTime eventTime, int width, int height) {
                if (sessionToken != livePlaySessionId) return;
                lastSurfaceSize[0] = width;
                lastSurfaceSize[1] = height;
                playbackLog("VIEW surfaceSize=" + width + "x" + height + " mode=" + modeName);
            }

            @Override public void onBandwidthEstimate(EventTime eventTime, int totalLoadTimeMs,
                    long totalBytesLoaded, long bitrateEstimate) {
                if (sessionToken != livePlaySessionId) return;
                if (bitrateEstimate > 0L) lastBandwidthEstimateBps[0] = bitrateEstimate;
            }
        };
        activeAnalyticsListener = analyticsListener;
        player.addAnalyticsListener(analyticsListener);

        final int[] liveEdgeJumpCount = {0};
        final long[] firstLiveEdgeJumpAt = {0L};

        // Monitor rendered video frames (DecoderCounters + frame-release callbacks) rather
        // than only player.getCurrentPosition(), which follows the audio clock and misses
        // video-only freezes, backward position loops, and prolonged buffering stalls.
        playbackWatchdogStarter = () -> {
            stopPlaybackWatchdog();
            if (activePlayer != player || !playerOpen || sessionToken != livePlaySessionId) return;
            long startNow = SystemClock.elapsedRealtime();
            DecoderCounters initialCounters = player.getVideoDecoderCounters();
            if (initialCounters != null) initialCounters.ensureUpdated();
            final int[] lastRenderedBuffers = {initialCounters == null ? 0 : initialCounters.renderedOutputBufferCount};
            final long[] lastCallbackCount = {callbackFrameCount.get()};
            final long[] lastPosition = {player.getCurrentPosition()};
            final long[] lastVideoProgressAt = {startNow};
            final long[] lastAudioProgressAt = {startNow};
            final long[] bufferingSince = {0L};
            final long[] readyPlayingSince = {0L};
            final int[] backwardLoopCount = {0};
            final long[] firstLoopAt = {0L};
            final int[] heartbeatRendered = {lastRenderedBuffers[0]};
            final int[] heartbeatDropped = {initialCounters == null ? 0 : initialCounters.droppedBufferCount};
            final long[] heartbeatPosition = {lastPosition[0]};
            final int[] tickCount = {0};

            playbackWatchdogHandler = new Handler(Looper.getMainLooper());
            playbackWatchdogRunnable = new Runnable() {
                @Override public void run() {
                    if (activePlayer != player || !playerOpen || playerPausedByLifecycle || sessionToken != livePlaySessionId) return;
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
                        bufferingSince[0] = 0L;
                        if (readyPlayingSince[0] == 0L) {
                            readyPlayingSince[0] = now;
                        } else if (!isVod) {
                            long healthyMs = now - readyPlayingSince[0];
                            if (healthyMs >= HEALTHY_PLAYBACK_RESET_MS && liveAutoReconnectAttempts > 0) {
                                liveAutoReconnectAttempts = 0;
                                backwardLoopCount[0] = 0;
                                playbackLog("LIVE healthy for 45s — reset reconnect counter");
                            }
                            if (healthyMs >= SESSION_RECONNECT_RESET_MS && liveSessionReconnectTotal > 0) {
                                liveSessionReconnectTotal = 0;
                                playbackLog("LIVE healthy for 5m — reset session reconnect total");
                            }
                        }
                        if (rendered > lastRenderedBuffers[0] || cbCount > lastCallbackCount[0]) {
                            lastRenderedBuffers[0] = rendered;
                            lastCallbackCount[0] = cbCount;
                            lastVideoProgressAt[0] = now;
                        }
                        if (!isVod && !player.isCurrentMediaItemSeekable() && pos >= 0L && pos < lastPosition[0] - 2500L) {
                            if (lastPosition[0] >= 60_000L && pos < 15_000L && firstLoopAt[0] == 0L) {
                                lastPosition[0] = pos;
                                firstLoopAt[0] = now;
                                backwardLoopCount[0] = 0;
                                playbackLog("WATCHDOG PTS_WRAP baseline reset pos=" + pos);
                            } else {
                                if (firstLoopAt[0] == 0L || now - firstLoopAt[0] > 60_000L) {
                                    firstLoopAt[0] = now;
                                    backwardLoopCount[0] = 1;
                                } else {
                                    backwardLoopCount[0]++;
                                }
                                lastPosition[0] = pos;
                                playbackLog("WATCHDOG LOOP_DETECTED backward jump pos=" + pos + " loops=" + backwardLoopCount[0]);
                                if (backwardLoopCount[0] >= 2 && liveAutoReconnectAttempts < 4
                                        && liveSessionReconnectTotal < MAX_LIVE_RECONNECTS_PER_SESSION) {
                                    liveAutoReconnectAttempts++;
                                    liveSessionReconnectTotal++;
                                    scheduleLiveReconnect(streamTitle, currentUrl, recoveryStage,
                                        "Stream looping — reconnecting to live edge…", 500L);
                                    return;
                                }
                            }
                        } else if (pos > lastPosition[0]) {
                            lastPosition[0] = pos;
                            lastAudioProgressAt[0] = now;
                        }
                    } else {
                        readyPlayingSince[0] = 0L;
                        if (state == Player.STATE_BUFFERING) {
                            if (bufferingSince[0] == 0L) bufferingSince[0] = now;
                            if (!isVod && now - bufferingSince[0] >= 20_000L && liveAutoReconnectAttempts < 4
                                    && liveSessionReconnectTotal < MAX_LIVE_RECONNECTS_PER_SESSION) {
                                liveAutoReconnectAttempts++;
                                liveSessionReconnectTotal++;
                                boolean noVideoYet = !hasSelectedVideoTrack(player) && pos <= 0L;
                                String hlsAlt = (!isHlsStreamUrl(currentUrl) && liveAutoReconnectAttempts >= 2 && noVideoYet)
                                    ? PlaylistStore.rewriteLiveOutputFormat(currentUrl, "m3u8") : currentUrl;
                                if (hlsAlt != null && !hlsAlt.equals(currentUrl)) {
                                    playbackLog("WATCHDOG BUFFERING_STALL 20s (no tracks) — switching stream to HLS");
                                    scheduleLiveReconnect(streamTitle, hlsAlt, recoveryStage,
                                        "No tracks on .ts — switching stream to HLS (.m3u8)…", 700L);
                                } else {
                                    playbackLog("WATCHDOG BUFFERING_STALL 20s — reconnecting attempt=" + liveAutoReconnectAttempts);
                                    scheduleLiveReconnect(streamTitle, currentUrl, recoveryStage,
                                        "Stream buffering stalled — reconnecting (" + liveAutoReconnectAttempts + "/4)…", 700L);
                                }
                                return;
                            }
                        } else {
                            bufferingSince[0] = 0L;
                        }
                        lastRenderedBuffers[0] = rendered;
                        lastCallbackCount[0] = cbCount;
                        lastPosition[0] = pos;
                        lastVideoProgressAt[0] = now;
                        lastAudioProgressAt[0] = now;
                    }

                    tickCount[0]++;
                    if (state == Player.STATE_READY && isPlaying && tickCount[0] % 5 == 0
                            && isVod && pos > 0L
                            && !(currentPlaybackCompleted && currentUrl.equals(currentPlaybackCompletedUrl))
                            && player.isCurrentMediaItemSeekable()) {
                        long rawDur = player.getDuration();
                        long dur = Math.max(rawDur != C.TIME_UNSET && rawDur > 0L ? rawDur : 0L, expectedDurMs);
                        if (dur > 60000L) {
                            PlaylistStore.saveVodProgress(
                                prefs, currentUrl, pos, dur, pos >= (long) (dur * 0.92));
                        }
                    }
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
                        if (recoveryStage < 2 && !compatMode) {
                            int nextStage = recoveryStage + 1;
                            Toast.makeText(MainActivity.this,
                                nextStage == 1 ? "Video stalled — reconnecting…"
                                    : "Video stalled — switching to compatibility mode…",
                                Toast.LENGTH_SHORT).show();
                            long curPos = player.isCurrentMediaItemSeekable() ? Math.max(0L, pos) : 0L;
                            playStreamInternal(streamTitle, currentUrl, nextStage, curPos, isVod, expectedDurMs, true, true);
                            return;
                        } else {
                            long curPos = player.isCurrentMediaItemSeekable() ? Math.max(0L, pos) : 0L;
                            releaseActivePlayer();
                            String stallDetail = audioAdvancing
                                ? "The video stopped rendering frames while audio kept playing."
                                : "Playback stopped rendering video frames.";
                            Dialog stallDlg = ThemeDialogs.showMessage(MainActivity.this, "⚠", "Video playback stalled",
                                (isVod ? "Title: " : "Channel: ") + streamTitle + "\n\n" + stallDetail
                                    + " Canadian IPTV tried reconnecting and compatibility mode (TextureView + software video decoding), but the picture did not return.",
                                "RETRY", () -> playStreamInternal(streamTitle, currentUrl, 1, curPos, isVod, expectedDurMs, true),
                                compatMode ? null : "COMPAT MODE",
                                compatMode ? null : () -> playStreamInternal(streamTitle, currentUrl, 2, curPos, isVod, expectedDurMs, true),
                                isVod ? "BACK" : "BACK TO CHANNELS", MainActivity.this::exitPlayerToChannels);
                            stallDlg.setOnCancelListener(d -> MainActivity.this.exitPlayerToChannels());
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

        Player.Listener playerListener = new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (activePlayer != player || sessionToken != livePlaySessionId) return;
                String stateName = state == Player.STATE_IDLE ? "IDLE" : state == Player.STATE_BUFFERING ? "BUFFERING" : state == Player.STATE_READY ? "READY" : state == Player.STATE_ENDED ? "ENDED" : "UNKNOWN";
                playbackLog("PLAYER state=" + stateName + " position=" + player.getCurrentPosition() + " isPlaying=" + player.isPlaying() + " mode=" + modeName);
                if (state == Player.STATE_READY) {
                    if (overlay.getVisibility() == View.VISIBLE) rebuildOverlayControls.run();
                    if (statsHud.getVisibility() == View.VISIBLE) updateStatsHud.run();
                } else if (state == Player.STATE_ENDED) {
                    if (currentPlaybackCompleted) return;
                    if (!isVod && liveAutoReconnectAttempts < 6 && liveSessionReconnectTotal < MAX_LIVE_RECONNECTS_PER_SESSION) {
                        liveAutoReconnectAttempts++;
                        liveSessionReconnectTotal++;
                        playbackLog("LIVE STREAM ENDED (program/segment boundary) — reconnecting attempt=" + liveAutoReconnectAttempts);
                        scheduleLiveReconnect(streamTitle, currentUrl, recoveryStage,
                            "Stream transition — reconnecting live channel…", 650L);
                        return;
                    }
                    long curPos = Math.max(0L, player.getCurrentPosition());
                    long rawDur = player.getDuration();
                    long dur = Math.max(rawDur != C.TIME_UNSET ? rawDur : 0L, Math.max(curPos, expectedDurMs));
                    frame.post(() -> {
                        if (activePlayer != player || !playerOpen || currentPlaybackCompleted || sessionToken != livePlaySessionId) return;
                        advanceOrCompletePlayback(currentUrl, curPos, dur, isVod, false);
                    });
                }
            }

            @Override public void onIsPlayingChanged(boolean isPlaying) {
                if (activePlayer != player || sessionToken != livePlaySessionId) return;
                playbackLog("PLAYER isPlaying=" + isPlaying + " state=" + player.getPlaybackState() + " position=" + player.getCurrentPosition());
                if (overlay.getVisibility() == View.VISIBLE) rebuildOverlayControls.run();
            }

            @Override public void onTracksChanged(Tracks tracks) {
                if (activePlayer != player || sessionToken != livePlaySessionId) return;
                playbackLog("PLAYER tracksChanged groups=" + tracks.getGroups().size() + " selected=" + describeSelectedTracks(tracks));
                if (pendingSelectExternalSub && activeExternalSub != null && currentUrl.equals(activeExternalSubUrl)) {
                    for (Tracks.Group grp : tracks.getGroups()) {
                        if (grp.getType() != C.TRACK_TYPE_TEXT) continue;
                        for (int ti = 0; ti < grp.length; ti++) {
                            if (!grp.isTrackSupported(ti)) continue;
                            Format tf = grp.getTrackFormat(ti);
                            boolean matchesOsv3 = (tf.id != null && tf.id.contains("osv3_ext"))
                                || (tf.label != null && tf.label.startsWith("[OSv3]"));
                            if (matchesOsv3) {
                                pendingSelectExternalSub = false;
                                if (!grp.isTrackSelected(ti)) {
                                    player.setTrackSelectionParameters(
                                        player.getTrackSelectionParameters().buildUpon()
                                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                            .setOverrideForType(new TrackSelectionOverride(grp.getMediaTrackGroup(), ti))
                                            .build()
                                    );
                                }
                                break;
                            }
                        }
                        if (!pendingSelectExternalSub) break;
                    }
                }
                if (overlay.getVisibility() == View.VISIBLE) rebuildOverlayControls.run();
                if (statsHud.getVisibility() == View.VISIBLE) updateStatsHud.run();
            }

            @Override public void onVideoSizeChanged(VideoSize videoSize) {
                if (activePlayer != player || sessionToken != livePlaySessionId) return;
                lastVideoSize[0] = videoSize.width;
                lastVideoSize[1] = videoSize.height;
                playbackLog("VIDEO size=" + videoSize.width + "x" + videoSize.height + " pixelRatio=" + videoSize.pixelWidthHeightRatio);
                if (statsHud.getVisibility() == View.VISIBLE) updateStatsHud.run();
            }

            @Override public void onRenderedFirstFrame() {
                if (activePlayer != player || sessionToken != livePlaySessionId) return;
                firstFrameRendered[0] = true;
                playbackLog("VIDEO firstFrameRendered position=" + player.getCurrentPosition() + " mode=" + modeName + " vDec=" + videoDecoderName[0]);
                if (statsHud.getVisibility() == View.VISIBLE) updateStatsHud.run();
            }

            @Override public void onPlayerError(PlaybackException error) {
                String fullDetail = buildPlaybackErrorDetail(error);
                String reasonTag = summarizePlaybackErrorReason(error);
                playbackLog("PLAYER error code=" + error.getErrorCodeName() + " reason=" + reasonTag + " mode=" + modeName + " detail=" + fullDetail);
                if (activePlayer != player || sessionToken != livePlaySessionId) return;
                if (!isVod && (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
                        || isBehindLiveWindowError(error) || isBehindLiveWindowError(error.getCause()))) {
                    long now = SystemClock.elapsedRealtime();
                    if (firstLiveEdgeJumpAt[0] == 0L || now - firstLiveEdgeJumpAt[0] > 60_000L) {
                        firstLiveEdgeJumpAt[0] = now;
                        liveEdgeJumpCount[0] = 1;
                    } else {
                        liveEdgeJumpCount[0]++;
                    }
                    if (liveEdgeJumpCount[0] <= 3) {
                        playbackLog("LIVE RECOVERY seekToDefaultPosition after BEHIND_LIVE_WINDOW count=" + liveEdgeJumpCount[0]);
                        player.seekToDefaultPosition();
                        player.prepare();
                        player.play();
                        return;
                    }
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        && isWebPageStreamUrl(streamTitle, currentUrl)) {
                    releaseActivePlayer();
                    Dialog webDlg = ThemeDialogs.showMessage(MainActivity.this, "▶", "YouTube / Web Stream",
                        streamTitle + " links to a YouTube webpage rather than a direct IPTV stream.\n\nOpen it in YouTube instead?",
                        "OPEN IN YOUTUBE", () -> {
                            try {
                                startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(currentUrl)));
                            } catch (Throwable ignored) {
                                Toast.makeText(MainActivity.this, "No YouTube/browser app available", Toast.LENGTH_SHORT).show();
                            }
                            MainActivity.this.exitPlayerToChannels();
                        },
                        null, null,
                        isVod ? "BACK" : "BACK TO CHANNELS", MainActivity.this::exitPlayerToChannels);
                    webDlg.setOnCancelListener(d -> MainActivity.this.exitPlayerToChannels());
                    return;
                }
                if (isSampleQueueMappingError(error) && hlsDisableChunklessUrls.add(currentUrl)) {
                    playbackLog("HLS SAMPLE_QUEUE_MAPPING fallback disabling chunkless prep url=" + currentUrl);
                    if (!isVod) {
                        scheduleLiveReconnect(streamTitle, currentUrl, recoveryStage,
                            "Switching HLS stream to safe track mode…", 350L);
                    } else {
                        long errPos = player.isCurrentMediaItemSeekable() ? Math.max(0L, player.getCurrentPosition()) : 0L;
                        releaseActivePlayer();
                        final long recoverySid = livePlaySessionId;
                        Toast.makeText(MainActivity.this,
                            "Switching HLS stream to safe track mode…", Toast.LENGTH_SHORT).show();
                        new Handler(Looper.getMainLooper()).postDelayed(() -> {
                            if (playerOpen && activePlayer == null && activeNativeMediaPlayer == null && recoverySid == livePlaySessionId) {
                                playStreamInternal(streamTitle, currentUrl, recoveryStage, errPos, true, expectedDurMs, true, true);
                            }
                        }, 350L);
                    }
                    return;
                }
                boolean audioFailure = isAudioTrackFailure(error);
                if (audioFailure && audioRecoveryAttemptsForUrl < 2) {
                    audioRecoveryAttemptsForUrl++;
                    safeAudioModeForUrl = true;
                    long errPos = player.isCurrentMediaItemSeekable() ? Math.max(0L, player.getCurrentPosition()) : 0L;
                    if (audioRecoveryAttemptsForUrl >= 2) {
                        String savedDiag = lastAudioTrackDiag;
                        releaseActivePlayer();
                        lastAudioTrackDiag = savedDiag;
                        final long recoverySid = livePlaySessionId;
                        playbackLog("AUDIO-RECOVERY switching to Native MediaPlayer sid=" + recoverySid + " diag=" + savedDiag);
                        android.widget.Toast.makeText(MainActivity.this,
                            "Switching to system MediaPlayer audio path…", android.widget.Toast.LENGTH_SHORT).show();
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                            if (playerOpen && activePlayer == null && activeNativeMediaPlayer == null && recoverySid == livePlaySessionId) {
                                playWithNativeMediaPlayer(streamTitle, currentUrl, isVod ? errPos : 0L, isVod, expectedDurMs, false);
                            }
                        }, 600L);
                        return;
                    }
                    long backoffMs = 800L;
                    if (!isVod) {
                        liveAutoReconnectAttempts++;
                        liveSessionReconnectTotal++;
                        int nextStage = recoveryStage;
                        playbackLog("LIVE AUDIO-RECOVERY code=" + error.getErrorCodeName()
                            + " audioAttempt=" + audioRecoveryAttemptsForUrl + " nextStage=" + nextStage);
                        scheduleLiveReconnect(streamTitle, currentUrl, nextStage,
                            "Retrying alternate audio sample rate…",
                            backoffMs);
                    } else {
                        releaseActivePlayer();
                        final long recoverySid = livePlaySessionId;
                        playbackLog("VOD AUDIO-RECOVERY code=" + error.getErrorCodeName() + " audioAttempt=" + audioRecoveryAttemptsForUrl + " pos=" + errPos);
                        android.widget.Toast.makeText(MainActivity.this,
                            "Retrying alternate audio sample rate…",
                            android.widget.Toast.LENGTH_SHORT).show();
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                            if (playerOpen && activePlayer == null && activeNativeMediaPlayer == null && recoverySid == livePlaySessionId) {
                                playStreamInternal(streamTitle, currentUrl, recoveryStage, errPos, true, expectedDurMs, true, true);
                            }
                        }, backoffMs);
                    }
                    return;
                }
                if (!isVod && liveAutoReconnectAttempts < 4 && liveSessionReconnectTotal < MAX_LIVE_RECONNECTS_PER_SESSION) {
                    liveAutoReconnectAttempts++;
                    liveSessionReconnectTotal++;
                    boolean decoderFailure = isDecoderOrSurfaceFailure(error);
                    int nextStage = decoderFailure ? Math.min(2, recoveryStage + 1) : recoveryStage;
                    boolean currentlyHls = isHlsStreamUrl(currentUrl) || hlsDisableChunklessUrls.contains(currentUrl);
                    long backoffMs = computeLiveReconnectBackoffMs(currentlyHls, reasonTag, liveAutoReconnectAttempts);
                    playbackLog("LIVE AUTO-RECONNECT code=" + error.getErrorCodeName()
                        + " reason=" + reasonTag
                        + " attempt=" + liveAutoReconnectAttempts + " nextStage=" + nextStage
                        + " backoffMs=" + backoffMs);
                    scheduleLiveReconnect(streamTitle, currentUrl, nextStage,
                        "Stream interrupted (" + reasonTag + ") — reconnecting (" + liveAutoReconnectAttempts + "/4)…", backoffMs);
                    return;
                }
                // Tear down the failed player before showing the error dialog so audio cannot continue behind it.
                if (!currentUrl.isEmpty()) streamHealth.put(currentUrl, -1);
                long errPos = player.isCurrentMediaItemSeekable() ? Math.max(0L, player.getCurrentPosition()) : 0L;
                releaseActivePlayer();

                String message = (isVod ? "Title: " : "Channel: ") + streamTitle
                    + "\nError: " + error.getErrorCodeName() + " (" + reasonTag + ")"
                    + "\nMode: " + modeName
                    + "\n\n" + fullDetail;
                String hlsAltUrl = !isVod ? PlaylistStore.rewriteLiveOutputFormat(currentUrl, "m3u8") : currentUrl;
                boolean canTryHlsAlt = !isVod && !audioFailure && hlsAltUrl != null && !hlsAltUrl.equals(currentUrl);
                String neutralLabel = audioFailure ? "NATIVE PLAYER"
                    : (canTryHlsAlt ? "TRY HLS (.M3U8)" : (compatMode ? null : "COMPAT MODE"));
                Runnable neutralAction = audioFailure
                    ? () -> playWithNativeMediaPlayer(streamTitle, currentUrl, errPos, isVod, expectedDurMs, false)
                    : (canTryHlsAlt
                        ? () -> playStreamInternal(streamTitle, hlsAltUrl, recoveryStage, 0L, false, 0L, false)
                        : (compatMode ? null : () -> {
                            audioRecoveryAttemptsForUrl = 0;
                            playStreamInternal(streamTitle, currentUrl, 2, errPos, isVod, expectedDurMs, true);
                        }));
                Dialog errDlg = ThemeDialogs.showMessage(MainActivity.this, "⚠", "Playback issue", message,
                    "RETRY", () -> {
                        audioRecoveryAttemptsForUrl = 0;
                        safeAudioModeForUrl = false;
                        playStreamInternal(streamTitle, currentUrl, 1, errPos, isVod, expectedDurMs, true);
                    },
                    neutralLabel, neutralAction,
                    isVod ? "BACK" : "BACK TO CHANNELS", MainActivity.this::exitPlayerToChannels);
                errDlg.setOnCancelListener(d -> MainActivity.this.exitPlayerToChannels());
            }
        };
        activePlayerListener = playerListener;
        player.addListener(playerListener);

        Uri mediaUri = Uri.parse(currentUrl);
        MediaItem.Builder mib = new MediaItem.Builder().setUri(mediaUri);
        boolean useHls = isHlsStreamUrl(currentUrl);
        boolean disableChunkless = hlsDisableChunklessUrls.contains(currentUrl);
        if (useHls || disableChunkless) mib.setMimeType(MimeTypes.APPLICATION_M3U8);
        MediaItem.SubtitleConfiguration extSubCfg =
            (activeExternalSub != null && currentUrl.equals(activeExternalSubUrl))
                ? activeExternalSub.toSubtitleConfiguration()
                : null;
        if (extSubCfg != null) {
            mib.setSubtitleConfigurations(java.util.Collections.singletonList(extSubCfg));
            pendingSelectExternalSub = true;
        }
        MediaItem mediaItem = mib.build();
        if ((useHls || disableChunkless) && extSubCfg == null) {
            HlsMediaSource.Factory hlsFactory = new HlsMediaSource.Factory(httpDataSourceFactory)
                .setLoadErrorHandlingPolicy(liveAwareErrorPolicy)
                .setTimestampAdjusterInitializationTimeoutMs(15_000L);
            if (disableChunkless) {
                hlsFactory.setAllowChunklessPreparation(false)
                    .setExtractorFactory(new DefaultHlsExtractorFactory());
            } else {
                hlsFactory.setExtractorFactory(new DefaultHlsExtractorFactory(tsFlags, true));
            }
            MediaSource hlsSource = hlsFactory.createMediaSource(mediaItem);
            if (resumeSeekMs > 0L) {
                player.setMediaSource(hlsSource, resumeSeekMs);
            } else {
                player.setMediaSource(hlsSource);
            }
        } else if (resumeSeekMs > 0L) {
            player.setMediaItem(mediaItem, resumeSeekMs);
        } else {
            player.setMediaItem(mediaItem);
        }
        player.prepare();
        player.play();
    }

    private void playWithNativeMediaPlayer(String title, String url, long resumeSeekMs,
            final boolean isVod, final long expectedDurMs, final boolean triedRawFallback) {
        cancelPendingLiveReconnect();
        lifecycleReleasedInStop = false;
        final long sessionToken = ++livePlaySessionId;
        String preservedDiag = lastAudioTrackDiag;
        releaseActivePlayer();
        lastAudioTrackDiag = preservedDiag;

        final String streamTitle = title == null ? "" : title;
        final String currentUrl = url == null ? "" : url;
        if (currentUrl.isEmpty()) {
            exitPlayerToChannels();
            return;
        }
        currentPlaybackIsVod = isVod;
        currentVodExpectedDurMs = expectedDurMs;
        currentPlaybackCompleted = false;
        currentPlaybackCompletedUrl = "";
        lastLiveReconnectUrl = currentUrl;
        lastPlayedPlaybackTitle = streamTitle;
        lastPlayedPlaybackUrl = currentUrl;
        if (!isVod) {
            lastInteractedMediaKey = "L:" + currentUrl;
            lastPlayedChannelName = streamTitle;
            lastPlayedChannelUrl = currentUrl;
        }

        String candidateUrl = (!triedRawFallback && !isVod && !isHlsStreamUrl(currentUrl))
            ? PlaylistStore.rewriteLiveOutputFormat(currentUrl, "m3u8")
            : currentUrl;
        if (candidateUrl == null || candidateUrl.isEmpty()) candidateUrl = currentUrl;
        final String playUrl = candidateUrl;
        final boolean canTryRawFallback = !triedRawFallback && !playUrl.equals(currentUrl);
        playbackLog("NATIVE PLAY start title=" + streamTitle + " url=" + playUrl + " rawFallback=" + triedRawFallback);

        android.content.SharedPreferences prefs = getSharedPreferences("canadian_iptv", MODE_PRIVATE);
        int overscanDp = prefs.getInt("screen_margin_dp", 0);
        int overscanPx = dp(overscanDp);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        frame.setFocusable(true);
        frame.setFocusableInTouchMode(true);

        androidx.media3.ui.AspectRatioFrameLayout aspectFrame = new androidx.media3.ui.AspectRatioFrameLayout(this);
        aspectFrame.setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT);
        aspectFrame.setAspectRatio(16f / 9f);
        frame.addView(aspectFrame, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        android.view.SurfaceView surfaceView = new android.view.SurfaceView(this);
        surfaceView.setKeepScreenOn(true);
        aspectFrame.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1));

        ProgressBar bufferingSpinner = new ProgressBar(this);
        bufferingSpinner.setIndeterminate(true);
        bufferingSpinner.getIndeterminateDrawable().setColorFilter(RED, android.graphics.PorterDuff.Mode.SRC_IN);
        frame.addView(bufferingSpinner, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));

        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable overlayBg = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.argb(182, 10, 12, 16), Color.argb(238, 10, 12, 16)}
        );
        if (overscanPx > 0) {
            overlayBg.setCornerRadius(dp(10));
            overlayBg.setStroke(dp(1), DIVIDER);
        }
        overlay.setBackground(overlayBg);
        overlay.setClickable(true);
        overlay.setVisibility(View.GONE);

        if (overscanPx == 0) {
            View topAccent = new View(this);
            topAccent.setBackgroundColor(Color.argb(85, 255, 255, 255));
            overlay.addView(topAccent, params(-1, 1));
        }

        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRow.setPadding(dp(18), dp(8), dp(18), dp(4));
        overlay.addView(infoRow, params(-1, -2));

        TextView nowPlayingLabel = text("▶  " + streamTitle + "  [System Player]", 13, WHITE, true);
        nowPlayingLabel.setSingleLine(true);
        nowPlayingLabel.setEllipsize(TextUtils.TruncateAt.END);
        infoRow.addView(nowPlayingLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView infoRightLabel = text("BACK TO HIDE", 10, MUTED, true);
        infoRightLabel.setSingleLine(true);
        infoRow.addView(infoRightLabel, params(-2, -2));

        HorizontalScrollView barScroll = new HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setFocusable(false);
        overlay.addView(barScroll, params(-1, -2));

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setPadding(dp(18), dp(6), dp(18), dp(8));
        barScroll.addView(barRow, params(-2, -2));

        int navRest = Color.argb(190, 28, 34, 44);
        int navStroke = Color.argb(80, 255, 255, 255);
        int activeRest = Color.argb(210, 72, 22, 28);
        int activeStroke = RED;

        TextView menuBtn = overlayPill("☰  Menu", navRest, navStroke, 0);
        LinearLayout.LayoutParams btnLp = params(-2, 36);
        btnLp.rightMargin = dp(8);
        barRow.addView(menuBtn, btnLp);
        menuBtn.setOnClickListener(v -> exitPlayerToTarget("HOME"));

        TextView guideBtn = overlayPill("▦  TV Guide", navRest, navStroke, 0);
        barRow.addView(guideBtn, btnLp);
        guideBtn.setOnClickListener(v -> exitPlayerToTarget("GUIDE"));

        TextView playPauseBtn = overlayPill("⏸  Pause", navRest, navStroke, 0);
        barRow.addView(playPauseBtn, btnLp);

        TextView aspectBtn = overlayPill("📐  Fit", navRest, navStroke, 0);
        barRow.addView(aspectBtn, btnLp);

        TextView sleepBtn = overlayPill("⏰  Sleep", navRest, navStroke, 0);
        barRow.addView(sleepBtn, btnLp);

        TextView exoBtn = overlayPill("⚡  ExoPlayer", navRest, navStroke, 0);
        barRow.addView(exoBtn, params(-2, 36));

        View rowSep = new View(this);
        rowSep.setBackgroundColor(Color.argb(40, 255, 255, 255));
        LinearLayout.LayoutParams rowSepLp = params(-1, 1);
        rowSepLp.leftMargin = dp(18);
        rowSepLp.rightMargin = dp(18);
        overlay.addView(rowSep, rowSepLp);

        HorizontalScrollView recentScroll = new HorizontalScrollView(this);
        recentScroll.setHorizontalScrollBarEnabled(false);
        recentScroll.setFocusable(false);
        overlay.addView(recentScroll, params(-1, -2));

        LinearLayout recentContainer = new LinearLayout(this);
        recentContainer.setOrientation(LinearLayout.HORIZONTAL);
        recentContainer.setGravity(Gravity.CENTER_VERTICAL);
        recentContainer.setPadding(dp(18), dp(8), dp(18), dp(12));
        recentScroll.addView(recentContainer, params(-2, -2));

        final android.media.MediaPlayer mp = new android.media.MediaPlayer();
        activeNativeMediaPlayer = mp;
        final boolean[] surfaceReady = {false};
        final boolean[] mediaPrepared = {false};
        final int[] aspectMode = {0};

        Runnable rebuildOverlayControls = () -> {
            if (activeNativeMediaPlayer != mp || !playerOpen) return;
            boolean playingNow = false;
            try { playingNow = mp.isPlaying(); } catch (Throwable ignored) { }
            playPauseBtn.setText(playingNow ? "⏸  Pause" : "▶  Play");
            aspectBtn.setText(aspectMode[0] == 0 ? "📐  Fit" : (aspectMode[0] == 1 ? "📐  Fill" : "📐  Zoom"));
            boolean sleepOn = sleepTimerEndAtMs > System.currentTimeMillis() && !sleepTimerLabel.isEmpty();
            sleepBtn.setText(sleepOn ? "⏰  " + sleepTimerLabel : "⏰  Sleep");

            recentContainer.removeAllViews();
            TextView recLabel = text("RECENT:", 10, MUTED, true);
            recLabel.setLetterSpacing(0.05f);
            LinearLayout.LayoutParams rlLp = params(-2, -2);
            rlLp.rightMargin = dp(10);
            recentContainer.addView(recLabel, rlLp);
            if (recentChannels.isEmpty()) {
                TextView emptyRecent = text("No recent channels", 12, MUTED, false);
                emptyRecent.setPadding(dp(4), dp(6), dp(8), dp(6));
                recentContainer.addView(emptyRecent, params(-2, -2));
            } else {
                for (String[] recent : recentChannels) {
                    String rTitle = recent[0];
                    String rUrl = recent[1];
                    boolean isCurrent = rUrl.equals(currentUrl);
                    int rest = isCurrent ? activeRest : Color.argb(175, 24, 29, 38);
                    int stroke = isCurrent ? activeStroke : Color.argb(65, 255, 255, 255);
                    TextView chip = overlayPill((isCurrent ? "▶  " : "") + rTitle, rest, stroke, 190);
                    LinearLayout.LayoutParams cp = params(-2, 36);
                    cp.rightMargin = dp(8);
                    recentContainer.addView(chip, cp);
                    chip.setOnClickListener(v -> {
                        if (rUrl.equals(currentUrl)) hidePlayerOverlay();
                        else playDemo(rTitle, rUrl, 0);
                    });
                }
                TextView clearBtn = overlayPill("✕  Clear", activeRest, activeStroke, 0);
                recentContainer.addView(clearBtn, params(-2, 36));
                clearBtn.setOnClickListener(v -> {
                    clearRecentChannels();
                    if (playerOverlayRebuilder != null) playerOverlayRebuilder.run();
                    menuBtn.requestFocus();
                    resetPlayerOverlayAutoHide();
                });
            }
        };

        playPauseBtn.setOnClickListener(v -> {
            try {
                if (mp.isPlaying()) mp.pause();
                else mp.start();
            } catch (Throwable ignored) { }
            rebuildOverlayControls.run();
            resetPlayerOverlayAutoHide();
        });
        aspectBtn.setOnClickListener(v -> {
            aspectMode[0] = (aspectMode[0] + 1) % 3;
            aspectFrame.setResizeMode(aspectMode[0] == 0
                ? androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                : (aspectMode[0] == 1
                    ? androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                    : androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM));
            rebuildOverlayControls.run();
            resetPlayerOverlayAutoHide();
        });
        sleepBtn.setOnClickListener(v -> showSleepTimerDialog(rebuildOverlayControls));
        exoBtn.setOnClickListener(v -> {
            long pos = 0L;
            try { if (isVod) pos = Math.max(0L, mp.getCurrentPosition()); } catch (Throwable ignored) { }
            audioRecoveryAttemptsForUrl = 0;
            safeAudioModeForUrl = false;
            playStreamInternal(streamTitle, currentUrl, 0, pos, isVod, expectedDurMs, true, false);
        });

        playerOverlay = overlay;
        playerOverlayRootFrame = frame;
        playerOverlayRebuilder = rebuildOverlayControls;
        playerOverlayFocusDefault = () -> menuBtn.post(menuBtn::requestFocus);

        FrameLayout.LayoutParams overlayLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        if (overscanPx > 0) overlayLp.setMargins(overscanPx, 0, overscanPx, overscanPx);
        frame.addView(overlay, overlayLp);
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
        resetInactivityTimer();
        rebuildOverlayControls.run();
        setContentView(frame);
        frame.requestFocus();

        surfaceView.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            @Override public void surfaceCreated(android.view.SurfaceHolder holder) {
                if (activeNativeMediaPlayer != mp || !playerOpen) return;
                try { mp.setDisplay(holder); } catch (Throwable ignored) { }
                surfaceReady[0] = true;
                if (mediaPrepared[0] && !playerPausedByLifecycle) {
                    try { mp.start(); } catch (Throwable ignored) { }
                    rebuildOverlayControls.run();
                }
            }

            @Override public void surfaceChanged(android.view.SurfaceHolder holder, int format, int width, int height) { }

            @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) {
                surfaceReady[0] = false;
                try { if (activeNativeMediaPlayer == mp) mp.setDisplay(null); } catch (Throwable ignored) { }
            }
        });

        mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_UNKNOWN)
            .build());
        mp.setScreenOnWhilePlaying(true);

        mp.setOnVideoSizeChangedListener((p, width, height) -> {
            if (activeNativeMediaPlayer == mp && width > 0 && height > 0) {
                aspectFrame.setAspectRatio((float) width / (float) height);
            }
        });

        mp.setOnInfoListener((p, what, extra) -> {
            if (activeNativeMediaPlayer != mp) return false;
            if (what == android.media.MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                bufferingSpinner.setVisibility(View.VISIBLE);
            } else if (what == android.media.MediaPlayer.MEDIA_INFO_BUFFERING_END
                    || what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                bufferingSpinner.setVisibility(View.GONE);
            } else {
                playbackLog("NATIVE PLAY info what=" + what + " extra=" + extra);
            }
            return false;
        });

        mp.setOnPreparedListener(p -> {
            if (activeNativeMediaPlayer != mp || !playerOpen) return;
            playbackLog("NATIVE PLAY prepared title=" + streamTitle + " dur=" + p.getDuration());
            bufferingSpinner.setVisibility(View.GONE);
            mediaPrepared[0] = true;
            if (isVod && resumeSeekMs > 0L) {
                try { p.seekTo((int) Math.min(Integer.MAX_VALUE, resumeSeekMs)); } catch (Throwable ignored) { }
            }
            if (surfaceReady[0] && !playerPausedByLifecycle) {
                try { p.start(); } catch (Throwable ignored) { }
            }
            rebuildOverlayControls.run();
        });

        mp.setOnCompletionListener(p -> {
            if (activeNativeMediaPlayer != mp || !playerOpen || currentPlaybackCompleted) return;
            if (!isVod) {
                playbackLog("NATIVE PLAY completed live boundary — reconnecting");
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    if (playerOpen && activeNativeMediaPlayer == mp && !playerPausedByLifecycle && sessionToken == livePlaySessionId) {
                        playWithNativeMediaPlayer(streamTitle, currentUrl, 0L, false, 0L, false);
                    }
                }, 650L);
            } else {
                long curPos = 0L;
                long rawDur = 0L;
                try {
                    curPos = Math.max(0L, p.getCurrentPosition());
                    rawDur = Math.max(0L, p.getDuration());
                } catch (Throwable ignored) { }
                long dur = Math.max(rawDur, Math.max(curPos, expectedDurMs));
                advanceOrCompletePlayback(currentUrl, curPos, dur, true, false);
            }
        });

        mp.setOnErrorListener((p, what, extra) -> {
            playbackLog("NATIVE PLAY error what=" + what + " extra=" + extra + " url=" + playUrl);
            if (activeNativeMediaPlayer != mp || !playerOpen) return true;
            boolean audioSinkRejected = (what == 804 || extra == -19 || extra == -12);
            if (canTryRawFallback && !audioSinkRejected) {
                playWithNativeMediaPlayer(streamTitle, currentUrl, resumeSeekMs, isVod, expectedDurMs, true);
                return true;
            }
            long rawErrPos = 0L;
            try { if (isVod) rawErrPos = Math.max(0L, p.getCurrentPosition()); } catch (Throwable ignored) { }
            final long errPos = rawErrPos;
            String diagSnapshot = lastAudioTrackDiag;
            releaseActivePlayer();
            String msg = (isVod ? "Title: " : "Channel: ") + streamTitle
                + "\nError: Native MediaPlayer (" + what + " / " + extra + ")";
            if (audioSinkRejected) {
                msg += "\n\nBoth ExoPlayer and Android MediaPlayer were blocked from opening an audio track (AudioFlinger error "
                    + extra + ")."
                    + "\nOn Nvidia Shield, stale tracks stay locked for this app across updates until the HDMI audio pool resets:\n"
                    + "• Reboot Shield (Settings → Device Preferences → Reboot), OR\n"
                    + "• Toggle Stereo upmix / Surround sound off & on under Display & Sound → Advanced sound settings.";
            }
            if (diagSnapshot != null && !diagSnapshot.isEmpty()) {
                msg += "\n\nDiag: " + diagSnapshot;
            }
            Dialog errDlg = ThemeDialogs.showMessage(MainActivity.this, "⚠", "Playback issue", msg,
                "RETRY NATIVE", () -> playWithNativeMediaPlayer(streamTitle, currentUrl, errPos, isVod, expectedDurMs, false),
                "EXOPLAYER", () -> {
                    audioRecoveryAttemptsForUrl = 0;
                    safeAudioModeForUrl = false;
                    playStreamInternal(streamTitle, currentUrl, 0, errPos, isVod, expectedDurMs, true, false);
                },
                isVod ? "BACK" : "BACK TO CHANNELS", MainActivity.this::exitPlayerToChannels);
            errDlg.setOnCancelListener(d -> MainActivity.this.exitPlayerToChannels());
            return true;
        });

        try {
            java.util.HashMap<String, String> headers = new java.util.HashMap<>();
            headers.put("User-Agent", "CanadianIPTV/0.4 AndroidTV");
            mp.setDataSource(this, Uri.parse(playUrl), headers);
            mp.prepareAsync();
        } catch (Throwable err) {
            playbackLog("NATIVE PLAY prepare failed: " + err);
            if (canTryRawFallback) {
                playWithNativeMediaPlayer(streamTitle, currentUrl, resumeSeekMs, isVod, expectedDurMs, true);
                return;
            }
            String diagSnapshot = lastAudioTrackDiag;
            releaseActivePlayer();
            String msg = (isVod ? "Title: " : "Channel: ") + streamTitle
                + "\nError: Native MediaPlayer start failed (" + err.getClass().getSimpleName() + ")";
            if (diagSnapshot != null && !diagSnapshot.isEmpty()) {
                msg += "\n\nDiag: " + diagSnapshot;
            }
            Dialog errDlg = ThemeDialogs.showMessage(MainActivity.this, "⚠", "Playback issue", msg,
                "RETRY", () -> playWithNativeMediaPlayer(streamTitle, currentUrl, resumeSeekMs, isVod, expectedDurMs, false),
                null, null,
                isVod ? "BACK" : "BACK TO CHANNELS", MainActivity.this::exitPlayerToChannels);
            errDlg.setOnCancelListener(d -> MainActivity.this.exitPlayerToChannels());
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (playerOpen) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) resetInactivityTimer();
            if (playerOverlay != null) {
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
                        if (playerOverlay instanceof ViewGroup) {
                            ViewGroup ovGroup = (ViewGroup) playerOverlay;
                            View curFocus = getCurrentFocus();
                            int dir = keyCode == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
                            View next = (curFocus != null && isDescendant(ovGroup, curFocus))
                                ? FocusFinder.getInstance().findNextFocus(ovGroup, curFocus, dir)
                                : FocusFinder.getInstance().findNextFocus(ovGroup, null, dir);
                            if (next != null && isDescendant(ovGroup, next) && next.requestFocus()) {
                                return true;
                            }
                        }
                        return true;
                    }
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
        if ("SERIES_DETAIL".equals(activeBrowseSection)) {
            exitSeriesDetailBack();
            return;
        }
        if ("FREE TV".equals(activeBrowseSection) && freeSubmenuBackHandler != null) {
            Runnable backAction = freeSubmenuBackHandler;
            freeSubmenuBackHandler = null;
            backAction.run();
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
        if (hasAnyEnabledPlaylist()) {
            showTvGuide();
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
        return compareNormalizedKeys(channelSortKey(first), channelSortKey(second));
    }

    private int compareNormalizedKeys(String a, String b) {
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
        item.setPadding(dp(12), dp(6), dp(10), dp(6));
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
        LinearLayout.LayoutParams p = params(-1, 36);
        p.bottomMargin = dp(3);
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
        ThemeDialogs.showMessage(this, "ℹ", title, message, "GOT IT", null);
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
