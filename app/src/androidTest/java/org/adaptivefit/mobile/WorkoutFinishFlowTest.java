package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.DatabaseUtils;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;

import static org.adaptivefit.mobile.CatalogScreenEvidence.bounds;
import static org.adaptivefit.mobile.CatalogScreenEvidence.check;

/** Run on a fresh synthetic installation. The display phase leaves a completed workout for TalkBack. */
public final class WorkoutFinishFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스", BENCH = "벤치 프레스";
    private CatalogScreenEvidence screen;
    private boolean display;
    private WorkoutStore store;
    private Activity main;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        display = "display".equals(args.getString("phase"));
        screen = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int status = Activity.RESULT_CANCELED;
        FeedbackActivity.ModelRunner runner = FeedbackActivity.modelRunner;
        Context app = getTargetContext();
        try (WorkoutStore database = new WorkoutStore(app)) {
            check(!app.getDatabasePath("workouts.db").exists(), "fresh synthetic installation required");
            store = database;
            store.configure(LEG, new BigDecimal("100"), 7);
            store.configure(BENCH, new BigDecimal("95"), 7);
            String key = store.newCardio();
            store.selectCardioType(key, 1);
            store.editCardio(key, "25");
            main = startActivitySync(MainActivity.forRecording(app)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            focus(main);
            exerciseAndFinish(key);
            if (!display) nextWorkout(key);
            report.putString("stream", "PASS finish " + (display ? "display" : "flow") + screen.report());
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            screen.captureFailure("finish", failure);
            report.putString("stream", "FAIL finish " + screen.report());
        } finally {
            FeedbackActivity.modelRunner = runner;
            if (main != null) runOnMainSync(main::finish);
        }
        finish(status, report);
    }

    private void exerciseAndFinish(String key) throws Exception {
        tap(tag(main, "exercise:" + LEG));
        check(absent(main, "feedback_finish_weight") && store.openWeight() == 0, "finish before first set");
        if (!display) {
            tap(tag(main, 7));
            tap(tag(main, "set_undo"));
            check(absent(main, "feedback_finish_weight") && store.openWeight() == 0, "finish after undo");
        }
        tap(tag(main, 7));
        long session = store.openWeight();
        tap(label(main, "종목 변경"));
        tap(tag(main, "exercise:" + BENCH));
        tap(tag(main, 7));
        check(session != 0 && store.openWeight() == session && count("SELECT count(*) FROM actual WHERE session_id="
                + session + " AND reps=7") == 2, "two exercises in one session");
        View finish = tag(main, "feedback_finish_weight");
        screen.revealInScrollViewport(finish);
        screen.ui(() -> {
            int touch = Foundation.size(main, R.dimen.touch);
            for (View action : new View[]{find(root(main), "종목 변경"), finish}) {
                check(action != null && action.isEnabled() && bounds(action).height() == action.getHeight()
                        && action.getHeight() >= touch && action.getWidth() >= touch, "weight actions visible");
            }
            return null;
        });
        capture("actions");
        Activity receipt = launch(FeedbackActivity.class, finish, !display);
        long ended = end(session);
        check(ended > 0 && store.openWeight() == 0 && store.latestReceipt("weight") == session, "finished");
        for (String value : new String[]{"웨이트 완료", "2세트를 해냈어요", "1,365 kg×회"}) {
            TextView view = label(receipt, value);
            check(screen.ui(() -> bounds(view).height() == view.getHeight() && view.getHeight() > 0),
                    "visible receipt " + value);
        }
        capture("receipt", (TextView) tag(receipt, "finish_home"));
        back(main);
        completed(session, ended);
        capture("back");
        Activity history = launch(FeedbackActivity.class, tag(main, "feedback_latest_weight"), false);
        label(history, "1,365 kg×회");
        back(main);
        completed(session, ended);
        check(store.cardioInput(key).minutes().equals("25"), "receipt changed cardio draft");
        screen.record("two exercises · 2 sets · 1,365 kg×회 · Back and recent preserved end");
    }

    private void completed(long session, long ended) throws Exception {
        label(main, "웨이트 완료");
        check(screen.ui(() -> find(root(main), "다음 세트") == null), "returned to closed set");
        check(absent(main, "feedback_finish_weight") && end(session) == ended && store.openWeight() == 0
                && count("SELECT COUNT(*) FROM workout_session") == 1, "changed receipt");
    }

    private void nextWorkout(String key) throws Exception {
        tap(tag(main, "exercise:" + LEG));
        check(store.openWeight() == 0, "selecting exercise started another session");
        tap(tag(main, 7));
        long next = store.openWeight();
        check(next != 0 && next != store.latestReceipt("weight"), "new session");
        Activity previous = launch(FeedbackActivity.class, tag(main, "feedback_latest_weight"), false);
        label(previous, "2세트를 해냈어요");
        back(main);
        tag(main, 7);
        check(store.openWeight() == next, "history closed new session");

        var db = store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_end BEFORE UPDATE OF ended_at ON workout_session "
                + "BEGIN SELECT RAISE(ABORT,'synthetic'); END");
        Activity receipt = launch(FeedbackActivity.class, tag(main, "feedback_finish_weight"), false);
        check(store.openWeight() == next && absent(receipt, "finish_home"), "reported unsuccessful write");
        db.execSQL("DROP TRIGGER reject_end");
        Context app = getTargetContext();
        var prefs = app.getSharedPreferences("coaching", Context.MODE_PRIVATE);
        String today = LocalDate.now().toString();
        check(prefs.edit().putInt(today, 9).commit(), "inject unreadable measurement");
        tap(tag(receipt, "feedback_retry"));
        long ended = end(next);
        label(receipt, "웨이트 완료");
        tag(receipt, "finish_home");
        tag(receipt, "finish_cardio");
        check(ended > 0 && absent(receipt, "finish_volume"), "read error after successful save");
        check(prefs.edit().remove(today).commit(), "repair measurement");
        try (CoachingStore coaching = new CoachingStore(app)) {
            coaching.saveGoal(CoachingStore.GROWTH);
        }
        FeedbackActivity.modelRunner = (context, data) -> { throw new Exception("synthetic model failure"); };
        tap(tag(receipt, "feedback_retry"));
        label(receipt, "1세트를 해냈어요");
        label(receipt, "700 kg×회");
        label(receipt, app.getString(R.string.feedback_fallback));
        check(end(next) == ended && count("SELECT COUNT(*) FROM workout_session") == 2, "retry finished twice");
        Activity cardio = launch(FeedbackActivity.class, tag(receipt, "finish_cardio"), true);
        check(key.equals(cardio.getIntent().getStringExtra("key")), "draft key");
        TextView minutes = (TextView) tag(cardio, "feedback_minutes");
        Spinner type = (Spinner) tag(cardio, "feedback_cardio_type");
        check(screen.ui(() -> "25".contentEquals(minutes.getText()) && type.getSelectedItemPosition() == 1),
                "missing running draft");
        tap(tag(cardio, "feedback_finish_cardio"));
        label(cardio, "유산소 완료");
        label(cardio, "25분 동안 운동했어요");
        capture("cardio", (TextView) tag(cardio, "finish_home"));
        Activity home = launch(DashboardActivity.class, tag(cardio, "finish_home"), false);
        check(screen.ui(() -> home.findViewById(R.id.home_dashboard) != null)
                && store.openWeight() == 0 && end(next) == ended,
                "home or receipt changed");
        screen.tap(screen.ui(() -> home.findViewById(R.id.tab_workout)));
        focus(main);
        check(screen.ui(() -> find(root(main), "다음 세트") == null), "tab reopened finished set");
        Activity latest = launch(FeedbackActivity.class, tag(main, "feedback_latest_weight"), false);
        tap(tag(latest, "finish_home"));
        focus(home);
        check(end(next) == ended, "home reused, end unchanged");
        screen.record("independent new session · write/read/model failures · draft · cardio receipt · home");
    }

    private long count(String query) {
        return DatabaseUtils.longForQuery(store.getReadableDatabase(), query, null);
    }

    private long end(long id) {
        return count("SELECT ended_at FROM workout_session WHERE id=" + id);
    }

    private void capture(String name, TextView... primaryActions) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(500);
        Bitmap image = getUiAutomation().takeScreenshot();
        try (var out = new FileOutputStream(new File(getTargetContext().getCacheDir(), "finish-" + name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out), name);
            for (TextView action : primaryActions) {
                var box = screen.ui(() -> bounds(action));
                check(!box.isEmpty() && image.getPixel(box.left + box.width() / 6, box.centerY())
                        == action.getContext().getColor(R.color.active)
                        && screen.ui(action::getCurrentTextColor) == action.getContext().getColor(R.color.on_active),
                        "home button colors in " + name);
            }
        } finally {
            image.recycle();
        }
    }

    private void back(Activity page) throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        focus(page);
    }

    private void focus(Activity page) throws Exception {
        screen.await(() -> screen.ui(() -> page.hasWindowFocus() ? page : null), "window focus " + page);
        waitForIdleSync();
    }

    private void tap(View view) throws Exception {
        screen.revealInScrollViewport(view);
        screen.tap(view);
    }

    private Activity launch(Class<? extends Activity> type, View view, boolean twice) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            if (twice) {
                runOnMainSync(() -> { view.performClick(); view.performClick(); });
            } else {
                tap(view);
            }
            Activity page = waitForMonitorWithTimeout(monitor, 5000);
            check(page != null, "missing " + type);
            focus(page);
            check(monitor.getHits() == 1, "duplicate navigation " + type);
            return page;
        } finally {
            removeMonitor(monitor);
        }
    }

    private View root(Activity page) { return page.getWindow().getDecorView(); }

    private boolean absent(Activity page, Object tag) throws Exception {
        return screen.ui(() -> root(page).findViewWithTag(tag) == null);
    }

    private View tag(Activity page, Object tag) throws Exception {
        return screen.await(() -> screen.ui(() -> root(page).findViewWithTag(tag)), "tag " + tag);
    }

    private TextView label(Activity page, String value) throws Exception {
        return screen.await(() -> screen.ui(() -> find(root(page), value)), value);
    }

    private TextView find(View view, String value) {
        if (view instanceof TextView text && value.contentEquals(text.getText()) && text.isShown()) return text;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView child = find(group.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }
}
