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
                .setInputData(input(Kind.CALENDAR)).build();
        manager.enqueueUniquePeriodicWork("recover-CALENDAR", ExistingPeriodicWorkPolicy.KEEP, request);
        // An existing periodic worker may have hours left before its next run after an upgrade.
        LOCAL_WRITES.execute(() -> {
            try {
                if (Journal.get(c).dao().hasCalendarWork()) calendar(c);
            } catch (RuntimeException error) {
                Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
            }
        });
    }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        if (!"CALENDAR".equals(getInputData().getString("kind"))) return Result.success();
        return CalendarExport.drain(c) ? Result.success() : Result.retry();
    }

    static final class NeedsSetup extends Exception {
        NeedsSetup(String message) { super(message); }
    }
}
