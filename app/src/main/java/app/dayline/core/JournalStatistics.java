package app.dayline.core;

import app.dayline.core.Model.Session;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class JournalStatistics {
    private JournalStatistics() {}

    /** The two dates are inclusive. The instant at the start of the following day is exclusive. */
    public record Period(LocalDate first, LocalDate last, long from, long until) {
        public static Period containing(LocalDate date, boolean week, ZoneId zone) {
            LocalDate first = week ? TimeMath.monday(date) : date;
            LocalDate last = week ? first.plusDays(6) : first;
            return new Period(first, last, TimeMath.start(first, zone), TimeMath.start(last.plusDays(1), zone));
        }
    }

    public record Item(String type, boolean background, Long subjectId, String subjectName,
                       long start, Long end) {}
    public record Subject(String name, long millis) {}
    public record CategoryTime(long millis, List<Subject> subjects) {}
    public record Report(long tracked, Map<String, CategoryTime> byType) {}

    private static final class CategorySpans {
        final List<Session> sessions = new ArrayList<>();
        final Map<Long, List<Session>> subjects = new HashMap<>();
        final Map<Long, Item> latestNames = new HashMap<>();
    }

    public static Report calculate(List<Item> items, Period period, long now) {
        List<Session> foreground = new ArrayList<>();
        Map<String, CategorySpans> categories = new HashMap<>();
        for (Item item : items) {
            long subjectId = item.subjectId == null ? 0 : item.subjectId;
            Session span = new Session(0, subjectId, item.start, item.end == null ? 0 : item.end);
            if (TimeMath.duration(span, period.from, period.until, now) == 0) continue;

            if (!item.background) foreground.add(span);
            CategorySpans category = categories.computeIfAbsent(item.type, key -> new CategorySpans());
            category.sessions.add(span);
            category.subjects.computeIfAbsent(subjectId, key -> new ArrayList<>()).add(span);
            Item previous = category.latestNames.get(subjectId);
            if (previous == null || item.start > previous.start) category.latestNames.put(subjectId, item);
        }

        Map<String, CategoryTime> byType = new HashMap<>();
        for (var entry : categories.entrySet()) {
            CategorySpans category = entry.getValue();
            List<Subject> subjects = new ArrayList<>();
            if (category.subjects.size() > 1 || !category.subjects.containsKey(0L)) {
                for (var group : category.subjects.entrySet()) {
                    String name = category.latestNames.get(group.getKey()).subjectName;
                    subjects.add(new Subject(name, TimeMath.union(group.getValue(), period.from, period.until, now)));
                }
                subjects.sort(Comparator.comparingLong(Subject::millis).reversed().thenComparing(
                        Subject::name, Comparator.nullsLast(Comparator.naturalOrder())));
            }
            long millis = TimeMath.union(category.sessions, period.from, period.until, now);
            byType.put(entry.getKey(), new CategoryTime(millis, subjects));
        }
        return new Report(TimeMath.union(foreground, period.from, period.until, now), byType);
    }
}
