package app.dayline;

import android.app.AlertDialog;
import android.content.*;
import android.os.Bundle;
import android.text.InputFilter;
import android.widget.*;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.api.ApiException;
import java.util.UUID;
import static app.dayline.Ui.*;

public final class TopicActivity extends JournalActivity {
    private static final int CONSENT = 27;
    private EditText topic;
    private TextView queued, status, destination, submit;
    private boolean submitting;
    private String draftToken;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page("Темы для психолога");
        topic = input(this, "Одна тема", saved == null ? "" : saved.getString("draft", ""), false);
        topic.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2000)});
        draftToken = saved == null ? UUID.randomUUID().toString() : saved.getString("token", UUID.randomUUID().toString());
        add(body, topic, 4);
        submit = button(this, "Добавить тему", true, this::enqueue);
        add(body, submit, 10);
        queued = label(this, "");
        add(body, queued, 12);
        destination = button(this, "Указать документ Google", false, this::editDestination);
        add(body, destination, 20);
        add(body, button(this, "Подключить Google", false, this::connect), 8);
        add(body, button(this, "Синхронизировать", false, () -> {
            SyncWork.retryNow(this, SyncWork.Kind.DOCS); message("Синхронизация запланирована");
        }), 8);
        status = label(this, "");
        add(body, status, 10);
    }

    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener listener = (p,k) -> refresh();
    @Override protected void onResume() { super.onResume(); SyncWork.prefs(this).registerOnSharedPreferenceChangeListener(listener); refresh(); }
    @Override protected void onPause() { SyncWork.prefs(this).unregisterOnSharedPreferenceChangeListener(listener); super.onPause(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("draft", topic.getText().toString());
        state.putString("token", draftToken);
    }

    private void refresh() {
        String doc = SyncWork.prefs(this).getString("docId", "");
        destination.setText(doc.isEmpty() ? "Указать документ Google" : "Документ Google · " + doc.substring(0, Math.min(8, doc.length())) + "…");
        status.setText(SyncWork.prefs(this).getString("status_DOCS", doc.isEmpty()
                ? "Темы сохраняются на телефоне. Для отправки укажите один постоянный документ." : ""));
        background(() -> Journal.get(this).dao().topics().size(),
                count -> queued.setText(count == 0 ? "Очередь отправки пуста" : "Ожидают отправки: " + count));
    }

    private void enqueue() {
        if (submitting) return;
        String line = topic.getText().toString().trim();
        if (line.isEmpty() || line.matches("(?s).*[\\p{Cc}\\p{Co}].*")) {
            topic.setError("Введите одну строку текста"); return;
        }
        submitting = true;
        submit.setEnabled(false);
        topic.setEnabled(false);
        TopicRow row = new TopicRow();
        row.token = UUID.nameUUIDFromBytes((draftToken + "\n" + line).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        row.text = line;
        background(() -> {
            Journal.get(this).dao().insertTopic(row);
            try { SyncWork.docs(this); }
            catch (RuntimeException error) { android.util.Log.w("Dayline", "Periodic work will resume the topic queue", error); }
            return true;
        }, ok -> {
            draftToken = UUID.randomUUID().toString();
            topic.setText(""); finishSubmit(); refresh();
            message("Тема сохранена на телефоне");
        }, err -> { finishSubmit(); message("Не удалось добавить тему"); });
    }

    private void finishSubmit() { submitting = false; submit.setEnabled(true); topic.setEnabled(true); }

    private void editDestination() {
        EditText link = input(this, "Ссылка или ID документа", SyncWork.prefs(this).getString("docId", ""), false);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Постоянный документ")
                .setMessage("Все ожидающие и следующие темы будут добавлены в конец этого документа. Нужен доступ на редактирование.")
                .setView(link).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String id = DocsExport.documentId(link.getText().toString());
            if (id == null) { link.setError("Введите ссылку Google Docs или ID документа"); return; }
            v.setEnabled(false);
            background(() -> DocsExport.setDocument(this, id), changed -> {
                v.setEnabled(true);
                if (!changed) { link.setError("Дождитесь подтверждения текущей отправки в прежний документ"); return; }
                dialog.dismiss();
                SyncWork.docs(this);
                refresh();
            }, error -> { v.setEnabled(true); message("Не удалось сохранить документ"); });
        });
    }

    private void connect() {
        Identity.getAuthorizationClient(this).authorize(DocsExport.authorization())
                .addOnSuccessListener(this, result -> {
                    if (!result.hasResolution()) { connected(); return; }
                    try {
                        startIntentSenderForResult(result.getPendingIntent().getIntentSender(), CONSENT,
                                null, 0, 0, 0);
                    } catch (IntentSender.SendIntentException e) { message("Не удалось открыть окно Google"); }
                }).addOnFailureListener(this, err -> message("Не удалось подключить Google. Проверьте сервисы Google Play и настройку OAuth для этой сборки."));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CONSENT || result != RESULT_OK || data == null) return;
        try {
            AuthorizationResult grant = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
            if (grant.getAccessToken() != null) connected();
        } catch (ApiException e) { message("Google не предоставил доступ к документу"); }
    }

    private void connected() {
        SyncWork.prefs(this).edit().remove("status_DOCS").apply();
        SyncWork.docs(this);
        message("Google подключён");
    }
}
