package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.text.NumberFormat;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

public final class ExerciseRecordsScreenTest extends Instrumentation {
    private static final String BENCH = "벤치 프레스";
    private static final String SQUAT = "스쿼트";
    private static final String OVERLAP = "합성 B";
    private static final String ADJACENT = "인접 날짜";
    private static final String CROWDED = "밀집 세트";
    private static final long CITED = 10;
    private static final long OVERLAP_CITED = 11;
    private static final long EARLIER_CITED = 20;
    private static final long LATER_CITED = 22;
    private static final int CROWDED_COUNT = 32;
    private static final List<String> PERIODS = List.of("records_period_FOUR", "records_period_EIGHT",
            "records_period_TWELVE", "records_period_ALL");
    private boolean night;
    private String fontScale;
    private volatile ExerciseRecordsActivity current;
    private ExerciseRecordsRepository repository;
    private LocalDate today;
    private ZoneId zone;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        night = args != null && "true".equals(args.getString("night"));
        fontScale = args == null ? "1.0" : args.getString("fontScale", "1.0");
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
            Configuration config = app.getResources().getConfiguration();
            check("en".equals(config.getLocales().get(0).getLanguage()), "set device locale to English");
            boolean largeText = "2.0".equals(fontScale);
            check(largeText || "1.0".equals(fontScale), "fontScale must be 1.0 or 2.0");
            check(config.fontScale == (largeText ? 2f : 1f), "set device font scale to " + fontScale);
            today = LocalDate.now();
            zone = ZoneId.systemDefault();
            repository = new ExerciseRecordsRepository(app);
            Map<String, String> before = fingerprint(app, false);
            String selectionScreenshots = "files/" + screenshotName("adjacent-selection")
                    + ", files/" + screenshotName("crowded-selection") + "\n";
            if (largeText) {
                verifyPointSelection(app);
                result.putString("stream", "PASS 200% font: adjacent and crowded point selection, "
                        + "full crowded guide and selection details, unchanged stores.\nScreenshots: "
                        + selectionScreenshots);
                status = Activity.RESULT_OK;
                return;
            }
            verifyEmpty(app);
            check(before.equals(fingerprint(app, false)), "empty records entry changed the store file tree");
            verifyLegacySchemas(app);
            verifyConcurrentSession(app);
            repository = new ExerciseRecordsRepository(app, (snapshot, date) -> Map.of(BENCH,
                    new ExerciseRecordsData.GoalProgress(new ExerciseRecordsData.WeekGoal(1, 3, 33.3),
                            Map.of(date, new ExerciseRecordsData.GoalDay(
                                    ExerciseRecordsData.Verdict.PARTIAL, Set.of(CITED))))));
            seed(app);
            Map<String, String> fixture = fingerprint(app, true);
            verifyDashboardEntries(app);
            verifyListAndRestore(app);
            verifyEvidence(app);
            verifyOverlappingPoints(app);
            verifyGoalAvailability(app);
            check(fixture.equals(fingerprint(app, true)), "records views changed workout or coaching files");
            verifyContrast(app);
            verifyPointSelection(app);
            // Opening the DAY summary can initialize coaching.db on a fresh install.
            verifyDaySummary(app);
            result.putString("stream", "PASS schemas 1–5 and v4 dashboard to detail with unchanged stores; "
                    + "concurrent WAL insert and consistent list/session rows; overlapping point taps and accessibility; "
                    + "four distinct adjacent-date point taps and repeated crowded taps through wraparound; "
                    + "full crowded guide and selection details; "
                    + "unavailable, zero and positive goal counts; full Korean date summaries in English locale; "
                    + "all four period buttons visible; dashboard entries, DAY summary, empty, recent five, expansion, "
                    + "cardio, evidence, restoration, store digests and contrast.\nScreenshots: files/"
                    + screenshotName("top") + ", files/" + screenshotName("body")
                    + ", files/" + screenshotName("plot") + ", " + selectionScreenshots);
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

