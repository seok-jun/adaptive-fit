package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.adaptivefit.mobile.CatalogScreenEvidence.check;

/** Run only in a freshly cleared synthetic sandbox. */
public final class HomeStatsFlowTest extends Instrumentation {
    private final LocalDate sunday = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
    private final CountDownLatch ready = new CountDownLatch(1);
    private CatalogScreenEvidence screen;
    private DashboardActivity home;
    private Activity child;
    private boolean display;
    private String theme;
    private float scale;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        screen = new CatalogScreenEvidence(this, args);
        display = "display".equals(args.getString("phase"));
        theme = args.getString("theme", "light");
        scale = Float.parseFloat(args.getString("scale", "1.0"));
        start();
    }

    @Override public void onStart() {
        var clock = DashboardActivity.clock;
        var original = DashboardActivity.cardCheck;
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try (WorkoutStore store = new WorkoutStore(getTargetContext())) {
            DashboardActivity.clock = () -> sunday.atTime(15, 0).atZone(ZoneId.systemDefault());
            DashboardActivity.cardCheck = id -> {
                if (id != R.id.home_volume) return;
                try {
                    check(ready.await(12, TimeUnit.SECONDS), "release loading state");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            };
            home = DashboardHomeFlowTest.launch(this);
            check(screen.ui(() -> find(home.findViewById(R.id.home_volume), R.string.home_loading) != null
                    && home.findViewById(R.id.home_current_dates) == null), "loading is not empty");
            ready.countDown();
            awaitRows(0);
            capture("first");
            String exercise = home.getResources().getStringArray(R.array.exercises)[0];
            store.configure(exercise, BigDecimal.valueOf(80), 8);
            for (int i = 0; i < 3; i++) store.record(exercise, BigDecimal.valueOf(80), 8, 0);
            store.finishWeight(store.openWeight());
            var db = store.getWritableDatabase();
            long noon = sunday.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            db.execSQL("UPDATE actual SET recorded_at=?", new Object[]{noon});
            db.execSQL("INSERT INTO workout_session(kind,request_key,ended_at,cardio_minutes)"
                    + " VALUES('cardio','sunday',?,20)", new Object[]{noon});
            runOnMainSync(home::refresh);
            awaitWeek();
            check(screen.ui(() -> rows().getChildCount() == 0 && selectedDay().getTag().equals(sunday)
                    && home.findViewById(R.id.home_delta) == null
                    && label(R.id.home_days_metric).equals("1일") && label(R.id.home_sets_metric).equals("3세트")
                    && label(R.id.home_cardio_metric).equals("20분")
                    && label(R.id.home_volume_metric).contains("1,920 kg×회")), "Sunday only, no previous baseline");
            capture("sunday");
            runOnMainSync(() -> ((ScrollView) home.findViewById(R.id.home_dashboard)).scrollTo(0,
                    home.findViewById(R.id.home_volume).getTop()));
            capture("week");
            View row = screen.ui(this::selectedDay);
            screen.revealInScrollViewport(row);
            capture("date");
            if (!display) {
                open(row, FeedbackActivity.class);
                String details = screen.ui(() -> ((TextView) child.getWindow().getDecorView()
                        .findViewWithTag("feedback_body")).getText().toString());
                check(sunday.toString().equals(child.getIntent().getStringExtra("day"))
                        && details.contains("웨이트 3세트") && details.contains("유산소 20분")
                        && details.contains("1920 kg×회"), "daily summary " + details);
                capture("detail");
                back();
                open(home.findViewById(R.id.home_exercise_reports_slot), ExerciseRecordsActivity.class);
                tap(reportItem("records_exercise"));
                TextView session = (TextView) reportItem("records_session");
                check(screen.ui(() -> session.getText().toString().contains("80 kg × 8·8·8회")),
                        "exercise report contains the three actual sets");
                screen.revealInScrollViewport(session);
                capture("exercise");
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                reportItem("records_exercise");
                back();
            }
            tap(home.findViewById(R.id.home_toggle_dates));
            awaitRows(7);
            for (int i = 0; i < 7; i++) {
                int index = i;
                check(screen.ui(() -> rows().getChildAt(index).getTag().equals(sunday.minusDays(6 - index))
                        && rows().getChildAt(index).getHeight() >= Foundation.size(home, R.dimen.touch)),
                        "seven touch targets in Monday-Sunday order");
            }
            capture("all");
            tap(home.findViewById(R.id.home_toggle_dates));
            awaitRows(0);
            screen.record("loading, first, Sunday 3 sets 20 minutes, Monday-Sunday and collapse "
                    + theme + " " + scale + " " + home.getResources().getConfiguration().screenWidthDp + "dp");
            if (!display) {
                store.record(exercise, BigDecimal.ZERO, 8, 0);
                store.finishWeight(store.openWeight());
                db.execSQL("UPDATE actual SET recorded_at=? WHERE id=(SELECT MAX(id) FROM actual)",
                        new Object[]{sunday.minusWeeks(1).atTime(12, 0).atZone(ZoneId.systemDefault())
                                .toInstant().toEpochMilli()});
                runOnMainSync(home::refresh);
                screen.await(() -> screen.ui(() -> home.findViewById(R.id.home_delta)), "zero-weight comparison");
                check(screen.ui(() -> label(R.id.home_delta).equals(home.getString(R.string.home_comparison,
                        "0", "+1,920", "+20"))), "0 kg is an actual workout");
                capture("zero");
                DashboardActivity.cardCheck = id -> {
                    if (id == R.id.home_volume) throw new IllegalStateException("synthetic");
                };
                runOnMainSync(home::refresh);
                View retry = screen.await(() -> screen.ui(() -> find(home.findViewById(R.id.home_volume),
                        R.string.home_retry)), "retry");
                check(screen.ui(() -> rows() == null && home.findViewById(R.id.home_delta) == null
                        && home.findViewById(R.id.home_exercise_reports_slot).isEnabled()
                        && find(home.findViewById(R.id.home_volume), R.string.home_volume_empty) == null),
                        "failure must not masquerade as zero, empty or stale");
                screen.revealInScrollViewport(retry);
                capture("error");
                DashboardActivity.cardCheck = original;
                tap(retry);
                awaitWeek();
                check(screen.ui(() -> label(R.id.home_delta).contains("+1,920")), "comparison restored");
                screen.record("day totals, exercise records and back, previous 0 kg, retry");
            }
            result.putString("stream", "PASS home stats " + screen.report());
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            screen.captureFailure("home-stats", failure);
            result.putString("stream", "FAIL home stats " + screen.report());
        } finally {
            ready.countDown();
            DashboardActivity.clock = clock;
            DashboardActivity.cardCheck = original;
            if (child != null) runOnMainSync(child::finish);
            if (home != null) runOnMainSync(home::finish);
        }
        finish(status, result);
    }

    private void capture(String name) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(450);
        Configuration config = home.getResources().getConfiguration();
        boolean dark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        check(theme.equals(dark ? "dark" : "light") && Math.abs(config.fontScale - scale) < .01f,
                "screen configuration");
        Bitmap image = getUiAutomation().takeScreenshot();
        File directory = new File(home.getCacheDir(), "home-stats");
        check(directory.isDirectory() || directory.mkdir(), "capture directory");
        try (var out = new FileOutputStream(new File(directory, name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out), "capture " + name);
        } finally {
            image.recycle();
        }
    }

    private void tap(View view) throws Exception {
        screen.revealInScrollViewport(view);
        screen.tap(view);
    }

    private void open(View view, Class<? extends Activity> type) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            tap(view);
            child = waitForMonitorWithTimeout(monitor, 5000);
            check(child != null, "open " + type);
            waitForIdleSync();
        } finally {
            removeMonitor(monitor);
        }
    }

    private View reportItem(String name) throws Exception {
        return screen.await(() -> screen.ui(() -> child.getWindow().getDecorView().findViewWithTag(name)), name);
    }

    private void back() throws Exception {
        View old = screen.ui(this::rows);
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        screen.await(() -> screen.ui(() -> home.hasWindowFocus() && rows() != old ? rows() : null), "return");
        child = null;
        awaitWeek();
    }

    private View selectedDay() { return home.findViewById(R.id.home_selected_volume); }

    /** The dates stay folded, so the week's own numbers tell when it has loaded. */
    private void awaitWeek() throws Exception {
        screen.await(() -> screen.ui(() -> home.findViewById(R.id.home_days_metric) != null
                && !rows().isLayoutRequested() ? rows() : null), "week summary");
        waitForIdleSync();
    }

    private ViewGroup rows() { return home.findViewById(R.id.home_current_dates); }

    private void awaitRows(int count) throws Exception {
        screen.await(() -> screen.ui(() -> rows() != null && !rows().isLayoutRequested()
                && rows().getChildCount() == count ? rows() : null), count + " rows");
        waitForIdleSync();
    }

    private String label(int id) { return ((TextView) home.findViewById(id)).getText().toString(); }

    private TextView find(View parent, int label) {
        if (parent instanceof TextView text && home.getString(label).contentEquals(text.getText())) return text;
        if (parent instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView match = find(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }
}
