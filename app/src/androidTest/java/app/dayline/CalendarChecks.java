package app.dayline;

import android.app.Instrumentation;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.*;
import java.util.*;

/** Exercises the system provider with disposable, offline com.google account rows. */
final class CalendarChecks {
    // Google Calendar API event color IDs, with display RGBs that differ from the picker.
    private static final int[] EVENT_COLORS = {0xffa4bdfc, 0xff7ae7bf, 0xffdbadff, 0xffff887c,
            0xfffbd75b, 0xffffb878, 0xff46d6db, 0xffe1e1e1, 0xff5484ed, 0xff51b749, 0xffdc2127};

    private static final class Fixture implements AutoCloseable {
        final Context context;
        final ContentResolver resolver;
        final String account = "dayline-offline-fixture-" + UUID.randomUUID();
        final Uri calendars;
        final long id;

        Fixture(Context context) {
            this.context = context;
            resolver = context.getContentResolver();
            calendars = Calendars.CONTENT_URI.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                    .appendQueryParameter(Calendars.ACCOUNT_NAME, account).appendQueryParameter(Calendars.ACCOUNT_TYPE, "com.google").build();
            ContentValues values = new ContentValues();
            values.put(Calendars.ACCOUNT_NAME, account); values.put(Calendars.ACCOUNT_TYPE, "com.google");
            values.put(Calendars.NAME, account); values.put(Calendars.CALENDAR_DISPLAY_NAME, "Dayline synthetic account");
            values.put(Calendars.OWNER_ACCOUNT, account); values.put(Calendars.VISIBLE, 1);
            values.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER); values.put(Calendars.SYNC_EVENTS, 1);
            id = ContentUris.parseId(resolver.insert(calendars, values));
        }

        void select() {
            SyncWork.prefs(context).edit().putLong("calendarId", id).putString("calendarAccount", account).commit();
        }

        void loadPalette() {
            Uri colors = fixtureColors(account);
            for (int i = 0; i < EVENT_COLORS.length; i++) {
                addPaletteColor(resolver, colors, String.valueOf(i + 1), EVENT_COLORS[i]);
            }
        }

