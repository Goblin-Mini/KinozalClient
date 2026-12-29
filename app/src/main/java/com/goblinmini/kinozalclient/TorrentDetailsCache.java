package com.goblinmini.kinozalclient;

/**
 * Thread-safe, access-ordered cache for parsed torrent details.
 * Keeps the most recently opened 32 releases in memory.
 */
final class TorrentDetailsCache {
    private static final int MAX_ENTRIES = 32;

    private final java.util.LinkedHashMap<String, TorrentDetails> entries =
            new java.util.LinkedHashMap<String, TorrentDetails>(MAX_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, TorrentDetails> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };

    TorrentDetails get(String key) {
        if (key == null) return null;
        synchronized (entries) {
            return entries.get(key);
        }
    }

    void put(String key, TorrentDetails details) {
        if (key == null || details == null) return;
        synchronized (entries) {
            entries.put(key, details);
        }
    }

    void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }
}
