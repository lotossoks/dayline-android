package app.dayline;

import android.app.Instrumentation;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.*;
import java.util.*;

/** Writes only to a disposable LOCAL calendar in the emulator's real Calendar Provider. */
final class CalendarChecks {
    static void withTestGoogleCalendar(Instrumentation test, Runnable scenario) {
        Context c = test.getTargetContext();
        ContentResolver resolver = c.getContentResolver();
        String account = "dayline-offline-fixture-" + UUID.randomUUID();
        Uri calendars = Calendars.CONTENT_URI.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Calendars.ACCOUNT_NAME, account).appendQueryParameter(Calendars.ACCOUNT_TYPE, "com.google").build();
        ContentValues values = new ContentValues();
        values.put(Calendars.ACCOUNT_NAME, account); values.put(Calendars.ACCOUNT_TYPE, "com.google");
        values.put(Calendars.NAME, account); values.put(Calendars.CALENDAR_DISPLAY_NAME, "Dayline synthetic account");
        values.put(Calendars.OWNER_ACCOUNT, account); values.put(Calendars.VISIBLE, 1);
        values.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER); values.put(Calendars.SYNC_EVENTS, 1);
        if (SyncWork.prefs(c).contains("calendarId")) throw new AssertionError("Use a disposable, unconfigured emulator");
        long id = ContentUris.parseId(resolver.insert(calendars, values));
        try {
            if (CalendarExport.targets(c).stream().noneMatch(t -> t.id == id)) throw new AssertionError("test calendar not writable");
            SyncWork.prefs(c).edit().putLong("calendarId", id).putString("calendarAccount", account).commit();
            long first = Journal.get(c).dao().latestEventId();
            scenario.run();
            long end = android.os.SystemClock.elapsedRealtime() + 10000;
            while (android.os.SystemClock.elapsedRealtime() < end && !Journal.get(c).dao().pendingCalendar().isEmpty())
                android.os.SystemClock.sleep(100);
            for (Entry entry : Journal.get(c).dao().recent(20)) {
                if (entry.id <= first) continue;
                if (entry.endTs == null || entry.calendarEventId == null) throw new AssertionError("no write-through for " + entry.id);
                try (Cursor stored = resolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, entry.calendarEventId),
                        new String[]{Events.CALENDAR_ID, Events.DTSTART, Events.DTEND, Events.TITLE}, null, null, null)) {
                    Category category = Journal.get(c).dao().category(entry.type);
                    if (stored == null || !stored.moveToFirst() || stored.getLong(0) != id || stored.getLong(1) != entry.startTs
                            || stored.getLong(2) != entry.endTs || !(category.calendarTitle + (entry.subcategoryName == null ? "" : " · " + entry.subcategoryName)).equals(stored.getString(3)))
                        throw new AssertionError("Calendar Provider mapping failed for " + entry.id);
                }
            }
        } finally {
            SyncWork.prefs(c).edit().remove("calendarId").remove("calendarAccount").commit();
            resolver.delete(ContentUris.withAppendedId(calendars, id), null, null);
            resolver.delete(fixtureColors(account), Colors.COLOR_TYPE + "=?", new String[]{String.valueOf(Colors.TYPE_EVENT)});
        }
    }

    static void run(Instrumentation test) throws Exception {
        Context c = test.getTargetContext();
        ContentResolver r = c.getContentResolver();
        String account = "dayline-test-" + UUID.randomUUID();
        Uri calendars = Calendars.CONTENT_URI.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Calendars.ACCOUNT_NAME, account).appendQueryParameter(Calendars.ACCOUNT_TYPE, "LOCAL").build();
        ContentValues values = new ContentValues();
        values.put(Calendars.ACCOUNT_NAME, account); values.put(Calendars.ACCOUNT_TYPE, "LOCAL");
        values.put(Calendars.NAME, account); values.put(Calendars.CALENDAR_DISPLAY_NAME, "Dayline test");
        values.put(Calendars.OWNER_ACCOUNT, account); values.put(Calendars.VISIBLE, 1);
        values.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER); values.put(Calendars.SYNC_EVENTS, 1);
        long id = ContentUris.parseId(r.insert(calendars, values));
        try {
            Category cat = new Category();
            cat.type = "work"; cat.calendarTitle = "Рабочее время"; cat.color = 0xff216b58;
            Entry event = new Entry();
            event.startTs = System.currentTimeMillis() - 5000; event.endTs = event.startTs + 5000;
            event.comment = "Комментарий"; String source = "dayline://event/" + account + "/1";
            var target = new CalendarExport.Target(id, "Dayline test", account);
            long first = CalendarExport.write(r, target, Collections.emptyMap(), cat, event, source);
            event.comment = "Исправление";
            long retry = CalendarExport.write(r, target, Collections.emptyMap(), cat, event, source);
            if (first != retry) throw new AssertionError("Duplicate Calendar Provider row");
            try (Cursor row = r.query(Events.CONTENT_URI, new String[]{Events.TITLE, Events.DTSTART, Events.DTEND, Events.DESCRIPTION, Events.EVENT_COLOR},
                    Events.CALENDAR_ID + "=?", new String[]{String.valueOf(id)}, null)) {
                if (row == null || row.getCount() != 1 || !row.moveToFirst() || !cat.calendarTitle.equals(row.getString(0))
                        || row.getLong(1) != event.startTs || row.getLong(2) != event.endTs
                        || !event.comment.equals(row.getString(3)) || row.getInt(4) != cat.color) throw new AssertionError("Provider values");
            }
        } finally { r.delete(ContentUris.withAppendedId(calendars, id), null, null); }
        withTestGoogleCalendar(test, () -> {
            try {
                JournalDao dao = Journal.get(c).dao();
                long now = System.currentTimeMillis() - 60_000;
                Subcategory subject = dao.subcategories("study").get(2);
                long item = dao.saveClosed(0, "study", subject.id, now - 1000, now, "Создание");
                CalendarExport.drain(c);
                long remote = dao.entry(item).calendarEventId;
                Uri uri = ContentUris.withAppendedId(Events.CONTENT_URI, remote);
                // Simulate a provider that stripped the marker during cloud sync.
                ContentValues strip = new ContentValues();
                strip.putNull(Events.CUSTOM_APP_URI);
                r.update(uri, strip, null, null);
                dao.saveClosed(item, "study", subject.id, now - 5000, now + 1000, "Правка");
                CalendarExport.drain(c);
                if (dao.entry(item).calendarEventId != remote) throw new AssertionError("Replaced provider row on edit");
                try (Cursor row = r.query(uri, new String[]{Events.TITLE, Events.DESCRIPTION, Events.DTSTART}, null,null,null)) {
                    if (!row.moveToFirst() || !"Учёба · Матан".equals(row.getString(0)) || !"Правка".equals(row.getString(1))
                            || row.getLong(2) != now-5000) throw new AssertionError("Missing edited provider values");
                }
                dao.deleteClosed(item);
                CalendarExport.drain(c);
                CalendarExport.drain(c);
                try (Cursor row = r.query(uri,new String[]{Events.DELETED},null,null,null)) {
                    if (row.moveToFirst() && row.getInt(0)==0) throw new AssertionError("Provider row still live");
                }
                Category prior = new Category();
                prior.type = UUID.randomUUID().toString();
                prior.name = "Категория для удаления";
                prior.calendarTitle = prior.name;
                dao.saveCategory(prior);
                long sub = dao.saveSubcategory(prior.type, 0, "Предмет");
                long historical = dao.saveClosed(0, prior.type, sub, now - 3000, now, "До удаления");
                CalendarExport.drain(c);
                long providerId = dao.entry(historical).calendarEventId;
                if (!dao.archiveCategory(prior.type, now)) throw new AssertionError("Archive failed");
                CalendarExport.drain(c);
                try (Cursor row = r.query(ContentUris.withAppendedId(Events.CONTENT_URI, providerId),
                        new String[]{Events.DELETED, Events.TITLE, Events.DTSTART, Events.DTEND, Events.DESCRIPTION}, null, null, null)) {
                    if (row == null || !row.moveToFirst() || row.getInt(0) != 0 || !(prior.name + " · Предмет").equals(row.getString(1))
                            || row.getLong(2) != now-3000 || row.getLong(3) != now || !"До удаления".equals(row.getString(4)))
                        throw new AssertionError("Archiving a category changed a published Calendar event");
                }
                if (!dao.removals().isEmpty()) throw new AssertionError("Deletion still pending");
                verifyColorChanges(c);
            } catch (Exception error) { throw new AssertionError(error); }
        });
    }
    private static void verifyColorChanges(Context c) throws Exception {
        JournalDao dao = Journal.get(c).dao();
        ContentResolver r = c.getContentResolver();
        SharedPreferences prefs = SyncWork.prefs(c);
        String account = prefs.getString("calendarAccount", "");
        long calendar = prefs.getLong("calendarId", -1);
        Uri colors = fixtureColors(account);
        Category custom = new Category();
        custom.type = UUID.randomUUID().toString();
        custom.name = "Смена цвета";
        custom.calendarTitle = custom.name;
        custom.color = 0xff991111;
        dao.saveCategory(custom);
        long subject = dao.saveSubcategory(custom.type, 0, "Учебник");
        long now = System.currentTimeMillis() - 60_000;
        List<Long> rows = new ArrayList<>();
        try {
            addPaletteColor(r, colors, "red", 0xff990000);
            addPaletteColor(r, colors, "green", 0xff009900);
            long oldTime = now - 10L * 86_400_000;
            long historic = dao.saveClosed(0, custom.type, subject, oldTime, oldTime + 10_000, "Архив");
            long changed = dao.saveClosed(0, custom.type, subject, now - 10_000, now, "В Dayline");
            long removed = dao.saveClosed(0, custom.type, subject, now - 8_000, now, "Удалён в Google");
            long foreign = dao.saveClosed(0, custom.type, subject, now - 4_000, now, "Чужой идентификатор");
            Collections.addAll(rows, historic, changed, removed, foreign);
            CalendarExport.drain(c);
            Entry published = dao.entry(changed);
            Uri changedUri = ContentUris.withAppendedId(Events.CONTENT_URI, published.calendarEventId);
            Uri removedUri = ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(removed).calendarEventId);
            Uri foreignUri = ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(foreign).calendarEventId);
            ContentValues manual = new ContentValues();
            manual.put(Events.TITLE, "Заголовок из Google");
            manual.put(Events.DESCRIPTION, "Текст из Google");
            manual.put(Events.DTSTART, now - 35_000);
            manual.put(Events.DTEND, now - 15_000);
            manual.putNull(Events.CUSTOM_APP_URI);
            r.update(changedUri, manual, null, null);
            r.delete(removedUri, null, null);
            ContentValues unrelated = new ContentValues();
            unrelated.put(Events.CUSTOM_APP_URI, "other://event");
            r.update(foreignUri, unrelated, null, null);
            int before = liveEvents(r, calendar);
            custom.color = 0xff119911;
            custom.calendarTitle = "Новое имя будущих событий";
            dao.saveCategory(custom);
            // This tab can be disconnected or changed after a save. Each color uses its bound destination.
            prefs.edit().remove("calendarId").commit();
            CalendarExport.drain(c);
            CalendarExport.drain(c);
            if (!dao.pendingCalendarColors().isEmpty() || liveEvents(r, calendar) != before)
                throw new AssertionError("Recolor left pending work, duplicated or recreated an event");
            try (Cursor row = r.query(changedUri, new String[]{Events.TITLE, Events.DESCRIPTION, Events.DTSTART,
                    Events.DTEND, Events.EVENT_COLOR_KEY, Events.CUSTOM_APP_URI}, null, null, null)) {
                if (row == null || !row.moveToFirst() || !"Заголовок из Google".equals(row.getString(0))
                        || !"Текст из Google".equals(row.getString(1)) || row.getLong(2) != now - 35_000
                        || row.getLong(3) != now - 15_000 || !"green".equals(row.getString(4)) || !row.isNull(5))
                    throw new AssertionError("Color-only update lost external edits or ignored the palette");
            }
            for (long untouched : new long[]{historic, foreign}) {
                Uri uri = ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(untouched).calendarEventId);
                try (Cursor row = r.query(uri, new String[]{Events.EVENT_COLOR_KEY}, null, null, null)) {
                    if (!row.moveToFirst() || !"red".equals(row.getString(0)))
                        throw new AssertionError("Recolored old or unrelated provider row");
                }
            }
        } finally {
            prefs.edit().putLong("calendarId", calendar).commit();
            for (long id : rows) dao.deleteClosed(id);
            CalendarExport.drain(c);
        }
    }

    private static Uri fixtureColors(String account) {
        return Colors.CONTENT_URI.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Colors.ACCOUNT_NAME, account).appendQueryParameter(Colors.ACCOUNT_TYPE, "com.google").build();
    }

    private static void addPaletteColor(ContentResolver r, Uri uri, String key, int rgb) {
        ContentValues color = new ContentValues();
        color.put(Colors.COLOR_KEY, key);
        color.put(Colors.COLOR_TYPE, Colors.TYPE_EVENT);
        color.put(Colors.COLOR, rgb);
        r.insert(uri, color);
    }

    private static int liveEvents(ContentResolver r, long calendar) {
        try (Cursor count = r.query(Events.CONTENT_URI, new String[]{Events._ID}, Events.CALENDAR_ID + "=? AND "
                + Events.DELETED + "=0", new String[]{String.valueOf(calendar)}, null)) {
            if (count == null) throw new AssertionError("Calendar unavailable");
            return count.getCount();
        }
    }
}
