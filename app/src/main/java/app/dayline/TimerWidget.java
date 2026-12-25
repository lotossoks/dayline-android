package app.dayline;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TimerWidget extends AppWidgetProvider {
    static final int MIN_CATEGORIES = 4;
    static final int MAX_CATEGORIES = 6;
    static final String RECONFIGURE = "app.dayline.widget.RECONFIGURE";
    private static final String CONTROL = "app.dayline.widget.CONTROL";
    private static final String TYPE = "categoryType";
    private static final String ACTIVE_ID = "activeId";
    private static final String REVISION = "latestId";
    private static final String TAG = "DaylineWidget";
    private static final String[] DEFAULT_TYPES = {"sleep", "break", "move", "work"};
    private static final int[] CONTROLS = {
            R.id.widget_category_1, R.id.widget_category_2, R.id.widget_category_3,
            R.id.widget_category_4, R.id.widget_category_5, R.id.widget_category_6
    };
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("timer_widgets", Context.MODE_PRIVATE);
    }

    private static String key(int id) {
        return "categories_" + id;
    }

    static Class<? extends TimerWidget> provider(Context context, int id) {
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null;
        AppWidgetProviderInfo info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id);
        if (info == null) return null;
        if (new ComponentName(context, TimerWidget.class).equals(info.provider)) return TimerWidget.class;
        if (new ComponentName(context, CompactTimerWidget.class).equals(info.provider)) return CompactTimerWidget.class;
        return null;
    }

    // Widget categories are selected by hand per instance. Their positions stay stable
    // and the widget can render offline without maintaining a frequency ranking.
    static Set<String> selectedTypes(Context context, int id, List<Category> categories, boolean compact) {
        int minimum = compact ? 1 : MIN_CATEGORIES;
        Set<String> saved = settings(context).getStringSet(key(id), null);
        Set<String> selected = new LinkedHashSet<>();
        if (saved != null) {
            for (Category category : categories) {
                if (saved.contains(category.type) && selected.size() < MAX_CATEGORIES) {
                    selected.add(category.type);
                }
            }
        }
        if (compact && selected.isEmpty() && findCategory(categories, Category.WORK) != null) selected.add(Category.WORK);
        for (String type : DEFAULT_TYPES) {
            if (selected.size() >= minimum) break;
            if (findCategory(categories, type) != null) selected.add(type);
        }
        for (Category category : categories) {
            if (selected.size() >= minimum) break;
            selected.add(category.type);
        }
        return selected;
    }

    static void saveSelection(Context context, int id, Set<String> types) {
        settings(context).edit().putStringSet(key(id), new HashSet<>(types))
                .remove("group_" + id).remove("page_" + id).apply();
        Context app = context.getApplicationContext();
        enqueue(() -> render(app, new int[]{id}), null);
    }

    static void updateAll(Context context) {
        Context app = context.getApplicationContext();
        enqueue(() -> renderAll(app), null);
    }

    private static void renderAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] full = manager.getAppWidgetIds(new ComponentName(context, TimerWidget.class));
        int[] compact = manager.getAppWidgetIds(new ComponentName(context, CompactTimerWidget.class));
        int[] ids = java.util.Arrays.copyOf(full, full.length + compact.length);
        System.arraycopy(compact, 0, ids, full.length, compact.length);
        render(context, ids);
    }

    private static void render(Context context, int[] ids) {
        if (ids.length == 0) return;
        Journal journal = Journal.get(context);
        WidgetState state = journal.runInTransaction(() -> {
            JournalDao dao = journal.dao();
            return new WidgetState(dao.categories(), dao.activeForegrounds(), dao.foregroundRevision(), new HashSet<>(dao.typesWithSubcategories()));
        });
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        for (int id : ids) {
            Class<? extends TimerWidget> provider = provider(context, id);
            if (provider == null) continue;
            boolean compact = provider == CompactTimerWidget.class;
            Set<String> selected = selectedTypes(context, id, state.categories, compact);
            List<Category> shown = new ArrayList<>();
            for (Category category : state.categories) {
                if (selected.contains(category.type)) shown.add(category);
            }
            RemoteViews widget = compact
                    ? CompactTimerWidget.views(context, id, state, shown, manager.getAppWidgetOptions(id))
                    : views(context, id, state, shown);
            manager.updateAppWidget(id, widget);
        }
    }

    private static RemoteViews views(Context context, int id, WidgetState state, List<Category> shown) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_timers);
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        views.setOnClickPendingIntent(R.id.widget_title, PendingIntent.getActivity(context, id, open, flags));

        Intent setup = new Intent(context, WidgetConfigActivity.class).setAction(RECONFIGURE)
                .setData(widgetUri(id).appendPath("configure").build())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        views.setOnClickPendingIntent(R.id.widget_settings, PendingIntent.getActivity(context, id, setup, flags));

        Entry active = state.active.size() == 1 ? state.active.get(0) : null;
        String status = context.getString(R.string.widget_idle);
        if (active != null) {
            Category category = findCategory(state.categories, active.type);
            String name = category == null ? active.type : category.name;
            if (active.subcategoryName != null) name += " · " + active.subcategoryName;
            status = context.getString(R.string.widget_active, name);
        } else if (state.active.size() > 1) {
            status = context.getString(R.string.widget_active_count, state.active.size());
        }
        views.setTextViewText(R.id.widget_status, status);
        views.setViewVisibility(R.id.widget_clock, active == null ? View.GONE : View.VISIBLE);
        long age = active == null ? 0 : Math.max(0, System.currentTimeMillis() - active.startTs);
        views.setChronometer(R.id.widget_clock, SystemClock.elapsedRealtime() - age, null, active != null);

        views.setViewVisibility(R.id.widget_first_row, shown.isEmpty() ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_second_row, shown.size() < 3 ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_third_row, shown.size() < 5 ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_empty, shown.isEmpty() ? View.VISIBLE : View.GONE);
        for (int i = 0; i < CONTROLS.length; i++) {
            int control = CONTROLS[i];
            if (i >= shown.size()) {
                views.setViewVisibility(control, View.INVISIBLE);
                views.setOnClickPendingIntent(control, null);
                continue;
            }
            views.setViewVisibility(control, View.VISIBLE);
            bindButton(context, views, control, id, shown.get(i), state, false);
        }
        return views;
    }

    static void bindButton(Context context, RemoteViews views, int control, int id, Category category,
                           WidgetState state, boolean compact) {
        Entry active = null;
        int count = 0;
        for (Entry entry : state.active) {
            if (entry.type.equals(category.type)) {
                active = entry;
                count++;
            }
        }
        boolean running = count > 0;
        boolean pickSubject = state.typesWithSubcategories.contains(category.type)
                || count > 1 || (active != null && active.subcategoryId != null);
        String name = category.name;
        if (count > 1) name += " · " + count;
        else if (active != null && active.subcategoryName != null) name += " · " + active.subcategoryName;
        int label = running ? R.string.widget_stop_label : R.string.widget_start_label;
        int description = running ? R.string.widget_stop : R.string.widget_start;
        if (pickSubject) {
            label = R.string.widget_subject_label;
            description = R.string.widget_subject;
        }
        views.setTextViewText(control, compact ? name : context.getString(label, name));
        views.setContentDescription(control, context.getString(description, name));
        views.setTextColor(control, running ? Ui.WHITE : Ui.GREEN);
        views.setInt(control, "setBackgroundResource", running ? R.drawable.widget_stop : R.drawable.widget_play);
        long activeId = active == null ? 0 : active.id;
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        if (pickSubject) {
            Intent choose = SubcategoryPicker.intent(context, category.type, -1, state.revision)
                    .putExtra("fromWidget", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            views.setOnClickPendingIntent(control, PendingIntent.getActivity(context, id, choose, flags));
            return;
        }
        Intent tap = new Intent(context, compact ? CompactTimerWidget.class : TimerWidget.class).setAction(CONTROL)
                .setData(widgetUri(id).appendPath(category.type).appendPath(Long.toString(activeId))
                        .appendPath(Long.toString(state.revision)).build())
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(TYPE, category.type)
                .putExtra(ACTIVE_ID, activeId)
                .putExtra(REVISION, state.revision);
        views.setOnClickPendingIntent(control, PendingIntent.getBroadcast(context, id, tap, flags));
    }

    private static Uri.Builder widgetUri(int id) {
        return new Uri.Builder().scheme("dayline").authority("widget").appendPath(Integer.toString(id));
    }

    private static Category findCategory(List<Category> categories, String type) {
        for (Category category : categories) {
            if (category.type.equals(type)) return category;
        }
        return null;
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        Context app = context.getApplicationContext();
        if (CONTROL.equals(action)) {
            long now = System.currentTimeMillis();
            int id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
            String type = intent.getStringExtra(TYPE);
            long activeId = intent.getLongExtra(ACTIVE_ID, -1);
            long revision = intent.getLongExtra(REVISION, -1);
            if (type == null || activeId < 0 || revision < 0) return;
            enqueue(() -> {
                Diagnostics.record(app, Diagnostics.WIDGET_TAP);
                if (provider(app, id) != getClass()) {
                    Diagnostics.record(app, Diagnostics.WIDGET_STALE);
                    return;
                }
                JournalDao dao = Journal.get(app).dao();
                List<Category> categories = dao.categories();
                if (selectedTypes(app, id, categories, getClass() == CompactTimerWidget.class).contains(type)
                        && dao.subcategories(type).isEmpty()) {
                    Tracker.switchFromWidget(app, type, activeId, revision, now);
                } else Diagnostics.record(app, Diagnostics.WIDGET_STALE);
                // Also refresh stale taps when a launcher kept an older set of views.
                render(app, new int[]{id});
            }, goAsync());
            return;
        }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            enqueue(() -> renderAll(app), goAsync());
            return;
        }
        super.onReceive(context, intent);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        Context app = context.getApplicationContext();
        enqueue(() -> render(app, ids), goAsync());
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        Context app = context.getApplicationContext();
        enqueue(() -> render(app, new int[]{id}), goAsync());
    }

    @Override public void onDeleted(Context context, int[] ids) {
        SharedPreferences.Editor edit = settings(context).edit();
        for (int id : ids) edit.remove(key(id)).remove("group_" + id).remove("page_" + id);
        edit.apply();
    }

    @Override public void onRestored(Context context, int[] oldIds, int[] newIds) {
        SharedPreferences prefs = settings(context);
        SharedPreferences.Editor edit = prefs.edit();
        for (int id : oldIds) edit.remove(key(id)).remove("group_" + id).remove("page_" + id);
        for (int i = 0; i < oldIds.length; i++) {
            Set<String> saved = prefs.getStringSet(key(oldIds[i]), null);
            if (saved != null) edit.putStringSet(key(newIds[i]), new HashSet<>(saved));
        }
        edit.apply();
    }

    private static void enqueue(Runnable work, PendingResult result) {
        WORK.execute(() -> {
            try {
                work.run();
            } catch (RuntimeException error) {
                Log.w(TAG, "Widget update failed", error);
            } finally {
                if (result != null) result.finish();
            }
        });
    }

    static final class WidgetState {
        final List<Category> categories;
        final List<Entry> active;
        final long revision;
        final Set<String> typesWithSubcategories;

        WidgetState(List<Category> categories, List<Entry> active, long revision, Set<String> typesWithSubcategories) {
            this.categories = categories;
            this.active = active;
            this.revision = revision;
            this.typesWithSubcategories = typesWithSubcategories;
        }
    }
}
