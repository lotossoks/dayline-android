package app.dayline;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Upsert;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Dao
public abstract class JournalDao extends BreakSeriesDao {
    @Query("""
            SELECT * FROM category WHERE archived=0 AND background=0
            ORDER BY CASE type WHEN 'sleep' THEN 0 WHEN 'break' THEN 1 WHEN 'move' THEN 2
                WHEN 'work' THEN 3 ELSE 4 END, rowid
            """)
    public abstract List<Category> categories();

    @Query("SELECT * FROM category ORDER BY rowid")
    public abstract List<Category> allCategories();

    @Query("SELECT * FROM category WHERE background=1 AND archived=0 ORDER BY rowid")
    public abstract List<Category> backgroundCategories();

    @Query("SELECT * FROM category WHERE type = :type")
    public abstract Category category(String type);

    @Query("SELECT * FROM subcategory WHERE type=:type AND archived=0 ORDER BY id")
    public abstract List<Subcategory> subcategories(String type);

    @Query("SELECT DISTINCT type FROM subcategory WHERE archived=0")
    public abstract List<String> typesWithSubcategories();

    @Query("SELECT * FROM subcategory ORDER BY id")
    public abstract List<Subcategory> allSubcategories();

    @Query("SELECT * FROM subcategory WHERE id=:id")
    public abstract Subcategory subcategory(long id);

    @Insert abstract long insertSubcategory(Subcategory item);
    @Query("UPDATE subcategory SET name=:name WHERE id=:id")
    abstract void renameSubcategory(long id, String name);
    @Query("UPDATE subcategory SET archived=1 WHERE id=:id")
    public abstract void archiveSubcategory(long id);

    @Transaction
    public long saveSubcategory(String type, long id, String input) {
        String name = input.trim();
        if (name.isEmpty()) throw new IllegalArgumentException("Введите название");
        Category parent = category(type);
        if (parent == null || parent.archived || parent.background)
            throw new IllegalArgumentException("Категория недоступна");
        Subcategory item = id == 0 ? new Subcategory() : subcategory(id);
        if (item == null || item.archived || (id != 0 && !item.type.equals(type))) throw new IllegalArgumentException("Подкатегория недоступна");
        for (Subcategory other : subcategories(type)) {
            if (other.id != id && other.name.equalsIgnoreCase(name)) throw new IllegalArgumentException("Такое название уже есть");
        }
        if (id > 0) {
            renameSubcategory(id, name);
            return id;
        }
        item.type = type;
        item.name = name;
        return insertSubcategory(item);
    }

    @Upsert
    abstract void upsertCategory(Category category);

    public boolean saveCategory(Category changes) {
        return saveCategory(changes, Clock.systemDefaultZone());
    }

    @Transaction
    boolean saveCategory(Category changes, Clock clock) {
        Category existing = category(changes.type);
        if (changes.archived || (existing != null && (existing.archived || existing.background != changes.background)))
            throw new IllegalArgumentException("Категория недоступна");
        upsertCategory(changes);
        if (existing != null && existing.remindBreak != changes.remindBreak) syncBreakSeries();
        if (existing == null || existing.color == changes.color) return false;
        LocalDate today = LocalDate.now(clock);
        long from = today.minusDays(6).atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
        long until = today.plusDays(1).atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
        return queueCalendarColors(changes.type, changes.color, from, until) > 0;
    }

    // A bound first export can be in flight while the category changes. Its color intent
    // becomes deliverable only after the provider ID has been acknowledged.
    @Query("""
            UPDATE event SET calendar_color_pending=:color
            WHERE type=:type AND calendar_target IS NOT NULL AND calendar_account IS NOT NULL
                AND (calendar_event_id IS NOT NULL OR calendar_pending=1)
                AND start_ts < :until AND (end_ts > :from OR (end_ts = start_ts AND start_ts = :from))
            """)
    abstract int queueCalendarColors(String type, int color, long from, long until);

    @Query("SELECT * FROM event WHERE calendar_color_pending IS NOT NULL AND calendar_event_id IS NOT NULL ORDER BY id")
    abstract List<Entry> pendingCalendarColors();

    @Query("UPDATE event SET calendar_color_pending=NULL WHERE id=:id AND type=:type AND calendar_color_pending=:color")
    abstract void finishCalendarColor(long id, String type, int color);

    @Query("UPDATE category SET archived=1 WHERE type=:type AND archived=0")
    abstract int markCategoryArchived(String type);

