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
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import app.dayline.core.BreakRules;
import app.dayline.core.BreakRules.State;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
    private static Status lastStatus = Status.idle();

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
                    Diagnostics.record(app, Diagnostics.NOTIFICATION_STOP);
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

    public record Status(long entryId, long countdownUntil, long requestId) {
        private static Status idle() { return new Status(0, 0, 0); }
    }

    public static void getStatus(Context context, Consumer<Status> result) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            Evaluation evaluation = refreshSafely(app);
            Status status = evaluation == null ? Status.idle() : evaluation.status();
            MAIN.post(() -> result.accept(status));
        });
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
                            ? BreakRules.snooze(state, requestId, evaluation.now(), evaluation.zone())
                            : BreakRules.skipToday(state, requestId, evaluation.now(), evaluation.zone());
                    if (state == next) return false;
                    journal.dao().saveReminder(next);
                    if (snooze) journal.dao().log(JournalMetric.SNOOZE, evaluation.now(), evaluation.eligibleId());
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

    static void chooseBreak(Context context, long requestId, Consumer<Intent> picker, Consumer<Boolean> result) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            Journal journal = Journal.get(app);
            Evaluation e = refreshSafely(app);
            if (e != null && e.available() && e.state().requestId() == requestId) {
                Category rest = restCategory(journal.dao());
                if (rest != null && !journal.dao().subcategories(rest.type).isEmpty()) {
                    Intent intent = SubcategoryPicker.intent(app, rest.type, -1, -1)
                            .putExtra(EXTRA_REQUEST_ID, requestId);
                    MAIN.post(() -> picker.accept(intent));
                    return;
                }
            }
            take(app, requestId, null, result);
        });
    }

    static void take(Context context, long requestId, Long subject, Consumer<Boolean> result) {
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            boolean wasChanged = false;
            try {
                Journal journal = Journal.get(app);
                wasChanged = journal.runInTransaction(() -> startBreak(journal, requestId, subject,
                        threshold(app), System.currentTimeMillis(), ZoneId.systemDefault()));
                if (wasChanged) Tracker.notifyViews(app);
            } catch (RuntimeException error) {
                Log.e("DaylineBreaks", "Unable to start a break", error);
            }
            refreshSafely(app);
            boolean accepted = wasChanged;
            MAIN.post(() -> result.accept(accepted));
        });
    }

    /** A single transaction validates the request, starts the chosen rest and acknowledges the reminder. */
    static boolean startBreak(Journal journal, long requestId, Long subject, int threshold, long now, ZoneId zone) {
        Evaluation evaluation = evaluate(journal, threshold, now, zone);
        if (!evaluation.available() || evaluation.state().requestId() != requestId) return false;
        JournalDao dao = journal.dao();
        Category rest = restCategory(dao);
        if (rest == null) {
            // With no rest category left, the user can still acknowledge a break without starting a timer.
            if (subject != null) return false;
        } else if (dao.activeSubject(rest.type, subject) == null) {
            boolean started = subject == null ? dao.switchTo(rest.type, 0, now)
                    : dao.switchSubject(rest.type, subject, 0, -1, now);
            if (!started) return false;
        }
        dao.saveReminder(BreakRules.taken(evaluation.state()));
        return true;
    }

    private static Category restCategory(JournalDao dao) {
        for (Category category : dao.categories()) {
            if (Category.BREAK.equals(category.role)) return category;
        }
        return null;
    }

    record Evaluation(State state, List<TimerService.Timer> timers, long eligibleId,
                      int threshold, long now, ZoneId zone) {
        private boolean available() {
            return BreakRules.available(state, now, zone);
        }

        Status status() {
            long deadline = BreakRules.countdownUntil(state, threshold, now, zone);
            return new Status(eligibleId, deadline, available() ? state.requestId() : 0);
        }
    }

    private static Evaluation refreshSafely(Context context) {
        try {
            Journal journal = Journal.get(context);
            Evaluation evaluation = journal.runInTransaction(() -> evaluate(context, journal));
            arm(context, BreakRules.nextWake(evaluation.state(),
                    evaluation.threshold(), evaluation.now(), evaluation.zone()));
            Status status = evaluation.status();
            TimerService.update(context, evaluation.timers(), status);
            if (!status.equals(lastStatus)) {
                lastStatus = status;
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

    /** Read all visible timers and reconcile their shared reminder inside the caller's transaction. */
    static Evaluation evaluate(Journal journal, int threshold, long now, ZoneId zone) {
        JournalDao dao = journal.dao();
        var categories = new HashMap<String, Category>();
        for (Category category : dao.categories()) categories.put(category.type, category);
        var timers = new ArrayList<TimerService.Timer>();
        Entry first = null;
        for (Entry entry : dao.activeForegrounds()) {
            Category category = categories.get(entry.type);
            if (category == null) continue;
            String label = category.name;
            if (entry.subcategoryName != null && !entry.subcategoryName.isEmpty()) label += " · " + entry.subcategoryName;
            timers.add(new TimerService.Timer(entry.id, entry.startTs, entry.type, label));
            if (category.remindBreak && (first == null || entry.startTs < first.startTs
                    || (entry.startTs == first.startTs && entry.id < first.id))) first = entry;
        }
        State state = dao.reminderState();
        long firstId = first == null ? 0 : first.id;
        State next = BreakRules.reconcile(state.track(firstId, first == null ? 0 : first.startTs), threshold, now, zone);
        if (!state.equals(next)) dao.saveReminder(next);
        return new Evaluation(next, timers, firstId, threshold, now, zone);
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
        if (!BreakRules.shouldNotify(evaluation.state(), evaluation.now(), evaluation.zone())) return;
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
        journal.runInTransaction(() -> {
            JournalDao dao = journal.dao();
            if (dao.reminderState().equals(evaluation.state())) dao.saveReminder(BreakRules.markNotified(evaluation.state()));
        });
    }
}
