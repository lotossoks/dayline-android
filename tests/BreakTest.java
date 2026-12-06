import app.dayline.core.BreakRules;
import app.dayline.core.BreakRules.Activity;
import app.dayline.core.BreakRules.GaplessSwitch;
import app.dayline.core.BreakRules.State;
import java.time.Instant;
import java.time.ZoneId;

public final class BreakTest {
    private static final long MIN = 60_000;
    private static final long START = Instant.parse("2026-12-06T09:00:00Z").toEpochMilli();
    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    private static final Activity WORK = new Activity(1, START, "Работа", "work");
    private static final Activity STUDY = new Activity(2, START + 10 * MIN, "Учёба", "study");
    private static final Activity BREAK = new Activity(6, START + 20 * MIN, "Отдых", "break");
    private static final Activity SLEEP = new Activity(7, START + 30 * MIN, "Сон", "sleep");

    public static void main(String[] args) {
        testsThresholdBoundaries();
        testsTypeBoundariesAndGaps();
        testsSeriesSurvivesConsecutiveSwitches();
        testsIdleAndRestRestartTheContinuousTimer();
        testsLateAlarmAndRestartDeduplication();
        testsThreeSnoozes();
        testsSkipUntilLocalMidnight();
        System.out.println("BreakTest: 7/7 passed");
    }

    private static void testsThresholdBoundaries() {
        for (int threshold : new int[]{90, 120}) {
            long due = START + threshold * MIN;
            State before = evaluate(State.empty(), WORK, null, 0, threshold, due - 1);
            equal(0, before.requestId(), "one millisecond before threshold");
            equal(due, BreakRules.nextWake(before, WORK, threshold, due - 1, MOSCOW), "threshold scheduled exactly");
            State at = evaluate(before, WORK, null, 0, threshold, due);
            equal(due, at.triggerAt(), "exact configured threshold opens request");
            check(BreakRules.shouldNotify(at, WORK, due, MOSCOW), "exact threshold is due");
        }
        State midway = evaluate(State.empty(), WORK, null, 0, 105, START + 104 * MIN);
        equal(START + 105 * MIN, BreakRules.nextWake(midway, WORK, 105, START + 104 * MIN, MOSCOW), "slider midpoint controls deadline");
    }

    private static void testsTypeBoundariesAndGaps() {
        long at = STUDY.start();
        check(BreakRules.isGaplessSwitch(WORK.type(), WORK.role(), at, STUDY), "different adjacent types");
        check(!BreakRules.isGaplessSwitch(WORK.type(), WORK.role(), at - 1, STUDY), "one millisecond gap suppresses switch");
        check(!BreakRules.isGaplessSwitch(STUDY.type(), WORK.role(), at, STUDY), "identical adjacent types");
        check(!BreakRules.isGaplessSwitch(WORK.type(), WORK.role(), SLEEP.start(), SLEEP), "switch to sleep suppresses request");
        check(!BreakRules.isGaplessSwitch(WORK.type(), WORK.role(), BREAK.start(), BREAK), "switch to a break suppresses request");
        check(!BreakRules.isGaplessSwitch(BREAK.type(), BREAK.role(), at, STUDY), "switch after a break suppresses request");
        check(!BreakRules.isGaplessSwitch(SLEEP.type(), SLEEP.role(), at, STUDY), "switch after sleep suppresses request");
        check(BreakRules.isGaplessSwitch("Письмо", "work", at, new Activity(8, at, "Звонок", "work")), "type boundaries count within one role");
    }

