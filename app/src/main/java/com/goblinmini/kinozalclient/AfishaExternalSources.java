package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.URL;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HTML calendar reader for the three approved ВЫШЛО pages. */
final class AfishaExternalSources {
    private static final String PREFS = "afisha_vyshlo_html_cache";
    private static final long CACHE_TTL_MS = 3L * 60L * 60L * 1000L;
    private static final String HOST = "vyshlo.ru";
    private static final Pattern MONTH_YEAR = Pattern.compile(
            "(?iu)(января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря|январь|февраль|март|апрель|май|июнь|июль|август|сентябрь|октябрь|ноябрь|декабрь)\\s+(20\\d{2})");
    private static final String[] MONTHS = {"январ", "феврал", "март", "апрел", "ма", "июн",
            "июл", "август", "сентябр", "октябр", "ноябр", "декабр"};

    private AfishaExternalSources() { }

    static final class Item {
        String title = "";
        String date = "";
        String url = "";
        String poster = "";
        String description = "";
        String source = "ВЫШЛО";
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
        Map<String, Item> unique = new LinkedHashMap<>();
        String[] paths = {"/?kind=movie", "/?kind=series", "/series/episodes?take=96"};
        for (String path : paths) {
            try {
                String html = cachedText(context, path,
                        () -> AfishaDnsResolver.get(HOST, path, "Accept", "text/html,application/xhtml+xml"));
                List<Item> parsed = parseCalendar(html, path, year, month);
                for (Item item : parsed) {
                    if (!inMonth(item.date, year, month)) continue;
                    String key = item.date + "|" + (item.series ? "s|" : "m|")
                            + item.title.toLowerCase(Locale.ROOT) + "|" + item.episode;
                    if (!unique.containsKey(key)) unique.put(key, item);
                }
                if (isCached(context, path)) result.usedCache = true;
            } catch (Exception e) {
                result.errors.add("ВЫШЛО " + path + ": " + shortError(e));
            }
        }
        result.items.addAll(unique.values());
        result.items.sort((a, b) -> a.date.compareTo(b.date));
        return result;
    }

    private interface Loader { String load() throws Exception; }

    private static String cachedText(Context context, String path, Loader loader) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = "html:" + path;
        String cached = prefs.getString(key, null);
        long time = prefs.getLong(key + ":time", 0L);
        if (cached != null && !cached.isEmpty() && System.currentTimeMillis() - time < CACHE_TTL_MS)
            return cached;
        String fresh = loader.load();
        if (fresh == null || fresh.trim().isEmpty()) {
            if (cached != null && !cached.isEmpty()) return cached;
            throw new java.io.IOException("пустой HTML-ответ");
        }
        prefs.edit().putString(key, fresh).putLong(key + ":time", System.currentTimeMillis()).apply();
        return fresh;
    }

    private static boolean isCached(Context context, String path) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.contains("html:" + path)
                && System.currentTimeMillis() - prefs.getLong("html:" + path + ":time", 0L) < CACHE_TTL_MS;
    }

    private static List<Item> parseCalendar(String html, String path, int year, int month) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://" + HOST);
        int[] pageMonthYear = readMonthYear(doc);
        int pageMonth = pageMonthYear[0] > 0 ? pageMonthYear[0] : month;
        int pageYear = pageMonthYear[1] > 0 ? pageMonthYear[1] : year;
        boolean episodesPage = path.startsWith("/series/episodes");
        boolean moviesPage = path.contains("kind=movie");
        for (Element section : doc.select("section[data-day]")) {
            Element number = section.selectFirst("span.text-3xl");
            if (number == null) continue;
            int day = parseInt(number.text());
            if (day < 1 || day > 31) continue;
            Calendar check = Calendar.getInstance();
            check.setLenient(false);
            try { check.set(pageYear, pageMonth - 1, day); check.getTime(); }
            catch (Exception invalidDate) { continue; }
            String date = String.format(Locale.ROOT, "%04d-%02d-%02d", pageYear, pageMonth, day);
            for (Element tile : section.select("[data-day-item]")) {
                Element link = tile.selectFirst("article a[href]");
                if (link == null) continue;
                Element image = link.selectFirst("img");
                Element title = link.selectFirst("h3");
                String name = title == null ? "" : title.text().trim();
                if (name.isEmpty() && image != null) name = image.attr("alt").replaceFirst("(?iu)^постер\\s+", "").trim();
                if (name.isEmpty()) name = link.attr("aria-label").trim();
                if (name.isEmpty()) continue;
                Item item = new Item();
                item.title = name;
                item.date = date;
                item.series = episodesPage || !moviesPage;
                item.url = link.absUrl("href");
                item.sourceUrl = "https://" + HOST + path;
                item.poster = image == null ? "" : bestImage(image);
                Element badge = link.selectFirst("span");
                if (badge != null) item.episode = episodeNumber(badge.text());
                item.description = "";
                item.uid = item.url;
                out.add(item);
            }
        }
        return out;
    }

    private static int[] readMonthYear(Document doc) {
        int month = 0, year = 0;
        for (Element heading : doc.select("h1,h2")) {
            Matcher matcher = MONTH_YEAR.matcher(heading.text());
            if (matcher.find()) {
                String value = matcher.group(1).toLowerCase(Locale.ROOT);
                for (int i = 0; i < MONTHS.length; i++) {
                    if (value.startsWith(MONTHS[i])) { month = i + 1; break; }
                }
                year = parseInt(matcher.group(2));
                if (month > 0 && year > 0) return new int[]{month, year};
            }
        }
        return new int[]{0, 0};
    }

    private static String bestImage(Element image) {
        String src = image.absUrl("src");
        String srcset = image.attr("srcset");
        if (!srcset.isEmpty()) {
            String best = "";
            int bestWidth = -1;
            for (String candidate : srcset.split(",")) {
                String[] parts = candidate.trim().split("\\s+");
                if (parts.length == 0) continue;
                int width = parts.length > 1 && parts[1].endsWith("w")
                        ? parseInt(parts[1].substring(0, parts[1].length() - 1)) : 0;
                if (width > bestWidth) {
                    bestWidth = width;
                    best = parts[0].startsWith("http") ? parts[0] : image.absUrl("src");
                }
            }
            if (!best.isEmpty()) return best;
        }
        if (!src.isEmpty()) return src;
        String lazy = image.absUrl("data-src");
        return lazy;
    }

    private static int episodeNumber(String badge) {
        Matcher m = Pattern.compile("(?iu)серия\\s*(\\d+)").matcher(badge);
        return m.find() ? parseInt(m.group(1)) : 0;
    }

    private static boolean inMonth(String date, int year, int month) {
        return date != null && date.startsWith(String.format(Locale.ROOT, "%04d-%02d-", year, month));
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value.trim()); } catch (Exception e) { return 0; }
    }

    private static String shortError(Exception e) {
        String value = e.getMessage();
        if (value == null || value.trim().isEmpty()) value = e.getClass().getSimpleName();
        return value.length() > 100 ? value.substring(0, 100) : value;
    }
}
