package app.dayline;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "break_reminder")
public final class BreakReminderRow {
    @PrimaryKey public int singleton;
    @ColumnInfo(name = "trigger_at") public long triggerAt;
    @ColumnInfo(name = "snooze_count") public int snoozeCount;
    @ColumnInfo(name = "snoozed_until") public long snoozedUntil;
    @ColumnInfo(name = "skipped_at") public long skippedAt;
    @ColumnInfo(name = "handled_entry") public long handledEntry;
    @ColumnInfo(name = "notified_due") public long notifiedDue;
    @ColumnInfo(name = "request_id") public long requestId;
}
