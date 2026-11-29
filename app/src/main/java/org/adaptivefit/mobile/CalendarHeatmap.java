package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** Twelve Monday-first weeks. The caller supplies activity levels from 1 to 4. */
public final class CalendarHeatmap extends ChartView {
    public static final int WEEKS = 12;
    private static final int DAYS = 7;
    private static final int[] COLORS = {R.color.chart_heat_0, R.color.chart_heat_1, R.color.chart_heat_2,
            R.color.chart_heat_3, R.color.chart_heat_4};

    private final int weekWidth;
    private final Plot plot;
    private final TextView detail;
    private final Button[] weekButtons = new Button[WEEKS];
    private final int[][] levels = new int[WEEKS][DAYS];
    private final String[] levelLabels;
    private final HorizontalScrollView scroll;
    private LocalDate firstMonday, today;
    private int selected, todayWeek, todayRow;
    private Consumer<LocalDate> onWeekSelected;

    public CalendarHeatmap(Context context) {
        super(context);
        weekWidth = dp(48);
        int gridHeight = dp(DAYS * 24 + 8);
        TextView legend = label();
        legend.setText(R.string.chart_heatmap_legend);
        addBeforeCaption(legend, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addPlot(25, this::drawLegend);

        scroll = new HorizontalScrollView(context);
        scroll.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        FrameLayout content = new FrameLayout(context);
        scroll.addView(content, new FrameLayout.LayoutParams(WEEKS * weekWidth, gridHeight));
        plot = new Plot(this::drawCalendar, 0);
        content.addView(plot, new FrameLayout.LayoutParams(WEEKS * weekWidth, gridHeight));
        LinearLayout controls = new LinearLayout(context);
        content.addView(controls, new FrameLayout.LayoutParams(WEEKS * weekWidth, gridHeight));
        for (int i = 0; i < weekButtons.length; i++) {
            final int week = i;
            Button button = new Button(context);
            button.setBackground(null);
            button.setOnClickListener(view -> select(week, true));
            controls.addView(button, new LinearLayout.LayoutParams(weekWidth, gridHeight));
            weekButtons[i] = button;
        }
        addBeforeCaption(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        detail = label();
        addBeforeCaption(detail, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        levelLabels = getResources().getStringArray(R.array.chart_heatmap_levels);
        ZoneId zone = ZoneId.systemDefault();
        LocalDate now = LocalDate.now(zone);
        setData(DashboardDateRange.week(now, zone).start().minusWeeks(WEEKS - 1), now, Collections.emptyMap());
    }

    /** Unlisted dates are level zero. The supplied week start must be a Monday. */
    public void setData(LocalDate monday, LocalDate today, Map<LocalDate, Integer> activityLevels) {
        if (monday.getDayOfWeek().getValue() != 1) throw new IllegalArgumentException("Expected a Monday");
        Objects.requireNonNull(today);
        for (int level : activityLevels.values()) {
            if (level < 0 || level >= COLORS.length) throw new IllegalArgumentException("Invalid activity level");
        }
        firstMonday = monday;
        this.today = today;
        int recorded = 0;
        todayWeek = -1;
        for (int week = 0; week < WEEKS; week++) {
            LocalDate start = firstMonday.plusWeeks(week);
            for (int day = 0; day < DAYS; day++) {
                LocalDate date = start.plusDays(day);
                int level = activityLevels.getOrDefault(date, 0);
                levels[week][day] = level;
                if (level > 0) recorded++;
                if (date.equals(today)) {
                    todayWeek = week;
                    todayRow = day;
                }
            }
            weekButtons[week].setContentDescription(weekSummary(week));
        }
        summarize(text(R.string.chart_heatmap_summary, text(R.string.chart_heatmap_label), recorded));
        select(Math.max(0, todayWeek), false);
        scroll.post(() -> scroll.scrollTo(selected * weekWidth, 0));
    }

    public void setOnWeekSelected(Consumer<LocalDate> listener) { onWeekSelected = listener; }

    public LocalDate selectedWeek() { return firstMonday.plusWeeks(selected); }

    private String weekSummary(int week) {
        LocalDate monday = firstMonday.plusWeeks(week);
        int recorded = 0;
        for (int level : levels[week]) if (level > 0) recorded++;
        return text(R.string.chart_heatmap_week, date(monday), date(monday.plusDays(DAYS - 1)), recorded);
    }

    private void select(int week, boolean notify) {
        selected = week;
        for (int i = 0; i < weekButtons.length; i++) weekButtons[i].setSelected(i == week);
        StringBuilder lines = new StringBuilder(weekSummary(week));
        for (int day = 0; day < DAYS; day++) {
            LocalDate date = selectedWeek().plusDays(day);
            String label = date(date);
            if (date.equals(today)) label = text(R.string.chart_heatmap_today, label);
            lines.append('\n').append(text(R.string.chart_heatmap_date_level, label, levelLabels[levels[week][day]]));
        }
        detail.setText(lines);
        plot.invalidate();
        if (notify && onWeekSelected != null) onWeekSelected.accept(selectedWeek());
    }

    private void drawLegend(Canvas canvas, RectF bounds) {
        float share = bounds.width() / COLORS.length;
        for (int level = 0; level < COLORS.length; level++) {
            float left = bounds.left + level * share;
            drawCell(canvas, left + dp(2), bounds.top, left + share - dp(2), bounds.bottom, level);
        }
    }

    private void drawCalendar(Canvas canvas, RectF bounds) {
        float row = (bounds.height() - dp(8)) / DAYS;
        for (int week = 0; week < WEEKS; week++) {
            float x = week * weekWidth;
            for (int day = 0; day < DAYS; day++) {
                float y = dp(4) + day * row;
                drawCell(canvas, x + dp(6), y + dp(2), x + weekWidth - dp(6), y + row - dp(2), levels[week][day]);
                if (week == todayWeek && day == todayRow) {
                    float cx = x + weekWidth / 2f, cy = y + row / 2;
                    fill(R.color.surface);
                    canvas.drawCircle(cx, cy, dp(6), paint);
                    fill(R.color.ink);
                    canvas.drawCircle(cx, cy, dp(3), paint);
                }
            }
        }
        float left = selected * weekWidth;
        stroke(R.color.ink, 2);
        canvas.drawRect(left + dp(2), dp(1), left + weekWidth - dp(2), bounds.bottom - dp(1), paint);
    }

    private void drawCell(Canvas canvas, float left, float top, float right, float bottom, int level) {
        if (right <= left || bottom <= top) return;
        fill(COLORS[level]);
        canvas.drawRect(left, top, right, bottom, paint);
        if (level == 0) {
            stroke(R.color.chart_cell_edge, 2);
            canvas.drawRect(left, top, right, bottom, paint);
        }
    }
}
