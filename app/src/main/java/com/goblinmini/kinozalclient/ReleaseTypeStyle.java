package com.goblinmini.kinozalclient;

import android.graphics.Color;

/** Normalization and muted accent colors for Kinozal release types. */
final class ReleaseTypeStyle {
    private ReleaseTypeStyle() { }

    static String normalizeReleaseType(String value) {
        return "r1".equals(value) || "r2".equals(value) ? value : "r0";
    }

    static int color(String value) {
        String type = normalizeReleaseType(value);
        // Muted catalogue accents: distinguish release types without neon-bright titles.
        if ("r1".equals(type)) return Color.rgb(197, 168, 90); // muted gold
        if ("r2".equals(type)) return Color.rgb(120, 153, 157); // muted teal
        return Color.rgb(211, 215, 218); // soft white
    }
}
