package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;

abstract class ChartView extends LinearLayout {
    protected final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextView caption;

    ChartView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        int pad = dp(8);
        setPadding(pad, pad, pad, pad);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        caption = label();
        caption.setPadding(0, pad, 0, 0);
        addView(caption, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        updateTheme();
    }

    @Override protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateTheme();
        invalidate();
    }

    private void updateTheme() {
        setBackgroundColor(color(R.color.surface));
        caption.setTextColor(color(R.color.ink));
        caption.setTextSize(14);
    }

    protected final TextView label() {
        TextView text = new TextView(getContext());
        text.setTextColor(color(R.color.ink));
        text.setTextSize(14);
        text.setFontFeatureSettings("tnum");
        return text;
    }

    /** Also exposed via the wrapping caption's accessibility node. */
    public final CharSequence summary() { return caption.getContentDescription(); }

    protected final void summarize(CharSequence content) { summarize(content, content); }

    protected final void summarize(CharSequence content, CharSequence visibleCaption) {
        caption.setText(visibleCaption);
        caption.setContentDescription(content);
        setContentDescription(content);
    }

    protected final float labelSize() { return caption.getTextSize(); }
    protected final void addBeforeCaption(View child, LayoutParams params) {
        addView(child, indexOfChild(caption), params);
    }

    protected interface Painter { void draw(Canvas canvas, RectF bounds); }

    protected final class Plot extends View {
        private final RectF bounds = new RectF();
        private final Painter renderer;
        private final int inset;

        Plot(Painter renderer, int insetDp) {
            super(ChartView.this.getContext());
            this.renderer = renderer;
            inset = dp(insetDp);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            if (getWidth() <= 2 * inset || getHeight() <= 2 * inset) return;
            bounds.set(inset, inset, getWidth() - inset, getHeight() - inset);
            renderer.draw(canvas, bounds);
        }
    }

    protected final Plot addPlot(int heightDp, Painter renderer) {
        Plot plot = new Plot(renderer, 5);
        addBeforeCaption(plot, new LayoutParams(LayoutParams.MATCH_PARENT, dp(heightDp)));
        return plot;
    }

    protected final int dp(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    protected final int color(int id) { return getContext().getColor(id); }
    protected final String text(int id, Object... args) { return getResources().getString(id, args); }
    protected final String pair(String first, String second) { return text(R.string.chart_summary_pair, first, second); }

    protected final String number(double value) {
        NumberFormat format = NumberFormat.getNumberInstance(locale());
        format.setMaximumFractionDigits(2);
        return format.format(value);
    }

    protected final String percent(double fraction) {
        NumberFormat format = NumberFormat.getPercentInstance(locale());
        format.setMaximumFractionDigits(1);
        return format.format(fraction);
    }

    protected final String date(LocalDate date) {
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale()).format(date);
    }

    private Locale locale() { return getResources().getConfiguration().getLocales().get(0); }

    protected final void fill(int token) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color(token));
    }

    protected final void stroke(int token, int widthDp) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(widthDp));
        paint.setColor(color(token));
    }

    protected final void frame(Canvas canvas, RectF bounds) {
        stroke(R.color.chart_grid, 2);
        canvas.drawRect(bounds, paint);
        canvas.drawLine(bounds.left, bounds.centerY(), bounds.right, bounds.centerY(), paint);
    }

    protected final void overflow(Canvas canvas, RectF bounds, float from, float to) {
        if (to <= from) return;
        canvas.save();
        canvas.clipRect(from, bounds.top, to, bounds.bottom);
        stroke(R.color.surface, 1);
        for (float x = from; x < to + bounds.height(); x += dp(6)) {
            canvas.drawLine(x - bounds.height(), bounds.bottom, x, bounds.top, paint);
        }
        canvas.restore();
    }

    protected final void goalTick(Canvas canvas, float x, float y1, float y2) {
        stroke(R.color.surface, 4);
        canvas.drawLine(x, y1, x, y2, paint);
        stroke(R.color.ink, 2);
        canvas.drawLine(x, y1, x, y2, paint);
    }

    protected static void requireValue(double value) {
        if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Expected a finite nonnegative value");
    }

    protected static float position(double value, double min, double max, float from, float to) {
        return min == max ? (from + to) / 2 : from + (to - from) * (float) ((value - min) / (max - min));
    }
}
