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

    /**
     * Atomically applies the queue limit and priority policy.
     *
     * @return true when the request was accepted, false when it was null or
     *         the queue had already reached its configured capacity.
     */
    synchronized boolean offer(Runnable request, boolean userPriority, int maxSize) {
        if (request == null || maxSize <= 0 || requests.size() >= maxSize) return false;
        if (userPriority) requests.addFirst(request);
        else requests.addLast(request);
        return true;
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
