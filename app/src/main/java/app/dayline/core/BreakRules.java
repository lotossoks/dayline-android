package app.dayline.core;

import java.time.Instant;
import java.time.ZoneId;

/** Timestamp-based policy shared by the foreground timer and the persistent alarm. */
public final class BreakRules {
    public static final int MIN_THRESHOLD = 90;
    public static final int MAX_THRESHOLD = 120;
    public static final int MAX_SNOOZES = 3;
    private static final long MINUTE = 60_000;

    private BreakRules() {}

    public record Activity(long id, long start, String type, String role, long previouslyTrackedMillis) {
        public Activity(long id, long start, String type, String role) {
            this(id, start, type, role, 0);
        }
    }

    public record TypeSwitch(long entryId, long at) {}

    public record State(long requestId, long triggerAt, int snoozeCount, long snoozedUntil,
                        long skippedAt, long handledEntry, long notifiedDue) {
        public static State empty() {
            return new State(0, 0, 0, 0, 0, 0, 0);
        }

        private State clearRequest() {
            return new State(requestId, 0, 0, 0, skippedAt, handledEntry, 0);
        }

        private State handle(long entryId) {
            return new State(requestId, triggerAt, snoozeCount, snoozedUntil,
                    skippedAt, entryId, notifiedDue);
        }

        private long due() {
            return Math.max(triggerAt, snoozedUntil);
        }
    }

    public static int threshold(int minutes) {
        return Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, minutes));
    }

    public static boolean isTypeSwitch(String previousType, String previousRole, Activity next) {
        return next != null && !next.type().equals(previousType)
                && eligible(previousRole) && eligible(next.role());
    }

    public static State reconcile(State state, Activity active, TypeSwitch typeSwitch, long latestResetId,
                                  int minutes, long now, ZoneId zone) {
        if (state.triggerAt() != 0 && (latestResetId > state.handledEntry()
                || (active != null && !eligible(active.role())))) {
            state = state.clearRequest();
        }
        if (active == null && state.notifiedDue() != 0) {
            // The notification is hidden in idle. Allow one delivery when tracking resumes.
            state = new State(state.requestId(), state.triggerAt(), state.snoozeCount(),
                    state.snoozedUntil(), state.skippedAt(), state.handledEntry(), 0);
        }

        long switchedAt = 0;
        if (typeSwitch != null && typeSwitch.entryId() > Math.max(state.handledEntry(), latestResetId)
                && typeSwitch.at() <= now) {
            state = state.handle(typeSwitch.entryId());
            switchedAt = typeSwitch.at();
        }
        long handledEntry = Math.max(state.handledEntry(), latestResetId);
        if (active != null && active.start() <= now) handledEntry = Math.max(handledEntry, active.id());
        if (handledEntry != state.handledEntry()) state = state.handle(handledEntry);
        if (state.triggerAt() != 0 || (active != null && !eligible(active.role()))) return state;

        long skipUntil = skipUntil(state, zone);
        if (now < skipUntil) return state;
        long triggerAt = switchedAt >= skipUntil ? switchedAt : 0;
        if (active != null) {
            long thresholdAt = Math.max(deadline(active, minutes), skipUntil);
            if (thresholdAt <= now && (triggerAt == 0 || thresholdAt < triggerAt)) triggerAt = thresholdAt;
        }
        return triggerAt == 0 ? state : new State(state.requestId() + 1, triggerAt, 0, 0,
                state.skippedAt(), state.handledEntry(), 0);
    }

    public static boolean available(State state, Activity active, long now, ZoneId zone) {
        return active != null && eligible(active.role()) && state.triggerAt() != 0
                && now >= state.due() && now >= skipUntil(state, zone);
    }

    public static boolean shouldNotify(State state, Activity active, long now, ZoneId zone) {
        return available(state, active, now, zone) && state.notifiedDue() != state.due();
    }

    public static State markNotified(State state) {
        return new State(state.requestId(), state.triggerAt(), state.snoozeCount(), state.snoozedUntil(),
                state.skippedAt(), state.handledEntry(), state.due());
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

    public static long nextWake(State state, Activity active, int minutes, long now, ZoneId zone) {
        if (active == null || !eligible(active.role())) return 0;
        long deadline = state.triggerAt() != 0 ? state.due() : deadline(active, minutes);
        long wake = Math.max(deadline, skipUntil(state, zone));
        return wake > now ? wake : 0;
    }

    public static long nextMidnight(long at, ZoneId zone) {
        return Instant.ofEpochMilli(at).atZone(zone).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static long skipUntil(State state, ZoneId zone) {
        return state.skippedAt() == 0 ? 0 : nextMidnight(state.skippedAt(), zone);
    }

    private static long deadline(Activity active, int minutes) {
        long remaining = Math.max(0, threshold(minutes) * MINUTE - active.previouslyTrackedMillis());
        return active.start() + remaining;
    }

    private static boolean eligible(String role) {
        return !"break".equals(role) && !"sleep".equals(role);
    }
}
