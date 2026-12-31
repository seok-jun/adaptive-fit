package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import org.adaptivefit.mobile.DashboardHomeAccessibility.Stop;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** API 36 dashboard flow. Run on a freshly cleared sandbox with synthetic data only. */
public final class DashboardHomeFlowTest extends Instrumentation {
    private static final LocalDate MONDAY = LocalDate.of(2024, 6, 3);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final AtomicReference<ZonedDateTime> now = new AtomicReference<>(MONDAY.plusDays(2).atTime(12, 0).atZone(SEOUL));
    private final AtomicInteger requests = new AtomicInteger();
    private Context target;
    private DashboardActivity dashboard;
    private Activity child;
    private String theme;
    private boolean large;
    private String leg;
    private String chest;
    private String back;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args.getString("theme", "light");
        large = "large".equals(args.getString("font"));
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int status = Activity.RESULT_CANCELED;
        Supplier<ZonedDateTime> clock = DashboardActivity.clock;
        DashboardActivity.CardCheck cardCheck = DashboardActivity.cardCheck;
        CoachHttp.Connector http = CoachHttp.connector;
        try {
            target = getTargetContext();
            check("light".equals(theme) || "dark".equals(theme), "theme must be light or dark");
            int mode = target.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            check((mode == Configuration.UI_MODE_NIGHT_YES) == "dark".equals(theme), "set device night mode first");
            if (large) check(target.getResources().getConfiguration().fontScale >= 1.99f, "set font scale to 2 first");
            String[] catalog = target.getResources().getStringArray(R.array.exercises);
            leg = catalog[0];
            chest = catalog[1];
            back = catalog[2];
            Path data = target.getDataDir().toPath();
            check(Files.notExists(data.resolve("databases")) && Files.notExists(data.resolve("shared_prefs")),
                    "requires a freshly cleared test app");
            DashboardActivity.clock = now::get;
            CoachHttp.connector = url -> {
                requests.incrementAndGet();
                return new FakeHttp.Exchange(url, exchange -> FakeHttp.Answer.status(503, "{}"), null);
            };
            verifyEmpty();
            long session = seed();
            verifyLegacy();
            verifyBrokenSources();
            verifyDashboard();
            verifyRecord(session);
            verifyCardioBack();
            report.putString("stream", "PASS empty and populated dashboard, canonical weekly aggregates, heatmap "
                    + "navigation, dated feedback, legacy reads, clock refresh, isolated retry, accessibility, zero read-side writes "
                    + "and provider requests, record return, malformed weight and goal isolation, and cardio back with zero saved sets\n"
                    + "Screenshot: cache/dashboard-home/" + screenshotName() + "\n"
                    + "Accessibility order: cache/dashboard-home/" + a11yOrderName() + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + Log.getStackTraceString(failure));
        } finally {
            if (child != null) runOnMainSync(child::finish);
            if (dashboard != null) runOnMainSync(dashboard::finish);
            DashboardActivity.clock = clock;
            DashboardActivity.cardCheck = cardCheck;
            CoachHttp.connector = http;
        }
        finish(status, report);
    }

    private void verifyEmpty() throws Exception {
        Map<String, String> before = storage();
        dashboard = launch(this);
        awaitLoaded();
        ui(() -> {
            check(hasText(dashboard.findViewById(R.id.home_volume), target.getString(R.string.home_volume_empty)),
                    "empty state copy");
            check(dashboard.findViewById(R.id.home_volume_chart) == null
                    && dashboard.findViewById(R.id.home_heatmap) == null
                    && dashboard.findViewById(R.id.home_delta) == null
                    && !dashboard.findViewById(R.id.home_balance).isShown()
                    && !dashboard.findViewById(R.id.home_consistency).isShown()
                    && currentDates().getChildCount() == 0, "fresh home skips empty charts, deltas and rows");
            check(text(R.id.home_goal).equals(target.getString(R.string.home_goal_unset)), "unset goal");
            check(dashboard.findViewById(R.id.home_record).getHeight() >= Foundation.size(dashboard, R.dimen.touch),
                    "first record button 48dp");
            click(dashboard.findViewById(R.id.home_toggle_dates));
            check(currentDates().getChildCount() == 7 && dashboard.findViewById(R.id.home_previous_week).isShown(),
                    "all dates preserves empty history navigation");
            click(dashboard.findViewById(R.id.home_previous_week));
            check(rows().getChildCount() == 7 && rows().getChildAt(0).getTag().equals(MONDAY.minusWeeks(1)),
                    "older dates are still available");
            return null;
        });
        check(before.equals(storage()) && requests.get() == 0, "empty launch changed storage or sent a request");
        runOnMainSync(dashboard::finish);
        waitForIdleSync();
        dashboard = null;
    }

    private long seed() throws Exception {
        File dir = new File(target.getDataDir(), "databases");
        check(dir.mkdir(), "create synthetic DB directory");
        try (CoachingStore coaching = new CoachingStore(target); WorkoutStore workouts = new WorkoutStore(target)) {
            coaching.saveGoal(CoachingStore.GROWTH);
            for (String exercise : Arrays.asList(leg, chest, back)) {
                workouts.configure(exercise, BigDecimal.valueOf(100), 8);
            }
            long session = 0;
            SQLiteDatabase db = workouts.getWritableDatabase();
            for (int week = 11; week >= 2; week--) {
                session = record(workouts, leg, 50, 8, MONDAY.minusWeeks(week).atTime(12, 0).atZone(SEOUL));
            }
            record(workouts, back, 60, 10, MONDAY.minusWeeks(1).atTime(12, 0).atZone(SEOUL));
            record(workouts, leg, 100, 8, MONDAY.atTime(12, 0).atZone(SEOUL));
            record(workouts, chest, 50, 10, MONDAY.atTime(12, 0).atZone(SEOUL));
            record(workouts, leg, 100, 8, ZonedDateTime.now().minusDays(1).withHour(12));
            cardio(db, MONDAY.minusWeeks(1).plusDays(2), 20);
            cardio(db, MONDAY.minusWeeks(1).plusDays(3), 70);
            cardio(db, MONDAY.plusDays(1), 30);
            CoachSettings.save(target, CoachModels.Vendor.OPENAI, "dashboard-fixture", null,
                    Collections.emptyList(), false, "synthetic-dashboard-credential");
            check(session == workouts.openWeight(), "seed uses one open session");
            return session;
        }
    }

    private static long record(WorkoutStore workouts, String exercise, int kg, int reps, ZonedDateTime when) {
        workouts.record(exercise, BigDecimal.valueOf(kg), reps, 0);
        workouts.getWritableDatabase().execSQL(
                "UPDATE actual SET recorded_at=? WHERE id=(SELECT MAX(id) FROM actual)", new Object[]{when.toInstant().toEpochMilli()});
        return workouts.openWeight();
    }

    private static void cardio(SQLiteDatabase db, LocalDate day, int minutes) {
        db.execSQL("INSERT INTO workout_session(kind,request_key,ended_at,cardio_minutes) VALUES('cardio',?,?,?)",
                new Object[]{"synthetic-" + day, day.atTime(12, 0).atZone(SEOUL).toInstant().toEpochMilli(), minutes});
    }

    private void verifyLegacy() throws Exception {
        setWorkoutVersion(4);
        try {
            Map<String, String> before = storage();
            dashboard = launch(this);
            awaitLoaded();
            check(ui(() -> text(R.id.home_volume_metric).contains(number(1300))
                    && text(R.id.home_cardio_metric).contains("30")), "legacy workout totals");
            check(before.equals(storage()) && requests.get() == 0, "legacy reads changed storage or sent a request");
        } finally {
            if (dashboard != null) {
                runOnMainSync(dashboard::finish);
                waitForIdleSync();
                dashboard = null;
            }
            setWorkoutVersion(6);
        }
    }

    private void setWorkoutVersion(int version) {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                new File(target.getDataDir(), "databases/workouts.db").getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            db.setVersion(version);
        }
    }

    private void verifyBrokenSources() throws Exception {
        String date = MONDAY.toString();
        fixtureSql("coaching.db", "INSERT INTO coaching(key,value) VALUES(?,'invalid-weight')", date);
        try {
            verifyWorkoutCardsWithBrokenSource();
        } finally {
            fixtureSql("coaching.db", "DELETE FROM coaching WHERE key=?", date);
        }
        fixtureSql("workouts.db", "INSERT INTO daily_goal(day,kind,exercise,weight,reps,sets,minutes)"
                + " VALUES(?,'weight',?,'invalid-goal',8,4,0)", date, leg);
        try {
            verifyWorkoutCardsWithBrokenSource();
        } finally {
            fixtureSql("workouts.db", "DELETE FROM daily_goal WHERE day=? AND kind='weight' AND exercise=?", date, leg);
        }
    }

    private void fixtureSql(String database, String sql, Object... args) {
        File path = new File(target.getDataDir(), "databases/" + database);
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL(sql, args);
        }
    }

    private void verifyWorkoutCardsWithBrokenSource() throws Exception {
        Map<String, String> before = storage();
        dashboard = launch(this);
        try {
            awaitLoaded();
            openFolds();
            ui(() -> {
                check(text(R.id.home_days_metric).equals("2일"), "malformed source hid workout days");
                check(text(R.id.home_volume_metric).contains(number(1300)), "malformed source hid volume");
                check(text(R.id.home_cardio_metric).contains("30"), "malformed source hid cardio");
                check(samples(heatWeeks().getChildAt(11), R.color.chart_heat_4) > 0,
                        "malformed source hid heatmap activity");
                click(dashboard.findViewById(R.id.home_toggle_dates));
                TextView monday = (TextView) currentDates().findViewWithTag(MONDAY);
                check(monday.getText().toString().contains("2세트") && !monday.getText().toString().contains("0분"), "malformed source hid date totals");
                String shares = target.getString(R.string.home_balance_week, "이번 주", "가슴 50% · 하체 50%");
                check(findDescription(dashboard.findViewById(R.id.home_balance), shares),
                        "malformed source hid balance shares");
                return null;
            });
            check(before.equals(storage()) && requests.get() == 0,
                    "dashboard changed storage or sent a request with a malformed source");
        } finally {
            runOnMainSync(dashboard::finish);
            waitForIdleSync();
            dashboard = null;
        }
    }

    private void verifyDashboard() throws Exception {
        Map<String, String> before = storage();
        DashboardHomeData.Dates dates = new DashboardHomeData.Dates(now.get().toLocalDate(), now.get().getZone());
        DashboardAggregation.Snapshot canonical = new DashboardRepository(target).read(dates.range());
        check(canonical.days().get(MONDAY).exercises().get(leg).volume().intValueExact() == 800
                && canonical.days().get(MONDAY).exercises().get(chest).volume().intValueExact() == 500
                && canonical.days().get(MONDAY.plusDays(1)).cardioMinutes() == 30, "canonical per-day source");
        dashboard = launch(this);
        awaitLoaded();
        openFolds();
        ui(() -> {
            check(text(R.id.home_goal).equals(target.getString(R.string.home_goal_value,
                    target.getString(R.string.goal_growth))), "goal badge");
            check(text(R.id.home_days_metric).equals("2일"), "two workout days");
            check(text(R.id.home_volume_metric).contains(number(1300)), "weekly volume");
            check(text(R.id.home_cardio_metric).contains("30"), "weekly cardio minutes");
            View volume = dashboard.findViewById(R.id.home_volume);
            check(hasText(volume, target.getString(R.string.home_comparison, "0", "+700", "+10")),
                    "same-day deltas in days, kg x reps, minutes");
            View wednesday = dashboard.findViewById(R.id.home_volume_chart).findViewWithTag(MONDAY.plusDays(2));
            View blank = ((ViewGroup) wednesday.getParent()).getChildAt(0);
            check(samples(blank, R.color.chart_cell_edge) > 0, "empty plot baseline");
            for (ExerciseBodyPart part : DashboardHomeData.PARTS) {
                check(samples(blank, part.colorResource) == 0, "empty plot has a category fill");
            }
            check(heatWeeks().getChildCount() == 12
                    && samples(heatWeeks().getChildAt(0), R.color.chart_cell_edge) > 0, "12 weeks and cell outlines");
            View monday = dashboard.findViewById(R.id.home_volume_chart).findViewWithTag(MONDAY);
            View plot = ((ViewGroup) monday.getParent()).getChildAt(0);
            check(samples(plot, R.color.chart_lower) > 0 && samples(plot, R.color.chart_chest) > 0,
                    "stacked Monday colors");
            check(plot.performClick(), "weekday bar click");
            String details = text(R.id.home_selected_volume);
            check(details.contains("하체 800") && details.contains("가슴 500") && !details.contains("유산소 0분"),
                    "selected Monday parts");
            click(dashboard.findViewById(R.id.home_volume_chart).findViewWithTag(MONDAY.plusDays(1)));
            check(text(R.id.home_selected_volume).contains("유산소 30분"), "selected Tuesday cardio");
            check(samples(heatWeeks().getChildAt(11), R.color.chart_heat_4) > 0, "high heatmap activity");
            check(currentDates().getChildCount() == 0, "dates start folded");
            click(dashboard.findViewById(R.id.home_toggle_dates));
            check(currentDates().getChildCount() == 7 && currentDates().getChildAt(0).getTag().equals(MONDAY)
                    && currentDates().getChildAt(1).getTag().equals(MONDAY.plusDays(1)), "Monday first");
            check(!dashboard.findViewById(R.id.home_next_week).isEnabled(), "next week at upper bound");
            String balance = target.getString(R.string.home_balance_week, "이번 주", "가슴 50% · 하체 50%");
            check(findDescription(dashboard.findViewById(R.id.home_balance), balance), "current shares");
            check(findDescription(dashboard.findViewById(R.id.home_balance), "5/27 월 · 등 100%"), "previous shares");
            return null;
        });
        waitForIdleSync();
        ui(() -> {
            verifyA11y();
            saveScreenshot();
            click(dashboard.findViewById(R.id.home_toggle_dates));
            check(currentDates().getChildCount() == 0, "dates fold again");
            return null;
        });
        check(before.equals(storage()) && requests.get() == 0, "populated launch changed storage or sent a request");
        verifyA11yOrder();

        ui(() -> {
            click(heatWeeks().findViewWithTag(MONDAY.minusWeeks(2)));
            check(rows().getChildAt(0).getTag().equals(MONDAY.minusWeeks(2)), "heat column selected");
            click(dashboard.findViewById(R.id.home_next_week));
            check(rows().getChildAt(0).getTag().equals(MONDAY.minusWeeks(1)), "next week rows");
            click(dashboard.findViewById(R.id.home_previous_week));
            check(rows().getChildAt(0).getTag().equals(MONDAY.minusWeeks(2)), "previous week rows");
            return null;
        });
        LocalDate date = MONDAY.minusWeeks(2);
        child = open(this, FeedbackActivity.class, () -> click(rows().findViewWithTag(date)));
        check(ui(() -> hasText(child.getWindow().getDecorView(), target.getString(R.string.record_date, FeedbackText.date(date)))),
                "feedback opens selected day");
        check("DAY".equals(child.getIntent().getStringExtra("unit")), "DAY period extra");
        before = storage();
        View old = ui(this::rows);
        runOnMainSync(child::finish);
        child = null;
        await(() -> rows() != old && rows() != null, "refreshed rows after feedback");
        check(before.equals(storage()) && requests.get() == 0, "dashboard resume caused write or request");

        DashboardActivity.cardCheck = card -> {
            if (card == R.id.home_balance) throw new IllegalStateException("synthetic balance error");
        };
        runOnMainSync(dashboard::refresh);
        await(() -> hasText(dashboard.findViewById(R.id.home_balance), target.getString(R.string.home_card_error)),
                "balance failure");
        ui(() -> {
            check(dashboard.findViewById(R.id.home_volume_chart) != null, "volume survives balance failure");
            click(dashboard.findViewById(R.id.home_next_week));
            check(dashboard.findViewById(R.id.home_record).isEnabled(), "record survives balance failure");
            return null;
        });
        DashboardActivity.cardCheck = card -> {};
        ui(() -> {
            click(findText(dashboard.findViewById(R.id.home_balance), target.getString(R.string.home_retry)));
            return null;
        });
        awaitLoaded();

        ui(() -> {
            click(heatWeeks().findViewWithTag(MONDAY));
            return null;
        });
        now.set(MONDAY.plusWeeks(1).atStartOfDay(SEOUL).plusSeconds(1));
        runOnMainSync(dashboard::refresh);
        await(() -> rows() != null && rows().getChildAt(0).getTag().equals(MONDAY.plusWeeks(1)), "midnight next week");
        now.set(now.get().withZoneSameInstant(ZoneOffset.UTC));
        runOnMainSync(dashboard::refresh);
        await(() -> rows() != null && rows().getChildAt(0).getTag().equals(MONDAY), "time zone previous week");
    }

    private void verifyRecord(long session) throws Exception {
        now.set(ZonedDateTime.now());
        child = openRecord(this, dashboard);
        check(requests.get() == 0, "opening chooser sent a request");
        ui(() -> {
            click(findText(child.getWindow().getDecorView(), leg));
            return null;
        });
        long limit = SystemClock.uptimeMillis() + 7000;
        while (requests.get() == 0 && SystemClock.uptimeMillis() < limit) SystemClock.sleep(40);
        check(requests.get() == 1, "input triggers exactly one automatic request");
        ui(() -> {
            click(child.getWindow().getDecorView().findViewWithTag(8));
            return null;
        });
        try (WorkoutStore workouts = new WorkoutStore(target)) {
            check(workouts.openWeight() == session, "recording changed open weight session");
        }
        View old = ui(this::rows);
        runOnMainSync(child::finish);
        child = null;
        await(() -> rows() != null && rows() != old && text(R.id.home_selected_volume).contains("하체 800"),
                "today updates after saving and returning");
        check(requests.get() == 1, "dashboard return sent a provider request");
    }

    private void verifyCardioBack() throws Exception {
        long setCount = savedSetCount();
        MainActivity recording = openRecord(this, dashboard);
        try {
            ui(() -> {
                View root = recording.getWindow().getDecorView();
                click(findText(root, leg));
                SetInputView input = findType(root, SetInputView.class);
                check(input != null, "selected exercise must have set input");
                click(findText(input, target.getString(R.string.edit_weight, "100")));
                EditText weight = findType(input, EditText.class);
                check(weight != null && weight.isShown() && weight.isEnabled(), "weight editor unavailable");
                weight.setText("92.5");
                Switch partial = findType(input, Switch.class);
                check(partial != null && partial.isShown() && partial.isEnabled() && !partial.isChecked(),
                        "partial reps switch must be available and off");
                partial.setChecked(true);
                Spinner partialCount = findType(input, Spinner.class);
                check(partialCount != null && partialCount.isShown() && partialCount.isEnabled(),
                        "partial reps selection unavailable");
                partialCount.setSelection(2);
                return null;
            });
            verifySetDraft(recording, "before cardio");
            String newKey = verifyCardioBackTo(recording, "feedback_new_cardio", recording);
            verifySetDraft(recording, "after cardio start and back");
            check(savedSetCount() == setCount, "cardio start and back saved a set");
            check(newKey.equals(verifyCardioBackTo(recording, "feedback_resume_cardio", recording)),
                    "resume did not reopen the cardio draft");
            verifySetDraft(recording, "after cardio resume and back");
            check(savedSetCount() == setCount, "cardio resume and back saved a set");
        } finally {
            runOnMainSync(recording::finish);
        }

        await(dashboard::hasWindowFocus, "dashboard after closing set input");
        MainActivity chooser = openRecord(this, dashboard);
        try {
            verifyCardioBackTo(chooser, "feedback_new_cardio", dashboard);
            check(ui(chooser::isFinishing), "cardio from chooser must close recording activity");
            check(savedSetCount() == setCount, "cardio from chooser saved a set");
        } finally {
            runOnMainSync(chooser::finish);
        }
    }

    private String verifyCardioBackTo(MainActivity from, String action, Activity backTo) throws Exception {
        child = open(this, FeedbackActivity.class, () -> click(from.getWindow().getDecorView().findViewWithTag(action)));
        check("cardio".equals(child.getIntent().getStringExtra("mode")), "must open cardio mode");
        String key = child.getIntent().getStringExtra("key");
        check(key != null, "missing cardio draft key");
        await(child::hasWindowFocus, "cardio ready for back");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(backTo::hasWindowFocus, "system back returns to " + backTo.getClass().getSimpleName());
        child = null;
        return key;
    }

    private void verifySetDraft(MainActivity recording, String stage) throws Exception {
        String partialValue = target.getString(R.string.partial_value, 3);
        await(() -> {
            SetInputView input = findType(recording.getWindow().getDecorView(), SetInputView.class);
            Spinner partialCount = findType(input, Spinner.class);
            return partialCount != null && partialCount.getContentDescription() != null
                    && partialValue.contentEquals(partialCount.getContentDescription());
        }, "partial reps selection must display three reps " + stage);
        ui(() -> {
            SetInputView input = findType(recording.getWindow().getDecorView(), SetInputView.class);
            check(input != null, "set input missing " + stage);
            EditText weight = findType(input, EditText.class);
            Switch partial = findType(input, Switch.class);
            Spinner partialCount = findType(input, Spinner.class);
            check(weight != null && weight.isShown() && "92.5".contentEquals(weight.getText()),
                    "expected edited weight of 92.5 " + stage);
            check(partial != null && partial.isChecked() && partialCount != null && partialCount.isShown()
                    && partialCount.getSelectedItemPosition() == 2, "expected three partial reps " + stage);
            return null;
        });
    }

    private long savedSetCount() {
        try (WorkoutStore workouts = new WorkoutStore(target)) {
            return DatabaseUtils.longForQuery(workouts.getReadableDatabase(), "SELECT COUNT(*) FROM actual", null);
        }
    }

    static DashboardActivity launch(Instrumentation test) {
        return (DashboardActivity) test.startActivitySync(new Intent(test.getTargetContext(), DashboardActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    static MainActivity launchRecording(Instrumentation test) {
        DashboardActivity home = launch(test);
        try {
            return openRecord(test, home);
        } finally {
            test.runOnMainSync(home::finish);
        }
    }

    private static MainActivity openRecord(Instrumentation test, DashboardActivity home) {
        return open(test, MainActivity.class, () -> click(home.findViewById(R.id.home_record)));
    }

    private static <T extends Activity> T open(Instrumentation test, Class<T> type, Runnable action) {
        ActivityMonitor monitor = test.addMonitor(type.getName(), null, false);
        try {
            test.runOnMainSync(action);
            T activity = type.cast(test.waitForMonitorWithTimeout(monitor, 5000));
            check(activity != null, "did not open " + type.getSimpleName());
            test.waitForIdleSync();
            return activity;
        } finally {
            test.removeMonitor(monitor);
        }
    }

    private void verifyA11y() {
        int touch = Foundation.size(dashboard, R.dimen.touch);
        View record = dashboard.findViewById(R.id.home_record);
        check(record.isAttachedToWindow() && record.getHeight() >= touch, "record button 48dp");
        for (int id : new int[]{R.id.home_previous_week, R.id.home_next_week}) {
            check(dashboard.findViewById(id).getHeight() >= touch, "week nav button 48dp");
        }
        View week = heatWeeks().getChildAt(11);
        AccessibilityNodeInfo node = week.createAccessibilityNodeInfo();
        check(node.getContentDescription() != null && node.isClickable() && week.getWidth() >= touch,
                "attached heat week node is named, clickable and 48dp");
        View row = currentDates().getChildAt(0);
        node = row.createAccessibilityNodeInfo();
        check(node.getText() != null && node.isClickable() && row.getHeight() >= touch,
                "attached date row is named, clickable and 48dp");
        View volume = dashboard.findViewById(R.id.home_volume);
        View consistency = dashboard.findViewById(R.id.home_consistency);
        View balance = dashboard.findViewById(R.id.home_balance);
        check(record.getBottom() <= volume.getTop() && volume.getBottom() <= consistency.getTop()
                && consistency.getBottom() <= balance.getTop(), "layout follows dashboard reading order");
        for (int id : new int[]{R.id.home_days_metric, R.id.home_volume_metric, R.id.home_cardio_metric}) {
            TextView label = dashboard.findViewById(id);
            check(label.getLayout().getEllipsisCount(label.getLineCount() - 1) == 0
                    && label.getHeight() >= label.getLayout().getHeight(), "metric label fits on screen");
        }
    }

    private String screenshotName() { return "dashboard-" + theme + (large ? "-200" : "") + ".png"; }

    private String a11yOrderName() { return "a11y-order-" + theme + (large ? "-200" : "") + ".txt"; }

    private void verifyA11yOrder() throws Exception {
        DateTimeFormatter date = DateTimeFormatter.ofPattern("M/d EEE", Locale.KOREAN);
        List<Stop> visualOrder = new ArrayList<>(List.of(
                new Stop(target.getString(R.string.home_resume, leg), true),
                new Stop(target.getString(R.string.choose_exercise), true),
                new Stop(target.getString(R.string.home_goal_value, target.getString(R.string.goal_growth)), false),
                new Stop(target.getString(R.string.home_volume), false),
                new Stop("이번 주에 2일 운동했어요", false),
                new Stop("2일", false), new Stop("2세트", false), new Stop("30분", false),
                new Stop(target.getString(large ? R.string.home_volume_value_large : R.string.home_volume_value, number(1300)), false),
                new Stop(date.format(MONDAY) + " · 가슴", true),
                new Stop(date.format(MONDAY.plusDays(1)) + " · 유산소", true)));
        for (int i = 2; i < 7; i++) visualOrder.add(new Stop(date.format(MONDAY.plusDays(i)) + " · 기록 없음", true));
        visualOrder.add(new Stop(target.getString(R.string.home_open_day, date.format(MONDAY.plusDays(1))), true));
        visualOrder.add(new Stop(target.getString(R.string.home_all_dates), true));
        visualOrder.add(new Stop(target.getString(R.string.records_open), true));
        visualOrder.add(new Stop(target.getString(R.string.goal_achievement_empty), false));
        visualOrder.add(new Stop(target.getString(R.string.home_consistency), true));
        visualOrder.add(new Stop(target.getString(R.string.home_heat_legend), false));
        for (int i = 11; i >= 0; i--) visualOrder.add(new Stop(date.format(MONDAY.minusWeeks(i)) + " 시작 주 · ", true));
        visualOrder.add(new Stop(target.getString(R.string.home_previous_week), true));
        visualOrder.add(new Stop(target.getString(R.string.home_next_week), true));
        visualOrder.add(new Stop(target.getString(R.string.home_balance), true));
        visualOrder.add(new Stop(target.getString(R.string.home_balance_summary, 2, 2), false));
        visualOrder.add(new Stop(target.getString(R.string.home_this_week) + " · ", false));
        visualOrder.add(new Stop("가슴 50%", true));
        visualOrder.add(new Stop("하체 50%", true));
        for (int i = 1; i < 4; i++) visualOrder.add(new Stop(date.format(MONDAY.minusWeeks(i)) + " · ", false));
        visualOrder.add(new Stop(target.getString(R.string.body_title), true));
        visualOrder.add(new Stop("AI 코치 OpenAI 저장된 모델, 추론 수준 기본값, 연결됨, 아직 코칭 기록이 없어요", false));
        visualOrder.add(new Stop(target.getString(R.string.coach_card_settings), true));
        visualOrder.addAll(DashboardHomeAccessibility.tabs(target));
        DashboardHomeAccessibility.verify(getUiAutomation(), target, visualOrder, a11yOrderName());
    }

    private void saveScreenshot() throws IOException {
        ViewGroup scroll = dashboard.findViewById(R.id.home_dashboard);
        View page = scroll.getChildAt(0);
        Bitmap capture = Bitmap.createBitmap(page.getWidth(), page.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(capture);
            canvas.drawColor(dashboard.getColor(R.color.canvas));
            page.draw(canvas);
            File folder = new File(target.getCacheDir(), "dashboard-home");
            check(folder.isDirectory() || folder.mkdir(), "screenshot directory");
            try (FileOutputStream file = new FileOutputStream(new File(folder, screenshotName()))) {
                check(capture.compress(Bitmap.CompressFormat.PNG, 100, file), "save dashboard screenshot");
            }
        } finally {
            capture.recycle();
        }
    }

    private int samples(View view, int color) {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            int count = 0, expected = dashboard.getColor(color);
            for (int y = 0; y < bitmap.getHeight(); y++) {
                for (int x = 0; x < bitmap.getWidth(); x++) if (bitmap.getPixel(x, y) == expected) count++;
            }
            return count;
        } finally {
            bitmap.recycle();
        }
    }

    private Map<String, String> storage() throws Exception {
        Map<String, String> values = new TreeMap<>();
        Path data = target.getDataDir().toPath();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (String name : Arrays.asList("databases", "shared_prefs", "no_backup")) {
            Path dir = data.resolve(name);
            if (Files.notExists(dir)) continue;
            try (Stream<Path> paths = Files.walk(dir)) {
                for (Path path : paths.toArray(Path[]::new)) {
                    String fingerprint = Files.isDirectory(path) ? "dir"
                            : Arrays.toString(sha.digest(Files.readAllBytes(path)));
                    values.put(data.relativize(path).toString(), fingerprint);
                }
            }
        }
        return values;
    }

    private void openFolds() throws Exception {
        runOnMainSync(() -> HomeFolds.open(dashboard));
        waitForIdleSync();
    }

    private void awaitLoaded() throws Exception {
        await(() -> dashboard.findViewById(R.id.home_exercise_reports_slot) != null
                && rows() != null && currentDates() != null && dashboard.findViewById(R.id.home_record).getHeight() > 0
                && (dashboard.findViewById(R.id.home_volume_chart) == null
                        || dashboard.findViewById(R.id.home_volume_chart).getHeight() > 0)
                && !hasText(dashboard.findViewById(R.id.home_balance), target.getString(R.string.home_loading)),
                "all cards loaded");
    }

    private void await(BooleanSupplier condition, String message) throws Exception {
        long limit = SystemClock.uptimeMillis() + 8000;
        do {
            waitForIdleSync();
            if (ui(condition::getAsBoolean)) return;
            SystemClock.sleep(30);
        } while (SystemClock.uptimeMillis() < limit);
        throw new AssertionError(message);
    }

    private <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        runOnMainSync(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private ViewGroup heatWeeks() {
        return (ViewGroup) ((ViewGroup) dashboard.findViewById(R.id.home_heatmap)).getChildAt(0);
    }

    private ViewGroup currentDates() { return dashboard.findViewById(R.id.home_current_dates); }

    private ViewGroup rows() { return dashboard.findViewById(R.id.home_date_rows); }

    private String text(int id) { return ((TextView) dashboard.findViewById(id)).getText().toString(); }

    private String number(long number) {
        return NumberFormat.getNumberInstance(target.getResources().getConfiguration().getLocales().get(0)).format(number);
    }

    private static boolean findDescription(View view, String description) {
        if (description.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (findDescription(group.getChildAt(i), description)) return true;
            }
        }
        return false;
    }

    private static View findText(View view, String text) {
        if (view instanceof TextView label && text.contentEquals(label.getText())) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasText(View view, String text) { return findText(view, text) != null; }

    private static <T extends View> T findType(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = findType(group.getChildAt(i), type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void click(View view) {
        check(view != null && view.isEnabled() && view.performClick(), "required action unavailable");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
