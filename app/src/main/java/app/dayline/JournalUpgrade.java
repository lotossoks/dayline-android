package app.dayline;

import android.database.Cursor;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import androidx.annotation.NonNull;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

final class JournalUpgrade extends Migration {
    JournalUpgrade() { super(2, 3); }

    @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
        db.execSQL("ALTER TABLE category ADD COLUMN remind_break INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE event ADD COLUMN subcategory_id INTEGER");
        db.execSQL("ALTER TABLE event ADD COLUMN subcategory_name TEXT");
        db.execSQL("ALTER TABLE event ADD COLUMN exported_start INTEGER");
        db.execSQL("ALTER TABLE event ADD COLUMN exported_end INTEGER");
        db.execSQL("UPDATE event SET exported_start=start_ts, exported_end=end_ts WHERE calendar_event_id IS NOT NULL");
        db.execSQL("CREATE TABLE subcategory (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, type TEXT NOT NULL, name TEXT NOT NULL, archived INTEGER NOT NULL, FOREIGN KEY(type) REFERENCES category(type) ON UPDATE NO ACTION ON DELETE NO ACTION)");
        db.execSQL("CREATE INDEX index_subcategory_type ON subcategory(type)");
        db.execSQL("CREATE TABLE calendar_removal (id INTEGER NOT NULL PRIMARY KEY, target INTEGER NOT NULL, account TEXT NOT NULL, remote INTEGER, start INTEGER, end INTEGER)");
        db.execSQL("ALTER TABLE day_draft RENAME TO draft_v2");
        db.execSQL("CREATE TABLE day_draft (id INTEGER NOT NULL PRIMARY KEY, text TEXT NOT NULL DEFAULT '', state INTEGER NOT NULL DEFAULT 0, detached_end INTEGER)");
        db.execSQL("INSERT INTO day_draft(id,text,state) SELECT id,text,state FROM draft_v2");
        db.execSQL("DROP TABLE draft_v2");
        db.execSQL("UPDATE break_reminder SET trigger_at=0,snooze_count=0,snoozed_until=0,handled_entry=0,notified_due=0");
        configureCategories(db);
    }

    static void configureCategories(SupportSQLiteDatabase db) {
        db.execSQL("UPDATE category SET remind_break=1 WHERE role IN ('work','study')");
        seedStudy(db);
    }

    // Only called on upgrade, fresh install or import of the older backup format.
    static void seedStudy(SupportSQLiteDatabase db) {
        String type = null;
        Set<String> taken = new HashSet<>();
        try (Cursor rows = db.query("SELECT type,name FROM category ORDER BY rowid")) {
            while (rows.moveToNext()) {
                taken.add(rows.getString(0));
                String name = rows.getString(1).trim().toLowerCase(Locale.ROOT).replace('ё', 'е');
                if (type == null && name.equals("учеба")) type = rows.getString(0);
            }
        }
        if (type == null) {
            type = "study";
            for (int n = 2; taken.contains(type); n++) type = "study-" + n;
            Journal.insertCategory(db, type, "Учёба", Category.STUDY, 0xff805999);
        }
        db.execSQL("UPDATE category SET remind_break=1 WHERE type=?", new Object[]{type});
        for (String name : new String[]{"ТВиМС", "Микра", "Матан", "ДатаИнж", "Курсовая"})
            db.execSQL("INSERT INTO subcategory(type,name,archived) VALUES (?,?,0)", new Object[]{type,name});
    }
}
