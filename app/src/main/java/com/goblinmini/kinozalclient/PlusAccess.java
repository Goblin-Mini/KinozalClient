package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Client-side Plus gate. Local preferences contain only the signed grant;
 * entitlement decisions are made from claims that pass RSA verification.
 */
final class PlusAccess {
    private static final String PREFS = "kinozal_settings";
    private static final String KEY_SIGNED_GRANT = "plus_signed_grant";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private PlusAccess() { }

    static boolean hasFeature(Context context, String feature) {
        if (context == null || feature == null || feature.isEmpty()) return false;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String compactGrant = SecureCredentialStore.get(context, KEY_SIGNED_GRANT);
            boolean legacyGrant = compactGrant.isEmpty();
            if (legacyGrant) compactGrant = prefs.getString(KEY_SIGNED_GRANT, "");
            if (compactGrant == null || compactGrant.isEmpty()) {
                boolean activated = CloudSyncManager.isActivated(context);
                PlusDiagnostics.record(context, "grant",
                        activated ? "missing_signed_grant_device_activated"
                                : "missing_signed_grant_device_not_activated");
                return false;
            }

            // Never trust editable booleans or feature arrays from preferences.
            // Every access decision is derived from a freshly verified RS256 grant.
            JSONObject verifiedGrant = PlusGrantVerifier.verify(
                    context.getApplicationContext(), compactGrant);
            long expiresAt = verifiedGrant.optLong("exp", 0L);
            long now = System.currentTimeMillis() / 1000L;
            if (expiresAt <= now) { PlusDiagnostics.record(context, "grant", "grant_expired"); return false; }
            if (legacyGrant) {
                SecureCredentialStore.put(context, KEY_SIGNED_GRANT, compactGrant);
                prefs.edit().remove(KEY_SIGNED_GRANT).apply();
            }

            JSONArray features = verifiedGrant.optJSONArray("verified_features");
            if (features == null) { PlusDiagnostics.record(context, "features", "verified_features_missing"); return false; }
            for (int i = 0; i < features.length(); i++) {
                if (feature.equals(features.optString(i))) { PlusDiagnostics.record(context, "complete", "ok"); return true; }
            }
        } catch (Exception invalidOrUnavailableGrant) {
            String reason = invalidOrUnavailableGrant.getMessage();
            // NativePlusGuard records the precise internal failure stage. Do not
            // overwrite it here with the generic wrapper exception.
            if (reason == null || !reason.contains("native_plus_runtime_check_failed")) {
                PlusDiagnostics.record(context, "verification",
                        reason == null ? invalidOrUnavailableGrant.getClass().getSimpleName() : reason);
            }
            // Fail closed: an unreadable, altered, expired or incorrectly bound
            // grant must never enable a Plus feature.
        }
        return false;
    }

    static void refresh(Context context, Runnable onComplete) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        if (!CloudSyncManager.isActivated(app)) {
            // A Plus grant is bound to this activated device. Once its device
            // credential is removed, revoke the local entitlement immediately;
            // do not keep serving a previously cached signed grant.
            clearEntitlement(app);
            PlusDiagnostics.record(app, "activation", "device_token_missing_plus_grant_cleared");
            postCompletion(onComplete);
            return;
        }
        EXECUTOR.execute(() -> {
            try {
                PlusDiagnostics.record(app, "server", "requesting_license");
                JSONObject info = CloudSyncManager.licenseInfo(app);
                String compactGrant = info.optString("grant", "");
                PlusDiagnostics.recordRefresh(app, "http_ok_grant_" + (compactGrant.isEmpty() ? "missing" : "present")
                        + "_status_" + info.optString("status", "missing")
                        + "_plan_" + info.optString("plan", "missing")
                        + "_claims_" + diagnosticGrantTimes(compactGrant));
                if (compactGrant.isEmpty()) {
                    String status = info.optString("status", "missing");
                    String plan = info.optString("plan", "missing");
                    String licenseId = info.has("license_id") ? "present" : "absent";
                    throw new SecurityException("server_grant_missing_status_" + status
                            + "_plan_" + plan + "_license_id_" + licenseId);
                }
                JSONObject verifiedGrant = PlusGrantVerifier.verify(app, compactGrant);
                JSONArray verifiedFeatures = verifiedGrant.optJSONArray("verified_features");
                PlusDiagnostics.recordRefresh(app, "verified_exp_" + verifiedGrant.optLong("exp", 0L)
                        + "_features_" + (verifiedFeatures == null ? 0 : verifiedFeatures.length()));
                long expiresAt = verifiedGrant.optLong("exp", 0L) * 1000L;
                if (verifiedFeatures == null || verifiedFeatures.length() == 0
                        || expiresAt <= System.currentTimeMillis()) {
                    throw new SecurityException("invalid_plus_expiry");
                }

                // Store the original signed token, not locally editable entitlement claims.
                SecureCredentialStore.put(app, KEY_SIGNED_GRANT, compactGrant);
                PlusDiagnostics.recordRefresh(app, "saved_exp_" + verifiedGrant.optLong("exp", 0L));
                PlusDiagnostics.record(app, "complete", "grant_verified_and_saved");
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .remove(KEY_SIGNED_GRANT)
                        .remove("plus_entitlement_active")
                        .remove("plus_entitlement_features")
                        .remove("plus_entitlement_checked_at")
                        .remove("plus_entitlement_expires_at")
                        .apply();
            } catch (SecurityException invalidGrant) {
                String reason = invalidGrant.getMessage();
                PlusDiagnostics.recordRefresh(app, "verification_failed_" +
                        (reason == null ? "unknown" : reason)
                        + "_detail_" + PlusDiagnostics.lastFailure(app));
                PlusDiagnostics.record(app, "grant", reason);
                // A local native/runtime verification failure is diagnostic, not
                // proof that the server-issued signed grant is invalid. Preserve
                // it so a transient native check issue cannot erase activation.
                if (reason == null || !reason.contains("native_plus_runtime_check_failed")) {
                    clearEntitlement(app);
                }
            } catch (Exception error) {
                String errorText = error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage();
                PlusDiagnostics.recordRefresh(app, "request_failed_" + errorText);
                PlusDiagnostics.record(app, "server", errorText);
                // Preserve a previously verified, unexpired signed grant during
                // temporary transport/server failures. Its signed exp remains authoritative.
                String message = error.getMessage();
                if (message != null && (message.contains("license_not_found")
                        || message.contains("unauthorized")
                        || message.contains("invalid_or_expired_code")
                        || message.contains("plus_signing_not_configured"))) {
                    clearEntitlement(app);
                }
            } finally {
                postCompletion(onComplete);
            }
        });
    }

    private static String diagnosticGrantTimes(String compactGrant) {
        try {
            String[] parts = compactGrant.split("\\.", -1);
            if (parts.length != 3) return "malformed";
            byte[] payload = android.util.Base64.decode(parts[1],
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING
                            | android.util.Base64.NO_WRAP);
            JSONObject claims = new JSONObject(new String(payload, java.nio.charset.StandardCharsets.UTF_8));
            return "iat_" + claims.optLong("iat", 0L) + "_exp_" + claims.optLong("exp", 0L);
        } catch (Exception ignored) {
            return "unreadable";
        }
    }

    static void revokeLocal(Context context) {
        if (context == null) return;
        clearEntitlement(context.getApplicationContext());
        PlusDiagnostics.record(context, "activation", "local_plus_entitlement_revoked");
    }

    private static void clearEntitlement(Context context) {
        SecureCredentialStore.remove(context, KEY_SIGNED_GRANT);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_SIGNED_GRANT)
                .putBoolean("plus_entitlement_active", false)
                .putString("plus_entitlement_features", "[]")
                .putLong("plus_entitlement_checked_at", System.currentTimeMillis())
                .putLong("plus_entitlement_expires_at", 0L)
                .apply();
    }

    private static void postCompletion(Runnable callback) {
        if (callback == null) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(callback);
    }
}
