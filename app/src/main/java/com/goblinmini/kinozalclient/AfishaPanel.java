package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Афиша встроенная в основную область Kinozal TV. */
final class AfishaPanel extends LinearLayout {
    private static final int BG = Color.rgb(16, 19, 23);
    private static final int PANEL = Color.rgb(29, 34, 40);
    private static final int CARD = Color.rgb(31, 36, 42);
    private static final int GOLD = Color.rgb(238, 190, 83);
    private static final int OUTLINE = Color.rgb(83, 112, 121);
    private static final int MUTED = Color.rgb(160, 169, 178);

    private final Activity activity;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(4);
    private final List<AfishaExternalSources.Item> items = new ArrayList<>();
    private LinearLayout content;
    private TextView status;
    private Spinner monthSpinner, yearSpinner;
    private int selectedYear, selectedMonth, filter;
    private int generation;

    AfishaPanel(Activity activity) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);
        setBackgroundColor(BG);
        setPadding(dp(4), dp(2), dp(4), dp(10));
        Calendar now = Calendar.getInstance();
        selectedYear = now.get(Calendar.YEAR);
        selectedMonth = now.get(Calendar.MONTH) + 1;
        build();
        load();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + .5f);
    }

    private GradientDrawable shape(int color, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(8));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private void build() {
        LinearLayout heading = new LinearLayout(activity);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Афиша", 24, GOLD, true);
        heading.addView(title, new LayoutParams(0, -2, 1f));
        addView(heading, new LayoutParams(-1, dp(42)));

        LinearLayout filters = new LinearLayout(activity);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        filters.setPadding(0, dp(4), 0, dp(8));
        String[] months = {"Январь","Февраль","Март","Апрель","Май","Июнь",
                "Июль","Август","Сентябрь","Октябрь","Ноябрь","Декабрь"};
        monthSpinner = new Spinner(activity);
        monthSpinner.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, months));
        monthSpinner.setSelection(selectedMonth - 1);
        ArrayList<String> years = new ArrayList<>();
        for (int y = selectedYear - 4; y <= selectedYear + 3; y++) years.add(String.valueOf(y));
        yearSpinner = new Spinner(activity);
        yearSpinner.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, years));
        yearSpinner.setSelection(years.indexOf(String.valueOf(selectedYear)));
        filters.addView(monthSpinner, new LayoutParams(dp(142), dp(42)));
        filters.addView(yearSpinner, new LayoutParams(dp(92), dp(42)));
        addFilter(filters, "Все", 0);
        addFilter(filters, "Сериалы", 1);
        addFilter(filters, "Фильмы", 2);
        addView(filters, new LayoutParams(-1, dp(54)));

        status = text("Загрузка афиши ВЫШЛО…", 12, MUTED, false);
        status.setPadding(dp(3), 0, 0, dp(8));
        addView(status, new LayoutParams(-1, -2));

        content = new LinearLayout(activity);
        content.setOrientation(VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        addView(content, new LayoutParams(-1, -2));

        monthSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (selectedMonth != pos + 1) { selectedMonth = pos + 1; load(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        yearSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                int year = Integer.parseInt(yearSpinner.getSelectedItem().toString());
                if (selectedYear != year) { selectedYear = year; load(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
    }

    private void addFilter(LinearLayout row, String caption, int value) {
        TextView b = text(caption, 12, value == filter ? BG : GOLD, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(9), 0, dp(9), 0);
        b.setFocusable(true);
        b.setBackground(shape(value == filter ? GOLD : PANEL, value == filter ? GOLD : 0));
        LayoutParams p = new LayoutParams(-2, dp(36));
        p.leftMargin = dp(5);
        row.addView(b, p);
        b.setOnClickListener(v -> {
            filter = value;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                if (child instanceof TextView && child.getTag() instanceof Integer) {
                    int f = (Integer) child.getTag();
                    ((TextView) child).setTextColor(f == filter ? BG : GOLD);
                    child.setBackground(shape(f == filter ? GOLD : PANEL, f == filter ? GOLD : 0));
                }
            }
            render();
        });
        b.setTag(value);
    }

    private void load() {
        final int request = ++generation;
        final int year = selectedYear, month = selectedMonth;
        status.setText("Загрузка афиши ВЫШЛО…");
        content.removeAllViews();
        worker.execute(() -> {
            AfishaExternalSources.Result result = AfishaExternalSources.loadMonth(activity, year, month);
            List<AfishaExternalSources.Item> loaded = new ArrayList<>(result.items);
            loaded.sort(Comparator.comparing(i -> i.date == null ? "9999" : i.date));
            activity.runOnUiThread(() -> {
                if (request != generation || activity.isFinishing()) return;
                items.clear();
                items.addAll(loaded);
                status.setText("Загружено: " + items.size()
                        + (result.errors.isEmpty() ? "" : " • ошибок источников: " + result.errors.size()));
                render();
            });
        });
    }

    private void render() {
        content.removeAllViews();
        LinkedHashMap<String, List<AfishaExternalSources.Item>> dates = new LinkedHashMap<>();
        for (AfishaExternalSources.Item item : items) {
            if (filter == 1 && !item.series) continue;
            if (filter == 2 && item.series) continue;
            if (item.date == null || !item.date.matches("\\d{4}-\\d{2}-\\d{2}")) continue;
            List<AfishaExternalSources.Item> day = dates.get(item.date);
            if (day == null) { day = new ArrayList<>(); dates.put(item.date, day); }
            day.add(item);
        }
        TextView monthTitle = text(monthName(selectedMonth) + " " + selectedYear, 17, Color.WHITE, true);
        monthTitle.setPadding(dp(2), dp(4), 0, dp(8));
        content.addView(monthTitle);
        for (java.util.Map.Entry<String, List<AfishaExternalSources.Item>> entry : dates.entrySet())
            addDay(entry.getKey(), entry.getValue());
        if (dates.isEmpty()) {
            TextView empty = text("Для выбранного месяца событий нет.", 14, MUTED, false);
            empty.setPadding(dp(8), dp(18), 0, dp(18));
            content.addView(empty);
        }
    }

    private String monthName(int month) {
        String[] m = {"Январь","Февраль","Март","Апрель","Май","Июнь","Июль","Август","Сентябрь","Октябрь","Ноябрь","Декабрь"};
        return m[Math.max(0, Math.min(11, month - 1))];
    }

    private void addDay(String iso, List<AfishaExternalSources.Item> dayItems) {
        Calendar date = Calendar.getInstance();
        try { date.setTime(new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(iso)); }
        catch (Exception e) { return; }

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(8), 0, dp(12));
        content.addView(row, new LayoutParams(-1, -2));

        LinearLayout dateCol = new LinearLayout(activity);
        dateCol.setOrientation(VERTICAL);
        dateCol.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        row.addView(dateCol, new LayoutParams(dp(62), -2));
        dateCol.addView(text(new SimpleDateFormat("EEE", new Locale("ru")).format(date.getTime()), 10, MUTED, true));
        TextView day = text(String.valueOf(date.get(Calendar.DAY_OF_MONTH)), 28, Color.WHITE, true);
        day.setPadding(0, dp(2), 0, 0);
        dateCol.addView(day);
        dateCol.addView(text(monthShort(date.get(Calendar.MONTH)), 10, MUTED, true));

        int available = (int) (getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density) - 92;
        int columns = Math.max(2, Math.min(7, available / 118));
        GridLayout grid = new GridLayout(activity);
        grid.setColumnCount(columns);
        grid.setUseDefaultMargins(false);
        row.addView(grid, new LayoutParams(0, -2, 1f));
        int width = Math.max(dp(76), (int) (available / (float) columns * getResources().getDisplayMetrics().density));
        for (AfishaExternalSources.Item item : dayItems) addCard(grid, item, width);

        View line = new View(activity);
        line.setBackgroundColor(Color.rgb(48, 54, 61));
        content.addView(line, new LayoutParams(-1, dp(1)));
    }

    private String monthShort(int month) {
        String[] m = {"янв.","фев.","мар.","апр.","май","июн.","июл.","авг.","сен.","окт.","ноя.","дек."};
        return m[Math.max(0, Math.min(11, month))];
    }

    private void addCard(GridLayout grid, AfishaExternalSources.Item item, int width) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(3), dp(3), dp(3), dp(7));
        card.setBackground(shape(CARD, OUTLINE));
        GridLayout.LayoutParams cp = new GridLayout.LayoutParams();
        cp.width = width - dp(6);
        cp.height = -2;
        cp.setMargins(dp(3), dp(2), dp(3), dp(6));
        grid.addView(card, cp);

        FrameLayout imageFrame = new FrameLayout(activity);
        imageFrame.setBackground(shape(PANEL, 0));
        imageFrame.setClipToOutline(true);
        card.addView(imageFrame, new LayoutParams(-1, (int) ((width - dp(12)) * 1.45f)));
        ImageView poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setImageResource(R.drawable.kinozal_poster_placeholder);
        imageFrame.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        String posterUrl = item.poster == null ? "" : item.poster.trim();
        if (!posterUrl.isEmpty()) loadPoster(poster, posterUrl);

        if (item.series && item.episode > 0) {
            TextView episode = text("Серия " + item.episode, 10, GOLD, true);
            episode.setPadding(dp(2), dp(4), dp(2), dp(1));
            card.addView(episode);
        } else if (item.series) {
            TextView series = text("Сериал", 10, MUTED, true);
            series.setPadding(dp(2), dp(4), dp(2), dp(1));
            card.addView(series);
        }

        TextView name = text(item.title == null ? "" : item.title, 11, Color.WHITE, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(2), dp(4), dp(2), 0);
        card.addView(name);
    }

    private void loadPoster(ImageView view, String path) {
        final int tag = path.hashCode();
        view.setTag(tag);
        images.execute(() -> {
            Bitmap bitmap = null;
            try {
                URL url = new URL(path);
                String host = url.getHost();
                String requestPath = url.getFile();
                boolean providerHost = "image.tmdb.org".equalsIgnoreCase(host)
                        || "thetvdb.com".equalsIgnoreCase(host)
                        || host.toLowerCase(Locale.ROOT).endsWith(".thetvdb.com")
                        || "vyshlo.ru".equalsIgnoreCase(host);
                byte[] bytes = providerHost
                        ? AfishaDnsResolver.getBytes(host, requestPath)
                        : AfishaDnsResolver.getBytes(host, requestPath, AfishaApiSettings.getDnsIndex(activity));
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            } catch (Exception ignored) { }
            final Bitmap loaded = bitmap;
            activity.runOnUiThread(() -> {
                if (loaded != null && Integer.valueOf(tag).equals(view.getTag())) view.setImageBitmap(loaded);
                // On network or decode failure the built-in Kinozal poster placeholder stays visible.
            });
        });
    }

    void dispose() {
        generation++;
        worker.shutdownNow();
        images.shutdownNow();
    }
}
