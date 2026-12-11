package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

final class JournalUpgradeV6 extends Migration {
    JournalUpgradeV6() { super(5, 6); }

    @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
        db.execSQL("ALTER TABLE break_reminder ADD COLUMN series_start INTEGER NOT NULL DEFAULT 0");
        // Preserve the v5 request, its snoozes and delivery receipt for the active timer.
        db.execSQL("""
                UPDATE break_reminder SET series_start=COALESCE((
                    SELECT e.start_ts FROM event e JOIN category c ON c.type=e.type
                    WHERE e.id=handled_entry AND e.end_ts IS NULL AND c.archived=0
                        AND c.background=0 AND c.remind_break=1
                ), 0)
                """);
    }
}
