package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.math.BigDecimal;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.Map;

import static org.adaptivefit.mobile.BodyProfileInput.Field;

public final class BodyProfileActivity extends Activity {
    private record Draft(LocalDate selected, Map<Field, String> dirty) {}

    private record Editor(LinearLayout group, EditText input, TextView confirmed, TextView status, int label) {}

    private record DeleteConfirmation(LocalDate day, AlertDialog dialog) {}

    private final Map<Field, Editor> editors = new EnumMap<>(Field.class);
    private final Map<Field, String> dirty = new EnumMap<>(Field.class);
    private final BroadcastReceiver dateChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!LocalDate.now().equals(today)) refresh();
        }
    };
    private CoachingStore records;
    private CoachingStore.Profile profile;
    private LocalDate selected;
    private LocalDate baseline;
    private LocalDate today;
    private LocalDate failedDeletion;
    private DeleteConfirmation deleteConfirmation;
    private boolean readFailed;
    private boolean loadingInput;
    private ScrollView scroll;
    private LinearLayout column;
    private LinearLayout history;
    private Button selectedButton;
    private Button baselineButton;
    private Button retry;
    private RadioGroup goals;
    private TextView goalStatus;
    private TextView comparison;
    private TextView readStatus;
    private TextView historyStatus;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        records = new CoachingStore(this);
        today = LocalDate.now();
        selected = restoreDate(state, "selected", today);
        baseline = restoreDate(state, "baseline", today.minusDays(1));
        if (getLastNonConfigurationInstance() instanceof Draft draft) {
            draft.dirty().forEach((field, raw) -> {
                if (!field.dated || selected.equals(draft.selected())) dirty.put(field, raw);
            });
        }

        scroll = new ScrollView(this);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        column = vertical();
        column.setFocusableInTouchMode(true);
        Foundation.pad(column, R.dimen.page_margin);
        scroll.addView(column);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
        label(column, R.string.my_personal, true).setId(R.id.profile_heading);
        readStatus = status(column);
        retry = button(column, R.string.profile_retry, this::refresh);
        label(column, R.string.coaching_goal, true);
        goals = new RadioGroup(this);
        goals.setOrientation(RadioGroup.VERTICAL);
        goals.setSaveEnabled(false);
        column.addView(goals);
        addGoal(CoachingStore.LOSS, R.string.goal_loss);
        addGoal(CoachingStore.GROWTH, R.string.goal_growth);
        addGoal(CoachingStore.MAINTAIN, R.string.goal_maintain);
        goalStatus = status(column);

        label(column, R.string.profile_daily, true);
        selectedButton = button(column, R.string.record_date, () -> pickDate(true));
        selectedButton.setId(R.id.profile_selected);
        addEditor(Field.WEIGHT, R.id.profile_weight, R.string.body_kg, R.string.save_body_weight);
        addEditor(Field.FAT, R.id.profile_fat, R.string.profile_fat, R.string.profile_save_fat);
        addEditor(Field.MUSCLE, R.id.profile_muscle, R.string.profile_muscle, R.string.profile_save_muscle);

        label(column, R.string.compare_dates, true);
        baselineButton = button(column, R.string.reference_date, () -> pickDate(false));
        baselineButton.setId(R.id.profile_baseline);
        comparison = status(column);
        comparison.setId(R.id.profile_comparison);

        label(column, R.string.profile_scalars, true);
        addEditor(Field.HEIGHT, R.id.profile_height, R.string.profile_height, R.string.profile_save_height);
        addEditor(Field.GOAL, R.id.profile_goal_weight, R.string.profile_goal_weight, R.string.profile_save_goal_weight);

        label(column, R.string.profile_history, true);
        historyStatus = status(column);
        history = vertical();
        history.setId(R.id.profile_records);
        column.addView(history);
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter changes = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        changes.addAction(Intent.ACTION_TIME_CHANGED);
        changes.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(dateChanges, changes, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(dateChanges, changes);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onStop() {
        dismissDeleteConfirmation();
        unregisterReceiver(dateChanges);
        super.onStop();
    }

    private void refresh() {
        today = LocalDate.now();
        if (deleteConfirmation != null && !deleteConfirmation.day().isAfter(today)) {
            dismissDeleteConfirmation();
        }
        if (failedDeletion != null && !failedDeletion.isAfter(today)) {
            failedDeletion = null;
            historyStatus.setText(R.string.profile_delete_unavailable);
        }
        try {
            profile = CoachingStore.readProfile(this);
            readFailed = false;
        } catch (RuntimeException failure) {
            readFailed = true;
        }
        boolean retryNeeded = readFailed || profile.legacyError();
        readStatus.setText(retryNeeded ? getString(R.string.coaching_read_failed) : null);
        readStatus.setVisibility(retryNeeded ? View.VISIBLE : View.GONE);
        retry.setVisibility(retryNeeded ? View.VISIBLE : View.GONE);
        showGoal();
        if (profile != null && profile.goalError()) goalStatus.setText(R.string.coaching_read_failed);
        selectedButton.setText(getString(R.string.record_date, date(selected)));
        baselineButton.setText(getString(R.string.reference_date, date(baseline)));
        boolean future = selected.isAfter(today);
        editors.get(Field.FAT).group().setVisibility(future ? View.GONE : View.VISIBLE);
        editors.get(Field.MUSCLE).group().setVisibility(future ? View.GONE : View.VISIBLE);
        loadingInput = true;
        try {
            editors.forEach((field, editor) -> {
                CoachingStore.ProfileValue value = value(field, selected);
                String raw = dirty.getOrDefault(field, value.number() == null ? "" : value.number().toPlainString());
                if (!raw.contentEquals(editor.input().getText())) editor.input().setText(raw);
                editor.confirmed().setText(getString(R.string.profile_current,
                        value.error() ? getString(R.string.coaching_read_failed)
                                : value.number() == null ? getString(R.string.unmeasured) : value.number().toPlainString()));
            });
        } finally {
            loadingInput = false;
        }
        showComparison();
        showHistory();
    }

    private void addGoal(String key, int title) {
        RadioButton option = new RadioButton(this);
        option.setId(View.generateViewId());
        option.setTag(key);
        option.setText(title);
        option.setMinHeight(Foundation.size(this, R.dimen.touch));
        option.setSaveEnabled(false);
        goals.addView(option);
        option.setOnClickListener(view -> {
            try {
                if (readFailed || (profile.legacyError() && profile.goalError())) {
                    throw new IllegalStateException("Goal read failed");
                }
                if (!key.equals(profile.goal())) records.saveGoal(key);
            } catch (RuntimeException failure) {
                showGoal();
                goalStatus.setText(R.string.coaching_save_failed);
                return;
            }
            refresh();
            goals.check(option.getId());
            goalStatus.setText(R.string.weight_saved);
        });
    }

    private void showGoal() {
        String goal = profile == null ? null : profile.goal();
        if (goal == null) goals.clearCheck();
        else goals.check(goals.findViewWithTag(goal).getId());
    }

    private void addEditor(Field field, int id, int title, int save) {
        LinearLayout group = vertical();
        Foundation.add(column, group, R.dimen.space_small);
        Foundation.card(group);
        Foundation.pad(group, R.dimen.space_medium);
        label(group, title, false).setLabelFor(id);
        EditText input = new EditText(this);
        input.setId(id);
        input.setSingleLine();
        input.setMinHeight(Foundation.size(this, R.dimen.touch));
        // Preserve pasted text so validation can explain rejected input.
        input.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSaveEnabled(false);
        group.addView(input, new LinearLayout.LayoutParams(-1, -2));
        TextView confirmed = label(group, 0, false);
        button(group, save, () -> save(field));
        TextView status = status(group);
        editors.put(field, new Editor(group, input, confirmed, status, title));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!loadingInput) dirty.put(field, s.toString());
            }
            @Override public void afterTextChanged(Editable text) {}
        });
    }

    private void save(Field field) {
        Editor editor = editors.get(field);
        BigDecimal parsed;
        try {
            char separator = DecimalFormatSymbols.getInstance(
                    getResources().getConfiguration().getLocales().get(0)).getDecimalSeparator();
            parsed = BodyProfileInput.parse(field, editor.input().getText().toString(), separator);
        } catch (BodyProfileInput.Invalid invalid) {
            editor.status().setText(switch (invalid.reason) {
                case NUMBER -> getString(field == Field.WEIGHT ? R.string.invalid_body_kg : R.string.profile_bad_number);
                case PRECISION -> getString(R.string.profile_bad_precision, field.precision);
                case RANGE -> getString(R.string.profile_bad_range, field.min, field.max);
            });
            return;
        }
        LocalDate target = selected;
        try {
            if (readFailed || (field == Field.WEIGHT && profile.legacyError() && value(field, target).error())) {
                throw new IllegalStateException("Measurement read failed");
            }
            if (field.dated) records.saveProfileMeasurement(field, target, parsed);
            else records.saveProfileScalar(field, parsed);
        } catch (CoachingStore.FutureMeasurement future) {
            refresh();
            editor.status().setText(R.string.profile_future);
            return;
        } catch (RuntimeException failure) {
            editor.status().setText(R.string.coaching_save_failed);
            return;
        }
        String submitted = editor.input().getText().toString();
        dirty.remove(field);
        refresh();
        if (readFailed) {
            loadingInput = true;
            try {
                editor.input().setText(submitted);
            } finally {
                loadingInput = false;
            }
        }
        editor.status().setText(R.string.weight_saved);
    }

    private void pickDate(boolean edit) {
        LocalDate maximum = LocalDate.now();
        LocalDate current = edit ? selected : baseline;
        LocalDate initial = current.isAfter(maximum) ? maximum : current;
        DatePickerDialog dialog = new DatePickerDialog(this, (picker, year, month, day) -> {
            LocalDate date = LocalDate.of(year, month + 1, day);
            if (date.isAfter(LocalDate.now())) {
                readStatus.setText(R.string.profile_future);
                readStatus.setVisibility(View.VISIBLE);
            } else if (edit) select(date);
            else {
                baseline = date;
                refresh();
            }
        }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        dialog.getDatePicker().setMaxDate(maximum.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
        dialog.show();
    }

    private void select(LocalDate date) {
        if (!selected.equals(date)) {
            selected = date;
            for (Field field : Field.values()) {
                if (!field.dated) continue;
                dirty.remove(field);
                editors.get(field).status().setText(null);
            }
        }
        refresh();
    }

    private void showComparison() {
        CoachingStore.ProfileValue before = value(Field.WEIGHT, baseline);
        CoachingStore.ProfileValue after = value(Field.WEIGHT, selected);
        String change = getString(R.string.no_comparison);
        if (before.number() != null && after.number() != null) {
            BigDecimal difference = after.number().subtract(before.number()).stripTrailingZeros();
            change = getString(R.string.value_kg,
                    (difference.signum() > 0 ? "+" : "") + difference.toPlainString());
        }
        comparison.setText(getString(R.string.weight_comparison, date(baseline), displayWeight(before),
                date(selected), displayWeight(after), change));
    }

    private String displayWeight(CoachingStore.ProfileValue value) {
        if (value.error()) return getString(R.string.coaching_read_failed);
        return value.number() == null ? getString(R.string.unmeasured)
                : getString(R.string.value_kg, value.number().toPlainString());
    }

    private void showHistory() {
        history.removeAllViews();
        if (profile == null) return;
        if (profile.measurements().isEmpty() && !profile.legacyError()) {
            label(history, R.string.profile_no_history, false);
        }
        profile.measurements().descendingMap().forEach((day, values) -> {
            boolean future = day.isAfter(today);
            CoachingStore.ProfileValue weight = values.get(Field.WEIGHT);
            LinearLayout row = vertical();
            row.setTag(day);
            Foundation.card(row);
            Foundation.pad(row, R.dimen.space_medium);
            Foundation.add(history, row, R.dimen.space_small);
            label(row, 0, true).setText(date(day));
            values.forEach((field, value) -> {
                label(row, 0, false).setText(getString(R.string.profile_item, getString(editors.get(field).label()),
                        value.error() ? getString(R.string.coaching_read_failed) : value.number().toPlainString()));
            });
            if (readFailed || (future && (weight == null || weight.number() == null))) return;
            rowButton(row, R.id.profile_row_edit, R.string.profile_edit_date, day, () -> {
                select(day);
                selectedButton.requestFocus();
                scroll.smoothScrollTo(0, selectedButton.getTop());
            });
            rowButton(row, R.id.profile_row_compare, R.string.profile_compare_date, day, () -> {
                baseline = day;
                refresh();
                baselineButton.requestFocus();
                scroll.smoothScrollTo(0, baselineButton.getTop());
            });
            if (future) rowButton(row, R.id.profile_row_delete, R.string.profile_delete_date, day,
                    () -> confirmDelete(day));
        });
    }

    private void confirmDelete(LocalDate day) {
        if (!day.isAfter(LocalDate.now())) {
            refresh();
            return;
        }
        dismissDeleteConfirmation();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setMessage(getString(R.string.profile_delete_message, date(day)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profile_delete, (confirmed, which) -> {
                    if (deleteConfirmation == null || deleteConfirmation.dialog() != confirmed) return;
                    dismissDeleteConfirmation();
                    delete(day);
                })
                .create();
        dialog.setOnDismissListener(dismissed -> {
            if (deleteConfirmation != null && deleteConfirmation.dialog() == dismissed) {
                deleteConfirmation = null;
            }
        });
        deleteConfirmation = new DeleteConfirmation(day, dialog);
        dialog.show();
    }

    private void dismissDeleteConfirmation() {
        DeleteConfirmation pending = deleteConfirmation;
        deleteConfirmation = null;
        if (pending != null) pending.dialog().dismiss();
    }

    private void delete(LocalDate day) {
        try {
            CoachingStore.Deletion deletion = records.deleteProfileWeight(day);
            failedDeletion = null;
            if (deletion == CoachingStore.Deletion.DELETED && selected.equals(day)) {
                dirty.remove(Field.WEIGHT);
                editors.get(Field.WEIGHT).status().setText(null);
            }
            historyStatus.setText(deletion == CoachingStore.Deletion.DELETED
                    ? R.string.profile_delete_done : R.string.profile_delete_unavailable);
        } catch (RuntimeException failure) {
            failedDeletion = day.isAfter(LocalDate.now()) ? day : null;
            historyStatus.setText(failedDeletion == null ? R.string.profile_delete_unavailable : R.string.profile_delete_failed);
        }
        refresh();
    }

    private CoachingStore.ProfileValue value(Field field, LocalDate date) {
        return profile == null ? new CoachingStore.ProfileValue(null, true) : profile.value(field, date);
    }

    private String date(LocalDate value) {
        return ExerciseRecordsDates.format(value, today);
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(LinearLayout group, int title, boolean heading) {
        TextView label = Foundation.text(this, heading ? R.style.FitTitle : R.style.FitBody, heading);
        if (title != 0) label.setText(title);
        Foundation.add(group, label, R.dimen.space_small);
        return label;
    }

    private TextView status(LinearLayout group) {
        TextView label = label(group, 0, false);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return label;
    }

    private Button button(LinearLayout group, int title, Runnable action) {
        Button button = new Button(this);
        Foundation.repAction(button, false);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinWidth(Foundation.size(this, R.dimen.touch));
        button.setOnClickListener(view -> action.run());
        Foundation.add(group, button, R.dimen.space_small);
        return button;
    }

    private void rowButton(LinearLayout row, int id, int title, LocalDate date, Runnable action) {
        Button button = button(row, title, action);
        button.setId(id);
        button.setText(getString(title, date(date)));
    }

    private static LocalDate restoreDate(Bundle state, String key, LocalDate fallback) {
        String saved = state == null ? null : state.getString(key);
        return saved == null ? fallback : LocalDate.parse(saved);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("baseline", baseline.toString());
        state.putString("selected", selected.toString());
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return new Draft(selected, new EnumMap<>(dirty));
    }

    @Override protected void onDestroy() {
        records.close();
        super.onDestroy();
    }
}
