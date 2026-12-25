package app.dayline;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static app.dayline.Ui.*;

public final class SubcategoryPicker extends JournalActivity {
    private String type;
    private long revision, request;
    private boolean switching, bodyVisible;
    private record Choices(Category parent, List<Subcategory> items, List<Entry> active, long revision) {}

    static Intent intent(Context context, String type, long expected, long revision) {
        Uri uri = new Uri.Builder().scheme("dayline").authority("select")
                .appendPath(type).appendPath(String.valueOf(expected)).appendPath(String.valueOf(revision)).build();
        return new Intent(context, SubcategoryPicker.class).setData(uri)
                .putExtra("type", type).putExtra("expected", expected).putExtra("latest", revision);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        type = getIntent().getStringExtra("type");
        request = getIntent().getLongExtra(Breaks.EXTRA_REQUEST_ID, 0);
        setFinishOnTouchOutside(true);
        setTitle("Выберите подкатегорию");
        background(() -> {
            Journal journal = Journal.get(this);
            JournalDao dao = journal.dao();
            return journal.runInTransaction(() -> new Choices(dao.category(type), dao.subcategories(type),
                    dao.activeForegrounds(), dao.foregroundRevision()));
        }, this::show);
    }

    private void show(Choices choices) {
        long expected = getIntent().getLongExtra("expected", -1);
        long frame = getIntent().getLongExtra("latest", -1);
        long latest = choices.active().isEmpty() ? 0 : choices.active().get(0).id;
        revision = choices.revision();
        if (choices.parent() == null || choices.parent().archived || choices.parent().background
                || (request == 0 && ((frame >= 0 && frame != revision) || (expected >= 0 && expected != latest)))) {
            if (Diagnostics.widgetPicker(this)) Diagnostics.record(this, Diagnostics.WIDGET_STALE);
            message("Таймер уже изменился");
            finish();
            return;
        }

        LinearLayout list = column(this);
        pad(list, 16, 14);
        add(list, text(this, choices.parent().name, 22, INK, true), 0);
        Map<Long, Entry> running = new LinkedHashMap<>();
        for (Entry entry : choices.active()) {
            if (entry.type.equals(type)) running.put(entry.subcategoryId, entry);
        }
        for (Subcategory item : choices.items()) {
            Entry active = running.remove(item.id);
            option(list, item.name, item.id, request == 0 ? active : null);
        }
        if (request == 0) {
            Entry plain = running.remove(null);
            if (choices.items().isEmpty() || plain != null) option(list, choices.parent().name, null, plain);
            // An archived subject remains stoppable until its last open interval ends.
            for (Entry active : running.values()) option(list, active.subcategoryName, active.subcategoryId, active);
        }
        add(list, button(this, "Отмена", false, this::finish), 10);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        setContentView(scroll);
        bodyVisible = true;
        int screen = getResources().getDisplayMetrics().widthPixels;
        getWindow().setLayout(Math.min(dp(this, 400), screen - dp(this, 32)), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void option(LinearLayout list, String name, Long subjectId, Entry active) {
        long expectedId = active == null ? 0 : active.id;
        String label = (active == null ? "▶  " : "■  ") + name;
        add(list, button(this, label, active != null, () -> choose(subjectId, expectedId)), 6);
    }

    @Override public void finish() {
        if (!switching && !isFinishing() && bodyVisible) Diagnostics.record(this, Diagnostics.SUBJECT_CANCEL);
        super.finish();
    }

    private void choose(Long id, long expectedId) {
        if (switching) return;
        switching = true;
        Diagnostics.record(this, Diagnostics.SUBJECT_PICK);
        if (request != 0) {
            Breaks.take(this, request, id, changed -> {
                if (!changed) message("Напоминание уже изменилось");
                finish();
            });
            return;
        }
        background(() -> id == null
                ? Tracker.switchFromWidget(this, type, expectedId, revision, System.currentTimeMillis())
                : Tracker.selectSubject(this, type, id, expectedId, revision, System.currentTimeMillis()),
                changed -> {
                    if (!changed) message("Таймер или список подкатегорий уже изменился");
                    finish();
                }, error -> { switching = false; message("Не удалось переключить таймер"); });
    }
}
