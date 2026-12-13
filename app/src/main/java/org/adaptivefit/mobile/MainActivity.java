package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.math.BigDecimal;
import java.util.LinkedHashSet;

public final class MainActivity extends AppThemeActivity {
    private static final int REQUEST_CAMERA_SELECTION = 71;
    private static final int REQUEST_CATALOG = 72;
    private static final String SET_DRAFT = "setDraft", DRAFT_EXERCISE = "draftExercise";
    private static final String RECORDING_ENTRY = "recordingEntry";
    private static final String ACTIVE_EXERCISE = "activeExercise";
    private static final String CAMERA_PENDING = "cameraPending";
    private WorkoutStore store;
    private LinearLayout page;
    private String exercise;
    private LinearLayout feedbackActions;
    private LinearLayout latest;
    private AlertDialog discardDialog;
    private boolean openingCardio;
    private boolean awaitingCameraSelection;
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

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new WorkoutStore(this);
        defaultCoach = new DefaultCoach(this, store);
        if (state != null) {
            exercise = state.getString(ACTIVE_EXERCISE);
            cameraExercise = state.getBoolean("cameraExercise");
            awaitingCameraSelection = state.getBoolean(CAMERA_PENDING);
            draftExercise = state.getString(DRAFT_EXERCISE);
            tabDraft = state.getBundle(SET_DRAFT);
        } else if (!inWorkoutTab()) {
            exercise = getPreferences(MODE_PRIVATE).getString("exercise", null);
        }
        if (exercise == null) {
            choose();
        } else {
            openExerciseWithDraft();
        }
        if (inWorkoutTab()) TopLevelTabs.registerBack(this, this::backFromWorkout);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean wasInTab = inWorkoutTab();
        setIntent(intent);
        if (!wasInTab && inWorkoutTab()) TopLevelTabs.registerBack(this, this::backFromWorkout);
        if (TopLevelTabs.firstScreen(intent)) resetWorkoutTab();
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
        choose();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(ACTIVE_EXERCISE, exercise);
        state.putBoolean("cameraExercise", cameraExercise);
        state.putBoolean(CAMERA_PENDING, awaitingCameraSelection);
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
        defaultCoach.unbind();
        store.close();
        super.onDestroy();
    }

    private void page(int title) {
        defaultCoach.unbind();
        coachView = null;
        latest = null;
        setInput = null;
        displayedTarget = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setFillViewport(true);
        feedbackActions = null;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        TextView heading = Foundation.text(this, R.style.FitTitle, true);
        heading.setText(exercise == null ? getString(title) : exercise);
        page.addView(heading);
        TopLevelTabs.show(this, scroll, TopLevelTabs.Tab.WORKOUT, this::resetWorkoutTab);
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(v -> action.run());
        Foundation.add(page, button, R.dimen.space_small);
        return button;
    }

    private void coachingButton() {
        button(getString(R.string.coaching_title), () -> startActivity(new Intent(this, BodyProfileActivity.class)));
        button(getString(R.string.coach_settings_title),
                () -> startActivity(new Intent(this, CoachSettingsActivity.class)));
    }

    private void choose() {
        cameraExercise = false;
        exercise = null;
        if (!inWorkoutTab()) getPreferences(MODE_PRIVATE).edit().remove("exercise").apply();
        page(R.string.choose_exercise);
        try {
            for (ExerciseCatalog.Entry entry : store.catalogForScreen()) {
                if (!entry.hidden()) {
                    button(entry.name(), () -> selectExercise(entry.name())).setAllCaps(false);
                } else if (tabDraft != null && entry.name().equals(draftExercise)) {
                    Button resume = button(getString(R.string.catalog_resume_set, entry.name()),
                            () -> selectExercise(entry.name()));
                    resume.setAllCaps(false);
                    resume.setTag("catalog_resume_set");
                }
            }
        } catch (RuntimeException failure) {
            TextView error = Foundation.text(this, R.style.FitBody, false);
            error.setText(R.string.coaching_read_failed);
            page.addView(error);
            button(getString(R.string.feedback_retry), this::choose);
        }
        button(getString(R.string.camera_entry), () -> {
            if (awaitingCameraSelection) return;
            awaitingCameraSelection = true;
            startActivityForResult(new Intent(this, CameraSelectionActivity.class), REQUEST_CAMERA_SELECTION);
        });
        addFeedbackActions();
    }

    private void selectExercise(String name) {
        exercise = name;
        getPreferences(MODE_PRIVATE).edit().putString("exercise", name).apply();
        openExerciseWithDraft();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != REQUEST_CAMERA_SELECTION && request != REQUEST_CATALOG)
                || !awaitingCameraSelection) return;
        awaitingCameraSelection = false;
        if (exercise != null) return;
        if (request == REQUEST_CAMERA_SELECTION && result == CameraSelectionActivity.PICK && data != null) {
            awaitingCameraSelection = true;
            startActivityForResult(ExerciseCatalogActivity.forCamera(this,
                    data.getStringExtra(CameraSelectionActivity.SUGGESTION)), REQUEST_CATALOG);
            return;
        }
        if (request == REQUEST_CATALOG && result == ExerciseCatalogActivity.RETAKE) {
            awaitingCameraSelection = true;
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
        cameraExercise = true;
        selectExercise(name);
        if (request == REQUEST_CATALOG) {
            int outcome = data.getIntExtra(ExerciseCatalogActivity.OUTCOME, R.string.camera_selected);
            if (outcome != R.string.camera_created && outcome != R.string.camera_restored) {
                outcome = R.string.camera_selected;
            }
            TextView status = Foundation.text(this, R.style.FitBody, false);
            status.setTag("camera_outcome");
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            page.addView(status, 1);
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
        button(getString(R.string.start_sets), () -> {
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
            openExercise();
        });
    }

    private void openExercise() {
        openExercise(null);
    }

    private void openExercise(Bundle draft) {
        page(R.string.choose_exercise);
        button(getString(R.string.choose_exercise), this::choose);
        if (cameraExercise) {
            button(getString(R.string.alias_remember), () -> new ExerciseAliasDialogs(this).remember(exercise))
                    .setTag("alias_remember");
        }
        coachingButton();
        coachView = new DefaultCoachView(this, false);
        page.addView(coachView);
        displayedDay = LocalDate.now();
        try (Cursor plan = store.plan(exercise)) {
            if (!plan.moveToFirst()) {
                setup();
                addFeedbackActions();
                bindDefault();
                return;
            }
            fallbackWeight = new BigDecimal(plan.getString(0));
            fallbackReps = plan.getInt(1);
            latest = new LinearLayout(this);
            latest.setOrientation(LinearLayout.VERTICAL);
            latest.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            page.addView(latest);
            if (resumed) showLatest();
            button(getString(R.string.history), this::history);
            page.addView(new Space(this), new LinearLayout.LayoutParams(1, 0, 1));
            setInput = new SetInputView(this, fallbackWeight, fallbackReps,
                    choices(fallbackReps), (kg, reps, partial, result) -> {
                        try {
                            LocalDate today = LocalDate.now();
                            if (!today.equals(displayedDay)) {
                                bindDefault();
                                if (!today.equals(displayedDay)) {
                                    result.complete(false);
                                    return;
                                }
                            }
                            store.record(exercise, kg, reps, partial);
                        } catch (SQLiteException failure) {
                            result.complete(false);
                            return;
                        }
                        result.complete(true);
                        showLatest();
                        refreshFeedbackActions();
                    });
            Foundation.add(page, setInput, R.dimen.space_medium);
            if (draft != null) setInput.restoreDraft(draft);
            bindDefault();
        } catch (RuntimeException failure) {
            if (draft != null && setInput != null) {
                page.removeView(setInput);
                setInput = null;
            }
            button(getString(R.string.feedback_retry), this::openExerciseWithDraft);
            Toast.makeText(this, R.string.coaching_read_failed, Toast.LENGTH_LONG).show();
        }
        addFeedbackActions();
    }

    @Override protected void onResume() {
        super.onResume();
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
        Foundation.add(page, feedbackActions, R.dimen.space_medium);
        refreshFeedbackActions();
    }

    private void action(String tag, int title, Runnable handler) {
        Button button = new Button(this);
        button.setTag(tag);
        button.setText(title);
        button.setOnClickListener(v -> handler.run());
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
        action("daily_entry", exercise == null ? R.string.daily_coach_title : R.string.default_coach_change, () -> startActivity(
                new Intent(this, DailyCoachActivity.class).putExtra("exercise", exercise)));
        action("feedback_period", R.string.feedback_period, () -> startActivity(feedback("period")));
        WorkoutTabStatus status;
        try {
            status = WorkoutTabStatus.read(this);
        } catch (RuntimeException failure) {
            cardioReadError();
            return;
        }
        if (status.cardioError()) {
            cardioReadError();
        } else {
            if (writeFailed) {
                if (!Objects.equals(expected, status.draft())) cardioMessage(R.string.cardio_draft_changed);
                else if (expected != null && expected.protectedInput()) cardioMessage(R.string.cardio_discard_failed);
                else cardioMessage(R.string.cardio_create_failed);
            }
            cardioActions(status);
        }
        long open = status.openWeight();
        if (open != 0) action("feedback_finish_weight", R.string.feedback_finish_weight,
                () -> startActivity(feedback("weight").putExtra("id", open)));
        latestReceipt("weight", R.string.feedback_latest_weight, status.weightReceipt());
        latestReceipt("cardio", R.string.feedback_latest_cardio, status.cardioReceipt());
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
            cardioButton("feedback_new_cardio", getString(R.string.feedback_new_cardio),
                    () -> createCardio(draft, false));
        } else if (!draft.protectedInput()) {
            cardioButton(exercise == null ? "feedback_new_cardio" : "feedback_resume_cardio",
                    getString(R.string.feedback_new_cardio), () -> openCardio(draft.key()));
        } else {
            String summary = cardioSummary(status);
            cardioButton("feedback_resume_cardio", getString(R.string.feedback_resume_cardio, summary),
                    () -> openCardio(draft.key()));
            cardioButton("feedback_new_cardio", getString(R.string.cardio_start_over),
                    () -> confirmDiscard(draft, summary));
        }
    }

    private String cardioSummary(WorkoutTabStatus status) {
        WorkoutStore.CardioDraft draft = status.draft();
        String duration = getString(R.string.cardio_duration, draft.minutes());
        if (draft.type() == null) return duration;
        int index = 0;
        while (status.types().get(index).id() != draft.type()) index++;
        String name = FeedbackActivity.cardioTypeLabels(this, status.types()).get(index + 1);
        return draft.minutes().isEmpty() ? name : getString(R.string.cardio_summary, name, duration);
    }

    private void cardioButton(String tag, String label, Runnable handler) {
        Button button = new Button(this);
        button.setTag(tag);
        button.setAllCaps(false);
        button.setSingleLine(false);
        button.setEllipsize(null);
        button.setText(label);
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
        return getString(R.string.past_workout, day);
    }

    private void showLatest() {
        if (latest == null) return;
        latest.removeAllViews();
        try (Cursor rows = store.latest(exercise)) {
            if (!rows.moveToFirst()) return;
            int sets = rows.getInt(3);
            String status = sets > 0 ? getString(R.string.saved, sets) : pastWorkout(rows.getLong(4));
            latest.addView(new SetRecordView(this, status,
                    new BigDecimal(rows.getString(0)), rows.getInt(1), rows.getInt(2)));
        } catch (SQLiteException failure) {
            Button retry = new Button(this);
            retry.setText(R.string.retry_set_record);
            retry.setOnClickListener(v -> showLatest());
            latest.addView(retry);
        }
    }

    private void history() {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(R.string.history);
        try (Cursor rows = store.history(exercise)) {
            String[] entries = new String[rows.getCount()];
            while (rows.moveToNext()) {
                int reps = rows.getInt(1), partial = rows.getInt(2);
                String workout = rows.getInt(4) == 1 ? getString(R.string.current_workout)
                        : pastWorkout(rows.getLong(3));
                String entry = workout + "\n" + getString(R.string.result, rows.getString(0), reps);
                if (partial > 0) entry += "\n" + getString(R.string.mixed, reps - partial, partial);
                entries[rows.getPosition()] = entry;
            }
            if (entries.length == 0) dialog.setMessage(R.string.no_sets);
            else dialog.setItems(entries, null);
        } catch (SQLiteException failure) {
            dialog.setMessage(R.string.coaching_read_failed)
                    .setNegativeButton(R.string.retry_set_record, (ignored, which) -> history());
        }
        dialog.setPositiveButton(android.R.string.ok, null).show();
    }
}
