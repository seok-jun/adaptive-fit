package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** Emits one actual set per valid count tap. All draft edits stay inside the view. */
public final class SetInputView extends LinearLayout {
    public interface OnSetListener {
        void onSet(BigDecimal kilograms, int repetitions, int partialRepetitions, SaveResult result);
    }

    /** The consumer reports the outcome for this request once, after saving. */
    public interface SaveResult {
        void complete(boolean saved);
    }

    private SaveResult pending;
    private String undoWeight;
    private long nextInputAt;
    private final EditText weight;
    private final Switch partial;
    private final Spinner partialCount;
    private final LinearLayout countRows;
    private final Button edit;
    private final TextView weightLabel;
    private final TextView metric;
    private final java.util.function.IntConsumer submit;
    private int displayedReps;
    private int[] displayedCounts;
    private BigDecimal nextWeight;
    private int nextReps;
    private int[] nextCounts;
    private boolean dailyTarget, deferredUpdate, editedWeight, countDialogOpen;
    private final List<Button> choices = new ArrayList<>();

    public SetInputView(Context context, BigDecimal suggestedWeight, int suggestedReps,
                        int[] counts, OnSetListener listener) {
        super(context);
        Foundation.card(this);
        int touch = Foundation.size(context, R.dimen.touch);
        TextView plan = Foundation.text(context, R.style.FitLabel, true);
        plan.setText(R.string.plan);
        addView(plan);
        nextWeight = suggestedWeight;
        nextReps = suggestedReps;
        nextCounts = counts;
        displayedReps = suggestedReps;
        metric = Foundation.text(context, R.style.FitMetric, false);
        metric.setText(Foundation.measurement(context.getString(R.string.result,
                suggestedWeight.toPlainString(), suggestedReps)));
        addView(metric);
        TextView outcome = Foundation.text(context, R.style.FitBody, false);
        outcome.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        outcome.setVisibility(GONE);
        addView(outcome);

        LinearLayout options = new LinearLayout(context);
        options.setOrientation(VERTICAL);
        edit = new Button(context, null, android.R.attr.borderlessButtonStyle);
        edit.setText(context.getString(R.string.edit_weight, suggestedWeight.toPlainString()));
        edit.setMinHeight(touch);
        edit.setAllCaps(false);
        edit.setTextAppearance(R.style.FitBody);
        edit.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        options.addView(edit);

        weightLabel = Foundation.text(context, R.style.FitBody, false);
        weightLabel.setText(R.string.weight);
        Foundation.add(options, weightLabel, R.dimen.space_medium);
        weight = new EditText(context);
        weight.setId(View.generateViewId());
        weightLabel.setLabelFor(weight.getId());
        weight.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        weight.setBackgroundTintList(controlTint(context, android.R.attr.state_focused));
        weight.setSingleLine(true);
        weight.setMinHeight(touch);
        weight.setSelectAllOnFocus(true);
        weight.setText(suggestedWeight.toPlainString());
        options.addView(weight);
        weightLabel.setVisibility(GONE);
        weight.setVisibility(GONE);

        TextView error = Foundation.text(context, R.style.FitBody, false);
        error.setTextColor(context.getColor(R.color.error));
        error.setText(R.string.invalid_weight);
        error.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(GONE);
        options.addView(error);
        edit.setOnClickListener(v -> {
            boolean open = weight.getVisibility() != VISIBLE;
            if (!open && !validWeight(weight.getText().toString())) {
                error.setVisibility(VISIBLE);
                weight.requestFocus();
                return;
            }
            weightLabel.setVisibility(open ? VISIBLE : GONE);
            weight.setVisibility(open ? VISIBLE : GONE);
            edit.setText(open ? context.getString(R.string.editing_weight)
                    : context.getString(R.string.edit_weight, weight.getText().toString()));
            if (!open) applyDeferredIfIdle();
        });
        weight.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                editedWeight = true;
                error.setVisibility(GONE);
                if (validWeight(s.toString())) {
                    metric.setText(Foundation.measurement(context.getString(R.string.result,
                            s.toString(), displayedReps)));
                }
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        partial = new Switch(context);
        partial.setThumbTintList(controlTint(context, android.R.attr.state_checked));
        partial.setTrackTintList(ColorStateList.valueOf(context.getColor(R.color.control_track)));
        partial.setText(R.string.partial);
        partial.setTextAppearance(R.style.FitBody);
        partial.setMinHeight(touch);
        options.addView(partial);
        partialCount = new Spinner(context);
        partialCount.setContentDescription(context.getString(R.string.partial_amount));
        partialCount.setMinimumHeight(touch);
        final int maximum = 100;
        List<String> amounts = new ArrayList<>();
        for (int i = 1; i <= maximum; i++) amounts.add(context.getString(R.string.rep, i));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, amounts) {
            @Override
            public View getDropDownView(int position, View recycled, android.view.ViewGroup parent) {
                View item = super.getDropDownView(position, recycled, parent);
                item.setMinimumHeight(touch);
                return item;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        partialCount.setAdapter(adapter);
        partialCount.setVisibility(GONE);
        options.addView(partialCount);
        partialCount.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                partialCount.setContentDescription(context.getString(R.string.partial_value, position + 1));
                updateEnabledCounts();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        partial.setOnCheckedChangeListener((button, checked) -> {
            partialCount.setVisibility(checked ? VISIBLE : GONE);
            if (!checked) {
                partialCount.setSelection(0);
                applyDeferredIfIdle();
            }
            updateEnabledCounts();
        });

        Foundation.add(this, options, R.dimen.space_small);
        TextView title = Foundation.text(context, R.style.FitHeading, true);
        title.setText(R.string.actual);
        Foundation.add(this, title, R.dimen.space_small);
        Button other = new Button(context);
        submit = count -> {
            if (pending != null || android.os.SystemClock.uptimeMillis() < nextInputAt) return;
            String value = weight.getText().toString();
            if (!validWeight(value)) {
                error.setVisibility(VISIBLE);
                weight.requestFocus();
                return;
            }
            error.setVisibility(GONE);
            BigDecimal kilograms = new BigDecimal(value);
            int segment = selectedPartialCount();
            if (segment > count) return;
            final long duplicateWindowEnd = android.os.SystemClock.uptimeMillis()
                    + android.view.ViewConfiguration.getDoubleTapTimeout();
            pending = new SaveResult() {
                @Override public void complete(boolean saved) {
                    post(() -> {
                        if (pending != this) return;
                        pending = null;
                        other.setEnabled(true);
                        edit.setEnabled(true);
                        weight.setEnabled(true);
                        partial.setEnabled(true);
                        partialCount.setEnabled(true);
                        if (saved) {
                            nextInputAt = duplicateWindowEnd;
                            long remaining = nextInputAt - android.os.SystemClock.uptimeMillis();
                            if (remaining > 0) postDelayed(SetInputView.this::updateEnabledCounts, remaining);
                            edit.setText(context.getString(R.string.edit_weight, kilograms.toPlainString()));
                            weight.setVisibility(GONE);
                            weightLabel.setVisibility(GONE);
                            partial.setChecked(false);
                            editedWeight = false;
                            if (deferredUpdate || dailyTarget) useRecommendation();
                            if (undoWeight != null) restoreAfterUndo(undoWeight);
                            outcome.setVisibility(GONE);
                        } else {
                            outcome.setTextColor(context.getColor(R.color.error));
                            outcome.setText(R.string.save_failed);
                            applyDeferredIfIdle();
                        }
                        undoWeight = null;
                        updateEnabledCounts();
                    });
                }
            };
            outcome.setTextColor(context.getColor(R.color.muted));
            outcome.setText(R.string.saving);
            outcome.setVisibility(VISIBLE);
            other.setEnabled(false);
            edit.setEnabled(false);
            weight.setEnabled(false);
            partial.setEnabled(false);
            partialCount.setEnabled(false);
            updateEnabledCounts();
            listener.onSet(kilograms, count, segment, pending);
        };
        countRows = new LinearLayout(context);
        countRows.setOrientation(VERTICAL);
        addView(countRows);
        showCounts(counts);
        other.setText(R.string.other_count);
        other.setOnClickListener(v -> {
            int first = Math.max(1, selectedPartialCount());
            String[] labels = new String[maximum - first + 1];
            for (int i = 0; i < labels.length; i++) labels[i] = context.getString(R.string.rep, first + i);
            countDialogOpen = true;
            android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(context).setTitle(R.string.actual)
                    .setItems(labels, (ignored, index) -> submit.accept(first + index)).create();
            dialog.setOnDismissListener(ignored -> {
                countDialogOpen = false;
                applyDeferredIfIdle();
            });
            dialog.show();
        });
        addView(other);

    }

    void restoreAfterUndo(String kilograms) {
        // A fast undo can run before the posted SaveResult restores today's recommendation.
        if (pending != null) {
            undoWeight = kilograms;
            return;
        }
        nextInputAt = 0;
        updateEnabledCounts();
        if (hasDraft()) return;
        weight.setText(kilograms);
        editedWeight = false;
        edit.setText(getContext().getString(R.string.edit_weight, kilograms));
    }

    Bundle saveDraft() {
        if (!editedWeight && weight.getVisibility() != VISIBLE && !partial.isChecked()) return null;
        Bundle draft = new Bundle();
        draft.putString("weight", weight.getText().toString());
        draft.putBoolean("weightOpen", weight.getVisibility() == VISIBLE);
        draft.putBoolean("editedWeight", editedWeight);
        draft.putInt("partialReps", selectedPartialCount());
        draft.putInt("displayedReps", displayedReps);
        draft.putIntArray("displayedCounts", displayedCounts);
        draft.putString("recommendedWeight", nextWeight.toPlainString());
        draft.putBoolean("refreshRecommendation", deferredUpdate || dailyTarget);
        return draft;
    }

    void restoreDraft(Bundle draft) {
        displayedReps = draft.getInt("displayedReps");
        showCounts(draft.getIntArray("displayedCounts"));
        String value = draft.getString("weight");
        weight.setText(value);
        editedWeight = draft.getBoolean("editedWeight");
        boolean open = draft.getBoolean("weightOpen");
        weightLabel.setVisibility(open ? VISIBLE : GONE);
        weight.setVisibility(open ? VISIBLE : GONE);
        edit.setText(open ? getContext().getString(R.string.editing_weight)
                : getContext().getString(R.string.edit_weight, value));
        int segment = draft.getInt("partialReps");
        if (segment > 0) {
            partial.setChecked(true);
            partialCount.setSelection(segment - 1);
        }
        // The draft owns its displayed inputs. The new view already has the current plan.
        String currentWeight = nextWeight.toPlainString();
        deferredUpdate = draft.getBoolean("refreshRecommendation") || displayedReps != nextReps
                || !currentWeight.equals(draft.getString("recommendedWeight", currentWeight));
        updateEnabledCounts();
    }

    void recommendation(BigDecimal kg, int reps, int[] counts, boolean daily) {
        nextWeight = kg;
        nextReps = reps;
        nextCounts = counts;
        dailyTarget = daily;
        deferredUpdate = hasDraft();
        if (!deferredUpdate) useRecommendation();
    }

    private boolean hasDraft() {
        return editedWeight || weight.getVisibility() == VISIBLE || partial.isChecked()
                || pending != null || countDialogOpen;
    }

    private void applyDeferredIfIdle() {
        if (deferredUpdate && !hasDraft()) useRecommendation();
    }

    private void useRecommendation() {
        deferredUpdate = false;
        if (displayedReps != nextReps) {
            displayedReps = nextReps;
            showCounts(nextCounts);
        }
        String kg = nextWeight.toPlainString();
        weight.setText(kg);
        editedWeight = false;
        edit.setText(getContext().getString(R.string.edit_weight, kg));
        updateEnabledCounts();
    }

    private void showCounts(int[] counts) {
        displayedCounts = counts;
        Context context = getContext();
        choices.clear();
        countRows.removeAllViews();
        LinearLayout row = null;
        int columns = getResources().getConfiguration().fontScale > 1.3f
                || getResources().getConfiguration().screenWidthDp < 350 ? 1 : 2;
        for (int i = 0; i < counts.length; i++) {
            int count = counts[i];
            if (i % columns == 0) {
                row = new LinearLayout(context);
                countRows.addView(row);
            }
            Button choice = new Button(context);
            choice.setTag(count);
            choice.setText(context.getString(count == displayedReps ? R.string.recommended : R.string.rep, count));
            Foundation.repAction(choice, count == displayedReps);
            choice.setOnClickListener(button -> submit.accept(count));
            choices.add(choice);
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
            cell.topMargin = Foundation.size(context, R.dimen.space_small);
            if (i % columns != 0) cell.setMarginStart(Foundation.size(context, R.dimen.space_small));
            row.addView(choice, cell);
        }
    }

    private static ColorStateList controlTint(Context context, int state) {
        return new ColorStateList(new int[][]{{state}, {}}, new int[]{
                context.getColor(R.color.active), context.getColor(R.color.inactive)});
    }

    private static boolean validWeight(String value) {
        try {
            return new BigDecimal(value).signum() >= 0;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private int selectedPartialCount() {
        return partial.isChecked() ? partialCount.getSelectedItemPosition() + 1 : 0;
    }

    private void updateEnabledCounts() {
        for (Button choice : choices) {
            boolean allowed = (int) choice.getTag() >= selectedPartialCount();
            choice.setEnabled(pending == null && android.os.SystemClock.uptimeMillis() >= nextInputAt && allowed);
            choice.setPaintFlags(allowed ? choice.getPaintFlags() & ~android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                    : choice.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
        }
    }
}
