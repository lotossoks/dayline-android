package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

final class JournalUpgradeV7 extends Migration {
    JournalUpgradeV7() { super(6, 7); }

    @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
        // Earlier versions did not distinguish manual intervals from stopped timers.
        db.execSQL("ALTER TABLE event ADD COLUMN timer_closed INTEGER NOT NULL DEFAULT 0");
    }
}
