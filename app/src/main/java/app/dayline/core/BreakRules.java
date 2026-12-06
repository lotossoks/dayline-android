package app.dayline.core;

import java.time.Instant;
import java.time.ZoneId;

/** The alarm, notification chronometer and journal screen share one deadline per active entry. */
public final class BreakRules {
    public static final int MIN_THRESHOLD = 30;
    public static final int MAX_THRESHOLD = 120;
    public static final int MAX_SNOOZES = 3;
    private static final long MINUTE = 60_000;
    // An opted-in break may itself become due. Acknowledging it finishes this entry's reminder.
    private static final long TAKEN = -1;

    private BreakRules() {}

    public record Activity(long id, long start, String type, boolean remindBreak) {}

    public record State(long requestId, long triggerAt, int snoozeCount, long snoozedUntil,
                        long skippedAt, long handledEntry, long notifiedDue) {
        public static State empty() {
            return new State(0, 0, 0, 0, 0, 0, 0);
        }

        private State clearFor(long entryId) {
            return new State(requestId, 0, 0, 0, skippedAt, entryId, 0);
        }

        private long due() {
            return Math.max(triggerAt, snoozedUntil);
        }
    }

    public static int threshold(int minutes) {
        return Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, minutes));
    }

    public static State reconcile(State state, Activity active, int minutes, long now, ZoneId zone) {
        long entryId = active != null && active.remindBreak() ? active.id() : 0;
        if (entryId != state.handledEntry()) state = state.clearFor(entryId);
        if (entryId == 0 || state.triggerAt() == TAKEN || state.snoozeCount() > 0) return state;
        long trigger = Math.max(deadline(active, minutes), skipUntil(state, zone));
        if (trigger > now) return state.triggerAt() == 0 ? state : state.clearFor(entryId);
        if (state.triggerAt() > 0) return state;
        return new State(state.requestId() + 1, trigger, 0, 0, state.skippedAt(), entryId, 0);
    }

    private static boolean applies(State state, Activity active) {
        return active != null && active.remindBreak() && active.id() == state.handledEntry();
    }

    public static boolean available(State state, Activity active, long now, ZoneId zone) {
        return applies(state, active) && state.triggerAt() > 0
                && now >= state.due() && now >= skipUntil(state, zone);
    }

    public static boolean shouldNotify(State state, Activity active, long now, ZoneId zone) {
        return available(state, active, now, zone) && state.notifiedDue() != state.due();
    }

    public static State markNotified(State state) {
        return new State(state.requestId(), state.triggerAt(), state.snoozeCount(), state.snoozedUntil(),
                state.skippedAt(), state.handledEntry(), state.due());
    }

    public static State taken(State state) {
        return new State(state.requestId(), TAKEN, 0, 0, state.skippedAt(), state.handledEntry(), 0);
    }

    public static State snooze(State state, Activity active, long requestId, long now, ZoneId zone) {
        if (requestId != state.requestId() || state.snoozeCount() >= MAX_SNOOZES
                || !available(state, active, now, zone)) return state;
        return new State(requestId, state.triggerAt(), state.snoozeCount() + 1, now + MINUTE,
                state.skippedAt(), state.handledEntry(), state.notifiedDue());
    }

    public static State skipToday(State state, Activity active, long requestId, long now, ZoneId zone) {
        if (requestId != state.requestId() || !available(state, active, now, zone)) return state;
        return new State(requestId, 0, 0, 0, now, state.handledEntry(), 0);
    }

    public static long countdownUntil(State state, Activity active, int minutes, long now, ZoneId zone) {
        if (!applies(state, active) || now < skipUntil(state, zone) || state.triggerAt() == TAKEN) return 0;
        long due = state.triggerAt() == 0 ? deadline(active, minutes) : state.due();
        return due > now ? due : 0;
    }

    public static long nextWake(State state, Activity active, int minutes, long now, ZoneId zone) {
        if (!applies(state, active)) return 0;
        long skipUntil = skipUntil(state, zone);
        return now < skipUntil ? skipUntil : countdownUntil(state, active, minutes, now, zone);
    }

    public static long nextMidnight(long at, ZoneId zone) {
        return Instant.ofEpochMilli(at).atZone(zone).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static long skipUntil(State state, ZoneId zone) {
        return state.skippedAt() == 0 ? 0 : nextMidnight(state.skippedAt(), zone);
    }

    private static long deadline(Activity active, int minutes) {
        return active.start() + threshold(minutes) * MINUTE;
    }
}
