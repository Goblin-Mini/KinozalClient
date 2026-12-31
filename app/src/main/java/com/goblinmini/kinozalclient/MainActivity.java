package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.util.Log;
import android.view.Choreographer;
import android.widget.ImageView;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.animation.ObjectAnimator;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.graphics.Rect;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.URLEncoder;
import java.net.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

public class MainActivity extends Activity {
    private static final int REQUEST_CLOUDFLARE_ACTIVITY = 9417;
    private static final int BG = Color.rgb(16, 19, 23);
    private static final int PANEL = Color.rgb(29, 34, 39);
    private int GOLD = Color.rgb(251, 226, 173);
    private static final int RED = Color.rgb(174, 55, 18);
    private static final int TEAL = Color.rgb(115, 164, 170);
    private static final java.util.regex.Pattern LOGIN_PASSWORD_TYPE =
            java.util.regex.Pattern.compile("\\btype\\s*=\\s*(['\\\"]?)password\\1");
    private static final String PREFS = "kinozal_settings";
    private static final String FONT_SIZE_OFFSET_KEY = "font_size_offset_sp";
    private int fontOffsetSp = 0;
    private static final String[] MIRRORS = {
            "https://kinozal.me", "https://kinozal.guru",
            "https://kinozal.jumpingcrab.com"
    };

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    // Catalogue HTTP is isolated from playback, images and legacy WebView work.
    // Foreground and background lanes are separate so feed refresh cannot starve
    // category navigation, search or torrent details.
    private final ExecutorService catalogueForegroundIo = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "KinozalCatalogueForeground");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService catalogueBackgroundIo = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "KinozalCatalogueBackground");
        thread.setDaemon(true);
        return thread;
    });
    // External integrations must never queue behind catalog/cache work. TorrServer
    // polling can take up to a minute; Jackett searches must remain responsive.
    private final ExecutorService externalServicesIo = Executors.newFixedThreadPool(4, r -> {
        Thread thread = new Thread(r, "KinozalExternalServices");
        thread.setDaemon(true);
        return thread;
    });
    // Keep playback independent from long-running catalogue/feed tasks.
    private final ExecutorService seedpipeIo = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "KinozalSeedpipePlayback");
        thread.setDaemon(true);
        return thread;
    });
    // Image cache reads/downloads must not block catalogue parsing or other app I/O.
    private final ExecutorService imageIo = Executors.newFixedThreadPool(3);
    // Home refresh is isolated so nine feed requests cannot starve poster loading.
    private final ExecutorService homeRefreshIo = Executors.newFixedThreadPool(4);
    // CookieManager.flush() can block while WebView persists its cookie database.
    // Never run it from onPageFinished()/onPause on the Android main thread.
    private final ExecutorService sessionPersistenceIo = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "KinozalSessionPersistence");
        thread.setDaemon(true);
        return thread;
    });
    private final java.util.concurrent.atomic.AtomicLong lastPageCookieSnapshotAt =
            new java.util.concurrent.atomic.AtomicLong(0L);

    // WebView callbacks may arrive after Activity.onDestroy() has shut down
    // the executors. Ignore those late tasks instead of crashing the UI thread.
    private void executeSafely(ExecutorService executor, Runnable task) {
        if (executor == null || task == null || executor.isShutdown()
                || isFinishing() || isDestroyed()) return;
        try {
            executor.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // The executor may be shut down between the state check and execute().
        }
    }
    private KinozalHttpClient client;
    private Socks5ProxyBridge socks5Bridge;
    private DiskCache diskCache;
    private LruCache<String, Bitmap> decodedImageCache;
    private String mirror;
    private String currentPath = "browse.php";
    private String currentTitle = "Все раздачи";
    private TextView sidebarConnectionInfo;
    private TextView sidebarCategoryInfo;
    private TextView sidebarCountryInfo;
    private TextView sidebarVersionInfo;
    private TextView sidebarLoginInfo;
    private Button sidebarLogoutButton;
    private int lastLoadedTorrentCount = 0;
    private String lastKinozalConnectionStatus = "не проверено";
    private String activeTorrentDetailsHref = "";
    private String pendingDetailPrefetchHref = "";
    private final java.util.Set<String> detailPrefetchScheduled = new java.util.HashSet<>();
    private LinearLayout root, sidebar, content, list, menuItems;
    private ScrollView homeScrollView;
    private ScrollView collectionsScrollView;
    private ScrollView browseScrollView;
    private LinearLayout browseList;
    private AfishaPanel activeAfishaPanel;
    private LinearLayout homeList, collectionsList;
    private ViewGroup feedScreenParent;
    private ScrollView activeFeedScrollView;
    private String activeFeedScreen = "home";
    private float swipeRefreshDownX = 0f;
    private float swipeRefreshDownY = 0f;
    private float swipeRefreshPull = 0f;
    private boolean swipeRefreshTracking = false;
    private FrameLayout swipeRefreshOverlay;
    private LinearLayout swipeRefreshIndicator;
    private ProgressBar swipeRefreshSpinner;
    private TextView swipeRefreshLabel;
    private boolean swipeRefreshInProgress = false;
    private boolean homeLoadedOnce = false;
    private List<HomeSection> homeDiskCacheSnapshot = new ArrayList<>();
    private boolean collectionsLoadedOnce = false;
    private android.content.BroadcastReceiver feedCacheReceiver;
    private final Map<String, TextView> feedRefreshStatusViews = new HashMap<>();
    private final Map<String, ProgressBar> feedRefreshProgressViews = new HashMap<>();
    private final Map<String, LinearLayout> feedRefreshPanels = new HashMap<>();
    private final Map<String, Button> feedRefreshButtons = new HashMap<>();
    private final Map<String, ObjectAnimator> feedRefreshAnimations = new HashMap<>();
    private List<HomeSection> collectionsSectionsMemory = new ArrayList<>();
    private TextView heading, status;
    private ProgressBar progress;
    private EditText search, localListSearch;
    private LinearLayout mainSearchBar, localListSearchBar;
    private List<Torrent> activeLocalItems = new ArrayList<>();
    private View focusedTorrentSource;
    private final List<Torrent> torrents = new ArrayList<>();
    private int page = 0;
    private String searchSort = "date";
    private boolean searchSortDescending = true;
    private String localSort = "recent";
    private boolean localSortDescending = true;
    private LinearLayout searchSortBar;
    private Button sortDateButton, sortSizeButton, sortSeedsButton;
    private AlertDialog settingsDialog;
    private boolean plusSettingsRefreshPending = false;
    private boolean refreshingTorrentCardForPlus = false;
    private AlertDialog activeTorrentDetailsDialog;
    private Torrent activeTorrentDetailsTorrent;
    private TorrentDetails activeTorrentDetailsData;
    private View plusVoiceSearchButton;
    private Button plusAdvancedSearchButton;
    private final java.util.Map<View, String> plusFeatureControls = new java.util.LinkedHashMap<>();
    private static final String FAVORITES_KEY = "local_favorites";
    private volatile String lastHtml = "";
    private ActivityBrowserSession activityBrowserSession;
    private BrowserSessionManager browserSessions;
    private BrowserPageCallback pendingBrowserCallback;
    private String activeBrowserRequestUrl = "";
    private boolean browserRequestInFlight = false;
    private boolean cloudflareWindowOpenPending = false;
    // True while the shared WebView is displaying an active Cloudflare challenge.
    // The user must be able to open the interactive window without navigating away.
    private boolean cloudflareChallengeInProgress = false;
    // Original protected URL that must remain visible while the user completes a Cloudflare check.
    private String pendingCloudflareChallengeUrl = "";
    private boolean cloudflareWindowForChallenge = false;
    private boolean cloudflareChallengeResolvedForReload = false;
    // A successful clearance can arrive before Kinozal renders the protected page.
    // Reload the original URL once with the newly issued cookie, then keep polling.
    private boolean cloudflareClearanceReloadIssued = false;
    // Snapshot the clearance value before this challenge; an old cookie must not
    // be mistaken for completion of the challenge currently on screen.
    private String cloudflareClearanceCookieAtChallengeStart = "";
    private AlertDialog cloudflareDialog;
    private boolean pendingKinozalLogout = false;
    private String pendingKinozalLogoutHost = "";
    // Keep the request pending while DOM extraction / Cloudflare polling is asynchronous.
    private boolean browserResponseProcessing = false;
    // Identifies whether the active WebView navigation belongs to the user or a background feed.
    private boolean activeBrowserRequestUserPriority = false;
    // Retry transient DNS lookup failures on the same mirror before failing the
    // request. This does not change cookies, user-agent, or mirror selection.
    private int browserDnsRetryCount = 0;
    private final BrowserRequestQueue browserRequestQueue = new BrowserRequestQueue();
    private final android.os.Handler browserHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final BrowserRequestWatchdog browserRequestWatchdog =
            new BrowserRequestWatchdog(browserHandler);
    private boolean startupCatalogReady = false;
    private boolean firstLaunchAuthorizationPending = false;
    private boolean firstLaunchAuthorizationShown = false;
    private String pendingTvTorrentHref = "";
    private String pendingTvTorrentTitle = "";
    private String pendingExternalSearchQuery = "";
    private boolean startupCatalogStarted = false;
    private boolean autoSessionRestoreInProgress = false;
    private boolean sessionValidationInProgress = false;
    // Re-check the authoritative profile page before treating a catalogue redirect as an expired session.
    private boolean sessionRecheckInProgress = false;
    private final List<Runnable> sessionRestoreWaiters = new ArrayList<>();
    private boolean sessionRestoreFailed = false;
    private int sessionValidationRetryCount = 0;
    private boolean automaticUpdateCheckScheduled = false;
    private boolean homeCacheDisplayed = false;
    private boolean homeCacheLoadFinished = false;
    private boolean initialHomeFetchPending = false;
    private boolean homeRefreshInProgress = false;
    // Home/collection and Android TV feed refreshes share one WebView. Queue
    // interactive navigation until the background sequence releases it.
    private boolean browserFeedLoading = false;
    private Runnable pendingBrowserNavigation;
    private List<HomeSection> homeSectionsMemory = new ArrayList<>();
    private String homeCacheDiagnostic = "Кэш главной ещё не проверялся";
    // Temporary feed diagnostics: timings and response metadata only; never store cookies or page bodies.
    private final StringBuilder feedLoadDiagnostics = new StringBuilder();
    private final Object feedDiagnosticsLock = new Object();
    private long feedDiagnosticStartedAtMs = 0L;
    private String feedDiagnosticGroup = "";
    private void resetFeedDiagnostics(String group, String[] paths) {
        synchronized (feedDiagnosticsLock) {
            feedLoadDiagnostics.setLength(0);
            feedDiagnosticStartedAtMs = android.os.SystemClock.elapsedRealtime();
            feedDiagnosticGroup = group;
        }
        FeedDiagnostics.start(this, group, client == null ? "?" : client.getMirror(), paths, "WebView");
        appendFeedDiagnostic("START", "начата загрузка группы");
    }
    private void appendFeedDiagnostic(String stage, String details) {
        long elapsed = feedDiagnosticStartedAtMs == 0L ? 0L
                : android.os.SystemClock.elapsedRealtime() - feedDiagnosticStartedAtMs;
        String line = String.format(java.util.Locale.ROOT, "[+%d ms] %s %s%n", elapsed, stage,
                details == null ? "" : details);
        synchronized (feedDiagnosticsLock) {
            feedLoadDiagnostics.append(line);
            if (feedLoadDiagnostics.length() > 48000)
                feedLoadDiagnostics.delete(0, feedLoadDiagnostics.length() - 48000);
        }
        FeedDiagnostics.log(this, feedDiagnosticGroup, stage, details);
    }
    private String getFeedDiagnosticsText() {
        String persistent = FeedDiagnostics.read(this);
        if (!persistent.trim().isEmpty()) return persistent;
        synchronized (feedDiagnosticsLock) { return feedLoadDiagnostics.toString(); }
    }

    private int homeRenderGeneration = 0;
    // Lightweight startup diagnostics: frame gaps and expensive home-row renders.
    private boolean homePerfMonitoring = false;
    private long homePerfLastFrameNanos = 0L;
    private long homePerfStartedAtMs = 0L;
    private int homePerfSlowFrames = 0;
    private final Choreographer.FrameCallback homePerfFrameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!homePerfMonitoring) return;
            if (homePerfLastFrameNanos != 0L) {
                long frameGapMs = (frameTimeNanos - homePerfLastFrameNanos) / 1_000_000L;
                if (frameGapMs >= 32L) {
                    homePerfSlowFrames++;
                    Log.w("KinozalPerf", "slow frame gap=" + frameGapMs
                            + "ms, homeLoading=true, renderedSections=" + homeRenderGeneration);
                }
            }
            homePerfLastFrameNanos = frameTimeNanos;
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void startHomePerformanceMonitor() {
        if (homePerfMonitoring) return;
        homePerfMonitoring = true;
        homePerfStartedAtMs = android.os.SystemClock.elapsedRealtime();
        homePerfLastFrameNanos = 0L;
        homePerfSlowFrames = 0;
        FeedDiagnostics.log(this, "home", "PERF_DEVICE",
                "model=" + android.os.Build.MODEL
                + ", manufacturer=" + android.os.Build.MANUFACTURER
                + ", sdk=" + android.os.Build.VERSION.SDK_INT
                + ", abi=" + android.os.Build.SUPPORTED_ABIS[0]
                + ", screen=" + getResources().getDisplayMetrics().widthPixels + "x"
                + getResources().getDisplayMetrics().heightPixels
                + ", density=" + getResources().getDisplayMetrics().density
                + ", appMemoryClassMB=" + ((android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE))
                    .getMemoryClass()
                + ", lowRamDevice=" + getSystemService(android.app.ActivityManager.class).isLowRamDevice());
        Choreographer.getInstance().postFrameCallback(homePerfFrameCallback);
    }

    private void stopHomePerformanceMonitor() {
        if (!homePerfMonitoring) return;
        homePerfMonitoring = false;
        Choreographer.getInstance().removeFrameCallback(homePerfFrameCallback);
        long duration = android.os.SystemClock.elapsedRealtime() - homePerfStartedAtMs;
        FeedDiagnostics.log(this, "home", "PERF_SUMMARY",
                "durationMs=" + duration + ", slowFramesOver32ms=" + homePerfSlowFrames
                + ", renderedSections=" + homeRenderGeneration);
    }

    // Per-category timing diagnostics. These measurements do not cache pages or alter request behavior.
    private long browsePerfStartedAtMs = 0L;
    private String browsePerfPath = "";

    private void logBrowsePerf(String stage, long durationMs, String details) {
        FeedDiagnostics.log(this, "catalog", "PERF_" + stage,
                "durationMs=" + durationMs + ", " + details);
    }

    private volatile String lastBrowserError = "Причина пока не определена";
    // Infohash is prefetched while the native details dialog is being viewed.
    // This hides the Kinozal/Cloudflare round trip behind the user's reading time.
    private final java.util.Map<String, String> infoHashCache = new java.util.HashMap<>();
    private String pendingInfoHashId;
    private long pendingInfoHashRequestId;
    private Runnable pendingInfoHashTimeout;
    private final List<java.util.function.Consumer<String>> pendingInfoHashCallbacks = new ArrayList<>();

    private final java.util.LinkedHashMap<String, String> pageCache =
            new java.util.LinkedHashMap<String, String>(48, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, String> eldest) {
                    return size() > 48;
                }
            };

    // Bounded LRU cache for parsed torrent detail models.
    private final TorrentDetailsCache torrentDetailsCache = new TorrentDetailsCache();



    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        browserSessions = ((KinozalApplication) getApplication()).getBrowserSessionManager();
        activityBrowserSession = new ActivityBrowserSession(this);
        GOLD = getAccentColor(getSharedPreferences(PREFS, MODE_PRIVATE).getString("accent_color", "gold"));
        fontOffsetSp = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(FONT_SIZE_OFFSET_KEY, 0);
        readTvLaunchIntent(getIntent());
        mirror = getSharedPreferences(PREFS, MODE_PRIVATE).getString("mirror", MIRRORS[0]);
        if ("https://kinozal.tv".equalsIgnoreCase(mirror)) {
            mirror = MIRRORS[0];
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("mirror", mirror).apply();
        }
        client = new KinozalHttpClient(this, mirror);
        client.setCloudflareChallengeListener(this::onNativeCloudflareChallenge);
        diskCache = new DiskCache(this, 200L * 1024L * 1024L);
        int bitmapCacheBytes = (int) Math.min(16L * 1024L * 1024L,
                Math.max(2L * 1024L * 1024L, Runtime.getRuntime().maxMemory() / 8L));
        decodedImageCache = new LruCache<String, Bitmap>(bitmapCacheBytes) {
            @Override protected int sizeOf(String key, Bitmap value) {
                return value == null ? 0 : value.getAllocationByteCount();
            }
        };
        buildShell();
        PlusAccess.refresh(this, this::onPlusEntitlementsUpdated);
        // Read the last successful home snapshot off the UI thread. This runs
        // alongside proxy/session initialization so a returning user sees
        // useful content before the sequential WebView refresh begins.
        preloadHomeCache();
        socks5Bridge = Socks5ProxyBridge.getInstance(this);
        String savedBrowserCookies = client.getSavedBrowserCookies();
        initializeNetwork(savedBrowserCookies);
        loadExternalCountryInfo(sidebarCountryInfo);
    }


    private void initializeNetwork(String savedBrowserCookies) {
        Socks5ProxyBridge.Settings config = socks5Bridge.getSettings();
        if (config.enabled && !PlusAccess.hasFeature(this, "proxy")) {
            socks5Bridge.stop();
            client.setProxy(Proxy.NO_PROXY);
            continueStartup(savedBrowserCookies);
            return;
        }
        if (!config.enabled) {
            client.setProxy(Proxy.NO_PROXY);
            continueStartup(savedBrowserCookies);
            return;
        }
        try {
            Proxy localProxy = socks5Bridge.start();
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                socks5Bridge.stop();
                throw new IllegalStateException("Компонент WebView не поддерживает прокси. Обновите Android System WebView.");
            }
            applyWebViewProxy(true, () -> {
                client.setProxy(localProxy);
                continueStartup(savedBrowserCookies);
            });
        } catch (Exception e) {
            client.setProxy(blockedProxy());
            status.setText("SOCKS5 не запущен: " + safe(e.getMessage()));
            showMessage("Не удалось включить SOCKS5: " + safe(e.getMessage())
                    + "\\nПрямое подключение не используется.");
        }
    }

    private Proxy blockedProxy() {
        // Fail closed if an enabled proxy cannot start; never silently fall back to direct traffic.
        return new Proxy(Proxy.Type.HTTP, new java.net.InetSocketAddress("127.0.0.1", 1));
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (event != null && activeFeedScrollView != null && !swipeRefreshInProgress) {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                swipeRefreshTracking = activeFeedScrollView.getScrollY() <= dp(2)
                        && event.getY() <= dp(180);
                swipeRefreshDownX = event.getX();
                swipeRefreshDownY = event.getY();
                swipeRefreshPull = 0f;
            } else if (action == android.view.MotionEvent.ACTION_MOVE && swipeRefreshTracking) {
                float dx = Math.abs(event.getX() - swipeRefreshDownX);
                float dy = event.getY() - swipeRefreshDownY;
                if (dy > 0 && dy > dx * 1.15f
                        && activeFeedScrollView.getScrollY() <= dp(2)) {
                    swipeRefreshPull = Math.min(1f, dy / dp(112));
                    updateSwipeRefreshIndicator(swipeRefreshPull, false);
                } else if (dy < -dp(6) || dx > Math.abs(dy)) {
                    swipeRefreshTracking = false;
                    hideSwipeRefreshIndicator();
                }
            } else if (action == android.view.MotionEvent.ACTION_UP && swipeRefreshTracking) {
                float dx = Math.abs(event.getX() - swipeRefreshDownX);
                float dy = event.getY() - swipeRefreshDownY;
                swipeRefreshTracking = false;
                boolean atTop = activeFeedScrollView.getScrollY() <= dp(2);
                if (atTop && dy >= dp(90) && dy > dx * 1.25f) {
                    refreshActiveScreenFromSwipe();
                    return true;
                }
                hideSwipeRefreshIndicator();
            } else if (action == android.view.MotionEvent.ACTION_CANCEL) {
                swipeRefreshTracking = false;
                hideSwipeRefreshIndicator();
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private void ensureSwipeRefreshIndicator() {
        if (swipeRefreshOverlay != null) return;
        View decor = getWindow().getDecorView();
        if (!(decor instanceof FrameLayout)) return;
        swipeRefreshOverlay = (FrameLayout) decor;
        swipeRefreshIndicator = new LinearLayout(this);
        swipeRefreshIndicator.setOrientation(LinearLayout.HORIZONTAL);
        swipeRefreshIndicator.setGravity(Gravity.CENTER);
        swipeRefreshIndicator.setPadding(dp(18), dp(9), dp(18), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(32, 39, 45));
        bg.setCornerRadius(dp(24));
        bg.setStroke(dp(1), GOLD);
        swipeRefreshIndicator.setBackground(bg);
        swipeRefreshSpinner = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        swipeRefreshSpinner.setIndeterminate(true);
        swipeRefreshSpinner.setVisibility(View.GONE);
        swipeRefreshIndicator.addView(swipeRefreshSpinner,
                new LinearLayout.LayoutParams(dp(20), dp(20)));
        swipeRefreshLabel = text("Потяните, чтобы обновить", 13, Color.WHITE, true);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-2, -2);
        labelParams.leftMargin = dp(9);
        swipeRefreshIndicator.addView(swipeRefreshLabel, labelParams);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(10);
        swipeRefreshOverlay.addView(swipeRefreshIndicator, lp);
        swipeRefreshIndicator.setAlpha(0f);
        swipeRefreshIndicator.setTranslationY(-dp(62));
        swipeRefreshIndicator.setElevation(dp(30));
        swipeRefreshIndicator.setClickable(false);
        swipeRefreshIndicator.setFocusable(false);
    }

    private void updateSwipeRefreshIndicator(float progress, boolean loading) {
        ensureSwipeRefreshIndicator();
        if (swipeRefreshIndicator == null) return;
        float value = Math.max(0f, Math.min(1f, progress));
        swipeRefreshSpinner.setVisibility(loading ? View.VISIBLE : View.GONE);
        swipeRefreshLabel.setText(loading ? "Обновление…" : value >= 1f
                ? "Отпустите для обновления" : "Потяните, чтобы обновить");
        swipeRefreshIndicator.setAlpha(Math.min(1f, .25f + value * .75f));
        swipeRefreshIndicator.setTranslationY(-dp(62) + dp(72) * value);
        swipeRefreshIndicator.setVisibility(View.VISIBLE);
        if (loading) swipeRefreshInProgress = true;
    }

    private void hideSwipeRefreshIndicator() {
        if (swipeRefreshIndicator == null || swipeRefreshInProgress) return;
        swipeRefreshIndicator.animate().alpha(0f).translationY(-dp(62)).setDuration(160L)
                .withEndAction(() -> {
                    if (swipeRefreshIndicator != null && !swipeRefreshInProgress)
                        swipeRefreshIndicator.setVisibility(View.GONE);
                }).start();
    }

    private void finishSwipeRefreshIndicator(String message) {
        if (swipeRefreshLabel != null && message != null) swipeRefreshLabel.setText(message);
        if (swipeRefreshSpinner != null) swipeRefreshSpinner.setVisibility(View.GONE);
        swipeRefreshInProgress = false;
        if (swipeRefreshIndicator != null) {
            swipeRefreshIndicator.animate().alpha(0f).translationY(-dp(62)).setDuration(260L)
                    .withEndAction(() -> {
                        if (swipeRefreshIndicator != null) swipeRefreshIndicator.setVisibility(View.GONE);
                    }).start();
        }
    }
    
    private void completeAfishaSwipeRefresh(boolean success, String message) {
        runOnUiThread(() -> {
            if (swipeRefreshInProgress && "afisha".equals(activeFeedScreen))
                finishSwipeRefreshIndicator(success ? "Обновлено" : "Ошибка обновления");
            if (status != null && message != null && !message.isEmpty()) status.setText(message);
        });
    }


    private void refreshActiveScreenFromSwipe() {
        if (isFinishing() || swipeRefreshInProgress) return;
        updateSwipeRefreshIndicator(1f, true);
        switch (activeFeedScreen == null ? "" : activeFeedScreen) {
            case "home":
                refreshAllFeedsInBrowser("home");
                break;
            case "collections":
                refreshAllFeedsInBrowser("collections");
                break;
            case "afisha":
                if (activeAfishaPanel != null) activeAfishaPanel.refreshNow((success, message) ->
                        completeAfishaSwipeRefresh(success, message));
                else finishSwipeRefreshIndicator("Экран недоступен");
                break;
            case "browse":
                if (currentPath != null && !currentPath.isEmpty()
                        && !"collections".equals(currentPath)) {
                    load(currentPath, currentTitle, () ->
                            finishSwipeRefreshIndicator(progress != null && progress.getVisibility() != View.VISIBLE
                                    ? "Обновлено" : "Ошибка обновления"));
                } else finishSwipeRefreshIndicator("Нет данных для обновления");
                break;
            default:
                finishSwipeRefreshIndicator("Нет данных для обновления");
                break;
        }
    }

    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readTvLaunchIntent(intent);
        if (startupCatalogReady) browserHandler.postDelayed(this::openConfiguredStartupSource, 150);
    }

    private void readTvLaunchIntent(android.content.Intent intent) {
        if (intent == null) return;
        Uri incomingData = intent.getData();
        if (incomingData != null && "kinozal".equals(incomingData.getScheme())) {
            if ("torrent".equals(incomingData.getHost())) {
                String href = incomingData.getQueryParameter("href");
                if (href != null && !href.trim().isEmpty()) {
                    pendingTvTorrentHref = href.trim();
                    pendingTvTorrentTitle = incomingData.getQueryParameter("title");
                }
            } else if ("search".equals(incomingData.getHost())) {
                String query = incomingData.getQueryParameter("q");
                if (query != null && !query.trim().isEmpty()) pendingExternalSearchQuery = query.trim();
            }
        }
        String action = intent.getAction();
        if (Intent.ACTION_SEARCH.equals(action) || "android.intent.action.WEB_SEARCH".equals(action)) {
            String query = intent.getStringExtra(android.app.SearchManager.QUERY);
            if (query == null || query.trim().isEmpty()) query = intent.getStringExtra("query");
            if (query != null && !query.trim().isEmpty()) pendingExternalSearchQuery = query.trim();
        }
        String href = intent.getStringExtra("tv_torrent_href");
        if (href != null && !href.trim().isEmpty()) {
            pendingTvTorrentHref = href.trim();
            pendingTvTorrentTitle = intent.getStringExtra("tv_torrent_title");
        }
    }

    private void continueStartup(String savedBrowserCookies) {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean("first_launch_authorization_handled", false)) {
            // On a fresh install, show the Kinozal authorization window before
            // opening any catalogue page. Persist the one-time decision so
            // later launches follow the user's configured startup section.
            prefs.edit().putBoolean("first_launch_authorization_handled", true).apply();
            firstLaunchAuthorizationPending = true;
            // Prepare the shared browser transport before showing first-launch
            // authorization. If the dialog is dismissed without signing in,
            // the startup catalogue must still use the same WebView transport
            // as every subsequent launch instead of falling back to native HTTP.
            restoreBrowserSession(savedBrowserCookies == null ? "" : savedBrowserCookies);
            return;
        }
        // Always keep the authenticated WebView transport available, even when
        // the saved cookie snapshot is empty or expired. This lets feed/category
        // requests use the same credential-based session recovery path instead
        // of silently falling back to native HTTP without automatic re-login.
        restoreBrowserSession(savedBrowserCookies == null ? "" : savedBrowserCookies);
    }

    private void applyWebViewProxy(boolean enabled, Runnable callback) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (enabled) throw new IllegalStateException("Эта версия WebView не поддерживает прокси");
            callback.run();
            return;
        }
        ProxyConfig.Builder builder = new ProxyConfig.Builder();
        if (enabled) builder.addProxyRule("http://127.0.0.1:" + socks5Bridge.getLocalPort());
        else builder.addDirect();
        ProxyController.getInstance().setProxyOverride(builder.build(),
                command -> runOnUiThread(command), callback);
    }

    private void showSocks5Settings() {
        if (!requirePlusFeature("proxy")) return;
        Socks5ProxyBridge.Settings cfg = socks5Bridge.getSettings();
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(12), dp(18), dp(8));
        panel.setBackgroundColor(BG);
        CheckBox enabled = new CheckBox(this);
        enabled.setText("Использовать SOCKS5 для приложения");
        enabled.setTextColor(GOLD);
        enabled.setButtonTintList(android.content.res.ColorStateList.valueOf(TEAL));
        enabled.setChecked(cfg.enabled);
        panel.addView(enabled);
        EditText host = proxyField("Адрес сервера", cfg.host, android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        EditText port = proxyField("Порт", String.valueOf(cfg.port), android.text.InputType.TYPE_CLASS_NUMBER);
        EditText username = proxyField("Логин (если требуется)", cfg.username,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText password = proxyField("Пароль (если требуется)", cfg.password,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        addProxyField(panel, "Сервер", host);
        addProxyField(panel, "Порт", port);
        addProxyField(panel, "Логин", username);
        addProxyField(panel, "Пароль", password);
        TextView note = text("Прокси применяется к WebView, каталогу, карточкам и диагностике. Пароль хранится зашифрованным в Android Keystore.",
                12, TEAL, false);
        note.setPadding(0, dp(8), 0, dp(4));
        panel.addView(note);
        Button test = button("Проверить подключение");
        test.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams testParams = new LinearLayout.LayoutParams(-1, dp(44));
        testParams.topMargin = dp(8);
        panel.addView(test, testParams);
        TextView testResult = text("Проверка ещё не выполнялась", 12, TEAL, false);
        testResult.setPadding(0, dp(5), 0, 0);
        panel.addView(testResult);
        test.setOnClickListener(v -> {
            final String testHost = host.getText().toString().trim();
            final String testUser = username.getText().toString().trim();
            final String testPassword = password.getText().toString();
            final int testPort;
            try { testPort = Integer.parseInt(port.getText().toString().trim()); }
            catch (Exception e) { testResult.setTextColor(RED); testResult.setText("Укажите корректный порт"); return; }
            test.setEnabled(false);
            testResult.setTextColor(TEAL);
            testResult.setText("Проверка SOCKS5 и авторизации…");
            executeSafely(io, () -> {
                try {
                    socks5Bridge.testConnection(testHost, testPort, testUser, testPassword);
                    runOnUiThread(() -> {
                        test.setEnabled(true);
                        testResult.setTextColor(GOLD);
                        testResult.setText("✓ SOCKS5 отвечает, авторизация успешна. Страна подключения отображается в настройках.");
                    });
                } catch (Exception e) {
                    String error = safe(e.getMessage());
                    runOnUiThread(() -> {
                        test.setEnabled(true);
                        testResult.setTextColor(RED);
                        testResult.setText("✕ Ошибка подключения: " + error);
                    });
                }
            });
        });
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("SOCKS5").setView(panel)
                .setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(TEAL);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                int portValue;
                try { portValue = Integer.parseInt(port.getText().toString().trim()); }
                catch (Exception e) { showMessage("Укажите корректный порт SOCKS5"); return; }
                try {
                    socks5Bridge.saveSettings(enabled.isChecked(), host.getText().toString(),
                            portValue, username.getText().toString(), password.getText().toString());
                    Proxy local;
                    if (enabled.isChecked()) local = socks5Bridge.start();
                    else { socks5Bridge.stop(); local = Proxy.NO_PROXY; }
                    if (enabled.isChecked() && !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        socks5Bridge.stop();
                        throw new IllegalStateException("Обновите Android System WebView: нет поддержки прокси");
                    }
                    applyWebViewProxy(enabled.isChecked(), () -> {
                        client.setProxy(local);
                        dialog.dismiss();
                        showMessage(enabled.isChecked() ? "SOCKS5 включён" : "SOCKS5 отключён");
                        if (activityBrowserSession.getWebView() != null) loadInitialCatalog();
                    });
                } catch (Exception e) {
                    client.setProxy(enabled.isChecked() ? blockedProxy() : Proxy.NO_PROXY);
                    showMessage("Ошибка SOCKS5: " + safe(e.getMessage()));
                }
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(560),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        enabled.requestFocus();
    }

    private EditText proxyField(String hint, String value, int inputType) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setText(value);
        field.setHint(hint);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(TEAL);
        field.setTextSize(fontSize(14));
        field.setInputType(inputType);
        field.setPadding(dp(10), dp(7), dp(10), dp(7));
        field.setBackground(shape(PANEL, TEAL));
        return field;
    }

    private void addProxyField(LinearLayout panel, String label, EditText field) {
        TextView caption = text(label, 13, TEAL, true);
        caption.setPadding(0, dp(5), 0, dp(2));
        panel.addView(caption);
        panel.addView(field, new LinearLayout.LayoutParams(-1, dp(43)));
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            if (firstLaunchAuthorizationPending && !firstLaunchAuthorizationShown
                    && root != null && root.isAttachedToWindow()) {
                firstLaunchAuthorizationShown = true;
                firstLaunchAuthorizationPending = false;
                browserHandler.postDelayed(this::showLogin, 350);
            } else {
                startInitialCatalogWhenReady();
            }
            scheduleAutomaticUpdateCheck();
        }
    }

    /**
     * Native HTTP equivalent of TrackScout's interceptor -> challenge controller
     * -> browser flow. Reuses Kinozal's single WebView lane and its existing
     * Cloudflare polling instead of creating a competing WebView.
     */
    private void onNativeCloudflareChallenge(String url, int statusCode, String cfRay) {
        final long challengeGeneration =
                client.getCloudflareChallengeController().getChallengeGeneration();
        AuthDiagnostics.log(this, "CF_NATIVE_CALLBACK_RECEIVED",
                "generation=" + challengeGeneration + ", status=" + statusCode
                + ", dialogShowing=" + (cloudflareDialog != null && cloudflareDialog.isShowing())
                + ", inProgress=" + cloudflareChallengeInProgress + ", url=" + url);
        browserHandler.post(() -> {
            if (isFinishing() || isDestroyed()) {
                client.getCloudflareChallengeController().onChallengeDismissed();
                return;
            }
            // If the shared WebView is already handling a challenge from another
            // request, attach this native request to that active clearance cycle.
            if (challengeGeneration != client.getCloudflareChallengeController()
                    .getChallengeGeneration()) return;
            // On a clean install, the authorization dialog owns the only visible
            // browser. A native/background challenge must never replace it with a
            // second window before the user has completed the first login.
            if (firstLaunchAuthorizationShown
                    || (cloudflareDialog != null && cloudflareDialog.isShowing()
                    && !cloudflareWindowForChallenge)) {
                AuthDiagnostics.log(MainActivity.this, "NATIVE_CHALLENGE_DEFERRED_DURING_LOGIN",
                        "firstLaunch=" + firstLaunchAuthorizationShown
                        + ", loginDialogShowing=" + (cloudflareDialog != null && cloudflareDialog.isShowing()));
                client.getCloudflareChallengeController().onChallengeDismissed();
                return;
            }
            AuthDiagnostics.log(this, "NATIVE_CLOUDFLARE_CHALLENGE",
                    "status=" + statusCode + ", cfRay=" + (cfRay == null ? "none" : cfRay)
                    + ", url=" + url);
            // A native HTTP challenge is already confirmed here. Mark it before
            // starting the browser navigation so the challenge UI is never mistaken
            // for an ordinary profile visit or left running invisibly.
            if (cloudflareChallengeInProgress && cloudflareDialog != null
                    && cloudflareDialog.isShowing()) {
                AuthDiagnostics.log(this, "CLOUDFLARE_DUPLICATE_CHALLENGE_SUPPRESSED",
                        "challenge window already visible; url=" + url);
                return;
            }
            if (!cloudflareChallengeInProgress) {
                cloudflareClearanceReloadIssued = false;
                cloudflareClearanceCookieAtChallengeStart =
                        getCloudflareClearanceCookieValue(
                                browserSessions.cookies().getCookie(client.getMirror()));
                AuthDiagnostics.log(MainActivity.this, "CF_CLEARANCE_BASELINE",
                        "source=native_http, cookiePresent="
                        + !cloudflareClearanceCookieAtChallengeStart.isEmpty());
            }
            cloudflareChallengeInProgress = true;
            cloudflareWindowForChallenge = true;
            pendingCloudflareChallengeUrl = url;
            if (activityBrowserSession.getWebView() == null) {
                restoreBrowserSession(client.getSavedBrowserCookies() == null
                        ? "" : client.getSavedBrowserCookies());
            }
            if (activityBrowserSession.getWebView() == null) {
                status.setText("Cloudflare заблокировал запрос. Браузерная сессия недоступна.");
                client.getCloudflareChallengeController().onChallengeDismissed();
                return;
            }
            // Pause the current WebView navigation without discarding its completion
            // callback or queued catalogue work. The callback is the owner of the
            // original request and must receive the response after clearance is renewed.
            browserRequestWatchdog.cancel();
            String interruptedUrl = activeBrowserRequestUrl;
            if (interruptedUrl != null && !interruptedUrl.isEmpty()) {
                pendingCloudflareChallengeUrl = interruptedUrl;
            }
            if (activityBrowserSession.getWebView() != null) activityBrowserSession.getWebView().stopLoading();
            browserRequestInFlight = false;
            browserResponseProcessing = false;
            AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_NATIVE_PAUSE",
                    "callbackPreserved=" + (pendingBrowserCallback != null)
                    + ", queuedRequests=" + browserRequestQueue.size()
                    + ", retryUrl=" + safeWebViewLogUrl(pendingCloudflareChallengeUrl));
            launchCloudflareActivity(url);
        });
    }

    private void scheduleAutomaticUpdateCheck() {
        if (automaticUpdateCheckScheduled) return;
        automaticUpdateCheckScheduled = true;
        // Let the home screen settle before making a background network request.
        browserHandler.postDelayed(() -> new UpdateManager(this).checkAutomatically(), 15000);
    }

    private void markStartupCatalogReady() {
        startupCatalogReady = true;
        updateSidebarLoginUnknown();
        startInitialCatalogWhenReady();
        // Validate the actual Kinozal profile session once the shared browser
        // is ready. Cookie presence alone must never be shown as a successful login.
        browserHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) validateSessionAfterResume();
        }, 1800L);
    }

    private void startInitialCatalogWhenReady() {
        if (!startupCatalogReady || startupCatalogStarted || !hasWindowFocus()
                || root == null || !root.isAttachedToWindow()) return;
        startupCatalogStarted = true;
        browserHandler.postDelayed(this::openConfiguredStartupSource, 350);
    }

    private void openConfiguredStartupSource() {
        if (!pendingExternalSearchQuery.isEmpty()) {
            String query = pendingExternalSearchQuery;
            pendingExternalSearchQuery = "";
            search.setText(query);
            submitSearch();
            Log.i("KinozalSearch", "Opened external voice search query");
            return;
        }
        if (!pendingTvTorrentHref.isEmpty()) {
            Torrent selected = new Torrent();
            selected.href = pendingTvTorrentHref;
            selected.title = pendingTvTorrentTitle == null || pendingTvTorrentTitle.trim().isEmpty()
                    ? "Раздача Kinozal" : pendingTvTorrentTitle;
            selected.size = selected.seeds = selected.leeches = "—";
            pendingTvTorrentHref = "";
            pendingTvTorrentTitle = "";
            showTorrent(selected);
            return;
        }
        android.content.SharedPreferences startupPrefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        // A clean installation must always start on Home. Only honor a startup
        // section after the user explicitly selected it in settings.
        if (!startupPrefs.getBoolean("startup_source_user_set", false)) {
            startupPrefs.edit().putString("startup_source", "home").apply();
        }
        String source = startupPrefs.getString("startup_source", "home");
        if ("collections".equals(source)) loadCollections();
        else if ("afisha".equals(source)) {
            if (PlusAccess.hasFeature(this, "afisha")) {
                openAfisha();
            } else {
                // A saved Plus-only start page must never strand a non-Plus user.
                startupPrefs.edit().putString("startup_source", "home").apply();
                loadInitialCatalog();
            }
        }
        else if ("browse.php".equals(source)) load("browse.php", "Все раздачи");
        else if ("browse.php?c=1002".equals(source)) load(source, "Все фильмы");
        else if ("browse.php?c=1001".equals(source)) load(source, "Все сериалы");
        else if ("browse.php?c=46".equals(source)) load(source, "Зарубежные сериалы");
        else if ("browse.php?c=45".equals(source)) load(source, "Российские сериалы");
        else loadInitialCatalog();
    }

    static class HomePoster {
        Torrent torrent;
        String imageUrl;
        // Prepared away from the UI thread before the card enters the view tree.
        List<String> preparedBadges;
    }

    private void loadInitialCatalog() {
        // User navigation is allowed to enter the priority WebView queue while
        // background feeds are loading. Do not park it behind browserFeedLoading.
        loadInitialCatalog(0);
    }

    private static final String[] HOME_PATHS = {
            "novinki.php",
            "top.php?j=&t=0&d=0&k=0&f=0&w=2&s=0",
            "top.php?j=&t=31&d=0&k=0&f=0&w=2&s=0",
            "top.php?j=&t=32&d=0&k=0&f=0&w=2&s=0",
            "top.php?j=&t=1&d=0&k=0&f=0&w=2&s=0",
            "top.php?t=2&d=0&f=0&k=0&j=&s=0&w=2",
            "top.php?j=&t=4&d=0&k=0&f=0&w=2&s=0",
            "top.php?j=&t=7&d=0&k=0&f=0&w=2&s=0"
    };
    private static final String[] HOME_TITLES = {
            "Новинки кино",
            "Топ раздач месяца",
            "Топ русские сериалы",
            "Топ иностранные сериалы",
            "Топ фильмы",
            "Топ мульты",
            "Топ музыка",
            "Топ игр"
    };

    private static final String[] COLLECTION_PATHS = {
            "top.php?j=Netflix",
            "top.php?j=HBO",
            "top.php?j=Marvel",
            "top_collections.php?j=Disney",
            "top.php?j=Pixar",
            "top_collections.php?j=%D0%9F%D1%81%D0%B8%D1%85%D0%BE%D1%82%D1%80%D0%B8%D0%BB%D0%BB%D0%B5%D1%80",
            "top_collections.php?j=%D0%9D%D0%BE%D0%B2%D0%BE%D0%B3%D0%BE%D0%B4%D0%BD%D0%B8%D0%B5%20%D0%B8%20%D1%80%D0%BE%D0%B6%D0%B4%D0%B5%D1%81%D1%82%D0%B2%D0%B5%D0%BD%D1%81%D0%BA%D0%B8%D0%B5",
            "top.php?j=%D0%A0%D0%B5%D0%B0%D0%BB%D1%8C%D0%BD%D1%8B%D0%B5%20%D1%81%D0%BE%D0%B1%D1%8B%D1%82%D0%B8%D1%8F",
            "top_collections.php?j=%D0%BE%D1%81%D0%BA%D0%B0%D1%80%D0%BE%D0%BD%D0%BE%D1%81%D0%BD%D1%8B%D0%B5",
            "top.php?j=%D1%8D%D0%BA%D1%80%D0%B0%D0%BD%D0%B8%D0%B7%D0%B0%D1%86%D0%B8%D1%8F",
            "top_collections.php?j=%D0%BF%D0%BE%D0%B1%D0%B5%D0%B3%20%D0%B8%D0%B7%20%D0%B7%D0%B0%D0%BA%D0%BB%D1%8E%D1%87%D0%B5%D0%BD%D0%B8%D1%8F",
            "top_collections.php?j=%D0%BA%D0%B8%D0%BD%D0%BE%D1%81%D0%BF%D0%BE%D1%80%D1%82",
            "top_collections.php?j=%D1%8D%D1%80%D0%BE%D1%82%D0%B5%D0%BA%D0%B0"
    };
    private static final String[] COLLECTION_TITLES = {
            "Netflix", "HBO", "Marvel", "Walt Disney", "Pixar",
            "Триллер", "Новый год", "Реальные события", "Оскар",
            "Экранизации", "Побег из заключения", "Спорт", "Эротика"
    };

    private boolean deferBrowserNavigationIfBusy(Runnable navigation) {
        if (!browserFeedLoading && !tvChannelsRefreshInProgress) return false;
        // Keep the latest explicit user choice; it will open as soon as the
        // background WebView sequence finishes instead of cancelling it.
        pendingBrowserNavigation = navigation;
        progress.setVisibility(View.VISIBLE);
        status.setText("Завершаем обновление каталога…");
        return true;
    }

    private void runPendingBrowserNavigation() {
        if (browserFeedLoading || tvChannelsRefreshInProgress || pendingBrowserNavigation == null) return;
        Runnable navigation = pendingBrowserNavigation;
        pendingBrowserNavigation = null;
        browserHandler.post(navigation);
    }

    private void loadCollections() {
        // Entering Collections is a screen action, not a reason to wait for the
        // background feed worker. Render any available snapshot immediately.
        activateFeedScreen("collections");
        currentPath = "collections";
        currentTitle = "Подборки";
        heading.setText("Подборки");
        synchronized (feedDiagnosticsLock) {
            feedLoadDiagnostics.setLength(0);
            feedDiagnosticStartedAtMs = android.os.SystemClock.elapsedRealtime();
            feedDiagnosticGroup = "Подборки";
        }
        FeedDiagnostics.start(this, "Подборки", client == null ? "?" : client.getMirror(),
                COLLECTION_PATHS, "вход на экран подборок");
        if (!collectionsSectionsMemory.isEmpty()) {
            boolean allFeedsCached = hasAllCollectionFeeds(collectionsSectionsMemory);
            collectionsLoadedOnce = allFeedsCached;
            appendFeedDiagnostic("CACHE_MEMORY", "экран показан из памяти Activity; секций="
                    + collectionsSectionsMemory.size() + ", карточек=" + countHomeCards(collectionsSectionsMemory)
                    + ", complete=" + allFeedsCached);
            renderHome(collectionsSectionsMemory);
            HomeFeedScheduler.refreshCachedIfStale(getApplicationContext(), "collections");
            status.setText(allFeedsCached ? "Показано лент: " + collectionsSectionsMemory.size()
                    : "Продолжаем загрузку подборок…");
            if (!allFeedsCached) resumeMissingCollectionFeeds();
            return;
        }
        List<HomeSection> cached = readCollectionsModel();
        if (cached != null && !cached.isEmpty()) {
            collectionsSectionsMemory = new ArrayList<>(cached);
            boolean allFeedsCached = hasAllCollectionFeeds(cached);
            collectionsLoadedOnce = allFeedsCached;
            java.io.File cacheFile = collectionsModelFile();
            long cacheAgeMs = cacheFile.isFile() ? Math.max(0L, System.currentTimeMillis() - cacheFile.lastModified()) : -1L;
            appendFeedDiagnostic("CACHE_DISK", "экран показан из файла kinozal_collections_model_v1.json; секций="
                    + cached.size() + ", карточек=" + countHomeCards(cached)
                    + ", fileBytes=" + (cacheFile.isFile() ? cacheFile.length() : 0L)
                    + ", fileAgeMs=" + cacheAgeMs);
            renderHome(cached);
            status.setText(allFeedsCached ? "Подборки из кэша" : "Продолжаем загрузку подборок…");
            HomeFeedScheduler.refreshCachedIfStale(getApplicationContext(), "collections");
            if (!allFeedsCached) resumeMissingCollectionFeeds();
            return;
        }
        appendFeedDiagnostic("CACHE_MISS", "валидный дисковый кеш не найден; запускается WebView-загрузка");
        if (browserFeedLoading) {
            // The Home feed owns the single WebView lane. Do not drop the
            // user's Collections navigation: resume it as soon as Home yields.
            pendingBrowserNavigation = this::loadCollections;
            status.setText("Подборки начнут загружаться после текущего обновления…");
            appendFeedDiagnostic("COLLECTIONS_DEFERRED",
                    "reason=home_or_tv_feed_busy; navigation queued for after current feed");
            return;
        }
        if (collectionsLoadedOnce) return;
        browserFeedLoading = true;
        showPageLoading("Загрузка подборок через WebView…");
        if (activityBrowserSession.getWebView() == null) restoreBrowserSession("");
        browserHandler.postDelayed(() -> loadHomeSectionsInBrowser(
                COLLECTION_PATHS, COLLECTION_TITLES, 0, new ArrayList<>(), 0),
                activityBrowserSession.getWebView() == null ? 350 : 100);
    }

    private boolean hasAllCollectionFeeds(List<HomeSection> cached) {
        if (cached == null) return false;
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (HomeSection section : cached) {
            if (section != null && section.items != null && !section.items.isEmpty()) {
                paths.add(section.path);
            }
        }
        for (String path : COLLECTION_PATHS) if (!paths.contains(path)) return false;
        return true;
    }

    /** Resume only missing feeds from the durable cache; never redownload completed rows. */
    private boolean isCollectionFeedCached(String path) {
        List<HomeSection> cached = collectionsSectionsMemory;
        if (cached == null || cached.isEmpty()) return false;
        for (HomeSection section : cached) {
            if (section != null && path.equals(section.path)
                    && section.items != null && !section.items.isEmpty()) return true;
        }
        return false;
    }

    private void resumeMissingCollectionFeeds() {
        if (isFinishing()) return;
        if (browserFeedLoading) {
            appendFeedDiagnostic("RESUME_WAIT", "another feed request is active; retry when it completes");
            // A partial Collections cache must not leave the screen permanently
            // incomplete when Home/TV currently owns the shared WebView.
            if ("collections".equals(currentPath) && pendingBrowserNavigation == null) {
                pendingBrowserNavigation = this::resumeMissingCollectionFeeds;
            }
            return;
        }
        List<HomeSection> cached = readCollectionsModel();
        if (cached == null) cached = new ArrayList<>();
        collectionsSectionsMemory = new ArrayList<>(cached);
        if (hasAllCollectionFeeds(cached)) {
            collectionsSectionsMemory = new ArrayList<>(cached);
            collectionsLoadedOnce = true;
            return;
        }
        if (activityBrowserSession.getWebView() == null) restoreBrowserSession("");
        browserFeedLoading = true;
        status.setText("Догружаем недостающие подборки…");
        browserHandler.postDelayed(() -> loadHomeSectionsInBrowser(
                COLLECTION_PATHS, COLLECTION_TITLES, 0, new ArrayList<>(), 0),
                activityBrowserSession.getWebView() == null ? 350 : 100);
    }

    private void preloadHomeCache() {
        if (!pendingTvTorrentHref.isEmpty()) {
            homeCacheLoadFinished = true;
            return;
        }
        executeSafely(io, () -> {
            List<HomeSection> cached = readHomeModel();
            runOnUiThread(() -> {
                homeCacheLoadFinished = true;
                homeDiskCacheSnapshot = cached == null ? new ArrayList<>() : new ArrayList<>(cached);
                if (!homeDiskCacheSnapshot.isEmpty()) {
                    homeSectionsMemory = new ArrayList<>(homeDiskCacheSnapshot);
                    homeCacheDisplayed = true;
                    homeLoadedOnce = true;
                    // Only attach Home when it is the currently selected startup page.
                    if ((currentPath == null || currentPath.isEmpty())
                            && "home".equals(getSharedPreferences(PREFS, MODE_PRIVATE)
                                    .getString("startup_source", "home"))) {
                        renderCachedHomeIfNeeded();
                        status.setText("Главная · восстановлена из кэша");
                        HomeFeedScheduler.scheduleInitial(getApplicationContext(), "home");
                    }
                }
                if (initialHomeFetchPending) {
                    initialHomeFetchPending = false;
                    if (!homeLoadedOnce && (currentPath == null || currentPath.isEmpty())) {
                        startInitialHomeBrowserLoad();
                    }
                }
            });
        });
    }

    private void renderCachedHomeIfNeeded() {
        if (homeList == null || homeSectionsMemory.isEmpty()) return;
        // ensureFeedActions() inserts one fixed toolbar row before this method is
        // called. That row is not feed content and must not suppress cache render.
        // Only skip rendering when at least one actual home row is already present.
        int childCount = homeList.getChildCount();
        boolean hasToolbarOnly = childCount == 1
                && "feed-actions".equals(homeList.getChildAt(0).getTag());
        boolean hasRenderedContent = childCount > 0 && !hasToolbarOnly;
        if (hasRenderedContent) return;
        LinearLayout previous = list;
        list = homeList;
        renderHome(homeSectionsMemory);
        list = previous;
    }

    private void loadInitialCatalog(int startupRetry) {
        activateFeedScreen("home");
        // Keep the bulk refresh control pinned above the home feed even when
        // the page is restored entirely from cache or the first network load
        // has not completed yet.
        ensureFeedActions();
        currentPath = "";
        currentTitle = "Главная";
        heading.setText("Главная");
        if (homeLoadedOnce) {
            renderCachedHomeIfNeeded();
            status.setText("Главная · сохранённый экран");
            return;
        }
        if (!homeCacheLoadFinished) {
            initialHomeFetchPending = true;
            progress.setVisibility(View.VISIBLE);
            status.setText("Подготавливаем главную…");
            return;
        }
        startInitialHomeBrowserLoad();
    }

    private void startInitialHomeBrowserLoad() {
        activateFeedScreen("home");
        if (homeLoadedOnce || browserFeedLoading) return;
        browserFeedLoading = true;
        currentPath = "";
        currentTitle = "Главная";
        heading.setText("Главная");
        if (homeCacheDisplayed) {
            // Keep cached rows visible while fresh feeds arrive one by one.
            progress.setVisibility(View.VISIBLE);
            status.setText("Обновляем главную…");
        } else {
            showPageLoading("Загрузка главной через WebView…");
        }

        // Keep the authenticated browser session as the source of fresh feeds.
        // The local snapshot only improves first paint; it does not replace auth.
        if (activityBrowserSession.getWebView() == null) {
            restoreBrowserSession("");
        }
        browserHandler.postDelayed(() -> loadHomeSectionsInBrowser(
                HOME_PATHS, HOME_TITLES, 0, new ArrayList<>(), 0),
                activityBrowserSession.getWebView() == null ? 350 : 100);
    }

    private java.io.File homeModelFile() {
        return new java.io.File(getFilesDir(), "kinozal_home_model_v2.json");
    }

    private void saveHomeModel(List<HomeSection> sections) {
        try {
            org.json.JSONArray feeds = new org.json.JSONArray();
            for (HomeSection section : sections) {
                org.json.JSONObject feed = new org.json.JSONObject();
                feed.put("title", section.title);
                feed.put("path", section.path);
                org.json.JSONArray items = new org.json.JSONArray();
                for (HomePoster poster : section.items) {
                    org.json.JSONObject item = new org.json.JSONObject();
                    item.put("title", poster.torrent.title);
                    item.put("href", poster.torrent.href);
                    item.put("size", poster.torrent.size);
                    item.put("seeds", poster.torrent.seeds);
                    item.put("leeches", poster.torrent.leeches);
                    item.put("uploaded", poster.torrent.uploaded);
                    item.put("image", poster.imageUrl);
                    items.put(item);
                }
                feed.put("items", items);
                feeds.put(feed);
            }
            org.json.JSONObject rootJson = new org.json.JSONObject();
            rootJson.put("version", 2);
            rootJson.put("mirror", client.getMirror());
            rootJson.put("savedAt", System.currentTimeMillis());
            rootJson.put("feeds", feeds);
            java.io.File target = homeModelFile();
            java.io.File temp = new java.io.File(target.getParentFile(), target.getName() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
                out.write(rootJson.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (target.exists() && !target.delete()) throw new java.io.IOException("Cannot replace home cache");
            if (!temp.renameTo(target)) throw new java.io.IOException("Cannot commit home cache");
            // TV channels are refreshed separately from authenticated channel feeds.
        } catch (Exception ignored) { }
    }

    /** Persist completed home feeds immediately so navigation/app shutdown cannot erase progress. */
    private void saveHomeModelIncremental(List<HomeSection> updates) {
        if (updates == null || updates.isEmpty()) return;
        java.util.LinkedHashMap<String, HomeSection> merged = new java.util.LinkedHashMap<>();
        List<HomeSection> existing = readHomeModel();
        if (existing != null) for (HomeSection section : existing) {
            if (section != null && section.items != null && !section.items.isEmpty()) {
                merged.put(section.path, section);
            }
        }
        for (HomeSection section : updates) {
            if (section != null && section.items != null && !section.items.isEmpty()) {
                merged.put(section.path, section);
            }
        }
        List<HomeSection> snapshot = new ArrayList<>(merged.values());
        removeHomeDuplicates(snapshot);
        saveHomeModel(snapshot);
    }

    private List<HomeSection> readHomeModel() {
        java.io.File file = homeModelFile();
        if (!file.isFile() || file.length() <= 0 || file.length() > 8L * 1024L * 1024L) return null;
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            org.json.JSONObject rootJson = new org.json.JSONObject(new String(bytes, StandardCharsets.UTF_8));
            if (rootJson.optInt("version") != 2) return null;
            // The home feed is a display snapshot, not an authenticated session.
            // Keep showing the last valid snapshot across mirror changes and age;
            // refresh policy decides when network data is replaced.
            org.json.JSONArray feeds = rootJson.optJSONArray("feeds");
            if (feeds == null) return null;
            List<HomeSection> result = new ArrayList<>();
            for (int i = 0; i < feeds.length(); i++) {                org.json.JSONObject feed = feeds.optJSONObject(i);
                if (feed == null) continue;
                String cachedPath = feed.optString("path");
                // Drop legacy "new arrivals" sections saved by older builds.
                if (cachedPath.isEmpty() || "?page=1".equals(cachedPath)) continue;
                HomeSection section = new HomeSection(feed.optString("title"), cachedPath);
                org.json.JSONArray items = feed.optJSONArray("items");
                if (items == null) continue;
                for (int j = 0; j < items.length(); j++) {
                    org.json.JSONObject value = items.optJSONObject(j);
                    if (value == null) continue;
                    HomePoster poster = new HomePoster();
                    poster.torrent = new Torrent();
                    poster.torrent.title = value.optString("title");
                    poster.torrent.href = value.optString("href");
                    poster.torrent.size = value.optString("size", "—");
                    poster.torrent.seeds = value.optString("seeds", "—");
                    poster.torrent.leeches = value.optString("leeches", "—");
                    poster.torrent.uploaded = value.optString("uploaded", "");
                    poster.imageUrl = value.optString("image");
                    if (!poster.torrent.title.isEmpty() && !poster.torrent.href.isEmpty()) section.items.add(poster);
                }
                if (!section.items.isEmpty()) result.add(section);
            }
            int beforeDedup = countHomeCards(result);
            removeHomeDuplicates(result);
            if (countHomeCards(result) != beforeDedup) saveHomeModel(result);
            return result;
        } catch (Exception ignored) { return null; }
    }

    private void refreshHomeInBackground() {
        if (homeRefreshInProgress) return;
        homeRefreshInProgress = true;
        executeSafely(homeRefreshIo, () -> {
            try {
                java.util.Map<String, HomeSection> merged = new java.util.LinkedHashMap<>();
                for (HomeSection old : homeSectionsMemory) merged.put(old.path, old);
                List<java.util.concurrent.Future<HomeSection>> jobs = new ArrayList<>();
                for (int i = 0; i < HOME_PATHS.length; i++) {
                    final int index = i;
                    jobs.add(homeRefreshIo.submit(() -> {
                        String html = client.fetchPublic(HOME_PATHS[index]);
                        if (html == null || html.trim().isEmpty()) return null;
                        HomeSection section = new HomeSection(HOME_TITLES[index], HOME_PATHS[index]);
                        section.items.addAll(parseHomePosters(Jsoup.parse(html, client.getMirror() + "/")));
                        if (section.items.isEmpty()) return null;
                        diskCache.put("home|" + client.getMirror() + "|" + HOME_PATHS[index],
                                html.getBytes(StandardCharsets.UTF_8));
                        return section;
                    }));
                }
                boolean changed = false;
                for (java.util.concurrent.Future<HomeSection> job : jobs) {
                    try {
                        HomeSection section = job.get();
                        if (section != null) {
                            if (!merged.containsKey(section.path) || isHomeSectionChanged(section)) changed = true;
                            merged.put(section.path, section);
                        }
                    } catch (Exception ignored) { }
                }
                List<HomeSection> refreshed = new ArrayList<>(merged.values());
                removeHomeDuplicates(refreshed);
                saveHomeModel(refreshed);
                final boolean contentChanged = changed;
                runOnUiThread(() -> {
                    homeSectionsMemory = refreshed;
                    if (contentChanged && (currentPath == null || currentPath.isEmpty())) renderHome(refreshed);
                    homeRefreshInProgress = false;
                });
            } catch (Exception ignored) {
                runOnUiThread(() -> homeRefreshInProgress = false);
            }
        });
    }

    private boolean isHomeSectionChanged(HomeSection updated) {
        for (HomeSection old : homeSectionsMemory) {
            if (!old.path.equals(updated.path)) continue;
            if (old.items.size() != updated.items.size()) return true;
            for (int i = 0; i < old.items.size(); i++) {
                HomePoster a = old.items.get(i), b = updated.items.get(i);
                if (!a.torrent.href.equals(b.torrent.href)
                        || !a.torrent.title.equals(b.torrent.title)
                        || !a.imageUrl.equals(b.imageUrl)) return true;
            }
            return false;
        }
        return true;
    }

    private void loadInitialCatalogFromHttp(String[] homePaths, String[] homeTitles) {
        executeSafely(homeRefreshIo, () -> {
            List<java.util.concurrent.Future<HomeSection>> jobs = new ArrayList<>();
            for (int i = 0; i < homePaths.length; i++) {
                final int index = i;
                jobs.add(homeRefreshIo.submit(() -> {
                    String html = client.fetchPublic(homePaths[index]);
                    if (html == null || html.trim().isEmpty()) return null;
                    HomeSection section = new HomeSection(homeTitles[index], homePaths[index]);
                    section.items.addAll(parseHomePosters(Jsoup.parse(html, client.getMirror() + "/")));
                    if (section.items.isEmpty()) return null;
                    diskCache.put("home|" + client.getMirror() + "|" + homePaths[index],
                            html.getBytes(StandardCharsets.UTF_8));
                    return section;
                }));
            }
            List<HomeSection> sections = new ArrayList<>();
            for (java.util.concurrent.Future<HomeSection> job : jobs) {
                try { HomeSection section = job.get(); if (section != null) sections.add(section); }
                catch (Exception ignored) { }
            }
            removeHomeDuplicates(sections);
            if (!sections.isEmpty()) saveHomeModel(sections);
            int total = countHomeCards(sections);
            runOnUiThread(() -> {
                progress.setVisibility(View.GONE);
                if (!sections.isEmpty()) {
                    homeSectionsMemory = new ArrayList<>(sections);
                    homeCacheDisplayed = true;
                    setCatalogStatus("Постеров", total);
                    renderHome(sections);
                    status.setText("Показано лент: " + sections.size());
                } else if (!homeCacheDisplayed) {
                    status.setText("Пробуем резервную загрузку через WebView…");
                    if (activityBrowserSession.getWebView() == null) restoreBrowserSession("");
                    browserHandler.postDelayed(() -> loadHomeSectionsInBrowser(
                            homePaths, homeTitles, 0, new ArrayList<>(), 0), 250);
                }
            });
        });
    }

    private void loadHomeSectionsInBrowser(String[] paths, String[] titles, int index,
            List<HomeSection> sections, int retry) {
        // Home and Collections share the authenticated WebView, but yield after
        // the current feed whenever the user requests search/category navigation.
        // Each completed collection is persisted before yielding, so no progress is lost.
        if (index != 0) return;
        String group = paths == HOME_PATHS ? "Главная" : "Подборки";
        resetFeedDiagnostics(group, paths);
        if (paths == HOME_PATHS) startHomePerformanceMonitor();

        long fetchStarted = android.os.SystemClock.elapsedRealtime();
        long parseStarted = fetchStarted;
        // Resume from the complete cached snapshot, not an empty result list.
        // The sequential loader may skip cached paths, so they must already be
        // present in 'loaded' or a partial refresh would replace the cache with
        // only the newly fetched feeds.
        List<HomeSection> initialSections = paths == COLLECTION_PATHS
                ? mergeCollectionSections(collectionsSectionsMemory, readCollectionsModel())
                : new ArrayList<>();
        fetchAndParseHomeFeedsSequentially(paths, titles, 0, initialSections,
                fetchStarted, parseStarted, loaded -> {
                    if (pendingBrowserNavigation != null) {
                        if (!loaded.isEmpty()) {
                            List<HomeSection> partial = new ArrayList<>(loaded);
                            if (paths == COLLECTION_PATHS) {
                                executeSafely(io, () -> saveCollectionsModelIncremental(partial));
                                List<HomeSection> combined = mergeCollectionSections(
                                        collectionsSectionsMemory, partial);
                                finishHomeBrowserLoad(paths, combined);
                            } else {
                                executeSafely(io, () -> saveHomeModelIncremental(partial));
                                finishHomeBrowserLoad(paths, partial);
                            }
                        } else {
                            finishHomeBrowserLoad(paths, loaded);
                        }
                        return;
                    }
                    if (loaded.isEmpty() && retry == 0) {
                        appendFeedDiagnostic("NAVIGATION", "не получены карточки; error=" + safe(lastBrowserError));
                        status.setText("Повторное подключение к Kinozal…");
                        browserHandler.postDelayed(() -> loadHomeSectionsInBrowser(
                                paths, titles, 0, new ArrayList<>(), 1), 1200);
                        return;
                    }
                    removeHomeDuplicates(loaded);
                    for (HomeSection section : loaded) {
                        if (section == null || section.items == null) continue;
                        for (HomePoster poster : section.items) {
                            if (poster == null || poster.torrent == null) continue;
                            appendFeedDiagnostic("CARD", "section=" + safe(section.title)
                                    + ", title=" + safe(poster.torrent.title)
                                    + ", href=" + safe(poster.torrent.href));
                        }
                    }
                    appendFeedDiagnostic("PARSE_DONE", "mode=webview-js, секций=" + loaded.size()
                            + ", карточек=" + countHomeCards(loaded)
                            + ", processingMs=" + (android.os.SystemClock.elapsedRealtime() - parseStarted));
                    if (!loaded.isEmpty()) {
                        if (paths == HOME_PATHS) {
                            saveHomeModel(loaded);
                            for (HomeSection section : loaded) {
                                if (section != null) {
                                    HomeFeedScheduler.markHomeFeedRefreshed(
                                            getApplicationContext(), section.path);
                                }
                            }
                        } else if (paths == COLLECTION_PATHS) saveCollectionsModel(loaded);
                    }
                    finishHomeBrowserLoad(paths, loaded);
                });
    }

    private List<HomeSection> mergeCollectionSections(
            List<HomeSection> existing, List<HomeSection> updates) {
        java.util.LinkedHashMap<String, HomeSection> merged = new java.util.LinkedHashMap<>();
        if (existing != null) for (HomeSection section : existing) {
            if (section != null && section.items != null && !section.items.isEmpty()) {
                merged.put(section.path, section);
            }
        }
        if (updates != null) for (HomeSection section : updates) {
            if (section != null && section.items != null && !section.items.isEmpty()) {
                merged.put(section.path, section);
            }
        }
        return new ArrayList<>(merged.values());
    }

    private void finishHomeBrowserLoad(String[] paths, List<HomeSection> sections) {
        appendFeedDiagnostic("RENDER_START", "секций=" + sections.size() + ", карточек=" + countHomeCards(sections));
        // Preserve the existing screen completion behavior and keep Android TV
        // channel loading on its separate, unchanged pipeline.
        ensureFeedActions();
        renderHomeSectionsIncrementally(sections);
        int total = countHomeCards(sections);
        if (!sections.isEmpty() && paths == HOME_PATHS) {
            homeSectionsMemory = new ArrayList<>(sections);
            homeLoadedOnce = true;
            HomeFeedScheduler.scheduleInitial(getApplicationContext(), "home");
        } else if (!sections.isEmpty() && paths == COLLECTION_PATHS) {
            collectionsSectionsMemory = new ArrayList<>(sections);
            collectionsLoadedOnce = hasAllCollectionFeeds(sections);
            if (collectionsLoadedOnce) {
                HomeFeedScheduler.scheduleInitial(getApplicationContext(), "collections");
            } else {
                appendFeedDiagnostic("RESUME_PENDING", "cachedFeeds=" + sections.size()
                        + "/" + COLLECTION_PATHS.length + "; remaining feeds will resume on next idle collections visit");
            }
        }
        progress.setVisibility(View.GONE);
        browserFeedLoading = false;
        if (bulkFeedRefreshInProgress) {
            bulkFeedRefreshInProgress = false;
            appendFeedDiagnostic("BULK_REFRESH_FINISH",
                    "group=" + (paths == COLLECTION_PATHS ? "collections" : "home")
                    + ", feeds=" + sections.size() + "/" + paths.length
                    + ", cards=" + total);
            TextView bulkLabel = feedRefreshStatusViews.get(
                    paths == COLLECTION_PATHS ? "collections" : "home");
            ProgressBar bulkBar = feedRefreshProgressViews.get(
                    paths == COLLECTION_PATHS ? "collections" : "home");
            if (bulkLabel != null) bulkLabel.setText(
                    "Обновлено лент: " + sections.size() + " из " + paths.length);
            if (bulkBar != null) {
                bulkBar.setIndeterminate(false);
                bulkBar.setMax(paths.length);
                bulkBar.setProgress(Math.min(paths.length, sections.size()));
            }
        }
        if (paths == HOME_PATHS && pendingBrowserNavigation == null) {
            browserHandler.postDelayed(() -> {
                if (currentPath == null || currentPath.isEmpty()) loadTvChannelFeedsInBrowser();
            }, 350);
        } else {
            runPendingBrowserNavigation();
        }
        appendFeedDiagnostic("FINISH", "секций=" + sections.size() + ", карточек=" + total
                + ", totalMs=" + (android.os.SystemClock.elapsedRealtime() - feedDiagnosticStartedAtMs));
        if (total == 0) {
            status.setText("Нет соединения");
            addEmpty("Не удалось получить постеры Kinozal. Проверьте авторизацию и выбранное зеркало.");
        } else {
            setCatalogStatus("Постеров", total);
            status.setText("Показано лент: " + sections.size());
        }
    }

    private void mergeNewArrivalsHomePages(List<HomeSection> sections) {
        HomeSection combined = new HomeSection("Новые поступления", "");
        for (int i = sections.size() - 1; i >= 0; i--) {
            HomeSection section = sections.get(i);
            if ("".equals(section.path) || "?page=1".equals(section.path)) {
                combined.items.addAll(0, section.items);
                sections.remove(i);
            }
        }
        if (!combined.items.isEmpty()) sections.add(0, combined);
    }

    private static final String[] TV_CHANNEL_PATHS = HOME_PATHS;
    private static final String[] TV_CHANNEL_TITLES = HOME_TITLES;
    private boolean tvChannelsRefreshInProgress;

    private java.io.File tvChannelModelFile() {
        return new java.io.File(getFilesDir(), "kinozal_tv_channels_v1.json");
    }

    private void loadTvChannelFeedsInBrowser() {
        if (tvChannelsRefreshInProgress || activityBrowserSession.getWebView() == null || isFinishing()) return;
        tvChannelsRefreshInProgress = true;
        List<HomeSection> sections = new ArrayList<>();
        final String generalTopPath = "top.php?c=0&d=0&f=0&j=&k=0&s=0&t=0";
        for (HomeSection existing : homeSectionsMemory) {
            if (generalTopPath.equals(existing.path) && !existing.items.isEmpty()) {
                HomeSection general = new HomeSection("Общий топ Kinozal", generalTopPath);
                general.items.addAll(existing.items);
                sections.add(general);
                break;
            }
        }
        loadNextTvChannelFeed(0, sections);
    }

    private void loadNextTvChannelFeed(int index, List<HomeSection> sections) {
        if (pendingBrowserNavigation != null) {
            tvChannelsRefreshInProgress = false;
            appendFeedDiagnostic("TV_BACKGROUND_YIELD", "manual navigation requested; remaining TV feeds skipped");
            runPendingBrowserNavigation();
            return;
        }
        if (index >= TV_CHANNEL_PATHS.length) {
            // Keep each TV channel independent: the same release may legitimately
            // appear in more than one feed. parseHomePosters already removes duplicates
            // within an individual feed.
            executeSafely(io, () -> {
                try {
                    org.json.JSONArray feeds = new org.json.JSONArray();
                    for (HomeSection section : sections) {
                        org.json.JSONObject feed = new org.json.JSONObject();
                        feed.put("title", section.title);
                        feed.put("path", section.path);
                        org.json.JSONArray items = new org.json.JSONArray();
                        for (HomePoster poster : section.items) {
                            org.json.JSONObject item = new org.json.JSONObject();
                            item.put("title", poster.torrent.title);
                            item.put("href", poster.torrent.href);
                            item.put("size", poster.torrent.size);
                            item.put("seeds", poster.torrent.seeds);
                            item.put("leeches", poster.torrent.leeches);
                            item.put("uploaded", poster.torrent.uploaded);
                            item.put("image", poster.imageUrl);
                            items.put(item);
                        }
                        feed.put("items", items);
                        feeds.put(feed);
                    }
                    org.json.JSONObject rootJson = new org.json.JSONObject();
                    rootJson.put("version", 2);
                    rootJson.put("mirror", client.getMirror());
                    rootJson.put("savedAt", System.currentTimeMillis());
                    rootJson.put("feeds", feeds);
                    java.io.File target = tvChannelModelFile();
                    java.io.File temp = new java.io.File(target.getParentFile(), target.getName() + ".tmp");
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
                        out.write(rootJson.toString().getBytes(StandardCharsets.UTF_8));
                        out.getFD().sync();
                    }
                    if (target.exists() && !target.delete()) throw new java.io.IOException("Cannot replace TV channel cache");
                    if (!temp.renameTo(target)) throw new java.io.IOException("Cannot commit TV channel cache");
                    runOnUiThread(() -> {
                        tvChannelsRefreshInProgress = false;
                        TvHomeChannels.sync(this, target);
                        runPendingBrowserNavigation();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        tvChannelsRefreshInProgress = false;
                        runPendingBrowserNavigation();
                    });
                }
            });
            return;
        }
        final String path = TV_CHANNEL_PATHS[index];
        final String title = TV_CHANNEL_TITLES[index];
        fetchBrowserPage(path, null, html -> {
            if (html == null || html.trim().isEmpty()) {
                browserHandler.postDelayed(() -> loadNextTvChannelFeed(index + 1, sections), 180);
                return;
            }
            executeSafely(io, () -> {
                HomeSection section = new HomeSection(title, path);
                try {
                    section.items.addAll(parseHomePosters(Jsoup.parse(html, client.getMirror() + "/")));
                    // Apply the same title/id/link de-duplication used by the home rows,
                    // but scope it to this feed so separate TV collections stay independent.
                    List<HomeSection> oneFeed = new ArrayList<>();
                    oneFeed.add(section);
                    removeHomeDuplicates(oneFeed);
                } catch (Exception ignored) { }
                runOnUiThread(() -> {
                    if (!section.items.isEmpty()) sections.add(section);
                    browserHandler.postDelayed(() -> loadNextTvChannelFeed(index + 1, sections), 180);
                });
            });
        });
    }

    /**
     * Navigate feeds sequentially and extract their already-rendered DOM in WebView.
     * Jsoup is retained as a background fallback if JavaScript extraction fails.
     */
    private void fetchAndParseHomeFeedsSequentially(String[] paths, String[] titles, int index,
            List<HomeSection> loaded, long fetchStarted, long parseStarted,
            java.util.function.Consumer<List<HomeSection>> callback) {
        // Let the current WebView request finish, then yield before starting another background feed.
        if (pendingBrowserNavigation != null) {
            appendFeedDiagnostic("BACKGROUND_YIELD", "manual navigation requested; remaining home feeds skipped");
            callback.accept(loaded);
            return;
        }
        if (index >= paths.length) {
            appendFeedDiagnostic("FETCH_DONE", "parallelBatchSize=2, totalMs="
                    + (android.os.SystemClock.elapsedRealtime() - fetchStarted));
            callback.accept(loaded);
            return;
        }
        final String candidatePath = paths[index];
        if (paths == COLLECTION_PATHS && !bulkFeedRefreshInProgress
                && isCollectionFeedCached(candidatePath)) {
            appendFeedDiagnostic("RESUME_SKIP_CACHED", candidatePath);
            fetchAndParseHomeFeedsSequentially(paths, titles, index + 1, loaded,
                    fetchStarted, parseStarted, callback);
            return;
        }

        final int feedIndex = index;
        final String path = paths[index];
        final String title = titles[index];
        long requestStarted = android.os.SystemClock.elapsedRealtime();
        appendFeedDiagnostic(index == 0 ? "NAVIGATION_START" : "BATCH_NAVIGATION",
                path + " index=" + (index + 1) + "/" + paths.length);

        // One real WebView navigation establishes/refreshes the authenticated origin.
        // The next two same-origin feeds are fetched concurrently with credentials.
        fetchBrowserPage(path, null, html -> {
            long requestDuration = android.os.SystemClock.elapsedRealtime() - requestStarted;
            int htmlLength = html == null ? 0 : html.length();
            appendFeedDiagnostic("NAVIGATION_DONE", path + " durationMs=" + requestDuration
                    + ", htmlChars=" + htmlLength
                    + (htmlLength == 0 ? ", error=" + safe(lastBrowserError) : ""));
            if (htmlLength == 0) {
                fetchAndParseHomeFeedsSequentialFallback(paths, titles, feedIndex + 1, loaded,
                        fetchStarted, parseStarted, callback, "navigation failed");
                return;
            }

            WebView web = activityBrowserSession.getWebView();
            if (web == null) {
                parseHomeFeedFallback(html, title, path, feedIndex, loaded, paths, titles,
                        fetchStarted, parseStarted, callback, "WebView отсутствует");
                return;
            }

            final String currentHtml = html;
            // Collections refresh yields after each feed. This bounds how long an
            // explicit search waits behind background work on the shared WebView.
            final int batchEnd = Math.min(paths.length,
                    feedIndex + (paths == COLLECTION_PATHS ? 1 : 3));
            org.json.JSONArray batchPaths = new org.json.JSONArray();
            for (int i = feedIndex + 1; i < batchEnd; i++) {
                org.json.JSONObject entry = new org.json.JSONObject();
                try {
                    entry.put("path", paths[i]);
                    entry.put("title", titles[i]);
                    entry.put("index", i);
                    batchPaths.put(entry);
                } catch (Exception ignored) { }
            }

            String script = buildHomeParallelExtractScript(batchPaths.toString(), feedIndex,
                    org.json.JSONObject.quote(currentHtml));
            long batchStarted = android.os.SystemClock.elapsedRealtime();
            evaluateHomeParallelBatch(web, script, value -> {
                // evaluateJavascript callbacks run on the main thread. Decoding the
                // returned JSON, building feed models and DiskCache.put() (fsync +
                // LRU trim) must stay off the UI thread, especially on TV-box storage.
                executeSafely(io, () -> {
                    boolean batchOk = false;
                    String failure = "parallel batch incomplete";
                    try {
                        if (value == null || "null".equals(value) || "undefined".equals(value)) {
                            throw new IllegalStateException("parallel batch returned no result");
                        }
                        String json = new org.json.JSONArray("[" + value + "]").getString(0);
                        org.json.JSONArray results = new org.json.JSONArray(json);
                        batchOk = results.length() == batchEnd - feedIndex;
                        for (int i = 0; i < results.length(); i++) {
                            org.json.JSONObject result = results.optJSONObject(i);
                            if (result == null || !result.optBoolean("ok", false)) {
                                batchOk = false;
                                continue;
                            }
                            int resultIndex = result.optInt("index", -1);
                            if (resultIndex < feedIndex || resultIndex >= batchEnd) {
                                batchOk = false;
                                continue;
                            }
                            String resultPath = paths[resultIndex];
                            String resultHtml = result.optString("html", "");
                            if (isCloudflareChallengeHtml(resultHtml)) {
                                batchOk = false;
                                failure = "Cloudflare challenge";
                                appendFeedDiagnostic("CLOUDFLARE_BATCH_BLOCKED",
                                        resultPath + " response is a Cloudflare challenge; switching to real WebView navigation");
                                continue;
                            }
                            org.json.JSONArray extractedItems = result.optJSONArray("items");
                            appendHomeExtractorDiagnostics(extractedItems, resultPath);
                            HomeSection section = new HomeSection(titles[resultIndex], resultPath);
                            section.items.addAll(parseHomePostersFromJsonArray(extractedItems));
                            if (!section.items.isEmpty()) {
                                loaded.add(section);
                                diskCache.put("home|" + client.getMirror() + "|" + resultPath,
                                        resultHtml.getBytes(StandardCharsets.UTF_8));
                            }
                            appendFeedDiagnostic(resultIndex == feedIndex ? "PARSE_JS" : "PARSE_JS_PARALLEL",
                                    resultPath + " durationMs="
                                    + (android.os.SystemClock.elapsedRealtime() - batchStarted)
                                    + ", cards=" + section.items.size()
                                    + ", htmlChars=" + resultHtml.length());
                        }
                    } catch (Exception e) {
                        batchOk = false;
                        failure = "JS batch error: " + safe(e.getMessage());
                    }
                    if (paths == COLLECTION_PATHS && !loaded.isEmpty()) {
                        saveCollectionsModelIncremental(new ArrayList<>(loaded));
                    } else if (paths == HOME_PATHS && !loaded.isEmpty()) {
                        saveHomeModelIncremental(new ArrayList<>(loaded));
                    }
                    final boolean completed = batchOk;
                    final String fallbackReason = failure;
                    runOnUiThread(() -> {
                        if (completed) {
                            appendFeedDiagnostic("PARALLEL_BATCH", "feeds=" + (batchEnd - feedIndex - 1)
                                    + ", durationMs=" + (android.os.SystemClock.elapsedRealtime() - batchStarted));
                            fetchAndParseHomeFeedsSequentially(paths, titles, batchEnd, loaded,
                                    fetchStarted, parseStarted, callback);
                        } else {
                            appendFeedDiagnostic("PARALLEL_FALLBACK", path + " " + fallbackReason);
                            fetchAndParseHomeFeedsSequentialFallback(paths, titles, feedIndex + 1, loaded,
                                    fetchStarted, parseStarted, callback, fallbackReason);
                        }
                    });
                });
            });
        });
    }

    private String buildHomeParallelExtractScript(String pathsJson, int currentIndex, String currentHtmlJson) {
        return "(function(){"
                + "function extract(doc,base){try{"
                + "var links=doc.querySelectorAll('a[href*=\"details.php?id=\"]');"
                + "var out=[],seen=Object.create(null),stats={anchors:links.length,noRow:0,shortRow:0,noTitle:0,accepted:0};"
                + "function txt(e){return e?(e.innerText||e.textContent||'').replace(/\\\\s+/g,' ').trim():'';}"
                + "function imgSrc(img){if(!img)return '';var a=['data-src','data-original','data-lazy-src','data-original-src','src'];"
                + "for(var i=0;i<a.length;i++){var v=(img.getAttribute(a[i])||'').trim();"
                + "if(v&&v.indexOf('data:image/')!==0)return v;}"
                + "var ss=img.getAttribute('data-srcset')||img.getAttribute('srcset')||'';"
                + "return ss?ss.split(',')[0].trim().split(/\\\\s+/)[0]:'';}"
                + "for(var i=0;i<links.length;i++){var a=links[i],raw=a.getAttribute('href')||'';"
                + "if(raw.indexOf('details.php?id=')<0||/userdetails/i.test(raw))continue;"
                + "var href='';try{href=new URL(raw,base).href;}catch(e){continue;}if(seen[href])continue;"
                + "var row=a.closest('tr');if(!row)stats.noRow++;else if(row.querySelectorAll('td').length<6)stats.shortRow++;seen[href]=1;"
                + "var img=a.querySelector('img');if(!img&&row)img=row.querySelector('img');"
                + "if(!img&&a.parentElement)img=a.parentElement.querySelector('img');"
                + "var p=a;for(var d=0;d<4&&!img&&p;d++){p=p.parentElement;if(p)img=p.querySelector('img');}"
                + "var title=(a.getAttribute('title')||'').trim()||(img?(img.getAttribute('alt')||'').trim():'')||txt(a);"
                + "if(!title){stats.noTitle++;continue;}var image=imgSrc(img);try{if(image)image=new URL(image,base).href;}catch(e){}"
                + "var cells=row?row.querySelectorAll('td'):[];function cell(n){return cells.length>n?txt(cells[n]):'—';}"
                + "out.push({title:title,href:href,image:image,size:cell(3),seeds:cell(4),leeches:cell(5),uploaded:cell(6)});stats.accepted++;}out.push({_diag:stats});"
                + "return out;}catch(e){return [];}}"
                + "var requests=" + pathsJson + ";"
                + "var currentHtml=" + currentHtmlJson + ",currentIndex=" + currentIndex + ";"
                + "window.__kinozalParallelResult=null;"
                + "var tasks=requests.map(function(r){var url=new URL(r.path,location.href).href;"
                + "return fetch(url,{credentials:'include',cache:'no-store'}).then(function(resp){"
                + "return resp.arrayBuffer().then(function(buf){"
                + "var ct=resp.headers.get('content-type')||'',match=ct.match(/charset\\s*=\\s*['\\\"]?([^;\\s'\\\"]+)/i);"
                + "var probe=new TextDecoder('windows-1252').decode(buf.slice(0,4096));"
                + "var meta=probe.match(/<meta[^>]+charset\\s*=\\s*['\\\"]?([^\\s'\\\"/>;]+)/i)"
                + "||probe.match(/<meta[^>]+content=[^>]*charset=([^\\s'\\\";]+)/i);"
                + "var enc=match?match[1].toLowerCase():(meta?meta[1].toLowerCase():'utf-8'),html;"
                + "try{html=new TextDecoder(enc).decode(buf);}catch(decodeError){html=new TextDecoder('utf-8').decode(buf);}"
                + "if(!resp.ok||/cf-chl-|challenge-platform|checking your browser|attention required/i.test(html))"
                + "return {ok:false,index:r.index,error:'HTTP '+resp.status+' or Cloudflare challenge'};"
                + "var doc=new DOMParser().parseFromString(html,'text/html');"
                + "return {ok:true,index:r.index,html:html,items:extract(doc,url)};});})"
                + ".catch(function(e){return {ok:false,index:r.index,error:String(e)};});});"
                + "Promise.all(tasks).then(function(rows){rows.unshift({ok:true,index:currentIndex,html:currentHtml,"
                + "items:extract(document,document.baseURI)});window.__kinozalParallelResult=JSON.stringify(rows);})"
                + ".catch(function(e){window.__kinozalParallelResult=JSON.stringify([{ok:true,index:currentIndex,html:currentHtml,"
                + "items:extract(document,document.baseURI)},{ok:false,error:String(e)}]);});"
                + "return 'started';})()";
    }

    private void evaluateHomeParallelBatch(WebView web, String script,
            java.util.function.Consumer<String> callback) {
        final int[] attempts = {0};
        web.evaluateJavascript("window.__kinozalParallelResult=null;" + script, ignored -> {
            final Runnable[] poll = new Runnable[1];
            poll[0] = () -> {
                if (web != activityBrowserSession.getWebView() || isFinishing()) {
                    callback.accept(null);
                    return;
                }
                web.evaluateJavascript("window.__kinozalParallelResult", value -> {
                    if (value != null && !"null".equals(value) && value.length() > 2) {
                        callback.accept(value);
                    } else if (++attempts[0] >= 150) {
                        appendFeedDiagnostic("PARALLEL_TIMEOUT", "fetch batch exceeded 15 seconds");
                        callback.accept(null);
                    } else {
                        browserHandler.postDelayed(poll[0], 100);
                    }
                });
            };
            browserHandler.postDelayed(poll[0], 100);
        });
    }

    private void appendHomeExtractorDiagnostics(org.json.JSONArray array, String path) {
        if (array == null || array.length() == 0) return;
        org.json.JSONObject last = array.optJSONObject(array.length() - 1);
        org.json.JSONObject stats = last == null ? null : last.optJSONObject("_diag");
        if (stats == null) return;
        appendFeedDiagnostic("JS_EXTRACT_STATS", path + " anchors=" + stats.optInt("anchors")
                + ", noRow=" + stats.optInt("noRow") + ", shortRow=" + stats.optInt("shortRow")
                + ", noTitle=" + stats.optInt("noTitle") + ", accepted=" + stats.optInt("accepted"));
    }

    private List<HomePoster> parseHomePostersFromJsonArray(org.json.JSONArray array) {
        List<HomePoster> out = new ArrayList<>();
        if (array == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < array.length(); i++) {
            org.json.JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            String title = obj.optString("title", "").trim();
            String href = obj.optString("href", "").trim();
            if (title.isEmpty() || href.isEmpty() || !seen.add(href)) continue;
            HomePoster item = new HomePoster();
            item.torrent = new Torrent();
            item.torrent.title = title;
            item.torrent.href = href;
            item.torrent.size = obj.optString("size", "—");
            item.torrent.seeds = obj.optString("seeds", "—");
            item.torrent.leeches = obj.optString("leeches", "—");
            item.torrent.uploaded = obj.optString("uploaded", "—");
            String image = obj.optString("image", "").trim();
            if (!image.startsWith("http://") && !image.startsWith("https://")) image = "";
            item.imageUrl = image;
            item.torrent.poster = image;
            out.add(item);
        }
        return out;
    }

    private void fetchAndParseHomeFeedsSequentialFallback(String[] paths, String[] titles, int index,
            List<HomeSection> loaded, long fetchStarted, long parseStarted,
            java.util.function.Consumer<List<HomeSection>> callback, String reason) {
        appendFeedDiagnostic("SEQUENTIAL_FALLBACK", reason + ", fromIndex=" + index);
        fetchAndParseHomeFeedsSequentiallyLegacy(paths, titles, index, loaded,
                fetchStarted, parseStarted, callback);
    }

    private void fetchAndParseHomeFeedsSequentiallyLegacy(String[] paths, String[] titles, int index,
            List<HomeSection> loaded, long fetchStarted, long parseStarted,
            java.util.function.Consumer<List<HomeSection>> callback) {
        if (pendingBrowserNavigation != null) {
            appendFeedDiagnostic("BACKGROUND_YIELD", "manual navigation requested; legacy fallback stopped");
            callback.accept(loaded);
            return;
        }
        if (index >= paths.length) {
            appendFeedDiagnostic("FETCH_DONE", "sequentialFallback=true, totalMs="
                    + (android.os.SystemClock.elapsedRealtime() - fetchStarted));
            callback.accept(loaded);
            return;
        }
        final int feedIndex = index;
        final String path = paths[index];
        fetchBrowserPage(path, null, html -> {
            if (html == null || html.trim().isEmpty()) {
                fetchAndParseHomeFeedsSequentiallyLegacy(paths, titles, feedIndex + 1, loaded,
                        fetchStarted, parseStarted, callback);
                return;
            }
            WebView web = activityBrowserSession.getWebView();
            if (web == null) {
                parseHomeFeedFallback(html, titles[feedIndex], path, feedIndex, loaded, paths, titles,
                        fetchStarted, parseStarted, callback, "WebView отсутствует during fallback");
                return;
            }
            // Reuse the DOM extraction logic with the current live document.
            String currentScript = "(function(){try{var links=document.querySelectorAll('a[href*=\"details.php?id=\"]');var out=[],seen={};"
                    + "function t(e){return e?(e.innerText||e.textContent||'').replace(/\\\\s+/g,' ').trim():'';}"
                    + "function im(x){if(!x)return '';var z=['data-src','data-original','data-lazy-src','data-original-src','src'];"
                    + "for(var j=0;j<z.length;j++){var v=x.getAttribute(z[j])||'';if(v&&v.indexOf('data:image/')!==0)return v;}"
                    + "return '';}for(var i=0;i<links.length;i++){var a=links[i],h=a.getAttribute('href')||'';"
                    + "if(h.indexOf('details.php?id=')<0||/userdetails/i.test(h))continue;var u=a.href||h;if(seen[u])continue;"
                    + "var r=a.closest('tr');seen[u]=1;var x=a.querySelector('img');if(!x&&r)x=r.querySelector('img');"
                    + "if(!x&&a.parentElement)x=a.parentElement.querySelector('img');var p=a;"
                    + "for(var d=0;d<4&&!x&&p;d++){p=p.parentElement;if(p)x=p.querySelector('img');}"
                    + "var n=(a.getAttribute('title')||'').trim()||(x?(x.getAttribute('alt')||'').trim():'')||t(a);if(!n)continue;"
                    + "var q=im(x);try{if(q)q=new URL(q,document.baseURI).href;}catch(e){}var c=r?r.querySelectorAll('td'):[];"
                    + "function cell(k){return c.length>k?t(c[k]):'—';}out.push({title:n,href:u,image:q,size:cell(3),seeds:cell(4),leeches:cell(5),uploaded:cell(6)});}"
                    + "return JSON.stringify(out);}catch(e){return '[]';}})()";
            web.evaluateJavascript(currentScript, value -> {
                // WebView result callbacks execute on the UI thread. Parse the
                // JSON and persist its HTML on the I/O executor.
                executeSafely(io, () -> {
                    List<HomePoster> posters = parseHomePostersJson(value);
                    HomeSection section = new HomeSection(titles[feedIndex], path);
                    section.items.addAll(posters);
                    if (!section.items.isEmpty()) {
                        loaded.add(section);
                        diskCache.put("home|" + client.getMirror() + "|" + path,
                                html.getBytes(StandardCharsets.UTF_8));
                    }
                    runOnUiThread(() -> {
                        appendFeedDiagnostic("PARSE_JS_FALLBACK", path + " cards=" + posters.size());
                        fetchAndParseHomeFeedsSequentiallyLegacy(paths, titles, feedIndex + 1, loaded,
                                fetchStarted, parseStarted, callback);
                    });
                });
            });
        });
    }

    private List<HomePoster> parseHomePostersJson(String javascriptValue) {
        List<HomePoster> out = new ArrayList<>();
        try {
            String json = new org.json.JSONArray("[" + javascriptValue + "]").getString(0);
            org.json.JSONArray array = new org.json.JSONArray(json);
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String title = obj.optString("title", "").trim();
                String href = obj.optString("href", "").trim();
                if (title.isEmpty() || href.isEmpty() || !seen.add(href)) continue;
                HomePoster item = new HomePoster();
                item.torrent = new Torrent();
                item.torrent.title = title;
                item.torrent.href = href;
                item.torrent.size = obj.optString("size", "—");
                item.torrent.seeds = obj.optString("seeds", "—");
                item.torrent.leeches = obj.optString("leeches", "—");
                item.torrent.uploaded = obj.optString("uploaded", "—");
                String image = obj.optString("image", "").trim();
                if (!image.startsWith("http://") && !image.startsWith("https://")) image = "";
                item.imageUrl = image;
                item.torrent.poster = image;
                out.add(item);
            }
        } catch (Exception e) {
            Log.w("KinozalFeedDiag", "Home JS JSON parse failed", e);
        }
        return out;
    }

    private void parseHomeFeedFallback(String html, String title, String path, int feedIndex,
            List<HomeSection> loaded, String[] paths, String[] titles, long fetchStarted,
            long parseStarted, java.util.function.Consumer<List<HomeSection>> callback,
            String reason) {
        appendFeedDiagnostic("PARSE_JS_FALLBACK", path + " " + reason);
        executeSafely(io, () -> {
            long fallbackStarted = android.os.SystemClock.elapsedRealtime();
            HomeSection section = new HomeSection(title, path);
            try {
                section.items.addAll(parseHomePosters(Jsoup.parse(html, client.getMirror() + "/")));
            } catch (Exception e) {
                appendFeedDiagnostic("PARSE_ERROR", path + " " + safe(e.getMessage()));
            }
            long fallbackDuration = android.os.SystemClock.elapsedRealtime() - fallbackStarted;
            if (!section.items.isEmpty()) {
                diskCache.put("home|" + client.getMirror() + "|" + path,
                        html.getBytes(StandardCharsets.UTF_8));
            }
            runOnUiThread(() -> {
                if (!section.items.isEmpty()) loaded.add(section);
                appendFeedDiagnostic("PARSE_JS_FALLBACK_DONE", path + " durationMs="
                        + fallbackDuration + ", cards=" + section.items.size());
                fetchAndParseHomeFeedsSequentially(paths, titles, feedIndex + 1, loaded,
                        fetchStarted, parseStarted, callback);
            });
        });
    }

    /**
     * Load home feeds one by one through the authenticated WebView session.
     * Sequential navigations avoid stalled parallel fetch() requests on Kinozal.
     */
    private void fetchBrowserPages(String[] paths, java.util.function.Consumer<List<String>> callback) {
        long started = android.os.SystemClock.elapsedRealtime();
        List<String> result = new ArrayList<>();
        fetchBrowserPagesSequentially(paths, 0, result, started, callback);
    }

    private void fetchBrowserPagesSequentially(String[] paths, int index, List<String> result,
            long started, java.util.function.Consumer<List<String>> callback) {
        if (index >= paths.length) {
            appendFeedDiagnostic("FETCH_DONE", "sequentialRequests=" + result.size()
                    + ", totalMs=" + (android.os.SystemClock.elapsedRealtime() - started));
            callback.accept(result);
            return;
        }

        String path = paths[index];
        long requestStarted = android.os.SystemClock.elapsedRealtime();
        appendFeedDiagnostic(index == 0 ? "NAVIGATION_START" : "HTTP_START",
                path + " index=" + (index + 1) + "/" + paths.length);

        fetchBrowserPage(path, null, html -> {
            long duration = android.os.SystemClock.elapsedRealtime() - requestStarted;
            int length = html == null ? 0 : html.length();
            appendFeedDiagnostic(index == 0 ? "NAVIGATION_DONE" : "HTTP",
                    path + " durationMs=" + duration + ", htmlChars=" + length
                            + (length == 0 ? ", error=" + safe(lastBrowserError) : ""));

            if (length == 0) {
                // Keep already loaded sections; a single failed feed must not
                // discard successful responses from the same group.
                result.add("");
            } else {
                result.add(html);
            }
            fetchBrowserPagesSequentially(paths, index + 1, result, started, callback);
        });
    }

    private List<HomePoster> parseHomePosters(Document doc) {
        List<HomePoster> out = new ArrayList<>();
        java.util.Set<String> seenLinks = new java.util.HashSet<>();
        Elements anchors = doc.select("a[href*=details.php?id=]");
        for (Element a : anchors) {
            String linkPath = a.attr("href").toLowerCase(java.util.Locale.ROOT);
            if (linkPath.contains("userdetails") || !linkPath.contains("details.php?id=")) continue;
            String href = mirrorUrl(a.absUrl("href"), a.attr("href"));
            if (href.isEmpty() || !seenLinks.add(href)) continue;
            Element row = a.closest("tr");
            // Keep release links even when a mirror no longer uses the legacy six-cell table.
            // Row statistics are optional; poster/title extraction does not depend on them.

            // Resolve the table row once and reuse it for poster and statistics lookup.
            Element img = a.selectFirst("img");
            if (img == null && row != null) img = row.selectFirst("img");
            if (img == null && a.parent() != null) img = a.parent().selectFirst("img");
            if (img == null) {
                Element ancestor = a;
                for (int depth = 0; depth < 4 && ancestor != null && img == null; depth++) {
                    ancestor = ancestor.parent();
                    if (ancestor != null) img = ancestor.selectFirst("img");
                }
            }
            String title = a.attr("title").trim();
            if (title.isEmpty() && img != null) title = img.attr("alt").trim();
            if (title.isEmpty()) title = a.text().replaceAll("\\s+", " ").trim();
            if (title.isEmpty()) continue;
            String image = "";
            if (img != null) {
                String raw = firstImageSource(img);
                // Use the real lazy-load attribute, not a placeholder data: URL from src.
                image = mirrorUrl("", raw);
                if (image.isEmpty()) image = resolveImageUrl(raw);
            }
            HomePoster item = new HomePoster();
            item.torrent = new Torrent();
            item.torrent.title = title;
            item.torrent.href = href;
            if (row != null) {
                Elements cells = row.select("td");
                item.torrent.size = cells.size() > 3 ? cells.get(3).text().trim() : "—";
                item.torrent.seeds = cells.size() > 4 ? cells.get(4).text().trim() : "—";
                item.torrent.leeches = cells.size() > 5 ? cells.get(5).text().trim() : "—";
            } else {
                item.torrent.size = item.torrent.seeds = item.torrent.leeches = "—";
            }
            // Keep releases even when Kinozal has no poster or lazy loading has not
            // produced a usable URL. The supplied Kinozal logo is shown as fallback.
            if (image == null || !(image.startsWith("http://") || image.startsWith("https://"))) image = "";
            item.imageUrl = image;
            item.torrent.poster = image;
            out.add(item);
        }
        return out;
    }

    /**
     * Collapse duplicate releases independently inside each home section.
     * A title may legitimately appear in several different feeds, so no
     * de-duplication key is shared between sections.
     */
    private int countHomeCards(List<HomeSection> sections) {
        int count = 0;
        for (HomeSection section : sections) count += section.items.size();
        return count;
    }

    private void removeHomeDuplicates(List<HomeSection> sections) {
        java.util.regex.Pattern idPattern = java.util.regex.Pattern.compile(
                "[?&]id=(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE);
        for (HomeSection section : sections) {
            java.util.Set<String> ids = new java.util.HashSet<>();
            java.util.Set<String> titles = new java.util.HashSet<>();
            java.util.Set<String> links = new java.util.HashSet<>();
            java.util.Set<String> posterKeys = new java.util.HashSet<>();
            List<HomePoster> unique = new ArrayList<>();
            int duplicateIds = 0;
            int duplicateLinks = 0;
            int duplicateTitles = 0;
            int invalid = 0;

            for (HomePoster item : section.items) {
                if (item == null || item.torrent == null) {
                    invalid++;
                    continue;
                }

                String href = item.torrent.href == null ? "" : item.torrent.href.trim();
                java.util.regex.Matcher matcher = idPattern.matcher(href);
                String id = matcher.find() ? matcher.group(1) : "";
                String titleKey = normalizeHomeTitle(item.torrent.title);
                String posterKey = normalizeHomePosterImage(item.imageUrl);

                if (!id.isEmpty() && ids.contains(id)) {
                    duplicateIds++;
                    continue;
                }
                if (!href.isEmpty() && links.contains(href)) {
                    duplicateLinks++;
                    continue;
                }
                if (!titleKey.isEmpty() && titles.contains(titleKey)) {
                    duplicateTitles++;
                    continue;
                }
                if (!posterKey.isEmpty() && posterKeys.contains(posterKey)) {
                    duplicateTitles++;
                    continue;
                }

                if (!id.isEmpty()) ids.add(id);
                if (!href.isEmpty()) links.add(href);
                if (!titleKey.isEmpty()) titles.add(titleKey);
                if (!posterKey.isEmpty()) posterKeys.add(posterKey);
                unique.add(item);
                if (unique.size() >= 15) break;
            }

            int before = section.items.size();
            section.items.clear();
            section.items.addAll(unique);
            appendFeedDiagnostic("DEDUP", section.title
                    + " before=" + before + ", after=" + unique.size()
                    + ", duplicateIds=" + duplicateIds
                    + ", duplicateLinks=" + duplicateLinks
                    + ", duplicateTitles=" + duplicateTitles
                    + ", invalid=" + invalid
                    + ", limit=15");
        }
        sections.removeIf(section -> section.items.isEmpty());
    }

    private String normalizeHomePosterImage(String imageUrl) {
        if (imageUrl == null || imageUrl.trim().isEmpty()) return "";
        try {
            java.net.URI uri = java.net.URI.create(imageUrl.trim());
            String path = uri.getPath();
            if (path == null || path.isEmpty()) return "";
            return path.replaceAll("/+$", "").toLowerCase(java.util.Locale.ROOT);
        } catch (Exception ignored) {
            return imageUrl.trim().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private void setHomeProgress(int processed, int total, int displayed) {
        status.setText("Показано лент: " + displayed);
    }

    private void setCatalogStatus(String itemType, int count) {
        status.setText(currentTitle + " · Загружено: " + count + " " + itemType
                + "\nВерсия: " + getAppVersionName());
        updateSidebarCategoryInfo(count);
    }

    private void updateSidebarCategoryInfo(int count) {
        lastLoadedTorrentCount = count;
        if (sidebarCategoryInfo != null) {
            sidebarCategoryInfo.setText(currentTitle + " — загружено " + count + " раздач");
        }
    }

    private void updateSidebarConnectionInfo() {
        if (sidebarConnectionInfo != null) {
            sidebarConnectionInfo.setText("Подключение к Kinozal: " + lastKinozalConnectionStatus);
        }
    }

    private void logoutFromSidebar() {
        if (client == null || activityBrowserSession.getWebView() == null) {
            showMessage("Браузер Kinozal ещё не готов.");
            return;
        }
        if (pendingKinozalLogout) return;
        AuthDiagnostics.log(this, "KINOZAL_LOGOUT_START", "source=sidebar");
        activityBrowserSession.getWebView().evaluateJavascript("(function(){var a=document.querySelector(\"a[href*=\\'logout.php?hash4u=\\']\");return a?a.href:'';})()", value -> {
            String logoutUrl = "";
            try { logoutUrl = new org.json.JSONTokener(value == null ? "\"\\\"" : value).nextValue().toString(); }
            catch (Exception ignored) { }
            try {
                Uri target = Uri.parse(logoutUrl);
                Uri origin = Uri.parse(client.getMirror());
                boolean valid = "https".equalsIgnoreCase(target.getScheme())
                        && target.getHost() != null && target.getHost().equalsIgnoreCase(origin.getHost())
                        && target.getPath() != null
                        && target.getPath().toLowerCase(java.util.Locale.ROOT).endsWith("/logout.php")
                        && target.getQueryParameter("hash4u") != null;
                if (!valid) {
                    showMessage("Не найдена ссылка выхода Kinozal. Откройте «Авторизация» и повторите.");
                    AuthDiagnostics.log(this, "KINOZAL_LOGOUT_FAILED", "source=sidebar, reason=logout_link_missing");
                    return;
                }
                pendingKinozalLogout = true;
                pendingKinozalLogoutHost = target.getHost();
                if (sidebarLogoutButton != null) sidebarLogoutButton.setEnabled(false);
                activityBrowserSession.getWebView().loadUrl(logoutUrl);
            } catch (Exception e) {
                showMessage("Не удалось выполнить выход из Kinozal.");
                AuthDiagnostics.log(this, "KINOZAL_LOGOUT_FAILED", "source=sidebar, reason=invalid_url");
            }
        });
    }

    private void finishSidebarLogout(WebView view) {
        view.evaluateJavascript("(function(){return !!document.querySelector('a[href*=\\\"logout.php?hash4u=\\\"]');})()", result -> {
            if (!pendingKinozalLogout) return;
            if ("true".equals(result)) {
                pendingKinozalLogout = false;
                if (sidebarLogoutButton != null) sidebarLogoutButton.setEnabled(true);
                showMessage("Kinozal не подтвердил выход из аккаунта.");
                AuthDiagnostics.log(this, "KINOZAL_LOGOUT_FAILED", "source=sidebar, reason=server_still_authenticated");
                return;
            }
            pendingKinozalLogout = false;
            String browserCookies = browserSessions.cookies().getCookie(client.getMirror() + "/");
            try {
                client.clearAccountSessionPreserveCloudflareClearance(browserCookies);
                updateSidebarLoginStatus(false);
                AuthDiagnostics.log(this, "KINOZAL_LOGOUT_LOCAL_CLEANUP", "source=sidebar, confirmed=true");
                showMessage("Выход из аккаунта Kinozal выполнен. Логин и пароль удалены.");
            } catch (Exception e) {
                if (sidebarLogoutButton != null) sidebarLogoutButton.setEnabled(true);
                AuthDiagnostics.log(this, "KINOZAL_LOGOUT_FAILED", "source=sidebar, reason=local_cleanup");
                showMessage("Сайт выполнил выход, но локальную сессию очистить не удалось.");
            }
        });
    }

    private void updateSidebarLoginStatus(boolean loggedIn) {
        if (sidebarLoginInfo == null) return;
        sidebarLoginInfo.setText(loggedIn ? "Kinozal: вход выполнен" : "Kinozal: вход не выполнен");
        sidebarLoginInfo.setTextColor(loggedIn ? Color.rgb(115, 205, 135) : Color.rgb(235, 105, 90));
        sidebarLoginInfo.setCompoundDrawablePadding(dp(6));
        sidebarLoginInfo.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0);
        if (sidebarLogoutButton != null) sidebarLogoutButton.setVisibility(loggedIn ? View.VISIBLE : View.GONE);
    }

    private void updateSidebarLoginUnknown() {
        if (sidebarLoginInfo == null) return;
        sidebarLoginInfo.setText("Kinozal: проверяем вход…");
        sidebarLoginInfo.setTextColor(Color.rgb(255, 196, 86));
        if (sidebarLogoutButton != null) sidebarLogoutButton.setVisibility(View.GONE);
    }

    private String getAppVersionName() {
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName == null ? "неизвестна" : info.versionName;
        } catch (Exception ignored) {
            return "неизвестна";
        }
    }

    private int homeTorrentScore(HomePoster item) {
        return parseInt(item.torrent.seeds) * 1000000 + parseInt(item.torrent.leeches);    }

    private String normalizeHomeTitle(String title) {
        if (title == null) return "";
        String value = title.toLowerCase(java.util.Locale.ROOT).trim();
        // The same movie often appears as "Русское название / Original title /
        // year / release". Use the leading title as the primary identity so
        // alternate encodes don't fill a feed with copies of one film.
        int slash = value.indexOf(" / ");
        if (slash > 0) value = value.substring(0, slash);
        value = value.replaceAll("\\b(2160p|1080p|720p|480p|4k|uhd|hdr10?|web[- .]?dl|webrip|blu[- .]?ray|bdrip|brrip|dvdrip|hdtv|h265|h264|x265|x264|hevc|avc|aac|dts|ac3|proper|repack|remux|extended|directors cut|theatrical|dubbed|subbed)\\b", " ");
        return value.replaceAll("[^\\p{L}\\p{N}]+", " ")
                .replaceAll("\\s+", " ").trim();
    }

    private String firstImageSource(Element img) {
        String[] attributes = {"data-src", "data-original", "data-lazy-src", "data-original-src", "src"};
        for (String attribute : attributes) {
            String value = img.attr(attribute).trim();
            if (!value.isEmpty() && !value.startsWith("data:image/")) return value;
        }
        String srcset = img.attr("data-srcset");
        if (srcset.isEmpty()) srcset = img.attr("srcset");
        if (!srcset.isEmpty()) return srcset.split(",")[0].trim().split("\\s+")[0];
        return "";
    }

    private String resolveImageUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        try {
            java.net.URI uri = java.net.URI.create(raw.trim());
            return uri.isAbsolute() ? uri.toString()
                    : java.net.URI.create(client.getMirror() + "/").resolve(uri).toString();
        } catch (Exception ignored) { return raw.trim(); }
    }

    /**
     * Some Kinozal home layouts keep the poster separate from the title link.
     * Resolve it from the torrent page og:image, also used by the details view.
     */
    private void loadHomePosterFromDetails(HomePoster item, ImageView target) {
        executeSafely(io, () -> {
            try {
                String html = client.fetch(item.torrent.href);
                Document doc = Jsoup.parse(html, item.torrent.href);
                Element image = doc.selectFirst("meta[property=og:image]");
                String imageUrl = "";
                if (image != null) {
                    String raw = image.attr("content").trim();
                    if (!raw.isEmpty()) imageUrl = doc.baseUri().isEmpty()
                            ? resolveImageUrl(raw) : java.net.URI.create(doc.baseUri()).resolve(raw).toString();
                }
                if (imageUrl.isEmpty()) {
                    Element poster = doc.selectFirst("img[src*=/poster/], img[data-src*=/poster/]");
                    if (poster != null) {
                        String raw = firstImageSource(poster);
                        imageUrl = poster.absUrl("src");
                        if (imageUrl.isEmpty()) imageUrl = resolveImageUrl(raw);
                    }
                }
                if (imageUrl.isEmpty()) return;
                byte[] bytes = client.fetchBytes(imageUrl, "image/*", item.torrent.href);
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bitmap != null) runOnUiThread(() -> {
                    if (target.getParent() != null) target.setImageBitmap(bitmap);
                });
            } catch (Exception ignored) { }
        });
    }

    private Bitmap decodeImageForView(byte[] bytes, ImageView target) {
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int targetWidth = target == null ? 0 : target.getWidth();
        int targetHeight = target == null ? 0 : target.getHeight();
        if (targetWidth <= 0 && target != null && target.getLayoutParams() != null)
            targetWidth = target.getLayoutParams().width;
        if (targetHeight <= 0 && target != null && target.getLayoutParams() != null)
            targetHeight = target.getLayoutParams().height;
        if (targetWidth <= 0) targetWidth = dp(240);
        if (targetHeight <= 0) targetHeight = dp(360);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / (options.inSampleSize * 2) >= targetWidth
                && bounds.outHeight / (options.inSampleSize * 2) >= targetHeight)
            options.inSampleSize *= 2;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        options.inDither = true;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private Bitmap getCachedImageBitmap(String imageUrl) {
        return decodedImageCache == null ? null : decodedImageCache.get(imageUrl);
    }

    private void cacheImageBitmap(String imageUrl, Bitmap bitmap) {
        if (decodedImageCache != null && imageUrl != null && bitmap != null && !bitmap.isRecycled())
            decodedImageCache.put(imageUrl, bitmap);
    }

    private void loadImageIntoView(String imageUrl, ImageView target) {
        loadImageIntoView(imageUrl, target, client.getMirror() + "/");
    }

    private void loadImageIntoView(String imageUrl, ImageView target, String referer) {
        if (imageUrl == null || imageUrl.isEmpty() || target == null) return;
        Bitmap memoryBitmap = getCachedImageBitmap(imageUrl);
        if (memoryBitmap != null) {
            target.setImageBitmap(memoryBitmap);
            return;
        }
        executeSafely(imageIo, () -> {
            Bitmap ready = getCachedImageBitmap(imageUrl);
            if (ready != null) {
                runOnUiThread(() -> { if (target.getParent() != null) target.setImageBitmap(ready); });
                return;
            }
            byte[] cachedImage = diskCache.get("image|" + imageUrl, 0L);
            if (cachedImage != null && cachedImage.length > 0) {
                Bitmap cachedBitmap = decodeImageForView(cachedImage, target);
                if (cachedBitmap != null) {
                    cacheImageBitmap(imageUrl, cachedBitmap);
                    runOnUiThread(() -> { if (target.getParent() != null) target.setImageBitmap(cachedBitmap); });
                    return;
                }
            }
            // Poster traffic must not share the authenticated WebView's main-thread
        // JavaScript queue with catalogue navigation. Fetch and decode on imageIo.
        loadImageWithHttp(imageUrl, target, referer);
        });
    }

    private void loadImageWithHttp(String imageUrl, ImageView target) {
        loadImageWithHttp(imageUrl, target, client.getMirror() + "/");
    }

    private void loadImageWithHttp(String imageUrl, ImageView target, String referer) {
        if (imageUrl == null || imageUrl.isEmpty() || target == null) return;
        executeSafely(imageIo, () -> {
            try {
                byte[] bytes = diskCache.get("image|" + imageUrl, 0L);
                if (bytes == null || bytes.length == 0) {
                    bytes = client.fetchBytes(imageUrl, "image/*", referer);
                    if (bytes == null || bytes.length == 0) return;
                    diskCache.put("image|" + imageUrl, bytes);
                }
                Bitmap bitmap = decodeImageForView(bytes, target);
                cacheImageBitmap(imageUrl, bitmap);
                if (bitmap != null) runOnUiThread(() -> {
                    if (target.getParent() != null) target.setImageBitmap(bitmap);
                });
            } catch (Exception ignored) { }
        });
    }

    private String mirrorUrl(String absolute, String raw) {
        String value = absolute == null || absolute.isEmpty() ? raw : absolute;
        if (value == null || value.trim().isEmpty()) return "";
        try {
            java.net.URI uri = java.net.URI.create(value.trim());
            java.net.URI base = java.net.URI.create(client.getMirror());
            if (!uri.isAbsolute()) return base.resolve(uri).toString();

            // Only translate URLs that point to one of Kinozal's known site mirrors.
            // Poster/CDN hosts are separate from the selected mirror and must stay intact.
            String host = uri.getHost();
            if (host != null) {
                for (String knownMirror : MIRRORS) {
                    String mirrorHost = java.net.URI.create(knownMirror).getHost();
                    if (mirrorHost != null && host.equalsIgnoreCase(mirrorHost)) {
                        return new java.net.URI(base.getScheme(), null, base.getHost(), base.getPort(),
                                uri.getPath(), uri.getQuery(), uri.getFragment()).toString();
                    }
                }
            }
            return uri.toString();
        } catch (Exception ignored) { return value; }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.regex.Pattern>
            HOME_BADGE_PATTERNS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.regex.Pattern HOME_MUSIC_HINT =
            java.util.regex.Pattern.compile("\\b(FLAC|MP3|WAV|ALAC|APE|AAC|DSD)\\b");
    private static final java.util.regex.Pattern HOME_GAME_HINT =
            java.util.regex.Pattern.compile("\\b(PC|PS[345]|XBOX|NINTENDO|SWITCH|REPACK|PORTABLE)\\b");
    private static final java.util.regex.Pattern HOME_GAME_VERSION =
            java.util.regex.Pattern.compile("(?i)\\b(?:v(?:ersion)?\\s*)?([0-9]+\\.[0-9]+(?:\\.[0-9]+){0,2})\\b");

    private static java.util.regex.Pattern homeBadgePattern(String alternatives) {
        return HOME_BADGE_PATTERNS.computeIfAbsent(alternatives, key ->
                java.util.regex.Pattern.compile("(?i)(?<![A-Z0-9])(?:" + key + ")(?![A-Z0-9])"));
    }

    private List<String> extractHomeBadges(String title, String sectionTitle) {
        List<String> badges = new ArrayList<>();
        if (title == null) return badges;
        String value = title.toUpperCase(java.util.Locale.ROOT);
        String section = sectionTitle == null ? "" : sectionTitle.toLowerCase(java.util.Locale.ROOT);
        boolean music = section.contains("музык") || section.contains("music")
                || HOME_MUSIC_HINT.matcher(value).find();
        boolean game = section.contains("игр") || section.contains("game")
                || HOME_GAME_HINT.matcher(value).find();

        if (music) {
            addBadge(badges, value, "FLAC|ALAC|APE|WAV|DSD|MP3|AAC|OGG|OPUS");
            addBadge(badges, value, "24\\s*BIT|24BIT|16\\s*BIT|16BIT");
            addBadge(badges, value, "192\\s*KHZ|96\\s*KHZ|48\\s*KHZ|44[,.]1\\s*KHZ");
            addBadge(badges, value, "LOSSLESS|HI-RES|HIRES");
        } else if (game) {
            addBadge(badges, value, "PC|WINDOWS|STEAM|GOG|PS5|PS4|PS3|XBOX|SWITCH");
            addBadge(badges, value, "REPACK|PORTABLE|ISO|RIP");
            java.util.regex.Matcher version = HOME_GAME_VERSION.matcher(title);
            if (version.find()) badges.add("v" + version.group(1));
            addBadge(badges, value, "RUS|РУССКИЙ|MULTI[0-9]*|ENG|АНГЛ");
        } else {
            addBadge(badges, value, "4320P|2160P|4K|1080P|720P|576P|480P");
            addBadge(badges, value, "BLU[- .]?RAY REMUX|BDREMUX|REMUX|BLU[- .]?RAY|BDRIP|BRRIP|WEB[- .]?DL[- .]?RIP|WEB[- .]?DL|WEBRIP|HDRIP|HDTV|DVDRIP|CAM|TS");
            addBadge(badges, value, "HEVC|H\\.?265|X265|AV1|AVC|H\\.?264|X264");
            addBadge(badges, value, "DOLBY VISION|DV|HDR10\\+?|HDR");
            addBadge(badges, value, "3D");
        }
        if (badges.size() > 3) return new ArrayList<>(badges.subList(0, 3));
        return badges;
    }

    private void addBadge(List<String> badges, String title, String alternatives) {
        if (badges.size() >= 3) return;
        java.util.regex.Matcher matcher = homeBadgePattern(alternatives).matcher(title);
        if (matcher.find()) {
            String badge = matcher.group().replaceAll("\\s+", " ").replaceAll("[- ]+", " ").trim();
            if ("WEB DL RIP".equals(badge)) badge = "WEB-DLRip";
            if (!badges.contains(badge)) badges.add(badge);
        }
    }

    private void ensureFeedActions() {
        if (list.getChildCount() > 0 && "feed-actions".equals(list.getChildAt(0).getTag())) return;
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setTag("feed-actions");

        String screenKey = "collections".equals(activeFeedScreen) ? "collections" : "home";
        LinearLayout feedRefreshPanel = new LinearLayout(this);
        feedRefreshPanel.setOrientation(LinearLayout.VERTICAL);
        feedRefreshPanel.setPadding(dp(2), dp(3), dp(2), dp(8));
        feedRefreshPanel.setVisibility(View.GONE);
        TextView feedRefreshStatus = text("", 12, TEAL, false);
        feedRefreshStatus.setSingleLine(false);
        feedRefreshPanel.addView(feedRefreshStatus, new LinearLayout.LayoutParams(-1, -2));
        ProgressBar feedRefreshProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        feedRefreshProgress.setMax(100);
        feedRefreshProgress.setProgress(0);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-1, dp(4));
        progressParams.topMargin = dp(5);
        feedRefreshPanel.addView(feedRefreshProgress, progressParams);
        feedRefreshPanels.put(screenKey, feedRefreshPanel);
        feedRefreshStatusViews.put(screenKey, feedRefreshStatus);
        feedRefreshProgressViews.put(screenKey, feedRefreshProgress);
        actions.addView(feedRefreshPanel, new LinearLayout.LayoutParams(-1, -2));

        // Keep the bulk action independent of the first feed row: cache may
        // currently contain only a later feed (for example Pixar), or be empty.
        LinearLayout bulkActions = new LinearLayout(this);
        bulkActions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshAll = button("Обновить всё");
        refreshAll.setTextSize(fontSize(12));
        refreshAll.setContentDescription("collections".equals(screenKey)
                ? "Обновить все подборки" : "Обновить все ленты главной");
        refreshAll.setOnClickListener(v -> refreshAllFeedsInBrowser(screenKey));
        bulkActions.addView(refreshAll, new LinearLayout.LayoutParams(-2, dp(36)));
        actions.addView(bulkActions, new LinearLayout.LayoutParams(-1, dp(42)));

        list.addView(actions, 0, new LinearLayout.LayoutParams(-1, -2));
    }

    private String[] feedPaths(String group) {
        return "collections".equals(group) ? COLLECTION_PATHS : HOME_PATHS;
    }

    private String[] feedTitles(String group) {
        return "collections".equals(group) ? COLLECTION_TITLES : HOME_TITLES;
    }

    /** Refresh through the already-cleared WebView session so Cloudflare JavaScript runs. */
    private void refreshFeedInBrowser(String group, int index, String path, String title,
            boolean bulk, int total) {
        appendFeedDiagnostic("REFRESH_REQUEST", "mode=" + (bulk ? "bulk-item" : "single")
                + ", group=" + group + ", path=" + path + ", title=" + title
                + ", modelSections=" + ("collections".equals(group)
                    ? collectionsSectionsMemory.size() : homeSectionsMemory.size()));
        if (activityBrowserSession.getWebView() == null) {
            status.setText("Браузерная сессия ещё не готова. Открой Kinozal и повтори обновление.");
            return;
        }
        if (browserFeedLoading || pendingBrowserCallback != null) {
            status.setText("Сейчас выполняется другой запрос к Kinozal. Повтори обновление чуть позже.");
            return;
        }
        Intent running = new Intent();
        running.putExtra("feed_group", group);
        running.putExtra("feed_path", path);
        running.putExtra("feed_title", title);
        running.putExtra("feed_index", index);
        running.putExtra("feed_total", total);
        running.putExtra("feed_bulk", bulk);
        running.putExtra("refresh_state", "running");
        handleFeedRefreshState(running);

        fetchBrowserPage(path, null, html -> {
            if (html == null || html.trim().isEmpty()) {
                Intent failed = new Intent();
                failed.putExtra("feed_group", group);
                failed.putExtra("feed_path", path);
                failed.putExtra("feed_title", title);
                failed.putExtra("feed_index", index);
                failed.putExtra("feed_total", total);
                failed.putExtra("feed_bulk", bulk);
                failed.putExtra("refresh_state", "failure");
                failed.putExtra("refresh_error", lastBrowserError == null
                        ? "WebView не получил ответ Kinozal" : lastBrowserError);
                handleFeedRefreshState(failed);
                return;
            }
            executeSafely(io, () -> {
                HomeSection refreshed = new HomeSection(title, path);
                String cloudflareText = Jsoup.parse(html).text().toLowerCase(java.util.Locale.ROOT);
                String failure = null;
                if (cloudflareText.contains("just a moment")
                        || cloudflareText.contains("enable javascript and cookies")
                        || cloudflareText.contains("checking your browser")
                        || cloudflareText.contains("attention required")) {
                    failure = "Cloudflare ещё не завершил проверку. Открой сайт в браузере и повтори попытку.";
                } else {
                    try {
                        refreshed.items.addAll(parseHomePosters(Jsoup.parse(html, client.getMirror() + "/")));
                        // Keep single-feed refresh consistent with initial and bulk loading:
                        // collapse alternate encodes of the same movie before saving/rendering.
                        List<HomeSection> singleFeed = new ArrayList<>();
                        singleFeed.add(refreshed);
                        removeHomeDuplicates(singleFeed);
                    } catch (Exception e) {
                        failure = "Не удалось разобрать ленту: " + e.getMessage();
                    }
                    if (failure == null && refreshed.items.isEmpty()) {
                        failure = "В ответе нет раздач; прежний кэш сохранён.";
                    }
                }
                final String error = failure;
                runOnUiThread(() -> {
                    if (error != null) {
                        Intent failed = new Intent();
                        failed.putExtra("feed_group", group);
                        failed.putExtra("feed_path", path);
                        failed.putExtra("feed_title", title);
                        failed.putExtra("feed_index", index);
                        failed.putExtra("feed_total", total);
                        failed.putExtra("feed_bulk", bulk);
                        failed.putExtra("refresh_state", "failure");
                        failed.putExtra("refresh_error", error);
                        handleFeedRefreshState(failed);
                        return;
                    }
                    List<HomeSection> model = "collections".equals(group)
                            ? new ArrayList<>(collectionsSectionsMemory)
                            : new ArrayList<>(homeSectionsMemory);
                    int oldCardCount = 0;
                    for (HomeSection old : model) {
                        if (path.equals(old.path)) { oldCardCount = old.items.size(); break; }
                    }
                    appendFeedDiagnostic("REFRESH_MODEL_BEFORE",
                            "mode=" + (bulk ? "bulk-item" : "single") + ", path=" + path
                            + ", oldCards=" + oldCardCount + ", incomingCards=" + refreshed.items.size()
                            + ", modelSections=" + model.size());
                    int existing = -1;
                    for (int i = 0; i < model.size(); i++) {
                        if (path.equals(model.get(i).path)) { existing = i; break; }
                    }
                    if (existing >= 0) model.set(existing, refreshed);
                    else model.add(refreshed);
                    appendFeedDiagnostic("REFRESH_MODEL_AFTER",
                            "path=" + path + ", action=" + (existing >= 0 ? "replace" : "append")
                            + ", replacedIndex=" + existing + ", newCards=" + refreshed.items.size()
                            + ", modelSections=" + model.size());
                    if ("collections".equals(group)) {
                        collectionsSectionsMemory = model;
                        saveCollectionsModel(model);
                        HomeFeedScheduler.markManuallyRefreshed(
                                getApplicationContext(), group, index);
                    } else {
                        homeSectionsMemory = model;
                        saveHomeModel(model);
                    }
                    if (group.equals(activeFeedScreen)) {
                        renderHomeSection(refreshed, homeRenderGeneration, true);
                    }
                    Intent success = new Intent();
                    success.putExtra("feed_group", group);
                    success.putExtra("feed_path", path);
                    success.putExtra("feed_title", title);
                    success.putExtra("feed_index", index);
                    success.putExtra("feed_total", total);
                    success.putExtra("feed_bulk", bulk);
                    success.putExtra("refresh_state", "success");
                    handleFeedRefreshState(success);
                });
            });
        });
    }

    private boolean bulkFeedRefreshInProgress = false;
    private final Map<String, java.util.Set<String>> bulkRefreshFinishedPaths = new HashMap<>();

    /**
     * Refresh the first page in the authenticated WebView, then fetch every
     * remaining feed concurrently from that same origin/session. The shared
     * WebView is navigated only once; no five-minute per-feed queue.
     */
    /**
     * Manual bulk refresh is delegated to independent WorkManager workers.
     * It must never navigate the Activity WebView or hold the interactive
     * catalogue lane: search, categories, cards and playback stay responsive.
     */
    private void refreshAllFeedsInBrowser(String group) {
        if (bulkFeedRefreshInProgress) {
            status.setText("Обновление всех лент уже выполняется.");
            if (swipeRefreshInProgress && group.equals(activeFeedScreen))
                finishSwipeRefreshIndicator("Обновление уже выполняется");
            return;
        }
        String[] paths = feedPaths(group);
        bulkFeedRefreshInProgress = true;
        bulkRefreshFinishedPaths.put(group, new java.util.HashSet<>());
        showFeedRefreshQueued(group, "Все ленты", paths.length, true);
        TextView label = feedRefreshStatusViews.get(group);
        ProgressBar bar = feedRefreshProgressViews.get(group);
        if (label != null) label.setText("Обновление в фоне: 0 из " + paths.length);
        if (bar != null) {
            bar.setIndeterminate(false);
            bar.setMax(paths.length);
            bar.setProgress(0);
        }
        appendFeedDiagnostic("BULK_REFRESH_START",
                "group=" + group + ", feeds=" + paths.length
                + ", mode=independent-workmanager-workers, activityWebView=untouched");
        try {
            HomeFeedScheduler.refreshAll(getApplicationContext(), group);
            status.setText("Обновление запущено в фоне. Каталог доступен.");
        } catch (Exception e) {
            bulkFeedRefreshInProgress = false;
            bulkRefreshFinishedPaths.remove(group);
            status.setText("Не удалось запустить обновление: " + safe(e.getMessage()));
            if (swipeRefreshInProgress && group.equals(activeFeedScreen))
                finishSwipeRefreshIndicator("Ошибка запуска обновления");
        }
    }

    private void finishBulkFeedRefresh(String group, String[] paths, String[] titles,
            List<HomeSection> refreshed, String failure) {
        bulkFeedRefreshInProgress = false;
        if (isFinishing()) return;
        if (refreshed == null || refreshed.isEmpty()) {
            for (int i = 0; i < paths.length; i++) {
                Intent failed = new Intent();
                failed.putExtra("feed_group", group);
                failed.putExtra("feed_path", paths[i]);
                failed.putExtra("feed_title", titles[i]);
                failed.putExtra("feed_index", i);
                failed.putExtra("feed_total", paths.length);
                failed.putExtra("feed_bulk", true);
                failed.putExtra("refresh_state", "failure");
                failed.putExtra("refresh_error", failure == null ? "Нет данных от Kinozal" : failure);
                handleFeedRefreshState(failed);
            }
            return;
        }

        List<HomeSection> model = "collections".equals(group)
                ? new ArrayList<>(collectionsSectionsMemory)
                : new ArrayList<>(homeSectionsMemory);
        appendFeedDiagnostic("BULK_MODEL_BEFORE",
                "group=" + group + ", modelSections=" + model.size()
                + ", successfulFeeds=" + refreshed.size() + "/" + paths.length);
        int successCount = 0;
        for (HomeSection section : refreshed) {
            int existing = -1;
            for (int i = 0; i < model.size(); i++) {
                if (section.path.equals(model.get(i).path)) { existing = i; break; }
            }
            int oldCards = existing >= 0 ? model.get(existing).items.size() : 0;
            if (existing >= 0) model.set(existing, section);
            else model.add(section);
            appendFeedDiagnostic("BULK_MODEL_ITEM",
                    "path=" + section.path + ", action=" + (existing >= 0 ? "replace" : "append")
                    + ", oldCards=" + oldCards + ", incomingCards=" + section.items.size());
            successCount++;
        }
        appendFeedDiagnostic("BULK_MODEL_AFTER",
                "group=" + group + ", modelSections=" + model.size()
                + ", successfulFeeds=" + successCount);
        if ("collections".equals(group)) {
            collectionsSectionsMemory = model;
            saveCollectionsModel(model);
            for (HomeSection section : refreshed) {
                int refreshedIndex = getFeedIndex(group, section.path);
                if (refreshedIndex >= 0) {
                    HomeFeedScheduler.markManuallyRefreshed(
                            getApplicationContext(), group, refreshedIndex);
                }
            }
        } else {
            homeSectionsMemory = model;
            saveHomeModel(model);
        }

        for (int i = 0; i < paths.length; i++) {
            HomeSection updated = null;
            for (HomeSection section : refreshed) if (paths[i].equals(section.path)) { updated = section; break; }
            Intent result = new Intent();
            result.putExtra("feed_group", group);
            result.putExtra("feed_path", paths[i]);
            result.putExtra("feed_title", titles[i]);
            result.putExtra("feed_index", i);
            result.putExtra("feed_total", paths.length);
            result.putExtra("feed_bulk", true);
            result.putExtra("refresh_state", updated == null ? "failure" : "success");
            if (updated == null) result.putExtra("refresh_error", "Эта лента не вернула раздачи; прежний кэш сохранён.");
            handleFeedRefreshState(result);
            if (updated != null && group.equals(activeFeedScreen)) {
                renderHomeSection(updated, homeRenderGeneration, true);
            }
        }

        TextView label = feedRefreshStatusViews.get(group);
        ProgressBar bar = feedRefreshProgressViews.get(group);
        if (label != null) {
            label.setText(successCount == paths.length
                    ? "Все " + paths.length + " лент обновлены одновременно"
                    : "Обновлено " + successCount + " из " + paths.length + " лент");
        }
        if (bar != null) {
            bar.setIndeterminate(false);
            bar.setMax(paths.length);
            bar.setProgress(successCount);
        }
        status.setText("Обновлено лент: " + successCount + " из " + paths.length);

        // Hide the completed bulk-refresh message automatically, but only if
        // it has not been replaced by a newer refresh status in the meantime.
        if (label != null) {
            final String completedMessage = label.getText().toString();
            browserHandler.postDelayed(() -> {
                TextView currentLabel = feedRefreshStatusViews.get(group);
                LinearLayout currentPanel = feedRefreshPanels.get(group);
                if (!bulkFeedRefreshInProgress && currentLabel != null
                        && currentPanel != null
                        && completedMessage.contentEquals(currentLabel.getText())) {
                    currentPanel.setVisibility(View.GONE);
                }
            }, 3500L);
        }
    }

    private String feedButtonKey(String group, String path) { return group + "|" + path; }

    private void showFeedRefreshQueued(String group, String title, int total, boolean bulk) {
        LinearLayout panel = feedRefreshPanels.get(group);
        TextView label = feedRefreshStatusViews.get(group);
        ProgressBar bar = feedRefreshProgressViews.get(group);
        if (panel == null || label == null || bar == null) return;
        panel.setVisibility(View.VISIBLE);
        label.setText(bulk
                ? "В очереди " + total + " лент. Ожидаем запуск первой…"
                : "Лента «" + title + "» поставлена в очередь…");
        bar.setIndeterminate(true);
    }

    private void stopFeedRefreshAnimation(String key) {
        ObjectAnimator animator = feedRefreshAnimations.remove(key);
        if (animator != null) {
            animator.cancel();
            Button target = feedRefreshButtons.get(key);
            if (target != null) target.setRotation(0f);
        }
    }

    private void startFeedRefreshAnimation(String key) {
        Button target = feedRefreshButtons.get(key);
        if (target == null || feedRefreshAnimations.containsKey(key)) return;
        ObjectAnimator animator = ObjectAnimator.ofFloat(target, View.ROTATION, 0f, 360f);
        animator.setDuration(900L);
        animator.setRepeatCount(ObjectAnimator.INFINITE);
        animator.setInterpolator(new android.view.animation.LinearInterpolator());
        feedRefreshAnimations.put(key, animator);
        animator.start();
    }

    private void handleFeedRefreshState(Intent intent) {
        String group = intent.getStringExtra("feed_group");
        String path = intent.getStringExtra("feed_path");
        String title = intent.getStringExtra("feed_title");
        String state = intent.getStringExtra("refresh_state");
        if (group == null || path == null || state == null) return;
        String key = feedButtonKey(group, path);
        boolean visibleGroup = group.equals(activeFeedScreen);
        int index = intent.getIntExtra("feed_index", 0);
        int total = Math.max(1, intent.getIntExtra("feed_total", 1));
        boolean bulk = intent.getBooleanExtra("feed_bulk", false);
        LinearLayout panel = feedRefreshPanels.get(group);
        TextView label = feedRefreshStatusViews.get(group);
        ProgressBar bar = feedRefreshProgressViews.get(group);
        if (bulk && ("success".equals(state) || "failure".equals(state))) {
            java.util.Set<String> finished = bulkRefreshFinishedPaths.get(group);
            if (finished == null) {
                finished = new java.util.HashSet<>();
                bulkRefreshFinishedPaths.put(group, finished);
            }
            finished.add(path);
            if (finished.size() >= total) {
                bulkFeedRefreshInProgress = false;
                if (label != null) {
                    label.setVisibility(View.VISIBLE);
                    label.setText("Обновление завершено: " + finished.size()
                            + " из " + total + " лент");
                }
            } else if (label != null && visibleGroup) {
                label.setVisibility(View.VISIBLE);
                label.setText("Обновление в фоне: " + finished.size()
                        + " из " + total + " лент");
            }
        }
        if (swipeRefreshInProgress && group.equals(activeFeedScreen)
                && ("success".equals(state) || "failure".equals(state))) {
            boolean allDone = !bulk;
            if (bulk) {
                java.util.Set<String> done = bulkRefreshFinishedPaths.get(group);
                allDone = done != null && done.size() >= total;
            }
            if (allDone) finishSwipeRefreshIndicator("failure".equals(state)
                    ? "Ошибка обновления" : "Обновлено");
        }
        if ("running".equals(state)) {
            if (visibleGroup && panel != null && label != null && bar != null) {
                panel.setVisibility(View.VISIBLE);
                label.setVisibility(View.VISIBLE);
                label.setText(bulk
                        ? "Обновление лент: " + (index + 1) + " из " + total + " — " + title
                        : "Обновляется лента: " + title);
                bar.setIndeterminate(false);
                bar.setMax(total);
                bar.setProgress(Math.min(total, index + 1));
            }
            if (visibleGroup) startFeedRefreshAnimation(key);
        } else if ("success".equals(state)) {
            stopFeedRefreshAnimation(key);
            if (visibleGroup && panel != null && label != null && bar != null) {
                panel.setVisibility(View.VISIBLE);
                bar.setIndeterminate(false);
                bar.setMax(total);
                bar.setProgress(Math.min(total, index + 1));
                if (bulk && index + 1 >= total) {
                    label.setText("Все " + total + " лент обновлены");
                } else if (bulk) {
                    // Keep the thin progress indicator, but hide the verbose
                    // queued-subscriptions status line from the feed screen.
                    label.setVisibility(View.GONE);
                } else {
                    label.setText("Лента обновлена: " + title);
                    final String completedMessage = label.getText().toString();
                    browserHandler.postDelayed(() -> {
                        TextView currentLabel = feedRefreshStatusViews.get(group);
                        LinearLayout currentPanel = feedRefreshPanels.get(group);
                        if (!bulkFeedRefreshInProgress && currentLabel != null
                                && currentPanel != null
                                && completedMessage.contentEquals(currentLabel.getText())) {
                            currentPanel.setVisibility(View.GONE);
                        }
                    }, 3500L);
                }
            }
        } else if ("failure".equals(state)) {
            stopFeedRefreshAnimation(key);
            if (visibleGroup && panel != null && label != null && bar != null) {
                panel.setVisibility(View.VISIBLE);
                bar.setIndeterminate(false);
                bar.setProgress(0);
                label.setText("Ошибка обновления «" + title + "»: "
                        + intent.getStringExtra("refresh_error"));
            }
        }
    }

    private int homePreparationGeneration = 0;

    private void renderHome(List<HomeSection> sections) {
        if (list == null || isFinishing()) return;
        final int preparation = ++homePreparationGeneration;
        final List<HomeSection> snapshot = new ArrayList<>(sections);
        // Regex matching and badge classification are pure data work. Do it on
        // the I/O executor so the first few cards do not stall DPAD handling.
        executeSafely(io, () -> {
            for (HomeSection section : snapshot) {
                if (section == null || section.items == null) continue;
                for (HomePoster poster : section.items) {
                    if (poster == null || poster.torrent == null) continue;
                    poster.preparedBadges = extractHomeBadges(
                            poster.torrent.title, section.title);
                }
            }
            runOnUiThread(() -> {
                if (preparation != homePreparationGeneration || isFinishing() || list == null) return;
                list.removeAllViews();
                ensureFeedActions();
                if (snapshot.isEmpty()) {
                    addEmpty("Подборки пока не загружены.");
                    return;
                }
                renderHomeSectionsIncrementally(snapshot);
            });
        });
    }

    /**
     * Build poster rows across separate UI frames instead of creating every
     * card in one long main-thread pass. This is especially important on
     * low-memory Android TV boxes.
     */
    private final java.util.ArrayDeque<Runnable> homeCardBuildQueue = new java.util.ArrayDeque<>();
    private boolean homeCardBuildScheduled = false;
    private boolean homeRowsEnqueued = false;

    private void renderHomeSectionsIncrementally(List<HomeSection> sections) {
        final int generation = ++homeRenderGeneration;
        homeCardBuildQueue.clear();
        homeCardBuildScheduled = false;
        homeRowsEnqueued = false;
        // A newly rendered feed must start at the top; stale scroll position can
        // otherwise let the first row draw over the fixed page heading/search area.
        ScrollView feedScroll = "collections".equals(activeFeedScreen)
                ? collectionsScrollView : homeScrollView;
        if (feedScroll != null) feedScroll.post(() -> {
            if (generation == homeRenderGeneration) feedScroll.scrollTo(0, 0);
        });
        final List<HomeSection> snapshot = new ArrayList<>(sections);
        final int[] index = {0};
        Runnable[] next = new Runnable[1];
        next[0] = () -> {
            if (generation != homeRenderGeneration || isFinishing()) return;
            if (index[0] >= snapshot.size()) {
                homeRowsEnqueued = true;
                scheduleVisibleHomePosterLoad();
                scheduleNextHomeCardBuild(generation);
                return;
            }
            HomeSection section = snapshot.get(index[0]++);
            renderHomeSection(section, generation);
            browserHandler.postDelayed(next[0], 24);
        };
        browserHandler.post(next[0]);
    }

    private void scheduleNextHomeCardBuild(int generation) {
        if (generation != homeRenderGeneration || isFinishing() || homeCardBuildScheduled) return;
        homeCardBuildScheduled = true;
        browserHandler.post(() -> {
            homeCardBuildScheduled = false;
            if (generation != homeRenderGeneration || isFinishing()) return;
            Runnable task = homeCardBuildQueue.pollFirst();
            if (task == null) {
                if (homeRowsEnqueued) {
                    scheduleVisibleHomePosterLoad();
                    stopHomePerformanceMonitor();
                } else {
                    browserHandler.postDelayed(() -> scheduleNextHomeCardBuild(generation), 24);
                }
                return;
            }
            task.run();
            // Yield several display frames between card constructions. The
            // handler runs on the UI thread; an 8 ms cadence starves DPAD and
            // click handling on slower Android TV hardware while rows are built.
            if (!homeCardBuildQueue.isEmpty()) {
                browserHandler.postDelayed(() -> scheduleNextHomeCardBuild(generation), 48L);
            } else {
                browserHandler.postDelayed(() -> scheduleNextHomeCardBuild(generation), 48L);
            }
        });
    }

    /** Append a feed shell immediately, then construct poster cards over separate UI frames. */
    private void renderHomeSection(HomeSection section) {
        renderHomeSection(section, homeRenderGeneration, false);
    }

    private void renderHomeSection(HomeSection section, int generation) {
        renderHomeSection(section, generation, false);
    }

    /** Build a refreshed row independently of the shared initial-screen card queue. */
    private void renderHomeSection(HomeSection section, int generation, boolean immediate) {
        if (section == null || section.items.isEmpty()) return;

        int oldRowCards = 0;
        String expectedTitleTag = "home-title:" + section.path;
        for (int i = 0; i + 1 < list.getChildCount(); i++) {
            if (expectedTitleTag.equals(list.getChildAt(i).getTag())
                    && list.getChildAt(i + 1) instanceof android.widget.HorizontalScrollView) {
                View oldRow = list.getChildAt(i + 1);
                if (oldRow instanceof android.widget.HorizontalScrollView) {
                    View oldStrip = ((android.widget.HorizontalScrollView) oldRow).getChildAt(0);
                    if (oldStrip instanceof ViewGroup) oldRowCards = ((ViewGroup) oldStrip).getChildCount();
                }
                break;
            }
        }
        appendFeedDiagnostic("FEED_UI_APPLY_START",
                "path=" + section.path + ", title=" + section.title
                + ", mode=" + (immediate ? "refresh-immediate" : "initial-incremental")
                + ", oldRenderedCards=" + oldRowCards + ", incomingCards=" + section.items.size()
                + ", listChildrenBefore=" + list.getChildCount());

        LinearLayout sectionHeader = new LinearLayout(this);
        sectionHeader.setGravity(Gravity.CENTER_VERTICAL);
        sectionHeader.setTag("home-title:" + section.path);
        final String feedGroup = getFeedIndex("collections", section.path) >= 0
                ? "collections" : "home";
        Button refreshFeed = button("⟳");
        // Icon-only refresh control: no button plate, only the glyph changes color on focus.
        refreshFeed.setTextSize(fontSize(20));
        refreshFeed.setTextColor(Color.rgb(192, 198, 202)); // Серебристый
        refreshFeed.setMinWidth(0);
        refreshFeed.setMinimumWidth(0);
        refreshFeed.setMinHeight(0);
        refreshFeed.setMinimumHeight(0);
        refreshFeed.setGravity(Gravity.CENTER);
        refreshFeed.setIncludeFontPadding(false);
        refreshFeed.setPadding(0, 0, 0, 0);
        refreshFeed.setBackgroundColor(Color.TRANSPARENT);
        refreshFeed.setTranslationY(-dp(4));
        refreshFeed.setOnFocusChangeListener((v, focused) -> {
            refreshFeed.setTextColor(focused ? GOLD : Color.rgb(192, 198, 202));
            refreshFeed.setBackgroundColor(Color.TRANSPARENT);
        });
        refreshFeed.setContentDescription("Обновить ленту " + section.title);
        refreshFeed.setOnClickListener(v -> {
            int feedIndex = getFeedIndex(feedGroup, section.path);
            if (feedIndex < 0) {
                status.setText("Не найдена лента для обновления: " + section.title);
                return;
            }
            refreshFeedInBrowser(feedGroup, feedIndex, section.path, section.title, false, 1);
        });
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(dp(38), dp(38));
        refreshParams.rightMargin = dp(10);
        sectionHeader.addView(refreshFeed, refreshParams);
        String refreshButtonKey = feedButtonKey(feedGroup, section.path);
        stopFeedRefreshAnimation(refreshButtonKey);
        feedRefreshButtons.put(refreshButtonKey, refreshFeed);
        TextView sectionTitle = text(section.title, 20, GOLD, true);
        sectionHeader.addView(sectionTitle, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, dp(38));
        titleParams.topMargin = dp(10);

        android.widget.HorizontalScrollView horizontal = new android.widget.HorizontalScrollView(this);
        horizontal.setHorizontalScrollBarEnabled(false);
        horizontal.setFillViewport(false);
        horizontal.setSmoothScrollingEnabled(true);
        horizontal.setClipChildren(false);
        horizontal.setClipToPadding(false);
        horizontal.setTag("home-row:" + section.path);
        horizontal.setOnScrollChangeListener((View v, int x, int y, int oldX, int oldY) -> scheduleVisibleHomePosterLoad());
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setClipChildren(false);
        strip.setClipToPadding(false);        // Leave enough headroom for the focus zoom and upward translation.
        strip.setPadding(dp(4), dp(20), dp(12), dp(20));
        horizontal.addView(strip);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, dp(302));

        // Replace only this feed's existing views, preserving other rows and DPAD focus.
        String titleTag = "home-title:" + section.path;
        boolean replaced = false;
        for (int i = 0; i + 1 < list.getChildCount(); i++) {
            if (titleTag.equals(list.getChildAt(i).getTag())) {
                list.removeViewAt(i + 1);
                list.removeViewAt(i);
                list.addView(sectionHeader, i, titleParams);
                list.addView(horizontal, i + 1, rowParams);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            list.addView(sectionHeader, titleParams);
            list.addView(horizontal, rowParams);
        }
        final boolean rowWasReplaced = replaced;
        horizontal.post(() -> {
            // Do not inherit a non-zero horizontal offset on the first display.
            if (!rowWasReplaced) horizontal.scrollTo(0, 0);
            scheduleVisibleHomePosterLoad();
        });
        if (immediate) {
            // Replace and build only this feed. Other rows and their pending work remain intact.
            for (HomePoster item : section.items) {
                strip.addView(createHomePosterCard(item, section));
            }
            appendFeedDiagnostic("FEED_UI_APPLY_DONE",
                    "path=" + section.path + ", action=" + (replaced ? "replace-row" : "append-row")
                    + ", oldRenderedCards=" + oldRowCards + ", renderedCards=" + strip.getChildCount()
                    + ", incomingCards=" + section.items.size()
                    + ", listChildrenAfter=" + list.getChildCount());
            horizontal.post(this::scheduleVisibleHomePosterLoad);
        } else {
            final long[] startedAt = {0L};
            final int[] cardIndex = {0};
            final int cardCount = section.items.size();
            for (HomePoster item : section.items) {
                homeCardBuildQueue.addLast(() -> {
                    if (generation != homeRenderGeneration || isFinishing()) return;
                    long cardStartedAt = android.os.SystemClock.elapsedRealtime();
                    if (startedAt[0] == 0L) startedAt[0] = cardStartedAt;
                    strip.addView(createHomePosterCard(item, section));
                    long cardDuration = android.os.SystemClock.elapsedRealtime() - cardStartedAt;
                    if (cardDuration >= 32L) {
                        Log.w("KinozalPerf", "home card build=" + cardDuration
                                + "ms, title=" + section.title);
                    }
                    cardIndex[0]++;
                    if (cardIndex[0] == cardCount) {
                        appendFeedDiagnostic("FEED_UI_APPLY_DONE",
                                "path=" + section.path + ", action=" + (rowWasReplaced ? "replace-row" : "append-row")
                                + ", mode=initial-incremental, renderedCards=" + strip.getChildCount()
                                + ", incomingCards=" + cardCount);
                        long duration = android.os.SystemClock.elapsedRealtime() - startedAt[0];
                        Log.i("KinozalPerf", "home row complete=" + duration
                                + "ms, title=" + section.title + ", cards=" + cardCount);
                        scheduleVisibleHomePosterLoad();
                    }
                });
            }
            scheduleNextHomeCardBuild(generation);
        }
    }

    private int getFeedIndex(String group, String path) {
        String[] paths = "collections".equals(group) ? COLLECTION_PATHS : HOME_PATHS;
        for (int i = 0; i < paths.length; i++) if (paths[i].equals(path)) return i;
        return -1;
    }

    private View createHomePosterCard(HomePoster item, HomeSection section) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(5), dp(5), dp(5), dp(5));
        card.setBackground(shape(PANEL, 0));
        card.setFocusable(true);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPivotX(dp(69));
        card.setPivotY(dp(125));
        card.setOnFocusChangeListener((v, focused) -> {
            v.animate().cancel();
            v.setBackground(shape(focused ? Color.rgb(57, 68, 70) : PANEL, focused ? GOLD : 0));
            // A restrained zoom makes the active poster obvious without covering its neighbours.
            v.animate()
                    .scaleX(focused ? 1.09f : 1f)
                    .scaleY(focused ? 1.09f : 1f)
                    .translationY(focused ? -dp(3) : 0f)
                    .setDuration(focused ? 170L : 130L)
                    .start();
            v.setElevation(focused ? dp(10) : dp(1));
            if (focused) {
                loadHomePosterForCard(card);
                android.view.ViewParent parent = card.getParent();
                if (parent instanceof View) {
                    View row = (View) parent;
                    View horizontalParent = row.getParent() instanceof View
                            ? (View) row.getParent() : null;
                    if (horizontalParent instanceof android.widget.HorizontalScrollView) {
                        android.widget.HorizontalScrollView scroller =
                                (android.widget.HorizontalScrollView) horizontalParent;
                        scroller.post(() -> {
                            if (!card.hasFocus()) return;
                            int cardCenter = card.getLeft() + card.getWidth() / 2;
                            int targetX = Math.max(0, cardCenter - scroller.getWidth() / 2);
                            if (Math.abs(scroller.getScrollX() - targetX) > dp(3)) {
                                scroller.smoothScrollTo(targetX, 0);
                            }
                        });
                    }
                }
            }
        });

        FrameLayout posterFrame = new FrameLayout(this);
        posterFrame.setBackground(shape(Color.rgb(40, 45, 49), 0));
        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackground(shape(Color.rgb(40, 45, 49), 0));
        poster.setImageResource(R.drawable.kinozal_poster_placeholder);        posterFrame.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        card.addView(posterFrame, new LinearLayout.LayoutParams(dp(126), dp(178)));

        List<String> badges = item.preparedBadges != null
                ? item.preparedBadges : extractHomeBadges(item.torrent.title, section.title);
        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);
        badgeRow.setPadding(0, dp(2), 0, dp(2));
        for (String badge : badges) {
            TextView chip = text(badge, 10, GOLD, true);
            chip.setSingleLine(true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(8), dp(2), dp(8), dp(2));
            android.graphics.drawable.GradientDrawable chipBackground =
                    new android.graphics.drawable.GradientDrawable();
            chipBackground.setColor(Color.rgb(39, 57, 61));
            chipBackground.setCornerRadius(dp(4));
            chipBackground.setStroke(dp(1), TEAL);
            chip.setBackground(chipBackground);
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(-2, dp(20));
            chipParams.rightMargin = dp(3);
            badgeRow.addView(chip, chipParams);
        }
        badgeRow.setTranslationY(dp(3));
        card.addView(badgeRow, new LinearLayout.LayoutParams(dp(126), dp(25)));

        TextView name = text(item.torrent.title, 12, Color.WHITE, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(2), dp(6), dp(2), dp(2));
        card.addView(name, new LinearLayout.LayoutParams(dp(126), dp(42)));

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(dp(138), -2);
        cardParams.rightMargin = dp(8);
        card.setTag("home-card");
        if (!item.imageUrl.isEmpty()) {
            poster.setTag(new HomeImageRequest(item.imageUrl, client.getMirror() + "/" + section.path));
        }
        card.setOnClickListener(v -> showTorrent(item.torrent));
        card.setLayoutParams(cardParams);
        return card;
    }

    private void scheduleVisibleHomePosterLoad() {
        if (list == null) return;
        list.post(() -> {
            if (list == null) return;
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                if (child instanceof android.widget.HorizontalScrollView) {
                    loadVisibleHomePosters((android.widget.HorizontalScrollView) child);
                }
            }
        });
    }

    private void loadVisibleHomePosters(android.widget.HorizontalScrollView row) {
        if (row == null || row.getVisibility() != View.VISIBLE) return;
        Rect visible = new Rect();
        for (int i = 0; i < row.getChildCount(); i++) {
            View strip = row.getChildAt(i);
            if (!(strip instanceof ViewGroup)) continue;
            ViewGroup cards = (ViewGroup) strip;
            for (int j = 0; j < cards.getChildCount(); j++) {
                View card = cards.getChildAt(j);
                if (!card.getLocalVisibleRect(visible)) continue;
                loadHomePosterForCard(card);
            }
        }
    }

    private void loadHomePosterForCard(View card) {
        if (!(card instanceof ViewGroup) || ((ViewGroup) card).getChildCount() == 0) return;
        View first = ((ViewGroup) card).getChildAt(0);
        ImageView poster;
        if (first instanceof ImageView) poster = (ImageView) first;
        else if (first instanceof ViewGroup && ((ViewGroup) first).getChildCount() > 0
                && ((ViewGroup) first).getChildAt(0) instanceof ImageView) {
            poster = (ImageView) ((ViewGroup) first).getChildAt(0);
        } else return;
        Object tag = poster.getTag();
        if (!(tag instanceof HomeImageRequest)) return;
        HomeImageRequest request = (HomeImageRequest) tag;
        if (request.started) return;
        request.started = true;
        loadImageIntoView(request.url, poster, request.referer);
    }

    /** Subtle content entrance used after a catalogue or home section is rendered. */
    private void animateContentTransition(View target) {
        if (target == null) return;
        target.animate().cancel();
        target.setAlpha(0f);
        target.setTranslationY(dp(7));
        target.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(190)
                .start();
    }

    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }

    private GradientDrawable shape(int color, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(9));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(fontSize(size));
        t.setTextColor(color); if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(GOLD);
        b.setTextSize(fontSize(14));
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setIncludeFontPadding(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setStateListAnimator(null);
        b.setBackground(shape(PANEL, 0));
        // Keep the focus outline inside the button bounds. Scaling caused the
        // highlight to overlap neighbouring rows and made the sidebar look oversized.
        b.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(shape(focus ? Color.rgb(65, 72, 73) : PANEL,
                    focus ? GOLD : 0));
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setElevation(0f);
        });
        return b;
    }

    private void buildShell() {
        root = new LinearLayout(this); root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG); root.setPadding(dp(12), dp(12), dp(12), dp(12));
        sidebar = new LinearLayout(this); sidebar.setOrientation(LinearLayout.VERTICAL);
        sidebar.setPadding(dp(8), dp(8), dp(8), dp(8)); sidebar.setBackground(shape(PANEL, 0));
        root.addView(sidebar, new LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout main = new LinearLayout(this); main.setOrientation(LinearLayout.VERTICAL);
        // Keep feed drawing inside the content pane: focused cards may grow
        // within their row, but must never cover the sidebar or fixed header.
        main.setClipChildren(true);
        main.setClipToPadding(true);
        root.setClipChildren(true);
        root.setClipToPadding(true);
        main.setPadding(dp(16), dp(8), dp(8), dp(8));
        root.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        LinearLayout brand = new LinearLayout(this);
        brand.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        brand.setPadding(dp(10), 0, dp(4), 0);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.kinozal_sidebar_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setAdjustViewBounds(true);
        brand.addView(logo, new LinearLayout.LayoutParams(dp(158), dp(58)));
        sidebar.addView(brand, new LinearLayout.LayoutParams(-1, dp(58)));
        ScrollView menuScroll = new ScrollView(this);
        menuScroll.setFillViewport(false);        menuScroll.setVerticalScrollBarEnabled(false);
        menuScroll.setScrollbarFadingEnabled(true);
        menuScroll.setPadding(0, dp(5), 0, 0);
        menuItems = new LinearLayout(this);
        menuItems.setOrientation(LinearLayout.VERTICAL);
        menuScroll.addView(menuItems, new ScrollView.LayoutParams(-1, -2));
        sidebar.addView(menuScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        addMenu("⌂", "Главная", () -> loadInitialCatalog());
        addMenu("▤", "Подборки", () -> loadCollections());
        addMenu("✦", "Афиша", () -> openAfisha(), true);
        addMenu("⇩", "Все раздачи", () -> load("browse.php", "Все раздачи"));

        Button categoriesButton = button("▦   Категории  ▾");
        categoriesButton.setText(menuIconText("▦   Категории  ▾"));
        categoriesButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        categoriesButton.setTextSize(fontSize(14));
        categoriesButton.setPadding(dp(14), 0, dp(8), 0);
        LinearLayout.LayoutParams categoryButtonParams = new LinearLayout.LayoutParams(-1, dp(47));
        categoryButtonParams.rightMargin = dp(5);
        categoryButtonParams.bottomMargin = dp(3);
        menuItems.addView(categoriesButton, categoryButtonParams);

        LinearLayout categoryGroup = new LinearLayout(this);
        categoryGroup.setOrientation(LinearLayout.VERTICAL);
        categoryGroup.setVisibility(View.GONE);
        menuItems.addView(categoryGroup);

        addSubMenu(categoryGroup, "▣  Все сериалы", "browse.php?c=1001");
        addSubMenu(categoryGroup, "▣  Зарубежные сериалы", "browse.php?c=46");
        addSubMenu(categoryGroup, "▣  Российские сериалы", "browse.php?c=45");

        Button moviesButton = button("▤  Фильмы  ▾");
        moviesButton.setText(menuIconText("▤  Фильмы  ▾"));
        moviesButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        moviesButton.setTextSize(fontSize(12));
        moviesButton.setPadding(dp(34), 0, dp(8), 0);
        LinearLayout.LayoutParams moviesButtonParams = new LinearLayout.LayoutParams(-1, dp(39));
        moviesButtonParams.rightMargin = dp(5);
        moviesButtonParams.bottomMargin = dp(2);
        categoryGroup.addView(moviesButton, moviesButtonParams);

        LinearLayout moviesGroup = new LinearLayout(this);
        moviesGroup.setOrientation(LinearLayout.VERTICAL);
        moviesGroup.setVisibility(View.GONE);
        categoryGroup.addView(moviesGroup);

        addSubMenu(moviesGroup, "▣  Все фильмы", "browse.php?c=1002");
        addSubMenu(moviesGroup, "●  Кино - Комедия", "browse.php?c=8");
        addSubMenu(moviesGroup, "⚑  Кино - Боевик / Военный", "browse.php?c=6");
        addSubMenu(moviesGroup, "◈  Кино - Триллер / Детектив", "browse.php?c=15");
        addSubMenu(moviesGroup, "▰  Кино - Драма", "browse.php?c=17");
        addSubMenu(moviesGroup, "♥  Кино - Мелодрама", "browse.php?c=35");
        addSubMenu(moviesGroup, "✿  Кино - Индийское", "browse.php?c=39");
        addSubMenu(moviesGroup, "✧  Кино - Фантастика", "browse.php?c=13");
        addSubMenu(moviesGroup, "♢  Кино - Фэнтези", "browse.php?c=14");
        addSubMenu(moviesGroup, "☾  Кино - Ужас / Мистика", "browse.php?c=24");
        addSubMenu(moviesGroup, "➤  Кино - Приключения", "browse.php?c=11");
        addSubMenu(moviesGroup, "⌂  Кино - Наше Кино", "browse.php?c=10");
        addSubMenu(moviesGroup, "◷  Кино - Исторический", "browse.php?c=9");
        addSubMenu(moviesGroup, "✿  Кино - Азиатский", "browse.php?c=47");
        addSubMenu(moviesGroup, "▤  Кино - Документальный", "browse.php?c=18");
        addSubMenu(moviesGroup, "⚽  Кино - Спорт", "browse.php?c=37");
        addSubMenu(moviesGroup, "★  Кино - Детский / Семейный", "browse.php?c=12");
        addSubMenu(moviesGroup, "▥  Кино - Классика", "browse.php?c=7");
        addSubMenu(moviesGroup, "♫  Кино - Концерт", "browse.php?c=48");
        addSubMenu(moviesGroup, "▣  Кино - Передачи / ТВ-шоу", "browse.php?c=49");
        addSubMenu(moviesGroup, "▣  Кино - ТВ-шоу Мир", "browse.php?c=50");
        addSubMenu(moviesGroup, "♬  Кино - Театр, Опера, Балет", "browse.php?c=38");
        addSubMenu(moviesGroup, "♥  Кино - Эротика", "browse.php?c=16");

        moviesButton.setOnClickListener(v -> {
            boolean expand = moviesGroup.getVisibility() != View.VISIBLE;
            moviesGroup.setVisibility(expand ? View.VISIBLE : View.GONE);
            moviesButton.setText(menuIconText(expand ? "▤  Фильмы  ▾" : "▤  Фильмы  ▸"));
            if (expand && moviesGroup.getChildCount() > 0) moviesGroup.getChildAt(0).requestFocus();
        });
        addSubMenu(categoryGroup, "▧  Мультфильмы", "browse.php?c=1003");
        addSubMenu(categoryGroup, "▧  Российские мульты", "browse.php?c=22");
        addSubMenu(categoryGroup, "▧  Зарубежные мульты", "browse.php?c=21");
        addSubMenu(categoryGroup, "✧  Аниме", "browse.php?c=20");
        addSubMenu(categoryGroup, "Концерты", "browse.php?c=48");
        addSubMenu(categoryGroup, "Видеоклипы", "browse.php?c=1");
        addSubMenu(categoryGroup, "Аудиокниги", "browse.php?c=2");
        addSubMenu(categoryGroup, "Игры", "browse.php?c=23");
        categoriesButton.setOnClickListener(v -> {
            boolean expand = categoryGroup.getVisibility() != View.VISIBLE;
            categoryGroup.setVisibility(expand ? View.VISIBLE : View.GONE);
            categoriesButton.setText(menuIconText(expand ? "▦   Категории  ▾" : "▦   Категории  ▸"));
            if (expand) categoryGroup.getChildAt(0).requestFocus();
        });

        // Premium destinations are omitted entirely for accounts without the feature.
        addMenu("★", "Избранное", this::showFavorites, true);
        addMenu("◷", "Недавно смотрели", this::showRecentlyViewed, true);
        addMenu("⇥", "Авторизация", () -> showLogin());
        addMenu("⚙", "Настройки", () -> showSettings());
        // Keep status available for internal progress updates, but do not show
        // diagnostic counters or connection state in the sidebar.
        status = text("Показано лент: 0", 10, TEAL, false);
        status.setVisibility(View.GONE);
        sidebarConnectionInfo = null;
        sidebarCategoryInfo = null;
        sidebarCountryInfo = text("Страна подключения: определяется…", 10, TEAL, false);
        sidebarLoginInfo = text("Kinozal: проверяем вход…", 11, Color.rgb(255, 196, 86), true);
        sidebarVersionInfo = text("Версия: " + getAppVersionName(), 10, GOLD, false);
        TextView[] diagnosticLines = {sidebarCountryInfo, sidebarLoginInfo, sidebarVersionInfo};
        for (TextView line : diagnosticLines) {
            line.setGravity(Gravity.CENTER);
            line.setMaxLines(2);
            line.setPadding(dp(2), dp(2), dp(2), dp(2));
            sidebar.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }

        heading = text("Главная", 25, GOLD, true);
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(-1, dp(42));
        headingParams.bottomMargin = dp(4);
        main.addView(heading, headingParams);
        localListSearchBar = new LinearLayout(this);
        localListSearchBar.setGravity(Gravity.CENTER_VERTICAL);
        localListSearchBar.setPadding(0, 0, 0, dp(8));
        localListSearchBar.setVisibility(View.GONE);
        LinearLayout localSearchField = new LinearLayout(this);
        localSearchField.setGravity(Gravity.CENTER_VERTICAL);
        localSearchField.setBackground(shape(PANEL, TEAL));
        localSearchField.setPadding(dp(10), 0, dp(5), 0);
        localListSearch = new EditText(this);
        localListSearch.setSingleLine(true);
        localListSearch.setTextColor(Color.WHITE);
        localListSearch.setHintTextColor(TEAL);
        localListSearch.setHint("Поиск в этом списке");
        localListSearch.setTextSize(fontSize(16));
        localListSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        localListSearch.setBackgroundColor(Color.TRANSPARENT);
        localSearchField.addView(localListSearch, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button clearLocalSearch = button("×");
        clearLocalSearch.setVisibility(View.GONE);
        localSearchField.addView(clearLocalSearch, new LinearLayout.LayoutParams(dp(38), dp(40)));
        clearLocalSearch.setOnClickListener(v -> localListSearch.setText(""));
        localListSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                clearLocalSearch.setVisibility(value.length() > 0 ? View.VISIBLE : View.GONE);
                filterActiveLocalList();
            }
            @Override public void afterTextChanged(android.text.Editable value) { }
        });
        localListSearchBar.addView(localSearchField, new LinearLayout.LayoutParams(-1, dp(48)));
        main.addView(localListSearchBar, new LinearLayout.LayoutParams(-1, dp(56)));
        LinearLayout searchBar = new LinearLayout(this); searchBar.setGravity(Gravity.CENTER_VERTICAL);
        search = new EditText(this);
        search.setSingleLine(true);
        search.setMinWidth(0);
        search.setMinEms(0);
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(TEAL);
        search.setHint("Название фильма или раздачи");
        search.setTextSize(fontSize(16));
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        LinearLayout searchField = new LinearLayout(this);
        searchField.setGravity(Gravity.CENTER_VERTICAL);
        searchField.setOrientation(LinearLayout.HORIZONTAL);
        searchField.setBackground(shape(PANEL, TEAL));
        searchField.setPadding(dp(10), 0, dp(5), 0);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        searchParams.rightMargin = dp(8);
        search.setBackgroundColor(Color.TRANSPARENT);
        search.setPadding(dp(4), 0, dp(4), 0);
        plusVoiceSearchButton = new View(this) {
            private final android.graphics.Paint iconPaint = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                super.onDraw(canvas);
                iconPaint.setColor(GOLD);
                iconPaint.setStyle(android.graphics.Paint.Style.STROKE);
                iconPaint.setStrokeWidth(dp(2.1f));
                iconPaint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                float cx = getWidth() / 2f;
                canvas.save();
                canvas.translate(0, -dp(2));
                canvas.scale(0.72f, 0.72f, cx, getHeight() / 2f);
                float top = getHeight() / 2f - dp(10);
                float bottom = getHeight() / 2f + dp(2);
                float micWidth = dp(6);
                canvas.drawRoundRect(cx - micWidth, top, cx + micWidth, bottom,
                        micWidth, micWidth, iconPaint);
                canvas.drawArc(cx - dp(10), top + dp(3), cx + dp(10), bottom + dp(9),
                        0, 180, false, iconPaint);
                canvas.drawLine(cx, bottom + dp(9), cx, bottom + dp(14), iconPaint);
                canvas.drawLine(cx - dp(6), bottom + dp(14), cx + dp(6), bottom + dp(14), iconPaint);
                canvas.restore();
            }
        };
        plusVoiceSearchButton.setContentDescription("Голосовой поиск — Plus");
        registerPlusFeatureControl(plusVoiceSearchButton, "voice_search");
        plusVoiceSearchButton.setFocusable(true);
        plusVoiceSearchButton.setFocusableInTouchMode(false);
        plusVoiceSearchButton.setBackground(shape(PANEL, 0));
        plusVoiceSearchButton.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        plusVoiceSearchButton.setNextFocusRightId(View.NO_ID);
        LinearLayout.LayoutParams voiceParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        voiceParams.rightMargin = dp(3);
        searchField.addView(plusVoiceSearchButton, voiceParams);
        plusVoiceSearchButton.setOnClickListener(v -> { if (requirePlusFeature("voice_search")) startVoiceSearch(); });
        searchField.addView(search, new LinearLayout.LayoutParams(0, -1, 1f));
        Button clearSearch = button("×");
        clearSearch.setTextSize(fontSize(23));
        clearSearch.setContentDescription("Очистить поиск");
        clearSearch.setVisibility(View.GONE);
        searchField.addView(clearSearch, new LinearLayout.LayoutParams(dp(38), dp(40)));
        clearSearch.setOnClickListener(v -> search.setText(""));
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                clearSearch.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        searchBar.addView(searchField, searchParams);
        plusAdvancedSearchButton = button("+");
        plusAdvancedSearchButton.setTextSize(fontSize(24));
        plusAdvancedSearchButton.setText("+");
        plusAdvancedSearchButton.setContentDescription("Расширенный поиск — Plus");
        registerPlusFeatureControl(plusAdvancedSearchButton, "advanced_search");
        plusAdvancedSearchButton.setMinWidth(0);
        plusAdvancedSearchButton.setMinimumWidth(0);
        plusAdvancedSearchButton.setGravity(Gravity.CENTER);
        plusAdvancedSearchButton.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams filterButtonParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        filterButtonParams.rightMargin = dp(7);
        searchBar.addView(plusAdvancedSearchButton, filterButtonParams);
        plusAdvancedSearchButton.setOnClickListener(v -> { if (requirePlusFeature("advanced_search")) showTorrentFilter(); });
        Button history = button("История");
        history.setTextSize(fontSize(12));
        history.setMinWidth(0);
        history.setMinimumWidth(0);
        history.setGravity(Gravity.CENTER);
        history.setIncludeFontPadding(false);
        LinearLayout.LayoutParams historyParams = new LinearLayout.LayoutParams(dp(92), dp(52));
        historyParams.rightMargin = dp(10);
        searchBar.addView(history, historyParams);
        history.setOnClickListener(v -> showSearchHistory());
        Button find = button("Найти");
        find.setTextSize(fontSize(12));
        find.setMinWidth(0);
        find.setMinimumWidth(0);
        find.setGravity(Gravity.CENTER);
        find.setIncludeFontPadding(false);
        LinearLayout.LayoutParams findParams = new LinearLayout.LayoutParams(dp(92), dp(52));
        searchBar.addView(find, findParams);
        find.setOnClickListener(v -> submitSearch());
        search.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) { submitSearch(); return true; }
            return false;
        });
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-1, dp(52)); sbp.bottomMargin = dp(8);
        mainSearchBar = searchBar;
        main.addView(searchBar, sbp);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GOLD));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-1, dp(3));
        progressParams.bottomMargin = dp(5);
        main.addView(progress, progressParams);
        homeScrollView = new ScrollView(this); homeScrollView.setFillViewport(true);
        // Clip scaled poster cards to the scrolling viewport so they cannot
        // paint over the search/header controls above the feed.
        homeScrollView.setClipChildren(true);
        homeScrollView.setClipToPadding(true);
        homeScrollView.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        homeList = list;
        homeScrollView.addView(homeList);
        main.addView(homeScrollView, new LinearLayout.LayoutParams(-1, 0, 1));
        feedScreenParent = main;
        activeFeedScrollView = homeScrollView;
        homeScrollView.setOnScrollChangeListener((View v, int x, int y, int oldX, int oldY) -> {
            if (y != oldY) scheduleVisibleHomePosterLoad();
        });
        FrameLayout seasonalPageHost = new FrameLayout(this);
        seasonalPageHost.setClipChildren(false);
        seasonalPageHost.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        seasonalPageHost.addView(new SeasonalEffectsOverlay(this),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(seasonalPageHost);
        if (menuItems.getChildCount() > 0) menuItems.getChildAt(0).requestFocus();
    }

    /** Keep Home and Collections as two distinct live view trees. */
    /** Browse/category pages use their own temporary host and cannot erase feed screens. */
    private void activateBrowseScreen() {
        if (activeAfishaPanel != null) { activeAfishaPanel.dispose(); activeAfishaPanel = null; }
        if (mainSearchBar != null) mainSearchBar.setVisibility(View.VISIBLE);
        if (localListSearchBar != null) localListSearchBar.setVisibility(View.GONE);
        if (feedScreenParent == null) return;
        if (browseScrollView == null) {
            browseList = new LinearLayout(this);
            browseList.setOrientation(LinearLayout.VERTICAL);
            browseScrollView = new ScrollView(this);
            browseScrollView.setFillViewport(true);
            browseScrollView.setVerticalScrollBarEnabled(false);
            browseScrollView.addView(browseList);
        }
        if (activeFeedScrollView == browseScrollView) {
            list = browseList;
            activeFeedScreen = "browse";
            return;
        }
        View current = activeFeedScrollView;
        ViewGroup.LayoutParams params = current == null ? null : current.getLayoutParams();
        if (current != null && current.getParent() == feedScreenParent) feedScreenParent.removeView(current);
        if (params == null) params = new LinearLayout.LayoutParams(-1, 0, 1);
        if (browseScrollView.getParent() instanceof ViewGroup)
            ((ViewGroup) browseScrollView.getParent()).removeView(browseScrollView);
        feedScreenParent.addView(browseScrollView, params);
        activeFeedScrollView = browseScrollView;
        activeFeedScreen = "browse";
        list = browseList;
    }

    private void activateFeedScreen(String screen) {
        if (activeAfishaPanel != null) { activeAfishaPanel.dispose(); activeAfishaPanel = null; }
        if (mainSearchBar != null) mainSearchBar.setVisibility(View.VISIBLE);
        if (localListSearchBar != null) localListSearchBar.setVisibility(View.GONE);
        if (feedScreenParent == null || homeScrollView == null) return;
        boolean collections = "collections".equals(screen);
        if (collections && collectionsScrollView == null) {
            collectionsList = new LinearLayout(this);
            collectionsList.setOrientation(LinearLayout.VERTICAL);
            collectionsList.setClipChildren(false);
            collectionsList.setClipToPadding(false);
            collectionsScrollView = new ScrollView(this);
            collectionsScrollView.setFillViewport(true);
            collectionsScrollView.setClipChildren(false);
            collectionsScrollView.setClipToPadding(false);
            collectionsScrollView.setVerticalScrollBarEnabled(false);
            collectionsScrollView.addView(collectionsList);
            collectionsScrollView.setOnScrollChangeListener((View v, int x, int y, int oldX, int oldY) -> {
                if (y != oldY) scheduleVisibleHomePosterLoad();
            });
        }
        ScrollView target = collections ? collectionsScrollView : homeScrollView;
        if (target == null) return;
        View current = activeFeedScrollView;
        if (current == target) {
            list = collections ? collectionsList : homeList;
            activeFeedScreen = screen;
            return;
        }
        ViewGroup.LayoutParams params = current == null ? null : current.getLayoutParams();
        if (current != null && current.getParent() == feedScreenParent) feedScreenParent.removeView(current);
        if (params == null) params = new LinearLayout.LayoutParams(-1, 0, 1);
        if (target.getParent() instanceof ViewGroup) ((ViewGroup) target.getParent()).removeView(target);
        feedScreenParent.addView(target, params);
        list = collections ? collectionsList : homeList;
        activeFeedScrollView = target;
        activeFeedScreen = screen;
        scheduleVisibleHomePosterLoad();
    }

    private java.io.File collectionsModelFile() {
        return new java.io.File(getFilesDir(), "kinozal_collections_model_v1.json");
    }

    /**
     * Persist successful collection feeds as they arrive. A refresh may be yielded
     * to an interactive search at any point, so merge only the paths fetched in this
     * run into the previous snapshot instead of replacing the whole cache with a
     * partial result.
     */
    private void saveCollectionsModelIncremental(List<HomeSection> updatedSections) {
        if (updatedSections == null || updatedSections.isEmpty()) return;
        try {
            java.util.LinkedHashMap<String, HomeSection> merged = new java.util.LinkedHashMap<>();
            List<HomeSection> existing = readCollectionsModel();
            if (existing != null) {
                for (HomeSection section : existing) {
                    if (section != null && section.path != null && !section.path.isEmpty()) {
                        merged.put(section.path, section);
                    }
                }
            }
            // Drop the former Walt Disney endpoint when the new Disney feed
            // arrives, so interrupted refreshes cannot leave both cache entries.
            boolean hasDisneyUpdate = false;
            for (HomeSection section : updatedSections) {
                if (section != null && "top_collections.php?j=Disney".equals(section.path)
                        && section.items != null && !section.items.isEmpty()) {
                    hasDisneyUpdate = true;
                    break;
                }
            }
            if (hasDisneyUpdate) merged.remove("top_collections.php?j=Walt%20Disney");
            // Remove legacy thriller and New Year feeds after their replacement
            // top_collections.php endpoints have been fetched successfully.
            boolean hasThrillerUpdate = false;
            boolean hasNewYearUpdate = false;
            for (HomeSection section : updatedSections) {
                if (section == null || section.items == null || section.items.isEmpty()) continue;
                if ("top_collections.php?j=%D0%9F%D1%81%D0%B8%D1%85%D0%BE%D1%82%D1%80%D0%B8%D0%BB%D0%BB%D0%B5%D1%80".equals(section.path)) {
                    hasThrillerUpdate = true;
                } else if ("top_collections.php?j=%D0%9D%D0%BE%D0%B2%D0%BE%D0%B3%D0%BE%D0%B4%D0%BD%D1%8B%D0%B5%20%D0%B8%20%D1%80%D0%BE%D0%B6%D0%B4%D0%B5%D1%81%D1%82%D0%B2%D0%B5%D0%BD%D1%81%D0%BA%D0%B8%D0%B5".equals(section.path)) {
                    hasNewYearUpdate = true;
                }
            }
            if (hasThrillerUpdate) merged.remove("top.php?j=%D0%9F%D1%81%D0%B8%D1%85%D0%BE%D0%BB%D0%BE%D0%B3%D0%B8%D1%87%D0%B5%D1%81%D0%BA%D0%B8%D0%B9%20%D1%82%D1%80%D0%B8%D0%BB%D0%BB%D0%B5%D1%80");
            if (hasNewYearUpdate) merged.remove("top.php?j=%D0%9D%D0%BE%D0%B2%D0%BE%D0%B3%D0%BE%D0%B4%D0%BD%D0%B8%D0%B9");
            for (HomeSection section : updatedSections) {
                if (section != null && section.path != null && !section.path.isEmpty()
                        && section.items != null && !section.items.isEmpty()) {
                    merged.put(section.path, section);
                }
            }
            List<HomeSection> snapshot = new ArrayList<>(merged.values());
            removeHomeDuplicates(snapshot);
            saveCollectionsModel(snapshot);
            appendFeedDiagnostic("COLLECTION_CACHE_PARTIAL_SAVE", "updatedSections="
                    + updatedSections.size() + ", cachedSections=" + snapshot.size()
                    + ", cards=" + countHomeCards(snapshot));
        } catch (Exception e) {
            appendFeedDiagnostic("COLLECTION_CACHE_PARTIAL_SAVE_FAILED", safe(e.getMessage()));
        }
    }

    private void saveCollectionsModel(List<HomeSection> sections) {
        try {
            org.json.JSONArray feeds = new org.json.JSONArray();
            for (HomeSection section : sections) {
                org.json.JSONObject feed = new org.json.JSONObject();
                feed.put("title", section.title);
                feed.put("path", section.path);
                org.json.JSONArray items = new org.json.JSONArray();
                for (HomePoster poster : section.items) {
                    org.json.JSONObject item = new org.json.JSONObject();
                    item.put("title", poster.torrent.title);
                    item.put("href", poster.torrent.href);
                    item.put("size", poster.torrent.size);
                    item.put("seeds", poster.torrent.seeds);
                    item.put("leeches", poster.torrent.leeches);
                    item.put("uploaded", poster.torrent.uploaded);
                    item.put("image", poster.imageUrl);
                    items.put(item);
                }
                feed.put("items", items);
                feeds.put(feed);
            }
            org.json.JSONObject rootJson = new org.json.JSONObject();
            rootJson.put("version", 3);
            rootJson.put("mirror", client.getMirror());
            rootJson.put("savedAt", System.currentTimeMillis());
            rootJson.put("feeds", feeds);
            writeModelAtomically(collectionsModelFile(), rootJson.toString());
        } catch (Exception ignored) { }
    }

    private List<HomeSection> readCollectionsModel() {
        java.io.File file = collectionsModelFile();
        if (!file.isFile() || file.length() <= 0 || file.length() > 8L * 1024L * 1024L) return null;
        try {
            org.json.JSONObject rootJson = new org.json.JSONObject(new String(
                    java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (rootJson.optInt("version") != 3 || !client.getMirror().equals(rootJson.optString("mirror"))
                    || System.currentTimeMillis() - rootJson.optLong("savedAt") > 7L * 24 * 60 * 60 * 1000) return null;
            org.json.JSONArray feeds = rootJson.optJSONArray("feeds");
            if (feeds == null) return null;
            // A fresh cache can still contain feeds from the old top.php endpoints.
            // Do not render that stale snapshot: force a complete fetch using the
            // current COLLECTION_PATHS before showing the updated collections.
            for (int i = 0; i < feeds.length(); i++) {
                org.json.JSONObject feed = feeds.optJSONObject(i);
                if (feed == null) continue;
                String cachedPath = feed.optString("path");
                if ("top_collections.php?j=Walt%20Disney".equals(cachedPath)
                        || "top.php?j=%D0%9F%D1%81%D0%B8%D1%85%D0%BE%D0%BB%D0%BE%D0%B3%D0%B8%D1%87%D0%B5%D1%81%D0%BA%D0%B8%D0%B9%20%D1%82%D1%80%D0%B8%D0%BB%D0%BB%D0%B5%D1%80".equals(cachedPath)
                        || "top.php?j=%D0%9D%D0%BE%D0%B2%D0%BE%D0%B3%D0%BE%D0%B4%D0%BD%D0%B8%D0%B9".equals(cachedPath)) {
                    appendFeedDiagnostic("CACHE_INVALIDATED", "обнаружен устаревший путь подборки: " + cachedPath);
                    return null;
                }
            }
            List<HomeSection> result = new ArrayList<>();
            for (int i = 0; i < feeds.length(); i++) {
                org.json.JSONObject feed = feeds.optJSONObject(i);
                if (feed == null) continue;
                HomeSection section = new HomeSection(feed.optString("title"), feed.optString("path"));
                org.json.JSONArray items = feed.optJSONArray("items");
                if (items == null) continue;
                for (int j = 0; j < items.length(); j++) {
                    org.json.JSONObject value = items.optJSONObject(j);
                    if (value == null) continue;
                    HomePoster poster = new HomePoster();
                    poster.torrent = new Torrent();
                    poster.torrent.title = value.optString("title");
                    poster.torrent.href = value.optString("href");
                    poster.torrent.size = value.optString("size", "—");
                    poster.torrent.seeds = value.optString("seeds", "—");
                    poster.torrent.leeches = value.optString("leeches", "—");
                    poster.torrent.uploaded = value.optString("uploaded", "");
                    poster.imageUrl = value.optString("image");
                    if (!poster.torrent.title.isEmpty() && !poster.torrent.href.isEmpty()) section.items.add(poster);
                }
                if (!section.items.isEmpty()) result.add(section);
            }
            int beforeDedup = countHomeCards(result);
            removeHomeDuplicates(result);
            if (countHomeCards(result) != beforeDedup) saveCollectionsModel(result);
            return result;
        } catch (Exception ignored) { return null; }
    }

    private void writeModelAtomically(java.io.File target, String value) throws Exception {
        java.io.File temp = new java.io.File(target.getParentFile(), target.getName() + ".tmp");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
            out.write(value.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        java.io.File backup = new java.io.File(target.getParentFile(), target.getName() + ".bak");
        if (target.exists() && !target.renameTo(backup)) throw new java.io.IOException("Cannot backup model");
        if (!temp.renameTo(target)) {
            if (backup.exists()) backup.renameTo(target);
            throw new java.io.IOException("Cannot commit model");
        }
        if (backup.exists()) backup.delete();
    }

    private CharSequence menuIconText(String value) {
        int end = value.indexOf("  ");
        if (end <= 0 || end > 4) return value;
        float iconScale = 1.05f;
        if (value.contains("Недавно смотрели") || value.contains("Все раздачи")) {
            iconScale = 1.5f;
        }
        android.text.SpannableString styled = new android.text.SpannableString(value);
        styled.setSpan(new android.text.style.ForegroundColorSpan(Color.rgb(174, 55, 18)),
                0, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                0, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new android.text.style.RelativeSizeSpan(iconScale),
                0, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }

    private void addSubMenu(LinearLayout parent, String label, String path) {
        String displayLabel = label;
        int existingIconEnd = label.indexOf("  ");
        if (existingIconEnd <= 0 || existingIconEnd > 3) {
            displayLabel = CategoryIcon.forLabel(label) + "  " + label;
        }
        Button b = button(displayLabel);
        b.setText(menuIconText(displayLabel));
        // One uniform icon size and weight across every category row.
        int iconEnd = displayLabel.indexOf("  ");
        if (iconEnd > 0 && iconEnd <= 3) {
            android.text.SpannableString menuLabel = new android.text.SpannableString(displayLabel);
            menuLabel.setSpan(new android.text.style.RelativeSizeSpan(1.0f),
                    0, iconEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            menuLabel.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    0, iconEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.setText(menuIconText(displayLabel));
        }
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        b.setTextSize(fontSize(12));
        b.setPadding(dp(34), 0, dp(8), 0);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(39));
        p.rightMargin = dp(5);
        p.bottomMargin = dp(2);
        parent.addView(b, p);
        b.setOnClickListener(v -> load(path, label));
    }

    private static final int REQUEST_BACKUP_EXPORT = 7510;
    private static final int REQUEST_TORRENT_SAVE = 7513;
    private static final int REQUEST_BACKUP_IMPORT = 7511;
    private static final int REQUEST_FEED_DIAGNOSTICS_EXPORT = 7512;
    private String pendingFeedDiagnosticsExport;
    private byte[] pendingTorrentSaveBytes;
    private EditText torrServeAddressField;

    private int getAccentColor(String key) {
        if ("silver".equals(key)) return Color.rgb(214, 219, 224);
        if ("bronze".equals(key)) return Color.rgb(205, 145, 96);
        if ("olive".equals(key)) return Color.rgb(133, 173, 73);
        return Color.rgb(251, 226, 173);
    }

    private float fontSize(float baseSp) {
        return Math.max(8f, Math.min(36f, baseSp + fontOffsetSp));
    }

    private void applyFontDelta(View view, int deltaSp) {
        if (view == null || deltaSp == 0) return;
        if (view instanceof TextView) {
            TextView textView = (TextView) view;
            float scaledDensity = getResources().getDisplayMetrics().scaledDensity;
            float currentSp = textView.getTextSize() / scaledDensity;
            float nextSp = Math.max(8f, Math.min(36f, currentSp + deltaSp));
            textView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, nextSp);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                applyFontDelta(group.getChildAt(i), deltaSp);
        }
    }

    private void changeFontSize(int deltaSp, TextView valueLabel) {
        int next = Math.max(-12, Math.min(12, fontOffsetSp + deltaSp));
        if (next == fontOffsetSp) return;
        int appliedDelta = next - fontOffsetSp;
        fontOffsetSp = next;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt(FONT_SIZE_OFFSET_KEY, fontOffsetSp).apply();
        applyFontDelta(getWindow() == null ? null : getWindow().getDecorView(), appliedDelta);
        if (valueLabel != null) applyFontDelta(valueLabel.getRootView(), appliedDelta);
        if (settingsDialog != null && settingsDialog.isShowing()
                && settingsDialog.getWindow() != null)
            applyFontDelta(settingsDialog.getWindow().getDecorView(), appliedDelta);
        if (valueLabel != null) valueLabel.setText(fontOffsetSp == 0
                ? "Размер по умолчанию"
                : (fontOffsetSp > 0 ? "+" : "") + fontOffsetSp + " sp");
    }

    private void showFontSizeSettings() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(14), dp(18), dp(12));
        panel.setBackgroundColor(BG);
        TextView value = text(fontOffsetSp == 0 ? "Размер по умолчанию"
                : (fontOffsetSp > 0 ? "+" : "") + fontOffsetSp + " sp", 16, GOLD, true);
        value.setGravity(Gravity.CENTER);
        value.setPadding(0, dp(4), 0, dp(14));
        panel.addView(value, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        Button smaller = button("А−");
        smaller.setTextSize(fontSize(20));
        Button larger = button("А+");
        larger.setTextSize(fontSize(20));
        LinearLayout.LayoutParams controlParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
        controlParams.rightMargin = dp(8);
        controls.addView(smaller, controlParams);
        controls.addView(larger, new LinearLayout.LayoutParams(0, dp(52), 1f));
        panel.addView(controls);
        TextView hint = text("Каждое нажатие меняет размер на 1 sp. Диапазон: −12…+12 sp.", 12, TEAL, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(12), 0, 0);
        panel.addView(hint);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Размер шрифта")
                .setView(panel)
                .setPositiveButton("Готово", null)
                .setNeutralButton("Сбросить", null)                .create();
        smaller.setOnClickListener(v -> changeFontSize(-1, value));
        larger.setOnClickListener(v -> changeFontSize(1, value));
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
            Button reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            reset.setTextColor(GOLD);
            reset.setOnClickListener(v -> changeFontSize(-fontOffsetSp, value));
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(440),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void showAccentPicker() {
        String[] labels = {"Золотистый", "Серебряный", "Бронзовый", "Оливковый"};
        String[] keys = {"gold", "silver", "bronze", "olive"};
        String current = getSharedPreferences(PREFS, MODE_PRIVATE).getString("accent_color", "gold");
        int selected = 0;
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(current)) selected = i;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Цвет акцента")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString("accent_color", keys[which]).apply();
                    d.dismiss();
                    recreate();
                })
                .setNegativeButton("Отмена", null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(GOLD);
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(GOLD);
    }

    private void openAfisha() {
        // Re-evaluate the sidebar entitlement immediately before opening. This
        // also repairs a stale dimmed state after asynchronous Plus activation.
        refreshPlusFeatureControls();
        if (!requirePlusFeature("afisha")) return;
        activateBrowseScreen();
        heading.setText("Афиша");
        if (activeAfishaPanel != null) activeAfishaPanel.dispose();
        if (browseList == null) return;
        browseList.removeAllViews();
        activeAfishaPanel = new AfishaPanel(this, query -> {
            if (search == null) return;
            search.setText(query);
            submitSearch();
        });
        browseList.addView(activeAfishaPanel,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        list = browseList;
        activeFeedScreen = "afisha";
    }

    private void showDnsSettings() {
        final String[] names = {"Автоматически (системный → DoH)", "Системный DNS",
                "Google DNS", "Cloudflare DNS", "Яндекс DNS", "Quad9 DNS"};
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        int selected = prefs.getInt("dns_provider", 0);
        if (selected < 0 || selected >= names.length) selected = 0;
        final int initial = selected;
        new AlertDialog.Builder(this)
                .setTitle("DNS для внешних запросов")
                .setSingleChoiceItems(names, initial, (dialog, which) -> {
                    prefs.edit().putInt("dns_provider", which).apply();
                    dialog.dismiss();
                    showMessage("DNS: " + names[which] + ". Настройка сохранена.");
                })
                .setNeutralButton("Проверить", (dialog, which) -> testDnsProvider(
                        prefs.getInt("dns_provider", 0), names))
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void testDnsProvider(int provider, String[] names) {
        showMessage("Проверяем DNS…");
        executeSafely(io, () -> {
            try {
                String host = "kinozal.me";
                java.util.List<java.net.InetAddress> addresses;
                if (provider == 1) {
                    addresses = java.util.Arrays.asList(java.net.InetAddress.getAllByName(host));
                } else {
                    int selected = provider == 0 ? 4 : provider == 2 ? 1
                            : provider == 3 ? 2 : provider == 4 ? 3 : 4;
                    addresses = AfishaDnsResolver.resolveForDiagnostics(host, selected);
                }
                if (addresses.isEmpty()) throw new java.io.IOException("DNS не вернул адреса");
                StringBuilder result = new StringBuilder();
                for (java.net.InetAddress address : addresses) {
                    if (result.length() > 0) result.append(", ");
                    result.append(address.getHostAddress());
                }
                String message = names[Math.max(0, Math.min(provider, names.length - 1))]
                        + " работает: " + result;
                runOnUiThread(() -> showMessage(message));
            } catch (Exception e) {
                String error = safe(e.getMessage());
                runOnUiThread(() -> showMessage("Ошибка DNS: " + error));
            }
        });
    }

    private void showSettings() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(16), dp(18), dp(14));
        page.setBackgroundColor(BG);

        TextView heading = text("Настройки", 24, GOLD, true);
        heading.setPadding(dp(4), 0, 0, dp(12));
        page.addView(heading);

        // Keep mirror and account actions together in the first settings row.
        LinearLayout topActions = new LinearLayout(this);
        topActions.setOrientation(LinearLayout.HORIZONTAL);
        Button mirrorButton = settingsPillButton("Зеркало");
        Button activationButton = settingsPillButton("Активация и синхронизация");
        topActions.addView(mirrorButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        LinearLayout.LayoutParams activationParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        activationParams.leftMargin = dp(10);
        topActions.addView(activationButton, activationParams);
        LinearLayout.LayoutParams topActionsParams = new LinearLayout.LayoutParams(-1, dp(54));
        topActionsParams.bottomMargin = dp(6);
        page.addView(topActions, topActionsParams);
        mirrorButton.setOnClickListener(v -> chooseMirror());
        activationButton.setOnClickListener(v -> showCloudSyncSettings());

        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout left = new LinearLayout(this);
        LinearLayout right = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        right.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, dp(9), 0);
        right.setPadding(dp(9), 0, 0, 0);
        columns.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        columns.addView(right, new LinearLayout.LayoutParams(0, -2, 1f));

        addSettingsAction(left, "Начальный раздел", () -> chooseStartupSource());
        addSettingsAction(left, "Размер шрифта", () -> showFontSizeSettings());
        addSettingsAction(left, "Поиск Jackett", () -> showJackettSettings());
        addSettingsAction(left, "DNS", this::showDnsSettings);
        Button proxyAction = addSettingsAction(left, "Прокси", this::showSocks5Settings);
        registerPlusFeatureControl(proxyAction, "proxy");
        addSettingsAction(left, "Очистить кэш", () -> confirmClearCache());

        addSettingsAction(right, "Цвет акцента", () -> showAccentPicker());

        // Open the torrent backends in a dedicated dialog, matching the other
        // settings sub-windows instead of expanding controls in the main page.
        addSettingsAction(right, "Торрент движок", this::showTorrentEngineSettings);

        Button backupAction = addSettingsAction(right, "Резервная копия", () -> {
            if (!requirePlusFeature("backup")) return;
            new AlertDialog.Builder(this)
                    .setItems(new String[]{"Создать резервную копию", "Восстановить из копии"},
                            (dialog, which) -> {
                                if (which == 0) exportUserBackup();
                                else importUserBackup();
                            }).show();
        });
        registerPlusFeatureControl(backupAction, "backup");
        // Backup is a Plus feature; explicitly re-evaluate its visual state when
        // the settings page is built, rather than inheriting a stale dimmed alpha.
        backupAction.setAlpha(PlusAccess.hasFeature(this, "backup") ? 1.0f : 0.42f);
        addSettingsAction(right, "Обновления", () -> showUpdateSettings());
        addSettingsAction(right, "Диагностика", () -> showUnifiedDiagnostics());

        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setPadding(0, dp(8), 0, 0);
        boolean hasTvChannelsPlus = PlusAccess.hasFeature(this, "android_tv_channels");
        Button channelsButton = settingsPillButton("Каналы Android TV");
        registerPlusFeatureControl(channelsButton, "android_tv_channels");
        boolean channelsOn = PlusAccess.hasFeature(this, "android_tv_channels")
                && getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("tv_channels_enabled", false);
        if (!PlusAccess.hasFeature(this, "android_tv_channels")) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("tv_channels_enabled", false).apply();
            TvHomeChannels.removeAll(this);
        }
        channelsButton.setText(hasTvChannelsPlus
                ? "Каналы Android TV: " + (channelsOn ? "Вкл." : "Выкл.")
                : "Каналы Android TV — Доступно в Plus");
        bottomRow.addView(channelsButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button aboutButton = settingsPillButton("О приложении");
        LinearLayout.LayoutParams aboutParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        aboutParams.leftMargin = dp(10);
        bottomRow.addView(aboutButton, aboutParams);
        page.addView(columns, new LinearLayout.LayoutParams(-1, 0, 1f));
        page.addView(bottomRow, new LinearLayout.LayoutParams(-1, dp(56)));

        channelsButton.setOnClickListener(v -> {
            if (!requirePlusFeature("android_tv_channels")) return;
            String[] actions = {"Включить", "Отключить", "Обновить", "Очистить данные"};
            new AlertDialog.Builder(this)
                    .setTitle("Каналы Android TV")
                    .setItems(actions, (dialog, which) -> {
                        if (which == 0) {
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .putBoolean("tv_channels_enabled", true).apply();
                            channelsButton.setText("Каналы Android TV: Вкл.");
                            browserHandler.postDelayed(this::loadTvChannelFeedsInBrowser, 150);
                            showMessage("Каналы Android TV включены");
                        } else if (which == 1) {
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .putBoolean("tv_channels_enabled", false).apply();
                            channelsButton.setText("Каналы Android TV: Выкл.");
                            TvHomeChannels.removeAll(this);
                            showMessage("Каналы Android TV отключены");
                        } else if (which == 2) {
                            boolean enabled = getSharedPreferences(PREFS, MODE_PRIVATE)
                                    .getBoolean("tv_channels_enabled", false);
                            if (!enabled) {
                                showMessage("Сначала включите каналы Android TV");
                                return;
                            }
                            browserHandler.postDelayed(this::loadTvChannelFeedsInBrowser, 150);
                            TvHomeChannels.refreshNow(this);
                            showMessage("Запущено обновление каналов Android TV");
                        } else {
                            new AlertDialog.Builder(this)
                                    .setTitle("Очистить данные каналов?")
                                    .setMessage("Будут удалены каналы и программы Кинозал ТВ с главного экрана Android TV. Настройки приложения и кэш раздач останутся.")
                                    .setNegativeButton("Отмена", null)
                                    .setPositiveButton("Очистить", (d, w) -> {
                                        TvHomeChannels.clearChannelData(this);
                                        showMessage("Данные каналов очищаются");
                                    }).show();
                        }
                    }).show();
        });
        aboutButton.setOnClickListener(v -> showAbout());

        settingsDialog = new AlertDialog.Builder(this).setView(page).create();
        settingsDialog.show();
        if (settingsDialog.getWindow() != null) {
            settingsDialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            settingsDialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private Button settingsPillButton(String title) {
        Button b = button(title);
        b.setTextSize(fontSize(13));
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        b.setPadding(dp(12), 0, dp(8), 0);
        return b;
    }

    private void showCloudSyncSettings() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(12), dp(18), dp(10));
        panel.setBackgroundColor(BG);

        TextView intro = text("Введите серийный номер Plus, чтобы активировать устройство и синхронизировать избранное и историю просмотров.", 14, Color.LTGRAY, false);
        panel.addView(intro);

        EditText code = new EditText(this);
        code.setSingleLine(true);
        code.setHint("Серийный номер");
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        styleSettingsEdit(code);
        LinearLayout.LayoutParams codeParams = new LinearLayout.LayoutParams(-1, dp(48));
        codeParams.topMargin = dp(10);
        panel.addView(code, codeParams);

        LinearLayout codeActions = new LinearLayout(this);
        codeActions.setOrientation(LinearLayout.HORIZONTAL);
        Button paste = settingsPillButton("Вставить из буфера");
        Button activate = settingsPillButton("Активировать");
        codeActions.addView(paste, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams activateParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        activateParams.leftMargin = dp(8);
        codeActions.addView(activate, activateParams);
        LinearLayout.LayoutParams codeActionsParams = new LinearLayout.LayoutParams(-1, dp(48));
        codeActionsParams.topMargin = dp(8);
        panel.addView(codeActions, codeActionsParams);

        TextView activationTitle = text("АКТИВАЦИЯ", 13, GOLD, true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
        titleParams.topMargin = dp(14);
        panel.addView(activationTitle, titleParams);
        TextView activationState = text("Статус: " + (CloudSyncManager.isActivated(this)
                ? "проверяем лицензию…" : "не активировано"), 14, TEAL, false);
        panel.addView(activationState);
        TextView devicesState = text("Устройства: загрузка…", 13, Color.LTGRAY, false);
        LinearLayout.LayoutParams devicesStateParams = new LinearLayout.LayoutParams(-1, -2);
        devicesStateParams.topMargin = dp(4);
        panel.addView(devicesState, devicesStateParams);
        LinearLayout devicesList = new LinearLayout(this);
        devicesList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams devicesListParams = new LinearLayout.LayoutParams(-1, -2);
        devicesListParams.topMargin = dp(6);
        panel.addView(devicesList, devicesListParams);

        TextView syncTitle = text("СИНХРОНИЗАЦИЯ", 13, GOLD, true);
        LinearLayout.LayoutParams syncTitleParams = new LinearLayout.LayoutParams(-1, -2);
        syncTitleParams.topMargin = dp(16);
        panel.addView(syncTitle, syncTitleParams);
        TextView syncState = text("Статус: " + CloudSyncManager.status(this), 14, TEAL, false);
        panel.addView(syncState);
        Button sync = settingsPillButton("Синхронизировать");
        LinearLayout.LayoutParams syncParams = new LinearLayout.LayoutParams(-1, dp(46));
        syncParams.topMargin = dp(8);
        panel.addView(sync, syncParams);

        // The device list can grow beyond the visible dialog height. Keep the
        // entire activation flow scrollable so DPAD users can reach Sync.
        ScrollView activationScroll = new ScrollView(this);
        activationScroll.setFillViewport(false);
        activationScroll.setClipToPadding(false);
        activationScroll.setVerticalScrollBarEnabled(true);
        activationScroll.addView(panel, new ScrollView.LayoutParams(-1, -2));

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Активация и синхронизация")
                .setView(activationScroll).setNegativeButton("Закрыть", null).create();

        final Runnable[] refreshDevices = new Runnable[1];
        refreshDevices[0] = () -> {
            if (!CloudSyncManager.isActivated(this)) {
                activationState.setText("Статус: не активировано");
                devicesState.setText("Устройства: лицензия не активирована");
                devicesList.removeAllViews();
                return;
            }
            devicesState.setText("Устройства: обновление списка…");
            executeSafely(io, () -> {
                try {
                    org.json.JSONObject info = CloudSyncManager.licenseInfo(this);
                    org.json.JSONArray devices = CloudSyncManager.devices(this);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        String licenseStatus = info.optString("status", "");
                        String licensePlan = info.optString("plan", "");
                        boolean plusActive = "active".equalsIgnoreCase(licenseStatus)
                                && ("plus_lifetime".equalsIgnoreCase(licensePlan)
                                || "owner".equalsIgnoreCase(licensePlan));
                        activationState.setText(plusActive
                                ? "Статус: Plus активен"
                                : "Статус: устройство активировано, Plus не активен");
                        int active = info.optInt("active_devices", devices.length());
                        int limit = info.optInt("device_limit", 0);
                        devicesState.setText("Доступно устройств: " + active + " из " + limit
                                + " (свободно: " + Math.max(0, limit - active) + ")");
                        devicesList.removeAllViews();
                        for (int i = 0; i < devices.length(); i++) {
                            org.json.JSONObject device = devices.optJSONObject(i);
                            if (device == null) continue;
                            String id = device.optString("id", "");
                            String label = device.optString("device_label", "Устройство");
                            boolean current = device.optBoolean("current", false);
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(dp(8), dp(3), 0, dp(3));
                            TextView name = text(label + (current ? " (это устройство)" : ""),
                                    12, current ? GOLD : Color.LTGRAY, current);
                            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
                            if (!id.isEmpty()) {
                                Button remove = settingsPillButton(current ? "Удалить это" : "Удалить");
                                remove.setTextSize(fontSize(10));
                                row.addView(remove, new LinearLayout.LayoutParams(dp(current ? 104 : 88), dp(38)));
                                remove.setOnClickListener(v -> new AlertDialog.Builder(MainActivity.this)
                                        .setTitle(current ? "Отключить это устройство?" : "Удалить устройство?")
                                        .setMessage(current
                                                ? "Это устройство будет удалено из лицензии, синхронизация отключится, а Plus на этом устройстве перестанет действовать. Локальные избранное и история останутся на устройстве."
                                                : "Устройство «" + label + "» больше не сможет синхронизироваться.")
                                        .setNegativeButton("Отмена", null)
                                        .setPositiveButton(current ? "Отключить" : "Удалить", (d, which) -> {
                                            remove.setEnabled(false);
                                            executeSafely(io, () -> {
                                                try {
                                                    if (current) {
                                                        CloudSyncManager.deactivateCurrentDevice(MainActivity.this, id);
                                                        runOnUiThread(() -> {
                                                            PlusAccess.refresh(MainActivity.this, () -> onPlusEntitlementsUpdated());
                                                            syncState.setText("Статус: синхронизация отключена");
                                                            showMessage("Это устройство удалено из лицензии");
                                                            refreshDevices[0].run();
                                                        });
                                                    } else {
                                                        CloudSyncManager.removeDevice(MainActivity.this, id);
                                                        runOnUiThread(() -> {
                                                            showMessage("Устройство удалено");
                                                            refreshDevices[0].run();
                                                        });
                                                    }
                                                } catch (Exception e) {
                                                    String error = safe(e.getMessage());
                                                    runOnUiThread(() -> {
                                                        remove.setEnabled(true);
                                                        showMessage("Не удалось удалить устройство: " + error);
                                                    });
                                                }
                                            });
                                        }).show());
                            }
                            devicesList.addView(row);
                        }
                    });
                } catch (Exception e) {
                    String error = safe(e.getMessage());
                    boolean tokenInvalid = "license_not_found".equalsIgnoreCase(error);
                    runOnUiThread(() -> {
                        activationState.setText(tokenInvalid
                                ? "Статус: требуется восстановить токен устройства"
                                : "Статус: устройство активировано, сервер недоступен");
                        devicesState.setText(tokenInvalid
                                ? "Введите тот же серийный номер и нажмите «Активировать» — доступ будет восстановлен"
                                : "Не удалось загрузить список устройств: " + error);
                    });
                }
            });
        };

        dialog.setOnDismissListener(ignored -> {
            if (!plusSettingsRefreshPending) return;
            plusSettingsRefreshPending = false;
            if (settingsDialog != null && settingsDialog.isShowing()) {
                settingsDialog.dismiss();
                settingsDialog = null;
                showSettings();
            }
        });
        paste.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null && clipboard.hasPrimaryClip()
                    && clipboard.getPrimaryClip().getItemCount() > 0) {
                CharSequence value = clipboard.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (value != null) code.setText(value.toString().trim());
                else showMessage("В буфере обмена нет текста");
            } else showMessage("Буфер обмена пуст");
        });
        activate.setOnClickListener(v -> {
            String serial = code.getText().toString().trim();
            if (serial.isEmpty()) {
                showMessage("Введите серийный номер или вставьте его из буфера");
                code.requestFocus();
                return;
            }
            activate.setEnabled(false);
            activationState.setText("Статус: выполняется активация…");
            executeSafely(io, () -> {
                try {
                    CloudSyncManager.activate(this, serial);
                    runOnUiThread(() -> {
                        PlusAccess.refresh(MainActivity.this, () -> {
                            plusSettingsRefreshPending = dialog.isShowing();
                            onPlusEntitlementsUpdated();
                        });
                        activate.setEnabled(true);
                        activationState.setText("Статус: активирована");
                        showMessage("Устройство активировано");
                        CloudSyncScheduler.ensureScheduled(MainActivity.this);
                        scheduleCloudSync();
                        refreshDevices[0].run();
                    });
                } catch (Exception e) {
                    String error = safe(e.getMessage());
                    runOnUiThread(() -> {
                        activate.setEnabled(true);
                        activationState.setText("Статус: ошибка активации");
                        showMessage("Не удалось активировать: " + error);
                    });
                }
            });
        });
        sync.setFocusable(true);
        sync.setFocusableInTouchMode(false);
        sync.setOnFocusChangeListener((view, focused) -> {
            if (focused) activationScroll.post(() -> {
                android.graphics.Rect visible = new android.graphics.Rect();
                sync.getDrawingRect(visible);
                activationScroll.requestChildRectangleOnScreen(sync, visible, true);
            });
        });
        sync.setOnClickListener(v -> {
            if (!CloudSyncManager.isActivated(this)) {
                showMessage("Сначала активируйте устройство");
                return;
            }
            sync.setEnabled(false);
            syncState.setText("Статус: синхронизация выполняется…");
            executeSafely(io, () -> {
                try {
                    CloudSyncManager.sync(this);
                    // Cloud sync can add or remove local items from another device.
                    // Refresh launcher channels from the just-merged local snapshot.
                    TvHomeChannels.refreshFavorites(MainActivity.this);
                    TvHomeChannels.refreshContinue(MainActivity.this);
                    runOnUiThread(() -> {
                        sync.setEnabled(true);
                        syncState.setText("Статус: синхронизировано");
                        if ("local:favorites".equals(currentPath)) showFavorites();
                        else if ("local:recently-viewed".equals(currentPath)) showRecentlyViewed();
                        showMessage("Избранное и история синхронизированы");
                        refreshDevices[0].run();
                    });
                } catch (Exception e) {
                    String error = safe(e.getMessage());
                    runOnUiThread(() -> {
                        sync.setEnabled(true);
                        syncState.setText("Статус: ошибка синхронизации");
                        showMessage("Синхронизация не выполнена: " + error);
                    });
                }
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(680),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    Math.min(getResources().getDisplayMetrics().heightPixels - dp(60), dp(620)));
        }
        if (CloudSyncManager.isActivated(this)) refreshDevices[0].run();
        else {
            activationState.setText("Статус: не активировано");
            devicesState.setText("Устройства: требуется активация");
        }
        // Revalidate cached Plus rights whenever this screen is opened. If the
        // device has no activation token, PlusAccess clears stale local rights;
        // if the server is temporarily unreachable, its bounded offline grace
        // policy remains in effect.
        PlusAccess.refresh(this, () -> {
            plusSettingsRefreshPending = dialog.isShowing();
            onPlusEntitlementsUpdated();
        });
    }

    private void scheduleCloudSync() {
        // Local edits and Activity starts are coalesced into one delayed request.
        // The explicit "Синхронизировать сейчас" button still performs an immediate sync.
        CloudSyncScheduler.scheduleSoon(this);
    }

    private void showTorrServeSettings() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(12), dp(18), dp(10));
        panel.setBackgroundColor(BG);
        torrServeAddressField = new EditText(this);
        torrServeAddressField.setSingleLine(true);
        torrServeAddressField.setText(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString("torrserve_url", "http://localhost:8090"));
        torrServeAddressField.setHint("http://адрес:8090");
        styleSettingsEdit(torrServeAddressField);
        panel.addView(torrServeAddressField, new LinearLayout.LayoutParams(-1, dp(46)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, -2);
        actionsParams.topMargin = dp(10);
        Button save = settingsPillButton("Сохранить");
        Button test = settingsPillButton("Проверить соединение");
        Button clear = settingsPillButton("Очистить");
        actions.addView(save, new LinearLayout.LayoutParams(0, dp(46), 1f));
        LinearLayout.LayoutParams testParams = new LinearLayout.LayoutParams(0, dp(46), 1.35f);
        testParams.leftMargin = dp(8);
        actions.addView(test, testParams);
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(0, dp(46), 0.85f);
        clearParams.leftMargin = dp(8);
        actions.addView(clear, clearParams);
        panel.addView(actions, actionsParams);
        clear.setOnClickListener(v -> torrServeAddressField.setText(""));

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("TorrServe")
                .setView(panel).create();
        save.setOnClickListener(v -> {
            String value = torrServeAddressField.getText().toString().trim().replaceAll("/+$", "");
            if (!value.isEmpty() && !validJackettBase(value)) {
                showMessage("Укажите адрес с http:// или https://");
                return;
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("torrserve_url", value).apply();
            showMessage("Адрес TorrServe сохранён");
        });
        test.setOnClickListener(v -> checkTorrServeConnection());
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(680),
                    getResources().getDisplayMetrics().widthPixels - dp(48)), -2);
        }
    }

    private void checkTorrServeConnection() {
        String base = torrServeAddressField == null ? "" : torrServeAddressField.getText().toString()
                .trim().replaceAll("/+$", "");
        if (base.isEmpty() || !validJackettBase(base)) {
            showMessage("Укажите корректный адрес TorrServe");
            return;
        }
        showMessage("Проверяем соединение с TorrServe…");
        executeSafely(io, () -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(base + "/echo").openConnection();
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(10000);
                connection.setRequestMethod("GET");
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new java.io.IOException("HTTP " + code);
                runOnUiThread(() -> showMessage("Соединение с TorrServe установлено"));
            } catch (Exception e) {
                String error = safe(e.getMessage());
                runOnUiThread(() -> showMessage("Не удалось подключиться к TorrServe: " + error));
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void confirmClearCache() {
        new AlertDialog.Builder(this)
                .setTitle("Очистить кэш?")
                .setMessage("Будут удалены сохранённые главная и подборки, кэш страниц и изображений. Авторизация, избранное, история и настройки останутся без изменений.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Очистить", (dialog, which) -> {
                    showMessage("Очищаем кэш…");
                    executeSafely(io, () -> {
                        if (diskCache != null) diskCache.clear();
                        boolean homeModelDeleted = homeModelFile().delete();
                        boolean collectionsModelDeleted = collectionsModelFile().delete();
                        FeedDiagnostics.log(getApplicationContext(), "all", "CACHE_CLEAR",
                                "diskCache=cleared, homeModelDeleted=" + homeModelDeleted
                                        + ", collectionsModelDeleted=" + collectionsModelDeleted);
                        runOnUiThread(() -> {
                            pageCache.clear();
                            if (decodedImageCache != null) decodedImageCache.evictAll();
                            homeSectionsMemory.clear();
                            collectionsSectionsMemory.clear();
                            homeCacheDisplayed = false;
                            homeCacheLoadFinished = true;
                            initialHomeFetchPending = false;
                            collectionsLoadedOnce = false;
                            if (activityBrowserSession.getWebView() != null) activityBrowserSession.getWebView().clearCache(true);
                            showMessage("Кэш главной и подборок очищен. Следующее открытие загрузит их заново.");
                        });
                    });
                })
                .show();
    }

    private void checkTorrServerViewingHistory() {
        String base = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString("torrserve_url", "http://localhost:8090").trim().replaceAll("/+$", "");
        if (base.isEmpty()) {
            showMessage("Сначала укажите адрес TorrServer в настройках.");
            return;
        }
        showMessage("Проверяем историю TorrServer…");
        executeSafely(io, () -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(base + "/viewed").openConnection();
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(10000);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setRequestProperty("Accept", "application/json");
                byte[] payload = "{\"action\":\"list\"}".getBytes(StandardCharsets.UTF_8);
                try (java.io.OutputStream out = connection.getOutputStream()) { out.write(payload); }
                int code = connection.getResponseCode();
                java.io.InputStream stream = code >= 200 && code < 300
                        ? connection.getInputStream() : connection.getErrorStream();
                StringBuilder body = new StringBuilder();
                if (stream != null) {
                    try (java.io.BufferedReader reader = new java.io.BufferedReader(
                            new java.io.InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) body.append(line);
                    }
                }
                if (code < 200 || code >= 300)
                    throw new java.io.IOException("/viewed: HTTP " + code + " "
                            + body.toString().substring(0, Math.min(180, body.length())));
                org.json.JSONArray entries = new org.json.JSONArray(body.toString());
                final String report = "API /viewed: доступен\n"
                        + "Записей в истории TorrServer: " + entries.length()
                        + "\n\nПроверяется только список истории. Временные позиции воспроизведения "
                        + "не используются.";
                runOnUiThread(() -> new AlertDialog.Builder(this)
                        .setTitle("История TorrServer").setMessage(report)
                        .setPositiveButton("Закрыть", null).show());
            } catch (Exception e) {
                final String report = "Не удалось прочитать историю TorrServer: " + safe(e.getMessage())
                        + "\n\nПроверьте адрес, доступность сервера и авторизацию API.";
                runOnUiThread(() -> new AlertDialog.Builder(this)
                        .setTitle("История TorrServer").setMessage(report)
                        .setPositiveButton("Закрыть", null).show());
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void addSettingsSection(LinearLayout parent, String title) {
        TextView label = text(title, 13, TEAL, true);
        label.setPadding(dp(4), dp(12), dp(4), dp(5));
        parent.addView(label);
        View line = new View(this);
        line.setBackgroundColor(Color.rgb(65, 70, 74));
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private Button addSettingsAction(LinearLayout parent, String title, Runnable action) {
        Button button = button(title);
        button.setTextSize(fontSize(13));
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        button.setPadding(dp(10), 0, dp(8), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(44));
        params.topMargin = dp(5);
        parent.addView(button, params);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void styleSettingsEdit(EditText field) {
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(TEAL);
        field.setTextSize(fontSize(13));
        field.setPadding(dp(10), dp(5), dp(10), dp(5));
        field.setBackground(shape(PANEL, TEAL));
    }

    private void chooseStartupSource() {
        List<String> labels = new ArrayList<>();
        List<String> values = new ArrayList<>();
        labels.add("Главная (Новинки и топы)"); values.add("home");
        labels.add("Подборки"); values.add("collections");
        if (PlusAccess.hasFeature(this, "afisha")) {
            labels.add("Афиша"); values.add("afisha");
        }
        labels.add("Все раздачи"); values.add("browse.php");
        labels.add("Все фильмы"); values.add("browse.php?c=1002");
        labels.add("Все сериалы"); values.add("browse.php?c=1001");
        labels.add("Зарубежные сериалы"); values.add("browse.php?c=46");
        labels.add("Российские сериалы"); values.add("browse.php?c=45");

        String[] labelArray = labels.toArray(new String[0]);
        String[] valueArray = values.toArray(new String[0]);
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString("startup_source", "home");
        int selected = 0;
        for (int i = 0; i < valueArray.length; i++) {
            if (valueArray[i].equals(saved)) { selected = i; break; }
        }
        new AlertDialog.Builder(this).setTitle("Открывать при запуске")
                .setSingleChoiceItems(labelArray, selected, (d, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString("startup_source", valueArray[which])
                            .putBoolean("startup_source_user_set", true).apply();
                    d.dismiss();
                    showMessage("Стартовый раздел сохранён");
                }).setNegativeButton("Отмена", null).show();
    }

    private org.json.JSONObject buildUserBackup() throws Exception {
        org.json.JSONObject root = new org.json.JSONObject();
        root.put("format", "kinozal-client-backup");
        root.put("version", 1);
        root.put("created", System.currentTimeMillis());
        org.json.JSONObject app = new org.json.JSONObject();
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String[] keys = {FAVORITES_KEY, RECENTLY_VIEWED_KEY, SEARCH_HISTORY_KEY,
                "mirror", "startup_source", "torrserve_url"};
        for (String key : keys) if (prefs.contains(key)) app.put(key, prefs.getAll().get(key));
        app.put("advanced_search_presets", loadAdvancedSearchPresets().toString());
        root.put("app", app);
        org.json.JSONObject jackett = new org.json.JSONObject();
        for (java.util.Map.Entry<String, ?> entry :
                getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE).getAll().entrySet())
            jackett.put(entry.getKey(), entry.getValue());
        root.put("jackett", jackett);
        Socks5ProxyBridge.Settings proxy = socks5Bridge.getSettings();
        org.json.JSONObject socks = new org.json.JSONObject();
        socks.put("enabled", proxy.enabled);
        socks.put("host", proxy.host);
        socks.put("port", proxy.port);
        socks.put("username", proxy.username);
        root.put("socks5", socks);
        return root;
    }

    private void exportUserBackup() {
        if (!requirePlusFeature("backup")) return;
        try {
            String json = buildUserBackup().toString(2);
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, "kinozal-client-backup.json");
            pendingBackupJson = json;
            startActivityForResult(intent, REQUEST_BACKUP_EXPORT);
        } catch (Exception e) { showMessage("Не удалось подготовить копию: " + safe(e.getMessage())); }
    }

    private String pendingBackupJson;

    private void importUserBackup() {
        if (!requirePlusFeature("backup")) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQUEST_BACKUP_IMPORT);
    }

    private void writeBackupToUri(Uri uri) {
        try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new java.io.IOException("Не удалось открыть файл");
            out.write((pendingBackupJson == null ? "" : pendingBackupJson).getBytes(StandardCharsets.UTF_8));
            out.flush();
            pendingBackupJson = null;
            showMessage("Резервная копия сохранена");
        } catch (Exception e) { showMessage("Ошибка сохранения копии: " + safe(e.getMessage())); }
    }

    private void restoreBackupFromUri(Uri uri) {
        try (java.io.InputStream in = getContentResolver().openInputStream(uri);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            if (in == null) throw new java.io.IOException("Не удалось открыть файл");
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            org.json.JSONObject root = new org.json.JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            if (!"kinozal-client-backup".equals(root.optString("format"))
                    || root.optInt("version") != 1) throw new IllegalArgumentException("Неподдерживаемый формат копии");
            org.json.JSONObject app = root.optJSONObject("app");
            if (app != null) {
                android.content.SharedPreferences.Editor editor = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                String[] keys = {FAVORITES_KEY, RECENTLY_VIEWED_KEY, SEARCH_HISTORY_KEY,
                        "mirror", "startup_source", "torrserve_url"};
                for (String key : keys) if (app.has(key)) {
                    Object value = app.get(key);
                    if (value instanceof String) editor.putString(key, (String)value);
                }
                editor.commit();
                if (app.has("advanced_search_presets")) {
                    Object savedPresets = app.get("advanced_search_presets");
                    org.json.JSONArray importedPresets = savedPresets instanceof org.json.JSONArray
                            ? (org.json.JSONArray) savedPresets
                            : new org.json.JSONArray(String.valueOf(savedPresets));
                    if (!saveAdvancedSearchPresets(importedPresets))
                        throw new java.io.IOException("Не удалось восстановить пресеты");
                }
                mirror = getSharedPreferences(PREFS, MODE_PRIVATE).getString("mirror", MIRRORS[0]);
                client.setMirror(mirror);
            }
            org.json.JSONObject jackett = root.optJSONObject("jackett");
            if (jackett != null) {
                android.content.SharedPreferences.Editor editor = getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE).edit();
                java.util.Iterator<String> keys = jackett.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    Object value = jackett.get(key);
                    if (value instanceof String) editor.putString(key, (String)value);
                }
                editor.apply();
            }
            org.json.JSONObject socks = root.optJSONObject("socks5");
            if (socks != null) {
                // The SOCKS password is intentionally not exported. Restore the
                // endpoint disabled; the user re-enters the password before enabling.
                String host = socks.optString("host", "");
                int port = socks.optInt("port", 1080);
                String user = socks.optString("username", "");
                socks5Bridge.saveSettings(false, host, port, user, "");
                showMessage("Данные восстановлены. Введите пароль SOCKS5 и включите прокси в настройках.");
            } else showMessage("Резервная копия восстановлена");
        } catch (Exception e) { showMessage("Не удалось восстановить копию: " + safe(e.getMessage())); }
    }

    private void showUpdateSettings() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(14), dp(18), dp(10));
        panel.setBackgroundColor(BG);

        Button checkButton = settingsPillButton("Проверить обновление");
        Button automaticButton = settingsPillButton("");
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-1, dp(48));
        panel.addView(checkButton, buttonParams);
        LinearLayout.LayoutParams automaticParams = new LinearLayout.LayoutParams(-1, dp(48));
        automaticParams.topMargin = dp(10);
        panel.addView(automaticButton, automaticParams);

        Runnable updateAutomaticLabel = () -> automaticButton.setText(
                "Проверка при запуске: "
                        + (UpdateManager.isAutomaticCheckEnabled(this) ? "Вкл." : "Выкл."));
        updateAutomaticLabel.run();

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Обновления")
                .setView(panel)
                .setPositiveButton("Закрыть", null)
                .create();
        dialog.setOnShowListener(d -> {
            checkButton.setOnClickListener(v -> {
                dialog.dismiss();
                new UpdateManager(this).check();
            });
            automaticButton.setOnClickListener(v -> {
                boolean enabled = !UpdateManager.isAutomaticCheckEnabled(this);
                UpdateManager.setAutomaticCheckEnabled(this, enabled);
                updateAutomaticLabel.run();
                showMessage(enabled
                        ? "Автоматическая проверка обновлений включена"
                        : "Автоматическая проверка обновлений отключена");
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(520),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private String buildUnifiedDiagnosticsReport() {
        StringBuilder report = new StringBuilder(32768);
        report.append("Kinozal ТВ — общий диагностический отчёт\n")
                .append("Дата: ").append(new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT)
                        .format(new java.util.Date())).append('\n')
                .append("Версия: ").append(BuildConfig.VERSION_NAME).append('\n')
                .append("Android: ").append(android.os.Build.VERSION.RELEASE)
                .append(" (SDK ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
                .append("Устройство: ").append(android.os.Build.MANUFACTURER).append(' ')
                .append(android.os.Build.MODEL).append('\n')
                .append("ABI: ").append(java.util.Arrays.toString(android.os.Build.SUPPORTED_ABIS))
                .append("\nПамять heap: ")
                .append((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576L)
                .append(" / ").append(Runtime.getRuntime().maxMemory() / 1048576L)
                .append(" MB\n\n");
        appendDiagnosticSection(report, "ЗАВИСАНИЯ И ПРОИЗВОДИТЕЛЬНОСТЬ",
                RuntimeDiagnostics.read(this));
        appendDiagnosticSection(report, "АВТОРИЗАЦИЯ И CLOUDFLARE",
                AuthDiagnostics.read(this));
        appendDiagnosticSection(report, "ЗАГРУЗКА КАТАЛОГА И ЛЕНТ",
                FeedDiagnostics.read(this));
        appendDiagnosticSection(report, "ПОСЛЕДНИЙ СБОЙ ПРИЛОЖЕНИЯ",
                CrashDiagnostics.read(this));
        appendDiagnosticSection(report, "PLUS / СИНХРОНИЗАЦИЯ (ТЕХНИЧЕСКИЕ СОБЫТИЯ)",
                PlusDiagnostics.describe(this));
        report.append("\nКонец отчёта. Пароли, cookies и токены авторизации не должны включаться.");
        return report.toString();
    }

    private void appendDiagnosticSection(StringBuilder report, String title, String content) {
        report.append("\n\n========== ").append(title).append(" ==========\n");
        if (content == null || content.trim().isEmpty()) report.append("Нет записей.\n");
        else report.append(content.trim()).append('\n');
    }

    private void showUnifiedDiagnostics() {
        String report = buildUnifiedDiagnosticsReport();

        // Use the same full-panel dialog layout as the Cloudflare window.
        // Actions live outside the report ScrollView and therefore never scroll away.
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(14), dp(18), dp(14));
        panel.setBackground(new android.graphics.drawable.ColorDrawable(BG));

        TextView title = text("Общая диагностика", 20, Color.WHITE, true);
        title.setPadding(dp(2), dp(2), dp(2), dp(8));
        panel.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView description = text(
                "Отчёт объединяет зависания, авторизацию, Cloudflare, загрузку каталога и ошибки приложения. Перед отправкой проверьте содержимое.",
                14, Color.LTGRAY, false);
        description.setPadding(dp(2), 0, dp(2), dp(10));
        panel.addView(description, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        TextView content = text(report, 11, Color.WHITE, false);
        content.setTextIsSelectable(true);
        content.setTypeface(Typeface.MONOSPACE);
        content.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollParams =
                new LinearLayout.LayoutParams(-1, 0, 1f);
        panel.addView(scroll, scrollParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(12), 0, 0);
        Button save = button("Сохранить");
        Button share = button("Поделиться");
        Button close = button("Закрыть");
        LinearLayout.LayoutParams actionParams =
                new LinearLayout.LayoutParams(0, dp(46), 1f);
        actions.addView(save, new LinearLayout.LayoutParams(0, dp(46), 1f));
        LinearLayout.LayoutParams shareParams =
                new LinearLayout.LayoutParams(0, dp(46), 1f);
        shareParams.leftMargin = dp(8);
        actions.addView(share, shareParams);
        LinearLayout.LayoutParams closeParams =
                new LinearLayout.LayoutParams(0, dp(46), 1f);
        closeParams.leftMargin = dp(8);
        actions.addView(close, closeParams);
        panel.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        AlertDialog dialog = new AlertDialog.Builder(this).setView(panel).create();
        save.setOnClickListener(v ->
                saveDiagnosticFile("kinozal_full_diagnostics.txt", report));
        share.setOnClickListener(v ->
                shareDiagnosticFile("kinozal_full_diagnostics.txt", report));
        close.setOnClickListener(v -> dialog.dismiss());

        dialog.setOnShowListener(d -> {
            if (dialog.getWindow() != null) {
                dialog.getWindow().setBackgroundDrawable(
                        new android.graphics.drawable.ColorDrawable(BG));
                int width = Math.min(dp(980),
                        getResources().getDisplayMetrics().widthPixels - dp(32));
                int height = Math.min(dp(700),
                        getResources().getDisplayMetrics().heightPixels - dp(48));
                dialog.getWindow().setLayout(width, height);
            }
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(
                    Math.min(dp(980), getResources().getDisplayMetrics().widthPixels - dp(32)),
                    Math.min(dp(700), getResources().getDisplayMetrics().heightPixels - dp(48)));
        }
    }

    private void showRuntimeDiagnostics() {
        String report = RuntimeDiagnostics.read(this);
        ScrollView scroll = new ScrollView(this);
        TextView content = text(report.isEmpty()
                ? "Диагностика пока пуста. Используйте приложение до зависания, затем откройте этот экран."
                : report, 11, Color.WHITE, false);
        content.setTextIsSelectable(true);
        content.setTypeface(Typeface.MONOSPACE);
        content.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Диагностика зависаний")
                .setView(scroll)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Сохранить в файл", null)
                .create();
        dialog.setOnShowListener(d -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            save.setEnabled(!report.isEmpty());
            save.setTextColor(GOLD);
            save.setOnClickListener(v -> saveDiagnosticFile(RuntimeDiagnostics.fileName(), report));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(900),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    Math.min(dp(680), getResources().getDisplayMetrics().heightPixels - dp(100)));
        }
    }

    private void showAuthDiagnostics() {
        String report = AuthDiagnostics.read(this);
        ScrollView scroll = new ScrollView(this);
        TextView content = text(report.isEmpty()
                ? "Событий авторизации пока нет. Используйте приложение, дождитесь сбоя входа или вернитесь в него после простоя."
                : report, 12, Color.WHITE, false);
        content.setTextIsSelectable(true);
        content.setTypeface(android.graphics.Typeface.MONOSPACE);
        content.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Диагностика авторизации")
                .setView(scroll)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Сохранить в файл", null)
                .create();
        dialog.setOnShowListener(d -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            save.setEnabled(!report.isEmpty());
            save.setTextColor(GOLD);
            save.setOnClickListener(v -> saveDiagnosticFile("kinozal_auth_diagnostics.txt", report));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(760),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    Math.min(dp(620), getResources().getDisplayMetrics().heightPixels - dp(100)));
        }
    }

    private void showManualFeedDiagnostic() {
        String[] choices = {
                "Главная — Топ раздач месяца",
                "Подборки — Netflix",
                "Главная — Новинки кино"
        };
        new AlertDialog.Builder(this)
                .setTitle("Проверить ленту сейчас")
                .setItems(choices, (dialog, which) -> {
                    String group;
                    int index;
                    String title;
                    if (which == 0) {
                        group = "home"; index = 1; title = "Топ раздач месяца";
                    } else if (which == 1) {
                        group = "collections"; index = 0; title = "Netflix";
                    } else {
                        group = "home"; index = 0; title = "Новинки кино";
                    }
                    FeedDiagnostics.log(this, group, "MANUAL_DIAGNOSTIC_REQUEST",
                            "user requested immediate refresh: " + title);
                    HomeFeedScheduler.refreshNow(getApplicationContext(), group, index);
                    showMessage("Запустил проверку «" + title
                            + "». Обычно результат появляется через 1–2 минуты. "
                            + "Откройте Настройки → Диагностика лент → Сохранить в файл.");
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private Uri saveDiagnosticFile(String fileName, String content) {
        try {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS + "/KTV");
            values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new java.io.IOException("Не удалось создать файл");
            try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException("Не удалось открыть файл");
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            android.content.ContentValues ready = new android.content.ContentValues();
            ready.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, ready, null, null);
            showMessage("Сохранено: Загрузки/KTV/" + fileName);
            return uri;
        } catch (Exception e) {
            showMessage("Не удалось сохранить диагностику: " + safe(e.getMessage()));
            return null;
        }
    }

    private void shareDiagnosticFile(String fileName, String content) {
        Uri uri = saveDiagnosticFile(fileName, content);
        if (uri == null) return;
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("text/plain");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.putExtra(Intent.EXTRA_SUBJECT, "Kinozal ТВ — общая диагностика");
            share.putExtra(Intent.EXTRA_TEXT, "Диагностический отчёт Kinozal ТВ во вложении.");
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(share, "Отправить диагностический отчёт"));
        } catch (Exception e) {
            showMessage("Файл сохранён в Загрузки/KTV, но меню отправки открыть не удалось.");
        }
    }

    private void exportFeedDiagnostics() {
        try {
            pendingFeedDiagnosticsExport = FeedDiagnostics.read(this);
            saveDiagnosticFile("kinozal_feed_diagnostics.txt",
                    pendingFeedDiagnosticsExport == null ? "" : pendingFeedDiagnosticsExport);
            pendingFeedDiagnosticsExport = null;
        } catch (Exception e) {
            showMessage("Не удалось сохранить диагностику: " + safe(e.getMessage()));
        }
    }

    private void writeFeedDiagnosticsToUri(Uri uri) {
        try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new java.io.IOException("Не удалось открыть файл");
            out.write((pendingFeedDiagnosticsExport == null ? "" : pendingFeedDiagnosticsExport)
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
            showMessage("Диагностика сохранена в файл");
        } catch (Exception e) {
            showMessage("Не удалось сохранить диагностику: " + safe(e.getMessage()));
        } finally {
            pendingFeedDiagnosticsExport = null;
        }
    }

    private void showTvChannelDiagnostics() {
        String report = TvHomeChannels.readDiagnostics(this);
        ScrollView scroll = new ScrollView(this);
        TextView content = text(report.isEmpty()
                ? "Диагностика каналов пока пуста. Нажмите «Обновить» в меню «Каналы Android TV»."
                : report, 12, Color.WHITE, false);
        content.setTextIsSelectable(true);
        content.setTypeface(android.graphics.Typeface.MONOSPACE);
        content.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(content);        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Диагностика каналов Android TV")
                .setView(scroll)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Сохранить", null)
                .create();
        dialog.setOnShowListener(d -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            save.setTextColor(GOLD);
            save.setEnabled(!report.isEmpty());
            save.setOnClickListener(v -> saveDiagnosticFile(
                    "kinozal_tv_channels_diagnostics.txt", report));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(760),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    Math.min(dp(620), getResources().getDisplayMetrics().heightPixels - dp(100)));
        }
    }
    private void showFeedDiagnostics() {
        String report = FeedDiagnostics.read(this);
        ScrollView scroll = new ScrollView(this);
        TextView content = text(report.isEmpty()
                ? "Диагностика лент пока пуста. Откройте Главную или Подборки и дождитесь завершения загрузки."
                : report, 12, Color.WHITE, false);
        content.setTextIsSelectable(true);
        content.setTypeface(android.graphics.Typeface.MONOSPACE);
        content.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(content);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Диагностика лент")
                .setView(scroll)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Сохранить в файл", null)
                .create();
        dialog.setOnShowListener(d -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            save.setEnabled(!report.isEmpty());
            save.setTextColor(GOLD);
            save.setOnClickListener(v -> exportFeedDiagnostics());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(760),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    Math.min(dp(620), getResources().getDisplayMetrics().heightPixels - dp(100)));
        }
    }

    private void loadExternalCountryInfo(TextView target) {
        target.setText("Страна подключения: определяется…");
        executeSafely(io, () -> {
            HttpURLConnection connection = null;
            try {
                Socks5ProxyBridge.Settings cfg = socks5Bridge.getSettings();
                Proxy route;
                if (cfg.enabled) {
                    if (!socks5Bridge.isRunning()) throw new IllegalStateException("SOCKS5 включён, но туннель не запущен");
                    route = socks5Bridge.localHttpProxy();
                } else route = Proxy.NO_PROXY;
                connection = (HttpURLConnection) new URL("https://ipwho.is/").openConnection(route);
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("User-Agent", "KinozalClient/0.5.13");
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new java.io.IOException("HTTP " + code);
                StringBuilder body = new StringBuilder();
                try (java.io.InputStream in = connection.getInputStream();
                     java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                    byte[] buffer = new byte[4096];
                    int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                    body.append(new String(out.toByteArray(), StandardCharsets.UTF_8));
                }
                org.json.JSONObject json = new org.json.JSONObject(body.toString());
                if (!json.optBoolean("success", false)) throw new java.io.IOException(json.optString("message", "Не удалось определить страну"));
                String country = json.optString("country", "не определена");
                runOnUiThread(() -> target.setText("Страна подключения: " + country));
            } catch (Exception e) {
                String message = "Страна подключения: не определена";
                runOnUiThread(() -> target.setText(message));
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void showAbout() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), dp(8));
        panel.setBackgroundColor(BG);

        TextView description = text(
                "Кинозал ТВ — приложение для удобного просмотра каталога Кинозал на Android и Android TV.",
                15, Color.WHITE, false);
        description.setLineSpacing(dp(3), 1f);
        panel.addView(description);

        final int linkColor = Color.rgb(0x9B, 0x2C, 0x0A);

        Button homepage = button("⌂   Домашняя страница");
        Button github = button("⌘   GitHub");
        for (Button action : new Button[]{homepage, github}) {
            // Use the same PANEL background, GOLD text and focus treatment
            // as the ordinary settings rows via button().
            action.setTextSize(14);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
            params.topMargin = dp(8);
            panel.addView(action, params);
        }
        homepage.setOnClickListener(v -> openAboutLink(
                "https://kinozal-tv.pages.dev/", "Не удалось открыть домашнюю страницу."));
        github.setOnClickListener(v -> openAboutLink(
                "https://github.com/Goblin-Mini/KinozalClient", "Не удалось открыть GitHub."));

        Button support = button("♥   Поддержать проект");
        // Keep the default settings-row appearance from button(). 
        support.setTextSize(14);
        LinearLayout.LayoutParams supportParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        supportParams.topMargin = dp(8);
        panel.addView(support, supportParams);        support.setOnClickListener(v -> openAboutLink(                "https://godonate.ru/@kinozal-tv", "Не удалось открыть страницу поддержки."));

        LinearLayout authorsRow = new LinearLayout(this);
        authorsRow.setOrientation(LinearLayout.HORIZONTAL);
        authorsRow.setGravity(Gravity.CENTER);
        authorsRow.setPadding(0, dp(12), 0, dp(2));
        TextView copyright = text("© ", 14, GOLD, true);
        authorsRow.addView(copyright);

        TextView goblinAuthor = text("GoblinMini", 14, linkColor, true);
        goblinAuthor.setFocusable(true);
        goblinAuthor.setOnClickListener(v -> openAboutLink(
                "https://4pda.to/forum/index.php?showuser=8382684",
                "Не удалось открыть страницу GoblinMini на 4PDA."));
        authorsRow.addView(goblinAuthor);

        TextView separator = text("  ·  ", 14, GOLD, false);
        authorsRow.addView(separator);

        TextView chatgptAuthor = text("ChatGPT", 14, linkColor, true);
        chatgptAuthor.setFocusable(true);
        chatgptAuthor.setOnClickListener(v -> openAboutLink(
                "https://chatgpt.com/", "Не удалось открыть ChatGPT."));
        authorsRow.addView(chatgptAuthor);
        panel.addView(authorsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog aboutDialog = new AlertDialog.Builder(this)
                .setTitle("О приложении")
                .setView(panel)
                .setPositiveButton("Закрыть", null)
                .create();
        aboutDialog.show();
        if (aboutDialog.getWindow() != null) {
            aboutDialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            aboutDialog.getWindow().setLayout(Math.min(dp(520),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        aboutDialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        github.setOnFocusChangeListener((v, focused) ->
                github.setTextColor(focused ? GOLD : linkColor));
        github.requestFocus();
    }

    private void openAboutLink(String url, String errorMessage) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            showMessage(errorMessage);
        }
    }

    private static final String JACKETT_PREFS = "jackett_settings";

    private String jackettPrimary() {
        return getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE)
                .getString("primary", "https://jac.red").trim();
    }

    private String jackettBackup() {
        return getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE)
                .getString("backup", "https://jr.maxvol.pro").trim();
    }

    private String jackettCustom() {
        return getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE)
                .getString("custom", "").trim();
    }

    private String jackettApiKey() {
        return getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE)
                .getString("apikey", "").trim();
    }

    private void showJackettSettings() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(10), dp(18), dp(8));
        panel.setBackgroundColor(BG);
        EditText primary = new EditText(this);
        EditText backup = new EditText(this);
        EditText custom = new EditText(this);
        EditText key = new EditText(this);
        EditText[] fields = {primary, backup, custom, key};
        String[] labels = {"Основной сервер", "Резервный сервер", "Свой сервер (необязательно)", "API Key"};
        String[] values = {jackettPrimary(), jackettBackup(), jackettCustom(), jackettApiKey()};
        TextView[] indicators = new TextView[3];
        Button[] checks = new Button[3];
        for (int i = 0; i < fields.length; i++) {
            TextView label = text(labels[i], 13, TEAL, true);
            label.setPadding(0, dp(5), 0, dp(2));
            panel.addView(label);
            EditText field = fields[i];
            field.setSingleLine(true);
            field.setText(values[i]);
            field.setTextColor(Color.WHITE);
            field.setHintTextColor(TEAL);
            field.setTextSize(fontSize(14));
            field.setPadding(dp(10), dp(7), dp(10), dp(7));
            field.setBackground(shape(PANEL, TEAL));
            if (i == 3) {
                field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                panel.addView(field, new LinearLayout.LayoutParams(-1, dp(44)));
            } else {
                final int index = i;
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.addView(field, new LinearLayout.LayoutParams(0, dp(44), 1f));
                Button check = settingsPillButton("Проверить");
                LinearLayout.LayoutParams checkParams =
                        new LinearLayout.LayoutParams(dp(112), dp(44));
                checkParams.leftMargin = dp(8);
                row.addView(check, checkParams);
                TextView result = text("—", 23, Color.LTGRAY, true);
                result.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams resultParams =
                        new LinearLayout.LayoutParams(dp(30), dp(44));
                resultParams.leftMargin = dp(4);
                row.addView(result, resultParams);
                panel.addView(row, new LinearLayout.LayoutParams(-1, dp(46)));
                indicators[index] = result;
                checks[index] = check;
                check.setOnClickListener(v -> checkJackettCustomServer(field, key, check, result));
            }
        }
        TextView note = text("Используется Torznab API. Для указанных публичных серверов API Key не требуется. Для своего сервера ключ можно оставить пустым или указать при необходимости.",
                12, Color.LTGRAY, false);
        note.setPadding(0, dp(8), 0, 0);
        panel.addView(note);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Поиск Jackett")
                .setView(panel)
                .setPositiveButton("Сохранить", null)
                .setNegativeButton("Отмена", null)
                .create();
        dialog.setOnShowListener(v -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                String p = primary.getText().toString().trim();
                String b = backup.getText().toString().trim();
                String c = custom.getText().toString().trim();
                if (!validJackettBase(p) || !validJackettBase(b)
                        || (!c.isEmpty() && !validJackettBase(c))) {
                    showMessage("Укажите корректные адреса серверов с http:// или https://");
                    return;
                }
                getSharedPreferences(JACKETT_PREFS, MODE_PRIVATE).edit()
                        .putString("primary", p.replaceAll("/+$", ""))
                        .putString("backup", b.replaceAll("/+$", ""))
                        .putString("custom", c.replaceAll("/+$", ""))
                        .putString("apikey", key.getText().toString().trim()).apply();
                dialog.dismiss();
                showMessage("Настройки Jackett сохранены");
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(820),
                    getResources().getDisplayMetrics().widthPixels - dp(48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void checkJackettCustomServer(EditText addressField, EditText keyField,
                                           Button checkButton, TextView resultView) {
        String base = addressField.getText().toString().trim().replaceAll("/+$", "");
        if (!validJackettBase(base)) {
            resultView.setText("✕");
            resultView.setTextColor(Color.RED);
            showMessage("Укажите корректный адрес сервера");
            return;
        }
        checkButton.setEnabled(false);
        resultView.setText("…");
        resultView.setTextColor(TEAL);
        String apiKey = keyField.getText().toString().trim();
        executeSafely(io, () -> {
            HttpURLConnection connection = null;
            boolean success = false;
            String error = "";
            try {
                String endpoint = base + "/api/v2.0/indexers/all/results/torznab/api?t=caps"
                        + (apiKey.isEmpty() ? "" : "&apikey=" + URLEncoder.encode(apiKey, "UTF-8"));
                connection = (HttpURLConnection) new URL(endpoint).openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(10000);
                connection.setRequestMethod("GET");
                int code = connection.getResponseCode();
                if (code >= 200 && code < 300) {
                    try (java.io.InputStream input = connection.getInputStream();
                         java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                        byte[] buffer = new byte[2048];
                        int read;
                        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                        String body = output.toString("UTF-8");
                        success = body.contains("<caps") || body.contains(":caps");
                        if (!success) error = "Ответ не похож на Torznab API";
                    }
                } else error = "HTTP " + code;
            } catch (Exception e) {
                error = safe(e.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
            final boolean passed = success;
            final String failure = error;
            runOnUiThread(() -> {
                checkButton.setEnabled(true);
                resultView.setText(passed ? "✓" : "✕");
                resultView.setTextColor(passed ? Color.GREEN : Color.RED);
                if (!passed) showMessage("Проверка сервера не пройдена: " + failure);
                else showMessage("Сервер Jackett доступен");
            });
        });
    }

    private boolean validJackettBase(String value) {
        try {
            Uri uri = Uri.parse(value);
            return ("https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null;
        } catch (Exception ignored) { return false; }
    }

    private void searchJackett(String query, String posterUrl) {
        String searchTitle = extractJackettSearchTitle(query);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));
        panel.setBackgroundColor(BG);
        TextView dialogTitle = text("Другие трекеры", 20, GOLD, true);
        dialogTitle.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        dialogTitle.setPadding(dp(4), dp(6), dp(4), dp(10));
        panel.addView(dialogTitle);
        TextView mainRelease = text(query == null ? "" : query.trim(), 16, Color.WHITE, true);
        mainRelease.setMaxLines(2);
        mainRelease.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mainRelease.setPadding(dp(4), dp(2), dp(4), dp(5));
        panel.addView(mainRelease);
        TextView status = text("Поиск по: " + searchTitle + "\nПодключение к Jackett…", 13, TEAL, false);
        status.setPadding(dp(4), 0, dp(4), dp(8));
        panel.addView(status);
        LinearLayout sortBar = new LinearLayout(this);
        sortBar.setGravity(Gravity.CENTER_VERTICAL);
        sortBar.setPadding(dp(4), dp(2), dp(4), dp(8));
        Button dateSort = button("Дата ↓");
        Button sizeSort = button("Размер");
        Button seedsSort = button("Сиды");
        Button[] sortButtons = {dateSort, sizeSort, seedsSort};
        for (Button b : sortButtons) {
            b.setTextSize(fontSize(12));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(38), 1f);
            bp.rightMargin = dp(5);
            sortBar.addView(b, bp);
        }
        panel.addView(sortBar);
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        AlertDialog dialog = new AlertDialog.Builder(this).setView(panel).create();
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        executeSafely(externalServicesIo, () -> {
            String[] servers = !jackettCustom().isEmpty()
                    ? new String[]{jackettCustom()}
                    : new String[]{jackettPrimary(), jackettBackup()};
            List<Element> found = new ArrayList<>();
            String used = null;
            String error = "Серверы не ответили";
            for (String server : servers) {
                try {
                    String encoded = URLEncoder.encode(searchTitle, "UTF-8");
                    String apiKey = jackettApiKey();
                    String endpoint = server.replaceAll("/+$", "")
                            + "/api/v2.0/indexers/all/results/torznab/api?"
                            + (apiKey.isEmpty() ? "" : "apikey=" + URLEncoder.encode(apiKey, "UTF-8") + "&")
                            + "t=search&q=" + encoded;
                    java.net.HttpURLConnection connection =
                            (java.net.HttpURLConnection) new java.net.URL(endpoint).openConnection();
                    connection.setConnectTimeout(9000);
                    connection.setReadTimeout(18000);
                    connection.setRequestMethod("GET");
                    connection.setRequestProperty("Accept", "application/xml, text/xml");
                    int code = connection.getResponseCode();
                    if (code < 200 || code >= 300) {
                        error = "HTTP " + code + " от " + server;
                        connection.disconnect();
                        continue;
                    }
                    java.io.InputStream input = connection.getInputStream();
                    StringBuilder xml = new StringBuilder();
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = input.read(buffer)) != -1)
                        xml.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
                    input.close();
                    connection.disconnect();
                    Document rss = Jsoup.parse(xml.toString(), "", org.jsoup.parser.Parser.xmlParser());
                    found = new ArrayList<>(rss.select("item"));
                    used = server;
                    break;
                } catch (Exception e) {
                    error = safe(e.getMessage());
                }
            }
            final List<Element> items = found;
            final String serverUsed = used;
            final String failure = error;
            runOnUiThread(() -> {
                results.removeAllViews();
                if (serverUsed == null) {
                    status.setText("Не удалось выполнить поиск. " + failure
                            + "\nПроверьте доступность сервера и адрес API.");
                    for (Button b : sortButtons) b.setVisibility(View.GONE);
                    return;
                }
                status.setText("Найдено: " + items.size() + " · " + serverUsed);
                if (items.isEmpty()) {
                    for (Button b : sortButtons) b.setVisibility(View.GONE);
                    results.addView(text("По этому названию ничего не найдено.", 14, Color.LTGRAY, false));
                    return;
                }
                final String[] sortKey = {"date"};
                final boolean[] descending = {true};
                Runnable render = () -> {
                    results.removeAllViews();
                    dateSort.setText("Дата" + ("date".equals(sortKey[0]) ? (descending[0] ? " ↓" : " ↑") : ""));
                    sizeSort.setText("Размер" + ("size".equals(sortKey[0]) ? (descending[0] ? " ↓" : " ↑") : ""));
                    seedsSort.setText("Сиды" + ("seeds".equals(sortKey[0]) ? (descending[0] ? " ↓" : " ↑") : ""));
                    List<Element> sorted = new ArrayList<>(items);
                    java.util.Collections.sort(sorted, (left, right) -> {
                        int cmp;
                        if ("size".equals(sortKey[0])) {
                            cmp = Double.compare(sizeValue(jackettAttribute(left, "size")),
                                    sizeValue(jackettAttribute(right, "size")));
                        } else if ("seeds".equals(sortKey[0])) {
                            cmp = Integer.compare(parseInt(jackettAttribute(left, "seeders")),
                                    parseInt(jackettAttribute(right, "seeders")));
                        } else {
                            cmp = Long.compare(jackettPubDateValue(left), jackettPubDateValue(right));
                        }
                        return descending[0] ? -cmp : cmp;
                    });
                    View firstResult = null;
                    for (Element item : sorted) {
                        String name = item.selectFirst("title") == null ? "Без названия" : item.selectFirst("title").text();
                        String size = jackettAttribute(item, "size");
                        if ("—".equals(size)) {
                            Element enclosure = item.selectFirst("enclosure");
                            if (enclosure != null) size = enclosure.attr("length");
                        }
                        size = JackettSizeFormatter.format(size);
                        String seeders = jackettAttribute(item, "seeders");
                        String peers = jackettAttribute(item, "peers");
                        String tracker = jackettAttribute(item, "jackettindexer");
                        if ("—".equals(tracker)) tracker = "";
                        Element link = item.selectFirst("link");
                        String target = link == null ? "" : link.text().trim();
                        if (target.isEmpty() && link != null) target = link.attr("href");
                        if (target.isEmpty()) {
                            Element enclosure = item.selectFirst("enclosure");
                            if (enclosure != null) target = enclosure.attr("url");
                        }
                        final String resultUrl = target;
                        LinearLayout row = new LinearLayout(this);
                        row.setOrientation(LinearLayout.VERTICAL);
                        row.setPadding(dp(14), dp(10), dp(14), dp(10));
                        row.setBackground(shape(PANEL, 0));
                        row.setFocusable(true);
                        row.setFocusableInTouchMode(true);
                        row.setClickable(true);
                        row.setOnFocusChangeListener((view, focused) ->
                                view.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
                        row.addView(text(name, 15, Color.WHITE, true));
                        String metaValue = (tracker.isEmpty() ? "" : tracker + "  ·  ")
                                + "Размер: " + size + "  ·  Сиды: " + seeders + "  ·  Пиры: " + peers;
                        android.text.SpannableString metaText = new android.text.SpannableString(metaValue);
                        if (!tracker.isEmpty()) metaText.setSpan(new android.text.style.ForegroundColorSpan(
                                Color.rgb(231, 186, 134)), 0, tracker.length(),
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        int seedsStart = metaValue.indexOf("Сиды:");
                        int seedsEnd = metaValue.indexOf("  ·  Пиры:");
                        if (seedsStart >= 0 && seedsEnd > seedsStart) metaText.setSpan(
                                new android.text.style.ForegroundColorSpan(TEAL), seedsStart, seedsEnd,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        int peersStart = metaValue.indexOf("Пиры:");
                        if (peersStart >= 0) metaText.setSpan(new android.text.style.ForegroundColorSpan(RED),
                                peersStart, metaValue.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        TextView meta = text("", 12, TEAL, false);
                        meta.setText(metaText);
                        meta.setPadding(0, dp(4), 0, 0);
                        row.addView(meta);
                        if (!resultUrl.isEmpty()) row.setOnClickListener(v -> {
                            try {
                                Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(resultUrl));
                                open.putExtra("poster", posterUrl == null ? "" : posterUrl);
                                open.putExtra("title", name);
                                startActivity(open);
                            } catch (Exception e) { showMessage("Не удалось открыть ссылку результата."); }
                        });
                        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
                        rowParams.bottomMargin = dp(6);
                        results.addView(row, rowParams);
                        if (firstResult == null && !resultUrl.isEmpty()) firstResult = row;
                    }
                    if (firstResult != null) {
                        View focusTarget = firstResult;
                        focusTarget.post(focusTarget::requestFocus);
                    }
                };
                for (int i = 0; i < sortButtons.length; i++) {
                    final String key = i == 0 ? "date" : i == 1 ? "size" : "seeds";
                    sortButtons[i].setOnClickListener(v -> {
                        if (key.equals(sortKey[0])) descending[0] = !descending[0];
                        else { sortKey[0] = key; descending[0] = true; }
                        render.run();
                    });
                }
                render.run();
            });
        });
    }

    private long jackettPubDateValue(Element item) {
        String value = item.selectFirst("pubDate") == null ? "" : item.selectFirst("pubDate").text().trim();
        if (value.isEmpty()) return 0L;
        String[] patterns = {"EEE, dd MMM yyyy HH:mm:ss Z", "dd MMM yyyy HH:mm:ss Z",
                "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd"};
        for (String pattern : patterns) {
            try {
                java.text.SimpleDateFormat format = new java.text.SimpleDateFormat(pattern, java.util.Locale.US);
                format.setLenient(true);
                return format.parse(value).getTime();
            } catch (Exception ignored) { }
        }
        return 0L;
    }

    private String extractJackettSearchTitle(String fullTitle) {
        if (fullTitle == null) return "";
        String value = fullTitle.trim();
        if (value.isEmpty()) return "";

        java.util.regex.Matcher yearMatcher =
                java.util.regex.Pattern.compile("(?<!\\d)(?:19|20)\\d{2}(?!\\d)").matcher(value);
        String year = yearMatcher.find() ? yearMatcher.group() : "";

        // Kinozal titles often use slash-separated fields:
        // Russian title / original title / year / audio / source / codec.
        // Only the first two title fields are candidates. Never turn release
        // metadata (WEB-DLRip, HEVC, 1080p, etc.) into the search query.
        String[] parts = value.split("/");
        String primaryTitle = parts.length > 0 ? parts[0].trim() : value;
        String title = primaryTitle;

        for (int i = 1; i < Math.min(parts.length, 3); i++) {
            String candidate = parts[i].trim().replaceAll("\\s+", " ");
            if (candidate.isEmpty()) continue;
            if (!candidate.matches("(?s).*[A-Za-zА-Яа-яЁё]{2,}.*")) continue;
            if (isJackettReleaseMetadata(candidate)) continue;
            title = candidate;
            break;
        }

        if (title.isEmpty()) title = primaryTitle.isEmpty() ? value : primaryTitle;
        if (!year.isEmpty() && !title.matches("(?s).*\\b" + year + "\\b.*")) {
            title = title + " " + year;
        }
        return title.replaceAll("\\s+", " ").trim();
    }

    private boolean isJackettReleaseMetadata(String value) {
        String normalized = value.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ").trim();
        if (normalized.isEmpty()) return true;
        return normalized.matches(".*\\b(hevc|h264|h265|x264|x265|av1|avc|"
                + "web dl|webdl|web rip|webrip|web d lrip|webdlrip|"
                + "bdrip|brrip|bd rip|hdrip|dvdrip|remux|"
                + "1080p|2160p|720p|480p|4k|8k|"
                + "hdr|sdr|imax|proper|repack|"
                + "aac|ac3|dts|ddp|truehd|atmos|"
                + "dub|sub|rus|eng|multi|"
                + "webrip|hdtv|pdtv|dsr|"
                + "ts|telesync|cam|telecine)\\b.*")
                || normalized.matches("^(ru|rus|eng|ukr|multi|dub|sub|db|ct)$");
    }

    private String jackettAttribute(Element item, String name) {
        if (item == null) return "—";
        Element direct = item.selectFirst(name);
        if (direct != null && !direct.text().trim().isEmpty()) return direct.text().trim();
        for (Element element : item.getAllElements()) {
            String tag = element.tagName().toLowerCase(java.util.Locale.ROOT);
            if (("attr".equals(tag) || tag.endsWith(":attr"))
                    && name.equalsIgnoreCase(element.attr("name"))) {
                String value = element.attr("value").trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "—";
    }

    private void addMenu(String icon, String label, Runnable action) {
        addMenu(icon, label, action, false);
    }

    private Button addMenu(String icon, String label, Runnable action, boolean premium) {

        String displayLabel = icon + "   " + label;
        Button b = button(displayLabel);
        b.setText(menuIconText(displayLabel));
        b.setText(menuIconText(displayLabel));
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        b.setTextSize(fontSize(14));
        b.setPadding(dp(14), 0, dp(8), 0);
        final String feature = "Избранное".equals(label) ? "favorites"
                : "Недавно смотрели".equals(label) ? "viewing_history"
                : "Афиша".equals(label) ? "afisha" : null;
        if (premium) {
            b.setTag("plus_menu_item");
            if (feature != null) registerPlusFeatureControl(b, feature);
        }
        b.setMaxLines(1);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(47));
        // Make the focused button frame 5dp narrower on the scrollbar side.
        p.rightMargin = dp(5);
        p.bottomMargin = dp(3);
        menuItems.addView(b, p);
        b.setOnClickListener(v -> {
            if (feature != null && !requirePlusFeature(feature)) return;
            action.run();
        });
        return b;
    }

    private void onPlusEntitlementsUpdated() {
        if (isFinishing() || isDestroyed()) return;
        refreshPlusFeatureControls();
        // Do not destroy and recreate an open torrent dialog from an asynchronous
        // entitlement callback. The card reads Plus gates when it is next opened;
        // rebuilding a live dialog can race its window attachment, DPAD focus,
        // poster loading and WebView prefetch callbacks.
        if (!plusSettingsRefreshPending && settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.dismiss();
            settingsDialog = null;
            showSettings();
        }
    }

    private void registerPlusFeatureControl(View view, String feature) {
        if (view == null || feature == null) return;
        plusFeatureControls.put(view, feature);
        updatePlusFeatureControl(view, feature);
    }

    private void updatePlusFeatureControl(View view, String feature) {
        boolean enabled = PlusAccess.hasFeature(this, feature);
        // Keep Plus controls reachable with the TV remote even when locked.
        // Their click handlers enforce the entitlement and show the upgrade message.
        view.setEnabled(true);
        view.setAlpha(enabled ? 1.0f : 0.42f);
        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
    }

    private void refreshPlusFeatureControls() {
        java.util.Iterator<java.util.Map.Entry<View, String>> iterator = plusFeatureControls.entrySet().iterator();
        while (iterator.hasNext()) {
            java.util.Map.Entry<View, String> entry = iterator.next();
            View view = entry.getKey();
            if (view == null || view.getParent() == null) { iterator.remove(); continue; }
            updatePlusFeatureControl(view, entry.getValue());
        }
    }

    private boolean requirePlusFeature(String feature) {
        if (PlusAccess.hasFeature(this, feature)) return true;
        showMessage("Доступно в Plus");
        return false;
    }

    private void focusSearch() { search.requestFocus(); }
    private void showMessage(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private void showPageLoading(String message) {
        // A thin activity indicator sits directly below the search field.
        progress.setVisibility(View.VISIBLE);
        list.removeAllViews();
        status.setText(message);
    }

    private void load(String path, String title) { load(path, title, (String) null); }

    /**
     * Restore an expired Kinozal session inside the existing WebView.
     * This preserves the browser's Cloudflare clearance and cookie attributes.
     */
    private void restoreExpiredSessionAndRetry(String path, String postBody,
            java.util.function.Consumer<String> callback) {
        AuthDiagnostics.log(this, "RESTORE_REQUEST", "path=" + path + ", restoreInProgress=" + autoSessionRestoreInProgress);
        if (autoSessionRestoreInProgress) {
            enqueueSessionRestoreRequest(path, postBody, callback);
            FeedDiagnostics.log(this, "auth", "SESSION_RESTORE_QUEUED",
                    "queuedRequests=" + sessionRestoreWaiters.size());
            return;
        }
        final String[] credentials = client.getSavedCredentials();
        if (credentials == null || credentials.length < 2
                || credentials[0] == null || credentials[0].trim().isEmpty()
                || credentials[1] == null || credentials[1].isEmpty()) {
            lastBrowserError = "Сессия Kinozal истекла. Откройте Настройки → Авторизация.";
            AuthDiagnostics.log(this, "RESTORE_NO_CREDENTIALS", "savedCredentials=false");
            callback.accept(null);
            return;
        }
        final WebView web = activityBrowserSession.getWebView();
        if (web == null) {
            lastBrowserError = "Браузерная сессия недоступна. Откройте Настройки → Авторизация.";
            AuthDiagnostics.log(this, "RESTORE_NO_WEBVIEW", "sessionWebView=null");
            callback.accept(null);
            return;
        }
        autoSessionRestoreInProgress = true;
        sessionRestoreFailed = false;
        status.setText("Сессия истекла. Повторный вход через браузер…");
        FeedDiagnostics.log(this, "auth", "SESSION_RESTORE_START",
                "transport=WebView, mirror=" + client.getMirror());
        AuthDiagnostics.log(this, "RESTORE_START", "transport=WebView, mirror=" + client.getMirror());

        browserRequestWatchdog.cancel();
        if (pendingBrowserCallback != null) {
            pendingBrowserCallback = null;
        }

        final long startedAt = android.os.SystemClock.elapsedRealtime();
        final boolean[] submitted = {false};
        final boolean[] verifyingProfile = {false};
        final boolean[] finished = {false};
        final Runnable[] poll = new Runnable[1];

        Runnable finishFailure = () -> {
            if (finished[0]) return;
            finished[0] = true;
            autoSessionRestoreInProgress = false;
            sessionRestoreFailed = true;
            String message = "Не удалось автоматически восстановить авторизацию. "
                    + "Проверьте логин и пароль в Настройки → Авторизация.";
            lastBrowserError = message;
            status.setText(message);
            updateSidebarLoginStatus(false);
            FeedDiagnostics.log(this, "auth", "SESSION_RESTORE_FAILED",
                    "durationMs=" + (android.os.SystemClock.elapsedRealtime() - startedAt)
                    + ", queuedRequests=" + sessionRestoreWaiters.size());
            AuthDiagnostics.log(this, "RESTORE_FAILED", "durationMs="
                    + (android.os.SystemClock.elapsedRealtime() - startedAt)
                    + ", queuedRequests=" + sessionRestoreWaiters.size() + ", reason=login_not_completed_or_challenge");
            callback.accept(null);
            runNextSessionRestoreWaiter();
        };

        poll[0] = () -> {
            if (finished[0] || isFinishing() || isDestroyed()) return;
            if (android.os.SystemClock.elapsedRealtime() - startedAt > 25000L) {
                finishFailure.run();
                return;
            }
            String script;
            if (!submitted[0]) {
                script = "(function(){try{var p=document.querySelector('input[type=password]');"
                        + "if(!p)return 'WAIT';var f=p.closest('form');"
                        + "var scope=f||p.parentElement&&p.parentElement.parentElement||document;"
                        + "var all=[].slice.call(scope.querySelectorAll('input'));"
                        + "var u=all.find(function(e){var t=(e.type||'text').toLowerCase();"
                        + "var n=((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+"
                        + "(e.getAttribute('autocomplete')||'')).toLowerCase();"
                        + "return e!==p&&!e.disabled&&t!=='search'&&['text','email'].indexOf(t)>=0&&"
                        + "(/login|user|name|nick|email/.test(n)||!n);});"
                        + "if(!u)return 'NO_USER_FIELD';"
                        + "function put(e,v){var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                        + "d.set.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));"
                        + "e.dispatchEvent(new Event('change',{bubbles:true}));}"
                        + "put(u," + org.json.JSONObject.quote(credentials[0]) + ");"
                        + "put(p," + org.json.JSONObject.quote(credentials[1]) + ");"
                        + "if(f){if(f.requestSubmit)f.requestSubmit();else f.submit();return 'SUBMITTED';}"
                        + "var b=scope.querySelector('input[type=submit],button[type=submit],button');"
                        + "if(b){b.click();return 'SUBMITTED';}return 'NO_SUBMIT';"
                        + "}catch(e){return 'ERROR';}})()";
                web.evaluateJavascript(script, value -> {
                    String result = value == null ? "" : value.replace("\"", "");
                    if (result.contains("SUBMITTED")) {
                        submitted[0] = true;
                        AuthDiagnostics.log(MainActivity.this, "LOGIN_FORM_SUBMITTED", "automatic browser form submit");
                    } else if (result.contains("NO_USER_FIELD") || result.contains("NO_SUBMIT")
                            || result.contains("ERROR")) {
                        AuthDiagnostics.log(MainActivity.this, "LOGIN_FORM_ERROR", "result=" + result);
                        finishFailure.run();
                    }
                    else browserHandler.postDelayed(poll[0], 350);
                });
                return;
            }
            web.evaluateJavascript("(function(){var p=document.querySelector('input[type=password]');"
                    + "var u=(location.href||'').toLowerCase();var challenge=document.querySelector('#challenge-form,.cf-challenge,iframe[src*=challenge],input[name=cf-turnstile-response]');"
                    + "var a=[].some.call(document.querySelectorAll('a[href]'),function(e){return (e.getAttribute('href')||'').toLowerCase().indexOf('logout.php?hash4u=')>=0;});"
                    + "return p||u.indexOf('login.php')>=0||u.indexOf('takelogin.php')>=0?'LOGIN':(challenge?'CHALLENGE':(a?'AUTHENTICATED':'OK'));})()", value -> {
                String result = value == null ? "" : value.replace("\"", "");
                if (result.contains("OK") && !verifyingProfile[0]) {
                    verifyingProfile[0] = true;
                    AuthDiagnostics.log(MainActivity.this, "LOGIN_PROFILE_CHECK_START", "requesting /my.php for authoritative session verification");
                    web.loadUrl(client.getMirror() + "/my.php");
                    browserHandler.postDelayed(poll[0], 700);
                    return;
                }
                if (result.contains("AUTHENTICATED")) {
                    AuthDiagnostics.log(MainActivity.this, "LOGIN_PAGE_VERIFIED", "my.php contains authenticated logout link");
                    CookieManager manager = browserSessions.cookies();
                    manager.flush();
                    String cookies = manager.getCookie(client.getMirror());
                    AuthDiagnostics.log(MainActivity.this, "COOKIE_SNAPSHOT", "present=" + (cookies != null && !cookies.trim().isEmpty())
                            + ", cookieCount=" + (cookies == null || cookies.trim().isEmpty() ? 0 : cookies.split(";").length));
                    if (cookies != null && !cookies.trim().isEmpty()) {
                        try {
                            client.saveBrowserCookies(cookies);
                            client.importBrowserCookies(cookies);
                        } catch (Exception e) {
                            finishFailure.run();
                            return;
                        }
                    }
                    finished[0] = true;
                    autoSessionRestoreInProgress = false;
                    sessionRestoreFailed = false;
                    FeedDiagnostics.log(this, "auth", "SESSION_RESTORE_OK",
                            "durationMs=" + (android.os.SystemClock.elapsedRealtime() - startedAt)
                            + ", queuedRequests=" + sessionRestoreWaiters.size());
                    AuthDiagnostics.log(this, "RESTORE_OK", "durationMs="
                            + (android.os.SystemClock.elapsedRealtime() - startedAt)
                            + ", queuedRequests=" + sessionRestoreWaiters.size());
                    fetchBrowserPage(path, postBody, html -> {
                        if (html == null || html.isEmpty()) {
                            lastBrowserError = "Вход выполнен, но запрошенная страница не загрузилась.";
                            updateSidebarLoginStatus(false);
                        } else {
                            lastKinozalConnectionStatus = "установлено";
                            updateSidebarConnectionInfo();
                            updateSidebarLoginStatus(true);
                        }
                        callback.accept(html);
                        runNextSessionRestoreWaiter();
                    });
                } else {
                    if (result.contains("CHALLENGE")) AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_CHALLENGE", "waiting for browser challenge");
                    else if (result.contains("LOGIN")) AuthDiagnostics.log(MainActivity.this, "LOGIN_STILL_REQUIRED", "login form remains after submit");
                    browserHandler.postDelayed(poll[0], result.contains("CHALLENGE") ? 1200 : 500);
                }
            });
        };

        web.stopLoading();
        web.loadUrl(client.getMirror() + "/login.php?m=5");
        browserHandler.postDelayed(poll[0], 500);
    }

    private void enqueueSessionRestoreRequest(String path, String postBody,
            java.util.function.Consumer<String> callback) {
        sessionRestoreWaiters.add(() -> {
            if (sessionRestoreFailed) {
                callback.accept(null);
                runNextSessionRestoreWaiter();
            } else {
                fetchBrowserPage(path, postBody, html -> {
                    callback.accept(html);
                    runNextSessionRestoreWaiter();
                });
            }
        });
        AuthDiagnostics.log(this, "WEB_REQUEST_QUEUED_DURING_RESTORE",
                "path=" + path + ", queuedRequests=" + sessionRestoreWaiters.size());
    }

    private void runNextSessionRestoreWaiter() {
        if (autoSessionRestoreInProgress) return;
        if (sessionRestoreWaiters.isEmpty()) {
            sessionRestoreFailed = false;
            runNextBrowserRequest();
            return;
        }
        Runnable next = sessionRestoreWaiters.remove(0);
        browserHandler.post(next);
    }

    /**
     * Recover a transient catalogue failure without confusing Cloudflare/403 with
     * an expired login. Verify the profile in the same WebView, then retry the
     * original catalogue navigation once if the authenticated marker is present.
     */
    private void fetchCatalogPageWithRecovery(String path, String postBody, int retry,
            java.util.function.Consumer<String> callback, boolean userPriority) {
        fetchBrowserPage(path, postBody, html -> {
            if (html != null && !html.trim().isEmpty()) {
                callback.accept(html);
                return;
            }
            final String requestError = lastBrowserError;
            // Only an explicit redirect to the Kinozal login page proves that
            // the browser session expired. DNS/TLS/HTTP errors and Cloudflare
            // challenge timeouts must never trigger a second my.php navigation:
            // that navigation can interrupt the original catalogue request.
            boolean confirmedLoginRedirect = requestError != null
                    && requestError.contains("перенаправил на авторизацию");
            if (!confirmedLoginRedirect) {
                AuthDiagnostics.log(this, "CATALOGUE_RECOVERY_SKIPPED",
                        "path=" + path + ", reason=not_a_confirmed_login_redirect, error="
                                + (requestError == null ? "unknown"
                                        : requestError.replaceAll("[\\r\\n]+", " ")));
                callback.accept(null);
                return;
            }
            if (retry >= 1 || autoSessionRestoreInProgress || sessionRecheckInProgress) {
                callback.accept(null);
                return;
            }
            AuthDiagnostics.log(this, "CATALOGUE_RETRY_PROFILE_CHECK",
                    "path=" + path + ", error=" + (requestError == null ? "unknown"
                            : requestError.replaceAll("[\\r\\n]+", " ")));
            fetchBrowserPage("my.php", null, profileHtml -> {
                boolean authenticated = profileHtml != null
                        && containsAuthenticatedLogoutLink(profileHtml);
                if (!authenticated) {
                    AuthDiagnostics.log(this, "CATALOGUE_RETRY_SKIPPED",
                            "path=" + path + ", profileAuthenticated=false");
                    callback.accept(null);
                    return;
                }
                AuthDiagnostics.log(this, "CATALOGUE_RETRY_AFTER_PROFILE_CHECK",
                        "path=" + path + ", profileAuthenticated=true");
                browserHandler.postDelayed(() -> fetchBrowserPage(path, postBody, retryHtml -> {
                    if (retryHtml == null || retryHtml.trim().isEmpty()) {
                        AuthDiagnostics.log(this, "CATALOGUE_RETRY_FAILED",
                                "path=" + path + ", error=" + (lastBrowserError == null ? "unknown"
                                        : lastBrowserError.replaceAll("[\\r\\n]+", " ")));
                    } else {
                        AuthDiagnostics.log(this, "CATALOGUE_RETRY_OK",
                                "path=" + path + ", htmlChars=" + retryHtml.length());
                    }
                    callback.accept(retryHtml);
                }, userPriority), 900L);
            }, userPriority);
        }, userPriority);
    }

    private void load(String path, String title, String postBody) {
        load(path, title, postBody, null);
    }

    private void load(String path, String title, Runnable onComplete) {
        load(path, title, null, onComplete);
    }

    private void load(String path, String title, String postBody, Runnable onComplete) {
        boolean searchRequest = path != null && path.contains("browse.php?s=");
        if (searchRequest) AuthDiagnostics.log(this, "SEARCH_LOAD_ENTER",
                "browserBusy=" + browserRequestInFlight + ", queue=" + browserRequestQueue.size()
                + ", feedLoading=" + browserFeedLoading + ", tvRefresh=" + tvChannelsRefreshInProgress);
        // Do not block user navigation on browserFeedLoading. The request below
        // enters fetchCatalogPageWithRecovery() with userPriority=true and is placed
        // ahead of queued background feeds as soon as the current WebView page ends.
        if (searchRequest && browserFeedLoading) {
            AuthDiagnostics.log(this, "SEARCH_PRIORITY_QUEUE",
                    "queue=" + browserRequestQueue.size() + ", inFlight=" + browserRequestInFlight);
        }
        if (searchRequest) AuthDiagnostics.log(this, "SEARCH_LOAD_STARTED",
                "transport=" + (activityBrowserSession.getWebView() != null ? "WebView" : "native-http"));
        activateBrowseScreen();
        currentPath = path; currentTitle = title; heading.setText(title);
        browsePerfPath = path;
        browsePerfStartedAtMs = android.os.SystemClock.elapsedRealtime();
        Log.i("KinozalPerf", "browse start path=" + path + " transport="
                + (activityBrowserSession.getWebView() != null ? "WebView" : "native-http"));

        // Browse/category pages change frequently. Always request the current
        // page from Kinozal; only Home feeds, posters and torrent details use
        // their dedicated caches.
        showPageLoading("Загрузка каталога…");
        if (activityBrowserSession.getWebView() != null) {
            fetchCatalogPageWithRecovery(path, postBody, 0, html -> {
                if (searchRequest) AuthDiagnostics.log(this, "SEARCH_CALLBACK",
                        "success=" + (html != null && !html.isEmpty())
                        + ", htmlChars=" + (html == null ? 0 : html.length())
                        + ", error=" + (lastBrowserError == null ? "none" : lastBrowserError)
                        + ", queue=" + browserRequestQueue.size()
                        + ", inFlight=" + browserRequestInFlight);
                if (html != null && !html.isEmpty()) {
                    lastKinozalConnectionStatus = "установлено";
                    updateSidebarConnectionInfo();
                    showLoadedPage(html, path);
                    if (onComplete != null) onComplete.run();
                } else if (lastBrowserError != null
                        && lastBrowserError.contains("перенаправил на авторизацию")) {
                    restoreExpiredSessionAndRetry(path, postBody, restoredHtml -> {
                        if (restoredHtml != null && !restoredHtml.isEmpty()) {
                            lastKinozalConnectionStatus = "установлено";
                            updateSidebarConnectionInfo();
                            showLoadedPage(restoredHtml, path);
                            if (onComplete != null) onComplete.run();
                        } else {
                            lastKinozalConnectionStatus = "нет соединения";
                            if (sidebarConnectionInfo != null)
                                sidebarConnectionInfo.setText("Подключение к Kinozal: нет соединения");
                            progress.setVisibility(View.GONE);
                            status.setText(lastBrowserError);
                            addEmpty("Не удалось восстановить авторизацию автоматически. "
                                    + "Откройте Настройки → Авторизация.");
                            if (onComplete != null) onComplete.run();
                        }
                    });
                } else {
                    lastKinozalConnectionStatus = "нет соединения";
                    if (sidebarConnectionInfo != null) sidebarConnectionInfo.setText("Подключение к Kinozal: нет соединения");
                    progress.setVisibility(View.GONE);
                    status.setText("Нет соединения");
                    addEmpty("Не удалось загрузить каталог через браузерную сессию.");
                    if (onComplete != null) onComplete.run();
                }
            }, true);
        } else {
            executeSafely(io, () -> {
                try {
                    String html = postBody == null ? client.fetch(path) : client.fetchPost(path, postBody);
                    runOnUiThread(() -> {
                        lastKinozalConnectionStatus = "установлено";
                        updateSidebarConnectionInfo();
                        showLoadedPage(html, path);
                        if (onComplete != null) onComplete.run();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        lastKinozalConnectionStatus = "нет соединения";
                        if (sidebarConnectionInfo != null) sidebarConnectionInfo.setText("Подключение к Kinozal: нет соединения");
                        progress.setVisibility(View.GONE); status.setText("Нет соединения");
                        addEmpty("Не удалось загрузить каталог. " + safe(e.getMessage()));
                        if (onComplete != null) onComplete.run(); });
                }
            });
        }
    }

    /**
     * Complete the browser-to-catalogue handoff only after WebView has flushed
     * its authenticated cookie store. This prevents the first catalogue request
     * from racing the login dialog dismissal / cookie persistence.
     */
    private void resumeCatalogAfterLogin(WebView web, boolean firstLaunch) {
        executeSafely(sessionPersistenceIo, () -> {
            CookieManager manager = browserSessions.cookies();
            String freshCookies = null;
            try {
                manager.flush();
                freshCookies = manager.getCookie(client.getMirror());
                if (freshCookies != null && !freshCookies.trim().isEmpty()) {
                    client.saveBrowserCookies(freshCookies);
                    client.importBrowserCookies(freshCookies);
                }
                AuthDiagnostics.log(MainActivity.this, "LOGIN_COOKIE_HANDOFF",
                        "cookiesPresent=" + (freshCookies != null && !freshCookies.trim().isEmpty())
                        + ", cookieCount=" + (freshCookies == null || freshCookies.trim().isEmpty()
                            ? 0 : freshCookies.split(";").length)
                        + ", firstLaunch=" + firstLaunch);
            } catch (Exception e) {
                AuthDiagnostics.log(MainActivity.this, "LOGIN_COOKIE_HANDOFF_FAILED",
                        "reason=" + safe(e.getMessage()));
            }

            browserHandler.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (web.getParent() == null && root != null) {
                    web.setVisibility(View.INVISIBLE);
                    root.addView(web, new LinearLayout.LayoutParams(1, 1));
                }
                configureSessionWebViewClient(web, manager);
                AuthDiagnostics.log(MainActivity.this, "LOGIN_CATALOG_RESUME",
                        "firstLaunch=" + firstLaunch
                        + ", startupReadyBefore=" + startupCatalogReady
                        + ", startupStartedBefore=" + startupCatalogStarted
                        + ", windowFocus=" + hasWindowFocus()
                        + ", webViewAttached=" + (web.getParent() != null)
                        + ", browserBusy=" + (browserRequestInFlight || pendingBrowserCallback != null)
                        + ", browserFeedLoading=" + browserFeedLoading);

                if (firstLaunch) {
                    startupCatalogReady = true;
                    // The first attempt may have been consumed while the login
                    // dialog owned the WebView. Re-arm the one-shot startup gate.
                    startupCatalogStarted = false;
                    startInitialCatalogWhenReady();
                } else {
                    // A manually opened login dialog must also leave the app on
                    // a usable catalogue page after the session has been renewed.
                    load("browse.php", "Все раздачи");
                }
            }, 250L);
        });    }

    private void restoreBrowserSession(String cookieHeader) {
        WebView web = activityBrowserSession.obtain();
        web.setVisibility(View.INVISIBLE);
        String chromeCompatibleUserAgent = browserSessions.configureSessionWebView(web, client);
        AuthDiagnostics.log(this, "WEBVIEW_USER_AGENT_CONFIGURED",
                "webViewMarkerRemoved=" + !chromeCompatibleUserAgent.contains("; wv")
                + ", versionMarkerRemoved=" + !chromeCompatibleUserAgent.contains("Version/4.0")
                + ", chromeTokenPresent=" + chromeCompatibleUserAgent.contains("Chrome/")
                + ", uaLength=" + chromeCompatibleUserAgent.length());
        CookieManager manager = browserSessions.cookies();
        // The encrypted snapshot is the last cookie state persisted by Kinozal.
        // Reapply its values so an older WebView cookie cannot shadow a renewed login.
        String existingBrowserCookies = manager.getCookie(client.getMirror());
        java.util.Set<String> existingCookieNames = new java.util.HashSet<>();
        if (existingBrowserCookies != null) {
            for (String pair : existingBrowserCookies.split(";")) {
                String item = pair.trim();
                int equals = item.indexOf('=');
                if (equals > 0) existingCookieNames.add(item.substring(0, equals).trim());
            }
        }
        String[] pairs = cookieHeader == null ? new String[0] : cookieHeader.split(";");
        java.util.List<String> snapshotCookiePairs = new java.util.ArrayList<>();
        for (String pair : pairs) {
            String item = pair.trim();
            int equals = item.indexOf('=');
            if (equals > 0 && !item.substring(0, equals).trim().isEmpty()) snapshotCookiePairs.add(item);
        }
        AuthDiagnostics.log(this, "COOKIE_RESTORE_SNAPSHOT",
                "existingCookieCount=" + existingCookieNames.size()
                + ", savedCookieCount=" + snapshotCookiePairs.size()
                + ", mirrorHost=" + Uri.parse(client.getMirror()).getHost());
        final int[] remaining = {snapshotCookiePairs.size()};
        final boolean[] started = {false};
        android.webkit.ValueCallback<Boolean> callback = accepted -> {
            remaining[0]--;
            if (remaining[0] <= 0 && !started[0]) {
                started[0] = true;
                executeSafely(sessionPersistenceIo, () -> {
                    manager.flush();
                    browserHandler.post(this::markStartupCatalogReady);
                });
            }
        };
        if (!snapshotCookiePairs.isEmpty()) {
            for (String item : snapshotCookiePairs) {
                manager.setCookie(client.getMirror(), item + "; Path=/; Secure; SameSite=Lax", callback);
            }
        }
        configureSessionWebViewClient(web, manager);
        web.setWebChromeClient(new WebChromeClient());
        if (snapshotCookiePairs.isEmpty()) markStartupCatalogReady();
    }


    /** Restore the normal request-aware client after the interactive login window. */
    private void configureSessionWebViewClient(WebView web, CookieManager manager) {
        web.setWebViewClient(new WebViewClient() {
            private boolean isMirror(Uri uri) {
                return uri != null && uri.getHost() != null
                        && uri.getHost().equalsIgnoreCase(Uri.parse(client.getMirror()).getHost());            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !isMirror(request.getUrl());
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                AuthDiagnostics.log(MainActivity.this, "WEBVIEW_SESSION_PAGE_STARTED",
                        "url=" + safeWebViewLogUrl(url)
                        + ", requestInFlight=" + browserRequestInFlight
                        + ", challenge=" + cloudflareChallengeInProgress);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    AuthDiagnostics.log(MainActivity.this, "WEBVIEW_SESSION_MAIN_FRAME_ERROR",
                            "url=" + safeWebViewLogUrl(request.getUrl().toString())
                            + ", code=" + error.getErrorCode()
                            + ", description=" + safeWebViewLogText(error.getDescription().toString(), 160));
                }
                if (request.isForMainFrame() && pendingBrowserCallback != null
                        && isCurrentBrowserResponse(view, request.getUrl().toString())) {
                    // Android reports DNS resolution failures as ERROR_HOST_LOOKUP
                    // (net::ERR_NAME_NOT_RESOLVED). Retry the exact same navigation
                    // twice with a short delay; never treat this as a login failure.
                    if (error.getErrorCode() == WebViewClient.ERROR_HOST_LOOKUP
                            && browserDnsRetryCount < 2) {
                        final int attempt = ++browserDnsRetryCount;
                        final BrowserPageCallback owner = pendingBrowserCallback;
                        final String retryUrl = activeBrowserRequestUrl;
                        long delayMs = attempt == 1 ? 1200L : 3000L;
                        AuthDiagnostics.log(MainActivity.this, "WEB_DNS_RETRY",
                                "attempt=" + attempt + ", delayMs=" + delayMs
                                        + ", url=" + retryUrl);
                        browserHandler.postDelayed(() -> {
                            if (pendingBrowserCallback == owner
                                    && browserRequestInFlight
                                    && retryUrl.equals(activeBrowserRequestUrl)
                                    && !isFinishing() && !isDestroyed()) {
                                view.loadUrl(retryUrl);
                            }
                        }, delayMs);
                        return;
                    }
                    lastBrowserError = "Ошибка WebView: " + error.getErrorCode() + " "
                            + error.getDescription() + "; URL: " + request.getUrl();
                    BrowserPageCallback cb = pendingBrowserCallback;
                    cb.onPage(null, lastBrowserError);
                }
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceResponse response) {
                super.onReceivedHttpError(view, request, response);
                if (request.isForMainFrame()) {
                    AuthDiagnostics.log(MainActivity.this, "WEBVIEW_SESSION_HTTP_ERROR",
                            "url=" + safeWebViewLogUrl(request.getUrl().toString())
                            + ", status=" + response.getStatusCode()
                            + ", reason=" + safeWebViewLogText(response.getReasonPhrase(), 120)
                            + ", challenge=" + cloudflareChallengeInProgress);
                }
                if (request.isForMainFrame() && pendingBrowserCallback != null
                        && isCurrentBrowserResponse(view, request.getUrl().toString())) {
                    // Cloudflare commonly serves its JavaScript challenge with HTTP 403.
                    // Do not discard that document: onPageFinished must inspect it and
                    // give the existing WebView time to complete the browser challenge.
                    if (response.getStatusCode() == 403) {
                        // Mark the challenge before onPageFinished. Cloudflare may redirect
                        // the challenged catalogue request to login.php?m=5&__cf_chl_rt_tk=...
                        // before the DOM callback has a chance to identify the challenge.
                        if (!cloudflareChallengeInProgress) {
                            cloudflareClearanceReloadIssued = false;
                            cloudflareClearanceCookieAtChallengeStart =
                                    getCloudflareClearanceCookieValue(
                                            browserSessions.cookies().getCookie(client.getMirror()));
                            AuthDiagnostics.log(MainActivity.this, "CF_CLEARANCE_BASELINE",
                                    "source=webview_http_403, cookiePresent="
                                    + !cloudflareClearanceCookieAtChallengeStart.isEmpty());
                        }
                        cloudflareChallengeInProgress = true;
                        browserRequestQueue.clear();
                        client.getCloudflareChallengeController().beginBrowserChallenge(
                                request.getUrl().toString(), response.getStatusCode(), null);
                        appendFeedDiagnostic("CLOUDFLARE_HTTP_403",
                                "allowing WebView challenge document; url=" + request.getUrl());
                        return;
                    }
                    lastBrowserError = "HTTP " + response.getStatusCode() + " "
                            + response.getReasonPhrase() + "; URL: " + request.getUrl();
                    BrowserPageCallback cb = pendingBrowserCallback;
                    cb.onPage(null, lastBrowserError);
                }
            }
            @Override public void onReceivedSslError(WebView view,
                    android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                handler.cancel();
                if (pendingBrowserCallback != null && isCurrentBrowserResponse(view, view.getUrl())) {
                    lastBrowserError = "Ошибка SSL: " + error.toString();
                    BrowserPageCallback cb = pendingBrowserCallback;
                    cb.onPage(null, lastBrowserError);
                }
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                AuthDiagnostics.log(MainActivity.this, "WEBVIEW_SESSION_PAGE_FINISHED",
                        "url=" + safeWebViewLogUrl(url)
                        + ", title=" + safeWebViewLogText(view.getTitle(), 120)
                        + ", progress=" + view.getProgress()
                        + ", requestInFlight=" + browserRequestInFlight
                        + ", challenge=" + cloudflareChallengeInProgress);
                if (pendingKinozalLogout && view == activityBrowserSession.getWebView()) {
                    finishSidebarLogout(view);
                    return;
                }
                if (pendingBrowserCallback != null && !browserResponseProcessing
                        && isCurrentBrowserResponse(view, url)) {
                    browserResponseProcessing = true;
                    long pageFinishedAt = android.os.SystemClock.elapsedRealtime();
                    logBrowsePerf("webview-page-finished",
                            browsePerfStartedAtMs > 0 ? pageFinishedAt - browsePerfStartedAtMs : -1,
                            "url=" + url);
                    // Do not clear pendingBrowserCallback here: evaluateJavascript and
                    // Cloudflare polling may still be running. The request timeout must
                    // remain armed until the final callback is delivered.
                    BrowserPageCallback cb = pendingBrowserCallback;
                    final long evaluateStartedAt = android.os.SystemClock.elapsedRealtime();
                    view.evaluateJavascript("(document.documentElement ? document.documentElement.outerHTML : '')", value -> {
                        long evaluateDuration = android.os.SystemClock.elapsedRealtime() - evaluateStartedAt;
                        String html = "";
                        try { html = new org.json.JSONArray("[" + value + "]").getString(0); }
                        catch (Exception ignored) { }
                        if (html.isEmpty()) {
                            lastBrowserError = "WebView завершил загрузку, но DOM пустой. URL: " + url;
                            cb.onPage(null, lastBrowserError);
                            return;
                        }
                        if (cloudflareChallengeInProgress || isCloudflareChallengeHtml(html)
                                || isCloudflareChallengeContinuation(url, view.getUrl())) {
                            if (!cloudflareChallengeInProgress) {
                                cloudflareClearanceReloadIssued = false;
                                cloudflareClearanceCookieAtChallengeStart =
                                        getCloudflareClearanceCookieValue(
                                                browserSessions.cookies().getCookie(client.getMirror()));
                                AuthDiagnostics.log(MainActivity.this, "CF_CLEARANCE_BASELINE",
                                        "cookiePresent=" + !cloudflareClearanceCookieAtChallengeStart.isEmpty());
                            }
                            cloudflareChallengeInProgress = true;
                            browserRequestQueue.clear();
                            client.getCloudflareChallengeController().beginBrowserChallenge(
                                    view.getUrl() == null ? url : view.getUrl(), 403, null);
                            cloudflareWindowForChallenge = true;
                            pendingCloudflareChallengeUrl = activeBrowserRequestUrl;
                            appendFeedDiagnostic("CLOUDFLARE_CHALLENGE",
                                    "real WebView navigation waiting for challenge completion; url=" + url);
                            // Keep the original request pending. Complete the challenge in a
                            // dedicated Activity/WebView; do not reparent the hidden catalogue WebView.
                            pendingCloudflareChallengeUrl = activeBrowserRequestUrl == null
                                    || activeBrowserRequestUrl.isEmpty() ? url : activeBrowserRequestUrl;
                            browserHandler.post(() -> launchCloudflareActivity(pendingCloudflareChallengeUrl));
                            return;
                        }
                        deliverBrowserPage(view, url, html, cb, evaluateDuration);
                    });
                }
                persistBrowserSessionSnapshot("page_finished");
            }
        });
    }

    private boolean isCloudflareChallengeContinuation(String requestedUrl, String currentUrl) {
        if (requestedUrl == null || currentUrl == null) return false;
        Uri requested = Uri.parse(requestedUrl);
        Uri current = Uri.parse(currentUrl);
        String requestedHost = requested.getHost();
        String currentHost = current.getHost();
        String currentPath = current.getPath() == null ? "/" : current.getPath();
        String query = current.getQuery() == null ? "" : current.getQuery();
        return requestedHost != null && currentHost != null
                && requestedHost.equalsIgnoreCase(currentHost)
                && "/login.php".equalsIgnoreCase(currentPath)
                && (query.contains("__cf_chl") || query.contains("cf_chl_")
                    || query.contains("challenge=") || query.contains("challenge-platform"));
    }

    private void waitForCloudflarePage(WebView view, String requestedUrl,
            BrowserPageCallback callback, long startedAt, int attempt) {
        if (view != activityBrowserSession.getWebView() || isFinishing() || isDestroyed()) {
            AuthDiagnostics.log(this, "CF_POLL_ABORTED",
                    "attempt=" + attempt + ", sameWebView=" + (view == activityBrowserSession.getWebView())
                    + ", finishing=" + isFinishing() + ", destroyed=" + isDestroyed());
            cloudflareChallengeInProgress = false;
            callback.onPage(null, "Проверка Cloudflare прервана: браузерная сессия закрыта.");
            return;
        }
        if (!cloudflareChallengeInProgress) {
            AuthDiagnostics.log(this, "CF_POLL_ABORTED",
                    "attempt=" + attempt + ", reason=challenge_cancelled");
            return;
        }
        // A single WebView can be navigated by login/restore flows outside this
        // polling callback. Never inspect or deliver the DOM of a newer request.
        if (!isCurrentBrowserResponse(view, requestedUrl)) {
            String currentUrl = view.getUrl();
            if (attempt == 0 || attempt % 5 == 0) {
                AuthDiagnostics.log(this, "CF_POLL_URL_MISMATCH",
                        "attempt=" + attempt + ", expected=" + requestedUrl + ", actual=" + currentUrl);
            }
            if (isCloudflareChallengeContinuation(requestedUrl, currentUrl)) {
                AuthDiagnostics.log(this, "CLOUDFLARE_CHALLENGE_REDIRECT",
                        "stage=poll, from=" + requestedUrl + ", to=" + currentUrl);
                waitForCloudflarePage(view, currentUrl, callback, startedAt, attempt + 1);
                return;
            }
            // A competing session/profile validation can leave the shared WebView
            // on my.php while a protected catalogue request is waiting for clearance.
            // Do not abandon the challenge or report a false stale response: restore
            // the original protected URL and continue polling the same request.
            Uri actualUri = currentUrl == null ? null : Uri.parse(currentUrl);
            String actualPath = actualUri == null ? "" : actualUri.getPath();
            if (actualUri != null && actualUri.getHost() != null
                    && actualUri.getHost().equalsIgnoreCase(Uri.parse(client.getMirror()).getHost())
                    && "/my.php".equalsIgnoreCase(actualPath)
                    && activeBrowserRequestUrl != null && !activeBrowserRequestUrl.isEmpty()) {
                String retryUrl = activeBrowserRequestUrl;
                AuthDiagnostics.log(this, "CLOUDFLARE_PROFILE_NAVIGATION_RECOVERY",
                        "profileUrl=" + currentUrl + ", retry=" + retryUrl);
                pendingCloudflareChallengeUrl = retryUrl;
                view.loadUrl(retryUrl);
                browserHandler.postDelayed(() ->
                        waitForCloudflarePage(view, retryUrl, callback, startedAt, attempt + 1), 1200L);
                return;
            }
            cloudflareChallengeInProgress = false;
            lastBrowserError = "Навигация WebView изменилась во время проверки Cloudflare.";
            AuthDiagnostics.log(this, "WEB_RESPONSE_STALE",
                    "stage=cloudflare_poll, expected=" + requestedUrl + ", actual=" + currentUrl);
            callback.onPage(null, lastBrowserError);
            return;
        }
        if (android.os.SystemClock.elapsedRealtime() - startedAt > 80000L) {
            AuthDiagnostics.log(this, "CF_POLL_TIMEOUT",
                    "attempt=" + attempt + ", elapsedMs="
                    + (android.os.SystemClock.elapsedRealtime() - startedAt)
                    + ", requested=" + requestedUrl + ", actual=" + view.getUrl());
            cloudflareChallengeInProgress = false;
            client.getCloudflareChallengeController().onChallengeDismissed();
            lastBrowserError = "Cloudflare не завершил проверку за 80 секунд. Откройте Авторизация и завершите проверку в окне Kinozal.";
            appendFeedDiagnostic("CLOUDFLARE_WAIT_TIMEOUT", "url=" + requestedUrl);
            callback.onPage(null, lastBrowserError);
            return;
        }
        browserHandler.postDelayed(() -> view.evaluateJavascript(
                "(function(){var h='';var bodyText=(document.body&&document.body.textContent)||'';"
                + "var t=(document.title||'')+' '+bodyText.slice(0,1200);"
                + "var l=(location.href||'').toLowerCase();"
                + "var phrase=/just a moment|one moment|один момент|проверка браузера|проверяем ваш браузер|checking your browser|enable javascript and cookies|attention required|verify you are human|performing security verification/i.test(t);"
                + "var form=document.querySelector('#challenge-form,.cf-challenge');"
                + "var response=document.querySelector('input[name=cf-turnstile-response],textarea[name=cf-turnstile-response]');"
                + "var token=!!(response&&response.value&&response.value.length>10);"
                + "var clearance=document.cookie.split(';').some(function(x){return /^\\s*cf_clearance=/.test(x)&&x.split('=').slice(1).join('=').trim().length>0;});"
                + "var turnstileFrame=!!document.querySelector('iframe[src*=turnstile],iframe[src*=challenge],iframe[title*=challenge i]');"
                + "var cfOptions=typeof window._cf_chl_opt!=='undefined';"
                + "var markers=!!document.querySelector('#challenge-running,#challenge-spinner,.cf-challenge')||!!form;"
                + "var challengeUrl=/cdn-cgi\\/challenge-platform|__cf_chl|cf_chl_/.test(l);"
                + "var c=phrase||markers||challengeUrl;"
                + "var ready=document.readyState;"
                + "var catalogRows=Math.max(document.querySelectorAll('table.t_peer td.nam a[href*=\\\"details.php\\\"],table.t_peer tr td.nam a').length,"
                + "document.querySelectorAll('a[href*=\\\"details.php\\\"]').length,"
                + "document.querySelectorAll('table.t_peer tr').length-1,"
                + "document.querySelectorAll('td.nam').length);"
                + "var catalogText=bodyText.slice(0,3000).trim();"
                + "var catalogLooksReady=catalogRows>0&&/раздач|скачать|сидов|пиров/i.test(catalogText);"
                + "var payLink=!!document.querySelector('a[href*=\\\"pay.php\\\"]');"
                + "var patronsBlock=payLink||/меценаты/i.test(bodyText);"
                + "var login=!!document.querySelector('form input[type=password]')||(!challengeUrl&&!phrase&&!markers&&/login\\.php|takelogin\\.php/.test(l));"
                + "var title=(document.title||'').trim();"
                + "var pageError=/access denied|forbidden|bad gateway|service unavailable|internal server error|ошибка доступа/i.test(title+' '+catalogText.slice(0,500));"
                + "var realTorrentLinks=[].filter.call(document.querySelectorAll('a[href]'),function(a){return (a.getAttribute('href')||'').indexOf('details.php')>=0;}).length;"
                + "var kinozalBrowseReady=!c&&!login&&!pageError&&(patronsBlock||(realTorrentLinks>0&&catalogLooksReady));"
                + "var protectedPageReady=!c&&!login&&!pageError&&ready==='complete';"
                + "if(kinozalBrowseReady||protectedPageReady){h=document.documentElement?document.documentElement.outerHTML:'';}"
                + "return JSON.stringify({html:h,url:l,title:title,challenge:c,login:login,clearance:clearance,turnstileToken:token,ready:ready,catalogRows:catalogRows,catalogLooksReady:catalogLooksReady,bodyTextLength:catalogText.length,pageError:pageError,patronsBlock:patronsBlock,kinozalBrowseReady:kinozalBrowseReady,protectedPageReady:protectedPageReady});})()",
                value -> {
                    if (!isCurrentBrowserResponse(view, requestedUrl)) {
                        String currentUrl = view.getUrl();
                        if (isCloudflareChallengeContinuation(requestedUrl, currentUrl)) {
                            AuthDiagnostics.log(this, "CLOUDFLARE_CHALLENGE_REDIRECT",
                                    "stage=result, from=" + requestedUrl + ", to=" + currentUrl);
                            waitForCloudflarePage(view, currentUrl, callback, startedAt, attempt + 1);
                            return;
                        }
                        cloudflareChallengeInProgress = false;
                        lastBrowserError = "Навигация WebView изменилась во время проверки Cloudflare.";
                        AuthDiagnostics.log(this, "WEB_RESPONSE_STALE",
                                "stage=cloudflare_result, expected=" + requestedUrl + ", actual=" + currentUrl);
                        callback.onPage(null, lastBrowserError);
                        return;
                    }
                    try {
                        String json = new org.json.JSONArray("[" + value + "]").getString(0);
                        org.json.JSONObject state = new org.json.JSONObject(json);
                        String html = state.optString("html", "");
                        int catalogRows = state.optInt("catalogRows", 0);
                        Uri expectedUri = Uri.parse(requestedUrl);
                        String expectedPath = expectedUri.getPath() == null ? "" : expectedUri.getPath();
                        boolean catalogExpected = expectedPath.toLowerCase(java.util.Locale.ROOT).endsWith("/browse.php");
                        // Only rendered Kinozal torrent rows plus catalogue labels, or
                        // the known patrons post-check page, can complete the challenge.
                        boolean catalogReady = state.optBoolean("kinozalBrowseReady", false);
                        boolean protectedPageReady = state.optBoolean("protectedPageReady", false);
                        String nativeCookieSnapshot = browserSessions.cookies().getCookie(client.getMirror());
                        boolean nativeClearanceReady = hasCloudflareClearanceCookie(nativeCookieSnapshot);
                        boolean clearanceReady = state.optBoolean("clearance", false) || nativeClearanceReady;
                        String currentClearanceCookie = getCloudflareClearanceCookieValue(nativeCookieSnapshot);
                        boolean clearanceChanged = !currentClearanceCookie.isEmpty()
                                && !currentClearanceCookie.equals(cloudflareClearanceCookieAtChallengeStart);
                        boolean challengeStillActive = state.optBoolean("challenge", false);
                        if (attempt == 0 || attempt % 5 == 0 || catalogReady
                                || state.optBoolean("login", false)) {
                            AuthDiagnostics.log(MainActivity.this, "CF_POLL_STATE",
                                    "attempt=" + attempt
                                    + ", url=" + state.optString("url", "")
                                    + ", challenge=" + state.optBoolean("challenge", false)
                                    + ", clearanceCookie=" + clearanceReady
                                    + ", nativeClearanceCookie=" + nativeClearanceReady
                                    + ", clearanceChanged=" + clearanceChanged
                                    + ", turnstileToken=" + state.optBoolean("turnstileToken", false)
                                    + ", readyState=" + state.optString("ready", "")
                                    + ", catalogRows=" + catalogRows
                                    + ", catalogLooksReady=" + state.optBoolean("catalogLooksReady", false)
                                    + ", patronsBlock=" + state.optBoolean("patronsBlock", false)
                                    + ", browserPage=" + state.optBoolean("browserPage", false)
                                    + ", pageTitle=" + state.optString("title", "")
                                    + ", bodyTextLength=" + state.optInt("bodyTextLength", 0)
                                    + ", sitePageReady=" + state.optBoolean("sitePageReady", false)
                                    + ", successMarker=" + catalogReady
                                    + ", login=" + state.optBoolean("login", false));
                        }
                        // Turnstile can set cf_clearance before Kinozal has rendered browse.php.
                        // In that case persist the native (including HttpOnly) cookie and reload
                        // the original protected URL exactly once; the next poll waits for real rows.
                        // Presence alone is not proof that this challenge was solved:
                        // an old cf_clearance cookie may already exist when the challenge starts.
                        // Reload only after Cloudflare issues a different clearance value.
                        if (clearanceReady && !challengeStillActive
                                && !state.optBoolean("login", false) && !catalogReady
                                && !cloudflareClearanceReloadIssued) {
                            String protectedUrl = pendingCloudflareChallengeUrl;
                            if (protectedUrl == null || protectedUrl.trim().isEmpty()) {
                                protectedUrl = activeBrowserRequestUrl;
                            }
                            if (nativeCookieSnapshot != null && !nativeCookieSnapshot.trim().isEmpty()) {
                                browserSessions.cookies().flush();
                                client.saveBrowserCookies(nativeCookieSnapshot);
                                client.importBrowserCookies(nativeCookieSnapshot);
                            }
                            if (protectedUrl != null && !protectedUrl.trim().isEmpty()) {
                                cloudflareClearanceReloadIssued = true;
                                AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_CLEARANCE_RELOAD",
                                        "target=" + protectedUrl + ", nativeCookie=" + nativeClearanceReady);
                                view.loadUrl(protectedUrl);
                                final String retryProtectedUrl = protectedUrl;
                                browserHandler.postDelayed(() ->
                                        waitForCloudflarePage(view, retryProtectedUrl, callback,
                                                startedAt, attempt + 1), 1200L);
                                return;
                            }
                        }
                        boolean actualCatalogReady = catalogReady;
                         // Match the authorization window: once the browser no longer shows
                         // a Cloudflare challenge or login form and has a clearance cookie,
                         // persist that browser session and validate the protected URL itself.
                         // Catalogue parsing is a separate step, not a prerequisite for CF success.
                         if (catalogReady || (protectedPageReady && clearanceReady)) {
                            // Persist the clearance first, but do not treat the challenge
                            // document (often login.php) as the requested catalogue page.
                            CookieManager manager = browserSessions.cookies();
                            String currentCookies = manager.getCookie(client.getMirror());
                            try {
                                manager.flush();
                                currentCookies = manager.getCookie(client.getMirror());
                                AuthDiagnostics.log(MainActivity.this, "CF_COOKIE_SYNC_STATE",
                                        "browserCookiePresent=" + (currentCookies != null && !currentCookies.trim().isEmpty())
                                        + ", cfClearancePresent=" + (currentCookies != null
                                                && currentCookies.matches("(?is).*\\bcf_clearance=[^;\\s]+.*")));
                                if (currentCookies != null && !currentCookies.trim().isEmpty()) {
                                    // Preserve browser cookies when available. A visible
                                    // catalogue is already proof that the protected page passed.
                                    client.saveBrowserCookies(currentCookies);
                                    client.importBrowserCookies(currentCookies);
                                } else if (!catalogReady) {
                                    throw new IllegalStateException("browser cookies are empty");
                                } else {
                                    AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_COOKIE_SYNC_SKIPPED",
                                            "catalogue DOM is already available");
                                }
                            } catch (Exception cookieError) {
                                FeedDiagnostics.log(MainActivity.this, "auth",
                                        "CLOUDFLARE_COOKIE_SYNC_FAILED",
                                        cookieError.getClass().getSimpleName());
                                if (!catalogReady) {
                                    cloudflareChallengeInProgress = false;
                                    client.getCloudflareChallengeController().onChallengeDismissed();
                                    callback.onPage(null, "Проверка пройдена, но cookies не удалось сохранить. Повторите проверку.");
                                    return;
                                }
                            }

                            String protectedUrl = pendingCloudflareChallengeUrl;
                            if (protectedUrl == null || protectedUrl.trim().isEmpty()) {
                                protectedUrl = activeBrowserRequestUrl;
                            }
                            if (protectedUrl == null || protectedUrl.trim().isEmpty()) {
                                cloudflareChallengeInProgress = false;
                                client.getCloudflareChallengeController().onChallengeDismissed();
                                callback.onPage(null, "Не удалось восстановить исходный адрес каталога после проверки Cloudflare.");
                                return;
                            }
                            Uri protectedUri = Uri.parse(protectedUrl);
                            Uri currentUri = Uri.parse(view.getUrl() == null ? "" : view.getUrl());
                            boolean onProtectedPage = protectedPageReady
                                    && protectedUri.getHost() != null
                                    && protectedUri.getHost().equalsIgnoreCase(currentUri.getHost())
                                    && protectedUri.getScheme() != null
                                    && protectedUri.getScheme().equalsIgnoreCase(currentUri.getScheme())
                                    && protectedUri.getPath() != null
                                    && protectedUri.getPath().equalsIgnoreCase(currentUri.getPath())
                                    && !"/login.php".equalsIgnoreCase(currentUri.getPath())
                                    && !"/takelogin.php".equalsIgnoreCase(currentUri.getPath());
                            if (!onProtectedPage) {
                                // The protected URL may be retried only once after clearance.
                                // A second forced navigation can restart Turnstile and produce
                                // the repeated CAPTCHA loop seen in the automatic challenge window.
                                if (!cloudflareClearanceReloadIssued) {
                                    cloudflareClearanceReloadIssued = true;
                                    final String retryProtectedUrl = protectedUrl;
                                    AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_RELOAD_PROTECTED_URL",
                                            "from=" + view.getUrl() + ", target=" + retryProtectedUrl
                                            + ", attempt=" + (attempt + 1));
                                    view.loadUrl(retryProtectedUrl);
                                    browserHandler.postDelayed(() ->
                                            waitForCloudflarePage(view, retryProtectedUrl, callback,
                                                    startedAt, attempt + 1), 900L);
                                } else {
                                    AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_RELOAD_SUPPRESSED",
                                            "reason=protected_url_retry_already_used"
                                            + ", current=" + view.getUrl()
                                            + ", target=" + protectedUrl);
                                    waitForCloudflarePage(view, requestedUrl, callback,
                                            startedAt, attempt + 1);
                                }
                                return;
                            }

                            // Release native workers only after the catalogue callback
                            // is delivered, not while its cookies/DOM are still processing.
                            cloudflareChallengeResolvedForReload = true;
                            pendingCloudflareChallengeUrl = "";
                            appendFeedDiagnostic("CLOUDFLARE_RESOLVED",
                                    "url=" + view.getUrl() + ", catalogRows=" + catalogRows
                                    + ", waitMs=" + (android.os.SystemClock.elapsedRealtime() - startedAt));
                            AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_WINDOW_AUTO_CLOSE",
                                    "reason=" + (catalogReady ? "catalogue_dom_detected" : "protected_content_ready")
                                    + "; catalogRows=" + catalogRows
                                    + "; patronsBlock=" + state.optBoolean("patronsBlock", false));
                            // Close only after the requested protected page is back and,
                            // for browse.php, real torrent rows are present in the DOM.
                            // The native request worker is released above and retries its
                            // original catalogue request with the synchronized WebView cookies.
                            boolean dialogWasShowing = cloudflareDialog != null && cloudflareDialog.isShowing();
                            AuthDiagnostics.log(MainActivity.this, "CF_AUTO_DISMISS_REQUEST",
                                    "challengeWindow=" + cloudflareWindowForChallenge
                                    + ", dialogExists=" + (cloudflareDialog != null)
                                    + ", dialogShowing=" + dialogWasShowing
                                    + ", resolved=" + cloudflareChallengeResolvedForReload
                                    + ", currentUrl=" + view.getUrl());
                            if (cloudflareWindowForChallenge && cloudflareDialog != null
                                    && cloudflareDialog.isShowing()) {
                                cloudflareDialog.dismiss();
                                AuthDiagnostics.log(MainActivity.this, "CF_DIALOG_DISMISS_CALLED",
                                        "dialogShowingBeforeDismiss=true");
                            }
                            deliverBrowserPage(view, view.getUrl(), html, callback, 0L);
                            cloudflareChallengeInProgress = false;
                            client.getCloudflareChallengeController().onChallengeFinished();
                            // Requests queued before the challenge may resume only
                            // after the protected page has been delivered.
                            runNextBrowserRequest();
                            return;
                        }
                        if (state.optBoolean("login", false)) {
                            cloudflareChallengeInProgress = false;
                            lastBrowserError = "Kinozal перенаправил на авторизацию после проверки Cloudflare.";
                            callback.onPage(null, lastBrowserError);
                            return;
                        }
                    } catch (Exception ignored) { }
                    waitForCloudflarePage(view, requestedUrl, callback, startedAt, attempt + 1);
                }), attempt == 0 ? 1000 : 1200);
    }

    private void deliverBrowserPage(WebView view, String url, String html,
            BrowserPageCallback callback, long evaluateDuration) {
        if (!isCurrentBrowserResponse(view, url)) {
            lastBrowserError = "Получен устаревший ответ WebView; результат запроса отброшен.";
            AuthDiagnostics.log(this, "WEB_RESPONSE_STALE",
                    "stage=deliver, expected=" + url + ", actual=" + view.getUrl());
            callback.onPage(null, lastBrowserError);
            return;
        }
        String pageUrl = url == null ? "" : url.toLowerCase(java.util.Locale.ROOT);
        final String loadedHtml = html;
        final String loadedUrl = pageUrl;
        logBrowsePerf("dom-extract", evaluateDuration, "htmlChars=" + loadedHtml.length());
        // Validate login redirects away from the WebView/UI thread.
        executeSafely(io, () -> {
            long loginCheckStartedAt = android.os.SystemClock.elapsedRealtime();
            boolean loginForm = containsLoginPasswordInput(loadedHtml);
            logBrowsePerf("login-check",
                    android.os.SystemClock.elapsedRealtime() - loginCheckStartedAt,
                    "htmlChars=" + loadedHtml.length());
            final boolean redirectedToLogin = loginForm
                    || loadedUrl.contains("login.php")
                    || loadedUrl.contains("takelogin.php");
            final boolean profileSessionPage = loadedUrl.matches(".*?/my\\.php(?:[?#].*)?$");
            final boolean authenticatedProfile = profileSessionPage
                    && containsAuthenticatedLogoutLink(loadedHtml);
            runOnUiThread(() -> {
                // The I/O-thread login check may finish after another navigation
                // has started. Do not let its stale result update auth state.
                if (!isCurrentBrowserResponse(view, url)) {
                    lastBrowserError = "Получен устаревший ответ WebView; результат запроса отброшен.";
                    AuthDiagnostics.log(MainActivity.this, "WEB_RESPONSE_STALE",
                            "stage=login_check, expected=" + loadedUrl + ", actual=" + view.getUrl());
                    callback.onPage(null, lastBrowserError);
                    return;
                }
                // my.php is the authoritative session probe: an arbitrary
                // non-login page is not sufficient evidence of authentication.
                if (profileSessionPage) {
                    if (authenticatedProfile) updateSidebarLoginStatus(true);
                    else if (redirectedToLogin) updateSidebarLoginStatus(false);
                } else {
                    updateSidebarLoginStatus(!redirectedToLogin);
                }
                if (redirectedToLogin) {
                    lastBrowserError = "Сайт перенаправил на авторизацию. URL: " + view.getUrl();
                    callback.onPage(null, lastBrowserError);
                    return;
                }
                lastBrowserError = "Первичная страница загружена: " + url
                        + ", HTML=" + loadedHtml.length() + " символов";
                callback.onPage(loadedHtml, null);
            });
        });
    }

    private boolean containsAuthenticatedLogoutLink(String html) {
        if (html == null || html.isEmpty()) return false;
        try {
            Document document = Jsoup.parse(html);
            for (Element link : document.select("a[href]")) {
                String href = link.attr("href").toLowerCase(java.util.Locale.ROOT);
                if (href.contains("logout.php?hash4u=")) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    // Fast equivalent of form:has(input[type=password]) for login detection.
    // Avoid building a second Jsoup Document for every catalogue response.
    private boolean containsLoginPasswordInput(String html) {
        if (html == null || html.isEmpty()) return false;
        String lower = html.toLowerCase(java.util.Locale.ROOT);
        int formStart = 0;
        while ((formStart = lower.indexOf("<form", formStart)) >= 0) {
            int formEnd = lower.indexOf("</form", formStart);
            if (formEnd < 0) formEnd = lower.length();
            int inputStart = formStart;
            while ((inputStart = lower.indexOf("<input", inputStart)) >= 0
                    && inputStart < formEnd) {
                int tagEnd = lower.indexOf(">", inputStart);
                if (tagEnd < 0 || tagEnd > formEnd) break;
                String inputTag = lower.substring(inputStart, tagEnd + 1);
                if (LOGIN_PASSWORD_TYPE.matcher(inputTag).find()) return true;
                inputStart = tagEnd + 1;
            }
            formStart = formEnd + 6;
        }
        return false;
    }

    private boolean isCloudflareChallengeHtml(String html) {
        if (html == null || html.isEmpty()) return false;
        String lower = html.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("just a moment")
                || lower.contains("one moment")
                || lower.contains("один момент")
                || lower.contains("проверка браузера")
                || lower.contains("проверяем ваш браузер")
                || lower.contains("cf-chl-")
                || lower.contains("challenge-platform")
                || lower.contains("checking your browser")
                || lower.contains("enable javascript and cookies")
                || lower.contains("attention required");
    }

    /**
     * Ordinary catalogue traffic must not navigate the shared WebView. The
     * browser is reserved for login and interactive Cloudflare clearance.
     */
    private boolean isNativeCatalogueRequest(String path) {
        if (path == null) return false;
        String value = path.trim().toLowerCase(java.util.Locale.ROOT);
        if (value.isEmpty() || value.startsWith("javascript:") || value.startsWith("about:")) return false;
        String pathOnly = value;
        try {
            Uri uri = Uri.parse(value.startsWith("http") ? value : client.getMirror() + "/" + value.replaceFirst("^/+", ""));
            pathOnly = uri.getPath() == null ? "" : uri.getPath().toLowerCase(java.util.Locale.ROOT);
            String query = uri.getEncodedQuery();
            if (query != null && (query.contains("__cf_chl") || query.contains("challenge-platform"))) return false;
        } catch (Exception ignored) { return false; }
        return !pathOnly.endsWith("/my.php")
                && !pathOnly.endsWith("/login.php")
                && !pathOnly.endsWith("/takelogin.php")
                && !pathOnly.endsWith("/logout.php")
                && !pathOnly.endsWith("/register.php");
    }

    /** Native HTTP request with bounded concurrency and Cloudflare-aware retry. */
    private void fetchCatalogueOverHttp(String path, String postBody,
            java.util.function.Consumer<String> callback, boolean userPriority) {
        final long started = android.os.SystemClock.elapsedRealtime();
        ExecutorService lane = userPriority ? catalogueForegroundIo : catalogueBackgroundIo;
        executeSafely(lane, () -> {
            String html = null;
            String error = null;
            try {
                CloudflareChallengeController gate = client.getCloudflareChallengeController();
                if (!gate.awaitIfActive(180000L)) {
                    throw new java.io.IOException("Проверка Cloudflare не завершена за 3 минуты.");
                }
                try {
                    html = postBody == null ? client.fetch(path) : client.fetchPost(path, postBody);
                } catch (CloudflareChallengeException challenge) {
                    // The listener opens the existing interactive challenge window.
                    // Wait for its clearance, then retry this exact URL once.
                    if (!gate.awaitClearance(180000L)) throw challenge;
                    html = postBody == null ? client.fetch(path) : client.fetchPost(path, postBody);
                }
                if (html == null || html.trim().isEmpty()) {
                    throw new java.io.IOException("Kinozal вернул пустую страницу.");
                }
            } catch (Exception e) {
                error = safe(e.getMessage());
                if (error == null || error.trim().isEmpty()) error = e.getClass().getSimpleName();
                AuthDiagnostics.log(MainActivity.this, "NATIVE_CATALOGUE_REQUEST_FAILED",
                        "path=" + path + ", priority=" + userPriority + ", error="
                                + error.replaceAll("[\\r\\n]+", " "));
            }
            final String result = html;
            final String failure = error;
            browserHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (failure == null) {
                    lastKinozalConnectionStatus = "установлено";
                    updateSidebarConnectionInfo();
                    // Catalogue pages now use native HTTP and bypass the old
                    // WebView page-finished auth-state detection. Keep the
                    // sidebar status in sync using only explicit session markers.
                    if (containsAuthenticatedLogoutLink(result)) {
                        updateSidebarLoginStatus(true);
                    } else if (containsLoginPasswordInput(result)) {
                        updateSidebarLoginStatus(false);
                    }
                } else {
                    lastBrowserError = failure;
                }
                RuntimeDiagnostics.event("NATIVE_CATALOGUE_REQUEST_END",
                        "path=" + path + ", durationMs="
                                + (android.os.SystemClock.elapsedRealtime() - started)
                                + ", htmlChars=" + (result == null ? 0 : result.length())
                                + ", error=" + (failure == null ? "none" : "failed"));
                try {
                    callback.accept(result);
                } catch (RuntimeException e) {
                    Log.e("KinozalHttp", "Native catalogue callback failed for " + path, e);
                }
            });
        });
    }

    private void fetchBrowserPage(String path, String postBody,
            java.util.function.Consumer<String> callback) {
        fetchBrowserPage(path, postBody, callback, false);
    }

    // Interactive catalogue navigation is inserted ahead of queued background feeds.
    // The active WebView request is never interrupted.
    private void fetchBrowserPage(String path, String postBody,
            java.util.function.Consumer<String> callback, boolean userPriority) {
        if (isNativeCatalogueRequest(path)) {
            RuntimeDiagnostics.event("NATIVE_CATALOGUE_REQUEST_START",
                    "path=" + path + ", priority=" + userPriority);
            fetchCatalogueOverHttp(path, postBody, callback, userPriority);
            return;
        }
        final long webRequestStartedAt = RuntimeDiagnostics.now();
        RuntimeDiagnostics.event("WEB_REQUEST_START", "path=" + path + ", queue=" + browserRequestQueue.size() + ", inFlight=" + browserRequestInFlight);
        // Cloudflare owns the single WebView/network lane until the protected
        // page has been reloaded and delivered. Never let queued catalogue work
        // start another request while the challenge is active.
        String requestedTarget = path.startsWith("http") ? path
                : client.getMirror() + "/" + path.replaceFirst("^/+", "");
        if (cloudflareChallengeInProgress
                && !isAllowedCloudflareChallengeNavigation(requestedTarget)) {
            lastBrowserError = "Запрос каталога отложен до завершения проверки Cloudflare.";
            AuthDiagnostics.log(this, "WEB_REQUEST_BLOCKED_DURING_CLOUDFLARE",
                    "path=" + path + ", pending=" + pendingCloudflareChallengeUrl);
            callback.accept(null);
            return;
        }
        WebView web = activityBrowserSession.getWebView();
        if (web == null) {
            lastBrowserError = "Браузерная сессия недоступна.";
            callback.accept(null);
            return;
        }
        if (autoSessionRestoreInProgress) {
            enqueueSessionRestoreRequest(path, postBody, callback);
            return;
        }
        // The hidden WebView is a single navigation lane. Never cancel an active
        // request just because another screen/feed asks for a page.
        // Once a foreground request is queued, never let a background feed
        // callback immediately start its next page ahead of that request. This
        // closes the hand-off race when stopLoading() completes a feed request.
        if (!userPriority && !browserRequestQueue.isEmpty()
                && !browserRequestInFlight && pendingBrowserCallback == null) {
            Runnable queuedBackground = () -> fetchBrowserPage(path, postBody, callback, false);
            if (!browserRequestQueue.offer(queuedBackground, false)) {
                AuthDiagnostics.log(this, "WEB_BACKGROUND_REQUEST_SKIPPED",
                        "path=" + path + ", reason=foreground_waiting_queue_full");
                callback.accept(null);
            } else {
                AuthDiagnostics.log(this, "WEB_BACKGROUND_YIELDED_TO_FOREGROUND",
                        "path=" + path + ", queuedRequests=" + browserRequestQueue.size());
                runNextBrowserRequest();
            }
            return;
        }
        if (browserRequestInFlight || pendingBrowserCallback != null) {
            // Keep the queue bounded and preserve user-request priority. The
            // queue applies both decisions atomically; MainActivity retains all
            // WebView, Cloudflare, and callback lifecycle ownership.
            Runnable queuedRequest = () -> fetchBrowserPage(path, postBody, callback, userPriority);
            if (!browserRequestQueue.offer(queuedRequest, userPriority)) {
                AuthDiagnostics.log(this, "WEB_REQUEST_REJECTED",
                        "path=" + path + ", reason=queue_limit, queuedRequests="
                                + browserRequestQueue.size());
                callback.accept(null);
                return;
            }
            if (path != null && path.contains("browse.php?s=")) AuthDiagnostics.log(this,
                    "SEARCH_QUEUED", "priority=" + userPriority + ", queue=" + browserRequestQueue.size()
                    + ", activePath=" + activeBrowserRequestUrl
                    + ", responseProcessing=" + browserResponseProcessing);
            AuthDiagnostics.log(this, userPriority ? "WEB_REQUEST_QUEUED_PRIORITY" : "WEB_REQUEST_QUEUED",
                    "path=" + path + ", queuedRequests=" + browserRequestQueue.size());
            // A foreground catalogue action must not wait behind a background feed
            // request. Yield the shared WebView immediately; the queued foreground
            // request will be drained by the normal completion path. Cloudflare owns
            // the WebView exclusively and is deliberately excluded from this path.
            if (userPriority && !activeBrowserRequestUserPriority
                    && !cloudflareChallengeInProgress
                    && !client.getCloudflareChallengeController().isInProgress()
                    && pendingBrowserCallback != null) {
                AuthDiagnostics.log(this, "WEB_BACKGROUND_REQUEST_YIELDED",
                        "activePath=" + activeBrowserRequestUrl + ", foregroundPath=" + path);
                WebView activeWeb = activityBrowserSession.getWebView();
                if (activeWeb != null) activeWeb.stopLoading();
                BrowserPageCallback activeCallback = pendingBrowserCallback;
                activeCallback.onPage(null,
                        "Фоновая загрузка остановлена в пользу выбранной категории.");
            }
            return;
        }
        if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
        web.setVisibility(View.INVISIBLE);
        if (web.getParent() == null) root.addView(web, new LinearLayout.LayoutParams(1, 1));
        String target = requestedTarget;
        activeBrowserRequestUrl = target;
        browserDnsRetryCount = 0;
        browserRequestInFlight = true;
        activeBrowserRequestUserPriority = userPriority;
        browserResponseProcessing = false;
        // The diagnostic belongs to this request only. Clear the previous
        // request's error before navigation so it cannot trigger a false relogin.
        lastBrowserError = null;
        // Each navigation owns exactly one completion callback. WebView can deliver
        // delayed evaluateJavascript / Cloudflare callbacks after timeout or after a
        // newer request has started; those callbacks must never complete the newer request.
        final boolean[] requestCompleted = {false};
        final BrowserPageCallback[] requestCallback = new BrowserPageCallback[1];
        requestCallback[0] = (html, error) -> {
            if (requestCompleted[0] || pendingBrowserCallback != requestCallback[0]) {
                AuthDiagnostics.log(MainActivity.this, "WEB_CALLBACK_IGNORED",
                        "path=" + path + ", reason=already_completed_or_superseded");
                return;
            }
            requestCompleted[0] = true;
            RuntimeDiagnostics.event("WEB_REQUEST_END", "path=" + path + ", durationMs=" + (RuntimeDiagnostics.now() - webRequestStartedAt) + ", error=" + (error == null ? "none" : error.getClass().getSimpleName()) + ", htmlChars=" + (html == null ? 0 : html.length()));
            if (error != null) lastBrowserError = error;
            pendingBrowserCallback = null;
            browserResponseProcessing = false;
            browserRequestWatchdog.cancel();
            runOnUiThread(() -> {
                String result = error == null ? html : null;
                boolean loginRedirect = result == null && error != null
                        && error.contains("перенаправил на авторизацию");
                // Feed requests and catalogue navigation must recover an expired
                // session in the same way. Previously only load() did this, so
                // a long-idle session could leave Home/Collections empty.
                browserRequestInFlight = false;
                activeBrowserRequestUserPriority = false;
                activeBrowserRequestUrl = "";
                if (loginRedirect && !autoSessionRestoreInProgress
                        && client.getSavedCredentials() != null) {
                    if (sessionRecheckInProgress) {
                        deliverBrowserCallbackAndDrain(callback, result, path);
                        return;
                    }
                    // A Cloudflare challenge can look like a login redirect. Confirm the
                    // server-side session on my.php before starting an automatic login.
                    sessionRecheckInProgress = true;
                    AuthDiagnostics.log(MainActivity.this, "SESSION_RECHECK_START",
                            "reason=catalogue_login_redirect, path=my.php");
                    fetchBrowserPage("my.php", null, profileHtml -> {
                        sessionRecheckInProgress = false;
                        if (profileHtml != null && containsAuthenticatedLogoutLink(profileHtml)) {
                            AuthDiagnostics.log(MainActivity.this, "SESSION_RECHECK_VALID",
                                    "profile_logout_link_present=true; retrying=" + path);
                            updateSidebarLoginStatus(true);
                            fetchBrowserPage(path, postBody, callback);
                            return;
                        }
                        // fetchBrowserPage clears lastBrowserError when my.php starts
                        // and stores only that request's completion error. Never use the
                        // original catalogue request's redirect as evidence of expiry.
                        String profileError = lastBrowserError;
                        boolean confirmedLogin = profileHtml == null && profileError != null
                                && profileError.contains("перенаправил на авторизацию");
                        AuthDiagnostics.log(MainActivity.this,
                                confirmedLogin ? "SESSION_RECHECK_EXPIRED" : "SESSION_RECHECK_UNKNOWN",
                                "profilePageLoaded=" + (profileHtml != null)
                                + "; profileError=" + (profileError == null ? "none"
                                    : profileError.replaceAll("[\\r\\n]+", " "))
                                + "; automaticLogin=" + confirmedLogin);
                        if (confirmedLogin) {
                            restoreExpiredSessionAndRetry(path, postBody, callback);
                        } else {
                            // A challenge, timeout, or missing marker is not proof that the
                            // credentials expired. Preserve the session and report the request error.
                            deliverBrowserCallbackAndDrain(callback, null, path);
                        }
                    });
                } else {
                    deliverBrowserCallbackAndDrain(callback, result, path);
                }
            });
        };
        pendingBrowserCallback = requestCallback[0];
        // Bind the timeout to THIS request. Never read pendingBrowserCallback here:
        // an already-dispatched timeout from an older request could otherwise time out
        // whichever newer request happens to be pending when it runs.
        // Keep both the UI-thread timeout and an independent watchdog in case
        // the WebView renderer stalls the main looper.
        browserRequestWatchdog.arm(90000,
                () -> {
                    if (pendingBrowserCallback != requestCallback[0] || requestCompleted[0]) {
                        AuthDiagnostics.log(MainActivity.this, "WEB_TIMEOUT_IGNORED",
                                "path=" + path + ", reason=request_no_longer_active");
                        return;
                    }
                    web.stopLoading();
                    AuthDiagnostics.log(MainActivity.this, "WEB_REQUEST_TIMEOUT",
                            "path=" + path + ", timeoutMs=90000");
                    requestCallback[0].onPage(null,
                            "Тайм-аут ожидания ответа Kinozal (90 секунд). Проверьте соединение или авторизацию.");
                },
                () -> {
                    AuthDiagnostics.log(MainActivity.this, "WEB_WATCHDOG_FIRED",
                            "path=" + path + ", timeoutMs=90000");
                    runOnUiThread(() -> {
                        if (pendingBrowserCallback != requestCallback[0] || requestCompleted[0]
                                || isFinishing() || isDestroyed()) return;
                        web.stopLoading();
                        AuthDiagnostics.log(MainActivity.this, "WEB_WATCHDOG_RECOVERY",
                                "path=" + path + ", action=stop_loading_and_fail_request");
                        requestCallback[0].onPage(null,
                                "Загрузка Kinozal зависла более чем на 90 секунд. Повторите запрос.");
                    });
                });
        AuthDiagnostics.log(this, "WEB_REQUEST_START", "path=" + path + ", method=" + (postBody == null ? "GET" : "POST"));
        if (postBody == null) {
            web.loadUrl(target);
        } else {
            web.postUrl(target, postBody.getBytes(StandardCharsets.UTF_8));
        }
    }

    private boolean isAllowedCloudflareChallengeNavigation(String target) {
        if (target == null || target.trim().isEmpty()) return false;
        String pending = pendingCloudflareChallengeUrl;
        if (pending == null || pending.trim().isEmpty()) return false;
        try {
            Uri targetUri = Uri.parse(target);
            Uri pendingUri = Uri.parse(pending);
            if (targetUri.getHost() == null || pendingUri.getHost() == null
                    || !targetUri.getHost().equalsIgnoreCase(pendingUri.getHost())) return false;
            // Permit only the active challenge document and the one original
            // protected URL used for the post-cookie control reload.
            return target.equals(pending)
                    || isCloudflareChallengeContinuation(pending, target)
                    || isCloudflareChallengeContinuation(target, pending);
        } catch (Exception ignored) {
            return false;
        }
    }

    // A consumer callback must never strand the single WebView request queue.
    // Feed/UI callbacks may throw while rendering or scheduling follow-up work;
    // release the queue in all cases and record the failure for diagnostics.
    private void deliverBrowserCallbackAndDrain(java.util.function.Consumer<String> callback,
            String html, String requestPath) {
        try {
            callback.accept(html);
        } catch (RuntimeException e) {
            AuthDiagnostics.log(this, "WEB_CALLBACK_FAILED",
                    "path=" + requestPath + ", error=" + e.getClass().getSimpleName());
            Log.e("KinozalBrowser", "Browser response callback failed for " + requestPath, e);
        } finally {
            runNextBrowserRequest();
        }
    }

    private void runNextBrowserRequest() {
        if (cloudflareChallengeInProgress || client.getCloudflareChallengeController().isInProgress()
                || browserRequestInFlight || autoSessionRestoreInProgress
                || browserRequestQueue.isEmpty()) {
            if (!browserRequestQueue.isEmpty()) AuthDiagnostics.log(this, "WEB_QUEUE_BLOCKED",
                    "queue=" + browserRequestQueue.size() + ", challenge=" + cloudflareChallengeInProgress
                    + ", inFlight=" + browserRequestInFlight + ", sessionRestore=" + autoSessionRestoreInProgress);
            return;
        }
        Runnable next = browserRequestQueue.pollFirst();
        browserHandler.post(next);
    }

    private boolean isCurrentBrowserResponse(WebView view, String url) {
        if (view == null || url == null || activeBrowserRequestUrl == null
                || activeBrowserRequestUrl.isEmpty()) return false;
        String current = view.getUrl();
        if (current == null) return false;
        Uri reported = Uri.parse(url);
        Uri actual = Uri.parse(current);
        Uri expected = Uri.parse(activeBrowserRequestUrl);
        if (!sameCloudflareDocument(reported, actual)) return false;
        String actualHost = actual.getHost();
        String expectedHost = expected.getHost();
        if (actualHost == null || expectedHost == null
                || !actualHost.equalsIgnoreCase(expectedHost)
                || !java.util.Objects.equals(actual.getScheme(), expected.getScheme())) return false;
        String actualPath = actual.getPath() == null ? "/" : actual.getPath();
        String expectedPath = expected.getPath() == null ? "/" : expected.getPath();
        if (actualPath.equals(expectedPath)
                && (java.util.Objects.equals(actual.getQuery(), expected.getQuery())
                    || isCloudflareOnlyQueryChange(expected, actual))) return true;
        if (isCloudflareChallengeContinuation(activeBrowserRequestUrl, current)) return true;
        String path = actualPath.toLowerCase(java.util.Locale.ROOT);
        if (path.matches(".*/(browse|browser)\\.php")) return true;
        return path.matches(".*/(login|takelogin)\\.php");
    }

    private boolean sameCloudflareDocument(Uri left, Uri right) {
        if (left == null || right == null) return false;
        if (!java.util.Objects.equals(left.getScheme(), right.getScheme())
                || left.getHost() == null || right.getHost() == null
                || !left.getHost().equalsIgnoreCase(right.getHost())) return false;
        String leftPath = left.getPath() == null ? "/" : left.getPath();
        String rightPath = right.getPath() == null ? "/" : right.getPath();
        return leftPath.equals(rightPath)
                && (java.util.Objects.equals(left.getQuery(), right.getQuery())
                    || isCloudflareOnlyQueryChange(left, right)
                    || isCloudflareOnlyQueryChange(right, left));
    }

    private boolean hasCloudflareClearanceCookie(String cookies) {
        return !getCloudflareClearanceCookieValue(cookies).isEmpty();
    }

    private String getCloudflareClearanceCookieValue(String cookies) {
        if (cookies == null || cookies.trim().isEmpty()) return "";
        for (String part : cookies.split(";")) {
            String cookie = part.trim();
            if (cookie.regionMatches(true, 0, "cf_clearance=", 0, 13)) {
                String value = cookie.substring(13).trim();
                return value;
            }
        }
        return "";
    }

    private boolean isCloudflareOnlyQueryChange(Uri expected, Uri actual) {
        java.util.Set<String> expectedParams = new java.util.TreeSet<>();
        java.util.Set<String> actualParams = new java.util.TreeSet<>();
        for (String name : expected.getQueryParameterNames()) {
            if (!isCloudflareTransientParameter(name))
                expectedParams.add(name + "=" + expected.getQueryParameter(name));
        }
        for (String name : actual.getQueryParameterNames()) {
            if (!isCloudflareTransientParameter(name))
                actualParams.add(name + "=" + actual.getQueryParameter(name));
        }
        boolean hasCloudflareToken = false;
        for (String name : actual.getQueryParameterNames()) {
            if (isCloudflareTransientParameter(name)) { hasCloudflareToken = true; break; }
        }
        return hasCloudflareToken && expectedParams.equals(actualParams);
    }

    private boolean isCloudflareTransientParameter(String name) {
        if (name == null) return false;
        String key = name.toLowerCase(java.util.Locale.ROOT);
        return key.equals("__cf_chl_rt_tk") || key.equals("__cf_chl_tk")
                || key.equals("__cf_chl_f_tk");
    }

    private void showLoadedPage(String html, String requestedPath) {
        if (html == null || html.isEmpty()) return;
        // The path belongs to the request that produced this HTML. Never read
        // currentPath here: the user may have navigated elsewhere while the
        // WebView callback was being delivered.
        if (!java.util.Objects.equals(currentPath, requestedPath)) {
            Log.i("KinozalSearch", "Ignoring stale catalogue response path=" + requestedPath
                    + ", currentPath=" + currentPath + ", htmlChars=" + html.length());
            return;
        }
        // A background Home/Collections refresh may temporarily activate its own
        // view tree while this foreground request is being parsed. The requested
        // path is the authoritative navigation token: if it still matches, restore
        // Browse before rendering instead of silently dropping the user's result.
        if (!"browse".equals(activeFeedScreen)) activateBrowseScreen();
        final long parseStartedAt = android.os.SystemClock.elapsedRealtime();
        // Parse the immutable response snapshot. The shared WebView may start the
        // next queued navigation immediately after this callback; querying its live
        // DOM asynchronously could otherwise parse the next page as this result.
        Log.i("KinozalSearch", "Parsing response path=" + requestedPath
                + ", htmlChars=" + html.length());
        parseCatalogWithJsoup(html, requestedPath, parseStartedAt);
    }

    private void parseCatalogInWebView(WebView web, String html, String requestedPath,
            long parseStartedAt) {
        final boolean[] completed = {false};
        final Runnable[] timeoutHolder = {null};
        timeoutHolder[0] = () -> {
            if (completed[0]) return;
            completed[0] = true;
            Log.w("KinozalPerf", "catalog JS extraction timed out; using Jsoup fallback");
            parseCatalogWithJsoup(html, requestedPath, parseStartedAt);
        };
        browserHandler.postDelayed(timeoutHolder[0], 4000);

        String script = "(function(){try{"
                + "var rows=document.querySelectorAll('table.t_peer tr'),out=[],seen=Object.create(null);"
                + "for(var i=0;i<rows.length;i++){var row=rows[i],cells=row.children,nameCell=null;"
                + "for(var c=0;c<cells.length;c++){var cell=cells[c];"
                + "if(cell.tagName==='TD'&&cell.classList.contains('nam')){nameCell=cell;break;}}"
                + "if(!nameCell)continue;var links=nameCell.children;"
                + "for(var a=0;a<links.length;a++){var link=links[a];"
                + "if(link.tagName!=='A'||(link.getAttribute('href')||'').indexOf('details.php?id=')<0)continue;"
                + "var title=(link.innerText||link.textContent||'').trim(),href=link.href||link.getAttribute('href'),releaseType=/^r[012]$/.test(link.className)?link.className:'r0';"
                + "if(title.length<3||!href||seen[href])continue;seen[href]=1;"
                + "function cellText(n){return cells.length>n?(cells[n].innerText||cells[n].textContent||'').trim():'—';}"
                + "out.push({title:title,href:href,releaseType:releaseType,size:cellText(3),seeds:cellText(4),"
                + "leeches:cellText(5),uploaded:cellText(6)});}}"
                + "return JSON.stringify(out);"
                + "}catch(e){return '[]';}})()";

        web.evaluateJavascript(script, value -> {
            if (completed[0]) return;
            completed[0] = true;
            if (timeoutHolder[0] != null) browserHandler.removeCallbacks(timeoutHolder[0]);
            try {
                String json = new org.json.JSONArray("[" + value + "]").getString(0);
                org.json.JSONArray array = new org.json.JSONArray(json);
                List<Torrent> parsed = new ArrayList<>(array.length());
                for (int i = 0; i < array.length(); i++) {
                    org.json.JSONObject item = array.optJSONObject(i);
                    if (item == null) continue;
                    Torrent torrent = new Torrent();
                    torrent.title = item.optString("title", "").trim();
                    torrent.href = item.optString("href", "").trim();
                    torrent.releaseType = ReleaseTypeStyle.normalizeReleaseType(item.optString("releaseType", "r0"));
                    if (torrent.title.length() < 3 || torrent.href.isEmpty()) continue;
                    torrent.size = item.optString("size", "—");
                    torrent.seeds = item.optString("seeds", "—");
                    torrent.leeches = item.optString("leeches", "—");
                    torrent.uploaded = item.optString("uploaded", "—");
                    parsed.add(torrent);
                }
                logBrowsePerf("catalog-js-extract",
                        android.os.SystemClock.elapsedRealtime() - parseStartedAt,
                        "htmlChars=" + html.length() + " torrents=" + parsed.size());
                if (parsed.isEmpty()) {
                    Log.w("KinozalPerf", "catalog JS returned no rows; using Jsoup fallback");
                    parseCatalogWithJsoup(html, requestedPath, parseStartedAt);
                } else {
                    finishCatalogLoad(html, requestedPath, parsed);
                }
            } catch (Exception e) {
                Log.w("KinozalPerf", "catalog JS result failed; using Jsoup fallback", e);
                parseCatalogWithJsoup(html, requestedPath, parseStartedAt);
            }
        });
    }

    private void parseCatalogWithJsoup(String html, String requestedPath, long parseStartedAt) {
        executeSafely(io, () -> {
            try {
                long domStartedAt = android.os.SystemClock.elapsedRealtime();
                Document document = Jsoup.parse(html, client.getMirror());
                long domDuration = android.os.SystemClock.elapsedRealtime() - domStartedAt;
                long extractStartedAt = android.os.SystemClock.elapsedRealtime();
                List<Torrent> parsed = parseTorrents(document);
                long extractDuration = android.os.SystemClock.elapsedRealtime() - extractStartedAt;
                logBrowsePerf("catalog-dom-parse", domDuration, "htmlChars=" + html.length());
                logBrowsePerf("catalog-extract", extractDuration, "torrents=" + parsed.size());
                logBrowsePerf("catalog-parse",
                        android.os.SystemClock.elapsedRealtime() - parseStartedAt,
                        "htmlChars=" + html.length() + " torrents=" + parsed.size() + " fallback=jsoup");
                runOnUiThread(() -> finishCatalogLoad(html, requestedPath, parsed));
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!java.util.Objects.equals(currentPath, requestedPath)) return;
                    progress.setVisibility(View.GONE);
                    status.setText("Ошибка обработки каталога");
                    addEmpty("Не удалось обработать список раздач: " + safe(e.getMessage()));
                });
            }
        });
    }

    private void finishCatalogLoad(String html, String requestedPath, List<Torrent> parsed) {
        if (!java.util.Objects.equals(currentPath, requestedPath)) return;
        // Keep a foreground catalogue response visible even if a background feed
        // changed the active feed container while parsing was running.
        if (!"browse".equals(activeFeedScreen)) activateBrowseScreen();
        lastHtml = html;
        progress.setVisibility(View.GONE);
        torrents.clear();
        torrents.addAll(parsed);
        setCatalogStatus("Раздач", parsed.size());
        long renderStartedAt = android.os.SystemClock.elapsedRealtime();
        renderTorrents(parsed);
        long renderDuration = android.os.SystemClock.elapsedRealtime() - renderStartedAt;
        long totalDuration = browsePerfStartedAtMs > 0
                ? android.os.SystemClock.elapsedRealtime() - browsePerfStartedAtMs : -1;
        logBrowsePerf("catalog-render", renderDuration,
                "totalSinceTap=" + totalDuration + "ms torrents=" + parsed.size());
        browsePerfStartedAtMs = 0L;
        if (parsed.isEmpty()) addEmpty("Страница загружена, но раздачи не найдены. Возможно, фильтр не применился.");
    }

    private List<Torrent> parseTorrents(Document doc) {
        List<Torrent> out = new ArrayList<>();
        java.util.HashSet<String> seenHrefs = new java.util.HashSet<>();

        // Kinozal mirrors do not all keep the same table class on search results.
        // First use the normal catalogue rows, then fall back to any result row
        // containing a details.php link. This keeps search working when the
        // server renders its results with the alternate tables3 markup.
        Elements rows = doc.select("table.t_peer tr");
        if (rows.isEmpty()) rows = doc.select("tr:has(a[href*=details.php?id=])");
        for (Element row : rows) {
            Elements cells = row.children();
            Element nameCell = row.selectFirst("td.nam");
            if (nameCell == null) {
                Element firstDetailsLink = row.selectFirst("a[href*=details.php?id=]");
                if (firstDetailsLink != null) nameCell = firstDetailsLink.closest("td");
            }
            if (nameCell == null) continue;

            for (Element anchor : nameCell.select("> a[href*=details.php?id=]")) {
                String name = anchor.text().replaceAll("\\s+", " ").trim();
                if (name.length() < 3) continue;
                String href = anchor.absUrl("href");
                if (href.isEmpty()) href = anchor.attr("href").trim();
                if (href.isEmpty() || !seenHrefs.add(href)) continue;

                int nameIndex = cells.indexOf(nameCell);
                int offset = nameIndex >= 0 ? nameIndex : 1;
                Torrent torrent = new Torrent();
                torrent.title = name;
                torrent.href = href;
                torrent.releaseType = ReleaseTypeStyle.normalizeReleaseType(anchor.className());
                torrent.size = cells.size() > offset + 2 ? cells.get(offset + 2).text().trim() : "—";
                torrent.seeds = cells.size() > offset + 3 ? cells.get(offset + 3).text().trim() : "—";
                torrent.leeches = cells.size() > offset + 4 ? cells.get(offset + 4).text().trim() : "—";
                torrent.uploaded = cells.size() > offset + 5 ? cells.get(offset + 5).text().trim() : "—";
                out.add(torrent);
            }
        }
        return out;
    }

    private void setSearchSort(String key) {
        if (key.equals(searchSort)) searchSortDescending = !searchSortDescending;
        else { searchSort = key; searchSortDescending = true; }
        // Keep the sort controls attached: rebuilding the whole list steals DPAD
        // focus for a frame on Android TV. Only the result rows are refreshed.
        renderTorrents(torrents);
    }

    private void setLocalSort(String key) {
        if (key.equals(localSort)) localSortDescending = !localSortDescending;
        else {
            localSort = key;
            localSortDescending = true;
        }
        if ("local:favorites".equals(currentPath)) {
            java.util.List<Torrent> values = new ArrayList<>(readFavorites().values());
            java.util.Collections.reverse(values);
            activeLocalItems = new ArrayList<>(values);
            renderTorrents(filterLocalItems(values));
        } else if ("local:recently-viewed".equals(currentPath)) {
            java.util.List<Torrent> values = new ArrayList<>(readRecentlyViewed().values());
            java.util.Collections.sort(values, (a, b) -> Long.compare(b.viewedAt, a.viewedAt));
            activeLocalItems = new ArrayList<>(values);
            renderTorrents(filterLocalItems(values));
        }
    }

    private double sizeValue(String value) {
        if (value == null) return 0;
        String normalized = value.replace(',', '.').replaceAll("[^0-9.]", "");
        double number;
        try { number = Double.parseDouble(normalized); } catch (Exception e) { return 0; }
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("tb") || lower.contains("тб")) return number * 1024d * 1024d;
        if (lower.contains("gb") || lower.contains("гб")) return number * 1024d;
        if (lower.contains("mb") || lower.contains("мб")) return number;
        return number;
    }

    private String dateValue(String value) {
        if (value == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2})[.\\-/](\\d{1,2})[.\\-/](\\d{2,4})").matcher(value);
        if (m.find()) {
            String y = m.group(3).length() == 2 ? "20" + m.group(3) : m.group(3);
            return String.format(java.util.Locale.ROOT, "%04d-%02d-%02d",
                    Integer.parseInt(y), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
        }
        return value;
    }

    private void renderTorrents(List<Torrent> items) {
        if (list == null) return;
        List<Torrent> displayItems = new ArrayList<>(items);
        boolean isSearch = currentPath != null && currentPath.contains("s=");
        if (isSearch) {
            if (searchSortBar == null || searchSortBar.getParent() != list) {
                searchSortBar = new LinearLayout(this);
                searchSortBar.setGravity(Gravity.CENTER_VERTICAL);
                searchSortBar.setPadding(dp(8), dp(4), dp(8), dp(8));
                sortDateButton = button("");
                sortSizeButton = button("");
                sortSeedsButton = button("");
                for (Button b : new Button[]{sortDateButton, sortSizeButton, sortSeedsButton}) {
                    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(38), 1f);
                    p.rightMargin = dp(5);
                    searchSortBar.addView(b, p);
                }
                sortDateButton.setOnClickListener(v -> setSearchSort("date"));
                sortSizeButton.setOnClickListener(v -> setSearchSort("size"));
                sortSeedsButton.setOnClickListener(v -> setSearchSort("seeds"));
                list.addView(searchSortBar);
            } else {
                // Preserve the attached sort bar and its focused child.
                for (int i = list.getChildCount() - 1; i >= 0; i--) {
                    if (list.getChildAt(i) != searchSortBar) list.removeViewAt(i);
                }
            }
            sortDateButton.setText("Дата" + ("date".equals(searchSort) ? (searchSortDescending ? " ↓" : " ↑") : ""));
            sortSizeButton.setText("Размер" + ("size".equals(searchSort) ? (searchSortDescending ? " ↓" : " ↑") : ""));
            sortSeedsButton.setText("Сиды" + ("seeds".equals(searchSort) ? (searchSortDescending ? " ↓" : " ↑") : ""));
            java.util.Collections.sort(displayItems, (a, b) -> {
                int cmp;
                if ("size".equals(searchSort)) cmp = Double.compare(sizeValue(a.size), sizeValue(b.size));
                else if ("seeds".equals(searchSort)) cmp = Integer.compare(parseInt(a.seeds), parseInt(b.seeds));
                else cmp = dateValue(a.uploaded).compareTo(dateValue(b.uploaded));
                return searchSortDescending ? -cmp : cmp;
            });
        } else {
            list.removeAllViews();
            searchSortBar = null;
            sortDateButton = sortSizeButton = sortSeedsButton = null;
        }
        boolean recentList = "local:recently-viewed".equals(currentPath);
        boolean favoritesList = "local:favorites".equals(currentPath);
        boolean localManageList = recentList || favoritesList;
        if (localManageList) {
            LinearLayout localSortBar = new LinearLayout(this);
            localSortBar.setGravity(Gravity.CENTER_VERTICAL);
            localSortBar.setPadding(dp(8), dp(4), dp(8), dp(8));
            Button localDateButton = button("");
            Button localSizeButton = button("");
            Button localSeedsButton = button("");
            Button[] localSortButtons = {localDateButton, localSizeButton, localSeedsButton};
            String[] localSortKeys = recentList
                    ? new String[]{"viewed", "size", "seeds"}
                    : new String[]{"date", "size", "seeds"};
            String[] localSortTitles = recentList
                    ? new String[]{"Просмотр", "Размер", "Сиды"}
                    : new String[]{"Дата", "Размер", "Сиды"};
            for (int i = 0; i < localSortButtons.length; i++) {
                final String key = localSortKeys[i];
                Button b = localSortButtons[i];
                b.setText(localSortTitles[i] + (key.equals(localSort)
                        ? (localSortDescending ? " ↓" : " ↑") : ""));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(38), 1f);
                p.rightMargin = dp(5);
                localSortBar.addView(b, p);
                b.setOnClickListener(v -> setLocalSort(key));
            }
            list.addView(localSortBar);
            if (recentList) {
                java.util.Collections.sort(displayItems, (a, b) -> Long.compare(a.viewedAt, b.viewedAt));
                if (localSortDescending) java.util.Collections.reverse(displayItems);
            } else if (!"recent".equals(localSort)) {
                java.util.Collections.sort(displayItems, (a, b) -> {
                    int cmp;
                    if ("size".equals(localSort)) cmp = Double.compare(sizeValue(a.size), sizeValue(b.size));
                    else if ("seeds".equals(localSort)) cmp = Integer.compare(parseInt(a.seeds), parseInt(b.seeds));
                    else cmp = dateValue(a.uploaded).compareTo(dateValue(b.uploaded));
                    return localSortDescending ? -cmp : cmp;
                });
            }
        }
        if (recentList) addHistoryClearButton();
        if (favoritesList) addFavoritesClearButton();

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(8), dp(14), dp(8));
        TextView titleHeader = text("НАЗВАНИЕ РАЗДАЧИ", 11, TEAL, true);
        header.addView(titleHeader, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView sizeHeader = text("РАЗМЕР", 11, TEAL, true);
        sizeHeader.setGravity(Gravity.CENTER);
        header.addView(sizeHeader, new LinearLayout.LayoutParams(dp(85), -2));
        TextView dateHeader = text(recentList ? "ПРОСМОТРЕНО" : "ДАТА", 11, TEAL, true);        dateHeader.setGravity(Gravity.CENTER);
        header.addView(dateHeader, new LinearLayout.LayoutParams(dp(96), -2));
        TextView seedsHeader = text("СИДЫ", 11, TEAL, true);
        seedsHeader.setGravity(Gravity.CENTER);
        header.addView(seedsHeader, new LinearLayout.LayoutParams(dp(55), -2));
        TextView leechesHeader = text("ЛИЧИ", 11, TEAL, true);
        leechesHeader.setGravity(Gravity.CENTER);
        header.addView(leechesHeader, new LinearLayout.LayoutParams(dp(55), -2));
        headerRow.addView(header, new LinearLayout.LayoutParams(0, -2, 1f));
        if (localManageList) headerRow.addView(new View(this), new LinearLayout.LayoutParams(dp(52), dp(1)));
        list.addView(headerRow);

        for (Torrent t : displayItems) {
            LinearLayout card = new LinearLayout(this);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(14), dp(8), dp(14), dp(8));
            card.setBackground(shape(PANEL, 0));
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(0, dp(66), 1f);
            TextView name = text(t.title, 16, ReleaseTypeStyle.color(t.releaseType), true); name.setMaxLines(2);
            card.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView size = text(displayTorrentValue(t.size), 13, GOLD, false);
            size.setGravity(Gravity.CENTER);
            card.addView(size, new LinearLayout.LayoutParams(dp(85), -2));
            TextView uploaded = text(recentList ? formatViewedAt(t.viewedAt)
                    : displayTorrentValue(t.uploaded), 12, Color.rgb(170, 205, 180), false);
            uploaded.setGravity(Gravity.CENTER);
            uploaded.setMaxLines(2);
            card.addView(uploaded, new LinearLayout.LayoutParams(dp(96), -2));
            TextView seeds = text(displayTorrentValue(t.seeds), 13, TEAL, true);
            seeds.setGravity(Gravity.CENTER);
            card.addView(seeds, new LinearLayout.LayoutParams(dp(55), -2));
            TextView leeches = text(displayTorrentValue(t.leeches), 13, RED, true);
            leeches.setGravity(Gravity.CENTER);
            card.addView(leeches, new LinearLayout.LayoutParams(dp(55), -2));
            card.setFocusable(true);
            // Do not prefetch release pages on focus. The authenticated WebView
            // is a single shared renderer for feeds, authorization and card details;
            // speculative requests can occupy it and make an explicit card click
            // wait behind unrelated work. Details are fetched only on user action.
            card.setOnFocusChangeListener((v, focused) ->
                    v.setBackground(shape(focused ? Color.rgb(57, 68, 70) : PANEL, focused ? GOLD : 0)));
            card.setOnClickListener(v -> showTorrent(t));

            LinearLayout itemRow = new LinearLayout(this);
            itemRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams itemParams = new LinearLayout.LayoutParams(-1, dp(66));
            itemParams.bottomMargin = dp(5);
            itemRow.addView(card, cardParams);
            if (localManageList) {
                View delete = new View(this) {
                    private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    @Override protected void onDraw(android.graphics.Canvas canvas) {
                        super.onDraw(canvas);
                        paint.setColor(GOLD);
                        paint.setStyle(android.graphics.Paint.Style.STROKE);
                        paint.setStrokeWidth(dp(3.2f));
                        paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                        paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                        float cx = getWidth() / 2f;
                        canvas.save();
                        canvas.scale(0.70f, 0.70f, cx, getHeight() / 2f);
                        float top = dp(7), bottom = getHeight() - dp(7);
                        float w = dp(29), left = cx - w / 2f, right = cx + w / 2f;
                        canvas.drawRoundRect(cx - dp(8), top, cx + dp(8), top + dp(7), dp(3), dp(3), paint);
                        canvas.drawRoundRect(left - dp(5), top + dp(10), right + dp(5), top + dp(18), dp(7), dp(7), paint);
                        android.graphics.Path body = new android.graphics.Path();
                        body.moveTo(left - dp(2), top + dp(18));
                        body.lineTo(left + dp(1), bottom - dp(5));
                        body.quadTo(left + dp(2), bottom, left + dp(8), bottom);
                        body.lineTo(right - dp(8), bottom);
                        body.quadTo(right - dp(2), bottom, right - dp(1), bottom - dp(5));
                        body.lineTo(right + dp(2), top + dp(18));
                        canvas.drawPath(body, paint);
                        for (int i = -1; i <= 1; i++) {
                            float x = cx + i * dp(8);
                            canvas.drawLine(x, top + dp(28), x, bottom - dp(5), paint);
                        }
                        canvas.restore();
                    }
                };
                delete.setContentDescription(recentList ? "Удалить из истории" : "Удалить из избранного");
                delete.setFocusable(true);
                delete.setClickable(true);
                delete.setOnFocusChangeListener((v, focused) ->
                        v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : Color.TRANSPARENT,
                                focused ? GOLD : 0)));
                delete.setOnClickListener(v -> {
                    if (recentList) removeRecentlyViewed(t.href);
                    else removeFavorite(t.href);
                });
                LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(dp(52), dp(54));
                deleteParams.leftMargin = dp(10);
                itemRow.addView(delete, deleteParams);
            }
            list.addView(itemRow, itemParams);
        }
        if (!recentList) {
            LinearLayout pages = new LinearLayout(this); pages.setGravity(Gravity.RIGHT);
            Button prev = button("← Назад"); Button next = button("Далее →");
            LinearLayout.LayoutParams prevParams = new LinearLayout.LayoutParams(-2, -1);
            prevParams.rightMargin = dp(10);
            pages.addView(prev, prevParams);
            pages.addView(next, new LinearLayout.LayoutParams(-2, -1));
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(52)); pp.topMargin = dp(10); list.addView(pages, pp);
            if (favoritesList) {
                prev.setOnClickListener(v -> showMessage("В избранном отображаются все сохранённые раздачи."));
                next.setOnClickListener(v -> showMessage("В избранном отображаются все сохранённые раздачи."));
            } else {
                prev.setOnClickListener(v -> changePage(-1)); next.setOnClickListener(v -> changePage(1));
            }
        }
        animateContentTransition(list);
    }

    private void changePage(int delta) {
        int next = Math.max(0, page + delta); if (next == page) return; page = next;
        String path = currentPath + (currentPath.contains("?") ? "&" : "?") + "page=" + (page + 1);
        load(path, currentTitle);
    }

    private static final String SEARCH_HISTORY_KEY = "search_history";

    private java.util.ArrayList<String> readSearchHistory() {
        java.util.ArrayList<String> history = new java.util.ArrayList<>();
        String raw = getSharedPreferences(PREFS, MODE_PRIVATE).getString(SEARCH_HISTORY_KEY, "[]");
        try {
            org.json.JSONArray array = new org.json.JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "").trim();
                if (!value.isEmpty() && !history.contains(value)) history.add(value);
            }
        } catch (Exception ignored) { }
        return history;
    }

    private void saveSearchHistory(String query) {
        java.util.ArrayList<String> history = readSearchHistory();
        history.remove(query);
        history.add(0, query);
        while (history.size() > 30) history.remove(history.size() - 1);
        org.json.JSONArray array = new org.json.JSONArray();
        for (String value : history) array.put(value);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(SEARCH_HISTORY_KEY, array.toString()).apply();
    }

    private void showSearchHistory() {
        java.util.ArrayList<String> history = readSearchHistory();
        if (history.isEmpty()) {
            showMessage("История поиска пока пуста");
            return;
        }
        String[] items = history.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("История поиска")
                .setItems(items, (dialog, which) -> {
                    search.setText(items[which]);
                    search.setSelection(search.length());
                    submitSearch();
                })
                .setNeutralButton("Очистить", (dialog, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .remove(SEARCH_HISTORY_KEY).apply();
                    showMessage("История поиска очищена");
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private static final int REQUEST_VOICE_SEARCH = 7401;

    private void startVoiceSearch() {
        android.content.Intent intent = new android.content.Intent(
                android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU");
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Скажите название фильма или раздачи");
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try {
            startActivityForResult(intent, REQUEST_VOICE_SEARCH);
        } catch (android.content.ActivityNotFoundException e) {
            showMessage("На устройстве не найдено приложение для голосового ввода.");
        } catch (Exception e) {
            showMessage("Не удалось запустить голосовой ввод: " + safe(e.getMessage()));
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        TvHomeChannels.onBrowsableRequestResult(this, requestCode);

        if (requestCode == REQUEST_CLOUDFLARE_ACTIVITY) {
            if (resultCode == RESULT_OK && activityBrowserSession.getWebView() != null
                    && !isFinishing() && !isDestroyed()) {
                // Import only cf_clearance. uid/pass and the active Kinozal login
                // remain untouched in both browser and native cookie stores.
                executeSafely(sessionPersistenceIo, () -> {
                    CookieManager manager = browserSessions.cookies();
                    manager.flush();
                    String cookies = manager.getCookie(client.getMirror());
                    boolean updated = false;
                    try {
                        updated = client.updateCloudflareClearanceCookie(cookies);
                    } catch (Exception e) {
                        AuthDiagnostics.log(MainActivity.this, "CF_CLEARANCE_HANDOFF_FAILED",
                                "reason=" + safe(e.getMessage()));
                    }
                    final boolean clearanceUpdated = updated;
                    browserHandler.post(() -> {
                        String retry = pendingCloudflareChallengeUrl;
                        if (retry == null || retry.isEmpty()) retry = activeBrowserRequestUrl;
                        pendingCloudflareChallengeUrl = "";
                        if (!clearanceUpdated) {
                            cloudflareChallengeInProgress = false;
                            cloudflareWindowForChallenge = false;
                            client.getCloudflareChallengeController().onChallengeDismissed();
                            AuthDiagnostics.log(MainActivity.this, "CF_ACTIVITY_RETURN",
                                    "success=false; cf_clearance missing; callbackPreserved="
                                    + (pendingBrowserCallback != null));
                            showMessage("Cloudflare не выдал cf_clearance. Запрос каталога не возобновлён.");
                            return;
                        }
                        cloudflareChallengeInProgress = false;
                        cloudflareWindowForChallenge = false;
                        browserResponseProcessing = false;
                        client.getCloudflareChallengeController().onChallengeFinished();
                        if (pendingBrowserCallback != null && retry != null && !retry.isEmpty()) {
                            // Re-arm the same request owner before navigating. This lets
                            // onPageFinished deliver HTML to the original callback instead
                            // of loading a detached page with no consumer.
                            activeBrowserRequestUrl = retry;
                            browserRequestInFlight = true;
                            activityBrowserSession.getWebView().stopLoading();
                            activityBrowserSession.getWebView().loadUrl(retry);
                            AuthDiagnostics.log(MainActivity.this, "CF_REQUEST_RESUMED",
                                    "callbackPreserved=true, url=" + safeWebViewLogUrl(retry)
                                    + ", queuedRequests=" + browserRequestQueue.size());
                        } else {
                            browserRequestInFlight = false;
                            activeBrowserRequestUrl = "";
                            AuthDiagnostics.log(MainActivity.this, "CF_REQUEST_RESUMED",
                                    "callbackPreserved=false, queuedRequests=" + browserRequestQueue.size());
                            runNextBrowserRequest();
                            if (retry == null || retry.isEmpty()) {
                                showMessage("Проверка Cloudflare пройдена. Сессия Kinozal сохранена.");
                            }
                        }
                    });
                });
            } else {
                cloudflareChallengeInProgress = false;
                cloudflareWindowForChallenge = false;
                browserResponseProcessing = false;
                pendingCloudflareChallengeUrl = "";
                client.getCloudflareChallengeController().onChallengeDismissed();
                AuthDiagnostics.log(this, "CF_ACTIVITY_RETURN", "success=false; challenge cancelled");
                if (pendingBrowserCallback != null) {
                    BrowserPageCallback cb = pendingBrowserCallback;
                    cb.onPage(null, "Проверка Cloudflare не завершена.");
                }
            }
            return;
        }

        if (requestCode == REQUEST_VOICE_SEARCH) {
            if (resultCode != RESULT_OK || data == null) return;
            java.util.ArrayList<String> results = data.getStringArrayListExtra(
                    android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty()) {
                String recognized = results.get(0);
                if (recognized != null && !recognized.trim().isEmpty() && search != null) {
                    String query = recognized.trim();
                    search.setText(query);
                    search.setSelection(search.length());
                    submitSearch();
                }
            }
            return;
        }

        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQUEST_BACKUP_EXPORT) {
            writeBackupToUri(data.getData());
            return;
        }
        if (requestCode == REQUEST_FEED_DIAGNOSTICS_EXPORT) {
            writeFeedDiagnosticsToUri(data.getData());
            return;
        }
        if (requestCode == REQUEST_TORRENT_SAVE) {
            writeTorrentToUri(data.getData());
            return;
        }
        if (requestCode == REQUEST_BACKUP_IMPORT) {
            new AlertDialog.Builder(this).setTitle("Восстановить резервную копию?")
                    .setMessage("Избранное, история и сохранённые настройки будут заменены данными из файла. Текущие данные рекомендуется предварительно сохранить.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Восстановить", (dialog, which) -> restoreBackupFromUri(data.getData()))
                    .show();
        }
    }

    private android.widget.Spinner addFilterSpinner(LinearLayout parent, String label,
            FilterOption[] options, int selectedIndex) {
        TextView caption = text(label, 13, GOLD, true);
        LinearLayout.LayoutParams captionParams = new LinearLayout.LayoutParams(-1, -2);
        captionParams.topMargin = dp(9);
        captionParams.bottomMargin = dp(3);
        parent.addView(caption, captionParams);
        android.widget.Spinner spinner = new android.widget.Spinner(this);
        ArrayAdapter<FilterOption> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, Math.min(selectedIndex, options.length - 1)));
        spinner.setFocusable(true);
        spinner.setFocusableInTouchMode(false);
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, dp(43)));
        return spinner;
    }

    private void showTorrentFilter() {
        final FilterOption[] categories = {
            new FilterOption("Поиск по разделам", "0"),
            new FilterOption("Все сериалы", "1001"),
            new FilterOption("Сериал - Русский", "45"),
            new FilterOption("Сериал - Буржуйский", "46"),
            new FilterOption("Все фильмы", "1002"),
            new FilterOption("Кино - Комедия", "8"),
            new FilterOption("Кино - Боевик / Военный", "6"),
            new FilterOption("Кино - Триллер / Детектив", "15"),
            new FilterOption("Кино - Драма", "17"),
            new FilterOption("Кино - Мелодрама", "35"),
            new FilterOption("Кино - Индийское", "39"),
            new FilterOption("Кино - Фантастика", "13"),
            new FilterOption("Кино - Фэнтези", "14"),
            new FilterOption("Кино - Ужас / Мистика", "24"),
            new FilterOption("Кино - Приключения", "11"),
            new FilterOption("Кино - Наше Кино", "10"),
            new FilterOption("Кино - Исторический", "9"),
            new FilterOption("Кино - Азиатский", "47"),
            new FilterOption("Кино - Документальный", "18"),
            new FilterOption("Кино - Спорт", "37"),
            new FilterOption("Кино - Детский / Семейный", "12"),
            new FilterOption("Кино - Классика", "7"),
            new FilterOption("Кино - Концерт", "48"),
            new FilterOption("Кино - Передачи / ТВ-шоу", "49"),
            new FilterOption("Кино - ТВ-шоу Мир", "50"),
            new FilterOption("Кино - Театр, Опера, Балет", "38"),
            new FilterOption("Кино - Эротика", "16"),
            new FilterOption("Все мульты", "1003"),
            new FilterOption("Мульт - Буржуйский", "21"),
            new FilterOption("Мульт - Русский", "22"),
            new FilterOption("Мульт - Аниме", "20"),
            new FilterOption("Вся музыка", "1004"),
            new FilterOption("Музыка - Буржуйская", "3"),
            new FilterOption("Музыка - Русская", "4"),
            new FilterOption("Музыка - Сборники", "5"),
            new FilterOption("Музыка - Классическая", "42"),
            new FilterOption("Шоу, концерты, спорт", "1006"),
            new FilterOption("Другое - АудиоКниги", "2"),
            new FilterOption("Другое - Видеоклипы", "1"),
            new FilterOption("Другое - Игры", "23"),
            new FilterOption("Другое - Программы", "32"),
            new FilterOption("Другое - Дизайн / Графика", "40"),
            new FilterOption("Другое - Библиотека", "41")
        };
        final FilterOption[] formats = {
            new FilterOption("Все форматы", "0"),
            new FilterOption("Рипы HD (1080/720)", "3"),
            new FilterOption("1080", "3001"),
            new FilterOption("720", "3002"),
            new FilterOption("Рипы DVD и BD (HD)", "1"),
            new FilterOption("HD Blu-Ray и Remux", "4"),
            new FilterOption("DVD-5 и DVD-9", "2"),
            new FilterOption("Рипы TV", "5"),
            new FilterOption("3D", "6"),
            new FilterOption("4K", "7"),
            new FilterOption("Lossless", "51"),
            new FilterOption("MP3 и AAC", "52"),
            new FilterOption("Компьютер", "61"),
            new FilterOption("Приставка", "62"),
            new FilterOption("Мобильные устройства", "63"),
            new FilterOption("Навигация", "64")
        };
        final FilterOption[] periods = {
            new FilterOption("Не выбран", "0"),
            new FilterOption("Сегодня", "1"),
            new FilterOption("Вчера", "2"),
            new FilterOption("За 3 дня", "3"),
            new FilterOption("За неделю", "4"),
            new FilterOption("За месяц", "5"),            new FilterOption("Менее 3 ГБ", "6"),
            new FilterOption("3–10 ГБ", "7"),
            new FilterOption("10–50 ГБ", "8"),
            new FilterOption("50–250 ГБ", "9"),
            new FilterOption("250 ГБ и выше", "10"),
            new FilterOption("Золотая раздача", "11"),
            new FilterOption("Серебряная раздача", "12")
        };
        final FilterOption[] searchIn = {
            new FilterOption("В названии", "0"),
            new FilterOption("Персона", "1"),
            new FilterOption("Жанры", "2"),
            new FilterOption("Формула", "3")
        };
        final FilterOption[] sortBy = {
            new FilterOption("Залит", "0"), new FilterOption("Сидам", "1"),
            new FilterOption("Пирам", "2"), new FilterOption("Размер", "3"),
            new FilterOption("Комментарии", "4"), new FilterOption("Скачали", "5"),
            new FilterOption("Последний комментарий", "6")
        };
        final FilterOption[] direction = {
            new FilterOption("По убыванию", "0"), new FilterOption("По возрастанию", "1")
        };
        FilterOption[] years = new FilterOption[128];
        years[0] = new FilterOption("Все года", "0");
        for (int i = 1; i < years.length; i++) {
            int year = 2026 - (i - 1);
            years[i] = new FilterOption(String.valueOf(year), String.valueOf(year));
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(8), dp(18), dp(12));
        panel.setBackgroundColor(BG);
        scroll.addView(panel);
        TextView searchLabel = text("Поисковый запрос", 13, GOLD, true);
        panel.addView(searchLabel);
        EditText query = new EditText(this);
        query.setSingleLine(true);
        query.setTextColor(Color.WHITE);
        query.setHintTextColor(TEAL);
        query.setHint("Название раздачи");
        query.setText(search == null ? "" : search.getText().toString());
        query.setTextSize(fontSize(16));
        query.setSelectAllOnFocus(false);
        query.setImeOptions(EditorInfo.IME_ACTION_DONE);
        query.setBackground(shape(PANEL, TEAL));
        query.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams queryParams = new LinearLayout.LayoutParams(-1, dp(46));
        queryParams.bottomMargin = dp(5);
        panel.addView(query, queryParams);

        // Saved presets use a native single-choice AlertDialog instead of Spinner.
        // Android TV's Spinner popup did not reliably receive DPAD navigation.
        List<String> presetLabels = new ArrayList<>();
        List<Integer> presetIndexes = new ArrayList<>();
        final org.json.JSONArray storedPresets = loadAdvancedSearchPresets();
        for (int i = 0; i < storedPresets.length(); i++) {
            try {
                presetLabels.add(storedPresets.getJSONObject(i).optString("name", "Пресет " + (i + 1)));
                presetIndexes.add(i);
            } catch (Exception ignored) { }
        }
        presetLabels.add(0, "Список пресетов");
        final int[] selectedPresetPosition = {0};
        TextView presetSelector = text("Список пресетов", 15, Color.WHITE, false);
        presetSelector.setGravity(Gravity.CENTER_VERTICAL);
        presetSelector.setSingleLine(true);
        presetSelector.setEllipsize(android.text.TextUtils.TruncateAt.END);
        presetSelector.setPadding(dp(12), 0, dp(12), 0);
        presetSelector.setFocusable(true);
        presetSelector.setFocusableInTouchMode(false);
        presetSelector.setClickable(true);
        presetSelector.setBackground(shape(PANEL, TEAL));
        presetSelector.setOnFocusChangeListener((view, focused) ->
                view.setBackground(shape(PANEL, focused ? GOLD : TEAL)));
        panel.addView(presetSelector, new LinearLayout.LayoutParams(-1, dp(43)));

        CheckBox remember = new CheckBox(this);
        remember.setText("Запомнить параметры фильтра");
        remember.setTextColor(Color.WHITE);
        remember.setButtonTintList(android.content.res.ColorStateList.valueOf(GOLD));
        remember.setChecked(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean("advanced_search_remember", true));
        panel.addView(remember);

        Button addPreset = button("+  Добавить пресет");
        addPreset.setTextSize(fontSize(14));
        panel.addView(addPreset, new LinearLayout.LayoutParams(-1, dp(42)));
        Button deletePreset = button("Удалить выбранный пресет");
        deletePreset.setTextSize(fontSize(13));
        LinearLayout.LayoutParams deletePresetParams = new LinearLayout.LayoutParams(-1, dp(40));
        deletePresetParams.topMargin = dp(5);
        panel.addView(deletePreset, deletePresetParams);

        android.widget.Spinner where = addFilterSpinner(panel, "Где искать", searchIn, 0);
        android.widget.Spinner category = addFilterSpinner(panel, "Раздел", categories, 0);
        android.widget.Spinner format = addFilterSpinner(panel, "Формат", formats, 0);
        android.widget.Spinner year = addFilterSpinner(panel, "Год выхода", years, 0);
        android.widget.Spinner period = addFilterSpinner(panel, "Фильтр поиска", periods, 0);
        android.widget.Spinner sort = addFilterSpinner(panel, "Сортировка результата", sortBy, 0);
        android.widget.Spinner order = addFilterSpinner(panel, "Направление сортировки", direction, 0);

        android.widget.Spinner[] filterSpinners = {where, category, format, year, period, sort, order};
        FilterOption[][] filterOptions = {searchIn, categories, formats, years, periods, sortBy, direction};
        java.util.function.Consumer<org.json.JSONObject> restorePreset = preset -> {
            query.setText(preset.optString("q", ""));
            String[] keys = {"g", "c", "v", "d", "w", "t", "f"};
            for (int i = 0; i < keys.length; i++) {
                String value = preset.optString(keys[i], "0");
                for (int j = 0; j < filterOptions[i].length; j++) {
                    if (value.equals(filterOptions[i][j].value)) {
                        filterSpinners[i].setSelection(j);
                        break;
                    }
                }
            }
        };
        presetSelector.setOnClickListener(v -> {
            String[] choices = presetLabels.toArray(new String[0]);
            AlertDialog chooser = new AlertDialog.Builder(this)
                    .setTitle("Список пресетов")
                    .setSingleChoiceItems(choices, selectedPresetPosition[0], (choiceDialog, which) -> {
                        selectedPresetPosition[0] = which;
                        presetSelector.setText(presetLabels.get(which));
                        if (which > 0) {
                            try {
                                int storedIndex = presetIndexes.get(which - 1);
                                restorePreset.accept(storedPresets.getJSONObject(storedIndex));
                            } catch (Exception e) {
                                showMessage("Не удалось открыть пресет поиска.");
                            }
                        }
                        choiceDialog.dismiss();
                    })
                    .setNegativeButton("Закрыть", null)
                    .create();
            chooser.show();
            chooser.getWindow().setBackgroundDrawable(shape(BG, TEAL));
        });
        if (remember.isChecked()) {
            try {
                String last = getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getString("advanced_search_last", "");
                if (!last.isEmpty()) restorePreset.accept(new org.json.JSONObject(last));
            } catch (Exception ignored) { }
        }
        addPreset.setOnClickListener(v -> {
            EditText nameInput = new EditText(this);
            nameInput.setSingleLine(true);
            nameInput.setHint("Название пресета");
            nameInput.setTextColor(Color.WHITE);
            nameInput.setHintTextColor(TEAL);
            nameInput.setBackground(shape(PANEL, TEAL));
            new AlertDialog.Builder(this).setTitle("Новый пресет")
                    .setView(nameInput).setNegativeButton("Отмена", null)
                    .setPositiveButton("Сохранить", (d, whichButton) -> {
                        String enteredName = nameInput.getText().toString().trim();
                        final String name = enteredName.isEmpty()
                                ? "Поиск " + (storedPresets.length() + 1) : enteredName;
                        try {
                            org.json.JSONObject preset = new org.json.JSONObject();
                            preset.put("name", name);
                            preset.put("q", query.getText().toString().trim());
                            String[] keys = {"g", "c", "v", "d", "w", "t", "f"};
                            for (int i = 0; i < keys.length; i++)
                                preset.put(keys[i], ((FilterOption) filterSpinners[i].getSelectedItem()).value);
                            storedPresets.put(preset);
                            presetIndexes.add(storedPresets.length() - 1);
                            presetLabels.add(name);
                            if (!saveAdvancedSearchPresets(storedPresets))
                                throw new IllegalStateException("Не удалось записать пресеты на диск");
                            selectedPresetPosition[0] = presetLabels.size() - 1;
                            presetSelector.setText(name);
                            showMessage("Пресет «" + name + "» сохранён");
                        } catch (Exception e) { showMessage("Не удалось сохранить пресет."); }
                    }).show();
        });
        deletePreset.setOnClickListener(v -> {
            int selectedPosition = selectedPresetPosition[0];
            if (selectedPosition <= 0 || selectedPosition > presetIndexes.size()) {
                showMessage("Сначала выберите пресет для удаления");
                return;
            }
            int storedIndex = presetIndexes.get(selectedPosition - 1);
            String presetName = presetLabels.get(selectedPosition);
            new AlertDialog.Builder(this).setTitle("Удалить пресет?")
                    .setMessage("Пресет «" + presetName + "» будет удалён.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Удалить", (d, which) -> {
                        try {
                            storedPresets.remove(storedIndex);
                            presetIndexes.clear();
                            presetLabels.clear();
                            presetLabels.add("Список пресетов");
                            for (int i = 0; i < storedPresets.length(); i++) {
                                presetLabels.add(storedPresets.getJSONObject(i)
                                        .optString("name", "Пресет " + (i + 1)));
                                presetIndexes.add(i);
                            }
                            if (!saveAdvancedSearchPresets(storedPresets))
                                throw new IllegalStateException("Не удалось записать пресеты на диск");
                            selectedPresetPosition[0] = 0;
                            presetSelector.setText("Список пресетов");
                            showMessage("Пресет удалён");
                        } catch (Exception e) { showMessage("Не удалось удалить пресет."); }
                    }).show();
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Фильтр раздач")
                .setView(scroll)
                .setNegativeButton("Отмена", null)
                .setNeutralButton("Сбросить", null)
                .setPositiveButton("Найти", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            Button apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            apply.setOnClickListener(v -> {
                String q = query.getText().toString().trim();
                try {
                    StringBuilder path = new StringBuilder("browse.php?");
                    appendFilterParam(path, "s", q);
                    appendFilterParam(path, "g", ((FilterOption) where.getSelectedItem()).value);
                    appendFilterParam(path, "c", ((FilterOption) category.getSelectedItem()).value);
                    appendFilterParam(path, "v", ((FilterOption) format.getSelectedItem()).value);
                    appendFilterParam(path, "d", ((FilterOption) year.getSelectedItem()).value);
                    appendFilterParam(path, "w", ((FilterOption) period.getSelectedItem()).value);
                    appendFilterParam(path, "t", ((FilterOption) sort.getSelectedItem()).value);
                    appendFilterParam(path, "f", ((FilterOption) order.getSelectedItem()).value);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putBoolean("advanced_search_remember", remember.isChecked()).apply();
                    if (remember.isChecked()) {
                        org.json.JSONObject last = new org.json.JSONObject();
                        last.put("q", q);
                        String[] keys = {"g", "c", "v", "d", "w", "t", "f"};
                        for (int i = 0; i < keys.length; i++)
                            last.put(keys[i], ((FilterOption) filterSpinners[i].getSelectedItem()).value);
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("advanced_search_last", last.toString()).apply();
                    }
                    if (search != null) search.setText(q);
                    page = 0;
                    String title = q.isEmpty() ? "Фильтр раздач" : "Поиск: " + q;
                    load(path.toString(), title);
                    dialog.dismiss();
                } catch (Exception e) {
                    showMessage("Не удалось сформировать параметры поиска: " + safe(e.getMessage()));
                }
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                query.setText("");
                where.setSelection(0); category.setSelection(0); format.setSelection(0);
                year.setSelection(0); period.setSelection(0); sort.setSelection(0); order.setSelection(0);
            });
        });
        dialog.show();
    }

    private org.json.JSONArray loadAdvancedSearchPresets() {
        android.content.SharedPreferences presetPrefs =
                getSharedPreferences("kinozal_search_presets", MODE_PRIVATE);
        String raw = presetPrefs.getString("presets", null);
        if (raw == null) {
            // Migrate the legacy value once, then keep both stores synchronized for
            // compatibility with backups created by earlier app versions.
            raw = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString("advanced_search_presets", "[]");
            try {
                org.json.JSONArray migrated = new org.json.JSONArray(raw);
                saveAdvancedSearchPresets(migrated);
                return migrated;
            } catch (Exception e) {
                android.util.Log.w("KinozalPresets", "Legacy presets could not be parsed", e);
                return new org.json.JSONArray();
            }
        }
        try {
            return new org.json.JSONArray(raw);
        } catch (Exception e) {
            android.util.Log.e("KinozalPresets", "Saved presets could not be parsed", e);
            return new org.json.JSONArray();
        }
    }

    private boolean saveAdvancedSearchPresets(org.json.JSONArray presets) {
        if (presets == null) return false;
        String serialized = presets.toString();
        boolean primarySaved = getSharedPreferences("kinozal_search_presets", MODE_PRIVATE)
                .edit().putString("presets", serialized).commit();
        boolean backupSaved = getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit().putString("advanced_search_presets", serialized).commit();
        String verified = getSharedPreferences("kinozal_search_presets", MODE_PRIVATE)
                .getString("presets", null);
        boolean verifiedOnDisk = serialized.equals(verified);
        if (!primarySaved || !backupSaved || !verifiedOnDisk) {
            android.util.Log.e("KinozalPresets", "Preset persistence verification failed"
                    + " primary=" + primarySaved + ", backup=" + backupSaved
                    + ", verified=" + verifiedOnDisk);
            return false;
        }
        android.util.Log.i("KinozalPresets", "Saved and verified " + presets.length() + " presets");
        return true;
    }

    private void appendFilterParam(StringBuilder path, String key, String value) throws Exception {
        if (path.length() > "browse.php?".length()) path.append('&');
        path.append(URLEncoder.encode(key, "UTF-8")).append('=')
                .append(URLEncoder.encode(value == null ? "" : value, "UTF-8"));
    }

    private void submitSearch() {
        String q = search.getText().toString().trim(); if (q.isEmpty()) return;
        AuthDiagnostics.log(this, "SEARCH_SUBMIT", "queryLength=" + q.length()
                + ", browserBusy=" + (browserRequestInFlight || pendingBrowserCallback != null)
                + ", queue=" + browserRequestQueue.size()
                + ", feedLoading=" + browserFeedLoading
                + ", tvRefresh=" + tvChannelsRefreshInProgress
                + ", pendingNavigation=" + (pendingBrowserNavigation != null)
                + ", sessionRestore=" + autoSessionRestoreInProgress);
        RuntimeDiagnostics.event("SEARCH_SUBMIT", "queryLength=" + q.length()
                + ", queue=" + browserRequestQueue.size()
                + ", inFlight=" + browserRequestInFlight);
        saveSearchHistory(q);
        try { load("browse.php?s=" + URLEncoder.encode(q, "UTF-8"), "Поиск: " + q); }
        catch (Exception e) {
            AuthDiagnostics.log(this, "SEARCH_ENCODE_FAILED", "type=" + e.getClass().getSimpleName());
            showMessage("Ошибка поиска");
        }
    }

    private void categories() { categories(null); }

    private void categories(String preferredTitle) {
        // Reuse the catalogue response instead of requesting browse.php again.
        // This avoids unnecessary duplicate traffic and reduces HTTP 429 responses.
        String cached = lastHtml;
        if (cached == null || cached.isEmpty()) {
            showMessage("Сначала загрузите каталог, затем откройте категории.");
            return;
        }
        progress.setVisibility(View.VISIBLE);
        executeSafely(io, () -> {
            try {
                Document d = Jsoup.parse(cached, client.getMirror() + "/");
                List<Category> found = new ArrayList<>();
                java.util.LinkedHashMap<String, Category> unique = new java.util.LinkedHashMap<>();

                // Kinozal exposes category navigation as ordinary links on some mirrors
                // and as query-parameter links on others. Keep the original href intact.
                for (Element a : d.select("a[href]")) {
                    String label = a.text().replaceAll("\\s+", " ").trim();
                    String href = a.attr("href").trim();
                    if (label.isEmpty() || label.length() > 90 || href.isEmpty()
                            || href.startsWith("#") || href.toLowerCase(java.util.Locale.ROOT).startsWith("javascript:")) continue;
                    String lower = href.toLowerCase(java.util.Locale.ROOT);
                    boolean categoryLink = lower.matches(".*(?:[?&](?:cat|category|browse|section|c)=|/browse\\.php\\?).*");
                    if (!categoryLink) continue;
                    String absolute = a.absUrl("href");
                    if (absolute.isEmpty()) absolute = java.net.URI.create(client.getMirror() + "/").resolve(href).toString();
                    try {
                        java.net.URI base = java.net.URI.create(client.getMirror());
                        java.net.URI target = java.net.URI.create(absolute);
                        if (!base.getHost().equalsIgnoreCase(target.getHost())) continue;
                    } catch (Exception ignored) { continue; }
                    if (lower.contains("page=") || lower.contains("sort=") || lower.contains("s=")) continue;
                    Category item = new Category(); item.title = label; item.href = absolute;
                    unique.putIfAbsent(absolute, item);
                }

                // Also support mirrors that render the section list as a select menu.
                for (Element select : d.select("select")) {
                    String field = select.attr("name").trim();
                    if (field.isEmpty()) continue;
                    for (Element option : select.select("option[value]")) {
                        String value = option.attr("value").trim();
                        String label = option.text().replaceAll("\\s+", " ").trim();
                        if (value.isEmpty() || label.isEmpty() || label.length() > 90
                                || value.equals("0") || value.equals("-1")) continue;
                        Element form = select.closest("form");
                        String action = form == null || form.attr("action").isEmpty()
                                ? client.getMirror() + "/browse.php" : form.absUrl("action");
                        if (action.isEmpty()) action = client.getMirror() + "/browse.php";
                        java.util.LinkedHashMap<String, String> params = new java.util.LinkedHashMap<>();
                        if (form != null) {
                            for (Element input : form.select("input[name]")) {
                                String type = input.attr("type").toLowerCase(java.util.Locale.ROOT);
                                if (!type.equals("submit") && !type.equals("button") && !type.equals("file")) {
                                    params.put(input.attr("name"), input.attr("value"));
                                }
                            }
                            for (Element otherSelect : form.select("select[name]")) {
                                String otherName = otherSelect.attr("name");
                                Element selectedOption = otherSelect.selectFirst("option[selected]");
                                if (otherSelect == select) params.put(otherName, value);
                                else if (selectedOption != null) params.put(otherName, selectedOption.attr("value"));
                            }
                        } else {
                            params.put(field, value);
                        }
                        StringBuilder encoded = new StringBuilder();
                        for (java.util.Map.Entry<String, String> entry : params.entrySet()) {
                            if (encoded.length() > 0) encoded.append('&');
                            encoded.append(java.net.URLEncoder.encode(entry.getKey(), "UTF-8"))
                                    .append('=').append(java.net.URLEncoder.encode(entry.getValue(), "UTF-8"));
                        }
                        Category item = new Category(); item.title = label;
                        item.method = form != null && form.attr("method").equalsIgnoreCase("post") ? "POST" : "GET";
                        if ("POST".equals(item.method)) {
                            item.href = action; item.body = encoded.toString();
                        } else {
                            item.href = action + (action.contains("?") ? "&" : "?") + encoded;
                        }
                        unique.putIfAbsent(item.href + "|" + item.body, item);
                    }
                }

                found.addAll(unique.values());
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (found.isEmpty()) {
                        showMessage("На странице зеркала не найдены ссылки разделов Kinozal. Проверьте выбранное зеркало и авторизацию.");
                        return;
                    }
                    if (preferredTitle != null && !preferredTitle.trim().isEmpty()) {
                        String wanted = preferredTitle.trim().toLowerCase(java.util.Locale.ROOT);
                        Category match = null;
                        for (Category candidate : found) {
                            String actual = candidate.title.trim().toLowerCase(java.util.Locale.ROOT);
                            String hrefText = candidate.href.toLowerCase(java.util.Locale.ROOT);
                            boolean exact = actual.equals(wanted);
                            boolean tv = wanted.contains("телевид") && (actual.contains("телевид") || actual.contains("телеперед") || actual.equals("тв") || hrefText.contains("television") || hrefText.contains("tv="));
                            boolean sport = wanted.contains("спорт") && (actual.contains("спорт") || actual.contains("футбол") || actual.contains("хоккей") || hrefText.contains("sport"));
                            if (exact || tv || sport) { match = candidate; break; }
                        }
                        if (match != null) {
                            if ("POST".equals(match.method)) load(match.href, match.title, match.body);
                            else load(match.href, match.title);
                            return;
                        }
                        showMessage("Раздел «" + preferredTitle + "» не найден в меню выбранного зеркала.");
                        return;
                    }
                    String[] labels = new String[found.size()];
                    for (int i = 0; i < found.size(); i++) labels[i] = found.get(i).title;
                    new AlertDialog.Builder(this).setTitle("Категории Kinozal")
                            .setItems(labels, (dialog, which) -> {
                                Category selected = found.get(which);
                                if ("POST".equals(selected.method)) load(selected.href, selected.title, selected.body);
                                else load(selected.href, selected.title);
                            }).setNegativeButton("Закрыть", null).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    showMessage("Не удалось получить категории: " + safe(e.getMessage()));
                });
            }
        });
    }

    private String safeWebViewLogUrl(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        try {
            Uri uri = Uri.parse(value);
            // Query strings may contain Cloudflare challenge tokens; never log them.
            return uri.buildUpon().clearQuery().fragment(null).build().toString();
        } catch (Exception ignored) {
            return value.split("\\?", 2)[0];
        }
    }

    private String safeWebViewLogText(String value, int maxLength) {
        if (value == null) return "";
        String safe = value.replaceAll("(?i)(token|cookie|password|passwd|authorization)\\s*[:=]\\s*[^\\s,;]+", "$1=[redacted]")
                .replaceAll("[\\r\\n\\t]+", " ").trim();
        return safe.length() <= maxLength ? safe : safe.substring(0, maxLength);
    }

    private void launchCloudflareActivity(String targetUrl) {
        if (isFinishing() || isDestroyed() || !cloudflareChallengeInProgress) return;
        // Use the same authorization dialog, dimensions, palette and TV controls.
        // The dedicated Activity used a different full-screen window and trapped
        // DPAD focus inside its pointer overlay.
        pendingCloudflareChallengeUrl = targetUrl == null || targetUrl.isEmpty()
                ? client.getMirror() + "/browse.php" : targetUrl;
        cloudflareWindowForChallenge = true;
        if (cloudflareDialog != null && cloudflareDialog.isShowing()) {
            // An already-open login dialog must stay on screen; its WebView is the
            // browser surface that will complete the challenge.
            if (activityBrowserSession.getWebView() != null) activityBrowserSession.getWebView().loadUrl(pendingCloudflareChallengeUrl);
            return;
        }
        openCloudflareWindow();
        AuthDiagnostics.log(this, "CF_DIALOG_CHALLENGE_OPEN",
                "url=" + safeWebViewLogUrl(pendingCloudflareChallengeUrl));
    }

    private void showLogin() {
        // Check the saved Kinozal session first; an expired session redirects to login.php.
        openCloudflareWindow();
    }

    /**
     * Opens a restricted browser only for the selected Kinozal mirror.
     * Popups and top-level redirects to unrelated/ad domains are blocked.
     * Cloudflare scripts and challenge frames remain enabled.
     */
    private void openCloudflareWindow() {
        AuthDiagnostics.log(this, "CF_OPEN_WINDOW_REQUEST",
                "inProgress=" + cloudflareChallengeInProgress
                + ", challengeWindow=" + cloudflareWindowForChallenge
                + ", dialogExists=" + (cloudflareDialog != null)
                + ", dialogShowing=" + (cloudflareDialog != null && cloudflareDialog.isShowing())
                + ", url=" + (activityBrowserSession.getWebView() == null ? "null" : activityBrowserSession.getWebView().getUrl()));
        if (cloudflareDialog != null && cloudflareDialog.isShowing()) {
            AuthDiagnostics.log(this, "CF_OPEN_WINDOW_IGNORED", "reason=already_showing");
            return;
        }
        // The interactive Cloudflare window reuses the same WebView as catalogue,
        // profile and torrent-detail requests. Reparenting it while a request is
        // loading changes the main-frame URL and invalidates that request's callback.
        // Wait until the single WebView lane and its bounded queue are fully idle.
        if (!cloudflareChallengeInProgress && (browserRequestInFlight || pendingBrowserCallback != null
                || browserResponseProcessing || autoSessionRestoreInProgress
                || sessionRecheckInProgress || !browserRequestQueue.isEmpty())) {
            // Authorization is an explicit user action and must not wait behind
            // the "Все раздачи" startup feed. Cancel only the in-flight hidden
            // browser navigation, discard its stale queue, then open the auth UI.
            // Cloudflare challenge navigation is excluded above and is never cancelled.
            AuthDiagnostics.log(this, "AUTHORIZATION_PREEMPTS_BROWSER_FEED",
                    "queuedRequests=" + browserRequestQueue.size()
                    + ", requestInFlight=" + browserRequestInFlight);
            browserRequestQueue.clear();
            if (activityBrowserSession.getWebView() != null) activityBrowserSession.getWebView().stopLoading();
            BrowserPageCallback interrupted = pendingBrowserCallback;
            if (interrupted != null) {
                interrupted.onPage(null, "Загрузка каталога прервана для открытия авторизации.");
            }
            pendingBrowserCallback = null;
            browserRequestInFlight = false;
            browserResponseProcessing = false;
            activeBrowserRequestUrl = "";
            browserRequestWatchdog.cancel();
        }
        final String base = client.getMirror();
        final java.util.Set<String> allowedHosts = new java.util.HashSet<>();
        try {
            for (String mirrorUrl : MIRRORS) {
                String host = java.net.URI.create(mirrorUrl).getHost();
                if (host != null) {
                    host = host.toLowerCase(java.util.Locale.ROOT);
                    allowedHosts.add(host);
                    allowedHosts.add("www." + host);
                }
            }
            String selectedHost = java.net.URI.create(base).getHost();
            if (selectedHost != null) {
                selectedHost = selectedHost.toLowerCase(java.util.Locale.ROOT);
                allowedHosts.add(selectedHost);
                allowedHosts.add("www." + selectedHost);
            }
        } catch (Exception e) { showMessage("Некорректный адрес зеркала."); return; }

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(BG);
        panel.setMinimumHeight((int)(getResources().getDisplayMetrics().heightPixels * 0.72f));
        panel.setPadding(dp(8), dp(4), dp(8), dp(4));

        WebView existingWeb = activityBrowserSession.obtain();
        if (existingWeb.getParent() instanceof ViewGroup) {
            ((ViewGroup) existingWeb.getParent()).removeView(existingWeb);
        }
        final WebView web = existingWeb;
        web.setBackgroundColor(Color.WHITE);
        web.setVisibility(View.VISIBLE);
        web.setMinimumHeight(dp(300));
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        final boolean challengeOnlyWindow = cloudflareWindowForChallenge;
        browserSessions.configureInteractiveWebView(web, challengeOnlyWindow);
        final boolean[] textEntryOpen = {false};
        final String[] submittedLogin = {null};
        final String[] submittedPassword = {null};
        final boolean[] loginVerified = {false};
        final String[] loginVerificationDetail = {"Ожидается подтверждение входа на Kinozal."};

        String[] saved = client.getSavedCredentials();
        EditText loginField = new EditText(this);
        EditText passwordField = new EditText(this);
        styleCompactCredentialField(loginField, "Логин");
        styleCompactCredentialField(passwordField, "Пароль");
        passwordField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (saved != null) {
            loginField.setText(saved[0]);
            passwordField.setText(saved[1]);
        }

        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void onTextFieldFocused(String fieldType) {
                runOnUiThread(() -> {
                    if (textEntryOpen[0] || web.getParent() == null) return;
                    textEntryOpen[0] = true;
                    showWebTextEntry(web, fieldType, () -> textEntryOpen[0] = false);
                });
            }
            @JavascriptInterface
            public void onLoginSubmit(String username, String password) {
                submittedLogin[0] = username;
                submittedPassword[0] = password;
            }
        }, "AndroidTV");

        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView view, boolean isDialog,
                    boolean isUserGesture, android.os.Message resultMsg) { return false; }
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                if (message.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                    AuthDiagnostics.log(MainActivity.this, "WEBVIEW_AUTH_CONSOLE_ERROR",
                            "line=" + message.lineNumber()
                            + ", source=" + safeWebViewLogUrl(message.sourceId())
                            + ", message=" + safeWebViewLogText(message.message(), 180));
                }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            private boolean allowed(Uri uri) {
                String host = uri == null ? null : uri.getHost();
                if (host == null) return false;
                host = host.toLowerCase(java.util.Locale.ROOT);
                return allowedHosts.contains(host);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                try {
                    if (allowed(Uri.parse(url))) return false;
                } catch (Exception ignored) { }
                showMessage("Переход на посторонний сайт заблокирован.");
                return true;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                if (allowed(request.getUrl())) return false;
                showMessage("Переход на посторонний сайт заблокирован.");
                return true;
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                AuthDiagnostics.log(MainActivity.this, "WEBVIEW_AUTH_PAGE_STARTED",
                        "mainFrame=true, url=" + safeWebViewLogUrl(url)
                        + ", challengeWindow=" + challengeOnlyWindow);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    AuthDiagnostics.log(MainActivity.this, "WEBVIEW_AUTH_MAIN_FRAME_ERROR",
                            "url=" + safeWebViewLogUrl(request.getUrl().toString())
                            + ", code=" + error.getErrorCode()
                            + ", description=" + safeWebViewLogText(error.getDescription().toString(), 160));
                }
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceResponse response) {
                super.onReceivedHttpError(view, request, response);
                if (request.isForMainFrame()) {
                    AuthDiagnostics.log(MainActivity.this, "WEBVIEW_AUTH_HTTP_ERROR",
                            "url=" + safeWebViewLogUrl(request.getUrl().toString())
                            + ", status=" + response.getStatusCode()
                            + ", reason=" + safeWebViewLogText(response.getReasonPhrase(), 120));
                }
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                AuthDiagnostics.log(MainActivity.this, "WEBVIEW_AUTH_PAGE_FINISHED",
                        "mainFrame=true, url=" + safeWebViewLogUrl(url)
                        + ", title=" + safeWebViewLogText(view.getTitle(), 120)
                        + ", progress=" + view.getProgress()
                        + ", challengeWindow=" + challengeOnlyWindow);
                if (pendingKinozalLogout) {
                    view.evaluateJavascript("(function(){return !!document.querySelector('a[href*=\"logout.php?hash4u=\"]');})()", result -> {
                        boolean stillAuthenticated = "true".equals(result);
                        if (!stillAuthenticated && pendingKinozalLogout) {
                            pendingKinozalLogout = false;
                            String browserCookies = browserSessions.cookies().getCookie(client.getMirror() + "/");
                            try {
                                client.clearAccountSessionPreserveCloudflareClearance(browserCookies);
                                updateSidebarLoginStatus(false);
                                AuthDiagnostics.log(MainActivity.this, "KINOZAL_LOGOUT_LOCAL_CLEANUP",
                                        "confirmed=true, browserCookieCount=" + (browserCookies == null ? 0 : browserCookies.split(";").length));
                                showMessage("Выход из аккаунта Kinozal выполнен. Сохранённые логин и пароль удалены.");
                                if (cloudflareDialog != null && cloudflareDialog.isShowing()) cloudflareDialog.dismiss();
                            } catch (Exception e) {
                                AuthDiagnostics.log(MainActivity.this, "KINOZAL_LOGOUT_FAILED", "reason=local_cleanup");
                                showMessage("Сайт выполнил выход, но не удалось очистить локальную сессию.");
                            }
                        } else if (pendingKinozalLogout) {
                            pendingKinozalLogout = false;
                            AuthDiagnostics.log(MainActivity.this, "KINOZAL_LOGOUT_FAILED", "reason=server_still_authenticated");
                            showMessage("Kinozal не подтвердил выход из аккаунта.");
                        }
                    });
                    return;
                }
                // Cloudflare only needs the live page and its own scripts. Skip the
                // login-specific DOM scans and input hooks: they add main-thread work
                // while Turnstile is animating and do not help challenge interaction.
                if (challengeOnlyWindow) {
                    AuthDiagnostics.log(MainActivity.this, "WEBVIEW_AUTH_CHALLENGE_SKIP_LOGIN_HOOKS",
                            "reason=challenge_window");
                    return;
                }
                // This WebViewClient belongs to the interactive login dialog.
                // It must never consume the Activity's pending catalogue request callback:
                // the normal request-aware client owns that callback and its lifecycle.
                view.evaluateJavascript("(function(){"
                        + "var vp=document.querySelector('meta[name=viewport]');if(!vp){vp=document.createElement('meta');vp.name='viewport';document.head.appendChild(vp);}"
                        + (challengeOnlyWindow
                            ? "vp.content='width=1000, initial-scale=0.4, maximum-scale=0.4, user-scalable=no';"
                            : "vp.content='width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no';")
                        + (challengeOnlyWindow ? "" :
                            "document.documentElement.style.width='100%';document.documentElement.style.maxWidth='100vw';document.documentElement.style.overflowX='hidden';"
                            + "if(document.body){document.body.style.maxWidth='100vw';document.body.style.overflowX='hidden';}")
                        + "if(!window.__kinozalInputHook){window.__kinozalInputHook=true;"
                        + "document.addEventListener('focusin',function(ev){var e=ev.target;if(!e)return;"
                        + "var tag=(e.tagName||'').toLowerCase(),type=(e.type||'text').toLowerCase();"
                        + "if((tag==='input'&&['text','password','email','search','tel','url','number'].indexOf(type)>=0)"
                        + "||tag==='textarea'||e.isContentEditable){window.__kinozalTarget=e;"
                        + "if(window.AndroidTV&&window.AndroidTV.onTextFieldFocused)"
                        + "window.AndroidTV.onTextFieldFocused(type==='password'?'password':'text');}},true);"
                        + "document.addEventListener('submit',function(ev){var f=ev.target,p=f.querySelector('input[type=password]');"
                        + "if(!p||!window.AndroidTV)return;var u=[].slice.call(f.querySelectorAll('input')).find(function(e){"
                        + "var t=(e.type||'text').toLowerCase(),n=((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')).toLowerCase();"
                        + "return e!==p&&!e.disabled&&t!=='search'&&['text','email'].indexOf(t)>=0&&(/login|user|name|nick|email/.test(n)||!n);});"
                        + "window.AndroidTV.onLoginSubmit(u?u.value:'',p.value);},true);},true);}"
                        + "var c=document.querySelector('input[type=checkbox]');if(c){c.focus();}"
                        + "var f=document.querySelector('iframe[title*=Widget],iframe[title*=challenge],#challenge-form iframe');"
                        + "if(f){f.setAttribute('tabindex','0');f.focus();}"
                        + "})();", null);
                view.evaluateJavascript("(function(){"
                        + "var u=(location.href||'').toLowerCase();"
                        + "var authenticatedProfile=!!document.querySelector('a[href*=\"logout.php?hash4u=\"]')||!!document.querySelector('a[href*=\"userdetails.php?id=\"]')||/личный кабинет|мой профиль|редактировать профиль/.test((document.body&&document.body.innerText||'').toLowerCase());var p=!authenticatedProfile&&!!document.querySelector('form input[type=password]');"
                        + "if(p||u.indexOf('login.php')>=0||u.indexOf('takelogin.php')>=0)return 'LOGIN_REQUIRED';"
                        + "var links=[].slice.call(document.querySelectorAll('a'));"
                        + "var logout=links.some(function(a){var t=(a.innerText||a.textContent||'').trim().toLowerCase();"
                        + "var h=(a.getAttribute('href')||'').toLowerCase();"
                        + "return /выход|выйти|logout|logoff/.test(t+' '+h);});"
                        + "var body=(document.body&&document.body.innerText||'').toLowerCase();"
                        + "if(!logout&&/личный кабинет|мой профиль|редактировать профиль/.test(body))logout=true;"
                        + "return logout?'AUTHENTICATED':'NO_LOGIN_FORM';})()",
                        verification -> {
                    String result = verification == null ? "" : verification.replace("\"", "");
                    if (result.contains("AUTHENTICATED")) {
                        loginVerified[0] = true;
                        loginVerificationDetail[0] = "Аккаунт подтверждён сайтом Kinozal.";
                    } else if (result.contains("LOGIN_REQUIRED")) {
                        loginVerified[0] = false;
                        loginVerificationDetail[0] = "Kinozal всё ещё показывает форму входа.";
                    } else {
                        loginVerified[0] = false;
                        loginVerificationDetail[0] = "Не найден признак авторизованного аккаунта. Проверьте, завершился ли вход.";
                    }
                });
            }
        });

        // Username and password are visible together at the top for quick TV input.
        LinearLayout credentials = new LinearLayout(this);
        credentials.setGravity(Gravity.CENTER_VERTICAL);
        credentials.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        credentials.addView(loginField, fieldParams);
        LinearLayout.LayoutParams passParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        passParams.leftMargin = dp(6);
        credentials.addView(passwordField, passParams);

        Button insert = button("Вставить");
        Button signIn = button("Вход");
        Button done = button("Готово");
        LinearLayout.LayoutParams smallAction = new LinearLayout.LayoutParams(dp(112), dp(44));
        smallAction.leftMargin = dp(6);
        credentials.addView(insert, smallAction);
        LinearLayout.LayoutParams signParams = new LinearLayout.LayoutParams(dp(100), dp(44));
        signParams.leftMargin = dp(6);
        credentials.addView(signIn, signParams);
        LinearLayout.LayoutParams doneTopParams = new LinearLayout.LayoutParams(dp(112), dp(44));
        doneTopParams.leftMargin = dp(6);
        credentials.addView(done, doneTopParams);
        panel.addView(credentials, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(6), 0, dp(6));
        Button cursorToggle = button("Курсор");
        cursorToggle.setTag("cf_cursor_toggle");
        Button refresh = button("Обновить");
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0, dp(46), 1f);
        actions.addView(cursorToggle, actionParams);
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(0, dp(46), 1f);
        refreshParams.leftMargin = dp(6);
        actions.addView(refresh, refreshParams);
        panel.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        Button closeChallenge = button("Готово");
        closeChallenge.setTag("cf_challenge_done");
        if (!challengeOnlyWindow) closeChallenge.setVisibility(View.GONE);
        if (challengeOnlyWindow) {
            // Keep the TV cursor and explicit exit control available during Turnstile.
            credentials.setVisibility(View.GONE);
        }

        FrameLayout webContainer = new FrameLayout(this);
        webContainer.setFocusable(false);
        TvWebCursorView tvCursor = new TvWebCursorView(this, web);
        tvCursor.setVisibility(View.GONE);
        webContainer.addView(web, new FrameLayout.LayoutParams(-1, -1));
        webContainer.addView(tvCursor, new FrameLayout.LayoutParams(-1, -1));
        panel.addView(webContainer, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout.LayoutParams challengeDoneParams =
                new LinearLayout.LayoutParams(-1, dp(46));
        challengeDoneParams.topMargin = dp(6);
        panel.addView(closeChallenge, challengeDoneParams);
        cursorToggle.setOnClickListener(v -> {
            boolean enabled = tvCursor.getVisibility() != View.VISIBLE;
            tvCursor.setVisibility(enabled ? View.VISIBLE : View.GONE);
            cursorToggle.setText("Курсор");
            if (enabled) {
                tvCursor.requestFocus();
                showMessage("Курсор включён: перемещай стрелками, нажми OK для клика.");
            } else {
                web.requestFocus();
            }
        });
        webContainer.post(() -> tvCursor.setCursorPosition(
                webContainer.getWidth() * 0.12f,
                webContainer.getHeight() * 0.18f + dp(36)));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(panel)
                .create();
        // A Cloudflare challenge must remain interactable; accidental Back/outside
        // dismissal cannot be interpreted as successful clearance.
        if (challengeOnlyWindow) {
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(false);
        }
        cloudflareDialog = dialog;

        Runnable detachWeb = () -> {
            web.stopLoading();
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.setVisibility(View.INVISIBLE);
            if (web.getParent() == null) root.addView(web, new LinearLayout.LayoutParams(1, 1));
        };
        refresh.setOnClickListener(v -> {
            status.setText("Обновляем страницу Kinozal…");
            web.stopLoading();
            web.post(() -> {
                String target = challengeOnlyWindow && pendingCloudflareChallengeUrl != null
                        && !pendingCloudflareChallengeUrl.isEmpty()
                        ? pendingCloudflareChallengeUrl : base + "/my.php";
                web.loadUrl(target);
            });
        });
        closeChallenge.setOnClickListener(v -> {
            // Manual close is a fallback only; it does not signal successful clearance.
            if (cloudflareDialog != null && cloudflareDialog.isShowing()) {
                cloudflareDialog.dismiss();
            }
        });

        insert.setOnClickListener(v -> {
            String username = loginField.getText().toString();
            String password = passwordField.getText().toString();
            if (username.trim().isEmpty() || password.isEmpty()) {
                showMessage("Заполните логин и пароль.");
                return;
            }
            String u = org.json.JSONObject.quote(username);
            String p = org.json.JSONObject.quote(password);
            web.evaluateJavascript("(function(){"
                    + "var p=document.querySelector('input[type=password]');if(!p)return 'NO_FIELDS';"
                    + "var f=p.closest('form');var scope=f||p.parentElement&&p.parentElement.parentElement||document;"
                    + "var all=[].slice.call(scope.querySelectorAll('input'));"
                    + "var u=all.find(function(e){var t=(e.type||'text').toLowerCase();"
                    + "var n=((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('autocomplete')||'')).toLowerCase();"
                    + "return e!==p&&!e.disabled&&t!=='search'&&['text','email'].indexOf(t)>=0&&(/login|user|name|nick|email/.test(n)||!n);});"
                    + "if(!u)return 'NO_FIELDS';"
                    + "function put(e,v){var setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;"
                    + "setter.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "e.dispatchEvent(new Event('change',{bubbles:true}));}"
                    + "put(u," + u + ");put(p," + p + ");return 'OK';})()", result -> {
                if (result == null || result.contains("NO_FIELDS")) showMessage("Не найдены поля логина и пароля на странице.");
                else {
                    submittedLogin[0] = username;
                    submittedPassword[0] = password;
                }
            });
        });
        signIn.setOnClickListener(v -> {
            String username = loginField.getText().toString();
            String password = passwordField.getText().toString();
            if (username.trim().isEmpty() || password.isEmpty()) {
                showMessage("Заполните логин и пароль.");
                return;
            }
            String u = org.json.JSONObject.quote(username);
            String p = org.json.JSONObject.quote(password);
            web.evaluateJavascript("(function(){var p=document.querySelector('input[type=password]');"
                    + "if(!p)return 'NO_FIELDS';var f=p.closest('form');"
                    + "var scope=f||p.parentElement&&p.parentElement.parentElement||document;"
                    + "var all=[].slice.call(scope.querySelectorAll('input'));"
                    + "var u=all.find(function(e){var t=(e.type||'text').toLowerCase();"
                    + "var n=((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('autocomplete')||'')).toLowerCase();"
                    + "return e!==p&&!e.disabled&&t!=='search'&&['text','email'].indexOf(t)>=0&&(/login|user|name|nick|email/.test(n)||!n);});"
                    + "if(!u)return 'NO_FIELDS';"
                    + "function put(e,v){var setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;"
                    + "setter.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "e.dispatchEvent(new Event('change',{bubbles:true}));}"
                    + "put(u," + u + ");put(p," + p + ");"
                    + "if(f){if(f.requestSubmit)f.requestSubmit();else f.submit();return 'SUBMITTED';}"
                    + "var submit=scope.querySelector('input[type=submit],button[type=submit],input[value*=Войти],button');"
                    + "if(submit){submit.click();return 'CLICKED';}return 'NO_SUBMIT';})()", result -> {
                if (result == null || result.contains("NO_FIELDS") || result.contains("NO_SUBMIT")) {
                    showMessage("Не удалось определить поля или кнопку входа на странице.");
                    return;
                }
                submittedLogin[0] = username;
                submittedPassword[0] = password;
                showMessage("Запрос входа отправлен. Дождитесь ответа Kinozal, затем нажмите «Готово».");
            });
        });
        done.setOnClickListener(v -> {
            done.setEnabled(false);
            web.evaluateJavascript("(function(){"
                    + "var u=(location.href||'').toLowerCase();"
                    + "var authenticatedProfile=!!document.querySelector('a[href*=\"logout.php?hash4u=\"]')||!!document.querySelector('a[href*=\"userdetails.php?id=\"]')||/личный кабинет|мой профиль|редактировать профиль/.test((document.body&&document.body.innerText||'').toLowerCase());var p=!authenticatedProfile&&!!document.querySelector('form input[type=password]');"
                    + "if(p||u.indexOf('login.php')>=0||u.indexOf('takelogin.php')>=0)return 'LOGIN_REQUIRED';"
                    + "var links=[].slice.call(document.querySelectorAll('a'));"
                    + "var logout=links.some(function(a){var t=(a.innerText||a.textContent||'').trim().toLowerCase();"
                    + "var h=(a.getAttribute('href')||'').toLowerCase();"
                    + "return /выход|выйти|logout|logoff/.test(t+' '+h);});"
                    + "var body=(document.body&&document.body.innerText||'').toLowerCase();"
                    + "if(!logout&&/личный кабинет|мой профиль|редактировать профиль/.test(body))logout=true;"
                    + "return logout?'AUTHENTICATED':'NO_LOGIN_FORM';})()", result -> {
                String verification = result == null ? "" : result.replace("\"", "");
                // Some Kinozal mirrors do not expose a visible logout/profile link.
                // A page without the login form is still a valid post-login state.
                if (verification.contains("LOGIN_REQUIRED") || verification.isEmpty()) {
                    loginVerified[0] = false;
                    done.setEnabled(true);
                    String reason = verification.contains("LOGIN_REQUIRED")
                            ? "Kinozal всё ещё показывает форму входа. Проверьте логин, пароль и капчу."
                            : "Не удалось подтвердить вход: на странице не найден признак авторизованного аккаунта. Окно оставлено открытым.";
                    loginVerificationDetail[0] = reason;
                    showMessage(reason);
                    return;
                }
                loginVerified[0] = true;
                browserSessions.flushCookies();
                String cookie = browserSessions.getCookies(base);
                if (cookie == null || cookie.trim().isEmpty()) {
                    done.setEnabled(true);
                    showMessage("Аккаунт подтверждён, но сайт не выдал cookies сессии. Окно оставлено открытым.");
                    return;
                }
                try {
                    client.importBrowserCookies(cookie);
                    client.saveBrowserCookies(cookie);
                    if (submittedLogin[0] != null && !submittedLogin[0].trim().isEmpty()
                            && submittedPassword[0] != null && !submittedPassword[0].isEmpty()) {
                        client.saveCredentials(submittedLogin[0], submittedPassword[0]);
                    }
                } catch (Exception e) {
                    done.setEnabled(true);
                    showMessage("Не удалось сохранить подтверждённую сессию: " + safe(e.getMessage()));
                    return;
                }
                boolean wasFirstLaunchAuthorization = firstLaunchAuthorizationShown;
                firstLaunchAuthorizationShown = false;
                firstLaunchAuthorizationPending = false;
                detachWeb.run();
                configureSessionWebViewClient(web, browserSessions.cookies());
                dialog.dismiss();
                showMessage("Вход в Kinozal подтверждён. Загружаю каталог.");
                status.setText("Вход в Kinozal выполнен");
                updateSidebarLoginStatus(true);
                // A login dialog can be opened after startup navigation was already
                // scheduled (for example, when the first request raced session setup).
                // In that case startupCatalogStarted remains true and the old
                // startInitialCatalogWhenReady() silently refuses to open the catalogue.
                // Reset the one-shot gate after the dialog has been dismissed and the
                // shared WebView has been returned to the Activity.
                resumeCatalogAfterLogin(web, wasFirstLaunchAuthorization);
            });
        });
        dialog.setOnDismissListener(d -> {
            boolean wasChallengeWindow = challengeOnlyWindow;
            boolean challengeWasResolved = cloudflareChallengeResolvedForReload;
            AuthDiagnostics.log(MainActivity.this, "CF_DIALOG_DISMISSED",
                    "challengeWindow=" + wasChallengeWindow
                    + ", resolved=" + challengeWasResolved
                    + ", inProgress=" + cloudflareChallengeInProgress
                    + ", url=" + web.getUrl());
            if (cloudflareDialog == dialog) cloudflareDialog = null;
            cloudflareChallengeResolvedForReload = false;
            cloudflareWindowForChallenge = false;
            // The login dialog temporarily installs its own WebViewClient. Always
            // restore the normal session client before any later catalogue request.
            configureSessionWebViewClient(web, browserSessions.cookies());
            if (web.getParent() == panel) {
                panel.removeView(web);
                web.setVisibility(View.INVISIBLE);
                if (web.getParent() == null) root.addView(web, new LinearLayout.LayoutParams(1, 1));
            }
            if (wasChallengeWindow) {
                final String reloadPath = currentPath == null || currentPath.trim().isEmpty()
                        ? "browse.php" : currentPath;
                final String reloadTitle = currentTitle == null || currentTitle.trim().isEmpty()
                        ? "Все раздачи" : currentTitle;
                if (!challengeWasResolved) {
                    String cookiesAfterClose = browserSessions.cookies().getCookie(client.getMirror());
                    int cookieCountAfterClose = cookiesAfterClose == null || cookiesAfterClose.trim().isEmpty()
                            ? 0 : cookiesAfterClose.split(";").length;
                    try {
                        browserSessions.cookies().flush();
                        if (cookiesAfterClose != null && !cookiesAfterClose.trim().isEmpty()) {
                            client.saveBrowserCookies(cookiesAfterClose);
                            client.importBrowserCookies(cookiesAfterClose);
                        }
                    } catch (Exception ignored) { }
                    // Manual close is cancellation, not successful clearance. Do not
                    // clear queued work or race a second catalogue load against the active one.
                    cloudflareChallengeInProgress = false;
                    client.getCloudflareChallengeController().onChallengeDismissed();
                    pendingCloudflareChallengeUrl = "";
                    BrowserPageCallback interruptedCallback = pendingBrowserCallback;
                    if (interruptedCallback != null) {
                        interruptedCallback.onPage(null, "Проверка Cloudflare закрыта пользователем.");
                    }
                    AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_CATALOGUE_HANDOFF",
                            "resolved=false, cancelled=true, reloadPreviousScreen=true, path=" + reloadPath
                            + ", cookieCount=" + cookieCountAfterClose);
                    if (status != null) status.setText("Обновляю каталог…");
                    // Whether the user presses "Готово" or Back, return to the
                    // previously opened category instead of leaving the catalogue stale.
                    browserHandler.post(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            load(reloadPath, reloadTitle);
                        }
                    });
                } else {
                    // The visible Kinozal "Меценаты" marker confirmed that the browser
                    // reached the site. Now that the dialog is detached and cookies are
                    // synchronized, reload the exact category that was open beforehand.
                    AuthDiagnostics.log(MainActivity.this, "CLOUDFLARE_CATALOGUE_HANDOFF",
                            "resolved=true, reloadPreviousScreen=true, path=" + reloadPath
                            + ", title=" + reloadTitle);
                    pendingCloudflareChallengeUrl = "";
                    browserHandler.post(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            load(reloadPath, reloadTitle);
                        }
                    });
                }
            }
            // If the user closes the first-launch authorization window without
            // completing it, don't leave the application on an empty screen.
            if (firstLaunchAuthorizationShown && !startupCatalogReady) {
                firstLaunchAuthorizationShown = false;
                markStartupCatalogReady();
            }
        });
        dialog.show();
        AuthDiagnostics.log(this, "CF_DIALOG_SHOWN",
                "challengeWindow=" + challengeOnlyWindow + ", url=" + web.getUrl());
        // Keep the established compact dialog size in both login and challenge
        // modes. Fit the Cloudflare document inside the WebView instead of
        // enlarging the dialog to compensate for page scaling.
        dialog.getWindow().setLayout(
                (int)(getResources().getDisplayMetrics().widthPixels * 0.84f),
                (int)(getResources().getDisplayMetrics().heightPixels * 0.82f));
        cursorToggle.setFocusable(true);
        cursorToggle.setFocusableInTouchMode(true);
        cursorToggle.post(cursorToggle::requestFocus);
        final boolean keepActiveChallenge = cloudflareChallengeInProgress;
        web.post(() -> {
            web.requestLayout();
            // During an active challenge, expose the already-running WebView only.
            // Reloading its URL here started a second Turnstile challenge on TV boxes.
            if (!keepActiveChallenge) {
                web.loadUrl(base + "/my.php");
            } else {
                String challengeUrl = pendingCloudflareChallengeUrl;
                String currentUrl = web.getUrl();
                boolean alreadyOnChallenge = currentUrl != null
                        && (currentUrl.equals(challengeUrl)
                            || isCloudflareChallengeContinuation(challengeUrl, currentUrl));
                // If the native challenge preempted a stale/in-flight page, the
                // challenge navigation must be started exactly once here.
                if (!alreadyOnChallenge && challengeUrl != null && !challengeUrl.isEmpty()) {
                    web.loadUrl(challengeUrl);
                }
            }
            cursorToggle.post(cursorToggle::requestFocus);
        });
    }

    /**
     * On-screen pointer for Android TV WebView pages that require mouse-like
     * interaction (for example Cloudflare Turnstile). DPAD moves the pointer;
     * OK/ENTER sends a real touch sequence to the underlying WebView.
     */
    private final class TvWebCursorView extends View {
        private final WebView target;
        private final android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float cursorX = dp(45);
        private float cursorY = dp(45);

        void setCursorPosition(float x, float y) {
            cursorX = Math.max(dp(14), Math.min(getWidth() - dp(14), x));
            cursorY = Math.max(dp(14), Math.min(getHeight() - dp(14), y));
            invalidate();
        }
        private final float step = dp(22);

        TvWebCursorView(android.content.Context context, WebView target) {
            super(context);
            this.target = target;
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            if (getVisibility() != View.VISIBLE) return;
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(Color.BLACK);
            canvas.drawCircle(cursorX, cursorY, dp(13), paint);
            paint.setColor(Color.rgb(0, 255, 210));
            paint.setStrokeWidth(dp(4));
            canvas.drawCircle(cursorX, cursorY, dp(12), paint);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(Color.rgb(255, 235, 0));
            android.graphics.Path pointer = new android.graphics.Path();
            pointer.moveTo(cursorX - dp(5), cursorY - dp(9));
            pointer.lineTo(cursorX - dp(5), cursorY + dp(10));
            pointer.lineTo(cursorX, cursorY + dp(5));
            pointer.lineTo(cursorX + dp(5), cursorY + dp(13));
            pointer.lineTo(cursorX + dp(9), cursorY + dp(11));
            pointer.lineTo(cursorX + dp(4), cursorY + dp(3));
            pointer.lineTo(cursorX + dp(11), cursorY + dp(3));
            pointer.close();
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(Color.rgb(255, 0, 180));
            canvas.drawPath(pointer, paint);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(Color.rgb(255, 235, 0));
            canvas.drawPath(pointer, paint);
        }

        @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
            float maxX = Math.max(dp(12), getWidth() - dp(12));
            float maxY = Math.max(dp(12), getHeight() - dp(12));
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT: cursorX = Math.max(dp(12), cursorX - step); break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: cursorX = Math.min(maxX, cursorX + step); break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (cursorY <= dp(18)) {
                        leavePointerMode("cf_cursor_toggle");
                        return true;
                    }
                    cursorY = Math.max(dp(12), cursorY - step);
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (cursorY >= maxY - dp(18)) {
                        leavePointerMode(null);
                        return true;
                    }
                    cursorY = Math.min(maxY, cursorY + step);
                    break;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    long now = android.os.SystemClock.uptimeMillis();
                    android.view.MotionEvent down = android.view.MotionEvent.obtain(now, now,
                            android.view.MotionEvent.ACTION_DOWN, cursorX, cursorY, 0);
                    android.view.MotionEvent up = android.view.MotionEvent.obtain(now, now + 90,
                            android.view.MotionEvent.ACTION_UP, cursorX, cursorY, 0);
                    target.dispatchTouchEvent(down);
                    target.dispatchTouchEvent(up);
                    down.recycle();
                    up.recycle();
                    // WebView/Turnstile often steals focus on the first synthetic
                    // click. Restore it to the pointer so DPAD remains usable.
                    postDelayed(() -> {
                        if (getVisibility() == View.VISIBLE) requestFocus();
                    }, 120L);
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    leavePointerMode("cf_cursor_toggle");
                    return true;
                default:
                    return super.onKeyDown(keyCode, event);
            }
            invalidate();
            // Keep pointer mode attached to the TV remote after focus-changing events.
            if (getVisibility() == View.VISIBLE && !hasFocus()) {
                post(this::requestFocus);
            }
            return true;
        }

        private void leavePointerMode(String preferredTag) {
            setVisibility(View.GONE);
            if (cloudflareDialog == null || !cloudflareDialog.isShowing()
                    || cloudflareDialog.getWindow() == null) return;
            View rootView = cloudflareDialog.getWindow().getDecorView();
            View targetView = preferredTag == null ? null : rootView.findViewWithTag(preferredTag);
            if (targetView == null) {
                View doneButton = rootView.findViewWithTag("cf_challenge_done");
                targetView = doneButton;
            }
            if (targetView != null) targetView.requestFocus();
            else rootView.requestFocus();
        }
    }

    private void styleCompactCredentialField(EditText field, String hint) {
        field.setSingleLine(true);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(TEAL);
        field.setHint(hint);
        field.setTextSize(fontSize(14));
        field.setSelectAllOnFocus(true);
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.setPadding(dp(10), dp(5), dp(10), dp(5));
        field.setBackground(shape(PANEL, TEAL));
    }

    /**
     * Android TV WebViews often do not summon the system IME for HTML inputs.
     * Use a native EditText (which can invoke the TV keyboard), then insert the
     * entered text into the currently focused HTML input.
     */
    private void showWebTextEntry(WebView web, String fieldType, Runnable onClosed) {
        boolean password = "password".equalsIgnoreCase(fieldType);
        EditText editor = new EditText(this);
        editor.setSingleLine(true);
        editor.setTextColor(Color.WHITE);
        editor.setHintTextColor(TEAL);
        editor.setHint(password ? "Введите пароль" : "Введите логин");
        editor.setInputType(password
                ? android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                : android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setSelectAllOnFocus(true);
        editor.setFocusable(true);
        editor.setFocusableInTouchMode(true);
        editor.setPadding(dp(14), dp(8), dp(14), dp(8));
        editor.setBackground(shape(PANEL, TEAL));

        AlertDialog inputDialog = new AlertDialog.Builder(this)
                .setTitle(password ? "Пароль Kinozal" : "Ввод на Kinozal")
                .setView(editor)
                .setPositiveButton("Вставить", null)
                .setNegativeButton("Отмена", null)
                .create();
        inputDialog.setOnDismissListener(d -> onClosed.run());
        inputDialog.setOnShowListener(ignored -> {
            inputDialog.getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            editor.requestFocus();
            editor.postDelayed(() -> {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(editor,
                        android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }, 180);
            inputDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String value = editor.getText().toString();
                String quoted = org.json.JSONObject.quote(value);
                String script = "(function(){var e=window.__kinozalTarget;"
                        + "if(!e||!e.isConnected)return 'NO_FIELD';e.focus();"
                        + "e.value=" + quoted + ";"
                        + "e.dispatchEvent(new Event('input',{bubbles:true}));"
                        + "e.dispatchEvent(new Event('change',{bubbles:true}));return 'OK';})()";
                web.evaluateJavascript(script, result -> {
                    if (result == null || result.contains("NO_FIELD")) {
                        showMessage("Поле сайта потеряло фокус. Выберите его ещё раз.");
                    }
                });
                inputDialog.dismiss();
            });
        });
        inputDialog.show();
        inputDialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void showNativeLoginForm(String[] saved) {
        // Authentication is performed on the mirror's own login page inside WebView.
        openCloudflareWindow();
    }

    private void chooseMirror() {
        String[] labels = {"Kinozal Me", "Kinozal Guru", "Kinozal Jumpingcrab"};
        new AlertDialog.Builder(this).setTitle("Зеркало").setItems(labels, (d, which) -> {
            applyMirror(MIRRORS[which]);
        }).setNeutralButton("Ввести адрес вручную", (d, which) -> showCustomMirrorDialog())
                .setNegativeButton("Отмена", null).show();
    }

    private void showCustomMirrorDialog() {
        EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("https://example.com");
        address.setText(client.getMirror());
        int pad = dp(18);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, dp(8), pad, 0);
        content.addView(address, new LinearLayout.LayoutParams(-1, dp(48)));
        new AlertDialog.Builder(this).setTitle("Своё зеркало").setView(content)
                .setPositiveButton("Сохранить", (d, which) -> {
                    String value = address.getText().toString().trim();
                    if (!value.matches("(?i)^https://[^/\\s]+/?$")) {
                        showMessage("Введите полный HTTPS-адрес зеркала, например https://kinozal.me");
                        return;
                    }
                    applyMirror(value.replaceAll("/+$", ""));
                }).setNegativeButton("Отмена", null).show();
    }

    private void applyMirror(String value) {
        try {
            client.setMirror(value);
            mirror = client.getMirror();
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("mirror", mirror).apply();
            load("browse.php", "Все раздачи");
        } catch (IllegalArgumentException e) {
            showMessage("Некорректный адрес зеркала. Требуется HTTPS.");
        }
    }


    private java.util.LinkedHashMap<String, Torrent> readFavorites() {
        java.util.LinkedHashMap<String, Torrent> result = new java.util.LinkedHashMap<>();
        String raw = getSharedPreferences(PREFS, MODE_PRIVATE).getString(FAVORITES_KEY, "[]");
        try {
            org.json.JSONArray array = new org.json.JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                Torrent t = new Torrent();
                t.title = o.optString("title", "");
                t.href = o.optString("href", "");
                t.size = o.optString("size", "—");
                t.seeds = o.optString("seeds", "—");
                t.leeches = o.optString("leeches", "—");
                t.uploaded = o.optString("uploaded", "—");
                t.poster = o.optString("poster", "");
                t.releaseType = ReleaseTypeStyle.normalizeReleaseType(o.optString("releaseType", "r0"));
                if (!t.href.isEmpty()) result.put(t.href, t);
            }
        } catch (Exception ignored) { }
        return result;
    }

    private void writeFavorites(java.util.LinkedHashMap<String, Torrent> favorites) {
        if (!PlusAccess.hasFeature(this, "favorites")) return;
        org.json.JSONArray array = new org.json.JSONArray();
        for (Torrent t : favorites.values()) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("title", t.title); o.put("href", t.href); o.put("size", t.size);
                o.put("seeds", t.seeds); o.put("leeches", t.leeches); o.put("uploaded", t.uploaded); o.put("poster", t.poster == null ? "" : t.poster); o.put("releaseType", ReleaseTypeStyle.normalizeReleaseType(t.releaseType));
                array.put(o);
            } catch (Exception ignored) { }
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(FAVORITES_KEY, array.toString()).apply();
        TvHomeChannels.refreshFavorites(this);
        scheduleCloudSync();
    }

    private boolean isFavorite(Torrent torrent) {
        return torrent != null && readFavorites().containsKey(torrent.href);
    }

    private void toggleFavorite(Torrent torrent) {
        if (!requirePlusFeature("favorites")) return;
        if (torrent == null || torrent.href == null || torrent.href.isEmpty()) return;
        java.util.LinkedHashMap<String, Torrent> favorites = readFavorites();
        if (favorites.containsKey(torrent.href)) {
            favorites.remove(torrent.href);
            showMessage("Удалено из избранного");
        } else {
            favorites.put(torrent.href, torrent);
            showMessage("Добавлено в избранное");
        }
        writeFavorites(favorites);
    }

    private void showFavorites() {
        if (!requirePlusFeature("favorites")) return;
        activateBrowseScreen();
        if (mainSearchBar != null) mainSearchBar.setVisibility(View.GONE);
        if (localListSearchBar != null) localListSearchBar.setVisibility(View.VISIBLE);
        if (localListSearch != null) localListSearch.setText("");
        currentPath = "local:favorites";
        currentTitle = "Избранное";
        heading.setText(currentTitle);
        java.util.List<Torrent> saved = new java.util.ArrayList<>(readFavorites().values());
        java.util.Collections.reverse(saved);
        activeLocalItems = new java.util.ArrayList<>(saved);
        list.removeAllViews();
        setCatalogStatus("Раздач в избранном", saved.size());
        if (saved.isEmpty()) addEmpty("Избранное пока пусто. Добавляйте раздачи из карточки.");
        else renderTorrents(filterLocalItems(saved));
    }


    private static final String RECENTLY_VIEWED_KEY = "recently_viewed";

    private java.util.LinkedHashMap<String, Torrent> readRecentlyViewed() {
        java.util.LinkedHashMap<String, Torrent> result = new java.util.LinkedHashMap<>();
        String raw = getSharedPreferences(PREFS, MODE_PRIVATE).getString(RECENTLY_VIEWED_KEY, "[]");
        try {
            org.json.JSONArray array = new org.json.JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                Torrent t = new Torrent();
                t.title = o.optString("title", "");
                t.href = o.optString("href", "");
                t.size = o.optString("size", "—");
                t.seeds = o.optString("seeds", "—");
                t.leeches = o.optString("leeches", "—");
                t.uploaded = o.optString("uploaded", "—");
                t.poster = o.optString("poster", "");                t.viewedAt = o.optLong("viewedAt", 0L);
                if (t.viewedAt <= 0L) t.viewedAt = System.currentTimeMillis() - (i * 1000L);
                if (!t.href.isEmpty()) result.put(t.href, t);
            }
        } catch (Exception ignored) { }
        return result;
    }

    private void saveRecentlyViewed(Torrent torrent) {
        saveRecentlyViewed(torrent, null);
    }

    private void saveRecentlyViewed(Torrent torrent, TorrentDetails details) {
        if (!PlusAccess.hasFeature(this, "viewing_history")) return;
        // Use the parsed detail URL as a fallback for home/collection items.
        if (torrent == null) torrent = new Torrent();
        if ((torrent.href == null || torrent.href.trim().isEmpty())
                && details != null) torrent.href = details.sourcePage;
        if ((torrent.title == null || torrent.title.trim().isEmpty())
                && details != null) torrent.title = details.title;
        if ((torrent.poster == null || torrent.poster.trim().isEmpty())
                && details != null) torrent.poster = details.poster;
        if (torrent.href == null || torrent.href.trim().isEmpty()) {
            Log.w("KinozalHistory", "Skip recently viewed: torrent href is empty");
            return;
        }
        torrent.href = torrent.href.trim();
        // Home-feed torrents carry their poster separately from the details parser.
        // Preserve it in history so Continue Watching can build complete TV cards.
        if (torrent.poster == null || torrent.poster.isEmpty()) {
            for (HomeSection section : homeSectionsMemory) {
                for (HomePoster poster : section.items) {
                    if (poster.torrent != null && torrent.href.equals(poster.torrent.href)
                            && poster.imageUrl != null && !poster.imageUrl.isEmpty()) {
                        torrent.poster = poster.imageUrl;
                        break;
                    }
                }
                if (torrent.poster != null && !torrent.poster.isEmpty()) break;
            }
        }
        java.util.LinkedHashMap<String, Torrent> recent = readRecentlyViewed();
        recent.remove(torrent.href);
        torrent.viewedAt = System.currentTimeMillis();
        recent.put(torrent.href, torrent);
        while (recent.size() > 30) {
            String oldest = recent.keySet().iterator().next();
            recent.remove(oldest);
        }
        org.json.JSONArray array = new org.json.JSONArray();
        java.util.List<Torrent> values = new java.util.ArrayList<>(recent.values());
        for (int i = values.size() - 1; i >= 0; i--) {
            Torrent t = values.get(i);
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("title", t.title); o.put("href", t.href); o.put("size", t.size);
                o.put("seeds", t.seeds); o.put("leeches", t.leeches); o.put("uploaded", t.uploaded);
                o.put("poster", t.poster == null ? "" : t.poster);
                o.put("viewedAt", t.viewedAt);
                array.put(o);
            } catch (Exception ignored) { }
        }
        boolean persisted = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(RECENTLY_VIEWED_KEY, array.toString()).commit();
        Log.i("KinozalHistory", "Saved recently viewed href=" + torrent.href
                + " count=" + array.length() + " persisted=" + persisted);
        TvHomeChannels.refreshContinue(this);
        scheduleCloudSync();
    }

    private void addHistoryClearButton() {
        Button clear = button("Очистить историю");
        clear.setAllCaps(false);
        clear.setTextSize(fontSize(14));
        clear.setOnClickListener(v -> clearRecentlyViewed());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(44));
        params.topMargin = dp(8);
        params.bottomMargin = dp(8);
        list.addView(clear, params);
    }

    private void addFavoritesClearButton() {
        Button clear = button("Очистить избранное");
        clear.setAllCaps(false);
        clear.setTextSize(fontSize(14));
        clear.setOnClickListener(v -> {
            writeFavorites(new java.util.LinkedHashMap<>());
            showFavorites();
            showMessage("Избранное очищено");
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(44));
        params.topMargin = dp(8);
        params.bottomMargin = dp(8);
        list.addView(clear, params);
    }

    private List<Torrent> filterLocalItems(List<Torrent> source) {
        String query = localListSearch == null ? "" : localListSearch.getText().toString().trim()
                .toLowerCase(java.util.Locale.ROOT);
        if (query.isEmpty()) return new ArrayList<>(source);
        List<Torrent> filtered = new ArrayList<>();
        for (Torrent torrent : source) {
            String title = torrent.title == null ? "" : torrent.title.toLowerCase(java.util.Locale.ROOT);
            if (title.contains(query)) filtered.add(torrent);
        }
        return filtered;
    }

    private void filterActiveLocalList() {
        if (activeLocalItems == null || list == null) return;
        List<Torrent> filtered = filterLocalItems(activeLocalItems);
        if (filtered.isEmpty()) {
            list.removeAllViews();
            addEmpty(localListSearch != null && localListSearch.length() > 0
                    ? "По этому запросу ничего не найдено."
                    : "Список пока пуст.");
        } else {
            renderTorrents(filtered);
        }
    }

    private String formatViewedAt(long timestamp) {
        if (timestamp <= 0L) return "—";
        return new java.text.SimpleDateFormat("dd.MM.yy HH:mm", java.util.Locale.getDefault())
                .format(new java.util.Date(timestamp));
    }

    private void removeFavorite(String href) {
        if (!PlusAccess.hasFeature(this, "favorites")) return;
        if (href == null || href.isEmpty()) return;
        java.util.LinkedHashMap<String, Torrent> favorites = readFavorites();
        favorites.remove(href);
        writeFavorites(favorites);
        showFavorites();
    }

    private String displayTorrentValue(String value) {
        return value == null || value.trim().isEmpty() || "null".equalsIgnoreCase(value.trim())
                ? "—" : value.trim();
    }

    private void removeRecentlyViewed(String href) {
        if (!PlusAccess.hasFeature(this, "viewing_history")) return;
        if (href == null || href.isEmpty()) return;
        java.util.LinkedHashMap<String, Torrent> recent = readRecentlyViewed();
        recent.remove(href);
        saveRecentlyViewedList(recent);
        showRecentlyViewed();
    }

    private void clearRecentlyViewed() {
        if (!PlusAccess.hasFeature(this, "viewing_history")) return;
        saveRecentlyViewedList(new java.util.LinkedHashMap<>());
        showRecentlyViewed();
        showMessage("История очищена");
    }

    private void saveRecentlyViewedList(java.util.LinkedHashMap<String, Torrent> recent) {
        if (!PlusAccess.hasFeature(this, "viewing_history")) return;
        org.json.JSONArray array = new org.json.JSONArray();
        java.util.List<Torrent> values = new java.util.ArrayList<>(recent.values());
        for (int i = 0; i < values.size(); i++) {
            Torrent t = values.get(i);
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("title", t.title); o.put("href", t.href); o.put("size", t.size);
                o.put("seeds", t.seeds); o.put("leeches", t.leeches); o.put("uploaded", t.uploaded);
                o.put("poster", t.poster == null ? "" : t.poster);
                o.put("viewedAt", t.viewedAt);
                array.put(o);
            } catch (Exception ignored) { }
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(RECENTLY_VIEWED_KEY, array.toString()).apply();
        TvHomeChannels.refreshContinue(this);
        scheduleCloudSync();
    }

    private void showRecentlyViewed() {
        if (!requirePlusFeature("viewing_history")) return;
        activateBrowseScreen();
        if (mainSearchBar != null) mainSearchBar.setVisibility(View.GONE);
        if (localListSearchBar != null) localListSearchBar.setVisibility(View.VISIBLE);
        if (localListSearch != null) localListSearch.setText("");
        currentPath = "local:recently-viewed";
        currentTitle = "Недавно смотрели";
        heading.setText(currentTitle);
        java.util.List<Torrent> saved = new java.util.ArrayList<>(readRecentlyViewed().values());
        java.util.Collections.sort(saved, (a, b) -> Long.compare(b.viewedAt, a.viewedAt));
        activeLocalItems = new java.util.ArrayList<>(saved);        list.removeAllViews();
        setCatalogStatus("Недавно смотрели", saved.size());
        if (saved.isEmpty()) addEmpty("Здесь появятся открытые вами раздачи.");
        else renderTorrents(filterLocalItems(saved));
    }



    // Warm the next likely details page while the user navigates the list.
    // The click handler reuses this in-flight request instead of starting a    // second WebView navigation and cancelling the first one.
    private void showTorrent(Torrent t) {
        RuntimeDiagnostics.begin("CARD_OPEN", "title=" + (t == null ? "null" : t.title) + ", href=" + (t == null ? "" : t.href));
        focusedTorrentSource = getCurrentFocus();
        if (t == null || t.href == null || t.href.trim().isEmpty()) {
            showMessage("Не удалось определить адрес раздачи.");
            return;
        }

        final String href = t.href;
        final String cacheKey = "details|" + client.getMirror() + "|" + href;
        activeTorrentDetailsHref = href;

        // Render a previously validated detail page immediately. The network
        // refresh below updates ratings, peer counts and other changing fields.
        String cachedHtml = null;
        TorrentDetails cachedDetails = torrentDetailsCache.get(cacheKey);
        if (cachedDetails == null) {
            synchronized (pageCache) { cachedHtml = pageCache.get(cacheKey); }
            if (cachedHtml == null) {
                // DiskCache is synchronized with writes/eviction. Never wait for
                // its monitor or read release HTML on the Android UI thread.
                executeSafely(io, () -> {
                    byte[] saved = diskCache.get(cacheKey, 30L * 60L * 1000L);
                    if (saved == null || saved.length == 0) return;
                    String diskHtml = new String(saved, StandardCharsets.UTF_8);
                    try {
                        Document diskDoc = Jsoup.parse(diskHtml, href);
                        TorrentDetails parsed = parseTorrentDetails(diskDoc, t);
                        boolean valid = !parsed.title.trim().isEmpty()
                                && (diskDoc.selectFirst("#main .content") != null
                                || diskDoc.selectFirst("a[href*=download.php]") != null);
                        if (!valid) return;
                        torrentDetailsCache.put(cacheKey, parsed);
                        synchronized (pageCache) { pageCache.put(cacheKey, diskHtml); }
                        runOnUiThread(() -> {
                            if (href.equals(activeTorrentDetailsHref)
                                    && activeTorrentDetailsDialog == null) {
                                t.poster = parsed.poster;
                                showTorrentDetails(t, parsed);
                            }
                        });
                    } catch (Exception e) {
                        Log.w("KinozalDetails", "Disk cache parse failed", e);
                    }
                });
            }
            if (cachedHtml != null) {
                final String htmlFromCache = cachedHtml;
                // Disk/memory cache entries can be large. Parse them away from
                // the UI thread just like fresh detail pages.
                executeSafely(io, () -> {
                    try {
                        Document cachedDoc = Jsoup.parse(htmlFromCache, href);
                        TorrentDetails parsed = parseTorrentDetails(cachedDoc, t);
                        boolean valid = !parsed.title.trim().isEmpty()
                                && (cachedDoc.selectFirst("#main .content") != null
                                || cachedDoc.selectFirst("a[href*=download.php]") != null);
                        if (!valid) return;
                        torrentDetailsCache.put(cacheKey, parsed);
                        runOnUiThread(() -> {
                            if (href.equals(activeTorrentDetailsHref)
                                    && activeTorrentDetailsDialog == null) {
                                t.poster = parsed.poster;
                                showTorrentDetails(t, parsed);
                            }
                        });
                    } catch (Exception ignored) { }
                });
            }
        }

        if (cachedDetails != null) {
            t.poster = cachedDetails.poster;
            // Reuse the parsed model; no HTML parsing or network wait on repeat opens.
            showTorrentDetails(t, cachedDetails);
        }

        final boolean hasCachedDetails = cachedDetails != null;
        if (!hasCachedDetails) {
            progress.setVisibility(View.VISIBLE);
            // Interactive card loading is never held behind speculative prefetch.
        }

        java.util.function.Consumer<String> onFreshHtml = html -> {
            if (html == null || html.trim().isEmpty()) {
                runOnUiThread(() -> {
                    if (!hasCachedDetails && href.equals(activeTorrentDetailsHref)) {
                        progress.setVisibility(View.GONE);
                        showMessage("Не удалось загрузить карточку через браузерную сессию.");
                    }
                });
                return;
            }

            // Jsoup parsing of a full release page (including comments and related
            // torrents) must never run on the Android UI thread. On TV boxes this
            // could freeze the entire launcher while a card was opening.
            executeSafely(io, () -> {
                TorrentDetails parsedDetails = null;
                boolean parsedValid = false;
                String parsedError = null;
                try {
                    Document doc = Jsoup.parse(html, href);
                    parsedDetails = parseTorrentDetails(doc, t);
                    parsedValid = !parsedDetails.title.trim().isEmpty()
                            && (doc.selectFirst("#main .content") != null
                            || doc.selectFirst("a[href*=download.php]") != null);
                } catch (Exception e) {
                    parsedError = safe(e.getMessage());
                }
                final TorrentDetails details = parsedDetails;
                final boolean validDetails = parsedValid;
                final String parseError = parsedError;
                // File fsync and LRU trimming can take seconds on TV-box storage.
                // Persist on the I/O executor, never inside the UI callback.
                if (validDetails && details != null) {
                    diskCache.put(cacheKey, html.getBytes(StandardCharsets.UTF_8));
                }

                runOnUiThread(() -> {
                    if (parseError != null) {
                        if (!hasCachedDetails && href.equals(activeTorrentDetailsHref)) {
                            progress.setVisibility(View.GONE);
                            showMessage("Не удалось разобрать карточку: " + parseError);
                        }
                        return;
                    }
                    // Do not let a challenge/login/empty document replace a good entry.
                    if (!validDetails || details == null) {
                        if (!hasCachedDetails && href.equals(activeTorrentDetailsHref)) {
                            progress.setVisibility(View.GONE);
                            showMessage("Сайт вернул неполную страницу раздачи.");
                        }
                        return;
                    }
                    synchronized (pageCache) { pageCache.put(cacheKey, html); }
                    torrentDetailsCache.put(cacheKey, details);
                    t.poster = details.poster;
                    // Do not wait for secondary screenshot/hash requests before
                    // presenting the already parsed release details.
                    if (href.equals(activeTorrentDetailsHref) && !hasCachedDetails) {
                        progress.setVisibility(View.GONE);
                        showTorrentDetails(t, details);
                    }
                    // If a cached card is already open, keep it and its DPAD focus
                    // intact; the fresh HTML is saved for the next visit instead.
                });
            });
        };

        // A validated parsed card is the complete fast path for repeat opens.
        // Do not navigate the shared authenticated WebView again: it is also the
        // only browser lane used by catalogue/session work, and a redundant
        // refresh here can stall the whole app on slower Android TV devices.
        if (hasCachedDetails) return;

        if (activityBrowserSession.getWebView() != null) {
            // A single authenticated WebView request avoids the known HTTP 403
            // attempt followed by a second browser navigation.
            // Opening a torrent is an explicit user action: place its detail request
            // ahead of queued background feeds so the card does not appear unresponsive.
            fetchBrowserPage(href, null, onFreshHtml, true);
        } else {
            executeSafely(io, () -> {
                try {
                    onFreshHtml.accept(client.fetch(href));
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (href.equals(activeTorrentDetailsHref)) {
                            progress.setVisibility(View.GONE);
                            showMessage("Не удалось загрузить карточку: " + safe(e.getMessage()));
                        }
                    });
                }
            });
        }
    }

    private TorrentDetails parseTorrentDetails(Document doc, Torrent torrent) {
        TorrentDetails data = new TorrentDetails();
        data.title = torrent.title;
        data.sourcePage = torrent.href;

        // All ratings are read from the current Kinozal details HTML.
        Element imdbLink = doc.selectFirst("a[href*=imdb.com]");
        if (imdbLink != null) {
            Element score = imdbLink.selectFirst(".floatright");
            if (score != null && !score.text().trim().isEmpty()) data.imdbRating = score.text().trim();
        }
        Element kpLink = doc.selectFirst("a[href*=kinopoisk.ru]");
        if (kpLink != null) {
            Element score = kpLink.selectFirst(".floatright");
            if (score != null && !score.text().trim().isEmpty()) data.kinopoiskRating = score.text().trim();
        }
        Element kzValue = doc.selectFirst("[itemprop=ratingValue]");
        if (kzValue != null && !kzValue.text().trim().isEmpty()) data.kinozalRating = kzValue.text().trim();
        Element votes = doc.selectFirst("[itemprop=ratingCount], [itemprop=votes]");
        if (votes != null) {
            String count = votes.hasAttr("content") ? votes.attr("content") : votes.text();
            if (!count.trim().isEmpty()) data.kinozalVotes = count.trim();
        }
        Element starbar = doc.selectFirst("#starbar");
        if (starbar != null) {
            java.util.regex.Matcher width = java.util.regex.Pattern.compile("([0-9]+(?:\\.[0-9]+)?)px")
                    .matcher(starbar.attr("style"));
            if (width.find()) {
                try {
                    int filled = Math.max(0, Math.min(10, (int)Math.round(Double.parseDouble(width.group(1)) / 10.0)));
                    StringBuilder stars = new StringBuilder();
                    for (int i = 0; i < 10; i++) stars.append(i < filled ? "★" : "☆");
                    data.kinozalStars = stars.toString();
                } catch (Exception ignored) { }
            }
        }
        Element info = doc.selectFirst(".bx1.justify h2");
        if (info != null) extractBoldFields(info, data.fields);

        Element description = doc.selectFirst(".bx1.justify p");
        if (description != null) {
            String value = description.text().replaceFirst("(?i)^\\s*О фильме\\s*:\\s*", "").trim();
            if (!value.isEmpty()) data.fields.put("О фильме", value);
        }

        Element technical = doc.selectFirst("#tabs");
        if (technical != null) extractBoldFields(technical, data.fields);

        // The "Релиз" tab is loaded by the same AJAX endpoint as screenshots,
        // with pagesd=0. Capture its parameters without loading it eagerly.
        java.util.regex.Matcher releaseTab = java.util.regex.Pattern.compile(
                "id=\\\"tbch0\\\"[\\s\\S]*?showtab\\(([0-9]+),([0-9]+)\\)")
                .matcher(doc.html());
        if (releaseTab.find()) {
            data.releaseRequestId = releaseTab.group(1);
            data.releasePagesd = releaseTab.group(2);
        }

        // Kinozal renders the "Подобные" list directly in #tabs2 on the
        // details page. It is NOT a showtab()/get_srv_details.php AJAX tab.
        // Parse the already-present table and keep its native release classes.
        // The similar tab is sometimes already rendered into #tabs2 by Kinozal,
        // but on other responses the container is only an AJAX placeholder.
        // Never mark the tab as loaded just because the empty #tabs2 container exists.
        Element similarTable = doc.selectFirst("#tabs2 table.tables3");
        if (similarTable != null) {
            java.util.LinkedHashSet<String> similarSeen = new java.util.LinkedHashSet<>();
            for (Element row : similarTable.select("tr")) {
                Element link = row.selectFirst("td a[href*=details.php]");
                if (link == null) continue;
                String relatedHref = link.absUrl("href");
                String relatedTitle = link.text().trim();
                if (relatedHref.isEmpty() || relatedTitle.length() < 3 || !similarSeen.add(relatedHref)) continue;
                Elements cells = row.select("> td");
                Torrent related = new Torrent();
                related.title = relatedTitle;
                related.href = relatedHref;
                related.size = cells.size() > 2 ? cells.get(2).text().trim() : "—";
                related.seeds = cells.size() > 3 ? cells.get(3).text().trim() : "—";
                related.leeches = cells.size() > 4 ? cells.get(4).text().trim() : "—";
                related.releaseType = link.classNames().contains("r1") ? "r1"
                        : link.classNames().contains("r2") ? "r2" : "r0";
                data.similarTorrents.add(related);
            }
            data.similarLoaded = !similarTable.select("tr").isEmpty();
        }
        for (Element link : doc.select(".mn1_menu a[href*=browse.php]")) {
            if (link.text().trim().toLowerCase(java.util.Locale.ROOT).contains("подобные раздачи")) {
                data.similarSearchUrl = link.absUrl("href");
                break;
            }
        }

        // Kinozal comments are embedded in the release page as div.tx blocks.
        // Read-only extraction: no input field, reply or submit action.
        java.util.LinkedHashSet<String> uniqueComments = new java.util.LinkedHashSet<>();
        for (Element comment : doc.select("div.tx")) {
            String value = comment.wholeText().replace('\u00a0', ' ')
                    // Some page fragments contain escaped line breaks as literal characters.
                    .replace("\\n", "\n")
                    .replace("\\r", "\n")
                    .replaceAll("[\\t\\x0B\\f\\r]+", " ")
                    .replaceAll(" *\\n *", "\n")
                    .replaceAll(" {2,}", " ").trim();
            if (!value.isEmpty()) uniqueComments.add(value);
        }
        data.comments.addAll(uniqueComments);
        // Kinozal loads the screenshot tab asynchronously. The detail page
        // contains showtab(id, pagesd), not the screenshot <img> elements.
        java.util.regex.Matcher screenshotTab = java.util.regex.Pattern.compile(
                "id=\\\"tbch[\\s\\S]*?showtab\\(([\\s\\S]*?),([\\s\\S]*?)\\)[\\s\\S]*?>([\\s\\S]*?)<",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(doc.html());
        while (screenshotTab.find()) {
            String tabLabel = Jsoup.parse(screenshotTab.group(3)).text()
                    .toLowerCase(java.util.Locale.ROOT);
            if (!tabLabel.contains("скриншот")) continue;
            data.screenshotRequestId = screenshotTab.group(1).replaceAll("[\\\"']", "").trim();
            data.screenshotPagesd = screenshotTab.group(2).replaceAll("[\\\"']", "").trim();
            break;
        }
        data.fields.putIfAbsent("Размер", torrent.size);

        Element ogImage = doc.selectFirst("meta[property=og:image]");
        if (ogImage != null) {
            String src = ogImage.attr("content").trim();
            if (!src.isEmpty()) data.poster = src.startsWith("http") ? src
                    : doc.baseUri().isEmpty() ? src
                    : java.net.URI.create(doc.baseUri()).resolve(src).toString();
        }
        if (data.poster.isEmpty()) {
            Element poster = doc.selectFirst("img[src*=/poster/]");
            if (poster != null) data.poster = poster.absUrl("src");
        }

        Element download = doc.selectFirst("a[href*=/download.php], a[href$=.torrent], a[href*=magnet:]");
        if (download != null) {
            String href = download.attr("href").trim();
            data.torrentLink = href.startsWith("magnet:") ? href : download.absUrl("href");
        }
        return data;
    }

    /**
     * Kinozal screenshot thumbnails are returned by get_srv_details.php,
     * selected by the id/pagesd values in the Screenshot tab's showtab(...).
     * Only img[src] URLs are retained; original-image href links are ignored.
     */
    private void loadReleaseText(TorrentDetails details,
            java.util.function.Consumer<TorrentDetails> callback) {
        if (details == null || details.releaseRequestId.isEmpty()
                || details.releasePagesd.isEmpty()) {
            callback.accept(details);
            return;
        }
        final String endpoint = Uri.parse(details.sourcePage).buildUpon()
                .path("/get_srv_details.php")
                .clearQuery()
                .appendQueryParameter("id", details.releaseRequestId)
                .appendQueryParameter("pagesd", details.releasePagesd)
                .build().toString();
        java.util.function.Consumer<String> onHtml = html -> {
            String release = "";
            if (html != null && !html.trim().isEmpty()) {
                try {
                    Document fragment = Jsoup.parse(html, endpoint);
                    Element content = fragment.selectFirst("#tabs, .justify, body");
                    if (content != null) release = content.wholeText().trim();
                    if (release.isEmpty() && content != null) release = content.text().trim();
                } catch (Exception e) {
                    Log.w("KinozalRelease", "Cannot parse release tab", e);
                }
            }
            details.releaseText = release;
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                callback.accept(details);
            } else {
                runOnUiThread(() -> callback.accept(details));
            }
        };
        if (activityBrowserSession.getWebView() != null) {
            fetchBrowserPage(endpoint, null, onHtml);
        } else {
            executeSafely(io, () -> {
                try { onHtml.accept(client.fetch(endpoint)); }
                catch (Exception e) {
                    Log.w("KinozalRelease", "Cannot load release tab", e);
                    runOnUiThread(() -> callback.accept(details));
                }
            });
        }
    }

    private void loadSimilarTorrents(TorrentDetails details,
            java.util.function.Consumer<TorrentDetails> callback) {
        if (details == null) { callback.accept(null); return; }
        final String endpoint;
        if (!details.similarSearchUrl.isEmpty()) {
            // Kinozal's actual "Подобные" tab is populated from the related-search
            // URL in the release sidebar when #tabs2 is still an AJAX placeholder.
            endpoint = details.similarSearchUrl;
        } else if (!details.similarRequestId.isEmpty() && !details.similarPagesd.isEmpty()) {
            endpoint = Uri.parse(details.sourcePage).buildUpon().path("/get_srv_details.php")
                    .clearQuery().appendQueryParameter("id", details.similarRequestId)
                    .appendQueryParameter("pagesd", details.similarPagesd).build().toString();
        } else {
            details.similarLoaded = true;
            details.similarLoading = false;
            callback.accept(details);
            return;
        }
        java.util.function.Consumer<String> onHtml = html -> {
            details.similarTorrents.clear();
            if (html != null && !html.trim().isEmpty()) try {
                Document fragment = Jsoup.parse(html, endpoint);
                java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
                for (Element row : fragment.select("table.tables3 tr")) {
                    Element link = row.selectFirst("td a[href*=details.php]");
                    if (link == null) continue;
                    String href = link.absUrl("href"), name = link.text().trim();
                    if (!href.contains("details.php?id=") || href.isEmpty()
                            || name.length() < 3 || !seen.add(href)) continue;
                    Torrent related = new Torrent();
                    related.title = name;
                    related.href = href;
                    related.size = related.seeds = related.leeches = "—";
                    Elements cells = row.select("> td");
                    if (cells.size() > 2) related.size = cells.get(2).text().trim();
                    if (cells.size() > 3) related.seeds = cells.get(3).text().trim();
                    if (cells.size() > 4) related.leeches = cells.get(4).text().trim();
                    related.releaseType = link.classNames().contains("r1") ? "r1"
                            : link.classNames().contains("r2") ? "r2" : "r0";
                    details.similarTorrents.add(related);
                }
            } catch (Exception e) { Log.w("KinozalSimilar", "Parse failed", e); }
            details.similarLoaded = true;
            details.similarLoading = false;
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) callback.accept(details);
            else runOnUiThread(() -> callback.accept(details));
        };
        if (activityBrowserSession.getWebView() != null) fetchBrowserPage(endpoint, null, onHtml);
        else executeSafely(io, () -> {
            try { onHtml.accept(client.fetch(endpoint)); }
            catch (Exception e) { Log.w("KinozalSimilar", "Load failed", e);
                runOnUiThread(() -> {
                    details.similarLoading = false;
                    details.similarLoaded = true;
                    callback.accept(details);
                });
            }
        });
    }

    private void loadScreenshotThumbnails(TorrentDetails details,
            java.util.function.Consumer<TorrentDetails> callback) {
        if (details == null || details.screenshotRequestId.isEmpty()
                || details.screenshotPagesd.isEmpty()) {
            callback.accept(details);
            return;
        }
        final String endpoint = Uri.parse(details.sourcePage).buildUpon()
                .path("/get_srv_details.php")
                .clearQuery()
                .appendQueryParameter("id", details.screenshotRequestId)
                .appendQueryParameter("pagesd", details.screenshotPagesd)
                .build().toString();

        java.util.function.Consumer<String> onHtml = html -> {
            if (html != null && !html.trim().isEmpty()) {
                try {
                    Document ajax = Jsoup.parse(html, endpoint);
                    for (Element image : ajax.select("img[src]")) {
                        String raw = image.attr("src").trim();
                        if (raw.isEmpty()) continue;
                        String decoded = raw;
                        try {
                            decoded = java.net.URLDecoder.decode(raw, "UTF-8");
                        } catch (Exception ignored) { }
                        String url = decoded;
                        // Match the reference client's rule: decoded src values
                        // containing an absolute HTTP URL are used as-is.
                        if (!url.toLowerCase(java.util.Locale.ROOT).contains("http")) {
                            url = image.absUrl("src");
                        }
                        if (url != null && url.toLowerCase(java.util.Locale.ROOT).contains("http")
                                && !details.screenshotThumbs.contains(url)) {
                            details.screenshotThumbs.add(url);
                        }
                    }
                } catch (Exception e) {
                    Log.w("KinozalScreenshots", "Cannot parse AJAX screenshot response", e);
                }
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                callback.accept(details);
            } else {
                runOnUiThread(() -> callback.accept(details));
            }
        };

        if (activityBrowserSession.getWebView() != null) {
            fetchBrowserPage(endpoint, null, onHtml);
        } else {
            executeSafely(io, () -> {
                try {
                    onHtml.accept(client.fetch(endpoint));
                } catch (Exception e) {
                    Log.w("KinozalScreenshots", "Cannot load screenshot AJAX endpoint", e);
                    runOnUiThread(() -> callback.accept(details));
                }
            });
        }
    }

    private void extractBoldFields(Element block, java.util.LinkedHashMap<String, String> fields) {
        for (Element bold : block.select("b")) {
            String label = bold.text().replaceAll("[:：]+$", "").trim();
            if (label.isEmpty()) continue;
            StringBuilder value = new StringBuilder();
            for (org.jsoup.nodes.Node node = bold.nextSibling(); node != null; node = node.nextSibling()) {
                if (node instanceof Element && ((Element) node).tagName().equalsIgnoreCase("b")) break;
                String part = org.jsoup.Jsoup.parse(node.toString()).text().trim();
                if (!part.isEmpty()) {
                    if (value.length() > 0) value.append(' ');
                    value.append(part);
                }
            }
            String text = value.toString().replaceAll("\\s+", " ").trim();
            if (!text.isEmpty()) fields.put(label, text);
        }
    }

    private String cleanDetailLabel(String value) {
        return value == null ? "" : value.replaceAll("[:：*]+$", "").trim();
    }

    private int parseInt(String value) {
        try { return Integer.parseInt(value.replaceAll("[^0-9]", "")); }
        catch (Exception ignored) { return 0; }
    }

    private void prefetchTorrentDetails(Torrent torrent) {
        if (torrent == null || torrent.href == null || torrent.href.trim().isEmpty()
                || activityBrowserSession.getWebView() == null || !pendingDetailPrefetchHref.isEmpty()
                || pendingBrowserCallback != null) return;
        final String href = torrent.href;
        final String key = "details|" + client.getMirror() + "|" + href;
        synchronized (pageCache) {
            if (pageCache.containsKey(key)) return;
        }
        // Do not touch the synchronized disk cache from the focus/UI callback.
        // showTorrent() performs its disk lookup asynchronously when the card opens.
        pendingDetailPrefetchHref = href;
        fetchBrowserPage(href, null, html -> {
            if (href.equals(pendingDetailPrefetchHref)) pendingDetailPrefetchHref = "";
            if (html == null || html.trim().isEmpty()) return;

            // WebView invokes this callback on the main thread. Parsing a full
            // Kinozal release page here freezes DPAD, Back and image delivery.
            // Keep all Jsoup work and disk writes on the I/O executor.
            executeSafely(io, () -> {
                try {
                    Document doc = Jsoup.parse(html, href);
                    TorrentDetails parsed = parseTorrentDetails(doc, torrent);
                    boolean valid = !parsed.title.trim().isEmpty()
                            && (doc.selectFirst("#main .content") != null
                            || doc.selectFirst("a[href*=download.php]") != null);
                    if (!valid) return;
                    synchronized (pageCache) { pageCache.put(key, html); }
                    torrentDetailsCache.put(key, parsed);
                    diskCache.put(key, html.getBytes(StandardCharsets.UTF_8));
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()
                                || !href.equals(activeTorrentDetailsHref)
                                || activeTorrentDetailsDialog != null) return;
                        progress.setVisibility(View.GONE);
                        // Prefetch only the detail HTML; screenshot data stays lazy.
                        showTorrentDetails(torrent, parsed);
                    });
                } catch (Exception e) {
                    Log.w("KinozalDetails", "Background prefetch parse failed", e);
                }
            });
        });
    }


    private void showTorrentDetails(Torrent torrent, TorrentDetails data) {
        // Ignore a late cache/prefetch callback for the card that is already
        // visible. Replacing the dialog here caused the one-frame blink on open.
        if (activeTorrentDetailsDialog != null && activeTorrentDetailsDialog.isShowing()
                && data != null && activeTorrentDetailsData != null
                && data.sourcePage != null
                && data.sourcePage.equals(activeTorrentDetailsData.sourcePage)) {
            return;
        }
        final long cardRenderStartedAt = RuntimeDiagnostics.now();
        RuntimeDiagnostics.begin("CARD_RENDER", "title=" + (data == null ? "" : data.title));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(10));
        root.setBackgroundColor(BG);
        // Keep the card immediately visible; defer the heavier details layout
        // until after the dialog gets its first frame on screen.

        TextView title = text(data.title, 20, GOLD, true);
        title.setMaxLines(2);
        title.setPadding(dp(4), dp(2), dp(4), dp(8));
        root.addView(title);

        LinearLayout mainArea = new LinearLayout(this);
        mainArea.setOrientation(LinearLayout.HORIZONTAL);
        mainArea.setGravity(Gravity.TOP);

        LinearLayout posterColumn = new LinearLayout(this);
        posterColumn.setOrientation(LinearLayout.VERTICAL);
        posterColumn.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);

        Button watch = button("Просмотр");
        watch.setTextSize(fontSize(15));
        watch.setTextColor(Color.WHITE);
        watch.setBackground(shape(RED, 0));
        watch.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(125, 48, 25) : RED, focused ? GOLD : 0)));
        LinearLayout.LayoutParams watchParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        watchParams.rightMargin = dp(8);
        actionRow.addView(watch, watchParams);

        Button favorite = button(isFavorite(torrent) ? "★" : "☆");
        favorite.setTextSize(fontSize(25));
        favorite.setTextColor(GOLD);
        favorite.setGravity(Gravity.CENTER);
        favorite.setContentDescription(isFavorite(torrent) ? "Убрать из избранного" : "Добавить в избранное");
        favorite.setBackground(shape(PANEL, 0));
        favorite.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        favorite.setOnClickListener(v -> {
            if (!requirePlusFeature("favorites")) return;
            toggleFavorite(torrent);
            boolean saved = isFavorite(torrent);
            favorite.setText(saved ? "★" : "☆");
            favorite.setContentDescription(saved ? "Убрать из избранного" : "Добавить в избранное");
        });
        registerPlusFeatureControl(favorite, "favorites");
        actionRow.addView(favorite, new LinearLayout.LayoutParams(dp(48), dp(48)));
        posterColumn.addView(actionRow);

        String releaseType = ReleaseTypeStyle.normalizeReleaseType(torrent == null ? "r0" : torrent.releaseType);
        int releaseButtonColor = ReleaseTypeStyle.color(releaseType);
        Button downloadTorrent = button("↓  Скачать торрент");
        downloadTorrent.setTextSize(fontSize(14));
        // Keep the original dark button appearance; use the release type only
        // for its label and thin outline instead of filling the whole button.
        downloadTorrent.setTextColor(releaseButtonColor);
        downloadTorrent.setBackground(shape(PANEL, releaseButtonColor));
        downloadTorrent.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL,
                        releaseButtonColor)));
        LinearLayout.LayoutParams downloadParams = new LinearLayout.LayoutParams(-1, dp(42));
        downloadParams.topMargin = dp(8);
        downloadParams.bottomMargin = dp(10);
        registerPlusFeatureControl(downloadTorrent, "torrent_download");
        posterColumn.addView(downloadTorrent, downloadParams);

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
        poster.setBackground(shape(PANEL, 0));
        // Show the Kinozal brand artwork instead of an empty dark rectangle when
        // a release has no poster or its remote image cannot be loaded.
        poster.setImageResource(R.drawable.kinozal_poster_placeholder);
        posterColumn.addView(poster, new LinearLayout.LayoutParams(-1, dp(260)));

        LinearLayout ratings = new LinearLayout(this);
        ratings.setOrientation(LinearLayout.VERTICAL);
        ratings.setGravity(Gravity.CENTER_HORIZONTAL);
        ratings.setPadding(dp(2), dp(8), dp(2), dp(2));

        LinearLayout imdbRow = new LinearLayout(this);
        imdbRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView imdbLabel = text("▪ IMDb", 12, GOLD, true);
        imdbRow.addView(imdbLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView imdbValue = text(data.imdbRating, 12, Color.WHITE, true);
        imdbValue.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        imdbRow.addView(imdbValue);
        ratings.addView(imdbRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout kpRow = new LinearLayout(this);
        kpRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView kpLabel = text("▪ Кинопоиск", 12, GOLD, true);
        kpRow.addView(kpLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView kpValue = text(data.kinopoiskRating, 12, Color.WHITE, true);
        kpValue.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        kpRow.addView(kpValue);
        ratings.addView(kpRow, new LinearLayout.LayoutParams(-1, -2));

        TextView kinozalRating = text("Kinozal  " + data.kinozalRating, 14, TEAL, true);
        kinozalRating.setGravity(Gravity.CENTER);
        kinozalRating.setPadding(0, dp(4), 0, 0);
        ratings.addView(kinozalRating, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout starRow = new LinearLayout(this);
        starRow.setGravity(Gravity.CENTER);
        float kinozalScore = 0f;
        try {
            java.util.regex.Matcher ratingMatcher = java.util.regex.Pattern
                    .compile("(\\d+(?:[.,]\\d+)?)").matcher(data.kinozalRating);
            if (ratingMatcher.find()) kinozalScore = Math.max(0f, Math.min(10f,
                    Float.parseFloat(ratingMatcher.group(1).replace(',', '.'))));
        } catch (Exception ignored) { }
        for (int i = 0; i < 10; i++) {
            String glyph = kinozalScore >= i + 1f ? "★"
                    : kinozalScore >= i + 0.5f ? "⯪" : "☆";
            TextView star = text(glyph, 13,
                    kinozalScore >= i + 0.5f ? GOLD : Color.rgb(105, 111, 115), true);
            star.setGravity(Gravity.CENTER);
            starRow.addView(star, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        ratings.addView(starRow, new LinearLayout.LayoutParams(-1, -2));

        posterColumn.addView(ratings, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams posterParams = new LinearLayout.LayoutParams(dp(190), -1);
        posterParams.rightMargin = dp(12);
        mainArea.addView(posterColumn, posterParams);

        LinearLayout detailsColumn = new LinearLayout(this);
        detailsColumn.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.HorizontalScrollView tabsScroll = new android.widget.HorizontalScrollView(this);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        tabsScroll.setFillViewport(false);
        tabsScroll.setFocusable(false);
        tabsScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        Button descriptionTab = button("Описание");
        Button technicalTab = button("Техданные");
        Button releaseTab = button("Релиз");
        Button screenshotsTab = button("Скрины");
        Button similarTab = button("Подобные");
        Button commentsTab = button("Комменты");
        Button jackettTab = button("Другие");
        registerPlusFeatureControl(screenshotsTab, "screenshots");
        registerPlusFeatureControl(similarTab, "similar");
        registerPlusFeatureControl(commentsTab, "comments");
        Button[] tabButtons = {descriptionTab, technicalTab, releaseTab, screenshotsTab, similarTab, commentsTab, jackettTab};
        for (int tabIndex = 0; tabIndex < tabButtons.length; tabIndex++) {
            Button tab = tabButtons[tabIndex];
            if (tab.getVisibility() != View.VISIBLE) continue;
            tab.setId(View.generateViewId());
            tab.setTextSize(fontSize(13));
            tab.setSingleLine(true);
            tab.setMinWidth(dp(82));
            tab.setPadding(dp(9), 0, dp(9), 0);
            LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(-2, dp(44));
            if (tabIndex > 0) tabParams.leftMargin = dp(7);
            tabs.addView(tab, tabParams);
        }
        tabsScroll.addView(tabs, new android.widget.HorizontalScrollView.LayoutParams(-2, -1));
        detailsColumn.addView(tabsScroll, new LinearLayout.LayoutParams(-1, dp(48)));

        ScrollView detailsScroll = new ScrollView(this);
        detailsScroll.setFillViewport(true);
        LinearLayout detailContent = new LinearLayout(this);
        detailContent.setOrientation(LinearLayout.VERTICAL);
        detailContent.setPadding(dp(8), dp(10), dp(8), dp(12));
        detailsScroll.addView(detailContent);
        detailsColumn.addView(detailsScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        mainArea.addView(detailsColumn, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(mainArea, new LinearLayout.LayoutParams(-1, 0, 1));

        String[][] groups = {
                {"Год выпуска", "Жанр", "Выпущено", "Режиссер", "В ролях", "О фильме"},
                {"Качество", "Видео", "Аудио", "Субтитры", "Продолжительность", "Перевод", "Размер", "Язык"}
        };
        final int[] active = {0};
        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            detailContent.removeAllViews();
            if (active[0] == 2) {
                if (!data.releaseLoaded && data.releaseText.isEmpty()) {
                    detailContent.addView(text(data.releaseLoading ? "Загружаем сведения о релизе…"
                            : "Загружаем сведения о релизе…", 15, Color.LTGRAY, false));
                    if (!data.releaseLoading && !data.releaseRequestId.isEmpty()
                            && !data.releasePagesd.isEmpty()) {
                        data.releaseLoading = true;
                        loadReleaseText(data, ready -> {
                            data.releaseLoading = false;
                            data.releaseLoaded = true;
                            if (active[0] == 2) render[0].run();
                        });
                    } else if (data.releaseRequestId.isEmpty() || data.releasePagesd.isEmpty()) {
                        data.releaseLoaded = true;
                        detailContent.removeAllViews();
                        detailContent.addView(text("Вкладка «Релиз» на странице не найдена.",
                                15, Color.LTGRAY, false));
                    }
                } else if (!data.releaseText.isEmpty()) {
                    TextView release = text(data.releaseText, 16, Color.WHITE, false);
                    release.setLineSpacing(dp(3), 1f);
                    detailContent.addView(release, new LinearLayout.LayoutParams(-1, -2));
                }
                descriptionTab.setBackground(shape(descriptionTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, descriptionTab.hasFocus() ? GOLD : 0));
                technicalTab.setBackground(shape(technicalTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, technicalTab.hasFocus() ? GOLD : 0));
                releaseTab.setBackground(shape(releaseTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, releaseTab.hasFocus() ? GOLD : 0));
                detailsScroll.scrollTo(0, 0);
                return;
            }
            if (active[0] == 3) {
                if (data.screenshotThumbs.isEmpty()) {
                    String message = data.screenshotsLoading ? "Загружаем скриншоты…"
                            : data.screenshotsLoaded || data.screenshotRequestId.isEmpty()
                            || data.screenshotPagesd.isEmpty()
                            ? "Скриншоты на странице раздачи не найдены."                            : "Загружаем скриншоты…";
                    detailContent.addView(text(message, 15, Color.LTGRAY, false));
                    if (!data.screenshotsLoaded && !data.screenshotsLoading
                            && !data.screenshotRequestId.isEmpty()
                            && !data.screenshotPagesd.isEmpty()) {
                        data.screenshotsLoading = true;
                        loadScreenshotThumbnails(data, ready -> {
                            data.screenshotsLoading = false;
                            data.screenshotsLoaded = true;
                            if (active[0] == 3) render[0].run();
                        });
                    } else if (data.screenshotRequestId.isEmpty()
                            || data.screenshotPagesd.isEmpty()) {
                        data.screenshotsLoaded = true;
                    }
                } else {
                    detailContent.addView(text("Скриншоты (" + data.screenshotThumbs.size() + ")",
                            13, TEAL, true));
                    for (int shot = 0; shot < data.screenshotThumbs.size(); shot += 2) {
                        LinearLayout shotRow = new LinearLayout(this);
                        shotRow.setOrientation(LinearLayout.HORIZONTAL);
                        shotRow.setGravity(Gravity.TOP);
                        for (int col = 0; col < 2 && shot + col < data.screenshotThumbs.size(); col++) {
                            final int shotIndex = shot + col;
                            ImageView preview = new ImageView(this);
                            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                            preview.setBackground(shape(PANEL, 0));
                            preview.setFocusable(false);
                            preview.setContentDescription("Скриншот " + (shotIndex + 1));
                            LinearLayout.LayoutParams imageParams =
                                    new LinearLayout.LayoutParams(0, dp(190), 1);
                            if (col == 1) imageParams.leftMargin = dp(8);
                            shotRow.addView(preview, imageParams);
                            loadImageIntoView(data.screenshotThumbs.get(shotIndex), preview);
                        }
                        detailContent.addView(shotRow,
                                new LinearLayout.LayoutParams(-1, dp(198)));
                    }
                }
                descriptionTab.setBackground(shape(descriptionTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, descriptionTab.hasFocus() ? GOLD : 0));
                technicalTab.setBackground(shape(technicalTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, technicalTab.hasFocus() ? GOLD : 0));
                screenshotsTab.setBackground(shape(screenshotsTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, screenshotsTab.hasFocus() ? GOLD : 0));
                detailsScroll.scrollTo(0, 0);
                return;
            }
            if (active[0] == 4) {
                if (!data.similarLoaded) {
                    detailContent.addView(text("Загружаем похожие раздачи…", 15, Color.LTGRAY, false));
                    if (!data.similarLoading && (!data.similarSearchUrl.isEmpty()
                            || (!data.similarRequestId.isEmpty() && !data.similarPagesd.isEmpty()))) {
                        data.similarLoading = true;
                        loadSimilarTorrents(data, ready -> { if (active[0] == 4) render[0].run(); });
                    } else if (data.similarSearchUrl.isEmpty()
                            && (data.similarRequestId.isEmpty() || data.similarPagesd.isEmpty())) {
                        data.similarLoaded = true; detailContent.removeAllViews();
                        detailContent.addView(text("Список похожих раздач на странице не найден.", 15, Color.LTGRAY, false));
                    }
                } else if (data.similarTorrents.isEmpty()) {
                    detailContent.addView(text("Похожие раздачи не найдены.", 15, Color.LTGRAY, false));
                } else {
                    detailContent.addView(text("Подобные раздачи (" + data.similarTorrents.size() + ")", 13, TEAL, true));
                    View previousSimilarRow = null;
                    for (Torrent related : data.similarTorrents) {
                        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setId(View.generateViewId());
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setFocusable(true);
                        row.setFocusableInTouchMode(false);
                        row.setClickable(true);
                        row.setBackground(shape(PANEL, 0)); row.setPadding(dp(8), dp(8), dp(8), dp(8));
                        row.setOnFocusChangeListener((v, focused) ->
                                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL,
                                        focused ? GOLD : 0)));
                        if (previousSimilarRow == null) {
                            similarTab.setNextFocusDownId(row.getId());
                            row.setNextFocusUpId(similarTab.getId());
                        } else {
                            previousSimilarRow.setNextFocusDownId(row.getId());
                            row.setNextFocusUpId(previousSimilarRow.getId());
                        }
                        TextView name = text(related.title, 14, ReleaseTypeStyle.color(related.releaseType), true);
                        name.setMaxLines(2); row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
                        TextView meta = text(related.size + "  ↑" + related.seeds + "  ↓" + related.leeches, 11, Color.LTGRAY, false);
                        meta.setGravity(Gravity.CENTER); row.addView(meta, new LinearLayout.LayoutParams(dp(150), -2));
                        row.setOnClickListener(v -> showTorrent(related));
                        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                        params.bottomMargin = dp(6); detailContent.addView(row, params);
                        previousSimilarRow = row;
                    }
                }
                detailsScroll.scrollTo(0, 0); return;
            }
            if (active[0] == 5) {
                if (data.comments.isEmpty()) {
                    detailContent.addView(text("Комментарии к этой раздаче не найдены.",
                            15, Color.LTGRAY, false));
                } else {
                    detailContent.addView(text("Комментарии (" + data.comments.size() + ")",
                            13, TEAL, true));
                    for (int commentIndex = 0; commentIndex < data.comments.size(); commentIndex++) {
                        LinearLayout commentCard = new LinearLayout(this);
                        commentCard.setOrientation(LinearLayout.VERTICAL);
                        commentCard.setPadding(dp(12), dp(10), dp(12), dp(10));
                        commentCard.setBackground(shape(PANEL, dp(8)));
                        TextView number = text("Комментарий " + (commentIndex + 1),
                                12, TEAL, true);
                        number.setPadding(0, 0, 0, dp(5));
                        commentCard.addView(number);
                        TextView body = text(data.comments.get(commentIndex),
                                14, Color.WHITE, false);
                        body.setLineSpacing(dp(2), 1.0f);
                        body.setTextIsSelectable(false);
                        commentCard.addView(body, new LinearLayout.LayoutParams(-1, -2));
                        LinearLayout.LayoutParams commentParams =
                                new LinearLayout.LayoutParams(-1, -2);
                        commentParams.bottomMargin = dp(8);
                        detailContent.addView(commentCard, commentParams);
                    }
                }
                detailsScroll.scrollTo(0, 0);
                return;
            }
            String[] keys = groups[active[0] == 0 ? 0 : 1];
            boolean any = false;
            int index = 0;
            while (index < keys.length) {
                String key = keys[index];
                String value = data.fields.get(key);
                if (value == null || value.trim().isEmpty()) { index++; continue; }
                any = true;
                boolean fullWidth = active[0] == 0
                        && ("В ролях".equals(key) || "О фильме".equals(key));
                if (fullWidth) {
                    addDetailField(detailContent, key, value, -1, true);
                    index++;
                    continue;
                }
                LinearLayout pair = new LinearLayout(this);
                pair.setOrientation(LinearLayout.HORIZONTAL);
                pair.setGravity(Gravity.TOP);
                addDetailField(pair, key, value, 0, active[0] == 0);
                index++;
                if (index < keys.length) {
                    String nextKey = keys[index];
                    String nextValue = data.fields.get(nextKey);
                    boolean nextFullWidth = active[0] == 0
                            && ("В ролях".equals(nextKey) || "О фильме".equals(nextKey));
                    if (!nextFullWidth && nextValue != null && !nextValue.trim().isEmpty()) {
                        addDetailField(pair, nextKey, nextValue, 1, active[0] == 0);
                        index++;
                    }
                }
                detailContent.addView(pair, new LinearLayout.LayoutParams(-1, -2));
                View divider = new View(this);
                divider.setBackgroundColor(Color.rgb(65, 70, 74));
                detailContent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
            }
            if (!any) detailContent.addView(text("Сведения на странице не найдены.", 15, Color.LTGRAY, false));
            // Tab selection controls content only. Visual highlighting follows
            // actual DPAD focus, so the unfocused Description tab is not lit
            // while the default focus is on Просмотр.
            descriptionTab.setBackground(shape(descriptionTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, descriptionTab.hasFocus() ? GOLD : 0));
            technicalTab.setBackground(shape(technicalTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, technicalTab.hasFocus() ? GOLD : 0));
            screenshotsTab.setBackground(shape(screenshotsTab.hasFocus() ? Color.rgb(65, 72, 73) : PANEL, screenshotsTab.hasFocus() ? GOLD : 0));
            detailsScroll.scrollTo(0, 0);
        };
        descriptionTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        technicalTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        releaseTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        screenshotsTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        similarTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        commentsTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        jackettTab.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(65, 72, 73) : PANEL, focused ? GOLD : 0)));
        descriptionTab.setOnClickListener(v -> { active[0] = 0; render[0].run(); });
        technicalTab.setOnClickListener(v -> { active[0] = 1; render[0].run(); });
        releaseTab.setOnClickListener(v -> { active[0] = 2; render[0].run(); });
        screenshotsTab.setOnClickListener(v -> { if (!requirePlusFeature("screenshots")) return; active[0] = 3; render[0].run(); });
        similarTab.setOnClickListener(v -> { if (!requirePlusFeature("similar")) return; active[0] = 4; render[0].run(); });
        commentsTab.setOnClickListener(v -> { if (!requirePlusFeature("comments")) return; active[0] = 5; render[0].run(); });
        jackettTab.setOnClickListener(v -> searchJackett(torrent.title, data.poster));
        // Initial details rendering is deferred until the dialog is attached.

        // Add a release to "Недавно смотрели" only after an explicit user action.
        watch.setOnClickListener(v -> {
            if (!watch.isEnabled()) return;
            watch.setEnabled(false);
            watch.setText("Подготовка…");
            saveRecentlyViewed(torrent, data);
            playTorrent(data, watch);
        });
        downloadTorrent.setOnClickListener(v -> {
            if (!requirePlusFeature("torrent_download")) return;
            saveRecentlyViewed(torrent);
            downloadTorrentFile(data);
        });
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout seasonalCardHost = new FrameLayout(this);
        seasonalCardHost.setClipChildren(false);
        seasonalCardHost.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        seasonalCardHost.addView(new SeasonalEffectsOverlay(this),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(seasonalCardHost)
                .create();
        dialog.show();
        activeTorrentDetailsDialog = dialog;
        RuntimeDiagnostics.event("CARD_DIALOG_SHOW", "title=" + data.title);
        RuntimeDiagnostics.end("CARD_RENDER", cardRenderStartedAt, "dialogShown=true");
        activeTorrentDetailsTorrent = torrent;
        activeTorrentDetailsData = data;
        dialog.setOnDismissListener(ignored -> {
            // A Plus entitlement refresh can replace this dialog with a new card.
            // The old dialog's dismiss callback may arrive after the replacement is
            // already visible; never move DPAD focus back to the catalogue in that case.
            if (activeTorrentDetailsDialog != dialog) return;
            RuntimeDiagnostics.event("CARD_DIALOG_DISMISS", "title=" + (activeTorrentDetailsData == null ? "" : activeTorrentDetailsData.title));
            activeTorrentDetailsDialog = null;
            activeTorrentDetailsTorrent = null;
            activeTorrentDetailsData = null;
            if (refreshingTorrentCardForPlus) return;
            View returnFocus = focusedTorrentSource;
            focusedTorrentSource = null;
            if (returnFocus != null) {
                returnFocus.post(() -> {
                    if (returnFocus.isAttachedToWindow()
                            && returnFocus.getVisibility() == View.VISIBLE
                            && returnFocus.isFocusable()) {
                        returnFocus.requestFocus();
                    }
                });
            }
        });
        if (dialog.getWindow() != null) {
            android.view.Window window = dialog.getWindow();
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            window.getDecorView().setBackgroundColor(BG);
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams windowParams = window.getAttributes();
            windowParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
            windowParams.height = ViewGroup.LayoutParams.MATCH_PARENT;
            windowParams.dimAmount = 0.72f;
            window.setAttributes(windowParams);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        // Let Android display the dialog shell first, then populate the
        // details column. This avoids building all detail rows before the
        // first visible frame and removes the artificial 320 ms entrance delay.
        root.postOnAnimation(() -> {
            if (root.getParent() == null || dialog.isShowing()) {
                if (root.getParent() != null) render[0].run();
            }
        });
        if (data.poster != null && !data.poster.isEmpty()) loadImageIntoView(data.poster, poster);
        watch.requestFocus();
        // Warm the small info-hash request while the user is reading the card.
        // A click during this request joins the same in-flight operation instead
        // of waiting for a second WebView navigation.
        prefetchInfoHash(data);
    }

    private void addDetailField(LinearLayout parent, String key, String value, int column, boolean description) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(8), dp(7), dp(10), dp(9));
        TextView label = text(key, 16, TEAL, true);
        TextView valueView = text(value, 16, Color.WHITE, false);
        valueView.setLineSpacing(dp(1), 1f);
        block.addView(label);
        block.addView(valueView);
        if (column < 0) {
            parent.addView(block, new LinearLayout.LayoutParams(-1, -2));
        } else {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
            if (column == 1) params.leftMargin = dp(8);
            parent.addView(block, params);
        }
    }

    private String getReleaseId(TorrentDetails data) {
        String page = data.sourcePage == null ? "" : data.sourcePage.trim();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:[?&]id=)([0-9]+)").matcher(page);
        return matcher.find() ? matcher.group(1) : null;
    }

    private String parseInfoHash(String response) {
        if (response == null || response.isEmpty()) return null;
        java.util.regex.Matcher itemMatcher = java.util.regex.Pattern
                .compile("(?is)<li>[^<]*?:\\s*([0-9a-f]{40})\\s*</li>").matcher(response);
        if (itemMatcher.find()) return itemMatcher.group(1).toLowerCase(java.util.Locale.ROOT);
        java.util.regex.Matcher hashMatcher = java.util.regex.Pattern
                .compile("(?i)\\b[0-9a-f]{40}\\b").matcher(response);
        return hashMatcher.find() ? hashMatcher.group().toLowerCase(java.util.Locale.ROOT) : null;
    }

    private void prefetchInfoHash(TorrentDetails data) {
        requestInfoHash(data, null);    }

    private void requestInfoHash(TorrentDetails data,
            java.util.function.Consumer<String> callback) {
        String releaseId = getReleaseId(data);
        if (releaseId == null) {
            if (callback != null) callback.accept(null);
            return;
        }

        String cached;
        synchronized (infoHashCache) { cached = infoHashCache.get(releaseId); }
        if (cached != null) {
            if (callback != null) callback.accept(cached);
            return;
        }

        if (releaseId.equals(pendingInfoHashId) && pendingInfoHashTimeout != null) {
            if (callback != null) pendingInfoHashCallbacks.add(callback);
            return;
        }

        if (pendingInfoHashTimeout != null) {
            browserHandler.removeCallbacks(pendingInfoHashTimeout);
            pendingInfoHashTimeout = null;
        }
        if (pendingInfoHashId != null) {
            List<java.util.function.Consumer<String>> old =
                    new ArrayList<>(pendingInfoHashCallbacks);
            pendingInfoHashCallbacks.clear();
            pendingInfoHashId = null;
            for (java.util.function.Consumer<String> waiter : old) waiter.accept(null);
        }

        pendingInfoHashId = releaseId;
        final long requestId = ++pendingInfoHashRequestId;
        pendingInfoHashCallbacks.clear();
        if (callback != null) pendingInfoHashCallbacks.add(callback);

        // Fetch the playback hash through the authenticated native HTTP client.
        // This does not occupy the Activity WebView navigation lane, so feed refreshes
        // cannot hold the Watch button behind catalogue requests.
        pendingInfoHashTimeout = () -> {
            if (requestId != pendingInfoHashRequestId
                    || !releaseId.equals(pendingInfoHashId)) return;
            pendingInfoHashTimeout = null;
            pendingInfoHashId = null;
            List<java.util.function.Consumer<String>> waiters =
                    new ArrayList<>(pendingInfoHashCallbacks);
            pendingInfoHashCallbacks.clear();
            for (java.util.function.Consumer<String> waiter : waiters) waiter.accept(null);
        };
        browserHandler.postDelayed(pendingInfoHashTimeout, 25000);

        final String endpoint = Uri.parse(data.sourcePage).buildUpon()
                .path("/get_srv_details.php")
                .clearQuery()
                .appendQueryParameter("id", releaseId)
                .appendQueryParameter("action", "2")
                .build().toString();
        final String referer = data.sourcePage;
        executeSafely(externalServicesIo, () -> {
            String hash = null;
            try {
                hash = parseInfoHash(client.fetchTextWithReferer(endpoint, referer));
            } catch (Exception e) {
                Log.w("KinozalPlayback", "Native infohash request failed: "
                        + e.getClass().getSimpleName());
            }
            final String result = hash;
            browserHandler.post(() -> {
                if (requestId != pendingInfoHashRequestId
                        || !releaseId.equals(pendingInfoHashId)) return;
                if (pendingInfoHashTimeout != null) {
                    browserHandler.removeCallbacks(pendingInfoHashTimeout);
                    pendingInfoHashTimeout = null;
                }
                if (result != null) {
                    synchronized (infoHashCache) { infoHashCache.put(releaseId, result); }
                }
                List<java.util.function.Consumer<String>> waiters =
                        new ArrayList<>(pendingInfoHashCallbacks);
                pendingInfoHashCallbacks.clear();
                pendingInfoHashId = null;
                for (java.util.function.Consumer<String> waiter : waiters) waiter.accept(result);
            });
        });
    }

    private void playTorrent(TorrentDetails data, Button watchButton) {
        requestInfoHash(data, hash -> {
            if (watchButton != null) {
                watchButton.setEnabled(true);
                watchButton.setText("Просмотр");
            }
            if (hash == null) {
                showMessage("Не удалось получить ссылку для воспроизведения. Проверьте авторизацию Kinozal и повторите.");
                return;
            }

            String magnet = "magnet:?xt=urn:btih:" + hash
                    + "&dn=" + Uri.encode(data.title == null ? "" : data.title);
            android.content.SharedPreferences playbackPrefs =
                    getSharedPreferences(PREFS, MODE_PRIVATE);
            if (playbackPrefs.getBoolean("seedpipe_preferred", false)
                    && PlusAccess.hasFeature(this, "seedpipe_streaming")) {
                playWithSeedpipe(magnet, data);
                return;
            }
            // A stale preference can remain after Plus expires or is removed.
            // In that case silently fall back to TorrServe instead of blocking playback.
            if (playbackPrefs.getBoolean("seedpipe_preferred", false)) {
                playbackPrefs.edit().putBoolean("seedpipe_preferred", false).apply();
            }
            String remote = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString("torrserve_url", "http://localhost:8090").trim().replaceAll("/+$", "");
            String remoteHost = remote.isEmpty() ? "" : Uri.parse(remote).getHost();
            boolean localTorrServer = "127.0.0.1".equals(remoteHost)
                    || "localhost".equalsIgnoreCase(remoteHost)
                    || "::1".equals(remoteHost);
            // On the same Android device, hand the magnet to the installed TorrServe app.
            // The REST /torrents add endpoint only queues a torrent and does not start playback.
            if (!remote.isEmpty() && !localTorrServer) {
                addMagnetToExternalTorrServer(remote, magnet, data);
                return;
            }
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(magnet));
            intent.setPackage("ru.yourok.torrserve");
            intent.putExtra("poster", data.poster == null ? "" : data.poster);
            intent.putExtra("title", data.title == null ? "" : data.title);
            try {
                startActivity(intent);
            } catch (Exception e) {
                showMessage("Не удалось открыть TorrServe. Проверьте, что он установлен.");
            }
        });
    }



    private void showTorrentEngineSettings() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean seedpipeAvailable = PlusAccess.hasFeature(this, "seedpipe_streaming");

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(12), dp(18), dp(10));
        panel.setBackgroundColor(BG);

        TextView torrTitle = text("TorrServe", 16, GOLD, true);
        panel.addView(torrTitle);
        torrServeAddressField = new EditText(this);
        torrServeAddressField.setSingleLine(true);
        torrServeAddressField.setText(prefs.getString("torrserve_url", "http://localhost:8090"));
        torrServeAddressField.setHint("http://адрес:8090");
        styleSettingsEdit(torrServeAddressField);
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(-1, dp(46));
        fieldParams.topMargin = dp(6);
        panel.addView(torrServeAddressField, fieldParams);

        LinearLayout torrActions = new LinearLayout(this);
        torrActions.setOrientation(LinearLayout.HORIZONTAL);
        Button torrSave = settingsPillButton("Сохранить");
        Button torrTest = settingsPillButton("Проверить соединение");
        Button torrClear = settingsPillButton("Очистить");
        torrActions.addView(torrSave, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams testParams = new LinearLayout.LayoutParams(0, dp(44), 1.35f);
        testParams.leftMargin = dp(8);
        torrActions.addView(torrTest, testParams);
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(0, dp(44), 0.85f);
        clearParams.leftMargin = dp(8);
        torrActions.addView(torrClear, clearParams);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, -2);
        actionsParams.topMargin = dp(8);
        panel.addView(torrActions, actionsParams);

        View separator = new View(this);
        separator.setBackgroundColor(0xFF394044);
        LinearLayout.LayoutParams separatorParams = new LinearLayout.LayoutParams(-1, dp(1));
        separatorParams.topMargin = dp(16);
        separatorParams.bottomMargin = dp(12);
        panel.addView(separator, separatorParams);

        TextView seedTitle = text("Seedpipe", 16, GOLD, true);
        panel.addView(seedTitle);
        CheckBox prefer = new CheckBox(this);
        prefer.setText("Предпочитать Seedpipe вместо TorrServe");
        prefer.setTextColor(Color.WHITE);
        prefer.setButtonTintList(android.content.res.ColorStateList.valueOf(GOLD));
        prefer.setChecked(prefs.getBoolean("seedpipe_preferred", false));
        panel.addView(prefer);

        TextView urlLabel = text("Адрес Seedpipe (локальный или удалённый)", 13, Color.LTGRAY, false);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(8);
        panel.addView(urlLabel, labelParams);
        EditText seedUrl = new EditText(this);
        seedUrl.setSingleLine(true);
        seedUrl.setHint("http://127.0.0.1:7373");
        seedUrl.setText(prefs.getString("seedpipe_url", "http://127.0.0.1:7373"));
        seedUrl.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        styleSettingsEdit(seedUrl);
        panel.addView(seedUrl, new LinearLayout.LayoutParams(-1, dp(46)));

        TextView connectionState = text(
                prefs.getString("seedpipe_token", "").isEmpty()
                        ? "Seedpipe: не подключался" : "Seedpipe: проверяем подключение…",
                13, 0xFFFFC857, true);
        LinearLayout.LayoutParams stateParams = new LinearLayout.LayoutParams(-1, -2);
        stateParams.topMargin = dp(7);
        panel.addView(connectionState, stateParams);
        Button connect = settingsPillButton("Подключить Seedpipe");
        LinearLayout.LayoutParams connectParams = new LinearLayout.LayoutParams(-1, dp(44));
        connectParams.topMargin = dp(8);
        panel.addView(connect, connectParams);

        // Without Plus the Seedpipe section remains visible but entirely read-only.
        prefer.setEnabled(seedpipeAvailable);
        seedUrl.setEnabled(seedpipeAvailable);
        connect.setEnabled(seedpipeAvailable);
        connectionState.setAlpha(seedpipeAvailable ? 1f : 0.42f);
        prefer.setAlpha(seedpipeAvailable ? 1f : 0.42f);
        seedUrl.setAlpha(seedpipeAvailable ? 1f : 0.42f);
        connect.setAlpha(seedpipeAvailable ? 1f : 0.42f);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(panel, new ScrollView.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Торрент движок")
                .setView(scroll)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сохранить", null)
                .create();

        torrClear.setOnClickListener(v -> torrServeAddressField.setText(""));
        torrSave.setOnClickListener(v -> {
            String value = torrServeAddressField.getText().toString().trim().replaceAll("/+$", "");
            if (!value.isEmpty() && !validJackettBase(value)) {
                showMessage("Укажите адрес с http:// или https://");
                return;
            }
            prefs.edit().putString("torrserve_url", value).apply();
            showMessage("Адрес TorrServe сохранён");
        });
        torrTest.setOnClickListener(v -> checkTorrServeConnection());
        connect.setOnClickListener(v -> {
            if (!requirePlusFeature("seedpipe_streaming")) return;
            String address = seedUrl.getText().toString().trim().replaceAll("/+$", "");
            if (!(address.startsWith("http://") || address.startsWith("https://"))) {
                showMessage("Укажите полный адрес Seedpipe, начиная с http:// или https://");
                return;
            }
            prefs.edit().putString("seedpipe_url", address)
                    .putBoolean("seedpipe_preferred", prefer.isChecked()).apply();
            connect.setEnabled(false);
            connectionState.setText("Подключаемся к Seedpipe…");
            executeSafely(io, () -> {
                try {
                    try {
                        org.json.JSONObject status = SeedpipeClient.status(this);
                        String version = status.optString("version", "соединение установлено");
                        runOnUiThread(() -> {
                            connectionState.setText("Seedpipe подключён · " + version);
                            connect.setEnabled(true);
                            showMessage("Seedpipe уже доступен");
                        });
                        return;
                    } catch (Exception statusError) {
                        String message = safe(statusError.getMessage());
                        if (!message.contains("HTTP 401")
                                && !message.contains("authentication-required")
                                && !message.contains("HTTP 403")) throw statusError;
                    }
                    org.json.JSONObject request = SeedpipeClient.askForAccess(this);
                    String accessSecret = request.optString("secret", "");
                    String code = request.optString("code", "");
                    if (accessSecret.isEmpty() || code.isEmpty())
                        throw new java.io.IOException("Seedpipe вернул неполные данные запроса доступа.");
                    runOnUiThread(() -> openSeedpipeApproval(code));
                    String grantedToken = "";
                    for (int attempt = 0; attempt < 150; attempt++) {
                        org.json.JSONObject claim = SeedpipeClient.claimAccess(this, accessSecret);
                        String state = claim.optString("status", "");
                        if ("allowed".equals(state)) {
                            grantedToken = claim.optString("token", "");
                            break;
                        }
                        if ("denied".equals(state))
                            throw new java.io.IOException("Запрос доступа отклонён в Seedpipe.");
                        Thread.sleep(2000L);
                    }
                    if (grantedToken.isEmpty())
                        throw new java.io.IOException("Истекло ожидание подтверждения доступа в Seedpipe.");
                    prefs.edit().putString("seedpipe_token", grantedToken).apply();
                    org.json.JSONObject status = SeedpipeClient.status(this);
                    String version = status.optString("version", "соединение установлено");
                    runOnUiThread(() -> {
                        connectionState.setText("Seedpipe подключён · " + version);
                        connect.setEnabled(true);
                        showMessage("Доступ к Seedpipe получен");
                    });
                } catch (Exception e) {
                    String error = safe(e.getMessage());
                    runOnUiThread(() -> {
                        connectionState.setText("Не подключён: " + error);
                        connect.setEnabled(true);
                        showMessage("Не удалось подключить Seedpipe: " + error);
                    });
                }
            });
        });
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String torr = torrServeAddressField.getText().toString().trim().replaceAll("/+$", "");
                if (!torr.isEmpty() && !validJackettBase(torr)) {
                    showMessage("Укажите адрес TorrServe с http:// или https://");
                    return;
                }
                if (seedpipeAvailable) {
                    String seed = seedUrl.getText().toString().trim().replaceAll("/+$", "");
                    if (!(seed.startsWith("http://") || seed.startsWith("https://"))) {
                        showMessage("Укажите полный адрес Seedpipe, начиная с http:// или https://");
                        return;
                    }
                    prefs.edit().putString("seedpipe_url", seed)
                            .putBoolean("seedpipe_preferred", prefer.isChecked()).apply();
                }
                prefs.edit().putString("torrserve_url", torr).apply();
                dialog.dismiss();
                showMessage("Настройки торрент-движка сохранены");
            });
        });
        dialog.show();
        refreshSeedpipeConnectionState(connectionState);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(760),
                    getResources().getDisplayMetrics().widthPixels - dp(40)),
                    Math.min(getResources().getDisplayMetrics().heightPixels - dp(100), dp(650)));
        }
    }

    private void showSeedpipeSettings() {
        if (!requirePlusFeature("seedpipe_streaming")) return;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(14), dp(20), dp(10));
        panel.setBackgroundColor(BG);

        CheckBox prefer = new CheckBox(this);
        prefer.setText("Предпочитать Seedpipe вместо TorrServe");
        prefer.setTextColor(Color.WHITE);
        prefer.setButtonTintList(android.content.res.ColorStateList.valueOf(GOLD));
        prefer.setChecked(prefs.getBoolean("seedpipe_preferred", false));
        panel.addView(prefer);

        TextView urlLabel = text("Адрес Seedpipe (локальный или удалённый)", 13, Color.LTGRAY, false);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(12);
        panel.addView(urlLabel, labelParams);
        EditText url = new EditText(this);
        url.setSingleLine(true);
        url.setHint("http://127.0.0.1:7373");
        url.setText(prefs.getString("seedpipe_url", "http://127.0.0.1:7373"));
        url.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        styleSettingsEdit(url);
        panel.addView(url, new LinearLayout.LayoutParams(-1, dp(48)));

        TextView connectionState = text(
                prefs.getString("seedpipe_token", "").isEmpty()
                        ? "Seedpipe: не подключался" : "Seedpipe: проверяем подключение…",
                13, 0xFFFFC857, true);
        LinearLayout.LayoutParams stateParams = new LinearLayout.LayoutParams(-1, -2);
        stateParams.topMargin = dp(8);
        panel.addView(connectionState, stateParams);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Seedpipe")
                .setView(panel)
                .setNegativeButton("Отмена", null)
                .setNeutralButton("Подключить", null)
                .setPositiveButton("Сохранить", null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String address = url.getText().toString().trim().replaceAll("/+$", "");
                if (!(address.startsWith("http://") || address.startsWith("https://"))) {
                    showMessage("Укажите полный адрес Seedpipe, начиная с http:// или https://");
                    return;
                }
                prefs.edit().putString("seedpipe_url", address)
                        .putBoolean("seedpipe_preferred", prefer.isChecked()).apply();
                dialog.dismiss();
                showMessage("Настройки Seedpipe сохранены");
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                String address = url.getText().toString().trim().replaceAll("/+$", "");
                if (!(address.startsWith("http://") || address.startsWith("https://"))) {
                    showMessage("Укажите полный адрес Seedpipe, начиная с http:// или https://");
                    return;
                }
                prefs.edit().putString("seedpipe_url", address)
                        .putBoolean("seedpipe_preferred", prefer.isChecked()).apply();
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
                connectionState.setText("Подключаемся к Seedpipe…");
                executeSafely(io, () -> {
                    try {
                        try {
                            org.json.JSONObject status = SeedpipeClient.status(this);
                            String version = status.optString("version", "соединение установлено");
                            runOnUiThread(() -> {
                                connectionState.setText("Seedpipe подключён · " + version);
                                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                                showMessage("Seedpipe уже доступен");
                            });
                            return;
                        } catch (Exception statusError) {
                            String message = safe(statusError.getMessage());
                            if (!message.contains("HTTP 401")
                                    && !message.contains("authentication-required")
                                    && !message.contains("HTTP 403")) {
                                throw statusError;
                            }
                        }

                        org.json.JSONObject request = SeedpipeClient.askForAccess(this);
                        String accessSecret = request.optString("secret", "");
                        String code = request.optString("code", "");
                        if (accessSecret.isEmpty() || code.isEmpty()) {
                            throw new java.io.IOException("Seedpipe вернул неполные данные запроса доступа.");
                        }
                        runOnUiThread(() -> openSeedpipeApproval(code));

                        String grantedToken = "";
                        for (int attempt = 0; attempt < 150; attempt++) {
                            org.json.JSONObject claim = SeedpipeClient.claimAccess(this, accessSecret);
                            String state = claim.optString("status", "");
                            if ("allowed".equals(state)) {
                                grantedToken = claim.optString("token", "");
                                break;
                            }
                            if ("denied".equals(state)) {
                                throw new java.io.IOException("Запрос доступа отклонён в Seedpipe.");
                            }
                            Thread.sleep(2000L);
                        }
                        if (grantedToken.isEmpty()) {
                            throw new java.io.IOException("Истекло ожидание подтверждения доступа в Seedpipe.");
                        }

                        prefs.edit().putString("seedpipe_token", grantedToken).apply();
                        org.json.JSONObject status = SeedpipeClient.status(this);
                        String version = status.optString("version", "соединение установлено");
                        runOnUiThread(() -> {
                            connectionState.setText("Seedpipe подключён · " + version);
                            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                            showMessage("Доступ к Seedpipe получен");
                        });
                    } catch (Exception e) {
                        String error = safe(e.getMessage());
                        runOnUiThread(() -> {
                            connectionState.setText("Не подключён: " + error);
                            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                            showMessage("Не удалось подключить Seedpipe: " + error);
                        });
                    }
                });
            });
        });
        dialog.show();
        refreshSeedpipeConnectionState(connectionState);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            dialog.getWindow().setLayout(Math.min(dp(520),
                    getResources().getDisplayMetrics().widthPixels - dp(40)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void refreshSeedpipeConnectionState(TextView stateView) {
        if (getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString("seedpipe_token", "").trim().isEmpty()) {
            stateView.setText("Seedpipe: не подключался");
            stateView.setTextColor(0xFFFFC857);
            return;
        }
        stateView.setText("Seedpipe: проверяем подключение…");
        stateView.setTextColor(0xFFFFC857);
        executeSafely(io, () -> {
            try {
                org.json.JSONObject status = SeedpipeClient.status(this);
                String version = status.optString("version", "");
                runOnUiThread(() -> {
                    stateView.setText("Seedpipe подключён"
                            + (version.isEmpty() ? "" : " · " + version));
                    stateView.setTextColor(0xFF4CAF50);
                });
            } catch (Exception error) {
                String detail = safe(error.getMessage());
                runOnUiThread(() -> {
                    stateView.setText("Seedpipe: ошибка подключения"
                            + (detail.isEmpty() ? "" : " · " + detail));
                    stateView.setTextColor(0xFFF44336);
                });
            }
        });
    }

    private void openSeedpipeApproval(String code) {
        try {
            android.content.Intent connect = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("seedpipe://connect"));
            connect.setPackage("io.seedpipe.tv");
            startActivity(connect);
        } catch (Exception unavailable) {
            new AlertDialog.Builder(this)
                    .setTitle("Разрешение доступа Seedpipe")
                    .setMessage("Код подтверждения: " + code
                            + "\\n\\nОткройте Seedpipe и разрешите запрос «Кинозал ТВ».")
                    .setPositiveButton("Понятно", null)
                    .show();
        }
    }

    private String resolveSeedpipeMetadataUrl(String value, String baseUrl) {
        if (value == null || value.trim().isEmpty()) return "";
        String candidate = value.trim();
        try {
            java.net.URL resolved = candidate.startsWith("http://") || candidate.startsWith("https://")
                    ? new java.net.URL(candidate)
                    : new java.net.URL(new java.net.URL(baseUrl), candidate);
            String protocol = resolved.getProtocol();
            return ("http".equalsIgnoreCase(protocol) || "https".equalsIgnoreCase(protocol))
                    && resolved.getHost() != null ? resolved.toString() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private void playWithSeedpipe(String magnet, TorrentDetails data) {
        showMessage("Seedpipe: передаём постер и получаем список серий…");
        final String posterUrl = resolveSeedpipeMetadataUrl(data.poster, data.sourcePage);
        final String descriptionUrl = resolveSeedpipeMetadataUrl(data.sourcePage, data.sourcePage);
        executeSafely(seedpipeIo, () -> {
            try {
                org.json.JSONObject added = SeedpipeClient.addTorrent(this, magnet,
                        data.title, posterUrl, descriptionUrl);
                String hash = added.optString("info_hash", "");
                if (hash.isEmpty()) {
                    throw new java.io.IOException("Seedpipe не вернул info_hash добавленной раздачи.");
                }

                SeedpipeClient.updateTorrent(this, hash, data.title, posterUrl, descriptionUrl);
                org.json.JSONArray files = SeedpipeClient.files(this, hash);
                if (files.length() == 0) {
                    throw new java.io.IOException("Seedpipe не обнаружил файлы в раздаче.");
                }

                java.util.ArrayList<org.json.JSONObject> media = new java.util.ArrayList<>();
                java.util.ArrayList<String> labels = new java.util.ArrayList<>();
                for (int i = 0; i < files.length(); i++) {
                    org.json.JSONObject file = files.optJSONObject(i);
                    if (file == null) continue;
                    org.json.JSONArray path = file.optJSONArray("path");
                    StringBuilder name = new StringBuilder();
                    if (path != null) {
                        for (int j = 0; j < path.length(); j++) {
                            if (name.length() > 0) name.append("/");
                            name.append(path.optString(j));
                        }
                    }
                    String fileName = name.length() == 0
                            ? "Файл " + file.optInt("index", i) : name.toString();
                    long bytes = file.optLong("bytes", 0L);
                    String size = bytes > 0
                            ? String.format(java.util.Locale.getDefault(), " · %.2f ГБ",
                                    bytes / 1073741824.0) : "";
                    media.add(file);
                    labels.add(fileName + size);
                }
                if (media.isEmpty()) {
                    throw new java.io.IOException("Seedpipe вернул пустой список файлов.");
                }

                runOnUiThread(() -> {
                    final AlertDialog[] activeDialog = new AlertDialog[1];
                    android.widget.ListView episodeRows = createEpisodeListView(labels, (parent, view, which, id) -> {
                        if (which < 0 || which >= media.size()) return;
                        int fileIndex = media.get(which).optInt("index", -1);
                        if (fileIndex < 0) {
                            showMessage("Seedpipe вернул некорректный индекс файла.");
                            return;
                        }
                        if (activeDialog[0] != null) activeDialog[0].dismiss();
                        startSeedpipePreload(magnet, data, hash, fileIndex, labels.get(which));
                    });
                    LinearLayout selection = new LinearLayout(MainActivity.this);
                    selection.setOrientation(LinearLayout.VERTICAL);
                    selection.setPadding(dp(10), dp(8), dp(10), dp(8));
                    Button playAll = new Button(MainActivity.this);
                    // A film is a valid one-file torrent. Keep the same Seedpipe
                    // chooser and playback path; only the action label changes.
                    playAll.setText(media.size() == 1 ? "▶ СМОТРЕТЬ ФИЛЬМ" : "▶ СМОТРЕТЬ ВСЁ");
                    styleEpisodeActionButton(playAll);
                    LinearLayout.LayoutParams allParams = new LinearLayout.LayoutParams(-1, dp(48));
                    allParams.bottomMargin = dp(8);
                    selection.addView(playAll, allParams);
                    // Leave room for the dialog title, action button and system insets.
                    // A 500dp list made the final row sit underneath the dialog's
                    // bottom edge on common Android TV screen sizes.
                    selection.addView(episodeRows, new LinearLayout.LayoutParams(-1, dp(420)));
                    AlertDialog dialog = new AlertDialog.Builder(MainActivity.this)
                            .setTitle(media.size() == 1 ? "Файл фильма · Seedpipe"
                                    : "Выберите серию или файл · Seedpipe")
                            .setView(selection)
                            .create();
                    playAll.setOnClickListener(v -> {
                        if (media.isEmpty()) return;
                        int firstFile = media.get(0).optInt("index", -1);
                        if (firstFile < 0) {
                            showMessage("Seedpipe вернул некорректный индекс первого файла.");
                            return;
                        }
                        dialog.dismiss();
                        startSeedpipePreload(magnet, data, hash, firstFile, "Смотреть все серии");
                    });
                    activeDialog[0] = dialog;
                    dialog.show();
                    if (dialog.getWindow() != null) {
                        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
                        dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(920)),
                                Math.min(getResources().getDisplayMetrics().heightPixels - dp(120), dp(680)));
                    }
                    episodeRows.post(() -> { episodeRows.requestFocus(); episodeRows.setSelection(0); });
                });
            } catch (Exception e) {
                String error = safe(e.getMessage());
                runOnUiThread(() -> showMessage("Не удалось подготовить раздачу в Seedpipe: " + error));
            }
        });
    }


    private void styleEpisodeActionButton(Button button) {
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTextSize(fontSize(14));
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinHeight(dp(46));
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        button.setBackground(shape(PANEL, GOLD));
        button.setFocusable(true);
        button.setFocusableInTouchMode(false);
        button.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? 0xFF35464E : PANEL, focused ? Color.WHITE : GOLD)));
    }

    /** TV-friendly episode list: subtle separators and alternating row surfaces. */
    private android.widget.ListView createEpisodeListView(List<String> labels,
            android.widget.AdapterView.OnItemClickListener listener) {
        android.widget.ListView rows = new android.widget.ListView(this);
        rows.setChoiceMode(android.widget.ListView.CHOICE_MODE_SINGLE);
        rows.setItemsCanFocus(false);
        rows.setFocusable(true);
        rows.setDivider(new android.graphics.drawable.ColorDrawable(0xFF596168));
        rows.setDividerHeight(dp(1));
        android.graphics.drawable.StateListDrawable selector =
                new android.graphics.drawable.StateListDrawable();
        android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
        focused.setColor(0xFF35464E);
        focused.setCornerRadius(dp(5));
        focused.setStroke(dp(3), GOLD);
        selector.addState(new int[]{android.R.attr.state_focused}, focused);
        android.graphics.drawable.GradientDrawable activated = new android.graphics.drawable.GradientDrawable();
        activated.setColor(0xFF303D43);
        activated.setCornerRadius(dp(5));
        activated.setStroke(dp(2), GOLD);
        selector.addState(new int[]{android.R.attr.state_activated}, activated);
        selector.addState(new int[]{android.R.attr.state_pressed}, focused);
        selector.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0xFF393D41));
        rows.setSelector(selector);
        rows.setDrawSelectorOnTop(false);
        rows.setVerticalScrollBarEnabled(true);
        rows.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, convertView, parent);
                row.setTextColor(Color.WHITE);
                row.setTextSize(fontSize(16));
                row.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(18), dp(13), dp(18), dp(13));
                row.setMinHeight(dp(58));
                row.setBackground(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
                row.setFocusable(false);
                return row;
            }
        };
        rows.setAdapter(adapter);
        rows.setOnItemClickListener(listener);
        rows.setSelection(0);
        return rows;
    }

    private void startSeedpipePreload(String magnet, TorrentDetails data,
                                      String hash, int fileIndex, String fileName) {
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final PlaybackPreloadDialog[] window = new PlaybackPreloadDialog[1];
        window[0] = new PlaybackPreloadDialog(this,
                data.title == null ? "Seedpipe" : data.title,
                fileName, resolveSeedpipeMetadataUrl(data.poster, data.sourcePage),
                "Seedpipe · подготовка потока", () -> cancelled.set(true));
        window[0].show();
        executeSafely(seedpipeIo, () -> {
            long sessionId = -1L;
            try {
                org.json.JSONObject state = SeedpipeClient.startPrebuffer(
                        this, hash, fileIndex);
                sessionId = state.optLong("session_id", -1L);
                if (sessionId < 0) throw new java.io.IOException(
                        "Seedpipe не вернул идентификатор сеанса предзагрузки.");
                boolean ready = false;
                long deadline = System.currentTimeMillis() + 300000L;
                while (!cancelled.get() && System.currentTimeMillis() < deadline) {
                    state = SeedpipeClient.prebufferStatus(this, hash, fileIndex, sessionId);
                    org.json.JSONObject torrentState = SeedpipeClient.torrent(this, hash);
                    int percent = state.optInt("percent", 0);
                    long rate = state.optLong("download_bytes_per_sec",
                            torrentState.optLong("download_bytes_per_sec", 0L));
                    long eta = state.optLong("eta_ms", -1L);
                    int peers = torrentState.optInt("peers", 0);
                    int seeds = torrentState.optInt("connected_seeders", 0);
                    long readyBytes = state.optLong("ready_bytes", 0L);
                    long targetBytes = state.optLong("target_bytes", 0L);
                    String speed = formatTransferRate(rate);
                    String etaText = eta >= 0 ? " · Осталось " + formatDuration(eta) : "";
                    String stats = "Пиры " + peers + " · Сиды " + seeds
                            + " · Скорость " + speed + etaText
                            + "\nБуфер " + formatBytes(readyBytes) + " / "
                            + formatBytes(targetBytes);
                    window[0].update("ПРЕДЗАГРУЗКА · " + state.optString("health", "ожидание"),
                            stats, percent);
                    if (state.optBoolean("ready", false)) {
                        ready = true;
                        break;
                    }
                    Thread.sleep(1000L);
                }
                if (cancelled.get()) {
                    if (sessionId >= 0) SeedpipeClient.stopPrebuffer(this, hash, fileIndex, sessionId);
                    return;
                }
                if (!ready) throw new java.io.IOException(
                        "Seedpipe не завершил предзагрузку за 5 минут.");
                window[0].update("ПРЕДЗАГРУЗКА ЗАВЕРШЕНА", "Буфер подготовлен. Запуск…", 100);
                String playbackUrl = SeedpipeClient.playFile(this, magnet, fileIndex);
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(Uri.parse(playbackUrl), "video/*");
                intent.putExtra("title", data.title == null ? "" : data.title);
                intent.putExtra("poster", data.poster == null ? "" : data.poster);
                window[0].dismiss();
                runOnUiThread(() -> {
                    try { startActivity(intent); }
                    catch (Exception e) {
                        showMessage("Не найден видеоплеер для воспроизведения Seedpipe. Установите VLC или другой HTTP-плеер.");
                    }
                });
            } catch (Exception e) {
                String error = safe(e.getMessage());
                window[0].dismiss();
                runOnUiThread(() -> showMessage("Ошибка предзагрузки Seedpipe: " + error));
            }
        });
    }

    private String formatTransferRate(long bytesPerSecond) {
        if (bytesPerSecond >= 1048576L) return String.format(java.util.Locale.getDefault(),
                "%.1f МБ/с", bytesPerSecond / 1048576.0);
        return String.format(java.util.Locale.getDefault(), "%.1f КБ/с",
                bytesPerSecond / 1024.0);
    }

    private String formatBytes(long bytes) {
        if (bytes >= 1073741824L) return String.format(java.util.Locale.getDefault(),
                "%.2f ГБ", bytes / 1073741824.0);
        if (bytes >= 1048576L) return String.format(java.util.Locale.getDefault(),
                "%.1f МБ", bytes / 1048576.0);
        return bytes + " Б";
    }

    private String formatDuration(long millis) {
        long seconds = Math.max(0L, millis / 1000L);
        return String.format(java.util.Locale.getDefault(), "%d:%02d", seconds / 60L, seconds % 60L);
    }

    private void addMagnetToExternalTorrServer(String baseUrl, String magnet, TorrentDetails data) {
        executeSafely(externalServicesIo, () -> {
            try {
                org.json.JSONObject addRequest = new org.json.JSONObject();
                addRequest.put("action", "add");
                addRequest.put("link", magnet);
                addRequest.put("title", data.title == null ? "" : data.title);
                addRequest.put("poster", data.poster == null ? "" : data.poster);
                addRequest.put("category", "");
                addRequest.put("data", "");
                addRequest.put("save_to_db", true);

                org.json.JSONObject torrent = postTorrServerJson(baseUrl, addRequest);
                String hash = torrent.optString("hash", "");
                if (hash.isEmpty()) {
                    throw new java.io.IOException("Удалённый TorrServer не вернул hash добавленной раздачи.");
                }

                org.json.JSONArray files = torrent.optJSONArray("file_stats");
                for (int attempt = 0; (files == null || files.length() == 0) && attempt < 60; attempt++) {
                    Thread.sleep(1000);
                    org.json.JSONObject getRequest = new org.json.JSONObject();
                    getRequest.put("action", "get");
                    getRequest.put("hash", hash);
                    torrent = postTorrServerJson(baseUrl, getRequest);
                    files = torrent.optJSONArray("file_stats");
                }
                if (files == null || files.length() == 0) {
                    throw new java.io.IOException("Удалённый TorrServer не подготовил список файлов за 60 секунд.");
                }

                String torrentName = torrent.optString("name", "");
                if (torrentName.trim().isEmpty()) {
                    torrentName = data.title == null || data.title.trim().isEmpty()
                            ? hash : data.title;
                }
                Uri playlistUri = Uri.parse(baseUrl + "/playlist/" + Uri.encode(torrentName) + ".m3u")
                        .buildUpon().appendQueryParameter("hash", hash).build();

                java.util.ArrayList<org.json.JSONObject> videoFiles = new java.util.ArrayList<>();
                java.util.ArrayList<String> fileLabels = new java.util.ArrayList<>();
                for (int i = 0; i < files.length(); i++) {
                    org.json.JSONObject file = files.optJSONObject(i);
                    if (file == null) continue;
                    String filePath = file.optString("path", file.optString("name", ""));
                    String lower = filePath.toLowerCase(java.util.Locale.ROOT);
                    int dot = lower.lastIndexOf(".");
                    String extension = dot >= 0 ? lower.substring(dot + 1) : "";
                    if (!java.util.Arrays.asList("mkv", "mp4", "avi", "mov", "wmv", "ts", "m4v", "mpg", "mpeg", "webm", "flv").contains(extension)) continue;
                    videoFiles.add(file);
                    String label = filePath.replace('\\', '/');
                    int slash = label.lastIndexOf('/');
                    if (slash >= 0) label = label.substring(slash + 1);
                    fileLabels.add(label.isEmpty() ? "Серия " + (videoFiles.size()) : label);
                }

                final Uri allUri = playlistUri;
                final String contentTitle = data.title == null ? "" : data.title;
                final String poster = data.poster == null ? "" : data.poster;
                runOnUiThread(() -> {
                    if (videoFiles.size() <= 1) {
                        launchRemoteTorrServerPlayback(allUri, contentTitle, poster);
                        return;
                    }
                    Uri continueUri = Uri.parse(baseUrl + "/playlist")
                            .buildUpon()
                            .appendQueryParameter("hash", hash)
                            .appendQueryParameter("fromlast", "true")
                            .build();
                    LinearLayout selection = new LinearLayout(MainActivity.this);
                    selection.setOrientation(LinearLayout.VERTICAL);
                    selection.setPadding(dp(8), dp(4), dp(8), dp(4));
                    LinearLayout actions = new LinearLayout(MainActivity.this);
                    actions.setOrientation(LinearLayout.HORIZONTAL);
                    actions.setGravity(Gravity.CENTER_VERTICAL);
                    Button playAll = new Button(MainActivity.this);
                    playAll.setText("▶ Играть всё");
                    Button continuePlay = new Button(MainActivity.this);
                    continuePlay.setText("▶ Продолжить");
                    actions.addView(playAll, new LinearLayout.LayoutParams(0, -2, 1f));
                    actions.addView(continuePlay, new LinearLayout.LayoutParams(0, -2, 1f));
                    selection.addView(actions, new LinearLayout.LayoutParams(-1, -2));
                    android.widget.ListView episodeRows = createEpisodeListView(fileLabels,
                            (parent, view, which, id) -> {
                                if (which < 0 || which >= videoFiles.size()) return;
                                org.json.JSONObject selected = videoFiles.get(which);
                                int fileId = selected.optInt("id", 0);
                                if (fileId <= 0) {
                                    showMessage("TorrServer не вернул корректный ID выбранного файла.");
                                    return;
                                }
                                Uri playUri = Uri.parse(baseUrl + "/play/" + hash + "/" + fileId);
                                startRemoteTorrServerPreload(baseUrl, hash, fileId, playUri,
                                        contentTitle, fileLabels.get(which), poster);
                            });
                    selection.addView(episodeRows, new LinearLayout.LayoutParams(-1, dp(480)));
                    AlertDialog dialog = new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Выберите серию")
                            .setView(selection)
                            .create();
                    playAll.setOnClickListener(v -> {
                        dialog.dismiss();
                        startRemoteTorrServerPreload(baseUrl, hash,
                                videoFiles.get(0).optInt("id", 0), allUri,
                                contentTitle, contentTitle, poster);
                    });
                    continuePlay.setOnClickListener(v -> {
                        dialog.dismiss();
                        startRemoteTorrServerPreload(baseUrl, hash,
                                videoFiles.get(0).optInt("id", 0), continueUri,
                                contentTitle, "Продолжить просмотр", poster);
                    });
                    dialog.show();
                    if (dialog.getWindow() != null) {
                        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
                        dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(920)),
                                Math.min(getResources().getDisplayMetrics().heightPixels - dp(120), dp(680)));
                    }
                    styleEpisodeActionButton(playAll);
                    styleEpisodeActionButton(continuePlay);
                    episodeRows.post(() -> { playAll.requestFocus(); episodeRows.setSelection(0); });
                });
            } catch (Exception e) {
                String error = safe(e.getMessage());
                runOnUiThread(() -> showMessage("Не удалось подготовить удалённый TorrServer: " + error));
            }
        });
    }

    private void startRemoteTorrServerPreload(String baseUrl, String hash, int fileId,
                                                Uri playbackUri, String title,
                                                String fileName, String poster) {
        if (fileId <= 0) {
            showMessage("Удалённый TorrServer не вернул корректный ID файла.");
            return;
        }
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean preloadRequestFinished =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final String[] preloadError = {null};
        final PlaybackPreloadDialog[] window = new PlaybackPreloadDialog[1];
        window[0] = new PlaybackPreloadDialog(this,
                title == null ? "TorrServer" : title,
                fileName == null ? "" : fileName,
                poster, "TorrServer · получение состояния…",
                () -> cancelled.set(true));
        window[0].show();

        // TorrServer's own preload endpoint starts the real cache fill. It is
        // intentionally separate from the stat polling request.
        executeSafely(externalServicesIo, () -> {
            try {
                String preloadUrl = baseUrl + "/stream?link=" + Uri.encode(hash)
                        + "&index=" + fileId + "&preload";
                HttpURLConnection connection = (HttpURLConnection) new URL(preloadUrl).openConnection();
                try {
                    connection.setConnectTimeout(15000);
                    connection.setReadTimeout(300000);
                    connection.setRequestMethod("GET");
                    connection.setRequestProperty("Accept", "*/*");
                    int code = connection.getResponseCode();
                    if (code < 200 || code >= 300) {
                        throw new java.io.IOException("TorrServer preload HTTP " + code);
                    }
                    try (java.io.InputStream in = connection.getInputStream()) {
                        byte[] buffer = new byte[8192];
                        while (!cancelled.get() && in.read(buffer) != -1) { }
                    }
                } finally {
                    connection.disconnect();
                }
            } catch (Exception e) {
                preloadError[0] = safe(e.getMessage());
            } finally {
                preloadRequestFinished.set(true);
            }
        });

        executeSafely(externalServicesIo, () -> {
            try {
                boolean ready = false;
                long deadline = System.currentTimeMillis() + 300000L;
                while (!cancelled.get() && System.currentTimeMillis() < deadline) {
                    String statUrl = baseUrl + "/stream?link=" + Uri.encode(hash) + "&stat";
                    HttpURLConnection connection = (HttpURLConnection) new URL(statUrl).openConnection();
                    org.json.JSONObject stat;
                    try {
                        connection.setConnectTimeout(10000);
                        connection.setReadTimeout(15000);
                        connection.setRequestMethod("GET");
                        connection.setRequestProperty("Accept", "application/json");
                        int code = connection.getResponseCode();
                        if (code < 200 || code >= 300) {
                            throw new java.io.IOException("TorrServer stat HTTP " + code);
                        }
                        StringBuilder body = new StringBuilder();
                        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                                new java.io.InputStreamReader(connection.getInputStream(),
                                        StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = reader.readLine()) != null) body.append(line);
                        }
                        stat = new org.json.JSONObject(body.toString());
                    } finally {
                        connection.disconnect();
                    }
                    org.json.JSONObject state = stat.optJSONObject("torrent");
                    if (state == null) state = stat;
                    long loaded = state.optLong("preloaded_bytes", 0L);
                    long target = state.optLong("preload_size", 0L);
                    int percent = target > 0L
                            ? (int) Math.min(100L, loaded * 100L / target) : -1;
                    long speed = (long) state.optDouble("download_speed", 0d);
                    int peers = state.optInt("active_peers", 0);
                    int totalPeers = state.optInt("total_peers", peers);
                    int seeds = state.optInt("connected_seeders", 0);
                    String stats = "Пиры " + peers + "/" + totalPeers + " · Сиды " + seeds
                            + " · Скорость " + formatTransferRate(speed)
                            + "\nБуфер " + formatBytes(loaded) + " / "
                            + (target > 0 ? formatBytes(target) : "определяется");
                    String stateText = state.optString("stat_string", "ПРЕДЗАГРУЗКА");
                    window[0].update(stateText, stats, percent);
                    int torrentStat = state.optInt("stat", -1);
                    if (target > 0L && loaded >= target
                            && (torrentStat != 2 || preloadRequestFinished.get())) {
                        ready = true;
                        break;
                    }
                    if (preloadRequestFinished.get() && preloadError[0] != null) {
                        throw new java.io.IOException(preloadError[0]);
                    }
                    Thread.sleep(1000L);
                }
                if (cancelled.get()) return;
                if (!ready) throw new java.io.IOException(
                        "TorrServer не сообщил о завершении предзагрузки за 5 минут.");
                window[0].update("ПРЕДЗАГРУЗКА ЗАВЕРШЕНА",
                        "Буфер подготовлен. Запуск выбранного файла…", 100);
                Thread.sleep(350L);
                window[0].dismiss();
                runOnUiThread(() -> launchRemoteTorrServerPlayback(
                        playbackUri, fileName == null ? title : fileName, poster));
            } catch (Exception e) {
                String error = safe(e.getMessage());
                window[0].dismiss();
                runOnUiThread(() -> showMessage("Ошибка предзагрузки TorrServer: " + error));
            }
        });
    }

    private void launchRemoteTorrServerPlayback(Uri uri, String title, String poster) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "video/*");
        intent.putExtra("title", title == null ? "" : title);
        intent.putExtra("poster", poster == null ? "" : poster);
        try {
            startActivity(intent);
        } catch (Exception e) {
            showMessage("Не найден совместимый видеоплеер для удалённого TorrServer.");
        }
    }

    private org.json.JSONObject postTorrServerJson(String baseUrl, org.json.JSONObject request) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(baseUrl + "/torrents").openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(45000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            try (java.io.OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }

            int code = connection.getResponseCode();
            java.io.InputStream input = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            StringBuilder body = new StringBuilder();
            if (input != null) {
                try (java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(input, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) body.append(line);
                }
            }
            if (code < 200 || code >= 300) {
                String detail = body.toString();
                throw new java.io.IOException("TorrServer HTTP " + code
                        + (detail.isEmpty() ? "" : ": " + detail.substring(0, Math.min(180, detail.length()))));
            }
            return new org.json.JSONObject(body.toString());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void startMagnetWebViewFetch(TorrentDetails data, WebView web, int retry) {
        final boolean[] completed = {false};
        final Runnable fallback = () -> {
            if (completed[0]) return;
            completed[0] = true;
            downloadTorrentNativeForPlayback(data);
        };
        final Runnable timeout = fallback;
        browserHandler.postDelayed(timeout, 20000);

        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void onMagnetTorrentResult(int statusCode, String base64, String error) {
                runOnUiThread(() -> {
                    if (completed[0]) return;
                    if (statusCode >= 200 && statusCode < 300
                            && base64 != null && !base64.isEmpty()) {
                        try {
                            byte[] bytes = android.util.Base64.decode(
                                    base64, android.util.Base64.DEFAULT);
                            if (bytes.length >= 20 && bytes[0] == 'd') {
                                completed[0] = true;
                                browserHandler.removeCallbacks(timeout);
                                deliverMagnetFromTorrentBytes(data, bytes);
                                return;
                            }
                        } catch (Exception ignored) { }
                    }
                    browserHandler.removeCallbacks(timeout);
                    if (retry == 0) {
                        // Retry once after a transient first-request/session race.
                        startMagnetWebViewFetch(data, web, 1);
                    } else {
                        fallback.run();
                    }
                });
            }
        }, "KinozalMagnetBridge");

        String url = org.json.JSONObject.quote(data.torrentLink);
        String script = "(function(){try{fetch(" + url
                + ",{credentials:'include',redirect:'follow',cache:'no-store'})"
                + ".then(function(r){if(!r.ok){window.KinozalMagnetBridge.onMagnetTorrentResult(r.status,'','HTTP '+r.status);return;}"
                + "return r.blob().then(function(blob){var reader=new FileReader();"
                + "reader.onloadend=function(){var value=String(reader.result||'');"
                + "window.KinozalMagnetBridge.onMagnetTorrentResult(r.status,value.substring(value.indexOf(',')+1),'');};"
                + "reader.onerror=function(){window.KinozalMagnetBridge.onMagnetTorrentResult(0,'','FileReader error');};"
                + "reader.readAsDataURL(blob);});})"
                + ".catch(function(e){window.KinozalMagnetBridge.onMagnetTorrentResult(0,'',String(e));});"
                + "}catch(e){window.KinozalMagnetBridge.onMagnetTorrentResult(0,'',String(e));}})()";
        web.evaluateJavascript(script, null);
    }

    private void downloadTorrentFile(TorrentDetails data) {
        if (data.torrentLink == null || data.torrentLink.isEmpty()) {
            showMessage("Не удалось найти download.php на странице раздачи.");
            return;
        }
        if (data.torrentLink.startsWith("magnet:")) {
            showMessage("На странице доступна magnet-ссылка, а не торрент-файл.");
            return;
        }

        // Fast path: use the authenticated native HTTP client directly.
        // This avoids reloading the details page and converting the torrent
        // through WebView -> Blob -> Base64 on every download.
        WebView web = activityBrowserSession.getWebView();
        executeSafely(io, () -> {
            try {
                String browserCookies = browserSessions.cookies().getCookie(data.torrentLink);
                if (browserCookies != null && !browserCookies.isEmpty()) {
                    client.importBrowserCookies(browserCookies);
                }
                byte[] bytes = client.fetchBytes(data.torrentLink,
                        "application/x-bittorrent,application/octet-stream,*/*",
                        data.sourcePage == null || data.sourcePage.isEmpty()
                                ? client.getMirror() + "/" : data.sourcePage);
                if (bytes == null || bytes.length < 20 || bytes[0] != 'd') {
                    throw new java.io.IOException("Сайт вернул не .torrent-файл");
                }
                runOnUiThread(() -> deliverTorrentBytes(data, bytes));
            } catch (Exception nativeError) {
                Log.w("KinozalDownload", "Native torrent fetch failed; trying browser session",
                        nativeError);
                runOnUiThread(() -> downloadTorrentViaBrowser(data, web));
            }
        });
    }

    private void downloadTorrentViaBrowser(TorrentDetails data, WebView web) {
        if (web == null) {
            showMessage("Не удалось скачать торрент: проверьте соединение и авторизацию.");
            return;
        }
        // Restore the original authenticated WebView flow: reload the torrent
        // details page in the shared browser session first, then request the
        // download.php link from that same session. Native HTTP is used only
        // when the browser flow fails or times out.
        String detailsPage = data.sourcePage;
        if (detailsPage == null || detailsPage.trim().isEmpty()) {
            detailsPage = data.torrentLink;
        }
        fetchBrowserPage(detailsPage, null, html -> {
            if (html == null || html.isEmpty()) {
                downloadTorrentNative(data);
                return;
            }
            startTorrentWebViewFetch(data, web, 0);
        });
    }

    private void startTorrentWebViewFetch(TorrentDetails data, WebView web, int retry) {
        final boolean[] completed = {false};
        final Runnable fallback = () -> {
            if (completed[0]) return;
            completed[0] = true;
            downloadTorrentNative(data);
        };
        final Runnable timeout = () -> fallback.run();
        browserHandler.postDelayed(timeout, 20000);

        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void onTorrentDownloadResult(int statusCode, String base64, String error) {
                runOnUiThread(() -> {
                    if (completed[0]) return;
                    if (statusCode >= 200 && statusCode < 300 && base64 != null && !base64.isEmpty()) {
                        try {
                            byte[] bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT);
                            if (bytes.length >= 20 && bytes[0] == 'd') {
                                completed[0] = true;
                                browserHandler.removeCallbacks(timeout);
                                deliverTorrentBytes(data, bytes);
                                return;
                            }
                        } catch (Exception ignored) { }
                    }
                    browserHandler.removeCallbacks(timeout);
                    if (retry == 0) {
                        // One fresh request handles transient first-load/session races.
                        startTorrentWebViewFetch(data, web, 1);
                    } else {
                        fallback.run();
                    }
                });
            }
        }, "KinozalDownloadBridge");

        String url = org.json.JSONObject.quote(data.torrentLink);
        String script = "(function(){try{"
                + "fetch(" + url + ",{credentials:'include',redirect:'follow',cache:'no-store'})"
                + ".then(function(r){if(!r.ok){window.KinozalDownloadBridge.onTorrentDownloadResult(r.status,'','HTTP '+r.status);return;}"
                + "return r.blob().then(function(blob){var reader=new FileReader();"
                + "reader.onloadend=function(){var value=String(reader.result||'');"
                + "window.KinozalDownloadBridge.onTorrentDownloadResult(r.status,value.substring(value.indexOf(',')+1),'');};"
                + "reader.onerror=function(){window.KinozalDownloadBridge.onTorrentDownloadResult(0,'','FileReader error');};"
                + "reader.readAsDataURL(blob);});})"
                + ".catch(function(e){window.KinozalDownloadBridge.onTorrentDownloadResult(0,'',String(e));});"
                + "}catch(e){window.KinozalDownloadBridge.onTorrentDownloadResult(0,'',String(e));}})()";
        web.evaluateJavascript(script, null);
    }

    private void downloadTorrentNativeForPlayback(TorrentDetails data) {
        executeSafely(io, () -> {
            try {
                String browserCookies = browserSessions.cookies().getCookie(client.getMirror());
                if (browserCookies != null && !browserCookies.isEmpty()) {
                    client.importBrowserCookies(browserCookies);
                }
                byte[] bytes = client.fetchBytes(data.torrentLink,
                        "application/x-bittorrent,application/octet-stream,*/*",
                        data.sourcePage == null || data.sourcePage.isEmpty()
                                ? client.getMirror() + "/" : data.sourcePage);
                deliverMagnetFromTorrentBytes(data, bytes);
            } catch (Exception e) {
                runOnUiThread(() -> showMessage("Не удалось получить magnet: " + safe(e.getMessage())));
            }
        });
    }

    private void deliverMagnetFromTorrentBytes(TorrentDetails data, byte[] bytes) throws Exception {
        String magnet = TorrentMagnetBuilder.build(bytes, data.title);
        android.content.SharedPreferences playbackPrefs =
                getSharedPreferences(PREFS, MODE_PRIVATE);
        if (playbackPrefs.getBoolean("seedpipe_preferred", false)
                && PlusAccess.hasFeature(this, "seedpipe_streaming")) {
            playWithSeedpipe(magnet, data);
            return;
        }
        // Keep playback available when a saved Seedpipe preference outlives Plus.
        if (playbackPrefs.getBoolean("seedpipe_preferred", false)) {
            playbackPrefs.edit().putBoolean("seedpipe_preferred", false).apply();
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(magnet));
        intent.setPackage("ru.yourok.torrserve");
        intent.putExtra("poster", data.poster == null ? "" : data.poster);
        intent.putExtra("title", data.title == null ? "" : data.title);
        runOnUiThread(() -> {
            try {
                startActivity(intent);
            } catch (Exception e) {
                showMessage("Не удалось открыть magnet в TorrServe: " + safe(e.getMessage()));
            }
        });
    }

    private void downloadTorrentNative(TorrentDetails data) {
        executeSafely(io, () -> {
            try {
                // Read cookies for the exact download host. A mirror may differ
                // from the host used by the release link.
                String browserCookies = browserSessions.cookies().getCookie(data.torrentLink);
                if (browserCookies != null && !browserCookies.isEmpty()) {
                    client.importBrowserCookies(browserCookies);
                }
                byte[] bytes = client.fetchBytes(data.torrentLink,
                        "application/x-bittorrent,application/octet-stream,*/*",
                        data.sourcePage == null || data.sourcePage.isEmpty()
                                ? client.getMirror() + "/" : data.sourcePage);
                if (!isValidTorrentPayload(bytes)) {
                    String prefix = bytes == null ? "null" : android.util.Base64.encodeToString(
                            java.util.Arrays.copyOf(bytes, Math.min(bytes.length, 24)),
                            android.util.Base64.NO_WRAP);
                    throw new java.io.IOException("Ответ сервера не является .torrent (bytes="
                            + (bytes == null ? 0 : bytes.length) + ", prefixBase64=" + prefix + ")");
                }
                deliverTorrentBytes(data, bytes);
            } catch (Exception e) {
                Log.e("KinozalDownload", "Rejected non-torrent response", e);
                runOnUiThread(() -> showMessage("Не удалось получить торрент: "
                        + safe(e.getMessage())));
            }
        });
    }

    private boolean isValidTorrentPayload(byte[] bytes) {
        return bytes != null && bytes.length >= 20 && bytes[0] == 'd'
                && bytes[bytes.length - 1] == 'e';
    }

    private static final String TORRENT_HANDLER_PACKAGE_KEY = "torrent_handler_package";
    private static final String TORRENT_HANDLER_ACTION_KEY = "torrent_handler_action";
    private static final String TORRENT_HANDLER_REMEMBER_KEY = "torrent_handler_remember";

    private Uri prepareTorrentForExternalApp(TorrentDetails data, byte[] bytes) throws Exception {
        if (bytes == null || bytes.length < 20 || bytes[0] != 'd') {
            throw new java.io.IOException("Сайт вернул не .torrent-файл. Возможно, сессия истекла или зеркало отклонило запрос.");
        }
        String safeTitle = data.title == null ? "kinozal-torrent" : data.title.trim();
        safeTitle = safeTitle.replaceAll("[/\\\\:*?\\\"<>|]", "_")
                .replaceAll("\\s+", " ").trim();
        if (safeTitle.isEmpty()) safeTitle = "kinozal-torrent";
        java.io.File file = new java.io.File(getCacheDir(), "kinozal-transfer.torrent");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file, false)) {
            out.write(bytes);
            out.flush();
        }
        return Uri.parse("content://ru.gm.ktv.torrentprovider/torrent");
    }

    private List<TorrentHandlerOption> findTorrentHandlers(Uri uri) {
        android.content.pm.PackageManager pm = getPackageManager();
        List<TorrentHandlerOption> found = new ArrayList<>();
        Map<String, TorrentHandlerOption> unique = new java.util.LinkedHashMap<>();
        String[] types = {"application/x-bittorrent", "application/octet-stream", "*/*"};
        for (String type : types) {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, type);
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            for (android.content.pm.ResolveInfo info : pm.queryIntentActivities(view, 0)) {
                String key = info.activityInfo.packageName;
                if (!unique.containsKey(key)) unique.put(key, new TorrentHandlerOption(info, Intent.ACTION_VIEW));
            }
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(type);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            for (android.content.pm.ResolveInfo info : pm.queryIntentActivities(send, 0)) {
                String key = info.activityInfo.packageName;
                if (!unique.containsKey(key)) unique.put(key, new TorrentHandlerOption(info, Intent.ACTION_SEND));
            }
        }
        found.addAll(unique.values());
        java.util.Collections.sort(found, (a, b) -> {
            String an = String.valueOf(a.resolveInfo.loadLabel(pm));
            String bn = String.valueOf(b.resolveInfo.loadLabel(pm));
            return an.compareToIgnoreCase(bn);
        });
        return found;
    }

    private void launchTorrentHandler(TorrentHandlerOption option, Uri uri) {
        try {
            Intent intent = new Intent(option.action);
            intent.setClassName(option.resolveInfo.activityInfo.packageName,
                    option.resolveInfo.activityInfo.name);
            if (Intent.ACTION_VIEW.equals(option.action)) {
                intent.setDataAndType(uri, "application/x-bittorrent");
            } else {
                intent.setType("application/x-bittorrent");
                intent.putExtra(Intent.EXTRA_STREAM, uri);
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .remove(TORRENT_HANDLER_PACKAGE_KEY).remove(TORRENT_HANDLER_ACTION_KEY)
                    .putBoolean(TORRENT_HANDLER_REMEMBER_KEY, false).apply();
            showMessage("Не удалось открыть торрент этим приложением. Выберите другое.");            showTorrentHandlerChooser(uri);
        }
    }

    private void showTorrentHandlerChooser(Uri uri) {
        List<TorrentHandlerOption> handlers = findTorrentHandlers(uri);
        if (handlers.isEmpty()) {
            showMessage("Не найдено приложений для открытия .torrent. Установите торрент-клиент или файловый менеджер.");
            return;
        }
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String remembered = prefs.getString(TORRENT_HANDLER_PACKAGE_KEY, "");
        if (prefs.getBoolean(TORRENT_HANDLER_REMEMBER_KEY, false) && !remembered.isEmpty()) {
            for (TorrentHandlerOption option : handlers) {
                if (remembered.equals(option.resolveInfo.activityInfo.packageName)) {
                    launchTorrentHandler(option, uri);
                    return;
                }
            }
            prefs.edit().remove(TORRENT_HANDLER_PACKAGE_KEY)
                    .remove(TORRENT_HANDLER_ACTION_KEY)
                    .putBoolean(TORRENT_HANDLER_REMEMBER_KEY, false).apply();
        }

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(10), dp(20), dp(8));
        CheckBox remember = new CheckBox(this);
        remember.setText("Запомнить мой выбор");
        remember.setTextColor(Color.WHITE);
        remember.setTextSize(fontSize(15));
        panel.addView(remember);
        android.widget.ListView listView = new android.widget.ListView(this);
        ArrayList<String> labels = new ArrayList<>();
        for (TorrentHandlerOption option : handlers) {
            labels.add(String.valueOf(option.resolveInfo.loadLabel(getPackageManager())));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, convertView, parent);
                row.setTextColor(Color.WHITE);
                row.setTextSize(fontSize(17));
                row.setPadding(dp(12), dp(12), dp(12), dp(12));
                row.setCompoundDrawablePadding(dp(14));
                android.graphics.drawable.Drawable icon = handlers.get(position).resolveInfo.loadIcon(getPackageManager());
                if (icon != null) {
                    icon.setBounds(0, 0, dp(36), dp(36));
                    row.setCompoundDrawables(icon, null, null, null);
                }
                return row;
            }
        };
        listView.setAdapter(adapter);
        panel.addView(listView, new LinearLayout.LayoutParams(-1, dp(300)));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Открыть торрент с помощью")
                .setView(panel)
                .setNegativeButton("Отмена", null)
                .create();
        listView.setOnItemClickListener((parent, view, position, id) -> {
            TorrentHandlerOption selected = handlers.get(position);
            if (remember.isChecked()) {
                prefs.edit().putString(TORRENT_HANDLER_PACKAGE_KEY,
                        selected.resolveInfo.activityInfo.packageName)
                        .putString(TORRENT_HANDLER_ACTION_KEY, selected.action)
                        .putBoolean(TORRENT_HANDLER_REMEMBER_KEY, true).apply();
            } else {
                prefs.edit().remove(TORRENT_HANDLER_PACKAGE_KEY)
                        .remove(TORRENT_HANDLER_ACTION_KEY)
                        .putBoolean(TORRENT_HANDLER_REMEMBER_KEY, false).apply();
            }
            dialog.dismiss();
            launchTorrentHandler(selected, uri);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(PANEL));
            dialog.getWindow().setLayout((int)(getResources().getDisplayMetrics().widthPixels * 0.72f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void resetTorrentHandlerChoice() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .remove(TORRENT_HANDLER_PACKAGE_KEY).remove(TORRENT_HANDLER_ACTION_KEY)
                .putBoolean(TORRENT_HANDLER_REMEMBER_KEY, false).apply();
        showMessage("Выбор приложения для торрентов сброшен");
    }

    private void deliverTorrentBytes(TorrentDetails data, byte[] bytes) {
        // This method is also reached from the native HTTP fallback running on
        // the IO executor. Dialogs and Toasts must always be created on the UI
        // thread; otherwise Android throws "Can't toast on a thread that has
        // not called Looper.prepare()" and the torrent appears not to open.
        runOnUiThread(() -> {
            try {
                Uri uri = prepareTorrentForExternalApp(data, bytes);
                showTorrentHandlerChooser(uri);
            } catch (Exception e) {
                showMessage("Не удалось подготовить торрент: " + safe(e.getMessage()));
            }
        });
    }


    private void writeTorrentToUri(Uri uri) {
        byte[] bytes = pendingTorrentSaveBytes;
        pendingTorrentSaveBytes = null;
        if (bytes == null || bytes.length < 20 || bytes[0] != 'd') {
            showMessage("Данные торрент-файла потеряны. Повторите скачивание.");
            return;
        }
        try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new java.io.IOException("Не удалось открыть выбранное место");
            out.write(bytes);
            out.flush();
            showMessage("Торрент-файл сохранён");
        } catch (Exception e) {
            showMessage("Не удалось сохранить торрент: " + safe(e.getMessage()));
        }
    }

    private void addEmpty(String message) {
        list.removeAllViews(); TextView empty = text(message, 17, Color.LTGRAY, false);
        empty.setPadding(dp(22), dp(24), dp(22), dp(24)); list.addView(empty);
    }

    private String safe(String s) { return s == null ? "Ошибка сети" : s; }

    @Override public void onBackPressed() { finish(); }
    /**
     * Flush the WebView cookie store before persisting its current first-party
     * cookie header. This snapshot is restored before the next catalogue load,
     * including after Android kills the app process.
     */
    private void persistBrowserSessionSnapshot(String reason) {
        if (client == null) return;
        // Page-finished fires for redirects and sub-navigation too. Debounce routine
        // snapshots; onPause always queues a final snapshot.
        if ("page_finished".equals(reason)) {
            long now = android.os.SystemClock.elapsedRealtime();
            long previous = lastPageCookieSnapshotAt.get();
            if (now - previous < 5000L || !lastPageCookieSnapshotAt.compareAndSet(previous, now)) return;
        }
        final KinozalHttpClient sessionClient = client;
        final String snapshotReason = reason;
        try {
            sessionPersistenceIo.execute(() -> {
                try {
                    CookieManager manager = browserSessions.cookies();
                    // flush() may wait for WebView's cookie store; this worker is
                    // deliberately independent from the main/UI and catalogue I/O threads.
                    manager.flush();
                    String cookies = manager.getCookie(sessionClient.getMirror());
                    if (cookies == null || cookies.trim().isEmpty()) return;
                    sessionClient.saveBrowserCookies(cookies);
                    sessionClient.importBrowserCookies(cookies);
                    AuthDiagnostics.log(MainActivity.this, "COOKIE_SNAPSHOT_PERSISTED",
                            "reason=" + snapshotReason + ", cookieCount=" + cookies.split(";").length);
                } catch (Exception e) {
                    AuthDiagnostics.log(MainActivity.this, "COOKIE_SNAPSHOT_FAILED",
                            "reason=" + snapshotReason + ", error=" + e.getClass().getSimpleName());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private static final String AUTH_PAUSE_ELAPSED_KEY = "auth_last_pause_elapsed_realtime";
    @Override protected void onPause() {
        RuntimeDiagnostics.lifecycle("onPause");
        persistBrowserSessionSnapshot("app_pause");
        long pausedAt = android.os.SystemClock.elapsedRealtime();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putLong(AUTH_PAUSE_ELAPSED_KEY, pausedAt).commit();
        AuthDiagnostics.log(this, "APP_PAUSE", "elapsedRealtimeMs=" + pausedAt
                + ", webViewAvailable=" + (activityBrowserSession.getWebView() != null)
                + ", restoreInProgress=" + autoSessionRestoreInProgress);
        super.onPause();
    }
    @Override protected void onResume() {
        super.onResume();
        RuntimeDiagnostics.lifecycle("onResume");
        android.content.SharedPreferences authPrefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        long pausedAt = authPrefs.getLong(AUTH_PAUSE_ELAPSED_KEY, 0L);
        long now = android.os.SystemClock.elapsedRealtime();
        boolean durationKnown = pausedAt > 0L && now >= pausedAt;
        long awayMs = durationKnown ? now - pausedAt : -1L;
        authPrefs.edit().remove(AUTH_PAUSE_ELAPSED_KEY).apply();
        CookieManager cookieManager = browserSessions.cookies();
        String cookieSnapshot = cookieManager.getCookie(client == null ? "" : client.getMirror());
        AuthDiagnostics.log(this, "APP_RESUME", "backgroundDurationKnown=" + durationKnown
                + ", backgroundDurationMs=" + (durationKnown ? awayMs : "unknown")
                + ", webViewAvailable=" + (activityBrowserSession.getWebView() != null)
                + ", cookiesPresent=" + (cookieSnapshot != null && !cookieSnapshot.trim().isEmpty())
                + ", cookieCount=" + (cookieSnapshot == null || cookieSnapshot.trim().isEmpty()
                    ? 0 : cookieSnapshot.split(";").length)
                + ", restoreInProgress=" + autoSessionRestoreInProgress);
        if (!BuildConfig.DEBUG && !NativeSignatureGuard.isOfficial(this)) {
            finish();
            android.os.Process.killProcess(android.os.Process.myPid());
            return;
        }
        // Validate the server-side session after a meaningful absence. Cookie
        // presence alone is not proof that Kinozal still accepts the session.
        if (durationKnown && awayMs >= 5L * 60L * 1000L) {
            browserHandler.postDelayed(this::validateSessionAfterResume, 1200L);
        }
    }

    private void validateSessionAfterResume() {
        if (isFinishing() || isDestroyed() || !startupCatalogReady || activityBrowserSession.getWebView() == null) {
            AuthDiagnostics.log(this, "SESSION_VALIDATION_SKIPPED",
                    "reason=browser_not_ready");
            return;
        }
        if (sessionValidationInProgress || autoSessionRestoreInProgress
                || pendingBrowserCallback != null || browserFeedLoading) {
            AuthDiagnostics.log(this, "SESSION_VALIDATION_SKIPPED",
                    "reason=browser_busy; retry=" + sessionValidationRetryCount);
            if (sessionValidationRetryCount < 5) {
                sessionValidationRetryCount++;
                browserHandler.postDelayed(this::validateSessionAfterResume, 3000L);
            }
            return;
        }
        sessionValidationRetryCount = 0;
        sessionValidationInProgress = true;
        AuthDiagnostics.log(this, "SESSION_VALIDATION_START", "path=my.php");
        fetchBrowserPage("my.php", null, html -> {
            sessionValidationInProgress = false;
            if (html != null && containsAuthenticatedLogoutLink(html)) {
                AuthDiagnostics.log(this, "SESSION_VALID",
                        "profile_logout_link_present=true");
                lastKinozalConnectionStatus = "установлено";
                updateSidebarConnectionInfo();
                updateSidebarLoginStatus(true);
            } else {
                // Capture the error produced by this my.php request before any
                // subsequent WebView request can replace the shared diagnostic.
                String validationError = lastBrowserError;
                boolean explicitLogin = html == null && validationError != null
                        && validationError.contains("перенаправил на авторизацию");
                if (explicitLogin) updateSidebarLoginStatus(false);
                AuthDiagnostics.log(this, explicitLogin ? "SESSION_EXPIRED" : "SESSION_VALIDATION_UNKNOWN",
                        "reason=" + (explicitLogin ? "login_redirect"
                                : html != null && !html.isEmpty() ? "logout_marker_missing"
                                : validationError == null ? "unknown"
                                : validationError.replaceAll("[\\r\\n]+", " ")));
                // A missing marker alone is not enough to log out: mirrors,
                // markup changes, network errors and Cloudflare can be ambiguous.
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        scheduleCloudSync();
        if (feedCacheReceiver == null) {
            feedCacheReceiver = new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context context, android.content.Intent intent) {
                    if ("com.goblinmini.kinozalclient.FEED_REFRESH_STATE".equals(intent.getAction())) {
                        handleFeedRefreshState(intent);
                        return;
                    }
                    String group = intent.getStringExtra("feed_group");
                    String path = intent.getStringExtra("feed_path");
                    String refreshError = intent.getStringExtra("refresh_error");
                    if (refreshError != null) {
                        if (swipeRefreshInProgress && group != null && group.equals(activeFeedScreen))
                            finishSwipeRefreshIndicator("Ошибка обновления");
                        if (("home".equals(group) && "home".equals(activeFeedScreen))
                                || ("collections".equals(group) && "collections".equals(activeFeedScreen))) {
                            status.setText("Обновление не удалось: " + refreshError);
                        }
                        return;
                    }
                    if (group == null || path == null) return;
                    executeSafely(io, () -> {
                        List<HomeSection> snapshot = "home".equals(group)
                                ? readHomeModel() : readCollectionsModel();
                        if (snapshot == null) return;
                        HomeSection changed = null;
                        for (HomeSection section : snapshot) if (path.equals(section.path)) { changed = section; break; }
                        final HomeSection updated = changed;
                        if (updated == null) return;
                        runOnUiThread(() -> {
                            if ("home".equals(group)) {
                                homeSectionsMemory = new ArrayList<>(snapshot);
                                java.io.File tvModel = new java.io.File(getFilesDir(), "kinozal_tv_channels_v1.json");
                                TvHomeChannels.sync(MainActivity.this, tvModel);
                            } else collectionsSectionsMemory = new ArrayList<>(snapshot);
                            if (!isFinishing()) {
                                LinearLayout targetList = "home".equals(group) ? homeList : collectionsList;
                                if (targetList != null) {
                                    LinearLayout previousList = list;
                                    list = targetList;
                                    renderHomeSection(updated);
                                    list = previousList;
                                }
                                if (("home".equals(group) && "home".equals(activeFeedScreen))
                                        || ("collections".equals(group) && "collections".equals(activeFeedScreen))) {
                                    status.setText("Обновлена лента: " + updated.title);
                                }
                            }
                        });
                    });
                }
            };
        }
        android.content.IntentFilter filter = new android.content.IntentFilter(
                "com.goblinmini.kinozalclient.FEED_CACHE_UPDATED");
        filter.addAction("com.goblinmini.kinozalclient.FEED_REFRESH_STATE");
        registerReceiver(feedCacheReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED);
    }

    @Override protected void onStop() {
        if (feedCacheReceiver != null) {
            try { unregisterReceiver(feedCacheReceiver); } catch (Exception ignored) { }
        }
        super.onStop();
    }

    /** Release the Activity-scoped browser component without clearing shared cookies. */
    private void releaseSessionWebView() {
        if (activityBrowserSession != null) activityBrowserSession.release();
    }

    @Override protected void onDestroy() {
        RuntimeDiagnostics.lifecycle("onDestroy");
        // The dialog may still contain the shared WebView. Disable its dismissal
        // callback before closing it because the Activity is already being torn down.
        AlertDialog browserDialog = cloudflareDialog;
        cloudflareDialog = null;
        if (browserDialog != null) {
            try {
                browserDialog.setOnDismissListener(null);
                browserDialog.dismiss();
            } catch (Exception ignored) { }
        }
        releaseSessionWebView();
        browserRequestWatchdog.shutdown();
        catalogueForegroundIo.shutdownNow();
        catalogueBackgroundIo.shutdownNow();
        io.shutdownNow();
        seedpipeIo.shutdownNow();
        imageIo.shutdownNow();
        homeRefreshIo.shutdownNow();
        sessionPersistenceIo.shutdown();
        super.onDestroy();
    }
}