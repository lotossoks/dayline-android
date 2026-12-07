package app.dayline;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.dayline.core.JournalStatistics;
import app.dayline.core.JournalStatistics.CategoryTime;
import app.dayline.core.JournalStatistics.Period;
import app.dayline.core.TimeMath;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static app.dayline.Ui.*;

public final class StatsActivity extends JournalActivity {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", TimeMath.RU);
    private static final DateTimeFormatter DAY_MONTH = DateTimeFormatter.ofPattern("d MMMM", TimeMath.RU);
    private boolean week;
    private LocalDate pinnedDate;
    private Period shown;
    private int request;
    private int restoreScroll;
    private boolean compact;
    private ScrollView scroll;
    private LinearLayout modes, results;
    private TextView previous, next, dateLabel, current;
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_TIME_TICK.equals(intent.getAction()) && pinnedDate != null
                    && shown != null && shown.last().isBefore(LocalDate.now())) return;
            refresh();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Bundle period = state == null ? Navigation.statisticsPeriod(this) : state;
        if (period != null) {
            week = period.getBoolean("week");
            if (period.containsKey("date")) pinnedDate = LocalDate.ofEpochDay(period.getLong("date"));
        }
        if (state != null) restoreScroll = state.getInt("scroll");

        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        var config = getResources().getConfiguration();
        compact = config.screenHeightDp < 480;
        if (!compact) {
            TextView title = text(this, "Статистика", 26, INK, true);
            pad(title, 18, 10);
            add(root, title, 0);
        }
        // Keep the filters outside the scroll view. On a wide, short screen they share one row.
        boolean singleRow = compact && config.screenWidthDp >= 540 * config.fontScale;
        LinearLayout controls = singleRow ? row(this) : column(this);
        pad(controls, 16, compact ? 2 : 4);
        add(root, controls, 0);
        modes = row(this);
        modes.setBackground(bg(MINT, 0, 16, this));
        pad(modes, 3, 3);
        if (singleRow) {
            controls.addView(modes, new LinearLayout.LayoutParams(dp(this, 180 * config.fontScale), -2));
        } else {
            add(controls, modes, 0);
        }
        drawModes();

        LinearLayout dates = row(this);
        previous = arrow(dates, "‹", -1);
        dateLabel = text(this, "", 18, INK, true);
        dateLabel.setGravity(Gravity.CENTER);
        pad(dateLabel, 6, 0);
        weight(dates, dateLabel);
        next = arrow(dates, "›", 1);
        current = button(this, "", false, () -> { pinnedDate = null; changePeriod(); });
        if (singleRow) {
            LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -2, 1);
            fill.leftMargin = dp(this, 8);
            controls.addView(dates, fill);
        } else {
            add(controls, dates, compact ? 2 : 8);
        }
        if (compact) {
            current.setText("↺");
            current.setTextSize(22);
            pad(current, 0, 0);
            dates.addView(current, new LinearLayout.LayoutParams(dp(this, 48), -2));
        } else {
            add(controls, current, 4);
        }
        scroll = new ScrollView(this);
        results = column(this);
        pad(results, 16, 10);
        scroll.addView(results);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        add(root, Navigation.bar(this), 0);
        setContentView(root);
    }

    private TextView arrow(LinearLayout dates, String glyph, int direction) {
        TextView action = button(this, glyph, false, () -> move(direction));
        action.setTextSize(24);
        pad(action, 0, 0);
        dates.addView(action, new LinearLayout.LayoutParams(dp(this, 48), -2));
        return action;
    }

    private void drawModes() {
        modes.removeAllViews();
        TextView day = button(this, "День", !week, () -> selectMode(false));
        TextView sevenDays = button(this, "Неделя", week, () -> selectMode(true));
        pad(day, 6, 8);
        pad(sevenDays, 6, 8);
        day.setSelected(!week);
        sevenDays.setSelected(week);
        weight(modes, day);
        weight(modes, sevenDays);
    }

    private void selectMode(boolean useWeek) {
        if (week == useWeek) return;
        week = useWeek;
        drawModes();
        changePeriod();
    }

    private void move(int direction) {
        LocalDate today = LocalDate.now();
        LocalDate anchor = pinnedDate == null ? today : pinnedDate;
        LocalDate target = week ? anchor.plusWeeks(direction) : anchor.plusDays(direction);
        boolean reachesCurrent = week ? !TimeMath.monday(target).isBefore(TimeMath.monday(today))
                : !target.isBefore(today);
        pinnedDate = reachesCurrent ? null : target;
        changePeriod();
    }

    private void changePeriod() {
        Bundle period = new Bundle();
        savePeriod(period);
        Navigation.rememberStatisticsPeriod(this, period);
        scroll.scrollTo(0, 0);
        refresh();
    }

    private void savePeriod(Bundle period) {
        period.putBoolean("week", week);
        if (pinnedDate != null) period.putLong("date", pinnedDate.toEpochDay());
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(changes, filter);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(changes, new IntentFilter(Tracker.CHANGED), Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerLegacyUpdates();
        }
        refresh();
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerLegacyUpdates() {
        registerReceiver(changes, new IntentFilter(Tracker.CHANGED), "app.dayline.INTERNAL", null);
    }

    @Override protected void onPause() {
        unregisterReceiver(changes);
        request++;
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        savePeriod(state);
        state.putInt("scroll", restoreScroll > 0 ? restoreScroll : scroll.getScrollY());
    }

    private void refresh() {
        long now = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = TimeMath.day(now, zone);
        Period period = Period.containing(pinnedDate == null ? today : pinnedDate, week, zone);
        boolean isCurrent = !today.isBefore(period.first()) && !today.isAfter(period.last());
        dateLabel.setText(dateRange(period));
        previous.setContentDescription(week ? "Предыдущая неделя" : "Предыдущий день");
        next.setContentDescription(week ? "Следующая неделя" : "Следующий день");
        next.setEnabled(period.last().isBefore(today));
        next.setAlpha(next.isEnabled() ? 1f : .4f);
        String jump = week ? "К текущей неделе" : "К сегодняшнему дню";
        if (!compact) current.setText(jump);
        current.setContentDescription(jump);
        current.setVisibility(isCurrent ? View.GONE : View.VISIBLE);
        if (!period.equals(shown)) {
            results.removeAllViews();
            add(results, label(this, "Загружаем статистику…"), 4);
            shown = period;
        }
        int version = ++request;
        background(() -> {
            Journal db = Journal.get(this);
            return db.runInTransaction(() -> load(db.dao(), period, now));
        }, data -> {
            if (version == request) show(data);
        }, err -> {
            if (version != request) return;
            results.removeAllViews();
            add(results, label(this, "Не удалось загрузить статистику"), 8);
            add(results, button(this, "Повторить", false, this::refresh), 8);
        });
    }

    private static String dateRange(Period period) {
        LocalDate first = period.first(), last = period.last();
        if (first.equals(last)) return first.format(DATE);
        if (first.getYear() != last.getYear()) return first.format(DATE) + " — " + last.format(DATE);
        if (first.getMonth() != last.getMonth()) return first.format(DAY_MONTH) + " — " + last.format(DATE);
        return first.getDayOfMonth() + "–" + last.format(DATE);
    }

    private record Data(List<Category> categories, JournalStatistics.Report report) {}

    private static Data load(JournalDao dao, Period period, long now) {
        List<Category> categories = dao.allCategories();
        Map<String, Category> byType = new HashMap<>();
        for (Category category : categories) byType.put(category.type, category);
        List<JournalStatistics.Item> items = new ArrayList<>();
        for (Entry entry : dao.periodEntries(period.from(), period.until())) {
            Category category = byType.get(entry.type);
            items.add(new JournalStatistics.Item(entry.type, category.background, entry.subcategoryId,
                    entry.subcategoryName, entry.startTs, entry.endTs));
        }
        var report = JournalStatistics.calculate(items, period, now);
        List<Category> used = new ArrayList<>();
        for (Category category : categories) {
            if (report.byType().containsKey(category.type)) used.add(category);
        }
        used.sort(Comparator.comparingLong((Category c) -> report.byType().get(c.type).millis()).reversed());
        return new Data(used, report);
    }

    private void show(Data data) {
        results.removeAllViews();
        LinearLayout total = card(this);
        add(total, text(this, "Время основных занятий", 15, MUTED, true), 0);
        add(total, text(this, durationLabel(data.report.tracked()), 32, INK, true), 6);
        add(results, total, 0);

        showCategories(data, false);
        showCategories(data, true);
        if (restoreScroll > 0) {
            int y = restoreScroll;
            restoreScroll = 0;
            scroll.post(() -> scroll.scrollTo(0, y));
        }
    }

    private void showCategories(Data data, boolean background) {
        LinearLayout section = card(this);
        TextView heading = text(this, background ? "Фоновые отметки" : "Основные занятия", 18, INK, true);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        add(section, heading, 0);
        long scale = data.report.tracked();
        boolean empty = true;
        for (Category category : data.categories) {
            if (background != category.background) continue;
            CategoryTime time = data.report.byType().get(category.type);
            if (background && empty) scale = time.millis();
            empty = false;
            LinearLayout line = row(this);
            weight(line, text(this, category.name, 16, INK, true));
            TextView value = text(this, durationLabel(time.millis()), 15, INK, true);
            pad(value, 4, 0);
            line.addView(value);
            add(section, line, 17);
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgress(Math.max(1, (int) Math.round(1000.0 * time.millis() / scale)));
            bar.setProgressTintList(ColorStateList.valueOf(category.color));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
            bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            add(section, bar, 4);
            for (var subject : time.subjects()) {
                LinearLayout detail = row(this);
                pad(detail, 8, 0);
                weight(detail, label(this, subject.name() == null ? "Без подкатегории" : subject.name()));
                detail.addView(label(this, durationLabel(subject.millis())));
                add(section, detail, 7);
            }
        }
        if (empty) add(section, label(this, background ? "За этот период отметок нет" : "За этот период занятий нет"), 10);
        add(results, section, 12);
    }

}
