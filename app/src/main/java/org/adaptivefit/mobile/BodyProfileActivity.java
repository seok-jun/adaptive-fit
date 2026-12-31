package org.adaptivefit.mobile;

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

public final class BodyProfileActivity extends AppThemeActivity {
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
    private static final int HISTORY_PAGE = 5;
    private int shownRecords = HISTORY_PAGE;
    private Button more;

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
        TextView title = Foundation.text(this, R.style.FitTitle, true);
        title.setText(R.string.my_personal);
        title.setId(R.id.profile_heading);
        column.addView(title);
        readStatus = status(column);
        retry = button(column, R.string.profile_retry, this::refresh);
        label(column, R.string.coaching_goal, true);
        goals = new RadioGroup(this);
        goals.setOrientation(EntryStyle.largeText(this) ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        goals.setSaveEnabled(false);
        column.addView(goals);
        addGoal(CoachingStore.LOSS, R.string.goal_loss);
        addGoal(CoachingStore.GROWTH, R.string.goal_growth);
        addGoal(CoachingStore.MAINTAIN, R.string.goal_maintain);
        goalStatus = status(column);

        label(column, R.string.profile_daily, true);
        selectedButton = button(column, R.string.record_date, () -> pickDate(true));
        selectedButton.setId(R.id.profile_selected);
        EntryStyle.link(selectedButton, R.drawable.entry_calendar);
        addEditor(Field.WEIGHT, R.id.profile_weight, R.string.body_kg, R.string.save_body_weight);
        addEditor(Field.FAT, R.id.profile_fat, R.string.profile_fat, R.string.profile_save_fat);
        addEditor(Field.MUSCLE, R.id.profile_muscle, R.string.profile_muscle, R.string.profile_save_muscle);

        label(column, R.string.compare_dates, true);
        baselineButton = button(column, R.string.reference_date, () -> pickDate(false));
        baselineButton.setId(R.id.profile_baseline);
        EntryStyle.link(baselineButton, R.drawable.entry_calendar);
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
        more = button(column, R.string.profile_more, () -> {
            shownRecords += HISTORY_PAGE;
            showHistory();
        });
        more.setId(R.id.profile_more);
        EntryStyle.quiet(more);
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
        goals.addView(option, goals.getOrientation() == RadioGroup.VERTICAL ? new RadioGroup.LayoutParams(-1, -2)
                : new RadioGroup.LayoutParams(0, -2, 1));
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
        Foundation.add(column, group, R.dimen.space_medium);
        boolean large = EntryStyle.largeText(this);
        LinearLayout names = large ? vertical() : new LinearLayout(this);
        group.addView(names);
        TextView name = Foundation.text(this, R.style.FitBody, false);
        name.setText(title);
        name.setLabelFor(id);
        TextView confirmed = Foundation.text(this, R.style.FitLabel, false);
        names.addView(name, large ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1));
        names.addView(confirmed);
        EditText input = new EditText(this);
        input.setId(id);
        input.setSingleLine();
        input.setMinHeight(Foundation.size(this, R.dimen.touch));
        // Preserve pasted text so validation can explain rejected input.
        input.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSaveEnabled(false);
        // Each value is saved on its own, so its button sits right beside it.
        LinearLayout entry = large ? vertical() : new LinearLayout(this);
        group.addView(entry);
        entry.addView(input, large ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1));
        Button confirm = button(entry, save, () -> save(field));
        EntryStyle.quiet(confirm);
        confirm.setLayoutParams(new LinearLayout.LayoutParams(large ? -1 : -2, -2));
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
        // Scheduled future entries always stay in reach, because this list is the only place to delete them.
        long upcoming = profile.measurements().tailMap(today, false).size();
        more.setVisibility(profile.measurements().size() > upcoming + shownRecords ? View.VISIBLE : View.GONE);
        profile.measurements().descendingMap().entrySet().stream().limit(upcoming + shownRecords).forEach(record -> {
            LocalDate day = record.getKey();
            var values = record.getValue();
            boolean future = day.isAfter(today);
            CoachingStore.ProfileValue weight = values.get(Field.WEIGHT);
            boolean large = EntryStyle.largeText(this);
            LinearLayout row = large ? vertical() : new LinearLayout(this);
            row.setTag(day);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setBackground(new EntryStyle.Rule(this, false));
            row.setPadding(0, Foundation.size(this, R.dimen.space_small), 0, Foundation.size(this, R.dimen.space_small));
            history.addView(row, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout texts = vertical();
            row.addView(texts, large ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1));
            TextView heading = Foundation.text(this, R.style.FitBody, true);
            heading.setText(date(day));
            heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            texts.addView(heading);
            values.forEach((field, value) -> {
                TextView line = Foundation.text(this, R.style.FitLabel, false);
                line.setText(getString(R.string.profile_item, getString(editors.get(field).label()),
                        value.error() ? getString(R.string.coaching_read_failed) : value.number().toPlainString()));
                texts.addView(line);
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
        TextView label = Foundation.text(this, heading ? R.style.FitHeading : R.style.FitBody, heading);
        if (title != 0) label.setText(title);
        LinearLayout part = group;
        if (heading) {
            part = vertical();
            Foundation.card(part);
            Foundation.add(group, part, R.dimen.space_medium);
            part.addView(label);
        } else {
            Foundation.add(group, label, R.dimen.space_small);
        }
        return label;
    }

    private TextView status(LinearLayout group) {
        TextView label = label(group, 0, false);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        EntryStyle.hideWhenEmpty(label);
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
        EntryStyle.quiet(button);
        button.setTextSize(14);
        button.setLayoutParams(new LinearLayout.LayoutParams(row.getOrientation() == LinearLayout.VERTICAL ? -1 : -2, -2));
        // The date is already on the row. Screen readers still hear which record a button belongs to.
        button.setText(id == R.id.profile_row_edit ? R.string.set_edit
                : id == R.id.profile_row_compare ? R.string.profile_compare_short : R.string.profile_delete);
        button.setContentDescription(getString(title, date(date)));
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
