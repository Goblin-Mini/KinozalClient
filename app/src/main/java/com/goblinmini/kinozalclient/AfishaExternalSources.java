package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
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
    private static final String PREFS = "afisha_external_html_cache";
    private static final long CACHE_TTL_MS = 3L * 60L * 60L * 1000L;
    private static final String HOST = "vyshlo.ru";
    private static final String KOGDASERII_HOST = "kogdaserii.pro";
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

    // Compatibility overload for the legacy activity; the integrated panel uses explicit source kinds.
    static Result loadMonth(Context context, int year, int month) {
        return loadMonth(context, year, month, 0, false);
    }

    static Result loadMonth(Context context, int year, int month, int kind, boolean forceRefresh) {
        Result result = new Result();
        String host = kind == 1 ? KOGDASERII_HOST : HOST;
        String path = kind == 0 ? "/?kind=movie"
                : kind == 1 ? "/premieres.html" : "/series/episodes";
        String parsedKey = "parsed:" + path + ":" + year + ":" + month;
        if (!forceRefresh) {
            Result cachedResult = readParsedCache(context, parsedKey);
            if (cachedResult != null) {
                cachedResult.usedCache = true;
                return cachedResult;
            }
        }
        Map<String, Item> unique = new LinkedHashMap<>();
        {
            try {
                String html = cachedText(context, host, path, forceRefresh,
                        () -> AfishaDnsResolver.get(host, path, "Accept", "text/html,application/xhtml+xml"));
                List<Item> parsed = kind == 1
                        ? parseKogdaseriiPremieres(html, path)
                        : parseCalendar(html, path);
                for (Item item : parsed) {
                    if (!inMonth(item.date, year, month)) continue;
                    String key = item.date + "|" + (item.series ? "s|" : "m|")
                            + item.title.toLowerCase(Locale.ROOT) + "|" + item.episode;
                    if (!unique.containsKey(key)) unique.put(key, item);
                }
                if (isCached(context, host, path)) result.usedCache = true;
            } catch (Exception e) {
                result.errors.add((kind == 1 ? "Когда серии " : "ВЫШЛО ") + path + ": " + shortError(e));
            }
        }
        result.items.addAll(unique.values());
        result.items.sort((a, b) -> a.date.compareTo(b.date));
        if (result.errors.isEmpty()) writeParsedCache(context, parsedKey, result);
        return result;
    }

    private static Result readParsedCache(Context context, String key) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = prefs.getString(key, null);
            if (json == null || json.isEmpty()) return null;
            JSONArray array = new JSONArray(json);
            Result result = new Result();
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                Item item = new Item();
                item.title = o.optString("title", "");
                item.date = o.optString("date", "");
                item.url = o.optString("url", "");
                item.poster = o.optString("poster", "");
                item.description = o.optString("description", "");
                item.source = o.optString("source", "ВЫШЛО");
                item.sourceUrl = o.optString("sourceUrl", "");
                item.uid = o.optString("uid", "");
                item.country = o.optString("country", "");
                item.series = o.optBoolean("series", false);
                item.season = o.optInt("season", 0);
                item.episode = o.optInt("episode", 0);
                result.items.add(item);
            }
            return result;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeParsedCache(Context context, String key, Result result) {
        try {
            JSONArray array = new JSONArray();
            for (Item item : result.items) {
                JSONObject o = new JSONObject();
                o.put("title", item.title);
                o.put("date", item.date);
                o.put("url", item.url);
                o.put("poster", item.poster);
                o.put("description", item.description);
                o.put("source", item.source);
                o.put("sourceUrl", item.sourceUrl);
                o.put("uid", item.uid);
                o.put("country", item.country);
                o.put("series", item.series);
                o.put("season", item.season);
                o.put("episode", item.episode);
                array.put(o);
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(key, array.toString()).apply();
        } catch (Exception ignored) { }
    }

    private interface Loader { String load() throws Exception; }

    private static String cachedText(Context context, String path, boolean forceRefresh, Loader loader) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = "html:" + host + ":" + path;
        String cached = prefs.getString(key, null);
        long time = prefs.getLong(key + ":time", 0L);
        if (!forceRefresh && cached != null && !cached.isEmpty() && System.currentTimeMillis() - time < CACHE_TTL_MS)
            return cached;
        String fresh = loader.load();
        if (fresh == null || fresh.trim().isEmpty()) {
            if (cached != null && !cached.isEmpty()) return cached;
            throw new java.io.IOException("пустой HTML-ответ");
        }
        prefs.edit().putString(key, fresh).putLong(key + ":time", System.currentTimeMillis()).apply();
        return fresh;
    }

    private static boolean isCached(Context context, String host, String path) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.contains("html:" + host + ":" + path)
                && System.currentTimeMillis() - prefs.getLong("html:" + host + ":" + path + ":time", 0L) < CACHE_TTL_MS;
    }

    private static List<Item> parseKogdaseriiPremieres(String html, String path) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://" + KOGDASERII_HOST);
        for (Element month : doc.select(".ktv-prem-month")) {
            for (Element day : month.select(".ktv-day")) {
                Element dateNode = day.selectFirst(".ktv-day-title");
                if (dateNode == null) continue;
                String date = parseRussianDate(dateNode.text());
                if (date.isEmpty()) continue;
                for (Element card : day.select(".ktv-item")) {
                    Element titleNode = card.selectFirst(".ktv-title");
                    if (titleNode == null) continue;
                    String title = titleNode.text().trim();
                    if (title.isEmpty()) continue;
                    Item item = new Item();
                    item.title = title;
                    item.date = date;
                    item.series = true;
                    Element link = titleNode;
                    item.url = link.absUrl("href");
                    if (item.url.isEmpty()) item.url = "https://" + KOGDASERII_HOST + link.attr("href");
                    item.source = "Когда серии";
                    item.sourceUrl = "https://" + KOGDASERII_HOST + path;
                    item.uid = item.url;
                    Element image = card.selectFirst(".ktv-poster img");
                    if (image != null) item.poster = bestImage(image);
                    Element run = card.selectFirst(".ktv-run");
                    if (run != null) {
                        item.description = run.text().trim();
                        Matcher season = Pattern.compile("(?iu)сезон\\\\s*(\\\\d+)").matcher(item.description);
                        if (season.find()) item.season = parseInt(season.group(1));
                        Matcher episode = Pattern.compile("(?iu)серия\\\\s*(\\\\d+)").matcher(item.description);
                        if (episode.find()) item.episode = parseInt(episode.group(1));
                    }
                    Element meta = card.selectFirst(".ktv-meta:not(.ktv-run)");
                    if (meta != null && !meta.text().trim().isEmpty()) {
                        if (!item.description.isEmpty()) item.description += " · ";
                        item.description += meta.text().trim();
                    }
                    out.add(item);
                }
            }
        }
        return out;
    }

    private static String parseRussianDate(String value) {
        Matcher matcher = Pattern.compile("(?iu)(\\\\d{1,2})\\\\s+(января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря)\\\\s+(20\\\\d{2})").matcher(value);
        if (!matcher.find()) return "";
        String[] months = {"января","февраля","марта","апреля","мая","июня","июля","августа","сентября","октября","ноября","декабря"};
        int month = 0;
        String name = matcher.group(2).toLowerCase(Locale.ROOT);
        for (int i = 0; i < months.length; i++) if (months[i].equals(name)) { month = i + 1; break; }
        int day = parseInt(matcher.group(1));
        int year = parseInt(matcher.group(3));
        if (month == 0 || day < 1 || day > 31 || year < 2000) return "";
        Calendar check = Calendar.getInstance();
        check.setLenient(false);
        try { check.set(year, month - 1, day); check.getTime(); }
        catch (Exception invalid) { return ""; }
        return String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
    }

    private static List<Item> parseCalendar(String html, String path) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://" + HOST);
        int[] pageMonthYear = readMonthYear(doc);
        Calendar today = Calendar.getInstance();
        int pageMonth = pageMonthYear[0] > 0 ? pageMonthYear[0] : today.get(Calendar.MONTH) + 1;
        int pageYear = pageMonthYear[1] > 0 ? pageMonthYear[1] : today.get(Calendar.YEAR);
        boolean episodesPage = path.startsWith("/series/episodes");
        boolean moviesPage = path.contains("kind=movie");
        Elements sections = doc.select("section[data-day], [data-day-section]");
        if (sections.isEmpty()) sections = doc.select("section:has(article a[href])");
        for (Element section : sections) {
            String date = sectionDate(section, pageYear, pageMonth);
            if (date.isEmpty()) continue;
            Elements tiles = section.select("[data-day-item]");
            if (tiles.isEmpty()) tiles = section.select("article a[href]");
            for (Element tile : tiles) {
                Element link = tile.tagName().equals("a") ? tile : tile.selectFirst("article a[href]");
                if (link == null) link = tile.selectFirst("a[href]");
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

    private static String sectionDate(Element section, int fallbackYear, int fallbackMonth) {
        String[] attrs = {"data-date", "datetime", "data-day", "content"};
        for (String attr : attrs) {
            String value = section.attr(attr).trim();
            Matcher full = Pattern.compile("(20\\\\d{2})[-/.](\\\\d{1,2})[-/.](\\\\d{1,2})").matcher(value);
            if (full.find()) return String.format(Locale.ROOT, "%04d-%02d-%02d",
                    parseInt(full.group(1)), parseInt(full.group(2)), parseInt(full.group(3)));
        }
        for (Element dateNode : section.select("[datetime],[data-date]")) {
            String value = dateNode.hasAttr("datetime") ? dateNode.attr("datetime") : dateNode.attr("data-date");
            Matcher full = Pattern.compile("(20\\\\d{2})[-/.](\\\\d{1,2})[-/.](\\\\d{1,2})").matcher(value);
            if (full.find()) return String.format(Locale.ROOT, "%04d-%02d-%02d",
                    parseInt(full.group(1)), parseInt(full.group(2)), parseInt(full.group(3)));
        }
        int day = parseInt(section.attr("data-day"));
        if (day == 0) {
            Element number = section.selectFirst("span.text-3xl");
            if (number == null) number = section.selectFirst("[class*=text-3xl]");
            if (number != null) day = parseInt(number.text());
        }
        if (day < 1 || day > 31) return "";
        Calendar check = Calendar.getInstance();
        check.setLenient(false);
        try { check.set(fallbackYear, fallbackMonth - 1, day); check.getTime(); }
        catch (Exception invalidDate) { return ""; }
        return String.format(Locale.ROOT, "%04d-%02d-%02d", fallbackYear, fallbackMonth, day);
    }

    private static String bestImage(Element image) {
        String[] lazyAttrs = {"data-src", "data-original", "data-lazy-src", "data-image"};
        for (String attr : lazyAttrs) {
            String value = image.attr(attr).trim();
            if (!value.isEmpty() && !value.startsWith("data:image")) {
                String absolute = image.absUrl(attr);
                if (!absolute.isEmpty()) return absolute;
            }
        }
        String srcset = image.hasAttr("data-srcset") ? image.attr("data-srcset") : image.attr("srcset");
        String best = "";
        int bestWidth = -1;
        for (String candidate : srcset.split(",")) {
            String[] parts = candidate.trim().split("\\\\s+");
            if (parts.length == 0 || parts[0].isEmpty()) continue;
            int width = parts.length > 1 && parts[1].endsWith("w")
                    ? parseInt(parts[1].substring(0, parts[1].length() - 1)) : 0;
            if (width > bestWidth) {
                bestWidth = width;
                try { best = new URL(new URL(image.baseUri()), parts[0]).toString(); }
                catch (Exception ignored) { }
            }
        }
        if (!best.isEmpty()) return best;
        String src = image.absUrl("src");
        return src.startsWith("data:image") ? "" : src;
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
