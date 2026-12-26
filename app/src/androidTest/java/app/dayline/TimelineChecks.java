package app.dayline;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import app.dayline.core.TimeMath;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Opt-in test on a disposable installation, including the home button and actual editor. */
final class TimelineChecks {
    private final Instrumentation test;

    private TimelineChecks(Instrumentation test) { this.test = test; }

    static void run(Instrumentation test) {
        Context context = test.getTargetContext();
        String name = "timeline-test.db";
        context.deleteDatabase(name);
        Journal isolated = Journal.open(context, name);
        try {
            checkLayout(isolated.dao());
        } finally {
            isolated.close();
            context.deleteDatabase(name);
        }
        new TimelineChecks(test).checkScreen(context);
    }

    private static void checkLayout(JournalDao dao) {
        ZoneId zone = ZoneId.of("Europe/Berlin");
        long now = Instant.parse("2025-03-30T12:05:12Z").toEpochMilli();
        long from = now - Timeline.DAY, hour = TimeMath.HOUR;
        insert(dao, "break", from - hour, from);
        insert(dao, "work", from - hour, from + 2 * hour);
        insert(dao, "office", from, from + hour);
        insert(dao, "study", from + hour, from + 2 * hour);
        insert(dao, "move", from + 2 * hour, from + 2 * hour + 50);
        insert(dao, "sleep", now - 16 * hour, null);
        insert(dao, "break", now, now + hour);
        Timeline page = Timeline.load(dao, now, zone);
        var cards = page.blocks();
        check(page.from() == from && cards.size() == 5, "24 elapsed hours across spring DST, half-open edges");
        check(cards.get(0).top() == from && cards.get(0).columns() == 2, "clip incoming interval");
        check(cards.get(1).category().background && cards.get(1).column() != cards.get(0).column()
                && cards.get(1).column() == cards.get(2).column(), "parallel mark and reuse at common edge");
        check(cards.get(3).columns() == 1 && cards.get(3).bottom() <= cards.get(4).top(), "short label gets its own width");
        check(cards.get(4).bottom() == now && cards.get(4).entry().endTs == null, "overnight running timer");
        var ticks = page.ticks();
        check(ticks.get(0) == from && ticks.get(ticks.size() - 1) == now
                && ticks.stream().noneMatch(t -> TimeMath.at(t, zone).startsWith("02:")), "no skipped-hour ticks");
        long late = page.suggestedStart(now, now);
        check(late + Timeline.STEP <= now && now - late - Timeline.STEP < 60_000, "last complete half hour");
        long evening = Instant.parse("2025-03-29T22:30:00Z").toEpochMilli();
        check(page.suggestedStart(evening, now) == evening
                && TimeMath.at(evening + Timeline.STEP, zone).equals("00:00"), "crossing midnight");
    }

    private static long insert(JournalDao dao, String type, long start, Long end) {
        Entry row = new Entry();
        row.type = type;
        row.startTs = start;
        row.endTs = end;
        return dao.insertEvent(row);
    }

