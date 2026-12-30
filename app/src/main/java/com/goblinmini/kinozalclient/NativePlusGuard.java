package com.goblinmini.kinozalclient;

import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Runtime-routed native Plus verification; supplements the existing APK signer guards. */
public final class NativePlusGuard {
    private static final boolean LOADED;
    private static final Object LOCK = new Object();
    static {
        boolean loaded;
        try { System.loadLibrary("mrv"); loaded = true; }
        catch (Throwable ignored) { loaded = false; }
        LOADED = loaded;
    }
    private NativePlusGuard() { }

    static boolean verify(Context context, String compactGrant) {
        return DynamicPlusClassLoader.verify(context, compactGrant);
    }

    /** Called only by the freshly materialized runtime class. */
    public static boolean verifyNativeSession(Context context, String compactGrant) {
        if (!LOADED) { PlusDiagnostics.record(context, "native", "library_load_failed"); return false; }
        if (context == null) return false;
        if (compactGrant == null || compactGrant.isEmpty()) { PlusDiagnostics.record(context, "native", "grant_empty"); return false; }
        synchronized (LOCK) {
            try {
                Context app = context.getApplicationContext();
                String digest = hex(MessageDigest.getInstance("SHA-256")
                        .digest(compactGrant.getBytes(StandardCharsets.UTF_8)));
                byte[] handle = beginSession(app, digest);
                if (handle == null || handle.length != 16) {
                    PlusDiagnostics.record(app, "native", "signer_check_failed_code_" + lastFailureCode());
                    return false;
                }
                for (int i = 0; i < 3; i++) {
                    int route = nextRoute(handle);
                    if (route < 0 || route > 2) { PlusDiagnostics.record(app, "native", "invalid_route_" + i); return false; }
                    if (!verifyRoute(app, handle, route)) { PlusDiagnostics.record(app, "native", "route_rejected_" + route); return false; }
                }
                boolean finished = finishSession(app, handle, digest);
                if (!finished) PlusDiagnostics.record(app, "native", "finish_session_rejected");
                return finished;
            } catch (Throwable failure) {
                PlusDiagnostics.record(context, "native", "exception_" + failure.getClass().getSimpleName());
                return false;
            }
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(java.util.Locale.US, "%02x", b & 255));
        return out.toString();
    }
    private static native int lastFailureCode();
    private static native byte[] beginSession(Context context, String grantDigest);
    private static native int nextRoute(byte[] handle);
    private static native boolean verifyRoute(Context context, byte[] handle, int route);
    private static native boolean finishSession(Context context, byte[] handle, String grantDigest);
}
