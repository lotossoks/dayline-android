package app.dayline;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import static app.dayline.Ui.*;

final class Navigation {
    private static final String PERIOD = "statistics.period";
    private static final Set<Activity> homeScreens = Collections.newSetFromMap(new WeakHashMap<>());

    private Navigation() { }

    static Bundle statisticsPeriod(Activity activity) {
        return activity.getIntent().getBundleExtra(PERIOD);
    }

    static void rememberStatisticsPeriod(StatsActivity activity, Bundle period) {
        activity.getIntent().putExtra(PERIOD, period);
        // Returning to an existing Today tab with SINGLE_TOP retains its original Intent.
        for (Activity home : homeScreens) {
            if (home.getTaskId() == activity.getTaskId() && !home.isDestroyed() && !home.isFinishing()) {
                home.getIntent().putExtra(PERIOD, period);
            }
        }
    }

    static boolean isRoot(Activity activity) {
        return activity instanceof MainActivity || activity instanceof StatsActivity || activity instanceof SettingsActivity;
    }

    static LinearLayout bar(Activity activity) {
        if (activity instanceof MainActivity) homeScreens.add(activity);
        LinearLayout bar = row(activity);
        bar.setBackgroundColor(WHITE);
        pad(bar, 8, 4);
        tab(bar, activity, MainActivity.class, "Сегодня", R.drawable.ic_today);
        tab(bar, activity, StatsActivity.class, "Статистика", R.drawable.ic_statistics);
        tab(bar, activity, SettingsActivity.class, "Настройки", R.drawable.ic_settings);
        return bar;
    }

    private static void tab(LinearLayout bar, Activity activity, Class<?> screen, String title, int icon) {
        boolean selected = activity.getClass() == screen;
        TextView tab = text(activity, title, 12, selected ? GREEN : MUTED, selected);
        tab.setGravity(Gravity.CENTER);
        tab.setSelected(selected);
        tab.setContentDescription(title);
        tab.setMinHeight(dp(activity, 52));
        pad(tab, 2, 3);
        Drawable drawable = activity.getDrawable(icon).mutate();
        drawable.setTint(selected ? GREEN : MUTED);
        drawable.setBounds(0, 0, dp(activity, 21), dp(activity, 21));
        tab.setCompoundDrawables(null, drawable, null, null);
        tab.setCompoundDrawablePadding(dp(activity, 3));
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20216b58),
                bg(selected ? MINT : WHITE, 0, 12, activity), null));
        tab.setFocusable(true);
        tab.setOnClickListener(v -> {
            if (selected) return;
            Intent destination = new Intent(activity, screen)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            Bundle period = statisticsPeriod(activity);
            if (period != null) destination.putExtra(PERIOD, period);
            activity.startActivity(destination);
            if (!(activity instanceof MainActivity)) activity.finish();
        });
        weight(bar, tab);
    }
}
