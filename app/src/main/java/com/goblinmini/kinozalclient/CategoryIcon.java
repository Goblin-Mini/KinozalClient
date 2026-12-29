package com.goblinmini.kinozalclient;

import java.util.Locale;

/** Maps catalogue category labels to their compact menu glyphs. */
final class CategoryIcon {
    private CategoryIcon() { }

    static String forLabel(String label) {
        String value = label == null ? "" : label.toLowerCase(Locale.ROOT);
        if (value.contains("сериал") || value.contains("передач") || value.contains("тв-шоу")) return "▣";
        if (value.contains("фильм") || value.contains("кино")) return "▰";
        if (value.contains("комедия")) return "●";
        if (value.contains("боевик") || value.contains("военный")) return "✦";
        if (value.contains("триллер") || value.contains("детектив")) return "⌕";
        if (value.contains("драма")) return "◈";
        if (value.contains("мелодрама") || value.contains("эрот")) return "♡";
        if (value.contains("индий")) return "✿";
        if (value.contains("фантаст") || value.contains("аниме")) return "✧";
        if (value.contains("фэнтези")) return "✦";
        if (value.contains("ужас") || value.contains("мистик")) return "◐";
        if (value.contains("приключ")) return "➤";
        if (value.contains("истор")) return "◷";
        if (value.contains("азиат")) return "❖";
        if (value.contains("документ")) return "▤";
        if (value.contains("спорт")) return "◇";
        if (value.contains("детский") || value.contains("семейн")) return "☆";
        if (value.contains("классик")) return "▥";
        if (value.contains("концерт")) return "♫";
        if (value.contains("театр") || value.contains("опера") || value.contains("балет")) return "♟";
        if (value.contains("мульт")) return "▧";
        if (value.contains("видеоклип")) return "▶";
        if (value.contains("аудиокниг")) return "◖";
        if (value.contains("игр")) return "⌘";
        return "◆";
    }
}
