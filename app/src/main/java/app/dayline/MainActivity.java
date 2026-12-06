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
    private static final String TAG = "DaylineJournal";
    private static final int PAGE_SIZE = 30;
    private static final Locale RU = Locale.forLanguageTag("ru");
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
    private TextView more;
    private TextView elapsed;
    private TextView reminderButton;
    private long countdownUntil;
    private TextView countdown;
    private long requestId;
    private HistoryAdapter history;
    private Entry active;
    private DayDraft pendingDraft;
    private boolean resumed;
    private boolean switching;
    private boolean visibleState;
    private boolean notificationPromptPending;
    private int requestedLimit = PAGE_SIZE;
    private int scrollPosition;
    private int scrollTop;
    private boolean hasDetachedTasks;
    private long journalRevision;
    private int refreshVersion;
    private AlertDialog commentDialog;
    private EditText commentInput;
    private long commentId;
    private String commentActivity;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            requestedLimit = saved.getInt("historyLimit", PAGE_SIZE);
            scrollPosition = saved.getInt("scrollPosition");
            scrollTop = saved.getInt("scrollTop");
            notificationPromptPending = saved.getBoolean("notificationPromptPending");
        }

        getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 27 ? BG : GREEN);
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (Build.VERSION.SDK_INT >= 27 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        makeLayout();

        IntentFilter changes = new IntentFilter(Tracker.CHANGED);
        changes.addAction(Breaks.CHANGED);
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
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        rememberScroll();
        out.putInt("historyLimit", requestedLimit);
        out.putInt("scrollPosition", scrollPosition);
        out.putInt("scrollTop", scrollTop);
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
        weight(brand, text(this, "Dayline", 28, INK, true));
        brand.addView(button(this, "Настройки", false,
                () -> startActivity(new Intent(this, SettingsActivity.class))));
        add(root, brand, 0);

        journal = new ListView(this);
        journal.setDivider(null);
        journal.setItemsCanFocus(true);
        journal.setClipToPadding(false);
        journal.setPadding(dp(this, 20), 0, dp(this, 20), dp(this, 12));
        header = column(this);
        add(header, label(this, "Загрузка журнала…"), 8);
        journal.addHeaderView(header, null, false);
        LinearLayout footer = column(this);
        more = button(this, "Более ранние записи", false, () -> {
            requestedLimit += PAGE_SIZE;
            more.setEnabled(false);
            refresh();
        });
        more.setVisibility(View.GONE);
        add(footer, more, 4);
        journal.addFooterView(footer, null, false);
        history = new HistoryAdapter();
        journal.setAdapter(history);
        root.addView(journal, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private void refresh() {
        int version = ++refreshVersion;
        int limit = requestedLimit;
        Context context = getApplicationContext();
        JOURNAL_WORK.execute(() -> {
            try {
                var dao = Journal.get(context).dao();
                List<Category> categories = dao.categories();
                long revision = dao.latestEventId();
                Entry current = dao.active();
                // One extra row detects another page; a possible open entry is shown in its own card.
                List<Entry> entries = new ArrayList<>(dao.recent(limit + 2));
                entries.removeIf(entry -> entry.endTs == null);
                List<String> types = dao.typesWithSubcategories();
                boolean detached = !dao.detachedDrafts().isEmpty();
                DayDraft draft = dao.pendingDraft();
                main.post(() -> {
                    if (!resumed || isFinishing() || version != refreshVersion) return;
                    hasDetachedTasks = detached;
                    journalRevision = revision;
                    subjectTypes.clear();
                    subjectTypes.addAll(types);
                    render(categories, current, entries, draft, limit);
                    offerDraftOrPermission();
                });
            } catch (RuntimeException error) {
                Log.e(TAG, "Reading journal", error);
                main.post(() -> {
                    if (!resumed || isFinishing() || version != refreshVersion) return;
                    more.setEnabled(true);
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

    private void render(List<Category> categories, Entry current, List<Entry> entries,
            DayDraft draft, int limit) {
        rememberScroll();
        categoriesByType.clear();
        for (Category category : categories) categoriesByType.put(category.type, category);
        if (current == null || active == null || current.id != active.id) countdownUntil = 0;
        active = current;
        pendingDraft = draft;

        header.removeAllViews();
        activityButtons.clear();
        add(header, activeCard(), 4);
        add(header, activityGrid(categories), 14);
        reminderButton = button(this, "Время сделать перерыв", false, () -> startActivity(
                new Intent(this, BreakActivity.class).putExtra(Breaks.EXTRA_REQUEST_ID, requestId)));
        reminderButton.setVisibility(View.GONE);
        add(header, reminderButton, 8);
        TextView target = reminderButton;
        Breaks.getStatus(this, status -> {
            if (!resumed || target != reminderButton) return;
            requestId = status.requestId();
            countdownUntil = active != null && active.id == status.entryId() ? status.countdownUntil() : 0;
            target.setVisibility(requestId == 0 ? View.GONE : View.VISIBLE);
            updateElapsed();
        });
        if (draft != null) {
            add(header, button(this, "Незакрытые задачи на завтра", false, () -> openDraft(draft.id)), 12);
        }
        if (hasDetachedTasks) add(header, button(this, "Списки задач из удалённых записей", false,
                () -> startActivity(new Intent(this, DayTasksActivity.class))), 8);
        add(header, button(this, "Темы для психолога", false,
                () -> startActivity(new Intent(this, TopicActivity.class))), 8);
        LinearLayout feedHeading = row(this);
        weight(feedHeading, text(this, "Лента событий", 21, INK, true));
        feedHeading.addView(iconAction(R.drawable.ic_add, "Добавить запись", () -> editEntry(0)));
        add(header, feedHeading, 22);
        if (entries.isEmpty()) add(header, label(this, "Здесь появятся завершённые занятия"), 10);
        gap(header, 12);
        updateElapsed();

        more.setVisibility(entries.size() > limit ? View.VISIBLE : View.GONE);
        more.setEnabled(true);
        history.entries = entries.subList(0, Math.min(entries.size(), limit));
        history.notifyDataSetChanged();
        journal.setSelectionFromTop(scrollPosition, scrollTop);
        visibleState = true;
    }

    private void editEntry(long id) {
        startActivity(new Intent(this, EntryEditorActivity.class).putExtra(EntryEditorActivity.ENTRY_ID, id));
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
    }

    private View activeCard() {
        LinearLayout box = card(this);
        elapsed = null;
        countdown = null;
        if (active == null) {
            add(box, text(this, "Таймер остановлен", 18, INK, true), 0);
            return box;
        }
        Entry current = active;
        box.setBackground(bg(MINT, LINE, 20, this));
        add(box, label(this, "●  Сейчас идёт"), 0);
        add(box, text(this, activityName(current.type) + (current.subcategoryName == null ? "" : " · " + current.subcategoryName), 22, INK, true), 7);
        elapsed = text(this, "", 26, GREEN, true);
        add(box, elapsed, 6);
        countdown = label(this, "");
        countdown.setVisibility(View.GONE);
        add(box, countdown, 4);
        if (hasComment(current)) add(box, text(this, current.comment, 15, INK, false), 10);
        add(box, button(this, hasComment(current) ? "Изменить комментарий" : "Добавить комментарий",
                false, () -> editComment(current)), 10);
        return box;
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
            boolean running = active != null && active.type.equals(category.type);
            boolean pick = subjectTypes.contains(category.type);
            TextView control = button(this, (running ? "■" : "▶") + "  " + category.name + (pick ? "  ›" : ""),
                    running, () -> {
                if (pick) {
                    notificationPromptPending = true;
                    startActivity(SubcategoryPicker.intent(this, category.type, active == null ? 0 : active.id, journalRevision));
                } else switchActivity(category.type);
            });
            control.setMinHeight(dp(this, 72));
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

    private void switchActivity(String type) {
        if (switching) return;
        switching = true;
        ++refreshVersion;
        long expectedId = active == null ? 0 : active.id;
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
        if (elapsed == null || active == null) return;
        long now = System.currentTimeMillis();
        elapsed.setText(TimeMath.clock(now - active.startTs));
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
            if (resumed && !isFinishing()) offerDraftOrPermission();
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

    private void offerDraftOrPermission() {
        if (commentDialog != null) return;
        if (pendingDraft != null && !getPreferences(MODE_PRIVATE)
                .getBoolean("offeredDraft." + pendingDraft.id, false)) {
            openDraft(pendingDraft.id);
            return;
        }
        if (notificationPromptPending || active != null) {
            notificationPromptPending = false;
            requestNotifications();
        }
    }

    private void openDraft(long phaseId) {
        getPreferences(MODE_PRIVATE).edit().putBoolean("offeredDraft." + phaseId, true).apply();
        startActivity(new Intent(this, DayTasksActivity.class).putExtra("phaseId", phaseId));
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
        List<Entry> entries = Collections.emptyList();

        @Override public int getCount() { return entries.size(); }
        @Override public Entry getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Entry entry = getItem(position);
            HistoryRow row = recycled instanceof HistoryRow ? (HistoryRow) recycled : new HistoryRow();
            row.bind(entry);
            return row;
        }
    }

    private final class HistoryRow extends LinearLayout {
        private final TextView name;
        private final TextView range;
        private final TextView phase;
        private final TextView comment;
        private final ImageButton edit;
        private Entry entry;

        HistoryRow() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            LinearLayout box = card(MainActivity.this);
            name = text(MainActivity.this, "", 17, INK, true);
            range = label(MainActivity.this, "");
            phase = button(MainActivity.this, "Закрытие дня · фаза 1", false, () -> openDraft(entry.id));
            phase.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            comment = text(MainActivity.this, "", 15, INK, false);
            LinearLayout titleRow = row(MainActivity.this);
            weight(titleRow, name);
            edit = iconAction(R.drawable.ic_edit, "Изменить запись", () -> editEntry(entry.id));
            titleRow.addView(edit);
            add(box, titleRow, 0);
            add(box, range, 5);
            add(box, phase, 8);
            add(box, comment, 8);
            add(this, box, 0);
            gap(this, 10);
        }

        void bind(Entry entry) {
            this.entry = entry;
            String category = activityName(entry.type);
            String title = entry.subcategoryName == null || entry.subcategoryName.isEmpty()
                    ? category : category + " · " + entry.subcategoryName;
            name.setText(title);
            ZoneId zone = ZoneId.systemDefault();
            var start = Instant.ofEpochMilli(entry.startTs).atZone(zone);
            var end = Instant.ofEpochMilli(entry.endTs).atZone(zone);
            range.setText(DATE_TIME.format(start) + " — "
                    + (start.toLocalDate().equals(end.toLocalDate()) ? TIME.format(end) : DATE_TIME.format(end)));
            phase.setVisibility(entry.phaseOne ? View.VISIBLE : View.GONE);
            boolean hasText = hasComment(entry);
            comment.setVisibility(hasText ? View.VISIBLE : View.GONE);
            comment.setText(entry.comment);
            edit.setContentDescription("Изменить запись · " + title + " · " + DATE_TIME.format(start));
        }
    }
}