    @Query("UPDATE subcategory SET archived=1 WHERE type=:type")
    abstract void archiveChildren(String type);

    @Query("UPDATE event SET end_ts=MAX(start_ts,:now), calendar_pending=1 WHERE type=:type AND end_ts IS NULL")
    abstract void closeCategoryIntervals(String type, long now);

    @Transaction
    public boolean archiveCategory(String type, long now) {
        if (markCategoryArchived(type) == 0) return false;
        archiveChildren(type);
        closeCategoryIntervals(type, now);
        syncBreakSeries();
        return true;
    }

    @Query("SELECT e.* FROM event e JOIN category c ON c.type=e.type WHERE e.end_ts IS NULL AND c.background=0 ORDER BY e.id DESC LIMIT 1")
    public abstract Entry active();

    @Query("SELECT e.* FROM event e JOIN category c ON c.type=e.type WHERE e.end_ts IS NULL AND c.background=0 ORDER BY e.id DESC")
    public abstract List<Entry> activeForegrounds();

    @Query("SELECT * FROM event WHERE type=:type AND subcategory_id IS :subject AND end_ts IS NULL ORDER BY id DESC LIMIT 1")
    public abstract Entry activeSubject(String type, Long subject);

    @Query("SELECT e.* FROM event e JOIN category c ON c.type=e.type WHERE e.end_ts IS NULL AND c.background=1 ORDER BY e.id")
    public abstract List<Entry> activeBackgrounds();

    @Query("""
            SELECT * FROM event WHERE :from < :until AND start_ts < :until AND (end_ts IS NULL OR end_ts > :from)
            ORDER BY start_ts DESC, id DESC
            """)
    public abstract List<Entry> periodEntries(long from, long until);

    @Query("SELECT * FROM event WHERE end_ts IS NOT NULL ORDER BY start_ts DESC, id DESC LIMIT :limit OFFSET :offset")
    public abstract List<Entry> recentClosed(int limit, int offset);

    public List<Entry> recentClosed(int limit) { return recentClosed(limit, 0); }

    @Query("SELECT * FROM event WHERE end_ts >= :from AND end_ts < :until ORDER BY end_ts DESC, id DESC")
    abstract List<Entry> closedForFeed(long from, long until);

    @Query("SELECT MAX(end_ts) FROM event WHERE end_ts < :before")
    abstract Long lastClosedEndBefore(long before);

    @Query("SELECT MIN(end_ts) FROM event WHERE end_ts >= :from")
    abstract Long firstClosedEndFrom(long from);

    @Query("SELECT * FROM event ORDER BY start_ts DESC, id DESC LIMIT :limit")
    public abstract List<Entry> recent(int limit);

    @Query("SELECT * FROM event WHERE id = :id")
    public abstract Entry entry(long id);

    @Query("SELECT COALESCE((SELECT seq FROM sqlite_sequence WHERE name='event'), 0)")
    public abstract long latestEventId();

    @Query("SELECT revision FROM foreground_revision WHERE singleton=1")
    public abstract long foregroundRevision();

    @Query("UPDATE foreground_revision SET revision=revision+1 WHERE singleton=1")
    abstract void advanceForegroundRevision();

    @Query("""
            UPDATE event
            SET comment = :text,
                calendar_pending = CASE WHEN calendar_event_id IS NOT NULL THEN 1 ELSE calendar_pending END
            WHERE id = :id AND comment IS NOT :text
            """)
    public abstract void comment(long id, String text);

    @Insert
    abstract long insertEvent(Entry entry);

    private long insertForeground(Entry entry) {
        long id = insertEvent(entry);
        advanceForegroundRevision();
        return id;
    }

    @Query("""
            UPDATE event SET calendar_color_pending=CASE WHEN type=:type THEN calendar_color_pending
                    WHEN calendar_target IS NOT NULL OR calendar_event_id IS NOT NULL
                    THEN (SELECT color FROM category WHERE type=:type) ELSE NULL END,
                timer_closed=CASE WHEN type=:type AND subcategory_id IS :subject AND start_ts=:start AND end_ts=:end
                    THEN timer_closed ELSE 0 END,
                type=:type, subcategory_id=:subject, subcategory_name=:name, start_ts=:start, end_ts=:end, comment=:comment,
                calendar_pending=CASE WHEN calendar_target IS NOT NULL OR calendar_event_id IS NOT NULL
                    THEN 1 ELSE calendar_pending END
            WHERE id=:id AND end_ts IS NOT NULL
            """)
    abstract void editClosed(long id, String type, Long subject, String name, long start, long end, String comment);

