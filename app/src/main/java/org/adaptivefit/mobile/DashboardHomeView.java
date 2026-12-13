package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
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
    private final LinearLayout workout;
    private final Runnable record;
    private final TextView goal;
    private final GoalAchievementCard achievement;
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
    private int initialScroll;
    private DashboardHomeData.Volume weekly;
    private DashboardHomeData.Consistency recent;
    private final List<Button> volumeDays = new ArrayList<>();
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
            initialScroll = state.getInt("homeScroll");
        }

        setBackgroundColor(context.getColor(R.color.canvas));
        setId(R.id.home_dashboard);
        setSaveEnabled(false);
        setFillViewport(true);
        page = column();
        Foundation.pad(page, R.dimen.page_margin);
        addView(page);

        LinearLayout panel = column();
        Foundation.card(panel);
        page.addView(panel);
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(header);
        LinearLayout status = column();
        header.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        date = label(R.style.FitLabel, 0, false);
        status.addView(date);
        title = label(R.style.FitTitle, R.string.home_title, true);
        status.addView(title);
        // Leave the full header width for the Korean date at larger font sizes.
        if (getResources().getConfiguration().fontScale <= 1.2f) {
            header.addView(new WorkoutMark(context), dp(64), dp(64));
        }
        workout = column();
        panel.addView(workout);
        goal = label(R.style.FitLabel, 0, false);
        goal.setId(R.id.home_goal);
        goal.setGravity(Gravity.CENTER);
        goal.setMinHeight(dp(48));
        goal.setOnClickListener(view -> setGoal.run());
        Foundation.pad(goal, R.dimen.space_small);
        panel.addView(goal);
        panel.setPadding(dp(16), dp(16), dp(16), dp(4));

        achievement = new GoalAchievementCard(context, retry);
        Foundation.add(page, achievement, R.dimen.space_medium);
        volume = new Card(R.id.home_volume, R.string.home_volume);
        consistency = new Card(R.id.home_consistency, R.string.home_consistency);
        balance = new Card(R.id.home_balance, R.string.home_balance);
        body = new BodyCard(context, showBody, retry);
        Foundation.add(page, body, R.dimen.space_medium);
        coach = new CoachCardView(context, coachSettings, coachEvidence);
        coach.setVisibility(GONE);
        Foundation.add(page, coach, R.dimen.space_medium);
    }

    private static final class WorkoutMark extends View {
        private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);

        WorkoutMark(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float unit = getWidth() / 64f;
            canvas.scale(unit, unit);
            brush.setColor(getContext().getColor(R.color.action_secondary));
            canvas.drawCircle(32, 32, 30, brush);
            brush.setColor(getContext().getColor(R.color.active));
            canvas.rotate(-32, 32, 32);
            canvas.drawRoundRect(9, 30, 55, 34, 2, 2, brush);
            canvas.drawRoundRect(14, 19, 21, 45, 3, 3, brush);
            canvas.drawRoundRect(43, 19, 50, 45, 3, 3, brush);
            brush.setColor(getContext().getColor(R.color.ink));
            canvas.drawRoundRect(23, 23, 27, 41, 2, 2, brush);
            canvas.drawRoundRect(37, 23, 41, 41, 2, 2, brush);
        }
    }

    void loadingWorkout() {
        workout.removeAllViews();
        title.setText(R.string.home_title);
        manualAction(R.string.choose_exercise, true);
    }

    void showWorkout(DashboardHomeData.Today today, Runnable resumeWeight, Runnable resumeCardio, Runnable viewToday) {
        workout.removeAllViews();
        boolean underway = today.inProgress() || today.hidden();
        title.setText(underway ? R.string.home_active
                : today.recordedToday() ? R.string.home_today : R.string.home_title);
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
            String sets = text(R.string.home_today_sets, today.sets());
            String minutes = text(R.string.home_today_minutes, today.minutes());
            detail(today.sets() == 0 ? minutes : today.minutes() == 0 ? sets
                    : text(R.string.home_today_both, sets, minutes), R.style.FitHeading);
            workoutAction(text(R.string.home_view_today), "home_today", true, viewToday);
        }
        if (today.readError()) detail(text(R.string.home_read_error), R.style.FitBody);
        if (underway || today.readError()) {
            manualAction(R.string.choose_exercise, !today.inProgress());
        } else if (today.recordedToday()) {
            manualAction(R.string.home_record, false);
        } else {
            if (!today.hasHistory()) detail(text(R.string.home_intro), R.style.FitBody);
            manualAction(today.hasHistory() ? R.string.home_start : R.string.home_first, true);
        }
        if (today.readError()) workoutAction(text(R.string.home_retry), "home_workout_retry", false, retry);
    }

    private String values(DashboardHomeData.SetValues set) {
        return text(R.string.result, set.weight(), set.reps());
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
        state.putInt("homeScroll", initialScroll != 0 ? initialScroll : getScrollY());
    }

    void resetNavigation() {
        initialScroll = 0;
        selectedDay = null;
        selectedWeek = null;
        if (selectedVolume != null && weekly != null) updateSelectedDay();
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
            achievement.loading();
            weekly = null;
            recent = null;
            for (Card card : new Card[]{volume, consistency, balance}) card.loading();
        }
        dates = value;
        date.setText(TODAY.format(dates.today()));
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
        }
    }

    void showGoalError() {
        goal.setText(R.string.home_goal_error);
        goal.setClickable(true);
        goal.setFocusable(true);
    }

    void showAchievement(List<GoalAchievement.Week> weeks) { achievement.show(weeks, dates.today()); }

    void showBody(BodyRecords records) { body.bind(records); }

    void showBodyError() { body.showError(); }

    void showReadError() {
        showError(R.id.home_volume);
        showError(R.id.home_consistency);
        showError(R.id.home_balance);
    }

    void showError(int cardId) {
        if (cardId == R.id.home_goal_slot) {
            achievement.error();
            return;
        }
        Card card;
        if (cardId == R.id.home_volume) card = volume;
        else if (cardId == R.id.home_consistency) card = consistency;
        else card = balance;
        card.clear();
        card.body.addView(label(R.style.FitBody, R.string.home_card_error, false));
        Foundation.add(card.body, button(R.string.home_retry, () -> {
            card.loading();
            retry.run();
        }, false), R.dimen.space_small);
        if (card == balance) restoreScroll();
    }

    void showVolume(DashboardHomeData.Volume value) {
        weekly = value;
        volume.clear();
        DashboardHomeData.Totals current = value.current(), previous = value.previous();
        metric(R.string.home_active_days, text(R.string.home_days_value, current.activeDays()),
                difference(current.activeDays() - previous.activeDays()), text(R.string.home_unit_days), R.id.home_days_metric);
        metric(R.string.home_weight_volume, number.format(current.volume()),
                difference(current.volume().subtract(previous.volume())), text(R.string.home_unit_volume), R.id.home_volume_metric);
        metric(R.string.home_cardio, number.format(current.cardio()),
                difference(current.cardio() - previous.cardio()), text(R.string.home_unit_minutes), R.id.home_cardio_metric);

        LinearLayout chart = new LinearLayout(getContext());
        chart.setId(R.id.home_volume_chart);
        chart.setBaselineAligned(false);
        Foundation.add(volume.body, chart, R.dimen.space_medium);
        List<Map<ExerciseBodyPart, BigDecimal>> bars = new ArrayList<>();
        BigDecimal max = BigDecimal.ZERO;
        for (DashboardHomeData.Day day : value.days()) {
            Map<ExerciseBodyPart, BigDecimal> parts = day.volumes(value.catalog());
            bars.add(parts);
            max = max.max(parts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        volumeDays.clear();
        boolean hasCardio = current.cardio() > 0;
        for (int i = 0; i < value.days().size(); i++) {
            DashboardHomeData.Day day = value.days().get(i);
            LinearLayout cell = column();
            chart.addView(cell, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            View plot = new DashboardHomeCharts.VolumePlot(getContext(), bars.get(i), max);
            plot.setId(R.id.home_volume_plot);
            cell.addView(plot, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(92)));
            Runnable select = () -> {
                selectedDay = day.date().equals(dates.today()) ? null : day.date();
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
        if (current.activeDays() == 0) {
            Foundation.add(volume.body, label(R.style.FitBody, R.string.home_volume_empty, false), R.dimen.space_small);
        }
        selectedVolume = label(R.style.FitBody, 0, false);
        selectedVolume.setId(R.id.home_selected_volume);
        selectedVolume.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(volume.body, selectedVolume, R.dimen.space_small);
        updateSelectedDay();
    }

    private void metric(int title, String value, String delta, String unit, int id) {
        Foundation.add(volume.body, label(R.style.FitLabel, title, false), R.dimen.space_small);
        TextView metric = label(R.style.FitMetric, 0, false);
        metric.setId(id);
        metric.setText(title == R.string.home_active_days ? value : text(R.string.home_metric, value, unit));
        volume.body.addView(metric);
        TextView change = label(R.style.FitLabel, 0, false);
        change.setText(text(R.string.home_comparison, delta, unit));
        volume.body.addView(change);
    }

    private String difference(long difference) { return difference(BigDecimal.valueOf(difference)); }

    private String difference(BigDecimal difference) {
        return (difference.signum() > 0 ? "+" : "") + number.format(difference);
    }

    private String dayDetails(DashboardHomeData.Day day) {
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
        labels.add(text(R.string.home_day_cardio, number.format(day.cardio())));
        return String.join(" · ", labels);
    }

    private void updateSelectedDay() {
        for (int i = 0; i < weekly.days().size(); i++) {
            DashboardHomeData.Day day = weekly.days().get(i);
            boolean selected = day.date().equals(selectedDay == null ? dates.today() : selectedDay);
            Button button = volumeDays.get(i);
            button.setSelected(selected);
            GradientDrawable outline = shape(selected ? R.color.action_secondary : R.color.surface);
            if (selected) outline.setStroke(dp(2), getContext().getColor(R.color.active));
            button.setBackground(outline);
            if (selected) selectedVolume.setText(text(R.string.home_day_button, DATE.format(day.date()), dayDetails(day)));
        }
    }

    void showConsistency(DashboardHomeData.Consistency value) {
        recent = value;
        consistency.clear();
        heatColumns.clear();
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
        previous = button(R.string.home_previous_week, () -> selectWeek(activeWeek().minusWeeks(1)), false);
        previous.setId(R.id.home_previous_week);
        next = button(R.string.home_next_week, () -> selectWeek(activeWeek().plusWeeks(1)), false);
        next.setId(R.id.home_next_week);
        LinearLayout nav = new LinearLayout(getContext());
        nav.setBaselineAligned(false);
        nav.addView(previous, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        nav.addView(next, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        Foundation.add(consistency.body, nav, R.dimen.space_small);
        dateRows = column();
        dateRows.setId(R.id.home_date_rows);
        Foundation.add(consistency.body, dateRows, R.dimen.space_small);
        showWeek();
    }

    private LocalDate activeWeek() { return selectedWeek == null ? dates.monday() : selectedWeek; }

    private void selectWeek(LocalDate monday) {
        if (monday.isBefore(dates.firstMonday()) || monday.isAfter(dates.monday())) return;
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
        HorizontalScrollView scroller = heatScroll;
        scroller.post(() -> scroller.smoothScrollTo(activeIndex * dp(48) + dp(24) - scroller.getWidth() / 2, 0));
        previous.setEnabled(week.isAfter(dates.firstMonday()));
        next.setEnabled(week.isBefore(dates.monday()));
        dateRows.removeAllViews();
        for (int i = 0; i < 7; i++) {
            LocalDate date = week.plusDays(i);
            DashboardHomeData.Day day = recent.days().get(date);
            int level = recent.levels().getOrDefault(date, 0);
            Button row = button(0, () -> showDay.accept(date), false);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setTag(date);
            List<String> names = new ArrayList<>(day.exercises().keySet());
            if (day.cardio() > 0) names.add(text(R.string.home_cardio));
            String summary = names.isEmpty() ? text(R.string.home_no_records) : String.join(", ", names);
            row.setText(text(R.string.home_date_row, DATE.format(date), summary, day.sets(), day.cardio()));
            row.setContentDescription(text(R.string.home_date_accessible, row.getText(), level));
            Foundation.add(dateRows, row, R.dimen.space_small);
        }
    }

    void showBalance(List<DashboardHomeData.BalanceWeek> weeks) {
        balance.clear();
        TextView summary = label(R.style.FitBody, R.string.home_balance_empty, false);
        balance.body.addView(summary);
        for (int i = 0; i < weeks.size(); i++) {
            DashboardHomeData.BalanceWeek week = weeks.get(i);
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
            }
        }
        Button reports = button(R.string.records_open, showRecords, false);
        reports.setId(R.id.home_exercise_reports_slot);
        Foundation.add(balance.body, reports, R.dimen.space_small);
        restoreScroll();
    }

    private void restoreScroll() {
        if (initialScroll > 0) {
            int position = initialScroll;
            initialScroll = 0;
            post(() -> scrollTo(0, position));
        }
    }

    private final class ShareRow extends LinearLayout {
        private final DashboardHomeCharts.BalancePlot plot;
        private final List<DashboardHomeCharts.Share> shares;
        private final List<TextView> labels = new ArrayList<>();
        private final List<Button> segmentButtons = new ArrayList<>();

        ShareRow(List<DashboardHomeCharts.Share> shares, boolean opensRecords) {
            super(DashboardHomeView.this.getContext());
            this.shares = shares;
            setOrientation(VERTICAL);
            setImportantForAccessibility(opensRecords ? IMPORTANT_FOR_ACCESSIBILITY_NO
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            plot = new DashboardHomeCharts.BalancePlot(getContext(), shares,
                    label(R.style.FitLabel, 0, false).getTextSize());
            if (opensRecords) {
                FrameLayout segments = new FrameLayout(getContext());
                segments.setLayoutDirection(LAYOUT_DIRECTION_LTR);
                segments.addView(plot, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                addView(segments, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
                for (DashboardHomeCharts.Share share : shares) {
                    Button target = new Button(getContext());
                    target.setBackground(null);
                    connect(target, share);
                    segments.addView(target, new FrameLayout.LayoutParams(0, LayoutParams.MATCH_PARENT));
                    segmentButtons.add(target);
                }
            } else {
                addView(plot, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
            }
            for (DashboardHomeCharts.Share share : shares) {
                TextView label = label(R.style.FitLabel, 0, false);
                label.setText(share.label());
                label.setTextColor(getContext().getColor(share.part().textColorResource));
                label.setBackground(shape(share.part().colorResource));
                Foundation.pad(label, R.dimen.space_small);
                if (opensRecords) {
                    label.setMinHeight(dp(48));
                    label.setGravity(Gravity.CENTER_VERTICAL);
                    connect(label, share);
                }
                Foundation.add(this, label, R.dimen.space_small);
                labels.add(label);
            }
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            List<DashboardHomeCharts.Share> fallback = plot.fallback(width);
            if (segmentButtons.isEmpty()) {
                for (int i = 0; i < shares.size(); i++) {
                    labels.get(i).setVisibility(fallback.contains(shares.get(i)) ? VISIBLE : GONE);
                }
            } else {
                measureTargets(width, fallback);
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        private void connect(View target, DashboardHomeCharts.Share share) {
            target.setContentDescription(share.description());
            target.setFocusable(true);
            target.setOnClickListener(view -> showBodyPart.accept(share.part()));
        }

        private void measureTargets(int width, List<DashboardHomeCharts.Share> fallback) {
            int gap = dp(2);
            // Match the existing BalancePlot's painted spans and gaps.
            int available = Math.max(0, width - gap * (shares.size() - 1));
            long total = shares.stream().mapToLong(DashboardHomeCharts.Share::sets).sum();
            float left = 0;
            for (int i = 0; i < shares.size(); i++) {
                DashboardHomeCharts.Share share = shares.get(i);
                float right = left + available * (share.sets() / (float) total);
                Button target = segmentButtons.get(i);
                FrameLayout.LayoutParams bounds = (FrameLayout.LayoutParams) target.getLayoutParams();
                bounds.leftMargin = Math.round(left);
                bounds.width = Math.round(right) - bounds.leftMargin;
                boolean useRow = bounds.width < dp(48) || fallback.contains(share);
                target.setVisibility(useRow ? GONE : VISIBLE);
                labels.get(i).setVisibility(useRow ? VISIBLE : GONE);
                left = right + gap;
            }
        }
    }

    private final class Card {
        final LinearLayout body;

        Card(int id, int title) {
            LinearLayout panel = column();
            panel.setId(id);
            Foundation.card(panel);
            panel.addView(label(R.style.FitHeading, title, true));
            body = column();
            Foundation.add(panel, body, R.dimen.space_small);
            Foundation.add(page, panel, R.dimen.space_medium);
            loading();
        }

        void clear() { body.removeAllViews(); }

        void loading() {
            clear();
            body.addView(label(R.style.FitBody, R.string.home_loading, false));
        }
    }

    private void reserve(LinearLayout parent, int id) {
        FrameLayout slot = new FrameLayout(getContext());
        slot.setId(id);
        slot.setVisibility(GONE);
        parent.addView(slot);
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
