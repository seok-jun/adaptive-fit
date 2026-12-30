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
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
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
    private String phase;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        ui = new CatalogScreenEvidence(this, args);
        phase = args == null ? null : args.getString("phase");
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try (WorkoutStore db = new WorkoutStore(getTargetContext())) {
            store = db;
            report.putString("stream", "PASS chooser " + exerciseChooser() + ui.report());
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

    private String exerciseChooser() throws Exception {
        if ("afterRestart".equals(phase)) {
            main = DashboardHomeFlowTest.launchRecording(this);
            focus(main);
            ui.tap(main.findViewById(R.id.tab_workout));
            check(items("exercise:").size() == 30, "filter persisted");
            filter("전체", 30, true);
            return "afterRestart";
        }
        check(!getTargetContext().getDatabasePath("workouts.db").exists(), "fresh install");
        main = DashboardHomeFlowTest.launchRecording(this);
        focus(main);
        check(items("exercise:").size() == 4 && items("filter:").isEmpty(), "four defaults");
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
        if ("boundaries".equals(phase)) {
            boundaries();
            return "boundaries";
        }
        fixture();
        ui.tap(main.findViewById(R.id.tab_workout));
        visible(label("기구 촬영"));
        visible(label("종목 추가"));
        visible(label("러닝 25분 이어서"));
        visible(label("레그 프레스 이어서"));
        check(ui.ui(() -> root(main).findViewWithTag("exercise:숨긴 로우") == null
                && root(main).findViewWithTag("recent:숨긴 로우") == null), "hidden in chooser");
        capture("thirty");
        TextView recent = (TextView) tagged(main, "recent:" + LEG);
        TextView regular = (TextView) tagged(main, "exercise:" + LEG);
        check(ui.ui(() -> recent.getCompoundDrawablesRelative()[0] != null
                && regular.getCompoundDrawablesRelative()[0] == null && recent.getText().equals(regular.getText())),
                "recent marker distinguishes two targets for the same exercise");
        filters();
        if ("beforeRestart".equals(phase)) ui.tap(tagged(main, "filter:등"));
        else if (!"display".equals(phase)) flow();
        return phase == null ? "flow" : phase;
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

    private List<String> items(String prefix) throws Exception {
        return ui.ui(() -> {
            List<String> names = new ArrayList<>();
            collect(root(main), prefix, names);
            return names;
        });
    }

    private void collect(View view, String prefix, List<String> names) {
        if (!view.isShown()) return;
        if (view.getTag() instanceof String tag && tag.startsWith(prefix)) names.add(tag.substring(prefix.length()));
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), prefix, names);
        }
    }

    private View filter(String name, int count, boolean selected) throws Exception {
        View view = tagged(main, "filter:" + name);
        ui.reveal(view);
        visible(view);
        ui.ui(() -> {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            check(node.isSelected() == selected && (name + " " + count + "개").contentEquals(node.getContentDescription()),
                    "filter semantics " + name);
            TextView text = (TextView) view;
            check(text.getText().toString().startsWith("✓") == selected, "selection mark");
            int last = text.length() - 1;
            check(text.getLayout().getLineForOffset(last) == text.getLayout().getLineForOffset(last - 2),
                    "split count " + name);
            return null;
        });
        return view;
    }

    private void boundaries() throws Exception {
        String unknown = "이전 종목";
        store.configure(unknown, BigDecimal.TEN, 10);
        ui.tap(main.findViewById(R.id.tab_workout));
        check(items("filter:").equals(List.of("전체", "하체", "가슴", "등", "미분류")), "five groups");
        check(items("exercise:").equals(List.of(LEG, "스쿼트", "벤치 프레스", "랫 풀다운", unknown)),
                "group order " + items("exercise:"));
        ui.tap(filter("미분류", 1, false));
        ui.tap(tagged(main, "exercise:" + unknown));
        label(unknown);
        store.setExerciseHidden(unknown, true);
        store.registerExercise("등 운동 1", ExerciseBodyPart.BACK, BigDecimal.TEN, 10);
        ui.tap(main.findViewById(R.id.tab_workout));
        filter("전체", 5, true);
        check(items("exercise:").size() == 5, "missing group fallback");
        for (ExerciseCatalog.Entry entry : store.catalog()) store.setExerciseHidden(entry.name(), true);
        ui.tap(main.findViewById(R.id.tab_workout));
        label(main.getString(R.string.chooser_empty));
        check(items("exercise:").isEmpty() && items("filter:").isEmpty(), "zero");
        for (int i : new int[]{10, 3, 2, 4, 5}) {
            store.registerExercise("등 운동 " + i, ExerciseBodyPart.BACK, BigDecimal.TEN, 10);
        }
        ui.tap(main.findViewById(R.id.tab_workout));
        check(items("filter:").isEmpty() && items("exercise:").equals(
                List.of("등 운동 2", "등 운동 3", "등 운동 4", "등 운동 5", "등 운동 10")), "single group");
        String longName = "케이블 시티드 로우 뉴트럴 그립";
        store.registerExercise(longName, ExerciseBodyPart.BACK, BigDecimal.TEN, 10);
        ui.tap(main.findViewById(R.id.tab_workout));
        TextView longButton = (TextView) tagged(main, "exercise:" + longName);
        ui.reveal(longButton);
        visible(longButton);
        check(ui.ui(() -> {
            var layout = longButton.getLayout();
            int last = layout.getLineCount() - 1;
            return layout.getLineEnd(last) == longName.length() && layout.getEllipsisCount(last) == 0
                    && layout.getHeight() <= longButton.getHeight() - longButton.getCompoundPaddingTop()
                    - longButton.getCompoundPaddingBottom();
        }), "long exercise name fits");
    }

    private void filters() throws Exception {
        List<String> recent = List.of(LEG, "등 운동 3", "등 운동 2");
        check(items("recent:").equals(recent), "recent shortcuts");
        filter("전체", 30, true);
        filter("하체", 2, false);
        filter("가슴", 1, false);
        ui.tap(filter("등", 27, false));
        filter("등", 27, true);
        capture("back");
        List<String> back = items("exercise:");
        List<String> expected = store.catalog().stream().filter(e -> !e.hidden() && e.part() == ExerciseBodyPart.BACK)
                .map(ExerciseCatalog.Entry::name).collect(java.util.stream.Collectors.toList());
        check(back.size() == 27 && back.containsAll(expected) && back.indexOf("등 운동 2") < back.indexOf("등 운동 10"),
                "back exercises " + back);
        check(items("recent:").equals(recent), "recent filtered");
        check(count(LEG) == 2 && count("등 운동 2") == 1 && count("등 운동 3") == 1, "filter saved a set");
        ui.tap(filter("전체", 30, false));
        List<String> all = items("exercise:");
        check(all.size() == 30 && new HashSet<>(all).size() == 30
                && all.containsAll(List.of(ExerciseCatalog.visibleNames(store.catalog()))), "all exercises");
    }

    private void awaitKeyboard(boolean open) throws Exception {
        ui.await(() -> ui.ui(() -> {
            var insets = root(main).getRootWindowInsets();
            return insets != null && insets.isVisible(WindowInsets.Type.ime()) == open ? true : null;
        }), open ? "weight keyboard opens" : "keyboard closes before filters");
        getUiAutomation().waitForIdle(200, 5000);
    }

    private void flow() throws Exception {
        long session = store.openWeight();
        ui.reveal(tagged(main, "exercise:등 운동 9"));
        visible(label("기구 촬영"));
        visible(label("종목 추가"));
        ui.tap(filter("등", 27, false));
        ui.tap(tagged(main, "recent:" + LEG));
        label(LEG);
        ui.tap(label(main.getString(R.string.edit_weight, "10")));
        TextView weight = label(main.getString(R.string.weight));
        runOnMainSync(() -> ((EditText) main.findViewById(weight.getLabelFor())).setText("42.5"));
        // Let the viewport settle on both sides of the keyboard transition before real taps.
        awaitKeyboard(true);
        ui.tap(label("운동 선택"));
        awaitKeyboard(false);
        filter("등", 27, true);
        ui.tap(filter("하체", 2, false));
        ui.tap(filter("전체", 30, false));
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
        android.os.SystemClock.sleep(500);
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