    private static void testsSeriesSurvivesConsecutiveSwitches() {
        long first = STUDY.start();
        State state = evaluate(State.empty(), STUDY, new GaplessSwitch(STUDY.id(), first), 0, 90, first);
        equal(first, state.triggerAt(), "switch opens immediate request");
        state = BreakRules.snooze(state, STUDY, state.requestId(), first, MOSCOW);
        long second = first + 500;
        Activity newWork = new Activity(5, second, WORK.type(), WORK.role());
        state = evaluate(state, newWork, new GaplessSwitch(newWork.id(), second), 0, 90, second);
        equal(1, state.requestId(), "one request survives switch");
        equal(1, state.snoozeCount(), "switch preserves count");
        equal(first + MIN, BreakRules.nextWake(state, newWork, 90, second, MOSCOW), "switch preserves snooze deadline");
        State afterBreak = evaluate(state, BREAK, null, BREAK.id(), 90, BREAK.start());
        equal(0, afterBreak.triggerAt(), "taking a break clears current series");
        long third = BREAK.start() + MIN;
        Activity after = new Activity(7, third, WORK.type(), WORK.role());
        afterBreak = evaluate(afterBreak, after, new GaplessSwitch(newWork.id(), second), BREAK.id(), 90, third);
        equal(0, afterBreak.triggerAt(), "previous switches stay handled after a break");
        long nextSwitch = third + 2000;
        Activity other = new Activity(8, nextSwitch, STUDY.type(), STUDY.role());
        State next = evaluate(afterBreak, other, new GaplessSwitch(other.id(), nextSwitch), BREAK.id(), 90, nextSwitch);
        equal(2, next.requestId(), "new series gets a new ID");
        equal(0, next.snoozeCount(), "new break resets snooze count");
    }

    private static void testsIdleAndRestRestartTheContinuousTimer() {
        long now = START + 115 * MIN;
        State idle = evaluate(State.empty(), null, null, 0, 90, now);
        equal(0, BreakRules.nextWake(idle, null, 90, now, MOSCOW), "idle has no deadline");
        check(!BreakRules.shouldNotify(idle, null, now, MOSCOW), "idle has no notification");
        for (Activity rest : new Activity[]{BREAK, SLEEP}) {
            State state = evaluate(idle, rest, null, rest.id(), 90, now + 90 * MIN);
            equal(0, BreakRules.nextWake(state, rest, 90, now + 90 * MIN, MOSCOW), "rest has no deadline");
        }
        Activity resumed = new Activity(8, now, WORK.type(), WORK.role());
        State fresh = evaluate(idle, resumed, null, 0, 90, now);
        equal(now + 90 * MIN, BreakRules.nextWake(fresh, resumed, 90, now, MOSCOW), "new active span starts after idle");
        State latched = evaluate(State.empty(), STUDY, new GaplessSwitch(STUDY.id(), STUDY.start()), 0, 90, STUDY.start());
        State paused = evaluate(BreakRules.markNotified(latched), null, null, 0, 90, now);
        equal(latched.requestId(), paused.requestId(), "idle preserves pending request");
        check(!BreakRules.available(paused, null, now, MOSCOW), "request hidden during idle");
        check(BreakRules.available(paused, resumed, now, MOSCOW), "request available when active again");
        check(BreakRules.shouldNotify(paused, resumed, now, MOSCOW), "resume restores the notification hidden in idle");
    }

    private static void testsLateAlarmAndRestartDeduplication() {
        long due = START + 90 * MIN;
        long late = due + 47 * MIN;
        State state = evaluate(State.empty(), WORK, null, 0, 90, late);
        equal(due, state.triggerAt(), "late delivery retains original threshold time");
        check(BreakRules.shouldNotify(state, WORK, late, MOSCOW), "restart discovers overdue notification");
        State notified = BreakRules.markNotified(state);
        State reloaded = new State(notified.requestId(), notified.triggerAt(), notified.snoozeCount(),
                notified.snoozedUntil(), notified.skippedAt(), notified.handledEntry(), notified.notifiedDue());
        reloaded = evaluate(reloaded, WORK, null, 0, 90, late + 1000);
        check(!BreakRules.shouldNotify(reloaded, WORK, late + 1000, MOSCOW), "restarted receiver cannot notify a delivered deadline twice");
        check(BreakRules.available(reloaded, WORK, late + 1000, MOSCOW), "tap remains valid after restart");
        State recoveredAfterSleep = evaluate(reloaded, new Activity(9, late, STUDY.type(), STUDY.role()),
                null, 8, 90, late + 1000);
        equal(0, recoveredAfterSleep.triggerAt(), "new activity can recover a sleep transition committed before restart");
        Activity rapidSwitch = new Activity(10, late, WORK.type(), WORK.role());
        State sameMillisecond = evaluate(recoveredAfterSleep, rapidSwitch,
                new GaplessSwitch(10, late), 8, 90, late);
        equal(late, sameMillisecond.triggerAt(), "entry order allows a new switch in the same millisecond as a reset");
    }

