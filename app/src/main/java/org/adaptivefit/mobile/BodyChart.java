package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.widget.TextView;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;

final class BodyChart extends ChartView {
    private enum Marker { MEASUREMENT, AVERAGE, GOAL }

    static final int PLOT_INSET_DP = 6;
    private static final String SWATCH = "\uFFFC\u00A0";
    private final BodyRecords.Trend trend;
    private final BigDecimal low;
    private final BigDecimal high;
    private final long days;

    BodyChart(Context context, BodyRecords.Trend trend, LocalDate today, int title, int unit, boolean compact) {
        super(context);
        this.trend = trend;
        days = trend.last().toEpochDay() - trend.first().toEpochDay();
        BigDecimal min = trend.goal(), max = trend.goal();
        for (BodyRecords.Point point : trend.points()) {
            min = min == null ? point.value() : min.min(point.value());
            max = max == null ? point.value() : max.max(point.value());
            if (point.average() != null) {
                min = min.min(point.average());
                max = max.max(point.average());
            }
        }
        low = min;
        high = max;
        TextView scale = label();
        if (low != null && !compact) {
            scale.setText(scaleLabel(title, unit));
            addBeforeCaption(scale, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        Plot plot = new Plot(this::drawTrend, PLOT_INSET_DP);
        int height = Foundation.size(context, compact ? R.dimen.body_card_plot : R.dimen.body_detail_plot);
        addBeforeCaption(plot, new LayoutParams(LayoutParams.MATCH_PARENT, height));
        plot.setId(R.id.body_chart_plot);

        String range = text(R.string.body_range, ExerciseRecordsDates.format(trend.first(), today),
                ExerciseRecordsDates.format(trend.last(), today));
        SpannableStringBuilder caption = new SpannableStringBuilder(range);
        if (!trend.points().isEmpty() && title == R.string.body_weight) {
            addLegend(caption, Marker.MEASUREMENT, text(R.string.body_weight_legend));
        }
        if (trend.points().stream().anyMatch(point -> point.average() != null)) {
            addLegend(caption, Marker.AVERAGE, text(R.string.body_mean_legend));
        }
        if (trend.goal() != null) {
            addLegend(caption, Marker.GOAL, text(R.string.body_goal_legend, measurement(unit, trend.goal())));
        }
        String summary = text(R.string.body_chart_empty, text(title));
        if (!trend.points().isEmpty()) {
            BodyRecords.Point last = trend.points().get(trend.points().size() - 1);
            String date = ExerciseRecordsDates.format(last.date(), today), value = measurement(unit, last.value());
            summary = text(R.string.body_chart_summary, text(title), trend.points().size(), date, value);
            if (!compact) caption.append(" · ").append(text(R.string.body_measurement, date, value));
        }
        summarize(pair(summary, caption.toString().replace(SWATCH, "")), caption);
    }

    private void addLegend(SpannableStringBuilder caption, Marker marker, String label) {
        caption.append(" · ");
        int start = caption.length();
        caption.append(SWATCH).append(label);
        caption.setSpan(new ReplacementSpan() {
            @Override public int getSize(Paint textPaint, CharSequence text, int start, int end,
                                         Paint.FontMetricsInt metrics) {
                return dp(20);
            }

            @Override public void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                                       int top, int baseline, int bottom, Paint textPaint) {
                float center = baseline + (textPaint.ascent() + textPaint.descent()) / 2;
                drawMarker(canvas, marker, x + dp(8), center);
            }
        }, start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private String scaleLabel(int title, int unit) {
        BigDecimal start = low, end = high;
        if (title == R.string.body_weight && low.compareTo(high) != 0) {
            // Round outwards so the label still covers every point. Keep hundredths for narrow ranges.
            int decimals = high.subtract(low).compareTo(BigDecimal.valueOf(0.1)) < 0 ? 2 : 1;
            start = low.setScale(decimals, RoundingMode.FLOOR);
            end = high.setScale(decimals, RoundingMode.CEILING);
        }
        return text(R.string.body_scale, measurement(unit, start), measurement(unit, end));
    }

    private String measurement(int unit, BigDecimal value) {
        return text(unit, BodyRecords.formatNumber(value));
    }

    private void drawTrend(Canvas canvas, RectF bounds) {
        frame(canvas, bounds);
        if (trend.goal() != null) {
            drawGoalLine(canvas, bounds.left, bounds.right, y(trend.goal(), bounds));
        }
        BodyRecords.Point previous = null;
        for (BodyRecords.Point point : trend.points()) {
            if (point.follows(previous)) {
                drawLine(canvas, bounds, previous, point, previous.value(), point.value(), R.color.chart_body_soft, 2);
                if (previous.average() != null && point.average() != null) {
                    drawLine(canvas, bounds, previous, point, previous.average(), point.average(), R.color.chart_body, 3);
                }
            }
            previous = point;
        }
        for (BodyRecords.Point point : trend.points()) {
            if (point.average() != null) {
                drawMarker(canvas, Marker.AVERAGE, x(point, bounds), y(point.average(), bounds));
            }
        }
        for (BodyRecords.Point point : trend.points()) {
            drawMarker(canvas, Marker.MEASUREMENT, x(point, bounds), y(point.value(), bounds));
        }
    }

    private void drawMarker(Canvas canvas, Marker marker, float x, float y) {
        switch (marker) {
            case MEASUREMENT -> {
                fill(R.color.chart_body_soft);
                canvas.drawCircle(x, y, dp(3), paint);
            }
            case AVERAGE -> {
                stroke(R.color.chart_body, 2);
                canvas.drawCircle(x, y, dp(5), paint);
            }
            case GOAL -> drawGoalLine(canvas, x - dp(8), x + dp(8), y);
        }
    }

    private void drawGoalLine(Canvas canvas, float left, float right, float y) {
        stroke(R.color.ink, 2);
        paint.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(4)}, 0));
        canvas.drawLine(left, y, right, y, paint);
        paint.setPathEffect(null);
    }

    private void drawLine(Canvas canvas, RectF bounds, BodyRecords.Point first, BodyRecords.Point last,
                          BigDecimal from, BigDecimal to, int color, int width) {
        stroke(color, width);
        canvas.drawLine(x(first, bounds), y(from, bounds), x(last, bounds), y(to, bounds), paint);
    }

    private float x(BodyRecords.Point point, RectF bounds) {
        return position(point.date().toEpochDay() - trend.first().toEpochDay(), 0, days, bounds.left, bounds.right);
    }

    private float y(BigDecimal value, RectF bounds) {
        BigDecimal span = high.subtract(low);
        if (span.signum() == 0) return bounds.centerY();
        float fraction = value.subtract(low).divide(span, MathContext.DECIMAL64).floatValue();
        return bounds.bottom - fraction * bounds.height();
    }
}
