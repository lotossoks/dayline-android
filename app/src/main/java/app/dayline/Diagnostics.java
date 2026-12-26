package app.dayline;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Only known action codes, never a free-form event payload, a view label or a throwable. */
final class Diagnostics {
    static final int LIMIT = 1000;
    private static final int DAYS = 7;

    static final String ENTRY_ADD = "entry_add", ENTRY_EDIT = "entry_edit", ENTRY_SAVE = "entry_save",
            ENTRY_DELETE = "entry_delete", ENTRY_INVALID = "entry_invalid", ENTRY_CANCEL = "entry_cancel",
            ENTRY_MERGE = "entry_merge", ENTRY_EDIT_RUNNING = "entry_edit_running";
    static final String TIMELINE_DAY = "timeline_day", TIMELINE_TODAY = "timeline_today",
            TIMELINE_ADD = "timeline_add", TIMELINE_EDIT = "timeline_edit",
            FEED_ARCHIVE = "feed_archive", FEED_RECENT = "feed_recent";
    static final String CALENDAR_SELECT = "calendar_select", CALENDAR_SYNC = "calendar_sync",
            CALENDAR_RETRY = "calendar_retry", CALENDAR_SUCCESS = "calendar_success",
            CALENDAR_ERROR = "calendar_error", CALENDAR_DENIED = "calendar_denied",
            CALENDAR_CHECK = "calendar_check", CALENDAR_MISSING = "calendar_missing",
            CALENDAR_RESTORE = "calendar_restore", CALENDAR_CONFLICT = "calendar_conflict",
            CALENDAR_PALETTE = "calendar_palette", CALENDAR_INSERT = "calendar_insert",
            CALENDAR_UPDATE = "calendar_update", CALENDAR_LOCAL_DONE = "calendar_local_done",
            CALENDAR_REQUEUE = "calendar_requeue", CALENDAR_DIFFERENT = "calendar_different",
            SYNC_MANUAL = "sync_requested_manual", SYNC_AUTO = "sync_requested_auto",
            SYNC_WAITING = "sync_waiting", SYNC_FAILED = "sync_request_failed";
    static final String WIDGET_TAP = "widget_tap", WIDGET_STALE = "widget_stale",
            WIDGET_START = "widget_start", WIDGET_STOP = "widget_stop",
            TIMER_START = "timer_start", TIMER_STOP = "timer_stop", TIMER_STALE = "timer_stale",
            SUBJECT_PICK = "subject_pick", SUBJECT_CANCEL = "subject_cancel",
            NOTIFICATION_STOP = "notification_stop",
            BACKGROUND_START = "background_start", BACKGROUND_STOP = "background_stop";

    private static final Set<String> ALLOWED = new HashSet<>(Arrays.asList(
            ENTRY_ADD, ENTRY_EDIT, ENTRY_EDIT_RUNNING, ENTRY_SAVE, ENTRY_DELETE, ENTRY_INVALID, ENTRY_CANCEL, ENTRY_MERGE,
            TIMELINE_DAY, TIMELINE_TODAY, TIMELINE_ADD, TIMELINE_EDIT, FEED_ARCHIVE, FEED_RECENT,
            CALENDAR_SELECT, CALENDAR_SYNC, CALENDAR_RETRY, CALENDAR_SUCCESS, CALENDAR_ERROR,
            CALENDAR_DENIED, CALENDAR_CHECK, CALENDAR_MISSING, CALENDAR_RESTORE, CALENDAR_CONFLICT,
            CALENDAR_INSERT, CALENDAR_UPDATE, CALENDAR_LOCAL_DONE, CALENDAR_REQUEUE, CALENDAR_DIFFERENT,
            SYNC_MANUAL, SYNC_AUTO, SYNC_WAITING, SYNC_FAILED, CALENDAR_PALETTE, WIDGET_TAP, WIDGET_STALE, WIDGET_START, WIDGET_STOP, TIMER_START,
            TIMER_STOP, TIMER_STALE, SUBJECT_PICK, SUBJECT_CANCEL, NOTIFICATION_STOP,
            BACKGROUND_START, BACKGROUND_STOP, "recording_start", "recording_stop"));

    private static final Map<Class<?>, String> SCREENS = new HashMap<>();
    static {
        SCREENS.put(MainActivity.class, "screen_today");
        SCREENS.put(StatsActivity.class, "screen_stats");
        SCREENS.put(SettingsActivity.class, "screen_settings");
        SCREENS.put(EntryEditorActivity.class, "screen_entry");
        SCREENS.put(CategorySettingsActivity.class, "screen_categories");
        SCREENS.put(CategoryEditorActivity.class, "screen_category");
        SCREENS.put(SubcategorySettings.class, "screen_subjects");
        SCREENS.put(SubcategoryPicker.class, "screen_picker");
        SCREENS.put(BreakActivity.class, "screen_break");
        SCREENS.put(WidgetConfigActivity.class, "screen_widget");
        SCREENS.put(BackupActivity.class, "screen_backup");
        SCREENS.put(TimelineActivity.class, "screen_timeline");
        SCREENS.put(CalendarReviewActivity.class, "screen_calendar");
        ALLOWED.addAll(SCREENS.values());
    }