    private static void testsThreeSnoozes() {
        long now = STUDY.start();
        State state = evaluate(State.empty(), STUDY, new GaplessSwitch(STUDY.id(), now), 0, 90, now);
        long requestId = state.requestId();
        for (int i = 1; i <= 3; i++) {
            state = BreakRules.snooze(BreakRules.markNotified(state), STUDY, requestId, now, MOSCOW);
            equal(i, state.snoozeCount(), "accepted drag counted once");
            equal(now + MIN, state.snoozedUntil(), "snooze lasts 60 seconds");
            check(!BreakRules.shouldNotify(state, STUDY, now + MIN - 1, MOSCOW), "snooze cannot fire early");
            check(state == BreakRules.snooze(state, STUDY, requestId, now + 1, MOSCOW), "duplicate pending drag is rejected");
            now += MIN;
            check(BreakRules.shouldNotify(state, STUDY, now, MOSCOW), "new deadline is independently delivered");
        }
        check(state == BreakRules.snooze(state, STUDY, requestId, now, MOSCOW), "fourth drag is rejected");
        check(state == BreakRules.skipToday(state, STUDY, requestId + 1, now, MOSCOW), "stale action cannot mutate latest request");
    }

    private static void testsSkipUntilLocalMidnight() {
        long midnight = Instant.parse("2026-12-06T21:00:00Z").toEpochMilli();
        long now = midnight - 10 * MIN;
        State due = evaluate(State.empty(), WORK, null, 0, 90, now);
        State skipped = BreakRules.skipToday(due, WORK, due.requestId(), now, MOSCOW);
        equal(midnight, BreakRules.nextWake(skipped, WORK, 90, now, MOSCOW), "midnight is local, three hours before UTC midnight");
        Activity switched = new Activity(5, now + MIN, STUDY.type(), STUDY.role());
        State before = evaluate(skipped, switched, new GaplessSwitch(switched.id(), switched.start()), 0, 90, midnight - 1);
        check(!BreakRules.available(before, switched, midnight - 1, MOSCOW), "switch cannot override skip");
        State midnightAfterSwitch = evaluate(before, switched, null, 0, 90, midnight);
        equal(0, midnightAfterSwitch.triggerAt(), "skip ignores switches that occurred during the skipped day");
        State midnightWithoutSwitch = evaluate(skipped, WORK, null, 0, 90, midnight);
        check(BreakRules.shouldNotify(midnightWithoutSwitch, WORK, midnight, MOSCOW), "ongoing over-threshold event gets a new series at midnight");
        long dstSkip = Instant.parse("2026-03-08T05:30:00Z").toEpochMilli();
        long dstMidnight = Instant.parse("2026-03-09T04:00:00Z").toEpochMilli();
        equal(dstMidnight, BreakRules.nextMidnight(dstSkip, ZoneId.of("America/New_York")), "short DST day uses calendar midnight");
    }

    private static State evaluate(State state, Activity active, GaplessSwitch gapless, long latestResetId,
                                  int minutes, long now) {
        return BreakRules.reconcile(state, active, gapless, latestResetId, minutes, now, MOSCOW);
    }

    private static void equal(long expected, long actual, String message) {
        if (expected != actual) throw new AssertionError(message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
