package app.dayline;

import android.content.Context;
import app.dayline.core.BreakRules;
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
            long requestId;
            long lastSwitch;
            Journal journal = Journal.open(context, name);
            try {
                JournalDao dao = journal.dao();
                Entry imported = new Entry();
                imported.type = "work";
                imported.startTs = START - 240 * MINUTE;
                imported.endTs = START - 30 * MINUTE;
                long importedId = dao.insertEvent(imported);
                check(dao.firstTrackedId() == 0, "imported rows have no tracking marker");

                start(dao, "work", START);
                Breaks.Evaluation first = evaluate(journal, START);
                check(dao.firstTrackedId() > importedId, "the first live start marks the boundary");
                check(first.active().previouslyTrackedMillis() == 0, "exclude migrated work from active time");
                check(first.state().triggerAt() == 0, "ignore elapsed time in migrated work");

                stop(dao, START + 89 * MINUTE);
                check(evaluate(journal, START + 93 * MINUTE).current() == null, "idle has no running timer");
                start(dao, "work", START + 94 * MINUTE);
                stop(dao, START + 94 * MINUTE + 30_000);
                long resumedAt = START + 100 * MINUTE;
                start(dao, "work", resumedAt);
                Breaks.Evaluation resumed = evaluate(journal, resumedAt);
                check(resumed.active().previouslyTrackedMillis() == 89 * MINUTE + 30_000,
                        "sum closed work intervals across both pauses");
                check(resumed.current().start() == resumedAt, "the foreground timer keeps the current start");
                long due = resumedAt + 30_000;
                check(evaluate(journal, due - 1).state().triggerAt() == 0, "idle gaps do not count toward the threshold");
                check(evaluate(journal, due).state().triggerAt() == due, "the last half minute reaches the threshold");

                switchTo(dao, "break", due);
                check(evaluate(journal, due).state().triggerAt() == 0, "taking a break clears a due request");
                stop(dao, due + MINUTE);
                start(dao, "work", due + 2 * MINUTE);
                Breaks.Evaluation afterBreak = evaluate(journal, due + 2 * MINUTE);
                check(afterBreak.active().previouslyTrackedMillis() == 0, "a different category ends the carryover");
                check(afterBreak.state().triggerAt() == 0, "work after a break starts without a request");

                long metricStart = due + 3 * MINUTE;
                stop(dao, metricStart);
                int gaplessBefore = dao.metricCount(JournalMetric.GAPLESS_SWITCH, metricStart, Long.MAX_VALUE);
                long nextStart = metricStart + 5 * MINUTE;
                start(dao, "move", nextStart);
                Breaks.Evaluation change = evaluate(journal, nextStart);
                requestId = change.state().requestId();
                check(change.state().triggerAt() == nextStart, "change of type after idle prompts at start");
                check(dao.metricCount(JournalMetric.GAPLESS_SWITCH, metricStart, Long.MAX_VALUE) == gaplessBefore,
                        "a paused change does not add a gapless metric");

                lastSwitch = nextStart + MINUTE;
                switchTo(dao, "work", lastSwitch);
                check(dao.metricCount(JournalMetric.GAPLESS_SWITCH, metricStart, Long.MAX_VALUE) == gaplessBefore + 1,
                        "a direct change adds one gapless metric");
            } finally {
                journal.close();
            }
            Journal reopened = Journal.open(context, name);
            try {
                Breaks.Evaluation restored = evaluate(reopened, lastSwitch);
                check(restored.state().requestId() == requestId, "reopening a v2 journal retains the existing request");
                check(BreakRules.available(restored.state(), restored.active(), lastSwitch, ZoneOffset.UTC),
                        "the persisted request remains due after reopening");
                switchTo(reopened.dao(), "sleep", lastSwitch + MINUTE);
                switchTo(reopened.dao(), "work", lastSwitch + 10 * MINUTE);
                Breaks.Evaluation afterSleep = evaluate(reopened, lastSwitch + 10 * MINUTE);
                check(afterSleep.state().triggerAt() == 0 && afterSleep.active().previouslyTrackedMillis() == 0,
                        "sleep resets a request and carryover even between evaluations");
            } finally {
                reopened.close();
            }
            return checks;
        } finally {
            context.deleteDatabase(name);
        }
    }

    private static Breaks.Evaluation evaluate(Journal journal, long now) {
        return journal.runInTransaction(() -> Breaks.evaluate(journal, 90, now, ZoneOffset.UTC));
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
