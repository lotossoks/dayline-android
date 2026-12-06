package app.dayline;

import android.content.Context;
import app.dayline.core.Model.Snapshot;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
        test.switches(context);
        test.manualAndSubjects(context);
        return test.checks;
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
            check(dao.switchSubject("study", micro, first, -1, now + 1000), "switch subjects");
            check(dao.entry(first).endTs == now + 1000 && "Микра".equals(dao.active().subcategoryName), "switch at one boundary");
            check(!dao.deleteClosed(dao.active().id), "cannot delete active timer");
            check(dao.switchSubject("study", micro, dao.active().id, -1, now + 2000) && dao.active() == null, "stop selected subject");
            dao.saveSubcategory("study", math, "Математика");
            check("Матан".equals(dao.entry(first).subcategoryName), "preserve original subject label");
            dao.archiveSubcategory(math);
            dao.saveClosed(first,"study",math,now-1,now+1500,"архив");
            check("Матан".equals(dao.entry(first).subcategoryName) && dao.subcategories("study").size()==4, "editable archived history");
            Entry exported = dao.entry(manual);
            dao.bindCalendar(manual, 10,"fixture");
            dao.saveClosed(manual, "move", now-100, now+100, "Изменение");
            dao.acknowledgeExport(exported, 17);
            check(dao.entry(manual).calendarPending == 1, "stale provider ack cannot lose an edit");
            check(dao.deleteClosed(manual) && !dao.deleteClosed(manual), "delete once");
            long priorFrame = dao.latestEventId();
            long transientEntry = dao.saveClosed(0, "move", now - 600, now, "");
            dao.deleteClosed(transientEntry);
            check(!dao.switchSubject("study", micro, 0, priorFrame, now + 2700), "idle picker cannot replay after newer deleted interval");
            check(dao.removals().get(0).remote == 17, "queue deletion after local remove");
            dao.switchTo("work",0,now+3000);
            long work = dao.active().id;
            dao.switchTo("sleep",work,now+4000);
            dao.saveDraft(work, "Из черновика");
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
                check(dao.category("work").color == 0xff216b58, "retain legacy group color");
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
            Category study = new Category();
            study.type = "seminar";
            study.name = "Семинар";
            study.role = Category.STUDY;
            study.calendarTitle = "Учёба";
            study.color = 0xff6699cc;
            dao.saveCategory(study);

            check(dao.switchTo("work", 0, MORNING), "start work");
            long work = dao.active().id;
            check(!dao.switchTo("break", 0, MORNING), "ignore a stale idle widget action");
            check(!dao.switchTo("missing", work, MORNING), "unknown category preserves active timer");
            check(dao.switchTo("seminar", work, MORNING), "switch at the same millisecond");
            long seminar = dao.active().id;
            check(seminar > work && dao.entry(work).endTs == MORNING && dao.active().startTs == MORNING,
                    "close and start atomically on one boundary");
            check(!dao.switchTo("break", work, MORNING), "repeated action cannot affect the neighboring timer");
            check(dao.switchTo("break", seminar, MORNING + 120_000), "start break");
            long breakId = dao.active().id;
            check(dao.lastBreakStart() == MORNING + 120_000,
                    "record the start of the phase-zero interval");
            check(dao.runningSinceBreak(MORNING + 125_000) == 5000, "compute elapsed time from raw break");
            check(dao.switchTo("move", breakId, MORNING + 130_000), "switch to movement");
            check(dao.switchTo("sleep", -1, MORNING + 140_000), "switch to sleep through an intervening activity");
            check(!dao.entry(work).phaseOne && dao.entry(seminar).phaseOne,
                    "phase one marks only the most recent work or study");
            check(dao.pendingDraft().id == seminar && dao.pendingDraft().text.isEmpty(),
                    "create the matching persistent draft");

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
            check(dao.metricCount(JournalMetric.GAPLESS_SWITCH, MORNING, MORNING + 140_001) == 4,
                    "count gapless transitions from raw rows");

            check(dao.switchTo("sleep", -1, MORNING + 140_000) && dao.active() == null,
                    "same type stops even at the same millisecond");
            check(!dao.switchTo("work", 0, 0, MORNING + 140_000), "reject an older idle widget frame");
            check(dao.switchTo("sleep", 0, dao.latestEventId(), MORNING + 140_000), "restart immediately");
            check(dao.openDrafts().size() == 1 && !dao.entry(work).phaseOne,
                    "restarting sleep cannot mark earlier work");
            check(dao.switchTo("work", -1, MORNING + 141_000), "start work after the previous sleep");
            long nextWork = dao.active().id;
            check(dao.switchTo("sleep", -1, MORNING + 146_000), "mark another work period");
            check(dao.openDrafts().size() == 2 && dao.pendingDraft().id == nextWork, "retain older drafts");
            LocalDate day = LocalDate.of(2026, 1, 1);
            check(dao.phaseOneDayFraction(day, day.plusDays(2), ZoneOffset.UTC) == 0.5,
                    "multiple marks on one day count once");
            dao.saveDraft(nextWork, "Доделать отчёт");
            dao.finishDraft(nextWork);
            dao.saveDraft(nextWork, "Запоздалое изменение");
            check(dao.pendingDraft().id == seminar && dao.draft(nextWork).state == 1
                    && "Доделать отчёт".equals(dao.draft(nextWork).text), "finished draft cannot be overwritten");

            long sleep = dao.active().id;
            competingSwitches(dao, sleep);
        } finally {
            journal.close();
            context.deleteDatabase(name);
        }
    }

    private void competingSwitches(JournalDao dao, long expectedId) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Boolean> work = workers.submit(() -> {
                start.await();
                return dao.switchTo("work", expectedId, MORNING + 200_000);
            });
            Future<Boolean> move = workers.submit(() -> {
                start.await();
                return dao.switchTo("move", expectedId, MORNING + 200_000);
            });
            start.countDown();
            check(work.get() != move.get(), "only one concurrent switch accepts the expected ID");
            check(dao.recent(30).stream().filter(entry -> entry.endTs == null).count() == 1,
                    "concurrent callers leave one open timer");
        } finally {
            workers.shutdownNow();
        }
    }

    private void check(boolean passed, String label) {
        checks++;
        if (!passed) throw new AssertionError(label);
    }
}
