package app.dayline;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import static app.dayline.Ui.*;

public final class BackupActivity extends JournalActivity {
    private static final int EXPORT = 81;
    private static final int IMPORT = 82;
    private TextView save, restore, status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page("Резервная копия");
        add(body, label(this, "В файл входят категории, история, метрики и черновики закрытия дня. "
                + "Активный таймер сохраняется в файле как закрытая запись и продолжает идти на телефоне."), 4);
        add(body, label(this, "Очередь тем для психолога, аккаунты и настройки синхронизации остаются "
                + "на устройстве."), 8);
        save = button(this, "Сохранить копию", true, () -> pick(EXPORT));
        restore = button(this, "Восстановить из копии", false, () -> pick(IMPORT));
        add(body, save, 16);
        add(body, restore, 8);
        status = label(this, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(body, status, 8);
    }

    private void pick(int request) {
        Intent intent = request == EXPORT
                ? new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                        .putExtra(Intent.EXTRA_TITLE, "dayline-backup-" + LocalDate.now() + ".json")
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException unavailable) {
            message("Приложение «Файлы» недоступно.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == EXPORT) export(data.getData());
        if (request == IMPORT) review(data.getData());
    }

    private void export(Uri uri) {
        busy(true, "Сохраняем копию…");
        Context context = getApplicationContext();
        background(() -> {
            try (OutputStream output = context.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("Файл недоступен.");
                JournalBackup.write(Journal.get(context), output, System.currentTimeMillis());
            }
            return true;
        }, saved -> busy(false, "Резервная копия сохранена."),
                error -> failed("Не удалось сохранить копию. Выберите другое место и повторите."));
    }

    private void review(Uri uri) {
        busy(true, "Проверяем файл…");
        Context context = getApplicationContext();
        background(() -> {
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Файл недоступен.");
                return JournalBackup.read(context, input, System.currentTimeMillis());
            }
        }, this::confirm, error -> failed("Не удалось прочитать файл. Выберите резервную копию Dayline."));
    }

    private void confirm(JournalBackup.Snapshot snapshot) {
        busy(false, "");
        new AlertDialog.Builder(this).setTitle("Заменить журнал?")
                .setMessage("Категории, история, метрики и черновики на этом устройстве будут заменены "
                        + "содержимым копии. Текущий таймер остановится. Записи из копии будут доступны в журнале.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Восстановить", (dialog, button) -> apply(snapshot))
                .show();
    }

    private void apply(JournalBackup.Snapshot snapshot) {
        busy(true, "Восстанавливаем журнал…");
        Context context = getApplicationContext();
        background(() -> {
            synchronized (CalendarExport.class) {
                synchronized (Tracker.class) {
                    JournalBackup.restore(Journal.get(context), snapshot);
                    try {
                        Tracker.afterRestore(context);
                    } catch (RuntimeException error) {
                        Log.w("Dayline", "Journal restored, but the views could not refresh");
                        return false;
                    }
                }
            }
            return true;
        }, refreshed -> busy(false, refreshed ? "Журнал восстановлен." : "Журнал восстановлен. Откройте его заново."),
                error -> failed("Не удалось восстановить журнал. Текущие записи сохранены."));
    }

    private void busy(boolean running, String text) {
        save.setEnabled(!running);
        restore.setEnabled(!running);
        status.setText(text);
    }

    private void failed(String text) {
        busy(false, "");
        new AlertDialog.Builder(this).setTitle("Ошибка резервного копирования").setMessage(text)
                .setPositiveButton("Понятно", null).show();
    }
}
