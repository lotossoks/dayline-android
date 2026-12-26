package app.dayline;

import android.app.Instrumentation;
import android.content.*;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.DatePicker;
import android.widget.TimePicker;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Opt-in end-to-end run on a disposable emulator. Launches the APK and operates visible controls. */
final class JournalSmoke {
    private final Instrumentation test;
    private final Context context;
    private final JournalDao dao;
    JournalSmoke(Instrumentation test) {
        this.test = test; context = test.getTargetContext(); dao = Journal.get(context).dao();
    }
    private AccessibilityNodeInfo node(AccessibilityNodeInfo root, String text) {
        if (root == null) return null;
        if (text.equalsIgnoreCase(String.valueOf(root.getContentDescription())) || text.equalsIgnoreCase(String.valueOf(root.getText()))) return root;
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo match = node(root.getChild(i), text);
            if (match != null) return match;
        }
        return null;
    }
    private AccessibilityNodeInfo find(String text) { return node(test.getUiAutomation().getRootInActiveWindow(), text); }

    private void await(BooleanSupplier ready, String message) {
        for (int i=0; i<80; i++) { if (ready.getAsBoolean()) return; SystemClock.sleep(150); }
        throw new AssertionError(message);
    }
    private void tap(String label) {
        await(() -> {
            AccessibilityNodeInfo n = find(label);
            while (n != null && !n.isClickable()) n = n.getParent();
            return n != null && n.isEnabled() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }, "enabled control: " + label);
    }
    private void enter(String hint, String value) {
        await(() -> {
            AccessibilityNodeInfo field = find(hint);
            if (field == null) return false;
            android.os.Bundle args = new android.os.Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
            return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        }, "input " + hint);
    }

    private Activity open() {
        return test.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }
    private boolean active(String type) { return dao.activeOfType(type) != null; }

    private void tapReachable(String label) {
        int[] direction = {AccessibilityNodeInfo.ACTION_SCROLL_FORWARD};
        await(() -> {
            AccessibilityNodeInfo target = find(label);
            if (target != null) {
                while (target != null && !target.isClickable()) target = target.getParent();
                return target != null && target.isEnabled() && target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            AccessibilityNodeInfo list = scrollable(test.getUiAutomation().getRootInActiveWindow());
            if (list != null && !list.performAction(direction[0])) {
                direction[0] = direction[0] == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            }
            return false;
        }, "journal action: " + label);
    }

    private static AccessibilityNodeInfo scrollable(AccessibilityNodeInfo node) {
        if (node == null || node.isScrollable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo result = scrollable(node.getChild(i));
            if (result != null) return result;
        }
        return null;
    }

    private static <T extends View> T findView(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = findView(group.getChildAt(i), type);
                if (child != null) return child;
            }
        }
        return null;
    }

    /** Set a value through the real platform picker and accept its positive button, in any locale. */
    private <T extends View> void pick(String action, Class<T> type, java.util.function.Consumer<T> select) {
        tapReachable(action);
        if (Build.VERSION.SDK_INT < 29) throw new AssertionError("Editor picker UI test requires API 29+");
        boolean[] picked = {false};
        await(() -> {
            test.runOnMainSync(() -> {
                for (View window : WindowInspector.getGlobalWindowViews()) {
                    T picker = findView(window, type);
                    if (picker == null || !picker.isShown()) continue;
                    select.accept(picker);
                    picked[0] = window.findViewById(android.R.id.button1).performClick();
                    return;
                }
            });
            return picked[0];
        }, "accept " + action);
    }

    void runFeed() {
        if (Build.VERSION.SDK_INT < 29) throw new AssertionError("Feed UI test requires API 29+");
        long day = 86_400_000L;
        java.util.List<Long> fixtures = new java.util.ArrayList<>();
        try {
            long now = System.currentTimeMillis();
            java.util.Set<Long> today = new java.util.HashSet<>();
            for (int i = 0; i < 36; i++) today.add(feedFixture(fixtures, now - 60_000 - i));
            long distant = feedFixture(fixtures, now - 4 * day);
            long expiring = feedFixture(fixtures, System.currentTimeMillis() - day + 8000);
            Activity screen = open();
            await(() -> {
                var ids = feedIds();
                return ids.containsAll(today) && ids.contains(expiring) && !ids.contains(distant);
            }, "ordinary feed includes >30 recent entries");
            await(() -> {
                var ids = feedIds();
                return ids.containsAll(today) && !ids.contains(expiring);
            }, "while still open, the feed drops a closure older than 24h");
            tapReachable("Более ранние записи");
            await(() -> feedIds().contains(expiring), "one tap opens the first older day");
            tapReachable("День раньше");
            await(() -> {
                var ids = feedIds();
                return !ids.isEmpty() && !ids.contains(expiring) && !ids.containsAll(today);
            }, "next nonempty earlier day");
            var selected = feedIds();
            int rotation = screen.getWindowManager().getDefaultDisplay().getRotation();
            try {
                test.getUiAutomation().setRotation((rotation + 1) % 4);
                await(() -> screen.isDestroyed() && feedIds().equals(selected), "selected archive day survives rotation");
            } finally {
                test.getUiAutomation().setRotation(rotation);
                test.getUiAutomation().setRotation(android.app.UiAutomation.ROTATION_UNFREEZE);
            }
            tapReachable("День позже");
            await(() -> feedIds().contains(expiring), "forward one archive day");
            tapReachable("К последним 24 часам");
            await(() -> {
                var ids = feedIds();
                return ids.containsAll(today) && !ids.contains(expiring);
            }, "return from archive to the rolling window");
        } finally {
            for (long id : fixtures) dao.deleteClosed(id);
        }
    }

    private long feedFixture(java.util.List<Long> fixtures, long end) {
        Entry entry = new Entry();
        entry.type = "office";
        entry.startTs = end - 1000;
        entry.endTs = end;
        long id = dao.insertEvent(entry);
        fixtures.add(id);
        return id;
    }

    private java.util.Set<Long> feedIds() {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        test.runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                android.widget.ListView list = findView(root, android.widget.ListView.class);
                if (list == null || !list.isShown()) continue;
                for (int i = 0; i < list.getCount(); i++)
                    if (list.getItemAtPosition(i) instanceof Entry entry) ids.add(entry.id);
            }
        });
        return ids;
    }

    void runSubjects() {
        open();
        Entry current = dao.active();
        if (current != null) {
            String parent = dao.category(current.type).name;
            if (current.subcategoryName != null) {
                tap("Выбрать подкатегорию · " + parent);
                tap("■  " + current.subcategoryName);
            } else tap("Остановить " + parent);
            await(() -> dao.active() == null, "stop previous test timer");
        }
        tap("Выбрать подкатегорию · Учёба");
        tap("▶  Матан");
        await(() -> dao.active() != null && "Матан".equals(dao.active().subcategoryName), "subject selected on main");
        await(() -> {
            var root = test.getUiAutomation().getRootInActiveWindow();
            return root != null && !root.findAccessibilityNodeInfosByText("До перерыва").isEmpty();
        }, "main screen countdown");
        tapReachable("Выбрать подкатегорию · Учёба");
        tap("▶  Микра");
        await(() -> dao.activeForegrounds().size() == 2, "two subjects run independently");
        tapReachable("Завершить · Учёба · Матан");
        await(() -> dao.activeForegrounds().size() == 1 && "Микра".equals(dao.active().subcategoryName),
                "card stop leaves the other subject running");
        tapReachable("Выбрать подкатегорию · Учёба");
        tap("■  Микра");
        await(() -> dao.active() == null, "stop remaining subject");
        tap("Настройки");
        tap("Категории");
        tap("Перемещение");
        tap("Подкатегории");
        tap("Добавить подкатегорию");
        String name = "Метро " + SystemClock.elapsedRealtime();
        enter("Название", name);
        tap("Сохранить");
        await(() -> find(name) != null && find("Добавить подкатегорию") != null, "custom subject saved and visible");
        tap("Назад");
        await(() -> find("Категория") != null, "returned to category settings");
        tap("Назад");
        await(() -> find("Добавить категорию") != null, "returned to category list");
        tap("Назад");
        tap("Сегодня");
        tap("Выбрать подкатегорию · Перемещение");
        tap("▶  " + name);
        await(() -> dao.active() != null && name.equals(dao.active().subcategoryName), "custom subject started");
        tap("Выбрать подкатегорию · Перемещение");
        tap("■  " + name);
        await(() -> dao.active() == null, "custom subject stopped");
    }

    void runBackground() {
        open();
        tap("Начать отметку · В офисе");
        await(() -> dao.activeBackgrounds().size() == 1, "office starts");
        long office = dao.activeBackgrounds().get(0).id;
        tap("Запустить Работа");
        await(() -> active("work"), "foreground started");
        long work = dao.active().id;
        tap("Статистика");
        tap("Неделя");
        await(() -> {
            if (find("В офисе") != null) return true;
            AccessibilityNodeInfo list = scrollable(test.getUiAutomation().getRootInActiveWindow());
            if (list != null) list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            return false;
        }, "ongoing office in weekly statistics");
        tap("Предыдущая неделя");
        tap("Настройки");
        tap("Статистика");
        await(() -> {
            AccessibilityNodeInfo next = find("Следующая неделя");
            return next != null && next.isEnabled();
        }, "previous week survives switching tabs");
        tap("Следующая неделя");
        await(() -> {
            AccessibilityNodeInfo next = find("Следующая неделя");
            return next != null && !next.isEnabled();
        }, "one week forward returns to the current week");
        tap("День");
        await(() -> find("Работа") != null, "work in daily statistics");
        tap("Сегодня");
        tapReachable("Завершить отметку · В офисе");
        await(() -> dao.entry(office).endTs != null && dao.active().id == work, "closing background keeps work running");
        tapReachable("Остановить Работа");
        await(() -> dao.entry(work).endTs != null && dao.activeBackgrounds().isEmpty(), "overlap recorded separately");
        tap("Статистика");
        tap("Неделя");
        tap("Предыдущая неделя");
        open();
        tap("Статистика");
        await(() -> {
            AccessibilityNodeInfo next = find("Следующий день");
            return next != null && !next.isEnabled();
        }, "a fresh task starts at today");
        tap("Сегодня");
        addManualBackground();
    }

    private void addManualBackground() {
        String name = "Командировка " + SystemClock.elapsedRealtime();
        String note = "Выезд в филиал";
        tapReachable("Добавить запись");
        tap("Фоновая отметка");
        tap("Выберите отметку");
        tap("В офисе");
        LocalDate day = LocalDate.now().minusDays(1);
        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT));
        pick("Дата начала, " + today, DatePicker.class, p -> p.updateDate(day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth()));
        pick("Дата окончания, " + today, DatePicker.class, p -> p.updateDate(day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth()));
        pick("Время начала", TimePicker.class, p -> { p.setHour(9); p.setMinute(0); });
        pick("Время окончания", TimePicker.class, p -> { p.setHour(10); p.setMinute(0); });
        enter("Комментарий", note);
        tapReachable("В офисе");
        tap("Создать отметку…");
        tap("Назад");
        await(() -> find("В офисе") != null, "cancel preserves selected mark");
        tap("В офисе");
        tap("Создать отметку…");
        enter("Название отметки", name);
        tapReachable("Палитра");
        tap("Лаванда");
        tapReachable("Сохранить");
        await(() -> find(name) != null && find("Фоновая отметка") != null, "new mark selected in the original editor");
        tapReachable("Сохранить");
        long start = day.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        await(() -> dao.recent(100).stream().anyMatch(e -> note.equals(e.comment)
                && e.startTs == start && e.endTs == start + 3_600_000
                && name.equals(dao.category(e.type).name)), "manual mark retained exact draft times and comment");
        Entry saved = dao.recent(100).stream().filter(e -> note.equals(e.comment)
                && name.equals(dao.category(e.type).name)).findFirst().orElseThrow();
        boolean calendar = SyncWork.prefs(context).contains("calendarId");
        if (calendar) await(() -> dao.entry(saved.id).calendarEventId != null, "initial calendar event published");
        tap("Настройки");
        tap("Фоновые отметки");
        tap(name);
        tapReachable("Палитра");
        tap("Виноград");
        tapReachable("Сохранить");
        await(() -> dao.category(saved.type).color == 0xff8e24aa, "palette saves the selected color");
        if (calendar) {
            var uri = android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Events.CONTENT_URI,
                    dao.entry(saved.id).calendarEventId);
            await(() -> {
                try (var row = context.getContentResolver().query(uri,
                        new String[]{android.provider.CalendarContract.Events.EVENT_COLOR_KEY}, null, null, null)) {
                    return row != null && row.moveToFirst() && "3".equals(row.getString(0));
                }
            }, "saving the palette in Settings recolors the existing Calendar event");
        }
    }

    void runLive() {
        open();
        tap("Запустить Работа");
        await(() -> active("work"), "work running");
        Entry work = dao.activeOfType("work");
        String note = "Начал раньше";
        ZoneId zone = ZoneId.systemDefault();
        var started = java.time.Instant.ofEpochMilli(work.startTs).atZone(zone);
        var corrected = started.minusMinutes(16).withSecond(0).withNano(0);
        long from = corrected.toInstant().toEpochMilli();
        var monitor = test.addMonitor(EntryEditorActivity.class.getName(), null, false);
        try {
            tap("Изменить текущее занятие · Работа");
            Activity editor = test.waitForMonitorWithTimeout(monitor, 5000);
            if (editor == null) throw new AssertionError("running pencil opens standard editor");
            await(() -> find("Стоп") != null && find("Работа") != null, "populated running form");
            if (find("Окончание") != null || find("Отправить повторно в календарь") != null)
                throw new AssertionError("open interval cannot have an end or calendar retry");
            if (!corrected.toLocalDate().equals(started.toLocalDate())) {
                pick("Дата начала, " + started.format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT)),
                        DatePicker.class, p -> p.updateDate(corrected.getYear(), corrected.getMonthValue()-1, corrected.getDayOfMonth()));
            }
            pick("Время начала, " + started.format(DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)),
                    TimePicker.class, p -> { p.setHour(corrected.getHour()); p.setMinute(corrected.getMinute()); });
            enter("Комментарий", note);
            test.runOnMainSync(editor::recreate);
            await(() -> editor.isDestroyed() && find(note) != null && find("Стоп") != null, "live draft survives recreation");
            tapReachable("Сохранить");
            await(() -> find("Завершить · Работа") != null && dao.entry(work.id).startTs == from, "save keeps timer going");
        } finally { test.removeMonitor(monitor); }
        Entry saved = dao.entry(work.id);
        if (!note.equals(saved.comment) || saved.endTs != null || saved.calendarPending != 0
                || saved.calendarEventId != null || dao.reminderState().seriesStart() != from
                || dao.latestEventId() != work.id) throw new AssertionError("timer split, sent early or reminder not moved");

        tap("Запустить Перемещение");
        await(() -> active("move"), "parallel timer");
        Entry move = dao.activeOfType("move");
        tap("Изменить текущее занятие · Работа");
        tapReachable("Работа");
        tapReachable("Учёба");
        tapReachable("Выберите подкатегорию");
        tapReachable("Матан");
        enter(note, "Матан с начала");
        long beforeStop = System.currentTimeMillis();
        tapReachable("Стоп");
        await(() -> dao.entry(work.id).endTs != null && find("Завершить · Перемещение") != null, "stop saves form");
        Entry stopped = dao.entry(work.id);
        if (stopped.endTs < beforeStop || stopped.startTs != from || !"Матан".equals(stopped.subcategoryName)
                || !"Матан с начала".equals(stopped.comment) || dao.entry(move.id).endTs != null
                || dao.reminderState().seriesId() != 0) throw new AssertionError("stop must only close the edited timer");
        tap("Изменить текущее занятие · Перемещение");
        enter("Комментарий", "Не перезаписывать");
        if (!Tracker.switchFromWidget(context, move.type, move.id, dao.foregroundRevision(), System.currentTimeMillis()))
            throw new AssertionError("widget stops while editor is open");
        long closedAt = dao.entry(move.id).endTs;
        tapReachable("Сохранить");
        await(() -> find("Запустить Перемещение") != null, "stale form returns to updated journal");
        if (dao.entry(move.id).endTs != closedAt || dao.entry(move.id).comment != null || dao.active() != null)
            throw new AssertionError("stale live form modified a finished timer");

        tapReachable("Начать отметку · В офисе");
        await(() -> dao.activeOfType("office") != null, "background started");
        long mark = dao.activeOfType("office").id;
        tapReachable("Изменить текущую отметку · В офисе");
        tapReachable("Удалить");
        tapReachable("Отмена");
        if (dao.entry(mark) == null) throw new AssertionError("cancel preserves mark");
        tapReachable("Удалить");
        tapReachable("Удалить запись");
        await(() -> dao.entry(mark) == null && find("Начать отметку · В офисе") != null,
                "discard running mark without exporting it");
    }

    void runEditor() {
        if (dao.active() != null || dao.pendingDraft() != null) throw new AssertionError("Use an idle test journal");
        String note = "Проверка ручной записи " + SystemClock.elapsedRealtime();
        LocalDate today = LocalDate.now(), endDay = today.minusDays(3), startDay = endDay.minusDays(1);
        ZoneId zone = ZoneId.systemDefault();
        long start = startDay.atTime(23, 59).atZone(zone).toInstant().toEpochMilli();
        long end = endDay.atStartOfDay(zone).toInstant().toEpochMilli();
        long recentEnd = today.atStartOfDay(zone).toInstant().toEpochMilli();
        // Saving an entry older than the rolling window must open its day and scroll it into view.
        java.util.ArrayList<Long> newer = new java.util.ArrayList<>();
        for (int i = 0; i < 31; i++) newer.add(dao.saveClosed(0, "break", recentEnd, recentEnd, null));
        open();
        Instrumentation.ActivityMonitor monitor = test.addMonitor("app.dayline.EntryEditorActivity", null, false);
        try {
            tapReachable("Добавить запись");
            Activity editor = test.waitForMonitorWithTimeout(monitor, 5000);
            if (editor == null) throw new AssertionError("plus opens editor");
            await(() -> find("Выберите категорию") != null, "new category is empty");
            if (find("Удалить") != null) throw new AssertionError("new entry offers deletion");
            tapReachable("Сохранить");
            await(() -> find("Выберите категорию занятия") != null, "incomplete entry stays open");
            tapReachable("Выберите категорию");
            tapReachable("Учёба");
            tapReachable("Сохранить");
            await(() -> find("Выберите подкатегорию занятия") != null, "subject required");
            tapReachable("Выберите подкатегорию");
            tapReachable("Матан");
            String dateToday = today.format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT));
            pick("Дата начала, " + dateToday, DatePicker.class, p -> p.updateDate(startDay.getYear(), startDay.getMonthValue()-1, startDay.getDayOfMonth()));
            pick("Дата окончания, " + dateToday, DatePicker.class, p -> p.updateDate(endDay.getYear(), endDay.getMonthValue()-1, endDay.getDayOfMonth()));
            pick("Время начала", TimePicker.class, p -> { p.setHour(23); p.setMinute(59); });
            pick("Время окончания", TimePicker.class, p -> { p.setHour(0); p.setMinute(0); });
            enter("Комментарий", note);
            test.runOnMainSync(editor::recreate);
            await(() -> editor.isDestroyed() && find(note) != null, "draft survives recreation");
            tapReachable("Сохранить");
            await(() -> dao.recent(1000).stream().anyMatch(e -> note.equals(e.comment)), "closed manual entry saved");
        } finally { test.removeMonitor(monitor); }
        Entry created = dao.recent(1000).stream().filter(e -> note.equals(e.comment)).findFirst().orElseThrow();
        if (!"Матан".equals(created.subcategoryName) || created.subcategoryId == null || created.startTs != start || created.endTs != end || dao.active() != null) {
            throw new AssertionError("overnight interval saved with exact selected dates and no running timer");
        }
        // Timer-created history can contain seconds and milliseconds below the picker's precision.
        dao.saveClosed(created.id, created.type, created.subcategoryId, start + 321, end + 654, created.comment);
        String when = DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm:ss", Locale.forLanguageTag("ru"))
                .format(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(start), zone));
        tap("Изменить запись · Учёба · Матан · " + when);
        await(() -> find(note) != null && find("Матан") != null, "pencil opens populated editor");
        enter(note, note + " изменена");
        tapReachable("Сохранить");
        await(() -> (note + " изменена").equals(dao.entry(created.id).comment), "existing entry updated in place");
        Entry edited = dao.entry(created.id);
        if (edited.startTs != start + 321 || edited.endTs != end + 654 || !created.subcategoryId.equals(edited.subcategoryId)) {
            throw new AssertionError("comment edit preserved exact timestamps and subject");
        }
        tap("Изменить запись · Учёба · Матан · " + when);
        tapReachable("Удалить");
        tapReachable("Отмена");
        if (dao.entry(created.id) == null) throw new AssertionError("cancel deletion retained entry");
        tapReachable("Удалить");
        tapReachable("Удалить запись");
        await(() -> dao.entry(created.id) == null, "confirmed deletion");
        for (long id : newer) dao.deleteClosed(id);
    }

    void run() {
        if (dao.active() != null || dao.pendingDraft() != null) throw new AssertionError("Use disposable installation with idle journal");
        open();
        tap("Запустить Работа"); await(() -> active("work"), "work started from app");
        long workId = dao.active().id;
        await(() -> find("Остановить Работа") != null, "work shown");
        tap("Изменить текущее занятие · Работа");
        enter("Комментарий", "Разобрать почту");
        tapReachable("Сохранить");
        await(() -> "Разобрать почту".equals(dao.entry(workId).comment), "current comment saved");
        tap("Запустить Перемещение"); await(() -> active("move"), "second timer starts");
        long moveId = dao.activeOfType("move").id;
        if (dao.entry(workId).endTs != null) throw new AssertionError("movement closed work");
        await(() -> find("Остановить Перемещение") != null, "movement shown");
        tapReachable("Запустить Сон");
        await(() -> active("sleep"), "sleep starts without a task dialog");
        if (find("Темы для психолога") != null || dao.pendingDraft() != null)
            throw new AssertionError("retired actions still offered");
        tapReachable("Завершить · Перемещение");
        await(() -> !active("move") && active("sleep") && active("work"), "individual card stop");
        tapReachable("Остановить Сон");
        await(() -> !active("sleep") && active("work"), "individual category stop");
        tapReachable("Остановить Работа");
        await(() -> dao.active() == null, "all explicitly stopped");
        if (SyncWork.prefs(context).contains("calendarId")) {
            await(() -> dao.entry(workId).calendarEventId != null && dao.entry(moveId).calendarEventId != null,
                    "both overlapping intervals reached the calendar");
            Entry work = dao.entry(workId), move = dao.entry(moveId);
            if (work.calendarEventId.equals(move.calendarEventId) || work.startTs > move.startTs
                    || work.endTs < move.endTs || !"Разобрать почту".equals(work.comment))
                throw new AssertionError("overlapping timers lost their individual records");
        }
        tap("Настройки");
        tap("Категории");
        tap("Добавить категорию");
        enter("Название категории", "Чтение");
        tap("Сохранить");
        await(() -> find("Добавить категорию") != null && dao.categories().stream()
                .anyMatch(category -> category.name.equals("Чтение")), "custom category saved and list opened");
        tap("Назад");
        tapReachable("Добавить виджет на рабочий стол");
        tap("Добавить полный виджет");
        await(() -> find("Add to home screen") != null || find("Добавить на главный экран") != null, "launcher pin dialog");
        tap(find("Add to home screen") != null ? "Add to home screen" : "Добавить на главный экран");
        context.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        tap("Запустить Работа"); await(() -> active("work"), "launcher starts journal");
        await(() -> find("Остановить Работа") != null, "launcher shows the updated widget before switching");
        tap("Запустить Отдых"); await(() -> active("break") && active("work"), "launcher starts a second timer");
        AccessibilityNodeInfo root = test.getUiAutomation().getRootInActiveWindow();
        if (root == null || context.getPackageName().contentEquals(root.getPackageName())) throw new AssertionError("widget opened app");
        tap("Остановить Отдых"); await(() -> !active("break") && active("work"), "launcher stops only rest");
        await(() -> find("Запустить Отдых") != null, "launcher refresh after stopping rest");
        tap("Остановить Работа"); await(() -> dao.active() == null, "launcher stops work");
        tap("Настроить занятия виджета");
        tap("Чтение"); tap("Учёба"); tap("Сохранить виджет");
        tap("Запустить Чтение");
        await(() -> dao.active() != null && "Чтение".equals(dao.category(dao.active().type).name), "custom widget choice");
        tap("Остановить Чтение"); await(() -> dao.active() == null, "stop custom category");
        await(() -> find("Запустить Чтение") != null, "launcher shows stopped timer before opening subjects");

        tap("Выбрать подкатегорию · Учёба");
        tap("▶  Матан");
        await(() -> dao.active() != null && "Матан".equals(dao.active().subcategoryName), "widget starts chosen subject");
        tap("Выбрать подкатегорию · Учёба · Матан");
        tap("▶  Микра");
        await(() -> dao.active() != null && "Микра".equals(dao.active().subcategoryName), "widget switches subjects");
        tap("Выбрать подкатегорию · Учёба · 2");
        tap("■  Микра");
        await(() -> dao.activeForegrounds().size() == 1 && "Матан".equals(dao.active().subcategoryName),
                "widget stops only the chosen subject");
        tap("Выбрать подкатегорию · Учёба · Матан");
        tap("■  Матан");
        await(() -> dao.active() == null, "widget stops the remaining subject");
    }
}
