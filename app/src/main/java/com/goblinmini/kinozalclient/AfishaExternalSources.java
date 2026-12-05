package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Experimental external Afisha sources.
 *
 * ВЫШЛО supplies iCalendar feeds for films, series premieres and episode
 * schedules. KinoNews supplements premiere metadata. Responses are cached
 * locally to avoid fetching the same calendar on every screen open.
 */
final class AfishaExternalSources {
    private static final String PREFS = "afisha_external_cache";
    private static final long CACHE_TTL_MS = 6L * 60L * 60L * 1000L;
    private static final String VYSHLO_HOST = "vyshlo.ru";
    private static final String KINONEWS_HOST = "www.kinonews.ru";
    private static final Pattern DATE = Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})");
    private static final Pattern S_E = Pattern.compile("(?i)S(\\d{1,3})\\s*E(\\d{1,4})");

    private AfishaExternalSources() { }

    static final class Item {
        String title = "";
        String date = "";
        String url = "";
        String poster = "";
        String description = "";
        String source = "";
        String sourceUrl = "";
        String uid = "";
        String country = "";
        boolean series;
        int season;
        int episode;
    }

    static final class Result {
        final List<Item> items = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        boolean usedCache;
    }

    static Result loadMonth(Context context, int year, int month) {
        Result result = new Result();
        Map<String, Item> merged = new LinkedHashMap<>();
        String[] feeds = {
                "/calendar/movie.ics",
                "/calendar/series.ics",
                "/calendar/episodes/rossiyskie.ics",
                "/calendar/episodes/amerikanskie.ics",
                "/calendar/episodes/britanskie.ics",
                "/calendar/episodes/turetskie.ics",
                "/calendar/episodes/koreyskie.ics",
                "/calendar/episodes/kitayskie.ics",
                "/calendar/episodes/yaponskie.ics"
        };
        for (String path : feeds) {
            try {
                String body = cachedText(context, "ics:" + path,
                        () -> AfishaDnsResolver.get(VYSHLO_HOST, path, null, null));
                List<Item> parsed = parseIcs(body, path);
                for (Item item : parsed) {
                    if (!inMonth(item.date, year, month) || excluded(item)) continue;
                    String key = key(item);
                    Item old = merged.get(key);
                    if (old == null) merged.put(key, item);
                    else merge(old, item);
                }
                if (wasCached(context, "ics:" + path)) result.usedCache = true;
            } catch (Exception e) {
                result.errors.add("ВЫШЛО " + path + ": " + shortError(e));
            }
        }

        // KinoNews contributes film and season premiere metadata. It does not
        // replace the episode calendar from ВЫШЛО.
        String suffix = String.format(Locale.ROOT, "%04d/%02d/", year, month);
        String[] pages = {"/premiers/", "/premiers_serials/"};
        for (String path : pages) {
            try {
                String html = cachedText(context, "html:" + path,
                        () -> AfishaDnsResolver.get(KINONEWS_HOST, path, null, null));
                for (Item item : parseKinoNews(html, path, year, month)) {
                    if (excluded(item)) continue;
                    String key = key(item);
                    Item old = merged.get(key);
                    if (old == null) merged.put(key, item);
                    else merge(old, item);
                }
                if (wasCached(context, "html:" + path)) result.usedCache = true;
            } catch (Exception e) {
                result.errors.add("KinoNews " + path + ": " + shortError(e));
            }
        }
        result.items.addAll(merged.values());
        result.items.sort((a, b) -> a.date.compareTo(b.date));
        return result;
    }

    private interface Loader { String load() throws Exception; }

    private static String cachedText(Context context, String key, Loader loader) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String value = prefs.getString(key, null);
        long savedAt = prefs.getLong(key + ":time", 0L);
        if (value != null && !value.isEmpty() && System.currentTimeMillis() - savedAt < CACHE_TTL_MS)
            return value;
        String fresh = loader.load();
        if (fresh == null || fresh.trim().isEmpty()) {
            if (value != null && !value.isEmpty()) return value;
            throw new java.io.IOException("пустой ответ источника");
        }
        prefs.edit().putString(key, fresh).putLong(key + ":time", System.currentTimeMillis()).apply();
        return fresh;
    }

    private static boolean wasCached(Context context, String key) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.contains(key) && System.currentTimeMillis() - prefs.getLong(key + ":time", 0L) < CACHE_TTL_MS;
    }

    private static List<Item> parseIcs(String raw, String path) {
        List<Item> out = new ArrayList<>();
        if (raw == null) return out;
        String normalized = raw.replace("\r\n ", "").replace("\n ", "").replace("\r ", "");
        String[] lines = normalized.split("\\r?\\n");
        JSONObject event = null;
        for (String line : lines) {
            if ("BEGIN:VEVENT".equals(line)) { event = new JSONObject(); continue; }
            if ("END:VEVENT".equals(line)) {
                if (event != null) {
                    Item item = fromEvent(event, path);
                    if (item != null) out.add(item);
                }
                event = null;
                continue;
            }
            if (event == null) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon);
            int semi = name.indexOf(';');
            if (semi >= 0) name = name.substring(0, semi);
            try { event.put(name.toUpperCase(Locale.ROOT), unescapeIcs(line.substring(colon + 1))); }
            catch (Exception ignored) { }
        }
        return out;
    }

    private static Item fromEvent(JSONObject event, String path) {
        String summary = event.optString("SUMMARY", "").trim();
        String date = event.optString("DTSTART", "");
        if (date.length() >= 8 && date.matches("\\d{8}.*"))
            date = date.substring(0, 4) + "-" + date.substring(4, 6) + "-" + date.substring(6, 8);
        else if (date.length() >= 10) date = date.substring(0, 10);
        if (summary.isEmpty() || !date.matches("\\d{4}-\\d{2}-\\d{2}")) return null;
        Item item = new Item();
        item.title = summary;
        item.date = date;
        item.url = event.optString("URL", "");
        item.description = event.optString("DESCRIPTION", "");
        item.uid = event.optString("UID", "");
        item.source = "ВЫШЛО";
        item.sourceUrl = "https://vyshlo.ru" + path;
        item.series = path.contains("/episodes/") || path.contains("series.ics");
        Matcher se = S_E.matcher(summary + " " + item.description);
        if (se.find()) { item.season = parseInt(se.group(1)); item.episode = parseInt(se.group(2)); }
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("rossiyskie")) item.country = "Россия";
        else if (lower.contains("amerikanskie")) item.country = "США";
        else if (lower.contains("britanskie")) item.country = "Великобритания";
        else if (lower.contains("turetskie")) item.country = "Турция";
        else if (lower.contains("koreyskie")) item.country = "Корея";
        else if (lower.contains("kitayskie")) item.country = "Китай";
        else if (lower.contains("anime")) item.country = "Япония";
        return item;
    }

    private static List<Item> parseKinoNews(String html, String path, int year, int month) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://" + KINONEWS_HOST);
        boolean seriesPage = path.contains("premiers_serials");
        Elements anchors = doc.select("a[href]");
        for (Element anchor : anchors) {
            String href = anchor.absUrl("href");
            String title = anchor.text().trim();
            if (title.length() < 2 || href.isEmpty()) continue;
            if (href.contains("/premiers") || href.contains("/news/") || href.contains("/person/")) continue;
            Element block = anchor;
            for (int i = 0; i < 5 && block.parent() != null; i++) {
                if (DATE.matcher(block.parent().text()).find()) { block = block.parent(); break; }
                block = block.parent();
            }
            Matcher dateMatcher = DATE.matcher(block.text());
            if (!dateMatcher.find()) continue;
            int d = parseInt(dateMatcher.group(1));
            int m = parseInt(dateMatcher.group(2));
            int y = parseInt(dateMatcher.group(3));
            if (y != year || m != month || d < 1 || d > 31) continue;
            Item item = new Item();
            item.title = title;
            item.date = String.format(Locale.ROOT, "%04d-%02d-%02d", y, m, d);
            item.url = href;
            item.series = seriesPage;
            item.source = "KinoNews";
            Element img = block.selectFirst("img");
            if (img != null) {
                item.poster = img.absUrl("src");
                if (item.poster.isEmpty()) item.poster = img.absUrl("data-src");
            }
            item.description = block.text();
            out.add(item);
        }
        return out;
    }

    private static boolean excluded(Item item) {
        String text = (item.title + " " + item.description).toLowerCase(Locale.ROOT);
        String[] blocked = {"реалити", "reality show", "reality tv", "ток-шоу", "ток шоу",
                "talk show", "talk-show", "variety show", "развлекательное шоу"};
        for (String word : blocked) if (text.contains(word)) return true;
        return false;
    }

    private static boolean inMonth(String date, int year, int month) {
        return date != null && date.matches("\\d{4}-\\d{2}-\\d{2}")
                && date.startsWith(String.format(Locale.ROOT, "%04d-%02d-", year, month));
    }

    private static String key(Item item) {
        String title = item.title.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
        return (item.series ? "s|" : "m|") + item.date + "|" + title
                + (item.episode > 0 ? "|" + item.season + "|" + item.episode : "");
    }

    private static void merge(Item target, Item incoming) {
        if ((target.poster == null || target.poster.isEmpty()) && incoming.poster != null) target.poster = incoming.poster;
        if ((target.url == null || target.url.isEmpty()) && incoming.url != null) target.url = incoming.url;
        if ((target.description == null || target.description.isEmpty()) && incoming.description != null)
            target.description = incoming.description;
        if (incoming.source != null && !incoming.source.isEmpty() && !target.source.contains(incoming.source))
            target.source += " + " + incoming.source;
    }

    private static String unescapeIcs(String value) {
        return value.replace("\\n", "\n").replace("\\N", "\n")
                .replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\");
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value); } catch (Exception e) { return 0; }
    }

    private static String shortError(Exception e) {
        String value = e.getMessage();
        if (value == null || value.trim().isEmpty()) value = e.getClass().getSimpleName();
        return value.length() > 90 ? value.substring(0, 90) : value;
    }
}
