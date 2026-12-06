import app.dayline.core.BreakRules;
import app.dayline.core.BreakRules.Activity;
import app.dayline.core.BreakRules.State;
import java.time.Instant;
import java.time.ZoneId;

public final class BreakTest {
    private static final long MIN = 60_000;
    private static final long START = Instant.parse("2026-12-06T09:00:00Z").toEpochMilli();
    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    private static final Activity WORK = new Activity(1, START, "work", true);

    public static void main(String[] args) {
        thresholdBoundaries();
        restartingAfterIdle();
        switchingWhileDue();
        switchingWhileSnoozed();
        categoryOptInAndLiveSettings();
        lateAlarmAndRestart();
        threeSnoozes();
        skipUntilLocalMidnight();
        takingABreakAlreadyInProgress();
        System.out.println("BreakTest: 9/9 passed");
    }

    private static void thresholdBoundaries() {
        for (int[] setting : new int[][]{{12, 30}, {30, 30}, {75, 75}, {90, 90}, {120, 120}, {160, 120}}) {
            long due = START + setting[1] * MIN;
            State before = evaluate(State.empty(), WORK, setting[0], due - 1);
            equal(0, before.triggerAt(), "no early reminder");
            equal(due, BreakRules.nextWake(before, WORK, setting[0], due - 1, MOSCOW), "configured alarm");
            State at = evaluate(before, WORK, setting[0], due);
            equal(due, at.triggerAt(), "exact configured threshold opens request");
            check(BreakRules.shouldNotify(at, WORK, due, MOSCOW), "exact threshold is due");
        }
    }

    private static void restartingAfterIdle() {
        long stopped = START + 89 * MIN;
        State idle = evaluate(evaluate(State.empty(), WORK, 90, stopped), null, 90, stopped);
        equal(0, BreakRules.nextWake(idle, null, 90, stopped, MOSCOW), "stop cancels the alarm");
        long resumed = stopped + 5 * MIN;
        Activity next = new Activity(2, resumed, "work", true);
        State state = evaluate(idle, next, 90, resumed);
        equal(resumed + 90 * MIN, BreakRules.nextWake(state, next, 90, resumed, MOSCOW),
                "same category starts a new full interval");
        equal(0, evaluate(state, next, 90, resumed + MIN).triggerAt(), "old work does not count");
    }

    private static void switchingWhileDue() {
        long now = START + 30 * MIN;
        State due = evaluate(State.empty(), WORK, 30, now);
        Activity study = new Activity(2, now, "study", true);
        State switched = evaluate(due, study, 30, now);
        equal(0, switched.triggerAt(), "switch removes old request");
        equal(now + 30 * MIN, BreakRules.nextWake(switched, study, 30, now, MOSCOW), "switch starts full interval");
        State nextDue = evaluate(switched, study, 30, now + 30 * MIN);
        check(!BreakRules.available(due, study, now, MOSCOW), "an earlier evaluation cannot affect the new entry");
        check(BreakRules.snooze(nextDue, study, due.requestId(), now + 30 * MIN, MOSCOW) == nextDue,
                "old notification actions cannot change the new request");
        State stopped = evaluate(due, null, 30, now);
        equal(0, stopped.triggerAt(), "stopping deletes the current request");
    }

    private static void switchingWhileSnoozed() {
        long now = START + 30 * MIN;
        State due = evaluate(State.empty(), WORK, 30, now);
        State snoozed = BreakRules.snooze(due, WORK, due.requestId(), now, MOSCOW);
        Activity next = new Activity(2, now, "work", true);
        State switched = evaluate(snoozed, next, 30, now);
        equal(0, switched.snoozeCount(), "entry change resets the snooze count even with identical type and time");
        equal(now + 30 * MIN, BreakRules.nextWake(switched, next, 30, now, MOSCOW), "ignore the previous snooze");
    }

    private static void categoryOptInAndLiveSettings() {
        long now = START + 46 * MIN;
        State due = evaluate(State.empty(), WORK, 45, now);
        State later = evaluate(due, WORK, 60, now);
        equal(START + 60 * MIN, BreakRules.nextWake(later, WORK, 60, now, MOSCOW), "extending a threshold reschedules it");
        Activity disabled = new Activity(1, START, "work", false);
        State off = evaluate(due, disabled, 45, now);
        equal(0, off.triggerAt(), "disabling clears a due request");
        equal(0, BreakRules.nextWake(off, disabled, 45, now, MOSCOW), "disabled categories never schedule alarms");
        check(BreakRules.shouldNotify(evaluate(off, WORK, 45, now), WORK, now, MOSCOW), "re-enabling uses this entry's start");
        Activity custom = new Activity(3, START, "move", true);
        check(BreakRules.shouldNotify(evaluate(off, custom, 45, now), custom, now, MOSCOW), "opted-in ordinary category is eligible");
    }

