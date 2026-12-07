package app.dayline;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.widget.RemoteViews;

import app.dayline.core.WidgetGrid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CompactTimerWidget extends TimerWidget {
    static RemoteViews views(Context context, int id, WidgetState state, List<Category> shown, Bundle options) {
        if (Build.VERSION.SDK_INT >= 31) {
            List<SizeF> sizes = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            if (sizes != null && !sizes.isEmpty() && sizes.size() <= 16) {
                Map<SizeF, RemoteViews> layouts = new LinkedHashMap<>();
                for (SizeF size : sizes) {
                    layouts.put(size, grid(context, id, state, shown, size.getWidth(), size.getHeight()));
                }
                return new RemoteViews(layouts);
            }
        }
        // Older launchers supply the narrowest/widest and shortest/tallest dimensions
        // across rotations. The launcher picks the appropriate orientation at display time.
        int minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 48);
        int minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 48);
        int maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, minWidth);
        int maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minHeight);
        return new RemoteViews(grid(context, id, state, shown, maxWidth, minHeight),
                grid(context, id, state, shown, minWidth, maxHeight));
    }

    private static RemoteViews grid(Context context, int id, WidgetState state, List<Category> shown,
                                    float width, float height) {
        String pkg = context.getPackageName();
        RemoteViews grid = new RemoteViews(pkg, R.layout.widget_compact);
        grid.removeAllViews(R.id.compact_grid);
        if (shown.isEmpty()) {
            RemoteViews row = new RemoteViews(pkg, R.layout.widget_compact_row);
            RemoteViews empty = new RemoteViews(pkg, R.layout.widget_compact_button);
            empty.setTextViewText(R.id.compact_button, "Категории");
            android.content.Intent settings = new android.content.Intent(context, SettingsActivity.class);
            empty.setOnClickPendingIntent(R.id.compact_button, android.app.PendingIntent.getActivity(
                    context, id, settings, android.app.PendingIntent.FLAG_IMMUTABLE));
            row.addView(R.id.compact_row, empty);
            grid.addView(R.id.compact_grid, row);
            return grid;
        }
        int columns = WidgetGrid.columns(shown.size(), width, height);
        for (int start = 0; start < shown.size(); start += columns) {
            RemoteViews row = new RemoteViews(pkg, R.layout.widget_compact_row);
            for (int i = start; i < Math.min(start + columns, shown.size()); i++) {
                RemoteViews button = new RemoteViews(pkg, R.layout.widget_compact_button);
                bindButton(context, button, R.id.compact_button, id, shown.get(i), state, true);
                row.addView(R.id.compact_row, button);
            }
            for (int i = shown.size() - start; i < columns; i++) {
                RemoteViews empty = new RemoteViews(pkg, R.layout.widget_compact_button);
                empty.setViewVisibility(R.id.compact_button, android.view.View.INVISIBLE);
                row.addView(R.id.compact_row, empty);
            }
            grid.addView(R.id.compact_grid, row);
        }
        return grid;
    }
}
