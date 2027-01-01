package org.adaptivefit.mobile;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.os.Build;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.contentcapture.ContentCaptureManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.DailyEnergyExpenditure.UnavailableReason;
import org.adaptivefit.mobile.DailyEnergyExpenditure.WorkoutReference;
import org.adaptivefit.mobile.EnergyEstimateSettingsStore.Settings;
import org.adaptivefit.mobile.EnergyEstimateSettingsStore.SaveResult;
import org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel;
import org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup;

public final class EnergyExpenditureActivity extends AppThemeActivity {
    private static final String SELECTED_DAY = "energyDay";
    private static final int[] GROUP_LABELS = {R.string.energy_male, R.string.energy_female};
    private static final int[] LEVEL_LABELS = {
            R.string.energy_inactive, R.string.energy_low_active, R.string.energy_active, R.string.energy_very_active
    };

    // A submitted save stays ahead of reads from a replacement Activity.
    static final Executor JOBS = Executors.newSingleThreadExecutor();
    private LocalDate selected;
    private int readRequest;
    private int editorRequest;
    private Button dateButton;
    private Button settingsButton;
    private Button bodyButton;
    private TextView resultText;
    private TextView basis;
    private TextView workoutText;
    private TextView status;
    private AlertDialog editor;
    private DatePickerDialog picker;
    private boolean writing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentCaptureManager capture = getSystemService(ContentCaptureManager.class);
            if (capture != null) capture.setContentCaptureEnabled(false);
        }
        LocalDate today = LocalDate.now();
        selected = state != null && state.containsKey(SELECTED_DAY)
                ? LocalDate.ofEpochDay(state.getLong(SELECTED_DAY)) : today;

        ScrollView scroll = privateScroll();
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout page = column();
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        page.addView(text(R.style.FitTitle, R.string.energy_title, true));

        dateButton = action(R.id.energy_date, R.string.energy_date, false, this::pickDate);
        EntryStyle.link(dateButton, R.drawable.entry_calendar);
        Foundation.add(page, dateButton, R.dimen.space_small);

        LinearLayout estimate = column();
        Foundation.card(estimate);
        estimate.addView(text(R.style.FitHeading, R.string.energy_expected, true));
        resultText = text(R.style.FitTitle, R.string.energy_loading, false);
        resultText.setId(R.id.energy_result);
        resultText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(estimate, resultText, R.dimen.space_small);
        basis = text(R.style.FitLabel, 0, false);
        basis.setId(R.id.energy_basis);
        Foundation.add(estimate, basis, R.dimen.space_small);
        Foundation.add(estimate, text(R.style.FitLabel, R.string.energy_uncertainty, false),
                R.dimen.space_small);
        settingsButton = action(R.id.energy_open_settings, R.string.energy_open_settings, true, this::openEditor);
        Foundation.add(estimate, settingsButton, R.dimen.space_medium);
        bodyButton = action(R.id.energy_open_body, R.string.energy_open_body, false,
                () -> startActivity(new Intent(this, BodyProfileActivity.class)));
        Foundation.add(estimate, bodyButton, R.dimen.space_small);
        bodyButton.setVisibility(View.GONE);
        status = text(R.style.FitBody, 0, false);
        status.setId(R.id.energy_status);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        Foundation.add(estimate, status, R.dimen.space_small);
        Foundation.add(page, estimate, R.dimen.space_medium);

        LinearLayout workout = column();
        Foundation.card(workout);
        workout.addView(text(R.style.FitHeading, R.string.energy_workout, true));
        workoutText = text(R.style.FitBody, R.string.energy_loading, false);
        workoutText.setId(R.id.energy_workout_result);
        Foundation.add(workout, workoutText, R.dimen.space_small);
        Foundation.add(workout, text(R.style.FitLabel, R.string.energy_workout_explanation, false),
                R.dimen.space_small);
        Foundation.add(page, workout, R.dimen.space_medium);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    @Override protected void onResume() {
        super.onResume();
        settingsButton.setEnabled(!writing);
        refresh();
    }

    @Override protected void onPause() {
        readRequest++;
        editorRequest++;
        if (editor != null) editor.dismiss();
        if (picker != null) picker.dismiss();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(SELECTED_DAY, selected.toEpochDay());
    }

    private void pickDate() {
        DatePickerDialog dialog = new DatePickerDialog(this, (view, year, month, day) -> {
            LocalDate chosen = LocalDate.of(year, month + 1, day);
            if (!chosen.isAfter(LocalDate.now())) {
                selected = chosen;
                showStatus(0);
                refresh();
            }
        }, selected.getYear(), selected.getMonthValue() - 1, selected.getDayOfMonth());
        picker = dialog;
        dialog.setOnDismissListener(closed -> { if (picker == dialog) picker = null; });
        dialog.getDatePicker().setMaxDate(LocalDate.now().atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli());
        dialog.show();
    }

    private void refresh() {
        LocalDate today = LocalDate.now();
        if (selected.isAfter(today)) selected = today;
        LocalDate day = selected;
        ZoneId zone = ZoneId.systemDefault();
        dateButton.setText(getString(R.string.energy_date_selection, day.toString()));
        resultText.setText(R.string.energy_loading);
        basis.setVisibility(View.GONE);
        workoutText.setText(R.string.energy_loading);
        bodyButton.setVisibility(View.GONE);
        int reading = ++readRequest;
        JOBS.execute(() -> {
            Result value = DailyEnergyExpenditure.estimate(getApplicationContext(), day);
            WorkoutReference workout = DailyEnergyExpenditure.workoutReference(getApplicationContext(), day, zone);
            runOnUiThread(() -> {
                if (reading == readRequest) render(value, workout);
            });
        });
    }

    private void render(Result value, WorkoutReference workout) {
        UnavailableReason reason = value.unavailableReason();
        if (reason == null) {
            resultText.setText(getString(R.string.energy_kcal, value.roundedKcal().toPlainString()));
            basis.setText(getString(R.string.energy_basis, value.effectiveDay().toString(),
                    value.weightMeasuredDay().toString(), BodyRecords.formatNumber(value.currentHeightCm())));
            basis.setVisibility(View.VISIBLE);
        } else {
            resultText.setText(reasonMessage(reason));
            bodyButton.setVisibility(switch (reason) {
                case BODY_UNREADABLE, HEIGHT_MISSING, WEIGHT_MISSING, HEIGHT_AND_WEIGHT_MISSING -> View.VISIBLE;
                default -> View.GONE;
            });
        }

        workoutText.setText(workoutMessage(this, workout));
    }

    static String workoutMessage(Context context, WorkoutReference workout) {
        return switch (workout.status()) {
            case AVAILABLE -> context.getString(R.string.energy_workout_count, workout.sets(), workout.completedCardioMinutes());
            case NO_RECORDS -> context.getString(R.string.energy_workout_empty);
            case CARDIO_UNAVAILABLE -> context.getString(R.string.energy_workout_legacy, workout.sets());
            case READ_FAILED -> context.getString(R.string.energy_workout_unreadable);
        };
    }

    static int reasonMessage(UnavailableReason reason) {
        return switch (reason) {
            case FUTURE_DATE -> R.string.energy_future;
            case SETTINGS_MISSING -> R.string.energy_missing_settings;
            case SETTINGS_UNREADABLE -> R.string.energy_unreadable_settings;
            case NOT_APPLICABLE -> R.string.energy_not_applicable;
            case AGE_MISSING -> R.string.energy_missing_age;
            case GROUP_MISSING -> R.string.energy_missing_group;
            case LEVEL_MISSING -> R.string.energy_missing_level;
            case BODY_UNREADABLE -> R.string.energy_body_unreadable;
            case HEIGHT_MISSING -> R.string.energy_missing_height;
            case WEIGHT_MISSING -> R.string.energy_missing_weight;
            case HEIGHT_AND_WEIGHT_MISSING -> R.string.energy_missing_body;
            case ESTIMATE_OUT_OF_RANGE -> R.string.energy_invalid_estimate;
        };
    }

    private void openEditor() {
        LocalDate day = LocalDate.now();
        showStatus(0);
        settingsButton.setEnabled(false);
        int opening = ++editorRequest;
        JOBS.execute(() -> {
            Settings current;
            try {
                var entry = EnergyEstimateSettingsStore.read(getApplicationContext(), day);
                current = entry == null ? Settings.NOT_APPLICABLE : entry.settings();
            } catch (RuntimeException failure) {
                current = null;
            }
            Settings initial = current;
            runOnUiThread(() -> {
                if (opening != editorRequest) return;
                settingsButton.setEnabled(true);
                if (initial == null) showStatus(R.string.energy_unreadable_settings);
                else showEditor(day, initial);
            });
        });
    }

    private void showEditor(LocalDate day, Settings initial) {
        ScrollView scroll = privateScroll();
        LinearLayout form = column();
        form.setFocusableInTouchMode(true);
        Foundation.pad(form, R.dimen.space_medium);
        scroll.addView(form);
        TextView effective = text(R.style.FitBody, 0, false);
        effective.setText(getString(R.string.energy_effective, day.toString()));
        form.addView(effective);
        Foundation.add(form, text(R.style.FitBody, R.string.energy_optional, false), R.dimen.space_small);

        CheckBox applicable = new CheckBox(this);
        applicable.setId(R.id.energy_adult);
        applicable.setText(R.string.energy_applicability);
        applicable.setChecked(initial.applicable());
        Foundation.koreanLines(applicable);
        applicable.setMinHeight(Foundation.size(this, R.dimen.touch));
        Foundation.add(form, applicable, R.dimen.space_medium);

        EditText age = new EditText(this);
        age.setId(R.id.energy_age);
        age.setHint(R.string.energy_age);
        age.setSingleLine(true);
        // Keep pasted text intact so malformed ages can be rejected instead of silently filtered.
        age.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        age.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        age.setSaveEnabled(false);
        if (initial.age() != null) age.setText(initial.age().toString());
        Foundation.add(form, age, R.dimen.space_small);

        Foundation.add(form, text(R.style.FitHeading, R.string.energy_group, true), R.dimen.space_medium);
        RadioGroup groups = options(R.id.energy_group_options, GROUP_LABELS, initial.group());
        form.addView(groups);
        Foundation.add(form, text(R.style.FitHeading, R.string.energy_level, true), R.dimen.space_medium);
        Foundation.add(form, text(R.style.FitBody, R.string.energy_level_help, false), R.dimen.space_small);
        RadioGroup levels = options(R.id.energy_level_options, LEVEL_LABELS, initial.level());
        form.addView(levels);

        TextView error = text(R.style.FitBody, 0, false);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(form, error, R.dimen.space_small);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.energy_open_settings)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.energy_save, null)
                .create();
        editor = dialog;
        dialog.setOnDismissListener(closed -> { if (editor == dialog) editor = null; });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            Settings next;
            try {
                next = Settings.fromInput(applicable.isChecked(), age.getText().toString(),
                        option(groups, EquationGroup.values()), option(levels, ActivityLevel.values()));
            } catch (IllegalArgumentException invalid) {
                age.setError(getString(R.string.energy_invalid_age));
                return;
            }
            error.setVisibility(View.GONE);
            save(day, next, dialog, error);
        });
    }

    private void save(LocalDate day, Settings next, AlertDialog dialog, TextView error) {
        if (writing) return;
        writing = true;
        readRequest++;
        dialog.setCancelable(false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        settingsButton.setEnabled(false);
        int saving = editorRequest;
        JOBS.execute(() -> {
            SaveResult result = EnergyEstimateSettingsStore.save(getApplicationContext(), day, next);
            runOnUiThread(() -> {
                writing = false;
                if (isDestroyed()) return;
                settingsButton.setEnabled(true);
                if (saving != editorRequest) return;
                if (result == SaveResult.FAILED) {
                    dialog.setCancelable(true);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                    error.setText(R.string.energy_save_failed);
                    error.setVisibility(View.VISIBLE);
                } else {
                    dialog.dismiss();
                    showStatus(result == SaveResult.SAVED ? R.string.energy_saved : R.string.energy_date_changed);
                    refresh();
                }
            });
        });
    }

    private RadioGroup options(int id, int[] labels, Enum<?> current) {
        RadioGroup options = new RadioGroup(this);
        options.setId(id);
        options.setOrientation(LinearLayout.VERTICAL);
        for (int label : labels) options.addView(choice(label));
        options.addView(choice(R.string.energy_no_option));
        int selectedOption = current == null ? labels.length : current.ordinal();
        options.check(options.getChildAt(selectedOption).getId());
        return options;
    }

    private RadioButton choice(int label) {
        RadioButton choice = new RadioButton(this);
        choice.setId(View.generateViewId());
        choice.setText(label);
        choice.setMinHeight(Foundation.size(this, R.dimen.touch));
        Foundation.koreanLines(choice);
        return choice;
    }

    private static <T> T option(RadioGroup group, T[] values) {
        int checked = group.getCheckedRadioButtonId();
        for (int i = 0; i < values.length; i++) {
            if (group.getChildAt(i).getId() == checked) return values[i];
        }
        return null;
    }

    private void showStatus(int message) {
        status.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        if (message != 0) status.setText(message);
    }

    private ScrollView privateScroll() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setSaveEnabled(false);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        return scroll;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private TextView text(int style, int message, boolean heading) {
        TextView view = Foundation.text(this, style, heading);
        if (message != 0) view.setText(message);
        return view;
    }

    private Button action(int id, int label, boolean primary, Runnable onClick) {
        Button button = new Button(this);
        button.setId(id);
        button.setText(label);
        Foundation.koreanLines(button);
        Foundation.setAction(button, primary, R.style.FitBody, R.dimen.touch);
        button.setOnClickListener(view -> onClick.run());
        return button;
    }
}
