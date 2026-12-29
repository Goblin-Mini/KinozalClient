package com.goblinmini.kinozalclient;

/** Receives the result of a serialized browser-page request. */
interface BrowserPageCallback {
    void onPage(String html, String error);
}
