package app.dayline;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import static app.dayline.Ui.*;

public final class EntryEditorActivity extends JournalActivity {
    static final String ENTRY_ID = "entryId";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private ZoneId zone;
    private long id;
    private Entry original;
    private Bundle draft;
    private String type;
    private Long subjectId;
    private int subjectRequest;
    private boolean subjectRequired;
    private LinearLayout subjectRow;
    private Boundary start, end;
    private EditText comment;
    private TextView save, delete, error;
    private AlertDialog picker;
    private AlertDialog confirmation;
    private CompletableFuture<Void> pending;

    private record Data(List<Category> categories, Entry entry) {}

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        id = getIntent().getLongExtra(ENTRY_ID, 0);
        page(id == 0 ? "Новая запись" : "Изменить запись");
        draft = saved == null ? null : saved.getBundle("draft");
        zone = draft == null ? ZoneId.systemDefault() : ZoneId.of(draft.getString("zone"));
        @SuppressWarnings("unchecked")
        CompletableFuture<Void> writing = (CompletableFuture<Void>) getLastNonConfigurationInstance();
        if (writing != null) {
            awaitWrite(writing);
        } else {
            load();
        }
    }

    private void load() {
        background(() -> {
            JournalDao dao = Journal.get(this).dao();
            return new Data(dao.categories(), id == 0 ? null : dao.entry(id));
        }, data -> {
            original = data.entry();
            if (id != 0 && (original == null || original.endTs == null)) {
                message("Эта запись больше недоступна для изменения");
                finish();
            } else {
                showForm(data.categories());
            }
        }, failure -> {
            body.removeAllViews();
            add(body, button(this, "Повторить загрузку записи", false, this::load), 0);
        });
    }

    private void showForm(List<Category> categories) {
        body.removeAllViews();
        type = draft == null ? (original == null ? null : original.type) : draft.getString("type");
        subjectId = draft == null ? (original == null ? null : original.subcategoryId)
                : (draft.containsKey("subject") ? Long.valueOf(draft.getLong("subject")) : null);

        LinearLayout fields = card(this);
        add(body, fields, 0);
        add(fields, label(this, "Категория"), 0);
        List<String> names = new ArrayList<>();
        names.add("Выберите категорию");
        int selected = 0;
        for (Category category : categories) {
            names.add(category.name);
            if (category.type.equals(type)) selected = names.size() - 1;
        }
        Spinner category = spinner(names);
        category.setSelection(selected);
        add(fields, category, 2);

        subjectRow = column(this);
        add(fields, subjectRow, 0);
        start = new Boundary(fields, "Начало", "начала", original == null ? null : original.startTs);
        end = new Boundary(fields, "Окончание", "окончания", original == null ? null : original.endTs);

        String note = draft == null ? (original == null ? "" : original.comment) : draft.getString("comment");
        comment = input(this, "Комментарий", note, true);
        add(fields, label(this, "Комментарий (необязательно)"), 16);
        add(fields, comment, 4);
        error = text(this, "", 15, RED, false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(View.GONE);
        add(body, error, 10);
        save = button(this, "Сохранить", true, this::saveEntry);
        add(body, save, 12);
        if (id != 0) {
            delete = button(this, "Удалить", true, this::confirmDelete);
            delete.setBackgroundTintList(ColorStateList.valueOf(RED));
            add(body, delete, 8);
        }

        category.setOnItemSelectedListener(onSelect(position -> {
            String next = position == 0 ? null : categories.get(position - 1).type;
            if (!Objects.equals(type, next)) {
                error.setVisibility(View.GONE);
                type = next;
                subjectId = null;
                loadSubjects();
            }
        }));
        loadSubjects();
        if (draft != null && draft.getBoolean("confirmDelete") && id != 0) confirmDelete();
    }

    private Spinner spinner(List<String> names) {
        Spinner field = new Spinner(this, Spinner.MODE_DROPDOWN);
        ArrayAdapter<String> options = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        field.setAdapter(options);
        field.setMinimumHeight(dp(this, 48));
        return field;
    }

    private AdapterView.OnItemSelectedListener onSelect(java.util.function.IntConsumer select) {
        return new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View v, int position, long id) {
                select.accept(position);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
    }

    private void loadSubjects() {
        int request = ++subjectRequest;
        subjectRequired = false;
        subjectRow.removeAllViews();
        subjectRow.setVisibility(View.GONE);
        String selectedType = type;
        save.setEnabled(selectedType == null);
        if (selectedType == null) return;
        background(() -> Journal.get(this).dao().subcategories(selectedType), choices -> {
            if (request != subjectRequest) return;
            showSubjects(choices);
            save.setEnabled(pending == null);
        }, failure -> {
            if (request != subjectRequest) return;
            subjectRow.setVisibility(View.VISIBLE);
            add(subjectRow, button(this, "Повторить загрузку подкатегорий", false, this::loadSubjects), 4);
        });
    }

    private void showSubjects(List<Subcategory> choices) {
        List<String> names = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        boolean historicalWithoutSubject = original != null && type.equals(original.type) && original.subcategoryId == null;
        subjectRequired = !choices.isEmpty() && !historicalWithoutSubject;
        names.add(subjectRequired ? "Выберите подкатегорию" : "Без подкатегории");
        ids.add(null);
        for (Subcategory option : choices) {
            ids.add(option.id);
            names.add(option.name);
        }
        if (original != null && original.type.equals(type) && original.subcategoryId != null) {
            int index = ids.indexOf(original.subcategoryId);
            if (index == -1) {
                ids.add(original.subcategoryId);
                names.add(original.subcategoryName);
            } else if (original.subcategoryName != null) {
                names.set(index, original.subcategoryName);
            }
        }
        int selected = Math.max(0, ids.indexOf(subjectId));
        subjectId = ids.get(selected);
        if (ids.size() == 1) return;
        subjectRow.setVisibility(View.VISIBLE);
        add(subjectRow, label(this, "Подкатегория"), 10);
        Spinner field = spinner(names);
        field.setSelection(selected);
        int request = subjectRequest;
        field.setOnItemSelectedListener(onSelect(position -> {
            if (request != subjectRequest) return;
            Long selectedId = ids.get(position);
            if (!Objects.equals(selectedId, subjectId)) error.setVisibility(View.GONE);
            subjectId = selectedId;
        }));
        add(subjectRow, field, 2);
    }

    private final class Boundary {
        private final String key;
        private final String name;
        private final TextView dateButton, timeButton;
        private LocalDate date;
        private LocalTime time;
        private ZoneOffset originalOffset;

        Boundary(LinearLayout fields, String title, String name, Long originalMillis) {
            this.key = title;
            this.name = name;
            if (originalMillis != null) {
                var originalTime = Instant.ofEpochMilli(originalMillis).atZone(zone);
                originalOffset = originalTime.getOffset();
                date = originalTime.toLocalDate();
                time = originalTime.toLocalTime();
            }
            if (draft != null) {
                String savedDate = draft.getString(key + "Date"), savedTime = draft.getString(key + "Time");
                date = savedDate == null ? null : LocalDate.parse(savedDate);
                time = savedTime == null ? null : LocalTime.parse(savedTime);
            }
            add(fields, label(EntryEditorActivity.this, title), 16);
            LinearLayout row = row(EntryEditorActivity.this);
            dateButton = button(EntryEditorActivity.this, "", false, this::pickDate);
            timeButton = button(EntryEditorActivity.this, "", false, this::pickTime);
            weight(row, dateButton);
            var margin = new LinearLayout.LayoutParams(0, -2, 1);
            margin.setMarginStart(dp(EntryEditorActivity.this, 8));
            row.addView(timeButton, margin);
            add(fields, row, 4);
            update();
        }

        void saveTo(Bundle state) {
            if (date != null) state.putString(key + "Date", date.toString());
            if (time != null) state.putString(key + "Time", time.toString());
        }

        private void update() {
            dateButton.setText(date == null ? "Дата" : DATE.format(date));
            timeButton.setText(time == null ? "Время" : TIME.format(time));
            dateButton.setContentDescription("Дата " + name + (date == null ? "" : ", " + dateButton.getText()));
            timeButton.setContentDescription("Время " + name + (time == null ? "" : ", " + timeButton.getText()));
        }

        private void pickDate() {
            LocalDate initial = date == null ? LocalDate.now(zone) : date;
            showPicker(new DatePickerDialog(EntryEditorActivity.this, (view, year, month, day) -> {
                date = LocalDate.of(year, month + 1, day);
                error.setVisibility(View.GONE);
                update();
            }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth()));
        }

        private void pickTime() {
            LocalTime initial = time == null ? LocalTime.now(zone) : time;
            showPicker(new TimePickerDialog(EntryEditorActivity.this, (view, hour, minute) -> {
                if (time == null || hour != time.getHour() || minute != time.getMinute()) {
                    time = LocalTime.of(hour, minute);
                }
                error.setVisibility(View.GONE);
                update();
            }, initial.getHour(), initial.getMinute(), true));
        }

        long millis() {
            if (date == null || time == null) throw new IllegalArgumentException("Выберите дату и время " + name);
            LocalDateTime local = date.atTime(time);
            List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
            if (offsets.isEmpty()) throw new IllegalArgumentException("Время " + name + " пропущено при переводе часов");
            // Retain the original occurrence of a repeated local hour on a fall-back day.
            ZoneOffset offset = originalOffset != null && offsets.contains(originalOffset) ? originalOffset : offsets.get(0);
            return local.toInstant(offset).toEpochMilli();
        }
    }

    private void showPicker(AlertDialog dialog) {
        picker = dialog;
        dialog.setOnDismissListener(d -> picker = null);
        dialog.show();
    }

    @Override protected void onDestroy() {
        if (picker != null) picker.dismiss();
        if (confirmation != null) confirmation.dismiss();
        super.onDestroy();
    }

    private void saveEntry() {
        if (pending != null) return;
        try {
            if (type == null) throw new IllegalArgumentException("Выберите категорию занятия");
            if (subjectRequired && subjectId == null) throw new IllegalArgumentException("Выберите подкатегорию занятия");
            long from = start.millis(), until = end.millis();
            boolean originalPoint = original != null && from == original.startTs && until == original.endTs;
            if (until < from || (until == from && !originalPoint)) {
                throw new IllegalArgumentException("Окончание должно быть позже начала");
            }
            if (until > System.currentTimeMillis()) throw new IllegalArgumentException("Нельзя записать время в будущем");
            String category = type;
            String note = comment.length() == 0 ? null : comment.getText().toString();
            Long subject = subjectId;
            commit(dao -> dao.saveClosed(id, category, subject, from, until, note));
        } catch (IllegalArgumentException invalid) {
            showError(invalid.getMessage());
        }
    }

    private void confirmDelete() {
        confirmation = new AlertDialog.Builder(this)
                .setTitle("Удалить запись?")
                .setMessage(original.calendarTarget == null ? "Запись исчезнет из ленты событий."
                        : "Dayline удалит запись из ленты и связанного календаря.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить запись", (d, which) -> commit(dao -> {
                    if (!dao.deleteClosed(id)) throw new IllegalStateException("Запись больше недоступна");
                })).create();
        confirmation.setOnDismissListener(d -> confirmation = null);
        confirmation.show();
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
    }

    private void showError(String message) {
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private void commit(java.util.function.Consumer<JournalDao> action) {
        if (pending != null) return;
        save.setEnabled(false);
        if (delete != null) delete.setEnabled(false);
        Context app = getApplicationContext();
        awaitWrite(CompletableFuture.runAsync(() -> {
            action.accept(Journal.get(app).dao());
            Tracker.afterHistoryChange(app);
        }));
    }

    private void awaitWrite(CompletableFuture<Void> writing) {
        pending = writing;
        writing.whenComplete((ignored, failure) -> runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            pending = null;
            if (failure == null) {
                finish();
                return;
            }
            if (save == null) load();
            else {
                save.setEnabled(true);
                if (delete != null) delete.setEnabled(true);
            }
            message("Не удалось изменить журнал. Проверьте запись и повторите попытку.");
        }));
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return pending;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (comment != null) {
            draft = new Bundle();
            draft.putString("zone", zone.getId());
            draft.putString("type", type);
            if (subjectId != null) draft.putLong("subject", subjectId);
            start.saveTo(draft);
            end.saveTo(draft);
            draft.putString("comment", comment.getText().toString());
            draft.putBoolean("confirmDelete", confirmation != null && confirmation.isShowing());
        }
        out.putBundle("draft", draft);
    }
}
