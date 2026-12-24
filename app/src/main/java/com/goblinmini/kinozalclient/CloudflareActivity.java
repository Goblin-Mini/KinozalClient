package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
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

        final int panelColor = Color.rgb(29, 34, 39);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rootBackground = new GradientDrawable();
        rootBackground.setColor(Color.rgb(16, 19, 23));
        rootBackground.setCornerRadius(dp(12));
        root.setBackground(rootBackground);
        root.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView hint = new TextView(this);
        hint.setText("Проверка Cloudflare");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(18);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(8), dp(4), dp(8), dp(8));
        root.addView(hint, new LinearLayout.LayoutParams(-1, dp(38)));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button cursorButton = makeButton("Курсор", panelColor);
        Button refreshButton = makeButton("Обновить", panelColor);
        actions.addView(cursorButton, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        refreshParams.leftMargin = dp(6);
        actions.addView(refreshButton, refreshParams);
        root.addView(actions, new LinearLayout.LayoutParams(-1, dp(48)));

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

        FrameLayout webContainer = new FrameLayout(this);
        TvWebCursorView tvCursor = new TvWebCursorView(webView);
        tvCursor.setVisibility(View.GONE);
        webContainer.addView(webView, new FrameLayout.LayoutParams(-1, -1));
        webContainer.addView(tvCursor, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams webParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        webParams.topMargin = dp(6);
        webParams.bottomMargin = dp(6);
        root.addView(webContainer, webParams);

        Button done = makeButton("Готово", panelColor);
        done.setOnClickListener(v -> completeChallenge());
        root.addView(done, new LinearLayout.LayoutParams(-1, dp(46)));

        cursorButton.setOnClickListener(v -> {
            boolean enabled = tvCursor.getVisibility() != View.VISIBLE;
            tvCursor.setVisibility(enabled ? View.VISIBLE : View.GONE);
            if (enabled) tvCursor.requestFocus();
            else webView.requestFocus();
        });
        refreshButton.setOnClickListener(v -> webView.reload());

        setContentView(root);
        if (getWindow() != null) {
            getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.88f));
            getWindow().setGravity(Gravity.CENTER);
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams windowParams = getWindow().getAttributes();
            windowParams.dimAmount = 0.58f;
            getWindow().setAttributes(windowParams);
        }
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
        cursorButton.requestFocus();
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Button makeButton(String label, int panelColor) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        GradientDrawable background = new GradientDrawable();
        background.setColor(panelColor);
        background.setCornerRadius(dp(7));
        background.setStroke(dp(1), Color.rgb(115, 164, 170));
        button.setBackground(background);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        return button;
    }

    private final class TvWebCursorView extends View {
        private final WebView target;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float cursorX = dp(45);
        private float cursorY = dp(45);
        private final float step = dp(22);

        TvWebCursorView(WebView target) {
            super(CloudflareActivity.this);
            this.target = target;
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (getVisibility() != View.VISIBLE) return;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(Color.BLACK);
            canvas.drawCircle(cursorX, cursorY, dp(13), paint);
            paint.setColor(Color.rgb(0, 255, 210));
            paint.setStrokeWidth(dp(4));
            canvas.drawCircle(cursorX, cursorY, dp(12), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(255, 235, 0));
            Path pointer = new Path();
            pointer.moveTo(cursorX - dp(5), cursorY - dp(9));
            pointer.lineTo(cursorX - dp(5), cursorY + dp(10));
            pointer.lineTo(cursorX, cursorY + dp(5));
            pointer.lineTo(cursorX + dp(5), cursorY + dp(13));
            pointer.lineTo(cursorX + dp(9), cursorY + dp(11));
            pointer.lineTo(cursorX + dp(4), cursorY + dp(3));
            pointer.lineTo(cursorX + dp(11), cursorY + dp(3));
            pointer.close();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(Color.rgb(255, 0, 180));
            canvas.drawPath(pointer, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(255, 235, 0));
            canvas.drawPath(pointer, paint);
        }

        @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
            float maxX = Math.max(dp(12), getWidth() - dp(12));
            float maxY = Math.max(dp(12), getHeight() - dp(12));
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT: cursorX = Math.max(dp(12), cursorX - step); break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: cursorX = Math.min(maxX, cursorX + step); break;
                case KeyEvent.KEYCODE_DPAD_UP: cursorY = Math.max(dp(12), cursorY - step); break;
                case KeyEvent.KEYCODE_DPAD_DOWN: cursorY = Math.min(maxY, cursorY + step); break;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    long now = android.os.SystemClock.uptimeMillis();
                    MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0);
                    MotionEvent up = MotionEvent.obtain(now, now + 90, MotionEvent.ACTION_UP, cursorX, cursorY, 0);
                    target.dispatchTouchEvent(down);
                    target.dispatchTouchEvent(up);
                    down.recycle();
                    up.recycle();
                    postDelayed(this::requestFocus, 120L);
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    setVisibility(View.GONE);
                    focusCursorButton();
                    return true;
                default: return super.onKeyDown(keyCode, event);
            }
            invalidate();
            return true;
        }

        private void focusCursorButton() {
            View root = CloudflareActivity.this.findViewById(android.R.id.content);
            if (root instanceof ViewGroup) {
                ViewGroup content = (ViewGroup) root;
                if (content.getChildCount() > 0 && content.getChildAt(0) instanceof ViewGroup) {
                    ViewGroup panel = (ViewGroup) content.getChildAt(0);
                    if (panel.getChildCount() > 1 && panel.getChildAt(1) instanceof ViewGroup) {
                        ViewGroup row = (ViewGroup) panel.getChildAt(1);
                        if (row.getChildCount() > 0) row.getChildAt(0).requestFocus();
                    }
                }
            }
        }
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
