package com.goblinmini.kinozalclient;

/** Request metadata attached to a home poster while its image is being loaded. */
final class HomeImageRequest {
    final String url;
    final String referer;
    boolean started;

    HomeImageRequest(String url, String referer) {
        this.url = url;
        this.referer = referer;
    }
}
