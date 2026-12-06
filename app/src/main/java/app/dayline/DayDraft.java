package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.PrimaryKey;

@Entity(tableName = "day_draft",
        foreignKeys = @ForeignKey(entity = Entry.class, parentColumns = "id", childColumns = "id"))
public final class DayDraft {
    @PrimaryKey public long id;
    @NonNull @ColumnInfo(defaultValue = "''") public String text = "";
    @ColumnInfo(defaultValue = "0") public int state;
}