    private void checkScreen(Context context) {
        JournalDao dao = Journal.get(context).dao();
        long now = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        var local = Instant.ofEpochMilli(now - Timeline.DAY - 3 * TimeMath.HOUR)
                .atZone(zone).withMinute(0).withSecond(0).withNano(0);
        long selected = local.toInstant().toEpochMilli();
        String tick = "Добавить запись · " + local.format(DateTimeFormatter.ofPattern("dd.MM HH:mm", TimeMath.RU));
        String note = "Таймлайн " + SystemClock.uptimeMillis();
        long parallel = insert(dao, "office", selected - 60_000, selected + TimeMath.HOUR);
        long live = insert(dao, "office", now - 900_000, null);
        Activity home = test.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        try {
            Activity first = opened(TimelineActivity.class, () -> tap(home, "Таймлайн"));
            await(() -> named(first, "Последние 24 часа") != null && !named(first, "На сутки вперёд").isEnabled()
                    && sheet(first).getScrollY() > 0, "fresh timeline starts at now");
            String runningTitle = "Идёт · В офисе";
            await(() -> card(first, runningTitle) != null, "active mark on timeline");
            Activity current = opened(EntryEditorActivity.class,
                    () -> test.runOnMainSync(() -> card(first, runningTitle).performClick()));
            await(() -> named(current, "Стоп") != null && named(current, "Окончание") == null,
                    "active card opens timer editor");
            tap(current, "Назад");
            await(first::hasWindowFocus, "back to live timeline");
            check(dao.entry(live).endTs == null, "back keeps timer running");
            tap(first, "На сутки назад");
            await(() -> named(first, tick) != null && named(first, "Сутки назад") != null, "previous window");
            test.runOnMainSync(() -> sheet(first).scrollTo(0, Ui.dp(context, 300)));
            int[] y = new int[1];
            test.runOnMainSync(() -> y[0] = sheet(first).getScrollY());
            Activity timeline = opened(TimelineActivity.class, () -> test.runOnMainSync(first::recreate));
            await(() -> named(timeline, tick) != null && sheet(timeline).getScrollY() == y[0] && y[0] > 0,
                    "archive and position restored");
            test.runOnMainSync(() -> named(timeline, tick).requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, named(timeline, tick).getWidth(), named(timeline, tick).getHeight()), true));
            Activity editor = opened(EntryEditorActivity.class, () -> tap(timeline, tick));
            check(editor.getIntent().getLongExtra(EntryEditorActivity.PREFILL_START, 0) == selected
                    && editor.getIntent().getLongExtra(EntryEditorActivity.PREFILL_END, 0) == selected + Timeline.STEP,
                    "tap beside a background interval opens a 30-minute draft");
            await(() -> {
                Spinner category = (Spinner) find(editor.getWindow().getDecorView(), v -> v instanceof Spinner);
                EditText comment = (EditText) find(editor.getWindow().getDecorView(), v -> v instanceof EditText);
                if (category == null || comment == null) return false;
                for (int i = 0; i < category.getCount(); i++) {
                    if ("Работа".equals(category.getItemAtPosition(i))) {
                        category.setSelection(i);
                        comment.setText(note);
                        return true;
                    }
                }
                return false;
            }, "select work");
            test.waitForIdleSync();
            tap(editor, "Сохранить");
            String title = "Изменить запись · Работа · "
                    + local.format(DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm:ss", TimeMath.RU));
            await(() -> timeline.hasWindowFocus() && named(timeline, "Сутки назад") != null
                    && card(timeline, title) != null, "saved card in same window");
            Entry saved = dao.periodEntries(selected, selected + Timeline.STEP).stream()
                    .filter(e -> note.equals(e.comment)).findFirst().orElseThrow();
            check(saved.startTs == selected && saved.endTs == selected + Timeline.STEP, "stored exact draft");
            Activity edit = opened(EntryEditorActivity.class,
                    () -> test.runOnMainSync(() -> card(timeline, title).performClick()));
            check(edit.getIntent().getLongExtra(EntryEditorActivity.ENTRY_ID, 0) == saved.id, "card opens original id");
            tap(edit, "Назад");
            await(timeline::hasWindowFocus, "back to timeline");
            tap(timeline, "На сутки вперёд");
            await(() -> named(timeline, "Последние 24 часа") != null && named(timeline, tick) == null, "next day");
            tap(timeline, "На сутки назад");
            await(() -> named(timeline, tick) != null, "previous day again");
            tap(timeline, "Сейчас");
            await(() -> named(timeline, "Последние 24 часа") != null && named(timeline, tick) == null
                    && !sheet(timeline).canScrollVertically(1), "jump to now");
            tap(timeline, "Назад");
            await(home::hasWindowFocus, "back to home");
        } finally {
            dao.deleteRunning(live);
            dao.deleteClosed(parallel);
            for (Entry entry : dao.periodEntries(selected, selected + Timeline.STEP))
                if (note.equals(entry.comment)) dao.deleteClosed(entry.id);
            test.runOnMainSync(home::finish);
        }
    }

    private Activity opened(Class<? extends Activity> type, Runnable open) {
        var monitor = test.addMonitor(type.getName(), null, false);
        try {
            open.run();
            Activity activity = test.waitForMonitorWithTimeout(monitor, 5000);
            check(activity != null, "open " + type.getSimpleName());
            test.waitForIdleSync();
            return activity;
        } finally {
            test.removeMonitor(monitor);
        }
    }

    private static ScrollView sheet(Activity screen) {
        return (ScrollView) find(screen.getWindow().getDecorView(), v -> v instanceof ScrollView);
    }

    private static View card(Activity screen, String prefix) {
        return find(screen.getWindow().getDecorView(), v -> String.valueOf(v.getContentDescription()).startsWith(prefix));
    }

    private static View named(Activity screen, String label) {
        return find(screen.getWindow().getDecorView(), v -> label.equals(v.getContentDescription())
                || v instanceof TextView text && label.contentEquals(text.getText()));
    }

    private static View find(View view, Predicate<View> match) {
        if (match.test(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), match);
                if (result != null) return result;
            }
        }
        return null;
    }

    private void tap(Activity screen, String label) {
        await(() -> {
            View button = named(screen, label);
            return button != null && button.isEnabled() && button.isShown() && button.performClick();
        }, "click " + label);
    }

    private void await(BooleanSupplier condition, String reason) {
        boolean[] ready = new boolean[1];
        for (int i = 0; i < 80; i++) {
            test.runOnMainSync(() -> ready[0] = condition.getAsBoolean());
            if (ready[0]) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError(reason);
    }

    private static void check(boolean passed, String reason) {
        if (!passed) throw new AssertionError(reason);
    }
}
