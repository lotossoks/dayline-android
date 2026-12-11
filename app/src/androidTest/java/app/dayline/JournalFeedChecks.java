package app.dayline;

import android.content.Context;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class JournalFeedChecks {
    private int checks;

    static int run(Context context) {
        String database = "daily-feed-test.db";
        context.deleteDatabase(database);
        Journal journal = Journal.open(context, database);
        try {
            JournalFeedChecks test = new JournalFeedChecks();
            test.checkFeed(journal.dao());
            return test.checks;
        } finally {
            journal.close();
            context.deleteDatabase(database);
        }
    }

    void checkFeed(JournalDao dao) {
        ZoneId zone = ZoneId.of("Europe/Berlin");
        long now = time("2025-03-30T16:00:00Z");
        long cutoff = time("2025-03-29T16:00:00Z");
        long midnight = time("2025-03-29T23:00:00Z");
        LocalDate march29 = LocalDate.of(2025, 3, 29);
        LocalDate march25 = LocalDate.of(2025, 3, 25);
        long far = insert(dao, "office", time("2025-03-24T23:00:00Z"), time("2025-03-24T23:00:00Z"));
        long older = insert(dao, "work", cutoff - 1000, cutoff - 1);
        long boundary = insert(dao, "break", cutoff, cutoff);
        long overnight = insert(dao, "sleep", cutoff - 2000, midnight);
        List<Long> ties = new ArrayList<>();
        for (int i = 0; i < 40; i++) ties.add(insert(dao, "office", midnight + i, now - 1));
        long newest = insert(dao, "work", cutoff - 3000, now);
        insert(dao, "work", cutoff - 10, null);
        insert(dao, "office", now, now + 60_000);

        JournalFeed recent = JournalFeed.load(dao, now, zone, null, 0);
        require(recent.entries().size() == 43 && recent.entries().get(0).id == newest
                && recent.entries().get(42).id == boundary, "all and only closures within 24 elapsed hours");
        for (int i = 0; i < ties.size(); i++)
            require(recent.entries().get(40 - i).id == ties.get(i), "stable order for simultaneous closures");
        require(recent.entries().get(41).id == overnight && !recent.startsDay(41) && recent.startsDay(42)
                && recent.startsDay(0), "overnight events grouped by local completion date");
        require(march29.equals(recent.olderDay()) && recent.refreshAt() == now + 1,
                "first archive day and next visible change at the inclusive boundary");

        JournalFeed partial = JournalFeed.load(dao, now, zone, recent.olderDay(), 0);
        require(partial.entries().size() == 1 && partial.entries().get(0).id == older
                && partial.newerDay() == null && march25.equals(partial.olderDay()), "first archive day ends at the cutoff");
        JournalFeed previous = JournalFeed.load(dao, now, zone, partial.olderDay(), 0);
        require(previous.entries().size() == 1 && previous.entries().get(0).id == far
                && previous.olderDay() == null && march29.equals(previous.newerDay()), "empty days skipped in both directions");
        Set<Long> seen = new HashSet<>();
        for (JournalFeed page : new JournalFeed[]{recent, partial, previous})
            for (Entry entry : page.entries()) require(seen.add(entry.id), "no repeated entry across pages");
        require(seen.size() == 45, "every eligible interval reached");

        JournalFeed reveal = JournalFeed.load(dao, now, zone, null, far);
        require(march25.equals(reveal.archiveDay()) && reveal.entries().get(0).id == far, "direct reveal on saved historical day");
        require(JournalFeed.load(dao, now, zone, march25, newest).archiveDay() == null, "direct reveal back in recent window");
        JournalFeed advanced = JournalFeed.load(dao, now + 1, zone, null, 0);
        require(advanced.entries().size() == 42 && advanced.entries().get(41).id == overnight,
                "expired item leaves recent feed");
        JournalFeed advancedArchive = JournalFeed.load(dao, now + 1, zone, march29, 0);
        require(advancedArchive.entries().size() == 2 && advancedArchive.entries().get(0).id == boundary,
                "expired item appears once in its archive day");
        require(advanced.refreshAt() == now + 60_000, "a future timestamp becomes eligible after the clock catches up");
    }

    private static long time(String instant) { return Instant.parse(instant).toEpochMilli(); }

    private static long insert(JournalDao dao, String type, long start, Long end) {
        Entry entry = new Entry();
        entry.type = type;
        entry.startTs = start;
        entry.endTs = end;
        return dao.insertEvent(entry);
    }

    private void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
}
