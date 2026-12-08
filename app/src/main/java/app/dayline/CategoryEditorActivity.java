package app.dayline;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import static app.dayline.Ui.*;

public final class CategoryEditorActivity extends JournalActivity {
    static final String TYPE = "type";
    private static final List<String> ROLES = Arrays.asList(Category.OTHER, Category.WORK, Category.STUDY,
            Category.BREAK, Category.SLEEP);
    private static final String[] ROLE_LABELS = {"Обычная активность", "Работа", "Учёба", "Перерыв", "Сон"};

    private record Swatch(String name, int rgb) {
        @Override public String toString() { return name; }
    }
    private boolean automaticColor, assigningColor;
    private int newCategoryColor;
    private Map<String, Integer> availableColors = Collections.emptyMap();
    private boolean hasCalendar;
    private TextView colorHint;

    private String type;
    private boolean fresh, marks;
    private EditText name, calendarTitle, color;
    private Spinner role;
    private Switch remind;
    private TextView save, remove;
    private boolean autoReminder, updatingReminder;
    private Bundle draft;
    private AlertDialog confirmation;
    private CompletableFuture<Void> pending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        draft = state;
        String requested = getIntent().getStringExtra(TYPE);
        fresh = requested == null;
        marks = getIntent().getBooleanExtra(CategorySettingsActivity.MARKS, false);
        type = fresh ? (state == null ? UUID.randomUUID().toString() : state.getString(TYPE)) : requested;
        page(marks ? (fresh ? "Новая фоновая отметка" : "Фоновая отметка") : (fresh ? "Новая категория" : "Категория"));
        @SuppressWarnings("unchecked")
        var writing = (CompletableFuture<Void>) getLastNonConfigurationInstance();
        load();
        if (writing != null) awaitWrite(writing);
    }

    private void load() {
        background(() -> {
            JournalDao dao = Journal.get(this).dao();
            if (!fresh) return dao.category(type);
            Category category = new Category();
            Set<Integer> used = new HashSet<>();
            for (Category other : dao.allCategories()) {
                if (!other.archived) used.add(CalendarPalette.displayRgb(other.color));
            }
            category.color = CalendarPalette.SAGE.rgb;
            for (var option : CalendarPalette.values()) {
                if (!used.contains(option.rgb)) { category.color = option.rgb; break; }
            }
            return category;
        }, category -> {
            if (category == null || category.archived || (!fresh && category.background != marks)) {
                message("Этот вариант уже удалён");
                finish();
                return;
            }
            showForm(category);
        });
    }

    private void showForm(Category category) {
        body.removeAllViews();
        if (!fresh && !marks) {
            LinearLayout subcategories = card(this);
            pad(subcategories, 12, 4);
            SettingsRows.link(subcategories, "Подкатегории", null, null, () -> startActivity(
                    new Intent(this, SubcategorySettings.class).putExtra(TYPE, type).putExtra("name", category.name)));
            add(body, subcategories, 0);
        }
        LinearLayout form = card(this);
        add(body, form, body.getChildCount() == 0 ? 0 : 12);
        newCategoryColor = category.color;
        automaticColor = fresh && (draft == null || draft.getBoolean("automaticColor", true));
        String defaultColor = hex(category.color);
        String hint = marks ? "Название отметки" : "Название категории";
        name = input(this, hint, restored("name", category.name), false);
        calendarTitle = input(this, "Как в приложении", restored("title", category.calendarTitle), false);
        color = input(this, "#039BE5", restored("color", defaultColor), false);
        add(form, label(this, "Название"), 0);
        add(form, name, 4);
        add(form, label(this, "Название в календаре"), 12);
        add(form, calendarTitle, 4);
        add(form, label(this, "Цвет в календаре"), 12);
        LinearLayout colors = row(this);
        weight(colors, color);
        colors.addView(button(this, "Палитра", false, this::pickColor));
        add(form, colors, 4);
        colorHint = label(this, "");
        add(form, colorHint, 4);
        watch(name, () -> {
            if (!automaticColor) return;
            var preset = CalendarPalette.forCategory(name.getText().toString());
            assigningColor = true;
            color.setText(hex(preset == null ? newCategoryColor : preset.rgb));
            assigningColor = false;
        });
        watch(color, () -> {
            if (!assigningColor) automaticColor = false;
            showColorHint();
        });
        loadAccountColors();
        if (!fresh) add(form, label(this, "Новый цвет применится к событиям за сегодня и 6 предыдущих дней."), 4);
        if (!marks) addRoleSettings(form, category);
        save = button(this, "Сохранить", true, this::saveCategory);
        save.setEnabled(pending == null);
        add(body, save, 12);

        if (!fresh) {
            remove = button(this, marks ? "Удалить отметку" : "Удалить категорию", false, () -> confirmDelete(category.name));
            remove.setTextColor(RED);
            remove.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xfff9e8e5));
            remove.setEnabled(pending == null);
            add(body, remove, 18);
            if (draft != null && draft.getBoolean("confirm") && pending == null) confirmDelete(category.name);
        }
    }

    private static String hex(int rgb) { return String.format(Locale.ROOT, "#%06X", rgb & 0xffffff); }

    private static void watch(EditText field, Runnable update) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { update.run(); }
        });
    }

    private void loadAccountColors() {
        var prefs = SyncWork.prefs(this);
        long calendar = prefs.getLong("calendarId", -1);
        String account = prefs.getString("calendarAccount", null);
        hasCalendar = calendar >= 0 && account != null && CalendarExport.permitted(this);
        colorHint.setVisibility(View.GONE);
        if (!hasCalendar) return;
        background(() -> CalendarExport.palette(this, new CalendarExport.Target(calendar, "", account)),
                colors -> { availableColors = colors; showColorHint(); }, error -> showColorHint());
    }

    private void showColorHint() {
        String input = color.getText().toString().trim();
        colorHint.setVisibility(View.GONE);
        if (!hasCalendar || !input.matches("#[0-9A-Fa-f]{6}")) return;
        int requested = Color.parseColor(input);
        String key = CalendarPalette.providerKey(requested, availableColors);
        if (key == null) {
            colorHint.setText("Цвет отправится, когда Android загрузит палитру календаря.");
        } else {
            int actual = CalendarPalette.displayRgb(availableColors.get(key));
            if (actual == CalendarPalette.displayRgb(requested)) return;
            colorHint.setText("Ближайший доступный цвет в календаре: " + hex(actual));
        }
        colorHint.setVisibility(View.VISIBLE);
    }

    private void pickColor() {
        List<Swatch> swatches = new ArrayList<>();
        Set<Integer> known = new HashSet<>();
        for (var option : CalendarPalette.values()) {
            swatches.add(new Swatch(option.title, option.rgb));
            known.add(option.rgb);
        }
        for (int color : availableColors.values()) {
            int rgb = CalendarPalette.displayRgb(color);
            if (known.add(rgb)) swatches.add(new Swatch(hex(rgb), rgb));
        }
        ArrayAdapter<Swatch> choices = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, swatches) {
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                TextView label = (TextView) super.getView(position, recycled, parent);
                int size = dp(CategoryEditorActivity.this, 20);
                var dot = bg(swatches.get(position).rgb, 0, 10, CategoryEditorActivity.this);
                dot.setBounds(0, 0, size, size);
                label.setCompoundDrawablesRelative(dot, null, null, null);
                label.setCompoundDrawablePadding(dp(CategoryEditorActivity.this, 12));
                return label;
            }
        };
        new AlertDialog.Builder(this).setTitle("Цвет в календаре")
                .setAdapter(choices, (dialog, which) -> {
                    color.setText(hex(swatches.get(which).rgb));
                    color.setError(null);
                }).setNegativeButton("Отмена", null).show();
    }

    private String restored(String key, String fallback) {
        return draft == null ? fallback : draft.getString(key, fallback);
    }

    private void addRoleSettings(LinearLayout form, Category category) {
        add(form, label(this, "Роль занятия"), 16);
        role = new Spinner(this);
        ArrayAdapter<String> options = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, ROLE_LABELS);
        options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        role.setAdapter(options);
        int selected = Math.max(0, ROLES.indexOf(restored("role", category.role)));
        role.setSelection(selected);
        role.setMinimumHeight(dp(this, 48));
        role.setEnabled(!Arrays.asList("sleep", "break", "work", "move").contains(type));
        add(form, role, 2);
        remind = new Switch(this);
        remind.setText("Напоминать о перерыве");
        remind.setTextColor(INK);
        remind.setMinimumHeight(dp(this, 48));
        boolean initial = draft == null ? category.remindBreak : draft.getBoolean("remind", category.remindBreak);
        remind.setChecked(initial);
        autoReminder = fresh && (draft == null || draft.getBoolean("autoReminder", true));
        remind.setOnCheckedChangeListener((button, checked) -> {
            if (!updatingReminder) autoReminder = false;
        });
        role.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int index, long id) {
                if (!autoReminder) return;
                updatingReminder = true;
                remind.setChecked(Category.defaultBreakReminder(ROLES.get(index)));
                updatingReminder = false;
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        add(form, remind, 0);
    }

    private void saveCategory() {
        if (pending != null) return;
        String label = name.getText().toString().trim();
        if (label.isEmpty()) {
            name.setError("Введите название");
            name.requestFocus();
            return;
        }
        String hex = color.getText().toString().trim();
        if (!hex.matches("#[0-9A-Fa-f]{6}")) {
            color.setError("Например, #039BE5");
            color.requestFocus();
            return;
        }
        Category change = new Category();
        change.type = type;
        change.background = marks;
        change.name = label;
        String title = calendarTitle.getText().toString().trim();
        change.calendarTitle = title.isEmpty() ? label : title;
        change.color = Color.parseColor(hex);
        change.role = marks ? Category.OTHER : ROLES.get(role.getSelectedItemPosition());
        change.remindBreak = !marks && remind.isChecked();

        var context = getApplicationContext();
        awaitWrite(CompletableFuture.runAsync(() -> {
            Journal db = Journal.get(context);
            boolean updateCalendar = db.runInTransaction(() -> {
                JournalDao dao = db.dao();
                Category current = dao.category(change.type);
                if (!fresh && (current == null || current.archived)) throw new IllegalArgumentException("Этот вариант уже удалён");
                List<Category> group = marks ? dao.backgroundCategories() : dao.categories();
                for (Category other : group) {
                    if (!other.type.equals(change.type) && other.name.equalsIgnoreCase(change.name))
                        throw new IllegalArgumentException("Такое название уже есть");
                }
                return dao.saveCategory(change);
            });
            if (updateCalendar) SyncWork.calendar(context);
            Tracker.notifyViews(context);
            Breaks.refresh(context);
        }));
    }

    private void confirmDelete(String label) {
        if (pending != null) return;
        String impact = marks ? "Отметка исчезнет из выбора для новых записей. Если она включена, её интервал завершится сейчас."
                : "Категория и все её подкатегории исчезнут из выбора для новых записей. Если таймер этой категории запущен, он остановится сейчас.";
        confirmation = new AlertDialog.Builder(this).setTitle("Удалить «" + label + "»?")
                .setMessage(impact + "\n\nИстория на телефоне, статистика и существующие события в Google Календаре сохранятся.")
                .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (d, which) -> {
                    var context = getApplicationContext();
                    awaitWrite(CompletableFuture.runAsync(() -> {
                        if (Journal.get(context).dao().archiveCategory(type, System.currentTimeMillis()))
                            Tracker.afterHistoryChange(context);
                    }));
                }).create();
        confirmation.setOnDismissListener(d -> confirmation = null);
        confirmation.show();
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
    }

    private void awaitWrite(CompletableFuture<Void> writing) {
        pending = writing;
        if (save != null) save.setEnabled(false);
        if (remove != null) remove.setEnabled(false);
        writing.whenComplete((ignored, failure) -> runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            pending = null;
            if (failure == null) {
                if (fresh) setResult(RESULT_OK, new Intent().putExtra(TYPE, type));
                finish();
                return;
            }
            if (save != null) save.setEnabled(true);
            if (remove != null) remove.setEnabled(true);
            Throwable cause = failure.getCause();
            if (cause instanceof IllegalArgumentException && name != null) {
                name.setError(cause.getMessage());
                name.requestFocus();
            } else message("Не удалось сохранить изменения. Повторите попытку.");
        }));
    }

    @Override public Object onRetainNonConfigurationInstance() { return pending; }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (draft != null) state.putAll(draft);
        state.putString(TYPE, type);
        if (name == null) return;
        state.putString("name", name.getText().toString());
        state.putString("title", calendarTitle.getText().toString());
        state.putString("color", color.getText().toString());
        state.putBoolean("automaticColor", automaticColor);
        if (!marks) {
            state.putString("role", ROLES.get(role.getSelectedItemPosition()));
            state.putBoolean("remind", remind.isChecked());
            state.putBoolean("autoReminder", autoReminder);
        }
        state.putBoolean("confirm", confirmation != null && confirmation.isShowing());
    }

    @Override protected void onDestroy() {
        if (confirmation != null) confirmation.dismiss();
        super.onDestroy();
    }
}
