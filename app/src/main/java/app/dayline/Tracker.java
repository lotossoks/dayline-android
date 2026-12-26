package app.dayline;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Launcher, app and notification commands share the same transactional timer checks. */
final class Tracker {
    static final String CHANGED = "app.dayline.JOURNAL_CHANGED";

    static boolean switchTo(Context context, String type, long expectedId, long now) {
        return switchFromWidget(context, type, expectedId, -1, now);
    }

    static synchronized boolean switchFromWidget(Context context, String type, long expectedId, long expectedRevision, long now) {
        return change(context, type, null, false, expectedId, expectedRevision, now);
    }

    static synchronized boolean selectSubject(Context context, String type, long subject, long expectedId, long expectedRevision, long now) {
        return change(context, type, subject, true, expectedId, expectedRevision, now);
    }

    private static boolean change(Context context, String type, Long subject, boolean selected, long expectedId, long expectedRevision, long now) {
        Context c = context.getApplicationContext();
        JournalDao dao = Journal.get(c).dao();
        boolean changed = dao.switchTimer(type, subject, selected, expectedId, expectedRevision, now,
                expectedId > 0 ? calendarSelection(c) : null);
        dispatch(() -> {
            boolean widget = context instanceof SubcategoryPicker
                    ? Diagnostics.widgetPicker(context) : expectedRevision >= 0;
            if (!changed) Diagnostics.record(c, widget ? Diagnostics.WIDGET_STALE : Diagnostics.TIMER_STALE);
            else if (widget) Diagnostics.record(c, expectedId > 0 ? Diagnostics.WIDGET_STOP : Diagnostics.WIDGET_START);
            else Diagnostics.record(c, expectedId > 0 ? Diagnostics.TIMER_STOP : Diagnostics.TIMER_START);
            if (changed && expectedId > 0) recordMerge(c, expectedId);
        });
        if (!changed) return false;
        // The local transaction has committed. A failed OS service must not report this tap as failed.
        if (expectedId > 0) dispatch(() -> SyncWork.calendar(c));
        dispatch(() -> notifyViews(c));
        dispatch(() -> Breaks.refresh(c));
        return true;
    }

    static JournalDao.CalendarSelection calendarSelection(Context context) {
        var prefs = SyncWork.prefs(context);
        return new JournalDao.CalendarSelection(prefs.getLong("calendarId", -1), prefs.getString("calendarAccount", ""));
    }

    static void recordMerge(Context context, long stoppedId) {
        if (Diagnostics.enabled(context) && Journal.get(context).dao().entry(stoppedId) == null)
            Diagnostics.record(context, Diagnostics.ENTRY_MERGE);
    }

    private static void dispatch(Runnable action) {
        try { action.run(); }
        catch (RuntimeException e) { Log.w("Dayline", "Could not refresh an Android service", e); }
    }

    static void afterHistoryChange(Context c) {
        dispatch(() -> SyncWork.calendar(c));
        afterTimerEdit(c);
    }

    static void afterTimerEdit(Context c) {
        dispatch(() -> notifyViews(c));
        dispatch(() -> Breaks.refresh(c));
    }

    static void afterRestore(Context c) {
        SyncWork.prefs(c).edit().remove("sourceId").commit();
        var shown = c.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
        var edit = shown.edit();
        for (String key : shown.getAll().keySet()) if (key.startsWith("offeredDraft.")) edit.remove(key);
        edit.apply();
        dispatch(() -> notifyViews(c));
        dispatch(() -> Breaks.refresh(c));
    }

    static void notifyViews(Context c) {
        c.sendBroadcast(new Intent(CHANGED).setPackage(c.getPackageName()), "app.dayline.INTERNAL");
        TimerWidget.updateAll(c);
    }
}
