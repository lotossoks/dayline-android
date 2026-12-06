package app.dayline;

import android.app.Application;

public final class DaylineApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        SyncWork.recover(this);
    }
}
