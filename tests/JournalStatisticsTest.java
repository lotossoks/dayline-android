import app.dayline.core.JournalStatistics;
import app.dayline.core.JournalStatistics.Item;
import app.dayline.core.JournalStatistics.Period;
import app.dayline.core.TimeMath;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public final class JournalStatisticsTest {
    private static final long HOUR = TimeMath.HOUR;
    private static int checks;

    public static void main(String[] args) {
        Period day = Period.containing(LocalDate.of(2026, 10, 25), false, ZoneId.of("Europe/Berlin"));
        long start = day.from();
        eq(day.until() - start, 25 * HOUR, "autumn clock change");
        List<Item> events = List.of(
                new Item("work", false, 4L, "Проект", start + HOUR, start + 3 * HOUR),
                new Item("home", true, null, null, start - HOUR, null),
                new Item("study", false, 4L, "Курс", start + 4 * HOUR, null),
                new Item("work", false, 4L, "Прежнее название", start - HOUR, start + 2 * HOUR),
                new Item("work", false, null, null, start + 2 * HOUR, start + 5 * HOUR),
                new Item("zero", false, null, null, start, start),
                new Item("future", false, null, null, start + 9 * HOUR, null));
        var report = JournalStatistics.calculate(events, day, start + 6 * HOUR);
        eq(report.tracked(), 6 * HOUR, "overlapping foreground counted once");
        var work = report.byType().get("work");
        eq(work.millis(), 5 * HOUR, "overlap in one category counted once");
        eq(work.subjects().size(), 2, "renamed subject stays together, uncategorised time kept");
        var project = work.subjects().stream().filter(s -> "Проект".equals(s.name())).findFirst().orElseThrow();
        eq(project.millis(), 3 * HOUR, "latest subject name and union of overlapping sessions");
        eq(report.byType().get("study").millis(), 2 * HOUR, "parallel foreground and active timer");
        eq(report.byType().get("home").millis(), 6 * HOUR, "active background clipped at now");
        eq(report.byType().get("home").subjects().size(), 0, "hide redundant unnamed breakdown");
        eq(report.byType().size(), 3, "zero and future events excluded");

        var backgroundOnly = JournalStatistics.calculate(List.of(
                new Item("home", true, null, null, day.until() - HOUR, day.until() + HOUR)),
                day, day.until() + 2 * HOUR);
        eq(backgroundOnly.tracked(), 0, "background alone adds no foreground time");
        eq(backgroundOnly.byType().get("home").millis(), HOUR, "past period cuts off at midnight");

        Period week = Period.containing(LocalDate.of(2026, 3, 29), true, ZoneId.of("Europe/Berlin"));
        eq(week.first().toEpochDay(), LocalDate.of(2026, 3, 23).toEpochDay(), "week containing a Sunday starts on Monday");
        eq(week.last().toEpochDay(), LocalDate.of(2026, 3, 29).toEpochDay(), "week includes Sunday");
        eq(week.until() - week.from(), 167 * HOUR, "spring clock change");
        var crossWeek = JournalStatistics.calculate(List.of(
                new Item("sleep", false, null, null, week.from() - HOUR, week.until() + HOUR)),
                week, week.until() + HOUR);
        eq(crossWeek.tracked(), 167 * HOUR, "clip both ends to a local week");
        System.out.println("PASS: " + checks + " day/week journal statistics checks");
    }

    private static void eq(long actual, long expected, String message) {
        checks++;
        if (actual != expected) throw new AssertionError(message + ": " + actual + " != " + expected);
    }
}
