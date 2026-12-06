package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "day_draft")
public final class DayDraft {
    @PrimaryKey public long id;
    @ColumnInfo(name = "detached_end") public Long detachedEnd;
    @NonNull @ColumnInfo(defaultValue = "''") public String text = "";
    @ColumnInfo(defaultValue = "0") public int state;
}
