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
import java.time.LocalDate;
import java.time.ZoneId;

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
    private final Set<String> changedAccounts = new LinkedHashSet<>();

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
        return !run(c, false, false).retry;
    }

    static synchronized String retryAll(Context c) {
        return retryAll(c, false);
    }

    static synchronized String retryAll(Context c, boolean allHistory) {
        Status result = run(c, true, allHistory);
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

    private static Status run(Context c, boolean manual, boolean allHistory) {
        Status result = new Status();
        try {
            if (manual || Journal.get(c).dao().hasCalendarWork()) {
                Diagnostics.record(c, Diagnostics.CALENDAR_SYNC);
                CalendarExport export = new CalendarExport(c);
                export.process(result);
                Review recent = null;
                if (manual) {
                    export.requireTarget();
                    try {
                        recent = export.inspect(allHistory ? 0 : recentStart(), true);
                    } catch (Exception unavailable) {
                        Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
                        result.problem("Не удалось проверить очередь Android. Откройте сверку календаря.", false);
                    }
                }
                boolean submitted = export.submitChanges(manual);
                if (result.message == null) {
                    Diagnostics.record(c, Diagnostics.CALENDAR_LOCAL_DONE);
                    if (!submitted) result.message = SYNC_FAILED;
                    else if (manual) {
                        result.message = "Календарь телефона проверен. " + SYNC_REQUESTED;
                        if (recent != null && !recent.waiting.isEmpty())
                            result.message += " Ожидают синхронизации " + (allHistory ? "за всё время" : "за 7 дней")
                                    + " — " + recent.waiting.size() + ".";
                        if (recent != null && (!recent.missing.isEmpty() || !recent.conflicts.isEmpty()
                                || !recent.different.isEmpty()))
                            result.message += " Есть расхождения. Откройте сверку.";
                    }
                    if (export.waitingForPalette)
                        result.message = result.message == null ? "События записаны. Ждём палитру календаря и повторим окраску."
                                : result.message + " Цвет добавим позже.";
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

    private static final String SYNC_REQUESTED = "Запрошена синхронизация с Google.";
    private static final String SYNC_FAILED = "Не удалось запросить синхронизацию Google. Проверьте настройки Android.";

    // One account request flushes the adapter's backlog, including other pending events.
    // Only explicit user actions may override Android's normal scheduling and backoff.
    static Bundle syncOptions(boolean manual) {
        Bundle extras = new Bundle();
        if (manual) {
            extras.putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true);
            extras.putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true);
        }
        return extras;
    }

    private boolean requestSync(String account, boolean manual) {
        try {
            ContentResolver.requestSync(new Account(account, "com.google"), CalendarContract.AUTHORITY, syncOptions(manual));
            Diagnostics.record(context, manual ? Diagnostics.SYNC_MANUAL : Diagnostics.SYNC_AUTO);
            return true;
        } catch (RuntimeException e) {
            Diagnostics.record(context, Diagnostics.SYNC_FAILED);
            return false;
        }
    }

    private boolean submitChanges(boolean manual) {
        if (manual) changedAccounts.add(selected.account);
        boolean ok = true;
        for (String account : changedAccounts) {
            ok &= requestSync(account, manual && account.equals(selected.account));
        }
        if (!changedAccounts.isEmpty()) SyncWork.checkDeliveryLater(context);
        return ok;
    }

    static long recentStart() {
        ZoneId zone = ZoneId.systemDefault();
        return LocalDate.now(zone).minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    // WorkManager may start after the user has switched accounts. Inspect only the current
    // calendar, and never recreate absent events or overwrite corrections made in Google.
    static synchronized boolean checkDelivery(Context c, boolean refreshRows) {
        if (!permitted(c) || !SyncWork.prefs(c).contains("calendarId")) return true;
        try {
            CalendarExport export = new CalendarExport(c);
            if (export.selected == null) return true;
            Review recent = export.inspect(recentStart(), refreshRows);
            if (recent.waiting.isEmpty()) return true;
            Diagnostics.record(c, Diagnostics.SYNC_WAITING);
            export.requestSync(export.selected.account, false);
            return false;
        } catch (Exception e) {
            Diagnostics.record(c, Diagnostics.CALENDAR_ERROR);
            return false;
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
                    if (existing != null) {
                        CalendarLinks.remove(resolver, existing, row.target, marker);
                        changedAccounts.add(row.account);
                    }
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
                        changedAccounts.add(destination.account);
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
        // A confirmed single-entry resend follows the exact same path as saving an edit.
        Category category = dao.category(row.type);
        Integer requested = row.calendarColorPending;
        if (requested == null && (existing == null || row.calendarEventId == null)) requested = category.color;
        String key = requested == null ? null : colorKey(selected, requested);
        values.put(Events.TITLE, eventTitle(category, row));
        values.put(Events.DESCRIPTION, row.comment);
        values.put(Events.DTSTART, row.startTs);
        values.put(Events.DTEND, row.endTs);
        values.put(Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
        if (key != null) values.put(Events.EVENT_COLOR_KEY, key);
        if (existing != null) {
            CalendarLinks.update(resolver, existing, selected.id, marker, values);
            Diagnostics.record(context, Diagnostics.CALENDAR_UPDATE);
        } else {
            values.put(Events.CALENDAR_ID, selected.id);
            Uri uri = resolver.insert(Events.CONTENT_URI, values);
            if (uri == null) throw new IOException("Запись события не подтверждена");
            existing = ContentUris.parseId(uri);
            Diagnostics.record(context, Diagnostics.CALENDAR_INSERT);
        }
        changedAccounts.add(selected.account);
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
            if (export.waitingForPalette) SyncWork.retryLater(c);
            return export.submitChanges(true) ? "На телефоне сохранено. " + SYNC_REQUESTED : SYNC_FAILED;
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

    private static String eventTitle(Category category, Entry row) {
        String title = category.calendarTitle == null ? category.name : category.calendarTitle;
        return row.subcategoryName == null ? title : title + " · " + row.subcategoryName;
    }

    record Review(Target target, int checked, List<Entry> missing, List<Entry> conflicts, Map<String, String> titles,
                  List<Entry> waiting, List<Entry> different, int withoutSyncId, int unknown) {}

    private Review inspect(long from, boolean refreshRows) throws Exception {
        requireTarget();
        List<Entry> entries = dao.publishedCalendar(selected.id, selected.account, from);
        Map<String, Category> categories = new HashMap<>();
        Map<String, String> titles = new HashMap<>();
        for (Category category : dao.allCategories()) {
            categories.put(category.type, category);
            titles.put(category.type, category.name);
        }
        List<Entry> missing = new ArrayList<>(), conflicts = new ArrayList<>();
        List<Entry> waiting = new ArrayList<>(), different = new ArrayList<>();
        int withoutSyncId = 0, unknown = 0;
        for (int i = 0; i < entries.size(); i += 100) {
            List<Entry> batch = entries.subList(i, Math.min(i + 100, entries.size()));
            CalendarLinks links = CalendarLinks.batch(resolver, source, batch);
            for (Entry row : batch) {
                String marker = CalendarLinks.marker(source, row.id);
                try {
                    Long id = links.find(selected.id, marker, row.calendarEventId);
                    if (id == null) { missing.add(row); continue; }
                    CalendarLinks.Details details = links.details(id);
                    if (details == null) { unknown++; continue; }
                    boolean matches = details.matches(row, eventTitle(categories.get(row.type), row));
                    if (!matches) different.add(row);
                    if (details.noSyncId()) withoutSyncId++;
                    if (details.waiting()) {
                        waiting.add(row);
                        if (refreshRows && matches && row.calendarPending == 0) {
                            try {
                                if (CalendarLinks.requeue(resolver, id, selected.id, marker, row))
                                    Diagnostics.record(context, Diagnostics.CALENDAR_REQUEUE);
                            } catch (RuntimeException unavailable) {
                                // Other rows and the account-wide sync request are still useful.
                                Diagnostics.record(context, Diagnostics.CALENDAR_ERROR);
                            }
                        }
                    }
                } catch (CalendarLinks.Conflict conflict) {
                    conflicts.add(row);
                }
            }
        }
        return new Review(selected, entries.size(), missing, conflicts, titles, waiting, different, withoutSyncId, unknown);
    }

    static synchronized String entryStatus(Context c, long id) throws Exception {
        CalendarExport export = new CalendarExport(c);
        export.requireTarget();
        Entry row = export.dao.entry(id);
        if (row == null || row.endTs == null) return "Запись изменилась";
        if (row.calendarTarget != null && !export.bound(row)) return OLD_TARGET;
        if (row.calendarEventId == null) return "В очереди Dayline";
        CalendarLinks links = CalendarLinks.batch(export.resolver, export.source, Collections.singletonList(row));
        try {
            Long remote = links.find(export.selected.id, CalendarLinks.marker(export.source, id), row.calendarEventId);
            if (remote == null) return "События нет в календаре телефона";
            if (row.calendarPending == 1) return "Изменения в очереди Dayline";
            CalendarLinks.Details details = links.details(remote);
            if (details == null) return "Состояние синхронизации недоступно";
            if (!details.matches(row, eventTitle(export.dao.category(row.type), row)))
                return "Время, название или описание в календаре отличается от журнала";
            return details.waiting() ? "На телефоне · ждёт синхронизации Google"
                    : "В календаре телефона · нет ожидающих изменений";
        } catch (CalendarLinks.Conflict conflict) {
            return CONFLICT;
        }
    }

    static synchronized Review deliverySnapshot(Context c) throws Exception {
        return new CalendarExport(c).inspect(recentStart(), false);
    }

    static synchronized Review review(Context c, long from) throws Exception {
        Diagnostics.record(c, Diagnostics.CALENDAR_CHECK);
        try {
            Review result = new CalendarExport(c).inspect(from, false);
            if (!result.missing.isEmpty()) Diagnostics.record(c, Diagnostics.CALENDAR_MISSING);
            if (!result.conflicts.isEmpty()) Diagnostics.record(c, Diagnostics.CALENDAR_CONFLICT);
            if (!result.waiting.isEmpty()) Diagnostics.record(c, Diagnostics.SYNC_WAITING);
            if (!result.different.isEmpty()) Diagnostics.record(c, Diagnostics.CALENDAR_DIFFERENT);
            return result;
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
        String message = "Восстановлено в календаре телефона " + restored + " из " + chosen.size() + ".";
        if (export.waitingForPalette) SyncWork.retryLater(c);
        if (restored > 0) message += " " + (export.submitChanges(true) ? SYNC_REQUESTED : SYNC_FAILED);
        return result.message == null ? message : message + " " + result.message;
    }
}
