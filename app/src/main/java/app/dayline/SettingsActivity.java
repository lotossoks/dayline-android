package app.dayline;

import android.Manifest;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
import app.dayline.core.BreakRules;
import java.util.*;
import static app.dayline.Ui.*;

public final class SettingsActivity extends JournalActivity {
    private static final int CALENDAR_PERMISSION = 21;
    private static final String[] ROLES = {"other", "work", "study", "break", "sleep"};
    private static final String[] ROLE_NAMES = {"Обычная активность", "Работа", "Учёба", "Перерыв", "Сон"};
    private final List<Category> categories = new ArrayList<>();

    @Override protected void onCreate(Bundle state) { super.onCreate(state); page("Настройки"); load(); }

    private void load() {
        background(() -> Journal.get(this).dao().categories(), rows -> {
            categories.clear();
            categories.addAll(rows);
            body.removeAllViews();
            add(body, text(this, "Категории", 20, INK, true), 0);
            for (Category cat : categories) {
                TextView edit = button(this, cat.name, false, () -> edit(cat));
                edit.setTextColor(INK);
                add(body, edit, 6);
            }
            add(body, button(this, "Добавить категорию", false, () -> edit(null)), 8);
            add(body, button(this, "Резервная копия", false, () -> startActivity(new Intent(this, BackupActivity.class))), 8);
            add(body, button(this, "Добавить виджет на рабочий стол", false, this::pinWidget), 8);
            add(body, text(this, "Перерывы", 20, INK, true), 24);
            int minutes = Breaks.threshold(this);
            TextView threshold = label(this, "Напомнить через " + minutes + " мин");
            add(body, threshold, 8);
            SeekBar slider = new SeekBar(this);
            slider.setContentDescription("Порог перерыва в минутах");
            slider.setMin(BreakRules.MIN_THRESHOLD);
            slider.setMax(BreakRules.MAX_THRESHOLD);
            slider.setProgress(minutes);
            add(body, slider, 8);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    threshold.setText("Напомнить через " + progress + " мин");
                    if (fromUser) Breaks.setThreshold(SettingsActivity.this, progress);
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
            });
            add(body, button(this, "Настроить уведомления Android", false, () ->
                    startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()))), 6);
            add(body, text(this, "Google Календарь", 20, INK, true), 24);
            String selected = SyncWork.prefs(this).getString("calendarName", "");
            add(body, button(this, selected.isEmpty() ? "Выбрать календарь" : "Календарь · " + selected, false, this::chooseCalendar), 8);
            add(body, button(this, "Синхронизировать", false, () -> {
                if (!CalendarExport.permitted(this) || !SyncWork.prefs(this).contains("calendarId")) { chooseCalendar(); return; }
                SyncWork.retryNow(this, SyncWork.Kind.CALENDAR);
                message("Поставили в очередь повторную запись в календарь");
            }), 6);
            String status = SyncWork.prefs(this).getString("status_CALENDAR", "");
            if (!status.isEmpty()) add(body, label(this, status), 8);
        });
    }

    private void pinWidget() {
        AppWidgetManager manager = getSystemService(AppWidgetManager.class);
        if (manager == null) return;
        ComponentName compact = new ComponentName(this, CompactTimerWidget.class);
        int[] placed = manager.getAppWidgetIds(compact);
        List<String> labels = new ArrayList<>();
        labels.add("Добавить полный виджет");
        labels.add("Добавить компактный виджет");
        for (int id : placed) {
            Set<String> types = TimerWidget.selectedTypes(this, id, categories, true);
            List<String> names = new ArrayList<>();
            for (Category category : categories) if (types.contains(category.type)) names.add(category.name);
            labels.add("Настроить №" + id + " · " + String.join(", ", names));
        }
        new AlertDialog.Builder(this).setTitle("Виджеты рабочего стола")
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    if (index >= 2) {
                        startActivity(new Intent(this, WidgetConfigActivity.class).setAction(TimerWidget.RECONFIGURE)
                                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, placed[index - 2]));
                        return;
                    }
                    ComponentName provider = index == 1 ? compact
                            : new ComponentName(this, TimerWidget.class);
                    if (manager.isRequestPinAppWidgetSupported()) {
                        PendingIntent configure = null;
                        if (index == 1) {
                            // The launcher fills in the new appWidgetId when pinning succeeds.
                            Intent edit = new Intent(this, WidgetConfigActivity.class).setAction(TimerWidget.RECONFIGURE);
                            int flags = PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_CANCEL_CURRENT;
                            if (android.os.Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                            configure = PendingIntent.getActivity(this, 0, edit, flags);
                        }
                        if (manager.requestPinAppWidget(provider, null, configure)) return;
                    }
                    message("Зажмите свободное место на рабочем столе и выберите Dayline в списке виджетов.");
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void edit(Category existing) {
        boolean fresh = existing == null;
        LinearLayout form = column(this); pad(form, 18, 12);
        ScrollView scroll = new ScrollView(this); scroll.addView(form);
        EditText name = input(this, "Название категории", fresh ? "" : existing.name, false);
        EditText title = input(this, "Как в приложении", fresh ? "" : existing.calendarTitle, false);
        EditText color = input(this, "#216B58", fresh ? "#216B58" : String.format(Locale.ROOT, "#%06X", existing.color & 0xffffff), false);
        add(form, label(this, "Название кнопки"), 0); add(form, name, 4);
        add(form, label(this, "Название в календаре"), 12); add(form, title, 4);
        add(form, label(this, "Цвет в календаре · #RRGGBB"), 12); add(form, color, 4);
        add(form, label(this, "Если календарь ограничивает палитру, используется ближайший цвет."), 4);
        add(form, label(this, "Роль для перерывов и закрытия дня"), 12);
        Spinner role = new Spinner(this);
        ArrayAdapter<String> options = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, ROLE_NAMES);
        role.setAdapter(options);
        role.setSelection(fresh ? 0 : Math.max(0, Arrays.asList(ROLES).indexOf(existing.role)));
        if (!fresh && Arrays.asList("sleep","break","work","move").contains(existing.type)) role.setEnabled(false);
        add(form, role, 4);
        Switch remind = new Switch(this);
        remind.setText("Напоминать о перерыве");
        remind.setChecked(!fresh && existing.remindBreak);
        add(form, remind, 12);
        if (fresh) {
            // Role supplies the initial choice until the user chooses their own value.
            CompoundButton.OnCheckedChangeListener manualChoice = (button, checked) ->
                    role.setOnItemSelectedListener(null);
            remind.setOnCheckedChangeListener(manualChoice);
            role.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> adapter, View view, int index, long id) {
                    remind.setOnCheckedChangeListener(null);
                    remind.setChecked(Category.defaultBreakReminder(ROLES[index]));
                    remind.setOnCheckedChangeListener(manualChoice);
                }
                @Override public void onNothingSelected(AdapterView<?> adapter) {}
            });
        }
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(fresh ? "Новая категория" : existing.name).setView(scroll)
                .setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        if (!fresh) dlg.setButton(AlertDialog.BUTTON_NEUTRAL, "Подкатегории", (dialog, which) -> {});
        dlg.show();
        if (!fresh) dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> startActivity(
                new Intent(this, SubcategorySettings.class).putExtra("type", existing.type).putExtra("name", existing.name)));
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = name.getText().toString().trim(), hex = color.getText().toString().trim();
            if (label.isEmpty()) { name.setError("Введите название"); return; }
            for (Category other : categories) if ((fresh || !other.type.equals(existing.type)) && other.name.equalsIgnoreCase(label)) {
                name.setError("Такая категория уже есть"); return;
            }
            if (!hex.matches("#[0-9A-Fa-f]{6}")) { color.setError("Например, #216B58"); return; }
            Category change = new Category();
            change.type = fresh ? UUID.randomUUID().toString() : existing.type;
            change.name = label;
            change.calendarTitle = title.getText().toString().trim();
            if (change.calendarTitle.isEmpty()) change.calendarTitle = label;
            change.color = Color.parseColor(hex);
            change.role = ROLES[role.getSelectedItemPosition()];
            change.remindBreak = remind.isChecked();
            v.setEnabled(false);
            background(() -> {
                Journal.get(this).dao().saveCategory(change);
                Tracker.notifyViews(this); Breaks.refresh(this);
                return true;
            }, ok -> { dlg.dismiss(); load(); }, err -> { v.setEnabled(true); message("Не удалось сохранить категорию"); });
        });
    }

    private void chooseCalendar() {
        if (!CalendarExport.permitted(this)) {
            requestPermissions(new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR}, CALENDAR_PERMISSION);
            return;
        }
        background(() -> CalendarExport.targets(this), rows -> {
            if (rows.isEmpty()) {
                new AlertDialog.Builder(this).setTitle("Нет доступного календаря Google")
                        .setMessage("Добавьте Google-аккаунт в настройках Android и включите синхронизацию календаря. Записанные занятия останутся в очереди.")
                        .setPositiveButton("Понятно", null).show();
                return;
            }
            String[] names = new String[rows.size()];
            for (int i=0; i<rows.size(); i++) names[i] = rows.get(i).toString();
            new AlertDialog.Builder(this).setTitle("Куда записывать занятия").setItems(names, (d, index) -> {
                CalendarExport.Target choice = rows.get(index);
                SyncWork.prefs(this).edit().putLong("calendarId", choice.id).putString("calendarAccount", choice.account)
                        .putString("calendarName", choice.toString()).remove("status_CALENDAR").apply();
                SyncWork.calendar(this); load();
            }).show();
        });
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != CALENDAR_PERMISSION) return;
        if (CalendarExport.permitted(this)) chooseCalendar();
        else new AlertDialog.Builder(this).setTitle("Доступ к календарю выключен")
                .setMessage("Журнал работает на телефоне. Для синхронизации разрешите Dayline доступ к календарю.")
                .setPositiveButton("Открыть настройки", (d,w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())))).setNegativeButton("Позже", null).show();
    }
}