    static boolean widgetPicker(Context context) {
        return context instanceof SubcategoryPicker picker && picker.getIntent().getBooleanExtra("fromWidget", false);
    }

    static void screen(Activity screen) {
        record(screen, SCREENS.get(screen.getClass()));
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static synchronized void setEnabled(Context context, boolean enabled) {
        if (enabled == enabled(context)) return;
        if (!enabled) record(context, "recording_stop");
        prefs(context).edit().putBoolean("enabled", enabled).apply();
        if (enabled) record(context, "recording_start");
    }

    static int count(Context context) {
        return prefs(context).getInt("count", 0);
    }

    static synchronized void clear(Context context) {
        prefs(context).edit().remove("actions").remove("count").apply();
    }

    // One bounded preference. The clock is uptime, independent of local dates and time zones.
    static synchronized void record(Context context, String action) {
        if (!ALLOWED.contains(action) || !enabled(context)) return;
        SharedPreferences store = prefs(context);
        String previous = store.getString("actions", "");
        int count = count(context);
        if (count >= LIMIT) previous = previous.substring(previous.indexOf('\n') + 1);
        String row = SystemClock.elapsedRealtime() + " " + action + "\n";
        store.edit().putString("actions", previous + row).putInt("count", Math.min(count + 1, LIMIT)).apply();
    }

    private static JSONArray actions(Context context) throws JSONException {
        JSONArray result = new JSONArray();
        long previous = 0, offset = 0;
        for (String line : prefs(context).getString("actions", "").split("\n")) {
            int split = line.indexOf(' ');
            if (split <= 0) continue;
            String action = line.substring(split + 1);
            if (!ALLOWED.contains(action)) continue;
            long time;
            try { time = Long.parseLong(line.substring(0, split)); }
            catch (NumberFormatException ignored) { continue; }
            if (result.length() > 0) offset += Math.max(0, time - previous);
            result.put(new JSONObject().put("offsetMs", offset).put("action", action));
            previous = time;
        }
        return result;
    }

    static void write(Context context, Journal journal, OutputStream output, long now) throws Exception {
        JSONObject report = new JSONObject().put("format", "dayline-diagnostics").put("version", 1)
                .put("appVersion", context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName)
                .put("androidApi", Build.VERSION.SDK_INT)
                .put("notificationsEnabled", context.getSystemService(NotificationManager.class).areNotificationsEnabled());
        JSONObject calendar = new JSONObject().put("permission", CalendarExport.permitted(context))
                .put("selected", SyncWork.prefs(context).contains("calendarId"));
        var db = journal.getOpenHelper().getReadableDatabase();
        try (var queue = db.query("""
                SELECT (SELECT count(*) FROM event WHERE calendar_pending=1 AND end_ts IS NOT NULL),
                       (SELECT count(*) FROM event WHERE calendar_color_pending IS NOT NULL AND end_ts IS NOT NULL),
                       (SELECT count(*) FROM calendar_removal)
                """)) {
            queue.moveToFirst();
            calendar.put("pendingWrites", queue.getInt(0)).put("pendingColors", queue.getInt(1))
                    .put("pendingRemovals", queue.getInt(2));
        }
        // Provider delivery is independent of the Room queue. Never export provider IDs, text or account.
        if (calendar.getBoolean("permission") && calendar.getBoolean("selected")) {
            try {
                CalendarExport.Review state = CalendarExport.deliverySnapshot(context);
                calendar.put("providerChecked", state.checked()).put("providerWindowDays", 7)
                        .put("providerMissing", state.missing().size()).put("providerConflicts", state.conflicts().size())
                        .put("providerDifferent", state.different().size()).put("providerUnknown", state.unknown())
                        .put("providerWaiting", state.waiting().size()).put("withoutSyncId", state.withoutSyncId())
                        .put("providerAvailable", true);
            } catch (Exception unavailable) {
                calendar.put("providerAvailable", false);
            }
        }
        // An interval can have multiple overlapping neighbours. Count a restart at most once.
        try (var rows = db.query("""
                SELECT count(*), count(e.end_ts),
                       count(CASE WHEN e.end_ts-e.start_ts < 60000 THEN 1 END),
                       count(CASE WHEN EXISTS (
                           SELECT 1 FROM event p INDEXED BY index_event_end_ts
                           WHERE p.end_ts > e.start_ts-60000 AND p.end_ts <= e.start_ts
                             AND p.type=e.type AND p.subcategory_id IS e.subcategory_id
                             AND (p.start_ts<e.start_ts OR (p.start_ts=e.start_ts AND p.id<e.id))
                       ) THEN 1 END)
                FROM event e JOIN category c ON c.type=e.type
                WHERE c.background=0 AND e.start_ts BETWEEN ? AND ?
                """, new Object[]{now - TimeUnit.DAYS.toMillis(DAYS), now})) {
            rows.moveToFirst();
            report.put("activities", new JSONObject().put("windowDays", DAYS)
                    .put("started", rows.getInt(0)).put("closed", rows.getInt(1))
                    .put("shortUnder60s", rows.getInt(2)).put("restartedWithin60s", rows.getInt(3)));
        }
        report.put("calendar", calendar).put("recording", enabled(context)).put("actions", actions(context));
        output.write(report.toString(2).getBytes(StandardCharsets.UTF_8));
    }
}
