package com.goblinmini.kinozalclient;

/**
 * Mutable category entry parsed from the Kinozal catalogue.
 */
final class Category {
    String title;
    String href;
    String method = "GET";
    String body = "";
}
