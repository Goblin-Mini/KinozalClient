package com.goblinmini.kinozalclient;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runtime diagnostics for freezes/ANRs. All disk writes run off the UI thread.
 * Records breadcrumbs and captures the main-thread stack when its heartbeat stalls.
 */
public final class RuntimeDiagnostics {
    private static final String FILE_NAME = "kinozal_runtime_diagnostics.txt";
    private static final int MAX_BYTES = 512 * 1024;
    private static final long STALL_MS = 1500L;
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "KTV-DiagnosticsWriter");
        t.setDaemon(true);
        return t;
    });
    private static volatile Context app;
    private static volatile long lastBeatAt;
    private static volatile long lastStallReportAt;
    private static volatile String currentOperation = "startup";
    private static volatile boolean started;

    private RuntimeDiagnostics() { }

    public static synchronized void start(Context context) {
        if (started || context == null) return;
        started = true;
        app = context.getApplicationContext();
        lastBeatAt = SystemClock.elapsedRealtime();
        event("PROCESS_START", "pid=" + android.os.Process.myPid()
                + ", sdk=" + android.os.Build.VERSION.SDK_INT
                + ", device=" + android.os.Build.MANUFACTURER + "/" + android.os.Build.MODEL
                + ", maxHeapMb=" + (Runtime.getRuntime().maxMemory() / 1048576L));
        MAIN.post(new Runnable() {
            @Override public void run() {
                lastBeatAt = SystemClock.elapsedRealtime();
                MAIN.postDelayed(this, 250L);
            }
        });
        Thread watchdog = new Thread(() -> {
            while (started) {
                try {
                    Thread.sleep(500L);
                    long now = SystemClock.elapsedRealtime();
                    long delay = now - lastBeatAt;
                    if (delay >= STALL_MS && now - lastStallReportAt >= 5000L) {
                        lastStallReportAt = now;
                        Thread main = Looper.getMainLooper().getThread();
                        StackTraceElement[] stack = main.getStackTrace();
                        StringBuilder trace = new StringBuilder();
                        for (StackTraceElement frame : stack) trace.append("\\n  at ").append(frame);
                        event("MAIN_THREAD_STALL", "delayMs=" + delay
                                + ", operation=" + currentOperation
                                + ", mainState=" + main.getState()
                                + ", stack=" + trace
                                + ", memory=" + memorySnapshot());
                    }
                } catch (InterruptedException ignored) {
                    return;
                } catch (Throwable ignored) { }
            }
        }, "KTV-ANR-Watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    public static void begin(String operation, String details) {
        currentOperation = clean(operation);
        event("BEGIN", currentOperation + " " + clean(details));
    }

    public static void end(String operation, long startedAt, String details) {
        long duration = Math.max(0L, SystemClock.elapsedRealtime() - startedAt);
        event("END", clean(operation) + " durationMs=" + duration + " " + clean(details));
        if (operation != null && operation.equals(currentOperation)) currentOperation = "idle";
    }

    public static long now() { return SystemClock.elapsedRealtime(); }

    public static void event(String type, String details) {
        Context context = app;
        if (context == null) return;
        final String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
                .format(new Date()) + " [" + type + "] " + clean(details)
                + " | " + memorySnapshot() + "\\n";
        try {
            WRITER.execute(() -> append(context, line));
        } catch (Throwable ignored) { }
    }

    public static void lifecycle(String name) {
        event("LIFECYCLE", name + ", operation=" + currentOperation);
    }

    public static String read(Context context) {
        if (context == null) return "";
        File file = new File(context.getFilesDir(), FILE_NAME);
        if (!file.isFile()) return "";
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int)Math.min(file.length(), MAX_BYTES)];
            int offset = 0;
            while (offset < data.length) {
                int n = in.read(data, offset, data.length - offset);
                if (n < 0) break;
                offset += n;
            }
            return new String(data, 0, offset, StandardCharsets.UTF_8);
        } catch (Exception ignored) { return ""; }
    }

    public static String fileName() { return FILE_NAME; }

    private static String memorySnapshot() {
        Runtime r = Runtime.getRuntime();
        long used = (r.totalMemory() - r.freeMemory()) / 1048576L;
        long total = r.totalMemory() / 1048576L;
        long max = r.maxMemory() / 1048576L;
        return "heapMb=" + used + "/" + total + "/" + max
                + ", threads=" + Thread.activeCount();
    }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace('\\r', ' ').replace('\\n', ' ').trim();
    }

    private static void append(Context context, String line) {
        synchronized (LOCK) {
            File file = new File(context.getFilesDir(), FILE_NAME);
            try {
                byte[] incoming = line.getBytes(StandardCharsets.UTF_8);
                byte[] previous = new byte[0];
                if (file.isFile() && file.length() > 0) {
                    int keep = (int)Math.min(file.length(), MAX_BYTES - incoming.length);
                    if (keep > 0) {
                        try (FileInputStream in = new FileInputStream(file)) {
                            long skip = Math.max(0L, file.length() - keep);
                            while (skip > 0) {
                                long n = in.skip(skip);
                                if (n <= 0) break;
                                skip -= n;
                            }
                            previous = new byte[keep];
                            int offset = 0;
                            while (offset < keep) {
                                int n = in.read(previous, offset, keep - offset);
                                if (n < 0) break;
                                offset += n;
                            }
                            if (offset != keep) previous = java.util.Arrays.copyOf(previous, offset);
                        }
                    }
                }
                try (FileOutputStream out = new FileOutputStream(file, false)) {
                    out.write(previous);
                    out.write(incoming, 0, Math.min(incoming.length, MAX_BYTES));
                    out.flush();
                }
            } catch (Exception ignored) { }
        }
    }
}
