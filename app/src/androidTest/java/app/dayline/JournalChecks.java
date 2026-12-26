package app.dayline;

import android.content.Context;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.SupportSQLiteOpenHelper;
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory;
import app.dayline.core.Model.Snapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class JournalChecks {
    private static final long MORNING = 1_767_254_400_000L;
    private int checks;

    public static int run(Context context) throws Exception {
        JournalChecks test = new JournalChecks();
        test.migration(context);
        test.upgradeV3(context);
        test.upgradeV4(context);
        test.switches(context);
        test.quickRestart(context);
        test.runningEditor(context);
        test.backgroundsAndArchive(context);
        test.foregroundCommands(context);
        test.manualAndSubjects(context);
        test.calendarColorWindow(context);
        return test.checks;
    }

    private void runningEditor(Context context) {
        String db = "active-editor.db";
        context.deleteDatabase(db);
        Journal journal = Journal.open(context, db);
        try {
            JournalDao dao = journal.dao();
            long t = System.currentTimeMillis() - 3_600_000;
            long math = dao.subcategories("study").get(0).id;
            long micro = dao.subcategories("study").get(1).id;
            dao.switchTo("work", 0, t);
            long work = dao.active().id;
            dao.switchSubject("study", math, 0, -1, t + 60_000);
            long study = dao.active().id;
            long revision = dao.foregroundRevision();
            rejects(() -> dao.saveRunning(work, "study", math, t, null, null, null));
            rejects(() -> dao.saveRunning(study, "study", null, t, null, null, null));
            rejects(() -> dao.saveRunning(work, "move", null, System.currentTimeMillis() + 60_000, null, null, null));
            rejects(() -> dao.saveRunning(work, "office", math, t, null, null, null));
            check(dao.activeForegrounds().size() == 2 && dao.entry(work).startTs == t
                    && dao.foregroundRevision() == revision && dao.pendingCalendar().isEmpty(), "invalid edits are atomic");
            dao.saveRunning(work, "study", micro, t + 90_000, "2", null, null);
            check(dao.activeSubject("study", micro).id == work && dao.activeSubject("study", math).id == study
                    && dao.reminderState().seriesStart() == t + 60_000 && dao.reminderState().seriesId() == study,
                    "both subjects run and earliest corrected start sets deadline");
            check(!dao.switchTo("work", 0, revision, t + 95_000)
                    && !dao.switchTo("work", work, t + 95_000), "old widget and category commands ignored");
            dao.saveRunning(work, "study", micro, t - 60_000, "3", null, null);
            check(dao.reminderState().seriesStart() == t - 60_000, "earlier edit moves shared countdown");
            dao.saveRunning(work, "office", null, t - 60_000, "4", null, null);
            check(dao.activeBackgrounds().get(0).id == work && dao.reminderState().seriesStart() == t + 60_000
                    && dao.pendingCalendar().isEmpty(), "move to background keeps time and updates countdown");
            check(dao.deleteRunning(study) && dao.reminderState().seriesId() == 0
                    && dao.pendingCalendar().isEmpty() && dao.removals().isEmpty(), "discard leaves no reminder or export");
            dao.saveRunning(work, "break", null, t, "note", t + 120_000, null);
            check(dao.entry(work).timerClosed && dao.entry(work).endTs == t + 120_000
                    && dao.lastBreakStart() == t && dao.pendingCalendar().size() == 1, "stop saves category and queues once");
            rejects(() -> dao.saveRunning(work, "work", null, t, null, null, null));
            check(!dao.deleteRunning(work), "cannot discard a stopped entry through live editor");
            dao.switchTo("break", 0, t + 125_000);
            long restart = dao.active().id;
            check(dao.saveRunning(restart, "break", null, t + 125_000, "next", t + 150_000, null) == work
                    && "note\nnext".equals(dao.entry(work).comment) && dao.entry(restart) == null,
                    "stop in editor follows the quick restart rule");
        } finally { journal.close(); context.deleteDatabase(db); }
    }

    private void quickRestart(Context context) {
        String name = "quick-restart-test.db";
        context.deleteDatabase(name);
        Journal journal = Journal.open(context, name);
        try {
            JournalDao dao = journal.dao();
            long t = MORNING;
            dao.switchTo("work", 0, t);
            long work = dao.active().id;
            dao.comment(work, "Первая");
            dao.switchTo("work", work, t + 10_000);
            dao.bindCalendar(work, 24, "test");
            Entry sent = dao.entry(work);
            dao.acknowledgeExport(sent, 37);
            dao.switchTo("work", 0, t + 69_999);
            long again = dao.active().id;
            check(again != work && !dao.switchTo("work", work, t + 70_000), "old stop cannot stop a restart");
            dao.comment(again, "Вторая");
            dao.switchTimer("work", null, false, again, -1, t + 120_000, new JournalDao.CalendarSelection(24, "test"));
            Entry combined = dao.entry(work);
            check(combined.startTs == t && combined.endTs == t + 120_000 && dao.entry(again) == null
                    && "Первая\nВторая".equals(combined.comment), "59.999 s gap included, both notes retained");
            dao.acknowledgeExport(sent, 37);
            check(dao.pendingCalendar().size() == 1 && dao.pendingCalendar().get(0).id == work
                    && combined.calendarEventId == 37 && combined.calendarTarget == 24 && dao.removals().isEmpty(),
                    "an earlier calendar acknowledgement cannot drop the merged edit");
            dao.switchTo("work", 0, t + 180_000);
            long fresh = dao.active().id;
            dao.switchTo("work", fresh, t + 181_000);
            check(dao.entry(fresh) != null && dao.entry(work).endTs == t + 120_000, "one minute stays separate");
            dao.saveClosed(fresh, "work", t + 180_000, t + 181_001, null);
            dao.switchTo("work", 0, t + 182_000);
            dao.switchTo("work", dao.active().id, t + 183_000);
            check(dao.entry(fresh).endTs == t + 181_001, "manual time correction stays separate");
            dao.switchTo("move", 0, t);
            long move = dao.active().id;
            dao.switchTo("move", move, t + 10_000);
            dao.bindCalendar(move, 9, "first");
            dao.acknowledgeExport(dao.entry(move), 38);
            dao.switchTo("move", 0, t + 10_100);
            long next = dao.active().id;
            dao.switchTimer("move", null, false, next, -1, t + 15_000, new JournalDao.CalendarSelection(9, "second"));
            check(dao.entry(move).endTs == t + 10_000 && dao.entry(next).calendarPending == 1,
                    "an account change keeps the second timer out of the previous calendar");
            long manual = dao.saveClosed(0, "sleep", t + 100, t + 200, null);
            dao.switchTo("sleep", 0, t + 201);
            dao.switchTo("sleep", dao.active().id, t + 300);
            check(dao.entry(manual).endTs == t + 200, "manual record is not an earlier timer");

            long math = dao.subcategories("study").get(2).id, micro = dao.subcategories("study").get(1).id;
            dao.switchSubject("study", math, 0, -1, t + 500);
            long first = dao.active().id;
            dao.switchTo("study", first, t + 600);
            dao.switchSubject("study", micro, 0, -1, t + 610);
            long other = dao.active().id;
            dao.switchSubject("study", math, 0, -1, t + 620);
            dao.switchSubject("study", math, dao.active().id, -1, t + 800);
            check(dao.entry(first).endTs == t + 800 && dao.active().id == other, "parallel subject stays active");
            dao.switchTo("study", other, t + 900);
            check(dao.entry(other).startTs == t + 610 && dao.entry(other).endTs == t + 900, "different subject stays separate");
            dao.toggleBackground("office", 0, t);
            long office = dao.activeOfType("office").id;
            dao.toggleBackground("office", office, t + 1);
            dao.toggleBackground("office", 0, t + 1);
            dao.toggleBackground("office", dao.activeOfType("office").id, t + 4);
            check(dao.entry(office).endTs == t + 4 && dao.activeBackgrounds().isEmpty(), "immediate background restart");
        } finally {
            journal.close();
            context.deleteDatabase(name);
        }
    }

    private void calendarColorWindow(Context context) {
        String name = "calendar-color-queue-test.db";
        context.deleteDatabase(name);
        Journal journal = Journal.open(context, name);
        try {
            JournalDao dao = journal.dao();
            // March 30 crosses the spring DST change. March 24 midnight was still UTC+1.
            Clock clock = Clock.fixed(Instant.parse("2025-03-30T16:00:00Z"), ZoneId.of("Europe/Berlin"));
            long from = Instant.parse("2025-03-23T23:00:00Z").toEpochMilli();
            long until = Instant.parse("2025-03-30T22:00:00Z").toEpochMilli();
            long crosses = published(dao, "office", from - 100, from + 1);
            long today = published(dao, "office", until - 1, until);
            published(dao, "office", from - 100, from);
            published(dao, "office", until, until + 100);
            published(dao, "work", from, from + 100);
            Entry imported = new Entry();
            imported.type = "office"; imported.startTs = from; imported.endTs = until;
            dao.insertEvent(imported);
            long inflight = dao.saveClosed(0, "office", from, until, "Первая отправка");
            dao.bindCalendar(inflight, 9, "fixture");
            Category office = dao.category("office");
            office.color = 0xff001122;
            check(dao.saveCategory(office, clock), "color change schedules a calendar drain");
            check(!dao.saveCategory(office, clock), "saving the same color adds no calendar work");
            Set<Long> pending = dao.pendingCalendarColors().stream().map(e -> e.id).collect(Collectors.toSet());
            check(pending.size() == 2 && pending.contains(crosses) && pending.contains(today)
                    && dao.pendingCalendar().size() == 1, "only published overlapping rows and the current type receive color-only work");
            dao.acknowledgeExport(dao.entry(inflight), 43);
            check(dao.pendingCalendarColors().size() == 3, "a change during the first provider write survives its acknowledgement");
            int previous = office.color;
            office.color = 0xffaabbcc;
            dao.saveCategory(office, clock);
            dao.finishCalendarColor(crosses, "office", previous);
            check(dao.entry(crosses).calendarColorPending == office.color, "a stale completion cannot drop the newest color");
            dao.finishCalendarColor(crosses, "office", office.color);
            check(dao.entry(crosses).calendarColorPending == null, "the matching completion clears the intent");
        } finally {
            journal.close();
            context.deleteDatabase(name);
        }
    }

    private long published(JournalDao dao, String type, long start, long end) {
        long id = dao.saveClosed(0, type, start, end, "");
        dao.bindCalendar(id, 9, "fixture");
        dao.acknowledgeExport(dao.entry(id), id + 100);
        return id;
    }

    private SupportSQLiteOpenHelper oldJournal(Context context, String name, int version) {
        try (Store old = new Store(context, name)) {
            old.getWritableDatabase();
        }
        SupportSQLiteOpenHelper.Callback upgrade = new SupportSQLiteOpenHelper.Callback(version) {
            @Override public void onCreate(SupportSQLiteDatabase db) { throw new AssertionError(); }
            @Override public void onUpgrade(SupportSQLiteDatabase db, int oldVersion, int newVersion) {
                new LegacyJournalMigration().migrate(db);
                new JournalUpgrade().migrate(db);
                if (newVersion >= 4) new JournalUpgradeV4().migrate(db);
            }
        };
        return new FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(upgrade).build());
    }

    private void upgradeV3(Context context) {
        String name = "upgrade-v3-test.db";
        context.deleteDatabase(name);
        try {
            try (SupportSQLiteOpenHelper helper = oldJournal(context, name, 3)) {
                SupportSQLiteDatabase db = helper.getWritableDatabase();
                Journal.insertCategory(db, "office", "В офисе", Category.WORK, 0xff123456);
                Journal.insertCategory(db, "office-2", "Филиал", Category.OTHER, 0xff112233);
                db.execSQL("INSERT INTO event(id,type,start_ts,end_ts,calendar_event_id,phase_one) "
                        + "VALUES (23,'office',100,200,32,1),(24,'office',250,NULL,NULL,0)");
                db.execSQL("INSERT INTO day_draft(id,text) VALUES (23,'Старый черновик')");
            }
            Journal journal = Journal.open(context, name);
            try {
                JournalDao dao = journal.dao();
                check(dao.backgroundCategories().size() == 1 && "office-3".equals(dao.backgroundCategories().get(0).type),
                        "office receives an independent collision-safe stable ID on v3 upgrade");
                check(!dao.category("office").background && !dao.category("office").archived
                        && dao.active().id == 24 && dao.entry(23).calendarEventId == 32 && dao.entry(23).phaseOne
                        && "Старый черновик".equals(dao.draft(23).text), "v3 tracking, export and draft survive upgrade");
            } finally { journal.close(); }
            Journal again = Journal.open(context, name);
            try {
                check(again.dao().backgroundCategories().size() == 1 && again.dao().category("office-3").background,
                        "reopening keeps the seeded ID");
            } finally { again.close(); }
        } finally {
            context.deleteDatabase(name);
        }
    }

    private void upgradeV4(Context context) {
        String name = "upgrade-v4-colors-test.db";
        // Local Wednesday in Kathmandu. Monday midnight falls on Sunday evening in UTC.
        Clock clock = Clock.fixed(Instant.parse("2025-03-26T04:15:00Z"), ZoneId.of("Asia/Kathmandu"));
        long monday = Instant.parse("2025-03-23T18:15:00Z").toEpochMilli();
        long now = clock.millis();
        context.deleteDatabase(name);
        try {
            try (SupportSQLiteOpenHelper helper = oldJournal(context, name, 4)) {
                SupportSQLiteDatabase db = helper.getWritableDatabase();
                db.execSQL("UPDATE category SET name='Заказы',calendar_title='Работа',color=11 WHERE type='work'");
                db.execSQL("UPDATE category SET archived=1,color=12 WHERE type='sleep'");
                db.execSQL("DELETE FROM category WHERE type='break'");
                Journal.insertCategory(db, "custom", "  УЧЕБА  ", Category.OTHER, 13);
                db.execSQL("INSERT INTO subcategory(id,type,name,archived) VALUES (98,'custom','Предмет',0)");
                oldPublished(db, 1, "custom", monday, monday + 10);
                db.execSQL("UPDATE event SET subcategory_id=98,subcategory_name='Предмет' WHERE id=1");
                oldPublished(db, 2, "office", monday - 1, monday + 10);
                db.execSQL("UPDATE event SET calendar_color_pending=42,calendar_pending=1 WHERE id=2");
                oldPublished(db, 3, "office", now, now);
                oldPublished(db, 4, "office", now + 1, now + 2);
                oldPublished(db, 5, "work", monday, now);
                oldPublished(db, 6, "sleep", monday, now);
                db.execSQL("INSERT INTO event(id,type,start_ts,end_ts,calendar_pending,calendar_target,calendar_account) "
                        + "VALUES (7,'office',?,?,1,9,'fixture'),(8,'office',?,?,0,NULL,NULL),"
                        + "(9,'office',?,?,1,NULL,NULL),(10,'office',?,?,0,9,'fixture')",
                        new Object[]{monday,now,monday,now,monday,now,monday,now});
            }
            Journal journal = Journal.open(context, name, clock);
            try {
                JournalDao dao = journal.dao();
                check(dao.category("custom").color == 0xff039be5 && dao.category("office").color == 0xffd50000
                        && dao.category("work").color == 11, "apply known names to existing types and keep unknown colors");
                check(dao.category("sleep").archived && dao.category("sleep").color == 12 && dao.category("break") == null,
                        "palette upgrade leaves archived and missing categories alone");
                Entry subject = dao.entry(1);
                check(subject.calendarColorPending == 0xff039be5 && subject.calendarEventId == 101
                        && subject.startTs == monday && subject.endTs == monday + 10 && subject.subcategoryId == 98
                        && subject.subcategoryName.equals(dao.subcategory(98).name), "Monday boundary keeps identity, subject and times");
                check(dao.entry(2).calendarColorPending == null && dao.entry(2).calendarPending == 1
                        && dao.entry(3).calendarColorPending == 0xffd50000 && dao.entry(4).calendarColorPending == null,
                        "skip Sunday overlap and future starts, keeping existing full exports");
                check(dao.entry(5).calendarColorPending == 11 && dao.entry(6).calendarColorPending == null,
                        "repair the provider color of custom active categories only");
                check(dao.entry(7).calendarColorPending == 0xffd50000 && dao.entry(8).calendarColorPending == null
                        && dao.entry(9).calendarColorPending == null && dao.entry(9).calendarPending == 1
                        && dao.entry(10).calendarColorPending == null, "queue bound first export, preserve local and unbound states");
                dao.acknowledgeExport(dao.entry(7), 107);
                check(dao.pendingCalendarColors().size() == 4, "in-flight color becomes available after publication");
                dao.finishCalendarColor(1, "custom", 0xff039be5);
            } finally { journal.close(); }
            Journal reopened = Journal.open(context, name, clock);
            try {
                check(reopened.dao().entry(1).calendarColorPending == null, "reopening never reruns the automatic correction");
            } finally { reopened.close(); }
        } finally {
            context.deleteDatabase(name);
        }
    }

    private void oldPublished(SupportSQLiteDatabase db, long id, String type, long start, long end) {
        db.execSQL("INSERT INTO event(id,type,start_ts,end_ts,calendar_event_id,calendar_target,calendar_account,exported_start,exported_end) "
                        + "VALUES (?,?,?,?,?,9,'fixture',?,?)",
                new Object[]{id,type,start,end,id + 100,start,end});
    }

    private void backgroundsAndArchive(Context context) {
        String name = "background-archive-test.db";
        context.deleteDatabase(name);
        Journal journal = Journal.open(context, name);
        try {
            JournalDao dao = journal.dao();
            long now = System.currentTimeMillis() - 60_000;
            check(dao.backgroundCategories().size() == 1 && "В офисе".equals(dao.category("office").name)
                    && dao.category("office").background && dao.allCategories().size() == 6,
                    "fresh office sits outside the five foreground categories");
            Category remote = new Category();
            remote.type = "remote";
            remote.name = "На связи";
            remote.background = true;
            remote.role = Category.BREAK;
            dao.saveCategory(remote);
            check(dao.toggleBackground("office", 0, now) && dao.active() == null && dao.firstTrackedId() == 0,
                    "background can start before any foreground tracking");
            long office = dao.activeBackgrounds().get(0).id;
            check(!dao.toggleBackground("office", 0, now) && !dao.toggleBackground("office", -1, now)
                    && !dao.toggleBackground("work", 0, now) && !dao.switchTo("office", 0, now),
                    "commands reject wrong mode and stale ID");
            dao.switchTo("work", 0, now + 10);
            long work = dao.active().id;
            check(dao.toggleBackground("remote", 0, now + 20) && dao.activeBackgrounds().size() == 2
                    && dao.active().id == work && dao.lastBreakStart() == null && dao.firstTrackedId() == work,
                    "parallel background activities leave the foreground and break clock alone");
            check(!dao.toggleBackground("remote", office, now + 25), "one background cannot stop another");
            long subject = dao.saveSubcategory("work", 0, "Планирование");
            long earlier = dao.saveClosed(0, "work", subject, now - 100, now, "История");
            dao.bindCalendar(earlier, 9, "example");
            dao.acknowledgeExport(dao.entry(earlier), 42);
            long closedOffice = dao.saveClosed(0, "office", now - 20, now + 1, "Прибытие");
            check(dao.periodEntries(now, now + 15).size() == 3 && dao.periodEntries(now + 15, now + 20).size() == 2
                    && dao.recentClosed(2).size() == 2 && dao.recentClosed(1).get(0).id == closedOffice,
                    "period intersection and closed-row pagination include both kinds");
            check(dao.periodEntries(now + 15, now + 15).isEmpty(), "empty period contains no intervals");
            Category staleWork = dao.category("work");
            check(dao.archiveCategory("work", now + 40) && !dao.archiveCategory("work", now + 41)
                    && dao.active() == null && dao.entry(work).endTs == now + 40 && dao.entry(work).calendarPending == 1
                    && dao.activeBackgrounds().size() == 2, "archive closes the running foreground only");
            check(dao.category("work").archived && dao.subcategory(subject).archived && dao.subcategories("work").isEmpty()
                    && dao.categories().size() == 4 && dao.entry(earlier).calendarPending == 0
                    && dao.entry(earlier).calendarEventId == 42 && dao.removals().isEmpty(),
                    "archive hides the category and its children while retaining exported history");
            check(!dao.switchTo("work", 0, now + 42), "a stale widget cannot select an archived category");
            dao.saveClosed(earlier, "work", subject, now - 100, now, "Правка архива");
            check("Правка архива".equals(dao.entry(earlier).comment) && "Планирование".equals(dao.entry(earlier).subcategoryName),
                    "historical entries can retain their archived category and subject");
            rejects(() -> dao.saveCategory(staleWork));
            rejects(() -> dao.saveClosed(0, "work", null, now, now + 10, ""));
            rejects(() -> dao.saveClosed(closedOffice, "work", subject, now, now + 10, ""));
            rejects(() -> dao.saveSubcategory("work", 0, "Новая"));
            rejects(() -> dao.saveSubcategory("office", 0, "Новая"));
            rejects(() -> dao.saveClosed(0, "office", subject, now, now + 10, ""));
            check(dao.toggleBackground("office", office, now + 45) && dao.entry(office).endTs == now + 45
                    && dao.entry(office).calendarPending == 1 && dao.activeBackgrounds().size() == 1,
                    "stopping a background exports only its own interval");
            check(dao.archiveCategory("remote", now + 50) && dao.activeBackgrounds().isEmpty()
                    && dao.backgroundCategories().size() == 1 && !dao.toggleBackground("remote", 0, now + 60)
                    && dao.backupMetrics().size() == 1, "background archive closes only the selected interval without metrics");
        } finally {
            journal.close();
            context.deleteDatabase(name);
        }
    }

    private void rejects(Runnable write) {
        try {
            write.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError("Accepted an unavailable category or subcategory");
    }

    private void foregroundCommands(Context context) throws Exception {
        String name = "foreground-commands-test.db";
        context.deleteDatabase(name);
        Journal journal = Journal.open(context, name);
        try {
            JournalDao dao = journal.dao();
            long now = System.currentTimeMillis() - 60_000;
            long subject = dao.subcategories("study").get(0).id;
            long beforeStart = dao.foregroundRevision();
            check(dao.toggleBackground("office", 0, now), "start office with the subject picker open");
            long office = dao.activeBackgrounds().get(0).id;
            check(dao.switchSubject("study", subject, 0, beforeStart, now + 1),
                    "the subject picker remains valid after a background start");
            long study = dao.active().id;
            long beforeStop = dao.foregroundRevision();
            check(dao.toggleBackground("office", office, now + 2), "stop office with a widget frame visible");
            check(dao.switchTo("study", study, beforeStop, now + 3),
                    "widget stop remains valid after a background stop");
            check(dao.deleteClosed(study) && !dao.switchTo("work", 0, beforeStart, now + 4),
                    "deleting a completed foreground cycle cannot revive an old idle command");
            long beforeRestore = dao.foregroundRevision();
            var output = new java.io.ByteArrayOutputStream();
            JournalBackup.write(journal, output, now + 5);
            var snapshot = JournalBackup.read(context, new java.io.ByteArrayInputStream(output.toByteArray()), now + 5);
            JournalBackup.restore(journal, snapshot);
            check(!dao.switchSubject("study", subject, 0, beforeRestore, now + 6)
                    && dao.switchSubject("study", subject, 0, dao.foregroundRevision(), now + 6),
                    "restoring an identical idle journal accepts only newly rendered commands");
        } finally {
            journal.close();
            context.deleteDatabase(name);
        }
    }

    private void manualAndSubjects(Context context) throws Exception {
        String name = "manual-subject-test.db";
        context.deleteDatabase(name);
        Journal journal = Journal.open(context, name);
        try {
            JournalDao dao = journal.dao();
            long now = System.currentTimeMillis() - 60_000;
            var options = dao.subcategories("study");
            check(options.stream().map(o -> o.name).collect(java.util.stream.Collectors.joining(","))
                    .equals("ТВиМС,Микра,Матан,ДатаИнж,Курсовая"), "default subject order");
            long math = options.get(2).id, micro = options.get(1).id;
            check(!dao.switchTo("study", 0, now), "subject required");
            check(dao.switchSubject("study", math, 0, -1, now), "start selected subject");
            long first = dao.active().id;
            long manual = dao.saveClosed(0, "work", now - 300, now + 400, "Наложение");
            check(dao.active().id == first && dao.entry(manual).calendarPending == 1, "overlap while tracking");
            check(!dao.switchSubject("study", micro, first, -1, now + 1000)
                    && dao.switchSubject("study", micro, 0, -1, now + 1000), "start a second independent subject");
            long second = dao.active().id;
            check(dao.entry(first).endTs == null && "Микра".equals(dao.active().subcategoryName)
                    && dao.activeForegrounds().size() == 2, "both subjects remain open");
            check(!dao.deleteClosed(second), "cannot delete active timer");
            check(dao.switchSubject("study", micro, second, -1, now + 2000)
                    && !dao.switchSubject("study", micro, second, -1, now + 2001)
                    && dao.active().id == first, "stop only the selected subject, once");
            dao.saveSubcategory("study", math, "Математика");
            check("Матан".equals(dao.entry(first).subcategoryName), "preserve original subject label");
            dao.archiveSubcategory(math);
            check(!dao.switchSubject("study", math, 0, -1, now + 2100)
                    && dao.switchTo("study", first, now + 2100) && dao.active() == null
                    && !dao.switchSubject("study", math, 0, -1, now + 2200),
                    "an archived subject can still be stopped by its entry ID");
            dao.saveClosed(first,"study",math,now-1,now+1500,"архив");
            check("Матан".equals(dao.entry(first).subcategoryName) && dao.subcategories("study").size()==4, "editable archived history");
            Entry exported = dao.entry(manual);
            dao.bindCalendar(manual, 10,"fixture");
            dao.saveClosed(manual, "move", now-100, now+100, "Изменение");
            dao.acknowledgeExport(exported, 17);
            check(dao.entry(manual).calendarPending == 1, "stale provider ack cannot lose an edit");
            check(dao.deleteClosed(manual) && !dao.deleteClosed(manual), "delete once");
            long priorFrame = dao.foregroundRevision();
            long transientEntry = dao.saveClosed(0, "move", now - 600, now, "");
            dao.deleteClosed(transientEntry);
            check(!dao.switchSubject("study", micro, 0, priorFrame, now + 2700), "idle picker cannot replay after newer deleted interval");
            check(dao.removals().get(0).remote == 17, "queue deletion after local remove");
            long walk = dao.saveSubcategory("move", 0, "Пешком");
            check(dao.switchSubject("move", walk, 0, -1, now + 2800), "start the last available subject");
            long archivedRun = dao.activeSubject("move", walk).id;
            dao.archiveSubcategory(walk);
            check(dao.switchTo("move", 0, now + 2850), "the plain timer can run alongside an archived subject");
            long plain = dao.activeSubject("move", null).id;
            check(!dao.switchSubject("move", walk, plain, -1, now + 2900)
                    && dao.switchTo("move", archivedRun, now + 2900)
                    && dao.entry(archivedRun).endTs == now + 2900 && dao.entry(plain).endTs == null
                    && dao.switchTo("move", plain, now + 2950), "stop the archived subject and keep the plain timer");
            dao.switchTo("work",0,now+3000);
            long work = dao.active().id;
            dao.switchTo("work",work,now+4000);
            // A draft created by an earlier release must survive editing and backup.
            journal.getOpenHelper().getWritableDatabase().execSQL(
                    "UPDATE event SET phase_one=1 WHERE id=?", new Object[]{work});
            journal.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO day_draft(id,text) VALUES (?,?)", new Object[]{work, "Из черновика"});
            dao.deleteClosed(work);
            check(dao.entry(work) == null && dao.draft(work).detachedEnd == now+4000, "independent daily draft retained");
            java.io.ByteArrayOutputStream file = new java.io.ByteArrayOutputStream();
            JournalBackup.write(journal,file,now+5000);
            JournalBackup.restore(journal,JournalBackup.read(context,new java.io.ByteArrayInputStream(file.toByteArray()),now+5000));
            check("Из черновика".equals(dao.draft(work).text) && dao.subcategory(math).archived
                    && "Матан".equals(dao.entry(first).subcategoryName), "subjects, detached task and history survive backup");
        } finally { journal.close(); context.deleteDatabase(name); }
    }

    private void migration(Context context) {
        String name = "journal-migration-test.db";
        context.deleteDatabase(name);
        try {
            long now = System.currentTimeMillis();
            long start = now - 60_000L;
            Store old = new Store(context, name);
            long historyId;
            long overlapId;
            long firstOpenId;
            long secondOpenId;
            try {
                long studyGroup = old.saveGroup(0, "Учёба", 0xff2566aa);
                long work = old.saveTask(0, 1, "Отчёт", "Добавить таблицу");
                long study = old.saveTask(0, studyGroup, "Лекция", "");
                historyId = old.saveSession(0, work, start, start + 10_000, now);
                overlapId = old.saveSession(0, study, start + 5_000, start + 15_000, now);
                old.toggle(work, start + 20_000);
                old.toggle(study, start + 25_000);
                Snapshot legacy = old.snapshot();
                firstOpenId = legacy.running(work).id;
                secondOpenId = legacy.running(study).id;
            } finally {
                old.close();
            }

            Journal journal = Journal.open(context, name);
            try {
                JournalDao dao = journal.dao();
                check(dao.categories().size() == 6, "retain all legacy groups and add missing defaults");
                check(dao.backgroundCategories().size() == 1, "seed office for legacy installations");
                check(dao.category("work").color == 0xffd50000, "apply the current palette to known legacy groups");
                check(dao.category("sleep") != null && dao.category("move") != null, "stable default IDs");
                check(dao.active() == null && dao.recent(10).size() == 4, "keep all intervals and start idle");
                Entry work = dao.entry(historyId);
                Entry study = dao.entry(overlapId);
                check(work.startTs == start && work.endTs == start + 10_000, "keep work timestamps");
                check(study.startTs == start + 5_000 && study.endTs == start + 15_000, "keep overlapping study");
                check("Отчёт\nДобавить таблицу".equals(work.comment) && "Лекция".equals(study.comment),
                        "move titles and descriptions to comments");
                check(Category.STUDY.equals(dao.category(study.type).role), "recognize legacy study role");
                check(dao.subcategories(study.type).size() == 5 && dao.category(study.type).remindBreak, "reuse legacy Study with its five subjects");
                dao.saveClosed(overlapId, study.type, study.startTs, study.endTs, "Правка старой записи");
                check(dao.entry(overlapId).calendarPending == 0, "editing imported history keeps its original visibility");
                Entry firstOpen = dao.entry(firstOpenId);
                Entry secondOpen = dao.entry(secondOpenId);
                check(firstOpen.endTs != null && firstOpen.endTs.equals(secondOpen.endTs)
                        && firstOpen.endTs >= now && firstOpen.endTs <= System.currentTimeMillis(),
                        "close legacy timers at one migration timestamp");
                check(dao.pendingCalendar().isEmpty() && dao.pendingDraft() == null, "no retroactive exports");
                dao.comment(historyId, "Уточнение к старой записи");
                check(dao.pendingCalendar().isEmpty(), "editing imported history stays local");
                check(dao.metricCount(JournalMetric.GAPLESS_SWITCH, start, Long.MAX_VALUE) == 0,
                        "do not infer historical switches from imported intervals");
                check(dao.switchTo("move", 0, firstOpen.endTs) && dao.active().id > secondOpenId,
                        "start fresh with a new stable ID");
                check(dao.metricCount(JournalMetric.GAPLESS_SWITCH, start, Long.MAX_VALUE) == 0,
                        "do not join the first timer to migration closure");
            } finally {
                journal.close();
            }
        } finally {
            context.deleteDatabase(name);
        }
    }

    private void switches(Context context) throws Exception {
        String name = "journal-switch-test.db";
        context.deleteDatabase(name);
        Journal journal = Journal.open(context, name);
        try {
            JournalDao dao = journal.dao();
            check(dao.categories().size() == 5 && dao.active() == null, "seed categories including Study on clean install");
            check(dao.category("sleep").color == 0xff7986cb && dao.category("break").color == 0xfff6bf26
                    && dao.category("move").color == 0xff616161 && dao.category("work").color == 0xffd50000
                    && dao.category("study").color == 0xff039be5 && dao.category("office").color == 0xffd50000,
                    "fresh foreground and background categories use the agreed palette");
            Category study = new Category();
            study.type = "seminar";
            study.name = "Семинар";
            study.role = Category.STUDY;
            study.calendarTitle = "Учёба";
            study.color = 0xff6699cc;
            dao.saveCategory(study);

            check(dao.switchTo("work", 0, MORNING), "start work");
            long work = dao.active().id;
            check(!dao.switchTo("work", 0, MORNING), "ignore a duplicate start");
            check(!dao.switchTo("missing", work, MORNING), "unknown category preserves active timer");
            check(dao.switchTo("seminar", 0, MORNING), "start a second timer at the same millisecond");
            long seminar = dao.activeOfType("seminar").id;
            check(seminar > work && dao.entry(work).endTs == null && dao.entry(seminar).startTs == MORNING
                    && dao.pendingCalendar().isEmpty(), "parallel start leaves both intervals open and local");
            check(!dao.switchTo("seminar", work, MORNING), "another category cannot stop this timer");
            check(dao.switchTo("break", 0, MORNING + 120_000), "start break");
            long breakId = dao.activeOfType("break").id;
            check(dao.lastBreakStart() == MORNING + 120_000,
                    "record the start of the phase-zero interval");
            check(dao.runningSinceBreak(MORNING + 125_000) == 5000, "compute elapsed time from raw break");
            check(dao.switchTo("move", 0, MORNING + 130_000), "start movement");
            long move = dao.activeOfType("move").id;
            check(dao.switchTo("sleep", 0, MORNING + 140_000), "start sleep");
            long sleep = dao.activeOfType("sleep").id;
            check(dao.activeForegrounds().size() == 5 && dao.switchTo("work", work, MORNING + 140_000)
                    && dao.activeForegrounds().size() == 4 && dao.active().id == sleep
                    && !dao.switchTo("work", work, MORNING + 140_001), "stop the oldest of five without disturbing the rest");
            check(dao.switchTo("seminar", seminar, MORNING + 140_000)
                    && dao.switchTo("break", breakId, MORNING + 140_000)
                    && dao.switchTo("move", move, MORNING + 140_000), "stop individual intervals");
            check(!dao.entry(work).phaseOne && !dao.entry(seminar).phaseOne
                    && dao.pendingDraft() == null, "sleep does not mark work or create a draft");
            check(dao.metricCount(JournalMetric.PHASE_ONE, MORNING, Long.MAX_VALUE) == 0,
                    "sleep does not create a day-closing metric");

            dao.comment(seminar, "Подготовить заметки");
            check("Подготовить заметки".equals(dao.entry(seminar).comment), "comment a closed entry");
            check(dao.pendingCalendar().size() == 4, "all live closures enter calendar queue");
            dao.calendarDone(work, 42L);
            check(dao.entry(work).calendarEventId == 42L && dao.pendingCalendar().size() == 3,
                    "acknowledging one calendar export removes only that entry");
            dao.comment(work, "Первая редакция");
            dao.comment(work, "Вторая редакция");
            dao.calendarDone(work, 42L, "Первая редакция");
            check(dao.entry(work).calendarPending == 1, "an older calendar write cannot clear a newer comment");
            dao.calendarDone(work, 42L, "Вторая редакция");
            check(dao.entry(work).calendarPending == 0, "the current calendar write clears pending status");
            check(dao.metricCount(JournalMetric.GAPLESS_SWITCH, MORNING, MORNING + 140_001) == 0,
                    "independent starts do not create gapless switch metrics");
            check(dao.switchTo("sleep", sleep, MORNING + 140_000) && dao.active() == null,
                    "stop at the same millisecond");
            check(!dao.switchTo("work", 0, 0, MORNING + 140_000), "reject an older idle widget frame");
            check(dao.switchTo("sleep", 0, dao.foregroundRevision(), MORNING + 140_000), "restart immediately");
            check(!dao.switchTo("sleep", sleep, MORNING + 146_000) && dao.openDrafts().isEmpty(),
                    "a replay cannot stop a later interval or create a draft");
            competingSwitches(dao);
        } finally {
            journal.close();
            context.deleteDatabase(name);
        }
    }

    private void competingSwitches(JournalDao dao) throws Exception {
        long time = MORNING + 200_000;
        long math = dao.subcategories("study").get(2).id;
        long micro = dao.subcategories("study").get(1).id;
        check(race(() -> dao.switchSubject("study", math, 0, -1, time),
                () -> dao.switchSubject("study", micro, 0, -1, time)) == 2,
                "concurrent starts of different subjects both succeed");
        check(race(() -> dao.switchTo("work", 0, time), () -> dao.switchTo("work", 0, time)) == 1
                && dao.activeForegrounds().size() == 4, "concurrent starts create only one interval for a category");
        long selected = dao.activeSubject("study", math).id;
        check(race(() -> dao.switchTo("study", selected, time), () -> dao.switchSubject("study", math, selected, -1, time)) == 1
                && dao.activeForegrounds().size() == 3 && dao.activeSubject("study", micro) != null,
                "concurrent stop commands close only the selected subject once");
    }

    private int race(java.util.concurrent.Callable<Boolean> left, java.util.concurrent.Callable<Boolean> right) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> first = workers.submit(() -> { start.await(); return left.call(); });
            Future<Boolean> second = workers.submit(() -> { start.await(); return right.call(); });
            start.countDown();
            return (first.get() ? 1 : 0) + (second.get() ? 1 : 0);
        } finally {
            workers.shutdownNow();
        }
    }

    private void check(boolean passed, String label) {
        checks++;
        if (!passed) throw new AssertionError(label);
    }
}
