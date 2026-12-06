package app.dayline;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class BreakSliderChecks {
    private static final String SNOOZE = "Отложить на 1 минуту";
    private static final String SLIDER = SNOOZE + ". Протяните ползунок до конца";
    private static final String STALE = "Это напоминание уже неактуально.";
    private static final String EXHAUSTED = "Все три отсрочки использованы.";
    private static final String TAKE = "Взял перерыв";
    private static final String SKIP = "Пропускаю сегодня";

    private final Instrumentation instrumentation;

    private BreakSliderChecks(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    /** Exercise the notification entry point and real journal on an isolated test installation. */
    public static void run(Instrumentation instrumentation) throws Exception {
        new BreakSliderChecks(instrumentation).run();
    }

    private void run() throws Exception {
        Context context = instrumentation.getTargetContext();
        Journal journal = Journal.get(context);
        SupportSQLiteDatabase db = journal.getOpenHelper().getWritableDatabase();
        long startedAt = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(3);
        check(journal.dao().active() == null, "Break UI check requires an idle test journal");
        check(journal.dao().switchTo("work", 0, startedAt), "seed a due break");
        long workId = journal.dao().active().id;
        // Pin a current reminder for this test even when an earlier scenario skipped the day.
        db.execSQL("INSERT OR REPLACE INTO break_reminder (singleton, request_id, trigger_at, "
                + "snooze_count, snoozed_until, skipped_at, handled_entry, notified_due) "
                + "VALUES (1, 2002, ?, 0, 0, 0, ?, 0)", new Object[]{System.currentTimeMillis() - 1, workId});
        long requestId = 2002;
        long from = System.currentTimeMillis();
        try {
            Activity stale = open(context, requestId - 1);
            awaitNode(STALE);
            check(node(SLIDER) == null && node(TAKE) == null && node(SKIP) == null,
                    "stale notification exposes no actions for the current reminder");
            instrumentation.runOnMainSync(stale::finish);
            check(snoozes(journal, from) == 0, "stale notification leaves the journal untouched");

            android.app.NotificationManager notifications = context.getSystemService(android.app.NotificationManager.class);
            android.app.PendingIntent action = null;
            for (var posted : notifications.getActiveNotifications()) {
                if ("break_reminders".equals(posted.getNotification().getChannelId())) action = posted.getNotification().contentIntent;
            }
            check(action != null, "actual break notification with an opening action");
            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(BreakActivity.class.getName(), null, false);
            Activity dismissed;
            try {
                action.send();
                dismissed = instrumentation.waitForMonitorWithTimeout(monitor, 5000);
                check(dismissed != null, "notification opens the reminder activity");
            } finally { instrumentation.removeMonitor(monitor); }
            awaitNode(SLIDER);
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            await(dismissed::isFinishing, "back dismisses the reminder screen");
            check(snoozes(journal, from) == 0, "back does not snooze");

            Activity current = open(context, requestId);
            AccessibilityNodeInfo slider = awaitNode(SLIDER);
            Rect bounds = new Rect();
            slider.getBoundsInScreen(bounds);
            int inset = Ui.dp(context, 28);
            int start = bounds.left + inset;
            int end = bounds.right - inset;
            int centerY = bounds.centerY();
            gesture(end, end, centerY, false, MotionEvent.ACTION_UP);
            gesture(start, end, centerY, true, MotionEvent.ACTION_CANCEL);
            gesture(start, (start + end) / 2, centerY, true, MotionEvent.ACTION_UP);
            check(node(SLIDER) != null && snoozes(journal, from) == 0,
                    "endpoint tap, canceled drag and short drag leave the reminder active");

            gesture(start, end, centerY, true, MotionEvent.ACTION_UP);
            await(() -> snoozes(journal, from) == 1, "full drag recorded once");
            await(current::isFinishing, "snooze returns from the reminder");
            check(!action(result -> Breaks.snooze(context, requestId, result)),
                    "duplicate delivery cannot snooze within the same minute");
            check(snoozes(journal, from) == 1, "duplicate did not record another metric");

            expireSnooze(db);
            current = open(context, requestId);
            slider = awaitNode(SLIDER);
            check(slider.performAction(AccessibilityNodeInfo.ACTION_CLICK),
                    "accessibility node exposes the snooze action");
            awaitNode("Подтвердите отсрочку на одну минуту.");
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            awaitNode(SLIDER);
            check(snoozes(journal, from) == 1, "dismissing the accessible confirmation does not snooze");
            check(awaitNode(SLIDER).performAction(AccessibilityNodeInfo.ACTION_CLICK),
                    "accessible confirmation can be reopened");
            check(awaitNode("Отложить").performAction(AccessibilityNodeInfo.ACTION_CLICK),
                    "accessible confirmation submits the snooze");
            await(() -> snoozes(journal, from) == 2, "accessible snooze recorded once");
            await(current::isFinishing, "accessible snooze returns from the reminder");

            expireSnooze(db);
            current = open(context, requestId);
            slider = awaitNode(SLIDER);
            slider.getBoundsInScreen(bounds);
            gesture(bounds.left + inset, bounds.right - inset, bounds.centerY(), true, MotionEvent.ACTION_UP);
            await(() -> snoozes(journal, from) == 3, "third allowed snooze recorded");
            await(current::isFinishing, "third snooze returns from the reminder");

            expireSnooze(db);
            current = open(context, requestId);
            awaitNode(EXHAUSTED);
            check(node(SLIDER) == null, "snooze is absent after three uses");
            awaitNode(SKIP);
            check(awaitNode(TAKE).performAction(AccessibilityNodeInfo.ACTION_CLICK), "take a break");
            await(current::isFinishing, "taking a break returns from the reminder");
            Entry breakEntry = journal.dao().active();
            check(breakEntry != null && "break".equals(breakEntry.type),
                    "taking a break started the break category");

            long resumed = Math.max(breakEntry.startTs + 1, System.currentTimeMillis() - 1);
            check(journal.dao().switchTo("work", breakEntry.id, resumed), "resume work after a break");
            long newRequest = requestId + 1;
            db.execSQL("UPDATE break_reminder SET request_id = ?, trigger_at = ?, snooze_count = 0, "
                    + "snoozed_until = 0, skipped_at = 0, handled_entry = ? WHERE singleton = 1", new Object[]{newRequest, resumed, journal.dao().active().id});
            current = open(context, newRequest);
            check(awaitNode(SKIP).performAction(AccessibilityNodeInfo.ACTION_CLICK), "skip today's break");
            await(current::isFinishing, "skipping returns from the reminder");
            check(journal.dao().active() != null && "work".equals(journal.dao().active().type),
                    "skipping leaves work active");
            check(!action(result -> Breaks.snooze(context, newRequest, result)),
                    "skip pauses reminders for the rest of the day");
        } finally {
            Entry active = journal.dao().active();
            if (active != null) journal.dao().switchTo(active.type, active.id, System.currentTimeMillis());
            // Clear the fixture and let the next check start from an idle journal.
            db.execSQL("DELETE FROM metric WHERE event_id >= ?", new Object[]{workId});
            db.execSQL("DELETE FROM event WHERE id >= ?", new Object[]{workId});
            db.execSQL("DELETE FROM break_reminder WHERE singleton = 1");
            Breaks.refresh(context);
        }
    }

    private Activity open(Context context, long id) {
        return instrumentation.startActivitySync(new Intent(context, BreakActivity.class)
                .setData(Uri.parse("dayline://break/" + id))
                .putExtra(Breaks.EXTRA_REQUEST_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static int snoozes(Journal journal, long from) {
        return journal.dao().metricCount("snooze", from, Long.MAX_VALUE);
    }

    private static void expireSnooze(SupportSQLiteDatabase db) {
        db.execSQL("UPDATE break_reminder SET snoozed_until = ? WHERE singleton = 1",
                new Object[]{System.currentTimeMillis() - 1});
    }

    private void gesture(int start, int end, int y, boolean move, int release) {
        long down = SystemClock.uptimeMillis();
        inject(down, MotionEvent.ACTION_DOWN, start, y);
        if (move) {
            for (int step = 1; step <= 8; step++) {
                SystemClock.sleep(20);
                inject(down, MotionEvent.ACTION_MOVE, start + (end - start) * step / 8, y);
            }
        }
        inject(down, release, end, y);
        instrumentation.waitForIdleSync();
    }

    private void inject(long down, int action, int x, int y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            check(instrumentation.getUiAutomation().injectInputEvent(event, true), "inject touch");
        } finally {
            event.recycle();
        }
    }

    private AccessibilityNodeInfo awaitNode(String label) {
        AtomicReference<AccessibilityNodeInfo> result = new AtomicReference<>();
        await(() -> {
            result.set(node(label));
            return result.get() != null;
        }, "visible text or accessibility label: " + label);
        return result.get();
    }

    private AccessibilityNodeInfo node(String label) {
        return find(instrumentation.getUiAutomation().getRootInActiveWindow(), label);
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo node, String label) {
        if (node == null) return null;
        if (label.equalsIgnoreCase(String.valueOf(node.getText()))
                || label.equalsIgnoreCase(String.valueOf(node.getContentDescription()))) return node;
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo match = find(node.getChild(index), label);
            if (match != null) return match;
        }
        return null;
    }

    private static boolean action(Consumer<Consumer<Boolean>> call) throws Exception {
        CountDownLatch ended = new CountDownLatch(1);
        AtomicReference<Boolean> accepted = new AtomicReference<>();
        call.accept(value -> {
            accepted.set(value);
            ended.countDown();
        });
        check(ended.await(5, TimeUnit.SECONDS), "reminder callback returned");
        return accepted.get();
    }

    private static void await(Supplier<Boolean> condition, String description) {
        long timeout = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < timeout) {
            if (condition.get()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError(description);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
