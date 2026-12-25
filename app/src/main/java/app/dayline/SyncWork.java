package app.dayline;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keep writing to the local Calendar Provider when the cloud is offline. */
public final class SyncWork extends Worker {
    private static final ExecutorService LOCAL_WRITES = Executors.newSingleThreadExecutor();
    enum Kind { CALENDAR }

    public SyncWork(@NonNull Context c, @NonNull WorkerParameters params) { super(c, params); }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("exports", Context.MODE_PRIVATE); }
    static void calendar(Context c) {
        Context app = c.getApplicationContext();
        if (CalendarExport.permitted(app) && prefs(app).contains("calendarId")) {
            LOCAL_WRITES.execute(() -> CalendarExport.drain(app));
        }
        queue(app, Kind.CALENDAR);
    }

    // Independent of the write queue: Room can already be empty while the system calendar
    // still has unsynced rows. Coalesce bursts and bound retries when an adapter is offline.
    static void checkDeliveryLater(Context c) {
        try {
            OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SyncWork.class)
                    .setInputData(new Data.Builder().putString("kind", "CHECK_DELIVERY").build())
                    .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInitialDelay(2, TimeUnit.MINUTES)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build();
            WorkManager.getInstance(c).enqueueUniqueWork("calendar-delivery", ExistingWorkPolicy.KEEP, request);
        } catch (RuntimeException error) {
            Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
        }
    }

    static void retryLater(Context c) {
        try {
            OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(SyncWork.class)
                    .setInputData(input(Kind.CALENDAR)).setInitialDelay(30, TimeUnit.SECONDS).build();
            WorkManager.getInstance(c).enqueueUniqueWork(Kind.CALENDAR.name(), ExistingWorkPolicy.KEEP, work);
        } catch (RuntimeException error) {
            // Periodic recovery still owns the queue. Do not report a committed provider write as failed.
            Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
        }
    }

    private static Data input(Kind kind) {
        return new Data.Builder().putString("kind", kind.name()).build();
    }

    private static void queue(Context c, Kind kind) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SyncWork.class)
                .setInputData(input(kind))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build();
        // Room owns pending edits. Never chain new work behind a sleeping palette retry.
        WorkManager.getInstance(c).enqueueUniqueWork(kind.name(), ExistingWorkPolicy.REPLACE, request);
    }

    static void recover(Context c) {
        WorkManager manager = WorkManager.getInstance(c);
        manager.cancelUniqueWork("recover-DOCS");
        manager.cancelUniqueWork("manual-DOCS");
        manager.cancelUniqueWork("DOCS");
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(SyncWork.class, 6, TimeUnit.HOURS)
                .setInputData(new Data.Builder().putString("kind", Kind.CALENDAR.name()).putBoolean("periodic", true).build()).build();
        manager.enqueueUniquePeriodicWork("recover-CALENDAR", ExistingPeriodicWorkPolicy.UPDATE, request);
        // An existing periodic worker may have hours left before its next run after an upgrade.
        LOCAL_WRITES.execute(() -> {
            try {
                if (Journal.get(c).dao().hasCalendarWork()) calendar(c);
                if (CalendarExport.permitted(c) && prefs(c).contains("calendarId")) checkDeliveryLater(c);
            } catch (RuntimeException error) {
                Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
            }
        });
    }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        String kind = getInputData().getString("kind");
        if ("CHECK_DELIVERY".equals(kind)) {
            boolean done = CalendarExport.checkDelivery(c, getRunAttemptCount() == 0);
            return done || getRunAttemptCount() >= 2 ? Result.success() : Result.retry();
        }
        if (!"CALENDAR".equals(kind)) return Result.success();
        boolean done = CalendarExport.drain(c);
        if (getInputData().getBoolean("periodic", false)) CalendarExport.checkDelivery(c, false);
        return done ? Result.success() : Result.retry();
    }

    static final class NeedsSetup extends Exception {
        NeedsSetup(String message) { super(message); }
    }
}
