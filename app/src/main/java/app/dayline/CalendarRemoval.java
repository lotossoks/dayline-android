package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.*;

/** Persist the original destination until its provider row has been removed. */
@Entity(tableName = "calendar_removal")
public final class CalendarRemoval {
    @PrimaryKey public long id;
    public long target;
    @NonNull public String account = "";
    public Long remote;
    public Long start;
    public Long end;
}
