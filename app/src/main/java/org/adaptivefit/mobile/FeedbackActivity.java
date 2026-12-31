package org.adaptivefit.mobile;

import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckedTextView;
import android.widget.Spinner;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class FeedbackActivity extends AppThemeActivity {
    static Intent forDay(Context context, LocalDate day) {
        return new Intent(context, FeedbackActivity.class)
                .putExtra("mode", "period")
                .putExtra("day", day.toString())
                .putExtra("unit", FeedbackRepository.Unit.DAY.name());
    }

    interface ModelRunner {
        LocalFeedbackModel.Evidence predict(Context context, FeedbackRepository.Result result) throws Exception;
    }
    static volatile ModelRunner modelRunner = LocalFeedbackModel::predict;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver zoneChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };
    private WorkoutStore workouts;
    private DefaultCoach defaultCoach;
    private CoachingStore coaching;
    private FeedbackRepository repository;
    private FeedbackText format;
    private LinearLayout column;
    private LocalDate day;
    private FeedbackRepository.Unit unit;
    private String mode, key, unsaved;
    private String savedKind;
    private boolean leaving;
    private long id;
    private Inference pending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        workouts = new WorkoutStore(this);
        defaultCoach = new DefaultCoach(this, workouts);
        coaching = new CoachingStore(this);
        repository = new FeedbackRepository(workouts, coaching);
        format = new FeedbackText(this);
        Bundle args = state == null ? getIntent().getExtras() : state;
        if (args == null) args = new Bundle();
        mode = args.getString("mode", "period");
        savedKind = args.getString("savedKind");
        id = args.getLong("id");
        key = args.getString("key");
        unsaved = args.getString("unsaved");
        day = LocalDate.parse(args.getString("day", LocalDate.now().toString()));
        unit = FeedbackRepository.Unit.valueOf(args.getString("unit", "DAY"));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("mode", mode);
        state.putString("savedKind", savedKind);
        state.putLong("id", id);
        state.putString("key", key);
        state.putString("unsaved", unsaved);
        state.putString("day", day.toString());
        state.putString("unit", unit.name());
    }

    @Override protected void onResume() {
        super.onResume();
        leaving = false;
        IntentFilter filter = new IntentFilter(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        registerReceiver(zoneChanged, filter);
        refresh();
    }

    @Override protected void onPause() {
        defaultCoach.unbind();
        unregisterReceiver(zoneChanged);
        cancelInference();
        super.onPause();
    }

    @Override protected void onDestroy() {
        defaultCoach.unbind();
        workouts.close();
        coaching.close();
        super.onDestroy();
    }

    private void layout() {
        defaultCoach.unbind();
        ScrollView scroll = new ScrollView(this);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setFocusableInTouchMode(true);
        Foundation.pad(column, R.dimen.page_margin);
        scroll.addView(column);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    private TextView label(String value, boolean heading) {
        TextView label = Foundation.text(this, heading ? R.style.FitTitle : R.style.FitBody, heading);
        label.setText(value);
        Foundation.add(column, label, R.dimen.space_small);
        return label;
    }

    private Button button(String tag, String value, Runnable action) {
        Button button = new Button(this);
        button.setTag(tag);
        button.setText(value);
        button.setOnClickListener(v -> action.run());
        Foundation.add(column, button, R.dimen.space_small);
        return button;
    }

    private void error(int message) {
        layout();
        label(getString(message), false);
        button("feedback_retry", getString(R.string.feedback_retry), this::refresh);
    }

    private void refresh() {
        cancelInference();
        if ("weight".equals(mode)) {
            try {
                id = workouts.finishWeight(id);
                mode = "receipt";
                savedKind = "weight";
            } catch (RuntimeException failure) {
                error(R.string.coaching_save_failed);
                return;
            }
        }
        if ("weight".equals(savedKind)) setResult(RESULT_OK, new Intent().putExtra("id", id));
        try {
            if ("cardio".equals(mode) && openCardio()) return;
            boolean period = "period".equals(mode);
            FeedbackRepository.Result result = period ? repository.period(day, unit) : repository.receipt(id);
            layout();
            if (period) {
                label(getString(R.string.feedback_period), true);
                controls();
            } else {
                receiptHeader(result.kind(), result);
            }
            label(format.goal(result.goal()), false).setTag("feedback_goal");
            SessionSummaryView summary = new SessionSummaryView(this);
            Foundation.add(column, summary, R.dimen.space_medium);
            boolean infer = result.goal() != null && result.current().hasWorkout();
            summary.showEvidence(named(format.summary(result), result), infer ? getString(R.string.feedback_loading) : "");
            TextView local = Foundation.text(this, R.style.FitLabel, false);
            local.setText(R.string.feedback_local);
            Foundation.add(column, local, R.dimen.space_medium);
            if (infer) {
                pending = new Inference(result, summary);
                pending.start();
            }
        } catch (RuntimeException failure) {
            if (savedKind != null) {
                layout();
                receiptHeader(savedKind, null);
                button("feedback_retry", getString(R.string.feedback_retry), this::refresh);
            } else {
                error("cardio".equals(mode) ? R.string.cardio_reopen : R.string.coaching_read_failed);
            }
        }
    }

    /** Exercise names in bold, so each one's lines can be found while scrolling. */
    private static CharSequence named(String summary, FeedbackRepository.Result result) {
        android.text.SpannableString text = new android.text.SpannableString(summary);
        for (String name : result.current().exercises().keySet()) {
            for (int at = summary.indexOf("\n" + name + " ·"); at >= 0; at = summary.indexOf("\n" + name + " ·", at + 1)) {
                text.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at + 1,
                        at + 1 + name.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return text;
    }

    private void receiptHeader(String kind, FeedbackRepository.Result result) {
        boolean weight = "weight".equals(kind);
        label(getString(weight ? R.string.feedback_weight : R.string.feedback_cardio), true);
        if (result == null) {
            label(getString(R.string.finish_saved), false);
        } else {
            TextView achievement = Foundation.text(this, R.style.FitHeading, false);
            achievement.setTag("finish_achievement");
            achievement.setTextColor(getColor(R.color.active));
            achievement.setText(format.achievement(result.current()));
            Foundation.checkmark(achievement);
            Foundation.add(column, achievement, R.dimen.space_small);
            if (weight) {
                TextView volume = Foundation.text(this, R.style.FitMetric, false);
                volume.setTag("finish_volume");
                volume.setText(Foundation.measurement(format.volume(result.current())));
                volume.setContentDescription(getString(R.string.finish_volume_label, volume.getText()));
                Foundation.add(column, volume, R.dimen.space_small);
            } else {
                label(result.cardioType() == null ? getString(R.string.catalog_unspecified_cardio) : result.cardioType(),
                        false).setTag("feedback_cardio_receipt_type");
            }
            label(FeedbackText.range(result.range()), false);
        }
        receiptAction("finish_home", R.string.finish_home, true, () -> {
            if (leaving) return;
            leaving = true;
            TopLevelTabs.open(this, TopLevelTabs.Tab.HOME, true);
            finish();
        });
        if (weight) receiptAction("finish_cardio", R.string.feedback_new_cardio, false, this::continueCardio);
    }

    private void receiptAction(String tag, int label, boolean primary, Runnable action) {
        Button item = new Button(this);
        item.setTag(tag);
        item.setText(label);
        item.setOnClickListener(view -> action.run());
        Foundation.setAction(item, primary, R.style.FitBody, primary ? R.dimen.rep_touch : R.dimen.touch);
        Foundation.add(column, item, R.dimen.space_small);
    }

    private void continueCardio() {
        if (leaving) return;
        leaving = true;
        try {
            WorkoutTabStatus status = WorkoutTabStatus.read(this);
            if (status.cardioError()) throw new IllegalStateException("Cardio draft unavailable");
            WorkoutStore.CardioDraft draft = status.draft();
            String next = draft == null || draft.completed() ? workouts.newCardio(draft) : draft.key();
            startActivity(new Intent(this, FeedbackActivity.class).putExtra("mode", "cardio").putExtra("key", next));
            finish();
        } catch (RuntimeException failure) {
            leaving = false;
            android.widget.Toast.makeText(this, R.string.cardio_open_failed, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void controls() {
        LinearLayout units = new LinearLayout(this);
        units.setBaselineAligned(false);
        Foundation.add(column, units, R.dimen.space_small);
        Button date = button("feedback_date", getString(R.string.record_date, FeedbackText.date(day)), () -> {
            new DatePickerDialog(this, (view, y, m, d) -> {
                day = LocalDate.of(y, m + 1, d);
                refresh();
            }, day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth()).show();
        });
        EntryStyle.link(date, R.drawable.entry_calendar);
        for (FeedbackRepository.Unit option : FeedbackRepository.Unit.values()) {
            int title = switch (option) {
                case DAY -> R.string.feedback_day;
                case WEEK -> R.string.feedback_week;
                case MONTH -> R.string.feedback_month;
            };
            Button tab = button("feedback_" + option, getString(title), () -> { unit = option; refresh(); });
            column.removeView(tab);
            EntryStyle.choice(tab, option == unit);
            tab.setEnabled(option != unit);
            tab.setTextColor(getColor(option == unit ? R.color.on_active : R.color.ink));
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, -2, 1);
            if (units.getChildCount() > 0) place.setMarginStart(Foundation.size(this, R.dimen.space_small));
            units.addView(tab, place);
        }
    }

    private boolean openCardio() {
        WorkoutStore.CardioInput draft = workouts.cardioInput(key);
        key = draft.key();
        if (draft.receipt() != 0) {
            id = draft.receipt();
            mode = "receipt";
            return false;
        }
        String input = draft.minutes();
        layout();
        label(getString(R.string.feedback_new_cardio), true);
        DefaultCoachView daily = new DefaultCoachView(this, true);
        column.addView(daily);
        defaultCoach.bind(null, daily::show);
        button("daily_entry", getString(R.string.default_coach_change), () -> startActivity(
                new Intent(this, DailyCoachActivity.class).putExtra("cardio", true)));
        TextView typeLabel = label(getString(R.string.catalog_cardio_name), false);
        Spinner type = new Spinner(this, Spinner.MODE_DIALOG);
        type.setId(View.generateViewId());
        type.setTag("feedback_cardio_type");
        type.setPrompt(typeLabel.getText());
        typeLabel.setLabelFor(type.getId());
        type.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        int initial = 0;
        List<CardioTypes.Type> types = draft.types();
        List<String> labels = cardioTypeLabels(this, types);
        for (int index = 0; index < types.size(); index++) {
            if (Objects.equals(draft.type(), types.get(index).id())) initial = index + 1;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels) {
            @Override public View getDropDownView(int position, View recycled, ViewGroup parent) {
                CheckedTextView row = recycled == null ? cardioChoiceRow(parent.getContext())
                        : (CheckedTextView) recycled;
                row.setText(getItem(position));
                return row;
            }
        };
        type.setAdapter(adapter);
        type.setSelection(initial);
        type.setContentDescription(getString(R.string.catalog_cardio_picker_value, typeLabel.getText(), labels.get(initial)));
        column.addView(type);
        TextView typeError = label("", false);
        typeError.setTag("feedback_cardio_type_error");
        typeError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        typeError.setVisibility(View.GONE);
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private int committed = type.getSelectedItemPosition();

            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position == committed) return;
                if (position == 0) {
                    type.setSelection(committed);
                    return;
                }
                try {
                    workouts.selectCardioType(draft.key(), types.get(position - 1).id());
                    committed = position;
                    type.setContentDescription(getString(R.string.catalog_cardio_picker_value,
                            typeLabel.getText(), labels.get(committed)));
                    typeError.setVisibility(View.GONE);
                } catch (RuntimeException failure) {
                    type.setSelection(committed);
                    typeError.setText(R.string.coaching_save_failed);
                    typeError.setVisibility(View.VISIBLE);
                }
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        TextView caption = label(getString(R.string.feedback_minutes), false);
        EditText minutes = new EditText(this);
        minutes.setTag("feedback_minutes");
        minutes.setId(View.generateViewId());
        caption.setLabelFor(minutes.getId());
        minutes.setSingleLine();
        minutes.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        minutes.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        minutes.setText(unsaved == null ? input : unsaved);
        if (unsaved != null) minutes.setError(getString(R.string.cardio_minutes_unsaved));
        column.addView(minutes);
        minutes.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                unsaved = s.toString();
                try {
                    workouts.editCardio(draft.key(), unsaved);
                    minutes.setError(null);
                    unsaved = null;
                } catch (RuntimeException failure) {
                    minutes.setError(getString(R.string.cardio_minutes_unsaved));
                }
            }
        });
        button("feedback_finish_cardio", getString(R.string.feedback_finish_cardio), () -> {
            try {
                int selected = type.getSelectedItemPosition();
                Long selectedId = selected < 1 ? null : types.get(selected - 1).id();
                id = workouts.finishCardio(draft.key(), unsaved, selectedId);
                unsaved = null;
                mode = "receipt";
                savedKind = "cardio";
            } catch (WorkoutStore.CardioSelectionRequired missing) {
                typeError.setText(R.string.catalog_choose_cardio);
                typeError.setVisibility(View.VISIBLE);
                type.requestFocus();
                return;
            } catch (WorkoutStore.CardioSelectionChanged changed) {
                refresh();
                TextView status = column.findViewWithTag("feedback_cardio_type_error");
                if (status != null) {
                    status.setText(R.string.catalog_cardio_changed);
                    status.setVisibility(View.VISIBLE);
                }
                return;
            } catch (NumberFormatException invalid) {
                minutes.setError(getString(R.string.feedback_invalid_minutes));
                return;
            } catch (RuntimeException failure) {
                minutes.setError(getString(R.string.coaching_save_failed));
                return;
            }
            refresh();
        });
        return true;
    }

    static List<String> cardioTypeLabels(Context context, List<CardioTypes.Type> types) {
        String prompt = context.getString(R.string.catalog_choose_cardio);
        String promptKey = ExerciseCatalog.comparisonName(prompt);
        Set<String> names = new HashSet<>();
        for (CardioTypes.Type choice : types) names.add(ExerciseCatalog.comparisonName(choice.name()));
        List<String> labels = new ArrayList<>();
        labels.add(prompt);
        for (CardioTypes.Type choice : types) {
            String label = choice.name();
            if (promptKey.equals(ExerciseCatalog.comparisonName(label))) {
                int suffix = 2;
                do {
                    label = context.getString(R.string.catalog_cardio_distinct_name, choice.name(), suffix++);
                } while (!names.add(ExerciseCatalog.comparisonName(label)));
            }
            labels.add(label);
        }
        return labels;
    }

    private static CheckedTextView cardioChoiceRow(Context context) {
        CheckedTextView row = new CheckedTextView(context);
        row.setTextAppearance(R.style.FitBody);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinHeight(Foundation.size(context, R.dimen.touch));
        int medium = Foundation.size(context, R.dimen.space_medium);
        int small = Foundation.size(context, R.dimen.space_small);
        row.setPaddingRelative(Foundation.size(context, R.dimen.page_margin), small, medium, small);
        int ink = context.getColor(R.color.ink);
        StateListDrawable mark = new StateListDrawable();
        mark.addState(new int[]{android.R.attr.state_checked}, cardioChoiceMark(medium, ink, true));
        mark.addState(new int[0], cardioChoiceMark(medium, ink, false));
        row.setCheckMarkDrawable(mark);
        row.setCheckMarkTintList(null);
        return row;
    }

    private static GradientDrawable cardioChoiceMark(int size, int ink, boolean checked) {
        GradientDrawable mark = new GradientDrawable();
        mark.setShape(GradientDrawable.OVAL);
        mark.setSize(size, size);
        mark.setStroke(Math.max(1, size / 8), ink);
        if (checked) mark.setColor(ink);
        return mark;
    }

    private void cancelInference() {
        if (pending != null) {
            pending.cancel();
            pending = null;
        }
    }

    // Only the UI thread can take ownership of a terminal transition.
    private final class Inference {
        final FeedbackRepository.Result result;
        final SessionSummaryView summary;
        final long deadline = SystemClock.elapsedRealtime() + 2000;
        final Runnable timeout = () -> complete(null);
        Thread worker;

        Inference(FeedbackRepository.Result result, SessionSummaryView summary) {
            this.result = result;
            this.summary = summary;
        }

        void start() {
            ModelRunner runner = modelRunner;
            Context app = getApplicationContext();
            worker = new Thread(() -> {
                LocalFeedbackModel.Evidence evidence = null;
                try {
                    evidence = runner.predict(app, result);
                } catch (Exception failure) {
                    // The local summary remains available on all inference failures.
                }
                LocalFeedbackModel.Evidence output = evidence;
                ui.post(() -> complete(output));
            }, "local-feedback");
            ui.postDelayed(timeout, Math.max(0, deadline - SystemClock.elapsedRealtime()));
            worker.start();
        }

        void cancel() {
            ui.removeCallbacks(timeout);
            worker.interrupt();
        }

        void complete(LocalFeedbackModel.Evidence output) {
            if (pending != this) return;
            boolean onTime = SystemClock.elapsedRealtime() < deadline;
            cancelInference();
            String message = output != null && onTime && output.available(result)
                    ? format.feedback(result, output) : getString(R.string.feedback_fallback);
            summary.showFeedback(message);
        }
    }
}
