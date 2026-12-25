package app.dayline;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.time.Clock;

@Database(entities = {Category.class, Entry.class, JournalMetric.class, DayDraft.class,
        TopicRow.class, BreakReminderRow.class, Subcategory.class, CalendarRemoval.class, ForegroundRevision.class}, version = 7)
public abstract class Journal extends RoomDatabase {
    private static Journal instance;

    public abstract JournalDao dao();

    public static synchronized Journal get(Context context) {
        if (instance == null) instance = open(context, "dayline.db");
        return instance;
    }

    static Journal open(Context context, String name) {
        return open(context, name, Clock.systemDefaultZone());
    }

    static Journal open(Context context, String name, Clock clock) {
        return Room.databaseBuilder(context.getApplicationContext(), Journal.class, name)
                .addMigrations(new LegacyJournalMigration(), new JournalUpgrade(), new JournalUpgradeV4(), new JournalUpgradeV5(clock), new JournalUpgradeV6(), new JournalUpgradeV7())
                .addCallback(new Callback() {
                    @Override public void onCreate(@NonNull SupportSQLiteDatabase db) {
                        seedCategories(db);
                        JournalUpgrade.configureCategories(db);
                        JournalUpgradeV4.seedOffice(db);
                        JournalUpgradeV5.applyCategoryColors(db);
                        JournalUpgradeV4.initializeRevision(db);
                    }
                })
                .build();
    }

    static void seedCategories(SupportSQLiteDatabase db) {
        insertCategory(db, "sleep", "Сон", Category.SLEEP, 0xff7270b1);
        insertCategory(db, "break", "Отдых", Category.BREAK, 0xffbd713f);
        insertCategory(db, "move", "Перемещение", Category.OTHER, 0xff427898);
        insertCategory(db, "work", "Работа", Category.WORK, 0xff216b58);
    }

    static void insertCategory(SupportSQLiteDatabase db, String type, String name, String role, int color) {
        db.execSQL("INSERT OR IGNORE INTO category (type, name, role, color, calendar_title) VALUES (?, ?, ?, ?, ?)",
                new Object[]{type, name, role, color, name});
    }
}
