package org.adaptivefit.mobile;

import android.content.Context;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Consumer;

/** The current set card, history rows and editor all describe saved, not suggested, values. */
public final class SetRecordView extends LinearLayout {
    public SetRecordView(Context context, String label, BigDecimal kg, int count, int partial) {
        super(context);
        Foundation.card(this);
        int space = EntryStyle.dp(context, 12);
        setPadding(0, space, 0, space);
        if (Build.VERSION.SDK_INT >= 28) setScreenReaderFocusable(true);
        else setFocusable(true);
        TextView status = Foundation.text(context, R.style.FitLabel, false);
        status.setTextColor(context.getColor(R.color.active));
        status.setText(label);
        addView(status);
        TextView total = Foundation.text(context, R.style.FitHeading, true);
        total.setText(Foundation.measurement(context.getString(R.string.result, kg.toPlainString(), count)));
        addView(total);
        if (partial > 0) {
            TextView parts = Foundation.text(context, R.style.FitBody, false);
            parts.setText(context.getString(R.string.mixed, count - partial, partial));
            addView(parts);
        }
    }

    private static String number(Context context, WorkoutStore.SavedSet set) {
        return context.getString(R.string.set_number, set.exercise(), set.id());
    }

    private static String day(WorkoutStore.SavedSet set) {
        return FeedbackText.date(Instant.ofEpochMilli(set.recordedAt()).atZone(ZoneId.systemDefault()).toLocalDate());
    }

    static final class History extends BaseAdapter {
        private final List<WorkoutStore.SavedSet> sets;
        private final Consumer<WorkoutStore.SavedSet> edit;

        History(List<WorkoutStore.SavedSet> sets, Consumer<WorkoutStore.SavedSet> edit) {
            this.sets = sets;
            this.edit = edit;
        }

        @Override public int getCount() { return sets.size(); }
        @Override public WorkoutStore.SavedSet getItem(int position) { return sets.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id(); }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Context context = parent.getContext();
            LinearLayout row = (LinearLayout) recycled;
            if (row == null) {
                row = new LinearLayout(context);
                row.setOrientation(VERTICAL);
                Foundation.pad(row, R.dimen.space_medium);
                row.addView(Foundation.text(context, R.style.FitBody, true));
                row.addView(Foundation.text(context, R.style.FitBody, false));
                Button action = new Button(context);
                action.setText(R.string.set_edit);
                action.setMinHeight(Foundation.size(context, R.dimen.touch));
                Foundation.add(row, action, R.dimen.space_small);
            }
            WorkoutStore.SavedSet set = getItem(position);
            String name = number(context, set);
            String date = day(set);
            ((TextView) row.getChildAt(0)).setText(set.current()
                    ? context.getString(R.string.set_dated_heading, name, date) : name);
            String workout = set.current() ? context.getString(R.string.current_workout)
                    : context.getString(R.string.past_workout, date);
            String entry = workout + "\n" + context.getString(R.string.result, set.weight(), set.reps());
            if (set.partial() > 0) {
                entry += "\n" + context.getString(R.string.mixed, set.reps() - set.partial(), set.partial());
            }
            ((TextView) row.getChildAt(1)).setText(entry);
            View action = row.getChildAt(2);
            action.setContentDescription(context.getString(R.string.set_edit_target, name));
            action.setOnClickListener(v -> {
                if (v.isAttachedToWindow()) edit.accept(set);
            });
            return row;
        }
    }

    record Values(BigDecimal weight, int reps, int partial) {}

    static final class Editor {
        final ScrollView view;
        private final EditText weight, reps, partial;
        private final TextView error;

        Editor(Context context, WorkoutStore.SavedSet set) {
            view = new ScrollView(context);
            LinearLayout form = new LinearLayout(context);
            form.setOrientation(VERTICAL);
            Foundation.pad(form, R.dimen.space_medium);
            view.addView(form);
            TextView heading = Foundation.text(context, R.style.FitBody, true);
            heading.setText(context.getString(R.string.set_dated_heading, number(context, set), day(set)));
            form.addView(heading);
            weight = field(form, R.string.set_edit_weight, set.weight(), InputType.TYPE_NUMBER_FLAG_DECIMAL);
            reps = field(form, R.string.set_edit_reps, Integer.toString(set.reps()), 0);
            partial = field(form, R.string.set_edit_partial, Integer.toString(set.partial()), 0);
            TextView note = Foundation.text(context, R.style.FitBody, false);
            note.setText(R.string.set_coach_note);
            note.setTextColor(context.getColor(R.color.muted));
            Foundation.add(form, note, R.dimen.space_small);
            error = Foundation.text(context, R.style.FitBody, false);
            error.setTextColor(context.getColor(R.color.error));
            error.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            error.setVisibility(GONE);
            Foundation.add(form, error, R.dimen.space_small);
        }

        private EditText field(LinearLayout form, int title, String value, int flags) {
            Context context = form.getContext();
            TextView label = Foundation.text(context, R.style.FitBody, false);
            label.setText(title);
            Foundation.add(form, label, R.dimen.space_medium);
            EditText input = new EditText(context);
            input.setId(View.generateViewId());
            label.setLabelFor(input.getId());
            input.setSingleLine();
            input.setInputType(InputType.TYPE_CLASS_NUMBER | flags);
            input.setMinHeight(Foundation.size(context, R.dimen.touch));
            input.setSelectAllOnFocus(true);
            input.setText(value);
            form.addView(input);
            return input;
        }

        private Values invalid(EditText field, String message) {
            field.requestFocus();
            field.setError(message);
            return null;
        }

        Values validated() {
            Context context = view.getContext();
            error.setVisibility(GONE);
            BigDecimal kg;
            int count, segment;
            try {
                kg = new BigDecimal(weight.getText().toString());
                if (kg.signum() < 0) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                return invalid(weight, context.getString(R.string.set_weight_error));
            }
            try {
                count = Integer.parseInt(reps.getText().toString());
                if (count < 1 || count > 100) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                return invalid(reps, context.getString(R.string.set_reps_error));
            }
            try {
                segment = Integer.parseInt(partial.getText().toString());
                if (segment < 0 || segment > count) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                return invalid(partial, context.getString(R.string.set_partial_error, count));
            }
            return new Values(kg, count, segment);
        }

        void writeFailed() {
            error.setText(R.string.set_edit_failed);
            error.setVisibility(VISIBLE);
            view.post(() -> view.fullScroll(FOCUS_DOWN));
        }
    }
}
