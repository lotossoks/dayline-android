package app.dayline;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import static app.dayline.Ui.*;

/** A native settings row has one focus target for its label, value and action. */
final class SettingsRows {
    static LinearLayout section(LinearLayout parent, String title) {
        Context context = parent.getContext();
        add(parent, text(context, title, 15, GREEN, true), parent.getChildCount() == 0 ? 2 : 18);
        LinearLayout group = card(context);
        pad(group, 12, 4);
        add(parent, group, 6);
        return group;
    }

    static void link(LinearLayout group, String title, String detail, Integer color, Runnable action) {
        Context context = group.getContext();
        if (group.getChildCount() > 0) {
            View line = new View(context);
            line.setBackgroundColor(LINE);
            group.addView(line, new LinearLayout.LayoutParams(-1, dp(context, 1)));
        }
        LinearLayout item = row(context);
        pad(item, 4, 10);
        item.setMinimumHeight(dp(context, 52));
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20216b58), bg(WHITE, 0, 8, context), null));
        if (color != null) {
            View swatch = new View(context);
            swatch.setBackground(bg(color, LINE, 8, context));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(context, 16), dp(context, 16));
            size.setMarginEnd(dp(context, 12));
            item.addView(swatch, size);
        }
        LinearLayout labels = column(context);
        add(labels, text(context, title, 16, INK, true), 0);
        if (detail != null) add(labels, label(context, detail), 3);
        weight(item, labels);
        TextView arrow = text(context, "›", 23, MUTED, false);
        pad(arrow, 6, 0);
        item.addView(arrow);
        item.setContentDescription(title);
        if (detail != null) item.setTooltipText(detail);
        item.setFocusable(true);
        item.setOnClickListener(v -> action.run());
        if (detail == null) labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        add(group, item, 0);
    }
}
