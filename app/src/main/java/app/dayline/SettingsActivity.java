package app.dayline;

import android.Manifest;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.*;
import app.dayline.core.BreakRules;
import java.util.*;
import static app.dayline.Ui.*;

public final class SettingsActivity extends JournalActivity {
    private static final int CALENDAR_PERMISSION = 21;
    private boolean syncing;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page("Настройки");
        load();
    }

    private void load() {
        body.removeAllViews();
        LinearLayout journal = SettingsRows.section(body, "Журнал");
        SettingsRows.link(journal, "Категории", "Занятия и подкатегории", null,
                () -> openCategories(false));
        SettingsRows.link(journal, "Фоновые отметки", "Состояния, которые можно отмечать параллельно", null,
                () -> openCategories(true));

        LinearLayout widget = SettingsRows.section(body, "Виджеты");
        SettingsRows.link(widget, "Добавить виджет на рабочий стол", null, null,
                () -> background(() -> Journal.get(this).dao().categories(), this::pinWidget));

        LinearLayout breaks = SettingsRows.section(body, "Перерывы");
        int minutes = Breaks.threshold(this);
        TextView threshold = text(this, "Напомнить через " + minutes + " мин", 16, INK, true);
        add(breaks, threshold, 10);
        SeekBar slider = new SeekBar(this);
        slider.setContentDescription("Порог перерыва в минутах");
        slider.setMin(BreakRules.MIN_THRESHOLD);
        slider.setMax(BreakRules.MAX_THRESHOLD);
        slider.setProgress(minutes);
        add(breaks, slider, 8);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                threshold.setText("Напомнить через " + progress + " мин");
                if (fromUser) Breaks.setThreshold(SettingsActivity.this, progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        SettingsRows.link(breaks, "Уведомления Android", null, null, () ->
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));

        LinearLayout calendar = SettingsRows.section(body, "Google Календарь");
        String selected = SyncWork.prefs(this).getString("calendarName", "");
        SettingsRows.link(calendar, "Выбрать календарь", selected.isEmpty() ? null : selected, null, this::chooseCalendar);
        String status = syncing ? "Запрашиваем синхронизацию…"
                : SyncWork.prefs(this).getString("status_CALENDAR", "");
        SettingsRows.link(calendar, "Синхронизировать", status.isEmpty() ? null : status, null, () -> {
            if (!CalendarExport.permitted(this) || !SyncWork.prefs(this).contains("calendarId")) {
                chooseCalendar();
                return;
            }
            if (syncing) return;
            syncing = true;
            load();
            background(() -> CalendarExport.retryAll(getApplicationContext()), result -> {
                syncing = false;
                load();
            }, error -> {
                syncing = false;
                load();
                message("Не удалось запросить синхронизацию");
            });
        });
        SettingsRows.link(calendar, "Сверка календаря", "Проверить отправку, изменения и пропуски", null, () -> {
            if (!CalendarExport.permitted(this) || !SyncWork.prefs(this).contains("calendarId")) chooseCalendar();
            else startActivity(new Intent(this, CalendarReviewActivity.class));
        });

        LinearLayout data = SettingsRows.section(body, "Данные");
        SettingsRows.link(data, "Диагностика", "Запись действий и выгрузка отчёта", null,
                () -> startActivity(new Intent(this, DiagnosticsActivity.class)));
        SettingsRows.link(data, "Резервная копия", null, null, () -> startActivity(new Intent(this, BackupActivity.class)));
    }

    private void openCategories(boolean marks) {
        startActivity(new Intent(this, CategorySettingsActivity.class).putExtra(CategorySettingsActivity.MARKS, marks));
    }

    private void pinWidget(List<Category> categories) {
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
                Diagnostics.record(this, Diagnostics.CALENDAR_SELECT);
                SyncWork.calendar(this); load();
            }).show();
        });
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != CALENDAR_PERMISSION) return;
        if (CalendarExport.permitted(this)) chooseCalendar();
        else {
            Diagnostics.record(this, Diagnostics.CALENDAR_DENIED);
            new AlertDialog.Builder(this).setTitle("Доступ к календарю выключен")
                .setMessage("Журнал работает на телефоне. Для синхронизации разрешите Dayline доступ к календарю.")
                .setPositiveButton("Открыть настройки", (d,w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())))).setNegativeButton("Позже", null).show();
        }
    }
}
