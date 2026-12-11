package app.dayline.core;

import java.time.Instant;
import java.time.ZoneId;

/** One alarm for the entire time that at least one opted-in timer is running. */
public final class BreakRules {
    public static final int MIN_THRESHOLD = 30;
    public static final int MAX_THRESHOLD = 120;
    public static final int MAX_SNOOZES = 3;
    private static final long MINUTE = 60_000;
    private static final long TAKEN = -1;

    private BreakRules() {}

    public record State(long requestId, long triggerAt, int snoozeCount, long snoozedUntil,
                        long skippedAt, long seriesId, long seriesStart, long notifiedDue) {
        public static State empty() {
            return new State(0, 0, 0, 0, 0, 0, 0, 0);
        }

        /** Called inside the timer transaction. A different remaining timer continues the same series. */
        public State track(long firstRunningId, long firstRunningStart) {
            if (firstRunningId == 0 && seriesId == 0) return this;
            if (firstRunningId != 0 && seriesId != 0 && seriesStart != 0) return this;
            return new State(requestId, 0, 0, 0, skippedAt, firstRunningId, firstRunningStart, 0);
        }

        private long due() {
            return Math.max(triggerAt, snoozedUntil);
        }
    }

    public static int threshold(int minutes) {
        return Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, minutes));
    }

    public static State reconcile(State state, int minutes, long now, ZoneId zone) {
        if (state.seriesId() == 0 || state.triggerAt() == TAKEN || state.snoozeCount() > 0) return state;
        long trigger = Math.max(deadline(state, minutes), skipUntil(state, zone));
        if (trigger > now) {
            if (state.triggerAt() == 0) return state;
            return new State(state.requestId(), 0, 0, 0, state.skippedAt(), state.seriesId(), state.seriesStart(), 0);
        }
        if (state.triggerAt() > 0) return state;
        return new State(state.requestId() + 1, trigger, 0, 0, state.skippedAt(), state.seriesId(), state.seriesStart(), 0);
    }

    public static boolean available(State state, long now, ZoneId zone) {
        return state.seriesId() != 0 && state.triggerAt() > 0 && now >= state.due() && now >= skipUntil(state, zone);
    }

    public static boolean shouldNotify(State state, long now, ZoneId zone) {
        return available(state, now, zone) && state.notifiedDue() != state.due();
    }

    public static State markNotified(State state) {
        return new State(state.requestId(), state.triggerAt(), state.snoozeCount(), state.snoozedUntil(),
                state.skippedAt(), state.seriesId(), state.seriesStart(), state.due());
    }

    public static State taken(State state) {
        return new State(state.requestId(), TAKEN, 0, 0, state.skippedAt(), state.seriesId(), state.seriesStart(), 0);
    }

    public static State snooze(State state, long requestId, long now, ZoneId zone) {
        if (requestId != state.requestId() || state.snoozeCount() >= MAX_SNOOZES
                || !available(state, now, zone)) return state;
        return new State(requestId, state.triggerAt(), state.snoozeCount() + 1, now + MINUTE,
                state.skippedAt(), state.seriesId(), state.seriesStart(), state.notifiedDue());
    }

    public static State skipToday(State state, long requestId, long now, ZoneId zone) {
        if (requestId != state.requestId() || !available(state, now, zone)) return state;
        return new State(requestId, 0, 0, 0, now, state.seriesId(), state.seriesStart(), 0);
    }

    public static long countdownUntil(State state, int minutes, long now, ZoneId zone) {
        if (state.seriesId() == 0 || now < skipUntil(state, zone) || state.triggerAt() == TAKEN) return 0;
        long due = state.triggerAt() == 0 ? deadline(state, minutes) : state.due();
        return due > now ? due : 0;
    }

    public static long nextWake(State state, int minutes, long now, ZoneId zone) {
        if (state.seriesId() == 0) return 0;
        long skipUntil = skipUntil(state, zone);
        return now < skipUntil ? skipUntil : countdownUntil(state, minutes, now, zone);
    }

    public static long nextMidnight(long at, ZoneId zone) {
        return Instant.ofEpochMilli(at).atZone(zone).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static long skipUntil(State state, ZoneId zone) {
        return state.skippedAt() == 0 ? 0 : nextMidnight(state.skippedAt(), zone);
    }

    private static long deadline(State state, int minutes) {
        return state.seriesStart() + threshold(minutes) * MINUTE;
    }
}
