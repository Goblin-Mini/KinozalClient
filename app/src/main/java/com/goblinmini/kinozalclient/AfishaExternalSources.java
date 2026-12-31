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

/**
 * Reads the three explicitly selected Afisha sources:
 * 0 - KinoNews world film premieres
 * 1 - KinoNews series premieres
 * 2 - Kogdaserii episode calendar
 */
final class AfishaExternalSources {
    private static final String PREFS = "afisha_external_html_cache";
    // Snapshot is valid for the whole calendar month. The next refresh
    // becomes eligible automatically on the first day of the next month.
    private static String cachePeriod() {
        Calendar now = Calendar.getInstance();
        return String.format(Locale.ROOT, "%04d-%02d",
                now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1);
    }

    private static final String KINONEWS_HOST = "www.kinonews.ru";
    private static final String KOGDASERII_HOST = "kogdaserii.pro";
    private static final String MOVIES_PATH = "/premiers_world/";
    private static final String SERIES_PATH = "/premiers_serials/";
    private static final String EPISODES_PATH = "/";

    private static final Pattern KINONEWS_DATE = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\.(\\d{1,2})\\.(20\\d{2})(?!\\d)");
    private static final Pattern RUSSIAN_DATE = Pattern.compile(
            "(?iu)(\\d{1,2})\\s+(января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря)\\s+(20\\d{2})");
    private static final Pattern SEASON_NUMBER = Pattern.compile("(?iu)сезон\\s*(\\d+)");
    private static final Pattern EPISODE_NUMBER = Pattern.compile("(?iu)серии?\\s*(\\d+)");
    private static final String[] MONTHS = {
            "январ", "феврал", "март", "апрел", "ма", "июн",
            "июл", "август", "сентябр", "октябр", "ноябр", "декабр"
    };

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
        String genre = "";
        boolean series;
        int season;
        int episode;
        String episodeInfo = "";
    }

    static final class Result {
        final List<Item> items = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        boolean usedCache;
    }

    // Compatibility overload retained for callers outside AfishaPanel.
    static Result loadMonth(Context context, int year, int month) {
        return loadMonth(context, year, month, 0, false);
    }

    static Result loadMonth(Context context, int year, int month, int kind, boolean forceRefresh) {
        Result result = new Result();
        final int sourceKind = kind < 0 || kind > 2 ? 0 : kind;
        final String host = "www.kinoafisha.info";
        final String path;
        if (sourceKind == 2) path = "/series/calendar/" + year + "/"
                + String.format(Locale.ROOT, "%02d", month) + "/";
        else if (sourceKind == 1) path = "/series/calendar/premiere/" + year + "/"
                + String.format(Locale.ROOT, "%02d", month) + "/";
        else {
            int currentYear = Calendar.getInstance().get(Calendar.YEAR);
            path = year < currentYear ? "/releases/archive/" + year + "/" :
                    "/releases/world/" + year + "/";
        }
        final String sourceName = "Киноафиша";
        final String parsedKey = "parsed:kinoafisha:v3:" + sourceKind + ":" + year + ":" + month;

        if (!forceRefresh) {
            Result cached = readParsedCache(context, parsedKey);
            if (cached != null) { cached.usedCache = true; return cached; }
        }
        try {
            int dnsProvider = context.getSharedPreferences("kinozal_settings", Context.MODE_PRIVATE)
                    .getInt("dns_provider", 0);
            String html = cachedText(context, host, path, forceRefresh,
                    () -> AfishaDnsResolver.get(host, path, "Accept",
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                            dnsProvider));
            List<Item> parsed = sourceKind == 0 ? parseKinoafishaMovies(html, path)
                    : parseKinoafishaSeries(html, path, sourceKind == 2);
            Map<String, Item> unique = new LinkedHashMap<>();
            for (Item item : parsed) {
                if (!inMonth(item.date, year, month)) continue;
                // The former source policy excluded Japanese and Chinese releases.
                String country = item.country == null ? "" : item.country.toLowerCase(Locale.ROOT);
                if (country.contains("япони") || country.contains("кита")) continue;
                String key = item.date + "|" + (item.series ? "series|" : "movie|")
                        + normalize(item.title) + "|" + item.season + "|" + item.episode;
                if (!unique.containsKey(key)) unique.put(key, item);
            }
            result.items.addAll(unique.values());
            result.items.sort((a, b) -> a.date.compareTo(b.date));
            if (result.items.isEmpty() && parsed.isEmpty())
                throw new java.io.IOException("структура Киноафиши не распознана");
            writeParsedCache(context, parsedKey, result);
        } catch (Exception e) {
            result.errors.add(sourceName + " " + path + ": " + shortError(e));
            Result stale = readParsedCache(context, parsedKey);
            if (stale != null) {
                stale.usedCache = true;
                stale.errors.addAll(result.errors);
                return stale;
            }
        }
        return result;
    }

    private static List<Item> parseKinoafishaSeries(String html, String path, boolean episodes) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://www.kinoafisha.info" + path);
        for (Element card : doc.select(".seriesList_item")) {
            Element titleNode = card.selectFirst(".seriesList_name");
            Element dateNode = card.selectFirst(".seriesList_date");
            if (titleNode == null || dateNode == null) continue;
            String date = parseRussianDate(dateNode.text());
            String title = clean(titleNode.text());
            if (date.isEmpty() || title.isEmpty()) continue;
            Item item = new Item();
            item.title = title;
            item.date = date;
            item.series = true;
            item.url = titleNode.absUrl("href");
            item.source = "Киноафиша";
            item.sourceUrl = "https://www.kinoafisha.info" + path;
            item.uid = item.url + "|" + date;
            Element img = card.selectFirst(".seriesList_poster img");
            if (img != null) item.poster = bestImage(img);
            Element ep = card.selectFirst(".seriesList_episodes");
            if (ep != null) {
                item.episodeInfo = clean(ep.text());
                Matcher season = SEASON_NUMBER.matcher(item.episodeInfo);
                if (season.find()) item.season = parseInt(season.group(1));
                Matcher episode = EPISODE_NUMBER.matcher(item.episodeInfo);
                if (episode.find()) item.episode = parseInt(episode.group(1));
            }
            Element badge = card.selectFirst(".seriesList_actions");
            if (badge != null) item.description = clean(badge.text());
            out.add(item);
        }
        return out;
    }

    private static List<Item> parseKinoafishaMovies(String html, String path) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://www.kinoafisha.info" + path);
        for (Element card : doc.select(".movieItem")) {
            Element titleNode = card.selectFirst(".movieItem_title");
            if (titleNode == null) continue;
            Element list = card.parent();
            String date = "";
            if (list != null) {
                for (Element sibling = card.previousElementSibling(); sibling != null;
                     sibling = sibling.previousElementSibling()) {
                    if (sibling.hasClass("movieList_title")) {
                        date = parseRussianDate(sibling.text());
                        break;
                    }
                }
            }
            if (date.isEmpty()) continue;
            Item item = new Item();
            item.title = clean(titleNode.text());
            item.date = date;
            item.url = titleNode.absUrl("href");
            item.series = false;
            item.source = "Киноафиша";
            item.sourceUrl = "https://www.kinoafisha.info" + path;
            item.uid = item.url;
            Element image = card.selectFirst(".movieItem_poster img");
            if (image != null) item.poster = bestImage(image);
            Element yearCountry = card.selectFirst(".movieItem_year");
            if (yearCountry != null) {
                String value = clean(yearCountry.text());
                item.description = value.replaceFirst(",?\\s*[^,]+$", "").trim();
                item.country = value.replaceFirst("^\\d{4},?\\s*", "");
            }
            Element genre = card.selectFirst(".movieItem_genres");
            if (genre != null) item.genre = clean(genre.text());
            if (!item.title.isEmpty()) out.add(item);
        }
        return out;
    }

    private static Result readParsedCache(Context context, String key) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = prefs.getString(key, null);
            if (json == null || json.isEmpty()) return null;
            // Parsed snapshots are keyed by source/year/month and remain reusable
            // across New Year. Refresh is explicit via the Update button.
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
                item.source = o.optString("source", "");
                item.sourceUrl = o.optString("sourceUrl", "");
                item.uid = o.optString("uid", "");
                item.country = o.optString("country", "");
                item.genre = o.optString("genre", "");
                item.series = o.optBoolean("series", false);
                item.season = o.optInt("season", 0);
                item.episode = o.optInt("episode", 0);
                item.episodeInfo = o.optString("episodeInfo", "");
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
                o.put("genre", item.genre);
                o.put("series", item.series);
                o.put("season", item.season);
                o.put("episode", item.episode);
                o.put("episodeInfo", item.episodeInfo);
                array.put(o);
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(key, array.toString())
                    .putString(key + ":period", cachePeriod()).apply();
        } catch (Exception ignored) { }
    }

    private interface Loader { String load() throws Exception; }

    private static String cachedText(Context context, String host, String path,
                                     boolean forceRefresh, Loader loader) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = "html:" + host + ":" + path;
        String cached = prefs.getString(key, null);
        String savedPeriod = prefs.getString(key + ":period", "");
        if (!forceRefresh && cached != null && !cached.isEmpty()) return cached;

        String fresh = loader.load();
        if (fresh == null || fresh.trim().isEmpty()) {
            if (cached != null && !cached.isEmpty()) return cached;
            throw new java.io.IOException("пустой HTML-ответ");
        }
        prefs.edit().putString(key, fresh)
                .putString(key + ":period", cachePeriod()).apply();
        return fresh;
    }

    /**
     * KinoNews premiere lists use detail links such as /movie_369885/verity.
     * Date and descriptive fields are read from the nearest enclosing release row.
     */
    private static List<Item> parseKinoNews(String html, String path, boolean series) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://" + KINONEWS_HOST + path);
        Elements links = doc.select(
                "a[href*='movie_'], a[href*='serial_'], a[href*='series_'], a[href*='tvshow_']");
        java.util.Set<String> seenUrls = new java.util.HashSet<>();
        for (Element link : links) {
            String href = link.absUrl("href");
            if (href.isEmpty() || seenUrls.contains(href)) continue;

            Element card = nearestDateContainer(link);
            if (card == null) continue;
            String cardText = clean(card.text());
            String date = parseKinoNewsDate(cardText);
            if (date.isEmpty()) continue;

            String title = clean(link.text());
            // Poster-caption links are not separate premiere records.
            if (title.matches("(?iu)^постер\\s+к\\s+.*")) title = "";
            if (isGenericImageLabel(title)) title = "";
            Element image = link.selectFirst("img");
            if (title.isEmpty() && image != null) {
                String alt = clean(image.attr("alt"));
                if (!isGenericImageLabel(alt)) title = alt;
            }
            if (title.isEmpty()) {
                // Some layouts put the poster and title in separate links.
                Elements relatedLinks = card.select(
                        "a[href*='movie_'], a[href*='serial_'], a[href*='series_'], a[href*='tvshow_']");
                for (Element related : relatedLinks) {
                    String candidate = clean(related.text());
                    if (!candidate.isEmpty() && !isGenericImageLabel(candidate)) {
                        title = candidate;
                        break;
                    }
                }
            }
            if (title.isEmpty()) {
                Element heading = card.selectFirst("h1,h2,h3,h4,.title,.name");
                if (heading != null) title = clean(heading.text());
            }
            if (title.isEmpty() || title.length() > 180) continue;
            if (title.matches("(?iu)^постер\\s+к\\s+.*")) continue;

            Item item = new Item();
            item.title = title;
            item.date = date;
            item.series = series;
            item.url = href;
            item.source = "KinoNews";
            item.sourceUrl = "https://" + KINONEWS_HOST + path;
            item.uid = href;
            seenUrls.add(href);
            if (image == null) image = card.selectFirst("img");
            if (image != null) item.poster = bestImage(image);

            item.country = field(cardText, "Страна");
            String genre = field(cardText, "Жанр");
            String director = field(cardText, "Режиссер");
            if (!item.country.isEmpty()) item.description = "Страна: " + item.country;
            if (!genre.isEmpty()) item.description = append(item.description, "Жанр: " + genre);
            if (!director.isEmpty()) item.description = append(item.description, "Режиссер: " + director);
            out.add(item);
        }
        return out;
    }

    private static boolean isGenericImageLabel(String value) {
        String normalized = clean(value).toLowerCase(Locale.ROOT);
        return normalized.isEmpty() || "image".equals(normalized)
                || "img".equals(normalized) || "постер".equals(normalized)
                || "изображение".equals(normalized);
    }

    private static Element nearestDateContainer(Element link) {
        Element current = link;
        for (int depth = 0; current != null && depth < 8; depth++, current = current.parent()) {
            String text = current.text();
            if (text.length() > 2400) continue;
            if (KINONEWS_DATE.matcher(text).find()) return current;
        }
        return null;
    }

    private static String parseKinoNewsDate(String text) {
        Matcher matcher = KINONEWS_DATE.matcher(text == null ? "" : text);
        if (!matcher.find()) return "";
        int day = parseInt(matcher.group(1));
        int month = parseInt(matcher.group(2));
        int year = parseInt(matcher.group(3));
        if (month < 1 || month > 12 || day < 1 || day > 31) return "";
        Calendar check = Calendar.getInstance();
        check.setLenient(false);
        try {
            check.clear();
            check.set(year, month - 1, day);
            check.getTime();
        } catch (Exception invalid) {
            return "";
        }
        return String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
    }

    /**
     * Kogdaserii home page is the episode calendar. It shares .ktv-day,
     * .ktv-day-title, .ktv-item, .ktv-title, .ktv-poster and .ktv-run
     * with the saved premieres page, but is read from the home URL, not /premieres.html.
     */
    private static List<Item> parseKogdaseriiEpisodes(String html) {
        List<Item> out = new ArrayList<>();
        Document doc = Jsoup.parse(html, "https://" + KOGDASERII_HOST + "/");
        for (Element day : doc.select(".ktv-day")) {
            Element dateNode = day.selectFirst(".ktv-day-title");
            if (dateNode == null) continue;
            String date = parseRussianDate(dateNode.text());
            if (date.isEmpty()) continue;

            for (Element card : day.select(".ktv-item")) {
                Element titleNode = card.selectFirst(".ktv-title");
                if (titleNode == null) continue;
                String title = clean(titleNode.text());
                if (title.isEmpty()) continue;

                Item item = new Item();
                item.title = title;
                item.date = date;
                item.series = true;
                item.url = titleNode.absUrl("href");
                if (item.url.isEmpty()) {
                    Element link = card.selectFirst("a[href]");
                    if (link != null) item.url = link.absUrl("href");
                }
                item.source = "Когда серии";
                item.sourceUrl = "https://" + KOGDASERII_HOST + "/";
                item.uid = item.url.isEmpty() ? date + "|" + title : item.url + "|" + date;

                Element poster = card.selectFirst(".ktv-poster img");
                if (poster != null) item.poster = bestImage(poster);

                Element run = card.selectFirst(".ktv-run");
                if (run != null) {
                    item.episodeInfo = clean(run.text());
                    Matcher season = SEASON_NUMBER.matcher(item.episodeInfo);
                    if (season.find()) item.season = parseInt(season.group(1));
                    Matcher episode = EPISODE_NUMBER.matcher(item.episodeInfo);
                    if (episode.find()) item.episode = parseInt(episode.group(1));
                }
                Element meta = card.selectFirst(".ktv-meta:not(.ktv-run)");
                if (meta != null && !clean(meta.text()).isEmpty()) {
                    item.description = append(item.description, clean(meta.text()));
                }
                Element status = card.selectFirst(".ktv-status,.ktv-badge,.ktv-state");
                if (status != null && !clean(status.text()).isEmpty()) {
                    item.description = append(item.description, clean(status.text()));
                }
                out.add(item);
            }
        }
        return out;
    }

    private static String parseRussianDate(String value) {
        Matcher matcher = RUSSIAN_DATE.matcher(value == null ? "" : value);
        if (!matcher.find()) return "";
        String monthName = matcher.group(2).toLowerCase(Locale.ROOT);
        int month = 0;
        String[] names = {"января","февраля","марта","апреля","мая","июня",
                "июля","августа","сентября","октября","ноября","декабря"};
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(monthName)) { month = i + 1; break; }
        }
        int day = parseInt(matcher.group(1));
        int year = parseInt(matcher.group(3));
        if (month == 0 || day < 1 || day > 31) return "";
        Calendar check = Calendar.getInstance();
        check.setLenient(false);
        try {
            check.clear();
            check.set(year, month - 1, day);
            check.getTime();
        } catch (Exception invalid) {
            return "";
        }
        return String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
    }

    private static String bestImage(Element image) {
        // Compare both responsive sets: some pages put the thumbnail in srcset
        // and the full-size poster in data-srcset (or vice versa).
        String best = "";
        int bestWidth = -1;
        String[] responsiveSets = {image.attr("srcset"), image.attr("data-srcset")};
        for (String srcset : responsiveSets) {
            for (String candidate : srcset.split(",")) {
                String[] parts = candidate.trim().split("\\s+");
                if (parts.length == 0 || parts[0].isEmpty()) continue;
                int width = parts.length > 1 && parts[1].endsWith("w")
                        ? parseInt(parts[1].substring(0, parts[1].length() - 1))
                        : parts.length > 1 && parts[1].endsWith("x")
                        ? parseInt(parts[1].substring(0, parts[1].length() - 1)) * 1000 : 0;
                if (width > bestWidth) {
                    try {
                        best = new URL(new URL(image.baseUri()), parts[0]).toString();
                        bestWidth = width;
                    } catch (Exception ignored) { }
                }
            }
        }
        if (!best.isEmpty()) return best;
        String[] attrs = {"data-original", "data-original-src", "data-full", "data-large",
                "data-zoom-image", "data-image", "data-lazy-src", "data-src"};
        for (String attr : attrs) {
            String value = image.attr(attr).trim();
            if (!value.isEmpty() && !value.startsWith("data:image")) {
                String absolute = image.absUrl(attr);
                if (!absolute.isEmpty()) return absolute;
                try { return new URL(new URL(image.baseUri()), value).toString(); }
                catch (Exception ignored) { }
            }
        }
        String src = image.absUrl("src");
        if (src.isEmpty()) {
            String raw = image.attr("src");
            try { if (!raw.isEmpty()) src = new URL(new URL(image.baseUri()), raw).toString(); }
            catch (Exception ignored) { }
        }
        return src.startsWith("data:image") ? "" : src;
    }

    private static String field(String text, String label) {
        String[] labels = {"Страна", "Жанр", "Режиссер", "Режиссёр", "В главных ролях",
                "Продолжительность", "Премьера", "Рейтинг"};
        StringBuilder next = new StringBuilder();
        for (String value : labels) {
            if (!value.equalsIgnoreCase(label)) {
                if (next.length() > 0) next.append("|");
                next.append(Pattern.quote(value));
            }
        }
        Pattern pattern = Pattern.compile("(?iu)" + Pattern.quote(label)
                + "\\s*:\\s*(.+?)(?=\\s+(?:" + next + ")\\s*:|$)");
        Matcher matcher = pattern.matcher(text == null ? "" : text);
        return matcher.find() ? clean(matcher.group(1)) : "";
    }

    private static String append(String first, String second) {
        if (second == null || second.trim().isEmpty()) return first == null ? "" : first;
        if (first == null || first.trim().isEmpty()) return second.trim();
        return first + " · " + second.trim();
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\u00a0', ' ')
                .replaceAll("\\s+", " ").trim();
    }

    private static String normalize(String value) {
        return clean(value).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static boolean inMonth(String date, int year, int month) {
        return date != null && date.startsWith(String.format(Locale.ROOT, "%04d-%02d-", year, month));
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value.trim()); }
        catch (Exception ignored) { return 0; }
    }

    private static String shortError(Exception e) {
        String value = e.getMessage();
        if (value == null || value.trim().isEmpty()) value = e.getClass().getSimpleName();
        return value.length() > 130 ? value.substring(0, 130) : value;
    }
}
