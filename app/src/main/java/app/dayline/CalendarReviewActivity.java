package app.dayline;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.dayline.core.TimeMath;
import java.time.ZoneId;
import java.util.*;
import static app.dayline.Ui.*;

public final class CalendarReviewActivity extends JournalActivity {
    private static final int PAGE_SIZE = 25;
    private final Set<Long> chosen = new HashSet<>();
    private boolean allHistory;
    private int visible = PAGE_SIZE;
    private CalendarExport.Review review;
    private TextView restore;
    private String response;
    private static final int EDIT = 1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page("Сверка календаря");
        if (state != null) {
            allHistory = state.getBoolean("all");
            visible = state.getInt("visible", PAGE_SIZE);
            long[] checked = state.getLongArray("chosen");
            if (checked != null) for (long id : checked) chosen.add(id);
        }
        check();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("all", allHistory);
        state.putInt("visible", visible);
        state.putLongArray("chosen", chosen.stream().mapToLong(Long::longValue).toArray());
        super.onSaveInstanceState(state);
    }

    private void check() {
        busy("Проверяем календарь телефона…");
        long from = allHistory ? 0 : CalendarExport.recentStart();
        background(() -> CalendarExport.review(getApplicationContext(), from), result -> {
            review = result;
            Set<Long> missing = new HashSet<>();
            for (Entry entry : result.missing()) missing.add(entry.id);
            chosen.retainAll(missing);
            render();
        }, this::failed);
    }

    private void busy(String message) {
        body.removeAllViews();
        TextView status = text(this, message, 16, INK, true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(body, status, 12);
    }

    private void failed(Exception error) {
        busy(error instanceof SyncWork.NeedsSetup ? error.getMessage()
                : "Не удалось проверить календарь телефона. Попробуйте ещё раз.");
        add(body, button(this, "Повторить сверку", false, this::check), 12);
    }

    private void render() {
        body.removeAllViews();
        LinearLayout filters = row(this);
        filters.setBackground(bg(MINT, 0, 16, this));
        pad(filters, 3, 3);
        weight(filters, period("7 дней", false));
        weight(filters, period("Всё время", true));
        add(body, filters, 4);
        LinearLayout summary = card(this);
        add(summary, text(this, review.target().name, 17, INK, true), 0);
        add(summary, label(this, review.target().account), 4);
        add(summary, text(this, "Проверено " + review.checked() + "  ·  Пропусков " + review.missing().size(),
                16, GREEN, true), 12);
        add(summary, text(this, "Ждут синхронизации · " + review.waiting().size(), 16, INK, true), 6);
        if (review.unknown() > 0) add(summary, label(this, "Состояние недоступно для " + review.unknown() + " записей."), 4);
        add(summary, label(this, "Проверяем данные Android. Наличие события на сервере можно проверить в Google Календаре."), 6);
        add(body, summary, 12);
        if (response != null) {
            TextView result = text(this, response, 14, INK, false);
            result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            add(body, result, 10);
        }
        LinearLayout actions = row(this);
        weight(actions, button(this, "Синхронизировать", true, this::synchronize));
        actions.addView(new android.widget.Space(this), new LinearLayout.LayoutParams(dp(this, 8), 1));
        weight(actions, button(this, "Проверить ещё раз", false, () -> { response = null; check(); }));
        add(body, actions, 12);
        if (!review.missing().isEmpty()) {
            add(body, text(this, "Какие записи восстановить?", 17, INK, true), 18);
            add(body, label(this, "Здесь могут быть события, которые вы сами удалили. "
                    + "Проверьте, что их нет и в Google, чтобы избежать дублей."), 4);
            LinearLayout rows = card(this);
            pad(rows, 10, 4);
            add(body, rows, 8);
            for (int i = 0; i < Math.min(visible, review.missing().size()); i++) {
                Entry entry = review.missing().get(i);
                CheckBox item = new CheckBox(this);
                item.setText(describe(entry));
                item.setTextColor(INK);
                item.setTextSize(15);
                item.setMinHeight(dp(this, 56));
                item.setButtonTintList(ColorStateList.valueOf(GREEN));
                pad(item, 6, 10);
                item.setChecked(chosen.contains(entry.id));
                item.setOnCheckedChangeListener((box, on) -> {
                    if (on) chosen.add(entry.id);
                    else chosen.remove(entry.id);
                    updateRestore();
                });
                add(rows, item, 0);
            }
            restore = button(this, "Восстановить выбранные", true, this::restoreChosen);
            add(body, restore, 10);
            updateRestore();
        }
        if (!review.conflicts().isEmpty()) {
            LinearLayout conflicts = SettingsRows.section(body, "Связь с событием не подтверждена");
            add(conflicts, label(this, "Проверьте эти записи вручную. Dayline не будет создавать копии."), 8);
            for (int i = 0; i < Math.min(visible, review.conflicts().size()); i++)
                add(conflicts, text(this, describe(review.conflicts().get(i)), 15, INK, false), 12);
            gap(conflicts, 8);
        }
        List<Entry> waiting = new ArrayList<>(review.waiting());
        waiting.removeAll(new HashSet<>(review.different()));
        if (!review.different().isEmpty()) showLinked("Отличаются от Dayline",
                "Изменилось время, название или описание. Откройте запись, чтобы отправить сохранённую версию.", review.different());
        if (!waiting.isEmpty()) showLinked("Ожидают отправки",
                "Android ещё не подтвердил синхронизацию. Нажмите на запись, чтобы проверить её отдельно.", waiting);
        if (visible < Collections.max(Arrays.asList(review.missing().size(), review.conflicts().size(),
                waiting.size(), review.different().size())))
            add(body, button(this, "Показать ещё", false, () -> { visible += PAGE_SIZE; render(); }), 10);
    }

    private void showLinked(String title, String hint, List<Entry> entries) {
        add(body, text(this, title, 17, INK, true), 18);
        add(body, label(this, hint), 4);
        for (int i = 0; i < Math.min(entries.size(), visible); i++) {
            Entry entry = entries.get(i);
            TextView button = button(this, describe(entry), false, () ->
                    startActivityForResult(new Intent(this, EntryEditorActivity.class)
                            .putExtra(EntryEditorActivity.ENTRY_ID, entry.id), EDIT));
            button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            add(body, button, 8);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == EDIT) { response = null; check(); }
    }

    private void synchronize() {
        busy("Запрашиваем синхронизацию Google…");
        background(() -> CalendarExport.retryAll(getApplicationContext(), allHistory), result -> {
            response = result;
            check();
        }, this::failed);
    }

    private TextView period(String label, boolean all) {
        TextView filter = button(this, label, allHistory == all, () -> {
            if (allHistory == all) return;
            response = null;
            allHistory = all;
            visible = PAGE_SIZE;
            chosen.clear();
            check();
        });
        filter.setSelected(allHistory == all);
        return filter;
    }

    private String describe(Entry row) {
        ZoneId zone = ZoneId.systemDefault();
        String title = review.titles().get(row.type);
        if (row.subcategoryName != null) title += " · " + row.subcategoryName;
        boolean sameDay = TimeMath.day(row.startTs, zone).equals(TimeMath.day(row.endTs, zone));
        return title + "\n" + TimeMath.dateTime(row.startTs, zone) + " – "
                + (sameDay ? TimeMath.at(row.endTs, zone) : TimeMath.dateTime(row.endTs, zone));
    }

    private void updateRestore() {
        String title = chosen.isEmpty() ? "Восстановить выбранные" : "Восстановить выбранные (" + chosen.size() + ")";
        restore.setText(title);
        restore.setContentDescription(title);
        restore.setEnabled(!chosen.isEmpty());
        restore.setAlpha(chosen.isEmpty() ? 0.5f : 1f);
    }

    private void restoreChosen() {
        Set<Long> ids = new HashSet<>(chosen);
        busy("Восстанавливаем записи…");
        background(() -> CalendarExport.restore(getApplicationContext(), review, ids), result -> {
            response = result;
            chosen.clear();
            check();
        }, this::failed);
    }
}
