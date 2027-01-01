package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

final class DashboardHomeView extends ScrollView {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M/d EEE", Locale.KOREAN);
    private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", Locale.KOREAN);
    private final LinearLayout page;
    private final TextView date;
    private final TextView title;
    private final TextView introduction;
    private final LinearLayout workout;
    private final Runnable record;
    private final TextView goal;
    private final TextView weekRange;
    private final TextView goalHint;
    private final GoalAchievementCard achievement;
    private final Fold achievementFold;
    private final EnergyComparisonView energy;
    private final Fold energyFold;
    private final Card volume;
    private final Card consistency;
    private final Card balance;
    private final BodyCard body;
    private final CoachCardView coach;
    private final Consumer<LocalDate> showDay;
    private final Runnable showRecords;
    private final Consumer<ExerciseBodyPart> showBodyPart;
    private final Runnable retry;
    private final NumberFormat number;
    private final NumberFormat percent;
    private DashboardHomeData.Dates dates;
    private LocalDate selectedDay;
    private LocalDate selectedWeek;
    private boolean allDates;
    private boolean exploringWeeks;
    private int initialScroll;
    private DashboardHomeData.Volume weekly;
    private DashboardHomeData.Consistency recent;
    private final List<Button> volumeDays = new ArrayList<>();
    private final List<Fold> folds = new ArrayList<>();
    private final List<DashboardHomeCharts.HeatColumn> heatColumns = new ArrayList<>();
    private TextView selectedVolume;
    private LinearLayout dateRows;
    private HorizontalScrollView heatScroll;
    private Button previous;
    private Button next;

    DashboardHomeView(Context context, Bundle state, Runnable record, Runnable setGoal, Consumer<LocalDate> showDay,
                      Runnable showRecords, Consumer<ExerciseBodyPart> showBodyPart, Runnable retry,
                      Runnable showBody,
                      Runnable coachSettings, CoachCardView.EvidenceAction coachEvidence) {
        super(context);
        this.record = record;
        this.showDay = showDay;
        this.showRecords = showRecords;
        this.showBodyPart = showBodyPart;
        this.retry = retry;
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        number = NumberFormat.getNumberInstance(locale);
        number.setMaximumFractionDigits(2);
        percent = NumberFormat.getPercentInstance(locale);
        percent.setMaximumFractionDigits(1);
        if (state != null) {
            selectedDay = restoreDate(state, "homeDay");
            selectedWeek = restoreDate(state, "homeWeek");
            allDates = state.getBoolean("homeAllDates");
            exploringWeeks = state.getBoolean("homeExploringWeeks");
            initialScroll = state.getInt("homeScroll");
        }

        setBackgroundColor(context.getColor(R.color.canvas));
        setId(R.id.home_dashboard);
        setSaveEnabled(false);
        setFillViewport(true);
        page = column();
        Foundation.pad(page, R.dimen.page_margin);
        addView(page);

        LinearLayout status = column();
        page.addView(status);
        date = label(R.style.FitLabel, 0, false);
        status.addView(date);
        title = label(R.style.FitTitle, R.string.home_title, true);
        status.addView(title);
        introduction = label(R.style.FitBody, 0, false);
        introduction.setVisibility(GONE);
        status.addView(introduction);
        workout = column();
        page.addView(workout);
        goal = label(R.style.FitLabel, 0, false);
        goal.setId(R.id.home_goal);
        goal.setGravity(Gravity.CENTER_VERTICAL);
        goal.setMinHeight(dp(48));
        goal.setOnClickListener(view -> setGoal.run());
        page.addView(goal);

        weekRange = label(R.style.FitLabel, 0, false);
        volume = new Card(R.id.home_volume);
        goalHint = label(R.style.FitLabel, R.string.goal_achievement_empty, false);
        goalHint.setVisibility(GONE);
        balanceLines(goalHint);
        Foundation.add(volume.panel, goalHint, R.dimen.space_medium);
        energy = new EnergyComparisonView(context, true);
        energy.setId(R.id.home_energy);
        energyFold = new Fold("energy", R.string.energy_balance_title);
        energyFold.content.addView(energy);
        energyFold.panel.setBackground(new EntryStyle.Rule(context, true));
        achievement = new GoalAchievementCard(context, retry);
        achievementFold = new Fold("achievement", R.string.goal_achievement_title);
        achievementFold.content.addView(achievement);
        consistency = new Card(R.id.home_consistency, new Fold("consistency", R.string.home_consistency));
        balance = new Card(R.id.home_balance, new Fold("balance", R.string.home_balance));
        consistency.fold.opened = this::scrollToWeek;
        if (state != null) {
            List<String> open = state.getStringArrayList("homeOpen");
            if (open != null) for (Fold fold : folds) fold.open(open.contains(fold.key));
        }
        body = new BodyCard(context, showBody, retry);
        page.addView(body);
        coach = new CoachCardView(context, coachSettings, coachEvidence);
        coach.setVisibility(GONE);
        Foundation.add(page, coach, R.dimen.space_medium);
    }

    void loadingEnergy(Runnable openMeal, Runnable openTrends) {
        energyFold.loading();
        energy.loading(openMeal, openTrends);
    }

    void showEnergy(EnergyComparison comparison) {
        energy.bind(comparison, true);
        energyFold.summary(energy.summary(comparison));
    }

    void loadingWorkout() {
        workout.removeAllViews();
        introduction.setVisibility(GONE);
        title.setText(R.string.home_title);
        manualAction(R.string.choose_exercise, true);
    }

