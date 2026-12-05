package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Native Android TV Afisha calendar. */
public final class AfishaActivity extends Activity {
    private static final int BG = Color.rgb(16, 19, 23);
    private static final int PANEL = Color.rgb(29, 34, 40);
    private static final int GOLD = Color.rgb(238, 190, 83);
    private static final int MUTED = Color.rgb(160, 169, 178);
    private static final String TMDB_HOST = "api.themoviedb.org";
    private static final String TVDB_HOST = "api4.thetvdb.com";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(3);
    private final List<Release> releases = new ArrayList<>();
    private LinearLayout cards;
    private TextView status;
    private Spinner yearSpinner, monthSpinner;
    private Button allButton, seriesButton, moviesButton;
    private Button previousDayButton, nextDayButton, chooseDateButton;
    private int selectedDay = 0;
    private int selectedYear, selectedMonth, selectedFilter;
    private int requestGeneration;
    private String tmdbKey = "", tvdbKey = "", tvdbPin = "";
    private String tvdbToken = "";

    private static final class Release {
        String title, originalTitle, date, poster, backdrop, overview, source;
        String episodeTitle = "", searchTitle = "";
        boolean series;
        int id, seasonNumber, episodeNumber;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!PlusAccess.hasFeature(this, "afisha")) {
            Toast.makeText(this, "Афиша доступна в Kinozal Plus", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        String[] keys = AfishaApiSettings.load(this);
        tmdbKey = keys[0];
        tvdbKey = keys[1];
        tvdbPin = keys.length > 2 ? keys[2] : "";
        selectedYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        selectedMonth = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1;
        buildUi();
        loadCalendar();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!PlusAccess.hasFeature(this, "afisha")) {
            Toast.makeText(this, "Доступ к Афише по Kinozal Plus не активен", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + .5f);
    }

    private GradientDrawable bg(int color, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(9));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private Button makeButton(String value) {
        Button b = new Button(this);
        b.setText(value);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(GOLD);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setFocusable(true);
        b.setBackground(bg(PANEL, 0));
        b.setOnFocusChangeListener((v, focus) -> v.setBackground(bg(
                focus ? Color.rgb(62, 69, 75) : PANEL, focus ? GOLD : 0)));
        return b;
    }

    private void buildUi() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22), dp(16), dp(22), dp(12));
        page.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("Афиша премьер", 25, GOLD, true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button back = makeButton("Назад");
        header.addView(back, new LinearLayout.LayoutParams(dp(116), dp(44)));
        back.setOnClickListener(v -> finish());
        page.addView(header, new LinearLayout.LayoutParams(-1, dp(52)));

        LinearLayout filters = new LinearLayout(this);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        filters.setPadding(0, dp(10), 0, dp(10));
        yearSpinner = new Spinner(this);
        monthSpinner = new Spinner(this);
        ArrayList<String> years = new ArrayList<>();
        for (int y = selectedYear - 5; y <= selectedYear + 5; y++) years.add(String.valueOf(y));
        ArrayAdapter<String> yearAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, years);
        yearSpinner.setAdapter(yearAdapter);
        yearSpinner.setSelection(years.indexOf(String.valueOf(selectedYear)));
        String[] months = {"Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
                "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь"};
        monthSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, months));
        monthSpinner.setSelection(selectedMonth - 1);
        filters.addView(yearSpinner, new LinearLayout.LayoutParams(dp(120), dp(48)));
        filters.addView(monthSpinner, new LinearLayout.LayoutParams(dp(160), dp(48)));
        View gap = new View(this);
        filters.addView(gap, new LinearLayout.LayoutParams(dp(14), 1));
        allButton = makeButton("Все");
        seriesButton = makeButton("Сериалы");
        moviesButton = makeButton("Фильмы");
        filters.addView(allButton, new LinearLayout.LayoutParams(dp(90), dp(44)));
        filters.addView(seriesButton, new LinearLayout.LayoutParams(dp(112), dp(44)));
        filters.addView(moviesButton, new LinearLayout.LayoutParams(dp(100), dp(44)));
        page.addView(filters, new LinearLayout.LayoutParams(-1, dp(62)));

        LinearLayout dateNavigation = new LinearLayout(this);
        dateNavigation.setGravity(Gravity.CENTER_VERTICAL);
        dateNavigation.setPadding(0, 0, 0, dp(8));
        previousDayButton = makeButton("‹");
        nextDayButton = makeButton("›");
        chooseDateButton = makeButton("Весь месяц · выбрать дату");
        dateNavigation.addView(previousDayButton, new LinearLayout.LayoutParams(dp(54), dp(42)));
        LinearLayout.LayoutParams dateButtonParams = new LinearLayout.LayoutParams(dp(250), dp(42));
        dateButtonParams.leftMargin = dp(8); dateButtonParams.rightMargin = dp(8);
        dateNavigation.addView(chooseDateButton, dateButtonParams);
        dateNavigation.addView(nextDayButton, new LinearLayout.LayoutParams(dp(54), dp(42)));
        page.addView(dateNavigation, new LinearLayout.LayoutParams(-1, dp(50)));

        status = label("Загрузка афиши…", 14, MUTED, false);
        status.setPadding(dp(4), dp(4), 0, dp(8));
        page.addView(status, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(cards, new ScrollView.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView attribution = label("Данные предоставлены TMDB и TheTVDB. This product uses the TMDB API but is not endorsed or certified by TMDB. Metadata provided by TheTVDB.",
                10, MUTED, false);
        attribution.setPadding(dp(3), dp(8), 0, 0);
        attribution.setOnClickListener(v -> startActivity(new android.content.Intent(
                android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://thetvdb.com"))));
        page.addView(attribution);
        setContentView(page);

        yearSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                int y = Integer.parseInt(yearSpinner.getSelectedItem().toString());
                if (y != selectedYear) { selectedYear = y; loadCalendar(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        monthSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (selectedMonth != pos + 1) { selectedMonth = pos + 1; loadCalendar(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        allButton.setOnClickListener(v -> setFilter(0));
        seriesButton.setOnClickListener(v -> setFilter(1));
        moviesButton.setOnClickListener(v -> setFilter(2));
        previousDayButton.setOnClickListener(v -> shiftDay(-1));
        nextDayButton.setOnClickListener(v -> shiftDay(1));
        chooseDateButton.setOnClickListener(v -> showDatePicker());
        updateFilterButtons();
        updateDateNavigation();
    }

    private void updateDateNavigation() {
        chooseDateButton.setText(selectedDay == 0 ? "Весь месяц · выбрать дату"
                : String.format(Locale.ROOT, "%02d.%02d.%04d", selectedDay, selectedMonth, selectedYear));
    }

    private void shiftDay(int delta) {
        java.util.Calendar date = java.util.Calendar.getInstance();
        date.set(selectedYear, selectedMonth - 1, selectedDay == 0 ? 1 : selectedDay);
        date.add(java.util.Calendar.DAY_OF_MONTH, delta);
        selectedYear = date.get(java.util.Calendar.YEAR);
        selectedMonth = date.get(java.util.Calendar.MONTH) + 1;
        selectedDay = date.get(java.util.Calendar.DAY_OF_MONTH);
        syncMonthSpinners(); updateDateNavigation(); loadCalendar();
    }

    private void showDatePicker() {
        java.util.Calendar initial = java.util.Calendar.getInstance();
        initial.set(selectedYear, selectedMonth - 1, selectedDay == 0 ? 1 : selectedDay);
        DatePickerDialog picker = new DatePickerDialog(this, (view, year, month, day) -> {
            selectedYear = year; selectedMonth = month + 1; selectedDay = day;
            syncMonthSpinners(); updateDateNavigation(); loadCalendar();
        }, initial.get(java.util.Calendar.YEAR), initial.get(java.util.Calendar.MONTH),
                initial.get(java.util.Calendar.DAY_OF_MONTH));
        picker.setButton(DatePickerDialog.BUTTON_NEUTRAL, "Весь месяц", (dialog, which) -> {
            selectedDay = 0; updateDateNavigation(); loadCalendar();
        });
        picker.show();
    }

    private void syncMonthSpinners() {
        if (yearSpinner != null) {
            String year = String.valueOf(selectedYear);
            int index = ((ArrayAdapter<String>) yearSpinner.getAdapter()).getPosition(year);
            if (index >= 0) yearSpinner.setSelection(index);
        }
        if (monthSpinner != null) monthSpinner.setSelection(selectedMonth - 1);
    }

    private void setFilter(int value) {
        if (selectedFilter == value) return;
        selectedFilter = value;
        updateFilterButtons();
        render();
    }

    private void updateFilterButtons() {
        Button[] buttons = {allButton, seriesButton, moviesButton};
        for (int i = 0; i < buttons.length; i++) {
            boolean selected = selectedFilter == i;
            buttons[i].setTextColor(selected ? BG : GOLD);
            buttons[i].setBackground(bg(selected ? GOLD : PANEL, selected ? GOLD : 0));
        }
    }

    private void loadCalendar() {
        final int generation = ++requestGeneration;
        status.setText("Загрузка премьер за " + String.format(Locale.ROOT, "%02d.%04d", selectedMonth, selectedYear) + "…");
        cards.removeAllViews();
        if (tmdbKey.trim().isEmpty() && tvdbKey.trim().isEmpty()) {
            status.setText("Добавьте API-ключ TMDB или TheTVDB в Настройки → Афиша и API.");
            Button settings = makeButton("Как добавить ключи");
            cards.addView(settings, new LinearLayout.LayoutParams(dp(230), dp(48)));
            settings.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("Ключи API")
                    .setMessage("Для календаря премьер фильмов и дат выхода отдельных серий необходим TMDB API key. Сохраните его в Настройки → Афиша и API.")
                    .setPositiveButton("Понятно", null).show());
            return;
        }
        final int year = selectedYear, month = selectedMonth;
        worker.execute(() -> {
            List<Release> loaded = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            if (!tmdbKey.trim().isEmpty()) {
                try { loaded.addAll(loadTmdb(year, month)); }
                catch (Exception e) { errors.add("TMDB: " + friendly(e)); }
            }
            // TheTVDB's legacy series filter returns first-air dates, not episode air dates.
            // Do not mix those misleading entries into the episode calendar.
            Collections.sort(loaded, Comparator.comparing((Release item) -> item.date == null ? "9999" : item.date));
            runOnUiThread(() -> {
                if (isFinishing() || generation != requestGeneration) return;
                releases.clear();
                releases.addAll(dedupe(loaded));
                if (selectedDay > 0) {
                    String selectedDate = String.format(Locale.ROOT, "%04d-%02d-%02d",
                            selectedYear, selectedMonth, selectedDay);
                    java.util.Iterator<Release> dateIterator = releases.iterator();
                    while (dateIterator.hasNext()) {
                        if (!selectedDate.equals(dateIterator.next().date)) dateIterator.remove();
                    }
                }
                if (releases.isEmpty()) {
                    status.setText(errors.isEmpty() ? "Премьер и новых серий за выбранный месяц не найдено."
                            : "Не удалось загрузить данные. " + errors.get(0));
                } else {
                    status.setText("Найдено премьер и новых серий: " + releases.size()
                            + (selectedDay > 0 ? " за " + String.format(Locale.ROOT, "%02d.%02d.%04d",
                                    selectedDay, selectedMonth, selectedYear) : " за месяц")
                            + (errors.isEmpty() ? "" : " • часть источников недоступна"));
                    render();
                }
            });
        });
    }

    private List<Release> loadTmdb(int year, int month) throws Exception {
        String from = String.format(Locale.ROOT, "%04d-%02d-01", year, month);
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(year, month - 1, 1);
        int days = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH);
        String to = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, days);
        String query = "api_key=" + enc(tmdbKey.trim()) + "&language=ru-RU&include_adult=false";
        List<Release> result = new ArrayList<>();
        for (int page = 1; page <= 10; page++) {
            String moviePath = "/3/discover/movie?" + query + "&page=" + page
                    + "&sort_by=primary_release_date.asc&primary_release_date.gte=" + from
                    + "&primary_release_date.lte=" + to;
            JSONObject movies = new JSONObject(AfishaDnsResolver.get(TMDB_HOST, moviePath, null, null));
            appendTmdb(result, movies.optJSONArray("results"), false);
            if (page >= movies.optInt("total_pages", 1)) break;
        }
        // Resolve candidate series concurrently. Previously every show and every
        // season was requested serially, making a busy month take several minutes.
        List<JSONObject> candidates = new ArrayList<>();
        for (int page = 1; page <= 10 && candidates.size() < 40; page++) {
            String tvPath = "/3/discover/tv?" + query + "&page=" + page
                    + "&sort_by=first_air_date.asc&air_date.gte=" + from + "&air_date.lte=" + to;
            JSONObject tv = new JSONObject(AfishaDnsResolver.get(TMDB_HOST, tvPath, null, null));
            JSONArray rows = tv.optJSONArray("results");
            if (rows != null) for (int i = 0; i < rows.length() && candidates.size() < 40; i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && row.optInt("id") > 0 && isRussianTitle(row.optString("name", ""))) {
                    candidates.add(row);
                }
            }
            if (page >= tv.optInt("total_pages", 1)) break;
        }
        ExecutorService showWorkers = Executors.newFixedThreadPool(6);
        try {
            List<Future<List<Release>>> tasks = new ArrayList<>();
            for (JSONObject candidate : candidates) {
                tasks.add(showWorkers.submit(() -> {
                    List<Release> showReleases = new ArrayList<>();
                    appendTmdbEpisodes(showReleases, candidate, from, to, year, query);
                    return showReleases;
                }));
            }
            for (Future<List<Release>> task : tasks) {
                try {
                    result.addAll(task.get());
                } catch (Exception ignored) {
                    // One unavailable series must not cancel the rest of the calendar.
                }
            }
        } finally {
            showWorkers.shutdownNow();
        }
        return result;
    }

    private void appendTmdbEpisodes(List<Release> out, JSONObject discovery, String from, String to, int year, String query) throws Exception {
        int showId = discovery.optInt("id");
        JSONObject details = new JSONObject(AfishaDnsResolver.get(TMDB_HOST, "/3/tv/" + showId + "?" + query, null, null));
        String showTitle = details.optString("name", discovery.optString("name", "")).trim();
        if (!isRussianTitle(showTitle)) return;
        String original = details.optString("original_name", "");
        String poster = details.optString("poster_path", discovery.optString("poster_path", ""));
        String backdrop = details.optString("backdrop_path", discovery.optString("backdrop_path", ""));
        String overview = details.optString("overview", discovery.optString("overview", ""));
        JSONArray seasons = details.optJSONArray("seasons");
        if (seasons == null) return;
        for (int s = 0; s < seasons.length(); s++) {
            JSONObject season = seasons.optJSONObject(s);
            if (season == null) continue;
            int seasonNumber = season.optInt("season_number", -1);
            if (seasonNumber <= 0) continue;
            String seasonDate = season.optString("air_date", "");
            if (seasonDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
                int seasonYear = Integer.parseInt(seasonDate.substring(0, 4));
                if (seasonYear < year - 1 || seasonYear > year + 1) continue;
            }
            JSONObject seasonData = new JSONObject(AfishaDnsResolver.get(TMDB_HOST, "/3/tv/" + showId + "/season/" + seasonNumber + "?" + query, null, null));
            JSONArray episodes = seasonData.optJSONArray("episodes");
            if (episodes == null) continue;
            for (int e = 0; e < episodes.length(); e++) {
                JSONObject episode = episodes.optJSONObject(e);
                if (episode == null) continue;
                String airDate = episode.optString("air_date", "");
                if (airDate.compareTo(from) < 0 || airDate.compareTo(to) > 0) continue;
                Release item = new Release();
                item.id = showId; item.series = true; item.title = showTitle; item.originalTitle = original;
                item.searchTitle = resolveTrackerSearchTitle(true, showId, original, showTitle, query); item.date = airDate; item.poster = poster; item.backdrop = backdrop;
                item.overview = episode.optString("overview", "");
                if (item.overview.trim().isEmpty()) item.overview = overview;
                item.source = "TMDB"; item.seasonNumber = seasonNumber; item.episodeNumber = episode.optInt("episode_number");
                String episodeName = episode.optString("name", "").trim();
                item.episodeTitle = isRussianTitle(episodeName) ? episodeName : "";
                out.add(item);
            }
        }
    }
    private void appendTmdb(List<Release> out, JSONArray rows, boolean series) throws Exception {
        if (rows == null) return;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            Release item = new Release();
            item.id = row.optInt("id");
            item.series = series;
            item.title = row.optString(series ? "name" : "title", "").trim();
            item.originalTitle = row.optString(series ? "original_name" : "original_title", "");
            item.searchTitle = preferredSearchTitle(item.originalTitle, item.title);
            item.date = row.optString(series ? "first_air_date" : "release_date", "");
            item.poster = row.optString("poster_path", "");
            item.backdrop = row.optString("backdrop_path", "");
            item.overview = row.optString("overview", "");
            item.source = "TMDB";
            if (!series && isRussianTitle(item.title) && item.date.matches("\\d{4}-\\d{2}-\\d{2}")) {
                item.searchTitle = resolveTrackerSearchTitle(false, item.id, item.originalTitle, item.title,
                        "api_key=" + enc(tmdbKey.trim()) + "&language=ru-RU&include_adult=false");
                out.add(item);
            }
        }
    }
    private List<Release> loadTvdb(int year, int month) throws Exception {
        if (tvdbToken.isEmpty()) {
            JSONObject login = new JSONObject();
            login.put("apikey", tvdbKey.trim());
            if (!tvdbPin.trim().isEmpty()) login.put("pin", tvdbPin.trim());
            JSONObject response = new JSONObject(AfishaDnsResolver.post(TVDB_HOST, "/v4/login", login.toString()));
            tvdbToken = response.optJSONObject("data") == null ? ""
                    : response.optJSONObject("data").optString("token", "");
            if (tvdbToken.isEmpty()) throw new java.io.IOException("TheTVDB не выдал токен авторизации");
        }
        String path = "/v4/series/filter?year=" + year
                + "&country=usa&lang=rus&sort=firstAired&sortType=asc";
        JSONObject response = new JSONObject(AfishaDnsResolver.get(TVDB_HOST, path,
                "Authorization", "Bearer " + tvdbToken));
        JSONArray rows = response.optJSONArray("data");
        List<Release> result = new ArrayList<>();
        if (rows == null) return result;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String date = row.optString("firstAired", "");
            if (!date.matches("\\d{4}-\\d{2}-\\d{2}") || Integer.parseInt(date.substring(5, 7)) != month) continue;
            Release item = new Release();
            item.id = row.optInt("id");
            item.series = true;
            item.title = row.optString("name", "").trim();
            item.originalTitle = row.optString("originalName", "");
            item.date = date;
            item.poster = row.optString("image", "");
            item.source = "TheTVDB";
            if (isRussianTitle(item.title)) result.add(item);
        }
        return result;
    }

    // Use the English/original title whenever available. If TMDB's original title
    // is non-Latin, look for an English alternative title before falling back to Russian.
    private String resolveTrackerSearchTitle(boolean series, int id, String originalTitle,
                                               String russianTitle, String query) throws Exception {
        if (containsLatinLetters(originalTitle)) return originalTitle.trim();
        if (id > 0) {
            String endpoint = series ? "/3/tv/" + id + "/alternative_titles?"
                    : "/3/movie/" + id + "/alternative_titles?";
            JSONObject response = new JSONObject(AfishaDnsResolver.get(TMDB_HOST, endpoint + query, null, null));
            JSONArray titles = response.optJSONArray(series ? "results" : "titles");
            if (titles != null) {
                for (int i = 0; i < titles.length(); i++) {
                    JSONObject candidate = titles.optJSONObject(i);
                    if (candidate == null) continue;
                    String country = candidate.optString(series ? "iso_3166_1" : "iso_3166_1", "");
                    String title = candidate.optString("title", "").trim();
                    if ("US".equalsIgnoreCase(country) && containsLatinLetters(title)) return title;
                }
                for (int i = 0; i < titles.length(); i++) {
                    JSONObject candidate = titles.optJSONObject(i);
                    if (candidate == null) continue;
                    String title = candidate.optString("title", "").trim();
                    if (containsLatinLetters(title)) return title;
                }
            }
        }
        return russianTitle;
    }

    private String preferredSearchTitle(String originalTitle, String russianTitle) {
        return containsLatinLetters(originalTitle) ? originalTitle.trim() : russianTitle;
    }

    private boolean containsLatinLetters(String value) {
        if (value == null || value.trim().isEmpty()) return false;
        for (int offset = 0; offset < value.length();) {
            int cp = value.codePointAt(offset);
            offset += Character.charCount(cp);
            if (Character.isLetter(cp)
                    && Character.UnicodeBlock.of(cp) == Character.UnicodeBlock.BASIC_LATIN) return true;
        }
        return false;
    }

    private boolean isRussianTitle(String title) {
        if (title == null || title.trim().isEmpty()) return false;
        boolean hasCyrillic = false;
        for (int offset = 0; offset < title.length();) {
            int cp = title.codePointAt(offset); offset += Character.charCount(cp);
            Character.UnicodeBlock block = Character.UnicodeBlock.of(cp);
            if (block == Character.UnicodeBlock.CYRILLIC || block == Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY) hasCyrillic = true;
            if (block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                    || block == Character.UnicodeBlock.HIRAGANA || block == Character.UnicodeBlock.KATAKANA
                    || block == Character.UnicodeBlock.HANGUL_SYLLABLES || block == Character.UnicodeBlock.ARABIC
                    || block == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A || block == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B) return false;
        }
        return hasCyrillic;
    }

    private List<Release> dedupe(List<Release> input) {
        List<Release> result = new ArrayList<>();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (Release r : input) {
            String key = (r.series ? "tv|" : "movie|") + r.date + "|" + r.title.toLowerCase(Locale.ROOT)
                    + (r.series ? "|" + r.seasonNumber + "|" + r.episodeNumber : "");
            if (seen.add(key)) result.add(r);
        }
        return result;
    }

    private void render() {
        cards.removeAllViews();
        int count = 0;
        for (Release r : releases) {
            if (selectedFilter == 1 && !r.series) continue;
            if (selectedFilter == 2 && r.series) continue;
            addReleaseCard(r);
            count++;
        }
        if (count == 0) {
            TextView empty = label("Для выбранного фильтра премьер нет.", 16, MUTED, false);
            empty.setPadding(dp(8), dp(20), dp(8), dp(20));
            cards.addView(empty);
        }
    }

    private void addReleaseCard(Release r) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setPadding(dp(10), dp(10), dp(10), dp(10));
        card.setBackground(bg(PANEL, 0));
        card.setFocusable(true);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, dp(188));
        cp.bottomMargin = dp(9);
        cards.addView(card, cp);

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackground(bg(Color.rgb(40, 45, 51), 0));
        card.addView(poster, new LinearLayout.LayoutParams(dp(112), dp(168)));
        String posterSource = r.poster;
        if (posterSource == null || posterSource.trim().isEmpty()) posterSource = r.backdrop;
        poster.setTag(posterSource);
        poster.setImageDrawable(bg(Color.rgb(40, 45, 51), 0));
        loadPoster(poster, posterSource);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(14), dp(2), dp(6), 0);
        card.addView(info, new LinearLayout.LayoutParams(0, -1, 1f));
        TextView date = label(formatDate(r.date), 14, GOLD, true);
        info.addView(date);
        String cardTitle = r.title;
        if (r.series && r.episodeNumber > 0) {
            String episodeCode = String.format(Locale.ROOT, "S%02dE%02d", r.seasonNumber, r.episodeNumber);
            cardTitle += " · " + episodeCode;
            if (!r.episodeTitle.isEmpty()) cardTitle += " — " + r.episodeTitle;
        }
        TextView name = label(cardTitle, 18, Color.WHITE, true);
        name.setMaxLines(2);
        name.setPadding(0, dp(4), 0, dp(2));
        info.addView(name);
        TextView type = label((r.series ? "Новая серия" : "Премьера фильма") + " • " + r.source, 12, MUTED, false);
        info.addView(type);
        if (r.overview != null && !r.overview.trim().isEmpty()) {
            TextView overview = label(r.overview, 12, Color.rgb(195, 201, 207), false);
            overview.setMaxLines(3);
            overview.setPadding(0, dp(6), 0, 0);
            info.addView(overview);
        }
        card.setOnClickListener(v -> openTrackerSearch(r));
        card.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP
                    && (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == android.view.KeyEvent.KEYCODE_ENTER)) {
                openTrackerSearch(r);
                return true;
            }
            return false;
        });
        card.setOnFocusChangeListener((v, focus) -> v.setBackground(bg(
                focus ? Color.rgb(49, 57, 63) : PANEL, focus ? GOLD : 0)));
    }

    private void openTrackerSearch(Release release) {
        String query = release.searchTitle == null || release.searchTitle.trim().isEmpty() ? release.title : release.searchTitle;
        if (query == null || query.trim().isEmpty()) return;
        android.content.Intent intent = new android.content.Intent(this, MainActivity.class);
        intent.setData(android.net.Uri.parse("kinozal://search?q=" + android.net.Uri.encode(query.trim())));
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        finish();
    }

    private void loadPoster(ImageView view, String path) {
        if (path == null || path.trim().isEmpty()) return;
        images.execute(() -> {
            Bitmap bitmap = null;
            try {
                URL imageUrl = path.startsWith("http") ? new URL(path) : null;
                String host = imageUrl == null ? "image.tmdb.org" : imageUrl.getHost();
                String requestPath = imageUrl == null ? "/t/p/w342" + path : imageUrl.getFile();
                boolean providerHost = "image.tmdb.org".equalsIgnoreCase(host)
                        || "thetvdb.com".equalsIgnoreCase(host)
                        || host.toLowerCase(Locale.ROOT).endsWith(".thetvdb.com");
                byte[] bytes = providerHost
                        ? AfishaDnsResolver.getBytes(host, requestPath)
                        : AfishaDnsResolver.getBytes(host, requestPath, AfishaApiSettings.getDnsIndex(this));
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            } catch (Exception ignored) { }
            final Bitmap loaded = bitmap;
            runOnUiThread(() -> {
                if (loaded != null && path.equals(view.getTag())) view.setImageBitmap(loaded);
            });
        });
    }

    private String formatDate(String date) {
        try {
            Date parsed = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(date);
            return new SimpleDateFormat("dd MMMM yyyy", new Locale("ru")).format(parsed);
        } catch (Exception e) { return date; }
    }

    private String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private String friendly(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) return e.getClass().getSimpleName();
        if (message.contains("401")) return "ключ API отклонён (401)";
        if (message.contains("429")) return "превышен лимит запросов (429)";
        if (message.contains("Quad9")) return "ошибка DNS Quad9";
        return message.length() > 100 ? message.substring(0, 100) : message;
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        images.shutdownNow();
        super.onDestroy();
    }
}
