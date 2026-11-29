package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.adaptivefit.mobile.DashboardAggregation.SetPoint;

// Constructed programmatically with a report that defines the chart's range and data.
@SuppressLint("ViewConstructor")
final class ExerciseRecordsPlot extends ChartView {
    private static final int POINT_TARGET_DP = 48;

    private record Mark(SetPoint point, float x, float y, float radius) {}

    private record Location(LocalDate date, BigDecimal kg) {
        Location(SetPoint point) { this(point.date(), point.kg().stripTrailingZeros()); }
    }

    private final List<Mark> marks = new ArrayList<>();
    private final ExerciseRecordsData.Report report;
    private final Set<Long> evidence;
    private final LocalDate monday;
    private final TextView details;
    private final InteractivePlot plot;
    private double maxKg;
    private int selected = -1;

    ExerciseRecordsPlot(Context context, ExerciseRecordsData.Report report, Set<Long> evidence, LocalDate monday) {
        super(context);
        this.report = report;
        this.evidence = evidence;
        this.monday = monday;

        plot = new InteractivePlot(context);
        plot.setTag("records_plot_surface");
        addBeforeCaption(plot, new LayoutParams(LayoutParams.MATCH_PARENT, dp(192)));
        details = label();
        details.setTag("records_point_details");
        details.setGravity(Gravity.CENTER);
        details.setPadding(dp(8), dp(8), dp(8), dp(8));
        details.setBackgroundColor(color(R.color.action_secondary));
        details.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        details.setVisibility(GONE);
        addView(details);

        List<SetPoint> points = report.points();
        int partial = 0;
        for (SetPoint point : points) {
            maxKg = Math.max(maxKg, point.kg().doubleValue());
            if (point.hasPartialReps()) partial++;
        }
        String range = text(R.string.records_range, dateLabel(report.start()), dateLabel(report.end()));
        if (points.isEmpty()) {
            summarize(pair(range, text(R.string.records_empty_period)));
            plot.setFocusable(false);
        } else {
            SetPoint latest = points.get(points.size() - 1);
            summarize(text(R.string.records_plot_summary, range, points.size(), number(maxKg),
                    number(latest.kg().doubleValue()), partial));
        }
    }

    private final class InteractivePlot extends View {
        private final RectF bounds = new RectF();

        InteractivePlot(Context context) {
            super(context);
            if (!report.points().isEmpty()) {
                setClickable(true);
                setFocusable(true);
                setContentDescription(text(R.string.records_plot_action));
            }
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            marks.clear();
            bounds.set(dp(43), dp(21), width - dp(24), height - dp(24));
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            double max = maxKg == 0 ? 1 : maxKg;
            long start = report.start().toEpochDay(), end = report.end().toEpochDay();
            Map<Location, Integer> counts = new HashMap<>();
            for (SetPoint point : report.points()) counts.merge(new Location(point), 1, Integer::sum);
            Map<Location, Integer> slots = new HashMap<>();
            for (SetPoint point : report.points()) {
                Location location = new Location(point);
                float x = position(point.date().toEpochDay(), start, end, bounds.left, bounds.right);
                float y = position(point.kg().doubleValue(), 0, max, bounds.bottom, bounds.top);
                int count = counts.get(location);
                if (count > 1) {
                    float span = Math.min(bounds.width(), dp(POINT_TARGET_DP) * (count - 1f));
                    float first = Math.max(bounds.left, Math.min(x - span / 2, bounds.right - span));
                    int slot = slots.merge(location, 1, Integer::sum) - 1;
                    x = first + span * slot / (count - 1);
                }
                float radius = dp(3) + dp(6) * (float) Math.sqrt((point.totalReps() - 1) / 99f);
                marks.add(new Mark(point, x, y, radius));
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            drawAxis(canvas, bounds);
            for (Mark mark : marks) if (!evidence.contains(mark.point().id())) drawMark(canvas, mark, false);
            for (Mark mark : marks) if (evidence.contains(mark.point().id())) drawMark(canvas, mark, true);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (nearest(event.getX(), event.getY()) < 0) return false;
                    setPressed(true);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!isPressed()) return false;
                    setPressed(false);
                    int index = nearest(event.getX(), event.getY());
                    if (index >= 0) {
                        selected = index;
                        performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    setPressed(false);
                    return true;
                default:
                    return isPressed();
            }
        }

        @Override public boolean performClick() {
            if (report.points().isEmpty()) return super.performClick();
            super.performClick();
            showPoint(selected < 0 ? report.points().size() - 1 : selected);
            return true;
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            int count = report.points().size();
            if (count < 2) return;
            info.setScrollable(true);
            if (selected < count - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (selected != 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
            int count = report.points().size();
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && selected < count - 1) {
                showPoint(selected + 1);
                return true;
            }
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && count > 0 && selected != 0) {
                showPoint(selected < 0 ? count - 1 : selected - 1);
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }
    }

