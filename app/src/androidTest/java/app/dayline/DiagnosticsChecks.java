package app.dayline;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

public final class DiagnosticsChecks {
    private int checks;

    public static int run(Context context) throws Exception {
        DiagnosticsChecks test = new DiagnosticsChecks();
        test.report(context);
        return test.checks;
    }

    private void report(Context context) throws Exception {
        // Keep the installed app's opt-in and its calendar account entirely separate.
        Context isolated = new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences("diagnostics-test-" + name, mode);
            }
        };
        String name = "diagnostics-test.db";
        context.deleteDatabase(name);
        context.deleteSharedPreferences("diagnostics-test-diagnostics");
        context.deleteSharedPreferences("diagnostics-test-exports");
        Journal journal = Journal.open(context, name);
        try {
            long now = System.currentTimeMillis();
            JournalDao dao = journal.dao();
            Category custom = new Category();
            custom.type = "private_type";
            custom.name = "private_name";
            custom.calendarTitle = "private_title";
            dao.saveCategory(custom);
            long first = dao.saveSubcategory(custom.type, 0, "private_subject");
            long second = dao.saveSubcategory(custom.type, 0, "private_other");
            long week = TimeUnit.DAYS.toMillis(7);
            interval(dao, custom.type, first, now - week - 5000, now - week - 4000);
            interval(dao, "sleep", null, now - week, now - week);
            interval(dao, custom.type, first, now - 520_000, now - 460_000);
            Entry repeat = interval(dao, custom.type, first, now - 400_000, now - 380_000);
            interval(dao, custom.type, second, now - 370_000, now - 360_000);
            interval(dao, "office", null, now - 350_000, now - 345_000);
            interval(dao, custom.type, first, now - 320_001, null);
            var db = journal.getOpenHelper().getWritableDatabase();
            db.execSQL("UPDATE event SET calendar_pending=1, calendar_color_pending=12,"
                    + "calendar_target=87654, calendar_event_id=98765, calendar_account='private@example.com' WHERE id=?",
                    new Object[]{repeat.id});
            db.execSQL("INSERT INTO calendar_removal(id, target, account) VALUES (4321,87654,'private@example.com')");
            SyncWork.prefs(isolated).edit().putLong("calendarId", 87654)
                    .putString("calendarAccount", "private@example.com").putString("calendarName", "private_calendar")
                    .putString("status_CALENDAR", "private_error").apply();

            Diagnostics.record(isolated, Diagnostics.ENTRY_ADD);
            JSONObject initial = read(isolated, journal, now);
            check(!initial.getBoolean("recording") && initial.getJSONArray("actions").length() == 0,
                    "no detail recording before opt-in");
            JSONObject activities = initial.getJSONObject("activities");
            check(activities.getInt("windowDays") == 7 && activities.getInt("started") == 5
                    && activities.getInt("closed") == 4 && activities.getInt("shortUnder60s") == 3,
                    "seven-day boundary, active interval, zero duration, exact minute and background");
            check(activities.getInt("restartedWithin60s") == 1,
                    "restart within 60s requires the same category and subject");
            JSONObject calendar = initial.getJSONObject("calendar");
            check(calendar.getBoolean("selected") && calendar.getInt("pendingWrites") == 1
                    && calendar.getInt("pendingColors") == 1 && calendar.getInt("pendingRemovals") == 1,
                    "report includes counts of calendar jobs without their contents");
            check(initial.has("appVersion") && initial.has("androidApi") && initial.has("notificationsEnabled")
                    && calendar.has("permission"), "versions and permissions are available without recording");

            Diagnostics.setEnabled(isolated, true);
            Diagnostics.record(isolated, "private_error");
            Diagnostics.record(isolated, Diagnostics.ENTRY_SAVE + "\n0 private_input");
            Diagnostics.record(isolated, Diagnostics.WIDGET_START);
            SystemClock.sleep(10);
            Diagnostics.record(isolated, Diagnostics.TIMER_STOP);
            Diagnostics.setEnabled(isolated, false);
            Diagnostics.record(isolated, Diagnostics.TIMELINE_DAY);
            JSONObject report = read(isolated, journal, now);
            JSONArray actions = report.getJSONArray("actions");
            check(actions.length() == 4 && actions.getJSONObject(0).getLong("offsetMs") == 0
                    && actions.getJSONObject(1).getString("action").equals(Diagnostics.WIDGET_START)
                    && actions.getJSONObject(2).getString("action").equals(Diagnostics.TIMER_STOP)
                    && actions.getJSONObject(2).getLong("offsetMs") > actions.getJSONObject(1).getLong("offsetMs")
                    && actions.getJSONObject(3).getString("action").equals("recording_stop"),
                    "only allowed actions in sequence, with relative elapsed time, retained after opt-out");
            String json = report.toString();
            check(!json.contains("private") && !json.contains("@") && !json.contains("87654")
                    && !json.contains("98765") && !json.contains("comment") && !json.contains("start_ts")
                    && !json.contains(String.valueOf(repeat.startTs)), "no free text, account, ids or interval dates");

            Diagnostics.setEnabled(isolated, true);
            for (int i = 0; i < Diagnostics.LIMIT; i++) Diagnostics.record(isolated, Diagnostics.ENTRY_EDIT);
            actions = read(isolated, journal, now).getJSONArray("actions");
            check(actions.length() == Diagnostics.LIMIT && actions.getJSONObject(0).getLong("offsetMs") == 0
                    && Diagnostics.ENTRY_EDIT.equals(actions.getJSONObject(0).getString("action")),
                    "old actions evicted and remaining offsets rebased");
            Diagnostics.record(isolated, Diagnostics.ENTRY_EDIT_RUNNING);
            actions = read(isolated, journal, now).getJSONArray("actions");
            check(Diagnostics.count(isolated) == 1000 && actions.length() == 1000
                    && Diagnostics.ENTRY_EDIT.equals(actions.getJSONObject(998).getString("action"))
                    && Diagnostics.ENTRY_EDIT_RUNNING.equals(actions.getJSONObject(999).getString("action")),
                    "after overflow the newest action is retained at the end of the rolling history");
            Diagnostics.clear(isolated);
            check(Diagnostics.enabled(isolated) && Diagnostics.count(isolated) == 0
                    && read(isolated, journal, now).getJSONArray("actions").length() == 0
                    && dao.entry(repeat.id).comment.equals(repeat.comment), "clear affects only recorded actions");
        } finally {
            journal.close();
            context.deleteDatabase(name);
            context.deleteSharedPreferences("diagnostics-test-diagnostics");
            context.deleteSharedPreferences("diagnostics-test-exports");
        }
    }

    private static Entry interval(JournalDao dao, String type, Long subject, long start, Long end) {
        Entry row = new Entry();
        row.type = type;
        row.comment = "private_comment";
        row.subcategoryId = subject;
        row.subcategoryName = subject == null ? null : "private_subject";
        row.startTs = start;
        row.endTs = end;
        row.id = dao.insertEvent(row);
        return row;
    }

    private static JSONObject read(Context context, Journal journal, long now) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Diagnostics.write(context, journal, output, now);
        return new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
    }

    private void check(boolean passed, String label) {
        checks++;
        if (!passed) throw new AssertionError(label);
    }

    /** Exercise the settings link and replace only the external system picker on a disposable install. */
    public static void runUi(Instrumentation test) throws Exception {
        Context context = test.getTargetContext();
        if (Diagnostics.enabled(context) || Diagnostics.count(context) != 0) {
            throw new AssertionError("diagnostics UI test requires an empty diagnostic log");
        }
        File file = File.createTempFile("diagnostics-test", ".json", context.getCacheDir());
        Activity settings = test.startActivitySync(new Intent(context, SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        Instrumentation.ActivityMonitor page = test.addMonitor(DiagnosticsActivity.class.getName(), null, false);
        Activity screen = null;
        try {
            tap(test, settings, "Диагностика");
            screen = test.waitForMonitorWithTimeout(page, 5000);
            if (screen == null) throw new AssertionError("settings did not open diagnostics");
            test.waitForIdleSync();
            tap(test, screen, "Записывать действия");
            if (!Diagnostics.enabled(context)) throw new AssertionError("opt-in did not take effect");
            Diagnostics.record(context, Diagnostics.TIMELINE_DAY);
            tap(test, screen, "Записывать действия");
            if (Diagnostics.enabled(context)) throw new AssertionError("opt-out did not take effect");

            pick(test, screen, new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null));
            if (file.length() != 0) throw new AssertionError("cancel wrote a file");
            pick(test, screen, new Instrumentation.ActivityResult(Activity.RESULT_OK,
                    new Intent().setData(Uri.fromFile(file))));
            awaitText(test, screen, "Отчёт сохранён.");
            JSONObject exported = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (!exported.getJSONArray("actions").toString().contains(Diagnostics.TIMELINE_DAY))
                throw new AssertionError("missing actions in saved report");
            tap(test, screen, "Очистить действия");
            if (Diagnostics.count(context) != 0) throw new AssertionError("clear failed");
        } finally {
            test.removeMonitor(page);
            Diagnostics.setEnabled(context, false);
            Diagnostics.clear(context);
            if (screen != null) test.runOnMainSync(screen::finish);
            test.runOnMainSync(settings::finish);
            file.delete();
        }
    }

    private static void pick(Instrumentation test, Activity activity, Instrumentation.ActivityResult result) throws Exception {
        IntentFilter filter = new IntentFilter(Intent.ACTION_CREATE_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("application/json");
        Instrumentation.ActivityMonitor monitor = test.addMonitor(filter, result, true);
        try {
            tap(test, activity, "Сохранить отчёт");
            test.waitForIdleSync();
            if (monitor.getHits() != 1) throw new AssertionError("expected one JSON document picker");
        } finally {
            test.removeMonitor(monitor);
        }
    }

    private static void tap(Instrumentation test, Activity activity, String label) {
        boolean[] clicked = {false};
        for (int i = 0; i < 80; i++) {
            test.runOnMainSync(() -> {
                View button = find(activity.getWindow().getDecorView(), label);
                while (button != null && !button.isClickable()) {
                    button = button.getParent() instanceof View parent ? parent : null;
                }
                if (button != null && button.isEnabled() && button.isShown()) {
                    // Switch toggles even when there is no separate OnClickListener.
                    button.performClick();
                    clicked[0] = true;
                }
            });
            if (clicked[0]) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError("cannot click " + label);
    }

    private static void awaitText(Instrumentation test, Activity activity, String label) {
        boolean[] found = {false};
        for (int i = 0; i < 80; i++) {
            test.runOnMainSync(() -> found[0] = find(activity.getWindow().getDecorView(), label) != null);
            if (found[0]) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError("missing status " + label);
    }

    private static View find(View view, String label) {
        if (label.equals(view.getContentDescription()) ||
                (view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
}
