package app.dayline;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import app.dayline.core.TimeMath;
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
    static final String ENTRY_ID = "entryId", RUNNING = "running";
    static final String PREFILL_START = "prefillStart", PREFILL_END = "prefillEnd";
    private static final int CREATE_MARK = 1;
    private static final String CREATE_MARK_LABEL = "Создать отметку…";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private ZoneId zone;
    private long id;
    private Entry original;
    private Bundle draft;
    private String type;
    private int loadRequest;
    private Long subjectId;
    private int subjectRequest;
    private boolean subjectRequired;
    private LinearLayout categoryRow, subjectRow;
    private boolean mark;
    private Boundary start, end;
    private EditText comment;
    private TextView save, delete, error, retry, delivery;
    private boolean committed;
    private boolean running;
    private TextView stop, elapsed;
    private final Runnable tick = this::refreshElapsed;
    private static final class ChangedEntry extends RuntimeException {}
    private AlertDialog picker;
    private AlertDialog confirmation;
    private CompletableFuture<Long> pending;

    private record Data(List<Category> categories, Entry entry) {}

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        id = getIntent().getLongExtra(ENTRY_ID, 0);
        running = getIntent().getBooleanExtra(RUNNING, false);
        if (saved == null) Diagnostics.record(this, running ? Diagnostics.ENTRY_EDIT_RUNNING
                : id == 0 ? Diagnostics.ENTRY_ADD : Diagnostics.ENTRY_EDIT);
        page(id == 0 ? "Новая запись" : "Изменить запись");
        draft = saved == null ? null : saved.getBundle("draft");
        zone = draft == null ? ZoneId.systemDefault() : ZoneId.of(draft.getString("zone"));
        @SuppressWarnings("unchecked")
        CompletableFuture<Long> writing = (CompletableFuture<Long>) getLastNonConfigurationInstance();
        if (writing != null) {
            awaitWrite(writing);
        } else {
            load();
        }
    }

    @Override public void finish() {
        if (!committed && pending == null && save != null && !isFinishing())
            Diagnostics.record(this, Diagnostics.ENTRY_CANCEL);
        super.finish();
    }

    private Long prefill(String key) {
        return getIntent().hasExtra(key) ? getIntent().getLongExtra(key, 0) : null;
    }

    private void load() {
        int request = ++loadRequest;
        background(() -> {
            JournalDao dao = Journal.get(this).dao();
            return new Data(dao.allCategories(), id == 0 ? null : dao.entry(id));
        }, data -> {
            if (request != loadRequest) return;
            original = data.entry();
            if (id != 0 && (original == null || (original.endTs == null) != running
                    || (draft != null && draft.containsKey("openedStart") && !unchangedDraft()))) {
                message("Запись изменилась. Откройте её заново.");
                finish();
            } else {
                showForm(data.categories());
            }
        }, failure -> {
            if (request != loadRequest) return;
            body.removeAllViews();
            add(body, button(this, "Повторить загрузку записи", false, this::load), 0);
        });
    }

    private void showForm(List<Category> categories) {
        body.removeAllViews();
        type = draft == null ? (original == null ? null : original.type) : draft.getString("type");
        subjectId = draft == null ? (original == null ? null : original.subcategoryId)
                : (draft.containsKey("subject") ? Long.valueOf(draft.getLong("subject")) : null);

        mark = draft != null && draft.containsKey("mark") ? draft.getBoolean("mark")
                : categories.stream().anyMatch(item -> item.type.equals(type) && item.background);
        LinearLayout fields = card(this);
        add(body, fields, 0);
        RadioGroup kind = new RadioGroup(this);
        kind.setOrientation(LinearLayout.HORIZONTAL);
        kind.setBackground(bg(MINT, 0, 14, this));
        pad(kind, 3, 3);
        RadioButton activity = kindOption(kind, "Занятие");
        RadioButton background = kindOption(kind, "Фоновая отметка");
        kind.check((mark ? background : activity).getId());
        add(fields, kind, 0);
        categoryRow = column(this);
        add(fields, categoryRow, 12);
        subjectRow = column(this);
        add(fields, subjectRow, 0);
        LocalDate today = LocalDate.now(zone);
        start = new Boundary(fields, "Начало", "начала", original == null ? prefill(PREFILL_START) : Long.valueOf(original.startTs), today);
        if (running) showTimer(fields);
        else end = new Boundary(fields, "Окончание", "окончания", original == null ? prefill(PREFILL_END) : original.endTs, today);

        String note = draft == null ? (original == null ? "" : original.comment) : draft.getString("comment");
        comment = input(this, "Комментарий", note, true);
        add(fields, label(this, "Комментарий (необязательно)"), 16);
        add(fields, comment, 4);
        error = text(this, "", 15, RED, false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(View.GONE);
        add(body, error, 10);
        save = button(this, "Сохранить", true, () -> saveEntry(false));
        add(body, save, 12);
        if (id != 0) {
            if (!running && (original.calendarTarget != null || original.calendarPending == 1)) {
                delivery = label(this, "Проверяем календарь…");
                delivery.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                add(body, delivery, 14);
                updateDelivery();
                retry = button(this, "Отправить повторно в календарь", false, this::confirmRetry);
                add(body, retry, 8);
            }
            delete = button(this, "Удалить", true, this::confirmDelete);
            delete.setBackgroundTintList(ColorStateList.valueOf(RED));
            add(body, delete, 8);
        }

        kind.setOnCheckedChangeListener((group, checked) -> {
            mark = checked == background.getId();
            type = null;
            subjectId = null;
            error.setVisibility(View.GONE);
            showCategories(categories);
        });
        showCategories(categories);
        if (draft != null && draft.getBoolean("confirmDelete") && id != 0) confirmDelete();
    }

    private void showTimer(LinearLayout fields) {
        if (elapsed != null) elapsed.removeCallbacks(tick);
        LinearLayout timer = row(this);
        timer.setBackground(bg(0xff164c3d, 0, 14, this));
        pad(timer, 12, 8);
        LinearLayout info = column(this);
        add(info, text(this, "Сейчас идёт", 13, 0xffc4dcce, false), 0);
        elapsed = text(this, "", 19, WHITE, true);
        add(info, elapsed, 2);
        weight(timer, info);
        stop = button(this, "Стоп", false, () -> saveEntry(true));
        timer.addView(stop);
        add(fields, timer, 16);
        refreshElapsed();
    }

    private void refreshElapsed() {
        if (elapsed == null) return;
        elapsed.removeCallbacks(tick);
        try {
            long duration = System.currentTimeMillis() - start.millis();
            elapsed.setText(duration < 0 ? "—" : TimeMath.clock(duration));
        } catch (IllegalArgumentException invalid) {
            elapsed.setText("—");
        }
        elapsed.postDelayed(tick, 1000);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshElapsed();
    }

    @Override protected void onPause() {
        if (elapsed != null) elapsed.removeCallbacks(tick);
        super.onPause();
    }

    private RadioButton kindOption(RadioGroup group, String title) {
        RadioButton field = new RadioButton(this);
        field.setId(View.generateViewId());
        field.setText(title);
        field.setButtonDrawable(null);
        field.setGravity(Gravity.CENTER);
        field.setTextSize(14);
        field.setMinHeight(dp(this, 48));
        pad(field, 4, 2);
        int[] checked = {android.R.attr.state_checked};
        field.setTextColor(new ColorStateList(new int[][]{checked, {}}, new int[]{WHITE, GREEN}));
        StateListDrawable shape = new StateListDrawable();
        shape.addState(checked, bg(GREEN, 0, 12, this));
        shape.addState(new int[0], bg(0, 0, 12, this));
        field.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40216b58), shape, null));
        group.addView(field, new RadioGroup.LayoutParams(0, -2, 1));
        return field;
    }

    private void showCategories(List<Category> categories) {
        categoryRow.removeAllViews();
        add(categoryRow, label(this, mark ? "Отметка" : "Категория"), 0);
        List<String> names = new ArrayList<>();
        List<String> types = new ArrayList<>();
        names.add(mark ? "Выберите отметку" : "Выберите категорию");
        types.add(null);
        for (Category item : categories) {
            if (item.background != mark || (item.archived && (original == null || !item.type.equals(original.type)))) continue;
            names.add(item.archived ? item.name + " (удалена)" : item.name);
            types.add(item.type);
        }
        int selected = types.indexOf(type);
        if (selected < 0) {
            type = null;
            subjectId = null;
            selected = 0;
        }
        if (mark && types.size() == 1) {
            add(categoryRow, button(this, CREATE_MARK_LABEL, false, this::createMark), 2);
            loadSubjects();
            return;
        }
        if (mark) names.add(CREATE_MARK_LABEL);
        Spinner field = spinner(names);
        field.setSelection(selected);
        add(categoryRow, field, 2);
        field.setOnItemSelectedListener(onSelect(position -> {
            if (field.getParent() != categoryRow) return;
            if (position == types.size()) {
                field.setSelection(Math.max(0, types.indexOf(type)));
                createMark();
                return;
            }
            String next = types.get(position);
            if (Objects.equals(type, next)) return;
            error.setVisibility(View.GONE);
            type = next;
            subjectId = original != null && original.type.equals(next) ? original.subcategoryId : null;
            loadSubjects();
        }));
        if (types.size() == 1) {
            field.setEnabled(false);
            add(categoryRow, label(this, "Добавьте категорию в настройках."), 4);
        }
        loadSubjects();
    }

    private void createMark() {
        startActivityForResult(new Intent(this, CategoryEditorActivity.class)
                .putExtra(CategorySettingsActivity.MARKS, true), CREATE_MARK);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CREATE_MARK || result != RESULT_OK || data == null) return;
        String created = data.getStringExtra(CategoryEditorActivity.TYPE);
        if (created == null) return;
        captureDraft();
        if (draft == null) {
            draft = new Bundle();
            draft.putString("zone", zone.getId());
        }
        draft.putString("type", created);
        draft.putBoolean("mark", true);
        draft.remove("subject");
        // A recreation can deliver the child result before the first database read finishes.
        comment = null;
        body.removeAllViews();
        load();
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

    private void enableSave(boolean enabled) {
        save.setEnabled(enabled);
        if (stop != null) stop.setEnabled(enabled);
    }

    private void loadSubjects() {
        int request = ++subjectRequest;
        subjectRequired = false;
        subjectRow.removeAllViews();
        subjectRow.setVisibility(View.GONE);
        String selectedType = type;
        boolean needsSubjects = !mark && selectedType != null;
        enableSave(!needsSubjects && pending == null);
        if (!needsSubjects) return;
        background(() -> Journal.get(this).dao().subcategories(selectedType), choices -> {
            if (request != subjectRequest) return;
            showSubjects(choices);
            enableSave(pending == null);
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
                names.add(original.subcategoryName == null ? "Архивная подкатегория" : original.subcategoryName);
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

        Boundary(LinearLayout fields, String title, String name, Long originalMillis, LocalDate today) {
            this.key = title;
            this.name = name;
            date = today;
            if (originalMillis != null) {
                var originalTime = Instant.ofEpochMilli(originalMillis).atZone(zone);
                originalOffset = originalTime.getOffset();
                date = originalTime.toLocalDate();
                time = originalTime.toLocalTime();
            }
            if (draft != null) {
                String savedDate = draft.getString(key + "Date"), savedTime = draft.getString(key + "Time");
                if (savedDate != null) date = LocalDate.parse(savedDate);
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
            if (this == start) refreshElapsed();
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
        if (elapsed != null) elapsed.removeCallbacks(tick);
        if (picker != null) picker.dismiss();
        if (confirmation != null) confirmation.dismiss();
        super.onDestroy();
    }

    private void saveEntry(boolean stopNow) {
        if (pending != null) return;
        try {
            if (type == null) throw new IllegalArgumentException(mark ? "Выберите фоновую отметку" : "Выберите категорию занятия");
            if (subjectRequired && subjectId == null) throw new IllegalArgumentException("Выберите подкатегорию занятия");
            long from = start.millis(), now = System.currentTimeMillis();
            String category = type;
            String note = comment.length() == 0 ? null : comment.getText().toString();
            Long subject = subjectId;
            if (running) {
                if (from > now) throw new IllegalArgumentException("Начало не может быть в будущем");
                commit(dao -> dao.saveRunning(id, category, subject, from, note, stopNow ? now : null,
                        stopNow ? Tracker.calendarSelection(getApplicationContext()) : null), stopNow);
                return;
            }
            long until = end.millis();
            boolean originalPoint = original != null && from == original.startTs && until == original.endTs;
            if (until < from || (until == from && !originalPoint)) {
                throw new IllegalArgumentException("Окончание должно быть позже начала");
            }
            if (until > now) throw new IllegalArgumentException("Нельзя записать время в будущем");
            commit(dao -> dao.saveClosed(id, category, subject, from, until, note), false);
        } catch (IllegalArgumentException invalid) {
            Diagnostics.record(this, Diagnostics.ENTRY_INVALID);
            showError(invalid.getMessage());
        }
    }

    private void updateDelivery() {
        TextView status = delivery;
        background(() -> CalendarExport.entryStatus(getApplicationContext(), id), status::setText, failure ->
                status.setText(failure instanceof SyncWork.NeedsSetup ? failure.getMessage() : "Состояние календаря недоступно"));
    }

    private void confirmRetry() {
        new AlertDialog.Builder(this).setTitle("Повторить отправку?")
                .setMessage("Dayline заменит время, название и описание события сохранёнными данными из журнала. "
                        + "Изменения этих полей в Google будут потеряны. Несохранённые правки формы не отправятся.\n\n"
                        + "Если события нет на телефоне, создадим его заново. Проверьте, что его нет и в Google.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отправить", (dialog, which) -> {
                    retry.setEnabled(false);
                    delivery.setText("Повторяем отправку…");
                    background(() -> CalendarExport.retryEntry(this, id), result -> {
                        retry.setEnabled(true);
                        updateDelivery();
                        message(result);
                    }, failure -> {
                        retry.setEnabled(true);
                        updateDelivery();
                        message("Не удалось повторить отправку");
                    });
                }).show();
    }

    private void confirmDelete() {
        confirmation = new AlertDialog.Builder(this)
                .setTitle("Удалить запись?")
                .setMessage(running ? "Таймер остановится. Запись не попадёт в историю и календарь."
                        : original.calendarTarget == null ? "Запись исчезнет из ленты событий."
                        : "Dayline удалит запись из ленты и связанного календаря.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить запись", (d, which) -> commit(dao -> {
                    if (!(running ? dao.deleteRunning(id) : dao.deleteClosed(id))) throw new ChangedEntry();
                    return 0L;
                }, false)).create();
        confirmation.setOnDismissListener(d -> confirmation = null);
        confirmation.show();
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
    }

    private void showError(String message) {
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private void commit(java.util.function.ToLongFunction<JournalDao> action, boolean stopNow) {
        if (pending != null) return;
        enableSave(false);
        if (retry != null) retry.setEnabled(false);
        if (delete != null) delete.setEnabled(false);
        Context app = getApplicationContext();
        boolean stoppingMark = stopNow && mark;
        awaitWrite(CompletableFuture.supplyAsync(() -> {
            Journal journal = Journal.get(app);
            long saved = journal.runInTransaction(() -> {
                JournalDao dao = journal.dao();
                if (id > 0) {
                    // A notification or widget can finish a quick restart while this form is open.
                    Entry latest = dao.entry(id);
                    if (latest == null || !Objects.equals(latest.endTs, original.endTs)
                            || latest.startTs != original.startTs || !latest.type.equals(original.type)
                            || !Objects.equals(latest.subcategoryId, original.subcategoryId)
                            || !Objects.equals(latest.comment, original.comment)) throw new ChangedEntry();
                }
                return action.applyAsLong(dao);
            });
            if (running && !stopNow) Tracker.afterTimerEdit(app);
            else Tracker.afterHistoryChange(app);
            if (stopNow) {
                Diagnostics.record(app, stoppingMark ? Diagnostics.BACKGROUND_STOP : Diagnostics.TIMER_STOP);
                if (saved != id) Diagnostics.record(app, Diagnostics.ENTRY_MERGE);
            }
            Diagnostics.record(app, saved == 0 ? Diagnostics.ENTRY_DELETE : Diagnostics.ENTRY_SAVE);
            return saved;
        }));
    }

    private void awaitWrite(CompletableFuture<Long> writing) {
        pending = writing;
        writing.whenComplete((saved, failure) -> runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            pending = null;
            if (failure == null) {
                committed = true;
                setResult(RESULT_OK, saved == 0 ? null : new Intent().putExtra(ENTRY_ID, saved.longValue())
                        .putExtra(RUNNING, running));
                finish();
                return;
            }
            if (failure.getCause() instanceof ChangedEntry) {
                message("Запись изменилась, пока форма была открыта. Откройте её заново.");
                finish();
                return;
            }
            if (save == null) load();
            else {
                enableSave(true);
                if (retry != null) retry.setEnabled(true);
                if (delete != null) delete.setEnabled(true);
            }
            if (save != null && failure.getCause() instanceof IllegalArgumentException invalid) {
                Diagnostics.record(this, Diagnostics.ENTRY_INVALID);
                showError(invalid.getMessage());
            } else message("Не удалось изменить журнал. Проверьте запись и повторите попытку.");
        }));
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return pending;
    }

    private boolean unchangedDraft() {
        return draft.getLong("openedStart") == original.startTs
                && (running || draft.getLong("openedEnd") == original.endTs)
                && Objects.equals(draft.getString("openedType"), original.type)
                && Objects.equals(draft.getString("openedComment"), original.comment)
                && draft.getLong("openedSubject") == (original.subcategoryId == null ? 0 : original.subcategoryId);
    }

    private void captureDraft() {
        if (comment != null) {
            draft = new Bundle();
            draft.putString("zone", zone.getId());
            if (original != null) {
                draft.putLong("openedStart", original.startTs);
                if (!running) draft.putLong("openedEnd", original.endTs);
                draft.putString("openedType", original.type);
                draft.putString("openedComment", original.comment);
                if (original.subcategoryId != null) draft.putLong("openedSubject", original.subcategoryId);
            }
            draft.putString("type", type);
            draft.putBoolean("mark", mark);
            if (subjectId != null) draft.putLong("subject", subjectId);
            start.saveTo(draft);
            if (!running) end.saveTo(draft);
            draft.putString("comment", comment.getText().toString());
            draft.putBoolean("confirmDelete", confirmation != null && confirmation.isShowing());
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        captureDraft();
        out.putBundle("draft", draft);
    }
}
