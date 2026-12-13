package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// These views are constructed in Java with the retry action and calculated chart data.
@SuppressLint("ViewConstructor")
final class GoalAchievementCard extends LinearLayout {
    private static final int[] STATE_LABELS = {
            R.string.goal_achievement_complete, R.string.goal_achievement_partial,
            R.string.goal_achievement_missed, R.string.goal_achievement_today
    };
    private final Runnable retry;

    GoalAchievementCard(Context context, Runnable retry) {
        super(context);
        this.retry = retry;
        setId(R.id.home_goal_slot);
        Foundation.card(this);
        loading();
    }

    void loading() {
        clearWithTitle();
        addText(R.style.FitBody, text(R.string.home_loading), null);
    }

    void error() {
        clearWithTitle();
        addText(R.style.FitBody, text(R.string.goal_achievement_error), null);
        Button button = new Button(getContext());
        Foundation.repAction(button, false);
        button.setAllCaps(false);
        button.setText(R.string.home_retry);
        button.setOnClickListener(view -> {
            loading();
            retry.run();
        });
        Foundation.add(this, button, R.dimen.space_small);
    }

    void show(List<GoalAchievement.Week> weeks, LocalDate today) {
        removeAllViews();
        int last = weeks.size() - 1;
        GoalAchievement.Week current = weeks.get(last);
        GoalAchievement.Week previous = weeks.get(last - 1);
        setVisibility(VISIBLE);
        if (current.average() == null) {
            title(this);
            addText(R.style.FitLabel, text(R.string.goal_achievement_empty), "goal_achievement_gap");
        } else {
            showOverview(current);
            if (previous.average() != null) {
                int change = current.average().subtract(previous.average()).percent();
                addText(R.style.FitLabel, text(R.string.goal_achievement_change, change), null);
            }
            showExercises(current.exercises());
        }
        showTrend(weeks, previous, current, today);
    }

    private void showOverview(GoalAchievement.Week current) {
        LinearLayout overview = new LinearLayout(getContext());
        overview.setOrientation(VERTICAL);
        overview.setId(R.id.goal_achievement_overview);
        overview.setFocusable(true);
        if (Build.VERSION.SDK_INT >= 28) {
            overview.setScreenReaderFocusable(true);
            overview.setAccessibilityHeading(true);
        }
        addView(overview, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        title(overview);
        TextView value = label(R.style.FitMetric, percent(current.average().percent()));
        value.setTag("goal_achievement_average");
        overview.addView(value);
        String count = text(R.string.goal_achievement_count, current.count());
        overview.addView(label(R.style.FitLabel, count));

        List<String> summary = new ArrayList<>();
        summary.add(text(R.string.goal_achievement_spoken, value.getText()));
        summary.add(count);
        current.states().forEach((state, total) -> {
            String label = text(STATE_LABELS[state.ordinal()], total);
            summary.add(state == GoalAchievement.State.IN_PROGRESS
                    ? text(R.string.goal_achievement_spoken_today, total) : label);
            TextView status = label(state == GoalAchievement.State.MISSED ? R.style.FitLabel : R.style.FitBody, label);
            status.setTag("goal_achievement_state_" + state.name());
            overview.addView(status);
        });
        overview.setContentDescription(String.join(", ", summary));
        for (int index = 0; index < overview.getChildCount(); index++) {
            overview.getChildAt(index).setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    private void showExercises(Map<String, GoalAchievement.Amount> exercises) {
        exercises.forEach((exercise, amount) -> {
            boolean cardio = GoalAchievement.CARDIO.equals(exercise);
            String name = cardio ? text(R.string.home_cardio) : exercise;
            addText(R.style.FitHeading, name, "goal_achievement_exercise");
            String count = text(cardio ? R.string.goal_achievement_minutes : R.string.goal_achievement_sets,
                    amount.met(), amount.target());
            boolean reached = amount.met() == amount.target();
            int row = reached ? R.string.goal_achievement_reached : R.string.goal_achievement_row;
            TextView progress = addText(R.style.FitBody, text(row, count, percent(amount.ratio().percent())),
                    "goal_achievement_amount");
            if (Build.VERSION.SDK_INT >= 29) {
                progress.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
            }
            if (reached) {
                progress.setTextColor(getContext().getColor(R.color.active));
                Foundation.checkmark(progress);
            }
            Bar bar = new Bar(getContext(), amount.ratio().doubleValue(), cardio);
            addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT,
                    Foundation.size(getContext(), R.dimen.goal_achievement_bar_height)));
            addText(R.style.FitLabel, percent(100), "goal_achievement_scale").setGravity(Gravity.END);
        });
    }

    private void showTrend(List<GoalAchievement.Week> weeks, GoalAchievement.Week previous,
                           GoalAchievement.Week current, LocalDate today) {
        addText(R.style.FitHeading, text(R.string.goal_achievement_trend), "goal_achievement_trend_title");
        Trend trend = new Trend(getContext(), weeks,
                previous.average() == null ? null : value(previous),
                current.average() == null ? null : value(current));
        addView(trend, new LayoutParams(LayoutParams.MATCH_PARENT,
                Foundation.size(getContext(), R.dimen.goal_achievement_trend_height)));
        List<String> spoken = new ArrayList<>();
        for (GoalAchievement.Week week : weeks) {
            spoken.add(text(R.string.goal_achievement_week_label,
                    ExerciseRecordsDates.format(week.monday(), today),
                    week.average() == null ? text(R.string.goal_achievement_gap) : percent(week.average().percent())));
        }
        trend.setContentDescription(String.join(", ", spoken));
        addText(R.style.FitLabel, text(R.string.goal_achievement_previous, value(previous)),
                "goal_achievement_previous");
        addText(R.style.FitBody, text(R.string.goal_achievement_current, value(current)),
                "goal_achievement_current");
    }

    private String value(GoalAchievement.Week week) {
        return week.average() == null ? text(R.string.goal_achievement_gap) : percent(week.average().percent());
    }

    private void clearWithTitle() {
        setVisibility(VISIBLE);
        removeAllViews();
        title(this);
    }

    private void title(LinearLayout parent) {
        TextView heading = Foundation.text(getContext(), R.style.FitHeading, true);
        heading.setText(R.string.goal_achievement_title);
        parent.addView(heading);
    }

    private TextView label(int style, String value) {
        TextView label = Foundation.text(getContext(), style, style == R.style.FitHeading);
        label.setText(value);
        return label;
    }

    private TextView addText(int style, String value, String tag) {
        TextView label = label(style, value);
        label.setTag(tag);
        Foundation.add(this, label, R.dimen.space_small);
        return label;
    }

    private String text(int resource, Object... args) { return getContext().getString(resource, args); }

    private String percent(int roundedPercent) {
        return text(R.string.goal_achievement_percent, roundedPercent);
    }

    static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final double ratio;
        private final int fill;

        Bar(Context context, double ratio, boolean cardio) {
            super(context);
            this.ratio = ratio;
            fill = context.getColor(cardio ? R.color.chart_cardio : R.color.goal_achievement_current);
            setTag("goal_achievement_bar");
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int height = Foundation.size(getContext(), R.dimen.goal_achievement_bar_stroke);
            float top = (getHeight() - height) / 2f;
            paint.setColor(getContext().getColor(R.color.control_track));
            canvas.drawRect(0, top, getWidth(), top + height, paint);
            paint.setColor(fill);
            canvas.drawRect(0, top, (float) (getWidth() * ratio), top + height, paint);
        }
    }

