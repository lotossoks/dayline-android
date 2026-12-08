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
        queue(app, Kind.CALENDAR);
        if (CalendarExport.permitted(app) && prefs(app).contains("calendarId")) {
            LOCAL_WRITES.execute(() -> {
                try { CalendarExport.drain(app); }
                catch (Exception error) { /* The persistent worker handles retry and status. */ }
            });
        }
    }

    static void retryNow(Context c, Kind kind) {
        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(SyncWork.class)
                .setInputData(input(kind)).build();
        WorkManager.getInstance(c).enqueueUniqueWork("manual-" + kind, ExistingWorkPolicy.REPLACE, work);
    }

    private static Data input(Kind kind) {
        return new Data.Builder().putString("kind", kind.name()).build();
    }

    private static void queue(Context c, Kind kind) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SyncWork.class)
                .setInputData(input(kind))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build();
        WorkManager.getInstance(c).enqueueUniqueWork(kind.name(), ExistingWorkPolicy.APPEND_OR_REPLACE, request);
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
                if (!CalendarExport.permitted(c) || Journal.get(c).dao().pendingCalendarColors().isEmpty()) return;
                OneTimeWorkRequest repair = new OneTimeWorkRequest.Builder(SyncWork.class)
                        .setInputData(input(Kind.CALENDAR)).build();
                manager.enqueueUniqueWork("pending-calendar-colors", ExistingWorkPolicy.KEEP, repair);
            } catch (RuntimeException error) {
                android.util.Log.w("Dayline", "Periodic calendar recovery will retry", error);
            }
        });
    }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        if (!"CALENDAR".equals(getInputData().getString("kind"))) return Result.success();
        String statusKey = "status_CALENDAR";
        try {
            if (!CalendarExport.drain(c)) {
                prefs(c).edit().putString(statusKey, "События записаны. Ждём палитру календаря и повторим окраску.").apply();
                return Result.retry();
            }
            prefs(c).edit().remove(statusKey).apply();
            return Result.success();
        } catch (NeedsSetup e) {
            prefs(c).edit().putString(statusKey, e.getMessage()).apply();
            return Result.success(); // permission, account or destination changes explicitly re-enqueue
        } catch (Exception e) {
            prefs(c).edit().putString(statusKey, "Сохранено на телефоне. Повторим синхронизацию.").apply();
            return Result.retry();
        }
    }

    static final class NeedsSetup extends Exception {
        NeedsSetup(String message) { super(message); }
    }
}