    private void verifyLegacySchemas(Context app) throws Exception {
        File path = app.getDatabasePath("workouts.db");
        for (int version = 1; version <= 4; version++) {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(path, null)) {
                seedLegacy(db, version);
            }
            Map<String, String> before = fingerprint(app, true);
            ExerciseRecordsData data = repository.read(today, zone);
            ExerciseRecordsData.Exercise bench = data.exercise(BENCH);
            check(bench.latestSession.size() == 3, "schema " + version + " groups legacy sets by date");
            check(bench.report(ExerciseRecordsData.Period.ALL, Set.of()).sessions().size() == 1,
                    "schema " + version + " uses a single date row");
            check(data.dailyPlansAvailable == (version >= 3), "schema " + version + " daily plan table availability");
            check(bench.hasPlan(today) == (version >= 3), "schema " + version + " plan availability");
            ExerciseRecordsData.Cardio cardio = data.cardio(ExerciseRecordsData.Category.cardio(null));
            if (version == 1) {
                check(cardio == null, "schema 1 has no cardio table");
            } else {
                check(cardio != null && cardio.total() == 12 && Double.valueOf(12).equals(cardio.average()),
                        "schema " + version + " cardio totals and session mean");
                Integer target = cardio.days().stream().filter(day -> day.date().equals(today))
                        .findFirst().orElseThrow().target();
                check(Objects.equals(target, version >= 3 ? 20 : null),
                        "schema " + version + " cardio goal availability");
            }
            if (version == 1) {
                open(ExerciseRecordsActivity.intent(app), "records_exercise");
                ui(window -> first(window, "records_exercise").performClick());
                await("records_report");
                ui(window -> check(text(first(window, "records_session")).contains("목표 달성 여부를 확인할 수 없어요."),
                        "missing daily plan table is unavailable in the session row"));
                close();
            }
            if (version == 4) verifyLegacyDashboardEntry(app);
            check(before.equals(fingerprint(app, true)), "schema " + version + " DB tree or contents changed");
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                check(db.getVersion() == version, "schema " + version + " was migrated");
            }
            check(app.deleteDatabase("workouts.db"), "remove disposable schema " + version);
        }
    }

    private void seedLegacy(SQLiteDatabase db, int version) {
        db.execSQL("CREATE TABLE actual (id INTEGER PRIMARY KEY, exercise TEXT NOT NULL, weight TEXT NOT NULL,"
                + " reps INTEGER NOT NULL, partial INTEGER NOT NULL, recorded_at INTEGER NOT NULL)");
        long day = millis(today);
        for (int i = 0; i < 3; i++) {
            db.execSQL("INSERT INTO actual VALUES(?,?,'60',?,0,?)",
                    new Object[]{i + 1, BENCH, i == 2 ? 7 : 8, day + i});
        }
        if (version >= 2) {
            db.execSQL("CREATE TABLE workout_session (id INTEGER PRIMARY KEY, kind TEXT NOT NULL,"
                    + " request_key TEXT NOT NULL UNIQUE, ended_at INTEGER, cardio_minutes INTEGER)");
            db.execSQL("ALTER TABLE actual ADD COLUMN session_id INTEGER REFERENCES workout_session(id)");
            db.execSQL("INSERT INTO workout_session VALUES(1,'cardio','c',?,12)", new Object[]{day + 4});
        }
        if (version >= 3) {
            db.execSQL("CREATE TABLE daily_goal (day TEXT NOT NULL, kind TEXT NOT NULL, exercise TEXT NOT NULL,"
                    + " weight TEXT, reps INTEGER NOT NULL, sets INTEGER NOT NULL, minutes INTEGER NOT NULL,"
                    + " PRIMARY KEY(day,kind,exercise))");
            db.execSQL("INSERT INTO daily_goal VALUES(?,'weight',?,'60',8,3,0)", new Object[]{today.toString(), BENCH});
            db.execSQL("INSERT INTO daily_goal VALUES(?,'cardio','',NULL,0,0,20)", new Object[]{today.toString()});
        }
        if (version >= 4) {
            db.execSQL("ALTER TABLE daily_goal ADD COLUMN feedback TEXT");
            db.execSQL("ALTER TABLE daily_goal ADD COLUMN citations TEXT");
        }
        db.setVersion(version);
    }

    private void verifyLegacyDashboardEntry(Context app) {
        DashboardActivity dashboard = (DashboardActivity) startActivitySync(new Intent(app, DashboardActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            View reports = awaitView(dashboard, root -> root.findViewById(R.id.home_exercise_reports_slot),
                    "v4 dashboard records button");
            tapToOpen(ExerciseRecordsActivity.class, reports);
            await("records_exercise");
            ui(window -> {
                View row = first(window, "records_exercise");
                check(description(row).equals(BENCH + ", 마지막 " + expectedDate(today) + ", 60킬로그램 8·8·7회"),
                        "full v4 list announcement in English locale: " + description(row));
                row.performClick();
            });
            await("records_report");
            ui(window -> {
                check(text(first(window, "records_best")).equals("최고 무게 60 kg"), "v4 detail best");
                verifySessionRow(window, "60 kg × 8·8·7회");
                check(text(first(window, "records_week_volume")).contains("계획 1,440"), "v4 planned volume");
            });
            close();
        } finally {
            runOnMainSync(dashboard::finish);
            waitForIdleSync();
        }
    }

    private void verifyConcurrentSession(Context app) {
        try (WorkoutStore store = new WorkoutStore(app)) {
            store.setWriteAheadLoggingEnabled(true);
            SQLiteDatabase writer = store.getWritableDatabase();
            writer.execSQL("INSERT INTO exercise(name,weight,goal) VALUES(?,'60',8)", new Object[]{BENCH});
            writer.execSQL("INSERT INTO workout_session(id,kind,request_key) VALUES(1,'weight','race')");
            long time = millis(today);
            set(writer, 1, BENCH, 60, 8, 0, time, 1L);
            AtomicBoolean inserted = new AtomicBoolean();
            repository = new ExerciseRecordsRepository(app, (snapshot, date) -> Map.of(), () -> {
                if (inserted.compareAndSet(false, true)) set(writer, 2, BENCH, 60, 7, 0, time + 1, 1L);
            });
            verifySnapshotScreen(app, "8");
            check(inserted.get(), "committed second set between range and workout row reads");
            repository = new ExerciseRecordsRepository(app);
            verifySnapshotScreen(app, "8·7");
        }
        check(app.deleteDatabase("workouts.db"), "remove disposable WAL fixture");
    }

    private void verifySnapshotScreen(Context app, String repetitions) {
        open(ExerciseRecordsActivity.intent(app), "records_exercise");
        ui(window -> {
            View row = first(window, "records_exercise");
            check(description(row).equals(BENCH + ", 마지막 " + expectedDate(today)
                    + ", 60킬로그램 " + repetitions + "회"), "atomic list summary: " + description(row));
            row.performClick();
        });
        await("records_report");
        ui(window -> verifySessionRow(window, "60 kg × " + repetitions + "회"));
        close();
    }

    private void verifySessionRow(View window, String sets) {
        List<View> rows = tagged(window, "records_session");
        check(rows.size() == 1 && text(rows.get(0)).startsWith(expectedDate(today) + " · ")
                && text(rows.get(0)).endsWith("\n" + sets), "one session row with " + sets);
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
            runOnMainSync(() -> HomeFolds.open(dashboard));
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

    private void verifyListAndRestore(Context app) throws Exception {
        open(ExerciseRecordsActivity.intent(app), "records_exercise");
        ui(window -> {
            List<View> rows = tagged(window, "records_exercise");
            check(rows.size() == 5, "five recent rows");
            check(text(rows.get(0)).startsWith(BENCH), "newest exercise first");
            check(description(rows.get(0)).equals(BENCH + ", 마지막 " + expectedDate(today) + ", 60킬로그램 7·8회"),
                    "full list announcement in English locale: " + description(rows.get(0)));
            fullyVisible(first(window, "records_weight"));
            fullyVisible(first(window, "records_cardio"));
            fullyVisible(rows.get(0));
            ViewGroup chips = (ViewGroup) first(window, "records_part_all").getParent();
            List<Object> order = new ArrayList<>();
            for (int i = 0; i < chips.getChildCount(); i++) order.add(chips.getChildAt(i).getTag());
            check(order.equals(List.of("records_part_all", "records_part_CHEST", "records_part_BACK",
                    "records_part_LOWER")), "only recorded body part chips in display order: " + order);
            verifyTouchTargets(window);
        });
        capture(app, "top");
        ui(window -> first(window, "records_more").performClick());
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
            check(chartSummary(first(window, "records_cardio_chart")).contains(expectedDate(today)), "cardio chart date");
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
            verifyBenchChart(window, 8);
            check(text(first(window, "records_first_best")).equals("처음 달성 " + expectedDate(today.minusWeeks(3))),
                    "first personal best date");
            verifyTouchTargets(window);
            first(window, "records_period_FOUR").performClick();
        });
        recreate("records_period_FOUR");
        ui(window -> {
            check(first(window, "records_period_FOUR").isSelected(), "period restored");
            verifyBenchChart(window, 4);
            first(window, "records_period_TWELVE").performClick();
        });
        ui(window -> {
            check(first(window, "records_period_TWELVE").isSelected(), "12-week period selected");
            verifyBenchChart(window, 12);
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

    private void verifyBenchChart(View window, int weeks) {
        LocalDate start = today.minusDays(today.getDayOfWeek().getValue() - 1L).minusWeeks(weeks - 1L);
        String expected = expectedDate(start) + " – " + expectedDate(today)
                + ". 세트 3개. 최고 85 kg, 최근 60 kg. 구간 반복 세트 1개.";
        String summary = chartSummary(first(window, "records_plot"));
        check(summary.equals(expected), "full chart announcement in English locale: " + summary);
        check(chartSummary(first(window, "records_volume_chart")).contains(expectedDate(start)), "weekly chart date");
    }

    private void verifyDaySummary(Context app) {
        open(ExerciseRecordsActivity.bodyPartIntent(app, ExerciseBodyPart.CHEST), "records_exercise");
        ui(window -> first(window, "records_exercise").performClick());
        LocalDate sessionDate = today.minusWeeks(3);
        String dateLabel = expectedDate(sessionDate);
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
                check(app.getString(R.string.record_date, FeedbackText.date(sessionDate)).equals(text(displayedDate)), "session date shown");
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

    private void verifyEvidence(Context app) throws Exception {
        open(ExerciseRecordsActivity.evidenceIntent(app, BENCH, today, new long[]{CITED, 999_999}),
                "records_evidence_banner");
        ui(window -> {
            View banner = first(window, "records_evidence_banner");
            check(allText(banner).contains("코칭에 참고한 세트 중 1세트 목표 달성"), "known citation uses supplied fulfillment");
            check(allText(banner).contains("코칭 날짜 " + expectedDate(today)), "coaching date in Korean");
            check(tagged(window, "records_evidence_session").size() == 1, "only cited session shows a badge");
            check(first(window, "records_period_EIGHT").isSelected(), "default evidence period");
            check(first(window, "records_clear").getHeight() >= dp(app, 48), "clear touch size");
            first(window, "records_period_ALL").performClick();
        });
        View plot = awaitView(current, root -> first(root, "records_plot_surface"), "evidence plot");
        captureReportCards(app);
        AtomicReference<Rect> outline = new AtomicReference<>();
        ui(window -> outline.set(citationRow(plot)));
        Rect ring = outline.get();
        tapPlot(plot, new Point(ring.right - 1, ring.centerY()));
        ui(window -> {
            View details = first(window, "records_point_details");
            check(details.isShown() && text(details).equals(expectedDate(today) + " · 60 kg × 8회 · 구간 반복 2회"),
                    "dot detail includes date and partial reps");
        });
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

    private void verifyOverlappingPoints(Context app) {
        LocalDate date = today.minusWeeks(2);
        open(ExerciseRecordsActivity.evidenceIntent(app, OVERLAP, today, new long[]{OVERLAP_CITED}),
                "records_evidence_banner");
        View plot = awaitView(current, root -> first(root, "records_plot_surface"), "overlap plot");
        AtomicReference<Rect> outline = new AtomicReference<>();
        AtomicReference<Rect> lastDot = new AtomicReference<>();
        ui(window -> {
            Rect ring = citationRow(plot);
            outline.set(ring);
            Rect dot = plotPixels(plot, R.color.chart_lower_soft, ring.centerY(), ring.right);
            check(!dot.isEmpty(), "last 60 kg dot is rendered to the right of the citation");
            check(dot.centerX() - ring.centerX() >= dp(app, 48) - 1, "60 kg dot centers are at least 48 dp apart");
            lastDot.set(dot);
        });
        Rect ring = outline.get();
        Rect dot = lastDot.get();
        String cited = expectedDate(date) + " · 60 kg × 8회 · 구간 반복 2회";
        String last = expectedDate(date) + " · 60 kg × 5회 · 구간 반복 0회";
        tapPlot(plot, new Point(ring.left, ring.centerY()));
        ui(window -> verifyPoint(window, cited));
        tapPlot(plot, new Point(dot.centerX(), dot.centerY()));
        ui(window -> verifyPoint(window, last));
        tapPlot(plot, new Point(ring.left, ring.centerY()));
        ui(window -> verifyPoint(window, cited));
        tapPlot(plot, new Point(dot.centerX(), dot.centerY() + dp(app, 23)));
        ui(window -> {
            verifyPoint(window, last);
            check(plot.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null),
                    "accessibility selects preceding point");
            verifyPoint(window, expectedDate(date) + " · 65 kg × 6회 · 구간 반복 0회");
            check(plot.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null),
                    "accessibility selects cited point");
            verifyPoint(window, cited);
        });
        close();
    }

    private void verifyPointSelection(Context app) throws Exception {
        seedPointSelection(app);
        Map<String, String> pointFixture = fingerprint(app, true);
        verifyAdjacentDates(app);
        verifyCrowdedPoints(app);
        check(pointFixture.equals(fingerprint(app, true)), "point selection changed workout or coaching files");
    }

    private void verifyAdjacentDates(Context app) throws Exception {
        LocalDate earlier = today.minusDays(1);
        open(ExerciseRecordsActivity.evidenceIntent(app, ADJACENT, today, new long[]{EARLIER_CITED, LATER_CITED}),
                "records_evidence_banner");
        ui(window -> first(window, "records_period_FOUR").performClick());
        View plot = awaitView(current, root -> first(root, "records_plot_surface"), "adjacent dates plot");
        List<Rect> targets = new ArrayList<>();
        ui(window -> {
            check(first(window, "records_period_FOUR").isSelected(), "adjacent dates use the review's four-week period");
            check(text(first(window, "records_plot_guide")).equals("기록한 순서대로 보여요. 점을 누르면 날짜를 볼 수 있어요."),
                    "date guide explains displaced centers");
            Rect row = citationRow(plot);
            int y = row.centerY();
            Rect earlierRing = plotPixels(plot, R.color.chart_evidence, y, 0, row.centerX());
            Rect laterRing = plotPixels(plot, R.color.chart_evidence, y, row.centerX());
            int earlierColor = today.getDayOfWeek() == DayOfWeek.MONDAY
                    ? R.color.chart_lower_soft : R.color.chart_lower;
            Rect earlierDot = plotPixels(plot, earlierColor, y, earlierRing.right, laterRing.left);
            Rect laterDot = plotPixels(plot, R.color.chart_lower, y, laterRing.right);
            targets.addAll(List.of(earlierRing, earlierDot, laterRing, laterDot));
            for (int i = 0; i < targets.size(); i++) {
                check(!targets.get(i).isEmpty(), "rendered adjacent-date target " + i);
                if (i > 0) {
                    check(targets.get(i).centerX() - targets.get(i - 1).centerX() >= dp(app, 48) - 1,
                            "adjacent-date centers must be at least 48 dp apart");
                }
            }
        });
        List<String> expected = List.of(
                expectedDate(earlier) + " · 60 kg × 8회 · 구간 반복 2회",
                expectedDate(earlier) + " · 60 kg × 7회 · 구간 반복 0회",
                expectedDate(today) + " · 60 kg × 9회 · 구간 반복 3회",
                expectedDate(today) + " · 60 kg × 6회 · 구간 반복 1회");
        for (int i = 0; i < targets.size(); i++) {
            Rect target = targets.get(i);
            tapPlot(plot, new Point(i % 2 == 0 ? target.left : target.centerX(), target.centerY()));
            String label = expected.get(i);
            ui(window -> verifyPoint(window, label));
        }
        Rect earlierRing = targets.get(0);
        tapPlot(plot, new Point(earlierRing.left, earlierRing.centerY()));
        ui(window -> verifyPoint(window, expected.get(0)));
        captureSelection(app, "adjacent-selection", 1);
        close();
    }

    private void verifyCrowdedPoints(Context app) throws Exception {
        open(ExerciseRecordsActivity.evidenceIntent(app, CROWDED, today, new long[0]), "records_plot");
        View plot = awaitView(current, root -> first(root, "records_plot_surface"), "crowded plot");
        Point target = new Point(dp(app, 43), dp(app, 21));
        ui(window -> {
            check(text(first(window, "records_plot_guide")).contains("같은 곳을 다시 누르면 다음 세트가 보여요."),
                    "crowded plot explains repeated taps");
            check(plotPixels(plot, R.color.chart_lower, target.y, 0).contains(target.x, target.y),
                    "leftmost crowded dot is rendered at the tap location");
        });
        float radius = 24 * app.getResources().getDisplayMetrics().density;
        int span = plot.getWidth() - dp(app, 24) - target.x;
        int candidates = 1 + (int) Math.floor(radius * (CROWDED_COUNT - 1) / span);
        check(candidates > 1 && candidates < CROWDED_COUNT, "taps cover a subset of the crowded points");
        for (int i = 0; i <= candidates; i++) {
            tapPlot(plot, target);
            int reps = 1 + i % candidates;
            String label = expectedDate(today) + " · 60 kg × " + reps + "회 · 구간 반복 0회";
            ui(window -> verifyPoint(window, label));
            if (i == 1) captureSelection(app, "crowded-selection", 2);
        }
        close();
    }

    private void tapPlot(View plot, Point point) {
        int[] screen = new int[2];
        runOnMainSync(() -> plot.requestRectangleOnScreen(new Rect(0, 0, plot.getWidth(), plot.getHeight()), true));
        waitForIdleSync();
        runOnMainSync(() -> {
            Rect visible = new Rect();
            check(plot.getLocalVisibleRect(visible) && visible.contains(point.x, point.y), "plot point visible");
            plot.getLocationOnScreen(screen);
        });
        tapScreen(screen[0] + point.x, screen[1] + point.y);
    }

    private static void verifyPoint(View window, String expected) {
        View details = first(window, "records_point_details");
        check(details.isShown() && text(details).equals(expected), "selected point detail: " + text(details));
        check(description(first(window, "records_plot_surface")).equals(expected), "same point in accessibility node");
    }

    private void verifyGoalAvailability(Context app) {
        LocalDate noPlan = today.minusWeeks(3);
        Intent citation = ExerciseRecordsActivity.evidenceIntent(app, BENCH, today, new long[]{8});
        repository = new ExerciseRecordsRepository(app);
        open(citation, "records_evidence_banner");
        ui(window -> {
            check(allText(first(window, "records_evidence_banner")).contains("코칭에 참고한 세트의 목표 달성 여부를 확인할 수 없어요."),
                    "default repository leaves cited-day fulfillment unavailable");
            check(text(first(window, "records_week_goal")).equals("목표를 채운 세트 수와 비율을 확인할 수 없어요."),
                    "default repository leaves weekly fulfillment unavailable");
        });
        close();
        repository = new ExerciseRecordsRepository(app, (snapshot, date) -> Map.of(BENCH,
                new ExerciseRecordsData.GoalProgress(new ExerciseRecordsData.WeekGoal(0, 3, 0),
                        Map.of(noPlan, new ExerciseRecordsData.GoalDay(ExerciseRecordsData.Verdict.BELOW, Set.of())))));
        open(citation, "records_evidence_banner");
        ui(window -> {
            check(allText(first(window, "records_evidence_banner")).contains("코칭에 참고한 세트 중 0세트 목표 달성"),
                    "supplied citation result shows zero");
            check(text(first(window, "records_week_goal")).equals("목표 충족 0/3세트 · 0%"),
                    "supplied weekly result shows zero");
        });
        close();
    }

    private void seed(Context app) {
        try (WorkoutStore store = new WorkoutStore(app)) {
            SQLiteDatabase db = store.getWritableDatabase();
            db.beginTransaction();
            try {
                String[] exercises = {SQUAT, "랫 풀다운", OVERLAP, "합성 C", "합성 D", "합성 E", BENCH};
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
                long overlapDay = millis(today.minusWeeks(2));
                set(db, OVERLAP_CITED, OVERLAP, 60, 8, 2, overlapDay, null);
                set(db, 12, OVERLAP, 65, 6, 0, overlapDay + 1, null);
                set(db, 13, OVERLAP, 60, 5, 0, overlapDay + 2, null);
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

    private void seedPointSelection(Context app) {
        try (WorkoutStore store = new WorkoutStore(app)) {
            SQLiteDatabase db = store.getWritableDatabase();
            db.beginTransaction();
            try {
                for (String name : List.of(ADJACENT, CROWDED)) {
                    db.execSQL("INSERT INTO exercise(name,weight,goal) VALUES(?, '60', 8)", new Object[]{name});
                }
                long earlier = millis(today.minusDays(1));
                long later = millis(today);
                set(db, EARLIER_CITED, ADJACENT, 60, 8, 2, earlier, null);
                set(db, EARLIER_CITED + 1, ADJACENT, 60, 7, 0, earlier + 1, null);
                set(db, LATER_CITED, ADJACENT, 60, 9, 3, later, null);
                set(db, LATER_CITED + 1, ADJACENT, 60, 6, 1, later + 1, null);
                for (int i = 0; i < CROWDED_COUNT; i++) {
                    set(db, 30 + i, CROWDED, 60, i + 1, 0, later + i, null);
                }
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
            tapScreen(screen[0] + visible.exactCenterX(), screen[1] + visible.exactCenterY());
            T opened = type.cast(waitForMonitorWithTimeout(monitor, 5000));
            check(opened != null, "tap opens " + type.getSimpleName());
            return opened;
        } finally {
            removeMonitor(monitor);
        }
    }

    private void tapScreen(float x, float y) {
        long time = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                sendPointerSync(event);
            } finally {
                event.recycle();
            }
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

    private void captureReportCards(Context app) throws Exception {
        ui(window -> scrollToCard(window, "records_best"));
        ui(window -> {
            View best = first(window, "records_best");
            fullyVisible((View) best.getParent());
            fullyVisible(best);
        });
        capture(app, "body");

        ui(window -> scrollToCard(window, "records_plot"));
        ui(window -> {
            fullyVisible((View) first(window, "records_plot").getParent());
            fullyVisible(first(window, "records_plot_surface"));
            for (String tag : PERIODS) fullyVisible(first(window, tag));
            verifyTouchTargets(window);
        });
        capture(app, "plot");
    }

    private static void scrollToCard(View window, String cardChildTag) {
        ScrollView scroll = TabsMyPageFlowTest.descendant(window, ScrollView.class, view -> true);
        View card = (View) first(window, cardChildTag).getParent();
        scroll.scrollTo(0, card.getTop());
    }

    private void captureSelection(Context app, String section, int minimumGuideLines) throws Exception {
        TextView details = (TextView) awaitView(current, root -> {
            View view = first(root, "records_point_details");
            return view != null && !view.isLayoutRequested() ? view : null;
        }, "laid-out selection details");
        ui(window -> {
            scrollToCard(window, "records_plot");
            details.requestRectangleOnScreen(new Rect(0, 0, details.getWidth(), details.getHeight()), true);
        });
        ui(window -> {
            fullyVisible(first(window, "records_plot_surface"));
            verifyVisibleText((TextView) first(window, "records_plot_guide"), minimumGuideLines);
            verifyVisibleText(details, 1);
        });
        capture(app, section);
    }

    private static void verifyVisibleText(TextView view, int minimumLines) {
        Layout layout = view.getLayout();
        check(layout != null && layout.getLineCount() >= minimumLines,
                view.getTag() + " has at least " + minimumLines + " laid-out lines");
        int last = layout.getLineCount() - 1;
        int textHeight = view.getHeight() - view.getTotalPaddingTop() - view.getTotalPaddingBottom();
        check(layout.getLineEnd(last) == view.length() && layout.getLineBottom(last) <= textHeight,
                view.getTag() + " last line fits inside the measured view");
        for (int line = 0; line <= last; line++) {
            check(layout.getEllipsisCount(line) == 0, view.getTag() + " has no ellipsis on line " + line);
        }
        fullyVisible(view);
    }

    private void capture(Context context, String section) throws Exception {
        Activity activity = current;
        View decor = activity.getWindow().getDecorView();
        CompletableFuture<Void> frame = new CompletableFuture<>();
        runOnMainSync(() -> {
            if (Build.VERSION.SDK_INT >= 29 && decor.isHardwareAccelerated()) {
                decor.getViewTreeObserver().registerFrameCommitCallback(() -> frame.complete(null));
            } else {
                decor.postOnAnimation(() -> decor.postOnAnimation(() -> frame.complete(null)));
            }
            decor.invalidate();
        });
        frame.get(10, TimeUnit.SECONDS);
        Bitmap image = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        CompletableFuture<Integer> copy = new CompletableFuture<>();
        File file = new File(context.getFilesDir(), screenshotName(section));
        try {
            runOnMainSync(() -> PixelCopy.request(activity.getWindow(), image, copy::complete,
                    new Handler(Looper.getMainLooper())));
            int status = copy.get(10, TimeUnit.SECONDS);
            check(status == PixelCopy.SUCCESS, section + " screenshot PixelCopy status " + status);
            try (FileOutputStream output = new FileOutputStream(file)) {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "PNG encoding");
            }
        } finally {
            if (copy.isDone()) image.recycle();
        }
    }

    private String screenshotName(String section) {
        return "exercise-records-" + (night ? "dark" : "light")
                + ("2.0".equals(fontScale) ? "-200" : "") + "-" + section + ".png";
    }

    private static boolean hasEvidencePixel(View plot) {
        return !plotPixels(plot, R.color.chart_evidence, -1, 0).isEmpty();
    }

    private static Rect citationRow(View plot) {
        Rect outline = plotPixels(plot, R.color.chart_evidence, -1, 0);
        check(!outline.isEmpty(), "cited dot has a rendered pink outline");
        Rect row = plotPixels(plot, R.color.chart_evidence, outline.centerY(), 0);
        check(!row.isEmpty(), "citation outline crosses its center row");
        return row;
    }

    private static Rect plotPixels(View plot, int color, int row, int left) {
        return plotPixels(plot, color, row, left, plot.getWidth());
    }

    private static Rect plotPixels(View plot, int color, int row, int left, int right) {
        int width = plot.getWidth();
        int height = row < 0 ? plot.getHeight() : 1;
        Bitmap rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Rect hit = new Rect();
        try {
            Canvas canvas = new Canvas(rendered);
            int y = Math.max(0, row);
            canvas.translate(0, -y);
            plot.draw(canvas);
            int[] pixels = new int[width * height];
            rendered.getPixels(pixels, 0, width, 0, 0, width, height);
            int expected = plot.getContext().getColor(color);
            for (int index = 0; index < pixels.length; index++) {
                int x = index % width;
                if (x >= left && x < right && pixels[index] == expected) {
                    int pixelY = y + index / width;
                    hit.union(x, pixelY, x + 1, pixelY + 1);
                }
            }
            return hit;
        } finally {
            rendered.recycle();
        }
    }

    private static void fullyVisible(View view) {
        Rect visible = new Rect();
        check(view.getGlobalVisibleRect(visible) && visible.width() == view.getWidth()
                && visible.height() == view.getHeight(), "fully visible " + view.getTag() + ": " + visible);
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

    private String expectedDate(LocalDate date) {
        String day = date.getMonthValue() + "월 " + date.getDayOfMonth() + "일";
        return date.getYear() == today.getYear() ? day : date.getYear() + "년 " + day;
    }

    private static int dp(Context context, int value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }
    private static void check(boolean condition, String label) { if (!condition) throw new AssertionError(label); }
}
