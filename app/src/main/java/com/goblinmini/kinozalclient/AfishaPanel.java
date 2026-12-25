package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URL;
import java.net.HttpURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import android.util.LruCache;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AfishaPanel extends LinearLayout {
    private static final int BG = Color.rgb(16, 19, 23);
    private static final int PANEL = Color.rgb(29, 34, 39);
    private static final int CARD = Color.rgb(29, 34, 39);
    private static final int RED = Color.rgb(174, 55, 18);
    private static final int TEAL = Color.rgb(115, 164, 170);
    private static final int MUTED = Color.rgb(160, 169, 178);
    private static final LruCache<String, Bitmap> MEMORY_POSTERS = new LruCache<String, Bitmap>(12 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return Math.max(1, value.getByteCount() / 1024); }
    };

    private final Activity activity;
    interface SearchListener { void search(String query); }
    private final SearchListener searchListener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(5);
    private final List<AfishaExternalSources.Item> items = new ArrayList<>();
    private final int accent;
    private LinearLayout content;
    private TextView status;
    private Spinner monthSpinner, yearSpinner;
    private int selectedYear, selectedMonth, filter = 2;
    private int generation;
    private TextView[] filterButtons = new TextView[3];
    private boolean initialDatePositionApplied = false;

    AfishaPanel(Activity activity) { this(activity, null); }

    AfishaPanel(Activity activity, SearchListener searchListener) {
        super(activity);
        this.activity = activity;
        this.searchListener = searchListener;
        String accentName = activity.getSharedPreferences("kinozal_settings", 0)
                .getString("accent_color", "gold");
        accent = "silver".equals(accentName) ? Color.rgb(214, 219, 224)
                : "bronze".equals(accentName) ? Color.rgb(205, 145, 96)
                : "olive".equals(accentName) ? Color.rgb(133, 173, 73)
                : Color.rgb(251, 226, 173);
        setOrientation(VERTICAL);
        setBackgroundColor(BG);
        setPadding(dp(4), dp(2), dp(4), dp(10));
        Calendar now = Calendar.getInstance();
        selectedYear = now.get(Calendar.YEAR);
        selectedMonth = now.get(Calendar.MONTH) + 1;
        build();
        load(false);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + .5f);
    }

    private GradientDrawable shape(int color, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(7));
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
        LinearLayout dateControls = new LinearLayout(activity);
        dateControls.setGravity(Gravity.CENTER_VERTICAL);
        dateControls.setOrientation(HORIZONTAL);
        dateControls.setPadding(0, dp(4), 0, dp(5));
        String[] months = {"Январь","Февраль","Март","Апрель","Май","Июнь",
                "Июль","Август","Сентябрь","Октябрь","Ноябрь","Декабрь"};
        monthSpinner = new Spinner(activity);
        monthSpinner.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, months));
        monthSpinner.setSelection(selectedMonth - 1);
        ArrayList<String> years = new ArrayList<>();
        for (int y = selectedYear - 4; y <= selectedYear + 5; y++) years.add(String.valueOf(y));
        yearSpinner = new Spinner(activity);
        yearSpinner.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, years));
        yearSpinner.setSelection(years.indexOf(String.valueOf(selectedYear)));
        dateControls.addView(monthSpinner, new LayoutParams(dp(164), dp(44)));
        dateControls.addView(yearSpinner, new LayoutParams(dp(116), dp(44)));
        addAction(dateControls, "Показать", accent, BG, this::applyDate);
        addAction(dateControls, "Обновить", PANEL, accent, () -> load(true));
        addView(dateControls, new LayoutParams(-1, dp(52)));

        LinearLayout tabs = new LinearLayout(activity);
        tabs.setOrientation(HORIZONTAL);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(0, dp(2), 0, dp(7));
        addTab(tabs, "Выход серий", 2);
        addTab(tabs, "Премьеры сериалов", 1);
        addTab(tabs, "Премьеры фильмов", 0);
        addView(tabs, new LayoutParams(-1, dp(48)));

        status = text("Загрузка…", 12, MUTED, false);
        status.setPadding(dp(3), 0, 0, dp(8));
        addView(status, new LayoutParams(-1, -2));

        content = new LinearLayout(activity);
        content.setOrientation(VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        addView(content, new LayoutParams(-1, -2));
    }

    private void addAction(LinearLayout row, String caption, int background, int foreground, Runnable action) {
        TextView b = text(caption, 12, foreground, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setFocusable(true);
        b.setBackground(shape(background, 0));
        LayoutParams p = new LayoutParams(-2, dp(36));
        p.leftMargin = dp(5);
        row.addView(b, p);
        b.setOnClickListener(v -> action.run());
        b.setOnFocusChangeListener((v, focused) ->
                b.setBackground(shape(focused ? Color.rgb(55, 65, 72) : background, focused ? accent : 0)));
    }

    private void addTab(LinearLayout row, String caption, int value) {
        TextView b = text(caption, 13, value == filter ? BG : accent, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setFocusable(true);
        b.setBackground(shape(value == filter ? accent : PANEL, value == filter ? accent : 0));
        LayoutParams p = new LayoutParams(-2, dp(38));
        p.leftMargin = dp(5);
        row.addView(b, p);
        filterButtons[value] = b;
        b.setOnClickListener(v -> selectFilter(value));
        b.setOnFocusChangeListener((v, focused) -> {
            if (focused) b.setBackground(shape(value == filter ? accent : Color.rgb(55, 65, 72), Color.WHITE));
            else updateTabStyles();
        });
    }

    private void selectFilter(int value) {
        filter = value;
        updateTabStyles();
        load(false);
    }

    private void updateTabStyles() {
        for (int i = 0; i < filterButtons.length; i++) {
            TextView b = filterButtons[i];
            if (b == null) continue;
            boolean selected = i == filter;
            b.setTextColor(selected ? BG : accent);
            b.setBackground(shape(selected ? accent : PANEL, selected ? accent : 0));
        }
    }

    private void applyDate() {
        selectedMonth = monthSpinner.getSelectedItemPosition() + 1;
        selectedYear = Integer.parseInt(yearSpinner.getSelectedItem().toString());
        load(false);
    }

    private void load(boolean forceRefresh) {
        final int request = ++generation;
        final int year = selectedYear, month = selectedMonth, kind = filter;
        String provider = kind == 0 ? "KinoNews — премьеры фильмов"
                : kind == 1 ? "KinoNews — премьеры сериалов" : "Когда серии — даты серий";
        status.setText((forceRefresh ? "Обновление с " : "Загрузка с ") + provider + "…");
        content.removeAllViews();
        worker.execute(() -> {
            AfishaExternalSources.Result result =
                    AfishaExternalSources.loadMonth(activity, year, month, kind, forceRefresh);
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
            if (item.date == null || !item.date.matches("\\d{4}-\\d{2}-\\d{2}")) continue;
            List<AfishaExternalSources.Item> day = dates.get(item.date);
            if (day == null) { day = new ArrayList<>(); dates.put(item.date, day); }
            day.add(item);
        }
        TextView monthTitle = text(monthName(selectedMonth) + " " + selectedYear, 18, Color.WHITE, true);
        monthTitle.setPadding(dp(2), dp(5), 0, dp(9));
        content.addView(monthTitle);
        java.util.Map.Entry<String, List<AfishaExternalSources.Item>> targetDate = null;
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Calendar.getInstance().getTime());
        for (java.util.Map.Entry<String, List<AfishaExternalSources.Item>> entry : dates.entrySet()) {
            addDay(entry.getKey(), entry.getValue());
            if (targetDate == null && entry.getKey().compareTo(today) >= 0) targetDate = entry;
        }
        // On first opening, land on today or the nearest upcoming event.
        // If this month has no remaining events, use its last available date.
        if (targetDate == null && !dates.isEmpty()) {
            String lastDate = null;
            for (String date : dates.keySet()) lastDate = date;
            targetDate = new java.util.AbstractMap.SimpleImmutableEntry<>(
                    lastDate, dates.get(lastDate));
        }
        if (!initialDatePositionApplied) {
            initialDatePositionApplied = true;
            if (targetDate != null) {
                final String targetIso = targetDate.getKey();
                content.post(() -> scrollToDate(targetIso));
            }
        }
        if (dates.isEmpty()) {
            TextView empty = text("Для выбранного месяца на этом источнике событий нет.", 14, MUTED, false);
            empty.setPadding(dp(8), dp(18), 0, dp(18));
            content.addView(empty);
        }
    }

    private void scrollToDate(String iso) {
        View target = null;
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            Object tag = child.getTag();
            if (tag instanceof String && tag.equals("afisha-date:" + iso)) {
                target = child;
                break;
            }
        }
        if (target == null) return;
        View current = target;
        int top = 0;
        while (current != null && !(current instanceof android.widget.ScrollView)) {
            top += current.getTop();
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        if (current instanceof android.widget.ScrollView) {
            android.widget.ScrollView scroll = (android.widget.ScrollView) current;
            final int destination = Math.max(0, top - dp(8));
            scroll.post(() -> scroll.smoothScrollTo(0, destination));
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
        row.setTag("afisha-date:" + iso);
        content.addView(row, new LayoutParams(-1, -2));

        LinearLayout dateCol = new LinearLayout(activity);
        dateCol.setOrientation(VERTICAL);
        dateCol.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        row.addView(dateCol, new LayoutParams(dp(68), -2));
        dateCol.addView(text(new SimpleDateFormat("EEE", new Locale("ru")).format(date.getTime()), 10, RED, true));
        TextView day = text(String.valueOf(date.get(Calendar.DAY_OF_MONTH)), 30, RED, true);
        day.setPadding(0, dp(2), 0, 0);
        dateCol.addView(day);
        dateCol.addView(text(monthShort(date.get(Calendar.MONTH)), 10, RED, true));

        int availablePx = Math.max(dp(138), content.getWidth() - dp(76));
        // Match the home/collections poster footprint: 138dp card, 126x178dp poster.
        // Keep the calendar date column, but pack more compact cards into each day.
        int cardSlotWidth = dp(146);
        int columns = Math.max(1, availablePx / cardSlotWidth);
        GridLayout grid = new GridLayout(activity);
        grid.setColumnCount(columns);
        grid.setUseDefaultMargins(false);
        row.addView(grid, new LayoutParams(0, -2, 1f));
        for (AfishaExternalSources.Item item : dayItems) addCard(grid, item);

        View line = new View(activity);
        line.setBackgroundColor(Color.rgb(48, 54, 61));
        content.addView(line, new LayoutParams(-1, dp(1)));
    }

    private String monthShort(int month) {
        String[] m = {"янв.","фев.","мар.","апр.","май","июн.","июл.","авг.","сен.","окт.","ноя.","дек."};
        return m[Math.max(0, Math.min(11, month))];
    }

    private void addCard(GridLayout grid, AfishaExternalSources.Item item) {
        final int cardWidth = dp(138);
        final int innerWidth = dp(126);
        final int posterHeight = dp(178);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(3), dp(3), dp(3), dp(5));
        card.setBackground(shape(CARD, accent));
        card.setFocusable(true);
        card.setFocusableInTouchMode(false);
        card.setClickable(searchListener != null);
        card.setOnClickListener(v -> {
            String query = item.title == null ? "" : item.title.trim();
            if (searchListener != null && !query.isEmpty()) searchListener.search(query);
        });
        card.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(48, 57, 65) : CARD, accent)));
        GridLayout.LayoutParams cp = new GridLayout.LayoutParams();
        cp.width = cardWidth;
        cp.height = -2;
        cp.setMargins(dp(3), dp(2), dp(3), dp(6));
        grid.addView(card, cp);

        FrameLayout imageFrame = new FrameLayout(activity);
        imageFrame.setBackground(shape(PANEL, 0));
        imageFrame.setClipToOutline(true);
        card.addView(imageFrame, new LayoutParams(innerWidth, posterHeight));
        ImageView poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setImageResource(R.drawable.kinozal_poster_placeholder);
        imageFrame.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        String posterUrl = item.poster == null ? "" : item.poster.trim();
        if (!posterUrl.isEmpty()) loadPoster(poster, posterUrl, item.sourceUrl);

        TextView name = text(item.title == null ? "" : item.title, 12, Color.WHITE, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(2), dp(5), dp(2), dp(2));
        card.addView(name, new LayoutParams(innerWidth, dp(42)));

        if (filter == 2) {
            String episodeInfo = item.episodeInfo == null ? "" : item.episodeInfo.trim();
            String[] episodeParts = episodeInfo.split("\\s+[—–-]\\s+", 2);
            String seasonEpisode = episodeParts.length > 0 ? episodeParts[0].trim() : "";
            String episodeTitle = episodeParts.length > 1 ? episodeParts[1].trim() : "";

            TextView episode = text(seasonEpisode, 11, accent, true);
            episode.setMaxLines(1);
            episode.setEllipsize(android.text.TextUtils.TruncateAt.END);
            episode.setGravity(Gravity.CENTER_VERTICAL);
            episode.setPadding(dp(2), 0, dp(2), 0);
            card.addView(episode, new LayoutParams(innerWidth, dp(20)));

            TextView episodeName = text(episodeTitle, 10, TEAL, true);
            episodeName.setMaxLines(2);
            episodeName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            episodeName.setGravity(Gravity.TOP);
            episodeName.setPadding(dp(2), dp(1), dp(2), 0);
            card.addView(episodeName, new LayoutParams(innerWidth, dp(30)));
        }

        TextView details = text(item.description == null ? "" : item.description,
                10, MUTED, true);
        details.setMaxLines(2);
        details.setEllipsize(android.text.TextUtils.TruncateAt.END);
        details.setGravity(Gravity.TOP);
        details.setIncludeFontPadding(false);
        details.setPadding(dp(2), dp(3), dp(2), 0);
        card.addView(details, new LayoutParams(innerWidth, dp(32)));
    }

    private void loadPoster(ImageView view, String path, String referer) {
        final String tag = path;
        view.setTag(tag);
        Bitmap inMemory = MEMORY_POSTERS.get(path);
        if (inMemory != null && !inMemory.isRecycled()) {
            view.setImageBitmap(inMemory);
            return;
        }
        images.execute(() -> {
            Bitmap bitmap = null;
            File cached = posterCacheFile(path);
            try {
                if (cached.isFile() && cached.length() > 0) {
                    bitmap = BitmapFactory.decodeFile(cached.getAbsolutePath());
                }
                if (bitmap == null) {
                    byte[] bytes = downloadPoster(path, referer);
                    if (bytes != null && bytes.length > 0) {
                        bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        if (bitmap != null) {
                            File parent = cached.getParentFile();
                            if (parent != null) parent.mkdirs();
                            File temp = new File(cached.getAbsolutePath() + ".tmp");
                            try (FileOutputStream out = new FileOutputStream(temp)) {
                                out.write(bytes);
                                out.flush();
                            }
                            if (!temp.renameTo(cached)) {
                                try (FileOutputStream out = new FileOutputStream(cached)) { out.write(bytes); }
                                temp.delete();
                            }
                        }
                    }
                }
                if (bitmap != null) MEMORY_POSTERS.put(path, bitmap);
            } catch (Exception ignored) { }
            final Bitmap loaded = bitmap;
            activity.runOnUiThread(() -> {
                if (loaded != null && !loaded.isRecycled() && tag.equals(view.getTag())) {
                    view.setImageBitmap(loaded);
                }
            });
        });
    }

    private byte[] downloadPoster(String path, String referer) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpURLConnection connection = null;
            try {
                URL url = new URL(path);
                connection = (HttpURLConnection) url.openConnection();
                connection.setInstanceFollowRedirects(true);
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(18000);
                connection.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/120.0 Safari/537.36");
                connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8");
                connection.setRequestProperty("Referer", referer == null || referer.trim().isEmpty()
                        ? "https://www.kinonews.ru/" : referer);
                connection.setRequestProperty("Accept-Encoding", "identity");
                int code = connection.getResponseCode();
                if (code >= 200 && code < 300) {
                    try (InputStream in = connection.getInputStream();
                         ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[8192];
                        int n, total = 0;
                        while ((n = in.read(buffer)) != -1) {
                            total += n;
                            if (total > 12 * 1024 * 1024)
                                throw new java.io.IOException("Постер больше 12 МБ");
                            out.write(buffer, 0, n);
                        }
                        byte[] bytes = out.toByteArray();
                        if (bytes.length > 0 && isImageBytes(bytes)) return bytes;
                        throw new java.io.IOException("Ответ не является изображением");
                    }
                }
                throw new java.io.IOException("HTTP " + code + " при загрузке постера");
            } catch (Exception e) {
                last = e;
                if (attempt < 2) {
                    try { Thread.sleep(350L * (attempt + 1)); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw interrupted;
                    }
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        // Fallback to the app's custom DNS/TLS transport if Android's HTTP stack failed.
        try {
            URL url = new URL(path);
            byte[] bytes = AfishaDnsResolver.getBytes(url.getHost(), url.getFile());
            if (bytes.length > 0 && isImageBytes(bytes)) return bytes;
        } catch (Exception fallback) {
            if (last != null) fallback.addSuppressed(last);
            throw fallback;
        }
        if (last != null) throw last;
        throw new java.io.IOException("Не удалось загрузить постер");
    }

    private boolean isImageBytes(byte[] bytes) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        return options.outWidth > 0 && options.outHeight > 0;
    }

    private File posterCacheFile(String url) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder();
            for (byte b : digest) name.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return new File(new File(activity.getFilesDir(), "afisha-posters-hq2"), name + ".img");
        } catch (Exception e) {
            return new File(activity.getCacheDir(), "afisha-poster-" + Math.abs(url.hashCode()));
        }
    }

    void dispose() {
        generation++;
        worker.shutdownNow();
        images.shutdownNow();
    }
}
