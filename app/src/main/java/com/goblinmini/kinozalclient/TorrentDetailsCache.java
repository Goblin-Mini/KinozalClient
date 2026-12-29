package com.goblinmini.kinozalclient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Small access-ordered cache of parsed torrent detail models.
 * Keeps parsing work off the UI thread when a release is reopened.
 */
final class TorrentDetailsCache {
    private final LinkedHashMap<String, TorrentDetails> entries =
            new LinkedHashMap<String, TorrentDetails>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, TorrentDetails> eldest) {
                    return size() > 32;
                }
            };

    TorrentDetails get(String key) {
        if (key == null) return null;
        synchronized (entries) {
            return entries.get(key);
        }
    }

    void put(String key, TorrentDetails data) {
        if (key == null || data == null) return;
        synchronized (entries) {
            entries.put(key, data);
        }
    }
}