    @Transaction
    public long saveClosed(long id, String type, long start, long end, String comment) {
        return saveClosed(id, type, null, start, end, comment);
    }

    @Transaction
    public long saveClosed(long id, String type, Long subcategoryId, long start, long end, String comment) {
        Category target = category(type);
        if (start <= 0 || end < start || end > System.currentTimeMillis() || target == null)
            throw new IllegalArgumentException("Проверьте категорию и время записи");
        Entry row = id == 0 ? new Entry() : entry(id);
        if (row == null || (id != 0 && row.endTs == null)) throw new IllegalArgumentException("Запись уже изменилась");
        String name = checkedSubject(row, target, subcategoryId);
        if (id != 0) {
            editClosed(id, type, subcategoryId, name, start, end, comment);
            return id;
        }
        row.type = type;
        row.subcategoryId = subcategoryId;
        row.subcategoryName = name;
        row.startTs = start;
        row.endTs = end;
        row.comment = comment;
        row.calendarPending = 1;
        return target.background ? insertEvent(row) : insertForeground(row);
    }

    private String checkedSubject(Entry row, Category target, Long subcategoryId) {
        String type = target.type;
        if (target.archived && (row.id == 0 || !row.type.equals(type)))
            throw new IllegalArgumentException("Категория недоступна");
        if (target.background && subcategoryId != null)
            throw new IllegalArgumentException("Для фона подкатегории недоступны");
        if (subcategoryId == null && !(row.id != 0 && type.equals(row.type) && row.subcategoryId == null)
                && !subcategories(type).isEmpty()) throw new IllegalArgumentException("Выберите подкатегорию");
        String name = null;
        if (subcategoryId != null) {
            if (type.equals(row.type) && subcategoryId.equals(row.subcategoryId)) name = row.subcategoryName;
            else {
                Subcategory selected = subcategory(subcategoryId);
                if (selected == null || selected.archived || !selected.type.equals(type))
                    throw new IllegalArgumentException("Выберите подкатегорию");
                name = selected.name;
            }
        }
        return name;
    }

    @Query("""
            UPDATE event SET type=:type, subcategory_id=:subject, subcategory_name=:name,
                start_ts=:start, comment=:note WHERE id=:id AND end_ts IS NULL
            """)
    abstract void updateRunning(long id, String type, Long subject, String name, long start, String note);

    @Query("UPDATE metric SET ts=:start WHERE event_id=:id AND kind='tracking_start'")
    abstract void correctTrackingStart(long id, long start);

    @Query("DELETE FROM metric WHERE event_id=:id AND kind='break_start'")
    abstract void removeBreakStart(long id);

    @Transaction
    long saveRunning(long id, String type, Long subject, long start, String note, Long stopAt, CalendarSelection selected) {
        Entry row = entry(id);
        if (row == null || row.endTs != null) throw new IllegalArgumentException("Таймер уже остановлен");
        long now = System.currentTimeMillis();
        if (start <= 0 || start > now || (stopAt != null && (stopAt < start || stopAt > now)))
            throw new IllegalArgumentException("Начало не может быть в будущем");
        Category target = category(type);
        if (target == null || target.archived) throw new IllegalArgumentException("Категория недоступна");
        String name = checkedSubject(row, target, subject);
        Entry other = activeSubject(type, subject);
        if (stopAt == null && other != null && other.id != id)
            throw new IllegalArgumentException(target.background ? "Эта отметка уже включена" : "Это занятие уже идёт");
        boolean categoryChanged = !row.type.equals(type);
        boolean subjectChanged = !java.util.Objects.equals(row.subcategoryId, subject);
        if (categoryChanged || subjectChanged) advanceForegroundRevision();
        if (categoryChanged || row.startTs != start) {
            correctTrackingStart(id, start);
            removeBreakStart(id);
            if (!target.background && Category.BREAK.equals(target.role)) log(JournalMetric.BREAK_START, start, id);
        }
        updateRunning(id, type, subject, name, start, note);
        if (categoryChanged || row.startTs != start) correctBreakSeries(id);
        if (stopAt == null) return id;
        long saved = stopTimer(entry(id), stopAt, selected);
        syncBreakSeries();
        return saved;
    }

