package com.goblinmini.kinozalclient;

import android.content.Context;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Additional native Plus runtime challenge. This supplements, and never
 * replaces, AppSignatureGuard and NativeSignatureGuard.
 */
final class NativePlusGuard {
    private static final boolean LOADED;

    static {
        boolean loaded;
        try {
            System.loadLibrary("mrv");
            loaded = true;
        } catch (Throwable ignored) {
            loaded = false;
        }
        LOADED = loaded;
    }

    private NativePlusGuard() { }

    static boolean verify(Context context, String compactGrant) {
        if (!LOADED || context == null || compactGrant == null || compactGrant.isEmpty()) {
            return false;
        }
        try {
            byte[] challenge = createChallenge();
            if (challenge == null || challenge.length != 32) return false;
            String grantDigest = hex(MessageDigest.getInstance("SHA-256")
                    .digest(compactGrant.getBytes(StandardCharsets.UTF_8)));
            String packageName = context.getPackageName();
            byte[] response = MessageDigest.getInstance("SHA-256").digest(
                    concat(challenge, packageName.getBytes(StandardCharsets.UTF_8),
                            grantDigest.getBytes(StandardCharsets.US_ASCII),
                            "mrv-plus-runtime-v1".getBytes(StandardCharsets.US_ASCII)));
            return verifyChallenge(context.getApplicationContext(), challenge, response, grantDigest);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) length += part.length;
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) out.append(String.format(java.util.Locale.US, "%02x", value & 255));
        return out.toString();
    }

    private static native byte[] createChallenge();
    private static native boolean verifyChallenge(Context context, byte[] challenge,
                                                   byte[] response, String grantDigest);
}
