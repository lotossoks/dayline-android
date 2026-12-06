package app.dayline;

import android.content.Context;
import java.time.ZoneOffset;

public final class BreakTimelineChecks {
    private static final long MINUTE = 60_000;
    private static final long START = 1_767_254_400_000L;
    private int checks;

    public static int run(Context context) {
        return new BreakTimelineChecks().timeline(context);
    }

    private int timeline(Context context) {
        String name = "break-timeline-test.db";
        context.deleteDatabase(name);
        try {
            long resumedAt = START + 100 * MINUTE;
            long lastSwitch;
            long requestId;
            Journal journal = Journal.open(context, name);
            try {
                JournalDao dao = journal.dao();
                check(dao.category("work").remindBreak && !dao.category("move").remindBreak,
                        "fresh work is opted in and movement is opted out");

                Entry imported = new Entry();
                imported.type = "work";
                imported.startTs = START - 240 * MINUTE;
                imported.endTs = START - 30 * MINUTE;
                dao.insertEvent(imported);
                start(dao, "work", START);
                check(status(journal, START).countdownUntil() == START + 90 * MINUTE,
                        "closed history cannot consume the new allowance");
                stop(dao, START + 89 * MINUTE);
                check(status(journal, START + 93 * MINUTE).countdownUntil() == 0, "idle has no countdown");

                start(dao, "work", resumedAt);
                long due = resumedAt + 90 * MINUTE;
                check(status(journal, resumedAt).countdownUntil() == due, "resumed work starts a full interval");
                check(status(journal, due - 1).requestId() == 0, "no reminder one millisecond before due");
                Breaks.Status reminder = status(journal, due);
                requestId = reminder.requestId();
                check(requestId > 0 && reminder.countdownUntil() == 0, "reminder is due at the boundary");
                check(reminder.entryId() == dao.active().id, "the reminder leaves the original entry running");

                switchTo(dao, "move", due);
                long late = due + 130 * MINUTE;
                Breaks.Status disabled = status(journal, late);
                check(disabled.requestId() == 0 && disabled.countdownUntil() == 0,
                        "an opted-out category can run beyond the threshold");
                Category move = dao.category("move");
                move.remindBreak = true;
                dao.saveCategory(move);
                check(status(journal, late).requestId() > requestId, "enabling the running category uses its own start");
                move.remindBreak = false;
                dao.saveCategory(move);
                check(status(journal, late).requestId() == 0, "disabling it withdraws the due request");

                lastSwitch = late + MINUTE;
                switchTo(dao, "work", lastSwitch);
                Breaks.Status fresh = status(journal, lastSwitch);
                check(fresh.requestId() == 0 && fresh.countdownUntil() == lastSwitch + 90 * MINUTE,
                        "a direct switch has no prompt and computes the next threshold");
            } finally {
                journal.close();
            }
            Journal reopened = Journal.open(context, name);
            try {
                check(status(reopened, lastSwitch + 45 * MINUTE).countdownUntil() == lastSwitch + 90 * MINUTE,
                        "reopening the journal retains the original deadline");
                Breaks.Status due = status(reopened, lastSwitch + 90 * MINUTE);
                check(due.requestId() > requestId, "late receiver delivers a new request for this entry");
                switchTo(reopened.dao(), "sleep", lastSwitch + 91 * MINUTE);
                check(status(reopened, lastSwitch + 250 * MINUTE).requestId() == 0, "sleep is opted out by default");
            } finally {
                reopened.close();
            }
            return checks;
        } finally {
            context.deleteDatabase(name);
        }
    }

    private static Breaks.Status status(Journal journal, long now) {
        return journal.runInTransaction(() -> Breaks.evaluate(journal, 90, now, ZoneOffset.UTC).status());
    }

    private void start(JournalDao dao, String type, long time) {
        check(dao.switchTo(type, 0, time), "start " + type + " from idle");
    }

    private void stop(JournalDao dao, long time) {
        switchTo(dao, dao.active().type, time);
    }

    private void switchTo(JournalDao dao, String type, long time) {
        check(dao.switchTo(type, dao.active().id, time), "switch active timer to " + type);
    }

    private void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
        checks++;
    }
}