    void showWorkout(DashboardHomeData.Today today, Runnable resumeWeight, Runnable resumeCardio, Runnable viewToday) {
        workout.removeAllViews();
        introduction.setVisibility(GONE);
        boolean underway = today.inProgress() || today.hidden();
        title.setText(underway ? R.string.home_active
                : today.recordedToday() ? R.string.home_today : R.string.home_title);
        if (today.recordedToday() && !today.readError()) {
            String progress;
            if (today.minutes() == 0) {
                progress = text(R.string.home_today_weight_progress, today.sets());
            } else if (today.sets() == 0) {
                progress = text(R.string.home_today_cardio_progress, today.minutes());
            } else {
                progress = text(R.string.home_today_both, text(R.string.home_today_sets, today.sets()),
                        text(R.string.home_today_minutes, today.minutes()));
            }
            achievement(workout, progress);
        }
        if (today.weight() != null) {
            DashboardHomeData.Weight weight = today.weight();
            if (weight.last() != null) detail(text(R.string.home_last_set, values(weight.last())), R.style.FitBody);
            detail(weight.next().weight().isEmpty() ? text(R.string.home_edit_empty)
                    : text(weight.editing() ? R.string.home_edit_set : R.string.home_next_set, values(weight.next())),
                    R.style.FitBody);
            workoutAction(text(R.string.home_resume, weight.name()), "home_weight", true, resumeWeight);
        }
        if (today.cardio() != null) {
            DashboardHomeData.Cardio cardio = today.cardio();
            int format = cardio.draft().type() == null || cardio.draft().minutes().isEmpty()
                    ? R.string.home_cardio_resume : R.string.home_resume;
            Button resume = workoutAction(text(format, cardio.summary()), "home_cardio",
                    today.weight() == null, resumeCardio);
            if (today.weight() != null) {
                resume.setTypeface(resume.getTypeface(), android.graphics.Typeface.BOLD);
                resume.setTextColor(getContext().getColor(R.color.active));
                GradientDrawable outline = new GradientDrawable();
                outline.setCornerRadius(dp(12));
                outline.setStroke(dp(1), getContext().getColor(R.color.active));
                resume.setForeground(outline);
            }
        }
        if (today.hidden()) detail(text(R.string.home_hidden), R.style.FitBody);
        if (!underway && today.recordedToday()) {
            workoutAction(text(R.string.home_view_today), "home_today", true, viewToday);
        }
        if (today.readError()) detail(text(R.string.home_read_error), R.style.FitBody);
        if (underway || today.readError()) {
            manualAction(R.string.choose_exercise, !today.inProgress());
        } else if (today.recordedToday()) {
            manualAction(R.string.home_record, false);
        } else {
            introduction.setText(today.hasHistory() ? R.string.home_welcome_back : R.string.home_intro);
            introduction.setVisibility(VISIBLE);
            manualAction(today.hasHistory() ? R.string.home_start : R.string.home_first, true);
        }
        if (today.readError()) workoutAction(text(R.string.home_retry), "home_workout_retry", false, retry);
    }

    private String values(DashboardHomeData.SetValues set) {
        return text(R.string.result, set.weight(), set.reps());
    }

    private void achievement(LinearLayout parent, String value) {
        TextView status = label(R.style.FitHeading, 0, false);
        balanceLines(status);
        status.setText(value);
        status.setTextColor(getContext().getColor(parent == workout ? R.color.ink : R.color.active));
        Foundation.checkmark(status);
        Foundation.add(parent, status, R.dimen.space_small);
    }

    private void detail(String value, int style) {
        TextView line = label(style, 0, false);
        balanceLines(line);
        line.setText(value);
        Foundation.add(workout, line, R.dimen.space_small);
    }

    private void manualAction(int label, boolean primary) {
        workoutAction(text(label), "home_manual", primary, record).setId(R.id.home_record);
    }

    private Button workoutAction(String label, String tag, boolean primary, Runnable action) {
        Button item = new Button(getContext());
        item.setTag(tag);
        item.setAllCaps(false);
        item.setSingleLine(false);
        balanceLines(item);
        item.setText(label);
        item.setOnClickListener(view -> action.run());
        boolean large = getResources().getConfiguration().fontScale > 1.5f;
        Foundation.setAction(item, primary, primary && !large ? R.style.FitHeading : R.style.FitBody,
                primary ? R.dimen.rep_touch : R.dimen.touch);
        if (primary && !large) {
            EntryStyle.symbols(item, 0, R.drawable.entry_arrow, R.color.on_active);
            item.setPaddingRelative(dp(16), dp(8), dp(16), dp(8));
        }
        if (label.equals(text(R.string.home_record))) EntryStyle.quiet(item);
        if (primary && large) item.setTypeface(item.getTypeface(), android.graphics.Typeface.BOLD);
        Foundation.add(workout, item, primary ? R.dimen.space_medium : R.dimen.space_small);
        return item;
    }

