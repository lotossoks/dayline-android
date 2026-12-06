package app.dayline;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.dayline.core.BreakRules;
import java.util.function.Consumer;

public final class BreakActivity extends Activity {
    private static final String TAKE = "Взял перерыв";
    private static final String SKIP = "Пропускаю сегодня";

    private LinearLayout card;
    private long requestId;
    private int generation;
    private boolean submitting;
    private AlertDialog confirmation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        readRequest();
        LinearLayout content = Ui.column(this);
        Ui.pad(content, 20, 24);
        content.setBackgroundColor(Ui.BG);
        TextView title = Ui.text(this, "Время сделать перерыв", 26, Ui.INK, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        Ui.add(content, title, 0);
        card = Ui.card(this);
        Ui.add(content, card, 16);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        dismissConfirmation();
        setIntent(intent);
        readRequest();
        generation++;
        submitting = false;
        card.removeAllViews();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!submitting) {
            dismissConfirmation();
            load(false);
        }
    }

    @Override protected void onDestroy() {
        dismissConfirmation();
        super.onDestroy();
    }

    private void readRequest() {
        requestId = getIntent().getLongExtra(Breaks.EXTRA_REQUEST_ID, 0L);
    }

    private void load(boolean retry) {
        int version = ++generation;
        card.removeAllViews();
        if (requestId <= 0) {
            renderStale();
            return;
        }

        showStatus("Проверяем напоминание…");
        Breaks.get(this, reminder -> {
            if (!isCurrent(version)) return;
            card.removeAllViews();
            if (reminder == null || reminder.id != requestId
                    || reminder.snoozedUntil > System.currentTimeMillis()) {
                renderStale();
                return;
            }
            renderReminder(reminder, retry);
        });
    }

    private void renderStale() {
        showStatus("Это напоминание уже неактуально.");
        Ui.add(card, Ui.button(this, "Закрыть", false, this::finish), 16);
    }

    private void renderReminder(Breaks.Reminder reminder, boolean retry) {
        int version = generation;
        long id = reminder.id;
        if (retry) showStatus("Действие не сохранилось. Попробуйте ещё раз.");
        if (reminder.canSnooze) {
            String count = "Использовано " + reminder.snoozeCount + " из "
                    + BreakRules.MAX_SNOOZES + " отсрочек.";
            Ui.add(card, Ui.text(this, count, 16, Ui.INK, false), retry ? 12 : 0);
            Runnable snooze = () -> submit(version, id, Breaks::snooze);
            SnoozeSlider slider = new SnoozeSlider(this, snooze, () -> confirmSnooze(version, snooze));
            Ui.add(card, slider, 12);
            Ui.add(card, Ui.label(this, "Протяните ползунок до конца и отпустите."), 8);
        } else {
            showStatus("Все три отсрочки использованы.");
        }
        Ui.add(card, Ui.button(this, TAKE, true, () -> submit(version, id, (context, request, done) ->
                Breaks.chooseBreak(context, request, picker -> {
                    if (isFinishing() || isDestroyed()) return;
                    startActivity(picker);
                    finish();
                }, done))), 20);
        Ui.add(card, Ui.button(this, SKIP, false, () -> submit(version, id, Breaks::skipToday)), 8);
    }

    private void showStatus(String message) {
        TextView status = Ui.text(this, message, 16, Ui.INK, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.add(card, status, 0);
    }

    private void confirmSnooze(int version, Runnable snooze) {
        if (!isCurrent(version) || confirmation != null) return;
        confirmation = new AlertDialog.Builder(this)
                .setTitle(SnoozeSlider.LABEL)
                .setMessage("Подтвердите отсрочку на одну минуту.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отложить", (dialog, button) -> snooze.run())
                .create();
        confirmation.setOnDismissListener(dialog -> {
            if (confirmation == dialog) confirmation = null;
        });
        confirmation.show();
    }

    private void dismissConfirmation() {
        AlertDialog dismissed = confirmation;
        confirmation = null;
        if (dismissed != null) dismissed.dismiss();
    }

    private void submit(int renderedVersion, long id, ReminderAction action) {
        if (submitting || !isCurrent(renderedVersion)) return;
        submitting = true;
        int version = ++generation;
        card.removeAllViews();
        showStatus("Сохраняем…");
        action.run(this, id, accepted -> {
            if (!isCurrent(version)) return;
            submitting = false;
            if (accepted) finish();
            else load(true);
        });
    }

    private boolean isCurrent(int version) {
        return generation == version && !isFinishing() && !isDestroyed();
    }

    private interface ReminderAction {
        void run(Context context, long id, Consumer<Boolean> result);
    }
}
