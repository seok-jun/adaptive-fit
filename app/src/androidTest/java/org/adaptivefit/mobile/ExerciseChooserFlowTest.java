package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.util.List;

import static org.adaptivefit.mobile.CatalogScreenEvidence.bounds;
import static org.adaptivefit.mobile.CatalogScreenEvidence.check;
import static org.adaptivefit.mobile.CatalogScreenEvidence.named;

/** Run on a fresh synthetic device. Display mode leaves the 30-exercise fixture for TalkBack. */
public final class ExerciseChooserFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스", NEW = "케이블 로우";
    private CatalogScreenEvidence ui;
    private MainActivity main;
    private Activity form;
    private WorkoutStore store;
    private boolean display;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        ui = new CatalogScreenEvidence(this, args);
        display = args != null && "display".equals(args.getString("phase"));
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try (WorkoutStore db = new WorkoutStore(getTargetContext())) {
            store = db;
            check(!getTargetContext().getDatabasePath("workouts.db").exists(), "fresh install");
            main = DashboardHomeFlowTest.launchRecording(this);
            focus(main);
            visible(label(LEG));
            capture("fresh");
            ui.tap(label(LEG));
            for (int id : new int[]{R.string.initial_weight, R.string.goal}) {
                TextView title = label(main.getString(id));
                runOnMainSync(() -> ((EditText) main.findViewById(title.getLabelFor()))
                        .setText(id == R.string.goal ? "8" : "50"));
            }
            ui.tap(label(main.getString(R.string.start_sets)));
            tagged(main, 8);
            fixture();
            ui.tap(main.findViewById(R.id.tab_workout));
            visible(label("기구 촬영"));
            visible(label("종목 추가"));
            visible(label("러닝 25분 이어서"));
            visible(label("레그 프레스 이어서"));
            check(ui.ui(() -> root(main).findViewWithTag("exercise:숨긴 로우") == null
                    && root(main).findViewWithTag("recent:숨긴 로우") == null), "hidden in chooser");
            capture("thirty");
            if (!display) flow();
            report.putString("stream", "PASS chooser " + (display ? "display" : "flow") + ui.report());
            result = Activity.RESULT_OK;
        } catch (Throwable failure) {
            ui.captureFailure("chooser", failure);
            report.putString("stream", "FAIL chooser " + ui.report());
        } finally {
            if (form != null) runOnMainSync(form::finish);
            if (main != null) runOnMainSync(main::finish);
        }
        finish(result, report);
    }

    private void fixture() {
        for (int i = 1; i <= 26; i++) {
            store.registerExercise("등 운동 " + i, ExerciseBodyPart.BACK, BigDecimal.TEN, 10);
        }
        store.registerExercise("숨긴 로우", ExerciseBodyPart.BACK, BigDecimal.TEN, 10);
        for (String name : List.of("등 운동 1", LEG, "등 운동 2", "등 운동 3", LEG, "숨긴 로우")) {
            store.record(name, BigDecimal.TEN, 8, 0);
        }
        store.setExerciseHidden("숨긴 로우", true);
        String key = store.newCardio();
        store.selectCardioType(key, 1);
        store.editCardio(key, "25");
        check(ExerciseCatalog.visibleNames(store.catalog()).length == 30, "fixture");
        check(store.chooser().recent().equals(List.of(LEG, "등 운동 3", "등 운동 2")), "recent order");
    }

    private void flow() throws Exception {
        long session = store.openWeight();
        ui.reveal(tagged(main, "exercise:등 운동 9"));
        visible(label("기구 촬영"));
        visible(label("종목 추가"));
        ui.tap(tagged(main, "recent:" + LEG));
        ui.tap(label(main.getString(R.string.edit_weight, "10")));
        TextView weight = label(main.getString(R.string.weight));
        runOnMainSync(() -> ((EditText) main.findViewById(weight.getLabelFor())).setText("42.5"));
        ui.tap(label("운동 선택"));
        openForm();
        setName("취소할 종목");
        ui.tap(tagged(form, "catalog_cancel"));
        focus(main);
        check(!ExerciseCatalog.isVisible(store.catalog(), "취소할 종목"), "cancelled registration");
        ui.tap(tagged(main, "catalog_resume_set"));
        TextView restored = label(main.getString(R.string.weight));
        check(ui.ui(() -> "42.5".contentEquals(((EditText) main.findViewById(restored.getLabelFor())).getText())),
                "draft lost on cancel");
        check(count(LEG) == 2 && session == store.openWeight(), "changed sets on cancel");
        ui.tap(main.findViewById(R.id.tab_workout));
        openForm();
        setName(" 레그프레스 ");
        prompt(R.string.camera_confirm);
        dismiss();
        setName("숨긴로우");
        prompt(R.string.catalog_show);
        dismiss();
        check(!ExerciseCatalog.isVisible(store.catalog(), "숨긴 로우"), "restored without consent");
        prompt(R.string.catalog_show);
        String restore = main.getString(R.string.catalog_show);
        check(named(ui.window(nodes -> named(nodes, restore) != null, restore), restore)
                .performAction(AccessibilityNodeInfo.ACTION_CLICK), "restore");
        focus(main);
        tagged(main, 10);
        check(ExerciseCatalog.isVisible(store.catalog(), "숨긴 로우") && count("숨긴 로우") == 1, "restore history");
        ui.tap(main.findViewById(R.id.tab_workout));
        openForm();
        setName(NEW);
        Spinner part = (Spinner) tagged(form, "catalog_part");
        EditText kg = (EditText) tagged(form, "catalog_weight");
        runOnMainSync(() -> {
            part.setSelection(ExerciseBodyPart.BACK.ordinal() + 1);
            kg.setText("25");
        });
        capture("add");
        ui.tap(tagged(form, "catalog_save"));
        focus(main);
        tagged(main, 10);
        label(NEW);
        label(main.getString(R.string.edit_weight, "25"));
        check(ui.ui(() -> root(main).findViewWithTag("alias_remember") == null), "camera-only action");
        check(count(NEW) == 0 && count(LEG) == 2 && session == store.openWeight(), "registration changed history");
        check("25".equals(WorkoutTabStatus.read(main).draft().minutes()), "cardio draft changed");
        ui.tap(main.findViewById(R.id.tab_workout));
        ui.tap(tagged(main, "catalog_resume_set"));
        label("42.5");
    }

    private void openForm() throws Exception {
        ActivityMonitor monitor = addMonitor(ExerciseCatalogActivity.class.getName(), null, false);
        try {
            ui.tap(label("종목 추가"));
            form = waitForMonitorWithTimeout(monitor, 5000);
            check(form != null, "registration");
            focus(form);
            check(ui.ui(() -> root(form).findViewWithTag("camera_retake") == null), "camera retake");
        } finally {
            removeMonitor(monitor);
        }
    }

    private void prompt(int action) throws Exception {
        ui.tap(tagged(form, "catalog_save"));
        String text = form.getString(action);
        ui.window(nodes -> named(nodes, text) != null, text);
    }

    private void dismiss() throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        focus(form);
    }

    private void setName(String value) throws Exception {
        EditText name = (EditText) tagged(form, "catalog_name");
        runOnMainSync(() -> name.setText(value));
    }

    private void visible(View view) throws Exception {
        ui.ui(() -> {
            Rect rect = bounds(view);
            int touch = Foundation.size(main, R.dimen.touch);
            check(rect.width() == view.getWidth() && rect.height() == view.getHeight()
                    && rect.height() >= touch && rect.width() >= touch
                    && view.createAccessibilityNodeInfo().isClickable(), "clipped or small " + view + " " + rect);
            return null;
        });
    }

    private int count(String name) {
        try (Cursor rows = store.history(name)) { return rows.getCount(); }
    }

    private void capture(String name) throws Exception {
        waitForIdleSync();
        android.os.SystemClock.sleep(250);
        Bitmap image = getUiAutomation().takeScreenshot();
        try (FileOutputStream output = new FileOutputStream(
                new File(getTargetContext().getCacheDir(), "chooser-" + name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "screenshot " + name);
        } finally {
            image.recycle();
        }
    }

    private void focus(Activity page) throws Exception {
        ui.await(() -> ui.ui(() -> page.hasWindowFocus() ? true : null), page.getClass().getSimpleName());
        waitForIdleSync();
    }

    private View root(Activity page) { return page.getWindow().getDecorView(); }

    private View tagged(Activity page, Object tag) throws Exception {
        return ui.await(() -> ui.ui(() -> root(page).findViewWithTag(tag)), "tag " + tag);
    }

    private TextView label(String value) throws Exception {
        return ui.await(() -> ui.ui(() -> find(root(main), value)), value);
    }

    private TextView find(View view, String value) {
        if (!view.isShown()) return null;
        if (view instanceof TextView text && value.contentEquals(text.getText())) return text;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView child = find(group.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }
}
