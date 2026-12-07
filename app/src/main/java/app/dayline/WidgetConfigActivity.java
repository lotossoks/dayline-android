package app.dayline;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.dayline.Ui.*;

public final class WidgetConfigActivity extends Activity {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    private int widgetId;
    private boolean hostConfiguration;
    private boolean compact;
    private int minimum;
    private boolean hasSelection;
    private final Set<String> selected = new LinkedHashSet<>();
    private final Map<String, CheckBox> choices = new LinkedHashMap<>();
    private LinearLayout list;
    private TextView save;
    private TextView count, instructions;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String action = getIntent().getAction();
        hostConfiguration = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE.equals(action);
        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (hostConfiguration) setResult(RESULT_CANCELED, resultIntent());
        Class<? extends TimerWidget> provider = TimerWidget.provider(this, widgetId);
        if ((!hostConfiguration && !TimerWidget.RECONFIGURE.equals(action)) || provider == null) {
            finish();
            return;
        }

        compact = provider == CompactTimerWidget.class;
        minimum = compact ? 1 : TimerWidget.MIN_CATEGORIES;
        LinearLayout content = column(this);
        pad(content, 20, 20);
        content.setBackgroundColor(BG);
        add(content, text(this, compact ? "Компактный виджет Dayline" : "Виджет Dayline", 26, INK, true), 0);
        instructions = label(this, "");
        add(content, instructions, 10);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = column(this);
        add(list, label(this, "Загрузка занятий…"), 14);
        scroll.addView(list);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        count = label(this, "");
        add(content, count, 10);
        save = button(this, "Сохранить виджет", true, this::save);
        save.setEnabled(false);
        add(content, save, 8);
        add(content, button(this, "Отмена", false, this::finish), 8);
        setContentView(content);

        ArrayList<String> restored = saved == null ? null : saved.getStringArrayList("categories");
        if (restored != null) {
            hasSelection = true;
            selected.addAll(restored);
        }
        load(restored);
    }

    private void load(ArrayList<String> restored) {
        Context context = getApplicationContext();
        WORK.execute(() -> {
            try {
                List<Category> categories = Journal.get(context).dao().categories();
                Set<String> configured = TimerWidget.selectedTypes(context, widgetId, categories, compact);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    render(categories, restored == null ? configured : new LinkedHashSet<>(restored));
                });
            } catch (RuntimeException error) {
                Log.e("DaylineWidget", "Reading widget configuration", error);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    list.removeAllViews();
                    add(list, button(this, "Повторить загрузку занятий", false, () -> load(restored)), 14);
                });
            }
        });
    }

    private void render(List<Category> categories, Set<String> initial) {
        list.removeAllViews();
        minimum = Math.max(1, Math.min(categories.size(), compact ? 1 : TimerWidget.MIN_CATEGORIES));
        int maximum = Math.min(categories.size(), TimerWidget.MAX_CATEGORIES);
        instructions.setText(categories.isEmpty() ? "Добавьте занятие в настройках Dayline."
                : minimum == maximum ? "Выберите занятия для рабочего стола"
                : "Выберите от " + minimum + " до " + maximum + " занятий для рабочего стола");
        choices.clear();
        selected.clear();
        for (Category category : categories) {
            CheckBox option = new CheckBox(this);
            option.setText(category.name);
            option.setMinHeight(dp(this, 48));
            option.setTextColor(INK);
            option.setChecked(initial.contains(category.type));
            if (option.isChecked()) selected.add(category.type);
            choices.put(category.type, option);
            option.setOnCheckedChangeListener((control, checked) -> {
                if (checked) selected.add(category.type);
                else selected.remove(category.type);
                updateSelection();
            });
            add(list, option, 4);
        }
        hasSelection = true;
        updateSelection();
    }

    private void updateSelection() {
        int size = selected.size();
        count.setText("Выбрано " + size + " из " + TimerWidget.MAX_CATEGORIES);
        save.setEnabled(size >= minimum && size <= TimerWidget.MAX_CATEGORIES);
        for (Map.Entry<String, CheckBox> choice : choices.entrySet()) {
            choice.getValue().setEnabled(size < TimerWidget.MAX_CATEGORIES || selected.contains(choice.getKey()));
        }
    }

    private void save() {
        if (selected.size() < minimum || selected.size() > TimerWidget.MAX_CATEGORIES) return;
        if (TimerWidget.provider(this, widgetId) == (compact ? CompactTimerWidget.class : TimerWidget.class)) {
            TimerWidget.saveSelection(getApplicationContext(), widgetId, selected);
            if (hostConfiguration) setResult(RESULT_OK, resultIntent());
        }
        finish();
    }

    private Intent resultIntent() {
        return new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (hasSelection) out.putStringArrayList("categories", new ArrayList<>(selected));
    }
}
