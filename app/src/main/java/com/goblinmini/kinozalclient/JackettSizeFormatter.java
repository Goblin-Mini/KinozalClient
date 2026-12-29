package com.goblinmini.kinozalclient;

import java.util.Locale;

/** Formats Jackett byte counts using the catalogue's existing display convention. */
final class JackettSizeFormatter {
    private JackettSizeFormatter() { }

    static String format(String raw) {
        if (raw == null || raw.trim().isEmpty() || "—".equals(raw)) return "—";
        try {
            long bytes = Long.parseLong(raw.replaceAll("[^0-9]", ""));
            if (bytes <= 0) return "—";
            double gib = bytes / (1024d * 1024d * 1024d);
            return String.format(Locale.US, "%.2f ГБ", gib);
        } catch (Exception ignored) { return raw; }
    }
}
