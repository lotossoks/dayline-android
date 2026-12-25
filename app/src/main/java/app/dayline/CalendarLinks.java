package app.dayline;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.provider.CalendarContract.Events;
import java.io.IOException;
import java.util.*;

/** A stale provider ID must never turn a retry into an edit of another event. */
final class CalendarLinks {
    static final class Conflict extends IOException {}
    record Details(long start, long end, String title, String note, boolean dirty, boolean noSyncId) {
        boolean waiting() { return dirty || noSyncId; }
        boolean matches(Entry entry, String expectedTitle) {
            return start == entry.startTs && end == entry.endTs && Objects.equals(title, expectedTitle)
                    && Objects.equals(note == null ? "" : note, entry.comment == null ? "" : entry.comment);
        }
    }

    private record Row(long id, long calendar, String marker, String owner, Details details) {}
    private static final String[] IDENTITY = {Events._ID, Events.CALENDAR_ID, Events.CUSTOM_APP_URI, Events.CUSTOM_APP_PACKAGE};
    private static final String[] REVIEW = {Events._ID, Events.CALENDAR_ID, Events.CUSTOM_APP_URI, Events.CUSTOM_APP_PACKAGE,
            Events.DTSTART, Events.DTEND, Events.TITLE, Events.DESCRIPTION, Events.DIRTY, Events._SYNC_ID};

    Details details(long id) { return byId.get(id).details; }
    private final Map<Long, Row> byId = new HashMap<>();
    private final Map<String, Row> byMarker = new HashMap<>();
    private final Set<String> ambiguous = new HashSet<>();

    static String marker(String source, long id) {
        return "dayline://event/" + source + "/" + id;
    }

    static Long find(ContentResolver resolver, long calendar, String marker, Long savedId) throws IOException {
        CalendarLinks links = new CalendarLinks();
        links.read(resolver, Collections.singletonList(marker),
                savedId == null ? Collections.emptyList() : Collections.singletonList(savedId.toString()), false);
        return links.find(calendar, marker, savedId);
    }

    // A history check reads bounded batches, including rows moved to another calendar.
    static CalendarLinks batch(ContentResolver resolver, String source, List<Entry> entries) throws IOException {
        List<String> markers = new ArrayList<>(), ids = new ArrayList<>();
        for (Entry entry : entries) {
            markers.add(marker(source, entry.id));
            ids.add(entry.calendarEventId.toString());
        }
        CalendarLinks links = new CalendarLinks();
        try {
            links.read(resolver, markers, ids, true);
        } catch (RuntimeException unavailable) {
            // Some providers restrict sync columns. Keep ownership checks operational.
            links = new CalendarLinks();
            links.read(resolver, markers, ids, false);
        }
        return links;
    }

    private void read(ContentResolver resolver, List<String> markers, List<String> ids, boolean review) throws IOException {
        String where = Events.CUSTOM_APP_URI + " IN (" + placeholders(markers.size()) + ")";
        if (!ids.isEmpty()) where += " OR " + Events._ID + " IN (" + placeholders(ids.size()) + ")";
        List<String> args = new ArrayList<>(markers);
        args.addAll(ids);
        try (Cursor rows = resolver.query(Events.CONTENT_URI,
                review ? REVIEW : IDENTITY,
                Events.DELETED + "=0 AND (" + where + ")", args.toArray(new String[0]), null)) {
            if (rows == null) throw new IOException("Календарь недоступен");
            while (rows.moveToNext()) {
                Details details = review ? new Details(rows.getLong(4), rows.getLong(5), rows.getString(6),
                        rows.getString(7), rows.getInt(8) != 0, rows.isNull(9) || rows.getString(9).isEmpty()) : null;
                Row row = new Row(rows.getLong(0), rows.getLong(1), rows.getString(2), rows.getString(3), details);
                byId.put(row.id, row);
                if (row.marker != null && byMarker.put(row.marker, row) != null) ambiguous.add(row.marker);
            }
        }
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    Long find(long calendar, String marker, Long savedId) throws Conflict {
        Row marked = byMarker.get(marker);
        Row saved = byId.get(savedId);
        if (ambiguous.contains(marker) || (saved != null && marked != null && saved.id != marked.id))
            throw new Conflict();
        Row match = marked != null ? marked : saved;
        if (match == null) return null;
        // A sync adapter can strip the URI. Require our package on the saved row in that case.
        // Equal times alone cannot identify an event, especially with overlapping intervals.
        if (match.calendar != calendar || (match.owner != null && !"app.dayline".equals(match.owner))
                || (marked == null && (match.marker != null || match.owner == null))) throw new Conflict();
        return match.id;
    }

    // Recheck identity in the provider operation, including when a sync ran after find().
    private static final String OWNED = Events._ID + "=? AND " + Events.CALENDAR_ID + "=? AND "
            + Events.DELETED + "=0 AND ((" + Events.CUSTOM_APP_URI + "=? AND ("
            + Events.CUSTOM_APP_PACKAGE + " IS NULL OR " + Events.CUSTOM_APP_PACKAGE + "='app.dayline')) OR ("
            + Events.CUSTOM_APP_URI + " IS NULL AND " + Events.CUSTOM_APP_PACKAGE + "='app.dayline'))";

    static void update(ContentResolver resolver, long id, long calendar, String marker, ContentValues values)
            throws IOException {
        if (resolver.update(Events.CONTENT_URI, values, OWNED,
                new String[]{String.valueOf(id), String.valueOf(calendar), marker}) != 1)
            throw new IOException("Событие изменилось");
    }

    // A real time-field write refreshes the provider's instances without inventing a time shift.
    // Avoid re-dirtying an acknowledged row or undoing an edit made after the batch query.
    static boolean requeue(ContentResolver resolver, long id, long calendar, String marker, Entry row) {
        ContentValues values = new ContentValues();
        values.put(Events.DTSTART, row.startTs);
        values.put(Events.DTEND, row.endTs);
        return resolver.update(Events.CONTENT_URI, values, OWNED + " AND " + Events.DTSTART + "=? AND "
                        + Events.DTEND + "=? AND (" + Events.DIRTY + "=1 OR " + Events._SYNC_ID + " IS NULL OR "
                        + Events._SYNC_ID + "='') AND " + Events.RRULE + " IS NULL AND " + Events.RDATE + " IS NULL",
                new String[]{String.valueOf(id), String.valueOf(calendar), marker,
                        String.valueOf(row.startTs), String.valueOf(row.endTs)}) == 1;
    }

    static void remove(ContentResolver resolver, long id, long calendar, String marker) throws IOException {
        if (resolver.delete(Events.CONTENT_URI, OWNED,
                new String[]{String.valueOf(id), String.valueOf(calendar), marker}) != 1
                && find(resolver, calendar, marker, id) != null)
            throw new IOException("Календарь не подтвердил удаление");
    }
}
