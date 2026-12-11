package app.dayline;

import android.content.Context;
import android.database.Cursor;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

public final class BackupChecks {
    private int checks;

    public static int run(Context context) throws Exception {
        BackupChecks test = new BackupChecks();
        test.roundTrip(context);
        test.legacy(context);
        return test.checks;
    }

    private void roundTrip(Context context) throws Exception {
        String sourceName = "backup-source-test.db";
        String targetName = "backup-target-test.db";
        context.deleteDatabase(sourceName);
        context.deleteDatabase(targetName);
        Journal source = Journal.open(context, sourceName);
        Journal target = Journal.open(context, targetName);
        try {
            long now = System.currentTimeMillis();
            JournalDao from = source.dao();
            Category chosen = from.category("sleep");
            chosen.color = 0xff134679;
            from.saveCategory(chosen);
            Category custom = new Category();
            custom.type = "seminar";
            custom.name = "Семинар";
            custom.role = Category.STUDY;
            custom.color = 0xff225588;
            custom.calendarTitle = "Учёба";
            from.saveCategory(custom);
            from.switchTo(custom.type, 0, now - 60_000);
            long work = from.active().id;
            from.comment(work, "Первая строка\nВторая строка");
            from.log(JournalMetric.SNOOZE, now - 45_000, work);
            from.switchTo(custom.type, work, now - 30_000);
            from.switchTo("sleep", 0, now - 30_000);
            source.getOpenHelper().getWritableDatabase().execSQL(
                    "UPDATE event SET phase_one=1 WHERE id=?", new Object[]{work});
            source.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO day_draft(id,text) VALUES (?,?)", new Object[]{work, "Незаконченная задача"});
            from.calendarDone(work, 77);
            TopicRow excluded = new TopicRow();
            excluded.token = "source-token";
            excluded.text = "Приватная тема из исходной базы";
            from.insertTopic(excluded);
            long sleep = from.active().id;
            from.switchTo("move", 0, now - 25_000);
            long move = from.activeOfType("move").id;
            from.archiveCategory(custom.type, now - 20_000);
            from.toggleBackground("office", 0, now - 15_000);
            long office = from.activeBackgrounds().get(0).id;
            Category closed = new Category();
            closed.type = "former";
            closed.name = "Перерыв";
            closed.color = 0xffad9456;
            closed.background = true;
            from.saveCategory(closed);
            from.archiveCategory(closed.type, now - 10_000);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            JournalBackup.write(source, out, now);
            check(from.activeForegrounds().size() == 2 && from.entry(sleep).endTs == null
                    && from.entry(move).endTs == null, "snapshot leaves both foreground timers active");
            byte[] copy = out.toByteArray();
            String json = out.toString(StandardCharsets.UTF_8.name());
            check(!json.contains(excluded.text) && !json.contains(excluded.token) && !json.contains("calendarEventId"),
                    "file excludes private topics and provider identifiers");

            JournalDao into = target.dao();
            into.switchTo("move", 0, now - 1000);
            target.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT OR REPLACE INTO break_reminder(singleton,trigger_at,snooze_count,snoozed_until,skipped_at,"
                            + "handled_entry,notified_due,request_id) VALUES (1, 21, 0, 0, 0, 1, 0, 1)");
            TopicRow keep = new TopicRow();
            keep.token = "target-token";
            keep.text = "Приватная тема устройства";
            long topicId = into.insertTopic(keep);

            JSONObject missingKind = new JSONObject(json);
            missingKind.getJSONArray("categories").getJSONObject(0).remove("background");
            rejects(() -> JournalBackup.read(context, bytes(missingKind.toString()), now));
            JSONObject broken = new JSONObject(json);
            JSONArray entries = broken.getJSONArray("events");
            entries.put(entries.get(0));
            rejects(() -> JournalBackup.read(context, bytes(broken.toString()), now));
            check("move".equals(into.active().type), "malformed copy leaves current data intact");

            JournalBackup.Snapshot snapshot = JournalBackup.read(context, new ByteArrayInputStream(copy), now);
            target.getOpenHelper().getWritableDatabase().execSQL("""
                    CREATE TRIGGER reject_backup BEFORE INSERT ON event
                    BEGIN SELECT RAISE(ABORT, 'simulated database failure'); END
                    """);
            rejects(() -> JournalBackup.restore(target, snapshot));
            check("move".equals(into.active().type), "failed transaction rolls back replacement");
            target.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER reject_backup");
            JournalBackup.restore(target, snapshot);

            check(into.activeForegrounds().isEmpty() && into.entry(sleep).endTs == now
                    && into.entry(move).endTs == now, "backup caps every running timer at snapshot time");
            check(into.entry(work).phaseOne && from.entry(work).comment.equals(into.entry(work).comment),
                    "history, phase flag and comment round-trip");
            check("Учёба".equals(into.category(custom.type).calendarTitle) && into.category(custom.type).archived,
                    "archived category and calendar title round-trip");
            check(into.category("former").background && into.category("former").archived
                    && into.backgroundCategories().size() == 1 && into.activeBackgrounds().isEmpty()
                    && into.entry(office).endTs == now && from.activeBackgrounds().get(0).id == office,
                    "backup preserves category kind and caps the open background only in the snapshot");
            check("Незаконченная задача".equals(into.pendingDraft().text), "draft restored");
            check(into.metricCount(JournalMetric.SNOOZE, now - 60_000, now) == 1, "raw metric restored");
            check(into.pendingCalendar().isEmpty() && into.entry(work).calendarEventId == null,
                    "restored entries remain local");
            check(new JSONObject(json).getInt("version") == 5 && into.category("sleep").color == 0xff134679
                    && into.category("former").color == 0xffad9456,
                    "v5 round trip retains manual choices for known names");
            JSONObject v4 = new JSONObject(json).put("version", 4);
            JournalBackup.restore(target, JournalBackup.read(context, bytes(v4.toString()), now));
            check(into.category("sleep").color == 0xff7986cb && into.category("former").archived
                    && into.category("former").color == 0xffad9456 && into.category(custom.type).color == 0xff225588
                    && into.entry(sleep).endTs == now && into.pendingCalendar().isEmpty() && into.pendingCalendarColors().isEmpty(),
                    "v4 updates active known colors without touching archived colors or exporting old events");
            JSONObject v3 = new JSONObject(json);
            v3.put("version", 3);
            JSONArray oldCategories = v3.getJSONArray("categories");
            for (int i = 0; i < oldCategories.length(); i++) {
                oldCategories.getJSONObject(i).remove("archived");
                oldCategories.getJSONObject(i).remove("background");
            }
            JournalBackup.restore(target, JournalBackup.read(context, bytes(v3.toString()), now));
            check(!into.category("office").background && into.category("office-2").background
                    && into.backgroundCategories().size() == 1 && into.entry(office).type.equals("office")
                    && !into.category(custom.type).archived && into.category("sleep").color == 0xff7986cb
                    && into.category("office-2").color == 0xffd50000 && into.pendingCalendarColors().isEmpty(),
                    "v3 import preserves IDs and normalizes colors including the seeded office");
            JSONObject v2 = new JSONObject(v3.toString());
            v2.put("version", 2);
            v2.remove("subcategories");
            JSONArray categories = v2.getJSONArray("categories");
            for (int i = 0; i < categories.length(); i++) categories.getJSONObject(i).remove("remindBreak");
            JournalBackup.restore(target, JournalBackup.read(context, bytes(v2.toString()), now));
            check(into.subcategories("study").size() == 5 && into.category(custom.type).remindBreak
                    && into.backgroundCategories().size() == 1 && into.category("office-2").background
                    && !into.category("move").remindBreak && into.category("sleep").color == 0xff7986cb
                    && into.category("study").color == 0xff039be5 && into.pendingCalendar().isEmpty(),
                    "v2 backups receive subjects, focus defaults and the current palette without export");
            check(into.topics().size() == 1 && into.topics().get(0).id == topicId,
                    "target private queue survives replacement");
            try (Cursor reminders = target.getOpenHelper().getReadableDatabase().query("SELECT * FROM break_reminder")) {
                check(!reminders.moveToFirst(), "clear reminder state from previous journal");
            }
        } finally {
            source.close();
            target.close();
            context.deleteDatabase(sourceName);
            context.deleteDatabase(targetName);
        }
    }

