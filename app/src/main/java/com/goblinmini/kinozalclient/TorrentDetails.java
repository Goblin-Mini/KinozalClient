package com.goblinmini.kinozalclient;

/** Parsed release details and lazy-loaded supplemental sections. */
final class TorrentDetails {
    String title = "", poster = "", torrentLink = "", sourcePage = "";
    String imdbRating = "—", kinopoiskRating = "—", kinozalRating = "—", kinozalStars = "☆☆☆☆☆☆☆☆☆☆", kinozalVotes = "";
    final java.util.LinkedHashMap<String, String> fields = new java.util.LinkedHashMap<>();
    final java.util.List<String> screenshotThumbs = new java.util.ArrayList<>();
    final java.util.List<String> comments = new java.util.ArrayList<>();
    String screenshotRequestId = "";
    String screenshotPagesd = "";
    String similarRequestId = "";
    String similarPagesd = "";
    String similarSearchUrl = "";
    final java.util.List<Torrent> similarTorrents = new java.util.ArrayList<>();
    boolean similarLoaded = false;
    boolean similarLoading = false;
    String releaseRequestId = "";
    String releasePagesd = "";
    String releaseText = "";
    boolean releaseLoaded = false;
    boolean releaseLoading = false;
    boolean screenshotsLoaded = false;
    boolean screenshotsLoading = false;
}
