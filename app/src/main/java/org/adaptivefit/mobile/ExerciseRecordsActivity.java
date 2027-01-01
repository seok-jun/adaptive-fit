package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.math.BigDecimal;
import java.math.MathContext;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.StringJoiner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.adaptivefit.mobile.DashboardAggregation.SetPoint;
import static org.adaptivefit.mobile.ExerciseRecordsData.Category;
import static org.adaptivefit.mobile.ExerciseRecordsData.Period;

public final class ExerciseRecordsActivity extends AppThemeActivity {
    private static final String EXERCISE = "exercise";
    private static final String PART = "part";
    private static final String COACHED_AT = "coachedAt";
    private static final String CITATIONS = "citations";
    private static final String CARDIO_WEEKS = "cardioEvidenceWeeks";

    private static Category lastCategory = Category.WEIGHT;
    private static ExerciseBodyPart lastPart;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<Long> evidence = new HashSet<>();
    private final Set<LocalDate> cardioWeeks = new TreeSet<>(Comparator.reverseOrder());
    private final Set<LocalDate> cardioEvidenceDates = new HashSet<>();
    private ExerciseRecordsRepository repository;
    private ExerciseRecordsData data;
    private Category category;
    private ExerciseBodyPart part;
    private String exercise;
    private String coachedAt;
    private Period period = Period.EIGHT;
    private boolean expanded;
    private boolean chooseEvidencePeriod;
    private int generation;
    private int listScroll;
    private int restoreScroll;
    private ScrollView scroll;
    private LinearLayout column;

    public static Intent intent(Context context) {
        return new Intent(context, ExerciseRecordsActivity.class);
    }

    public static Intent bodyPartIntent(Context context, ExerciseBodyPart part) {
        return intent(context).putExtra(PART, part.name());
    }

