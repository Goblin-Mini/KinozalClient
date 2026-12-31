package com.goblinmini.kinozalclient;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.os.Handler;
import android.os.Looper;
import android.widget.FrameLayout;
import android.view.ViewParent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.ScrollView;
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
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final ExecutorService images = Executors.newFixedThreadPool(5);
    private final List<AfishaExternalSources.Item> items = new ArrayList<>();
    private final int accent;
    private LinearLayout content;
    private TextView status;
    private Spinner monthSpinner, yearSpinner;
    private int selectedYear, selectedMonth, filter = 2;
    private int generation;
    private boolean calendarRendering;
    private boolean pendingJumpToToday;
    private TextView[] filterButtons = new TextView[3];
    private final Handler remoteHandler = new Handler(Looper.getMainLooper());
    private boolean calendarReceiverRegistered;
    private final BroadcastReceiver calendarDateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            syncCalendarMonth();
        }
    };
    private Runnable pendingLongPress;
    private int pressedDirection = -1;
    private boolean longPressHandled;
    private TextView remoteHint;
    private FrameLayout decorOverlay;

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
        // Put the current date on screen immediately. The cached/network snapshot
        // may take time to load, but navigation must never wait for it.
        showInitialTodayAnchor();
        pendingJumpToToday = true;
        load(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(this::installRemoteHint);
        // System broadcasts only when date/time/time-zone changes; no polling.
        syncCalendarMonth();
        if (!calendarReceiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_DATE_CHANGED);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                activity.registerReceiver(calendarDateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                activity.registerReceiver(calendarDateReceiver, filter);
            }
            calendarReceiverRegistered = true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (calendarReceiverRegistered) {
            try { activity.unregisterReceiver(calendarDateReceiver); } catch (IllegalArgumentException ignored) { }
            calendarReceiverRegistered = false;
        }
        if (pendingLongPress != null) remoteHandler.removeCallbacks(pendingLongPress);
        if (decorOverlay != null && remoteHint != null) decorOverlay.removeView(remoteHint);
        remoteHint = null;
        decorOverlay = null;
        super.onDetachedFromWindow();
    }

    private void syncCalendarMonth() {
        Calendar now = Calendar.getInstance();
        int actualYear = now.get(Calendar.YEAR);
        int actualMonth = now.get(Calendar.MONTH) + 1;
        if (selectedYear == actualYear && selectedMonth == actualMonth) return;

        selectedYear = actualYear;
        selectedMonth = actualMonth;
        if (monthSpinner != null) monthSpinner.setSelection(actualMonth - 1);
        if (yearSpinner != null) {
            ArrayList<String> years = new ArrayList<>();
            for (int year = actualYear - 4; year <= actualYear + 5; year++) {
                years.add(String.valueOf(year));
            }
            yearSpinner.setAdapter(new ArrayAdapter<>(activity,
                    android.R.layout.simple_spinner_dropdown_item, years));
            yearSpinner.setSelection(years.indexOf(String.valueOf(actualYear)));
        }
        // New month has its own year/month cache key. Load it in the background;
        // the existing calendar remains visible until the new snapshot is ready.
        load(false);
    }

    /**
     * Long DPAD_UP jumps to the filters; long DPAD_DOWN returns to the
     * previously selected calendar position. Short presses remain untouched.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (handleLongPress(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        return super.dispatchTouchEvent(event);
    }

    private void installLongPressHandlers(View view) {
        if (view == null) return;
        view.setOnKeyListener((v, keyCode, event) -> handleLongPress(event));
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                installLongPressHandlers(group.getChildAt(i));
            }
        }
    }

    private boolean handleLongPress(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (longPressHandled) return true;
            if (event.getRepeatCount() > 0
                    && event.getEventTime() - event.getDownTime() >= 600L) {
                longPressHandled = true;
                if (code == KeyEvent.KEYCODE_DPAD_UP) jumpToFilters();
                else jumpToCalendarPosition();
                return true;
            }
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_UP && longPressHandled) {
            longPressHandled = false;
            return true;
        }
        return false;
    }

    private void jumpToFilters() {
        ViewParent parent = getParent();
        while (parent != null && !(parent instanceof ScrollView)) parent = parent.getParent();
        if (parent instanceof ScrollView) ((ScrollView) parent).smoothScrollTo(0, Math.max(0, getTop()));
        if (monthSpinner != null) monthSpinner.post(() -> monthSpinner.requestFocus());
    }

    private void jumpToCalendarPosition() {
        ViewParent parent = getParent();
        while (parent != null && !(parent instanceof ScrollView)) parent = parent.getParent();
        if (parent instanceof ScrollView) {
            ScrollView scroll = (ScrollView) parent;
            // Return to the end of the calendar, not the first day row.
            scroll.post(() -> scroll.smoothScrollTo(0,
                    Math.max(0, getBottom() - scroll.getHeight())));
        }
        if (content != null && content.getChildCount() > 1) {
            content.post(() -> {
                int last = content.getChildCount() - 1;
                View lastRow = last >= 0 ? content.getChildAt(last) : null;
                if (lastRow instanceof LinearLayout && ((LinearLayout) lastRow).getChildCount() > 1) {
                    View stripView = ((LinearLayout) lastRow).getChildAt(1);
                    if (stripView instanceof android.widget.HorizontalScrollView) {
                        android.widget.HorizontalScrollView strip =
                                (android.widget.HorizontalScrollView) stripView;
                        View cards = strip.getChildAt(0);
                        if (cards instanceof LinearLayout && ((LinearLayout) cards).getChildCount() > 0) {
                            View lastCard = ((LinearLayout) cards).getChildAt(
                                    ((LinearLayout) cards).getChildCount() - 1);
                            lastCard.requestFocus();
                            lastCard.post(() -> strip.fullScroll(View.FOCUS_RIGHT));
                            return;
                        }
                    }
                }
                if (lastRow != null) lastRow.requestFocus();
            });
        }
    }

    private void installRemoteHint() {
        if (remoteHint != null) return;
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof FrameLayout)) return;
        decorOverlay = (FrameLayout) decor;
        remoteHint = text("Удерживайте ▲ — фильтры   •   Удерживайте ▼ — к календарю",
                12, Color.WHITE, true);
        remoteHint.setGravity(Gravity.CENTER);
        remoteHint.setPadding(dp(14), dp(8), dp(14), dp(8));
        remoteHint.setBackground(shape(Color.rgb(35, 42, 48), accent));
        remoteHint.setFocusable(false);
        remoteHint.setClickable(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                -2, -2, Gravity.BOTTOM | Gravity.LEFT);
        lp.bottomMargin = dp(12);
        decorOverlay.addView(remoteHint, lp);
        remoteHint.post(() -> {
            int[] decorLocation = new int[2];
            int[] panelLocation = new int[2];
            decorOverlay.getLocationOnScreen(decorLocation);
            AfishaPanel.this.getLocationOnScreen(panelLocation);
            FrameLayout.LayoutParams centered = (FrameLayout.LayoutParams) remoteHint.getLayoutParams();
            centered.leftMargin = panelLocation[0] - decorLocation[0]
                    + Math.max(0, (AfishaPanel.this.getWidth() - remoteHint.getWidth()) / 2);
            remoteHint.setLayoutParams(centered);
        });
        remoteHint.setElevation(dp(24));
        remoteHint.bringToFront();
        remoteHint.setVisibility(View.VISIBLE);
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
        addAction(dateControls, "Сегодня", PANEL, accent, this::jumpToToday);
        // Keep the current-day shortcut available independently of the selected calendar month.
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

    private void showInitialTodayAnchor() {
        if (content == null) return;
        content.removeAllViews();
        Calendar now = Calendar.getInstance();
        String todayIso = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(now.getTime());
        TextView title = text(monthName(selectedMonth) + " " + selectedYear, 18, Color.WHITE, true);
        title.setPadding(dp(2), dp(5), 0, dp(9));
        content.addView(title);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(8), 0, dp(12));
        row.setTag(todayIso);
        content.addView(row, new LayoutParams(-1, -2));
        LinearLayout date = new LinearLayout(activity);
        date.setOrientation(VERTICAL);
        date.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        row.addView(date, new LayoutParams(dp(68), -2));
        date.addView(text("СЕГОДНЯ", 10, accent, true));
        TextView day = text(String.valueOf(now.get(Calendar.DAY_OF_MONTH)), 30, accent, true);
        day.setPadding(0, dp(2), 0, 0);
        date.addView(day);
        date.addView(text(monthShort(now.get(Calendar.MONTH)), 10, accent, true));
        TextView loading = text("Загружаем расписание…", 13, MUTED, false);
        loading.setPadding(dp(12), dp(12), 0, 0);
        row.addView(loading, new LayoutParams(-1, -2));
        content.addView(new View(activity), new LayoutParams(-1, dp(2)));
    }

    private void applyDate() {
        selectedMonth = monthSpinner.getSelectedItemPosition() + 1;
        selectedYear = Integer.parseInt(yearSpinner.getSelectedItem().toString());
        load(false);
    }

    private void jumpToToday() {
        Calendar now = Calendar.getInstance();
        int todayYear = now.get(Calendar.YEAR);
        int todayMonth = now.get(Calendar.MONTH) + 1;
        boolean alreadyShowingCurrentMonth =
                selectedYear == todayYear && selectedMonth == todayMonth && !items.isEmpty();

        selectedYear = todayYear;
        selectedMonth = todayMonth;
        monthSpinner.setSelection(selectedMonth - 1);
        for (int i = 0; i < yearSpinner.getCount(); i++) {
            if (String.valueOf(selectedYear).equals(yearSpinner.getItemAtPosition(i).toString())) {
                yearSpinner.setSelection(i);
                break;
            }
        }

        // If today's month is already on screen, this is purely a navigation
        // action. Do not enqueue another network/cache load or rebuild hundreds
        // of poster cards just to move the viewport.
        if (alreadyShowingCurrentMonth) {
            if (!scrollToCurrentDate()) pendingJumpToToday = true;
            return;
        }
        pendingJumpToToday = true;
        load(false);
    }

    private boolean scrollToCurrentDate() {
        if (content == null) return false;
        String todayIso = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                .format(Calendar.getInstance().getTime());
        LinearLayout target = null;
        LinearLayout last = null;
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (!(child instanceof LinearLayout) || !(child.getTag() instanceof String)) continue;
            String date = (String) child.getTag();
            last = (LinearLayout) child;
            if (target == null && date.compareTo(todayIso) >= 0) target = (LinearLayout) child;
        }
        if (target == null && !calendarRendering) target = last;
        if (target == null) return false;
        final LinearLayout destination = target;
        destination.post(() -> {
            if (!isAttachedToWindow() || !destination.isAttachedToWindow()) return;
            ViewParent parent = getParent();
            while (parent != null && !(parent instanceof ScrollView)) parent = parent.getParent();
            if (parent instanceof ScrollView) {
                ScrollView scroller = (ScrollView) parent;
                android.graphics.Rect rect = new android.graphics.Rect(
                        0, 0, destination.getWidth(), destination.getHeight());
                scroller.offsetDescendantRectToMyCoords(destination, rect);
                scroller.smoothScrollTo(0, Math.max(0, rect.top - dp(8)));
            }
            if (destination.getChildCount() > 1
                    && destination.getChildAt(1) instanceof android.widget.HorizontalScrollView) {
                android.widget.HorizontalScrollView strip =
                        (android.widget.HorizontalScrollView) destination.getChildAt(1);
                if (strip.getChildAt(0) instanceof LinearLayout) {
                    LinearLayout cards = (LinearLayout) strip.getChildAt(0);
                    if (cards.getChildCount() > 0) cards.getChildAt(0).requestFocus();
                }
            }
        });
        return true;
    }

    interface RefreshCallback { void onComplete(boolean success, String message); }

    public void refreshNow() {
        refreshNow(null);
    }

    public void refreshNow(RefreshCallback callback) {
        load(true, callback);
    }

    private void load(boolean forceRefresh) {
        load(forceRefresh, null);
    }

    private void load(boolean forceRefresh, RefreshCallback callback) {
        if (worker.isShutdown()) return;
        final int request = ++generation;
        final int year = selectedYear, month = selectedMonth, kind = filter;
        final boolean jumpToday = pendingJumpToToday;
        // Keep the current snapshot visible while a refresh runs. The parsed cache
        // is read on the worker; no disk, network or HTML parsing runs on the UI thread.
        if (items.isEmpty()) status.setText("Загрузка расписания…");
        else if (forceRefresh) status.setText("Обновление расписания…");
        try {
            worker.execute(() -> {
                AfishaExternalSources.Result result =
                        AfishaExternalSources.loadMonth(activity, year, month, kind, forceRefresh);
                List<AfishaExternalSources.Item> loaded = new ArrayList<>(result.items);
                loaded.sort(Comparator.comparing(i -> i.date == null ? "9999" : i.date));
                activity.runOnUiThread(() -> {
                    if (request != generation || activity.isFinishing() || activity.isDestroyed()) return;
                    items.clear();
                    items.addAll(loaded);
                    status.setText("Загружено: " + items.size()
                            + (result.usedCache ? " • из кэша" : "")
                            + (result.errors.isEmpty() ? "" : " • ошибок источников: " + result.errors.size()));
                    boolean success = !loaded.isEmpty();
                    if (callback != null) callback.onComplete(success, status.getText().toString());
                    // If there are no events exactly today, reveal the first upcoming
                    // date; if the month is already over, reveal its last available day.
                    pendingJumpToToday = jumpToday;
                    render();
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            status.setText("Обновление недоступно");
            if (callback != null) callback.onComplete(false, "Обновление недоступно");
        }
    }

    private void render() {
        final int renderRequest = generation;
        content.removeAllViews();
        calendarRendering = true;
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
        String todayIso = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                .format(Calendar.getInstance().getTime());
        List<java.util.Map.Entry<String, List<AfishaExternalSources.Item>>> dayEntries =
                new ArrayList<>(dates.entrySet());
        // Build from the current date forward first so the first visible frame
        // contains today's/upcoming events instead of spending frames on past days.
        int firstVisibleDay = pendingJumpToToday ? findFirstUpcomingDay(dayEntries, todayIso) : 0;
        if (firstVisibleDay >= dayEntries.size() && !dayEntries.isEmpty())
            firstVisibleDay = dayEntries.size() - 1;
        if (firstVisibleDay > 0) {
            // Older dates are still available by scrolling upward, but are deferred
            // until after today's segment has been attached and revealed.
            renderDayBatch(dayEntries, firstVisibleDay, null, todayIso, renderRequest);
            final int deferredPrefixEnd = firstVisibleDay;
            content.postOnAnimation(() -> {
                if (renderRequest == generation && isAttachedToWindow())
                    renderDayBatch(dayEntries, 0, null, todayIso, renderRequest);
            });
        } else {
            renderDayBatch(dayEntries, 0, null, todayIso, renderRequest);
        }
        if (dayEntries.isEmpty()) {
            TextView empty = text("Для выбранного месяца на этом источнике событий нет.", 14, MUTED, false);
            empty.setPadding(dp(8), dp(18), 0, dp(18));
            content.addView(empty);
        }
    }

    // Build only a few day rows per frame. A month can contain hundreds of
    // poster cards; constructing them all in one UI task freezes low-memory TV boxes.
    private int findFirstUpcomingDay(List<java.util.Map.Entry<String, List<AfishaExternalSources.Item>>> entries,
                                     String todayIso) {
        int low = 0, high = entries.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (entries.get(mid).getKey().compareTo(todayIso) < 0) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    private void renderDayBatch(
            List<java.util.Map.Entry<String, List<AfishaExternalSources.Item>>> entries,
            int startIndex, LinearLayout targetDayRow, String todayIso, int renderRequest) {
        if (renderRequest != generation || !isAttachedToWindow()) return;
        LinearLayout target = targetDayRow;
        int endIndex = Math.min(entries.size(), startIndex + 3);
        for (int i = startIndex; i < endIndex; i++) {
            java.util.Map.Entry<String, List<AfishaExternalSources.Item>> entry = entries.get(i);
            LinearLayout row = addDay(entry.getKey(), entry.getValue());
            if (target == null && row != null && entry.getKey().compareTo(todayIso) >= 0) {
                // Jump as soon as the target day exists. Remaining day rows are
                // appended in later frames and must not delay the initial navigation.
                target = row;
                revealDayRow(target);
                pendingJumpToToday = false;
            }
        }
        if (endIndex < entries.size()) {
            final LinearLayout nextTarget = target;
            content.postOnAnimation(() ->
                    renderDayBatch(entries, endIndex, nextTarget, todayIso, renderRequest));
            return;
        }
        if (target == null && !entries.isEmpty()) {
            // No event remains on or after today: fall back to the final available day.
            View last = content.getChildAt(content.getChildCount() - 2);
            if (last instanceof LinearLayout) target = (LinearLayout) last;
        }
        calendarRendering = false;
        // If Today was requested while rows were still being built, complete
        // the navigation now instead of scrolling to an arbitrary partial row.
        if (pendingJumpToToday && target != null) {
            pendingJumpToToday = false;
            revealDayRow(target);
        } else if (target == null && !entries.isEmpty()) {
            View last = content.getChildAt(content.getChildCount() - 2);
            if (last instanceof LinearLayout) revealDayRow((LinearLayout) last);
        }
    }

    private String monthName(int month) {
        String[] m = {"Январь","Февраль","Март","Апрель","Май","Июнь","Июль","Август","Сентябрь","Октябрь","Ноябрь","Декабрь"};
        return m[Math.max(0, Math.min(11, month - 1))];
    }

    private void revealDayRow(LinearLayout rowToReveal) {
        if (rowToReveal == null || !isAttachedToWindow()) return;
        // requestRectangleOnScreen delegates scrolling to the actual containing
        // ScrollView and accounts for the toolbar/other ancestors. Direct
        // scrollTo coordinates were unreliable with the nested browse layout.
        rowToReveal.post(() -> {
            if (!isAttachedToWindow() || !rowToReveal.isAttachedToWindow()) return;
            android.graphics.Rect visible = new android.graphics.Rect(
                    0, 0, rowToReveal.getWidth(), rowToReveal.getHeight());
            rowToReveal.requestRectangleOnScreen(visible, true);
            if (rowToReveal.getChildCount() > 1
                    && rowToReveal.getChildAt(1) instanceof android.widget.HorizontalScrollView) {
                android.widget.HorizontalScrollView cardsScroll =
                        (android.widget.HorizontalScrollView) rowToReveal.getChildAt(1);
                if (cardsScroll.getChildAt(0) instanceof LinearLayout) {
                    LinearLayout strip = (LinearLayout) cardsScroll.getChildAt(0);
                    if (strip.getChildCount() > 0) {
                        View firstCard = strip.getChildAt(0);
                        firstCard.requestFocus();
                        firstCard.requestRectangleOnScreen(new android.graphics.Rect(
                                0, 0, firstCard.getWidth(), firstCard.getHeight()), true);
                    }
                }
            }
        });
    }

    private LinearLayout addDay(String iso, List<AfishaExternalSources.Item> dayItems) {
        Calendar date = Calendar.getInstance();
        try { date.setTime(new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(iso)); }
        catch (Exception e) { return null; }

        boolean isToday = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                .format(Calendar.getInstance().getTime()).equals(iso);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(8), 0, dp(12));
        row.setTag(iso);
        content.addView(row, new LayoutParams(-1, -2));

        LinearLayout dateCol = new LinearLayout(activity);
        dateCol.setOrientation(VERTICAL);
        dateCol.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        row.addView(dateCol, new LayoutParams(dp(68), -2));
        dateCol.addView(text(isToday ? "СЕГОДНЯ"
                : new SimpleDateFormat("EEE", new Locale("ru")).format(date.getTime()),
                10, isToday ? accent : RED, true));
        TextView day = text(String.valueOf(date.get(Calendar.DAY_OF_MONTH)), 30,
                isToday ? accent : RED, true);
        day.setPadding(0, dp(2), 0, 0);
        dateCol.addView(day);
        dateCol.addView(text(monthShort(date.get(Calendar.MONTH)), 10,
                isToday ? accent : RED, true));

        android.widget.HorizontalScrollView cardsScroll = new android.widget.HorizontalScrollView(activity);
        cardsScroll.setHorizontalScrollBarEnabled(false);
        cardsScroll.setFillViewport(false);
        cardsScroll.setClipChildren(false);
        cardsScroll.setClipToPadding(false);
        row.addView(cardsScroll, new LayoutParams(0, -2, 1f));
        LinearLayout cardsStrip = new LinearLayout(activity);
        cardsStrip.setOrientation(HORIZONTAL);
        cardsStrip.setClipChildren(false);
        cardsStrip.setClipToPadding(false);
        cardsScroll.addView(cardsStrip);
        // Match the compact poster footprint used by the Home feed.
        int cardWidthPx = dp(136);
        for (AfishaExternalSources.Item item : dayItems) addCard(cardsStrip, item, cardWidthPx);

        View line = new View(activity);
        line.setBackgroundColor(isToday ? accent : Color.rgb(48, 54, 61));
        content.addView(line, new LayoutParams(-1, dp(isToday ? 2 : 1)));
        return row;
    }

    private String monthShort(int month) {
        String[] m = {"янв.","фев.","мар.","апр.","май","июн.","июл.","авг.","сен.","окт.","ноя.","дек."};
        return m[Math.max(0, Math.min(11, month))];
    }

    // Keep focus navigation inside the calendar's day lanes.
    private boolean focusAdjacentDayCard(View currentCard, int direction) {
        ViewParent parent = currentCard.getParent();
        while (parent != null && !(parent instanceof LinearLayout)) parent = parent.getParent();
        if (!(parent instanceof LinearLayout)) return false;
        LinearLayout strip = (LinearLayout) parent;
        int cardIndex = strip.indexOfChild(currentCard);
        ViewParent rowParent = strip.getParent();
        while (rowParent != null && !(rowParent instanceof LinearLayout)) rowParent = rowParent.getParent();
        if (!(rowParent instanceof LinearLayout)) return false;
        LinearLayout dayRow = (LinearLayout) rowParent;
        int rowIndex = content.indexOfChild(dayRow);
        for (int i = rowIndex + direction; i >= 0 && i < content.getChildCount(); i += direction) {
            View candidate = content.getChildAt(i);
            if (!(candidate instanceof LinearLayout) || !(candidate.getTag() instanceof String)) continue;
            LinearLayout nextRow = (LinearLayout) candidate;
            if (nextRow.getChildCount() < 2 || !(nextRow.getChildAt(1) instanceof android.widget.HorizontalScrollView)) continue;
            android.widget.HorizontalScrollView scroll = (android.widget.HorizontalScrollView) nextRow.getChildAt(1);
            if (!(scroll.getChildAt(0) instanceof LinearLayout)) continue;
            LinearLayout nextStrip = (LinearLayout) scroll.getChildAt(0);
            if (nextStrip.getChildCount() == 0) return false;
            int target = Math.min(cardIndex, nextStrip.getChildCount() - 1);
            View targetCard = nextStrip.getChildAt(target);
            targetCard.requestFocus();
            targetCard.post(() -> {
                int left = targetCard.getLeft();
                scroll.smoothScrollTo(Math.max(0, left - dp(8)), 0);
            });
            return true;
        }
        return false;
    }

    /**
     * External Afisha titles often contain season/episode and release metadata
     * which are absent from Kinozal release titles. Search first by the clean
     * work title rather than the complete calendar label.
     */
    private String buildKinozalSearchQuery(AfishaExternalSources.Item item) {
        String title = item == null || item.title == null ? "" : item.title.trim();
        // Search by the main work title only. Calendar labels may append
        // episode names, season/episode numbers or release notes after / or :.
        int slash = title.indexOf('/');
        int colon = title.indexOf(':');
        int cut = slash < 0 ? colon : (colon < 0 ? slash : Math.min(slash, colon));
        if (cut > 0) title = title.substring(0, cut).trim();
        // Remove ALL trailing parenthetical qualifiers, not just the last one:
        // e.g. "Гарри Поттер (сериал) (1-2 серии)" -> "Гарри Поттер".
        String previous;
        do {
            previous = title;
            title = title.replaceAll("(?iu)\\s*\\([^()]*\\)\\s*$", "").trim();
        } while (!title.equals(previous));
        title = title.replaceAll("(?iu)\\s*[-–:]\\s*(?:\\d+\\s*сезон|сезон\\s*\\d+|\\d+\\s*серии?).*$", "");
        title = title.replaceAll("(?iu)\\s+серия\\s*\\d+.*$", "");
        title = title.replaceAll("\\s+", " ").trim();
        return title.isEmpty() && item != null && item.title != null ? item.title.trim() : title;
    }

    private void addCard(LinearLayout strip, AfishaExternalSources.Item item, int widthPx) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(3), dp(3), dp(3), dp(7));
        card.setBackground(shape(CARD, accent));
        card.setFocusable(true);
        card.setFocusableInTouchMode(false);
        card.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        card.setClickable(searchListener != null);
        card.setOnClickListener(v -> {
            String query = buildKinozalSearchQuery(item);
            if (searchListener != null && !query.isEmpty()) searchListener.search(query);
        });
        card.setOnFocusChangeListener((v, focused) ->
                v.setBackground(shape(focused ? Color.rgb(48, 57, 65) : CARD, accent)));
        card.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                return focusAdjacentDayCard(card, 1);
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                return focusAdjacentDayCard(card, -1);
            }
            return false;
        });
        int posterHeight = dp(178);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(widthPx, -2);
        cp.setMargins(dp(3), dp(2), dp(7), dp(6));
        strip.addView(card, cp);

        FrameLayout imageFrame = new FrameLayout(activity);
        imageFrame.setBackground(shape(PANEL, 0));
        imageFrame.setClipToOutline(true);
        card.addView(imageFrame, new LayoutParams(-1, posterHeight));
        ImageView poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
        poster.setImageResource(R.drawable.kinozal_poster_placeholder);
        imageFrame.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        String posterUrl = item.poster == null ? "" : item.poster.trim();
        if (!posterUrl.isEmpty()) loadPoster(poster, posterUrl, item.sourceUrl);

        TextView name = text(item.title == null ? "" : item.title, 13, Color.WHITE, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.setIncludeFontPadding(false);
        name.setPadding(dp(3), dp(2), dp(3), dp(2));
        // Two complete title lines need their own vertical space before episode metadata.
        card.addView(name, new LayoutParams(-1, dp(48)));

        // All Afisha cards share one fixed geometry and one metadata slot.
        // Content differs by category, but rows remain perfectly aligned.
        LinearLayout metadata = new LinearLayout(activity);
        metadata.setOrientation(VERTICAL);
        metadata.setPadding(dp(3), dp(3), dp(3), 0);
        card.addView(metadata, new LayoutParams(-1, dp(58)));

        if (filter == 1 || filter == 2) {
            String episodeInfo = item.episodeInfo == null ? "" : item.episodeInfo.trim();
            if (episodeInfo.isEmpty()) {
                String fallback = item.description == null ? "" : item.description.trim();
                episodeInfo = fallback;
            }
            TextView episode = text(episodeInfo, 12, accent, true);
            episode.setMaxLines(2);
            episode.setEllipsize(android.text.TextUtils.TruncateAt.END);
            episode.setGravity(Gravity.TOP);
            episode.setIncludeFontPadding(false);
            metadata.addView(episode, new LayoutParams(-1, dp(filter == 1 ? 34 : 58)));

            if (filter == 1) {
                TextView newSeason = text("Новый сезон", 12, MUTED, true);
                newSeason.setMaxLines(1);
                newSeason.setEllipsize(android.text.TextUtils.TruncateAt.END);
                newSeason.setIncludeFontPadding(false);
                metadata.addView(newSeason, new LayoutParams(-1, dp(22)));
            }
        } else {
            // Movie premieres use four fixed metadata rows: year, country,
            // genre and a reserved empty row. No synopsis or long description.
            String year = item.description == null ? "" : item.description.trim();
            String country = item.country == null ? "" : item.country.trim();
            String genre = item.genre == null ? "" : item.genre.trim();
            String[] lines = { year, country, genre, "" };
            for (String value : lines) {
                TextView detail = text(value, 11, MUTED, true);
                detail.setSingleLine(true);
                detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
                detail.setGravity(Gravity.TOP);
                detail.setIncludeFontPadding(false);
                metadata.addView(detail, new LayoutParams(-1, dp(14)));
            }
        }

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
        if (pendingLongPress != null) remoteHandler.removeCallbacks(pendingLongPress);
        if (decorOverlay != null && remoteHint != null) decorOverlay.removeView(remoteHint);
        remoteHint = null;
        decorOverlay = null;
    }
}
