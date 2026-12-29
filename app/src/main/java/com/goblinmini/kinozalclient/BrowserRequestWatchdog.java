package com.goblinmini.kinozalclient;

import android.os.Handler;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Owns the paired main-looper timeout and independent renderer watchdog for
 * the single authenticated WebView request lane.
 *
 * Request-bound callback identity checks and Cloudflare/session recovery remain
 * with MainActivity; this class owns only scheduling and cancellation.
 */
final class BrowserRequestWatchdog {
    private final Handler mainHandler;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "KinozalBrowserWatchdog");
        thread.setDaemon(true);
        return thread;
    });
    private Runnable mainTimeout;
    private ScheduledFuture<?> watchdogFuture;
    private boolean shutdown;

    BrowserRequestWatchdog(Handler mainHandler) {
        if (mainHandler == null) throw new IllegalArgumentException("Handler must not be null");
        this.mainHandler = mainHandler;
    }

    synchronized void arm(long timeoutMs, Runnable mainTimeoutAction, Runnable watchdogAction) {
        if (shutdown) throw new IllegalStateException("Browser watchdog has been shut down");
        if (timeoutMs <= 0L) throw new IllegalArgumentException("Timeout must be positive");
        if (mainTimeoutAction == null || watchdogAction == null) {
            throw new IllegalArgumentException("Timeout actions must not be null");
        }
        cancelLocked();
        mainTimeout = mainTimeoutAction;
        mainHandler.postDelayed(mainTimeoutAction, timeoutMs);
        watchdogFuture = scheduler.schedule(watchdogAction, timeoutMs, TimeUnit.MILLISECONDS);
    }

    synchronized void cancel() {
        cancelLocked();
    }

    private void cancelLocked() {
        if (mainTimeout != null) mainHandler.removeCallbacks(mainTimeout);
        mainTimeout = null;
        if (watchdogFuture != null) watchdogFuture.cancel(false);
        watchdogFuture = null;
    }

    synchronized void shutdown() {
        if (shutdown) return;
        shutdown = true;
        cancelLocked();
        scheduler.shutdownNow();
    }
}
