package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import java.lang.ref.WeakReference;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.graphics.drawable.GradientDrawable;
import android.icu.text.Collator;
import android.icu.text.RuleBasedCollator;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MainActivity extends AppThemeActivity {
    private static final int REQUEST_CAMERA_SELECTION = 71;
    private static final int REQUEST_CATALOG = 72;
    private static final int REQUEST_ADD = 73;
    private static final int REQUEST_FINISH_WEIGHT = 74;
    private static final String SET_DRAFT = "setDraft", DRAFT_EXERCISE = "draftExercise";
    private static final String RECORDING_ENTRY = "recordingEntry";
    private static final String ACTIVE_EXERCISE = "activeExercise";
    private static final String CAMERA_PENDING = "cameraPending";
    private static final String RESUME_EXERCISE = "resumeExercise";
    // Only the live editor owns unsaved input. Home may read a preview on the UI thread.
    private static WeakReference<MainActivity> workoutTab = new WeakReference<>(null);
    private WorkoutStore store;
    private LinearLayout page;
    private String exercise;
    private int chooserFilter = R.string.chooser_filter_all;
    private LinearLayout feedbackActions;
    private LinearLayout weightActions;
    private boolean openingFinish;
    private long completedWeight;
    private String completedExercise;
    private LinearLayout latest;
    private AlertDialog setDialog;
    // A fresh entry may offer the current row. Zero suppresses undo until a new save or entry.
    private Long undoId;
    private AlertDialog discardDialog;
    private boolean openingCardio;
    private boolean awaitingSelection;
    private boolean cameraExercise;
    private String draftExercise;
    private Bundle tabDraft;

    private DefaultCoach defaultCoach;
    private DefaultCoachView coachView;
    private SetInputView setInput;
    private BigDecimal fallbackWeight;
    private int fallbackReps;
    private boolean resumed;
    private LocalDate displayedDay;
    private DailyCoach.Target displayedTarget;
    private final BroadcastReceiver dateChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            bindDefault();
            showLatest();
        }
    };

    static Intent forRecording(Context context) {
        return new Intent(context, MainActivity.class).putExtra(RECORDING_ENTRY, true);
    }

    static Intent forExercise(Context context, String name) {
        return forRecording(context).putExtra(RESUME_EXERCISE, name).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
    }

    static DashboardHomeData.Input inputForHome(DashboardActivity home) {
        MainActivity tab = workoutTab.get();
        if (tab == null || tab.isFinishing() || tab.isDestroyed() || tab.getTaskId() != home.getTaskId()
                || tab.openingFinish || tab.completedWeight != 0) return null;
        Bundle draft = tab.setInput == null ? null : tab.setInput.saveDraft();
        String name = tab.exercise;
        if (draft == null) {
            draft = tab.tabDraft;
            name = tab.draftExercise;
        }
        if (draft != null && !draft.getBoolean("finished")) {
            return new DashboardHomeData.Input(name, new DashboardHomeData.SetValues(
                    draft.getString("weight"), draft.getInt("displayedReps")), true, null, null);
        }
        // Undo and corrections leave the next tap's weight in the field, even without a draft.
        // Read that value directly, without parsing the formatted button or copying edit state.
        if (tab.setInput == null) return null;
        for (int i = 0; i < tab.setInput.getChildCount(); i++) {
            if (tab.setInput.getChildAt(i) instanceof EditText field) {
                int reps = tab.displayedTarget == null ? tab.fallbackReps : tab.displayedTarget.reps();
                return new DashboardHomeData.Input(tab.exercise, new DashboardHomeData.SetValues(
                        field.getText().toString(), reps), false, tab.displayedDay, tab.displayedTarget);
            }
        }
        return null;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new WorkoutStore(this);
        defaultCoach = new DefaultCoach(this, store);
        if (state != null) {
            exercise = state.getString(ACTIVE_EXERCISE);
            completedWeight = state.getLong("completedWeight");
            completedExercise = state.getString("completedExercise");
            cameraExercise = state.getBoolean("cameraExercise");
            awaitingSelection = state.getBoolean(CAMERA_PENDING);
            draftExercise = state.getString(DRAFT_EXERCISE);
            tabDraft = state.getBundle(SET_DRAFT);
        } else if (!inWorkoutTab()) {
            exercise = getPreferences(MODE_PRIVATE).getString("exercise", null);
        }
        if (state == null && getIntent().hasExtra(RESUME_EXERCISE)) {
            selectExercise(getIntent().getStringExtra(RESUME_EXERCISE));
        } else if (exercise == null) {
            choose();
        } else {
            openExerciseWithDraft();
            if (state != null && state.containsKey("undoId")) undoId = state.getLong("undoId");
        }
        if (inWorkoutTab()) TopLevelTabs.registerBack(this, this::backFromWorkout);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean wasInTab = inWorkoutTab();
        setIntent(intent);
        if (!wasInTab && inWorkoutTab()) TopLevelTabs.registerBack(this, this::backFromWorkout);
        if (intent.hasExtra(RESUME_EXERCISE)) {
            String name = intent.getStringExtra(RESUME_EXERCISE);
            if (!name.equals(exercise) || setInput == null) {
                rememberDraft();
                cameraExercise = false;
                selectExercise(name);
            }
        } else if (TopLevelTabs.firstScreen(intent)) resetWorkoutTab();
    }

    @SuppressLint("GestureBackNavigation") // API 33+ gestures use the registered platform callback.
    @Override public void onBackPressed() {
        if (inWorkoutTab()) backFromWorkout();
        else super.onBackPressed();
    }

    private boolean inWorkoutTab() {
        return getIntent().getBooleanExtra(RECORDING_ENTRY, false);
    }

    private void backFromWorkout() {
        TopLevelTabs.back(this, TopLevelTabs.Tab.WORKOUT, exercise != null, this::resetWorkoutTab);
    }

    private void resetWorkoutTab() {
        rememberDraft();
        completedWeight = 0;
        completedExercise = null;
        choose();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(ACTIVE_EXERCISE, exercise);
        state.putLong("completedWeight", completedWeight);
        state.putString("completedExercise", completedExercise);
        if (undoId != null) state.putLong("undoId", undoId);
        state.putBoolean("cameraExercise", cameraExercise);
        state.putBoolean(CAMERA_PENDING, awaitingSelection);
        Bundle activeDraft = setInput == null ? null : setInput.saveDraft();
        if (activeDraft != null) {
            state.putString(DRAFT_EXERCISE, exercise);
            state.putBundle(SET_DRAFT, activeDraft);
        } else if (tabDraft != null) {
            state.putString(DRAFT_EXERCISE, draftExercise);
            state.putBundle(SET_DRAFT, tabDraft);
        }
    }

    private void rememberDraft() {
        if (setInput != null) {
            Bundle draft = setInput.saveDraft();
            if (draft != null) {
                draftExercise = exercise;
                tabDraft = draft;
            }
        }
    }

    private void openExerciseWithDraft() {
        Bundle draft = exercise.equals(draftExercise) ? tabDraft : null;
        openExercise(draft);
        if (draft != null && setInput != null) clearTabDraft();
    }

    private void clearTabDraft() {
        draftExercise = null;
        tabDraft = null;
    }

    @Override protected void onDestroy() {
        if (setDialog != null) setDialog.dismiss();
        defaultCoach.unbind();
        store.close();
        super.onDestroy();
    }

    private void page(int title) {
        if (setDialog != null) setDialog.dismiss();
        undoId = null;
        defaultCoach.unbind();
        coachView = null;
        latest = null;
        setInput = null;
        displayedTarget = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setFillViewport(true);
        feedbackActions = null;
        weightActions = null;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        TextView heading = Foundation.text(this, exercise == null ? R.style.FitTitle : R.style.FitHeading, true);
        heading.setText(exercise == null ? getString(title) : exercise);
        page.addView(heading);
        TopLevelTabs.show(this, exercise == null ? withChooserTools(scroll) : scroll,
                TopLevelTabs.Tab.WORKOUT, this::resetWorkoutTab);
    }

    private Button button(String text, Runnable action) {
        Button button = chooserButton(text, false, action);
        Foundation.add(page, button, R.dimen.space_small);
        return button;
    }

    private void coachingButton() {
        Button connection = coachView.findViewWithTag("default_coach_settings");
        if (connection != null) {
            Foundation.setAction(connection, false, R.style.FitBody, R.dimen.touch);
            Foundation.actionIcon(connection, R.drawable.ic_tab_settings);
        }
        button(getString(R.string.coaching_title), () -> startActivity(new Intent(this, BodyProfileActivity.class)));
    }

    private void choose() {
        cameraExercise = false;
        exercise = null;
        if (!inWorkoutTab()) getPreferences(MODE_PRIVATE).edit().remove("exercise").apply();
        page(completedWeight == 0 ? R.string.choose_exercise : R.string.feedback_weight);
        addFeedbackActions();
    }

    private void completedWorkout() {
        if (completedExercise != null) {
            try (Cursor rows = store.latest(completedExercise)) {
                if (rows.moveToFirst()) {
                    WorkoutStore.SavedSet set = WorkoutStore.SavedSet.from(rows);
                    if (Objects.equals(set.session(), completedWeight) && !set.current()) {
                        TextView name = Foundation.text(this, R.style.FitBody, false);
                        name.setText(completedExercise);
                        Foundation.add(feedbackActions, name, R.dimen.space_small);
                        Foundation.add(feedbackActions, new SetRecordView(this, pastWorkout(set.recordedAt()),
                                new BigDecimal(set.weight()), set.reps(), set.partial()), R.dimen.space_small);
                    }
                }
            } catch (RuntimeException failure) {
                action("retry_last_set", R.string.retry_set_record, this::refreshFeedbackActions);
            }
        }
        action("completed_receipt", R.string.finish_view, () ->
                startActivity(feedback("receipt").putExtra("id", completedWeight)));
        section(R.string.finish_next);
    }

    private View withChooserTools(ScrollView scroll) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout tools = new LinearLayout(this);
        tools.setBaselineAligned(false);
        tools.setBackgroundColor(getColor(R.color.surface));
        int margin = Foundation.size(this, R.dimen.page_margin);
        tools.setPadding(margin, Foundation.size(this, R.dimen.space_small), margin, 0);
        addTool(tools, R.string.camera_entry, R.drawable.ic_tab_camera, REQUEST_CAMERA_SELECTION);
        addTool(tools, R.string.catalog_save_exercise, R.drawable.ic_tab_add, REQUEST_ADD);
        // Put fixed actions within reach of screen-reader swipes even for a long list.
        scroll.setId(View.generateViewId());
        tools.getChildAt(0).setAccessibilityTraversalBefore(scroll.getId());
        tools.getChildAt(1).setAccessibilityTraversalBefore(scroll.getId());
        content.addView(tools);
        return content;
    }

    private void addTool(LinearLayout row, int label, int icon, int request) {
        Button tool = chooserButton(getString(label), false, () -> {
            if (awaitingSelection) return;
            awaitingSelection = true;
            startActivityForResult(request == REQUEST_ADD ? ExerciseCatalogActivity.forChooser(this)
                    : new Intent(this, CameraSelectionActivity.class), request);
        });
        Foundation.actionIcon(tool, icon);
        if (request == REQUEST_CAMERA_SELECTION) {
            EntryStyle.surface(tool, R.color.entry_tint, false);
            tool.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } else {
            EntryStyle.surface(tool, R.color.surface, true);
        }
        addCell(row, tool);
    }

    private void addCell(LinearLayout row, Button item) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
        if (row.getChildCount() > 0) params.setMarginStart(Foundation.size(this, R.dimen.space_small));
        row.addView(item, params);
    }

    private Button chooserButton(String text, boolean primary, Runnable action) {
        Button item = new Button(this);
        item.setAllCaps(false);
        item.setSingleLine(false);
        item.setText(text);
        item.setOnClickListener(view -> action.run());
        Foundation.setAction(item, primary, R.style.FitBody, primary ? R.dimen.rep_touch : R.dimen.touch);
        return item;
    }

    private void section(int label) {
        TextView heading = Foundation.text(this, label == R.string.chooser_more
                ? R.style.FitLabel : R.style.FitHeading, true);
        heading.setText(label);
        Foundation.add(feedbackActions, heading, R.dimen.space_medium);
    }

    private void resumeWeight(WorkoutStore.Chooser chooser) {
        boolean editing = tabDraft != null && chooser.catalog().stream()
                .anyMatch(entry -> entry.name().equals(draftExercise));
        String name = editing ? draftExercise : chooser.active();
        if (name == null) return;
        int label = editing && !ExerciseCatalog.isVisible(chooser.catalog(), name)
                ? R.string.catalog_resume_set : R.string.chooser_resume;
        Button resume = chooserButton(getString(label, name), true, () -> selectExercise(name));
        resume.setTag("catalog_resume_set");
        Foundation.add(feedbackActions, resume, R.dimen.space_small);
    }

    private enum ExerciseList { RECENT, SHORT, GROUPED }

    private void exerciseList(LinearLayout parent, List<String> names, ExerciseList list) {
        boolean recent = list == ExerciseList.RECENT;
        boolean large = getResources().getConfiguration().fontScale > 1.3f;
        LinearLayout row = null;
        for (String name : names) {
            if (row == null || large || row.getChildCount() == 2) {
                row = new LinearLayout(this);
                row.setBaselineAligned(false);
                Foundation.add(parent, row, R.dimen.space_small);
            }
            Button item = chooserButton(name, false, () -> selectExercise(name));
            item.setTag((recent ? "recent:" : "exercise:") + name);
            EntryStyle.surface(item, recent ? R.color.entry_tint : R.color.surface, !recent);
            Foundation.koreanLines(item);
            if (recent) {
                EntryStyle.symbols(item, R.drawable.entry_recent, 0, R.color.active);
            } else if (list == ExerciseList.SHORT && !large) {
                int picture = exercisePicture(name);
                if (picture != 0) {
                    item.setCompoundDrawablesWithIntrinsicBounds(0, picture, 0, 0);
                    item.setCompoundDrawablePadding(EntryStyle.dp(this, 4));
                }
            }
            if (list != ExerciseList.GROUPED) item.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            addCell(row, item);
        }
    }

    private int exercisePicture(String name) {
        if (name.equals(getString(R.string.exercise_leg_press))) return R.drawable.entry_leg_press;
        if (name.equals(getString(R.string.exercise_bench_press))) return R.drawable.entry_bench_press;
        if (name.equals(getString(R.string.exercise_lat_pulldown))) return R.drawable.entry_pulldown;
        if (name.equals(getString(R.string.exercise_squat))) return R.drawable.entry_squat;
        return 0;
    }

    private void exerciseChoices(List<ExerciseCatalog.Entry> catalog) {
        String[] names = ExerciseCatalog.visibleNames(catalog);
        if (names.length < 5) {
            chooserFilter = R.string.chooser_filter_all;
            if (names.length == 0) {
                TextView empty = Foundation.text(this, R.style.FitBody, false);
                empty.setText(R.string.chooser_empty);
                Foundation.add(feedbackActions, empty, R.dimen.space_medium);
            } else {
                section(R.string.chooser_all);
                exerciseList(feedbackActions, java.util.Arrays.asList(names), ExerciseList.SHORT);
            }
            return;
        }

        section(R.string.chooser_all);
        Map<Integer, List<String>> groups = new LinkedHashMap<>();
        for (ExerciseBodyPart part : ExerciseBodyPart.values()) groups.put(part.labelResource, new ArrayList<>());
        groups.put(R.string.catalog_unclassified, new ArrayList<>());
        for (ExerciseCatalog.Entry entry : catalog) {
            if (entry.hidden()) continue;
            int label = entry.part() == null ? R.string.catalog_unclassified : entry.part().labelResource;
            groups.get(label).add(entry.name());
        }
        groups.values().removeIf(List::isEmpty);
        RuleBasedCollator order = (RuleBasedCollator) Collator.getInstance(Locale.KOREAN);
        order.setNumericCollation(true);
        for (List<String> group : groups.values()) group.sort(order);

        if (groups.size() == 1 || !groups.containsKey(chooserFilter)) chooserFilter = R.string.chooser_filter_all;
        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        Map<Integer, Button> filters = new LinkedHashMap<>();
        if (groups.size() > 1) {
            List<Integer> labels = new ArrayList<>(groups.keySet());
            labels.add(0, R.string.chooser_filter_all);
            LinearLayout row = null;
            for (int label : labels) {
                if (row == null || row.getChildCount() == 2) {
                    row = new LinearLayout(this);
                    row.setBaselineAligned(false);
                    Foundation.add(feedbackActions, row, R.dimen.space_small);
                }
                Button filter = chooserButton(getString(label), false, () -> {
                    if (chooserFilter == label) return;
                    chooserFilter = label;
                    showGroups(results, groups, filters);
                });
                filter.setTag("filter:" + getString(label));
                filters.put(label, filter);
                addCell(row, filter);
            }
        }
        showGroups(results, groups, filters);
        feedbackActions.addView(results);
    }

    private void showGroups(LinearLayout results, Map<Integer, List<String>> groups, Map<Integer, Button> filters) {
        filters.forEach((label, button) -> {
            boolean selected = chooserFilter == label;
            button.setSelected(selected);
            int count = label == R.string.chooser_filter_all
                    ? groups.values().stream().mapToInt(List::size).sum() : groups.get(label).size();
            String name = getString(R.string.chooser_filter, getString(label), count);
            button.setContentDescription(name.replace("\u2060", ""));
            button.setText(selected ? getString(R.string.chooser_selected, name) : name);
            Foundation.setAction(button, selected, R.style.FitBody, R.dimen.touch);
        });
        results.removeAllViews();
        groups.forEach((label, names) -> {
            if (chooserFilter != R.string.chooser_filter_all && chooserFilter != label) return;
            TextView heading = Foundation.text(this, R.style.FitLabel, true);
            heading.setText(label);
            Foundation.add(results, heading, R.dimen.space_medium);
            exerciseList(results, names, ExerciseList.GROUPED);
        });
    }

    private void selectExercise(String name) {
        completedWeight = 0;
        completedExercise = null;
        exercise = name;
        getPreferences(MODE_PRIVATE).edit().putString("exercise", name).apply();
        openExerciseWithDraft();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_FINISH_WEIGHT) {
            openingFinish = false;
            if (result == RESULT_OK && data != null) {
                rememberDraft();
                // The chooser can still recover this edit, but it no longer means a live workout.
                if (tabDraft != null) tabDraft.putBoolean("finished", true);
                completedWeight = data.getLongExtra("id", 0);
                completedExercise = exercise;
                choose();
            }
            return;
        }
        if ((request != REQUEST_CAMERA_SELECTION && request != REQUEST_CATALOG && request != REQUEST_ADD)
                || !awaitingSelection) return;
        awaitingSelection = false;
        if (exercise != null) return;
        if (request == REQUEST_CAMERA_SELECTION && result == CameraSelectionActivity.PICK && data != null) {
            awaitingSelection = true;
            startActivityForResult(ExerciseCatalogActivity.forCamera(this,
                    data.getStringExtra(CameraSelectionActivity.SUGGESTION)), REQUEST_CATALOG);
            return;
        }
        if (request == REQUEST_CATALOG && result == ExerciseCatalogActivity.RETAKE) {
            awaitingSelection = true;
            startActivityForResult(new Intent(this, CameraSelectionActivity.class), REQUEST_CAMERA_SELECTION);
            return;
        }
        if (result != RESULT_OK || data == null) return;
        String name = data.getStringExtra(CameraSelectionActivity.EXTRA_EXERCISE);
        try {
            if (!ExerciseCatalog.isVisible(store.catalogForScreen(), name)) {
                choose();
                return;
            }
        } catch (RuntimeException unavailable) {
            choose();
            return;
        }
        cameraExercise = request != REQUEST_ADD;
        selectExercise(name);
        if (request == REQUEST_CATALOG) {
            int outcome = data.getIntExtra(ExerciseCatalogActivity.OUTCOME, R.string.camera_selected);
            if (outcome != R.string.camera_created && outcome != R.string.camera_restored) {
                outcome = R.string.camera_selected;
            }
            TextView status = Foundation.text(this, R.style.FitBody, false);
            status.setTag("camera_outcome");
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            page.addView(status, page.indexOfChild(coachView));
            status.setText(getString(outcome, name));
        }
    }

    private EditText field(int resource, int flags) {
        TextView label = Foundation.text(this, R.style.FitBody, false);
        label.setText(resource);
        Foundation.add(page, label, R.dimen.space_medium);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine();
        field.setInputType(InputType.TYPE_CLASS_NUMBER | flags);
        page.addView(field);
        return field;
    }

    private void setup() {
        EditText weight = field(R.string.initial_weight, InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText goal = field(R.string.goal, 0);
        Button start = button(getString(R.string.start_sets), () -> {
            BigDecimal kg;
            int reps;
            try {
                kg = new BigDecimal(weight.getText().toString());
                if (kg.signum() < 0) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                weight.setError(getString(R.string.invalid_weight));
                return;
            }
            try {
                reps = Integer.parseInt(goal.getText().toString());
                if (reps < 1 || reps > 100) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                goal.setError(getString(R.string.goal_range));
                return;
            }
            try {
                store.configure(exercise, kg, reps);
            } catch (SQLiteException failure) {
                Toast.makeText(this, R.string.setup_failed, Toast.LENGTH_LONG).show();
                return;
            }
            getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .hideSoftInputFromWindow(goal.getWindowToken(), 0);
            openExercise();
        });
        Foundation.setAction(start, true, R.style.FitHeading, R.dimen.rep_touch);
    }

    private void openExercise() {
        openExercise(null);
    }

    private void addExerciseActions() {
        if (weightActions == null) addWeightActions();
        if (cameraExercise) {
            button(getString(R.string.alias_remember), () -> new ExerciseAliasDialogs(this).remember(exercise))
                    .setTag("alias_remember");
        }
        page.addView(coachView);
        coachingButton();
        addFeedbackActions();
    }

    private void addWeightActions() {
        weightActions = new LinearLayout(this);
        weightActions.setBaselineAligned(false);
        Foundation.add(page, weightActions, R.dimen.space_small);
    }

    private void showWeightActions(long open) {
        weightActions.removeAllViews();
        boolean stack = getResources().getConfiguration().fontScale > 1.5f;
        weightActions.setOrientation(stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        int change = open == 0 ? R.string.choose_exercise : R.string.finish_change;
        Button picker = chooserButton(getString(change), false, this::resetWorkoutTab);
        if (stack) weightActions.addView(picker, new LinearLayout.LayoutParams(-1, -2));
        else addCell(weightActions, picker);
        if (open == 0) return;
        Button finish = chooserButton(getString(R.string.feedback_finish_weight), false, () -> finishWeight(open));
        finish.setTag("feedback_finish_weight");
        finish.setTextColor(getColor(R.color.active));
        finish.setTypeface(finish.getTypeface(), android.graphics.Typeface.BOLD);
        GradientDrawable outline = new GradientDrawable();
        outline.setCornerRadius(Foundation.size(this, R.dimen.radius_control));
        outline.setStroke(Math.round(getResources().getDisplayMetrics().density), getColor(R.color.active));
        finish.setForeground(outline);
        if (stack) Foundation.add(weightActions, finish, R.dimen.space_small);
        else addCell(weightActions, finish);
    }

    private void finishWeight(long open) {
        if (!resumed || openingFinish || openingCardio) return;
        openingFinish = true;
        startActivityForResult(feedback("weight").putExtra("id", open), REQUEST_FINISH_WEIGHT);
    }

    private void openExercise(Bundle draft) {
        page(R.string.choose_exercise);
        coachView = new DefaultCoachView(this, false);
        displayedDay = LocalDate.now();
        try (Cursor plan = store.plan(exercise)) {
            if (!plan.moveToFirst()) {
                setup();
                bindDefault();
                addExerciseActions();
                return;
            }
            fallbackWeight = new BigDecimal(plan.getString(0));
            fallbackReps = plan.getInt(1);
            latest = new LinearLayout(this);
            latest.setGravity(android.view.Gravity.CENTER_VERTICAL);
            // SetInputView announces the result. This card remains available for manual review.
            LinearLayout recording = latest;
            setInput = new SetInputView(this, fallbackWeight, fallbackReps,
                    choices(fallbackReps), (kg, reps, partial, result) -> {
                        if (!active(recording)) {
                            result.complete(false);
                            return;
                        }
                        try {
                            LocalDate today = LocalDate.now();
                            if (!today.equals(displayedDay)) {
                                bindDefault();
                                if (!today.equals(displayedDay)) {
                                    result.complete(false);
                                    return;
                                }
                            }
                            undoId = store.record(exercise, kg, reps, partial);
                        } catch (SQLiteException failure) {
                            result.complete(false);
                            return;
                        }
                        result.complete(true);
                        showLatest();
                        refreshFeedbackActions();
                    });
            Foundation.add(page, setInput, R.dimen.space_small);
            if (draft != null) setInput.restoreDraft(draft);
            Foundation.add(page, latest, R.dimen.space_small);
            if (resumed) showLatest();
            addWeightActions();
            button(getString(R.string.history), this::history);
            bindDefault();
        } catch (RuntimeException failure) {
            if (draft != null && setInput != null) {
                page.removeView(setInput);
                setInput = null;
            }
            button(getString(R.string.feedback_retry), this::openExerciseWithDraft);
            Toast.makeText(this, R.string.coaching_read_failed, Toast.LENGTH_LONG).show();
        }
        addExerciseActions();
    }

    @Override protected void onResume() {
        super.onResume();
        if (inWorkoutTab()) workoutTab = new WeakReference<>(this);
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(dateChanged, filter);
        resumed = true;
        openingCardio = false;
        bindDefault();
        showLatest();
        refreshFeedbackActions();
    }

    @Override protected void onPause() {
        resumed = false;
        dismissDiscard();
        defaultCoach.unbind();
        unregisterReceiver(dateChanged);
        super.onPause();
    }

    private void bindDefault() {
        if (!resumed || coachView == null) return;
        LocalDate today = LocalDate.now();
        boolean newDay = !today.equals(displayedDay);
        if (newDay && setInput != null) {
            try (Cursor plan = store.plan(exercise)) {
                if (plan.moveToFirst()) {
                    fallbackWeight = new BigDecimal(plan.getString(0));
                    fallbackReps = plan.getInt(1);
                }
            } catch (SQLiteException failure) {
                Toast.makeText(this, R.string.coaching_read_failed, Toast.LENGTH_LONG).show();
                return;
            }
        }
        displayedDay = today;
        defaultCoach.bind(exercise, state -> {
            coachView.show(state);
            DailyCoach.Target target = state.target();
            if (setInput != null && (newDay || !Objects.equals(target, displayedTarget))) {
                int reps = target == null ? fallbackReps : target.reps();
                setInput.recommendation(target == null ? fallbackWeight : target.kg(),
                        reps, choices(reps), target != null);
            }
            displayedTarget = target;
        });
    }

    private void addFeedbackActions() {
        feedbackActions = new LinearLayout(this);
        feedbackActions.setOrientation(LinearLayout.VERTICAL);
        if (exercise == null) page.addView(feedbackActions);
        else Foundation.add(page, feedbackActions, R.dimen.space_medium);
        if (resumed) refreshFeedbackActions();
    }

    private void action(String tag, int title, Runnable handler) {
        Button button = chooserButton(getString(title), false, handler);
        button.setTag(tag);
        if (exercise == null) {
            int symbol = switch (tag) {
                case "daily_entry" -> R.drawable.entry_coach;
                case "feedback_period" -> R.drawable.entry_chart;
                default -> 0;
            };
            if (symbol != 0) EntryStyle.link(button, symbol, R.color.surface);
            else button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        }
        Foundation.add(feedbackActions, button, R.dimen.space_small);
    }

    private Intent feedback(String mode) {
        return new Intent(this, FeedbackActivity.class).putExtra("mode", mode);
    }

    private void refreshFeedbackActions() {
        refreshFeedbackActions(null, false);
    }

    private void refreshFeedbackActions(WorkoutStore.CardioDraft expected, boolean writeFailed) {
        if (feedbackActions == null) return;
        dismissDiscard();
        feedbackActions.removeAllViews();
        if (exercise != null) coachingAndSummary();
        WorkoutTabStatus status;
        try {
            status = WorkoutTabStatus.read(this);
        } catch (RuntimeException failure) {
            status = null;
        }
        WorkoutStore.Chooser chooser = null;
        if (exercise == null) {
            if (completedWeight != 0) completedWorkout();
            try {
                chooser = store.chooser();
            } catch (RuntimeException failure) {
                TextView error = Foundation.text(this, R.style.FitBody, false);
                error.setText(R.string.coaching_read_failed);
                feedbackActions.addView(error);
                action("catalog_retry", R.string.feedback_retry, this::choose);
            }
            if (chooser != null) resumeWeight(chooser);
        } else {
            long open = status == null ? 0 : status.openWeight();
            showWeightActions(open);
            if (open != 0) action("workout_chooser", R.string.choose_exercise, this::resetWorkoutTab);
        }
        if (status == null || status.cardioError()) {
            cardioReadError();
        } else {
            if (writeFailed) {
                if (!Objects.equals(expected, status.draft())) cardioMessage(R.string.cardio_draft_changed);
                else if (expected != null && expected.protectedInput()) cardioMessage(R.string.cardio_discard_failed);
                else cardioMessage(R.string.cardio_create_failed);
            }
            cardioActions(status);
        }
        if (exercise == null) {
            if (chooser != null) {
                if (!chooser.recent().isEmpty()) {
                    section(R.string.chooser_recent);
                    exerciseList(feedbackActions, chooser.recent(), ExerciseList.RECENT);
                }
                exerciseChoices(chooser.catalog());
            }
            section(R.string.chooser_more);
            coachingAndSummary();
        }
        if (status == null) return;
        long open = status.openWeight();
        if (exercise == null && open != 0) action("feedback_finish_weight", R.string.feedback_finish_weight,
                () -> finishWeight(open));
        latestReceipt("weight", R.string.feedback_latest_weight, status.weightReceipt());
        latestReceipt("cardio", R.string.feedback_latest_cardio, status.cardioReceipt());
    }

    private void coachingAndSummary() {
        action("daily_entry", exercise == null ? R.string.daily_coach_title : R.string.default_coach_change, () -> startActivity(
                new Intent(this, DailyCoachActivity.class).putExtra("exercise", exercise)));
        action("feedback_period", R.string.feedback_period, () -> startActivity(feedback("period")));
    }

    private void cardioReadError() {
        cardioMessage(R.string.cardio_read_failed);
        action("feedback_retry", R.string.feedback_retry, this::refreshFeedbackActions);
    }

    private void cardioMessage(int message) {
        TextView status = Foundation.text(this, R.style.FitBody, false);
        status.setTag("cardio_message");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(message);
        feedbackActions.addView(status);
    }

    private void cardioActions(WorkoutTabStatus status) {
        WorkoutStore.CardioDraft draft = status.draft();
        if (draft == null || draft.completed()) {
            cardioButton("feedback_new_cardio", R.string.feedback_new_cardio,
                    () -> createCardio(draft, false));
        } else if (!draft.protectedInput()) {
            cardioButton(exercise == null ? "feedback_new_cardio" : "feedback_resume_cardio",
                    R.string.feedback_new_cardio, () -> openCardio(draft.key()));
        } else {
            String summary = status.cardioSummary(this);
            if (exercise == null) section(R.string.daily_coach_cardio);
            cardioButton("feedback_resume_cardio", R.string.feedback_resume_cardio,
                    () -> openCardio(draft.key()), summary);
            cardioButton("feedback_new_cardio", R.string.cardio_start_over,
                    () -> confirmDiscard(draft, summary));
        }
    }

    private void cardioButton(String tag, int label, Runnable handler, Object... values) {
        Button button = new Button(this);
        button.setTag(tag);
        button.setAllCaps(false);
        button.setSingleLine(false);
        button.setEllipsize(null);
        button.setText(getString(label, values));
        boolean resume = exercise == null && "feedback_resume_cardio".equals(tag);
        Foundation.setAction(button, resume, R.style.FitBody, resume ? R.dimen.rep_touch : R.dimen.touch);
        if (exercise == null && label == R.string.feedback_new_cardio) {
            EntryStyle.link(button, R.drawable.entry_pulse, R.color.entry_tint);
            button.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        }
        button.setOnClickListener(view -> {
            if (resumed && !openingCardio && discardDialog == null && view.getParent() == feedbackActions) {
                handler.run();
            }
        });
        Foundation.add(feedbackActions, button, R.dimen.space_small);
    }

    private void dismissDiscard() {
        if (discardDialog == null) return;
        discardDialog.dismiss();
        discardDialog = null;
    }

    private void confirmDiscard(WorkoutStore.CardioDraft draft, String summary) {
        // Stack actions vertically so even large text and long registered names remain readable.
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        Foundation.pad(content, R.dimen.page_margin);
        scroll.addView(content);
        TextView question = Foundation.text(this, R.style.FitBody, true);
        question.setText(getString(R.string.cardio_discard_question, summary));
        content.addView(question);
        if (draft.type() == null || draft.minutes().isEmpty()) {
            TextView missing = Foundation.text(this, R.style.FitBody, false);
            missing.setText(draft.type() == null ? R.string.cardio_missing_type : R.string.cardio_missing_time);
            Foundation.add(content, missing, R.dimen.space_small);
        }

        AlertDialog dialog = new AlertDialog.Builder(this).setView(scroll).create();
        Button cancel = new Button(this);
        cancel.setText(R.string.cardio_cancel);
        cancel.setOnClickListener(view -> dialog.cancel());
        Foundation.add(content, cancel, R.dimen.space_small);
        Button discard = new Button(this);
        discard.setText(R.string.cardio_discard);
        discard.setSingleLine(false);
        discard.setOnClickListener(view -> {
            if (discardDialog != dialog || !resumed || !dialog.isShowing()) return;
            dismissDiscard();
            createCardio(draft, true);
        });
        Foundation.add(content, discard, R.dimen.space_small);
        dialog.setOnDismissListener(closed -> {
            if (discardDialog == dialog) {
                discardDialog = null;
                refreshFeedbackActions();
            }
        });
        discardDialog = dialog;
        dialog.show();
    }

    private void createCardio(WorkoutStore.CardioDraft expected, boolean discard) {
        String key;
        try {
            key = discard ? store.discardCardio(expected) : store.newCardio(expected);
        } catch (RuntimeException failure) {
            refreshFeedbackActions(expected, true);
            return;
        }
        openCardio(key);
    }

    private void latestReceipt(String kind, int title, long id) {
        if (id != 0) action("feedback_latest_" + kind, title,
                () -> startActivity(feedback("receipt").putExtra("id", id)));
    }

    private void openCardio(String key) {
        openingCardio = true;
        try {
            boolean returnToHome = exercise == null && inWorkoutTab();
            if (returnToHome) TopLevelTabs.open(this, TopLevelTabs.Tab.HOME, false);
            startActivity(feedback("cardio").putExtra("key", key));
            if (returnToHome && tabDraft == null) finish();
        } catch (RuntimeException failure) {
            openingCardio = false;
            refreshFeedbackActions();
            Toast.makeText(this, R.string.cardio_open_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static int[] choices(int goal) {
        LinkedHashSet<Integer> counts = new LinkedHashSet<>();
        counts.add(goal);
        for (int n : new int[]{goal - 1, goal + 1, 15}) {
            if (n >= 1 && n <= 100) counts.add(n);
        }
        return counts.stream().mapToInt(Integer::intValue).toArray();
    }

    private String pastWorkout(long recordedAt) {
        LocalDate day = Instant.ofEpochMilli(recordedAt).atZone(ZoneId.systemDefault()).toLocalDate();
        return getString(R.string.past_workout, FeedbackText.date(day));
    }

    private boolean active(LinearLayout recording) {
        return resumed && !openingFinish && !isFinishing() && !isDestroyed() && recording != null
                && recording == latest && recording.isAttachedToWindow();
    }

    private void showLatest() {
        if (latest == null || setInput == null) return;
        latest.removeAllViews();
        try (Cursor rows = store.latest(exercise)) {
            if (!rows.moveToFirst()) {
                setInput.showProgress(0);
                undoId = 0L;
                return;
            }
            int sets = rows.getInt(3);
            WorkoutStore.SavedSet set = WorkoutStore.SavedSet.from(rows);
            setInput.showProgress(sets);
            String status = set.current() ? getString(R.string.saved, sets) : pastWorkout(set.recordedAt());
            latest.addView(new SetRecordView(this, status,
                    new BigDecimal(set.weight()), set.reps(), set.partial()),
                    new LinearLayout.LayoutParams(0, -2, 1));
            if (!set.current() || (undoId != null && undoId != set.id())) {
                undoId = 0L;
                return;
            }
            undoId = set.id();
            Button undo = new Button(this, null, android.R.attr.borderlessButtonStyle);
            undo.setText(R.string.set_undo);
            undo.setTextAppearance(R.style.FitBody);
            undo.setMinHeight(Foundation.size(this, R.dimen.touch));
            undo.setTextColor(getColor(R.color.active));
            undo.setContentDescription(getString(R.string.set_undo_target, set.exercise(),
                    getString(R.string.result, set.weight(), set.reps())));
            undo.setTag("set_undo");
            undo.setOnClickListener(v -> undo(set, undo));
            latest.addView(undo);
        } catch (SQLiteException failure) {
            setInput.showProgress(0);
            Button retry = new Button(this);
            retry.setText(R.string.retry_set_record);
            retry.setOnClickListener(v -> showLatest());
            latest.addView(retry);
        }
    }

    private void undo(WorkoutStore.SavedSet set, Button button) {
        if (!button.isEnabled() || button.getParent() != latest || !active(latest)) return;
        button.setEnabled(false);
        boolean removed;
        try {
            removed = store.undo(set);
        } catch (SQLiteException failure) {
            button.setEnabled(true);
            Toast.makeText(this, R.string.set_undo_failed, Toast.LENGTH_LONG).show();
            return;
        }
        undoId = 0L;
        if (removed) setInput.restoreAfterUndo(set.weight());
        else Toast.makeText(this, R.string.set_changed, Toast.LENGTH_LONG).show();
        showLatest();
        refreshFeedbackActions();
    }

    private void showSetDialog(AlertDialog dialog) {
        if (setDialog != null) setDialog.dismiss();
        setDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (setDialog == dialog) setDialog = null;
        });
        dialog.show();
    }

    private void history() {
        if (latest == null || !active(latest)) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(R.string.history)
                .setPositiveButton(R.string.set_close, null);
        try (Cursor rows = store.history(exercise)) {
            List<WorkoutStore.SavedSet> sets = new ArrayList<>();
            while (rows.moveToNext()) sets.add(WorkoutStore.SavedSet.from(rows));
            if (sets.isEmpty()) builder.setMessage(R.string.no_sets);
            else builder.setAdapter(new SetRecordView.History(sets, this::editSet), null);
        } catch (SQLiteException failure) {
            builder.setMessage(R.string.set_read_failed)
                    .setNegativeButton(R.string.retry_set_record, (ignored, which) -> history());
        }
        showSetDialog(builder.create());
    }

    private void editSet(WorkoutStore.SavedSet set) {
        if (setDialog == null || !setDialog.isShowing() || !active(latest)) return;
        SetRecordView.Editor editor = new SetRecordView.Editor(this, set);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.set_edit_title)
                .setView(editor.view)
                .setNegativeButton(R.string.set_cancel, null)
                .setPositiveButton(R.string.set_save, null).create();
        showSetDialog(dialog);
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(v -> {
            if (dialog != setDialog || !dialog.isShowing() || !active(latest) || !save.isEnabled()) return;
            SetRecordView.Values values = editor.validated();
            if (values == null) return;
            save.setEnabled(false);
            boolean saved;
            try {
                saved = store.edit(set, values.weight(), values.reps(), values.partial());
            } catch (SQLiteException failure) {
                save.setEnabled(true);
                editor.writeFailed();
                return;
            }
            showLatest();
            refreshFeedbackActions();
            history();
            if (!saved) Toast.makeText(this, R.string.set_changed, Toast.LENGTH_LONG).show();
        });
    }
}
