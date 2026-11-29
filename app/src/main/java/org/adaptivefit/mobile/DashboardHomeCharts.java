package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class DashboardHomeCharts {
    static final int[] HEAT = {R.color.surface, R.color.chart_heat_1, R.color.chart_heat_2,
            R.color.chart_heat_3, R.color.chart_heat_4};

    private DashboardHomeCharts() {}

    private abstract static class Plot extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Plot(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        final int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

        final void fill(int resource) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(getContext().getColor(resource));
        }

        final void stroke(int resource, int width) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(width));
            paint.setColor(getContext().getColor(resource));
        }
    }

    static final class VolumePlot extends Plot {
        private final Map<ExerciseBodyPart, BigDecimal> volumes;
        private final BigDecimal max;

        VolumePlot(Context context, Map<ExerciseBodyPart, BigDecimal> volumes, BigDecimal max) {
            super(context);
            this.volumes = volumes;
            this.max = max;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float bottom = getHeight() - dp(2);
            if (max.signum() > 0) {
                float top = bottom;
                for (ExerciseBodyPart part : DashboardHomeData.PARTS) {
                    BigDecimal volume = volumes.get(part);
                    if (volume == null || volume.signum() <= 0) continue;
                    float height = (bottom - dp(4)) * volume.divide(max, MathContext.DECIMAL64).floatValue();
                    fill(part.colorResource);
                    canvas.drawRect(dp(4), top - height, getWidth() - dp(4), top, paint);
                    top -= height;
                }
            }
            fill(R.color.chart_cell_edge);
            canvas.drawRect(0, bottom, getWidth(), getHeight(), paint);
        }
    }

    static final class HeatColumn extends Plot {
        private final int[] levels;
        private final int today;

        HeatColumn(Context context, int[] levels, int today) {
            super(context);
            this.levels = levels;
            this.today = today;
        }

        @Override public CharSequence getAccessibilityClassName() { return android.widget.Button.class.getName(); }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float height = (getHeight() - dp(8)) / 7f;
            for (int day = 0; day < levels.length; day++) {
                float top = dp(4) + day * height;
                int level = levels[day];
                if (level == 0) stroke(R.color.chart_cell_edge, 2);
                else fill(HEAT[level]);
                canvas.drawRect(dp(6), top + dp(2), getWidth() - dp(6), top + height - dp(2), paint);
                if (day == today && level > 0) {
                    fill(R.color.surface);
                    canvas.drawCircle(getWidth() / 2f, top + height / 2, dp(5), paint);
                    fill(R.color.ink);
                    canvas.drawCircle(getWidth() / 2f, top + height / 2, dp(2), paint);
                }
            }
            if (isSelected()) {
                stroke(R.color.active, 2);
                canvas.drawRect(dp(1), dp(1), getWidth() - dp(1), getHeight() - dp(1), paint);
            }
        }
    }

    record Share(ExerciseBodyPart part, long sets, String label, String description) {}

    static final class BalancePlot extends Plot {
        private final Paint labels = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Share> shares;
        private final long sum;
        private final int height;

        BalancePlot(Context context, List<Share> shares, float labelSize) {
            super(context);
            this.shares = shares;
            sum = shares.stream().mapToLong(Share::sets).sum();
            height = dp(48);
            labels.setTextSize(labelSize);
            labels.setFontFeatureSettings("tnum");
            labels.setTextAlign(Paint.Align.CENTER);
        }

        List<Share> fallback(int width) {
            List<Share> result = new ArrayList<>();
            for (Share share : shares) if (!fits(share, span(share, width))) result.add(share);
            return result;
        }

        private float span(Share share, int width) {
            return Math.max(0, width - dp(2) * (shares.size() - 1)) * (share.sets() / (float) sum);
        }

        private boolean fits(Share share, float width) {
            Paint.FontMetrics metrics = labels.getFontMetrics();
            return width >= labels.measureText(share.label()) + dp(8) && height >= metrics.bottom - metrics.top;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (shares.isEmpty()) {
                stroke(R.color.chart_cell_edge, 2);
                canvas.drawRect(dp(1), dp(1), getWidth() - dp(1), getHeight() - dp(1), paint);
                return;
            }
            float left = 0;
            for (Share share : shares) {
                float width = span(share, getWidth());
                float right = left + width;
                fill(share.part().colorResource);
                canvas.drawRect(left, 0, right, getHeight(), paint);
                if (fits(share, width)) {
                    labels.setColor(getContext().getColor(share.part().textColorResource));
                    float baseline = (getHeight() - labels.ascent() - labels.descent()) / 2f;
                    canvas.drawText(share.label(), (left + right) / 2f, baseline, labels);
                }
                left = right + dp(2);
            }
        }
    }
}
