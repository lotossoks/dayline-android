package app.dayline;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Colors;
import android.provider.CalendarContract.Events;
import java.io.IOException;
import java.util.*;

final class CalendarExport {
    static final class Target {
        final long id;
        final String name, account;
        Target(long id, String name, String account) { this.id = id; this.name = name; this.account = account; }
        @Override public String toString() { return name + " · " + account; }
    }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    static List<Target> targets(Context c) {
        List<Target> values = new ArrayList<>();
        if (!permitted(c)) return values;
        try (Cursor rows = c.getContentResolver().query(Calendars.CONTENT_URI,
                new String[]{Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME},
                Calendars.ACCOUNT_TYPE + "=? AND " + Calendars.CALENDAR_ACCESS_LEVEL + ">=? AND " + Calendars.SYNC_EVENTS + "=1",
                new String[]{"com.google", String.valueOf(Calendars.CAL_ACCESS_CONTRIBUTOR)}, Calendars.CALENDAR_DISPLAY_NAME)) {
            if (rows != null) while (rows.moveToNext()) values.add(new Target(rows.getLong(0), rows.getString(1), rows.getString(2)));
        }
        return values;
    }

    static synchronized boolean drain(Context c) throws Exception {
        JournalDao dao = Journal.get(c).dao();
        List<Entry> pending = dao.pendingCalendar();
        boolean normalWork = !pending.isEmpty() || !dao.removals().isEmpty();
        if (!normalWork && dao.pendingCalendarColors().isEmpty()) return true;
        if (!permitted(c)) throw new SyncWork.NeedsSetup("Разрешите доступ к календарю в настройках Dayline.");
        SharedPreferences prefs = SyncWork.prefs(c);
        long id = prefs.getLong("calendarId", -1);
        Target target = null;
        List<Target> writable = targets(c);
        for (Target t : writable) if (t.id == id && t.account.equals(prefs.getString("calendarAccount", ""))) target = t;
        String install = prefs.getString("sourceId", null);
        if (install == null) {
            install = UUID.randomUUID().toString();
            if (!prefs.edit().putString("sourceId", install).commit()) throw new IOException("Ключ календаря не сохранён");
        }
        Map<String, Map<String, Integer>> palettes = new HashMap<>();
        boolean otherCalendar = normalWork && target != null && drainEntries(c, dao, pending, target, install, palettes);

        boolean waitingForPalette = false;
        // Color work already owns a destination. It can complete after the user switches calendars.
        for (Entry row : dao.pendingCalendarColors()) {
            Target bound = null;
            for (Target candidate : writable) {
                if (row.calendarTarget == candidate.id && candidate.account.equals(row.calendarAccount)) {
                    bound = candidate;
                    break;
                }
            }
            if (bound == null) {
                otherCalendar = true;
                continue;
            }
            String key = colorKey(c, bound, palettes, row.calendarColorPending);
            if (key == null) {
                waitingForPalette = true;
                continue;
            }
            recolor(c.getContentResolver(), row, "dayline://event/" + install + "/" + row.id, key);
            dao.finishCalendarColor(row.id, row.type, row.calendarColorPending);
        }
        if (normalWork && target == null) throw new SyncWork.NeedsSetup("Выберите доступный календарь Google в настройках.");
        if (otherCalendar) throw new SyncWork.NeedsSetup("Есть правки для прежнего календаря. Проверьте доступ к нему в настройках.");
        return !waitingForPalette;
    }

