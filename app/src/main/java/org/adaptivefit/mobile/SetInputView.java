package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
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
    private final TextView hint;
    private final TextView outcome;
    private int completedSets;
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
        int inset = Foundation.size(context, R.dimen.space_small);
        setPadding(getPaddingLeft(), inset, getPaddingRight(), inset);
        int touch = Foundation.size(context, R.dimen.touch);
        TextView plan = Foundation.text(context, R.style.FitLabel, true);
        plan.setText(R.string.plan);
        addView(plan);
        nextWeight = suggestedWeight;
        nextReps = suggestedReps;
        nextCounts = counts;
        displayedReps = suggestedReps;

        edit = new Button(context, null, android.R.attr.borderlessButtonStyle);
        showWeight(suggestedWeight.toPlainString());
        edit.setMinHeight(touch);
        edit.setAllCaps(false);
        edit.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        edit.setPadding(0, 0, 0, 0);
        addView(edit);

        weightLabel = Foundation.text(context, R.style.FitBody, false);
        weightLabel.setText(R.string.weight);
        addView(weightLabel);
        weight = new EditText(context);
        weight.setId(View.generateViewId());
        weightLabel.setLabelFor(weight.getId());
        weight.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        weight.setBackgroundTintList(controlTint(context, android.R.attr.state_focused));
        weight.setSingleLine(true);
        weight.setMinHeight(touch);
        weight.setSelectAllOnFocus(true);
        weight.setText(suggestedWeight.toPlainString());
        addView(weight);
        weightLabel.setVisibility(GONE);
        weight.setVisibility(GONE);

        TextView error = Foundation.text(context, R.style.FitBody, false);
        error.setTextColor(context.getColor(R.color.error));
        error.setText(R.string.invalid_weight);
        error.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(GONE);
        addView(error);
        InputMethodManager keyboard = context.getSystemService(InputMethodManager.class);
        Runnable finishWeight = () -> {
            if (!weight.isShown() || !edit.isEnabled()) return;
            if (!validWeight(weight.getText().toString())) {
                error.setVisibility(VISIBLE);
                weight.requestFocus();
                return;
            }
            keyboard.hideSoftInputFromWindow(weight.getWindowToken(), 0);
            weightLabel.setVisibility(GONE);
            weight.setVisibility(GONE);
            showWeight(weight.getText().toString());
            applyDeferredIfIdle();
            revealCounts();
        };
        edit.setOnClickListener(v -> {
            if (weight.getVisibility() == VISIBLE) {
                finishWeight.run();
            } else {
                weightLabel.setVisibility(VISIBLE);
                weight.setVisibility(VISIBLE);
                edit.setTextAppearance(R.style.FitBody);
                edit.setText(R.string.editing_weight);
                weight.requestFocus();
                weight.post(() -> {
                    if (weight.hasFocus()) keyboard.showSoftInput(weight, 0);
                });
            }
        });
        weight.setImeOptions(EditorInfo.IME_ACTION_DONE);
        weight.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            finishWeight.run();
            return true;
        });
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            weight.setOnApplyWindowInsetsListener(new OnApplyWindowInsetsListener() {
                private boolean editing;

                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    boolean visible = insets.isVisible(WindowInsets.Type.ime());
                    if (editing && !visible && weight.hasFocus() && hasWindowFocus()) weight.post(finishWeight);
                    editing = visible && weight.hasFocus();
                    return insets;
                }
            });
        }
        weight.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                editedWeight = true;
                error.setVisibility(GONE);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        partial = new Switch(context);
        partial.setThumbTintList(controlTint(context, android.R.attr.state_checked));
        partial.setTrackTintList(ColorStateList.valueOf(context.getColor(R.color.control_track)));
        partial.setText(R.string.partial);
        partial.setTextAppearance(R.style.FitBody);
        partial.setMinHeight(touch);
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
        partialCount.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                partialCount.setContentDescription(context.getString(R.string.partial_value, position + 1));
                updateEnabledCounts();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        partial.setOnCheckedChangeListener((button, checked) -> {
            // Keep the draft when moving to the picker, without reopening the keypad on return.
            if (checked && weight.hasFocus()) {
                weight.clearFocus();
                keyboard.hideSoftInputFromWindow(weight.getWindowToken(), 0);
            }
            partialCount.setVisibility(checked ? VISIBLE : GONE);
            if (!checked) {
                partialCount.setSelection(0);
                applyDeferredIfIdle();
            }
            updateEnabledCounts();
        });

        // Reserve the taller of the hint and retry text so an error never moves the repetition buttons.
        FrameLayout message = new FrameLayout(context);
        hint = Foundation.text(context, R.style.FitLabel, false);
        hint.setText(R.string.tap_to_record);
        message.addView(hint);
        TextView retrySize = Foundation.text(context, R.style.FitLabel, false);
        retrySize.setText(R.string.save_failed);
        retrySize.setVisibility(INVISIBLE);
        retrySize.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        message.addView(retrySize);
        outcome = Foundation.text(context, R.style.FitLabel, false);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            hint.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
            outcome.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
            retrySize.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        }
        hint.setGravity(android.view.Gravity.CENTER_VERTICAL);
        outcome.setGravity(android.view.Gravity.CENTER_VERTICAL);
        outcome.setVisibility(GONE);
        message.addView(outcome);
        addView(message);
        Button other = new Button(context);
        Foundation.setAction(other, false, R.style.FitBody, R.dimen.touch);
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
                            if (weight.hasFocus()) keyboard.hideSoftInputFromWindow(weight.getWindowToken(), 0);
                            nextInputAt = duplicateWindowEnd;
                            long remaining = nextInputAt - android.os.SystemClock.uptimeMillis();
                            if (remaining > 0) postDelayed(SetInputView.this::updateEnabledCounts, remaining);
                            showWeight(kilograms.toPlainString());
                            weight.setVisibility(GONE);
                            weightLabel.setVisibility(GONE);
                            partial.setChecked(false);
                            editedWeight = false;
                            if (deferredUpdate || dailyTarget) useRecommendation();
                            if (undoWeight != null) restoreAfterUndo(undoWeight);
                            renderProgress(undoWeight == null);
                        } else {
                            outcome.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
                            outcome.setTextColor(context.getColor(R.color.error));
                            outcome.setText(R.string.save_failed);
                            applyDeferredIfIdle();
                        }
                        undoWeight = null;
                        updateEnabledCounts();
                    });
                }
            };
            hint.setVisibility(INVISIBLE);
            outcome.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_NONE);
            outcome.setCompoundDrawablesRelative(null, null, null, null);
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
        LinearLayout options = new LinearLayout(context);
        if (getResources().getConfiguration().fontScale > 1.5f
                || getResources().getConfiguration().screenWidthDp < 350) {
            options.setOrientation(VERTICAL);
            options.addView(other);
            options.addView(partial);
        } else {
            options.setBaselineAligned(false);
            options.addView(other, new LayoutParams(0, -2, 1));
            LayoutParams switchCell = new LayoutParams(0, -2, 1);
            switchCell.setMarginStart(Foundation.size(context, R.dimen.space_small));
            options.addView(partial, switchCell);
        }
        Foundation.add(this, options, R.dimen.space_small);
        addView(partialCount);
    }

    void showProgress(int sets) {
        completedSets = sets;
        // The pending request posts its own result after the latest record has been read.
        if (pending == null) renderProgress(false);
    }

    private void renderProgress(boolean saved) {
        boolean recorded = completedSets > 0;
        outcome.setAccessibilityLiveRegion(saved && recorded
                ? ACCESSIBILITY_LIVE_REGION_POLITE : ACCESSIBILITY_LIVE_REGION_NONE);
        hint.setVisibility(recorded ? INVISIBLE : VISIBLE);
        outcome.setVisibility(recorded ? VISIBLE : GONE);
        if (recorded) {
            outcome.setTextColor(getContext().getColor(R.color.active));
            Foundation.checkmark(outcome);
            outcome.setText(saved && completedSets == 1 ? getContext().getString(R.string.first_set_saved)
                    : getContext().getString(R.string.set_progress, completedSets));
        }
    }

    private void revealCounts() {
        countRows.post(() -> countRows.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, countRows.getWidth(), countRows.getHeight()), true));
    }

    private void showWeight(String value) {
        edit.setTextAppearance(R.style.FitMetric);
        String label = getContext().getString(R.string.edit_weight, value);
        SpannableString text = withUnit(label, value.length());
        text.setSpan(new android.text.style.UnderlineSpan(), label.lastIndexOf('\u2003') + 1, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        edit.setText(text);
    }

    private static SpannableString withUnit(String label, int end) {
        SpannableString text = new SpannableString(label);
        text.setSpan(new RelativeSizeSpan(0.55f), end, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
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
        showWeight(kilograms);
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
        if (open) {
            edit.setTextAppearance(R.style.FitBody);
            edit.setText(R.string.editing_weight);
        } else {
            showWeight(value);
        }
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
        showWeight(kg);
        updateEnabledCounts();
    }

    private void showCounts(int[] counts) {
        displayedCounts = counts;
        Context context = getContext();
        choices.clear();
        countRows.removeAllViews();
        LinearLayout row = null;
        int columns = getResources().getConfiguration().fontScale > 1.5f
                || getResources().getConfiguration().screenWidthDp < 350 ? 2 : 3;
        int alternative = 0;
        for (int count : counts) {
            boolean recommended = count == displayedReps;
            Button choice = new Button(context);
            choice.setTag(count);
            choice.setAllCaps(false);
            choice.setText(recommended
                    ? withUnit(context.getString(R.string.recommended, count), Integer.toString(count).length())
                    : context.getString(R.string.rep, count));
            if (recommended) Foundation.setAction(choice, true, R.style.FitMetric, R.dimen.recommended_touch);
            else Foundation.repAction(choice, false);
            choice.setOnClickListener(button -> submit.accept(count));
            choices.add(choice);
            if (recommended) {
                LayoutParams primary = new LayoutParams(-1, -2);
                primary.topMargin = Foundation.size(context, R.dimen.space_small);
                countRows.addView(choice, 0, primary);
                continue;
            }
            if (alternative++ % columns == 0) {
                row = new LinearLayout(context);
                countRows.addView(row);
            }
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
            cell.topMargin = Foundation.size(context, R.dimen.space_small);
            if (row.getChildCount() != 0) cell.setMarginStart(Foundation.size(context, R.dimen.space_small));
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
