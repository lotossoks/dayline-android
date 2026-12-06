package app.dayline;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Upsert;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Dao
public abstract class JournalDao {
    @Query("""
            SELECT * FROM category
            ORDER BY CASE type WHEN 'sleep' THEN 0 WHEN 'break' THEN 1 WHEN 'move' THEN 2
                WHEN 'work' THEN 3 ELSE 4 END, rowid
            """)
    public abstract List<Category> categories();

    @Query("SELECT * FROM category WHERE type = :type")
    public abstract Category category(String type);

    @Upsert
    public abstract void saveCategory(Category category);

    @Query("SELECT * FROM event WHERE end_ts IS NULL ORDER BY id DESC LIMIT 1")
    public abstract Entry active();

    @Query("SELECT * FROM event ORDER BY start_ts DESC, id DESC LIMIT :limit")
    public abstract List<Entry> recent(int limit);

    @Query("SELECT * FROM event WHERE id = :id")
    public abstract Entry entry(long id);

    @Query("SELECT coalesce(max(id), 0) FROM event")
    public abstract long latestEventId();

    @Query("""
            UPDATE event
            SET comment = :text,
                calendar_pending = CASE WHEN calendar_event_id IS NOT NULL THEN 1 ELSE calendar_pending END
            WHERE id = :id AND comment IS NOT :text
            """)
    public abstract void comment(long id, String text);

    @Insert
    abstract long insertEvent(Entry entry);

    @Query("UPDATE event SET end_ts = :now, calendar_pending = 1 WHERE id = :id")
    abstract void closeEvent(long id, long now);

    @Query("""
            SELECT e.* FROM event e JOIN category c ON c.type = e.type
            WHERE c.role IN ('work', 'study') AND e.phase_one = 0 AND e.end_ts <= :sleepStart
              AND NOT EXISTS (
                  SELECT 1 FROM event s JOIN category sc ON sc.type = s.type
                  WHERE sc.role = 'sleep' AND s.id != :sleepId AND s.start_ts <= :sleepStart
                    AND (s.start_ts > e.start_ts OR (s.start_ts = e.start_ts AND s.id > e.id))
              )
            ORDER BY e.start_ts DESC, e.id DESC LIMIT 1
            """)
    abstract Entry dayClosingEvent(long sleepId, long sleepStart);

    @Query("UPDATE event SET phase_one = 1 WHERE id = :id")
    abstract void markPhaseOne(long id);

    @Insert
    abstract void insertDraft(DayDraft draft);

    /**
     * -1 accepts the current timer unconditionally, 0 expects idle, and a positive ID expects
     * that exact timer. Returns whether the request changed the journal.
     */
    @Transaction
    public boolean switchTo(String type, long expectedId, long now) {
        return switchTimer(type, expectedId, now);
    }

    /** A widget frame may also check that the journal has not made a full idle-to-idle cycle. */
    @Transaction
    public boolean switchTo(String type, long expectedId, long expectedLatestId, long now) {
        if (expectedLatestId != -1 && latestEventId() != expectedLatestId) return false;
        return switchTimer(type, expectedId, now);
    }

    private boolean switchTimer(String type, long expectedId, long now) {
        Entry current = active();
        long activeId = current == null ? 0 : current.id;
        if (expectedId != -1 && activeId != expectedId) return false;
        Category target = category(type);
        if (target == null) return false;

        if (current != null) {
            now = Math.max(now, current.startTs);
            closeEvent(current.id, now);
            if (current.type.equals(type)) return true;
        }

        Entry next = new Entry();
        next.type = type;
        next.startTs = now;
        long id = insertEvent(next);
        if (firstTrackedId() == 0) log(JournalMetric.TRACKING_START, now, id);
        if (current != null) log(JournalMetric.GAPLESS_SWITCH, now, id);

        if (Category.BREAK.equals(target.role)) log(JournalMetric.BREAK_START, now, id);
        if (Category.SLEEP.equals(target.role)) {
            Entry closing = dayClosingEvent(id, now);
            if (closing != null) {
                markPhaseOne(closing.id);
                DayDraft draft = new DayDraft();
                draft.id = closing.id;
                insertDraft(draft);
                log(JournalMetric.PHASE_ONE, now, closing.id);
            }
        }
        return true;
    }

    @Query("SELECT * FROM event WHERE calendar_pending = 1 AND end_ts IS NOT NULL ORDER BY id")
    public abstract List<Entry> pendingCalendar();

    @Query("UPDATE event SET calendar_pending = 0, calendar_event_id = :calendarEventId WHERE id = :id")
    public abstract void calendarDone(long id, long calendarEventId);

    @Query("UPDATE event SET calendar_target = :target, calendar_account = :account WHERE id = :id AND calendar_target IS NULL")
    public abstract void bindCalendar(long id, long target, String account);

    /** Retain pending status when the comment changed during the provider write. */
    @Query("""
            UPDATE event
            SET calendar_event_id = :calendarEventId,
                calendar_pending = CASE WHEN comment IS :exportedComment THEN 0 ELSE 1 END
            WHERE id = :id
            """)
    public abstract void calendarDone(long id, long calendarEventId, String exportedComment);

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
    abstract void restoreMetrics(List<JournalMetric> metrics);

    @Insert
    abstract void restoreDrafts(List<DayDraft> drafts);
}
