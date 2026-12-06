package com.goblinmini.kinozalclient;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates Cloudflare challenge notifications from native HTTP requests.
 * Only one challenge is reported at a time; the UI owns the browser interaction.
 */
public final class CloudflareChallengeController {
    public interface Listener {
        void onCloudflareChallenge(String url, int statusCode, String cfRay);
    }

    private final AtomicBoolean active = new AtomicBoolean(false);
    private volatile Listener listener;
    private volatile String pendingUrl;
    private volatile int pendingStatus;
    private volatile String pendingRay;
    private volatile boolean lastChallengeSucceeded = false;

    public void setListener(Listener value) {
        listener = value;
        dispatchPending();
    }

    public boolean report(String url, int statusCode, String cfRay) {
        if (!active.compareAndSet(false, true)) return false;
        lastChallengeSucceeded = false;
        pendingUrl = url;
        pendingStatus = statusCode;
        pendingRay = cfRay;
        dispatchPending();
        return true;
    }

    private void dispatchPending() {
        Listener current = listener;
        String url = pendingUrl;
        if (current == null || url == null) return;
        pendingUrl = null;
        current.onCloudflareChallenge(url, pendingStatus, pendingRay);
    }

    public boolean isInProgress() {
        return active.get();
    }

    /** Called when the browser has completed the challenge and cookies were flushed. */
    public void onChallengeFinished() {
        pendingUrl = null;
        synchronized (this) {
            lastChallengeSucceeded = true;
            active.set(false);
            notifyAll();
        }
    }

    /**
     * Native request workers wait here while the UI completes the browser
     * challenge. Returning true means the original request may be retried.
     */
    public synchronized boolean awaitClearance(long timeoutMs) {
        long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        while (active.get()) {
            long remaining = deadline - android.os.SystemClock.elapsedRealtime();
            if (remaining <= 0) return false;
            try {
                wait(remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return lastChallengeSucceeded;
    }

    /** Release waiting requests without retrying when the challenge UI failed. */
    public void onChallengeDismissed() {
        pendingUrl = null;
        synchronized (this) {
            lastChallengeSucceeded = false;
            active.set(false);
            notifyAll();
        }
    }
}
