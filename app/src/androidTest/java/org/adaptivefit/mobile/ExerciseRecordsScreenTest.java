package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

public final class ExerciseRecordsScreenTest extends Instrumentation {
    private static final String BENCH = "벤치 프레스";
    private static final String SQUAT = "스쿼트";
    private static final long CITED = 10;
    private boolean night;
    private volatile ExerciseRecordsActivity current;
    private ExerciseRecordsRepository repository;
    private LocalDate today;
    private ZoneId zone;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        night = args != null && "true".equals(args.getString("night"));
        start();
    }

    @Override public Activity newActivity(ClassLoader loader, String name, Intent intent)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        Activity activity = super.newActivity(loader, name, intent);
        if (activity instanceof ExerciseRecordsActivity records) {
            records.useRepository(repository);
            current = records;
        }
        return activity;
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try {
            Context app = getTargetContext();
            boolean actualNight = (app.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            check(actualNight == night, "set device night mode before running");
            today = LocalDate.now();
            zone = ZoneId.systemDefault();
            repository = new ExerciseRecordsRepository(app, (snapshot, date) -> Map.of(BENCH,
                    new ExerciseRecordsData.GoalProgress(new ExerciseRecordsData.WeekGoal(1, 3, 33.3),
                            Map.of(date, new ExerciseRecordsData.GoalDay(
                                    ExerciseRecordsData.Verdict.PARTIAL, Set.of(CITED))))));
            Map<String, String> before = fingerprint(app, false);
            verifyEmpty(app);
            check(before.equals(fingerprint(app, false)), "empty records entry changed the store file tree");
            seed(app);
            Map<String, String> fixture = fingerprint(app, true);
            verifyDashboardEntries(app);
            verifyListAndRestore(app);
            verifyEvidence(app);
            check(fixture.equals(fingerprint(app, true)), "records views changed workout or coaching files");
            verifyDaySummary(app);
            verifyContrast(app);
            result.putString("stream", "PASS dashboard general and body-part entries, chip order, matching DAY summary, "
                    + "empty, recent five, expanded, cardio, report, period, evidence, touch, attached accessibility, "
                    + "recreation, store digests and contrast.\nScreenshot: files/" + screenshotName() + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL\n" + Log.getStackTraceString(failure));
        } finally {
            if (current != null) runOnMainSync(current::finish);
            finish(status, result);
        }
    }

    private void verifyEmpty(Context app) {
        open(ExerciseRecordsActivity.intent(app), "records_empty");
        ui(window -> {
            check(first(window, "records_weight") == null, "empty weight tab");
            check(first(window, "records_cardio") == null, "empty cardio tab");
        });
        close();
    }

    private void verifyDashboardEntries(Context app) {
        DashboardActivity dashboard = (DashboardActivity) startActivitySync(new Intent(app, DashboardActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            View reports = awaitView(dashboard, root -> root.findViewById(R.id.home_exercise_reports_slot),
                    "dashboard records button");
            verifyDashboardAction(reports, app.getString(R.string.records_open));
            tapToOpen(ExerciseRecordsActivity.class, reports);
            await("records_exercise");
            ui(window -> {
                check(first(window, "records_part_all").isSelected(), "dashboard general entry selects all");
                check(tagged(window, "records_exercise").size() == 5, "general entry shows the unfiltered list");
            });
            close();

            String share = NumberFormat.getPercentInstance(app.getResources().getConfiguration().getLocales().get(0))
                    .format(0.25);
            String lowerName = app.getString(R.string.home_share, app.getString(R.string.chart_lower_label), share);
            View lower = awaitView(dashboard, root -> root.findViewById(R.id.home_exercise_reports_slot) == reports
                    ? null : namedAction(root, lowerName), "refreshed current lower-body balance target");
            verifyDashboardAction(lower, lowerName);
            tapToOpen(ExerciseRecordsActivity.class, lower);
            await("records_exercise");
            ui(window -> {
                check(first(window, "records_weight").isSelected(), "balance entry opens weights");
                check(first(window, "records_part_LOWER").isSelected(), "balance entry selects lower body");
                List<View> rows = tagged(window, "records_exercise");
                check(rows.size() == 1 && text(rows.get(0)).startsWith(SQUAT), "balance entry filters to squats");
            });
            close();
        } finally {
            runOnMainSync(dashboard::finish);
        }
    }

    private void verifyDashboardAction(View action, String name) {
        runOnMainSync(() -> {
            AccessibilityNodeInfo node = action.createAccessibilityNodeInfo();
            CharSequence label = node.getContentDescription();
            if (label == null) label = node.getText();
            check(name.contentEquals(label) && node.isClickable(), "named clickable dashboard action " + name);
            int minSize = dp(action.getContext(), 48);
            check(action.getWidth() >= minSize && action.getHeight() >= minSize, "48dp dashboard action " + name);
        });
    }

    private static View namedAction(View view, String name) {
        if (view.isShown() && view.isClickable() && name.equals(view.getContentDescription())) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = namedAction(group.getChildAt(i), name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void verifyListAndRestore(Context app) {
        open(ExerciseRecordsActivity.intent(app), "records_exercise");
        ui(window -> {
            List<View> rows = tagged(window, "records_exercise");
            check(rows.size() == 5, "five recent rows");
            check(text(rows.get(0)).startsWith(BENCH), "newest exercise first");
            check(description(rows.get(0)).contains("60킬로그램 7·8회"), "row spoken summary");
            ViewGroup chips = (ViewGroup) first(window, "records_part_all").getParent();
            List<Object> order = new ArrayList<>();
            for (int i = 0; i < chips.getChildCount(); i++) order.add(chips.getChildAt(i).getTag());
            check(order.equals(List.of("records_part_all", "records_part_CHEST", "records_part_BACK",
                    "records_part_LOWER")), "only recorded body part chips in display order: " + order);
            verifyTouchTargets(window);
            first(window, "records_more").performClick();
        });
        ui(window -> {
            check(tagged(window, "records_exercise").size() == 7, "expanded list contains all seven");
            first(window, "records_part_CHEST").performClick();
        });
        ui(window -> {
            check(tagged(window, "records_exercise").size() == 1, "chest filter");
            check(first(window, "records_part_CHEST").isSelected(), "chest selected");
            first(window, "records_cardio").performClick();
        });
        ui(window -> {
            check(first(window, "records_exercise") == null, "cardio has no exercise list");
            check(text(first(window, "records_cardio_total")).contains("30"), "weekly minutes");
            check(text(first(window, "records_cardio_average")).contains("15"), "session mean");
            check(chartSummary(first(window, "records_cardio_chart")).contains("25"), "daily target");
            check(first(window, "records_cardio").isSelected(), "cardio selected");
        });
        recreate("records_cardio_chart");
        ui(window -> {
            check(first(window, "records_cardio").isSelected(), "cardio restored");
            first(window, "records_weight").performClick();
        });
        ui(window -> {
            check(first(window, "records_part_CHEST").isSelected(), "body part restored");
            first(window, "records_exercise").performClick();
        });
        ui(window -> {
            check(first(window, "records_evidence_banner") == null, "normal entry is unhighlighted");
            check(text(first(window, "records_week_goal")).contains("1/3"), "weekly sets met");
            check(text(first(window, "records_week_volume")).contains("kg×회"), "weekly actual volume above chart");
            check(tagged(window, "records_session").stream().anyMatch(row -> text(row).contains("미수행")),
                    "goal with no completed sets");
            check(chartSummary(first(window, "records_plot")).contains("최고 85 kg, 최근 60 kg"), "plot metrics");
            verifyTouchTargets(window);
            first(window, "records_period_FOUR").performClick();
        });
        recreate("records_period_FOUR");
        ui(window -> {
            check(first(window, "records_period_FOUR").isSelected(), "period restored");
            first(window, "records_back").performClick();
        });
        ui(window -> check(first(window, "records_part_CHEST").isSelected(), "list state after back"));
        close();

        open(ExerciseRecordsActivity.bodyPartIntent(app, ExerciseBodyPart.LOWER), "records_exercise");
        ui(window -> {
            check(first(window, "records_part_LOWER").isSelected(), "direct body part entry");
            check(tagged(window, "records_exercise").size() == 1, "direct body part filter");
        });
        close();
    }

    private void verifyDaySummary(Context app) {
        open(ExerciseRecordsActivity.bodyPartIntent(app, ExerciseBodyPart.CHEST), "records_exercise");
        ui(window -> first(window, "records_exercise").performClick());
        LocalDate sessionDate = today.minusWeeks(3);
        String dateLabel = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(app.getResources().getConfiguration().getLocales().get(0)).format(sessionDate);
        View row = awaitView(current, root -> tagged(root, "records_session").stream()
                .filter(item -> text(item).startsWith(dateLabel + " · ")).findFirst().orElse(null), "past session row");
        FeedbackActivity feedback = tapToOpen(FeedbackActivity.class, row);
        try {
            View displayedDate = awaitView(feedback, root -> first(root, "feedback_date"), "feedback date");
            runOnMainSync(() -> {
                Intent intent = feedback.getIntent();
                check("period".equals(intent.getStringExtra("mode")), "session opens period summary");
                check("DAY".equals(intent.getStringExtra("unit")), "session opens DAY summary");
                check(sessionDate.toString().equals(intent.getStringExtra("day")), "session date in intent");
                check(app.getString(R.string.record_date, sessionDate).equals(text(displayedDate)), "session date shown");
                check(!feedback.findViewById(android.R.id.content).findViewWithTag("feedback_DAY").isEnabled(),
                        "DAY selected in summary");
            });
        } finally {
            runOnMainSync(feedback::finish);
        }
        await("records_report");
        ui(window -> check(BENCH.equals(text(first(window, "records_report"))), "return to same report"));
        close();
    }

    private void verifyEvidence(Context app) throws IOException {
        open(ExerciseRecordsActivity.evidenceIntent(app, BENCH, today, new long[]{CITED, 999_999}),
                "records_evidence_banner");
        ui(window -> {
            View banner = first(window, "records_evidence_banner");
            check(allText(banner).contains("인용 중 목표 충족 1세트"), "known citation uses supplied fulfillment");
            check(tagged(window, "records_evidence_session").size() == 1, "only cited session shows a badge");
            check(first(window, "records_period_EIGHT").isSelected(), "default evidence period");
            check(first(window, "records_clear").getHeight() >= dp(app, 48), "clear touch size");
            first(window, "records_period_ALL").performClick();
        });
        await("records_plot_surface");
        ui(window -> {
            View plot = first(window, "records_plot_surface");
            check(hasEvidencePixel(plot), "cited dot has pink outline");
            float x = plot.getWidth() - dp(app, 24) + dp(app, 5);
            float bottom = plot.getHeight() - dp(app, 24);
            float y = bottom - (bottom - dp(app, 21)) * 60 / 85;
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(now, now + 5, MotionEvent.ACTION_UP, x, y, 0);
            try {
                check(plot.dispatchTouchEvent(down) && plot.dispatchTouchEvent(up), "dot responds to tap");
            } finally {
                down.recycle();
                up.recycle();
            }
        });
        waitForIdleSync();
        ui(window -> {
            View details = first(window, "records_point_details");
            check(details.isShown() && text(details).contains("구간 반복 2회"), "dot detail includes partial reps");
            View plot = first(window, "records_plot_surface");
            plot.requestRectangleOnScreen(new Rect(0, 0, plot.getWidth(), plot.getHeight()), true);
        });
        waitForIdleSync();
        capture(app);
        ui(window -> first(window, "records_clear").performClick());
        await("records_plot_surface");
        ui(window -> {
            check(first(window, "records_evidence_banner") == null, "clear removes banner");
            check(first(window, "records_evidence_session") == null, "clear removes session badge");
            check(first(window, "records_period_ALL").isSelected(), "clear preserves period");
            check(!hasEvidencePixel(first(window, "records_plot_surface")), "clear removes pink outline");
            check(BENCH.contentEquals(text(first(window, "records_report"))), "clear preserves exercise");
        });
        close();

        open(ExerciseRecordsActivity.evidenceIntent(app, BENCH, today, new long[]{999_999}), "records_report");
        ui(window -> check(first(window, "records_evidence_banner") == null, "unknown citations ignored"));
        close();
    }

    private void seed(Context app) {
        try (WorkoutStore store = new WorkoutStore(app)) {
            SQLiteDatabase db = store.getWritableDatabase();
            db.beginTransaction();
            try {
                String[] exercises = {SQUAT, "랫 풀다운", "합성 B", "합성 C", "합성 D", "합성 E", BENCH};
                for (String name : exercises) {
                    db.execSQL("INSERT INTO exercise(name,weight,goal) VALUES(?, '60', 8)", new Object[]{name});
                }
                long day = millis(today);
                db.execSQL("INSERT INTO workout_session(id,kind,request_key,ended_at) VALUES(1,'weight','w',?)",
                        new Object[]{day + 20});
                for (int i = 0; i < exercises.length - 1; i++) {
                    set(db, i + 1, exercises[i], 55, 6, 0, day + i, 1L);
                }
                set(db, 8, BENCH, 85, 5, 0, millis(today.minusWeeks(3)), null);
                set(db, 9, BENCH, 60, 7, 0, day + 8, 1L);
                set(db, CITED, BENCH, 60, 8, 2, day + 9, 1L);
                for (int i = 0; i < 2; i++) {
                    db.execSQL("INSERT INTO workout_session(kind,request_key,ended_at,cardio_minutes) "
                                    + "VALUES('cardio',?,?,?)", new Object[]{"c" + i, day + 30 + i, 10 + 10 * i});
                }
                for (LocalDate date : Arrays.asList(today.minusDays(1), today)) {
                    db.execSQL("INSERT INTO daily_goal(day,kind,exercise,weight,reps,sets,minutes) "
                                    + "VALUES(?,'weight',?,'60',8,3,0)", new Object[]{date.toString(), BENCH});
                }
                db.execSQL("INSERT INTO daily_goal(day,kind,exercise,reps,sets,minutes) VALUES(?,'cardio','',0,0,25)",
                        new Object[]{today.toString()});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    private static void set(SQLiteDatabase db, long id, String exercise, int kg, int reps, int partial,
                            long time, Long session) {
        db.execSQL("INSERT INTO actual(id,exercise,weight,reps,partial,recorded_at,session_id) VALUES(?,?,?,?,?,?,?)",
                new Object[]{id, exercise, Integer.toString(kg), reps, partial, time, session});
    }

    private long millis(LocalDate value) { return value.atStartOfDay(zone).toInstant().toEpochMilli(); }

    private void open(Intent intent, String tag) {
        startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(tag);
    }

    private void recreate(String tag) {
        ExerciseRecordsActivity old = current;
        runOnMainSync(old::recreate);
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (old == current && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(30);
        check(old != current, "activity actually recreated");
        await(tag);
    }

    private void await(String tag) {
        awaitView(current, root -> first(root, tag), tag);
    }

    private View awaitView(Activity activity, Function<View, View> lookup, String label) {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<View> found = new AtomicReference<>();
            runOnMainSync(() -> {
                if (!activity.hasWindowFocus()) return;
                View view = lookup.apply(activity.findViewById(android.R.id.content));
                if (view != null && view.isLaidOut() && view.isShown()) found.set(view);
            });
            if (found.get() != null) {
                waitForIdleSync();
                return found.get();
            }
            SystemClock.sleep(30);
        }
        throw new AssertionError("timed out waiting for " + label);
    }

    private <T extends Activity> T tapToOpen(Class<T> type, View target) {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            runOnMainSync(() -> target.requestRectangleOnScreen(
                    new Rect(0, 0, target.getWidth(), target.getHeight()), true));
            waitForIdleSync();
            int[] screen = new int[2];
            Rect visible = new Rect();
            runOnMainSync(() -> {
                target.getLocalVisibleRect(visible);
                target.getLocationOnScreen(screen);
            });
            check(!visible.isEmpty(), "visible tap target for " + type.getSimpleName());
            long time = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                        screen[0] + visible.exactCenterX(), screen[1] + visible.exactCenterY(), 0);
                try {
                    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    sendPointerSync(event);
                } finally {
                    event.recycle();
                }
            }
            T opened = type.cast(waitForMonitorWithTimeout(monitor, 5000));
            check(opened != null, "tap opens " + type.getSimpleName());
            return opened;
        } finally {
            removeMonitor(monitor);
        }
    }

    private void close() {
        runOnMainSync(current::finish);
        waitForIdleSync();
    }

    private void ui(Consumer<View> action) {
        waitForIdleSync();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runOnMainSync(() -> {
            try {
                action.accept(current.findViewById(android.R.id.content));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    private void capture(Context context) throws IOException {
        Bitmap image = getUiAutomation().takeScreenshot();
        check(image != null, "screenshot");
        File file = new File(context.getFilesDir(), screenshotName());
        try (FileOutputStream output = new FileOutputStream(file)) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "PNG encoding");
        } finally {
            image.recycle();
        }
    }

    private String screenshotName() { return night ? "exercise-records-dark.png" : "exercise-records-light.png"; }

    private static boolean hasEvidencePixel(View plot) {
        int width = plot.getWidth();
        int height = plot.getHeight();
        Bitmap rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            plot.draw(new Canvas(rendered));
            int[] pixels = new int[width * height];
            rendered.getPixels(pixels, 0, width, 0, 0, width, height);
            int expected = plot.getContext().getColor(R.color.chart_evidence);
            for (int pixel : pixels) if (pixel == expected) return true;
            return false;
        } finally {
            rendered.recycle();
        }
    }

    private static void verifyTouchTargets(View root) {
        for (String tag : List.of("records_weight", "records_cardio", "records_part_all", "records_part_CHEST",
                "records_part_LOWER", "records_exercise", "records_more", "records_period_FOUR", "records_period_EIGHT",
                "records_period_TWELVE", "records_period_ALL")) {
            for (View item : tagged(root, tag)) {
                int target = dp(item.getContext(), 48);
                check(item.getWidth() >= target && item.getHeight() >= target, "touch target " + tag);
            }
        }
    }

    private static void verifyContrast(Context context) {
        int surface = context.getColor(R.color.surface);
        for (int token : new int[]{R.color.chart_lower, R.color.chart_lower_soft, R.color.chart_cardio,
                R.color.chart_evidence}) {
            check(contrast(surface, context.getColor(token)) >= 3, "graphic contrast " + token);
        }
        for (int token : new int[]{R.color.ink, R.color.chart_evidence_text}) {
            check(contrast(surface, context.getColor(token)) >= 4.5, "text contrast " + token);
        }
        for (ExerciseBodyPart part : ExerciseBodyPart.values()) {
            check(contrast(context.getColor(part.colorResource), context.getColor(part.textColorResource)) >= 4.5,
                    "body part chip text contrast " + part);
        }
    }

    private static double contrast(int first, int second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * channel(color >> 16) + 0.7152 * channel(color >> 8) + 0.0722 * channel(color);
    }

    private static double channel(int value) {
        double normalized = (value & 255) / 255.0;
        return normalized <= 0.04045 ? normalized / 12.92 : Math.pow((normalized + 0.055) / 1.055, 2.4);
    }

    private static Map<String, String> fingerprint(Context context, boolean syntheticFixture) throws Exception {
        Map<String, String> result = new TreeMap<>();
        for (String name : List.of("databases", "shared_prefs")) {
            File directory = new File(context.getDataDir(), name);
            if (!directory.exists()) continue;
            result.put(name, "directory");
            File[] files = directory.listFiles();
            check(files != null, "read store tree");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (File file : files) {
                String filename = file.getName();
                boolean workout = filename.startsWith("workouts.db");
                boolean coaching = filename.startsWith("coaching") || filename.startsWith("coach_");
                check(!coaching && (syntheticFixture || !workout), "the target must be a disposable fresh install");
                String state = workout ? Arrays.toString(digest.digest(Files.readAllBytes(file.toPath()))) : "present";
                result.put(name + "/" + filename, state);
            }
        }
        return result;
    }

    private static String chartSummary(View chart) {
        check(chart.isAttachedToWindow(), "attached chart");
        String summary = ((ChartView) chart).summary().toString();
        if (chart instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                if (summary.equals(description(group.getChildAt(index)))) return summary;
            }
        }
        throw new AssertionError("chart accessibility summary missing");
    }

    private static String description(View view) {
        check(view.isAttachedToWindow(), "attached view");
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        CharSequence content = node.getContentDescription();
        return content == null ? "" : content.toString();
    }

    private static View first(View root, String tag) { return root.findViewWithTag(tag); }

    private static List<View> tagged(View root, String tag) {
        List<View> found = new ArrayList<>();
        collect(root, tag, found);
        return found;
    }

    private static void collect(View view, String tag, List<View> found) {
        if (tag.equals(view.getTag())) found.add(view);
        if (view instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) collect(group.getChildAt(index), tag, found);
        }
    }

    private static String allText(View view) {
        if (view instanceof TextView text) return text.getText().toString();
        StringBuilder result = new StringBuilder();
        if (view instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) result.append(allText(group.getChildAt(index)));
        }
        return result.toString();
    }

    private static String text(View view) { return ((TextView) view).getText().toString(); }
    private static int dp(Context context, int value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }
    private static void check(boolean condition, String label) { if (!condition) throw new AssertionError(label); }
}
