package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;

/** Non-secret diagnostics for Plus entitlement failures. Never stores grant/token data. */
final class PlusDiagnostics {
    private static final String PREFS = "kinozal_plus_diagnostics";
    private PlusDiagnostics() { }

    static void record(Context context, String stage, String code) {
        if (context == null) return;
        String safeStage = clean(stage);
        String safeCode = clean(code);
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("stage", safeStage).putString("code", safeCode)
                .putLong("time", System.currentTimeMillis()).apply();
        android.util.Log.w("KinozalPlus", safeStage + ":" + safeCode);
    }

    static String describe(Context context) {
        SharedPreferences p = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stage = p.getString("stage", "нет данных");
        String code = p.getString("code", "проверка ещё не запускалась");
        long time = p.getLong("time", 0L);
        return "Этап: " + stage + "\nПричина: " + code + "\nВремя: "
                + (time == 0L ? "—" : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.getDefault()).format(new java.util.Date(time)));
    }

    private static String clean(String value) {
        if (value == null || value.isEmpty()) return "unknown";
        return value.replaceAll("[^A-Za-z0-9_.-]", "_").substring(0,
                Math.min(96, value.replaceAll("[^A-Za-z0-9_.-]", "_").length()));
    }
}