    private void legacy(Context context) throws Exception {
        String sourceName = "backup-v1-source-test.db";
        String targetName = "backup-v1-target-test.db";
        context.deleteDatabase(sourceName);
        context.deleteDatabase(targetName);
        Store old = new Store(context, sourceName);
        Journal target = Journal.open(context, targetName);
        try {
            long now = System.currentTimeMillis();
            long task = old.saveTask(0, 1, "Отчёт", "Проверить итог");
            old.toggle(task, now - 1_000);
            String file = old.backup(now);
            JournalBackup.restore(target, JournalBackup.read(context, bytes(file), now));
            Entry work = target.dao().recent(1).get(0);
            check("work".equals(work.type) && "Отчёт\nПроверить итог".equals(work.comment),
                    "use the same legacy migration for groups, titles and descriptions");
            check(work.endTs == now && target.dao().active() == null && target.dao().pendingCalendar().isEmpty()
                    && target.dao().backgroundCategories().size() == 1,
                    "legacy backup keeps interval and stays local");
        } finally {
            old.close();
            target.close();
            context.deleteDatabase(sourceName);
            context.deleteDatabase(targetName);
        }
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private void rejects(CheckedRunnable action) throws Exception {
        try {
            action.run();
        } catch (Exception expected) {
            checks++;
            return;
        }
        throw new AssertionError("restore accepted invalid data");
    }

    private void check(boolean passed, String label) {
        checks++;
        if (!passed) throw new AssertionError(label);
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
