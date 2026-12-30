package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Non-secret diagnostics for Plus entitlement failures. */
final class PlusDiagnostics {
    private static final String PREFS = "kinozal_plus_diagnostics";

    private PlusDiagnostics() { }

    static void record(Context context, String stage, String code) {
        if (context == null) return;
        String safeStage = clean(stage);
        String safeCode = clean(code);
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("stage", safeStage)
                .putString("code", safeCode)
                .putLong("time", System.currentTimeMillis())
                .apply();
        android.util.Log.w("KinozalPlus", safeStage + ":" + safeCode);
    }

    static void recordRefresh(Context context, String result) {
        if (context == null) return;
        String safe = clean(result);
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("refresh_result", safe)
                .putLong("refresh_time", System.currentTimeMillis()).apply();
        android.util.Log.w("KinozalPlus", "refresh:" + safe);
    }

    static String lastFailure(Context context) {
        if (context == null) return "no_context";
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return clean(prefs.getString("stage", "none")) + "_" +
                clean(prefs.getString("code", "none"));
    }

    static String describe(Context context) {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stage = prefs.getString("stage", "нет данных");
        String code = prefs.getString("code", "проверка ещё не запускалась");
        long time = prefs.getLong("time", 0L);
        String formatted = time == 0L ? "—"
                : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                        .format(new Date(time));
        String refresh = prefs.getString("refresh_result", "ещё не выполнялась");
        long refreshTime = prefs.getLong("refresh_time", 0L);
        String refreshFormatted = refreshTime == 0L ? "—"
                : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                        .format(new Date(refreshTime));
        return "Этап: " + stage + "\nПричина: " + code + "\nВремя: " + formatted
                + "\n\nПоследнее обновление grant: " + refresh
                + "\nВремя обновления: " + refreshFormatted;
    }

    private static String clean(String value) {
        if (value == null || value.isEmpty()) return "unknown";
        String safe = value.replaceAll("[^A-Za-z0-9_.-]", "_");
        return safe.substring(0, Math.min(96, safe.length()));
    }
}
