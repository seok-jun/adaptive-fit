package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.contentcapture.ContentCaptureManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.NutritionGoal.Purpose;
import org.adaptivefit.mobile.NutritionGoalStore.Status;

public final class NutritionGoalActivity extends AppThemeActivity {
    private static final String DATE = "nutritionGoalDate";
    private static final Executor JOBS = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] PURPOSE_IDS = {R.id.nutrition_goal_loss, R.id.nutrition_goal_maintenance,
            R.id.nutrition_goal_muscle, R.id.nutrition_goal_fitness};
    private static final int[] PURPOSE_LABELS = {R.string.nutrition_goal_loss, R.string.nutrition_goal_maintenance,
            R.string.nutrition_goal_muscle, R.string.nutrition_goal_fitness};

    record TargetField(Nutrient nutrient, int label, int editorLabel, int fieldId, String unit) {}

    static final List<TargetField> FIELDS = List.of(
            new TargetField(Nutrient.CALORIES, R.string.meal_nutrition_calories,
                    R.string.nutrition_goal_calories, R.id.nutrition_goal_calories, "kcal"),
            new TargetField(Nutrient.CARBOHYDRATE, R.string.meal_nutrition_carbohydrate,
                    R.string.nutrition_goal_carbohydrate, R.id.nutrition_goal_carbohydrate, "g"),
            new TargetField(Nutrient.PROTEIN, R.string.meal_nutrition_protein,
                    R.string.nutrition_goal_protein, R.id.nutrition_goal_protein, "g"),
            new TargetField(Nutrient.FAT, R.string.meal_nutrition_fat,
                    R.string.nutrition_goal_fat, R.id.nutrition_goal_fat, "g"));

    // Keep in-progress edits and a submitted operation in memory across Activity recreation.
    private static final class Editor {
        LocalDate day;
        int choice = View.NO_ID;
        final String[] amounts = {"", "", "", ""};
        boolean reading;
        boolean unreadable;
        boolean saving;
        boolean saved;
        int message;
        NutritionGoalActivity owner;
    }

    private Editor editor;
    private final EditText[] amounts = new EditText[FIELDS.size()];
    private RadioGroup purposes;
    private Button date;
    private Button save;
    private Button clear;
    private Button cancel;
    private Button retry;
    private TextView status;
    private AlertDialog dialog;

    static Intent forDay(Context context, LocalDate day) {
        return new Intent(context, NutritionGoalActivity.class).putExtra(DATE, day.toEpochDay());
    }

    static int purposeLabel(Purpose purpose) {
        return PURPOSE_LABELS[purpose.ordinal()];
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentCaptureManager capture = getSystemService(ContentCaptureManager.class);
            if (capture != null) capture.setContentCaptureEnabled(false);
        }
        Object retained = getLastNonConfigurationInstance();
        editor = retained instanceof Editor existing ? existing : new Editor();
        if (editor.saved) {
            finish();
            return;
        }
        LocalDate today = LocalDate.now();
        if (retained == null) {
            long requested = state == null ? getIntent().getLongExtra(DATE, today.toEpochDay())
                    : state.getLong(DATE, today.toEpochDay());
            editor.day = LocalDate.ofEpochDay(requested);
            if (editor.day.isBefore(today)) editor.day = today;
        }
        editor.owner = this;
        buildForm();
        TopLevelTabs.registerBack(this, this::cancel);
        if (retained == null) load();
        else updateControls();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(DATE, editor.day.toEpochDay());
    }

    @Override public Object onRetainNonConfigurationInstance() {
        if (purposes != null) captureForm();
        return editor;
    }

    @Override protected void onPause() {
        if (dialog != null) dialog.dismiss();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (editor.owner == this) editor.owner = null;
        super.onDestroy();
    }

    @SuppressLint("GestureBackNavigation") // API 33+ uses the registered callback.
    @Override public void onBackPressed() {
        cancel();
    }

    private void cancel() {
        if (!editor.saving) finish();
    }

    private void buildForm() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setSaveEnabled(false);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        page.addView(text(R.style.FitTitle, R.string.nutrition_goal_manage, true));

        date = action(page, R.id.nutrition_goal_date, R.string.nutrition_goal_date, false, this::pickDate);
        EntryStyle.link(date, R.drawable.entry_calendar);
        Foundation.add(page, text(R.style.FitHeading, R.string.nutrition_goal_purpose, true), R.dimen.space_medium);
        purposes = new RadioGroup(this);
        purposes.setOrientation(LinearLayout.VERTICAL);
        for (Purpose purpose : Purpose.values()) {
            RadioButton choice = new RadioButton(this);
            choice.setId(PURPOSE_IDS[purpose.ordinal()]);
            choice.setText(purposeLabel(purpose));
            choice.setMinHeight(Foundation.size(this, R.dimen.touch));
            Foundation.koreanLines(choice);
            purposes.addView(choice);
        }
        page.addView(purposes);
        Foundation.add(page, text(R.style.FitBody, R.string.nutrition_goal_optional, false), R.dimen.space_small);
        for (int i = 0; i < amounts.length; i++) {
            TargetField target = FIELDS.get(i);
            TextView label = text(R.style.FitLabel, target.editorLabel(), false);
            label.setLabelFor(target.fieldId());
            Foundation.add(page, label, R.dimen.space_small);
            EditText field = new EditText(this);
            field.setId(target.fieldId());
            field.setSingleLine(true);
            // Keep the entire pasted value for validation while requesting a numeric keyboard.
            field.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    | (i == amounts.length - 1 ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT));
            field.setSaveEnabled(false);
            field.setMinHeight(Foundation.size(this, R.dimen.touch));
            amounts[i] = field;
            page.addView(field);
        }

        status = text(R.style.FitBody, 0, false);
        status.setId(R.id.nutrition_goal_editor_status);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(page, status, R.dimen.space_small);
        retry = action(page, R.id.nutrition_goal_retry, R.string.nutrition_goal_retry, false, this::load);
        save = action(page, R.id.nutrition_goal_save, R.string.nutrition_goal_save, true, this::prepareSave);
        clear = action(page, R.id.nutrition_goal_clear, R.string.nutrition_goal_clear, false, () -> confirm(null));
        cancel = action(page, R.id.nutrition_goal_cancel, android.R.string.cancel, false, this::cancel);
        EntryStyle.quiet(clear);
        EntryStyle.quiet(cancel);
        EntryStyle.hideWhenEmpty(status);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
        restoreForm();
    }

    private void captureForm() {
        editor.choice = purposes.getCheckedRadioButtonId();
        for (int i = 0; i < amounts.length; i++) editor.amounts[i] = amounts[i].getText().toString();
    }

    private void restoreForm() {
        purposes.check(editor.choice);
        for (int i = 0; i < amounts.length; i++) amounts[i].setText(editor.amounts[i]);
    }

    private void load() {
        Editor target = editor;
        if (target.reading || target.saving) return;
        target.reading = true;
        target.message = R.string.nutrition_goal_loading;
        updateControls();
        Context context = getApplicationContext();
        LocalDate day = target.day;
        JOBS.execute(() -> {
            var result = NutritionGoalStore.readForDay(context, day);
            MAIN.post(() -> {
                target.reading = false;
                target.unreadable = result.status() == Status.UNREADABLE;
                target.message = target.unreadable ? R.string.nutrition_goal_unreadable : 0;
                if (result.status() == Status.ACTIVE) {
                    NutritionGoal goal = result.goal();
                    target.choice = PURPOSE_IDS[goal.purpose().ordinal()];
                    for (int i = 0; i < target.amounts.length; i++) {
                        BigDecimal value = goal.amount(FIELDS.get(i).nutrient());
                        target.amounts[i] = value == null ? "" : value.toPlainString();
                    }
                }
                if (target.owner != null) {
                    target.owner.restoreForm();
                    target.owner.updateControls();
                }
            });
        });
    }

    private void pickDate() {
        if (dialog != null || editor.saving || editor.reading) return;
        LocalDate today = LocalDate.now();
        LocalDate initial = editor.day.isBefore(today) ? today : editor.day;
        DatePickerDialog picker = new DatePickerDialog(this, (view, year, month, day) -> {
            LocalDate chosen = LocalDate.of(year, month + 1, day);
            if (chosen.isBefore(LocalDate.now())) {
                editor.message = R.string.nutrition_goal_date_changed;
            } else {
                editor.day = chosen;
                if (editor.unreadable) load();
                else editor.message = 0;
            }
            updateControls();
        }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        picker.getDatePicker().setMinDate(today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
        show(picker);
    }

    private void prepareSave() {
        if (!save.isEnabled() || dialog != null) return;
        captureForm();
        Purpose purpose = null;
        for (Purpose option : Purpose.values()) {
            if (PURPOSE_IDS[option.ordinal()] == editor.choice) purpose = option;
        }
        if (purpose == null) {
            editor.message = R.string.nutrition_goal_select_purpose;
            updateControls();
            return;
        }
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        BigDecimal[] values = new BigDecimal[amounts.length];
        boolean hasAmount = false;
        for (int i = 0; i < amounts.length; i++) {
            try {
                values[i] = NutritionGoal.parseOptional(editor.amounts[i], locale);
                hasAmount |= values[i] != null;
            } catch (IllegalArgumentException invalid) {
                amounts[i].requestFocus();
                amounts[i].setError(getString(R.string.nutrition_goal_invalid));
                editor.message = R.string.nutrition_goal_invalid;
                updateControls();
                return;
            }
        }
        if (!hasAmount) {
            editor.message = R.string.nutrition_goal_need_amount;
            updateControls();
            return;
        }
        confirm(new NutritionGoal(purpose, values[0], values[1], values[2], values[3]));
    }

    private void confirm(NutritionGoal goal) {
        if (dialog != null || editor.saving || editor.reading || editor.unreadable) return;
        LocalDate day = editor.day;
        boolean clearing = goal == null;
        show(new AlertDialog.Builder(this)
                .setTitle(clearing ? R.string.nutrition_goal_clear : R.string.nutrition_goal_save)
                .setMessage(getString(clearing ? R.string.nutrition_goal_confirm_clear
                        : R.string.nutrition_goal_confirm_save, day.toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(clearing ? R.string.nutrition_goal_clear : R.string.nutrition_goal_save,
                        (ignored, button) -> submit(day, goal))
                .create());
    }

    private void submit(LocalDate day, NutritionGoal goal) {
        Editor target = editor;
        if (target.saving) return;
        captureForm();
        target.saving = true;
        target.message = R.string.nutrition_goal_saving;
        updateControls();
        Context context = getApplicationContext();
        JOBS.execute(() -> {
            var result = goal == null ? NutritionGoalStore.clear(context, day) : NutritionGoalStore.write(context, day, goal);
            MAIN.post(() -> {
                target.saving = false;
                target.saved = result == NutritionGoalStore.SaveResult.SAVED;
                target.message = switch (result) {
                    case SAVED -> 0;
                    case DATE_CHANGED -> R.string.nutrition_goal_date_changed;
                    case FAILED -> R.string.nutrition_goal_save_failed;
                };
                if (target.owner != null) {
                    if (target.saved) target.owner.finish();
                    else target.owner.updateControls();
                }
            });
        });
    }

    private void updateControls() {
        boolean editable = !editor.reading && !editor.saving && !editor.unreadable;
        date.setText(getString(R.string.nutrition_goal_date, editor.day.toString()));
        date.setEnabled(!editor.reading && !editor.saving);
        for (int i = 0; i < purposes.getChildCount(); i++) purposes.getChildAt(i).setEnabled(editable);
        for (EditText amount : amounts) amount.setEnabled(editable);
        save.setEnabled(editable);
        clear.setEnabled(editable);
        cancel.setEnabled(!editor.saving);
        retry.setVisibility(editor.unreadable && !editor.reading ? View.VISIBLE : View.GONE);
        if (editor.message != 0) status.setText(editor.message);
        status.setVisibility(editor.message == 0 ? View.GONE : View.VISIBLE);
    }

    private void show(AlertDialog next) {
        dialog = next;
        next.setOnDismissListener(closed -> { if (dialog == next) dialog = null; });
        next.show();
    }

    private TextView text(int style, int message, boolean heading) {
        TextView view = Foundation.text(this, style, heading);
        if (message != 0) view.setText(message);
        return view;
    }

    private Button action(LinearLayout page, int id, int message, boolean primary, Runnable click) {
        Button button = new Button(this);
        button.setId(id);
        button.setText(message);
        Foundation.koreanLines(button);
        Foundation.setAction(button, primary, R.style.FitLabel, R.dimen.touch);
        button.setOnClickListener(view -> click.run());
        Foundation.add(page, button, R.dimen.space_small);
        return button;
    }
}
