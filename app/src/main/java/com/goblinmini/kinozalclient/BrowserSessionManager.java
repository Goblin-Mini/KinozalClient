package com.goblinmini.kinozalclient;

import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * Process-scoped owner of the shared Kinozal browser configuration and cookie store.
 *
 * The Activity still owns navigation callbacks and the visible/hidden WebView
 * lifecycle in this migration step. Keeping configuration and cookie access here
 * gives future screens one stable session boundary without changing request order,
 * Cloudflare handling, or the existing WebView client callbacks.
 */
public final class BrowserSessionManager {
    private final CookieManager cookieManager;

    BrowserSessionManager() {
        cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
    }

    /**
     * Applies the common settings used by the authenticated Kinozal WebView.
     * Returns the Chrome-compatible User-Agent shared with native HTTP requests.
     */
    public String configureSessionWebView(WebView web, KinozalHttpClient client) {
        if (web == null) throw new IllegalArgumentException("WebView must not be null");
        if (client == null) throw new IllegalArgumentException("HTTP client must not be null");

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadsImagesAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        // Remove Android WebView-specific tokens while preserving the installed
        // Chromium version. This changes the HTTP User-Agent, not the TLS fingerprint.
        String userAgent = settings.getUserAgentString()
                .replace("; wv", "")
                .replace("Version/4.0 ", "");
        settings.setUserAgentString(userAgent);
        client.setUserAgent(userAgent);
        cookieManager.setAcceptThirdPartyCookies(web, true);
        return userAgent;
    }

    /** Returns the process-wide cookie manager used by every Kinozal screen. */
    public CookieManager cookies() {
        return cookieManager;
    }

    public String getCookies(String url) {
        return url == null || url.trim().isEmpty() ? null : cookieManager.getCookie(url);
    }

    public void flushCookies() {
        cookieManager.flush();
    }
}
