package app.dayline;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.List;
import static app.dayline.Ui.*;

public final class SubcategoryPicker extends JournalActivity {
    private String type;
    private long expected, revision;
    private boolean switching;
    private record Choices(Category parent, List<Subcategory> items, Entry current) {}

    static Intent intent(Context context, String type, long expected, long revision) {
        Uri uri = new Uri.Builder().scheme("dayline").authority("select")
                .appendPath(type).appendPath(String.valueOf(expected)).appendPath(String.valueOf(revision)).build();
        return new Intent(context, SubcategoryPicker.class).setData(uri)
                .putExtra("type", type).putExtra("expected", expected).putExtra("latest", revision);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        type = getIntent().getStringExtra("type");
        expected = getIntent().getLongExtra("expected", -1);
        revision = getIntent().getLongExtra("latest", -1);
        setFinishOnTouchOutside(true);
        setTitle("Выберите подкатегорию");
        background(() -> {
            JournalDao dao = Journal.get(this).dao();
            return new Choices(dao.category(type), dao.subcategories(type), dao.active());
        }, this::show);
    }

    private void show(Choices choices) {
        Entry active = choices.current();
        if (choices.parent() == null || (expected >= 0 && (active == null ? 0 : active.id) != expected)) {
            message("Таймер уже изменился");
            finish();
            return;
        }
        LinearLayout list = column(this);
        pad(list, 16, 14);
        add(list, text(this, choices.parent().name, 22, INK, true), 0);
        boolean running = active != null && type.equals(active.type);
        boolean hasStop = false;
        for (Subcategory item : choices.items()) {
            boolean selected = running && java.util.Objects.equals(active.subcategoryId, item.id);
            hasStop |= selected;
            add(list, button(this, (selected ? "■  " : "▶  ") + item.name, selected, () -> choose(item.id)), 6);
        }
        if (running && !hasStop) add(list, button(this, "■  Остановить текущую запись", true, () -> choose(null)), 6);
        add(list, button(this, "Отмена", false, this::finish), 10);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        setContentView(scroll);
        int screen = getResources().getDisplayMetrics().widthPixels;
        getWindow().setLayout(Math.min(dp(this, 400), screen - dp(this, 32)), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void choose(Long id) {
        if (switching) return;
        switching = true;
        long request = getIntent().getLongExtra(Breaks.EXTRA_REQUEST_ID, 0);
        if (request != 0) {
            Breaks.take(this, request, id, changed -> {
                if (!changed) message("Напоминание уже изменилось");
                finish();
            });
            return;
        }
        background(() -> id == null
                ? Tracker.switchFromWidget(this, type, expected, revision, System.currentTimeMillis())
                : Tracker.selectSubject(this, type, id, expected, revision, System.currentTimeMillis()),
                changed -> {
                    if (!changed) message("Таймер или список подкатегорий уже изменился");
                    finish();
                }, error -> { switching = false; message("Не удалось переключить таймер"); });
    }
}
