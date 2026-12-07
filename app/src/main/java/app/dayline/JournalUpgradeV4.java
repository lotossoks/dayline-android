package app.dayline;

import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.util.HashSet;
import java.util.Set;

final class JournalUpgradeV4 extends Migration {
    JournalUpgradeV4() { super(3, 4); }

    @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
        db.execSQL("ALTER TABLE category ADD COLUMN archived INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE category ADD COLUMN background INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE event ADD COLUMN calendar_color_pending INTEGER");
        db.execSQL("CREATE TABLE foreground_revision (singleton INTEGER NOT NULL PRIMARY KEY, revision INTEGER NOT NULL)");
        initializeRevision(db);
        seedOffice(db);
    }

    static void initializeRevision(SupportSQLiteDatabase db) {
        // Before v4 widget frames used the event sequence, including IDs of deleted intervals.
        db.execSQL("INSERT INTO foreground_revision(singleton,revision) "
                + "SELECT 1, COALESCE((SELECT seq FROM sqlite_sequence WHERE name='event'), 0)");
    }

    // Called once on creation, upgrade or import of a pre-v4 backup.
    static void seedOffice(SupportSQLiteDatabase db) {
        Set<String> used = new HashSet<>();
        try (Cursor rows = db.query("SELECT type FROM category")) {
            while (rows.moveToNext()) used.add(rows.getString(0));
        }
        String type = "office";
        for (int n = 2; used.contains(type); n++) type = "office-" + n;
        db.execSQL("INSERT INTO category(type,name,role,color,calendar_title,background) VALUES (?,?,?,?,?,1)",
                new Object[]{type, "В офисе", Category.OTHER, 0xff53758b, "В офисе"});
    }
}
