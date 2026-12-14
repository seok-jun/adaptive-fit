package org.adaptivefit.mobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.adaptivefit.mobile.MealIntake.Nutrient;

public final class DailyCoachActivity extends AppThemeActivity {
    private WorkoutStore workouts;
    private CoachingStore coaching;
    private DailyGoals goals;
    private String exercise;
    private boolean cardioSelected;
    private boolean selectionUnavailable;
    private Spinner picker;
    private Button retrySelection;
    private List<ExerciseOption> selectionOptions = Collections.emptyList();
    private EditText question;
    private TextView status, connection;
    private LinearLayout details, questions, answer, evidence, nutrition, nutritionPreview;
    private Button nutritionReview;
    private NutritionCoaching.Snapshot nutritionSnapshot;
    private NutritionRequest nutritionPending;
    private int nutritionLoad;
    private boolean workoutQuestionsAvailable;
    private DailyCoach.Request active;
    private CoachLink.Link activeLink;
    private long activeRevision;
    private Thread worker;
    // Cleared with the answer, so a question that is no longer on screen is not sent.
    private AtomicBoolean live;
    private boolean resumed;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> {
        clearAnswer();
        message(R.string.coach_error_timeout);
    };
    private final BroadcastReceiver clockChange = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { preview(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        workouts = new WorkoutStore(this);
        coaching = new CoachingStore(this);
        goals = new DailyGoals(workouts);
        ScrollView scroll = new ScrollView(this);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            scroll.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setFocusableInTouchMode(true);
        Foundation.pad(column, R.dimen.page_margin);
        scroll.addView(column);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
        label(column, getString(R.string.daily_coach_title), true);
        connection = label(column, "", false);
        connection.setTag("daily_connection");
        button(column, R.string.coach_settings_open, "daily_settings",
                () -> startActivity(new Intent(this, CoachSettingsActivity.class)));
        exercise = state == null ? getIntent().getStringExtra("exercise") : state.getString("exercise");
        cardioSelected = state == null ? getIntent().getBooleanExtra("cardio", false)
                : state.getBoolean("cardioSelected", exercise == null);
        picker = new Spinner(this);
        picker.setTag("daily_exercise");
        picker.setContentDescription(getString(R.string.choose_exercise));
        Foundation.add(column, picker, R.dimen.space_small);
        retrySelection = button(column, R.string.feedback_retry, "daily_selection_retry", () -> {
            readSelection();
            preview();
        });
        readSelection();
        details = section(column, "daily_details");
        questions = section(column, "daily_questions");
        question = field(questions, R.string.daily_coach_question, "daily_question", InputType.TYPE_CLASS_TEXT,
                state == null ? "" : state.getString("question", ""));
        button(questions, R.string.daily_coach_ask, "daily_ask", this::ask);
        label(questions, getString(R.string.daily_coach_examples), false);
        int[] suggestions = {R.string.daily_coach_suggest_goal, R.string.daily_coach_suggest_yesterday};
        for (int i = 0; i < suggestions.length; i++) {
            int prompt = suggestions[i];
            button(questions, prompt, "daily_suggest_" + i, () -> {
                question.setText(prompt);
                ask();
            });
        }
        label(column, getString(R.string.nutrition_coach_title), true);
        nutrition = section(column, "nutrition_coach_local");
        nutritionReview = button(column, R.string.nutrition_coach_review, "nutrition_review", this::reviewNutrition);
        nutritionReview.setVisibility(View.GONE);
        nutritionPreview = section(column, "nutrition_coach_preview");
        status = label(column, "", false);
        status.setTag("daily_status");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        answer = section(column, "daily_answer");
        evidence = section(column, "daily_evidence");
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                int current = parent.getSelectedItemPosition();
                if (selectionUnavailable || current < 0 || current >= selectionOptions.size()) return;
                String selected = selectionOptions.get(current).key();
                if (!Objects.equals(selected, exercise)) {
                    exercise = selected;
                    cardioSelected = exercise == null;
                    describeSelection(selectionOptions.get(current));
                    preview();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        question.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (active != null) {
                    clearAnswer();
                    message(0);
                }
            }
        });
    }

    private record ExerciseOption(String key, String label) {}

    private void readSelection() {
        List<ExerciseOption> options;
        int selected = -1;
        try {
            options = exerciseOptions();
            for (int index = 0; index < options.size(); index++) {
                String key = options.get(index).key();
                if (cardioSelected ? key == null : exercise == null || exercise.equals(key)) {
                    selected = index;
                    break;
                }
            }
        } catch (RuntimeException failure) {
            options = Collections.emptyList();
        }
        selectionUnavailable = selected < 0;
        picker.setEnabled(!selectionUnavailable);
        if (selectionUnavailable) return;

        exercise = options.get(selected).key();
        cardioSelected = exercise == null;
        selectionOptions = options;
        List<String> labels = new ArrayList<>();
        for (ExerciseOption option : options) labels.add(option.label());
        ArrayAdapter<String> choices = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels) {
            @Override public View getView(int position, View row, ViewGroup parent) {
                TextView item = (TextView) super.getView(position, row, parent);
                item.setSingleLine(false);
                item.setEllipsize(null);
                Foundation.koreanLines(item);
                return item;
            }

            @Override public View getDropDownView(int position, View row, ViewGroup parent) {
                TextView item = (TextView) super.getDropDownView(position, row, parent);
                item.setSingleLine(false);
                item.setEllipsize(null);
                Foundation.koreanLines(item);
                item.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
                return item;
            }
        };
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(choices);
        picker.setSelection(selected);
        describeSelection(options.get(selected));
    }

    private void describeSelection(ExerciseOption option) {
        picker.setContentDescription(getString(R.string.catalog_coach_selection,
                getString(R.string.choose_exercise), option.label()));
    }

    private List<ExerciseOption> exerciseOptions() {
        List<String> keys = new ArrayList<>();
        Set<String> rawNames = new HashSet<>();
        for (ExerciseCatalog.Entry entry : workouts.catalogForScreen()) {
            if (entry.hidden() && !entry.name().equals(exercise)) continue;
            keys.add(entry.name());
            rawNames.add(ExerciseCatalog.comparisonName(entry.name()));
        }
        String cardio = getString(R.string.daily_coach_cardio);
        String cardioName = ExerciseCatalog.comparisonName(cardio);
        Set<String> used = new HashSet<>();
        used.add(cardioName);
        List<ExerciseOption> options = new ArrayList<>();
        for (String key : keys) {
            boolean cardioCollision = cardioName.equals(ExerciseCatalog.comparisonName(key));
            String base = cardioCollision ? getString(R.string.catalog_coach_weight_name, key) : key;
            String label = base;
            int suffix = 2;
            while (used.contains(ExerciseCatalog.comparisonName(label))
                    || ((cardioCollision || suffix > 2) && rawNames.contains(ExerciseCatalog.comparisonName(label)))) {
                label = getString(R.string.catalog_coach_distinct_name, base, suffix++);
            }
            used.add(ExerciseCatalog.comparisonName(label));
            options.add(new ExerciseOption(key, label));
        }
        options.add(new ExerciseOption(null, cardio));
        return options;
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        registerReceiver(clockChange, filter);
        preview();
    }

    @Override protected void onPause() {
        resumed = false;
        nutritionLoad++;
        unregisterReceiver(clockChange);
        clearAnswer();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("exercise", exercise);
        state.putBoolean("cardioSelected", cardioSelected);
        state.putString("question", question.getText().toString());
    }

    @Override protected void onDestroy() {
        workouts.close();
        coaching.close();
        super.onDestroy();
    }

    private TextView label(LinearLayout column, String value, boolean heading) {
        TextView view = Foundation.text(this, heading ? R.style.FitHeading : R.style.FitBody, heading);
        view.setText(value);
        Foundation.add(column, view, R.dimen.space_small);
        return view;
    }

    private LinearLayout section(LinearLayout column, String tag) {
        LinearLayout child = new LinearLayout(this);
        child.setOrientation(LinearLayout.VERTICAL);
        child.setTag(tag);
        column.addView(child);
        return child;
    }

    private Button button(LinearLayout column, int text, String tag, Runnable action) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        Foundation.koreanLines(view);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        }
        view.setTag(tag);
        view.setOnClickListener(v -> action.run());
        Foundation.add(column, view, R.dimen.space_small);
        return view;
    }

    private EditText field(LinearLayout column, int caption, String tag, int type, String value) {
        TextView title = label(column, getString(caption), false);
        EditText view = new EditText(this);
        view.setId(View.generateViewId());
        title.setLabelFor(view.getId());
        view.setTag(tag);
        view.setSingleLine(true);
        view.setInputType(type);
        view.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        view.setText(value);
        column.addView(view);
        return view;
    }

    private void message(int resource) {
        status.setVisibility(resource == 0 ? View.GONE : View.VISIBLE);
        if (resource != 0) status.setText(resource);
    }

    private void clearAnswer() {
        synchronized (CoachSettings.LOCK) {
            active = null;
            activeLink = null;
            nutritionPending = null;
            if (live != null) live.set(false);
            live = null;
        }
        nutritionPreview.removeAllViews();
        ui.removeCallbacks(timeout);
        if (worker != null) {
            worker.interrupt();
            CoachHttp.abort(worker);
            worker = null;
        }
        answer.removeAllViews();
    }

    private String targetText(DailyCoach.Target target) {
        return exercise == null ? getString(R.string.daily_coach_minutes_target, target.minutes())
                : getString(R.string.daily_coach_weight_target, target.kg().toPlainString(), target.reps(), target.sets());
    }

    private DailyGoals.Snapshot load() {
        details.removeAllViews();
        evidence.removeAllViews();
        if (selectionUnavailable) throw new IllegalStateException("Catalog selection unavailable");
        CoachSettings.Connection saved = CoachSettings.active(this);
        connection.setText(saved == null ? getString(R.string.coach_settings_none)
                : saved.consented ? getString(R.string.coach_settings_current, CoachLink.label(this, saved))
                : getString(R.string.coach_settings_revoked, CoachLink.label(this, saved)));
        ZoneId zone = ZoneId.systemDefault();
        DailyGoals.Snapshot snapshot = goals.snapshot(exercise, question.getText().toString(), coaching.goal(),
                LocalDate.now(zone), zone);
        DailyCoach.Request request = snapshot.request();
        label(details, getString(R.string.daily_coach_date, FeedbackText.date(request.day())), false);
        if (request.goal() != null) {
            label(details, new FeedbackText(this).goal(request.goal()), false);
        } else {
            label(details, getString(R.string.daily_coach_need_goal), false);
            button(details, R.string.daily_coach_pick_goal, "daily_pick_goal",
                    () -> startActivity(new Intent(this, BodyProfileActivity.class)));
        }
        if (request.todayTarget() != null)
            label(details, getString(R.string.daily_coach_today, targetText(request.todayTarget())), false);
        if (request.yesterdayTarget() != null)
            label(details, getString(R.string.daily_coach_yesterday, targetText(request.yesterdayTarget())), false);
        label(evidence, getString(R.string.daily_coach_recent), true);
        String yesterday = DailyGoals.totalRef(exercise, request.day().minusDays(1));
        boolean hasYesterday = false;
        for (DailyCoach.Evidence fact : request.evidence()) {
            label(evidence, FeedbackText.evidence(fact.text(), zone), false);
            if (yesterday.equals(fact.ref())) hasYesterday = true;
        }
        if (!hasYesterday) label(evidence, getString(R.string.daily_coach_unconfirmed), false);
        return snapshot;
    }

    private int unavailable(DailyCoach.Request request) {
        if (CoachSettings.generation(this) == null) return R.string.daily_coach_no_provider;
        if (request.goal() == null) return R.string.daily_coach_goal_for_questions;
        if (request.evidence().isEmpty())
            return exercise == null ? R.string.daily_coach_no_cardio : R.string.daily_coach_no_weight;
        return 0;
    }

    private void availability(int problem) {
        retrySelection.setVisibility(problem == R.string.coaching_read_failed ? View.VISIBLE : View.GONE);
        workoutQuestionsAvailable = problem == 0;
        questions.setVisibility(workoutQuestionsAvailable ? View.VISIBLE : View.GONE);
        nutritionReviewAvailable();
        message(problem);
    }

    private void preview() {
        if (!resumed) return;
        clearAnswer();
        loadNutrition();
        try {
            availability(unavailable(load().request()));
        } catch (RuntimeException failure) {
            availability(R.string.coaching_read_failed);
        }
    }

    private record NutritionRequest(DailyCoach.Request request, CoachLink.Link link,
                                    NutritionCoaching.Snapshot snapshot) {}

    private void loadNutrition() {
        int reading = ++nutritionLoad;
        nutritionSnapshot = null;
        nutritionReviewAvailable();
        nutrition.removeAllViews();
        label(nutrition, getString(R.string.nutrition_coach_loading), false);
        ZoneId zone = ZoneId.systemDefault();
        LocalDate day = LocalDate.now(zone);
        Context app = getApplicationContext();
        new Thread(() -> {
            NutritionCoaching.Snapshot result = NutritionCoaching.read(app, day);
            ui.post(() -> {
                if (!resumed || reading != nutritionLoad) return;
                if (!zone.equals(ZoneId.systemDefault()) || !day.equals(LocalDate.now(zone))) {
                    preview();
                    return;
                }
                nutritionSnapshot = result;
                showNutrition(result);
                nutritionReviewAvailable();
            });
        }, "nutrition-coaching-read").start();
    }

    private void nutritionReviewAvailable() {
        nutritionReview.setVisibility(workoutQuestionsAvailable && nutritionSnapshot != null
                && nutritionSnapshot.shareable() != null ? View.VISIBLE : View.GONE);
    }

    private void showNutrition(NutritionCoaching.Snapshot snapshot) {
        nutrition.removeAllViews();
        var report = snapshot.report();
        switch (report.goal().status()) {
            case UNREADABLE -> label(nutrition, getString(R.string.nutrition_goal_unreadable), false);
            case ACTIVE -> showGoalComparison(report);
            case ABSENT -> showWeekComparison(report);
        }
        if (report.goal().status() == NutritionGoalStore.Status.UNREADABLE || snapshot.stamp() < 0
                || report.days().stream().anyMatch(NutritionCoaching.Day::energyReadError)) {
            label(nutrition, getString(R.string.nutrition_coach_unavailable), false);
            button(nutrition, R.string.nutrition_goal_retry, "nutrition_retry", this::preview);
        }
    }

    private void showGoalComparison(NutritionCoaching.Report report) {
        label(nutrition, getString(R.string.nutrition_coach_goal_source, FeedbackText.date(report.goal().day()),
                FeedbackText.date(report.goal().effectiveDay())), false);
        var day = report.days().get(0);
        for (Nutrient nutrient : NutritionCoaching.NUTRIENTS) {
            if (report.goal().goal().amount(nutrient) == null) continue;
            var comparison = report.comparisons().get(nutrient);
            String text = comparison == null
                    ? getString(R.string.nutrition_coach_excluded, getString(nutrientName(nutrient)),
                            mealReason(day.status(nutrient)))
                    : getString(R.string.nutrition_coach_goal_comparison, getString(nutrientName(nutrient)),
                            amount(nutrient, comparison.total()), amount(nutrient, comparison.target()),
                            amount(nutrient, comparison.delta()));
            label(nutrition, text, false);
        }
        label(nutrition, getString(report.comparisons().isEmpty()
                ? R.string.nutrition_coach_need_goal_day : R.string.nutrition_coach_local_action), false);
    }

    private void showWeekComparison(NutritionCoaching.Report report) {
        LocalDate end = report.goal().day();
        label(nutrition, getString(R.string.nutrition_coach_week_source,
                nutritionPeriod(end.minusDays(NutritionCoaching.DAYS - 1), end)), false);
        var week = report.week();
        label(nutrition, getString(R.string.nutrition_coach_days, week.pairedDays(), NutritionCoaching.DAYS), false);
        if (week.pairedDays() >= NutritionCoaching.MIN_PAIRED_DAYS) {
            label(nutrition, getString(R.string.nutrition_coach_week_average,
                    amount(Nutrient.CALORIES, week.averageIntake()), amount(Nutrient.CALORIES, week.averageEnergy())),
                    false);
            label(nutrition, getString(R.string.nutrition_coach_local_action), false);
        } else {
            label(nutrition, getString(R.string.nutrition_coach_need_week, NutritionCoaching.MIN_PAIRED_DAYS), false);
        }
        for (var day : report.days()) {
            if (NutritionCoaching.difference(day) != null) continue;
            String reason = day.status(Nutrient.CALORIES) == NutritionCoaching.MealStatus.COMPLETE
                    ? energyReason(day) : mealReason(day.status(Nutrient.CALORIES));
            label(nutrition, getString(R.string.nutrition_coach_excluded, FeedbackText.date(day.date()), reason), false);
        }
    }

    private String energyReason(NutritionCoaching.Day day) {
        var estimate = day.energy();
        if (estimate == null || !day.date().equals(estimate.date()) || estimate.unavailableReason() == null) {
            return getString(R.string.nutrition_coach_no_energy);
        }
        if (estimate.unavailableReason() == DailyEnergyExpenditure.UnavailableReason.NOT_APPLICABLE) {
            return getString(R.string.nutrition_coach_energy_not_applicable);
        }
        return getString(EnergyExpenditureActivity.reasonMessage(estimate.unavailableReason()));
    }

    private String mealReason(NutritionCoaching.MealStatus status) {
        return getString(switch (status) {
            case UNREADABLE -> R.string.nutrition_coach_meal_unreadable;
            case UNRECORDED -> R.string.nutrition_coach_meal_unrecorded;
            case UNFINISHED -> R.string.nutrition_coach_meal_unfinished;
            case UNKNOWN -> R.string.nutrition_coach_meal_unknown;
            case PARTIAL -> R.string.nutrition_coach_meal_partial;
            case COMPLETE -> throw new IllegalArgumentException("Completed meal has no exclusion reason");
        });
    }

    private int nutrientName(Nutrient nutrient) {
        return switch (nutrient) {
            case CALORIES -> R.string.nutrition_coach_calories;
            case CARBOHYDRATE -> R.string.nutrition_coach_carbohydrate;
            case PROTEIN -> R.string.nutrition_coach_protein;
            case FAT -> R.string.nutrition_coach_fat;
            default -> throw new IllegalArgumentException("Unsupported coaching nutrient");
        };
    }

    private String amount(Nutrient nutrient, BigDecimal value) {
        return getString(nutrient == Nutrient.CALORIES
                ? R.string.nutrition_coach_kcal : R.string.nutrition_coach_grams, EnergyComparison.number(value));
    }

    private String nutritionPeriod(LocalDate start, LocalDate end) {
        return start.equals(end) ? FeedbackText.date(end)
                : getString(R.string.nutrition_coach_period, FeedbackText.date(start), FeedbackText.date(end));
    }

    private String nutritionSummary(NutritionCoaching.Summary summary) {
        return getString(R.string.nutrition_coach_summary,
                nutritionPeriod(summary.startDate(), summary.endDate()), summary.completedDays());
    }

    private void reviewNutrition() {
        clearAnswer();
        if (nutritionSnapshot == null || nutritionSnapshot.shareable() == null) return;
        DailyCoach.Request request;
        try {
            request = load().request();
        } catch (RuntimeException failure) {
            availability(R.string.coaching_read_failed);
            return;
        }
        int problem = unavailable(request);
        CoachLink.Link link = problem == 0 ? CoachLink.connect(this) : null;
        if (link == null) {
            availability(problem == 0 ? R.string.daily_coach_no_provider : problem);
            return;
        }
        var summary = nutritionSnapshot.shareable();
        var pending = new NutritionRequest(request.withNutrition(summary), link, nutritionSnapshot);
        if (!request.day().equals(summary.endDate()) || !CoachLink.publishNutrition(this, link, pending.request(),
                pending.snapshot(), () -> resumed, () -> nutritionPending = pending)) {
            nutritionChanged();
            return;
        }
        message(0);
        label(nutritionPreview, getString(R.string.nutrition_coach_preview_title), true);
        label(nutritionPreview, nutritionSummary(summary), false);
        for (Nutrient nutrient : NutritionCoaching.NUTRIENTS) {
            BigDecimal total = summary.totals().get(nutrient);
            if (total == null) continue;
            BigDecimal delta = summary.goalDeltas().get(nutrient);
            label(nutritionPreview, delta == null
                    ? getString(R.string.nutrition_coach_preview_total, getString(nutrientName(nutrient)),
                            amount(nutrient, total))
                    : getString(R.string.nutrition_coach_preview_delta, getString(nutrientName(nutrient)),
                            amount(nutrient, total), amount(nutrient, delta)), false);
        }
        CoachSettings.Connection recipient = link.connection();
        String effort = CoachSettings.displayEffort(recipient.effort);
        label(nutritionPreview, getString(R.string.nutrition_coach_recipient,
                recipient.vendor == CoachModels.Vendor.OPENAI ? "OpenAI" : "Claude",
                recipient.model, effort == null ? getString(R.string.nutrition_coach_default_effort) : effort), false);
        label(nutritionPreview, getString(R.string.nutrition_coach_send_notice), false);
        button(nutritionPreview, R.string.nutrition_coach_send, "nutrition_send", () -> sendNutrition(pending));
        button(nutritionPreview, R.string.nutrition_coach_cancel, "nutrition_cancel", () -> {
            clearAnswer();
            message(0);
        });
        nutritionPreview.getChildAt(0).sendAccessibilityEvent(
                android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
    }

    private void nutritionChanged() {
        preview();
        message(R.string.nutrition_coach_changed);
    }

    private void sendNutrition(NutritionRequest pending) {
        if (nutritionPending != pending) return;
        var request = pending.request();
        var wanted = new AtomicBoolean(true);
        if (!CoachLink.publishNutrition(this, pending.link(), request, pending.snapshot(),
                () -> resumed && nutritionPending == pending && Objects.equals(request.exercise(), exercise), () -> {
                    nutritionPending = null;
                    active = request;
                    activeLink = pending.link();
                    live = wanted;
                })) {
            nutritionChanged();
            return;
        }
        nutritionPreview.removeAllViews();
        message(R.string.daily_coach_wait);
        button(answer, R.string.nutrition_coach_stop, "nutrition_stop", () -> {
            clearAnswer();
            message(R.string.nutrition_coach_stopped);
        });
        Context app = getApplicationContext();
        worker = new Thread(() -> {
            DailyCoach.Response response = null;
            DailyCoach.Failure.Kind kind = null;
            try {
                response = CoachLink.sendNutrition(app, pending.link(), request, pending.snapshot(), wanted::get);
            } catch (Exception failure) {
                kind = DailyCoach.Failure.of(failure);
            }
            DailyCoach.Response result = response;
            DailyCoach.Failure.Kind error = kind;
            ui.post(() -> receiveNutrition(pending, result, error));
        }, "nutrition-coaching-send");
        ui.postDelayed(timeout, DefaultCoach.TIMEOUT_MS);
        worker.start();
    }

    private void receiveNutrition(NutritionRequest approved, DailyCoach.Response response,
                                  DailyCoach.Failure.Kind error) {
        DailyCoach.Request request = approved.request();
        if (!resumed || active != request) return;
        ui.removeCallbacks(timeout);
        worker = null;
        if (response == null || !response.valid(request)) {
            if (error == DailyCoach.Failure.Kind.CHANGED) nutritionChanged();
            else {
                clearAnswer();
                message(DefaultCoachView.failure(error, R.string.daily_coach_failed));
            }
            return;
        }
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        var summary = request.nutrition();
        String firstEvidence = null;
        TextView feedback = label(result, "", true);
        feedback.setTag("nutrition_feedback");
        LinearLayout citations = section(result, "daily_citations");
        label(citations, getString(R.string.daily_coach_citations), true);
        int source = summary.goalDeltas().isEmpty() ? R.string.nutrition_coach_answer_week_source
                : R.string.nutrition_coach_answer_source;
        label(citations, getString(source, nutritionSummary(summary)), false);
        for (DailyCoach.Evidence fact : request.evidence()) {
            if (!response.refs().contains(fact.ref())) continue;
            String reference = FeedbackText.evidence(fact.text(), request.zone());
            if (firstEvidence == null) firstEvidence = reference;
            label(citations, reference, false);
        }
        feedback.setText(nutritionFeedback(summary, firstEvidence));
        if (!CoachLink.publishNutrition(this, approved.link(), request, approved.snapshot(),
                () -> resumed && active == request && live != null && live.get()
                        && Objects.equals(request.exercise(), exercise), () -> {
                    message(0);
                    answer.removeAllViews();
                    answer.addView(result);
                })) nutritionChanged();
    }

    private String nutritionFeedback(NutritionCoaching.Summary summary, String workout) {
        String range = nutritionSummary(summary);
        if (summary.goalDeltas().isEmpty()) {
            int text = summary.cue() == NutritionCoaching.Cue.REVIEW_WEEK
                    ? R.string.nutrition_coach_answer_week : R.string.nutrition_coach_answer_week_full;
            return getString(text, range, amount(Nutrient.CALORIES, NutritionCoaching.average(
                    summary.totals().get(Nutrient.CALORIES), summary.completedDays())), workout);
        }
        boolean difference = summary.cue() == NutritionCoaching.Cue.REVIEW_GOAL;
        for (Nutrient nutrient : NutritionCoaching.NUTRIENTS) {
            BigDecimal delta = summary.goalDeltas().get(nutrient);
            if (delta == null || (difference && delta.signum() == 0)) continue;
            return getString(difference ? R.string.nutrition_coach_answer_goal : R.string.nutrition_coach_answer_match,
                    range, getString(nutrientName(nutrient)), amount(nutrient, summary.totals().get(nutrient)),
                    amount(nutrient, delta), workout);
        }
        throw new IllegalStateException("Missing verified nutrition comparison");
    }

    private void ask() {
        clearAnswer();
        if (question.getText().toString().trim().isEmpty()) {
            question.setError(getString(R.string.daily_coach_empty));
            return;
        }
        DailyGoals.Snapshot snapshot;
        try {
            snapshot = load();
        } catch (RuntimeException failure) {
            availability(R.string.coaching_read_failed);
            return;
        }
        DailyCoach.Request request = snapshot.request();
        int problem = unavailable(request);
        CoachLink.Link link = problem == 0 ? CoachLink.connect(this) : null;
        if (problem != 0 || link == null) {
            availability(problem != 0 ? problem : R.string.daily_coach_no_provider);
            return;
        }
        active = request;
        activeLink = link;
        activeRevision = snapshot.revision();
        AtomicBoolean wanted = new AtomicBoolean(true);
        live = wanted;
        message(R.string.daily_coach_wait);
        Context app = getApplicationContext();
        worker = new Thread(() -> {
            DailyCoach.Response response = null;
            DailyCoach.Failure.Kind kind = null;
            try {
                // Each explicit question is its own billed call and can be retried after a failure.
                response = CoachLink.send(app, link, request, wanted::get);
            } catch (Exception failure) {
                kind = DailyCoach.Failure.of(failure);
            }
            DailyCoach.Response result = response;
            DailyCoach.Failure.Kind error = kind;
            ui.post(() -> receive(request, result, error));
        }, "daily-coaching");
        ui.postDelayed(timeout, DefaultCoach.TIMEOUT_MS);
        worker.start();
    }

    private boolean current(DailyCoach.Request request) {
        if (active != request || !resumed) return false;
        ZoneId zone = ZoneId.systemDefault();
        try {
            if (!activeLink.valid(this)) {
                preview();
                message(R.string.coach_error_changed);
                return false;
            }
            if (request.zone().equals(zone) && request.day().equals(LocalDate.now(zone))
                    && Objects.equals(request.exercise(), exercise) && Objects.equals(request.goal(), coaching.goal())
                    && request.question().equals(question.getText().toString())) return true;
            preview();
            message(R.string.daily_coach_changed);
        } catch (RuntimeException failure) {
            clearAnswer();
            availability(R.string.coaching_read_failed);
        }
        return false;
    }

    private void receive(DailyCoach.Request request, DailyCoach.Response response, DailyCoach.Failure.Kind error) {
        if (!current(request)) return;
        ui.removeCallbacks(timeout);
        worker = null;
        if (response == null || !response.valid(request)) {
            clearAnswer();
            message(DefaultCoachView.failure(error, R.string.daily_coach_failed));
            return;
        }
        message(0);
        label(answer, response.feedback(), true).setTag("daily_feedback");
        LinearLayout citations = section(answer, "daily_citations");
        label(citations, getString(R.string.daily_coach_citations), true);
        for (DailyCoach.Evidence fact : request.evidence()) {
            if (response.refs().contains(fact.ref())) label(citations, FeedbackText.evidence(fact.text(), request.zone()), false);
        }
        if (response.proposal() != null) editor(request, response.proposal());
    }

    private void editor(DailyCoach.Request request, DailyCoach.Target target) {
        label(answer, getString(R.string.daily_coach_target), true);
        int number = InputType.TYPE_CLASS_NUMBER;
        if (exercise == null) {
            EditText minutes = field(answer, R.string.daily_coach_target_minutes, "daily_minutes", number,
                    Integer.toString(target.minutes()));
            button(answer, R.string.daily_coach_apply, "daily_apply", () -> {
                try {
                    save(request, new DailyCoach.Target(null, 0, 0, Integer.parseInt(minutes.getText().toString())));
                } catch (IllegalArgumentException invalid) {
                    minutes.setError(getString(R.string.feedback_invalid_minutes));
                }
            });
        } else {
            EditText kg = field(answer, R.string.daily_coach_target_kg, "daily_kg",
                    number | InputType.TYPE_NUMBER_FLAG_DECIMAL, target.kg().toPlainString());
            EditText reps = field(answer, R.string.daily_coach_target_reps, "daily_reps", number,
                    Integer.toString(target.reps()));
            EditText sets = field(answer, R.string.daily_coach_target_sets, "daily_sets", number,
                    Integer.toString(target.sets()));
            button(answer, R.string.daily_coach_apply, "daily_apply", () -> {
                try {
                    save(request, new DailyCoach.Target(new BigDecimal(kg.getText().toString()),
                            Integer.parseInt(reps.getText().toString()), Integer.parseInt(sets.getText().toString()), 0));
                } catch (IllegalArgumentException invalid) {
                    message(R.string.daily_coach_bad_target);
                }
            });
        }
    }

    private void save(DailyCoach.Request request, DailyCoach.Target target) {
        if (!current(request)) return;
        if (!target.valid(exercise == null)) throw new IllegalArgumentException("Invalid target");
        try {
            // Generation and the goal row revision are checked together with the write.
            synchronized (CoachSettings.LOCK) {
                if (!activeLink.valid(this)) {
                    preview();
                    message(R.string.coach_error_changed);
                    return;
                }
                goals.saveIf(exercise, request.day(), target, activeRevision);
            }
        } catch (DailyGoals.Conflict changed) {
            preview();
            message(R.string.daily_coach_target_changed);
            return;
        } catch (RuntimeException failure) {
            message(R.string.coaching_save_failed);
            return;
        }
        preview();
        message(R.string.daily_coach_applied);
    }
}
