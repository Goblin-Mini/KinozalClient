package com.goblinmini.kinozalclient;

import android.content.Context;

import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.concurrent.TimeUnit;

/** Independent, staggered refresh chains for Home and Collections. */
public final class HomeFeedScheduler {
    static final String KEY_GROUP = "feed_group";
    static final String KEY_INDEX = "feed_index";
    static final String KEY_PATH = "feed_path";
    static final String KEY_TITLE = "feed_title";
    static final String KEY_BULK = "feed_bulk";
    static final String KEY_TOTAL = "feed_total";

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
        "Новинки кино", "Топ раздач месяца", "Топ русские сериалы",
        "Топ иностранные сериалы", "Топ фильмы", "Топ мульты", "Топ музыка", "Топ игр"
    };
    private static final String[] COLLECTION_PATHS = {
        "top.php?j=Netflix",
        "top.php?j=HBO",
        "top.php?j=Marvel",
        "top_collections.php?j=Disney",
        "top.php?j=Pixar",
        "top_collections.php?j=%D0%9F%D1%81%D0%B8%D1%85%D0%BE%D1%82%D1%80%D0%B8%D0%BB%D0%BB%D0%B5%D1%80",
        "top_collections.php?j=%D0%9D%D0%BE%D0%B2%D0%BE%D0%B3%D0%BE%D0%B4%D0%BD%D1%8B%D0%B5%20%D0%B8%20%D1%80%D0%BE%D0%B6%D0%B4%D0%B5%D1%81%D1%82%D0%B2%D0%B5%D0%BD%D1%81%D0%BA%D0%B8%D0%B5",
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

    private HomeFeedScheduler() { }

    /** Runs a silent authenticated browse.php request once per hour. */
    public static void ensureSessionKeepAliveScheduled(Context context) {
        androidx.work.Constraints constraints = new androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build();
        androidx.work.PeriodicWorkRequest request =
                new androidx.work.PeriodicWorkRequest.Builder(
                        KinozalSessionKeepAliveWorker.class, 1L, TimeUnit.HOURS)
                        .setConstraints(constraints)
                        .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL,
                                15L, TimeUnit.MINUTES)
                        .addTag("kinozal-session-keepalive")
                        .build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "kinozal-session-keepalive",
                androidx.work.ExistingPeriodicWorkPolicy.KEEP,
                request);
    }

    public static void scheduleInitial(Context context, String group) {
        String[] paths = "home".equals(group) ? HOME_PATHS : COLLECTION_PATHS;
        String[] titles = "home".equals(group) ? HOME_TITLES : COLLECTION_TITLES;
        String mirror = context.getSharedPreferences("kinozal_settings", Context.MODE_PRIVATE)
                .getString("mirror", KinozalHttpClient.DEFAULT_MIRROR);
        String marker = ("collections".equals(group) ? "v3|" : "v2|") + mirror;
        String key = "scheduled_" + group;
        android.content.SharedPreferences prefs = context.getSharedPreferences("kinozal_feed_schedule", Context.MODE_PRIVATE);
        if (marker.equals(prefs.getString(key, ""))) {
            FeedDiagnostics.log(context, group, "SCHEDULE_SKIP", "marker=" + marker
                    + " already recorded; scheduleInitial did not enqueue a fresh chain");
            return;
        }
        // Collections are stable: schedule their first silent refresh only three days
        // after the initial cache is created (or this one-time scheduler migration).
        long baseMinutes = "home".equals(group) ? 120L : TimeUnit.DAYS.toMinutes(3L);
        FeedDiagnostics.log(context, group, "SCHEDULE_INITIAL", "feeds=" + paths.length
                + ", firstDelayMinutes=" + baseMinutes + ", marker=" + marker);
        for (int i = 0; i < paths.length; i++) {
            enqueue(context, group, i, paths[i], titles[i], baseMinutes + i * 5L,
                    ExistingWorkPolicy.REPLACE, false, paths.length);
        }
        prefs.edit().putString(key, marker).apply();
    }

    /**
     * Cached screens are shown immediately. Collections only ensure their
     * persistent three-day refresh chain exists; opening the screen never fetches
     * collection pages. Home retains its independent cache refresh policy.
     */
    public static void refreshCachedIfStale(Context context, String group) {
        if ("collections".equals(group)) {
            // Merely opening the screen must never trigger a collection download.
            scheduleInitial(context, group);
            FeedDiagnostics.log(context, group, "CACHE_REFRESH_SKIP",
                    "collections use a three-day background schedule; cache remains visible");
            return;
        }
        String[] paths = "home".equals(group) ? HOME_PATHS : COLLECTION_PATHS;
        String[] titles = "home".equals(group) ? HOME_TITLES : COLLECTION_TITLES;
        String mirror = context.getSharedPreferences("kinozal_settings", Context.MODE_PRIVATE)
                .getString("mirror", KinozalHttpClient.DEFAULT_MIRROR);
        android.content.SharedPreferences prefs = context.getSharedPreferences(
                "kinozal_feed_schedule", Context.MODE_PRIVATE);
        String key = "cache_refresh_at_" + group;
        long last = prefs.getLong(key, 0L);
        long now = System.currentTimeMillis();
        long cooldownMs = TimeUnit.MINUTES.toMillis(30L);
        if (last > 0L && now - last < cooldownMs) {
            FeedDiagnostics.log(context, group, "CACHE_REFRESH_SKIP",
                    "reason=cooldown, ageMs=" + (now - last) + ", mirror=" + mirror);
            return;
        }
        FeedDiagnostics.log(context, group, "CACHE_REFRESH_ENQUEUE",
                "feeds=" + paths.length + ", firstDelayMinutes=0, staggerMinutes=5, mirror=" + mirror);
        for (int i = 0; i < paths.length; i++) {
            enqueue(context, group, i, paths[i], titles[i], i * 5L,
                    ExistingWorkPolicy.REPLACE, true, paths.length);
        }
        prefs.edit().putLong(key, now).apply();
    }

    /**
     * Refresh only feeds missing from the durable model. This path is used for
     * first-run/partial caches and never touches MainActivity's WebView queue.
     */
    public static void refreshMissingNow(Context context, String group) {
        String[] paths = "home".equals(group) ? HOME_PATHS : COLLECTION_PATHS;
        String[] titles = "home".equals(group) ? HOME_TITLES : COLLECTION_TITLES;
        String fileName = "home".equals(group)
                ? "kinozal_home_model_v2.json" : "kinozal_collections_model_v1.json";
        int version = "home".equals(group) ? 2 : 3;
        String mirror = context.getSharedPreferences("kinozal_settings", Context.MODE_PRIVATE)
                .getString("mirror", KinozalHttpClient.DEFAULT_MIRROR);
        java.util.Set<String> cached = new java.util.HashSet<>();
        java.io.File model = new java.io.File(context.getFilesDir(), fileName);
        if (model.isFile() && model.length() > 0 && model.length() < 8L * 1024L * 1024L) {
            try {
                org.json.JSONObject root = new org.json.JSONObject(new String(
                        java.nio.file.Files.readAllBytes(model.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8));
                if (root.optInt("version") == version && mirror.equals(root.optString("mirror"))) {
                    org.json.JSONArray feeds = root.optJSONArray("feeds");
                    if (feeds != null) for (int i = 0; i < feeds.length(); i++) {
                        org.json.JSONObject feed = feeds.optJSONObject(i);
                        if (feed == null) continue;
                        org.json.JSONArray items = feed.optJSONArray("items");
                        if (items != null && items.length() > 0) cached.add(feed.optString("path"));
                    }
                }
            } catch (Exception ignored) { }
        }
        int queued = 0;
        for (int i = 0; i < paths.length; i++) {
            if (cached.contains(paths[i])) continue;
            enqueue(context, group, i, paths[i], titles[i], 0L,
                    ExistingWorkPolicy.REPLACE, false, paths.length);
            queued++;
        }
        FeedDiagnostics.log(context, group, "MISSING_FEEDS_ENQUEUED",
                "missing=" + queued + ", cached=" + cached.size()
                + ", transport=WorkManager, activityWebView=unused");
    }

    /** Queue every feed in order, with a five-minute gap between requests. */
    public static void refreshAll(Context context, String group) {
        String[] paths = "home".equals(group) ? HOME_PATHS : COLLECTION_PATHS;
        String[] titles = "home".equals(group) ? HOME_TITLES : COLLECTION_TITLES;
        for (int i = 0; i < paths.length; i++) {
            enqueue(context, group, i, paths[i], titles[i], i * 5L, ExistingWorkPolicy.REPLACE, true, paths.length);
        }
    }

    public static void refreshNow(Context context, String group, int index) {
        String[] paths = "home".equals(group) ? HOME_PATHS : COLLECTION_PATHS;
        String[] titles = "home".equals(group) ? HOME_TITLES : COLLECTION_TITLES;
        if (index < 0 || index >= paths.length) return;
        enqueue(context, group, index, paths[index], titles[index], 0L, ExistingWorkPolicy.REPLACE, false, 1);
    }

    /** Defer silent WebView work while the interactive app is visible. */
    static void deferWhileAppVisible(Context context, String group, int index,
            String path, String title, boolean bulk, int total) {
        enqueue(context, group, index, path, title, 5L,
                ExistingWorkPolicy.APPEND_OR_REPLACE, bulk, total);
        FeedDiagnostics.log(context, group, "WORK_DEFERRED",
                "reason=interactive_app_visible, retryMinutes=5, path=" + path);
    }

    static void scheduleNext(Context context, String group, int index, String path, String title) {
        long minutes = "home".equals(group)
                ? 120L + index * 5L
                : TimeUnit.DAYS.toMinutes(3L) + index * 10L;
        enqueue(context, group, index, path, title, minutes,
                ExistingWorkPolicy.APPEND_OR_REPLACE, false, 1);
    }

    /** Reset this feed's three-day timer after a successful manual refresh. */
    public static void markManuallyRefreshed(Context context, String group, int index) {
        if (!"collections".equals(group) || index < 0 || index >= COLLECTION_PATHS.length) return;
        enqueue(context, group, index, COLLECTION_PATHS[index], COLLECTION_TITLES[index],
                TimeUnit.DAYS.toMinutes(3L) + index * 10L,
                ExistingWorkPolicy.REPLACE, false, 1);
        FeedDiagnostics.log(context, group, "MANUAL_REFRESH_TIMER_RESET",
                "feed=" + (index + 1) + ", nextRefreshDays=3");
    }

    private static void enqueue(Context context, String group, int index, String path,
            String title, long delayMinutes, ExistingWorkPolicy policy, boolean bulk, int total) {
        Data input = new Data.Builder()
                .putString(KEY_GROUP, group)
                .putInt(KEY_INDEX, index)
                .putString(KEY_PATH, path)
                .putString(KEY_TITLE, title)
                .putBoolean(KEY_BULK, bulk)
                .putInt(KEY_TOTAL, total)
                .build();
        FeedDiagnostics.log(context, group, "WORK_ENQUEUE", "feed=" + (index + 1) + "/" + total
                + ", path=" + path + ", delayMinutes=" + delayMinutes + ", bulk=" + bulk);
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(HomeFeedRefreshWorker.class)
                .setInputData(input)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .addTag("kinozal-feed-" + group)
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                "kinozal-feed-" + group + "-" + index, policy, request);
    }
}
