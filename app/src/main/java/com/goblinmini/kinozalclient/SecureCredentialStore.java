package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypts activation credentials and signed grants with an app-private Android Keystore key. */
final class SecureCredentialStore {
    private static final String PREFS = "kinozal_secure_credentials";
    private static final String KEY_ALIAS = "kinozal.plus.credentials.v1";
    private static final int VERSION = 1;

    private SecureCredentialStore() { }

    static synchronized void put(Context context, String name, String value) throws Exception {
        if (context == null || name == null || value == null) throw new IllegalArgumentException("invalid_secure_value");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getKey());
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        byte[] packed = new byte[1 + iv.length + encrypted.length];
        packed[0] = (byte) VERSION;
        System.arraycopy(iv, 0, packed, 1, iv.length);
        System.arraycopy(encrypted, 0, packed, 1 + iv.length, encrypted.length);
        String encoded = android.util.Base64.encodeToString(packed, android.util.Base64.NO_WRAP);
        prefs(context).edit().putString(name, encoded).commit();
    }

    static synchronized String get(Context context, String name) {
        try {
            String encoded = prefs(context).getString(name, "");
            if (encoded.isEmpty()) return "";
            byte[] packed = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT);
            if (packed.length < 30 || packed[0] != VERSION) return "";
            byte[] iv = java.util.Arrays.copyOfRange(packed, 1, 13);
            byte[] ciphertext = java.util.Arrays.copyOfRange(packed, 13, packed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception invalidOrUnavailable) {
            return "";
        }
    }

    static synchronized void remove(Context context, String name) {
        prefs(context).edit().remove(name).commit();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SecretKey getKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key existing = store.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
