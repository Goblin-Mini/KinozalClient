package com.goblinmini.kinozalclient;

/**
 * Main-thread state for the single WebView request lane.
 *
 * Callback ownership and Cloudflare/session orchestration remain in MainActivity;
 * this holder groups only the mutable transport state shared by WebView callbacks.
 */
final class BrowserRequestState {
    String activeUrl = "";
    boolean inFlight;
    boolean responseProcessing;
    int dnsRetryCount;
}
