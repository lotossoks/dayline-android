package app.dayline;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;
import app.dayline.core.BreakRules.State;

@Entity(tableName = "break_reminder")
public final class BreakReminderRow {
    @PrimaryKey public int singleton;
    @ColumnInfo(name = "trigger_at") public long triggerAt;
    @ColumnInfo(name = "snooze_count") public int snoozeCount;
    @ColumnInfo(name = "snoozed_until") public long snoozedUntil;
    @ColumnInfo(name = "skipped_at") public long skippedAt;
    @ColumnInfo(name = "handled_entry") public long handledEntry;
    @ColumnInfo(name = "series_start", defaultValue = "0") public long seriesStart;
    @ColumnInfo(name = "notified_due") public long notifiedDue;
    @ColumnInfo(name = "request_id") public long requestId;

    State state() {
        return new State(requestId, triggerAt, snoozeCount, snoozedUntil, skippedAt, handledEntry, seriesStart, notifiedDue);
    }

    static BreakReminderRow from(State state) {
        BreakReminderRow row = new BreakReminderRow();
        row.singleton = 1;
        row.requestId = state.requestId();
        row.triggerAt = state.triggerAt();
        row.snoozeCount = state.snoozeCount();
        row.snoozedUntil = state.snoozedUntil();
        row.skippedAt = state.skippedAt();
        row.handledEntry = state.seriesId();
        row.seriesStart = state.seriesStart();
        row.notifiedDue = state.notifiedDue();
        return row;
    }
}
