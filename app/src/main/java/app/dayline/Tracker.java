package app.dayline;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Both launcher and app submit compare-and-switch commands to the same Room transaction. */
final class Tracker {
    static final String CHANGED = "app.dayline.JOURNAL_CHANGED";

    static boolean switchTo(Context context, String type, long expectedId, long now) {
        return switchFromWidget(context, type, expectedId, -1, now);
    }

    static synchronized boolean switchFromWidget(Context context, String type, long expectedId, long expectedLatestId, long now) {
        Context c = context.getApplicationContext();
        JournalDao dao = Journal.get(c).dao();
        Entry before = dao.active();
        if (!dao.switchTo(type, expectedId, expectedLatestId, now)) return false;
        // The local transaction has committed. A failed OS service must not report this tap as failed.
        if (before != null) dispatch(() -> SyncWork.calendar(c));
        dispatch(() -> notifyViews(c));
        dispatch(() -> Breaks.refresh(c));
        return true;
    }

    private static void dispatch(Runnable action) {
        try { action.run(); }
        catch (RuntimeException e) { Log.w("Dayline", "Could not refresh an Android service", e); }
    }

    static void afterHistoryChange(Context c) {
        dispatch(() -> SyncWork.calendar(c));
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
