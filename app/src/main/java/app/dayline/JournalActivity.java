package app.dayline;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.widget.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static app.dayline.Ui.*;

abstract class JournalActivity extends Activity {
    // Keep draft writes in tap/typing order across rotations and screens.
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    LinearLayout body;

    void page(String title) {
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        LinearLayout header = row(this);
        pad(header, 16, 10);
        boolean rootScreen = Navigation.isRoot(this);
        if (!rootScreen) header.addView(button(this, "Назад", false, this::finish));
        TextView caption = text(this, title, rootScreen ? 26 : 22, INK, true);
        pad(caption, rootScreen ? 2 : 12, 0);
        weight(header, caption);
        add(root, header, 0);
        ScrollView scroll = new ScrollView(this);
        body = column(this);
        body.setFocusableInTouchMode(true);
        pad(body, 16, 10);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (rootScreen) add(root, Navigation.bar(this), 0);
        setContentView(root);
    }

    <T> void background(Callable<T> work, Consumer<T> success) {
        background(work, success, e -> message("Не удалось сохранить или прочитать данные. Попробуйте ещё раз."));
    }

    <T> void background(Callable<T> work, Consumer<T> success, Consumer<Exception> failure) {
        IO.execute(() -> {
            try {
                T value = work.call();
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) success.accept(value); });
            } catch (Exception e) {
                Log.w("Dayline", "Operation failed: " + e.getClass().getSimpleName());
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) failure.accept(e); });
            }
        });
    }

    void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
