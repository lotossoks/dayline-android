package app.dayline;

import android.content.*;
import android.os.Bundle;
import android.text.*;
import android.widget.*;
import java.time.*;
import static app.dayline.Ui.*;

public final class DayTasksActivity extends JournalActivity {
    private long phaseId;
    private boolean handedOff;
    private EditText draft;
    private TextView export;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        phaseId = getIntent().getLongExtra("phaseId", 0);
        page("Задачи на завтра");
        if (phaseId == 0) {
            background(() -> Journal.get(this).dao().detachedDrafts(), rows -> {
                for (DayDraft row : rows) {
                    String date = Instant.ofEpochMilli(row.detachedEnd).atZone(ZoneId.systemDefault()).toLocalDate().toString();
                    String preview = row.text.isEmpty() ? "Задачи на завтра" : row.text.split("\n", 2)[0];
                    add(body, button(this, date + " · " + preview, false, () -> startActivity(
                            new Intent(this, DayTasksActivity.class).putExtra("phaseId", row.id))), 6);
                }
            });
            return;
        }
        background(() -> Journal.get(this).dao().draft(phaseId), row -> {
            if (row == null) { message("Запись закрытия дня недоступна"); finish(); return; }
            handedOff = row.state != 0;
            draft = input(this, "По одной задаче на строку", row.text, true);
            draft.setEnabled(!handedOff);
            add(body, draft, 8);
            if (handedOff) {
                add(body, label(this, "Список передан в Google Keep"), 12);
                export = button(this, "Передать ещё раз", false, this::confirmRepeat);
                add(body, export, 8);
                return;
            }
            draft.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    String value = s.toString();
                    background(() -> { Journal.get(DayTasksActivity.this).dao().saveDraft(phaseId, value); return true; }, ok -> {});
                }
                @Override public void afterTextChanged(Editable s) {}
            });
            export = button(this, "Передать в Google Keep", true, () -> share(false));
            add(body, export, 12);
        });
    }

    static Intent shareIntent(String date, String text) {
        String title = "Задачи на завтра · " + date;
        return new Intent(Intent.ACTION_SEND).setPackage("com.google.android.keep").setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text);
    }

    private void confirmRepeat() {
        new android.app.AlertDialog.Builder(this).setMessage("Keep откроет новую заметку. Передать этот список повторно?")
                .setNegativeButton("Отмена", null).setPositiveButton("Передать", (d,w) -> share(true)).show();
    }

    private void share(boolean repeat) {
        String lines = draft.getText().toString().trim();
        if (lines.isEmpty()) { draft.setError("Введите хотя бы одну задачу"); return; }
        export.setEnabled(false);
        background(() -> {
            JournalDao dao = Journal.get(this).dao();
            DayDraft saved = dao.draft(phaseId);
            if (saved == null || (saved.state != 0 && !repeat)) return null;
            dao.saveDraft(phaseId, lines);
            Entry event = dao.entry(phaseId);
            return event == null ? saved.detachedEnd : event.endTs;
        }, end -> {
            if (end == null) {
                export.setEnabled(true);
                confirmRepeat();
                return;
            }
            String date = Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()).toLocalDate().toString();
            try {
                startActivity(shareIntent(date, lines));
            } catch (ActivityNotFoundException e) {
                export.setEnabled(true);
                message("Установите Google Keep. Черновик сохранён.");
                return;
            }
            handedOff = true;
            draft.setEnabled(false);
            // ACTION_SEND acknowledges handoff only. Keep controls saving its new note.
            background(() -> { Journal.get(this).dao().finishDraft(phaseId); return true; },
                    ok -> finish());
        }, err -> { export.setEnabled(true); message("Не удалось прочитать черновик"); });
    }
}
