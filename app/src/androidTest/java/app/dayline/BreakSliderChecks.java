package app.dayline;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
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
        long startedAt = System.currentTimeMillis();
        long interval = TimeUnit.MINUTES.toMillis(Breaks.threshold(context));
        check(journal.dao().activeForegrounds().isEmpty(), "Break UI check requires an idle test journal");
        db.execSQL("DELETE FROM break_reminder");
        check(journal.dao().switchTo("work", 0, startedAt), "start an opted-in category");
        long workId = journal.dao().activeSubject("work", null).id;
        long from = System.currentTimeMillis();
        try {
            checkCategorySwitch(context, journal.dao(), startedAt);
            Activity stale = open(context, Long.MAX_VALUE);
            awaitNode(STALE);
            check(node(SLIDER) == null && node(TAKE) == null && node(SKIP) == null,
                    "stale notification exposes no actions for the current reminder");
            context.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            await(() -> {
                Notification timer = posted(context, "active_timers");
                return timer != null && timer.when == startedAt + interval
                        && timer.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
                        && timer.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN);
            }, "ongoing notification counts down to the entry deadline while Dayline is in the background");
            PendingIntent stopWork = posted(context, "active_timers").actions[0].actionIntent;
            check(journal.dao().switchTo("move", 0, System.currentTimeMillis()), "start an overlapping timer");
            Breaks.refresh(context);
            await(() -> {
                Notification timer = posted(context, "active_timers");
                if (timer == null || timer.actions == null || timer.actions.length != 1) return false;
                String labels = String.valueOf(timer.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
                return timer.when == startedAt + interval && timer.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
                        && labels.contains(journal.dao().category("work").name) && labels.contains(journal.dao().category("move").name)
                        && "Открыть таймеры".contentEquals(timer.actions[0].title);
            }, "parallel notification names both timers and opens their list with a shared countdown");
            instrumentation.runOnMainSync(stale::finish);
            check(snoozes(journal, from) == 0, "stale notification leaves the journal untouched");

            // Advance the fixture close to its deadline, then let the real scheduled wake deliver it.
            long earlier = System.currentTimeMillis() - interval + 1500;
            journal.runInTransaction(() -> {
                db.execSQL("UPDATE event SET start_ts=? WHERE id=?", new Object[]{earlier, workId});
                db.execSQL("UPDATE break_reminder SET series_start=? WHERE singleton=1", new Object[]{earlier});
            });
            Breaks.refresh(context);
            await(() -> posted(context, "break_reminders") != null, "threshold posts a break notification in background");
            check(journal.dao().activeSubject("work", null).id == workId, "crossing the threshold keeps the same timer running");
            long requestId;
            try (var row = db.query("SELECT request_id FROM break_reminder WHERE singleton = 1")) {
                check(row.moveToFirst(), "persisted reminder");
                requestId = row.getLong(0);
            }
            PendingIntent action = posted(context, "break_reminders").contentIntent;
            check(action != null, "actual break notification with an opening action");
            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(BreakActivity.class.getName(), null, false);
            Activity dismissed;
            try {
                try (var expanded = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        instrumentation.getUiAutomation().executeShellCommand("cmd statusbar expand-notifications"))) {
                    while (expanded.read() != -1) { /* wait for SystemUI */ }
                }
                AccessibilityNodeInfo title = awaitNode("Откройте напоминание, чтобы взять или отложить перерыв.");
                Rect noticeBounds = new Rect();
                title.getBoundsInScreen(noticeBounds);
                gesture(noticeBounds.centerX(), noticeBounds.centerX(), noticeBounds.centerY(), false, MotionEvent.ACTION_UP);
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
            Entry breakEntry = journal.dao().activeSubject("break", null);
            check(breakEntry != null && journal.dao().activeSubject("work", null).id == workId,
                    "taking a break starts rest and keeps work running");
            check(!action(result -> Breaks.take(context, requestId, null, result)),
                    "taking a break twice leaves the already-running rest alone");
            stopWork.send();
            await(() -> journal.dao().entry(workId).endTs != null, "previous notification's Stop matches the original work timer");
            check(journal.dao().activeSubject("break", null).id == breakEntry.id
                            && journal.dao().activeSubject("move", null) != null,
                    "a targeted stop preserves the other running timers");

            // Start the next fixture series far enough in the past to exercise skip without a real-time delay.
            check(journal.dao().switchTo("work", 0, System.currentTimeMillis() - interval - 1000),
                    "start the next work series");
            long newRequest = requestId + 1;
            current = open(context, newRequest);
            check(awaitNode(SKIP).performAction(AccessibilityNodeInfo.ACTION_CLICK), "skip today's break");
            await(current::isFinishing, "skipping returns from the reminder");
            check(journal.dao().activeSubject("work", null) != null,
                    "skipping leaves work active");
            check(!action(result -> Breaks.snooze(context, newRequest, result)),
                    "skip pauses reminders for the rest of the day");
        } finally {
            for (Entry active : journal.dao().activeForegrounds()) {
                journal.dao().switchTo(active.type, active.id, System.currentTimeMillis());
            }
            // Clear the fixture and let the next check start from an idle journal.
            db.execSQL("DELETE FROM metric WHERE event_id >= ?", new Object[]{workId});
            db.execSQL("DELETE FROM event WHERE id >= ?", new Object[]{workId});
            db.execSQL("DELETE FROM break_reminder WHERE singleton = 1");
            Breaks.refresh(context);
        }
    }

    private void checkCategorySwitch(Context context, JournalDao dao, long startedAt) {
        Activity settings = instrumentation.startActivitySync(new Intent(context, SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            check(awaitNode("Категории").performAction(AccessibilityNodeInfo.ACTION_CLICK), "open category list");
            String name = dao.category("work").name;
            for (boolean enabled : new boolean[]{false, true}) {
                check(awaitNode(name).performAction(AccessibilityNodeInfo.ACTION_CLICK), "open category settings");
                AccessibilityNodeInfo toggle = reachableNode("Напоминать о перерыве");
                check(toggle.isChecked() != enabled, "editor shows the persisted choice");
                toggle.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
                check(toggle.performAction(AccessibilityNodeInfo.ACTION_CLICK), "toggle break reminders");
                check(reachableNode("Сохранить").performAction(AccessibilityNodeInfo.ACTION_CLICK), "save category");
                await(() -> dao.category("work").remindBreak == enabled && node("Напоминать о перерыве") == null,
                        "category choice saved");
                await(() -> {
                    Notification timer = posted(context, "active_timers");
                    return timer != null && timer.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN) == enabled
                            && (enabled || timer.when == startedAt);
                }, "ongoing timer follows the edited category");
            }
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        } finally {
            instrumentation.runOnMainSync(settings::finish);
        }
    }

    private Activity open(Context context, long id) {
        return instrumentation.startActivitySync(new Intent(context, BreakActivity.class)
                .setData(Uri.parse("dayline://break/" + id))
                .putExtra(Breaks.EXTRA_REQUEST_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static Notification posted(Context context, String channel) {
        for (var posted : context.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (channel.equals(posted.getNotification().getChannelId())) return posted.getNotification();
        }
        return null;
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

    private AccessibilityNodeInfo reachableNode(String label) {
        AtomicReference<AccessibilityNodeInfo> result = new AtomicReference<>();
        await(() -> {
            AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
            result.set(find(root, label));
            if (result.get() != null) return true;
            AccessibilityNodeInfo scroll = findScrollable(root);
            if (scroll != null) scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            return false;
        }, "reachable control: " + label);
        return result.get();
    }

    private static AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node) {
        if (node == null || node.isScrollable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo scroll = findScrollable(node.getChild(i));
            if (scroll != null) return scroll;
        }
        return null;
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