    @Query("DELETE FROM event WHERE id=:id AND end_ts IS NULL AND calendar_target IS NULL AND calendar_event_id IS NULL")
    abstract int removeRunning(long id);

    @Transaction
    boolean deleteRunning(long id) {
        if (removeRunning(id) != 1) return false;
        removeEventMetrics(id);
        advanceForegroundRevision();
        correctBreakSeries(id);
        return true;
    }

    @Query("INSERT INTO calendar_removal (id,target,account,remote,start,end) SELECT id,calendar_target,calendar_account,calendar_event_id,exported_start,exported_end FROM event WHERE id=:id AND calendar_target IS NOT NULL AND calendar_account IS NOT NULL")
    abstract void queueRemoval(long id);
    @Query("SELECT * FROM calendar_removal ORDER BY id")
    abstract List<CalendarRemoval> removals();
    @Query("DELETE FROM calendar_removal WHERE id=:id")
    abstract void finishRemoval(long id);
    @Query("UPDATE day_draft SET detached_end=:end WHERE id=:id")
    abstract void detachDraft(long id, long end);
    @Query("DELETE FROM metric WHERE event_id=:id")
    abstract void removeEventMetrics(long id);
    @Query("DELETE FROM event WHERE id=:id AND end_ts IS NOT NULL")
    abstract int removeClosed(long id);

    @Transaction
    public boolean deleteClosed(long id) {
        Entry row = entry(id);
        if (row == null || row.endTs == null) return false;
        queueRemoval(id);
        detachDraft(id, row.endTs);
        removeEventMetrics(id);
        return removeClosed(id) == 1;
    }

    @Query("""
            SELECT * FROM event WHERE type=:type AND subcategory_id IS :subject AND timer_closed=1
                AND end_ts > :start - 60000 AND end_ts <= :start
            ORDER BY end_ts DESC, id DESC LIMIT 1
            """)
    abstract Entry previousTimer(String type, Long subject, long start);

    @Query("UPDATE event SET end_ts=:end, comment=:note, calendar_pending=1, timer_closed=1 WHERE id=:id")
    abstract void finishTimer(long id, long end, String note);

    record CalendarSelection(long id, String account) {
        boolean matches(Entry entry) {
            return entry.calendarTarget != null && id == entry.calendarTarget && account.equals(entry.calendarAccount);
        }
    }

    // Called inside the stop transaction. Keep live IDs distinct so a stale notification
    // can never stop a new run. Only the earlier event may have reached the provider.
    private long stopTimer(Entry current, long now, CalendarSelection selected) {
        long end = Math.max(current.startTs, now);
        Entry previous = previousTimer(current.type, current.subcategoryId, current.startTs);
        if (previous == null || current.calendarTarget != null || current.calendarEventId != null
                || ((previous.calendarTarget != null || previous.calendarEventId != null)
                    && (selected == null || !selected.matches(previous)))) {
            finishTimer(current.id, end, current.comment);
            return current.id;
        }
        String note = previous.comment;
        if (note == null || note.trim().isEmpty()) note = current.comment;
        else if (current.comment != null && !current.comment.trim().isEmpty() && !note.equals(current.comment))
            note += "\n" + current.comment;
        finishTimer(previous.id, end, note);
        finishTimer(current.id, end, current.comment);
        deleteClosed(current.id);
        return previous.id;
    }

    @Query("SELECT * FROM event WHERE type=:type AND end_ts IS NULL ORDER BY id DESC LIMIT 1")
    abstract Entry activeOfType(String type);

    public boolean toggleBackground(String type, long expectedId, long now) {
        return toggleBackground(type, expectedId, now, null);
    }

    @Transaction
    boolean toggleBackground(String type, long expectedId, long now, CalendarSelection selected) {
        Category target = category(type);
        if (target == null || target.archived || !target.background) return false;
        Entry current = activeOfType(type);
        if (expectedId != (current == null ? 0 : current.id)) return false;
        if (current != null) {
            stopTimer(current, now, selected);
        } else {
            Entry next = new Entry();
            next.type = type;
            next.startTs = now;
            insertEvent(next);
        }
        return true;
    }

    /** Zero starts a plain category timer. A positive ID stops that exact open entry in the category. */
    public boolean switchTo(String type, long expectedId, long now) {
        return switchTo(type, expectedId, -1, now);
    }

