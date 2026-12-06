package app.dayline;

import android.app.Instrumentation;
import android.content.*;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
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

    private void open() {
        test.startActivitySync(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    private boolean active(String type) { Entry e = dao.active(); return e != null && type.equals(e.type); }

    void run() {
        if (dao.active() != null || dao.pendingDraft() != null) throw new AssertionError("Use disposable installation with idle journal");
        open();
        tap("Запустить Работа"); await(() -> active("work"), "work started from app");
        long workId = dao.active().id;
        await(() -> find("Остановить Работа") != null, "work shown");
        tap("Добавить комментарий");
        enter("Комментарий", "Разобрать почту");
        tap("Сохранить");
        await(() -> "Разобрать почту".equals(dao.entry(workId).comment), "current comment saved");
        tap("Запустить Перемещение"); await(() -> active("move"), "app switched to movement");
        if (!dao.entry(workId).endTs.equals(dao.active().startTs)) throw new AssertionError("non-contiguous switch");
        await(() -> find("Остановить Перемещение") != null, "movement shown");
        tap("Запустить Сон");
        await(() -> find("Задачи на завтра") != null, "offered Phase 1 draft");
        if (!dao.entry(workId).phaseOne || dao.pendingDraft().id != workId) throw new AssertionError("wrong closing entry");
        enter("По одной задаче на строку", "Купить билет\nПозвонить");
        await(() -> dao.draft(workId).text.equals("Купить билет\nПозвонить"), "daily tasks saved offline");
        // Intercept the real handoff at Instrumentation so a test cannot submit external notes.
        IntentFilter send = new IntentFilter(Intent.ACTION_SEND);
        try { send.addDataType("text/plain"); } catch (IntentFilter.MalformedMimeTypeException error) { throw new AssertionError(error); }
        Instrumentation.ActivityMonitor keep = test.addMonitor(send, new Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, null), true);
        try {
            tap("Передать в Google Keep");
            await(() -> keep.getHits() == 1 && dao.draft(workId).state == 1, "daily list handed to Keep");
        } finally { test.removeMonitor(keep); }
        tap("Остановить Сон"); await(() -> dao.active() == null, "stop from app");
        // Use the launcher's own pin dialog and its actual RemoteViews.
        if (SyncWork.prefs(context).contains("docId")) throw new AssertionError("Use a disposable, unconfigured Docs fixture");
        tap("Темы для психолога");
        enter("Одна тема", "Обсудить режим сна");
        tap("Добавить тему");
        await(() -> dao.topics().stream().anyMatch(row -> row.text.equals("Обсудить режим сна")), "topic queued offline");
        tap("Назад");
        tap("Настройки");
        tap("Добавить категорию");
        enter("Название категории", "Чтение");
        tap("Сохранить");
        await(() -> dao.categories().stream().anyMatch(category -> category.name.equals("Чтение")), "custom category saved");
        tap("Добавить виджет на рабочий стол");
        tap("Добавить полный виджет");
        await(() -> find("Add to home screen") != null || find("Добавить на главный экран") != null, "launcher pin dialog");
        tap(find("Add to home screen") != null ? "Add to home screen" : "Добавить на главный экран");
        context.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        tap("Запустить Работа"); await(() -> active("work"), "launcher starts journal");
        tap("Запустить Отдых"); await(() -> active("break"), "launcher switches journal");
        AccessibilityNodeInfo root = test.getUiAutomation().getRootInActiveWindow();
        if (root == null || context.getPackageName().contentEquals(root.getPackageName())) throw new AssertionError("widget opened app");
        tap("Остановить Отдых"); await(() -> dao.active() == null, "launcher stops journal");
        tap("Настроить занятия виджета");
        tap("Чтение"); tap("Учёба"); tap("Сохранить виджет");
        tap("Запустить Чтение");
        await(() -> dao.active() != null && "Чтение".equals(dao.category(dao.active().type).name), "custom widget choice");
        tap("Остановить Чтение"); await(() -> dao.active() == null, "stop custom category");

        tap("Выбрать подкатегорию · Учёба");
        tap("▶  Матан");
        await(() -> dao.active() != null && "Матан".equals(dao.active().subcategoryName), "widget starts chosen subject");
        tap("Выбрать подкатегорию · Учёба · Матан");
        tap("▶  Микра");
        await(() -> dao.active() != null && "Микра".equals(dao.active().subcategoryName), "widget switches subjects");
        tap("Выбрать подкатегорию · Учёба · Микра");
        tap("■  Микра");
        await(() -> dao.active() == null, "widget stops chosen subject");
    }
}
