package com.goblinmini.kinozalclient;

import android.content.Context;
import dalvik.system.DexClassLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.zip.Adler32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Materializes a new class identity from this signed APK's classes.dex on every
 * process start. The generated DEX is private to code_cache and is never loaded
 * from an external location.
 */
final class DynamicPlusClassLoader {
    private static final String TEMPLATE = "DynamicGateTemplate0000000000000000";
    private static final String PREFIX = "DynamicGateTemplate";
    private static final int SUFFIX_LENGTH = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private DynamicPlusClassLoader() { }

    static boolean verify(Context context, String compactGrant) {
        if (context == null || compactGrant == null || compactGrant.isEmpty()) return false;
        File generated = null;
        try {
            Context app = context.getApplicationContext();
            byte[] marker = TEMPLATE.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            byte[] dex = readTemplateDex(app, marker);
            String suffix = randomSuffix();
            byte[] replacement = (PREFIX + suffix).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            if (replacement.length != marker.length) return false;
            // Rewrite both the DEX class descriptor and TEMPLATE string constant.
            int replacements = replaceAll(dex, marker, replacement);
            if (replacements < 2) { PlusDiagnostics.record(app, "dynamic_dex", "template_occurrences_" + replacements); return false; }
            repairDexHeader(dex);

            File dir = new File(app.getCodeCacheDir(), "plus_runtime");
            clearPreviousRuntimeFiles(dir);
            if (!dir.exists() && !dir.mkdirs()) return false;
            generated = new File(dir, "gate-" + suffix + ".dex");
            try (FileOutputStream out = new FileOutputStream(generated, false)) {
                out.write(dex);
                out.getFD().sync();
            }

            File optimized = new File(dir, "opt-" + suffix);
            if (!optimized.exists() && !optimized.mkdirs()) return false;
            DexClassLoader loader = new DexClassLoader(
                    generated.getAbsolutePath(), optimized.getAbsolutePath(), null,
                    app.getClassLoader());
            Class<?> type = loader.loadClass("com.goblinmini.kinozalclient." + PREFIX + suffix);
            java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            Object instance = constructor.newInstance();
            if (!(instance instanceof PlusRuntimeGate)) {
                PlusDiagnostics.record(app, "dynamic_dex", "runtime_interface_mismatch");
                return false;
            }
            // The runtime gate records the precise native failure stage itself.
            // Do not overwrite it with a generic wrapper error here.
            return ((PlusRuntimeGate) instance).verify(app, compactGrant);
        } catch (Throwable failure) {
            PlusDiagnostics.record(context, "dynamic_dex", failure.getClass().getSimpleName());
            return false;
        } finally {
            if (generated != null && generated.exists()) {
                // Keep the loaded DEX file until process exit on Android versions
                // that lazily map it; code_cache is OS-managed and disposable.
            }
        }
    }

    private static void clearPreviousRuntimeFiles(File dir) {
        File[] old = dir.listFiles();
        if (old == null) return;
        for (File item : old) {
            if (item.isDirectory()) {
                File[] nested = item.listFiles();
                if (nested != null) for (File child : nested) child.delete();
            }
            item.delete();
        }
    }

    private static byte[] readTemplateDex(Context context, byte[] marker) throws Exception {
        try (ZipFile apk = new ZipFile(context.getApplicationInfo().sourceDir)) {
            // R8/D8 may place the template in classes2.dex or later when the
            // application crosses the primary DEX method/reference limits.
            for (int index = 1; index <= 32; index++) {
                String entryName = index == 1 ? "classes.dex" : "classes" + index + ".dex";
                ZipEntry entry = apk.getEntry(entryName);
                if (entry == null) {
                    if (index > 1) break;
                    continue;
                }
                if (entry.getSize() <= 0 || entry.getSize() > 64L * 1024L * 1024L) continue;
                byte[] dex;
                try (InputStream in = apk.getInputStream(entry);
                     java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream((int) entry.getSize())) {
                    byte[] buffer = new byte[32768];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    dex = out.toByteArray();
                }
                if (countOccurrences(dex, marker) >= 2) return dex;
            }
        }
        throw new IllegalStateException("plus_template_dex_not_found");
    }

    private static int countOccurrences(byte[] data, byte[] pattern) {
        int count = 0;
        for (int i = 0; i <= data.length - pattern.length; i++) {
            boolean match = true;
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) { match = false; break; }
            }
            if (match) { count++; i += pattern.length - 1; }
        }
        return count;
    }

    private static int replaceAll(byte[] data, byte[] pattern, byte[] replacement) {
        int count = 0;
        for (int i = 0; i <= data.length - pattern.length; i++) {
            boolean match = true;
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) { match = false; break; }
            }
            if (match) {
                System.arraycopy(replacement, 0, data, i, replacement.length);
                count++;
                i += pattern.length - 1;
            }
        }
        return count;
    }

    private static String randomSuffix() {
        final char[] alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();
        char[] value = new char[SUFFIX_LENGTH];
        for (int i = 0; i < value.length; i++) value[i] = alphabet[RANDOM.nextInt(alphabet.length)];
        return new String(value);
    }

    private static void repairDexHeader(byte[] dex) throws Exception {
        if (dex.length < 112 || dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x') {
            throw new IllegalStateException("invalid_base_dex");
        }
        java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
        sha1.update(dex, 32, dex.length - 32);
        byte[] signature = sha1.digest();
        System.arraycopy(signature, 0, dex, 12, signature.length);

        Adler32 adler = new Adler32();
        adler.update(dex, 12, dex.length - 12);
        long checksum = adler.getValue();
        dex[8] = (byte) checksum;
        dex[9] = (byte) (checksum >>> 8);
        dex[10] = (byte) (checksum >>> 16);
        dex[11] = (byte) (checksum >>> 24);
    }
}
