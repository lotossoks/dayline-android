package app.dayline;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Separate queues let Calendar Provider accept writes even when the cloud is offline. */
public final class SyncWork extends Worker {
    private static final ExecutorService LOCAL_WRITES = Executors.newSingleThreadExecutor();
    enum Kind { CALENDAR, DOCS }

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
    static void docs(Context c) { queue(c, Kind.DOCS); }

    static void retryNow(Context c, Kind kind) {
        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(SyncWork.class)
                .setInputData(input(kind)).setConstraints(network(kind)).build();
        WorkManager.getInstance(c).enqueueUniqueWork("manual-" + kind, ExistingWorkPolicy.REPLACE, work);
    }

    private static Constraints network(Kind kind) {
        return new Constraints.Builder().setRequiredNetworkType(kind == Kind.DOCS ? NetworkType.CONNECTED : NetworkType.NOT_REQUIRED).build();
    }

    private static Data input(Kind kind) {
        return new Data.Builder().putString("kind", kind.name()).build();
    }

    private static void queue(Context c, Kind kind) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SyncWork.class)
                .setInputData(input(kind)).setConstraints(network(kind))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build();
        WorkManager.getInstance(c).enqueueUniqueWork(kind.name(), ExistingWorkPolicy.APPEND_OR_REPLACE, request);
    }

    static void recover(Context c) {
        for (Kind kind : Kind.values()) {
            PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(SyncWork.class, 6, TimeUnit.HOURS)
                    .setInputData(input(kind)).setConstraints(network(kind)).build();
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("recover-" + kind.name(), ExistingPeriodicWorkPolicy.KEEP, request);
        }
    }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        Kind kind = Kind.valueOf(getInputData().getString("kind"));
        String statusKey = "status_" + kind.name();
        try {
            if (kind == Kind.CALENDAR) CalendarExport.drain(c);
            else DocsExport.drain(c);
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