    private static void lateAlarmAndRestart() {
        long due = START + 90 * MIN;
        long late = due + 47 * MIN;
        State state = evaluate(State.empty(), WORK, 90, late);
        equal(due, state.triggerAt(), "late delivery retains original threshold");
        State notified = BreakRules.markNotified(state);
        State reloaded = new State(notified.requestId(), notified.triggerAt(), notified.snoozeCount(),
                notified.snoozedUntil(), notified.skippedAt(), notified.handledEntry(), notified.notifiedDue());
        reloaded = evaluate(reloaded, WORK, 90, late + 1000);
        check(!BreakRules.shouldNotify(reloaded, WORK, late + 1000, MOSCOW), "restart cannot double-notify");
        check(BreakRules.available(reloaded, WORK, late + 1000, MOSCOW), "tap remains valid after restart");
    }

    private static void threeSnoozes() {
        long now = START + 30 * MIN;
        State state = evaluate(State.empty(), WORK, 30, now);
        long request = state.requestId();
        for (int i = 1; i <= 3; i++) {
            state = BreakRules.snooze(BreakRules.markNotified(state), WORK, request, now, MOSCOW);
            equal(i, state.snoozeCount(), "accepted drag counted once");
            equal(now + MIN, BreakRules.nextWake(state, WORK, 30, now, MOSCOW), "snooze deadline");
            check(!BreakRules.shouldNotify(state, WORK, now + MIN - 1, MOSCOW), "snooze cannot fire early");
            check(state == BreakRules.snooze(state, WORK, request, now + 1, MOSCOW), "duplicate pending drag is rejected");
            now += MIN;
            check(BreakRules.shouldNotify(state, WORK, now, MOSCOW), "new deadline is independently delivered");
        }
        check(state == BreakRules.snooze(state, WORK, request, now, MOSCOW), "fourth drag is rejected");
        check(state == BreakRules.skipToday(state, WORK, request + 1, now, MOSCOW), "stale action is rejected");
    }

    private static void skipUntilLocalMidnight() {
        long midnight = Instant.parse("2026-12-06T21:00:00Z").toEpochMilli();
        long now = midnight - 10 * MIN;
        State due = evaluate(State.empty(), WORK, 90, now);
        State skipped = BreakRules.skipToday(due, WORK, due.requestId(), now, MOSCOW);
        equal(midnight, BreakRules.nextWake(skipped, WORK, 90, now, MOSCOW), "reschedule at local midnight");
        equal(0, BreakRules.countdownUntil(skipped, WORK, 90, now, MOSCOW), "skip hides the countdown");
        Activity switched = new Activity(5, now + MIN, "study", true);
        State before = evaluate(skipped, switched, 90, midnight - 1);
        check(!BreakRules.available(before, switched, midnight - 1, MOSCOW), "switch cannot override skip");
        State after = evaluate(before, switched, 90, midnight);
        equal(switched.start() + 90 * MIN, BreakRules.countdownUntil(after, switched, 90, midnight, MOSCOW),
                "new day shows time left for the current entry");
        State same = evaluate(skipped, WORK, 90, midnight);
        check(BreakRules.shouldNotify(same, WORK, midnight, MOSCOW), "ongoing over-threshold entry is due at midnight");
        equal(Instant.parse("2026-03-09T04:00:00Z").toEpochMilli(),
                BreakRules.nextMidnight(Instant.parse("2026-03-08T05:30:00Z").toEpochMilli(), ZoneId.of("America/New_York")),
                "short DST day uses calendar midnight");
    }

    private static void takingABreakAlreadyInProgress() {
        long now = START + 30 * MIN;
        Activity rest = new Activity(9, START, "break", true);
        State due = evaluate(State.empty(), rest, 30, now);
        State taken = evaluate(BreakRules.taken(due), rest, 30, now + MIN);
        check(!BreakRules.available(taken, rest, now + MIN, MOSCOW), "acknowledging the active break resolves its request");
        equal(0, BreakRules.nextWake(taken, rest, 30, now + MIN, MOSCOW), "already taking a break");
        Activity next = new Activity(10, now, "work", true);
        equal(now + 30 * MIN, BreakRules.nextWake(evaluate(taken, next, 30, now), next, 30, now, MOSCOW),
                "taking a break does not silence the next entry");
    }

    private static State evaluate(State state, Activity active, int minutes, long now) {
        return BreakRules.reconcile(state, active, minutes, now, MOSCOW);
    }

    private static void equal(long expected, long actual, String message) {
        if (expected != actual) throw new AssertionError(message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