    public static Intent evidenceIntent(Context context, String exercise, LocalDate coachedAt, long[] citedIds) {
        return intent(context).putExtra(EXERCISE, exercise)
                .putExtra(COACHED_AT, coachedAt.toString()).putExtra(CITATIONS, citedIds.clone());
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (repository == null) repository = new ExerciseRecordsRepository(this, new GoalAchievementRecords());
        Intent intent = getIntent();
        Bundle input = state != null ? state : intent.getExtras();
        category = lastCategory;
        part = lastPart;
        if (input != null) {
            exercise = input.getString(EXERCISE);
            coachedAt = input.getString(COACHED_AT);
            long[] ids = input.getLongArray(CITATIONS);
            if (ids != null) for (long id : ids) if (id > 0) evidence.add(id);
            if (state != null) {
                if (state.getBoolean("weight")) category = Category.WEIGHT;
                else if (state.getBoolean("cardioUnspecified")) category = Category.CARDIO_UNSPECIFIED;
                else category = state.containsKey("cardioTypeId")
                        ? Category.cardio(state.getLong("cardioTypeId")) : Category.CARDIO_ALL;
                part = part(state.getString(PART));
                period = Period.valueOf(state.getString("period", Period.EIGHT.name()));
                expanded = state.getBoolean("expanded");
                chooseEvidencePeriod = state.getBoolean("chooseEvidencePeriod");
                ArrayList<String> weeks = state.getStringArrayList(CARDIO_WEEKS);
                if (weeks != null) for (String week : weeks) cardioWeeks.add(LocalDate.parse(week));
                listScroll = state.getInt("listScroll");
                restoreScroll = state.getInt("scroll");
            } else if (intent.hasExtra(COACHED_AT) && exercise == null) {
                category = Category.CARDIO_ALL;
                chooseEvidencePeriod = !evidence.isEmpty();
            } else if (intent.hasExtra(PART) || exercise != null) {
                category = Category.WEIGHT;
                part = part(input.getString(PART));
                chooseEvidencePeriod = !evidence.isEmpty();
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
    }

    // Instrumentation supplies synthetic goal results before Activity creation.
    void useRepository(ExerciseRecordsRepository repository) { this.repository = repository; }

    private static ExerciseBodyPart part(String name) {
        for (ExerciseBodyPart value : ExerciseBodyPart.values()) if (value.name().equals(name)) return value;
        return null;
    }

    @Override protected void onResume() {
        super.onResume();
        if (data != null && scroll != null) restoreScroll = scroll.getScrollY();
        load();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("weight", category.weights());
        state.putBoolean("cardioUnspecified", category.unspecified());
        if (category.cardioType() != null) state.putLong("cardioTypeId", category.cardioType());
        state.putString(PART, part == null ? null : part.name());
        state.putString(EXERCISE, exercise);
        state.putString(COACHED_AT, coachedAt);
        long[] ids = new long[evidence.size()];
        int index = 0;
        for (long id : evidence) ids[index++] = id;
        state.putLongArray(CITATIONS, ids);
        ArrayList<String> weeks = new ArrayList<>();
        for (LocalDate week : cardioWeeks) weeks.add(week.toString());
        state.putStringArrayList(CARDIO_WEEKS, weeks);
        state.putString("period", period.name());
        state.putBoolean("expanded", expanded);
        state.putBoolean("chooseEvidencePeriod", chooseEvidencePeriod);
        state.putInt("listScroll", listScroll);
        state.putInt("scroll", data == null || scroll == null ? restoreScroll : scroll.getScrollY());
    }

    @Override protected void onDestroy() {
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }

    // API 33+ handles gestures through the platform dispatcher registered in onCreate.
    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (Build.VERSION.SDK_INT < 33) back();
    }

    @Override protected void goBack() { back(); }

    private void back() {
        if (exercise == null || data == null) {
            finish();
        } else {
            exercise = null;
            evidence.clear();
            coachedAt = null;
            renderAt(listScroll);
        }
    }

    private void load() {
        int request = ++generation;
        data = null;
        layout(R.string.records_title);
        label(column, R.style.FitBody, getString(R.string.records_loading), "records_loading");
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        Set<Long> cardioIds = Category.CARDIO_ALL.equals(category) ? new HashSet<>(evidence) : Collections.emptySet();
        worker.execute(() -> {
            try {
                ExerciseRecordsData result = cardioIds.isEmpty() ? repository.read(today, zone)
                        : repository.read(today, zone, cardioIds);
                runOnUiThread(() -> {
                    if (request != generation || isFinishing()) return;
                    bind(result);
                });
            } catch (RuntimeException failure) {
                runOnUiThread(() -> {
                    if (request != generation || isFinishing()) return;
                    layout(R.string.records_title);
                    label(column, R.style.FitBody, getString(R.string.records_load_error), "records_error");
                    action(column, R.string.records_retry, "records_retry", this::load);
                });
            }
        });
    }

    private void bind(ExerciseRecordsData result) {
        data = result;
        if (!result.categories.isEmpty() && !result.categories.contains(category)) {
            category = !category.weights() && result.categories.contains(Category.CARDIO_ALL)
                    ? Category.CARDIO_ALL : result.categories.get(0);
        }
        if (!result.bodyParts().contains(part)) part = null;
        ExerciseRecordsData.Exercise selected = result.exercise(exercise);
        if (!category.weights()) {
            exercise = null;
            bindCardioEvidence(result);
        } else if (selected == null) {
            exercise = null;
            evidence.clear();
        } else {
            if (selected.part != null && part != null && selected.part != part) part = null;
            List<SetPoint> citations = selected.evidence(evidence);
            evidence.clear();
            for (SetPoint point : citations) evidence.add(point.id());
            if (chooseEvidencePeriod && !citations.isEmpty()) {
                LocalDate first = citations.get(0).date();
                if (first.isBefore(Period.EIGHT.start(data.monday, data.monday))) {
                    period = first.isBefore(Period.TWELVE.start(data.monday, data.monday)) ? Period.ALL : Period.TWELVE;
                }
            }
        }
        chooseEvidencePeriod = false;
        int position = restoreScroll;
        restoreScroll = 0;
        renderAt(position);
    }

    private void bindCardioEvidence(ExerciseRecordsData result) {
        evidence.removeIf(id -> {
            LocalDate date = result.cardioCitationDates().get(id);
            return date == null || date.isAfter(result.today);
        });
        cardioEvidenceDates.clear();
        for (long id : evidence) {
            LocalDate date = result.cardioCitationDates().get(id);
            cardioEvidenceDates.add(date);
        }
        if (chooseEvidencePeriod || !cardioEvidenceDates.isEmpty()) {
            cardioWeeks.clear();
            for (LocalDate date : cardioEvidenceDates) cardioWeeks.add(ExerciseRecordsData.mondayOf(date));
        }
    }

    private void renderAt(int y) {
        layout(R.string.records_title);
        if (data.categories.isEmpty()) {
            label(column, R.style.FitBody, getString(R.string.records_empty), "records_empty");
        } else if (exercise != null) {
            showReport(data.exercise(exercise));
        } else {
            showCategories();
            if (category.weights()) showList();
            else {
                if (Category.CARDIO_ALL.equals(category)) {
                    if (!cardioEvidenceDates.isEmpty()) showCardioEvidence();
                    showGoalProgress(data.cardioProgress, true);
                }
                if (cardioWeeks.isEmpty()) showCardio(data.cardioStart(category));
                else for (LocalDate week : cardioWeeks) showCardio(week);
            }
        }
        ScrollView screen = scroll;
        if (y > 0) screen.post(() -> screen.scrollTo(0, y));
    }

    @SuppressWarnings("deprecation")
    private void layout(int title) {
        scroll = new ScrollView(this);
        scroll.setSaveFromParentEnabled(false);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        Foundation.pad(column, R.dimen.page_margin);
        scroll.addView(column);
        label(column, R.style.FitTitle, getString(title), "records_title");
        setContentView(scroll);
        View back = findViewById(R.id.screen_back);
        back.setTag("records_back");
        back.setContentDescription(getString(exercise == null ? R.string.screen_back : R.string.records_list_back));
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    private void showCategories() {
        LinearLayout tabs = controls(column);
        for (Category tab : data.categories) {
            String title;
            String tag;
            if (tab.weights()) {
                title = getString(R.string.records_weight);
                tag = "records_weight";
            } else if (Category.CARDIO_ALL.equals(tab)) {
                title = getString(R.string.records_cardio_all);
                tag = "records_cardio";
            } else if (tab.unspecified()) {
                title = getString(R.string.catalog_unspecified_cardio);
                tag = "records_cardio_unspecified";
            } else {
                title = data.cardioTypeName(tab);
                tag = "records_cardio_type_" + tab.cardioType();
            }
            Button button = choice(tabs, title, tag, tab.equals(category),
                    null, () -> {
                        if (!category.equals(tab)) {
                            evidence.clear();
                            coachedAt = null;
                            cardioEvidenceDates.clear();
                            cardioWeeks.clear();
                        }
                        category = tab;
                        lastCategory = tab;
                        renderAt(0);
                    });
            button.setSingleLine(false);
        }
        revealSelectedCategory(tabs);
    }

    private void revealSelectedCategory(LinearLayout tabs) {
        HorizontalScrollView viewport = (HorizontalScrollView) tabs.getParent();
        viewport.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                int width = viewport.getWidth() - viewport.getPaddingLeft() - viewport.getPaddingRight();
                Button selected = null;
                boolean needsLayout = false;
                for (int index = 0; index < tabs.getChildCount(); index++) {
                    Button tab = (Button) tabs.getChildAt(index);
                    if (width > 0 && tab.getWidth() > width && tab.getMaxWidth() != width) {
                        tab.setMaxWidth(width);
                        needsLayout = true;
                    }
                    if (tab.isSelected()) selected = tab;
                }
                if (needsLayout) return false;
                viewport.getViewTreeObserver().removeOnPreDrawListener(this);
                if (selected != null) {
                    int offset = viewport.getScrollX();
                    int first = selected.getRight() - width;
                    viewport.scrollTo(Math.max(first, Math.min(offset, selected.getLeft())), 0);
                }
                return true;
            }
        });
    }

    private void showList() {
        LinearLayout chips = controls(column);
        addPart(chips, null);
        for (ExerciseBodyPart bodyPart : data.bodyParts()) addPart(chips, bodyPart);
        List<ExerciseRecordsData.Exercise> all = data.visibleExercises(part, true);
        List<ExerciseRecordsData.Exercise> preview = data.visibleExercises(part, false);
        List<ExerciseRecordsData.Exercise> shown = expanded ? all : preview;
        for (ExerciseRecordsData.Exercise item : shown) {
            LinearLayout card = card(column, 0);
            String date = date(item.latestDate);
            Button row = button(item.name + "\n" + getString(R.string.records_last, date)
                    + "\n" + setSummary(item.latestSession, false), "records_exercise", () -> {
                        listScroll = scroll.getScrollY();
                        exercise = item.name;
                        renderAt(0);
                    });
            EntryStyle.link(row, 0);
            row.setBackground(null);
            row.setPadding(0, 0, 0, 0);
            emphasize(row, item.name.length());
            row.setContentDescription(getString(R.string.records_row_summary, item.name, date,
                    setSummary(item.latestSession, true)));
            card.addView(row);
            SparkLine trend = new SparkLine(this);
            trend.setTag("records_mini_trend");
            trend.setData(getString(R.string.records_trend), getString(R.string.records_unit_kg),
                    SparkLine.Cadence.WEEKLY, item.trend(), null, R.color.chart_lower);
            card.addView(trend);
        }
        if (preview.size() < all.size()) {
            action(column, expanded ? R.string.records_less : R.string.records_more, "records_more", () -> {
                int position = scroll.getScrollY();
                expanded = !expanded;
                renderAt(position);
            });
        }
    }

    private void addPart(LinearLayout row, ExerciseBodyPart value) {
        String title = getString(value == null ? R.string.records_all : value.labelResource);
        choice(row, title, value == null ? "records_part_all" : "records_part_" + value.name(),
                value == part, value, () -> {
                    part = value;
                    lastPart = value;
                    expanded = false;
                    renderAt(0);
                });
    }

    private void showReport(ExerciseRecordsData.Exercise selected) {
        label(column, R.style.FitTitle, selected.name, "records_report");
        ExerciseRecordsData.Report report = selected.report(period, evidence);
        if (!evidence.isEmpty()) showEvidence(selected);
        showGoalProgress(selected.progress, false);

        LinearLayout core = card(column, R.string.records_key_numbers);
        ExerciseRecordsData.KeyNumbers key = selected.key;
        label(core, R.style.FitMetric, getString(R.string.records_best, number(key.maxKg())), "records_best");
        label(core, R.style.FitBody, getString(R.string.records_first_best, date(key.firstMax())), "records_first_best");
        label(core, R.style.FitMetric, getString(R.string.records_one_rep, number(key.oneRepMax())), null);
        label(core, R.style.FitMetric, getString(R.string.records_four_weeks, number(key.fourWeeks())), null);
        BigDecimal delta = key.changePercent();
        String comparison = delta == null ? getString(R.string.records_no_comparison)
                : getString(R.string.records_four_compare, number(key.previousFourWeeks()),
                        (delta.signum() > 0 ? "+" : "") + percent(delta.movePointLeft(2).doubleValue()));
        label(core, R.style.FitBody, comparison, null);

        LinearLayout dots = card(column, R.string.records_plot);
        boolean equalWidths = getResources().getConfiguration().fontScale <= 1f;
        LinearLayout range = controls(dots, equalWidths);
        for (Period option : Period.values()) {
            String name = option == Period.ALL ? getString(R.string.records_all)
                    : getString(R.string.records_weeks, option.weeks);
            Button button = choice(range, name, "records_period_" + option.name(), period == option, null, () -> {
                period = option;
                renderAt(scroll.getScrollY());
            });
            if (equalWidths) {
                button.setPadding(dp(4), button.getPaddingTop(), dp(4), button.getPaddingBottom());
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), -2, 1f);
                if (option != Period.ALL) params.setMarginEnd(dp(4));
                button.setLayoutParams(params);
            }
        }
        ExerciseRecordsPlot plot = new ExerciseRecordsPlot(this, report, evidence, data.monday);
        plot.setTag("records_plot");
        dots.addView(plot);
        if (!report.points().isEmpty()) {
            SpannableString legend = new SpannableString(getString(R.string.records_plot_legend));
            int now = legend.toString().indexOf('●');
            int past = legend.toString().lastIndexOf('●');
            if (now >= 0 && now != past) {
                legend.setSpan(new ForegroundColorSpan(getColor(R.color.chart_lower)), now, now + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                legend.setSpan(new ForegroundColorSpan(getColor(R.color.chart_lower_soft)), past, past + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            label(dots, R.style.FitBody, legend, null);
        }
        showVolume(report);
        showReps(report);
        showSessions(report);
    }

    private void showVolume(ExerciseRecordsData.Report report) {
        LinearLayout volume = card(column, R.string.records_weekly_volume);
        ExerciseRecordsData.Weekly week = report.weeks().get(report.weeks().size() - 1);
        BigDecimal planned = week.planned();
        String actual = planned == null || planned.signum() == 0
                ? getString(R.string.records_week_actual, number(week.actual()))
                : getString(R.string.records_week_actual_plan, number(week.actual()), number(planned),
                        percent(week.actual().divide(planned, MathContext.DECIMAL128).doubleValue()));
        label(volume, R.style.FitMetric, actual, "records_week_volume");
        ExerciseRecordsPlot.WeeklyVolume chart = new ExerciseRecordsPlot.WeeklyVolume(this, report, data.monday);
        chart.setTag("records_volume_chart");
        volume.addView(chart);
    }

    private void showReps(ExerciseRecordsData.Report report) {
        LinearLayout reps = card(column, R.string.records_reps_breakdown);
        long total = report.fullReps() + report.partialReps();
        if (total == 0) {
            label(reps, R.style.FitBody, getString(R.string.records_empty_period), null);
        } else {
            label(reps, R.style.FitMetric, getString(R.string.records_reps_full, report.fullReps(),
                    percent((double) report.fullReps() / total)), "records_full_reps");
            label(reps, R.style.FitMetric, getString(R.string.records_reps_partial, report.partialReps(),
                    percent((double) report.partialReps() / total)), "records_partial_reps");
        }
    }

    private void showSessions(ExerciseRecordsData.Report report) {
        LinearLayout sessions = card(column, R.string.records_sessions);
        if (report.sessions().isEmpty()) label(sessions, R.style.FitBody, getString(R.string.records_empty_period), null);
        for (ExerciseRecordsData.Session row : report.sessions()) {
            int status = row.verdict() == null && data.dailyPlansAvailable && !report.exercise().hasPlan(row.date())
                    ? R.string.records_no_goal : verdict(row.verdict());
            ExerciseRecordsData.GoalDay goal = report.exercise().progress.days().get(row.date());
            String title = date(row.date()) + " · " + goalJudgment(status, goal, false);
            if (!row.sets().isEmpty()) title += "\n" + setSummary(row.sets(), false);
            Button button = button(title, row.evidence() ? "records_evidence_session" : "records_session",
                    () -> openDaySummary(row.date()));
            EntryStyle.link(button, 0);
            emphasize(button, title.contains("\n") ? title.indexOf('\n') : title.length());
            sessions.addView(button, new LinearLayout.LayoutParams(-1, -2));
            if (row.evidence()) {
                String description = getString(R.string.records_evidence);
                button.setContentDescription(title + " · " + description);
                TextView badge = Foundation.text(this, R.style.FitBody, false);
                badge.setText(description);
                badge.setTextColor(getColor(R.color.chart_evidence_text));
                badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                badge.setPadding(dp(8), dp(2), dp(8), dp(2));
                GradientDrawable outline = new GradientDrawable();
                outline.setCornerRadius(dp(12));
                outline.setColor(getColor(R.color.surface));
                outline.setStroke(dp(1), getColor(R.color.chart_evidence));
                badge.setBackground(outline);
                LinearLayout.LayoutParams placement = new LinearLayout.LayoutParams(-2, -2);
                placement.topMargin = dp(4);
                sessions.addView(badge, placement);
            }
        }
    }

    private void showGoalProgress(ExerciseRecordsData.GoalProgress progress, boolean cardio) {
        ExerciseRecordsData.WeekGoal week = progress.week();
        if (progress.hasNoWeekGoals() || (week == null && cardio)) return;
        LinearLayout goal = card(column, R.string.records_this_week_goal);
        String summary = week == null ? getString(R.string.records_goal_unavailable)
                : getString(cardio ? R.string.goal_achievement_cardio_week : R.string.records_goal_met,
                        week.met(), week.planned(),
                        getString(R.string.goal_achievement_percent, week.roundedPercent()));
        label(goal, R.style.FitMetric, summary, "records_week_goal");
    }

    private String goalJudgment(int status, ExerciseRecordsData.GoalDay goal, boolean cardio) {
        GoalAchievement.Day day = goal == null ? null : goal.achievement();
        if (day == null) return getString(status);
        String verdict = getString(day.state() == GoalAchievement.State.IN_PROGRESS
                ? R.string.goal_achievement_in_progress : status);
        if (day.excess() > 0) {
            verdict += " " + getString(cardio ? R.string.goal_achievement_extra_minutes
                    : R.string.goal_achievement_extra_sets, day.excess());
        }
        String amount = getString(cardio ? R.string.goal_achievement_minutes : R.string.goal_achievement_sets,
                day.met(), day.target());
        return getString(R.string.goal_achievement_judgment, verdict, amount)
                + (day.includesPartialReps() ? "\n" + getString(R.string.goal_achievement_partial_reps) : "");
    }

    private static int verdict(ExerciseRecordsData.Verdict verdict) {
        if (verdict == null) return R.string.records_verdict_pending;
        return switch (verdict) {
            case MET -> R.string.records_verdict_met;
            case PARTIAL -> R.string.records_verdict_partial;
            case BELOW -> R.string.records_verdict_below;
            case MISSED -> R.string.records_verdict_missed;
        };
    }

    private void openDaySummary(LocalDate day) {
        startActivity(FeedbackActivity.forDay(this, day));
    }

    private void showEvidence(ExerciseRecordsData.Exercise selected) {
        LinearLayout banner = card(column, R.string.records_evidence);
        banner.setTag("records_evidence_banner");
        if (coachedAt != null) label(banner, R.style.FitBody,
                getString(R.string.records_coached_at, date(LocalDate.parse(coachedAt))), null);
        List<SetPoint> citations = selected.evidence(evidence);
        for (SetPoint point : citations) {
            label(banner, R.style.FitBody, getString(R.string.records_point_details, date(point.date()),
                    number(point.kg()), point.totalReps(), point.partialReps()), null);
        }
        Long count = selected.evidenceMet(citations);
        label(banner, R.style.FitBody, count == null ? getString(R.string.records_evidence_pending)
                : getString(R.string.records_evidence_met, count), null);
        action(banner, R.string.records_clear_evidence, "records_clear", () -> {
            evidence.clear();
            coachedAt = null;
            renderAt(0);
        });
    }

    private void showCardioEvidence() {
        LinearLayout banner = card(column, R.string.records_evidence);
        banner.setTag("records_evidence_banner");
        if (coachedAt != null) label(banner, R.style.FitBody,
                getString(R.string.records_coached_at, date(LocalDate.parse(coachedAt))), null);
        action(banner, R.string.records_clear_evidence, "records_clear", () -> {
            evidence.clear();
            cardioEvidenceDates.clear();
            coachedAt = null;
            renderAt(scroll.getScrollY());
        });
    }

    private void showCardio(LocalDate week) {
        ExerciseRecordsData.Cardio report = data.cardio(category, week);
        LinearLayout cardio = card(column, week.equals(data.monday)
                ? R.string.records_cardio_week : R.string.coach_card_cardio_week);
        if (!cardioWeeks.isEmpty() || !week.equals(data.monday)) {
            label(cardio, R.style.FitLabel, date(week) + " – " + date(week.plusDays(6)), "records_cardio_period");
        }
        label(cardio, R.style.FitMetric, getString(R.string.records_cardio_total, number(report.total())), "records_cardio_total");
        label(cardio, R.style.FitMetric, report.average() == null ? getString(R.string.records_cardio_no_average)
                : getString(R.string.records_cardio_average, number(report.average())), "records_cardio_average");
        label(cardio, R.style.FitMetric, getString(R.string.records_cardio_streak, report.streak()), "records_cardio_streak");
        ArrayList<TargetBarChart.Bar> bars = new ArrayList<>();
        for (ExerciseRecordsData.CardioDay day : report.days()) {
            String label = date(day.date());
            if (cardioEvidenceDates.contains(day.date())) label = getString(R.string.coach_card_cited_day, label);
            bars.add(new TargetBarChart.Bar(label, day.minutes(),
                    day.target() == null ? null : day.target().doubleValue()));
        }
        TargetBarChart chart = new TargetBarChart(this);
        chart.setTag("records_cardio_chart");
        chart.setData(getString(R.string.records_cardio_days), getString(R.string.records_unit_min), R.color.chart_cardio, bars);
        CoachCardEvidence.highlight(chart, report.days(), cardioEvidenceDates);
        cardio.addView(chart);
        if (!Category.CARDIO_ALL.equals(category)) return;
        for (ExerciseRecordsData.CardioDay row : report.days()) {
            ExerciseRecordsData.GoalDay goal = data.cardioProgress.days().get(row.date());
            if (goal != null) {
                label(cardio, R.style.FitBody, date(row.date()) + " · "
                        + goalJudgment(verdict(goal.verdict()), goal, true), "records_cardio_goal_day");
            }
        }
    }

    private String setSummary(List<SetPoint> sets, boolean spoken) {
        StringJoiner groups = new StringJoiner(", ");
        StringJoiner reps = new StringJoiner("·");
        BigDecimal kg = null;
        int resource = spoken ? R.string.records_sets_spoken : R.string.records_sets;
        for (SetPoint set : sets) {
            if (kg != null && kg.compareTo(set.kg()) != 0) {
                groups.add(getString(resource, number(kg), reps.toString()));
                reps = new StringJoiner("·");
            }
            kg = set.kg();
            reps.add(Integer.toString(set.totalReps()));
        }
        if (kg != null) groups.add(getString(resource, number(kg), reps.toString()));
        return groups.toString();
    }

    private LinearLayout card(LinearLayout parent, int title) {
        LinearLayout card = new LinearLayout(this);
        Foundation.card(card);
        Foundation.add(parent, card, R.dimen.space_medium);
        if (title != 0) label(card, R.style.FitHeading, getString(title), null);
        return card;
    }

    private void label(LinearLayout parent, int style, CharSequence value, String tag) {
        TextView label = Foundation.text(this, style, style == R.style.FitTitle || style == R.style.FitHeading);
        label.setText(value);
        label.setTag(tag);
        Foundation.add(parent, label, R.dimen.space_small);
    }

    private LinearLayout controls(LinearLayout parent) {
        return controls(parent, false);
    }

    private LinearLayout controls(LinearLayout parent, boolean fillViewport) {
        HorizontalScrollView choices = new HorizontalScrollView(this);
        choices.setFillViewport(fillViewport);
        choices.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        choices.addView(row);
        Foundation.add(parent, choices, R.dimen.space_small);
        return row;
    }

    private Button choice(LinearLayout parent, String title, String tag, boolean selected,
                          ExerciseBodyPart part, Runnable action) {
        Button button = button(title, tag, action);
        EntryStyle.choice(button, selected);
        if (part != null) {
            // The dot repeats the color this body part has in the charts.
            GradientDrawable dot = new GradientDrawable();
            dot.setCornerRadius(dp(5));
            dot.setColor(getColor(part.colorResource));
            if (selected) dot.setStroke(dp(1), getColor(R.color.on_active));
            dot.setBounds(0, 0, dp(10), dp(10));
            button.setCompoundDrawablePadding(dp(6));
            button.setCompoundDrawablesRelative(dot, null, null, null);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginEnd(dp(8));
        parent.addView(button, params);
        return button;
    }

    private void action(LinearLayout parent, int title, String tag, Runnable run) {
        Button button = button(getString(title), tag, run);
        EntryStyle.quiet(button);
        Foundation.add(parent, button, R.dimen.space_small);
    }

    /** The first line names the entry. The rest is supporting detail. */
    private void emphasize(Button row, int end) {
        SpannableString text = new SpannableString(row.getText());
        text.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (end < text.length()) {
            text.setSpan(new ForegroundColorSpan(getColor(R.color.muted)), end, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new android.text.style.RelativeSizeSpan(0.88f), end, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        row.setText(text);
    }

    private Button button(String title, String tag, Runnable run) {
        Button button = new Button(this);
        button.setTag(tag);
        button.setText(title);
        button.setAllCaps(false);
        Foundation.repAction(button, false);
        button.setMinimumWidth(dp(48));
        button.setOnClickListener(view -> run.run());
        return button;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private Locale locale() { return getResources().getConfiguration().getLocales().get(0); }
    private String date(LocalDate value) { return ExerciseRecordsDates.format(value, data.today); }

    private String number(Number value) {
        NumberFormat format = NumberFormat.getNumberInstance(locale());
        format.setMaximumFractionDigits(2);
        return format.format(value);
    }

    private String percent(double fraction) {
        NumberFormat format = NumberFormat.getPercentInstance(locale());
        format.setMaximumFractionDigits(1);
        return format.format(fraction);
    }
}
