package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** API 36 contract on a cleared app and synthetic records only. */
public final class GoalAchievementFlowTest extends Instrumentation {
    private static final String LIFT = "레그 프레스";
    private static final String BENCH = "벤치 프레스";
    private static final BigDecimal KG = new BigDecimal("50");
    private final ZoneId zone = ZoneId.systemDefault();
    private final LocalDate today = LocalDate.now(zone);
    private final LocalDate monday = DashboardDateRange.week(today, zone).start();
    private final LocalDate lastMonday = monday.minusWeeks(1);
    private final AtomicReference<ZonedDateTime> clock = new AtomicReference<>(ZonedDateTime.now(zone));
    private final AtomicInteger providerCalls = new AtomicInteger();
    private final AtomicInteger httpCalls = new AtomicInteger();
    private Context app;
    private Activity home;
    private Activity child;
    private ExerciseRecordsRepository reportRepository;
    private String theme;
    private boolean large;
    private String phase;
    private String stage;
    private final List<String> screenshots = new ArrayList<>();

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args == null ? "light" : args.getString("theme", "light");
        large = args != null && "large".equals(args.getString("font"));
        phase = args == null ? "main" : args.getString("phase", "main");
        start();
    }

    @Override public Activity newActivity(ClassLoader loader, String name, Intent intent)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        Activity activity = super.newActivity(loader, name, intent);
        if (reportRepository != null && activity instanceof ExerciseRecordsActivity records) {
            records.useRepository(reportRepository);
        }
        return activity;
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        app = getTargetContext();
        var baseHttp = CoachHttp.connector;
        var baseProvider = CoachLink.providers;
        var baseClock = DashboardActivity.clock;
        try {
            DashboardActivity.clock = clock::get;
            CoachLink.providers = connection -> request -> {
                providerCalls.incrementAndGet();
                throw new AssertionError("unexpected coaching request");
            };
            CoachHttp.connector = url -> {
                httpCalls.incrementAndGet();
                return new FakeHttp.Exchange(url, exchange -> FakeHttp.Answer.status(503, "{}"), null);
            };
            stage = "fresh install read-only";
            verifyEmpty();
            if ("coach".equals(phase)) {
                stage = "coaching goal apply and return";
                verifyCoachingReturn();
            } else {
                require("main".equals(phase), "unknown phase");
                stage = "schema 1–5";
                verifySchemas();
                stage = "arithmetic, layout, trend and screenshots";
                verifyArithmetic();
                stage = "exact percent and percentage-point display";
                verifyRounding();
                stage = "#31 dates-only and supplied zero";
                verifyGoalAvailability();
                stage = "excess stays on its goal day";
                verifyExcess();
                stage = "both production screens agree";
                verifyReport();
                stage = "attached TalkBack summary and rotation";
                verifyAccessibilityAndRotation();
                require(providerCalls.get() == 0, "read-only screen requested coaching");
            }
            require(httpCalls.get() == 0, "unexpected network request");
            result.putString("stream", "PASS goal achievement " + phase + "\n" + String.join("\n", screenshots));
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + stage + "\n" + android.util.Log.getStackTraceString(failure));
        } finally {
            CoachHttp.connector = baseHttp;
            CoachLink.providers = baseProvider;
            DashboardActivity.clock = baseClock;
            runOnMainSync(() -> {
                if (child != null) child.finish();
                if (home != null) home.finish();
            });
        }
        finish(status, result);
    }

    private void verifyEmpty() throws Exception {
        Map<String, String> before = storage(app.getDataDir());
        require(before.isEmpty(), "pm clear is required");
        openHome(today);
        Configuration config = home.getResources().getConfiguration();
        require((config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == ("dark".equals(theme)
                ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO), "theme matches device");
        require(large ? config.fontScale >= 1.99f : config.fontScale < 1.01f, "font matches device");
        TextView empty = tagText(home, "goal_achievement_empty", home.getString(R.string.goal_achievement_empty));
        checkText(empty);
        require(ui(() -> root(home).findViewWithTag("goal_achievement_average") == null), "empty shows no numeric value");
        child = open(ExerciseRecordsActivity.intent(app));
        tag(child, "records_empty");
        closeChild();
        require(before.equals(storage(app.getDataDir())), "fresh DB or preference files created");
        require(providerCalls.get() == 0 && httpCalls.get() == 0, "provider called on initial read");
        closeHome();
    }

    private void verifySchemas() throws Exception {
        for (int version = 1; version <= 5; version++) {
            File directory = new File(app.getCacheDir(), "goal-achievement/legacy-" + version);
            File file = new File(directory, "databases/workouts.db");
            require(file.getParentFile().mkdirs(), "legacy fixture directory");
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                db.execSQL("CREATE TABLE actual (id INTEGER PRIMARY KEY,recorded_at INTEGER,exercise TEXT,"
                        + "weight TEXT,reps INTEGER,partial INTEGER" + (version >= 2 ? ",session_id INTEGER" : "") + ")");
                db.execSQL("INSERT INTO actual (recorded_at,exercise,weight,reps,partial) VALUES (?,?,'50',8,3)",
                        new Object[]{time(today), LIFT});
                if (version >= 2) {
                    db.execSQL("CREATE TABLE workout_session (id INTEGER PRIMARY KEY,kind TEXT,ended_at INTEGER,cardio_minutes INTEGER)");
                    db.execSQL("INSERT INTO workout_session VALUES (1,'cardio',?,40)", new Object[]{time(today)});
                }
                if (version >= 3) {
                    db.execSQL("CREATE TABLE daily_goal(day TEXT,kind TEXT,exercise TEXT,weight TEXT,"
                            + "reps INTEGER,sets INTEGER,minutes INTEGER" + (version >= 4 ? ",feedback TEXT,citations TEXT" : "")
                            + (version >= 5 ? ",revision INTEGER NOT NULL DEFAULT 0" : "") + ")");
                    db.execSQL("INSERT INTO daily_goal(day,kind,exercise,weight,reps,sets,minutes)"
                            + " VALUES (?,'weight',?,'50',8,2,0),(?,'cardio','',NULL,0,0,30)",
                            new Object[]{today.toString(), LIFT, today.toString()});
                }
                db.setVersion(version);
            }
            Context isolated = new ContextWrapper(app) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getDataDir() { return directory; }
            };
            Map<String, String> before = storage(directory);
            ExerciseRecordsRepository repo = new ExerciseRecordsRepository(isolated, new GoalAchievementRecords());
            GoalAchievement.Week week = GoalAchievement.calculate(repo.readGoalWindow(today, zone), today).week(monday);
            ExerciseRecordsData records = repo.read(today, zone);
            require(week.count() == (version >= 3 ? 2 : 0), "schema " + version + " goal count");
            require(records.exercise(LIFT).latestSession.size() == 1, "schema " + version + " actual set");
            if (version >= 3) {
                require(week.exercises().get(LIFT).equals(new GoalAchievement.Amount(1, 2)), "legacy weight");
                require(week.exercises().get(GoalAchievement.CARDIO).equals(new GoalAchievement.Amount(30, 30)), "legacy cardio");
                require(records.cardioProgress.days().get(today).achievement().excess() == 10, "legacy cardio excess");
            }
            require(before.equals(storage(directory)), "schema " + version + " contents changed");
        }
    }

    private void verifyArithmetic() throws Exception {
        LocalDate week = lastMonday;
        try (WorkoutStore store = fixture()) {
            goal(store, LIFT, week, 1);
            goal(store, LIFT, week.plusDays(4), 2);
            goal(store, LIFT, week.plusDays(4), 3);
            sets(store, LIFT, week, 1, false);
            sets(store, LIFT, week.plusDays(4), 1, false);
            goal(store, LIFT, week.minusWeeks(5), 1);
            sets(store, LIFT, week.minusWeeks(5), 1, false);
            goal(store, LIFT, week.minusWeeks(3), 1);
            goal(store, LIFT, week.minusWeeks(2), 1);
            sets(store, LIFT, week.minusWeeks(2), 1, false);
            goal(store, LIFT, week.minusWeeks(1), 1);
            sets(store, LIFT, week.minusWeeks(1), 1, false);
        }
        Map<String, String> before = storage(app.getDataDir());
        openHome(week.plusDays(6));
        tagText(home, "goal_achievement_average", "67%");
        tagText(home, "goal_achievement_amount", "목표 충족 2/4세트 · 50%");
        require(ui(() -> root(home).findViewWithTag("goal_achievement_state_MISSED") == null
                && root(home).findViewWithTag("goal_achievement_state_IN_PROGRESS") == null), "zero states hidden");
        tagText(home, "goal_achievement_previous", "지난주 100%");
        tagText(home, "goal_achievement_current", "이번 주 67% · 진행 중");
        View trend = tag(home, "goal_achievement_trend");
        String summary = ui(() -> trend.getContentDescription().toString());
        LocalDate displayDay = week.plusDays(6);
        require(summary.contains(ExerciseRecordsDates.format(week.minusWeeks(4), displayDay) + " 시작 주 목표 없음")
                && summary.contains(ExerciseRecordsDates.format(week.minusWeeks(3), displayDay) + " 시작 주 0%"), "gap versus zero");
        require(summary.contains(ExerciseRecordsDates.format(week.minusWeeks(2), displayDay)
                + " 시작 주 100%"), "two weeks ago also reached 100%");
        require(summary.split(", ").length == 12, "twelve weekly accessibility values");
        List<TrendProbe> probes = verifyTrendDrawing(trend);
        View card = id(home, R.id.home_goal_slot);
        for (TextView label : ui(() -> labels(card))) checkText(label);
        verifyBar(tag(home, "goal_achievement_bar"), 0.5);
        captureCard(card, trend, probes);
        require(before.equals(storage(app.getDataDir())), "dashboard modified populated storage");
        closeHome();
    }


    private void verifyRounding() throws Exception {
        try (WorkoutStore store = fixture()) {
            int[] targets = {2, 5, 8};
            for (int i = 0; i < targets.length; i++) {
                goal(store, LIFT, lastMonday.plusDays(i), targets[i]);
                sets(store, LIFT, lastMonday.plusDays(i), 1, false);
            }
        }
        openHome(lastMonday.plusDays(6));
        tagText(home, "goal_achievement_average", "28%");
        tagText(home, "goal_achievement_current", "이번 주 28% · 진행 중");
        closeHome();
        try (WorkoutStore store = fixture()) {
            goal(store, LIFT, lastMonday.minusWeeks(1), 5);
            sets(store, LIFT, lastMonday.minusWeeks(1), 4, false);
            goal(store, LIFT, lastMonday, 8);
            sets(store, LIFT, lastMonday, 7, false);
        }
        openHome(lastMonday.plusDays(6));
        tagText(home, "goal_achievement_previous", "지난주 80%");
        tagText(home, "goal_achievement_current", "이번 주 88% · 진행 중");
        matching(home, "지난주 대비 +8%p", false);
        closeHome();
        screenshots.add("Rounding: 28%, +8%p");
    }

    private void verifyGoalAvailability() throws Exception {
        try (WorkoutStore store = fixture()) {
            goal(store, LIFT, today, 3);
            sets(store, LIFT, today.minusWeeks(1), 1, false);
        }
        openHome(today);
        tagText(home, "goal_achievement_amount", "목표 충족 0/3세트 · 0%");
        openReport(LIFT);
        checkText(tagText(child, "records_week_goal", "목표 충족 0/3세트 · 0%"));
        closeChild();

        reportRepository = new ExerciseRecordsRepository(app, (snapshot, day) -> Map.of(LIFT,
                new ExerciseRecordsData.GoalProgress(null, Map.of(today.minusWeeks(1),
                        new ExerciseRecordsData.GoalDay(ExerciseRecordsData.Verdict.BELOW, Set.of())))));
        try {
            child = open(ExerciseRecordsActivity.evidenceIntent(app, LIFT, today, new long[0]));
            checkText(tagText(child, "records_week_goal", "목표를 채운 세트 수와 비율을 확인할 수 없어요."));
            checkText(matching(child, ExerciseRecordsDates.format(today.minusWeeks(1), today) + " · 미충족", true));
        } finally {
            reportRepository = null;
        }
        closeChild();
        closeHome();
        screenshots.add("#31: dates-only unavailable, supplied 0/3 sets at 0%");
    }

    private void verifyExcess() throws Exception {
        try (WorkoutStore store = fixture()) {
            goal(store, BENCH, lastMonday, 4);
            goal(store, BENCH, lastMonday.plusDays(2), 4);
            sets(store, BENCH, lastMonday, 5, true);
            sets(store, BENCH, lastMonday.plusDays(2), 3, false);
        }
        openHome(lastMonday.plusDays(6));
        tagText(home, "goal_achievement_amount", "목표 충족 7/8세트 · 88%");
        require(ui(() -> labels(home.findViewById(R.id.home_goal_slot)).stream()
                .noneMatch(label -> text(label).contains("+1세트"))), "excess leaked into exercise row");
        openReport(BENCH);
        TextView completed = matching(child, ExerciseRecordsDates.format(lastMonday, today) + " · 충족 +1세트 · 4/4세트", true);
        require(ui(() -> text(completed).contains("구간 반복 포함")), "partial-rep explanation");
        checkText(completed);
        checkText(matching(child, ExerciseRecordsDates.format(lastMonday.plusDays(2), today) + " · 부분 · 3/4세트", true));
        closeChild();
        closeHome();
    }

    private void verifyReport() throws Exception {
        try (WorkoutStore store = fixture()) {
            goal(store, LIFT, today, 9);
            sets(store, LIFT, today, 5, false);
            goal(store, LIFT, today.minusWeeks(1), 2);
            goal(store, BENCH, today, 1);
            sets(store, BENCH, today, 1, false);
        }
        Map<String, String> before = storage(app.getDataDir());
        openHome(today);
        tagText(home, "goal_achievement_average", "78%");
        checkText(tagText(home, "goal_achievement_amount", "목표 충족 5/9세트 · 56%"));
        View firstBar = tag(home, "goal_achievement_bar");
        View fullBar = await(home, window -> find(window, view -> view instanceof GoalAchievementCard.Bar && view != firstBar), "full bar");
        verifyBar(fullBar, 1);
        openReport(LIFT);
        checkText(tagText(child, "records_week_goal", "목표 충족 5/9세트 · 56%"));
        checkText(matching(child, ExerciseRecordsDates.format(today, today) + " · 진행 중 · 5/9세트", true));
        checkText(matching(child, ExerciseRecordsDates.format(today.minusWeeks(1), today) + " · 미수행 · 0/2세트", true));
        require(before.equals(storage(app.getDataDir())), "report modified populated storage");
        closeChild();
        closeHome();
    }

    private void verifyAccessibilityAndRotation() throws Exception {
        try (WorkoutStore store = fixture()) {
            for (int i = 0; i < 9; i++) {
                LocalDate date = lastMonday.plusDays(i / 2);
                String exercise = i % 2 == 0 ? LIFT : BENCH;
                goal(store, exercise, date, i < 4 ? 1 : 5);
                sets(store, exercise, date, i < 4 ? 1 : 3, false);
            }
            goal(store, LIFT, lastMonday.plusDays(6), 10);
            sets(store, LIFT, lastMonday.plusDays(6), 9, false);
        }
        openHome(lastMonday.plusDays(6));
        tagText(home, "goal_achievement_average", "79%");
        View overview = id(home, R.id.goal_achievement_overview);
        reveal(overview);
        String expected = "이번 주 목표 달성률 79%, 날짜·종목별 목표 10건의 평균, 완전 달성 4건, 부분 달성 5건, 진행 중 1건";
        require(ui(() -> {
            AccessibilityNodeInfo node = overview.createAccessibilityNodeInfo();
            return overview.isAttachedToWindow() && node.isVisibleToUser() && node.isScreenReaderFocusable()
                    && expected.contentEquals(node.getContentDescription());
        }), "attached TalkBack summary");
        List<DashboardHomeAccessibility.Stop> stops = new ArrayList<>(List.of(
                new DashboardHomeAccessibility.Stop(home.getString(R.string.home_record), true),
                new DashboardHomeAccessibility.Stop(home.getString(R.string.home_volume), false),
                new DashboardHomeAccessibility.Stop(expected, false)));
        stops.addAll(DashboardHomeAccessibility.tabs(app));
        DashboardHomeAccessibility.verify(getUiAutomation(), app, stops,
                "goal-achievement-order-" + theme + (large ? "-200" : "") + ".txt");
        reveal(id(home, R.id.home_exercise_reports_slot));
        require(ui(() -> ((DashboardHomeView) find(root(home), DashboardHomeView.class::isInstance)).getScrollY() > 0),
                "scroll position set before rotation");
        Activity original = home;
        Activity rotated = viaMonitor(DashboardActivity.class,
                () -> runOnMainSync(() -> original.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)));
        require(rotated != original, "dashboard recreated");
        home = rotated;
        tagText(home, "goal_achievement_average", "79%");
        id(home, R.id.home_exercise_reports_slot);
        waitForIdleSync();
        require(ui(() -> home.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                && ((DashboardHomeView) find(root(home), DashboardHomeView.class::isInstance)).getScrollY() > 0),
                "landscape recalculates goals and restores scroll");
    }

    private void verifyCoachingReturn() throws Exception {
        try (WorkoutStore store = fixture(); CoachingStore coaching = new CoachingStore(app)) {
            goal(store, LIFT, today, 1);
            sets(store, LIFT, today, 1, false);
            coaching.saveGoal(CoachingStore.GROWTH);
        }
        CoachSettings.save(app, CoachModels.Vendor.OPENAI, "synthetic-model", null, List.of(), false,
                "synthetic-test-key-0000");
        Map<String, String> before = storage(app.getDataDir());
        openHome(today);
        tagText(home, "goal_achievement_amount", "목표 달성 1/1세트 · 100%");
        require(before.equals(storage(app.getDataDir())) && providerCalls.get() == 0, "connected read wrote or called");
        CoachLink.providers = connection -> request -> {
            providerCalls.incrementAndGet();
            require(today.equals(request.day()) && LIFT.equals(request.exercise()) && request.todayTarget().sets() == 1,
                    "coaching request with stored target");
            return new DailyCoach.Response(request.id(), "합성 목표 변경", List.of(DailyGoals.totalRef(LIFT, today)),
                    new DailyCoach.Target(KG, 8, 2, 0));
        };
        child = viaMonitor(DailyCoachActivity.class, () -> runOnMainSync(() ->
                home.startActivity(new Intent(home, DailyCoachActivity.class).putExtra("exercise", LIFT))));
        tap(tag(child, "daily_suggest_0"));
        tap(tag(child, "daily_apply"));
        matching(child, child.getString(R.string.daily_coach_applied), false);
        closeChild();
        tagText(home, "goal_achievement_amount", "목표 충족 1/2세트 · 50%");
        require(providerCalls.get() == 1, "one injected coaching call");
    }

    private WorkoutStore fixture() {
        WorkoutStore store = new WorkoutStore(app);
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("DELETE FROM daily_goal");
        db.execSQL("DELETE FROM actual");
        for (String exercise : List.of(LIFT, BENCH)) {
            try (Cursor existing = db.rawQuery("SELECT 1 FROM exercise WHERE name = ?", new String[]{exercise})) {
                if (!existing.moveToFirst()) store.configure(exercise, KG, 8);
            }
        }
        return store;
    }

    private void goal(WorkoutStore store, String exercise, LocalDate date, int target) {
        new DailyGoals(store).save(exercise, date, new DailyCoach.Target(KG, 8, target, 0));
    }

    private void sets(WorkoutStore store, String exercise, LocalDate date, int count, boolean partial) {
        for (int i = 0; i < count; i++) store.getWritableDatabase().execSQL(
                "INSERT INTO actual(exercise,weight,reps,partial,recorded_at) VALUES (?,'50',8,?,?)",
                new Object[]{exercise, partial && i == 0 ? 3 : 0, time(date) + i});
    }

    private long time(LocalDate date) { return date.atStartOfDay(zone).toInstant().toEpochMilli(); }

    private static Map<String, String> storage(File data) throws Exception {
        Map<String, String> files = new TreeMap<>();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String name : List.of("databases", "shared_prefs")) {
            Path directory = data.toPath().resolve(name);
            if (!Files.exists(directory)) continue;
            try (Stream<Path> paths = Files.walk(directory)) {
                for (Path path : paths.toArray(Path[]::new)) {
                    files.put(data.toPath().relativize(path).toString(), Files.isDirectory(path) ? "directory"
                            : Base64.getEncoder().encodeToString(digest.digest(Files.readAllBytes(path))));
                }
            }
        }
        return files;
    }

    private void openHome(LocalDate date) throws Exception {
        clock.set(date.atTime(12, 0).atZone(zone));
        home = open(new Intent(app, DashboardActivity.class));
        id(home, R.id.home_exercise_reports_slot);
        ui(() -> {
            HomeFolds.open((DashboardActivity) home);
            return null;
        });
    }

    private void openReport(String exercise) throws Exception {
        View entry = id(home, R.id.home_exercise_reports_slot);
        child = viaMonitor(ExerciseRecordsActivity.class, () -> tap(entry));
        View option = await(child, window -> find(window, view -> "records_exercise".equals(view.getTag())
                && text(view).startsWith(exercise + "\n")), exercise);
        tap(option);
        tag(child, "records_report");
    }

    private interface Action { void run() throws Exception; }

    private Activity viaMonitor(Class<? extends Activity> type, Action action) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            action.run();
            Activity activity = waitForMonitorWithTimeout(monitor, 8000);
            require(activity != null, "opened " + type.getSimpleName());
            return activity;
        } finally {
            removeMonitor(monitor);
        }
    }

    private Activity open(Intent intent) {
        Activity activity = startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        return activity;
    }

    private void closeHome() {
        runOnMainSync(home::finish);
        waitForIdleSync();
        home = null;
    }

    private void closeChild() {
        runOnMainSync(child::finish);
        waitForIdleSync();
        child = null;
    }


    private TextView matching(Activity activity, String value, boolean prefix) throws Exception {
        return (TextView) await(activity, root -> find(root, view -> view instanceof TextView
                && (prefix ? text(view).startsWith(value) : text(view).equals(value))), value);
    }

    private TextView tagText(Activity activity, String tag, String value) throws Exception {
        return (TextView) await(activity, root -> find(root,
                view -> tag.equals(view.getTag()) && text(view).equals(value)), tag + " " + value);
    }

    private View id(Activity activity, int id) throws Exception {
        return await(activity, root -> root.findViewById(id), "view " + id);
    }

    private View tag(Activity activity, String tag) throws Exception {
        return await(activity, root -> root.findViewWithTag(tag), tag);
    }

    private View await(Activity activity, Function<View, View> locate, String name) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 8000;
        do {
            waitForIdleSync();
            View view = ui(() -> locate.apply(root(activity)));
            if (view != null && ui(() -> view.isLaidOut() && !view.isLayoutRequested()
                    && view.getHeight() > 0 && view.isShown())) return view;
            SystemClock.sleep(30);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("missing view " + name);
    }

    private static View root(Activity activity) { return activity.getWindow().getDecorView(); }

    private static View find(View view, Predicate<View> test) {
        if (test.test(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = find(group.getChildAt(i), test);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static List<TextView> labels(View view) {
        List<TextView> result = new ArrayList<>();
        if (view instanceof TextView label) result.add(label);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(labels(group.getChildAt(i)));
        }
        return result;
    }

    private <T> T ui(Callable<T> call) throws Exception {
        FutureTask<T> task = new FutureTask<>(call);
        runOnMainSync(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private void reveal(View view) {
        waitForIdleSync();
        runOnMainSync(() -> {
            int[] location = new int[2];
            for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
                if (!(parent instanceof ScrollView scroll)) continue;
                // ScrollView's rectangle request can leave a child under its system-bar padding.
                scroll.getLocationOnScreen(location);
                int top = location[1] + scroll.getPaddingTop();
                int bottom = location[1] + scroll.getHeight() - scroll.getPaddingBottom();
                int lastFullyVisibleTop = Math.max(top, bottom - view.getHeight());
                view.getLocationOnScreen(location);
                int targetTop = Math.max(top, Math.min(location[1], lastFullyVisibleTop));
                scroll.scrollBy(0, location[1] - targetTop);
            }
        });
        waitForIdleSync();
    }

    private static boolean fullyVisible(View view) {
        Rect rect = new Rect();
        return view.getLocalVisibleRect(rect) && rect.left == 0 && rect.top == 0
                && rect.right == view.getWidth() && rect.bottom == view.getHeight();
    }

    private void checkText(TextView label) throws Exception {
        reveal(label);
        ui(() -> {
            Layout layout = label.getLayout();
            int lines = layout.getLineCount();
            require(lines > 0 && layout.getLineEnd(lines - 1) == label.getText().length()
                    && label.getHeight() >= layout.getHeight() && fullyVisible(label), "complete text: " + text(label));
            for (int i = 0; i < lines; i++) require(layout.getEllipsisCount(i) == 0, "ellipsized: " + text(label));
            int background = label instanceof android.widget.Button ? R.color.action_secondary : R.color.surface;
            require(contrast(label.getCurrentTextColor(), label.getContext().getColor(background)) >= 4.5, "text contrast");
            return null;
        });
    }

    private void tap(View target) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 8000;
        int[] xy;
        do {
            reveal(target);
            xy = ui(() -> {
                if (!target.hasWindowFocus() || target.isLayoutRequested() || !target.isEnabled()
                        || !fullyVisible(target)) return null;
                int touch = Foundation.size(target.getContext(), R.dimen.touch);
                require(target.getHeight() >= touch && target.getWidth() >= touch, "48dp tap target");
                int[] location = new int[2];
                target.getLocationOnScreen(location);
                return new int[]{location[0] + target.getWidth() / 2, location[1] + target.getHeight() / 2};
            });
            if (xy != null) break;
            SystemClock.sleep(30);
        } while (SystemClock.uptimeMillis() < deadline);
        require(xy != null, "tap target fully visible and enabled in focused window: " + target.getTag());
        injectTouch(new Point(xy[0], xy[1]), MotionEvent.ACTION_UP);
        waitForIdleSync();
    }

    private void injectTouch(Point position, int endAction) {
        long now = SystemClock.uptimeMillis();
        for (int code : new int[]{MotionEvent.ACTION_DOWN, endAction}) {
            MotionEvent event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), code, position.x, position.y, 0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try { require(getUiAutomation().injectInputEvent(event, true), "touch injection for action " + code); }
            finally { event.recycle(); }
        }
    }

    private void verifyBar(View view, double ratio) throws Exception {
        ui(() -> {
            int fill = view.getContext().getColor(R.color.goal_achievement_current);
            int track = view.getContext().getColor(R.color.control_track);
            require(contrast(fill, track) >= 3 && contrast(fill, view.getContext().getColor(R.color.surface)) >= 3,
                    "bar fill contrast");
            ChartDrawing drawing = new ChartDrawing();
            view.draw(drawing);
            require(drawing.bars.size() == 2, "track and fill drawn");
            ColoredRect trackRect = drawing.bars.get(0);
            ColoredRect fillRect = drawing.bars.get(1);
            RectF bounds = trackRect.bounds();
            require(trackRect.color() == track && bounds.left == 0 && bounds.right == view.getWidth()
                    && bounds.top >= 0 && bounds.bottom <= view.getHeight() && bounds.height() > 0,
                    "track spans the chart");
            require(fillRect.color() == fill && fillRect.bounds().equals(
                    new RectF(bounds.left, bounds.top, (float) (bounds.width() * ratio), bounds.bottom)),
                    "colored end matches ratio and leaves the remaining track visible");
            return null;
        });
    }

    private List<TrendProbe> verifyTrendDrawing(View trend) throws Exception {
        return ui(() -> {
            Context context = trend.getContext();
            int past = context.getColor(R.color.goal_achievement_past);
            require(contrast(past, context.getColor(R.color.surface)) >= 3, "historical line contrast");
            ChartDrawing drawing = new ChartDrawing();
            trend.draw(drawing);
            int grid = context.getColor(R.color.chart_grid);
            List<DrawnLine> gridLines = drawing.lines.stream().filter(line -> line.color() == grid).toList();
            // The Epic allows at most one reference line. The floor is the 0% reference.
            require(gridLines.size() == 1, "only the 0% reference line is drawn");
            DrawnLine floor = gridLines.get(0);
            require(drawing.points.size() == 5, "only the five weeks with goals have points");
            DrawnPoint first = drawing.points.get(0);
            DrawnPoint zero = drawing.points.get(1);
            DrawnPoint twoWeeksAgo = drawing.points.get(2);
            DrawnPoint previous = drawing.points.get(3);
            DrawnPoint current = drawing.points.get(4);

            // In the fixture, the first point precedes the zero week by two weeks.
            float weekWidth = current.x() - previous.x();
            require(weekWidth > 0 && Math.abs(previous.x() - twoWeeksAgo.x() - weekWidth) < 0.01f
                    && Math.abs(twoWeeksAgo.x() - zero.x() - weekWidth) < 0.01f
                    && Math.abs(zero.x() - first.x() - 2 * weekWidth) < 0.01f, "one missing week between points");
            require(zero.color() == past && zero.radius() > 0 && zero.y() == floor.startY()
                    && zero.y() == floor.endY() && zero.y() + zero.radius() <= trend.getHeight()
                    && zero.x() > floor.startX() && zero.x() < floor.endX(), "zero-value point at chart floor");
            List<DrawnLine> segments = drawing.lines.stream().filter(line -> line.color() != grid).toList();
            require(segments.equals(List.of(new DrawnLine(zero, twoWeeksAgo, past),
                    new DrawnLine(twoWeeksAgo, previous, past), new DrawnLine(previous, current, past))),
                    "only adjacent weeks connect, leaving a break at the no-goal week");
            require(twoWeeksAgo.y() == previous.y() && previous.y() == first.y()
                    && previous.y() < current.y(), "adjacent 100% weeks share the top of the plot");
            require(drawing.bars.isEmpty(), "trend draws no opaque label backgrounds");
            require(drawing.labels.size() == 2, "the two endpoint values are drawn");
            DrawnLabel priorLabel = drawing.labels.get(0);
            DrawnLabel currentLabel = drawing.labels.get(1);
            require(priorLabel.text().equals("100%") && priorLabel.bounds().top >= 0
                    && priorLabel.bounds().bottom < previous.y() - previous.radius(),
                    "previous value clears the entire plot");
            require(currentLabel.text().equals("67%") && currentLabel.bounds().right <= trend.getWidth() + 0.01f
                    && currentLabel.bounds().left > current.x() + current.radius(),
                    "current value clears the plot and fits the reserved margin");
            return List.of(
                    new TrendProbe("two weeks ago 100%", twoWeeksAgo.x(), twoWeeksAgo.y(), past),
                    new TrendProbe("last week 100%", previous.x(), previous.y(), past),
                    new TrendProbe("100% connecting line", (twoWeeksAgo.x() + previous.x()) / 2, previous.y(), past),
                    new TrendProbe("no-goal gap", (first.x() + zero.x()) / 2, (first.y() + zero.y()) / 2,
                            context.getColor(R.color.surface)));
        });
    }

    private record DrawnPoint(float x, float y, float radius, int color) {}

    private record DrawnLine(float startX, float startY, float endX, float endY, int color) {
        DrawnLine(DrawnPoint start, DrawnPoint end, int color) {
            this(start.x(), start.y(), end.x(), end.y(), color);
        }
    }

    private record ColoredRect(RectF bounds, int color) {}
    private record DrawnLabel(String text, RectF bounds) {}
    private record TrendProbe(String name, float x, float y, int color) {}

    // Observe the renderer's commands. The composed screen is captured separately for visual review.
    private static final class ChartDrawing extends Canvas {
        final List<DrawnPoint> points = new ArrayList<>();
        final List<DrawnLine> lines = new ArrayList<>();
        final List<ColoredRect> bars = new ArrayList<>();
        final List<DrawnLabel> labels = new ArrayList<>();

        @Override public void drawText(String text, float x, float y, Paint paint) {
            labels.add(new DrawnLabel(text, new RectF(x, y + paint.ascent(),
                    x + paint.measureText(text), y + paint.descent())));
        }

        @Override public void drawCircle(float x, float y, float radius, Paint paint) {
            points.add(new DrawnPoint(x, y, radius, paint.getColor()));
        }

        @Override public void drawLine(float startX, float startY, float endX, float endY, Paint paint) {
            lines.add(new DrawnLine(startX, startY, endX, endY, paint.getColor()));
        }

        @Override public void drawRect(float left, float top, float right, float bottom, Paint paint) {
            bars.add(new ColoredRect(new RectF(left, top, right, bottom), paint.getColor()));
        }
    }

    private static double contrast(int first, int second) {
        double a = Color.luminance(first), b = Color.luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private void captureCard(View card, View trend, List<TrendProbe> probes) throws Exception {
        reveal(card);
        if (ui(() -> fullyVisible(card))) {
            capture("card", card, trend, probes);
        } else {
            require(large, "default-sized card must fit in the viewport");
            View overview = id(home, R.id.goal_achievement_overview);
            reveal(overview);
            require(ui(() -> fullyVisible(overview)), "overview visible before capture");
            capture("card-top", overview, trend, List.of());
            reveal(trend);
            require(ui(() -> fullyVisible(trend)), "trend visible before capture");
            capture("card-trend", trend, trend, probes);
        }
    }

    @android.annotation.TargetApi(29)
    private void capture(String section, View anchor, View trend, List<TrendProbe> probes) throws Exception {
        View decor = await(home, window -> window.hasWindowFocus() ? window : null, "focused screenshot window");
        Point sample = ui(() -> {
            View dashboard = find(decor, DashboardHomeView.class::isInstance);
            int[] location = new int[2];
            dashboard.getLocationOnScreen(location);
            int gutter = location[0] + dashboard.getPaddingLeft() + Foundation.size(home, R.dimen.page_margin) / 2;
            anchor.getLocationOnScreen(location);
            return new Point(gutter, location[1] + anchor.getHeight() / 2);
        });

        // A canceled touch on the bare canvas dismisses Android's keyboard focus highlight.
        injectTouch(sample, MotionEvent.ACTION_CANCEL);
        UiAutomation automation = getUiAutomation();
        automation.waitForIdle(200, 8000);
        CompletableFuture<Void> frame = new CompletableFuture<>();
        ui(() -> {
            require(decor.hasWindowFocus() && decor.isInTouchMode() && fullyVisible(anchor),
                    "focused dashboard in touch mode with the capture section visible");
            decor.getViewTreeObserver().registerFrameCommitCallback(() -> frame.complete(null));
            decor.invalidate();
            return null;
        });
        frame.get(10, TimeUnit.SECONDS);

        Bitmap image = automation.takeScreenshot();
        require(image != null, "composed screenshot capture");
        try {
            require(sample.x >= 0 && sample.x < image.getWidth() && sample.y >= 0 && sample.y < image.getHeight(),
                    "canvas sample lies on the captured display");
            int expected = home.getColor(R.color.canvas);
            int actual = image.getPixel(sample.x, sample.y);
            String pixel = String.format(Locale.ROOT, "canvas (%d,%d) ARGB #%08X expected #%08X",
                    sample.x, sample.y, actual, expected);
            require(actual == expected, section + ": " + pixel);
            File folder = new File(app.getCacheDir(), "goal-achievement");
            require(folder.isDirectory() || folder.mkdirs(), "screenshot folder");
            String filename = section + "-" + theme + (large ? "-200" : "") + ".png";
            try (FileOutputStream file = new FileOutputStream(new File(folder, filename))) {
                require(image.compress(Bitmap.CompressFormat.PNG, 100, file), "write screenshot");
            }
            screenshots.add("cache/goal-achievement/" + filename + " " + pixel);
            if (!probes.isEmpty()) verifyTrendPixels(image, trend, probes);
        } finally { image.recycle(); }
    }

    private void verifyTrendPixels(Bitmap image, View trend, List<TrendProbe> probes) throws Exception {
        int[] location = ui(() -> {
            require(fullyVisible(trend), "trend fully visible for pixel checks");
            int[] position = new int[2];
            trend.getLocationOnScreen(position);
            return position;
        });
        for (TrendProbe probe : probes) {
            int x = location[0] + (int) probe.x();
            int y = location[1] + (int) probe.y();
            int color = image.getPixel(x, y);
            String observed = String.format(Locale.ROOT, "%s plot (%.2f,%.2f) PNG (%d,%d) #%08X expected #%08X",
                    probe.name(), probe.x(), probe.y(), x, y, color, probe.color());
            require(color == probe.color(), observed);
            screenshots.add(observed);
        }
    }

    private static String text(View view) { return ((TextView) view).getText().toString(); }

    private static void require(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
