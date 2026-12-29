package com.goblinmini.kinozalclient;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Small main-thread queue for authenticated WebView requests.
 *
 * User-initiated work is inserted at the front; background work is appended.
 * The queue deliberately does not schedule or execute requests itself: MainActivity
 * remains responsible for Cloudflare/session gates and dispatch timing.
 */
final class BrowserRequestQueue {
    private final Deque<Runnable> requests = new ArrayDeque<>();

    synchronized void addFirst(Runnable request) {
        if (request != null) requests.addFirst(request);
    }

    synchronized void addLast(Runnable request) {
        if (request != null) requests.addLast(request);
    }

    synchronized Runnable pollFirst() {
        return requests.pollFirst();
    }

    synchronized int size() {
        return requests.size();
    }

    synchronized boolean isEmpty() {
        return requests.isEmpty();
    }

    synchronized void clear() {
        requests.clear();
    }
}
