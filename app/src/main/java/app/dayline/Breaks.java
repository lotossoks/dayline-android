package app.dayline;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.sqlite.db.SupportSQLiteDatabase;
import app.dayline.core.BreakRules;
import app.dayline.core.BreakRules.Activity;
import app.dayline.core.BreakRules.State;
import app.dayline.core.BreakRules.TypeSwitch;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class Breaks {
    public static final String EXTRA_REQUEST_ID = "app.dayline.break.REQUEST_ID";
    public static final String CHANGED = "app.dayline.break.CHANGED";
    private static final String CHANNEL = "break_reminders";
    private static final String PREFS = "break_settings";
    private static final String THRESHOLD = "threshold_minutes";
    private static final int NOTICE_ID = 11;
    private static final int ALARM_ID = 110;
    private static final int DEFAULT_THRESHOLD = 90;
    private static final ExecutorService SERIAL = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Accessed only by SERIAL. The epoch deadline lives in Room, independent of this handler.
    private static long armedAt = -1;
    private static Runnable inProcessWake;
    private static long availableRequestId;

    private Breaks() {}

    public static int threshold(Context context) {
        return BreakRules.threshold(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(THRESHOLD, DEFAULT_THRESHOLD));
    }

    public static void setThreshold(Context context, int minutes) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(THRESHOLD, BreakRules.threshold(minutes)).apply();
        refresh(context);
    }

    public static void changed(Context context, Entry before, Entry after, long now) {
        // Re-read the committed journal so rapid transitions and process death use the same path.
        refresh(context);
    }

    public static void refresh(Context context) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> refreshSafely(app));
    }

    static void refreshFromSystem(Context context, Runnable finished) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            try {
                armedAt = -1;
                refreshSafely(app);
            } finally {
                finished.run();
            }
        });
    }

    static void stopTracking(Context context, String type, long entryId) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            try {
                if (type != null && entryId > 0) {
                    Tracker.switchTo(app, type, entryId, System.currentTimeMillis());
                }
            } catch (RuntimeException error) {
                Log.e("DaylineBreaks", "Unable to stop tracking", error);
            }
            refreshSafely(app);
        });
    }

    public static final class Reminder {
        public final long id;
        public final int snoozeCount;
        public final boolean canSnooze;
        public final long snoozedUntil;

        private Reminder(State state) {
            id = state.requestId();
            snoozeCount = state.snoozeCount();
            canSnooze = snoozeCount < BreakRules.MAX_SNOOZES;
            snoozedUntil = state.snoozedUntil();
        }
    }

    public static void get(Context context, Consumer<Reminder> result) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            Evaluation evaluation = refreshSafely(app);
            Reminder reminder = evaluation != null && evaluation.available()
                    ? new Reminder(evaluation.state()) : null;
            MAIN.post(() -> result.accept(reminder));
        });
    }

    public static void snooze(Context context, long requestId, Consumer<Boolean> result) {
        resolve(context, requestId, true, result);
    }

    public static void skipToday(Context context, long requestId, Consumer<Boolean> result) {
        resolve(context, requestId, false, result);
    }

    private static void resolve(Context context, long requestId, boolean snooze, Consumer<Boolean> result) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            boolean wasChanged = false;
            try {
                Journal journal = Journal.get(app);
                wasChanged = journal.runInTransaction(() -> {
                    Evaluation evaluation = evaluate(app, journal);
                    State state = evaluation.state();
                    State next = snooze
                            ? BreakRules.snooze(state, evaluation.active(), requestId, evaluation.now(), evaluation.zone())
                            : BreakRules.skipToday(state, evaluation.active(), requestId, evaluation.now(), evaluation.zone());
                    if (state == next) return false;
                    save(journal.getOpenHelper().getWritableDatabase(), next);
                    if (snooze) journal.dao().log(JournalMetric.SNOOZE, evaluation.now(), evaluation.active().id());
                    return true;
                });
            } catch (RuntimeException error) {
                Log.e("DaylineBreaks", "Unable to save reminder action", error);
            }
            refreshSafely(app);
            boolean accepted = wasChanged;
            MAIN.post(() -> result.accept(accepted));
        });
    }

    public static void take(Context context, long requestId, Consumer<Boolean> result) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            boolean wasChanged = false;
            try {
                Journal journal = Journal.get(app);
                Evaluation evaluation = journal.runInTransaction(() -> evaluate(app, journal));
                if (evaluation.state().requestId() == requestId && evaluation.available()) {
                    for (Category category : journal.dao().categories()) {
                        if (Category.BREAK.equals(category.role)) {
                            wasChanged = Tracker.switchTo(app, category.type, evaluation.active().id(), evaluation.now());
                            break;
                        }
                    }
                }
            } catch (RuntimeException error) {
                Log.e("DaylineBreaks", "Unable to start a break", error);
            }
            refreshSafely(app);
            boolean accepted = wasChanged;
            MAIN.post(() -> result.accept(accepted));
        });
    }

    record Evaluation(State state, Activity current, Activity active, String label, int threshold,
                      long now, ZoneId zone) {
        private boolean available() {
            return BreakRules.available(state, active, now, zone);
        }
    }

    private static Evaluation refreshSafely(Context context) {
        try {
            Journal journal = Journal.get(context);
            Evaluation evaluation = journal.runInTransaction(() -> evaluate(context, journal));
            arm(context, BreakRules.nextWake(evaluation.state(), evaluation.active(),
                    evaluation.threshold(), evaluation.now(), evaluation.zone()));
            TimerService.update(context, evaluation.current(), evaluation.label());
            long requestId = evaluation.available() ? evaluation.state().requestId() : 0;
            if (requestId != availableRequestId) {
                availableRequestId = requestId;
                context.sendBroadcast(new Intent(CHANGED).setPackage(context.getPackageName()), "app.dayline.INTERNAL");
            }
            updateNotification(context, journal, evaluation);
            return evaluation;
        } catch (RuntimeException error) {
            Log.e("DaylineBreaks", "Unable to update the reminder", error);
            return null;
        }
    }

    private static Evaluation evaluate(Context context, Journal journal) {
        return evaluate(journal, threshold(context), System.currentTimeMillis(), ZoneId.systemDefault());
    }

    /** Run inside a Room transaction so history and the reminder cursor advance together. */
    static Evaluation evaluate(Journal journal, int threshold, long now, ZoneId zone) {
        JournalDao dao = journal.dao();
        SupportSQLiteDatabase db = journal.getOpenHelper().getWritableDatabase();
        State state = load(db);
        long firstTrackedId = dao.firstTrackedId();
        Entry entry = dao.active();
        Category category = entry == null ? null : dao.category(entry.type);
        boolean tracked = entry != null && firstTrackedId > 0 && entry.id >= firstTrackedId;
        long priorMillis = tracked ? previouslyTrackedMillis(db, entry, firstTrackedId) : 0;
        Activity current = entry == null ? null : new Activity(entry.id, entry.startTs, entry.type,
                category == null ? Category.OTHER : category.role, priorMillis);
        Activity active = tracked ? current : null;
        String label = category == null ? (current == null ? "" : current.type()) : category.name;
        boolean needsHistory = firstTrackedId > 0 && dao.latestEventId() > state.handledEntry();
        long latestResetId = needsHistory ? latestResetId(db, firstTrackedId, state.handledEntry()) : 0;
        TypeSwitch typeSwitch = needsHistory
                ? latestTypeSwitch(db, firstTrackedId, Math.max(state.handledEntry(), latestResetId), now) : null;
        State next = BreakRules.reconcile(state, active, typeSwitch, latestResetId, threshold, now, zone);
        if (!state.equals(next)) save(db, next);
        return new Evaluation(next, current, active, label, threshold, now, zone);
    }

    private static long previouslyTrackedMillis(SupportSQLiteDatabase db, Entry active, long firstTrackedId) {
        // Adjacent entries of the same type share the allowance. Only their closed durations count.
        try (Cursor cursor = db.query("SELECT COALESCE(SUM(MAX(0, end_ts - start_ts)), 0) FROM event "
                + "WHERE type = ? AND id >= ? AND id < ? AND end_ts IS NOT NULL AND id > COALESCE("
                + "(SELECT MAX(id) FROM event WHERE type <> ? AND id >= ? AND id < ?), 0)",
                new Object[]{active.type, firstTrackedId, active.id, active.type, firstTrackedId, active.id})) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    private static long latestResetId(SupportSQLiteDatabase db, long firstTrackedId, long handledEntry) {
        try (Cursor cursor = db.query("SELECT MAX(e.id) FROM event e JOIN category c ON c.type = e.type "
                + "WHERE e.id >= ? AND e.id > ? AND c.role IN ('break', 'sleep')",
                new Object[]{firstTrackedId, handledEntry})) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    private static TypeSwitch latestTypeSwitch(SupportSQLiteDatabase db, long firstTrackedId, long handledEntry,
                                               long now) {
        // Journal order recovers category changes from committed entries, including changes after idle.
        try (Cursor cursor = db.query("SELECT n.id, n.start_ts, n.type, nc.role, p.type, pc.role "
                + "FROM event n JOIN category nc ON nc.type = n.type "
                + "JOIN event p ON p.id = (SELECT id FROM event WHERE id < n.id AND id >= ? "
                + "ORDER BY id DESC LIMIT 1) JOIN category pc ON pc.type = p.type "
                + "WHERE n.id > ? AND n.start_ts <= ? ORDER BY n.id DESC",
                new Object[]{firstTrackedId, Math.max(handledEntry, firstTrackedId), now})) {
            while (cursor.moveToNext()) {
                Activity next = new Activity(cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getString(3));
                if (BreakRules.isTypeSwitch(cursor.getString(4), cursor.getString(5), next)) {
                    return new TypeSwitch(next.id(), next.start());
                }
            }
        }
        return null;
    }

    private static State load(SupportSQLiteDatabase db) {
        try (Cursor cursor = db.query("SELECT request_id, trigger_at, snooze_count, snoozed_until, "
                + "skipped_at, handled_entry, notified_due FROM break_reminder WHERE singleton = 1")) {
            if (!cursor.moveToFirst()) return State.empty();
            return new State(cursor.getLong(0), cursor.getLong(1), cursor.getInt(2), cursor.getLong(3),
                    cursor.getLong(4), cursor.getLong(5), cursor.getLong(6));
        }
    }

    private static void save(SupportSQLiteDatabase db, State state) {
        db.execSQL("INSERT OR REPLACE INTO break_reminder (singleton, request_id, trigger_at, snooze_count, "
                + "snoozed_until, skipped_at, handled_entry, notified_due) VALUES (1, ?, ?, ?, ?, ?, ?, ?)",
                new Object[]{state.requestId(), state.triggerAt(), state.snoozeCount(), state.snoozedUntil(),
                        state.skippedAt(), state.handledEntry(), state.notifiedDue()});
    }

    private static void arm(Context context, long deadline) {
        if (deadline == armedAt) return;
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        Intent intent = new Intent(context, BreakAlarmReceiver.class).setAction(BreakAlarmReceiver.WAKE);
        PendingIntent alarm = PendingIntent.getBroadcast(context, ALARM_ID, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (inProcessWake != null) MAIN.removeCallbacks(inProcessWake);
        inProcessWake = null;
        if (deadline == 0) {
            alarms.cancel(alarm);
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, alarm);
            inProcessWake = () -> refreshFromSystem(context, () -> {});
            MAIN.postDelayed(inProcessWake, Math.max(0, deadline - System.currentTimeMillis()));
        }
        armedAt = deadline;
    }

    @SuppressLint("MissingPermission") // Both the runtime permission and channel are checked below.
    private static void updateNotification(Context context, Journal journal, Evaluation evaluation) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!evaluation.available()) {
            manager.cancel(NOTICE_ID);
            return;
        }
        if (!BreakRules.shouldNotify(evaluation.state(), evaluation.active(), evaluation.now(), evaluation.zone())) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Напоминания о перерыве",
                NotificationManager.IMPORTANCE_DEFAULT);
        manager.createNotificationChannel(channel);
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE
                || (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)) return;
        long requestId = evaluation.state().requestId();
        Intent open = new Intent(context, BreakActivity.class).setData(Uri.parse("dayline://break/" + requestId))
                .putExtra(EXTRA_REQUEST_ID, requestId);
        PendingIntent content = PendingIntent.getActivity(context, NOTICE_ID, open, PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle("Время сделать перерыв")
                .setContentText("Откройте напоминание, чтобы взять или отложить перерыв.")
                .setContentIntent(content)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
        manager.notify(NOTICE_ID, notification);
        // Mark delivery after posting. If the process dies between them, the same notification ID is reused.
        journal.runInTransaction(() -> save(journal.getOpenHelper().getWritableDatabase(),
                BreakRules.markNotified(evaluation.state())));
    }
}
