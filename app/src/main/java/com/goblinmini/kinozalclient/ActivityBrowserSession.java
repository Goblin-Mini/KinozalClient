package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.view.ViewGroup;
import android.webkit.WebView;

/**
 * Activity-scoped owner of the authenticated WebView instance.
 *
 * Cookie storage remains process-scoped in BrowserSessionManager. This class
 * owns only the WebView object and its Activity-bound lifecycle, so it never
 * retains an Activity from the Application singleton.
 */
final class ActivityBrowserSession {
    private final Activity activity;
    private WebView webView;
    private boolean released;

    ActivityBrowserSession(Activity activity) {
        if (activity == null) throw new IllegalArgumentException("Activity must not be null");
        this.activity = activity;
    }

    WebView obtain() {
        if (released) throw new IllegalStateException("Browser session has been released");
        if (webView == null) webView = new WebView(activity);
        return webView;
    }

    WebView getWebView() {
        return webView;
    }

    void release() {
        if (released) return;
        released = true;
        WebView current = webView;
        webView = null;
        if (current == null) return;

        try { current.stopLoading(); } catch (Exception ignored) { }
        try {
            current.setWebChromeClient(null);
            current.setWebViewClient(null);
        } catch (Exception ignored) { }
        try {
            if (current.getParent() instanceof ViewGroup) {
                ((ViewGroup) current.getParent()).removeView(current);
            }
        } catch (Exception ignored) { }
        try {
            current.removeAllViews();
            current.destroy();
        } catch (Exception ignored) { }
    }
}