    private static boolean drainEntries(Context c, JournalDao dao, List<Entry> pending, Target target, String install,
                                        Map<String, Map<String, Integer>> palettes) throws Exception {
        boolean otherCalendar = false;
        for (Entry row : pending) {
            if (row.calendarTarget != null && (row.calendarTarget != target.id || !target.account.equals(row.calendarAccount))) {
                otherCalendar = true;
                continue;
            }
            if (row.calendarTarget == null && dao.bindCalendar(row.id, target.id, target.account) == 0) continue;
            Category cat = dao.category(row.type);
            String marker = "dayline://event/" + install + "/" + row.id;
            Integer requested = row.calendarColorPending;
            if (requested == null && row.calendarEventId == null) requested = cat.color;
            String key = requested == null ? null : colorKey(c, target, palettes, requested);
            long remote = write(c.getContentResolver(), target, key, cat, row, marker);
            dao.acknowledgeExport(row, remote, requested, requested != null && key == null);
        }
        for (CalendarRemoval row : dao.removals()) {
            if (row.target != target.id || !row.account.equals(target.account)) {
                otherCalendar = true;
                continue;
            }
            String marker = "dayline://event/" + install + "/" + row.id;
            Long existing = find(c.getContentResolver(), target, marker, row.remote, row.start, row.end);
            if (existing != null) {
                // CalendarProvider accepts an event-ID URI only with an empty selection.
                ContentResolver resolver = c.getContentResolver();
                int removed = resolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, existing), null, null);
                if (removed == 0 && find(resolver, target, marker, row.remote, row.start, row.end) != null)
                    throw new IOException("Календарь не подтвердил удаление");
            }
            dao.finishRemoval(row.id);
        }
        return otherCalendar;
    }

    private static String colorKey(Context c, Target target, Map<String, Map<String, Integer>> palettes, int requested) {
        Map<String, Integer> colors = palettes.computeIfAbsent(target.account, account -> palette(c, target));
        return CalendarPalette.providerKey(requested, colors);
    }

    static Map<String,Integer> palette(Context c, Target target) {
        Map<String,Integer> entries = new LinkedHashMap<>();
        try (Cursor colors = c.getContentResolver().query(Colors.CONTENT_URI, new String[]{Colors.COLOR_KEY, Colors.COLOR},
                Colors.ACCOUNT_TYPE + "=? AND " + Colors.ACCOUNT_NAME + "=? AND " + Colors.COLOR_TYPE + "=?",
                new String[]{"com.google", target.account, String.valueOf(Colors.TYPE_EVENT)}, Colors.COLOR_KEY)) {
            if (colors != null) while (colors.moveToNext()) {
                if (!colors.isNull(1)) entries.put(colors.getString(0), colors.getInt(1));
            }
        }
        return entries;
    }

    private static Long find(ContentResolver resolver, Target target, String marker, Long remote, Long start, Long end) throws IOException {
        Long existing = null;
        try (Cursor refs = resolver.query(Events.CONTENT_URI, new String[]{Events._ID},
                Events.CUSTOM_APP_URI + "=? AND " + Events.CALENDAR_ID + "=? AND " + Events.DELETED + "=0",
                new String[]{marker, String.valueOf(target.id)}, null)) {
            if (refs == null) throw new IOException("Календарь недоступен");
            if (refs.moveToFirst()) existing = refs.getLong(0);
        }
        if (existing == null && remote != null) {
            // The server may drop customAppUri after a round-trip. Keep using the saved provider id.
            try (Cursor row = resolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, remote),
                    new String[]{Events.DELETED, Events.CALENDAR_ID, Events.DTSTART, Events.DTEND,
                            Events.CUSTOM_APP_URI, Events.CUSTOM_APP_PACKAGE}, null, null, null)) {
                if (row == null) throw new IOException("Календарь недоступен");
                if (row.moveToFirst() && row.getInt(0) == 0 && row.getLong(1) == target.id && row.isNull(4)) {
                    boolean knownTimes = start != null && end != null && row.getLong(2) == start && row.getLong(3) == end;
                    if ("app.dayline".equals(row.getString(5)) || (row.isNull(5) && knownTimes)) existing = remote;
                }
            }
        }
        return existing;
    }

    private static void recolor(ContentResolver resolver, Entry row, String marker, String key)
            throws IOException {
        ContentValues values = new ContentValues();
        values.put(Events.EVENT_COLOR_KEY, key);
        // Match identity in the UPDATE itself so deletion, replacement or a move cannot redirect it.
        // Some sync adapters strip the marker. Accept our package or the last acknowledged times
        // when both custom fields are gone, always within the saved calendar and provider row.
        String where = Events._ID + "=? AND " + Events.CALENDAR_ID + "=? AND " + Events.DELETED + "=0 AND ("
                + Events.CUSTOM_APP_URI + "=? OR (" + Events.CUSTOM_APP_URI + " IS NULL AND ("
                + Events.CUSTOM_APP_PACKAGE + "=? OR (" + Events.CUSTOM_APP_PACKAGE + " IS NULL AND "
                + Events.DTSTART + "=? AND " + Events.DTEND + "=?))))";
        String[] args = {row.calendarEventId.toString(), row.calendarTarget.toString(), marker, "app.dayline",
                String.valueOf(row.exportedStart), String.valueOf(row.exportedEnd)};
        if (resolver.update(Events.CONTENT_URI, values, where, args) == 0) {
            try (Cursor matches = resolver.query(Events.CONTENT_URI, new String[]{Events._ID}, where, args, null)) {
                if (matches == null || matches.moveToFirst()) throw new IOException("Календарь не подтвердил смену цвета");
            }
        }
    }

    private static long write(ContentResolver resolver, Target target, String key,
                              Category category, Entry event, String marker) throws IOException {
        Long existing = find(resolver, target, marker, event.calendarEventId, event.exportedStart, event.exportedEnd);
        ContentValues values = new ContentValues();
        String title = category.calendarTitle == null ? category.name : category.calendarTitle;
        values.put(Events.TITLE, event.subcategoryName == null ? title : title + " · " + event.subcategoryName);
        values.put(Events.DESCRIPTION, event.comment);
        values.put(Events.DTSTART, event.startTs);
        values.put(Events.DTEND, event.endTs);
        values.put(Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
        values.put(Events.CUSTOM_APP_PACKAGE, "app.dayline");
        values.put(Events.CUSTOM_APP_URI, marker);
        if (key != null) values.put(Events.EVENT_COLOR_KEY, key);
        if (existing != null) {
            Uri uri = ContentUris.withAppendedId(Events.CONTENT_URI, existing);
            if (resolver.update(uri, values, null, null) != 1) throw new IOException("Событие изменилось");
            return existing;
        }
        values.put(Events.CALENDAR_ID, target.id);
        Uri uri = resolver.insert(Events.CONTENT_URI, values);
        if (uri == null) throw new IOException("Запись события не подтверждена");
        return ContentUris.parseId(uri);
    }
}
