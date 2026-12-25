package app.dayline;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.dayline.core.TimeMath;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import static app.dayline.Ui.*;

public final class TimelineActivity extends JournalActivity {
    private static final int EDIT = 1;
    private static final int BOTTOM = -1;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM", TimeMath.RU);
    private static final DateTimeFormatter EDGE = DateTimeFormatter.ofPattern("dd.MM HH:mm", TimeMath.RU);
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm:ss", TimeMath.RU);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", TimeMath.RU);
    private int daysAgo, request, stepPx, sheetHeight, minColumnWidth, restoreY = BOTTOM, restoreX;
    private long anchor;
    private Timeline page;
    private TextView title, range, forward, retry;
    private ScrollView scroll;
    private HorizontalScrollView viewport;
    private FrameLayout rail, events;
    private record Card(View background, View caption, int groupWidth) {}
    private final List<Card> cards = new ArrayList<>();
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (daysAgo == 0 || !Intent.ACTION_TIME_TICK.equals(intent.getAction())) refresh();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            daysAgo = state.getInt("daysAgo");
            anchor = state.getLong("anchor");
            restoreY = state.getInt("scroll", BOTTOM);
            restoreX = state.getInt("horizontal");
        }
        var config = getResources().getConfiguration();
        float scale = Math.max(1f, config.fontScale);
        stepPx = dp(this, 60 * scale);
        // Half a step of padding on either side keeps both endpoint labels in view.
        sheetHeight = ((int) (Timeline.DAY / Timeline.STEP) + 1) * stepPx;
        minColumnWidth = (int) Math.ceil(text(this, "", 12, INK, false).getPaint().measureText("00:00–00:00"))
                + dp(this, 18);
        boolean compact = config.screenHeightDp < 480;
        boolean wide = compact && config.screenWidthDp >= 620 * scale;
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        LinearLayout header = row(this);
        pad(header, 12, compact ? 2 : 8);
        header.addView(button(this, "Назад", false, this::finish));
        TextView heading = text(this, "Таймлайн", 22, INK, true);
        heading.setGravity(Gravity.CENTER);
        if (!wide) weight(header, heading);
        add(root, header, 0);

        LinearLayout dates = row(this);
        pad(dates, 12, 0);
        dates.addView(arrow("‹", "На сутки назад", 1));
        LinearLayout period = column(this);
        title = text(this, "", 16, INK, true);
        title.setGravity(Gravity.CENTER);
        range = text(this, "", 14, GREEN, false);
        range.setGravity(Gravity.CENTER);
        add(period, title, 0);
        add(period, range, 2);
        weight(dates, period);
        forward = arrow("›", "На сутки вперёд", -1);
        dates.addView(forward);
        if (wide) weight(header, dates);
        else add(root, dates, 0);
        header.addView(button(this, "Сейчас", true, () -> {
            Diagnostics.record(this, Diagnostics.TIMELINE_TODAY);
            daysAgo = 0;
            changePage(BOTTOM);
        }));
        if (!compact) {
            TextView hint = label(this, "Нажмите на время слева, чтобы добавить 30 минут");
            hint.setGravity(Gravity.CENTER);
            pad(hint, 12, 9);
            add(root, hint, 0);
        }
        retry = button(this, "Повторить загрузку таймлайна", false, this::refresh);
        retry.setVisibility(View.GONE);
        add(root, retry, 4);

        // Only the events may scroll sideways. The clock stays tappable even with many parallel timers.
        scroll = new ScrollView(this);
        LinearLayout sheet = row(this);
        sheet.setBackgroundColor(WHITE);
        rail = new FrameLayout(this);
        sheet.addView(rail, new LinearLayout.LayoutParams(dp(this, 66 * scale), -1));
        viewport = new HorizontalScrollView(this);
        events = new FrameLayout(this);
        viewport.addView(events);
        sheet.addView(viewport, new LinearLayout.LayoutParams(0, -1, 1));
        scroll.addView(sheet, new ScrollView.LayoutParams(-1, sheetHeight));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> pinCaptions());
        viewport.setOnScrollChangeListener((v, x, y, oldX, oldY) -> pinCaptions());
        events.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> pinCaptions());
        viewport.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (page != null && r - l != oldR - oldL) drawPage();
        });
        setContentView(root);
    }

    private TextView arrow(String glyph, String description, int shift) {
        TextView action = button(this, glyph, false, () -> {
            Diagnostics.record(this, Diagnostics.TIMELINE_DAY);
            if (daysAgo == 0) anchor = page == null ? System.currentTimeMillis() : page.until();
            daysAgo += shift;
            changePage(page == null ? restoreY : position());
        });
        action.setContentDescription(description);
        action.setTextSize(24);
        pad(action, 0, 0);
        action.setMinWidth(dp(this, 48));
        return action;
    }

    private int position() {
        return scroll.canScrollVertically(1) ? scroll.getScrollY() : BOTTOM;
    }

    private void changePage(int y) {
        restoreY = y;
        restoreX = 0;
        page = null;
        scroll.setVisibility(View.INVISIBLE);
        refresh();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("daysAgo", daysAgo);
        state.putLong("anchor", anchor);
        state.putInt("scroll", page == null ? restoreY : position());
        state.putInt("horizontal", page == null ? restoreX : viewport.getScrollX());
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_TIME_TICK);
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

    private void refresh() {
        int version = ++request;
        long until = daysAgo == 0 ? System.currentTimeMillis() : anchor - daysAgo * Timeline.DAY;
        ZoneId zone = ZoneId.systemDefault();
        title.setText(daysAgo == 0 ? "Последние 24 часа" : daysAgo == 1 ? "Сутки назад" : daysAgo + " дн. назад");
        String dates = EDGE.format(Instant.ofEpochMilli(until - Timeline.DAY).atZone(zone))
                + " — " + EDGE.format(Instant.ofEpochMilli(until).atZone(zone));
        range.setText(dates);
        forward.setEnabled(daysAgo > 0);
        forward.setAlpha(forward.isEnabled() ? 1f : .4f);
        retry.setVisibility(View.GONE);
        background(() -> {
            Journal journal = Journal.get(this);
            return journal.runInTransaction(() -> Timeline.load(journal.dao(), until, zone));
        }, result -> {
            if (version != request) return;
            if (page != null) {
                restoreY = position();
                restoreX = viewport.getScrollX();
            }
            page = result;
            scroll.setVisibility(View.VISIBLE);
            if (viewport.getWidth() > 0) drawPage();
        }, failure -> {
            if (version == request) retry.setVisibility(View.VISIBLE);
        });
    }

    private int y(long time) {
        return stepPx / 2 + (int) Math.round((time - page.from()) * (double) stepPx / Timeline.STEP);
    }

    private void drawPage() {
        rail.removeAllViews();
        events.removeAllViews();
        cards.clear();
        int width = viewport.getWidth();
        for (var block : page.blocks()) width = Math.max(width, block.columns() * minColumnWidth);
        events.setLayoutParams(new FrameLayout.LayoutParams(width, sheetHeight));
        List<Long> ticks = page.ticks();
        int top = 0;
        for (int i = 0; i < ticks.size(); i++) {
            long time = ticks.get(i);
            int bottom = i + 1 == ticks.size() ? sheetHeight : (y(time) + y(ticks.get(i + 1))) / 2;
            drawTick(time, top, bottom);
            top = bottom;
        }
        for (var block : page.blocks()) drawBlock(block, Math.max(viewport.getWidth(), block.columns() * minColumnWidth));
        scroll.post(() -> {
            scroll.scrollTo(0, restoreY == BOTTOM ? sheetHeight : restoreY);
            viewport.scrollTo(restoreX, 0);
            pinCaptions();
        });
    }

    private void drawTick(long time, int top, int bottom) {
        var local = Instant.ofEpochMilli(time).atZone(page.zone());
        boolean edge = time == page.until() || time == page.from();
        boolean whole = local.getMinute() == 0;
        int color = edge ? GREEN : whole ? INK : MUTED;
        LinearLayout tick = column(this);
        tick.setGravity(Gravity.CENTER);
        tick.addView(text(this, TimeMath.at(time, page.zone()), edge || whole ? 15 : 13, color, edge || whole), -2, -2);
        boolean repeated = page.zone().getRules().getValidOffsets(local.toLocalDateTime()).size() > 1;
        if (repeated || edge || whole) {
            String subtitle = repeated ? local.getOffset().getId() : DATE.format(local);
            tick.addView(text(this, subtitle, 12, color, false), -2, -2);
        }
        tick.setContentDescription("Добавить запись · " + EDGE.format(local) + (repeated ? " " + local.getOffset() : ""));
        tick.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30216b58),
                bg(edge ? MINT : WHITE, 0, 9, this), null));
        tick.setFocusable(true);
        tick.setOnClickListener(v -> addEntry(time));
        place(rail, tick, 0, top, -1, bottom - top);
        View line = new View(this);
        line.setBackgroundColor(edge ? GREEN : whole ? LINE : 0xffeff2ec);
        place(events, line, 0, y(time), -1, dp(this, edge ? 2 : 1));
        View empty = new View(this);
        empty.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20216b58), null, bg(WHITE, 0, 0, this)));
        empty.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        empty.setOnClickListener(v -> addEntry(time));
        place(events, empty, 0, top, -1, bottom - top);
    }

    private void drawBlock(Timeline.Block block, int width) {
        Entry entry = block.entry();
        Category category = block.category();
        int color = category.color;
        int left = width * block.column() / block.columns();
        int right = width * (block.column() + 1) / block.columns();
        int cardWidth = right - left - dp(this, 4);
        int top = y(block.top());
        int height = y(block.bottom()) - top - dp(this, 2);
        FrameLayout card = new FrameLayout(this);
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25216b58),
                bg((color & 0x00ffffff) | 0x30000000, 0, 9, this), null));
        int begin = Math.min(height - dp(this, 3), y(Math.max(page.from(), entry.startTs)) - top);
        int finish = entry.endTs == null ? height : Math.min(height, y(entry.endTs) - top);
        View stripe = new View(this);
        stripe.setBackground(bg(color, 0, 3, this));
        place(card, stripe, 0, begin, dp(this, 5), Math.max(dp(this, 3), finish - begin));

        String name = category.name + (entry.subcategoryName == null ? "" : " · " + entry.subcategoryName)
                + (category.background ? " · Фон" : "");
        var start = Instant.ofEpochMilli(entry.startTs).atZone(page.zone());
        var end = entry.endTs == null ? null : Instant.ofEpochMilli(entry.endTs).atZone(page.zone());
        String interval = CLOCK.format(start) + "–" + (end == null ? "идёт" : CLOCK.format(end));
        TextView times = text(this, "", 12, INK, false);
        boolean narrow = times.getPaint().measureText(interval) > cardWidth - dp(this, 12);
        boolean split = narrow && end != null && TimeMath.at(entry.startTs, page.zone()).equals(TimeMath.at(entry.endTs, page.zone()));
        if (split) {
            interval = CLOCK.format(start) + "–\n" + CLOCK.format(end);
            times.setTextSize(11);
        } else if (narrow) {
            interval = TimeMath.at(entry.startTs, page.zone()) + "–"
                    + (end == null ? "идёт" : TimeMath.at(entry.endTs, page.zone()));
        } else if (height >= stepPx * 3 / 2 && (entry.startTs < page.from()
                || end != null && !start.toLocalDate().equals(end.toLocalDate()))) {
            interval = DATE.format(start) + " · " + CLOCK.format(start) + "\n"
                    + (end == null ? "идёт" : DATE.format(end) + " · " + CLOCK.format(end));
        }
        times.setText(interval);
        LinearLayout caption = column(this);
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        caption.setPadding(dp(this, 9), dp(this, split ? 2 : 4), dp(this, 3), 0);
        TextView label = text(this, name, narrow ? 13 : 14, INK, true);
        label.setMaxLines(height >= stepPx * 2 ? 2 : 1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        add(caption, label, 0);
        add(caption, times, split ? 0 : 2);
        if (entry.comment != null && !entry.comment.isEmpty() && height >= stepPx * 2) {
            TextView note = text(this, entry.comment, 12, INK, false);
            note.setMaxLines(2);
            note.setEllipsize(TextUtils.TruncateAt.END);
            add(caption, note, 4);
        }
        place(card, caption, 0, 0, Math.min(viewport.getWidth(), cardWidth), -2);
        cards.add(new Card(card, caption, width));
        card.setContentDescription((end == null ? "Идёт · " : "Изменить запись · ") + name + " · "
                + FULL.format(start) + (end == null ? "" : " — " + FULL.format(end)));
        card.setFocusable(true);
        if (end != null) card.setOnClickListener(v -> {
            Diagnostics.record(this, Diagnostics.TIMELINE_EDIT);
            startActivityForResult(new Intent(this, EntryEditorActivity.class)
                    .putExtra(EntryEditorActivity.ENTRY_ID, entry.id), EDIT);
        });
        else card.setOnClickListener(v -> message("Таймер работает. Завершите его на экране «Сегодня»."));
        place(events, card, left, top, cardWidth, height);
    }

    /** Keep the name and times visible while scrolling through a long session. */
    private void pinCaptions() {
        for (Card item : cards) {
            View card = item.background(), caption = item.caption();
            // A dense cluster elsewhere must not push this group off the screen.
            card.setTranslationX(Math.max(0, viewport.getScrollX() + viewport.getWidth() - item.groupWidth()));
            caption.setTranslationY(Math.max(0, Math.min(scroll.getScrollY() - card.getTop(),
                    card.getHeight() - caption.getHeight())));
        }
    }

    private static void place(FrameLayout parent, View view, int left, int top, int width, int height) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
        params.leftMargin = left;
        params.topMargin = top;
        parent.addView(view, params);
    }

    private void addEntry(long time) {
        if (page == null) return;
        Diagnostics.record(this, Diagnostics.TIMELINE_ADD);
        long from = page.suggestedStart(time, System.currentTimeMillis());
        startActivityForResult(new Intent(this, EntryEditorActivity.class)
                .putExtra(EntryEditorActivity.PREFILL_START, from)
                .putExtra(EntryEditorActivity.PREFILL_END, from + Timeline.STEP), EDIT);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == EDIT && resultCode == RESULT_OK)
            message(data == null ? "Запись удалена" : "Запись сохранена");
    }
}
