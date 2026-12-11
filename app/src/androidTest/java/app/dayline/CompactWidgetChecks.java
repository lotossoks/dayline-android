package app.dayline;

import android.app.Instrumentation;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.SizeF;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

/** Opt-in integration with two real widget IDs, their host views, and the configuration activity. */
final class CompactWidgetChecks {
    private final Instrumentation test;
    private final Context context;
    private final AppWidgetManager manager;
    private final JournalDao dao;

    CompactWidgetChecks(Instrumentation test) {
        this.test = test;
        context = test.getTargetContext();
        manager = AppWidgetManager.getInstance(context);
        dao = Journal.get(context).dao();
    }

    void run() throws Exception {
        if (dao.active() != null) throw new AssertionError("Use an idle disposable installation");
        ComponentName provider = new ComponentName(context, "app.dayline.CompactTimerWidget");
        if (manager.getInstalledProviders().stream().noneMatch(info -> info.provider.equals(provider))) {
            throw new AssertionError("Compact provider missing from launcher picker");
        }
        AppWidgetHost host = main(() -> new AppWidgetHost(context, 0x21c));
        try {
            main(() -> { host.startListening(); return null; });
            int first = bind(host, provider);
            int second = bind(host, provider);
            configure(first, "Работа", "Отдых", "Перемещение");
            configure(second, "Учёба");
            AppWidgetHostView firstView = main(() -> host.createView(context, first, manager.getAppWidgetInfo(first)));
            AppWidgetHostView secondView = main(() -> host.createView(context, second, manager.getAppWidgetInfo(second)));

            size(first, 84, 160);
            await(() -> main(() -> {
                View work = find(firstView, "Запустить Работа");
                View rest = find(firstView, "Запустить Отдых");
                return work != null && rest != null && work.getParent() != rest.getParent();
            }), "wrap buttons in a narrow host");
            size(first, 300, 50);
            await(() -> main(() -> {
                View work = find(firstView, "Запустить Работа");
                View rest = find(firstView, "Запустить Отдых");
                View move = find(firstView, "Запустить Перемещение");
                return work != null && rest != null && move != null && rest.getParent() == work.getParent()
                        && move.getParent() == work.getParent();
            }), "put all buttons on the wide row");
            await(() -> main(() -> find(secondView, "Выбрать подкатегорию · Учёба") != null
                    && find(secondView, "Запустить Работа") == null), "second instance keeps its own categories");

            tap(firstView, "Запустить Работа");
            await(() -> dao.active() != null && "work".equals(dao.active().type), "tap starts exact category");
            await(() -> main(() -> {
                TextView work = (TextView) find(firstView, "Остановить Работа");
                TextView rest = (TextView) find(firstView, "Запустить Отдых");
                return work != null && rest != null && work.getCurrentTextColor() != rest.getCurrentTextColor();
            }), "active button is visually distinct");
            tap(firstView, "Запустить Отдых");
            await(() -> dao.activeOfType("work") != null && dao.activeOfType("break") != null,
                    "compact widget starts two categories independently");
            await(() -> main(() -> find(firstView, "Остановить Работа") != null
                    && find(firstView, "Остановить Отдых") != null), "both active buttons show their stop action");
            tap(firstView, "Остановить Отдых");
            await(() -> dao.activeOfType("break") == null && dao.activeOfType("work") != null,
                    "stopping rest leaves work running");
            tap(firstView, "Остановить Работа");
            await(() -> dao.active() == null, "tap stops the last category");
        } finally {
            main(() -> { host.stopListening(); host.deleteHost(); return null; });
        }
    }

    private int bind(AppWidgetHost host, ComponentName provider) throws Exception {
        int id = host.allocateAppWidgetId();
        // Only the isolated test host gets a binding, like the real launcher.
        if (Build.VERSION.SDK_INT >= 29) test.getUiAutomation().adoptShellPermissionIdentity("android.permission.BIND_APPWIDGET");
        try {
            if (!manager.bindAppWidgetIdIfAllowed(id, provider)) {
                throw new AssertionError("Grant widget binding to app.dayline on the test device");
            }
        } finally {
            if (Build.VERSION.SDK_INT >= 29) test.getUiAutomation().dropShellPermissionIdentity();
        }
        return id;
    }

    private void configure(int id, String... labels) throws Exception {
        Intent intent = new Intent(context, WidgetConfigActivity.class)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        WidgetConfigActivity activity = (WidgetConfigActivity) test.startActivitySync(intent);
        try {
            View root = activity.getWindow().getDecorView();
            await(() -> main(() -> find(root, "Работа") instanceof CheckBox), "load widget categories");
            main(() -> {
                ArrayList<CheckBox> options = new ArrayList<>();
                checkBoxes(root, options);
                for (CheckBox box : options) if (box.isChecked()) box.performClick();
                View save = find(root, "Сохранить виджет");
                if (save.isEnabled()) throw new AssertionError("Empty selection must be disabled");
                for (String label : labels) ((CheckBox) find(root, label)).performClick();
                if (!save.isEnabled() || !save.performClick()) throw new AssertionError("Save " + Arrays.toString(labels));
                return null;
            });
        } finally {
            main(() -> { activity.finish(); return null; });
        }
    }

    private void size(int id, int width, int height) {
        Bundle options = new Bundle();
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height);
        if (Build.VERSION.SDK_INT >= 31) {
            ArrayList<SizeF> sizes = new ArrayList<>();
            sizes.add(new SizeF(width, height));
            options.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, sizes);
        }
        manager.updateAppWidgetOptions(id, options);
    }

    private void tap(View root, String description) throws Exception {
        await(() -> main(() -> {
            View button = find(root, description);
            return button != null && button.performClick();
        }), description);
    }

    private static View find(View root, String label) {
        if (label.contentEquals(String.valueOf(root.getContentDescription()))
                || (root instanceof TextView && label.contentEquals(((TextView) root).getText()))) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = find(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void checkBoxes(View root, ArrayList<CheckBox> options) {
        if (root instanceof CheckBox) options.add((CheckBox) root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) checkBoxes(group.getChildAt(i), options);
        }
    }

    private <T> T main(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        test.runOnMainSync(task);
        return task.get();
    }

    private static void await(Callable<Boolean> ready, String message) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (ready.call()) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError(message);
    }
}
