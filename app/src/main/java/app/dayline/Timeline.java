package app.dayline;

import app.dayline.core.TimeMath;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** A page spans exactly 24 elapsed hours, even across a local clock change. */
record Timeline(long until, ZoneId zone, List<Block> blocks) {
    static final long DAY = 24 * TimeMath.HOUR;
    static final long STEP = TimeMath.HOUR / 2;
    private static final long MIN_CARD = 25 * 60_000L;

    long from() { return until - DAY; }

    record Block(Entry entry, Category category, long top, long bottom, int column, int columns) {}

    static Timeline load(JournalDao dao, long until, ZoneId zone) {
        var categories = new HashMap<String, Category>();
        for (Category category : dao.allCategories()) categories.put(category.type, category);
        List<Block> cards = new ArrayList<>();
        for (Entry entry : dao.periodEntries(until - DAY, until)) {
            // Reserve enough room for the label and tap target. The color stripe keeps the real duration.
            long top = Math.max(until - DAY, Math.min(entry.startTs, until - MIN_CARD));
            long end = entry.endTs == null ? until : Math.min(entry.endTs, until);
            cards.add(new Block(entry, categories.get(entry.type), top, Math.max(top + MIN_CARD, end), 0, 0));
        }
        cards.sort(Comparator.comparingLong(Block::top)
                .thenComparingLong(b -> b.entry.startTs).thenComparingLong(b -> b.entry.id));

        // Reuse a column as soon as it is free. Only connected groups of overlaps share a width.
        int first = 0;
        while (first < cards.size()) {
            int after = first;
            long bottom = cards.get(first).bottom;
            List<Long> ends = new ArrayList<>();
            while (after < cards.size() && cards.get(after).top < bottom) {
                Block card = cards.get(after);
                int column = 0;
                while (column < ends.size() && ends.get(column) > card.top) column++;
                if (column == ends.size()) ends.add(card.bottom);
                else ends.set(column, card.bottom);
                bottom = Math.max(bottom, card.bottom);
                cards.set(after++, new Block(card.entry, card.category, card.top, card.bottom, column, 0));
            }
            for (; first < after; first++) {
                Block card = cards.get(first);
                cards.set(first, new Block(card.entry, card.category, card.top, card.bottom, card.column, ends.size()));
            }
        }
        return new Timeline(until, zone, cards);
    }

    List<Long> ticks() {
        var start = Instant.ofEpochMilli(from()).atZone(zone);
        long hour = start.withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli();
        List<Long> result = new ArrayList<>();
        result.add(from());
        for (long time = hour; time <= until - STEP / 2; time += STEP) {
            if (time >= from() + STEP / 2) result.add(time);
        }
        result.add(until);
        return result;
    }

    /** At the lower edge offer the most recent complete half hour, never a future end. */
    long suggestedStart(long tick, long now) {
        long end = Math.min(now, tick == until ? until : tick + STEP);
        return Math.floorDiv(end, 60_000L) * 60_000L - STEP;
    }
}
