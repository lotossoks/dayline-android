package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "metric", indices = @Index({"kind", "ts"}))
public final class JournalMetric {
    public static final String TRACKING_START = "tracking_start";
    public static final String GAPLESS_SWITCH = "gapless_switch";
    public static final String BREAK_START = "break_start";
    public static final String SNOOZE = "snooze";
    public static final String PHASE_ONE = "phase_one";

    @PrimaryKey(autoGenerate = true) public long id;
    @NonNull public String kind = "";
    public long ts;
    @ColumnInfo(name = "event_id") public long eventId;
}
