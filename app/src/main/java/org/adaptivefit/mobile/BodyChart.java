package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.RectF;
import android.widget.TextView;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

final class BodyChart extends ChartView {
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
            scale.setText(text(R.string.body_scale, measurement(unit, low), measurement(unit, high)));
            addBeforeCaption(scale, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        Plot plot = new Plot(this::drawTrend, 5);
        int height = Foundation.size(context, compact ? R.dimen.body_card_plot : R.dimen.body_detail_plot);
        addBeforeCaption(plot, new LayoutParams(LayoutParams.MATCH_PARENT, height));
        plot.setId(R.id.body_chart_plot);

        String range = text(R.string.body_range, ExerciseRecordsDates.format(trend.first(), today),
                ExerciseRecordsDates.format(trend.last(), today));
        List<String> labels = new ArrayList<>();
        labels.add(range);
        if (!trend.points().isEmpty()) {
            if (title == R.string.body_weight) labels.add(text(R.string.body_weight_legend));
            if (trend.points().stream().anyMatch(point -> point.average() != null)) {
                labels.add(text(R.string.body_mean_legend));
            }
        }
        if (trend.goal() != null) labels.add(text(R.string.body_goal_legend, measurement(unit, trend.goal())));
        String summary = text(R.string.body_chart_empty, text(title));
        if (!trend.points().isEmpty()) {
            BodyRecords.Point last = trend.points().get(trend.points().size() - 1);
            String date = ExerciseRecordsDates.format(last.date(), today), value = measurement(unit, last.value());
            summary = text(R.string.body_chart_summary, text(title), trend.points().size(), date, value);
            if (!compact) labels.add(text(R.string.body_measurement, date, value));
        }
        String caption = String.join(" · ", labels);
        summarize(pair(summary, caption), caption);
    }

    private String measurement(int unit, BigDecimal value) {
        return text(unit, BodyRecords.formatNumber(value));
    }

    private void drawTrend(Canvas canvas, RectF bounds) {
        frame(canvas, bounds);
        if (trend.goal() != null) {
            stroke(R.color.ink, 2);
            paint.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(4)}, 0));
            float y = y(trend.goal(), bounds);
            canvas.drawLine(bounds.left, y, bounds.right, y, paint);
            paint.setPathEffect(null);
        }
        BodyRecords.Point previous = null;
        for (BodyRecords.Point point : trend.points()) {
            if (point.follows(previous)) {
                drawLine(canvas, bounds, previous, point, previous.value(), point.value(), R.color.chart_body_soft, 2);
                if (previous.average() != null && point.average() != null) {
                    drawLine(canvas, bounds, previous, point, previous.average(), point.average(), R.color.chart_body, 3);
                }
            }
            if (point.average() != null) {
                fill(R.color.chart_body);
                canvas.drawCircle(x(point, bounds), y(point.average(), bounds), dp(2), paint);
            }
            previous = point;
        }
        fill(R.color.chart_body_soft);
        for (BodyRecords.Point point : trend.points()) {
            canvas.drawCircle(x(point, bounds), y(point.value(), bounds), dp(3), paint);
        }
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
