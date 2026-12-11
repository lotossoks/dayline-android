package app.dayline;

import app.dayline.core.TimeMath;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** One snapshot of the rolling feed or of a single earlier local day. */
record JournalFeed(List<Entry> entries, LocalDate archiveDay, LocalDate olderDay, LocalDate newerDay,
                   ZoneId zone, long refreshAt) {
    private static final long WINDOW = 24 * TimeMath.HOUR;

    static JournalFeed load(JournalDao dao, long now, ZoneId zone, LocalDate selectedDay, long revealId) {
        long cutoff = now - WINDOW;
        if (revealId != 0) {
            Entry target = dao.entry(revealId);
            if (target != null && target.endTs != null)
                selectedDay = target.endTs < cutoff ? TimeMath.day(target.endTs, zone) : null;
        }

        long from = cutoff;
        long until = now + 1;
        Long newer = null;
        if (selectedDay != null) {
            from = TimeMath.start(selectedDay, zone);
            long nextDay = TimeMath.start(selectedDay.plusDays(1), zone);
            until = Math.min(nextDay, cutoff);
            newer = dao.firstClosedEndFrom(nextDay);
            if (newer != null && newer >= cutoff) newer = null;
        }
        List<Entry> entries = dao.closedForFeed(from, until);
        Long older = dao.lastClosedEndBefore(Math.min(from, cutoff));

        long refreshAt = TimeMath.start(TimeMath.day(now, zone).plusDays(1), zone);
        Long firstInWindow = dao.firstClosedEndFrom(cutoff);
        if (firstInWindow != null && firstInWindow <= now)
            refreshAt = Math.min(refreshAt, firstInWindow + WINDOW + 1);
        Long future = dao.firstClosedEndFrom(now + 1);
        if (future != null) refreshAt = Math.min(refreshAt, future);
        return new JournalFeed(entries, selectedDay, older == null ? null : TimeMath.day(older, zone),
                newer == null ? null : TimeMath.day(newer, zone), zone, refreshAt);
    }

    boolean startsDay(int position) {
        return position == 0 || !completionDay(position).equals(completionDay(position - 1));
    }

    LocalDate completionDay(int position) {
        return TimeMath.day(entries.get(position).endTs, zone);
    }
}
