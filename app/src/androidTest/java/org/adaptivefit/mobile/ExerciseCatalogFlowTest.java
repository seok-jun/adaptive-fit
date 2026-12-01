package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class ExerciseCatalogFlowTest extends Instrumentation {
    private static final String NAME = "Cable Row";
    private static final String EQUAL_NAME = " CABLE\u00a0row ";
    private Activity screen;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        Context context = getTargetContext();
        try (WorkoutStore store = new WorkoutStore(context)) {
            check(!ExerciseCatalog.hasDatabaseDirectory(context), "requires an empty synthetic installation");
            launch(ExerciseCatalogActivity.class, null);
            check(store.catalogForScreen().size() == 4 && !ExerciseCatalog.hasDatabaseDirectory(context),
                    "opening the catalog created storage");
            runOnMainSync(() -> {
                EditText name = field("catalog_name");
                check("10".contentEquals(field("catalog_goal").getText()), "initial repetition goal");
                ((Spinner) tagged("catalog_part")).setSelection(ExerciseBodyPart.SHOULDER.ordinal() + 1);
                field("catalog_weight").setText("40");
                name.setText(" 유 산 소 ");
                tagged("catalog_save").performClick();
                check(name.getError() != null, "reserved name allowed");
                AccessibilityNodeInfo invalid = name.createAccessibilityNodeInfo();
                check(invalid.isContentInvalid() && invalid.getError() != null
                        && "android.widget.EditText".contentEquals(invalid.getClassName()), "registration error accessibility");
                name.setText(NAME);
                field("catalog_goal").setText("101");
                tagged("catalog_save").performClick();
                check(field("catalog_goal").getError() != null, "invalid goal allowed");
                field("catalog_goal").setText("10");
                tagged("catalog_save").performClick();
            });
            check(store.catalog().size() == 5, "UI registration");
            check(store.registerExercise(EQUAL_NAME, ExerciseBodyPart.ARM, BigDecimal.ONE, 1).duplicate(),
                    "Unicode whitespace and case identity");
            store.record(NAME, BigDecimal.valueOf(45), 7, 2);
            long session = store.openWeight();
            store.setExerciseHidden(NAME, true);
            check(store.registerExercise(EQUAL_NAME, ExerciseBodyPart.CORE, BigDecimal.ZERO, 100)
                    .hiddenMatches().equals(List.of(NAME)), "hidden exact-name match");
            check(store.openWeight() == session, "hiding changed the open session");
            LocalDate today = LocalDate.now();
            ExerciseRecordsData report = new ExerciseRecordsRepository(context).read(today, ZoneId.systemDefault());
            check(report.bodyParts().contains(ExerciseBodyPart.SHOULDER), "hidden sets lost body part");
            launch(DailyCoachActivity.class, NAME);
            runOnMainSync(() -> {
                Spinner exercises = screen.getWindow().getDecorView().findViewWithTag("daily_exercise");
                check(NAME.equals(exercises.getSelectedItem()), "hidden exact selection on coach entry");
            });
            check(store.restoreRegisteredExercise(EQUAL_NAME, NAME) == ExerciseCatalog.Registration.SUCCESS,
                    "restore existing record");
            try (Cursor plan = store.plan(NAME)) {
                check(plan.moveToFirst() && "45".equals(plan.getString(0)) && plan.getInt(1) == 10,
                        "restore changed values");
            }
            check(store.openWeight() == session, "restore changed session");
            checkConcurrentRegistration(store);
            String hideDialog = checkDraft(store, session);
            result.putString("stream", "PASS catalog entry, validation, concurrent registration, hidden draft and coach selection"
                    + "\nHide dialog: " + hideDialog);
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        } finally {
            closeScreen();
        }
        finish(code, result);
    }

    private void checkConcurrentRegistration(WorkoutStore store) throws Exception {
        ExecutorService writers = Executors.newFixedThreadPool(2);
        try {
            Future<ExerciseCatalog.Registration> first = writers.submit(() ->
                    store.registerExercise("Synthetic Arm", ExerciseBodyPart.ARM, BigDecimal.ZERO, 1));
            Future<ExerciseCatalog.Registration> second = writers.submit(() ->
                    store.registerExercise(" SYNTHETIC ARM ", ExerciseBodyPart.CORE, BigDecimal.TEN, 100));
            ExerciseCatalog.Registration a = first.get(5, TimeUnit.SECONDS);
            ExerciseCatalog.Registration b = second.get(5, TimeUnit.SECONDS);
            check((a == ExerciseCatalog.Registration.SUCCESS && b.duplicate())
                    || (b == ExerciseCatalog.Registration.SUCCESS && a.duplicate()), "concurrent duplicate");
        } finally {
            writers.shutdownNow();
        }
    }

    private String checkDraft(WorkoutStore store, long session) {
        closeScreen();
        Activity workout = startActivitySync(MainActivity.forRecording(getTargetContext()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Activity my = null;
        Activity manager = null;
        try {
            waitForIdleSync();
            runOnMainSync(() -> {
                View root = workout.getWindow().getDecorView();
                check(clickNamed(root, NAME), "additional name opens set input");
                check(clickNamed(root, getTargetContext().getString(R.string.edit_weight, "45")), "edit planned weight");
                EditText weight = findInput(root);
                check(weight != null, "editable set weight");
                weight.setText("42.25");
            });
            my = openVia(MyPageActivity.class,
                    () -> workout.findViewById(R.id.tab_my).performClick());
            Activity myPage = my;
            manager = openVia(ExerciseCatalogActivity.class,
                    () -> myPage.findViewById(R.id.my_exercises).performClick());
            Activity catalog = manager;
            UiAutomation automation = getUiAutomation();
            runOnMainSync(() -> check(catalog.getWindow().getDecorView().findViewWithTag("catalog_item:" + NAME)
                    .performClick(), "hide confirmation entry"));
            String hideDialog = confirmHide(automation, catalog);
            waitForIdleSync();
            runOnMainSync(catalog::finish);
            manager = null;
            waitForIdleSync();
            runOnMainSync(() -> myPage.findViewById(R.id.tab_workout).performClick());
            waitForIdleSync();
            runOnMainSync(() -> {
                View root = workout.getWindow().getDecorView();
                check(named(root, NAME) == null, "hidden exercise remains in the list");
                Button resume = root.findViewWithTag("catalog_resume_set");
                check(resume != null && resume.performClick(), "hidden draft action");
                EditText weight = findInput(root);
                check(weight != null && "42.25".contentEquals(weight.getText()), "restored edited weight");
                View reps = root.findViewWithTag(10);
                check(reps != null && reps.performClick(), "save restored set");
            });
            waitForIdleSync();
            check(store.openWeight() == session, "restored edit changed the weight session");
            try (Cursor history = store.history(NAME)) {
                check(history.getCount() == 2 && history.moveToFirst() && "42.25".equals(history.getString(0)),
                        "restored edit saved exactly once with its weight");
            }
            return hideDialog;
        } finally {
            if (manager != null) runOnMainSync(manager::finish);
            if (my != null) runOnMainSync(my::finish);
            runOnMainSync(workout::finish);
            waitForIdleSync();
        }
    }

    private static String confirmHide(UiAutomation automation, Context context) {
        String title = context.getString(R.string.catalog_hide_prompt);
        String action = context.getString(R.string.catalog_hide);
        long deadline = SystemClock.uptimeMillis() + 5000;
        CharSequence activePackage;
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        do {
            AccessibilityNodeInfo window = automation.getRootInActiveWindow();
            activePackage = window == null ? null : window.getPackageName();
            if (activePackage != null && context.getPackageName().contentEquals(activePackage)) {
                nodes.clear();
                collectVisibleText(window, nodes);
                AccessibilityNodeInfo heading = exactText(nodes, title);
                AccessibilityNodeInfo target = exactText(nodes, NAME);
                AccessibilityNodeInfo hide = exactText(nodes, action);
                if (heading != null && target != null && hide != null && hide.isEnabled()
                        && "android.widget.Button".contentEquals(hide.getClassName())) {
                    check(hide.performAction(AccessibilityNodeInfo.ACTION_CLICK), "hide confirmation action");
                    return heading.getText() + " / " + target.getText() + " / " + hide.getText();
                }
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("hide confirmation did not expose exact title, exercise and enabled button"
                + "; active package=" + activePackage + "; visible app text="
                + nodes.stream().map(AccessibilityNodeInfo::getText).collect(java.util.stream.Collectors.toList()));
    }

    private static void collectVisibleText(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> nodes) {
        if (node == null) return;
        if (node.isVisibleToUser() && node.getText() != null) nodes.add(node);
        for (int child = 0; child < node.getChildCount(); child++) {
            collectVisibleText(node.getChild(child), nodes);
        }
    }

    private static AccessibilityNodeInfo exactText(List<AccessibilityNodeInfo> nodes, String expected) {
        for (AccessibilityNodeInfo node : nodes) {
            if (expected.contentEquals(node.getText())) return node;
        }
        return null;
    }

    private Activity openVia(Class<? extends Activity> type, Runnable action) {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            runOnMainSync(action);
            Activity next = waitForMonitorWithTimeout(monitor, 5000);
            check(next != null, "via " + type.getSimpleName());
            waitForIdleSync();
            return next;
        } finally {
            removeMonitor(monitor);
        }
    }

    private static boolean clickNamed(View root, String name) {
        Button button = named(root, name);
        return button != null && button.performClick();
    }

    private static Button named(View root, String name) {
        if (root instanceof Button button && name.contentEquals(button.getText())) return button;
        if (root instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                Button button = named(group.getChildAt(index), name);
                if (button != null) return button;
            }
        }
        return null;
    }

    private static EditText findInput(View root) {
        if (root instanceof EditText field && field.isShown()) return field;
        if (root instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                EditText input = findInput(group.getChildAt(index));
                if (input != null) return input;
            }
        }
        return null;
    }

    private void launch(Class<? extends Activity> type, String name) {
        closeScreen();
        Intent intent = new Intent(getTargetContext(), type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (name != null) intent.putExtra("exercise", name);
        screen = startActivitySync(intent);
        waitForIdleSync();
    }

    private void closeScreen() {
        if (screen == null) return;
        runOnMainSync(screen::finish);
        waitForIdleSync();
        screen = null;
    }

    private View tagged(String tag) {
        View view = screen.getWindow().getDecorView().findViewWithTag(tag);
        check(view != null, tag);
        return view;
    }

    private EditText field(String tag) { return (EditText) tagged(tag); }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
