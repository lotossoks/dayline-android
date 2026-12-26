package app.dayline;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import static app.dayline.Ui.*;

public final class DiagnosticsActivity extends JournalActivity {
    private static final int EXPORT = 83;
    private Switch recording;
    private TextView save, clear, count, status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page("Диагностика");
        LinearLayout summary = card(this);
        add(body, summary, 0);
        add(summary, text(this, "Сводка за 7 дней", 17, INK, true), 0);
        add(summary, label(this, "Сколько занятий длилось меньше минуты и сколько раз то же занятие "
                + "начиналось снова в течение минуты."), 6);
        add(summary, label(this, "Также в отчёте — версии Dayline и Android, разрешения и очередь календаря."), 8);

        LinearLayout details = card(this);
        add(body, details, 12);
        recording = new Switch(this);
        recording.setText("Записывать действия");
        recording.setTextColor(INK);
        recording.setTextSize(16);
        recording.setMinimumHeight(dp(this, 48));
        recording.setChecked(Diagnostics.enabled(this));
        recording.setOnCheckedChangeListener((view, checked) -> {
            Diagnostics.setEnabled(this, checked);
            refreshCount();
        });
        add(details, recording, 0);
        add(details, label(this, "На телефоне хранятся последние "
                + Diagnostics.LIMIT + " действий. Когда список заполнится, каждое новое действие заменит самое старое. Выключение записи сохранит список."), 4);
        count = label(this, "");
        add(details, count, 10);
        clear = button(this, "Очистить действия", false, () -> {
            Diagnostics.clear(this);
            refreshCount();
            status.setText("Действия удалены с телефона. Журнал занятий сохранён.");
        });
        add(details, clear, 8);

        add(body, label(this, "В JSON нет названий, комментариев и адресов почты. "
                + "Вы сами выбираете, где сохранить файл и кому его передать."), 16);
        save = button(this, "Сохранить отчёт", true, this::pick);
        add(body, save, 12);
        status = label(this, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(body, status, 8);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshCount();
    }

    private void refreshCount() {
        int n = Diagnostics.count(this);
        count.setText(n == 0 ? "Действий пока нет" : "На телефоне · " + n + " из " + Diagnostics.LIMIT);
        clear.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    }

    private void pick() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, "dayline-diagnostics-" + LocalDate.now() + ".json");
        status.setText("");
        try {
            startActivityForResult(intent, EXPORT);
        } catch (ActivityNotFoundException unavailable) {
            status.setText("Приложение «Файлы» недоступно.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EXPORT || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        busy(true, "Сохраняем отчёт…");
        Context context = getApplicationContext();
        background(() -> {
            try (OutputStream output = context.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("Файл недоступен.");
                Diagnostics.write(context, Journal.get(context), output, System.currentTimeMillis());
            }
            return true;
        }, saved -> busy(false, "Отчёт сохранён."),
                error -> busy(false, "Не удалось сохранить отчёт. Выберите другое место и повторите."));
    }

    private void busy(boolean running, String text) {
        save.setEnabled(!running);
        recording.setEnabled(!running);
        clear.setEnabled(!running);
        status.setText(text);
        refreshCount();
    }
}