    private void drawAxis(Canvas canvas, RectF bounds) {
        stroke(R.color.ink, 1);
        canvas.drawLine(bounds.left, bounds.top, bounds.left, bounds.bottom, paint);
        canvas.drawLine(bounds.left, bounds.bottom, bounds.right, bounds.bottom, paint);
        fill(R.color.ink);
        paint.setTextSize(dp(12));
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(text(R.string.records_unit_kg), dp(2), dp(15), paint);
        if (!report.points().isEmpty()) canvas.drawText(number(maxKg), dp(2), bounds.top + dp(8), paint);
        canvas.drawText("0", dp(2), bounds.bottom, paint);
    }

    private void drawMark(Canvas canvas, Mark mark, boolean cited) {
        SetPoint point = mark.point();
        int token = point.date().isBefore(monday) ? R.color.chart_lower_soft : R.color.chart_lower;
        fill(point.hasPartialReps() ? R.color.surface : token);
        canvas.drawCircle(mark.x(), mark.y(), mark.radius(), paint);
        if (point.hasPartialReps()) {
            stroke(token, 2);
            canvas.drawCircle(mark.x(), mark.y(), mark.radius(), paint);
        }
        if (cited) {
            stroke(R.color.surface, 2);
            canvas.drawCircle(mark.x(), mark.y(), mark.radius() + dp(2), paint);
            stroke(R.color.chart_evidence, 2);
            canvas.drawCircle(mark.x(), mark.y(), mark.radius() + dp(4), paint);
            fill(R.color.chart_evidence_text);
            paint.setTextSize(dp(12));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(Integer.toString(point.totalReps()), mark.x(), mark.y() - mark.radius() - dp(5), paint);
        }
    }

    private int nearest(float x, float y) {
        float distance = dp(POINT_TARGET_DP) / 2f;
        float ringDistance = dp(2);
        int citedOutline = -1;
        int nearest = -1;
        for (int index = 0; index < marks.size(); index++) {
            Mark mark = marks.get(index);
            float candidate = (float) Math.hypot(x - mark.x(), y - mark.y());
            if (evidence.contains(mark.point().id())) {
                float offset = Math.abs(candidate - (mark.radius() + dp(4)));
                if (offset <= ringDistance) {
                    ringDistance = offset;
                    citedOutline = index;
                }
            }
            if (candidate <= distance) {
                distance = candidate;
                nearest = index;
            }
        }
        return citedOutline >= 0 ? citedOutline : nearest;
    }

    private void showPoint(int index) {
        selected = index;
        SetPoint point = report.points().get(index);
        String label = text(R.string.records_point_details, dateLabel(point.date()),
                number(point.kg().doubleValue()), point.totalReps(), point.partialReps());
        details.setText(label);
        plot.setContentDescription(label);
        details.setVisibility(VISIBLE);
        // A smooth scroll can intercept the next tap on the plot.
        details.post(() -> details.requestRectangleOnScreen(
                new Rect(0, 0, details.getWidth(), details.getHeight()), true));
    }

    private String dateLabel(LocalDate date) { return ExerciseRecordsDates.format(date, report.end()); }

    // The week series and comparison period are supplied when constructing the chart.
    @SuppressLint("ViewConstructor")
    static final class WeeklyVolume extends ChartView {
        WeeklyVolume(Context context, ExerciseRecordsData.Report report, LocalDate monday) {
            super(context);
            String title = text(R.string.records_weekly_volume);
            if (report.points().isEmpty() && report.weeks().stream().noneMatch(week -> week.planned() != null)) {
                addPlot(42, this::frame);
                summarize(text(R.string.records_empty_period));
                return;
            }
            double max = 1;
            for (ExerciseRecordsData.Weekly week : report.weeks()) {
                max = Math.max(max, week.actual().doubleValue());
                if (week.planned() != null) max = Math.max(max, week.planned().doubleValue());
            }
            final double scale = max;
            StringBuilder summary = new StringBuilder(title);
            for (ExerciseRecordsData.Weekly week : report.weeks()) {
                String actual = text(R.string.records_week_value, ExerciseRecordsDates.format(week.monday(), report.end()),
                        number(week.actual().doubleValue()));
                BigDecimal planned = week.planned();
                if (planned != null) actual = pair(actual, text(R.string.records_week_plan, number(planned.doubleValue())));
                TextView row = label();
                row.setText(actual);
                row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addBeforeCaption(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                addPlot(24, (canvas, bounds) -> {
                    frame(canvas, bounds);
                    int token = week.monday().equals(monday) ? R.color.chart_lower : R.color.chart_lower_soft;
                    fill(token);
                    float end = position(week.actual().doubleValue(), 0, scale, bounds.left, bounds.right);
                    canvas.drawRect(bounds.left, bounds.top, end, bounds.bottom, paint);
                    if (planned != null) {
                        float tick = position(planned.doubleValue(), 0, scale, bounds.left, bounds.right);
                        goalTick(canvas, tick, bounds.top, bounds.bottom);
                    }
                });
                summary.append('\n').append(actual);
            }
            summarize(summary, text(R.string.records_week_legend));
        }
    }
}
