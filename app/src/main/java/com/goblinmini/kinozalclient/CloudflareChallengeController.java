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
        active.set(false);
    }

    /** Release the notification gate if the challenge UI could not be opened. */
    public void onChallengeDismissed() {
        onChallengeFinished();
    }
}
