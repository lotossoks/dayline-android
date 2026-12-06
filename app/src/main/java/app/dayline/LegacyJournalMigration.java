package app.dayline;

import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class LegacyJournalMigration extends Migration {
    LegacyJournalMigration() {
        super(1, 2);
    }

    @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
        long now = System.currentTimeMillis();
        // One common boundary, including devices whose clock moved behind an open timer.
        try (Cursor open = db.query("SELECT MAX(started) FROM sessions WHERE ended IS NULL")) {
            if (open.moveToFirst() && !open.isNull(0)) now = Math.max(now, open.getLong(0));
        }
        createTables(db);
        migrateCategories(db);
        db.execSQL("""
                INSERT INTO event (id, type, start_ts, end_ts, comment)
                SELECT sessions.id, group_category.type, sessions.started, COALESCE(sessions.ended, ?),
                       CASE WHEN tasks.note = '' THEN tasks.name ELSE tasks.name || char(10) || tasks.note END
                FROM sessions
                JOIN tasks ON tasks.id = sessions.task_id
                JOIN group_category ON group_category.legacy_id = tasks.group_id
                """, new Object[]{now});
        db.execSQL("DROP TABLE group_category");
        db.execSQL("DROP TABLE sessions");
        db.execSQL("DROP TABLE tasks");
        db.execSQL("DROP TABLE groups");
    }

    private static void migrateCategories(SupportSQLiteDatabase db) {
        db.execSQL("CREATE TEMP TABLE group_category (legacy_id INTEGER PRIMARY KEY, type TEXT NOT NULL)");
        Set<String> usedDefaults = new HashSet<>();
        try (Cursor groups = db.query("SELECT id, name, color FROM groups ORDER BY id")) {
            while (groups.moveToNext()) {
                long id = groups.getLong(0);
                String name = groups.getString(1);
                String lowerName = name.trim().toLowerCase(Locale.ROOT);
                String defaultType = switch (lowerName) {
                    case "сон" -> "sleep";
                    case "отдых" -> "break";
                    case "перемещение" -> "move";
                    case "работа" -> "work";
                    default -> null;
                };
                String role = switch (lowerName) {
                    case "сон" -> Category.SLEEP;
                    case "отдых" -> Category.BREAK;
                    case "работа" -> Category.WORK;
                    case "учёба", "учеба" -> Category.STUDY;
                    default -> Category.OTHER;
                };
                String type = defaultType != null && usedDefaults.add(defaultType) ? defaultType : "legacy-" + id;
                Journal.insertCategory(db, type, name, role, groups.getInt(2));
                db.execSQL("INSERT INTO group_category (legacy_id, type) VALUES (?, ?)", new Object[]{id, type});
            }
        }
        Journal.seedCategories(db);
    }

    /** Matches the exported Room v2 schema. The original v1 tables were created by Store. */
    private static void createTables(SupportSQLiteDatabase db) {
        db.execSQL("""
                CREATE TABLE category (
                    type TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, role TEXT NOT NULL,
                    color INTEGER NOT NULL, calendar_title TEXT
                )
                """);
        db.execSQL("""
                CREATE TABLE event (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, type TEXT NOT NULL,
                    start_ts INTEGER NOT NULL, end_ts INTEGER, comment TEXT,
                    calendar_pending INTEGER NOT NULL DEFAULT 0, calendar_event_id INTEGER,
                    calendar_target INTEGER, calendar_account TEXT,
                    phase_one INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (type) REFERENCES category (type) ON UPDATE NO ACTION ON DELETE NO ACTION
                )
                """);
        db.execSQL("CREATE INDEX index_event_type ON event (type)");
        db.execSQL("CREATE INDEX index_event_start_ts ON event (start_ts)");
        db.execSQL("CREATE INDEX index_event_end_ts ON event (end_ts)");
        db.execSQL("CREATE INDEX index_event_calendar_pending ON event (calendar_pending)");
        db.execSQL("""
                CREATE TABLE metric (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, kind TEXT NOT NULL,
                    ts INTEGER NOT NULL, event_id INTEGER NOT NULL
                )
                """);
        db.execSQL("CREATE INDEX index_metric_kind_ts ON metric (kind, ts)");
        db.execSQL("""
                CREATE TABLE day_draft (
                    id INTEGER NOT NULL PRIMARY KEY, text TEXT NOT NULL DEFAULT '',
                    state INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (id) REFERENCES event (id) ON UPDATE NO ACTION ON DELETE NO ACTION
                )
                """);
        db.execSQL("""
                CREATE TABLE topic (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, token TEXT NOT NULL, text TEXT NOT NULL
                )
                """);
        db.execSQL("CREATE UNIQUE INDEX index_topic_token ON topic (token)");
        db.execSQL("""
                CREATE TABLE break_reminder (
                    singleton INTEGER NOT NULL PRIMARY KEY, trigger_at INTEGER NOT NULL,
                    snooze_count INTEGER NOT NULL, snoozed_until INTEGER NOT NULL, skipped_at INTEGER NOT NULL,
                    handled_entry INTEGER NOT NULL, notified_due INTEGER NOT NULL, request_id INTEGER NOT NULL
                )
                """);
    }
}
