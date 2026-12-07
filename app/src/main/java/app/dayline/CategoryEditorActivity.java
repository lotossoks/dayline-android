package app.dayline;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import java.util.Arrays;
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
    private static final Swatch[] PALETTE = {
            new Swatch("Зелёный", 0xff216b58), new Swatch("Синий", 0xff3978ae),
            new Swatch("Фиолетовый", 0xff8757a5), new Swatch("Оранжевый", 0xffce7438),
            new Swatch("Красный", 0xffbb4b4a), new Swatch("Бирюзовый", 0xff258d8c),
            new Swatch("Розовый", 0xffc4648c), new Swatch("Серый", 0xff667782)
    };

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
        background(() -> fresh ? new Category() : Journal.get(this).dao().category(type), category -> {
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
        String defaultColor = fresh ? "#216B58" : String.format(Locale.ROOT, "#%06X", category.color & 0xffffff);
        String hint = marks ? "Название отметки" : "Название категории";
        name = input(this, hint, restored("name", category.name), false);
        calendarTitle = input(this, "Как в приложении", restored("title", category.calendarTitle), false);
        color = input(this, "#216B58", restored("color", defaultColor), false);
        add(form, label(this, "Название"), 0);
        add(form, name, 4);
        add(form, label(this, "Название в календаре"), 12);
        add(form, calendarTitle, 4);
        add(form, label(this, "Цвет в календаре"), 12);
        LinearLayout colors = row(this);
        weight(colors, color);
        colors.addView(button(this, "Палитра", false, this::pickColor));
        add(form, colors, 4);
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

    private void pickColor() {
        ArrayAdapter<Swatch> choices = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, PALETTE) {
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                TextView label = (TextView) super.getView(position, recycled, parent);
                int size = dp(CategoryEditorActivity.this, 20);
                var dot = bg(PALETTE[position].rgb, 0, 10, CategoryEditorActivity.this);
                dot.setBounds(0, 0, size, size);
                label.setCompoundDrawablesRelative(dot, null, null, null);
                label.setCompoundDrawablePadding(dp(CategoryEditorActivity.this, 12));
                return label;
            }
        };
        new AlertDialog.Builder(this).setTitle("Цвет в календаре")
                .setAdapter(choices, (dialog, which) -> {
                    color.setText(String.format(Locale.ROOT, "#%06X", PALETTE[which].rgb & 0xffffff));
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
            color.setError("Например, #216B58");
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
