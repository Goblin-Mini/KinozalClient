package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Interactive Cloudflare clearance screen. It is intentionally separate from
 * the login UI and shares WebView's process-wide cookie store with the client.
 */
public final class CloudflareActivity extends Activity {
    public static final String EXTRA_URL = "cloudflare_target_url";
    public static final String EXTRA_USER_AGENT = "cloudflare_user_agent";
    public static final String EXTRA_COOKIE_HEADER = "cloudflare_cookie_header";
    private WebView webView;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16, 19, 23));
        root.setPadding(12, 8, 12, 8);

        TextView hint = new TextView(this);
        hint.setText("Проверка Cloudflare. Выполните её с помощью пульта, затем нажмите «Готово».");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(18);
        hint.setGravity(Gravity.CENTER_VERTICAL);
        hint.setPadding(12, 8, 12, 8);
        root.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        String matchingUserAgent = getIntent().getStringExtra(EXTRA_USER_AGENT);
        if (matchingUserAgent != null && !matchingUserAgent.trim().isEmpty()) {
            settings.setUserAgentString(matchingUserAgent.trim());
        }
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);
        root.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        Button done = new Button(this);
        done.setText("Готово — вернуться в приложение");
        done.setTextSize(18);
        done.setOnClickListener(v -> completeChallenge());
        root.addView(done, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        String url = getIntent().getStringExtra(EXTRA_URL);
        if (url == null || !url.startsWith("https://")) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        // Restore authenticated Kinozal cookies before the first challenge request.
        // setCookie is asynchronous: loading immediately can send a guest request.
        String cookieHeader = getIntent().getStringExtra(EXTRA_COOKIE_HEADER);
        String[] cookiePairs = cookieHeader == null ? new String[0] : cookieHeader.split(";");
        java.util.List<String> validPairs = new java.util.ArrayList<>();
        for (String pair : cookiePairs) {
            String item = pair.trim();
            int equals = item.indexOf('=');
            if (equals > 0 && !item.substring(0, equals).trim().isEmpty()) validPairs.add(item);
        }
        if (validPairs.isEmpty()) {
            webView.loadUrl(url);
        } else {
            final int[] remaining = {validPairs.size()};
            final boolean[] started = {false};
            for (String pair : validPairs) {
                cookies.setCookie(url, pair + "; Path=/; Secure; SameSite=Lax", accepted -> {
                    remaining[0]--;
                    if (remaining[0] == 0 && !started[0]) {
                        started[0] = true;
                        cookies.flush();
                        webView.post(() -> webView.loadUrl(url));
                    }
                });
            }
        }
        done.requestFocus();
    }

    private void completeChallenge() {
        CookieManager.getInstance().flush();
        setResult(RESULT_OK);
        finish();
    }

    @Override protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
