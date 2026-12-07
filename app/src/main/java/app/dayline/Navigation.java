package app.dayline;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import static app.dayline.Ui.*;

final class Navigation {
    private Navigation() { }

    static boolean isRoot(Activity activity) {
        return activity instanceof MainActivity || activity instanceof StatsActivity || activity instanceof SettingsActivity;
    }

    static LinearLayout bar(Activity activity) {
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
            activity.startActivity(new Intent(activity, screen)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            if (!(activity instanceof MainActivity)) activity.finish();
        });
        weight(bar, tab);
    }
}
