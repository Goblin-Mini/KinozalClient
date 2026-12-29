package com.goblinmini.kinozalclient;

import java.util.List;

/**
 * UI-independent feed item model shared by Home and Collections.
 */
final class HomePoster {
    Torrent torrent;
    String imageUrl;

    // Prepared away from the UI thread before the card enters the view tree.
    List<String> preparedBadges;
}
