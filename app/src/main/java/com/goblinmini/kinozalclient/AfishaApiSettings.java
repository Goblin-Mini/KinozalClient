package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Stores Afisha provider API keys encrypted with a per-install Android Keystore key. */
final class AfishaApiSettings {
    private static final String PREFS = "kinozal_afisha_api";
    private static final String KEY_ALIAS = "kinozal_afisha_api_aes";
    static final String[] DNS_IDS = {"system", "google", "cloudflare", "yandex", "quad9"};
    static final String[] DNS_LABELS = {"Системный DNS", "Google DNS", "Cloudflare DNS", "Яндекс DNS", "Quad9 DNS"};

    private AfishaApiSettings() { }

    static String[] load(Context context) {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return new String[] {
                read(context, prefs.getString("tmdb_enc", "")),
                read(context, prefs.getString("tvdb_enc", "")),
                read(context, prefs.getString("tvdb_pin_enc", ""))
        };
    }

    static void save(Context context, String tmdbKey, String tvdbKey, String tvdbPin) throws Exception {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String tmdb = tmdbKey == null ? "" : tmdbKey.trim();
        String tvdb = tvdbKey == null ? "" : tvdbKey.trim();
        String pin = tvdbPin == null ? "" : tvdbPin.trim();
        prefs.edit()
                .putString("tmdb_enc", tmdb.isEmpty() ? "" : encrypt(tmdb))
                .putString("tvdb_enc", tvdb.isEmpty() ? "" : encrypt(tvdb))
                .putString("tvdb_pin_enc", pin.isEmpty() ? "" : encrypt(pin))
                .apply();
    }

    static int getDnsIndex(Context context) {
        String selected = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("dns_choice", "system");
        for (int i = 0; i < DNS_IDS.length; i++) if (DNS_IDS[i].equals(selected)) return i;
        return 0;
    }

    static void setDnsIndex(Context context, int index) {
        if (index < 0 || index >= DNS_IDS.length) index = 0;
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("dns_choice", DNS_IDS[index]).apply();
    }

    private static String read(Context context, String encrypted) {
        if (encrypted == null || encrypted.isEmpty()) return "";
        try {
            byte[] input = Base64.decode(encrypted, Base64.NO_WRAP);
            if (input.length < 29) return "";
            byte[] iv = java.util.Arrays.copyOfRange(input, 0, 12);
            byte[] data = java.util.Arrays.copyOfRange(input, 12, input.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String encrypt(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getKey());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] result = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, result, 0, iv.length);
        System.arraycopy(encrypted, 0, result, iv.length, encrypted.length);
        return Base64.encodeToString(result, Base64.NO_WRAP);
    }

    private static SecretKey getKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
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
