package com.goblinmini.kinozalclient;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.Locale;

/**
 * Silent hourly authenticated request to the "All torrents" page.
 * It intentionally does not broadcast progress, alter the visible screen,
 * or display notifications.
 */
public final class KinozalSessionKeepAliveWorker extends Worker {
    private static final String TAG = "KinozalKeepAlive";

    public KinozalSessionKeepAliveWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull @Override public Result doWork() {
        Context context = getApplicationContext();
        String mirror = context.getSharedPreferences("kinozal_settings", Context.MODE_PRIVATE)
                .getString("mirror", KinozalHttpClient.DEFAULT_MIRROR);
        KinozalHttpClient client = new KinozalHttpClient(context, mirror);
        Socks5ProxyBridge bridge = Socks5ProxyBridge.getInstance(context);
        try {
            Socks5ProxyBridge.Settings proxySettings = bridge.getSettings();
            Integer proxyPort = null;
            if (proxySettings.enabled) {
                bridge.ensureStarted();
                proxyPort = bridge.getLocalPort();
            }

            String url = client.getMirror() + "/browse.php";
            BrowserFeedFetcher.Result response = BrowserFeedFetcher.fetch(
                    context, url, client.getUserAgent(), proxyPort, 75000L);
            String html = response.html == null ? "" : response.html;
            String finalUrl = response.finalUrl == null ? "" : response.finalUrl.toLowerCase(Locale.ROOT);
            String page = org.jsoup.Jsoup.parse(html).text().toLowerCase(Locale.ROOT);

            boolean loginPage = finalUrl.contains("login.php") || finalUrl.contains("takelogin.php")
                    || page.contains("введите логин") || page.contains("забыли пароль");
            if (loginPage) {
                Log.w(TAG, "Silent keep-alive: Kinozal requires login; no UI notification shown.");
                return Result.success();
            }

            if (html.contains("details.php?id=")) {
                if (response.cookies != null && !response.cookies.trim().isEmpty()) {
                    client.saveBrowserCookies(response.cookies);
                    client.importBrowserCookies(response.cookies);
                }
                Log.i(TAG, "Silent keep-alive succeeded; authenticated catalogue page received.");
                return Result.success();
            }

            throw new java.io.IOException("Kinozal returned no catalogue links (possible challenge or session issue)");
        } catch (Exception e) {
            Log.w(TAG, "Silent keep-alive failed; will try again on the next scheduled run: "
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            return Result.retry();
        }
    }
}
