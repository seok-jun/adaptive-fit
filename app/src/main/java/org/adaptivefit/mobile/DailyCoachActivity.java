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
    private LinearLayout details, questions, answer, evidence;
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
        active = null;
        activeLink = null;
        if (live != null) live.set(false);
        live = null;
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
        questions.setVisibility(problem == 0 ? View.VISIBLE : View.GONE);
        message(problem);
    }

    private void preview() {
        if (!resumed) return;
        clearAnswer();
        try {
            availability(unavailable(load().request()));
        } catch (RuntimeException failure) {
            availability(R.string.coaching_read_failed);
        }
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