    /** The revision also rejects stale idle commands after a complete start/stop cycle. */
    public boolean switchTo(String type, long expectedId, long expectedRevision, long now) {
        return switchTimer(type, null, false, expectedId, expectedRevision, now, null);
    }

    public boolean switchSubject(String type, Long subcategoryId, long expectedId, long expectedRevision, long now) {
        return switchTimer(type, subcategoryId, true, expectedId, expectedRevision, now, null);
    }

    @Transaction
    boolean switchTimer(String type, Long subcategoryId, boolean pickSubject, long expectedId,
                        long expectedRevision, long now, CalendarSelection selected) {
        if (expectedRevision != -1 && foregroundRevision() != expectedRevision) return false;
        Category target = category(type);
        if (target == null || target.archived || target.background || expectedId < 0) return false;

        if (expectedId > 0) {
            Entry current = entry(expectedId);
            if (current == null || current.endTs != null || !current.type.equals(type)) return false;
            if (pickSubject && !java.util.Objects.equals(current.subcategoryId, subcategoryId)) return false;
            stopTimer(current, now, selected);
            syncBreakSeries();
            return true;
        }

        if (activeSubject(type, subcategoryId) != null) return false;
        Subcategory subject = subcategoryId == null ? null : subcategory(subcategoryId);
        if (subcategoryId == null && !subcategories(type).isEmpty()) return false;
        if (subcategoryId != null && (subject == null || subject.archived || !subject.type.equals(type))) return false;

        Entry next = new Entry();
        next.type = type;
        next.startTs = now;
        next.subcategoryId = subcategoryId;
        next.subcategoryName = subject == null ? null : subject.name;
        long id = insertForeground(next);
        if (firstTrackedId() == 0) log(JournalMetric.TRACKING_START, now, id);
        if (Category.BREAK.equals(target.role)) log(JournalMetric.BREAK_START, now, id);
        syncBreakSeries();
        return true;
    }

    @Query("SELECT * FROM event WHERE calendar_pending = 1 AND end_ts IS NOT NULL ORDER BY id")
    public abstract List<Entry> pendingCalendar();

    @Query("""
            SELECT EXISTS(SELECT 1 FROM event WHERE end_ts IS NOT NULL AND
                (calendar_pending=1 OR (calendar_color_pending IS NOT NULL AND calendar_event_id IS NOT NULL)))
                OR EXISTS(SELECT 1 FROM calendar_removal)
            """)
    abstract boolean hasCalendarWork();

    @Query("""
            SELECT * FROM event WHERE calendar_target=:target AND calendar_account=:account
                AND calendar_event_id IS NOT NULL AND end_ts>=:from ORDER BY end_ts DESC,id DESC
            """)
    abstract List<Entry> publishedCalendar(long target, String account, long from);

    @Query("UPDATE event SET calendar_pending = 0, calendar_event_id = :calendarEventId WHERE id = :id")
    public abstract void calendarDone(long id, long calendarEventId);

    @Query("UPDATE event SET calendar_target = :target, calendar_account = :account WHERE id = :id AND calendar_target IS NULL")
    public abstract int bindCalendar(long id, long target, String account);

    /** Retain pending status when the comment changed during the provider write. */
    @Query("""
            UPDATE event
            SET calendar_event_id = :calendarEventId,
                calendar_pending = CASE WHEN comment IS :exportedComment THEN 0 ELSE 1 END
            WHERE id = :id
            """)
    public abstract void calendarDone(long id, long calendarEventId, String exportedComment);

    // Saving the provider ID and deferred color together lets a retry update only the color.
    // A concurrent edit of the category or its color owns any newer queued intent.
    @Query("""
            UPDATE event SET calendar_event_id=:remote, exported_start=:start, exported_end=:end,
                calendar_pending=CASE WHEN type=:type AND subcategory_name IS :name AND start_ts=:start
                    AND end_ts=:end AND comment IS :comment THEN 0 ELSE 1 END,
                calendar_color_pending=CASE WHEN type=:type AND (calendar_color_pending IS NULL
                    OR calendar_color_pending=:requestedColor)
                    THEN :deferredColor ELSE calendar_color_pending END
            WHERE id=:id
            """)
    abstract int recordExport(long id, long remote, long start, long end, String type, String name, String comment,
                              Integer requestedColor, Integer deferredColor);
    @Query("UPDATE calendar_removal SET remote=:remote, start=:start, end=:end WHERE id=:id")
    abstract void recordRemovedExport(long id, long remote, long start, long end);
    public void acknowledgeExport(Entry exported, long remote) {
        acknowledgeExport(exported, remote, null, false);
    }

