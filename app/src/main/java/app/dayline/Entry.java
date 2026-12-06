package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "event",
        foreignKeys = @ForeignKey(entity = Category.class, parentColumns = "type", childColumns = "type"),
        indices = {@Index("type"), @Index("start_ts"), @Index("end_ts"), @Index("calendar_pending")})
public final class Entry {
    @PrimaryKey(autoGenerate = true) public long id;
    @NonNull public String type = "";
    @ColumnInfo(name = "start_ts") public long startTs;
    @ColumnInfo(name = "end_ts") public Long endTs;
    public String comment;
    @ColumnInfo(name = "calendar_pending", defaultValue = "0") public int calendarPending;
    @ColumnInfo(name = "calendar_event_id") public Long calendarEventId;
    @ColumnInfo(name = "calendar_target") public Long calendarTarget;
    @ColumnInfo(name = "calendar_account") public String calendarAccount;
    @ColumnInfo(name = "phase_one", defaultValue = "0") public boolean phaseOne;
}
