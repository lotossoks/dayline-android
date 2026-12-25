package app.dayline;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Space;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import app.dayline.core.TimeMath;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.dayline.Ui.*;

public final class MainActivity extends Activity {
    static final String SHOW_TIMERS = "app.dayline.SHOW_TIMERS";
    private static final String TAG = "DaylineJournal";
    private static final Locale RU = Locale.forLanguageTag("ru");
    private static final DateTimeFormatter FEED_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", RU);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm:ss", RU);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", RU);
    // Keep an accepted edit or tap ordered ahead of the replacement Activity's first read.
    private static final ExecutorService JOURNAL_WORK = Executors.newSingleThreadExecutor();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Category> categoriesByType = new HashMap<>();
    private final java.util.Set<String> subjectTypes = new java.util.HashSet<>();
    private final List<TextView> activityButtons = new ArrayList<>();
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            updateElapsed();
            main.postDelayed(this, 1000);
        }
    };
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (resumed && !switching) refresh();
        }
    };

    private ListView journal;
    private LinearLayout header;
    private LinearLayout feedHeader;
    private LinearLayout feedFooter;
    private final Map<TextView, Long> elapsedClocks = new HashMap<>();
    private TextView reminderButton;
    private long countdownUntil;
    private TextView countdown;
    private long requestId;
    private HistoryAdapter history;
    private List<Entry> active = Collections.emptyList();
    private TextView dateHeading;
    private boolean resumed;
    private boolean switching;
    private boolean visibleState;
    private boolean notificationPromptPending;
    private final Runnable refreshFeed = () -> {
        if (resumed && !switching) refresh();
    };
    private LocalDate archiveDay;
    private boolean scrollToFeed;
    private int scrollPosition;
    private int scrollTop;
    private long scrollEntryId;
    private static final int EDIT_ENTRY = 42;
    private long revealId;
    private long journalRevision;
    private int refreshVersion;
    private AlertDialog commentDialog;
    private EditText commentInput;
    private long commentId;
    private String commentActivity;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            if (saved.containsKey("archiveDay")) archiveDay = LocalDate.ofEpochDay(saved.getLong("archiveDay"));
            scrollToFeed = saved.getBoolean("scrollToFeed");
            scrollPosition = saved.getInt("scrollPosition");
            scrollTop = saved.getInt("scrollTop");
            scrollEntryId = saved.getLong("scrollEntryId");
            notificationPromptPending = saved.getBoolean("notificationPromptPending");
            revealId = saved.getLong("revealId");
        }

        getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 27 ? WHITE : GREEN);
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (Build.VERSION.SDK_INT >= 27 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        makeLayout();

        IntentFilter changes = new IntentFilter(Tracker.CHANGED);
        changes.addAction(Breaks.CHANGED);
        changes.addAction(Intent.ACTION_TIME_CHANGED);
        changes.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, changes, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerLegacyUpdates(changes);
        }
        if (saved != null && saved.containsKey("commentId")) {
            showComment(saved.getLong("commentId"), saved.getString("commentActivity"),
                    saved.getString("commentText"), saved.getInt("commentSelectionStart"),
                    saved.getInt("commentSelectionEnd"));
        }
    }

    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerLegacyUpdates(IntentFilter changes) {
        registerReceiver(receiver, changes, "app.dayline.INTERNAL", null);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!SHOW_TIMERS.equals(intent.getAction())) return;
        archiveDay = null;
        revealId = 0;
        scrollEntryId = 0;
        scrollToFeed = false;
        scrollPosition = 0;
        scrollTop = 0;
        visibleState = false;
        journal.setSelectionFromTop(0, 0);
        if (resumed) refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        Breaks.refresh(this);
        refresh();
        main.post(ticker);
    }

    @Override protected void onPause() {
        resumed = false;
        main.removeCallbacks(ticker);
        main.removeCallbacks(refreshFeed);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        rememberScroll();
        out.putLong("revealId", revealId);
        if (archiveDay != null) out.putLong("archiveDay", archiveDay.toEpochDay());
        out.putBoolean("scrollToFeed", scrollToFeed);
        out.putInt("scrollPosition", scrollPosition);
        out.putInt("scrollTop", scrollTop);
        out.putLong("scrollEntryId", scrollEntryId);
        out.putBoolean("notificationPromptPending", notificationPromptPending);
        if (commentDialog != null) {
            out.putLong("commentId", commentId);
            out.putString("commentActivity", commentActivity);
            out.putString("commentText", commentInput.getText().toString());
            out.putInt("commentSelectionStart", commentInput.getSelectionStart());
            out.putInt("commentSelectionEnd", commentInput.getSelectionEnd());
        }
    }

    @Override protected void onDestroy() {
        unregisterReceiver(receiver);
        main.removeCallbacksAndMessages(null);
        if (commentDialog != null) {
            commentDialog.setOnDismissListener(null);
            commentDialog.dismiss();
        }
        super.onDestroy();
    }

    private void makeLayout() {
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);

        LinearLayout brand = row(this);
        pad(brand, 20, 12);
        LinearLayout heading = column(this);
        add(heading, text(this, "Сегодня", 27, INK, true), 0);
        dateHeading = label(this, "");
        add(heading, dateHeading, 2);
        weight(brand, heading);
        TextView timeline = button(this, "Таймлайн", true, () -> startActivity(new Intent(this, TimelineActivity.class)));
        timeline.setContentDescription("Таймлайн");
        brand.addView(timeline);
        add(root, brand, 0);

        journal = new ListView(this);
        journal.setDivider(null);
        journal.setItemsCanFocus(true);
        journal.setClipToPadding(false);
        journal.setPadding(dp(this, 20), 0, dp(this, 20), dp(this, 12));
        header = column(this);
        add(header, label(this, "Загрузка журнала…"), 8);
        journal.addHeaderView(header, null, false);
        feedHeader = column(this);
        feedFooter = column(this);
        journal.addHeaderView(feedHeader, null, false);
        journal.addFooterView(feedFooter, null, false);
        history = new HistoryAdapter();
        journal.setAdapter(history);
        root.addView(journal, new LinearLayout.LayoutParams(-1, 0, 1));
        add(root, Navigation.bar(this), 0);
        setContentView(root);
    }

    private void refresh() {
        int version = ++refreshVersion;
        LocalDate selectedDay = archiveDay;
        long targetId = revealId;
        Context context = getApplicationContext();
        JOURNAL_WORK.execute(() -> {
            try {
                Journal database = Journal.get(context);
                var dao = database.dao();
                List<Category> all = dao.allCategories();
                List<Category> backgrounds = dao.backgroundCategories();
                List<Entry> runningBackgrounds = dao.activeBackgrounds();
                List<Category> categories = dao.categories();
                long revision = dao.foregroundRevision();
                List<Entry> current = dao.activeForegrounds();
                JournalFeed feed = database.runInTransaction(() -> JournalFeed.load(dao,
                        System.currentTimeMillis(), ZoneId.systemDefault(), selectedDay, targetId));
                List<String> types = dao.typesWithSubcategories();
                main.post(() -> {
                    if (!resumed || isFinishing() || version != refreshVersion) return;
                    categoriesByType.clear();
                    for (Category category : all) categoriesByType.put(category.type, category);
                    journalRevision = revision;
                    subjectTypes.clear();
                    subjectTypes.addAll(types);
                    archiveDay = feed.archiveDay();
                    render(categories, backgrounds, runningBackgrounds, current, feed);
                    main.removeCallbacks(refreshFeed);
                    main.postDelayed(refreshFeed, Math.max(0, feed.refreshAt() - System.currentTimeMillis()));
                    offerNotificationPermission();
                });
            } catch (RuntimeException error) {
                Log.e(TAG, "Reading journal", error);
                main.post(() -> {
                    if (!resumed || isFinishing() || version != refreshVersion) return;
                    for (TextView control : activityButtons) control.setEnabled(!switching);
                    if (visibleState) {
                        toast("Не удалось обновить журнал");
                    } else {
                        header.removeAllViews();
                        add(header, button(this, "Повторить загрузку журнала", false, this::refresh), 8);
                    }
                });
            }
        });
    }

    private void render(List<Category> categories, List<Category> backgrounds, List<Entry> runningBackgrounds,
            List<Entry> current, JournalFeed feed) {
        rememberScroll();
        countdownUntil = 0;
        active = current;
        dateHeading.setText(java.time.LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", RU)));

        header.removeAllViews();
        activityButtons.clear();
        elapsedClocks.clear();
        countdown = null;
        if (!active.isEmpty()) add(header, activeCard(), 2);
        add(header, text(this, "Занятия", 19, INK, true), active.isEmpty() ? 2 : 14);
        if (categories.isEmpty()) {
            add(header, button(this, "Настроить категории", false, () -> startActivity(new Intent(this, SettingsActivity.class))), 6);
        } else add(header, activityGrid(categories), 8);
        reminderButton = button(this, "Время сделать перерыв", false, () -> startActivity(
                new Intent(this, BreakActivity.class).putExtra(Breaks.EXTRA_REQUEST_ID, requestId)));
        reminderButton.setVisibility(View.GONE);
        add(header, reminderButton, 8);
        TextView target = reminderButton;
        Breaks.getStatus(this, status -> {
            if (!resumed || target != reminderButton) return;
            requestId = status.requestId();
            countdownUntil = status.countdownUntil();
            target.setVisibility(requestId == 0 ? View.GONE : View.VISIBLE);
            updateElapsed();
        });
        if (!backgrounds.isEmpty()) {
            add(header, text(this, "Фоновые отметки", 17, INK, true), 14);
            add(header, backgroundControls(backgrounds, runningBackgrounds), 6);
        }
        renderFeed(feed);
        updateElapsed();
    }

    private void renderFeed(JournalFeed feed) {
        feedHeader.removeAllViews();
        feedFooter.removeAllViews();
        LinearLayout feedHeading = row(this);
        weight(feedHeading, text(this, "Лента событий", 21, INK, true));
        feedHeading.addView(iconAction(R.drawable.ic_add, "Добавить запись", () -> editEntry(0)));
        add(feedHeader, feedHeading, 9);
        boolean archive = feed.archiveDay() != null;
        if (archive) {
            add(feedHeader, button(this, "К последним 24 часам", false, () -> showFeedDay(null)), 4);
        } else {
            add(feedHeader, label(this, "Последние 24 часа"), 2);
        }
        LinearLayout days = row(this);
        String olderLabel = archive ? "День раньше" : "Более ранние записи";
        if (feed.olderDay() != null) {
            weight(days, button(this, olderLabel, false, () -> showFeedDay(feed.olderDay())));
            if (feed.entries().size() > 4)
                add(feedFooter, button(this, olderLabel, false, () -> showFeedDay(feed.olderDay())), 4);
        }
        if (feed.newerDay() != null) {
            if (days.getChildCount() != 0)
                days.addView(new Space(this), new LinearLayout.LayoutParams(dp(this, 8), 1));
            weight(days, button(this, "День позже", false, () -> showFeedDay(feed.newerDay())));
        }
        if (days.getChildCount() != 0) add(feedHeader, days, 6);
        if (feed.entries().isEmpty()) {
            String empty = archive ? "За " + FEED_DATE.format(feed.archiveDay()) + " ранних записей нет"
                    : "За последние 24 часа нет завершённых записей";
            add(feedHeader, label(this, empty), 10);
        }
        gap(feedHeader, 8);

        history.feed = feed;
        history.notifyDataSetChanged();
        if (scrollToFeed) {
            scrollPosition = journal.getHeaderViewsCount() - 1;
            scrollTop = 0;
            scrollEntryId = 0;
            scrollToFeed = false;
        }
        long anchor = revealId != 0 ? revealId : scrollEntryId;
        if (anchor > 0) {
            for (int i = 0; i < feed.entries().size(); i++) {
                if (feed.entries().get(i).id == anchor) {
                    scrollPosition = journal.getHeaderViewsCount() + i;
                    if (revealId != 0) scrollTop = 0;
                    break;
                }
            }
        }
        revealId = 0;
        journal.setSelectionFromTop(scrollPosition, scrollTop);
        visibleState = true;
    }

    private void showFeedDay(LocalDate day) {
        Diagnostics.record(this, day == null ? Diagnostics.FEED_RECENT : Diagnostics.FEED_ARCHIVE);
        archiveDay = day;
        scrollToFeed = true;
        refresh();
    }

    private void editEntry(long id) {
        startActivityForResult(new Intent(this, EntryEditorActivity.class).putExtra(EntryEditorActivity.ENTRY_ID, id), EDIT_ENTRY);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EDIT_ENTRY || result != RESULT_OK) return;
        revealId = data == null ? 0 : data.getLongExtra(EntryEditorActivity.ENTRY_ID, 0);
        toast(revealId == 0 ? "Запись удалена" : "Запись сохранена");
    }

    private ImageButton iconAction(int icon, String description, Runnable action) {
        ImageButton button = new ImageButton(this);
        int size = dp(this, 48);
        button.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        button.setImageResource(icon);
        button.setContentDescription(description);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25216b58),
                bg(MINT, 0, 14, this), null));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void rememberScroll() {
        if (!visibleState || journal.getChildCount() == 0) return;
        scrollPosition = journal.getFirstVisiblePosition();
        scrollTop = journal.getChildAt(0).getTop() - journal.getPaddingTop();
        scrollEntryId = journal.getItemIdAtPosition(scrollPosition);
    }

    private View activeCard() {
        LinearLayout box = card(this);
        pad(box, 14, 11);
        box.setBackground(bg(0xff164c3d, 0, 16, this));
        add(box, text(this, "Сейчас идёт", 13, 0xffc4dcce, false), 0);
        for (Entry entry : active) {
            String name = activityName(entry.type) + (entry.subcategoryName == null ? "" : " · " + entry.subcategoryName);
            LinearLayout actions = row(this);
            LinearLayout details = column(this);
            add(details, text(this, name, 17, WHITE, true), 0);
            TextView elapsed = text(this, "", 16, WHITE, false);
            elapsedClocks.put(elapsed, entry.startTs);
            add(details, elapsed, 0);
            weight(actions, details);
            ImageButton comment = iconAction(R.drawable.ic_edit, (hasComment(entry) ? "Изменить комментарий" : "Добавить комментарий")
                    + (active.size() == 1 ? "" : " · " + name), () -> editComment(entry));
            actions.addView(comment);
            actions.addView(new Space(this), new LinearLayout.LayoutParams(dp(this, 6), 1));
            TextView stop = button(this, "Стоп", false, () -> switchActivity(entry.type, entry.id));
            stop.setContentDescription("Завершить · " + name);
            activityButtons.add(stop);
            actions.addView(stop);
            add(box, actions, 4);
            if (hasComment(entry)) add(box, text(this, entry.comment, 14, WHITE, false), 2);
        }
        countdown = text(this, "", 13, 0xffdeeddf, false);
        add(box, countdown, 2);
        return box;
    }

    private View backgroundControls(List<Category> categories, List<Entry> running) {
        Map<String, Entry> byType = new HashMap<>();
        for (Entry e : running) byType.put(e.type, e);
        LinearLayout actions = column(this);
        for (Category category : categories) {
            Entry session = byType.get(category.type);
            String since = session == null ? "" : "  ·  с " + Instant.ofEpochMilli(session.startTs)
                    .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm", RU));
            android.widget.Switch toggle = new android.widget.Switch(this);
            toggle.setText(category.name + since);
            toggle.setTextColor(INK);
            toggle.setTextSize(16);
            toggle.setChecked(session != null);
            toggle.setMinHeight(dp(this, 48));
            pad(toggle, 12, 4);
            toggle.setBackground(bg(session == null ? WHITE : MINT, LINE, 12, this));
            toggle.setContentDescription((session == null ? "Начать отметку · " : "Завершить отметку · ") + category.name);
            toggle.setOnCheckedChangeListener((view, checked) -> {
                view.setEnabled(false);
                Context c = getApplicationContext();
                JOURNAL_WORK.execute(() -> {
                    try {
                        boolean changed = Journal.get(c).dao().toggleBackground(category.type, session == null ? 0 : session.id,
                                System.currentTimeMillis(), Tracker.calendarSelection(c));
                        if (changed) {
                            Tracker.afterHistoryChange(c);
                            Diagnostics.record(c, session == null ? Diagnostics.BACKGROUND_START : Diagnostics.BACKGROUND_STOP);
                            if (session != null) Tracker.recordMerge(c, session.id);
                        }
                    } catch (RuntimeException error) {
                        Log.w(TAG, "Updating background interval", error);
                        main.post(() -> { if (resumed) toast("Не удалось изменить фоновую отметку"); });
                    } finally {
                        main.post(() -> { if (resumed) refresh(); });
                    }
                });
            });
            add(actions, toggle, actions.getChildCount() == 0 ? 0 : 4);
        }
        return actions;
    }

    private View activityGrid(List<Category> categories) {
        LinearLayout grid = column(this);
        LinearLayout pair = null;
        for (int i = 0; i < categories.size(); i++) {
            if (i % 2 == 0) {
                pair = row(this);
                add(grid, pair, i == 0 ? 0 : 8);
            } else {
                pair.addView(new Space(this), new LinearLayout.LayoutParams(dp(this, 8), 1));
            }
            Category category = categories.get(i);
            boolean anyRunning = active.stream().anyMatch(entry -> entry.type.equals(category.type));
            long plainId = active.stream().filter(entry -> entry.type.equals(category.type) && entry.subcategoryId == null)
                    .mapToLong(entry -> entry.id).findFirst().orElse(0);
            boolean pick = subjectTypes.contains(category.type);
            boolean running = pick ? anyRunning : plainId > 0;
            TextView control = button(this, category.name + (pick ? "  ›" : running ? "  ■" : ""),
                    running, () -> {
                if (pick) {
                    notificationPromptPending = true;
                    startActivity(SubcategoryPicker.intent(this, category.type, -1, journalRevision));
                } else switchActivity(category.type, plainId);
            });
            control.setMinHeight(dp(this, 48));
            control.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            if (!running) control.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20216b58), bg(WHITE, LINE, 12, this), null));
            android.graphics.drawable.GradientDrawable dot = bg(category.color, 0, 4, this);
            dot.setBounds(0, 0, dp(this, 8), dp(this, 8));
            control.setCompoundDrawables(dot, null, null, null);
            control.setCompoundDrawablePadding(dp(this, 8));
            control.setContentDescription((pick ? "Выбрать подкатегорию · " : running ? "Остановить " : "Запустить ") + category.name);
            control.setEnabled(!switching);
            activityButtons.add(control);
            pair.addView(control, new LinearLayout.LayoutParams(0, -2, 1));
        }
        if (pair != null && categories.size() % 2 != 0) {
            pair.addView(new Space(this), new LinearLayout.LayoutParams(dp(this, 8), 1));
            pair.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1));
        }
        return grid;
    }

    private void switchActivity(String type, long expectedId) {
        if (switching) return;
        switching = true;
        ++refreshVersion;
        long now = System.currentTimeMillis();
        for (TextView control : activityButtons) control.setEnabled(false);
        Context context = getApplicationContext();
        JOURNAL_WORK.execute(() -> {
            boolean changed;
            try {
                changed = Tracker.switchTo(context, type, expectedId, now);
            } catch (RuntimeException error) {
                Log.e(TAG, "Switching activity", error);
                main.post(() -> finishSwitch("Не удалось переключить занятие", false));
                return;
            }
            main.post(() -> finishSwitch(changed ? null : "Таймер уже изменился", changed));
        });
    }

    private void finishSwitch(String message, boolean changed) {
        if (isDestroyed() || isFinishing()) return;
        switching = false;
        notificationPromptPending |= changed;
        if (resumed) {
            if (message != null) toast(message);
            refresh();
        }
    }

    private void updateElapsed() {
        long now = System.currentTimeMillis();
        elapsedClocks.forEach((view, start) -> view.setText(TimeMath.clock(Math.max(0, now - start))));
        if (countdown != null) {
            countdown.setVisibility(countdownUntil > now ? View.VISIBLE : View.GONE);
            if (countdownUntil > now) countdown.setText("До перерыва · " + TimeMath.clock(countdownUntil - now + 999));
        }
    }

    private String activityName(String type) {
        Category category = categoriesByType.get(type);
        return category == null ? type : category.name;
    }

    private static boolean hasComment(Entry entry) {
        return entry.comment != null && !entry.comment.isEmpty();
    }

    private void editComment(Entry entry) {
        String note = hasComment(entry) ? entry.comment : "";
        showComment(entry.id, activityName(entry.type), note, note.length(), note.length());
    }

    private void showComment(long id, String activity, String note, int selectionStart, int selectionEnd) {
        LinearLayout form = column(this);
        pad(form, 20, 12);
        EditText input = input(this, "Комментарий", note, true);
        input.setMaxLines(8);
        int start = Math.max(0, Math.min(input.length(), selectionStart));
        int end = Math.max(0, Math.min(input.length(), selectionEnd));
        input.setSelection(start, end);
        add(form, input, 0);
        commentId = id;
        commentActivity = activity;
        commentInput = input;
        commentDialog = new AlertDialog.Builder(this)
                .setTitle(activity + " · комментарий")
                .setView(form)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сохранить", null)
                .create();
        commentDialog.setOnDismissListener(dialog -> {
            commentDialog = null;
            commentInput = null;
            if (resumed && !isFinishing()) offerNotificationPermission();
        });
        commentDialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        input.requestFocus();
        commentDialog.show();
        AlertDialog editor = commentDialog;
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> saveComment(id, editor, input));
    }

    private void saveComment(long id, AlertDialog editor, EditText input) {
        String note = input.getText().toString();
        View save = editor.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setEnabled(false);
        input.setEnabled(false);
        Context context = getApplicationContext();
        JOURNAL_WORK.execute(() -> {
            try {
                Journal.get(context).dao().comment(id, note);
                SyncWork.calendar(context);
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    editor.dismiss();
                    if (resumed) refresh();
                });
            } catch (RuntimeException error) {
                Log.e(TAG, "Saving comment", error);
                main.post(() -> {
                    if (isDestroyed() || isFinishing() || commentDialog != editor) return;
                    save.setEnabled(true);
                    input.setEnabled(true);
                    if (resumed) toast("Не удалось сохранить комментарий");
                });
            }
        });
    }

    private void offerNotificationPermission() {
        if (commentDialog != null) return;
        if (notificationPromptPending || !active.isEmpty()) {
            notificationPromptPending = false;
            requestNotifications();
        }
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                || getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false)) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 30);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private final class HistoryAdapter extends BaseAdapter {
        JournalFeed feed;

        @Override public int getCount() { return feed == null ? 0 : feed.entries().size(); }
        @Override public Entry getItem(int position) { return feed.entries().get(position); }
        @Override public long getItemId(int position) { return getItem(position).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Entry entry = getItem(position);
            HistoryRow row = recycled instanceof HistoryRow ? (HistoryRow) recycled : new HistoryRow();
            row.bind(entry, feed.startsDay(position) ? FEED_DATE.format(feed.completionDay(position)) : null, feed.zone());
            return row;
        }
    }

    private final class HistoryRow extends LinearLayout {
        private final TextView dayHeading;
        private final TextView name;
        private final TextView range;
        private final TextView comment;
        private final TextView duration;
        private final ImageButton edit;
        private Entry entry;

        HistoryRow() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            dayHeading = text(MainActivity.this, "", 16, INK, true);
            pad(dayHeading, 0, 7);
            if (Build.VERSION.SDK_INT >= 28) dayHeading.setAccessibilityHeading(true);
            add(this, dayHeading, 0);
            LinearLayout box = card(MainActivity.this);
            name = text(MainActivity.this, "", 17, INK, true);
            range = label(MainActivity.this, "");
            comment = text(MainActivity.this, "", 15, INK, false);
            LinearLayout titleRow = row(MainActivity.this);
            weight(titleRow, name);
            duration = text(MainActivity.this, "", 14, MUTED, true);
            pad(duration, 6, 0);
            titleRow.addView(duration);
            edit = iconAction(R.drawable.ic_edit, "Изменить запись", () -> editEntry(entry.id));
            titleRow.addView(edit);
            add(box, titleRow, 0);
            add(box, range, 5);
            add(box, comment, 8);
            add(this, box, 0);
            gap(this, 10);
        }

        void bind(Entry entry, String heading, ZoneId zone) {
            this.entry = entry;
            dayHeading.setVisibility(heading == null ? GONE : VISIBLE);
            dayHeading.setText(heading);
            String category = activityName(entry.type);
            String title = entry.subcategoryName == null || entry.subcategoryName.isEmpty()
                    ? category : category + " · " + entry.subcategoryName;
            Category owner = categoriesByType.get(entry.type);
            name.setText(owner != null && owner.background ? title + " · Фон" : title);
            android.graphics.drawable.GradientDrawable dot = bg(owner == null ? MUTED : owner.color, 0, 4, MainActivity.this);
            dot.setBounds(0, 0, dp(MainActivity.this, 8), dp(MainActivity.this, 8));
            name.setCompoundDrawablesRelative(dot, null, null, null);
            name.setCompoundDrawablePadding(dp(MainActivity.this, 8));
            duration.setText(durationLabel(entry.endTs - entry.startTs));
            var start = Instant.ofEpochMilli(entry.startTs).atZone(zone);
            var end = Instant.ofEpochMilli(entry.endTs).atZone(zone);
            range.setText(DATE_TIME.format(start) + " — "
                    + (start.toLocalDate().equals(end.toLocalDate()) ? TIME.format(end) : DATE_TIME.format(end)));
            boolean hasText = hasComment(entry);
            comment.setVisibility(hasText ? View.VISIBLE : View.GONE);
            comment.setText(entry.comment);
            edit.setContentDescription("Изменить запись · " + title + " · " + DATE_TIME.format(start));
        }
    }
}
