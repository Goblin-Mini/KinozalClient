package com.goblinmini.kinozalclient;

import java.io.IOException;

/** Native Kinozal request was answered with a Cloudflare browser challenge. */
public final class CloudflareChallengeException extends IOException {
    private final String url;
    private final int statusCode;

    public CloudflareChallengeException(String url, int statusCode) {
        super("Cloudflare challenge required (HTTP " + statusCode + "): " + url);
        this.url = url;
        this.statusCode = statusCode;
    }

    public String getUrl() { return url; }
    public int getStatusCode() { return statusCode; }
}
