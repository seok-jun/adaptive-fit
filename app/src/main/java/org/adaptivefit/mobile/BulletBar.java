package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RectF;

/** Single attainment bar. The caller supplies the amount and target in the same unit. */
public final class BulletBar extends ChartView {
    private final Plot plot;
    private Double actual, goal;
    private int token;

    public BulletBar(Context context) {
        super(context);
        plot = addPlot(36, this::drawBar);
        setData("", "", null, null, R.color.chart_lower);
    }

    public void setData(String title, String unit, Double value, Double target, int colorToken) {
        if (value != null) requireValue(value);
        if (target != null) requireValue(target);
        actual = value;
        goal = target;
        token = colorToken;
        String description = value == null ? text(R.string.chart_empty, title)
                : text(R.string.chart_bar_value, title, number(value), unit);
        if (target != null) {
            description = pair(description, text(R.string.chart_goal_value, number(target), unit));
            if (value != null && value > target) {
                description = pair(description, text(R.string.chart_bullet_over, number(value - target), unit));
            }
        }
        summarize(description);
        plot.invalidate();
    }

    private void drawBar(Canvas canvas, RectF bounds) {
        fill(R.color.chart_grid);
        int track = paint.getColor();
        canvas.drawRect(bounds, paint);
        double scale = Math.max(actual == null ? 0 : actual, goal == null ? 0 : goal);
        if (scale == 0) scale = 1;
        float end = position(actual == null ? 0 : actual, 0, scale, bounds.left, bounds.right);
        fill(token);
        canvas.drawRect(bounds.left, bounds.top, end, bounds.bottom, paint);
        if (end > bounds.left && end < bounds.right) {
            // At 0.18 relative luminance, black and white have about the same contrast.
            paint.setColor(Color.luminance(track) >= 0.18f ? Color.BLACK : Color.WHITE);
            canvas.drawRect(Math.max(bounds.left, end - dp(2)), bounds.top, end, bounds.bottom, paint);
        }
        stroke(R.color.ink, 1);
        canvas.drawRect(bounds, paint);
        if (goal != null) {
            float target = position(goal, 0, scale, bounds.left, bounds.right);
            overflow(canvas, bounds, target, end);
            goalTick(canvas, target, bounds.top, bounds.bottom);
        }
    }
}
