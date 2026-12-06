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

    public void setListener(Listener value) {
        listener = value;
        dispatchPending();
    }

    public boolean report(String url, int statusCode, String cfRay) {
        if (!active.compareAndSet(false, true)) return false;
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
            active.set(false);
            notifyAll();
        }
    }

    /**
     * Wait for the UI-owned browser challenge to finish. Native requests use
     * this gate to retry the exact operation that received the challenge.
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
        return true;
    }

    /** Release the notification gate if the challenge UI could not be opened. */
    public void onChallengeDismissed() {
        onChallengeFinished();
    }
}
