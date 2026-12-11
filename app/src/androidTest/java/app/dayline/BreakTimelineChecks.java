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
        long due = START + 90 * MINUTE;
        long subject;
        long studyId;
        try {
            Journal initial = Journal.open(context, name);
            try {
                JournalDao dao = initial.dao();
                subject = dao.subcategories("study").get(0).id;
                check(dao.category("work").remindBreak && !dao.category("move").remindBreak,
                        "fresh work is opted in and movement is opted out");
                check(dao.switchTo("move", 0, START - 10 * MINUTE), "start opted-out movement");
                check(dao.switchTo("work", 0, START), "start first eligible timer");
                long work = dao.activeSubject("work", null).id;
                check(dao.switchSubject("study", subject, 0, -1, START + 20 * MINUTE), "start overlapping study");
                studyId = dao.activeSubject("study", subject).id;
                check(dao.switchTo("work", work, START + 40 * MINUTE), "stop just the first timer");
                // All writes above occur before the first evaluation, as with rapidly queued taps.
                check(status(initial, START + 40 * MINUTE).countdownUntil() == due,
                        "remaining study inherits the original work deadline");
                dao.saveClosed(0, "work", START - 10 * MINUTE, START + 60 * MINUTE, "manual overlap");
                check(dao.deleteClosed(work), "delete the original closed work record");
                check(status(initial, due - 1).countdownUntil() == due, "manual edits cannot move the deadline");
            } finally { initial.close(); }
            Journal journal = Journal.open(context, name);
            try {
                JournalDao dao = journal.dao();
                check(status(journal, due - 1).requestId() == 0, "no early reminder after process restart");
                long request = status(journal, due).requestId();
                check(request > 0, "late receiver opens the original request at the boundary");
                long restSubject = dao.saveSubcategory("break", 0, "Прогулка");
                check(!take(journal, request, Long.MAX_VALUE, due), "an invalid selection leaves the request actionable");
                check(dao.switchSubject("break", restSubject, 0, -1, due), "rest already running in parallel");
                long rest = dao.activeSubject("break", restSubject).id;
                check(take(journal, request, restSubject, due), "acknowledge the selected running rest");
                check(dao.activeSubject("break", restSubject).id == rest && dao.activeSubject("study", subject).id == studyId,
                        "taking a running rest preserves its start and the overlapping study");
                check(status(journal, due + MINUTE).requestId() == 0 && !take(journal, request, restSubject, due + MINUTE),
                        "taking the break consumes the request exactly once");
                check(dao.switchTo("study", studyId, due + 2 * MINUTE), "stop last eligible timer");
                check(status(journal, due + 3 * MINUTE).countdownUntil() == 0, "opted-out timers have no countdown");
                long restart = due + 5 * MINUTE;
                check(dao.switchTo("work", 0, restart), "restart after a gap");
                long nextDue = restart + 90 * MINUTE;
                check(status(journal, restart).countdownUntil() == nextDue, "a new series receives a full interval");
                check(dao.switchTo("break", rest, restart + MINUTE), "stop the rest only");
                long fresh = status(journal, nextDue).requestId();
                check(fresh > request && take(journal, fresh, restSubject, nextDue), "start a new rest from the next reminder");
                check(dao.activeSubject("break", restSubject).id != rest && dao.activeSubject("work", null) != null,
                        "a new rest starts without closing work");
                check(dao.archiveCategory("work", nextDue + MINUTE), "archive a running eligible category");

                Category move = dao.category("move");
                move.remindBreak = true;
                dao.saveCategory(move);
                check(status(journal, nextDue + MINUTE).requestId() > fresh,
                        "enabling a running category uses the start of its recorded interval");
                move.remindBreak = false;
                dao.saveCategory(move);
                check(status(journal, nextDue + MINUTE).requestId() == 0, "opting out withdraws the reminder");
            } finally { journal.close(); }
            return checks;
        } finally {
            context.deleteDatabase(name);
        }
    }

    private static Breaks.Status status(Journal journal, long now) {
        return journal.runInTransaction(() -> Breaks.evaluate(journal, 90, now, ZoneOffset.UTC).status());
    }

    private static boolean take(Journal journal, long request, Long subject, long now) {
        return journal.runInTransaction(() -> Breaks.startBreak(journal, request, subject, 90, now, ZoneOffset.UTC));
    }

    private void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
        checks++;
    }
}
