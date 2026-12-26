package app.dayline;

import androidx.room.Query;
import androidx.room.Upsert;
import app.dayline.core.BreakRules.State;

abstract class BreakSeriesDao {
    @Query("""
            SELECT e.* FROM event e JOIN category c ON c.type=e.type
            WHERE e.end_ts IS NULL AND c.background=0 AND c.archived=0 AND c.remind_break=1
            ORDER BY e.start_ts, e.id LIMIT 1
            """)
    abstract Entry firstBreakTimer();

    @Query("SELECT * FROM break_reminder WHERE singleton=1")
    abstract BreakReminderRow reminderRow();

    @Upsert
    abstract void writeReminder(BreakReminderRow row);

    State reminderState() {
        BreakReminderRow row = reminderRow();
        return row == null ? State.empty() : row.state();
    }

    void saveReminder(State state) {
        writeReminder(BreakReminderRow.from(state));
    }

    // A correction can move the start of the shared countdown in either direction.
    // Keep an earlier origin from a timer that already stopped while another one ran.
    void correctBreakSeries(long editedId) {
        State state = reminderState();
        Entry first = firstBreakTimer();
        if (first == null || state.seriesId() == 0) {
            syncBreakSeries();
        } else if (state.seriesId() == editedId || first.startTs < state.seriesStart()) {
            saveReminder(new State(state.requestId(), state.triggerAt(), state.snoozeCount(), state.snoozedUntil(),
                    state.skippedAt(), first.id, first.startTs, state.notifiedDue()));
        }
    }

    /** Caller holds the transaction that changed the timers or their eligibility. */
    void syncBreakSeries() {
        State state = reminderState();
        Entry first = firstBreakTimer();
        State next = state.track(first == null ? 0 : first.id, first == null ? 0 : first.startTs);
        if (!state.equals(next)) saveReminder(next);
    }
}
