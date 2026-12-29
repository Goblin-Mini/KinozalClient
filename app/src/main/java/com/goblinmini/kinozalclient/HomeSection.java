package com.goblinmini.kinozalclient;

import java.util.ArrayList;
import java.util.List;

/**
 * UI-independent data model for one Home or Collections feed section.
 * Shared by the feed screens and their repositories.
 */
final class HomeSection {
    String title;
    String path;
    final List<MainActivity.HomePoster> items = new ArrayList<>();

    HomeSection(String title, String path) {
        this.title = title;
        this.path = path;
    }
}
