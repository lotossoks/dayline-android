package app.dayline;

import android.app.*;
import android.content.*;
import android.os.*;
import android.util.Log;

public final class DaylineInstrumentation extends Instrumentation {
    private Bundle options;
    @Override public void onCreate(Bundle args) { super.onCreate(args); options = args == null ? new Bundle() : args; start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            int checks = JournalChecks.run(getTargetContext());
            int diagnostics = DiagnosticsChecks.run(getTargetContext());
            int feedChecks = JournalFeedChecks.run(getTargetContext());
            int breakChecks = BreakTimelineChecks.run(getTargetContext());
            int backups = BackupChecks.run(getTargetContext());
            if ("true".equals(options.getString("live")))
                CalendarChecks.withTestGoogleCalendar(this, new JournalSmoke(this)::runLive);
            if ("true".equals(options.getString("feed"))) new JournalSmoke(this).runFeed();
            if ("true".equals(options.getString("compact"))) new CompactWidgetChecks(this).run();
            if ("true".equals(options.getString("editor"))) new JournalSmoke(this).runEditor();
            if ("true".equals(options.getString("slider"))) BreakSliderChecks.run(this);
            if ("true".equals(options.getString("calendar"))) CalendarChecks.run(this);
            if ("true".equals(options.getString("smoke"))) {
                JournalSmoke smoke = new JournalSmoke(this);
                if ("true".equals(options.getString("calendar"))) CalendarChecks.withTestGoogleCalendar(this, smoke::run);
                else smoke.run();
            }
            if ("true".equals(options.getString("background"))) {
                JournalSmoke smoke = new JournalSmoke(this);
                if ("true".equals(options.getString("calendar"))) CalendarChecks.withTestGoogleCalendar(this, smoke::runBackground);
                else smoke.runBackground();
            }
            if ("true".equals(options.getString("subjects"))) new JournalSmoke(this).runSubjects();
            if ("true".equals(options.getString("diagnostics"))) DiagnosticsChecks.runUi(this);
            if ("true".equals(options.getString("timeline"))) TimelineChecks.run(this);
            result.putString("stream", "PASS: " + checks + " journal checks, " + feedChecks + " feed checks, " + breakChecks + " break timeline checks, " + backups + " backup checks. Slider=" + options.getString("slider", "false")
                    + " Diagnostics=" + diagnostics + " DiagnosticsUI=" + options.getString("diagnostics", "false")
                    + " TimelineUI=" + options.getString("timeline", "false")
                    + " Compact=" + options.getString("compact", "false")
                    + " Calendar=" + options.getString("calendar", "false")
                    + " Background=" + options.getString("background", "false")
                    + " Subjects=" + options.getString("subjects", "false")
                    + " FeedUI=" + options.getString("feed", "false")
                    + " Editor=" + options.getString("editor", "false") + " Live=" + options.getString("live", "false") + " UI=" + options.getString("smoke") + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("stream", "FAIL: " + Log.getStackTraceString(e) + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