    @Transaction
    void acknowledgeExport(Entry exported, long remote, Integer requestedColor, boolean awaitPalette) {
        if (recordExport(exported.id, remote, exported.startTs, exported.endTs, exported.type,
                exported.subcategoryName, exported.comment, requestedColor, awaitPalette ? requestedColor : null) == 0)
            recordRemovedExport(exported.id, remote, exported.startTs, exported.endTs);
    }

    @Insert
    abstract void insertMetric(JournalMetric metric);

    public void log(String kind, long ts, long eventId) {
        JournalMetric metric = new JournalMetric();
        metric.kind = kind;
        metric.ts = ts;
        metric.eventId = eventId;
        insertMetric(metric);
    }

    @Query("SELECT * FROM metric WHERE kind = :kind AND ts >= :from AND ts < :until ORDER BY ts, id")
    public abstract List<JournalMetric> metrics(String kind, long from, long until);

    @Query("SELECT count(*) FROM metric WHERE kind = :kind AND ts >= :from AND ts < :until")
    public abstract int metricCount(String kind, long from, long until);

    @Query("SELECT COALESCE((SELECT event_id FROM metric WHERE kind='tracking_start' ORDER BY id LIMIT 1), 0)")
    public abstract long firstTrackedId();

    @Query("SELECT ts FROM metric WHERE kind = 'break_start' ORDER BY id DESC LIMIT 1")
    public abstract Long lastBreakStart();

    @Transaction
    public long runningSinceBreak(long now) {
        Long lastBreak = lastBreakStart();
        if (lastBreak != null) return Math.max(0, now - lastBreak);
        Entry first = entry(firstTrackedId());
        return first == null ? 0 : Math.max(0, now - first.startTs);
    }

    public double phaseOneDayFraction(LocalDate from, LocalDate until, ZoneId zone) {
        long days = ChronoUnit.DAYS.between(from, until);
        if (days <= 0) return 0;
        long start = from.atStartOfDay(zone).toInstant().toEpochMilli();
        long end = until.atStartOfDay(zone).toInstant().toEpochMilli();
        Set<LocalDate> marked = new HashSet<>();
        for (JournalMetric metric : metrics(JournalMetric.PHASE_ONE, start, end)) {
            marked.add(Instant.ofEpochMilli(metric.ts).atZone(zone).toLocalDate());
        }
        return (double) marked.size() / days;
    }

    @Query("SELECT * FROM day_draft WHERE detached_end IS NOT NULL ORDER BY detached_end DESC,id DESC")
    public abstract List<DayDraft> detachedDrafts();

    @Query("SELECT * FROM day_draft WHERE state = 0 ORDER BY id DESC LIMIT 1")
    public abstract DayDraft pendingDraft();

    @Query("SELECT * FROM day_draft WHERE state = 0 ORDER BY id DESC")
    public abstract List<DayDraft> openDrafts();

    @Query("SELECT * FROM day_draft WHERE id = :id")
    public abstract DayDraft draft(long id);

    @Query("UPDATE day_draft SET text = :text WHERE id = :id AND state = 0")
    public abstract void saveDraft(long id, String text);

    @Query("UPDATE day_draft SET state = 1 WHERE id = :id AND state = 0")
    public abstract void finishDraft(long id);

    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    public abstract long insertTopic(TopicRow row);

    @Query("SELECT * FROM topic ORDER BY id")
    public abstract List<TopicRow> topics();

    @Query("DELETE FROM topic WHERE id = :id")
    public abstract void removeTopic(long id);

    @Query("SELECT * FROM metric ORDER BY id")
    abstract List<JournalMetric> backupMetrics();

    @Query("SELECT * FROM day_draft ORDER BY id")
    abstract List<DayDraft> backupDrafts();

    @Insert
    abstract void restoreCategories(List<Category> categories);

    @Insert
    abstract void restoreEvents(List<Entry> events);

    @Insert
    abstract void restoreSubcategories(List<Subcategory> rows);

    @Insert
    abstract void restoreMetrics(List<JournalMetric> metrics);

    @Insert
    abstract void restoreDrafts(List<DayDraft> drafts);
}