    static final class Trend extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<GoalAchievement.Week> weeks;
        private final String previousLabel;
        private final String currentLabel;

        Trend(Context context, List<GoalAchievement.Week> weeks, String previousLabel, String currentLabel) {
            super(context);
            this.weeks = weeks;
            this.previousLabel = previousLabel;
            this.currentLabel = currentLabel;
            setTag("goal_achievement_trend");
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Context context = getContext();
            float radius = Foundation.size(context, R.dimen.goal_achievement_point);
            paint.setTextSize(getResources().getDimension(R.dimen.goal_achievement_trend_label));
            float margin = currentLabel == null ? radius : paint.measureText(currentLabel) + 2 * radius;
            float left = radius, right = Math.max(left, getWidth() - margin);
            // Keep the previous label above every point, including a run of 100% weeks.
            float labelBaseline = -paint.ascent();
            float labelHeight = labelBaseline + paint.descent();
            float top = previousLabel == null ? radius : labelHeight + 2 * radius;
            float bottom = getHeight() - radius;
            paint.setStrokeWidth(Foundation.size(context, R.dimen.goal_achievement_line_stroke));
            paint.setColor(context.getColor(R.color.chart_grid));
            canvas.drawLine(left, bottom, right, bottom, paint);

            float previousX = 0, previousY = 0;
            boolean connected = false;
            for (int i = 0; i < weeks.size(); i++) {
                GoalAchievement.Ratio average = weeks.get(i).average();
                if (average == null) {
                    connected = false;
                    continue;
                }
                float x = left + (right - left) * i / (weeks.size() - 1);
                float y = bottom - (bottom - top) * (float) average.doubleValue();
                boolean current = i == weeks.size() - 1;
                paint.setColor(context.getColor(R.color.goal_achievement_past));
                if (connected) canvas.drawLine(previousX, previousY, x, y, paint);
                if (current) paint.setColor(context.getColor(R.color.goal_achievement_current));
                canvas.drawCircle(x, y, radius, paint);
                if (current) {
                    float baseline = y - (paint.ascent() + paint.descent()) / 2;
                    drawLabel(canvas, currentLabel, x + 2 * radius, Math.min(bottom + radius - paint.descent(), baseline));
                }
                if (i == weeks.size() - 2 && previousLabel != null) {
                    float width = paint.measureText(previousLabel);
                    float labelX = Math.max(0, Math.min(x - width / 2, right - width));
                    drawLabel(canvas, previousLabel, labelX, labelBaseline);
                }
                previousX = x;
                previousY = y;
                connected = true;
            }
        }

        private void drawLabel(Canvas canvas, String label, float x, float baseline) {
            paint.setColor(getContext().getColor(R.color.ink));
            canvas.drawText(label, x, Math.max(-paint.ascent(), baseline), paint);
        }
    }
}
