package app.dayline;

import android.app.AlertDialog;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import static app.dayline.Ui.*;

public final class SubcategorySettings extends JournalActivity {
    private String type;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        type = getIntent().getStringExtra("type");
        page("Подкатегории");
        load();
    }

    private void load() {
        JournalDao dao = Journal.get(this).dao();
        background(() -> dao.subcategories(type), items -> {
            body.removeAllViews();
            add(body, text(this, getIntent().getStringExtra("name"), 20, INK, true), 2);
            for (Subcategory item : items)
                add(body, button(this, item.name, false, () -> edit(item)), 6);
            add(body, button(this, "Добавить подкатегорию", true, () -> edit(null)), 12);
        });
    }

    private void edit(Subcategory item) {
        LinearLayout content = column(this);
        pad(content, 18, 8);
        EditText input = input(this, "Название", item == null ? "" : item.name, false);
        add(content, input, 0);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(item == null ? "Новая подкатегория" : "Подкатегория")
                .setView(content).setPositiveButton("Сохранить", null).setNegativeButton("Отмена", null);
        if (item != null) builder.setNeutralButton("Убрать из списка", (d, w) -> confirmArchive(item));
        AlertDialog dialog = builder.show();
        TextView save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) { input.setError("Введите название"); return; }
            save.setEnabled(false);
            background(() -> {
                long id = Journal.get(this).dao().saveSubcategory(type, item == null ? 0 : item.id, name);
                Tracker.notifyViews(this);
                return id;
            }, id -> { dialog.dismiss(); load(); }, e -> { save.setEnabled(true); input.setError(e.getMessage()); });
        });
    }

    private void confirmArchive(Subcategory item) {
        new AlertDialog.Builder(this).setTitle("Убрать «" + item.name + "» из списка?")
                .setMessage("Прошлые записи с этим названием сохранятся.")
                .setNegativeButton("Отмена", null).setPositiveButton("Убрать", (d, w) -> background(() -> {
                    Journal.get(this).dao().archiveSubcategory(item.id);
                    Tracker.notifyViews(this);
                    return true;
                }, done -> load())).show();
    }
}
