package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** A part-to-whole bar. Inputs are raw amounts; the component normalizes them to fill one track. */
public final class StackedShareBar extends ChartView {
    public record Segment(ExerciseBodyPart part, double amount) {
        public Segment {
            Objects.requireNonNull(part);
            requireValue(amount);
        }
    }

    private final Plot plot;
    private final TextView breakdown;
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics metrics = new Paint.FontMetrics();
    private final StringBuilder fallback = new StringBuilder();
    private List<Segment> segments = Collections.emptyList();
    private List<String> labels = Collections.emptyList();
    private double total;

    public StackedShareBar(Context context) {
        super(context);
        plot = addPlot(48, this::drawShares);
        breakdown = label();
        breakdown.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addBeforeCaption(breakdown, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        labelPaint.setFontFeatureSettings("tnum");
        setData("", Collections.emptyList());
    }

    public void setData(String title, List<Segment> values) {
        double sum = 0;
        for (Segment segment : values) sum += segment.amount();
        requireValue(sum);
        total = sum;
        segments = new ArrayList<>(values);
        labels = new ArrayList<>(values.size());
        for (Segment segment : segments) {
            if (total > 0) labels.add(text(R.string.chart_share_label, text(segment.part().labelResource),
                    percent(segment.amount() / total)));
        }
        String lines = String.join("\n", labels);
        if (total == 0) summarize(text(R.string.chart_empty, title));
        else summarize(title + "\n" + lines, title);
        if (plot.getWidth() > 0) updateBreakdown(plot.getWidth());
        plot.invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        updateBreakdown(MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight());
        super.onMeasure(widthSpec, heightSpec);
    }

    private void updateBreakdown(int plotWidth) {
        labelPaint.setTextSize(labelSize());
        float width = plotWidth - 2 * dp(5);
        labelPaint.getFontMetrics(metrics);
        fallback.setLength(0);
        for (int i = 0; i < labels.size(); i++) {
            float segmentWidth = width * (float) (segments.get(i).amount() / total);
            if (!fits(labels.get(i), segmentWidth, dp(48) - 2 * dp(5))) {
                if (fallback.length() > 0) fallback.append('\n');
                fallback.append(labels.get(i));
            }
        }
        String label = fallback.toString();
        if (!label.contentEquals(breakdown.getText())) breakdown.setText(label);
        breakdown.setVisibility(fallback.length() == 0 ? GONE : VISIBLE);
    }

    private boolean fits(String label, float width, float height) {
        return width >= labelPaint.measureText(label) + dp(8) && height >= metrics.bottom - metrics.top;
    }

    private void drawShares(Canvas canvas, RectF bounds) {
        if (total == 0) {
            frame(canvas, bounds);
            return;
        }
        labelPaint.setTextSize(labelSize());
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.getFontMetrics(metrics);
        float x = bounds.left;
        double accumulated = 0;
        for (int i = 0; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            if (segment.amount() == 0) continue;
            accumulated += segment.amount();
            float right = position(accumulated, 0, total, bounds.left, bounds.right);
            fill(segment.part().colorResource);
            canvas.drawRect(x, bounds.top, right, bounds.bottom, paint);
            if (x > bounds.left) {
                stroke(R.color.surface, 1);
                canvas.drawLine(x, bounds.top, x, bounds.bottom, paint);
            }
            String label = labels.get(i);
            if (fits(label, right - x, bounds.height())) {
                labelPaint.setColor(color(segment.part().textColorResource));
                canvas.drawText(label, (x + right) / 2, bounds.centerY() - (metrics.ascent + metrics.descent) / 2,
                        labelPaint);
            }
            x = right;
        }
    }
}
