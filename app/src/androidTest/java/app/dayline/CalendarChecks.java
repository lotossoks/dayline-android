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
            } catch (Exception error) { throw new AssertionError(error); }
        });
    }
}
