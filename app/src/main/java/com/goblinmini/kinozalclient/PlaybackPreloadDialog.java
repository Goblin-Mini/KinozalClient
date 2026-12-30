package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/** Native playback prebuffer window driven only by the selected server's live API state. */
final class PlaybackPreloadDialog {
    private final Activity activity;
    private final Dialog dialog;
    private final ImageView posterView;
    private final TextView titleView;
    private final TextView fileView;
    private final TextView stateView;
    private final TextView statsView;
    private final ProgressBar progressView;
    private final Runnable cancelAction;
    private final Handler main = new Handler(Looper.getMainLooper());

    PlaybackPreloadDialog(Activity activity, String title, String fileName,
                          String posterUrl, String engine, Runnable cancelAction) {
        this.activity = activity;
        this.cancelAction = cancelAction;
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(12));
        root.setBackground(background(0xF9080808, 0xFF343434, 1));

        titleView = text(title, 18, Color.WHITE, true);
        root.addView(titleView, matchWrap());

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams infoParams = matchWrap();
        infoParams.topMargin = dp(10);
        root.addView(info, infoParams);

        posterView = new ImageView(activity);
        posterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterView.setBackground(background(0xFF242424, 0xFF555555, 1));
        info.addView(posterView, new LinearLayout.LayoutParams(dp(72), dp(96)));

        LinearLayout details = new LinearLayout(activity);
        details.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams detailsParams = new LinearLayout.LayoutParams(0, -2, 1f);
        detailsParams.leftMargin = dp(12);
        info.addView(details, detailsParams);

        stateView = text("ПРЕДЗАГРУЗКА · подключение…", 15, 0xFFE5E5E5, true);
        details.addView(stateView, matchWrap());
        fileView = text(fileName, 15, Color.WHITE, true);
        LinearLayout.LayoutParams fileParams = matchWrap();
        fileParams.topMargin = dp(8);
        details.addView(fileView, fileParams);
        statsView = text(engine, 14, 0xFFE0E0E0, true);
        LinearLayout.LayoutParams statsParams = matchWrap();
        statsParams.topMargin = dp(8);
        details.addView(statsView, statsParams);

        progressView = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleHorizontal);
        progressView.setMax(100);
        progressView.setProgress(0);
        LinearLayout.LayoutParams progressParams = matchWrap();
        progressParams.topMargin = dp(12);
        root.addView(progressView, progressParams);

        dialog.setContentView(root);
        // BACK cancels the active prebuffer operation.
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                dialog.cancel();
                return true;
            }
            return keyCode == android.view.KeyEvent.KEYCODE_BACK;
        });
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.72f;
            w.setAttributes(lp);
        }
        dialog.setOnDismissListener(d -> {
            if (this.cancelAction != null) this.cancelAction.run();
        });
        if (posterUrl != null && !posterUrl.trim().isEmpty()) loadPoster(posterUrl);
    }

    void show() {
        if (!activity.isFinishing() && !dialog.isShowing()) dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            int width = Math.min(activity.getResources().getDisplayMetrics().widthPixels - dp(32),
                    dp(920));
            w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
        }
    }

    void update(String state, String stats, int percent) {
        main.post(() -> {
            if (!dialog.isShowing()) return;
            stateView.setText(state);
            statsView.setText(stats);
            progressView.setIndeterminate(percent < 0);
            if (percent >= 0) progressView.setProgress(Math.max(0, Math.min(100, percent)));
        });
    }

    void dismiss() {
        main.post(() -> {
            if (dialog.isShowing()) {
                dialog.setOnDismissListener(null);
                dialog.dismiss();
            }
        });
    }

    private void loadPoster(String address) {
        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(address).openConnection();
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(7000);
                connection.setInstanceFollowRedirects(true);
                try (InputStream in = connection.getInputStream()) {
                    Bitmap bitmap = BitmapFactory.decodeStream(in);
                    if (bitmap != null) main.post(() -> posterView.setImageBitmap(bitmap));
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        }, "preload-poster").start();
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView v = new TextView(activity);
        v.setText(value == null ? "" : value);
        v.setTextColor(color);
        v.setTextSize(size);
        v.setTypeface(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL);
        v.setMaxLines(3);
        return v;
    }

    private GradientDrawable background(int color, int stroke, int width) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(3));
        d.setStroke(dp(width), stroke);
        return d;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
