package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;

/** Rows share the same scale. A divider and the row label identify the amount above the target. */
public final class TargetBarChart extends ChartView {
    public record Bar(String label, double value, Double target) {
        public Bar {
            requireValue(value);
            if (target != null) requireValue(target);
        }
    }

    public TargetBarChart(Context context) {
        super(context);
        setData("", "", R.color.chart_lower, Collections.emptyList());
    }

    public void setData(String title, String unit, int colorToken, List<Bar> bars) {
        double maximum = 0;
        for (Bar bar : bars) {
            maximum = Math.max(maximum, bar.value());
            if (bar.target() != null) maximum = Math.max(maximum, bar.target());
        }
        final double scale = maximum == 0 ? 1 : maximum;
        while (getChildCount() > 1) removeViewAt(0);
        if (bars.isEmpty()) {
            addPlot(36, this::frame);
            summarize(text(R.string.chart_empty, title));
            return;
        }
        StringBuilder description = new StringBuilder(title);
        for (Bar bar : bars) {
            String line = text(R.string.chart_bar_value, bar.label(), number(bar.value()), unit);
            if (bar.target() != null) {
                line = pair(line, text(R.string.chart_goal_value, number(bar.target()), unit));
                if (bar.value() > bar.target()) {
                    line = pair(line, text(R.string.chart_over_value, number(bar.value() - bar.target()), unit));
                }
            }
            description.append('\n').append(line);
            TextView label = label();
            label.setText(line);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addBeforeCaption(label, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            addPlot(30, (canvas, bounds) -> drawBar(canvas, bounds, bar, colorToken, scale));
        }
        summarize(description, title);
    }

    private void drawBar(Canvas canvas, RectF bounds, Bar bar, int token, double scale) {
        frame(canvas, bounds);
        float end = position(bar.value(), 0, scale, bounds.left, bounds.right);
        fill(token);
        canvas.drawRect(bounds.left, bounds.top, end, bounds.bottom, paint);
        if (bar.target() != null) {
            float target = position(bar.target(), 0, scale, bounds.left, bounds.right);
            overflow(canvas, bounds, target, end);
            goalTick(canvas, target, bounds.top, bounds.bottom);
        }
    }
}
