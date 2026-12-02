package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
    private CatalogScreenEvidence visual;
    private String phase;
    private String cameraCandidate;
    private volatile ReflectiveOperationException cameraInjectionFailure;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        visual = new CatalogScreenEvidence(this, args);
        phase = args == null ? "" : args.getString("phase", "");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        Context context = getTargetContext();
        try (WorkoutStore store = new WorkoutStore(context)) {
            check(!ExerciseCatalog.hasDatabaseDirectory(context), "requires an empty synthetic installation");
            if ("coachSelection".equals(phase)) {
                checkCoachSelection(context, store);
                result.putString("stream", "PASS coach catalog read failure, retry, question and original scope, "
                        + "unique picker labels and three distinct first previews" + visual.report());
                finish(Activity.RESULT_OK, result);
                return;
            }
            launch(ExerciseCatalogActivity.class, null);
            check(store.catalogForScreen().size() == 4 && !ExerciseCatalog.hasDatabaseDirectory(context),
                    "opening the catalog created storage");
            check("10".equals(visual.ui(() -> field("catalog_goal").getText().toString())),
                    "initial repetition goal");
            visual.ui(() -> {
                ((Spinner) tagged("catalog_part")).setSelection(ExerciseBodyPart.SHOULDER.ordinal() + 1);
                field("catalog_weight").setText("40");
                return null;
            });
            checkRegistrationError(store, "유산소", "reserved-name");
            checkRegistrationError(store, " 유 산 소 ", "reserved-name-spaced");
            CharSequence invalidGoal = visual.ui(() -> {
                EditText name = field("catalog_name");
                name.setText(NAME);
                field("catalog_goal").setText("101");
                tagged("catalog_save").performClick();
                return field("catalog_goal").createAccessibilityNodeInfo().getError();
            });
            check(invalidGoal != null, "invalid goal allowed");
            visual.ui(() -> {
                field("catalog_goal").setText("10");
                return tagged("catalog_save").performClick();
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
            check(visual.ui(() -> {
                Spinner exercises = screen.getWindow().getDecorView().findViewWithTag("daily_exercise");
                return NAME.equals(exercises.getSelectedItem());
            }), "hidden exact selection on coach entry");
            check(store.restoreRegisteredExercise(EQUAL_NAME, NAME) == ExerciseCatalog.Registration.SUCCESS,
                    "restore existing record");
            try (Cursor plan = store.plan(NAME)) {
                check(plan.moveToFirst() && "45".equals(plan.getString(0)) && plan.getInt(1) == 10,
                        "restore changed values");
            }
            check(store.openWeight() == session, "restore changed session");
            if (visual.enabled()) checkHomePart();
            checkConcurrentRegistration(store);
            String hideDialog = checkDraft(store, session);
            if (visual.enabled()) checkHiddenCamera(store);
            result.putString("stream", "PASS catalog entry, validation, concurrent registration, hidden draft and coach selection"
                    + "\nHide dialog: " + hideDialog + visual.report());
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            visual.captureFailure("exercise-catalog-flow-failure", failure);
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        } finally {
            closeScreen();
        }
        finish(code, result);
    }

    private void checkCoachSelection(Context context, WorkoutStore store) throws Exception {
        String migrated = context.getString(R.string.daily_coach_cardio);
        String registered = context.getString(R.string.catalog_coach_weight_name, migrated);
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("workouts.db"), null)) {
            LegacyWorkoutFixture.create(db, 5);
            db.execSQL("INSERT INTO exercise(name,weight,goal) VALUES(?, '31', 10)", new Object[]{migrated});
        }
        check(store.getWritableDatabase().getVersion() == 6, "migrated collision fixture");
        check(store.registerExercise(registered, ExerciseBodyPart.ARM, BigDecimal.TEN, 8)
                == ExerciseCatalog.Registration.SUCCESS, "register colliding display name as a different exercise");
        LocalDate today = LocalDate.now();
        DailyGoals goals = new DailyGoals(store);
        goals.save(migrated, today, new DailyCoach.Target(BigDecimal.valueOf(31), 7, 2, 0));
        goals.save(registered, today, new DailyCoach.Target(BigDecimal.valueOf(46), 8, 3, 0));
        goals.save(null, today, new DailyCoach.Target(null, 0, 0, 19));
        store.record(migrated, BigDecimal.valueOf(31), 7, 0);
        store.record(registered, BigDecimal.valueOf(46), 8, 0);
        String cardio = store.newCardio();
        store.selectCardioType(cardio, 1);
        store.finishCardio(cardio, "17", 1L);

        SQLiteDatabase writer = store.getWritableDatabase();
        writer.execSQL("ALTER TABLE exercise_catalog RENAME TO temporarily_unavailable_catalog");
        String question = "오늘은 이 종목으로 계속할까요?";
        try {
            launch(DailyCoachActivity.class, registered);
            check(visual.ui(() -> !tagged("daily_exercise").isEnabled() && tagged("daily_selection_retry").isShown()),
                    "failed initial read offers retry");
            check(visual.ui(() -> context.getString(R.string.coaching_read_failed)
                    .contentEquals(((TextView) tagged("daily_status")).getText())), "catalog read error message");
            check(visual.ui(() -> ((ViewGroup) tagged("daily_details")).getChildCount()) == 0,
                    "failed read exposed a preview");
            visual.ui(() -> {
                field("daily_question").setText(question);
                return null;
            });
        } finally {
            writer.execSQL("ALTER TABLE temporarily_unavailable_catalog RENAME TO exercise_catalog");
        }
        visual.tap(tagged("daily_selection_retry"));
        check(visual.ui(() -> tagged("daily_exercise").isEnabled() && !tagged("daily_selection_retry").isShown()),
                "recovered selector");
        check(visual.ui(() -> question.contentEquals(field("daily_question").getText())), "retry preserved question");
        checkCoachPreview(registered, "46", 8, 3, 0);
        String distinct = context.getString(R.string.catalog_coach_distinct_name, registered, 2);
        List<String> options = visual.ui(() -> {
            Spinner picker = (Spinner) tagged("daily_exercise");
            List<String> labels = new ArrayList<>();
            for (int index = 0; index < picker.getCount(); index++) {
                labels.add(picker.getItemAtPosition(index).toString());
            }
            return labels;
        });
        check(new java.util.HashSet<>(options).size() == options.size(), "duplicate selector label");
        check(options.containsAll(java.util.Arrays.asList(migrated, registered, distinct)), "all collision labels");
        launch(DailyCoachActivity.class, migrated);
        checkCoachPreview(distinct, "31", 7, 2, 0);
        launch(new Intent(context, DailyCoachActivity.class).putExtra("cardio", true));
        checkCoachPreview(migrated, null, 0, 0, 19);
        visual.record("Coach first previews: " + distinct + " / 31 kg, " + registered
                + " / 46 kg, " + migrated + " / 19 min. Retry kept the typed question.");
        closeScreen();
    }

    private void checkCoachPreview(String label, String kg, int reps, int sets, int minutes) throws Exception {
        Context context = getTargetContext();
        String target = context.getString(kg == null ? R.string.daily_coach_minutes_target
                : R.string.daily_coach_weight_target, kg == null ? new Object[]{minutes} : new Object[]{kg, reps, sets});
        String expected = context.getString(R.string.daily_coach_today, target);
        check(visual.ui(() -> exactView(tagged("daily_details"), expected) != null), "first preview goal " + expected);
        Spinner picker = (Spinner) tagged("daily_exercise");
        verifyCoachOption(picker, label);
    }

    private void verifyCoachOption(Spinner picker, String label) throws Exception {
        check(visual.ui(() -> label.equals(picker.getSelectedItem())), "selected label " + label);
        visual.reveal(picker);
        Context context = getTargetContext();
        String name = context.getString(R.string.catalog_coach_selection, context.getString(R.string.choose_exercise), label);
        visual.window(nodes -> {
            AccessibilityNodeInfo node = CatalogScreenEvidence.named(nodes, name);
            return node != null && node.isVisibleToUser() && Spinner.class.getName().contentEquals(node.getClassName());
        }, "selected exercise label in accessibility window " + label);
    }

    private void checkRegistrationError(WorkoutStore store, String input, String capture) throws Exception {
        Context context = getTargetContext();
        String message = context.getString(R.string.catalog_reserved_exercise);
        EditText field = field("catalog_name");
        CharSequence error = visual.ui(() -> {
            field.setText(input);
            tagged("catalog_save").performClick();
            return field.createAccessibilityNodeInfo().getError();
        });
        check(error != null && message.contentEquals(error), "reserved name error " + input);
        check(store.catalogForScreen().size() == 4 && !ExerciseCatalog.hasDatabaseDirectory(context),
                "reserved name changed configured exercises or created storage");
        if (!visual.enabled()) return;
        visual.reveal(field);
        String label = context.getString(R.string.catalog_name);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> CatalogScreenEvidence.find(list,
                node -> node.isVisibleToUser() && node.isContentInvalid() && node.getError() != null
                        && message.contentEquals(node.getError()) && CatalogScreenEvidence.labelled(node, label)) != null,
                "registration error with its name label in the active window");
        AccessibilityNodeInfo invalid = CatalogScreenEvidence.find(nodes, node -> node.getError() != null
                && message.contentEquals(node.getError()) && CatalogScreenEvidence.labelled(node, label));
        AccessibilityNodeInfo part = CatalogScreenEvidence.find(nodes, node -> Spinner.class.getName()
                .contentEquals(node.getClassName()) && context.getString(R.string.catalog_body_part)
                .contentEquals(CatalogScreenEvidence.nodeName(node)));
        AccessibilityNodeInfo weight = inputNode(nodes, context.getString(R.string.initial_weight));
        AccessibilityNodeInfo goal = inputNode(nodes, context.getString(R.string.goal));
        AccessibilityNodeInfo save = CatalogScreenEvidence.named(nodes, context.getString(R.string.catalog_save_exercise));
        check(EditText.class.getName().contentEquals(invalid.getClassName()) && invalid.isFocused()
                && part != null && Spinner.class.getName().contentEquals(part.getClassName())
                && weight != null && goal != null && buttonNode(save), "registration roles, error, focus and save state");
        visual.order(capture, nodes, invalid, part, weight, goal, save);
        visual.capture(screen, capture, field);
        TextView errorText = (TextView) tagged("catalog_name:error");
        visual.reveal(errorText);
        check(visual.ui(() -> message.contentEquals(errorText.getText()) && errorText.isShown()), "inline error is visible");
        visual.capture(screen, capture + "-message", errorText);
        if ("reserved-name".equals(capture)) {
            Button saveButton = (Button) tagged("catalog_save");
            visual.reveal(saveButton);
            visual.capture(screen, "registration-save", saveButton);
        }
    }

    private static AccessibilityNodeInfo inputNode(List<AccessibilityNodeInfo> nodes, String label) {
        return CatalogScreenEvidence.find(nodes, node -> EditText.class.getName().contentEquals(node.getClassName())
                && CatalogScreenEvidence.labelled(node, label));
    }

    private static boolean buttonNode(AccessibilityNodeInfo node) {
        return node != null && Button.class.getName().contentEquals(node.getClassName())
                && node.isEnabled() && node.isClickable();
    }

    private void checkHomePart() throws Exception {
        launch(DashboardActivity.class, null);
        Context context = getTargetContext();
        ExerciseBodyPart part = ExerciseBodyPart.SHOULDER;
        String label = context.getString(part.labelResource);
        String percent = java.text.NumberFormat.getPercentInstance(context.getResources().getConfiguration()
                .getLocales().get(0)).format(1);
        String share = context.getString(R.string.home_share, label, percent);
        View segment = visual.await(() -> visual.ui(() -> described(screen.findViewById(R.id.home_balance), share)),
                "added exercise appears in this week's shoulder balance");
        visual.reveal(segment);
        visual.graphic(screen, "home shoulder segment", segment, context.getColor(part.colorResource),
                context.getColor(R.color.surface));
        visual.capture(screen, "home-new-exercise-part");
        Activity records = tapToOpen(ExerciseRecordsActivity.class, segment);
        closeScreen();
        screen = records;
        View chip = visual.await(() -> visual.ui(() -> screen.getWindow().getDecorView()
                .findViewWithTag("records_part_" + part.name())), "records body-part chip");
        visual.reveal(chip);
        check(visual.ui(() -> {
            AccessibilityNodeInfo node = chip.createAccessibilityNodeInfo();
            TextView row = (TextView) tagged("records_exercise");
            return node.isSelected() && label.contentEquals(node.getText()) && row.getText().toString().startsWith(NAME);
        }), "home segment opens the selected shoulder chip and corresponding exercise");
        visual.capture(screen, "records-from-home-part", (TextView) chip);
        visual.record("Home balance " + share + " → selected " + label + " chip → " + NAME);
    }

    private void checkHiddenCamera(WorkoutStore store) throws Exception {
        closeScreen();
        Context context = getTargetContext();
        check(context.checkSelfPermission(android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED, "grant CAMERA on the synthetic test install");
        String builtIn = context.getResources().getStringArray(R.array.exercises)[0];
        store.configure(builtIn, BigDecimal.valueOf(28), 10);
        store.setExerciseHidden(builtIn, true);
        int historySize;
        try (Cursor history = store.history(builtIn)) { historySize = history.getCount(); }
        launch(MainActivity.forRecording(context));
        View root = screen.getWindow().getDecorView();
        check(visual.ui(() -> named(root, builtIn) == null), "hidden built-in is absent from manual choices");
        for (boolean confirm : new boolean[]{false, true}) {
            cameraCandidate = builtIn;
            Button entry = visual.ui(() -> named(screen.getWindow().getDecorView(), context.getString(R.string.camera_entry)));
            Activity camera = tapToOpen(CameraSelectionActivity.class, entry);
            if (cameraInjectionFailure != null) throw new AssertionError("inject synthetic camera recognition",
                    cameraInjectionFailure);
            check(cameraCandidate == null, "synthetic recognition delivered to camera result screen");
            View cameraRoot = camera.getWindow().getDecorView();
            check(visual.ui(() -> exactView(cameraRoot, builtIn) != null), "camera result shows exact hidden built-in name");
            String action = context.getString(confirm ? R.string.camera_confirm : R.string.camera_select_manually);
            visual.tap(visual.ui(() -> named(cameraRoot, action)));
            Activity workout = screen;
            visual.await(() -> visual.ui(() -> workout.hasWindowFocus() && camera.isFinishing() ? workout : null),
                    "camera result returns to workout");
            View workoutRoot = screen.getWindow().getDecorView();
            String expected = context.getString(confirm ? R.string.edit_weight : R.string.camera_entry,
                    confirm ? new Object[]{"28"} : new Object[0]);
            TextView outcome = visual.ui(() -> exactView(workoutRoot, expected));
            check(outcome != null && visual.ui(() -> named(workoutRoot, builtIn) == null),
                    confirm ? "confirmed camera result opens the saved set inputs" : "canceled result keeps the selection screen");
            visual.reveal(outcome);
            visual.capture(screen, confirm ? "hidden-basic-camera-confirm" : "hidden-basic-camera-cancel", outcome);
            try (Cursor history = store.history(builtIn)) {
                check(history.getCount() == historySize && store.catalog().stream()
                        .anyMatch(entryRow -> builtIn.equals(entryRow.name()) && entryRow.hidden()),
                        "camera return changed history or visibility");
            }
        }
        visual.record("Camera: cancel stayed on the chooser; confirm of " + builtIn
                + " opened its 28 kg input. Visibility and actuals preserved.");
    }

    @Override public void callActivityOnResume(Activity activity) {
        if (activity instanceof CameraSelectionActivity && cameraCandidate != null) {
            String candidate = cameraCandidate;
            cameraCandidate = null;
            // Feed the real confirmation screen a synthetic recognizer result before it can open hardware.
            try {
                Class<CameraSelectionActivity> type = CameraSelectionActivity.class;
                Field attempt = type.getDeclaredField("attempt");
                attempt.setAccessible(true);
                Constructor<?> create = attempt.getType().getDeclaredConstructor();
                create.setAccessible(true);
                attempt.set(activity, create.newInstance());
                Method showCandidate = type.getDeclaredMethod("showCandidate", String.class);
                showCandidate.setAccessible(true);
                showCandidate.invoke(activity, candidate);
            } catch (ReflectiveOperationException failure) {
                cameraInjectionFailure = failure;
            }
        }
        super.callActivityOnResume(activity);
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

    private String checkDraft(WorkoutStore store, long session) throws Exception {
        closeScreen();
        Activity workout = startActivitySync(MainActivity.forRecording(getTargetContext()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Activity my = null;
        Activity manager = null;
        try {
            waitForIdleSync();
            View root = workout.getWindow().getDecorView();
            check(visual.ui(() -> clickNamed(root, NAME)), "additional name opens set input");
            String editWeight = getTargetContext().getString(R.string.edit_weight, "45");
            check(visual.ui(() -> clickNamed(root, editWeight)), "edit planned weight");
            String edited = visual.ui(() -> {
                EditText weight = findInput(root);
                if (weight == null) return null;
                weight.setText("42.25");
                return weight.getText().toString();
            });
            check("42.25".equals(edited), "edited weight before leaving workout");
            my = tapToOpen(MyPageActivity.class, visual.ui(() -> workout.findViewById(R.id.tab_my)));
            Activity myPage = my;
            manager = tapToOpen(ExerciseCatalogActivity.class, visual.ui(() -> myPage.findViewById(R.id.my_exercises)));
            Activity catalog = manager;
            String hideDialog;
            if (visual.enabled()) {
                hideDialog = verifyHideDialog(catalog, store);
            } else {
                UiAutomation automation = getUiAutomation();
                check(visual.ui(() -> catalog.getWindow().getDecorView().findViewWithTag("catalog_item:" + NAME)
                        .performClick()), "hide confirmation entry");
                hideDialog = confirmHide(automation, catalog);
            }
            visual.await(() -> visual.ui(() -> catalog.hasWindowFocus() ? catalog : null),
                    "catalog window after hide confirmation");
            check(store.catalog().stream().anyMatch(entry -> NAME.equals(entry.name()) && entry.hidden()),
                    "hide committed before leaving the catalog");
            runOnMainSync(catalog::finish);
            manager = null;
            visual.await(() -> visual.ui(() -> myPage.hasWindowFocus() ? myPage : null), "return to My page");
            visual.tap(visual.ui(() -> myPage.findViewById(R.id.tab_workout)));
            String camera = getTargetContext().getString(R.string.camera_entry);
            visual.await(() -> visual.ui(() -> workout.hasWindowFocus() && named(root, camera) != null
                    ? workout : null), "original Workout Activity reopened its chooser");
            check(visual.ui(() -> named(root, NAME) == null), "hidden exercise remains in the list");
            Button resume = visual.ui(() -> root.findViewWithTag("catalog_resume_set"));
            check(resume != null, "hidden draft action after the workout chooser rendered");
            String resumeLabel = getTargetContext().getString(R.string.catalog_resume_set, NAME);
            check(visual.ui(() -> resume.isShown() && resume.isEnabled() && resumeLabel.contentEquals(resume.getText())),
                    "hidden draft action names the original exercise");
            visual.record("Workout chooser returned with " + resumeLabel);
            if (visual.enabled()) {
                visual.reveal(resume);
                visual.capture(workout, "hidden-draft-action");
            }
            visual.tap(resume);
            String restored = visual.ui(() -> {
                EditText weight = findInput(root);
                return weight == null ? null : weight.getText().toString();
            });
            check("42.25".equals(restored), "restored edited weight");
            check(visual.ui(() -> {
                View reps = root.findViewWithTag(10);
                return reps != null && reps.performClick();
            }), "save restored set");
            waitForIdleSync();
            check(store.openWeight() == session, "restored edit changed the weight session");
            try (Cursor history = store.history(NAME)) {
                check(history.getCount() == 2 && history.moveToFirst() && "42.25".equals(history.getString(0)),
                        "restored edit saved exactly once with its weight");
            }
            return hideDialog;
        } catch (Exception | AssertionError failure) {
            visual.captureFailure("exercise-catalog-flow-failure", failure);
            throw failure;
        } finally {
            if (manager != null) runOnMainSync(manager::finish);
            if (my != null) runOnMainSync(my::finish);
            runOnMainSync(workout::finish);
            waitForIdleSync();
        }
    }

    private String verifyHideDialog(Activity catalog, WorkoutStore store) throws Exception {
        Button invoker = catalog.getWindow().getDecorView().findViewWithTag("catalog_item:" + NAME);
        visual.reveal(invoker);
        sendKeyDownUpSync(KeyEvent.KEYCODE_TAB);
        String title = catalog.getString(R.string.catalog_hide_prompt);
        String cancelName = catalog.getString(android.R.string.cancel);
        String hideName = catalog.getString(R.string.catalog_hide);
        for (boolean confirm : new boolean[]{false, true}) {
            String original = visual.ui(() -> invoker.getText().toString());
            check(visual.ui(() -> invoker.requestFocus() && invoker.performClick()), "focused hide entry");
            List<AccessibilityNodeInfo> nodes = visual.window(list -> CatalogScreenEvidence.named(list, title) != null
                    && CatalogScreenEvidence.named(list, hideName) != null, "active hide dialog");
            AccessibilityNodeInfo heading = CatalogScreenEvidence.named(nodes, title);
            AccessibilityNodeInfo target = CatalogScreenEvidence.named(nodes, NAME);
            AccessibilityNodeInfo cancel = CatalogScreenEvidence.find(nodes, node -> buttonNode(node)
                    && cancelName.equalsIgnoreCase(CatalogScreenEvidence.nodeName(node).toString()));
            AccessibilityNodeInfo hide = CatalogScreenEvidence.named(nodes, hideName);
            check(TextView.class.getName().contentEquals(heading.getClassName()) && heading.isVisibleToUser()
                    && target != null && target.isVisibleToUser() && buttonNode(hide) && buttonNode(cancel)
                    && CatalogScreenEvidence.named(nodes, original) == null, "modal title, target, actions and isolation");
            visual.order("hide dialog", nodes, heading, target, cancel, hide);
            if (!confirm) visual.captureDialog(catalog, "hide-dialog", java.util.Arrays.asList(heading, target, cancel, hide));
            check((confirm ? hide : cancel).performAction(AccessibilityNodeInfo.ACTION_CLICK), "dismiss hide dialog");
            String current = confirm ? catalog.getString(R.string.catalog_entry_action, NAME,
                    catalog.getString(ExerciseBodyPart.SHOULDER.labelResource), catalog.getString(R.string.catalog_show)) : original;
            List<AccessibilityNodeInfo> restored = visual.window(list -> CatalogScreenEvidence.find(list, node ->
                    current.contentEquals(CatalogScreenEvidence.nodeName(node)) && (node.isFocused()
                            || node.isAccessibilityFocused())) != null, "focus returns to the invoking catalog row");
            AccessibilityNodeInfo returned = CatalogScreenEvidence.named(restored, current);
            check(buttonNode(returned) && CatalogScreenEvidence.named(restored, title) == null && store.catalog().stream()
                    .anyMatch(entry -> NAME.equals(entry.name()) && entry.hidden() == confirm), "hide persistence and focus");
            visual.order(confirm ? "hide focus after confirmation" : "hide focus after cancellation", restored, returned);
            visual.capture(catalog, confirm ? "hide-focus-confirm" : "hide-focus-cancel", invoker);
        }
        return title + " / " + NAME + " / " + cancelName + " → " + hideName;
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

    private Activity tapToOpen(Class<? extends Activity> type, View target) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            check(target != null, "visible entry for " + type.getSimpleName());
            visual.tap(target);
            Activity next = waitForMonitorWithTimeout(monitor, 5000);
            check(next != null, "opened " + type.getSimpleName());
            visual.await(() -> visual.ui(() -> next.hasWindowFocus() ? next : null), "window " + type.getSimpleName());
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

    private static TextView exactView(View root, String text) {
        if (root instanceof TextView label && text.contentEquals(label.getText())) return label;
        if (root instanceof ViewGroup group) {
            for (int child = 0; child < group.getChildCount(); child++) {
                TextView found = exactView(group.getChildAt(child), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View described(View root, String description) {
        if (root == null || !root.isShown()) return null;
        if (root.isClickable() && root.getContentDescription() != null
                && description.contentEquals(root.getContentDescription()) && root.getWidth() > 0) return root;
        if (root instanceof ViewGroup group) {
            for (int child = 0; child < group.getChildCount(); child++) {
                View found = described(group.getChildAt(child), description);
                if (found != null) return found;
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
        Intent intent = new Intent(getTargetContext(), type);
        if (name != null) intent.putExtra("exercise", name);
        launch(intent);
    }

    private void launch(Intent intent) {
        closeScreen();
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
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
        return view;
    }

    private EditText field(String tag) { return (EditText) tagged(tag); }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
