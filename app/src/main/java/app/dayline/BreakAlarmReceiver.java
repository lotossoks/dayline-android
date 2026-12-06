package app.dayline;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BreakAlarmReceiver extends BroadcastReceiver {
    static final String WAKE = "app.dayline.break.WAKE";

    @Override public void onReceive(Context context, Intent intent) {
        if (!WAKE.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        Breaks.refreshFromSystem(context, pending::finish);
    }
}