    private static void balanceLines(TextView text) {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            text.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        }
    }

    void showCoach(CoachCardData data, LocalDate today) {
        coach.show(data, today);
        coach.setVisibility(VISIBLE);
    }

    void save(Bundle state) {
        if (selectedDay != null) state.putString("homeDay", selectedDay.toString());
        if (selectedWeek != null) state.putString("homeWeek", selectedWeek.toString());
        state.putBoolean("homeAllDates", allDates);
        state.putBoolean("homeExploringWeeks", exploringWeeks);
        ArrayList<String> open = new ArrayList<>();
        for (Fold fold : folds) if (fold.open) open.add(fold.key);
        state.putStringArrayList("homeOpen", open);
        state.putInt("homeScroll", initialScroll != 0 ? initialScroll : getScrollY());
    }

    void resetNavigation() {
        initialScroll = 0;
        selectedDay = null;
        selectedWeek = null;
        allDates = false;
        exploringWeeks = false;
        for (Fold fold : folds) fold.open(false);
        if (weekly != null) showVolume(weekly);
        if (recent != null && dateRows != null) showWeek();
        scrollTo(0, 0);
    }

    private static LocalDate restoreDate(Bundle state, String key) {
        String date = state.getString(key);
        return date == null ? null : LocalDate.parse(date);
    }

    void showDate(DashboardHomeData.Dates value) {
        if (dates != null && !dates.equals(value)) {
            // Activity labels and controls must refer to the same range as their data.
            goalHint.setVisibility(GONE);
            achievement.loading();
            achievementFold.loading();
            weekly = null;
            recent = null;
            for (Card card : new Card[]{volume, consistency, balance}) card.loading();
        }
        dates = value;
        date.setText(TODAY.format(dates.today()));
        DateTimeFormatter shortDate = DateTimeFormatter.ofPattern("M.d", Locale.KOREAN);
        weekRange.setText(text(R.string.home_week_range,
                shortDate.format(dates.monday()), shortDate.format(dates.monday().plusDays(6))));
        if (selectedDay != null && (selectedDay.isBefore(dates.monday())
                || selectedDay.isAfter(dates.monday().plusDays(6)))) selectedDay = null;
        if (selectedWeek != null && (selectedWeek.isAfter(dates.monday())
                || selectedWeek.isBefore(dates.firstMonday()))) selectedWeek = null;
    }

    void showGoal(String value) {
        int title = 0;
        if (CoachingStore.GROWTH.equals(value)) title = R.string.goal_growth;
        else if (CoachingStore.LOSS.equals(value)) title = R.string.goal_loss;
        else if (CoachingStore.MAINTAIN.equals(value)) title = R.string.goal_maintain;
        if (value != null && title == 0) showGoalError();
        else {
            goal.setText(title == 0 ? text(R.string.home_goal_unset) : text(R.string.home_goal_value, text(title)));
            goal.setClickable(title == 0);
            goal.setFocusable(title == 0);
            EntryStyle.symbols(goal, R.drawable.entry_target, title == 0 ? R.drawable.entry_next : 0, R.color.ink);
            goal.setTextColor(getContext().getColor(R.color.ink));
        }
    }

    void showGoalError() {
        goal.setText(R.string.home_goal_error);
        EntryStyle.symbols(goal, 0, R.drawable.entry_next, R.color.ink);
        goal.setClickable(true);
        goal.setFocusable(true);
    }

    void showAchievement(List<GoalAchievement.Week> weeks) {
        boolean hasGoals = weeks.stream().anyMatch(week -> week.average() != null);
        goalHint.setTag(hasGoals ? null : "goal_achievement_empty");
        goalHint.setVisibility(hasGoals ? GONE : VISIBLE);
        achievementFold.panel.setVisibility(hasGoals ? VISIBLE : GONE);
        if (hasGoals) {
            achievement.show(weeks, dates.today());
            achievementFold.summary(achievement.summary(weeks));
        } else {
            achievement.setVisibility(GONE);
        }
    }

    void showBody(BodyRecords records) { body.bind(records); }

    void showBodyError() { body.showError(); }

    void showReadError() {
        showError(R.id.home_volume);
        recent = null;
        consistency.panel.setVisibility(GONE);
        balance.panel.setVisibility(GONE);
        restoreScroll();
    }

    void showError(int cardId) {
        if (cardId == R.id.home_energy) {
            energy.showError();
            energyFold.failed();
            return;
        }
        if (cardId == R.id.home_goal_slot) {
            goalHint.setVisibility(GONE);
            achievement.error();
            achievementFold.failed();
            return;
        }
        Card card;
        if (cardId == R.id.home_volume) card = volume;
        else if (cardId == R.id.home_consistency) card = consistency;
        else card = balance;
        if (card == volume) weekly = null;
        if (card == consistency) recent = null;
        card.clear();
        if (card.fold != null) card.fold.failed();
        card.body.addView(label(R.style.FitBody, R.string.home_card_error, false));
        Foundation.add(card.body, button(R.string.home_retry, () -> {
            card.loading();
            retry.run();
        }, false), R.dimen.space_small);
        if (card == volume) {
            Foundation.add(card.body, reportsButton(), R.dimen.space_small);
            widenChart();
        }
        if (card == balance) restoreScroll();
    }

    void showVolume(DashboardHomeData.Volume value) {
        weekly = value;
        volume.clear();
        DashboardHomeData.Totals current = value.current(), prior = value.previous();
        boolean active = current.activeDays() > 0;
        if (active) {
            if (current.activeDays() > 1) {
                achievement(volume.body, text(R.string.home_week_progress, current.activeDays()));
            }
            LinearLayout metrics = new LinearLayout(getContext());
            metrics.setBaselineAligned(false);
            boolean stack = getResources().getConfiguration().fontScale > 1.3f;
            if (stack) metrics.setOrientation(LinearLayout.VERTICAL);
            metric(metrics, R.string.home_active_days, text(R.string.home_days_value, current.activeDays()),
                    R.id.home_days_metric, stack);
            metric(metrics, R.string.home_weight, text(R.string.home_sets_value, value.sets()),
                    R.id.home_sets_metric, stack);
            metric(metrics, R.string.home_cardio, text(R.string.home_minutes_value, current.cardio()),
                    R.id.home_cardio_metric, stack);
            volume.body.addView(metrics);
            TextView amount = label(R.style.FitBody, 0, false);
            amount.setId(R.id.home_volume_metric);
            amount.setText(text(stack ? R.string.home_volume_value_large : R.string.home_volume_value,
                    number.format(current.volume())));
            Foundation.add(volume.body, amount, R.dimen.space_small);
        } else {
            int caption = value.hasComparison() ? R.string.home_current_empty : R.string.home_volume_empty;
            TextView empty = label(R.style.FitLabel, caption, false);
            empty.setId(R.id.home_selected_volume);
            volume.body.addView(empty);
        }
        if (value.hasComparison()) {
            TextView change = label(R.style.FitLabel, 0, false);
            change.setId(R.id.home_delta);
            change.setText(text(R.string.home_comparison, difference(current.activeDays() - prior.activeDays()),
                    difference(current.volume().subtract(prior.volume())), difference(current.cardio() - prior.cardio())));
            balanceLines(change);
            Foundation.add(volume.body, change, R.dimen.space_small);
        }

        LinearLayout rows = column();
        rows.setId(R.id.home_current_dates);
        Button toggle = button(0, this::toggleDates, false);
        toggle.setId(R.id.home_toggle_dates);
        EntryStyle.quiet(toggle);
        toggle.setTextSize(14);
        Button reports = reportsButton();
        if (active) showChart(value);
        Foundation.add(volume.body, actions(toggle, reports), R.dimen.space_small);
        volume.body.addView(rows);
        showCurrentDates(rows, toggle);
        widenChart();
    }

    /**
     * Seven 48dp days need 336dp. On a 360dp screen the week therefore reaches 8dp into both page margins, and
     * everything else keeps the page's edge.
     */
    private void widenChart() {
        int reach = dp(8);
        for (int i = 0; i < volume.body.getChildCount(); i++) {
            View child = volume.body.getChildAt(i);
            if (child instanceof HorizontalScrollView) continue;
            LinearLayout.LayoutParams place = (LinearLayout.LayoutParams) child.getLayoutParams();
            place.leftMargin = reach;
            place.rightMargin = reach;
            child.setLayoutParams(place);
        }
    }

    private Button reportsButton() {
        Button reports = button(R.string.records_open, showRecords, false);
        EntryStyle.quiet(reports);
        reports.setTextSize(14);
        reports.setId(R.id.home_exercise_reports_slot);
        return reports;
    }

    private LinearLayout actions(Button left, Button right) {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setBaselineAligned(false);
        var config = getResources().getConfiguration();
        if (config.fontScale > 1.2f || config.screenWidthDp < 360) {
            layout.setOrientation(LinearLayout.VERTICAL);
            layout.addView(left);
            Foundation.add(layout, right, R.dimen.space_small);
        } else {
            layout.addView(left, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
            float width = right.getId() == R.id.home_exercise_reports_slot ? 1.32f : 1f;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, width);
            params.setMarginStart(dp(8));
            layout.addView(right, params);
        }
        return layout;
    }

    private void toggleDates() {
        allDates = !allDates;
        if (!allDates && recent != null && recent.levels().isEmpty()) {
            exploringWeeks = false;
            selectedWeek = null;
            showWeek();
        }
        showCurrentDates(findViewById(R.id.home_current_dates), findViewById(R.id.home_toggle_dates));
        updateHistoryVisibility();
    }

    private void showCurrentDates(LinearLayout rows, Button toggle) {
        rows.removeAllViews();
        toggle.setText(allDates ? R.string.home_fold_dates : R.string.home_all_dates);
        if (!allDates) return;
        for (DashboardHomeData.Day day : weekly.days()) addDate(rows, day, null);
    }

    private void showChart(DashboardHomeData.Volume value) {
        LinearLayout chart = new LinearLayout(getContext());
        chart.setId(R.id.home_volume_chart);
        chart.setBaselineAligned(false);
        HorizontalScrollView viewport = new HorizontalScrollView(getContext());
        viewport.setFillViewport(true);
        viewport.addView(chart);
        Foundation.add(volume.body, viewport, R.dimen.space_medium);
        viewport.setHorizontalScrollBarEnabled(false);
        List<Map<ExerciseBodyPart, BigDecimal>> bars = new ArrayList<>();
        BigDecimal max = BigDecimal.ZERO;
        for (DashboardHomeData.Day day : value.days()) {
            Map<ExerciseBodyPart, BigDecimal> parts = day.volumes(value.catalog());
            bars.add(parts);
            max = max.max(parts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        volumeDays.clear();
        boolean hasCardio = value.current().cardio() > 0;
        for (int i = 0; i < value.days().size(); i++) {
            DashboardHomeData.Day day = value.days().get(i);
            LinearLayout cell = column();
            chart.addView(cell, new LinearLayout.LayoutParams(dp(48), LayoutParams.WRAP_CONTENT, 1));
            View plot = new DashboardHomeCharts.VolumePlot(getContext(), bars.get(i), max);
            plot.setId(R.id.home_volume_plot);
            cell.addView(plot, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(56)));
            Runnable select = () -> {
                selectedDay = day.date();
                updateSelectedDay();
            };
            plot.setOnClickListener(v -> select.run());
            plot.setFocusable(false);
            String weekday = day.date().format(DateTimeFormatter.ofPattern("EEE", Locale.KOREAN));
            Button dayButton = button(0, select, false);
            dayButton.setText(weekday);
            dayButton.setContentDescription(text(R.string.home_day_button, DATE.format(day.date()), dayDetails(day)));
            dayButton.setTag(day.date());
            dayButton.setPadding(0, 0, 0, 0);
            cell.addView(dayButton);
            volumeDays.add(dayButton);
            if (hasCardio) {
                TextView cardio = label(R.style.FitLabel, 0, false);
                cardio.setText(day.cardio() == 0 ? "–" : number.format(day.cardio()));
                cardio.setGravity(Gravity.CENTER);
                cardio.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                cell.addView(cardio);
            }
        }
        if (hasCardio) volume.body.addView(label(R.style.FitLabel, R.string.home_cardio_legend, false));
        Button selected = button(0, () -> showDay.accept((LocalDate) selectedVolume.getTag()), false);
        EntryStyle.link(selected, 0);
        selected.setTextAppearance(R.style.FitLabel);
        selectedVolume = selected;
        selectedVolume.setId(R.id.home_selected_volume);
        selectedVolume.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(volume.body, selectedVolume, R.dimen.space_small);
        updateSelectedDay();
        viewport.post(() -> {
            for (Button day : volumeDays) {
                if (day.isSelected()) {
                    View cell = (View) day.getParent();
                    viewport.scrollTo(cell.getLeft() + cell.getWidth() / 2 - viewport.getWidth() / 2, 0);
                }
            }
        });
    }

    private void metric(LinearLayout parent, int title, String value, int id, boolean stack) {
        LinearLayout cell = column();
        TextView name = label(R.style.FitLabel, title, false);
        TextView amount = label(R.style.FitHeading, 0, false);
        amount.setId(id);
        amount.setText(value);
        amount.setTextColor(getContext().getColor(R.color.active));
        if (stack) {
            cell.setOrientation(LinearLayout.HORIZONTAL);
            cell.setGravity(Gravity.CENTER_VERTICAL);
            cell.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            cell.addView(amount, new LinearLayout.LayoutParams(0, -2, 1));
            amount.setGravity(Gravity.END);
            parent.addView(cell);
        } else {
            cell.addView(name);
            cell.addView(amount);
            parent.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    private String difference(long difference) { return difference(BigDecimal.valueOf(difference)); }

    private String difference(BigDecimal difference) {
        return (difference.signum() > 0 ? "+" : "") + number.format(difference);
    }

    private String dayDetails(DashboardHomeData.Day day) {
        if (!day.active()) return text(R.string.home_no_records);
        List<String> labels = new ArrayList<>();
        Map<ExerciseBodyPart, BigDecimal> parts = day.volumes(weekly.catalog());
        for (ExerciseBodyPart part : DashboardHomeData.PARTS) {
            if (parts.containsKey(part)) {
                labels.add(text(R.string.home_part_volume, text(part.labelResource), number.format(parts.get(part))));
            }
        }
        BigDecimal classified = parts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (classified.compareTo(day.volume()) != 0) {
            labels.add(text(R.string.home_part_volume, text(R.string.home_unclassified),
                    number.format(day.volume().subtract(classified))));
        }
        if (day.cardio() > 0) labels.add(text(R.string.home_day_cardio, number.format(day.cardio())));
        if (labels.isEmpty()) labels.add(text(R.string.home_sets_value, day.sets()));
        return String.join(" · ", labels);
    }

    private void updateSelectedDay() {
        LocalDate selection = selectedDay;
        if (selection == null) {
            for (DashboardHomeData.Day day : weekly.days()) if (day.active()) selection = day.date();
        }
        for (int i = 0; i < weekly.days().size(); i++) {
            DashboardHomeData.Day day = weekly.days().get(i);
            boolean selected = day.date().equals(selection);
            Button button = volumeDays.get(i);
            button.setSelected(selected);
            button.setTextColor(getContext().getColor(selected ? R.color.active : R.color.ink));
            button.setTypeface(selected ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            button.setBackground(shape(selected ? R.color.action_secondary : R.color.canvas));
            if (!selected) continue;
            selectedVolume.setText(text(R.string.home_day_button, DATE.format(day.date()), dayDetails(day)));
            // The day button above reads the same amounts. This line is the way into that day.
            selectedVolume.setContentDescription(day.active()
                    ? text(R.string.home_open_day, selectedVolume.getText()) : selectedVolume.getText());
            selectedVolume.setTag(day.date());
            // An empty day has no summary to open.
            selectedVolume.setEnabled(day.active());
            EntryStyle.symbols(selectedVolume, 0, day.active() ? R.drawable.entry_next : 0, R.color.active);
        }
    }

    void showConsistency(DashboardHomeData.Consistency value) {
        recent = value;
        consistency.clear();
        heatColumns.clear();
        if (!value.levels().isEmpty()) addHeatmap(value);
        previous = button(R.string.home_previous_week, () -> selectWeek(activeWeek().minusWeeks(1)), false);
        previous.setId(R.id.home_previous_week);
        next = button(R.string.home_next_week, () -> selectWeek(activeWeek().plusWeeks(1)), false);
        next.setId(R.id.home_next_week);
        Foundation.add(consistency.body, actions(previous, next), R.dimen.space_small);
        dateRows = column();
        dateRows.setId(R.id.home_date_rows);
        Foundation.add(consistency.body, dateRows, R.dimen.space_small);
        long weeks = value.levels().keySet().stream()
                .map(day -> day.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)))
                .distinct().count();
        consistency.fold.summary(text(R.string.home_consistency_summary, DashboardHomeData.WEEKS, weeks));
        showWeek();
    }

    private void updateHistoryVisibility() {
        if (recent != null) {
            boolean empty = recent.levels().isEmpty();
            consistency.panel.setVisibility(!empty || allDates || exploringWeeks ? VISIBLE : GONE);
            // Without any record this part is only the way to earlier weeks, so show its controls at once.
            if (empty && allDates) consistency.fold.open(true);
        }
    }

    private void addHeatmap(DashboardHomeData.Consistency value) {
        consistency.body.addView(label(R.style.FitLabel, R.string.home_heat_legend, false));
        LinearLayout legend = new LinearLayout(getContext());
        for (int i = 0; i < DashboardHomeCharts.HEAT.length; i++) {
            View swatch = new View(getContext());
            GradientDrawable color = shape(DashboardHomeCharts.HEAT[i]);
            if (i == 0) color.setStroke(dp(2), getContext().getColor(R.color.chart_cell_edge));
            swatch.setBackground(color);
            swatch.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, dp(12), 1);
            position.setMarginEnd(dp(4));
            legend.addView(swatch, position);
        }
        Foundation.add(consistency.body, legend, R.dimen.space_small);

        heatScroll = new HorizontalScrollView(getContext());
        heatScroll.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        heatScroll.setId(R.id.home_heatmap);
        LinearLayout weeks = new LinearLayout(getContext());
        heatScroll.addView(weeks);
        Foundation.add(consistency.body, heatScroll, R.dimen.space_small);
        for (int i = 0; i < DashboardHomeData.WEEKS; i++) {
            LocalDate monday = dates.firstMonday().plusWeeks(i);
            int[] levels = new int[7];
            int count = 0, today = -1;
            for (int day = 0; day < levels.length; day++) {
                LocalDate date = monday.plusDays(day);
                levels[day] = value.levels().getOrDefault(date, 0);
                if (levels[day] > 0) count++;
                if (date.equals(dates.today())) today = day;
            }
            DashboardHomeCharts.HeatColumn week = new DashboardHomeCharts.HeatColumn(getContext(), levels, today);
            week.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            week.setFocusable(true);
            week.setContentDescription(text(R.string.home_heat_week, DATE.format(monday), count));
            week.setTag(monday);
            week.setOnClickListener(v -> selectWeek(monday));
            weeks.addView(week, new LinearLayout.LayoutParams(dp(48), dp(168)));
            heatColumns.add(week);
        }
    }

    private LocalDate activeWeek() { return selectedWeek == null ? dates.monday() : selectedWeek; }

    private void selectWeek(LocalDate monday) {
        if (monday.isBefore(dates.firstMonday()) || monday.isAfter(dates.monday())) return;
        exploringWeeks = true;
        selectedWeek = monday.equals(dates.monday()) ? null : monday;
        showWeek();
    }

    private void showWeek() {
        LocalDate week = activeWeek();
        int activeIndex = (int) java.time.temporal.ChronoUnit.WEEKS.between(dates.firstMonday(), week);
        for (int i = 0; i < heatColumns.size(); i++) {
            View column = heatColumns.get(i);
            column.setSelected(i == activeIndex);
            column.invalidate();
        }
        scrollToWeek();
        previous.setEnabled(week.isAfter(dates.firstMonday()));
        next.setEnabled(week.isBefore(dates.monday()));
        updateHistoryVisibility();
        dateRows.removeAllViews();
        if (!exploringWeeks) return;
        for (int i = 0; i < 7; i++) {
            LocalDate date = week.plusDays(i);
            addDate(dateRows, recent.days().get(date), recent.levels().getOrDefault(date, 0));
        }
    }

    private void scrollToWeek() {
        if (heatColumns.isEmpty()) return;
        int index = (int) java.time.temporal.ChronoUnit.WEEKS.between(dates.firstMonday(), activeWeek());
        HorizontalScrollView scroller = heatScroll;
        scroller.post(() -> scroller.smoothScrollTo(index * dp(48) + dp(24) - scroller.getWidth() / 2, 0));
    }

    private void addDate(LinearLayout rows, DashboardHomeData.Day day, Integer level) {
        Button row = button(0, () -> showDay.accept(day.date()), false);
        EntryStyle.link(row, 0);
        row.setTag(day.date());
        String date = DATE.format(day.date());
        if (day.active()) {
            List<String> names = new ArrayList<>(day.exercises().keySet());
            List<String> amounts = new ArrayList<>();
            if (day.sets() > 0) amounts.add(text(R.string.home_sets_value, day.sets()));
            if (day.cardio() > 0) {
                names.add(text(R.string.home_cardio));
                amounts.add(text(R.string.home_minutes_value, day.cardio()));
            }
            int format = getResources().getConfiguration().fontScale > 1.5f
                    ? R.string.home_date_row_large : R.string.home_date_row;
            String value = text(format, date, String.join(" · ", amounts), String.join(", ", names));
            SpannableString summary = new SpannableString(value);
            summary.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, value.lastIndexOf('\n'),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            row.setText(summary);
        } else {
            row.setText(text(R.string.home_date_empty, date));
        }
        if (level != null) row.setContentDescription(text(R.string.home_date_accessible, row.getText(), level));
        rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    void showBalance(List<DashboardHomeData.BalanceWeek> weeks) {
        balance.clear();
        if (weeks.stream().allMatch(week -> week.sets().isEmpty())) {
            balance.panel.setVisibility(GONE);
            restoreScroll();
            return;
        }
        TextView summary = label(R.style.FitBody, R.string.home_balance_empty, false);
        balance.body.addView(summary);
        balance.fold.summary(text(R.string.home_no_records));
        for (int i = 0; i < weeks.size(); i++) {
            DashboardHomeData.BalanceWeek week = weeks.get(i);
            if (week.sets().isEmpty()) continue;
            List<DashboardHomeCharts.Share> segments = new ArrayList<>();
            long sum = week.sets().values().stream().mapToLong(Long::longValue).sum();
            for (ExerciseBodyPart part : DashboardHomeData.PARTS) {
                long sets = week.sets().getOrDefault(part, 0L);
                if (sets == 0) continue;
                String share = percent.format(sets / (double) sum);
                String description = text(R.string.home_share, text(part.labelResource), share);
                segments.add(new DashboardHomeCharts.Share(part, sets, i == 0 ? description : share, description));
            }
            String weekTitle = i == 0 ? text(R.string.home_this_week) : DATE.format(week.monday());
            TextView title = label(R.style.FitLabel, 0, false);
            title.setText(weekTitle);
            List<String> details = new ArrayList<>();
            for (DashboardHomeCharts.Share segment : segments) details.add(segment.description());
            title.setContentDescription(text(R.string.home_balance_week, weekTitle,
                    details.isEmpty() ? text(R.string.home_no_records) : String.join(" · ", details)));
            Foundation.add(balance.body, title, R.dimen.space_small);
            balance.body.addView(new ShareRow(segments, i == 0));
            if (i == 0 && sum > 0) {
                summary.setText(text(R.string.home_balance_summary, segments.size(), sum));
                DashboardHomeCharts.Share most = segments.stream()
                        .max(java.util.Comparator.comparingLong(DashboardHomeCharts.Share::sets)).orElseThrow();
                balance.fold.summary(most.description());
            }
        }
        restoreScroll();
    }

    private void restoreScroll() {
        if (initialScroll > 0) {
            int position = initialScroll;
            initialScroll = 0;
            post(() -> scrollTo(0, position));
        }
    }

    /** A week's share of sets. The current week also lists every body part as a way into its records. */
    private final class ShareRow extends LinearLayout {
        private final List<DashboardHomeCharts.Share> shares;
        private final List<Button> segmentButtons = new ArrayList<>();

        ShareRow(List<DashboardHomeCharts.Share> shares, boolean opensRecords) {
            super(DashboardHomeView.this.getContext());
            this.shares = shares;
            setOrientation(VERTICAL);
            setImportantForAccessibility(opensRecords ? IMPORTANT_FOR_ACCESSIBILITY_NO
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            View plot = new DashboardHomeCharts.BalancePlot(getContext(), shares,
                    label(R.style.FitLabel, 0, false).getTextSize());
            if (!opensRecords) {
                addView(plot, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(28)));
                List<String> values = new ArrayList<>();
                for (DashboardHomeCharts.Share share : shares) values.add(share.description());
                TextView line = label(R.style.FitLabel, 0, false);
                line.setText(String.join(" · ", values));
                addView(line);
                return;
            }
            FrameLayout segments = new FrameLayout(getContext());
            segments.setLayoutDirection(LAYOUT_DIRECTION_LTR);
            segments.addView(plot, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            addView(segments, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
            for (DashboardHomeCharts.Share share : shares) {
                Button target = new Button(getContext());
                target.setBackground(null);
                target.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                target.setFocusable(false);
                target.setOnClickListener(view -> showBodyPart.accept(share.part()));
                segments.addView(target, new FrameLayout.LayoutParams(0, LayoutParams.MATCH_PARENT));
                segmentButtons.add(target);
            }
            boolean large = EntryStyle.largeText(getContext());
            LinearLayout line = null;
            for (DashboardHomeCharts.Share share : shares) {
                if (line == null || large || line.getChildCount() == 2) {
                    line = new LinearLayout(getContext());
                    addView(line);
                }
                line.addView(part(share), new LinearLayout.LayoutParams(0, -2, 1));
            }
            if (!large && line != null && line.getChildCount() == 1) {
                line.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 1, 1));
            }
        }

        private Button part(DashboardHomeCharts.Share share) {
            Button item = button(0, () -> showBodyPart.accept(share.part()), false);
            EntryStyle.link(item, 0);
            item.setText(share.description());
            item.setContentDescription(share.description());
            GradientDrawable dot = shape(share.part().colorResource);
            dot.setBounds(0, 0, dp(12), dp(12));
            item.setCompoundDrawablesRelative(dot, null, null, null);
            return item;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int gap = dp(2);
            // Match the existing BalancePlot's painted spans and gaps.
            int available = Math.max(0, MeasureSpec.getSize(widthSpec) - gap * (shares.size() - 1));
            long total = shares.stream().mapToLong(DashboardHomeCharts.Share::sets).sum();
            float left = 0;
            for (int i = 0; i < segmentButtons.size(); i++) {
                float right = left + available * (shares.get(i).sets() / (float) total);
                Button target = segmentButtons.get(i);
                FrameLayout.LayoutParams bounds = (FrameLayout.LayoutParams) target.getLayoutParams();
                bounds.leftMargin = Math.round(left);
                bounds.width = Math.round(right) - bounds.leftMargin;
                target.setVisibility(bounds.width < dp(48) ? GONE : VISIBLE);
                left = right + gap;
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    private LinearLayout weekHeading() {
        LinearLayout header = new LinearLayout(getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(R.style.FitHeading, R.string.home_volume, true);
        if (getResources().getConfiguration().fontScale > 1.2f) {
            header.setOrientation(LinearLayout.VERTICAL);
            header.addView(title);
            header.addView(weekRange);
        } else {
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(weekRange);
        }
        return header;
    }

    private final class Card {
        final LinearLayout panel;
        final LinearLayout body = column();
        final Fold fold;

        /** The week stays open. It is what the page is about. */
        Card(int id) {
            fold = null;
            panel = column();
            panel.setId(id);
            Foundation.card(panel);
            int reach = dp(8);
            panel.setBackground(new android.graphics.drawable.InsetDrawable(panel.getBackground(), reach, 0, reach, 0));
            // An inset background brings its own padding.
            panel.setPadding(0, dp(16), 0, 0);
            View heading = weekHeading();
            LinearLayout.LayoutParams edge = new LinearLayout.LayoutParams(-1, -2);
            edge.leftMargin = reach;
            edge.rightMargin = reach;
            panel.addView(heading, edge);
            Foundation.add(panel, body, R.dimen.space_small);
            Foundation.add(page, panel, R.dimen.space_medium);
            LinearLayout.LayoutParams wide = (LinearLayout.LayoutParams) panel.getLayoutParams();
            wide.leftMargin = -reach;
            wide.rightMargin = -reach;
            panel.setLayoutParams(wide);
            page.setClipToPadding(false);
            loading();
        }

        Card(int id, Fold fold) {
            this.fold = fold;
            panel = fold.panel;
            panel.setId(id);
            fold.content.addView(body);
            loading();
        }

        void clear() {
            panel.setVisibility(VISIBLE);
            body.removeAllViews();
        }

        void loading() {
            clear();
            if (fold != null) fold.loading();
            body.addView(label(R.style.FitBody, R.string.home_loading, false));
            if (fold == null) body.getChildAt(0).setPadding(dp(8), 0, dp(8), 0);
        }
    }

    /** One line with the value that matters. Touching it opens the details in place. */
    private final class Fold {
        final String key;
        final LinearLayout panel = column();
        final LinearLayout content = column();
        private final LinearLayout header = new LinearLayout(getContext());
        private final String title;
        private final TextView value = label(R.style.FitBody, 0, false);
        private final ImageView arrow = new ImageView(getContext());
        boolean open;
        Runnable opened;

        Fold(String key, int titleResource) {
            this.key = key;
            title = text(titleResource);
            EntryStyle.row(header);
            header.setMinimumHeight(dp(56));
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setTag("fold:" + key);
            header.setFocusable(true);
            header.setOnClickListener(view -> {
                open(!open);
                if (open && opened != null) opened.run();
            });
            header.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });
            if (android.os.Build.VERSION.SDK_INT >= 28) header.setAccessibilityHeading(true);
            TextView name = label(R.style.FitHeading, 0, false);
            name.setText(title);
            value.setTextColor(getContext().getColor(R.color.active));
            LinearLayout texts = new LinearLayout(getContext());
            if (EntryStyle.largeText(getContext())) {
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.addView(name);
                texts.addView(value);
            } else {
                texts.addView(name);
                value.setGravity(Gravity.END);
                LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(0, -2, 1);
                rest.setMarginStart(dp(12));
                texts.addView(value, rest);
            }
            texts.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            header.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            arrow.setImageTintList(ColorStateList.valueOf(getContext().getColor(R.color.muted)));
            arrow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(dp(20), dp(20));
            place.setMarginStart(dp(12));
            header.addView(arrow, place);
            panel.addView(header);
            content.setPadding(0, dp(12), 0, dp(16));
            panel.addView(content);
            page.addView(panel);
            folds.add(this);
            loading();
            open(false);
        }

        void summary(String text) {
            value.setText(text);
            header.setContentDescription(title + ", " + text);
        }

        void loading() { summary(text(R.string.my_loading)); }

        /** The retry button must not hide behind a closed line. */
        void failed() {
            summary(text(R.string.fold_failed));
            open(true);
        }

        void open(boolean show) {
            open = show;
            content.setVisibility(show ? VISIBLE : GONE);
            arrow.setImageResource(show ? R.drawable.entry_collapse : R.drawable.entry_expand);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                header.setStateDescription(text(show ? R.string.fold_open : R.string.fold_closed));
            }
        }
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(int style, int text, boolean heading) {
        TextView view = Foundation.text(getContext(), style, heading);
        if (text != 0) view.setText(text);
        return view;
    }

    private Button button(int title, Runnable action, boolean primary) {
        Button button = new Button(getContext());
        Foundation.repAction(button, primary);
        button.setTextAppearance(R.style.FitBody);
        if (primary) button.setTextColor(getContext().getColor(R.color.on_active));
        else button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{getContext().getColor(R.color.inactive), getContext().getColor(R.color.ink)}));
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setMinHeight(dp(48));
        button.setAllCaps(false);
        button.setSingleLine(false);
        if (title != 0) button.setText(title);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private GradientDrawable shape(int token) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(getContext().getColor(token));
        background.setCornerRadius(dp(8));
        return background;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private String text(int id, Object... args) { return getResources().getString(id, args); }
}
