package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Each mark represents one set ID. Hollow marks represent sets with partial reps. */
public final class DotPlot extends ChartView {
    public record Point(long id, LocalDate date, double kg, int totalReps, boolean partialReps) {
        public Point {
            Objects.requireNonNull(date);
            requireValue(kg);
            if (totalReps < 1) throw new IllegalArgumentException("Expected positive reps");
        }
    }

    private final Plot plot;
    private List<Point> points;
    private Set<Long> evidence;
    private int token;
    private double minKg, maxKg;
    private long firstDay, lastDay;

    public DotPlot(Context context) {
        super(context);
        plot = new Plot(this::drawSets, 16);
        addBeforeCaption(plot, new LayoutParams(LayoutParams.MATCH_PARENT, dp(152)));
        setData("", R.color.chart_lower, Collections.emptyList(), Collections.emptySet());
    }

    public void setData(String title, int colorToken, List<Point> values, Set<Long> evidenceIds) {
        points = new ArrayList<>(values);
        evidence = new HashSet<>(evidenceIds);
        token = colorToken;
        if (points.isEmpty()) {
            summarize(text(R.string.chart_empty, title));
            plot.invalidate();
            return;
        }
        minKg = Double.POSITIVE_INFINITY;
        maxKg = 0;
        firstDay = Long.MAX_VALUE;
        lastDay = Long.MIN_VALUE;
        int partialSets = 0, highlighted = 0;
        for (Point point : points) {
            minKg = Math.min(minKg, point.kg());
            maxKg = Math.max(maxKg, point.kg());
            long day = point.date().toEpochDay();
            firstDay = Math.min(firstDay, day);
            lastDay = Math.max(lastDay, day);
            if (point.partialReps()) partialSets++;
            if (evidence.contains(point.id())) highlighted++;
        }
        summarize(pair(text(R.string.chart_dot_summary, title, points.size(), number(minKg), number(maxKg),
                partialSets, highlighted),
                text(R.string.chart_date_range, date(LocalDate.ofEpochDay(firstDay)), date(LocalDate.ofEpochDay(lastDay)))));
        plot.invalidate();
    }

    private void drawSets(Canvas canvas, RectF bounds) {
        frame(canvas, bounds);
        for (Point point : points) if (!evidence.contains(point.id())) drawPoint(canvas, bounds, point, false);
        for (Point point : points) if (evidence.contains(point.id())) drawPoint(canvas, bounds, point, true);
    }

    private void drawPoint(Canvas canvas, RectF bounds, Point point, boolean highlighted) {
        float x = position(point.date().toEpochDay(), firstDay, lastDay, bounds.left, bounds.right);
        float y = position(point.kg(), minKg, maxKg, bounds.bottom, bounds.top);
        float proportion = (Math.min(point.totalReps(), 100) - 1) / 99f;
        float radius = dp(3) + (dp(10) - dp(3)) * (float) Math.sqrt(proportion);
        fill(point.partialReps() ? R.color.surface : token);
        canvas.drawCircle(x, y, radius, paint);
        if (point.partialReps()) {
            stroke(token, 2);
            canvas.drawCircle(x, y, radius, paint);
        }
        if (highlighted) {
            stroke(R.color.surface, 2);
            canvas.drawCircle(x, y, radius + dp(2), paint);
            stroke(R.color.chart_evidence, 2);
            canvas.drawCircle(x, y, radius + dp(4), paint);
        }
    }
}