        @Override public void close() {
            resolver.delete(ContentUris.withAppendedId(calendars, id), null, null);
            resolver.delete(fixtureColors(account), Colors.COLOR_TYPE + "=?", new String[]{String.valueOf(Colors.TYPE_EVENT)});
        }
    }

    static void withTestGoogleCalendar(Instrumentation test, Runnable scenario) {
        Context c = test.getTargetContext();
        ContentResolver resolver = c.getContentResolver();
        if (SyncWork.prefs(c).contains("calendarId")) throw new AssertionError("Use a disposable, unconfigured emulator");
        try (Fixture fixture = new Fixture(c)) {
            long id = fixture.id;
            if (CalendarExport.targets(c).stream().noneMatch(t -> t.id == id)) throw new AssertionError("test calendar not writable");
            fixture.loadPalette();
            fixture.select();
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
        }
    }

    static void run(Instrumentation test) throws Exception {
        Context c = test.getTargetContext();
        ContentResolver r = c.getContentResolver();
        withTestGoogleCalendar(test, () -> {
            try {
                JournalDao dao = Journal.get(c).dao();
                long now = System.currentTimeMillis() - 60_000;
                Subcategory subject = dao.subcategories("study").get(2);
                long item = dao.saveClosed(0, "study", subject.id, now - 1000, now, "Создание");
                CalendarExport.drain(c);
                long remote = dao.entry(item).calendarEventId;
                Uri uri = ContentUris.withAppendedId(Events.CONTENT_URI, remote);
                // Simulate process death after the provider insert and before Room's acknowledgement.
                Journal.get(c).getOpenHelper().getWritableDatabase().execSQL(
                        "UPDATE event SET calendar_event_id=NULL, exported_start=NULL, exported_end=NULL, calendar_pending=1 WHERE id=?",
                        new Object[]{item});
                CalendarExport.drain(c);
                if (dao.entry(item).calendarEventId != remote) throw new AssertionError("Duplicated an unacknowledged provider row");
                // Cloud sync stripped the marker and a calendar user moved and recolored the event.
                ContentValues strip = new ContentValues();
                strip.putNull(Events.CUSTOM_APP_URI);
                strip.put(Events.TITLE, "Заголовок из Google");
                strip.put(Events.DESCRIPTION, "Описание из Google");
                strip.put(Events.DTSTART, now - 9000);
                strip.put(Events.DTEND, now - 3000);
                strip.put(Events.EVENT_COLOR_KEY, "8");
                r.update(uri, strip, null, null);
                int count = liveEvents(r, SyncWork.prefs(c).getLong("calendarId", -1));
                CalendarExport.retryAll(c);
                CalendarExport.retryAll(c);
                try (Cursor row = r.query(uri, new String[]{Events.TITLE, Events.DESCRIPTION, Events.DTSTART,
                        Events.DTEND, Events.CUSTOM_APP_URI}, null, null, null)) {
                    if (!row.moveToFirst() || !"Заголовок из Google".equals(row.getString(0))
                            || !"Описание из Google".equals(row.getString(1)) || row.getLong(2) != now - 9000
                            || row.getLong(3) != now - 3000 || dao.entry(item).calendarEventId != remote
                            || liveEvents(r, SyncWork.prefs(c).getLong("calendarId", -1)) != count)
                        throw new AssertionError("Account sync must preserve visible edits");
                }
                assertGoogleColor(r, uri, 8);
                if (CalendarExport.review(c, 0).different().stream().noneMatch(entry -> entry.id == item))
                    throw new AssertionError("Review missed changed calendar fields");
                CalendarExport.retryEntry(c, item);
                if (CalendarExport.review(c, 0).different().stream().anyMatch(entry -> entry.id == item))
                    throw new AssertionError("Explicit resend left different fields");
                try (Cursor row = r.query(uri, new String[]{Events.TITLE, Events.DESCRIPTION, Events.DTSTART,
                        Events.DTEND, Events.CUSTOM_APP_URI}, null, null, null)) {
                    if (!row.moveToFirst() || !"Учёба · Матан".equals(row.getString(0))
                            || !"Создание".equals(row.getString(1)) || row.getLong(2) != now - 1000
                            || row.getLong(3) != now || row.isNull(4) || dao.entry(item).calendarEventId != remote
                            || liveEvents(r, SyncWork.prefs(c).getLong("calendarId", -1)) != count)
                        throw new AssertionError("Explicit resend must rewrite the saved fields in place");
                }
                assertGoogleColor(r, uri, 8);
                r.update(uri, strip, null, null);
                dao.saveClosed(item, "study", subject.id, now - 5000, now + 1000, "Правка");
                CalendarExport.drain(c);
                if (dao.entry(item).calendarEventId != remote) throw new AssertionError("Replaced provider row on edit");
                assertGoogleColor(r, uri, 8);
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
                verifyFailureIsolation(c);
                verifyReviewAndRetry(c);
                verifyMergedTimer(c);
                verifyColorChanges(c);
                verifyDeferredColors(c);
                verifyStartupRecovery(c);
                SharedPreferences prefs = SyncWork.prefs(c);
                long previous = prefs.getLong("calendarId", -1);
                String account = prefs.getString("calendarAccount", "");
                try (Fixture offline = new Fixture(c)) {
                    offline.loadPalette();
                    offline.select();
                    verifyHandoff(test);
                } finally {
                    prefs.edit().putLong("calendarId", previous).putString("calendarAccount", account).commit();
                }
            } catch (Exception error) { throw new AssertionError(error); }
        });
    }

    // Simulate two rows that Android accepted, but no adapter has assigned a source ID.
    private static void verifyHandoff(Instrumentation test) throws Exception {
        Context c = test.getTargetContext();
        var manual = CalendarExport.syncOptions(true);
        var normal = CalendarExport.syncOptions(false);
        if (!manual.getBoolean(ContentResolver.SYNC_EXTRAS_MANUAL)
                || !manual.getBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED)
                || normal.getBoolean(ContentResolver.SYNC_EXTRAS_MANUAL)
                || normal.getBoolean(ContentResolver.SYNC_EXTRAS_IGNORE_SETTINGS))
            throw new AssertionError("Only a user action can request an immediate manual sync");
        JournalDao dao = Journal.get(c).dao();
        long now = System.currentTimeMillis() - 60_000;
        long first = dao.saveClosed(0, "work", now - 60_000, now, "Local A");
        long second = dao.saveClosed(0, "move", now - 50_000, now, "Local B");
        long confirmed = dao.saveClosed(0, "work", now - 40_000, now, "Local C");
        ContentResolver resolver = c.getContentResolver();
        long calendar = SyncWork.prefs(c).getLong("calendarId", -1);
        int before = liveEvents(resolver, calendar);
        try {
            CalendarExport.drain(c);
            if (dao.hasCalendarWork()) throw new AssertionError("Expected an empty local queue");
            for (long id : new long[]{first, second, confirmed}) {
                Entry entry = dao.entry(id);
                setProviderStatus(c, entry, id == confirmed ? "known" : null, false);
            }
            CalendarExport.retryAll(c);
            for (long id : new long[]{first, second, confirmed}) {
                Entry entry = dao.entry(id);
                Uri uri = ContentUris.withAppendedId(Events.CONTENT_URI, entry.calendarEventId);
                try (Cursor row = resolver.query(uri, new String[]{Events.DIRTY, Events.DTSTART, Events.DTEND}, null, null, null)) {
                    if (!row.moveToFirst() || row.getInt(0) != (id == confirmed ? 0 : 1)
                            || row.getLong(1) != entry.startTs || row.getLong(2) != now)
                        throw new AssertionError("Manual sync must requeue BOTH unacknowledged provider rows without changing time or clean events");
                }
            }
            if (liveEvents(resolver, calendar) != before + 3) throw new AssertionError("Duplicate during handoff");
            verifyDeliveryReport(c, 2, 2);
            if (CalendarExport.checkDelivery(c, true))
                throw new AssertionError("An empty Room queue cannot end delivery checks while provider changes remain");
            verifyReviewScreen(test);
            setProviderStatus(c, dao.entry(first), "first", false);
            setProviderStatus(c, dao.entry(second), "second", true);
            verifyDeliveryReport(c, 1, 0);
            setProviderStatus(c, dao.entry(second), "second", false);
            verifyDeliveryReport(c, 0, 0);
            if (!CalendarExport.checkDelivery(c, true))
                throw new AssertionError("Delivery checks should finish once the adapter clears all changes");
        } finally {
            for (long id : new long[]{first, second, confirmed}) dao.deleteClosed(id);
            CalendarExport.drain(c);
        }
    }

    private static void verifyReviewScreen(Instrumentation test) {
        Context c = test.getTargetContext();
        android.app.Activity page = test.startActivitySync(new Intent(c, CalendarReviewActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        var monitor = test.addMonitor(EntryEditorActivity.class.getName(), null, false);
        try {
            // The two unacknowledged rows are present locally, so neither should offer recreation.
            boolean[] opened = {false};
            for (int i = 0; i < 50 && !opened[0]; i++) {
                test.runOnMainSync(() -> {
                    java.util.ArrayList<android.view.View> matches = new java.util.ArrayList<>();
                    page.getWindow().getDecorView().findViewsWithText(matches, "Перемещение",
                            android.view.View.FIND_VIEWS_WITH_TEXT);
                    var view = matches.stream().filter(android.view.View::isClickable).findFirst().orElse(null);
                    if (view != null) opened[0] = view.performClick();
                });
                if (!opened[0]) android.os.SystemClock.sleep(80);
            }
            if (!opened[0]) throw new AssertionError("Review must offer opening an unsynced provider entry");
            var editor = test.waitForMonitorWithTimeout(monitor, 5000);
            if (editor == null || editor.getIntent().getLongExtra(EntryEditorActivity.ENTRY_ID, 0) <= 0)
                throw new AssertionError("Review did not open the editor for the flagged entry");
            test.runOnMainSync(editor::finish);
        } finally {
            test.removeMonitor(monitor);
            test.runOnMainSync(page::finish);
        }
    }

    private static void setProviderStatus(Context c, Entry entry, String sourceId, boolean dirty) {
        Uri uri = ContentUris.withAppendedId(Events.CONTENT_URI, entry.calendarEventId).buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Calendars.ACCOUNT_NAME, entry.calendarAccount)
                .appendQueryParameter(Calendars.ACCOUNT_TYPE, "com.google").build();
        ContentValues update = new ContentValues();
        update.put(Events.DIRTY, dirty ? 1 : 0);
        update.put(Events._SYNC_ID, sourceId);
        if (c.getContentResolver().update(uri, update, null, null) != 1)
            throw new AssertionError("Fixture could not simulate a sync adapter acknowledgement");
    }

    private static void verifyDeliveryReport(Context c, int waiting, int noId) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        Diagnostics.write(c, Journal.get(c), bytes, System.currentTimeMillis());
        String json = bytes.toString("UTF-8");
        var calendar = new org.json.JSONObject(json).getJSONObject("calendar");
        if (calendar.getInt("pendingWrites") != 0 || calendar.getInt("providerWaiting") != waiting
                || calendar.getInt("withoutSyncId") != noId || json.contains("Local A")
                || json.contains("dayline-offline-fixture-"))
            throw new AssertionError("Report must distinguish provider backlog from local writes without private fields");
    }

    private static void verifyStartupRecovery(Context c) {
        JournalDao dao = Journal.get(c).dao();
        long now = System.currentTimeMillis() - 60_000;
        long id = dao.saveClosed(0, "work", now - 1000, now, "Ожидает отправки");
        SyncWork.retryLater(c);
        SyncWork.recover(c);
        long until = android.os.SystemClock.elapsedRealtime() + 10_000;
        while (dao.entry(id).calendarPending == 1 && android.os.SystemClock.elapsedRealtime() < until)
            android.os.SystemClock.sleep(50);
        if (dao.entry(id).calendarEventId == null)
            throw new AssertionError("Startup left a normal write behind delayed work");
        dao.deleteClosed(id);
        CalendarExport.drain(c);
    }

    private static void verifyFailureIsolation(Context c) {
        JournalDao dao = Journal.get(c).dao();
        long calendar = SyncWork.prefs(c).getLong("calendarId", -1);
        int before = liveEvents(c.getContentResolver(), calendar);
        long now = System.currentTimeMillis() - 60_000;
        var db = Journal.get(c).getOpenHelper().getWritableDatabase();
        synchronized (CalendarExport.class) {
            long first = dao.saveClosed(0, "work", now - 5000, now, "Сбой подтверждения");
            long second = dao.saveClosed(0, "work", now - 2000, now, "Следующее событие");
            // Fail only the acknowledgement after the first insert. A retry must reuse its marker.
            db.execSQL("CREATE TRIGGER reject_calendar_ack BEFORE UPDATE OF calendar_event_id ON event "
                    + "WHEN OLD.id=" + first + " BEGIN SELECT RAISE(ABORT,'test failure'); END");
            try {
                if (CalendarExport.drain(c) || dao.entry(first).calendarPending != 1
                        || dao.entry(second).calendarEventId == null || dao.entry(second).calendarPending != 0)
                    throw new AssertionError("One failed acknowledgement blocked a later event or lost retry");
            } finally {
                db.execSQL("DROP TRIGGER reject_calendar_ack");
            }
            CalendarExport.retryAll(c);
            if (dao.entry(first).calendarPending != 0 || liveEvents(c.getContentResolver(), calendar) != before + 2)
                throw new AssertionError("Manual retry did not reuse the unacknowledged event");
            dao.deleteClosed(first);
            dao.deleteClosed(second);
            CalendarExport.drain(c);
        }
    }

    private static void verifyReviewAndRetry(Context c) throws Exception {
        JournalDao dao = Journal.get(c).dao();
        ContentResolver r = c.getContentResolver();
        SharedPreferences prefs = SyncWork.prefs(c);
        long primary = prefs.getLong("calendarId", -1);
        String account = prefs.getString("calendarAccount", "");
        long now = System.currentTimeMillis() - 60_000;
        long old = now - 10 * 86_400_000L;
        Entry imported = new Entry();
        imported.type = "work";
        imported.startTs = now - 3000;
        imported.endTs = now;
        long local = dao.insertEvent(imported);
        long conflict = dao.saveClosed(0, "work", now - 5000, now, "Другая запись");
        long missing = dao.saveClosed(0, "work", now - 4000, now, "Пропуск");
        long older = dao.saveClosed(0, "work", old - 4000, old, "Давний пропуск");
        CalendarExport.drain(c);
        Uri foreign = ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(conflict).calendarEventId);
        try {
            ContentValues unrelated = new ContentValues();
            unrelated.putNull(Events.CUSTOM_APP_URI);
            unrelated.putNull(Events.CUSTOM_APP_PACKAGE);
            unrelated.put(Events.TITLE, "Чужая запись с тем же временем");
            r.update(foreign, unrelated, null, null);
            for (long id : new long[]{missing, older})
                r.delete(ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(id).calendarEventId), null, null);
            int before = liveEvents(r, primary);
            CalendarExport.retryEntry(c, local);
            CalendarExport.retryEntry(c, conflict);
            dao.saveClosed(conflict, "work", now - 5000, now, "Исправление");
            dao.saveClosed(missing, "work", now - 4000, now, "До восстановления");
            CalendarExport.drain(c);
            if (liveEvents(r, primary) != before || dao.entry(local).calendarEventId != null
                    || dao.entry(conflict).calendarPending != 1 || dao.entry(missing).calendarPending != 1)
                throw new AssertionError("Unexpected automatic restore, export of local history or unsafe update");
            var week = CalendarExport.review(c, now - 7 * 86_400_000L);
            var all = CalendarExport.review(c, 0);
            if (week.missing().size() != 1 || week.missing().get(0).id != missing
                    || all.missing().size() != 2 || all.conflicts().size() != 1 || all.conflicts().get(0).id != conflict)
                throw new AssertionError("Review did not distinguish missing, old, local and ambiguous rows");
            try (Fixture other = new Fixture(c)) {
                other.select();
                CalendarExport.retryEntry(c, missing);
                if (CalendarExport.review(c, 0).checked() != 0 || liveEvents(r, other.id) != 0)
                    throw new AssertionError("Review or retry redirected to another calendar");
                try {
                    CalendarExport.restore(c, all, Collections.singleton(missing));
                    throw new AssertionError("Stale review redirected to another calendar");
                } catch (SyncWork.NeedsSetup expected) { /* selection changed */ }
            } finally {
                prefs.edit().putLong("calendarId", primary).putString("calendarAccount", account).commit();
            }
            CalendarExport.restore(c, all, Collections.singleton(missing));
            CalendarExport.restore(c, all, Collections.singleton(missing));
            if (liveEvents(r, primary) != before + 1 || dao.entry(missing).calendarPending != 0
                    || CalendarExport.review(c, 0).missing().get(0).id != older)
                throw new AssertionError("Restore must be selective and idempotent");
            CalendarExport.retryEntry(c, older);
            CalendarExport.retryEntry(c, older);
            if (liveEvents(r, primary) != before + 2 || !CalendarExport.review(c, 0).missing().isEmpty())
                throw new AssertionError("Single-entry restore duplicated or lost the event");
        } finally {
            for (long id : new long[]{local, missing, older, conflict}) dao.deleteClosed(id);
            CalendarExport.drain(c);
        }
        try (Cursor row = r.query(foreign, new String[]{Events.TITLE, Events.DELETED}, null, null, null)) {
            if (!row.moveToFirst() || !"Чужая запись с тем же временем".equals(row.getString(0)) || row.getInt(1) != 0)
                throw new AssertionError("Unrelated event edited or deleted");
        }
        r.delete(foreign, null, null);
    }

    private static void verifyMergedTimer(Context c) {
        JournalDao dao = Journal.get(c).dao();
        long calendar = SyncWork.prefs(c).getLong("calendarId", -1);
        int before = liveEvents(c.getContentResolver(), calendar);
        String type = testCategory(dao, "Повтор таймера", 0xff8e24aa).type;
        long now = System.currentTimeMillis() - 60_000;
        dao.switchTo(type, 0, now - 180_000);
        long first = dao.activeOfType(type).id;
        dao.switchTo(type, first, now - 90_000);
        CalendarExport.drain(c);
        long remote = dao.entry(first).calendarEventId;
        dao.switchTo(type, 0, now - 31_000);
        long second = dao.activeOfType(type).id;
        dao.switchTimer(type, null, false, second, -1, now, Tracker.calendarSelection(c));
        CalendarExport.retryEntry(c, first);
        CalendarExport.drain(c);
        Uri event = ContentUris.withAppendedId(Events.CONTENT_URI, remote);
        try (Cursor row = c.getContentResolver().query(event, new String[]{Events.DTSTART, Events.DTEND}, null, null, null)) {
            if (dao.entry(second) != null || dao.entry(first).calendarEventId != remote
                    || liveEvents(c.getContentResolver(), calendar) != before + 1
                    || !row.moveToFirst() || row.getLong(0) != now - 180_000 || row.getLong(1) != now)
                throw new AssertionError("Merged timer must extend its earlier provider row");
        }
        dao.deleteClosed(first);
        CalendarExport.drain(c);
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

    private static void verifyDeferredColors(Context c) throws Exception {
        JournalDao dao = Journal.get(c).dao();
        ContentResolver resolver = c.getContentResolver();
        SharedPreferences prefs = SyncWork.prefs(c);
        long primary = prefs.getLong("calendarId", -1);
        String primaryAccount = prefs.getString("calendarAccount", "");
        Category grape = testCategory(dao, "Категория А", 0xff8e24aa);
        Category tangerine = testCategory(dao, "Категория Б", 0xfff4511e);
        long now = System.currentTimeMillis() - 60_000;
        long lastWeek = java.time.LocalDate.now().with(java.time.DayOfWeek.MONDAY).minusDays(1)
                .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        List<Long> secondaryEntries = new ArrayList<>();
        try (Fixture empty = new Fixture(c)) {
            empty.select();
            try {
                long first = dao.saveClosed(0, grape.type, now - 1000, now, "Исходная запись");
                secondaryEntries.add(first);
                long second = dao.saveClosed(0, grape.type, now - 2000, now, "Смена категории");
                secondaryEntries.add(second);
                long archived = dao.saveClosed(0, grape.type, lastWeek, lastWeek + 2000, "Прошлая неделя");
                secondaryEntries.add(archived);
                String status = CalendarExport.retryAll(c);
                if (!status.contains("телефона") || !status.contains("Google"))
                    throw new AssertionError("Deferred color hid the result of a manual sync");
                Entry published = dao.entry(first);
                if (published.calendarEventId == null || published.calendarPending != 0
                        || !Objects.equals(published.calendarColorPending, grape.color))
                    throw new AssertionError("An event with no palette must publish and retain its color work");
                Uri firstUri = ContentUris.withAppendedId(Events.CONTENT_URI, published.calendarEventId);
                Long secondRemote = dao.entry(second).calendarEventId;
                Uri archivedUri = ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(archived).calendarEventId);
                try (Cursor row = resolver.query(firstUri, new String[]{Events.EVENT_COLOR_KEY, Events.EVENT_COLOR}, null, null, null)) {
                    if (row == null || !row.moveToFirst() || !row.isNull(0) || !row.isNull(1))
                        throw new AssertionError("An empty palette must leave the provider event on the calendar default");
                }
                ContentValues manual = new ContentValues();
                manual.put(Events.TITLE, "Ручной заголовок");
                manual.put(Events.DESCRIPTION, "Ручное описание");
                manual.put(Events.DTSTART, now - 4500);
                manual.put(Events.DTEND, now - 2500);
                resolver.update(firstUri, manual, null, null);
                // This mirrors an already-published row whose old recolor was cleared by the upgrade.
                dao.finishCalendarColor(archived, grape.type, grape.color);
                dao.saveClosed(archived, grape.type, lastWeek, lastWeek + 3000, "Правка времени и описания");
                dao.saveClosed(second, tangerine.type, now - 2000, now, "Другая категория");
                CalendarExport.drain(c);
                if (!Objects.equals(dao.entry(second).calendarColorPending, tangerine.color))
                    throw new AssertionError("Changing category must replace the deferred parent color");
                if (dao.entry(archived).calendarColorPending != null)
                    throw new AssertionError("An ordinary edit must not schedule an old color with no palette");

                prefs.edit().putLong("calendarId", primary).putString("calendarAccount", primaryAccount).commit();
                long ready = dao.saveClosed(0, grape.type, lastWeek, lastWeek + 1000, "Другой календарь");
                CalendarExport.drain(c);
                Uri readyUri = ContentUris.withAppendedId(Events.CONTENT_URI, dao.entry(ready).calendarEventId);
                assertGoogleColor(resolver, readyUri, 3);
                ContentValues calendarEdit = new ContentValues();
                calendarEdit.put(Events.EVENT_COLOR_KEY, "8");
                resolver.update(readyUri, calendarEdit, null, null);
                dao.saveClosed(ready, grape.type, lastWeek, lastWeek + 2000, "Уточнённое описание");
                CalendarExport.drain(c);
                assertGoogleColor(resolver, readyUri, 8);
                if (!Objects.equals(dao.entry(ready).calendarEventId, ContentUris.parseId(readyUri)))
                    throw new AssertionError("An ordinary edit must retain the provider row");
                dao.saveClosed(ready, tangerine.type, lastWeek, lastWeek + 2000, "Исправлена категория");
                CalendarExport.drain(c);
                assertGoogleColor(resolver, readyUri, 6);
                if (!Objects.equals(dao.entry(first).calendarColorPending, grape.color))
                    throw new AssertionError("An empty account palette must remain queued across drains");

                empty.loadPalette();
                CalendarExport.drain(c);
                CalendarExport.drain(c);
                if (!Objects.equals(dao.entry(first).calendarEventId, published.calendarEventId)
                        || !Objects.equals(dao.entry(second).calendarEventId, secondRemote) || liveEvents(resolver, empty.id) != 3
                        || dao.entry(first).calendarColorPending != null || dao.entry(second).calendarColorPending != null)
                    throw new AssertionError("Delayed color must complete once on the original event IDs");
                assertGoogleColor(resolver, firstUri, 3);
                assertGoogleColor(resolver, ContentUris.withAppendedId(Events.CONTENT_URI, secondRemote), 6);
                assertGoogleColor(resolver, archivedUri, null);
                try (Cursor row = resolver.query(firstUri, new String[]{Events.TITLE, Events.DESCRIPTION, Events.DTSTART,
                        Events.DTEND}, null, null, null)) {
                    if (row == null || !row.moveToFirst() || !"Ручной заголовок".equals(row.getString(0))
                            || !"Ручное описание".equals(row.getString(1)) || row.getLong(2) != now - 4500
                            || row.getLong(3) != now - 2500)
                        throw new AssertionError("Delayed color overwrote a manual provider edit");
                }
            } finally {
                empty.select();
                try {
                    for (long entry : secondaryEntries) dao.deleteClosed(entry);
                    CalendarExport.drain(c);
                } finally {
                    prefs.edit().putLong("calendarId", primary).putString("calendarAccount", primaryAccount).commit();
                }
            }
        }
    }

    private static Category testCategory(JournalDao dao, String name, int rgb) {
        Category category = new Category();
        category.type = UUID.randomUUID().toString();
        category.name = name;
        category.calendarTitle = name;
        category.color = rgb;
        dao.saveCategory(category);
        return category;
    }

    private static void assertGoogleColor(ContentResolver resolver, Uri event, Integer colorId) {
        String key = colorId == null ? null : colorId.toString();
        try (Cursor row = resolver.query(event, new String[]{Events.EVENT_COLOR_KEY, Events.EVENT_COLOR}, null, null, null)) {
            if (row == null || !row.moveToFirst() || !Objects.equals(key, row.getString(0))
                    || (colorId != null && row.getInt(1) != EVENT_COLORS[colorId - 1]))
                throw new AssertionError("Expected Google event color " + key + " on " + event);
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
