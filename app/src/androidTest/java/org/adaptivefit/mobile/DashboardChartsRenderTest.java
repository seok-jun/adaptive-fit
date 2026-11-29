package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Synthetic renderer fixtures. Run once in device light mode and once in device dark mode. */
public final class DashboardChartsRenderTest extends Instrumentation {
    private static final LocalDate MONDAY = LocalDate.of(2026, 6, 1);
    private static final String SCREENSHOT = "dashboard-charts-night.png";
    private static final int[] COLORS = {R.color.chart_body, R.color.chart_lower, R.color.chart_heat_1,
            R.color.chart_evidence, R.color.chart_cardio, R.color.chart_chest};
    private static final String[] SUMMARIES = {"마지막 70 kg", "5 kg 초과", "총 4일 기록",
            "구간 반복 1세트. 강조 1세트", "100% 초과", "가슴 50%"};

    private boolean night;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        night = args != null && "true".equals(args.getString("night"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Bitmap> capture = new AtomicReference<>();
        try {
            Context target = getTargetContext();
            boolean actualNight = (target.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            check(actualNight == night, "set device night mode to " + night + " before running");
            Activity activity = startActivitySync(new Intent(target, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                waitForIdleSync();
                runOnMainSync(() -> {
                    try {
                        ViewGroup host = activity.findViewById(android.R.id.content);
                        Context normal = configuration(target, 1, Configuration.ORIENTATION_PORTRAIT);
                        verifyTokens(normal);
                        verifyCatalog(normal);
                        verifyCharts(host, normal, 360);
                        verifyShareRebind(host, normal);
                        verifyUnderGoalBullet(normal);
                        verifyCharts(host, configuration(target, 2, Configuration.ORIENTATION_PORTRAIT), 320);
                        verifyCharts(host, configuration(target, 2, Configuration.ORIENTATION_LANDSCAPE), 640);
                        if (night) capture.set(gallery(normal));
                    } catch (Throwable error) {
                        failure.set(error);
                    }
                });
            } finally {
                runOnMainSync(activity::finish);
            }
            if (failure.get() != null) throw new AssertionError(failure.get());
            String image = night ? " Screenshot " + save(target, capture.get()).getName()
                    + "; card=" + String.format(Locale.ROOT, "#%06X", target.getColor(R.color.surface) & 0xffffff) : "";
            result.putString("stream", "PASS: six populated/empty charts, accessibility summaries, week selection, "
                    + "attached share label updates, under-goal chest edge token and track contrast, "
                    + "200% font in portrait and landscape." + image + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable error) {
            result.putString("stream", "FAIL\n" + Log.getStackTraceString(error));
        } finally {
            if (capture.get() != null) capture.get().recycle();
        }
        finish(status, result);
    }

    private static void verifyShareRebind(ViewGroup host, Context context) {
        StackedShareBar share = new StackedShareBar(context);
        String title = "부위별 비율";
        String back = context.getString(ExerciseBodyPart.BACK.labelResource);
        String twoPercent = context.getString(R.string.chart_share_label, back, "2%");
        String threePercent = context.getString(R.string.chart_share_label, back, "3%");
        TextView fallback = (TextView) share.getChildAt(1);
        host.addView(share);
        try {
            share.setData(title, List.of(new StackedShareBar.Segment(ExerciseBodyPart.CHEST, 98),
                    new StackedShareBar.Segment(ExerciseBodyPart.BACK, 2)));
            render(share, share.dp(360)).recycle();
            check(fallback.isShown() && TextUtils.equals(twoPercent, fallback.getText()), "initial share label");
            assertAttachedSummary(share, twoPercent);

            share.setData(title, List.of(new StackedShareBar.Segment(ExerciseBodyPart.CHEST, 97),
                    new StackedShareBar.Segment(ExerciseBodyPart.BACK, 3)));
            check(fallback.isShown() && TextUtils.equals(threePercent, fallback.getText()), "updated share label");
            assertAttachedSummary(share, threePercent);

            share.setData(title, Collections.emptyList());
            check(fallback.getVisibility() == View.GONE && fallback.getText().length() == 0, "cleared share label");
            assertAttachedSummary(share, "기록 없음");
        } finally {
            host.removeView(share);
        }
    }

    private static void verifyUnderGoalBullet(Context context) {
        BulletBar bullet = new BulletBar(context);
        bullet.setData("가슴", "kg", 15.0, 30.0, R.color.chart_chest);
        Bitmap image = render(bullet, 2 * bullet.dp(180));
        try {
            View plot = bullet.getChildAt(0);
            int end = plot.getLeft() + plot.getWidth() / 2;
            int y = plot.getTop() + plot.getHeight() / 2;
            check(image.getPixel(end - bullet.dp(4), y) == context.getColor(R.color.chart_chest),
                    "under-goal chest actual");
            int edge = image.getPixel(end - 1, y);
            check(edge == context.getColor(R.color.chart_bullet_actual_edge), "under-goal actual edge token");
            int track = image.getPixel(end + bullet.dp(4), y);
            check(track == context.getColor(R.color.chart_grid), "under-goal track");
            float a = Color.luminance(edge), b = Color.luminance(track);
            float contrast = (Math.max(a, b) + 0.05f) / (Math.min(a, b) + 0.05f);
            check(contrast >= 3, "under-goal chest end against rendered track: " + contrast);
        } finally {
            image.recycle();
        }
    }

    private static Context configuration(Context target, float scale, int orientation) {
        Configuration config = new Configuration(target.getResources().getConfiguration());
        config.setLocale(Locale.KOREA);
        config.fontScale = scale;
        config.orientation = orientation;
        return target.createConfigurationContext(config);
    }

    private void verifyTokens(Context context) {
        check(context.getColor(R.color.chart_bullet_actual_edge) == (night ? 0xffffffff : 0xff000000),
                "under-goal actual edge theme token");
        check(context.getColor(R.color.chart_heat_1) == (night ? 0xff2e8a60 : 0xff529c77), "heat theme token");
        check(context.getColor(R.color.chart_cell_edge) == (night ? 0xff66746d : 0xff8a978f), "cell edge theme token");
        check(context.getColor(R.color.chart_heat_0) == context.getColor(R.color.surface), "empty cell uses surface");
    }

    private static void verifyCatalog(Context context) {
        Map<String, ExerciseBodyPart> actual = ExerciseBodyPart.forCatalog(context.getResources());
        check(actual.equals(Map.of("레그 프레스", ExerciseBodyPart.LOWER, "스쿼트", ExerciseBodyPart.LOWER,
                "벤치 프레스", ExerciseBodyPart.CHEST, "랫 풀다운", ExerciseBodyPart.BACK)), "catalog coverage");
    }

    private static ChartView[] populated(Context context) {
        SparkLine spark = new SparkLine(context);
        spark.setData("체중", "kg", SparkLine.Cadence.DAILY, List.of(new SparkLine.Sample(MONDAY, 72.0),
                new SparkLine.Sample(MONDAY.plusDays(2), 70.0)),
                71.0, R.color.chart_body);
        TargetBarChart target = new TargetBarChart(context);
        target.setData("일별 볼륨", "kg", R.color.chart_lower,
                List.of(new TargetBarChart.Bar("월요일", 35, 30.0), new TargetBarChart.Bar("화요일", 18, 30.0)));
        CalendarHeatmap calendar = new CalendarHeatmap(context);
        calendar.setData(MONDAY, MONDAY.plusDays(2), Map.of(MONDAY, 1, MONDAY.plusDays(1), 2,
                MONDAY.plusDays(2), 3, MONDAY.plusDays(4), 4));
        DotPlot dots = new DotPlot(context);
        dots.setData("스쿼트", R.color.chart_lower, List.of(new DotPlot.Point(41, MONDAY, 60, 8, false),
                new DotPlot.Point(42, MONDAY.plusDays(2), 70, 15, true)), Set.of(42L, 999L));
        BulletBar bullet = new BulletBar(context);
        bullet.setData("유산소", "분", 33.0, 30.0, R.color.chart_cardio);
        StackedShareBar share = new StackedShareBar(context);
        share.setData("부위별 비율", List.of(new StackedShareBar.Segment(ExerciseBodyPart.LOWER, 48),
                new StackedShareBar.Segment(ExerciseBodyPart.CHEST, 50),
                new StackedShareBar.Segment(ExerciseBodyPart.BACK, 2)));
        return new ChartView[]{spark, target, calendar, dots, bullet, share};
    }

    private static void verifyCharts(ViewGroup host, Context context, int widthDp) {
        ChartView[] charts = populated(context);
        for (int i = 0; i < charts.length; i++) {
            ChartView chart = charts[i];
            Bitmap image = render(chart, chart.dp(widthDp));
            try {
                check(hasColor(image, context.getColor(COLORS[i])), "missing plot ink " + chart.getClass());
                assertSummary(host, chart, SUMMARIES[i]);
                checkLabels(chart);
                if (chart instanceof SparkLine) {
                    int middle = image.getWidth() / 2;
                    check(!colorInColumn(image, middle, chart.dp(8), chart.dp(120), context.getColor(R.color.chart_body_soft)),
                            "trend bridged the unmeasured date");
                }
                if (chart instanceof CalendarHeatmap calendar) verifyWeek(calendar);
                if (chart instanceof StackedShareBar) {
                    TextView fallback = (TextView) chart.getChildAt(1);
                    check(fallback.getText().toString().contains("등 2%"), "short segment label remains visible");
                }
            } finally {
                image.recycle();
            }
        }

        SparkLine spark = (SparkLine) charts[0];
        spark.setData("체중", "kg", SparkLine.Cadence.DAILY, Collections.emptyList(), null, R.color.chart_body);
        ((TargetBarChart) charts[1]).setData("볼륨", "kg", R.color.chart_lower, Collections.emptyList());
        ((CalendarHeatmap) charts[2]).setData(MONDAY, MONDAY, Collections.emptyMap());
        ((DotPlot) charts[3]).setData("스쿼트", R.color.chart_lower, Collections.emptyList(), Collections.emptySet());
        ((BulletBar) charts[4]).setData("유산소", "분", null, null, R.color.chart_cardio);
        ((StackedShareBar) charts[5]).setData("부위", Collections.emptyList());

        for (ChartView chart : charts) {
            Bitmap image = render(chart, chart.dp(widthDp));
            try {
                boolean calendar = chart instanceof CalendarHeatmap;
                assertSummary(host, chart, calendar ? "총 0일 기록" : "기록 없음");
                int token = calendar ? R.color.chart_cell_edge : R.color.chart_grid;
                check(hasColor(image, context.getColor(token)), "empty plot outline " + chart.getClass());
                checkLabels(chart);
            } finally {
                image.recycle();
            }
        }
    }

    private static void verifyWeek(CalendarHeatmap calendar) {
        Button first = button(calendar, 0);
        Button second = button(calendar, 1);
        check(first.getWidth() >= calendar.dp(48) && first.getHeight() >= calendar.dp(48), "48dp week target");
        check(first.isSelected() && first.getContentDescription().toString().contains("7일 중 4일 기록"),
                "Monday-first calendar week summary");
        AtomicReference<LocalDate> selected = new AtomicReference<>();
        calendar.setOnWeekSelected(selected::set);
        second.performClick();
        check(second.isSelected() && !first.isSelected(), "week selection state");
        check(MONDAY.plusWeeks(1).equals(selected.get()) && selected.get().equals(calendar.selectedWeek()),
                "week selection callback");
    }

    private static Button button(ViewGroup group, int index) {
        if (group.getChildCount() == CalendarHeatmap.WEEKS && group.getChildAt(index) instanceof Button button) {
            return button;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            if (group.getChildAt(i) instanceof ViewGroup child) {
                Button found = button(child, index);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void assertSummary(ViewGroup host, ChartView chart, String value) {
        // Android populates the node's content description only while the caption is attached.
        host.addView(chart);
        try {
            assertAttachedSummary(chart, value);
        } finally {
            host.removeView(chart);
        }
    }

    private static void assertAttachedSummary(ChartView chart, String value) {
        CharSequence summary = chart.summary();
        check(summary != null && summary.toString().contains(value), "summary expected " + value + " in " + summary);
        View caption = chart.getChildAt(chart.getChildCount() - 1);
        check(caption.isAttachedToWindow(), "caption window attachment " + chart.getClass());
        AccessibilityNodeInfo node = caption.createAccessibilityNodeInfo();
        check(node != null && TextUtils.equals(summary, node.getContentDescription()),
                "accessibility node summary mismatch " + chart.getClass());
    }

    private static void checkLabels(View view) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView text && text.getText().length() > 0) {
            check(text.getFontFeatureSettings().equals("tnum"), "tabular numbers");
            check(text.getLayout() != null
                    && text.getLayout().getHeight() + text.getCompoundPaddingTop() + text.getCompoundPaddingBottom()
                    <= text.getHeight(), "label height");
            for (int i = 0; i < text.getLineCount(); i++) {
                check(text.getLayout().getEllipsisCount(i) == 0, "label ellipsis");
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) checkLabels(group.getChildAt(i));
        }
    }

    private static Bitmap gallery(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        for (ChartView chart : populated(context)) {
            column.addView(chart, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return render(column, Math.round(400 * context.getResources().getDisplayMetrics().density));
    }

    private static Bitmap render(View chart, int width) {
        chart.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        chart.layout(0, 0, width, chart.getMeasuredHeight());
        Bitmap image = Bitmap.createBitmap(width, chart.getHeight(), Bitmap.Config.ARGB_8888);
        chart.draw(new Canvas(image));
        return image;
    }

    private static boolean hasColor(Bitmap bitmap, int color) {
        int[] row = new int[bitmap.getWidth()];
        for (int y = 0; y < bitmap.getHeight(); y++) {
            bitmap.getPixels(row, 0, row.length, 0, y, row.length, 1);
            for (int pixel : row) if (pixel == color) return true;
        }
        return false;
    }

    private static boolean colorInColumn(Bitmap image, int column, int top, int bottom, int color) {
        for (int y = top; y < bottom; y++) if (image.getPixel(column, y) == color) return true;
        return false;
    }

    private static File save(Context context, Bitmap image) throws Exception {
        File output = new File(context.getCacheDir(), SCREENSHOT);
        try (FileOutputStream stream = new FileOutputStream(output)) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, stream), "write dark chart gallery");
        }
        return output;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
