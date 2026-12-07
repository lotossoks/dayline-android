package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "category")
public final class Category {
    public static final String WORK = "work";
    public static final String STUDY = "study";
    public static final String SLEEP = "sleep";
    public static final String BREAK = "break";
    public static final String OTHER = "other";

    @PrimaryKey @NonNull public String type = "";
    @NonNull public String name = "";
    @NonNull public String role = OTHER;
    @ColumnInfo(name = "remind_break", defaultValue = "0") public boolean remindBreak;
    @ColumnInfo(defaultValue = "0") public boolean archived;
    @ColumnInfo(defaultValue = "0") public boolean background;
    public int color;
    @ColumnInfo(name = "calendar_title") public String calendarTitle;

    public static boolean defaultBreakReminder(String role) {
        return WORK.equals(role) || STUDY.equals(role);
    }
}
