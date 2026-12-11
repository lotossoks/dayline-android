package app.dayline;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;

public final class TimerService extends Service {
    private static final String CHANNEL = "active_timers";
    private static final String STOP = "app.dayline.timer.STOP";
    private static final String ENTRY = "entry";
    private static final String TYPE = "type";
    private static final int NOTICE_ID = 10;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Keep service lifecycle transitions on the main thread, including a stop during startup.
    private static Running desired;
    private static TimerService running;
    private static boolean starting;
    private Running shown;

    record Timer(long id, long start, String type, String label) {}
    private record Running(List<Timer> timers, long countdownUntil, boolean reminderDue) {}

    static void update(Context context, List<Timer> timers, Breaks.Status status) {
        MAIN.post(() -> {
            desired = timers.isEmpty() ? null : new Running(timers, status.countdownUntil(), status.requestId() > 0);
            reconcile(context);
        });
    }

    private static void reconcile(Context context) {
        if (running != null) {
            if (desired == null) running.stopSelf();
            else if (!desired.equals(running.shown)) running.show(desired);
            return;
        }
        if (desired == null || starting) return;
        try {
            starting = context.startForegroundService(new Intent(context, TimerService.class)) != null;
        } catch (IllegalStateException | SecurityException error) {
            // Some background launches are restricted. Breaks has already armed its persistent alarm.
            Log.w("DaylineTimer", "Foreground timer unavailable", error);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Работающие таймеры",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Текущие занятия и время до общего перерыва");
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        running = this;
        starting = false;
        // A sticky restart or a stop during startup still has to enter the foreground promptly.
        show(desired);
        if (intent != null && STOP.equals(intent.getAction())) {
            Breaks.stopTracking(this, intent.getStringExtra(TYPE), intent.getLongExtra(ENTRY, 0));
        } else if (desired == null) {
            Breaks.refresh(this);
        }
        return START_STICKY;
    }

    private void show(Running current) {
        Intent main = new Intent(this, MainActivity.class).setAction(MainActivity.SHOW_TIMERS)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 0, main, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_timer)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Build.VERSION.SDK_INT >= 31 ? Notification.CATEGORY_STOPWATCH : Notification.CATEGORY_SERVICE);
        if (Build.VERSION.SDK_INT >= 31) {
            notification.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (current == null) {
            notification.setContentTitle("Идёт учёт").setShowWhen(false);
        } else {
            List<Timer> timers = current.timers();
            if (timers.size() == 1) {
                Timer timer = timers.get(0);
                Intent stop = new Intent(this, TimerService.class).setAction(STOP)
                        .setData(Uri.parse("dayline://timer/" + timer.id()))
                        .putExtra(ENTRY, timer.id()).putExtra(TYPE, timer.type());
                PendingIntent stopAction = PendingIntent.getService(this, NOTICE_ID, stop, PendingIntent.FLAG_IMMUTABLE);
                notification.setContentTitle(timer.label()).setWhen(timer.start()).setUsesChronometer(true)
                        .addAction(new Notification.Action.Builder(null, "Стоп", stopAction).build())
                        .setContentText(current.countdownUntil() > 0 ? "До перерыва"
                                : current.reminderDue() ? "Время сделать перерыв" : "Идёт учёт");
            } else {
                var labels = new ArrayList<String>();
                for (Timer timer : timers) labels.add(timer.label());
                notification.setContentTitle("Активные таймеры · " + timers.size())
                        .setContentText(String.join(", ", labels))
                        .setStyle(new Notification.BigTextStyle().bigText(String.join("\n", labels)))
                        .setShowWhen(false)
                        .addAction(new Notification.Action.Builder(null, "Открыть таймеры", open).build());
                if (current.countdownUntil() > 0) notification.setSubText("До общего перерыва");
                else if (current.reminderDue()) notification.setSubText("Время сделать перерыв");
            }
            if (current.countdownUntil() > 0) {
                notification.setShowWhen(true).setUsesChronometer(true)
                        .setWhen(current.countdownUntil()).setChronometerCountDown(true);
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTICE_ID, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTICE_ID, notification.build());
        }
        shown = current;
    }

    @Override public void onDestroy() {
        if (running == this) running = null;
        super.onDestroy();
        reconcile(getApplicationContext());
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
