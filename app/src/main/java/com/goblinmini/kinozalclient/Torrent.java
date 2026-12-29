package com.goblinmini.kinozalclient;

/** Lightweight catalogue torrent model shared by catalogue and local lists. */
final class Torrent {
    String title, href, size, seeds, leeches, uploaded, poster;
    long viewedAt = 0L;
    String releaseType = "r0";
}
