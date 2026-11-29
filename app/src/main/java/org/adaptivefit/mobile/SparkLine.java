package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Trend with gaps wherever a bucket is unmeasured or omitted. */
public final class SparkLine extends ChartView {
    public enum Cadence {
        DAILY(1), WEEKLY(7);

        private final int days;
        Cadence(int days) { this.days = days; }
    }

    public record Sample(LocalDate date, Double value) {
        public Sample {
            Objects.requireNonNull(date);
            if (value != null) requireValue(value);
        }
    }

    private final Plot plot;
    private List<Sample> samples = Collections.emptyList();
    private Double goal;
    private int last = -1;
    private double min, max;
    private int token, pastToken;
    private Cadence cadence;

    public SparkLine(Context context) {
        super(context);
        plot = addPlot(112, this::drawTrend);
        setData("", "", Cadence.DAILY, Collections.emptyList(), null, R.color.chart_body);
    }

    /** Use chart_body for weight and chart_lower for weekly progress. Dates must be strictly ascending. */
    public void setData(String title, String unit, Cadence cadence, List<Sample> values,
                        Double target, int colorToken) {
        Objects.requireNonNull(cadence);
        if (target != null) requireValue(target);
        int count = 0, lastIndex = -1;
        double low = target == null ? Double.POSITIVE_INFINITY : target;
        double high = target == null ? 0 : target;
        LocalDate previous = null;
        for (int i = 0; i < values.size(); i++) {
            Sample sample = values.get(i);
            if (previous != null && !sample.date().isAfter(previous)) {
                throw new IllegalArgumentException("Expected ascending sample dates");
            }
            previous = sample.date();
            if (sample.value() == null) continue;
            count++;
            lastIndex = i;
            low = Math.min(low, sample.value());
            high = Math.max(high, sample.value());
        }
        samples = new ArrayList<>(values);
        goal = target;
        last = lastIndex;
        min = low;
        max = high;
        this.cadence = cadence;
        token = colorToken;
        pastToken = token;
        if (token == R.color.chart_body) pastToken = R.color.chart_body_soft;
        if (token == R.color.chart_lower) pastToken = R.color.chart_lower_soft;
        String description = count == 0 ? text(R.string.chart_empty, title)
                : text(R.string.chart_trend, title, count, number(samples.get(last).value()), unit);
        if (goal != null) description = pair(description, text(R.string.chart_goal_value, number(goal), unit));
        summarize(description);
        plot.invalidate();
    }

    private void drawTrend(Canvas canvas, RectF bounds) {
        frame(canvas, bounds);
        if (goal != null) {
            float y = position(goal, min, max, bounds.bottom, bounds.top);
            stroke(R.color.ink, 2);
            canvas.drawLine(bounds.left, y, bounds.right, y, paint);
        }
        if (last < 0) return;
        long start = samples.get(0).date().toEpochDay(), end = samples.get(samples.size() - 1).date().toEpochDay();
        float previousX = 0, previousY = 0;
        long previousDay = 0;
        boolean havePrevious = false;
        for (int i = 0; i <= last; i++) {
            Sample sample = samples.get(i);
            if (sample.value() == null) {
                havePrevious = false;
                continue;
            }
            long day = sample.date().toEpochDay();
            float x = position(day, start, end, bounds.left, bounds.right);
            float y = position(sample.value(), min, max, bounds.bottom, bounds.top);
            if (havePrevious && day - previousDay == cadence.days) {
                stroke(pastToken, 2);
                canvas.drawLine(previousX, previousY, x, y, paint);
            }
            fill(i == last ? token : pastToken);
            canvas.drawCircle(x, y, dp(i == last ? 5 : 2), paint);
            previousX = x;
            previousY = y;
            previousDay = day;
            havePrevious = true;
        }
    }
}
