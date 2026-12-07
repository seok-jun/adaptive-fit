package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.database.Cursor;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import java.util.List;
import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;

public final class CameraRegistrationTest extends Instrumentation {
    private static final String FLY = "펙덱 플라이";
    private CatalogScreenEvidence ui;
    private Activity workout;
    private Activity catalog;
    private boolean restart;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        ui = new CatalogScreenEvidence(this, args);
        restart = args != null && "restart".equals(args.getString("phase"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try (WorkoutStore store = new WorkoutStore(getTargetContext())) {
            if (!restart) exerciseFlow(store);
            else checkRestart(store);
            check(store.catalogForScreen().stream().filter(e -> FLY.equals(e.name())
                    && e.part() == ExerciseBodyPart.CHEST && !e.hidden()).count() == 1, "visible chest");
            check(count(store) == 1, "one actual");
            result.putString("stream", restart ? "PASS restart, My, ability, goal, report and chest aggregation" : "PASS cancel, recreation, rollback/retry, validation, register, one set, duplicate and restore");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        }
        finish(status, result);
    }

    private void checkRestart(WorkoutStore store) throws Exception {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        AbilityCatalog.Snapshot ability = AbilityCatalog.read(getTargetContext(), today, zone);
        check(!ability.catalogFailed() && ability.weights().contains(FLY)
                && ability.weightEstimate(FLY) != null, "ability");
        DailyCoach.Target target = new DailyGoals(store).target(FLY, today);
        check(target != null && target.reps() == 10 && target.sets() == 1, "goal");
        ExerciseRecordsData.Exercise report = new ExerciseRecordsRepository(getTargetContext(), new GoalAchievementRecords())
                .read(today, zone).exercise(FLY);
        check(report.part == ExerciseBodyPart.CHEST && report.latestSession.size() == 1
                && report.progress.days().containsKey(today), "report");
        DashboardHomeWorkouts.Snapshot home = DashboardHomeWorkouts.read(getTargetContext(),
                DashboardDateRange.day(today, zone));
        check(home.parts().get(FLY) == ExerciseBodyPart.CHEST
                && home.aggregation().exercises().get(FLY).sets() == 1, "chest totals");
        Activity my = startActivitySync(new Intent(getTargetContext(), ExerciseCatalogActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        check(ui.ui(() -> my.getWindow().getDecorView().findViewWithTag("catalog_item:" + FLY) != null), "My");
        runOnMainSync(my::finish);
    }

    private void exerciseFlow(WorkoutStore store) throws Exception {
        check(!getTargetContext().getDatabasePath("workouts.db").exists(), "fresh install");
        workout = startActivitySync(MainActivity.forRecording(getTargetContext()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        open("레그 익스텐션");
        check(ui.ui(() -> part() == ExerciseBodyPart.LOWER.ordinal() + 1), "lower");
        runOnMainSync(catalog::finish);
        waitChooser();
        check(!getTargetContext().getDatabasePath("workouts.db").exists(), "cancel wrote database");
        open(FLY);
        check(ui.ui(() -> part() == ExerciseBodyPart.CHEST.ordinal() + 1
                && FLY.contentEquals(field("name").getText()) && "10".contentEquals(field("goal").getText())), "fly");
        View save = ui.ui(() -> tagged("catalog_save"));
        for (String tag : new String[]{"camera_retake", "catalog_name", "catalog_part",
                "catalog_weight", "catalog_goal", "catalog_save", "camera_item:레그 프레스"}) {
            ui.revealInScrollViewport(ui.ui(() -> tagged(tag)));
        }
        ui.revealInScrollViewport(save);
        check(ui.ui(() -> save.isShown() && save.createAccessibilityNodeInfo().isClickable()), "accessible save");
        ui.ui(() -> { field("weight").setText("20"); field("goal").setText("101"); return save.performClick(); });
        check(ui.ui(() -> field("goal").createAccessibilityNodeInfo().getError() != null), "goal error");
        ActivityMonitor rotation = addMonitor(ExerciseCatalogActivity.class.getName(), null, false);
        runOnMainSync(catalog::recreate);
        catalog = waitForMonitorWithTimeout(rotation, 10000);
        removeMonitor(rotation);
        check(catalog != null, "recreation");
        waitForIdleSync();
        check(ui.ui(() -> "20".contentEquals(field("weight").getText())
                && "101".contentEquals(field("goal").getText())), "input lost");
        // Force the second write of the transaction to fail, then retry from the same form.
        android.database.sqlite.SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER fail_camera BEFORE INSERT ON exercise_catalog "
                + "BEGIN SELECT RAISE(ABORT, 'synthetic'); END");
        try {
            ui.ui(() -> {
                field("goal").setText("10");
                return tagged("catalog_save").performClick();
            });
            String failed = catalog.getString(R.string.catalog_save_failed);
            ui.window(list -> CatalogScreenEvidence.named(list, failed) != null, failed);
            sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            ui.await(() -> ui.ui(() -> catalog.hasWindowFocus() ? true : null), "failure dismissed");
            check(ui.ui(() -> FLY.contentEquals(field("name").getText())
                    && "20".contentEquals(field("weight").getText())), "failed save lost input");
            try (Cursor rows = store.plan(FLY)) {
                check(rows.getCount() == 0 && count(store) == 0, "partial registration");
            }
        } finally {
            db.execSQL("DROP TRIGGER fail_camera");
        }
        ui.ui(() -> {
            field("goal").setText("10");
            View action = tagged("catalog_save");
            action.performClick();
            return action.performClick();
        });
        waitSet(R.string.camera_created);
        check(count(store) == 0, "registration created a set");
        ui.ui(() -> workout.getWindow().getDecorView().findViewWithTag(10).performClick());
        ui.await(() -> count(store) == 1 ? true : null, "one rep selection");
        new DailyGoals(store).save(FLY, LocalDate.now(), new DailyCoach.Target(BigDecimal.valueOf(20), 10, 1, 0));
        for (boolean hidden : new boolean[]{false, true}) {
            ui.ui(() -> workout.findViewById(R.id.tab_workout).performClick());
            waitChooser();
            if (hidden) store.setExerciseHidden(FLY, true);
            open(null);
            ui.ui(() -> { field("name").setText(" 펙 덱플라이 "); return tagged("catalog_save").performClick(); });
            String label = catalog.getString(hidden ? R.string.catalog_show : R.string.camera_confirm);
            List<AccessibilityNodeInfo> nodes = ui.window(list -> CatalogScreenEvidence.named(list, label) != null, label);
            check(CatalogScreenEvidence.named(nodes, label).performAction(AccessibilityNodeInfo.ACTION_CLICK), label);
            waitSet(hidden ? R.string.camera_restored : R.string.camera_selected);
        }
    }

    private int count(WorkoutStore store) {
        try (Cursor history = store.history(FLY)) { return history.getCount(); }
    }

    private void open(String suggestion) throws Exception {
        Intent data = new Intent().putExtra(CameraSelectionActivity.SUGGESTION, suggestion);
        ActivityMonitor camera = addMonitor(CameraSelectionActivity.class.getName(),
                new ActivityResult(CameraSelectionActivity.PICK, data), true);
        ActivityMonitor picker = addMonitor(ExerciseCatalogActivity.class.getName(), null, false);
        ui.ui(() -> button(workout.getWindow().getDecorView(), workout.getString(R.string.camera_entry)).performClick());
        catalog = waitForMonitorWithTimeout(picker, 10000);
        removeMonitor(camera);
        removeMonitor(picker);
        check(catalog != null, "picker not opened");
        waitForIdleSync();
    }

    private void waitChooser() throws Exception {
        ui.await(() -> ui.ui(() -> workout.hasWindowFocus()
                ? button(workout.getWindow().getDecorView(), workout.getString(R.string.camera_entry)) : null), "chooser");
    }

    private void waitSet(int outcome) throws Exception {
        ui.await(() -> ui.ui(() -> workout.hasWindowFocus()
                ? workout.getWindow().getDecorView().findViewWithTag(10) : null), "set input");
        String expected = workout.getString(outcome, FLY);
        View notice = ui.ui(() -> workout.getWindow().getDecorView().findViewWithTag("camera_outcome"));
        ui.revealInScrollViewport(notice);
        check(ui.ui(() -> notice.getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE
                && expected.contentEquals(notice.createAccessibilityNodeInfo().getText())), "result announcement");
    }

    private View tagged(String tag) { return catalog.getWindow().getDecorView().findViewWithTag(tag); }
    private EditText field(String key) { return (EditText) tagged("catalog_" + key); }
    private int part() { return ((Spinner) tagged("catalog_part")).getSelectedItemPosition(); }

    private static Button button(View view, String label) {
        if (view instanceof Button b && label.contentEquals(b.getText())) return b;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Button result = button(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
