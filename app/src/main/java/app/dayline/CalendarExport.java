package app.dayline;

import android.Manifest;
import android.accounts.Account;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.CalendarContract;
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

    private static final String SETUP = "Выберите доступный календарь Google в настройках.";
    private static final String OLD_TARGET = "Запись связана с другим календарём. Выберите его в настройках.";
    private static final String CONFLICT = "Не удалось подтвердить связь с событием. Проверьте календарь вручную.";
    private static final String MISSING = "Есть пропуски. Откройте «Сверку календаря» и выберите записи для восстановления.";
    private static final String RETRY = "Часть изменений осталась на телефоне. Повторим синхронизацию.";
    private final Context context;
    private final ContentResolver resolver;
    private final JournalDao dao;
    private final String source;
    private final List<Target> writable;
    private final Target selected;
    private final Map<String, Map<String, Integer>> palettes = new HashMap<>();
    private boolean waitingForPalette;

    private CalendarExport(Context c) throws Exception {
        if (!permitted(c)) throw new SyncWork.NeedsSetup("Разрешите доступ к календарю в настройках Dayline.");
        context = c;
        resolver = c.getContentResolver();
        dao = Journal.get(c).dao();
        writable = targets(c);
        SharedPreferences prefs = SyncWork.prefs(c);
        selected = target(prefs.getLong("calendarId", -1), prefs.getString("calendarAccount", ""));
        String install = prefs.getString("sourceId", null);
        if (install == null) {
            install = UUID.randomUUID().toString();
            if (!prefs.edit().putString("sourceId", install).commit()) throw new IOException("Ключ календаря не сохранён");
        }
        source = install;
    }

    private Target target(Long id, String account) {
        for (Target t : writable) if (id != null && id == t.id && t.account.equals(account)) return t;
        return null;
    }

    private void requireTarget() throws SyncWork.NeedsSetup {
        if (selected == null) throw new SyncWork.NeedsSetup(SETUP);
    }

    private boolean bound(Entry row) {
        return selected != null && row.calendarTarget != null && row.calendarTarget == selected.id
                && selected.account.equals(row.calendarAccount);
    }

    static synchronized boolean drain(Context c) {
        return !run(c, false).retry;
    }

    static synchronized String retryAll(Context c) {
        Status result = run(c, true);
        if (result.retry) SyncWork.retryLater(c);
        return result.message;
    }

    private static final class Status {
        boolean retry;
        String message;
        void problem(String text, boolean retryable) {
            if (message == null || (!retry && retryable)) message = text;
            retry |= retryable;
        }
    }

    private static Status run(Context c, boolean manual) {
        Status result = new Status();
        try {
            if (manual || Journal.get(c).dao().hasCalendarWork()) {
                Diagnostics.record(c, Diagnostics.CALENDAR_SYNC);
                CalendarExport export = new CalendarExport(c);
                export.process(result);
                if (manual) export.requireTarget();
                String sync = manual ? export.requestSync() : "";
                if (result.message == null) {
                    Diagnostics.record(c, Diagnostics.CALENDAR_SUCCESS);
                    if (manual) result.message = "Календарь телефона обновлён. " + sync;
                    if (export.waitingForPalette)
                        result.message = manual ? result.message + " Цвет добавим позже."
                                : "События записаны. Ждём палитру календаря и повторим окраску.";
                }
                result.retry |= export.waitingForPalette;
            }
        } catch (SyncWork.NeedsSetup e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_DENIED);
            result.problem(e.getMessage(), false);
        } catch (Exception e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
            result.problem(RETRY, true);
        }
        SyncWork.prefs(c).edit().putString("status_CALENDAR", result.message).apply();
        return result;
    }

    // Only the Android sync adapter can confirm delivery to Google. Never change its settings.
    private String requestSync() {
        try {
            ContentResolver.requestSync(new Account(selected.account, "com.google"), CalendarContract.AUTHORITY, Bundle.EMPTY);
            return "Синхронизация с Google запрошена.";
        } catch (RuntimeException e) {
            Diagnostics.record(context, Diagnostics.CALENDAR_ERROR);
            return "Проверьте синхронизацию Google в настройках Android.";
        }
    }

    private interface Operation { void run() throws Exception; }
    private static final class Missing extends Exception {}

    private void attempt(Status result, Operation operation) {
        try {
            operation.run();
        } catch (Missing e) {
            Diagnostics.record(context, Diagnostics.CALENDAR_MISSING);
            result.problem(MISSING, false);
        } catch (CalendarLinks.Conflict e) {
            Diagnostics.record(context, Diagnostics.CALENDAR_CONFLICT);
            result.problem(CONFLICT, false);
        } catch (SyncWork.NeedsSetup e) {
            Diagnostics.record(context, Diagnostics.CALENDAR_DENIED);
            result.problem(e.getMessage(), false);
        } catch (Exception e) {
            Diagnostics.record(context, Diagnostics.CALENDAR_ERROR);
            result.problem(RETRY, true);
        }
    }

    private void process(Status status) {
        for (Entry queued : dao.pendingCalendar()) {
            attempt(status, () -> {
                Entry row = dao.entry(queued.id);
                if (row != null && row.endTs != null && row.calendarPending == 1) publish(row, Mode.QUEUE);
            });
        }
        for (CalendarRemoval row : dao.removals()) {
            attempt(status, () -> {
                requireTarget();
                if (row.target != selected.id || !row.account.equals(selected.account)) throw new SyncWork.NeedsSetup(OLD_TARGET);
                String marker = CalendarLinks.marker(source, row.id);
                try {
                    Long existing = CalendarLinks.find(resolver, row.target, marker, row.remote);
                    if (existing != null) CalendarLinks.remove(resolver, existing, row.target, marker);
                } catch (CalendarLinks.Conflict conflict) {
                    // A reused ID must never become a future deletion of an unrelated row.
                    Diagnostics.record(context, Diagnostics.CALENDAR_CONFLICT);
                    status.problem(CONFLICT, false);
                }
                dao.finishRemoval(row.id);
            });
        }
        // Each pending color owns its destination, even after the user switches calendars.
        for (Entry row : dao.pendingCalendarColors()) {
            if (row.endTs == null || row.calendarPending == 1) continue;
            attempt(status, () -> {
                Target destination = target(row.calendarTarget, row.calendarAccount);
                if (destination == null) throw new SyncWork.NeedsSetup(OLD_TARGET);
                String key = colorKey(destination, row.calendarColorPending);
                if (key == null) return;
                String marker = CalendarLinks.marker(source, row.id);
                try {
                    Long existing = CalendarLinks.find(resolver, destination.id, marker, row.calendarEventId);
                    if (existing != null) {
                        ContentValues color = new ContentValues();
                        color.put(Events.EVENT_COLOR_KEY, key);
                        CalendarLinks.update(resolver, existing, destination.id, marker, color);
                    }
                } catch (CalendarLinks.Conflict conflict) {
                    Diagnostics.record(context, Diagnostics.CALENDAR_CONFLICT);
                    status.problem(CONFLICT, false);
                }
                dao.finishCalendarColor(row.id, row.type, row.calendarColorPending);
            });
        }
    }

    private String colorKey(Target target, int requested) {
        Map<String,Integer> colors = palettes.computeIfAbsent(target.account, account -> {
            try {
                return palette(context, target);
            } catch (RuntimeException unavailable) {
                // Coloring is optional. The event itself must still reach the provider.
                return Collections.emptyMap();
            }
        });
        String key = CalendarPalette.providerKey(requested, colors);
        if (key == null && !waitingForPalette) {
            Diagnostics.record(context, Diagnostics.CALENDAR_PALETTE);
            waitingForPalette = true;
        }
        return key;
    }

    // Only an explicit user action can create another provider row for a previously published entry.
    private enum Mode { QUEUE, RETRY, RESTORE }

    private boolean publish(Entry row, Mode mode) throws Exception {
        requireTarget();
        if (row.calendarTarget == null && row.calendarEventId == null && row.calendarPending == 1) {
            if (dao.bindCalendar(row.id, selected.id, selected.account) == 0) throw new IOException("Запись изменилась");
        } else if (!bound(row)) throw new SyncWork.NeedsSetup(OLD_TARGET);
        String marker = CalendarLinks.marker(source, row.id);
        Long existing = CalendarLinks.find(resolver, selected.id, marker, row.calendarEventId);
        if (existing == null && row.calendarEventId != null && mode == Mode.QUEUE) throw new Missing();
        if (existing != null && mode == Mode.RESTORE) return false;
        ContentValues values = new ContentValues();
        values.put(Events.CUSTOM_APP_PACKAGE, "app.dayline");
        values.put(Events.CUSTOM_APP_URI, marker);
        if (existing != null && row.calendarPending == 0) {
            // Nudge only our app metadata. Google may own edits to every visible field.
            CalendarLinks.update(resolver, existing, selected.id, marker, values);
            if (!existing.equals(row.calendarEventId)) dao.rebindCalendarEvent(row.id, row.calendarEventId, existing);
            return true;
        }
        Category category = dao.category(row.type);
        Integer requested = row.calendarColorPending;
        if (requested == null && (existing == null || row.calendarEventId == null)) requested = category.color;
        String key = requested == null ? null : colorKey(selected, requested);
        String title = category.calendarTitle == null ? category.name : category.calendarTitle;
        values.put(Events.TITLE, row.subcategoryName == null ? title : title + " · " + row.subcategoryName);
        values.put(Events.DESCRIPTION, row.comment);
        values.put(Events.DTSTART, row.startTs);
        values.put(Events.DTEND, row.endTs);
        values.put(Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
        if (key != null) values.put(Events.EVENT_COLOR_KEY, key);
        if (existing != null) {
            CalendarLinks.update(resolver, existing, selected.id, marker, values);
        } else {
            values.put(Events.CALENDAR_ID, selected.id);
            Uri uri = resolver.insert(Events.CONTENT_URI, values);
            if (uri == null) throw new IOException("Запись события не подтверждена");
            existing = ContentUris.parseId(uri);
        }
        dao.acknowledgeExport(row, existing, requested, requested != null && key == null);
        return true;
    }

    static synchronized String retryEntry(Context c, long entryId) {
        Diagnostics.record(c, Diagnostics.CALENDAR_RETRY);
        try {
            CalendarExport export = new CalendarExport(c);
            Entry row = export.dao.entry(entryId);
            if (row == null || row.endTs == null || (row.calendarEventId == null && row.calendarPending == 0))
                return "Повтор доступен для завершённых записей, отправленных в календарь или ожидающих отправки.";
            export.publish(row, Mode.RETRY);
            Diagnostics.record(c, Diagnostics.CALENDAR_SUCCESS);
            if (export.waitingForPalette) SyncWork.retryLater(c);
            return "Запись передана календарю телефона. " + export.requestSync();
        } catch (SyncWork.NeedsSetup e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_DENIED);
            return e.getMessage();
        } catch (CalendarLinks.Conflict e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_CONFLICT);
            return CONFLICT;
        } catch (Exception e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
            return "Календарь не подтвердил запись. Попробуйте ещё раз.";
        }
    }

    record Review(Target target, int checked, List<Entry> missing, List<Entry> conflicts, Map<String, String> titles) {}

    static synchronized Review review(Context c, long from) throws Exception {
        Diagnostics.record(c, Diagnostics.CALENDAR_CHECK);
        try {
            CalendarExport export = new CalendarExport(c);
            export.requireTarget();
            Target calendar = export.selected;
            List<Entry> entries = export.dao.publishedCalendar(calendar.id, calendar.account, from);
            List<Entry> missing = new ArrayList<>(), conflicts = new ArrayList<>();
            for (int i = 0; i < entries.size(); i += 100) {
                List<Entry> batch = entries.subList(i, Math.min(i + 100, entries.size()));
                CalendarLinks links = CalendarLinks.batch(export.resolver, export.source, batch);
                for (Entry row : batch) {
                    try {
                        if (links.find(calendar.id, CalendarLinks.marker(export.source, row.id), row.calendarEventId) == null)
                            missing.add(row);
                    } catch (CalendarLinks.Conflict conflict) {
                        conflicts.add(row);
                    }
                }
            }
            if (!missing.isEmpty()) Diagnostics.record(c, Diagnostics.CALENDAR_MISSING);
            if (!conflicts.isEmpty()) Diagnostics.record(c, Diagnostics.CALENDAR_CONFLICT);
            Map<String, String> titles = new HashMap<>();
            for (Category category : export.dao.allCategories()) titles.put(category.type, category.name);
            return new Review(calendar, entries.size(), missing, conflicts, titles);
        } catch (SyncWork.NeedsSetup e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_DENIED);
            throw e;
        } catch (Exception e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
            throw e;
        }
    }

    static synchronized String restore(Context c, Review review, Set<Long> chosen) throws Exception {
        CalendarExport export = new CalendarExport(c);
        export.requireTarget();
        if (export.selected.id != review.target.id || !export.selected.account.equals(review.target.account))
            throw new SyncWork.NeedsSetup("Календарь изменился. Повторите сверку.");
        Diagnostics.record(c, Diagnostics.CALENDAR_RESTORE);
        int restored = 0;
        Status result = new Status();
        for (Entry checked : review.missing) {
            if (!chosen.contains(checked.id)) continue;
            try {
                Entry row = export.dao.entry(checked.id);
                if (row == null || row.endTs == null || !export.bound(row)
                        || !checked.calendarEventId.equals(row.calendarEventId)) continue;
                if (export.publish(row, Mode.RESTORE)) restored++;
            } catch (CalendarLinks.Conflict conflict) {
                Diagnostics.record(c, Diagnostics.CALENDAR_CONFLICT);
                result.problem(CONFLICT, false);
            } catch (Exception e) {
                Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
                result.problem("Проверьте оставшиеся записи и повторите восстановление.", false);
            }
        }
        if (restored > 0) Diagnostics.record(c, Diagnostics.CALENDAR_SUCCESS);
        String message = "Восстановлено в календаре телефона " + restored + " из " + chosen.size() + ".";
        if (export.waitingForPalette) SyncWork.retryLater(c);
        if (restored > 0) message += " " + export.requestSync();
        return result.message == null ? message : message + " " + result.message;
    }
}
