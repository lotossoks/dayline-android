package app.dayline;

import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.temporal.TemporalAdjusters;
import java.util.HashMap;
import java.util.Map;

final class JournalUpgradeV5 extends Migration {
    private final Clock clock;

    JournalUpgradeV5(Clock clock) {
        super(4, 5);
        this.clock = clock;
    }

    @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
        applyCategoryColors(db);
        Instant now = clock.instant();
        long monday = now.atZone(clock.getZone()).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(clock.getZone()).toInstant().toEpochMilli();

        // The v4 rolling window can still contain Sunday's work. Rebuild only color intents.
        db.execSQL("UPDATE event SET calendar_color_pending=NULL WHERE calendar_color_pending IS NOT NULL");
        db.execSQL("""
                UPDATE event SET calendar_color_pending=(
                    SELECT color FROM category WHERE category.type=event.type AND archived=0
                )
                WHERE start_ts BETWEEN ? AND ? AND end_ts IS NOT NULL
                    AND calendar_target IS NOT NULL AND calendar_account IS NOT NULL
                    AND (calendar_event_id IS NOT NULL OR calendar_pending=1)
                """, new Object[]{monday, now.toEpochMilli()});
    }

    static void applyCategoryColors(SupportSQLiteDatabase db) {
        Map<String, Integer> changes = new HashMap<>();
        try (Cursor rows = db.query("SELECT type,name,color FROM category WHERE archived=0")) {
            while (rows.moveToNext()) {
                CalendarPalette swatch = CalendarPalette.forCategory(rows.getString(1));
                if (swatch != null && swatch.rgb != rows.getInt(2)) changes.put(rows.getString(0), swatch.rgb);
            }
        }
        for (var change : changes.entrySet()) {
            db.execSQL("UPDATE category SET color=? WHERE type=?", new Object[]{change.getValue(), change.getKey()});
        }
    }
}
