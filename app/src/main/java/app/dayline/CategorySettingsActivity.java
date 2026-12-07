package app.dayline;

import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import static app.dayline.Ui.*;

public final class CategorySettingsActivity extends JournalActivity {
    static final String MARKS = "background";
    private boolean marks;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        marks = getIntent().getBooleanExtra(MARKS, false);
        page(marks ? "Фоновые отметки" : "Категории");
    }

    @Override protected void onResume() {
        super.onResume();
        JournalDao dao = Journal.get(this).dao();
        background(() -> marks ? dao.backgroundCategories() : dao.categories(), items -> {
            body.removeAllViews();
            add(body, button(this, marks ? "Добавить отметку" : "Добавить категорию", true, () -> edit(null)), 0);
            if (items.isEmpty()) {
                add(body, text(this, marks ? "Пока нет фоновых отметок" : "Пока нет категорий", 16, MUTED, false), 16);
                return;
            }
            LinearLayout list = card(this);
            pad(list, 12, 4);
            add(body, list, 12);
            for (Category item : items) SettingsRows.link(list, item.name, null, item.color, () -> edit(item));
        });
    }

    private void edit(Category item) {
        Intent intent = new Intent(this, CategoryEditorActivity.class).putExtra(MARKS, marks);
        if (item != null) intent.putExtra(CategoryEditorActivity.TYPE, item.type);
        startActivity(intent);
    }
}
