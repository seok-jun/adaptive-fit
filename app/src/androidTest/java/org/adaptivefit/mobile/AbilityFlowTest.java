package org.adaptivefit.mobile;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/** API 36. Start each invocation with cleared target data and the requested theme and font scale. */
@TargetApi(36)
public final class AbilityFlowTest extends Instrumentation {
    private static final String CONFIGURED = "합성 운동 머신";
    private static final String PREFIX = "ability_";
    private final AtomicInteger providerRequests = new AtomicInteger();
    private Context app;
    private volatile Activity resumed;
    private volatile AbilityActivity ability;
    private volatile Clock openingClock;
    private String theme;
    private boolean large;
    private boolean changedTheme;
    private String exercise;
    private LocalDate today;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        theme = arguments.getString("theme", "light");
        large = "large".equals(arguments.getString("font"));
        start();
    }

    @Override public void callActivityOnResume(Activity activity) {
        super.callActivityOnResume(activity);
        resumed = activity;
        if (activity instanceof AbilityActivity screen) ability = screen;
    }

    @Override public Activity newActivity(ClassLoader loader, String className, Intent intent)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        Activity activity = super.newActivity(loader, className, intent);
        Clock clock = openingClock;
        if (activity instanceof AbilityActivity screen && clock != null) screen.setClock(clock);
        return activity;
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int result = Activity.RESULT_CANCELED;
        CoachHttp.Connector previous = CoachHttp.connector;
        try {
            app = getTargetContext();
            check(Build.VERSION.SDK_INT >= 36, "API 36 device");
            check("light".equals(theme) || "dark".equals(theme), "theme argument");
            Configuration configuration = app.getResources().getConfiguration();
            check(dark(configuration) == "dark".equals(theme), "configured device theme");
            check(Math.abs(configuration.fontScale - (large ? 2f : 1f)) < .01f, "configured font scale");
            today = LocalDate.now();
            exercise = app.getResources().getStringArray(R.array.exercises)[0];
            CoachHttp.connector = url -> {
                providerRequests.incrementAndGet();
                return new FakeHttp.Exchange(url, exchange -> FakeHttp.Answer.status(503, "{}"), null);
            };
            verifyFreshInstall();
            CoachSettings.save(app, CoachModels.Vendor.OPENAI, "ability-fixture", null,
                    List.of(), false, "synthetic-ability-credential");
            check(CoachSettings.generation(app) != null, "synthetic provider connection is active");
            verifyWorkoutSchemas();
            List<String> coachingBefore = coachingPayloads();
            Map<String, String> external = externalStores();
            verifyWrites();
            verifyRecreation();
            verifyScreensAndAccessibility();
            verifyExistingRead();
            verifyBoundaryEdit();
            verifyWeekRollover();
            check(external.equals(externalStores()), "ability writes touched unrelated stores");
            check(coachingBefore.equals(coachingPayloads()), "ability values changed a provider payload");
            verifyCatalogVisibility();
            check(providerRequests.get() == 0, "opening, editing, or saving ability called a provider");
            report.putString("stream", "PASS ability navigation, validation, boundary edit, current values and history, "
                    + "v1-v5 read-only snapshots, weekly estimate rollover, zero provider requests, rotation, night mode, "
                    + "contrast, accessibility, and v6 hidden catalog with preserved ability history. Screenshots in cache/ability/.\n");
            result = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + Log.getStackTraceString(failure));
        } finally {
            try {
                if (changedTheme) setTheme("dark".equals(theme));
            } catch (Exception failure) {
                report.putString("stream", "FAIL restoring device theme: " + Log.getStackTraceString(failure));
                result = Activity.RESULT_CANCELED;
            }
            CoachHttp.connector = previous;
        }
        finish(result, report);
    }

    private void verifyFreshInstall() throws Exception {
        Map<String, String> before = fingerprint();
        check(before.values().stream().allMatch("<directory>"::equals), "run after clearing target data");
        startActivitySync(new Intent(app, MyPageActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        MyPageActivity my = await(() -> resumed instanceof MyPageActivity screen && screen.hasWindowFocus()
                ? screen : null, "my page window");
        View row = my.findViewById(R.id.my_ability);
        tap(row);
        await(() -> ability != null && ability.hasWindowFocus() ? ability : null, "ability entered from My page");
        check(ui(() -> ability.findViewById(R.id.top_level_tabs) == null), "ability is a child screen");
        for (String name : app.getResources().getStringArray(R.array.exercises)) {
            complete("exercise:" + name, name);
        }
        tap(view("exercise:" + exercise));
        complete("empty:working", app.getString(R.string.ability_empty));
        complete("estimate", app.getString(R.string.ability_no_estimate));
        tap(view("edit:working"));
        setFields("60.5", "0");
        tap(view("save"));
        complete("error", app.getString(R.string.ability_invalid_reps));
        check(before.equals(fingerprint()), "invalid first save changed the stores");
        tap(view("cancel"));
        tap(view("cardio"));
        complete("empty:time", app.getString(R.string.ability_empty));
        complete("empty:distance", app.getString(R.string.ability_empty));
        check(before.equals(fingerprint()), "fresh read or cancel changed files");
        check(providerRequests.get() == 0, "fresh navigation sent a request");
        closeAbility();
    }

    private void verifyWorkoutSchemas() throws Exception {
        for (int version = 1; version <= 5; version++) {
            seedWorkoutSchema(version);
            Map<String, String> before = fingerprint();
            openAbility();
            complete("exercise:" + CONFIGURED, CONFIGURED);
            check(ui(() -> countTag(ability.getWindow().getDecorView(), PREFIX + "exercise:" + exercise) == 1),
                    "built-in and configured names are deduplicated");
            tap(view("exercise:" + CONFIGURED));
            complete("estimate", app.getString(R.string.ability_no_estimate));
            tap(view("back"));
            tap(view("exercise:" + exercise));
            complete("estimate", "추정 1RM 80 kg");
            tap(view("cardio"));
            complete("estimate", version == 1 ? app.getString(R.string.ability_no_estimate)
                    : "이번 주 실제 세션 평균 18분");
            check(before.equals(fingerprint()), "schema " + version + " changed during read");
            check(providerRequests.get() == 0, "legacy lookup sent a request");
            if (version < 5) closeAbility();
        }
    }

    private void verifyCatalogVisibility() throws Exception {
        try (SQLiteDatabase fixture = SQLiteDatabase.openDatabase(app.getDatabasePath("workouts.db").getPath(),
                null, SQLiteDatabase.OPEN_READWRITE)) {
            fixture.execSQL("CREATE TABLE exercise_catalog(name TEXT PRIMARY KEY)");
            try {
                openAbility();
                complete("exercise:" + exercise, exercise);
                complete("exercise:" + CONFIGURED, CONFIGURED);
                closeAbility();
            } finally {
                fixture.execSQL("DROP TABLE exercise_catalog");
            }
        }
        AbilityEntry.Metric metric = AbilityEntry.Metric.WORKING;
        AbilityStore.append(app, AbilityEntry.parse(metric, CONFIGURED, "41.5", "8", today),
                "ability-catalog-visibility");
        List<AbilityEntry> defaultValues = AbilityStore.read(app).entries(metric, exercise);
        List<AbilityEntry> configuredValues = AbilityStore.read(app).entries(metric, CONFIGURED);
        check(!defaultValues.isEmpty() && !configuredValues.isEmpty(), "requires saved ability values for both subjects");
        try (WorkoutStore workouts = new WorkoutStore(app)) {
            check(workouts.getWritableDatabase().getVersion() == 6, "visibility fixture schema");
            workouts.setExerciseHidden(exercise, true);
            workouts.setExerciseHidden(CONFIGURED, true);
            openAbility();
            check(ui(() -> find("exercise:" + exercise) == null && find("exercise:" + CONFIGURED) == null),
                    "hidden built-in and configured exercise must leave the ability list");
            complete("exercise:" + app.getResources().getStringArray(R.array.exercises)[1],
                    app.getResources().getStringArray(R.array.exercises)[1]);
            check(defaultValues.equals(AbilityStore.read(app).entries(metric, exercise))
                    && configuredValues.equals(AbilityStore.read(app).entries(metric, CONFIGURED)),
                    "hiding or opening ability changed saved values");
            closeAbility();
            workouts.setExerciseHidden(exercise, false);
            workouts.setExerciseHidden(CONFIGURED, false);
        }
        openAbility();
        complete("exercise:" + exercise, exercise);
        tap(view("exercise:" + CONFIGURED));
        complete("latest:working", "41.5 kg × 8회");
        closeAbility();
    }

    private void verifyWrites() throws Exception {
        tap(view("weights"));
        tap(view("exercise:" + exercise));
        check(!app.getDatabasePath("ability.db").exists(), "viewing data created ability.db");
        edit("working", "67.25", "9");
        check(app.getDatabasePath("ability.db").isFile(), "first save created ability.db");
        complete("latest:working", "67.25 kg × 9회");
        String date = app.getString(R.string.ability_date, ExerciseRecordsDates.format(today, today));
        complete("date:working", date);
        tap(view("edit:working"));
        assertFields("67.25", "9");
        setFields("68.5", "8");
        verifySaveFailure();
        tap(view("save"));
        complete("latest:working", "68.5 kg × 8회");
        tap(view("history:working"));
        completeHistory("working", "67.25 kg × 9회", date);

        String oldKey = "ability-flow-prior-max";
        LocalDate oldDate = LocalDate.of(today.getYear() - 1, 11, 30);
        AbilityEntry earlier = AbilityEntry.parse(AbilityEntry.Metric.MAXIMUM, exercise, "95", "", oldDate);
        AbilityStore.append(app, earlier, oldKey);
        AbilityStore.append(app, earlier, oldKey);
        closeAbility();
        openAbility();
        tap(view("exercise:" + exercise));
        complete("latest:maximum", "95 kg × 1회");
        String previousDate = app.getString(R.string.ability_date,
                ExerciseRecordsDates.format(oldDate, today));
        complete("date:maximum", previousDate);
        check(ui(() -> find("history:maximum") == null), "same save request created duplicate history");
        tap(view("edit:maximum"));
        assertFields("95", null);
        Map<String, String> before = fingerprint();
        setFields("", null);
        tap(view("save"));
        complete("error", app.getString(R.string.ability_invalid_kg));
        check(before.equals(fingerprint()), "invalid maximum changed stores");
        setFields("101.25", null);
        tap(view("save"));
        complete("latest:maximum", "101.25 kg × 1회");
        tap(view("history:maximum"));
        completeHistory("maximum", "95 kg × 1회", previousDate);
        complete("estimate", "추정 1RM 80 kg");

        tap(view("back"));
        tap(view("exercise:" + CONFIGURED));
        complete("empty:working", app.getString(R.string.ability_empty));
        complete("empty:maximum", app.getString(R.string.ability_empty));
        tap(view("cardio"));
        invalid("time", "0", R.string.ability_invalid_min);
        edit("time", "25", null);
        complete("latest:time", "25분");
        complete("empty:distance", app.getString(R.string.ability_empty));
        edit("time", "30", null);
        complete("latest:time", "30분");
        tap(view("history:time"));
        completeHistory("time", "25분", date);
        invalid("distance", "0", R.string.ability_invalid_km);
        edit("distance", "4.75", null);
        complete("latest:distance", "4.75 km");
        edit("distance", "5", null);
        complete("latest:distance", "5 km");
        tap(view("history:distance"));
        completeHistory("distance", "4.75 km", date);
        complete("estimate", "이번 주 실제 세션 평균 18분");
        check(abilityCount() == 8, "one appended row per save history entry");
    }

    private void verifySaveFailure() throws Exception {
        int before = abilityCount();
        String path = app.getDatabasePath("ability.db").getPath();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TRIGGER ability_test_reject_save BEFORE INSERT ON ability_entry "
                    + "BEGIN SELECT RAISE(ABORT, 'synthetic save failure'); END");
            try {
                tap(view("save"));
                complete("error", app.getString(R.string.ability_save_failed));
                assertFields("68.5", "8");
            } finally {
                db.execSQL("DROP TRIGGER ability_test_reject_save");
            }
        }
        check(abilityCount() == before, "failed save appended history");
    }

    private void verifyRecreation() throws Exception {
        tap(view("weights"));
        tap(view("exercise:" + exercise));
        tap(view("history:working"));
        tap(view("edit:working"));
        setFields("69.75", "11");
        Map<String, String> before = fingerprint();

        AbilityActivity old = ability;
        int orientation = ui(() -> old.getResources().getConfiguration().orientation);
        runOnMainSync(() -> old.setRequestedOrientation(orientation == Configuration.ORIENTATION_PORTRAIT
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        await(() -> ability != old && ability.hasWindowFocus() && find("first") != null
                && ability.getResources().getConfiguration().orientation != orientation ? ability : null,
                "rotation recreated ability editor");
        assertFields("69.75", "11");
        AbilityActivity rotated = ability;
        runOnMainSync(() -> rotated.setRequestedOrientation(orientation == Configuration.ORIENTATION_PORTRAIT
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(() -> ability != rotated && ability.hasWindowFocus() && find("first") != null
                && ability.getResources().getConfiguration().orientation == orientation ? ability : null,
                "restored original orientation");

        AbilityActivity beforeTheme = ability;
        boolean originalDark = "dark".equals(theme);
        changedTheme = true;
        setTheme(!originalDark);
        awaitRecreation(beforeTheme, !originalDark);
        assertFields("69.75", "11");
        verifyContrast();
        AbilityActivity otherTheme = ability;
        setTheme(originalDark);
        awaitRecreation(otherTheme, originalDark);
        changedTheme = false;
        assertFields("69.75", "11");
        complete("subject", exercise);
        complete("editor_title", app.getString(R.string.ability_working));
        assertInputLabel("first", R.string.ability_input_kg);
        assertInputLabel("second", R.string.ability_input_reps);
        screenshot("editor", "editor");
        tap(view("cancel"));
        completeHistory("working", "67.25 kg × 9회",
                app.getString(R.string.ability_date, ExerciseRecordsDates.format(today, today)));
        check(before.equals(fingerprint()), "rotation, theme change, or cancel persisted the draft");
    }

    private void verifyScreensAndAccessibility() throws Exception {
        verifyContrast();
        View weights = view("weights");
        View cardio = view("cardio");
        reveal((View) weights.getParent());
        String weightsName = app.getString(R.string.ability_weights);
        String cardioName = app.getString(R.string.ability_cardio);
        ui(() -> {
            buttonNode(weights, weightsName, true);
            buttonNode(cardio, cardioName, false);
            check(!Rect.intersects(fullBounds(weights), fullBounds(cardio)), "tab targets overlap");
            check(fullBounds(weights).left < fullBounds(cardio).left, "tab visual order");
            return null;
        });
        assertWindowTraversal(weightsName, cardioName);
        screenshot("card:working", "working");
        View edit = view("edit:working");
        View history = view("history:working");
        String metric = app.getString(R.string.ability_working);
        String editName = app.getString(R.string.ability_edit_named, metric);
        String historyName = app.getString(R.string.ability_hide_history_named, metric);
        ui(() -> {
            buttonNode(edit, editName, false);
            buttonNode(history, historyName, false);
            check(fullBounds(edit).bottom <= fullBounds(history).top, "edit and history targets overlap or are out of order");
            TextView heading = (TextView) find("metric:working");
            AccessibilityNodeInfo node = heading.createAccessibilityNodeInfo();
            check(node.isVisibleToUser() && node.isHeading() && metric.contentEquals(node.getText()),
                    "metric accessibility heading");
            return null;
        });
        assertWindowTraversal(editName, historyName);
        screenshot("card:maximum", "maximum");
        screenshot("estimates", "estimate");
        tap(cardio);
        screenshot("card:time", "time");
        screenshot("card:distance", "distance");
        screenshot("estimates", "cardio-reference");
    }

    private void verifyExistingRead() throws Exception {
        Map<String, String> before = fingerprint();
        closeAbility();
        openAbility();
        tap(view("exercise:" + exercise));
        complete("latest:working", "68.5 kg × 8회");
        complete("latest:maximum", "101.25 kg × 1회");
        tap(view("cardio"));
        complete("latest:time", "30분");
        complete("latest:distance", "5 km");
        check(before.equals(fingerprint()), "reopening populated ability changed files");
        closeAbility();
    }

    private void verifyBoundaryEdit() throws Exception {
        openAbility();
        tap(view("exercise:" + CONFIGURED));
        String input = "." + "1".repeat(31);
        String normalized = "0" + input;
        edit("working", input, "8");
        complete("latest:working", normalized + " kg × 8회");
        tap(view("edit:working"));
        assertFields(normalized, "8");
        EditText repetitions = (EditText) view("second");
        runOnMainSync(() -> repetitions.setText("9"));
        tap(view("save"));
        complete("latest:working", normalized + " kg × 9회");
        List<AbilityEntry> entries = AbilityStore.read(app).entries(AbilityEntry.Metric.WORKING, CONFIGURED);
        check(entries.equals(List.of(
                new AbilityEntry(AbilityEntry.Metric.WORKING, CONFIGURED, normalized, 9, today),
                new AbilityEntry(AbilityEntry.Metric.WORKING, CONFIGURED, normalized, 8, today))),
                "boundary weight remains identical in the latest record and history");
        closeAbility();
    }

    private void verifyWeekRollover() throws Exception {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate monday = DashboardDateRange.week(today, zone).end();
        openingClock = Clock.fixed(monday.minusDays(1).atTime(23, 59).atZone(zone).toInstant(), zone);
        try {
            openAbility();
        } finally {
            openingClock = null;
        }
        tap(view("cardio"));
        complete("estimate", "이번 주 실제 세션 평균 18분");
        AbilityActivity screen = ability;
        runOnMainSync(() -> screen.startActivity(new Intent(screen, MyPageActivity.class)));
        MyPageActivity cover = await(() -> resumed instanceof MyPageActivity my && my.hasWindowFocus() ? my : null,
                "another activity covers the Sunday ability screen");
        runOnMainSync(() -> {
            screen.setClock(Clock.fixed(monday.atTime(0, 1).atZone(zone).toInstant(), zone));
            cover.finish();
        });
        await(() -> resumed == screen && screen.hasWindowFocus() ? screen : null, "same activity resumed on Monday");
        String empty = app.getString(R.string.ability_no_estimate);
        await(() -> find("estimate") instanceof TextView text && empty.contentEquals(text.getText()) ? text : null,
                "Monday estimate clears Sunday's session average");
        complete("estimate", empty);
        complete("latest:time", "30분");
        closeAbility();
    }

    private void seedWorkoutSchema(int version) {
        File path = app.getDatabasePath("workouts.db");
        File directory = path.getParentFile();
        check(directory.isDirectory() || directory.mkdirs(), "test fixture database directory");
        if (path.exists()) check(SQLiteDatabase.deleteDatabase(path), "replace synthetic workout fixture");
        long timestamp = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(path, null)) {
            db.execSQL("CREATE TABLE exercise(name TEXT PRIMARY KEY, weight TEXT NOT NULL, goal INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE actual(id INTEGER PRIMARY KEY, exercise TEXT NOT NULL, weight TEXT NOT NULL,"
                    + " reps INTEGER NOT NULL, partial INTEGER NOT NULL, recorded_at INTEGER NOT NULL)");
            if (version >= 2) {
                db.execSQL("CREATE TABLE workout_session(id INTEGER PRIMARY KEY, kind TEXT NOT NULL,"
                        + " request_key TEXT NOT NULL UNIQUE, ended_at INTEGER, cardio_minutes INTEGER)");
                db.execSQL("ALTER TABLE actual ADD COLUMN session_id INTEGER REFERENCES workout_session(id)");
                db.execSQL("INSERT INTO workout_session VALUES(1,'cardio','ability-flow-cardio',?,18)",
                        new Object[]{timestamp});
            }
            if (version >= 3) {
                db.execSQL("CREATE TABLE daily_goal(day TEXT NOT NULL, kind TEXT NOT NULL, exercise TEXT NOT NULL,"
                        + " weight TEXT, reps INTEGER NOT NULL, sets INTEGER NOT NULL, minutes INTEGER NOT NULL,"
                        + " PRIMARY KEY(day,kind,exercise))");
            }
            if (version >= 4) {
                db.execSQL("ALTER TABLE daily_goal ADD COLUMN feedback TEXT");
                db.execSQL("ALTER TABLE daily_goal ADD COLUMN citations TEXT");
            }
            if (version == 5) db.execSQL("ALTER TABLE daily_goal ADD COLUMN revision INTEGER NOT NULL DEFAULT 0");
            db.execSQL("INSERT INTO exercise VALUES(?, '60', 10)", new Object[]{exercise});
            db.execSQL("INSERT INTO exercise VALUES(?, '40', 8)", new Object[]{CONFIGURED});
            db.execSQL("INSERT INTO actual(id,exercise,weight,reps,partial,recorded_at)"
                    + " VALUES(1,?,'60',10,2,?)", new Object[]{exercise, timestamp});
            db.setVersion(version);
        }
    }

    private List<String> coachingPayloads() throws Exception {
        try (WorkoutStore workouts = new WorkoutStore(app)) {
            DailyGoals goals = new DailyGoals(workouts);
            String[] subjects = {exercise, null};
            List<String> bodies = new ArrayList<>();
            for (String subject : subjects) {
                DailyCoach.Request request = goals.request(subject, "", CoachingStore.MAINTAIN, today,
                        ZoneId.systemDefault());
                check(!request.evidence().isEmpty(), "production request has synthetic actual records");
                // Request IDs are independently generated by production. Normalize only that field.
                bodies.add(new OpenAiCoach("synthetic", "synthetic", null).body(request)
                        .replace(request.id(), "ability-boundary"));
                bodies.add(new AnthropicCoach("synthetic", "synthetic", null, false).body(request)
                        .replace(request.id(), "ability-boundary"));
            }
            return bodies;
        }
    }

    private Map<String, String> externalStores() throws Exception {
        Map<String, String> stores = fingerprint();
        stores.keySet().removeIf(path -> path.startsWith("databases/ability.db"));
        return stores;
    }

    private Map<String, String> fingerprint() throws Exception {
        Map<String, String> result = new TreeMap<>();
        Path data = app.getDataDir().toPath();
        for (String folder : List.of("databases", "shared_prefs")) {
            Path directory = data.resolve(folder);
            if (!Files.isDirectory(directory)) continue;
            try (Stream<Path> paths = Files.walk(directory)) {
                for (Path path : paths.toList()) {
                    String digest = "<directory>";
                    if (Files.isRegularFile(path)) {
                        digest = Arrays.toString(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
                    }
                    result.put(data.relativize(path).toString(), digest);
                }
            }
        }
        return result;
    }

    private int abilityCount() {
        var history = AbilityStore.read(app);
        return history.entries(AbilityEntry.Metric.WORKING, exercise).size()
                + history.entries(AbilityEntry.Metric.MAXIMUM, exercise).size()
                + history.entries(AbilityEntry.Metric.TIME, AbilityCatalog.COMMON_CARDIO).size()
                + history.entries(AbilityEntry.Metric.DISTANCE, AbilityCatalog.COMMON_CARDIO).size();
    }

    private void edit(String metric, String first, String second) throws Exception {
        tap(view("edit:" + metric));
        setFields(first, second);
        tap(view("save"));
        view("latest:" + metric);
    }

    private void invalid(String metric, String value, int message) throws Exception {
        Map<String, String> before = fingerprint();
        tap(view("edit:" + metric));
        setFields(value, null);
        tap(view("save"));
        complete("error", app.getString(message));
        check(before.equals(fingerprint()), "invalid " + metric + " changed stored files");
        tap(view("cancel"));
    }

    private void setFields(String first, String second) throws Exception {
        EditText main = (EditText) view("first");
        EditText repetitions = second == null ? null : (EditText) view("second");
        runOnMainSync(() -> {
            main.setText(first);
            if (repetitions != null) repetitions.setText(second);
        });
    }

    private void assertFields(String first, String second) throws Exception {
        check(ui(() -> first.contentEquals(((EditText) find("first")).getText())), "first draft restored");
        if (second != null) {
            check(ui(() -> second.contentEquals(((EditText) find("second")).getText())), "repetition draft restored");
        }
    }

    private void assertInputLabel(String tag, int labelId) throws Exception {
        View input = view(tag);
        reveal(input);
        ui(() -> {
            AccessibilityNodeInfo node = input.createAccessibilityNodeInfo();
            TextView label = (TextView) find(tag + "_label");
            check(label.getLabelFor() == input.getId() && app.getString(labelId).contentEquals(label.getText())
                    && node.isVisibleToUser() && node.isEditable(), "visible labelled field " + tag);
            checkTouch(input);
            return null;
        });
    }

    private void openAbility() throws Exception {
        MyPageActivity my = await(() -> resumed instanceof MyPageActivity screen && screen.hasWindowFocus()
                ? screen : null, "My page returned");
        tap(my.findViewById(R.id.my_ability));
        view("choose");
    }

    private void closeAbility() throws Exception {
        AbilityActivity screen = ability;
        runOnMainSync(screen::finish);
        await(() -> resumed instanceof MyPageActivity my && my.hasWindowFocus() ? my : null, "My page focus");
        ability = null;
    }

    private static boolean dark(Configuration configuration) {
        return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void setTheme(boolean dark) throws IOException {
        try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
                getUiAutomation().executeShellCommand("cmd uimode night " + (dark ? "yes" : "no")))) {
            output.transferTo(OutputStream.nullOutputStream());
        }
    }

    private void awaitRecreation(AbilityActivity old, boolean dark) throws Exception {
        await(() -> ability != old && ability.hasWindowFocus() && find("first") != null
                && dark(ability.getResources().getConfiguration()) == dark ? ability : null, "theme recreated editor");
    }

    private void verifyContrast() throws Exception {
        ui(() -> {
            for (int surface : new int[]{R.color.canvas, R.color.surface}) {
                contrast(R.color.ink, surface, 4.5);
                contrast(R.color.muted, surface, 4.5);
                contrast(R.color.error, surface, 4.5);
                contrast(R.color.active, surface, 3);
            }
            contrast(R.color.on_active, R.color.active, 4.5);
            contrast(R.color.ink, R.color.action_secondary, 4.5);
            contrast(R.color.inactive, R.color.disabled_surface, 4.5);
            return null;
        });
    }

    private void contrast(int foreground, int background, double minimum) {
        double a = luminance(ability.getColor(foreground));
        double b = luminance(ability.getColor(background));
        check((Math.max(a, b) + .05) / (Math.min(a, b) + .05) >= minimum, "contrast " + foreground + "/" + background);
    }

    private static double luminance(int color) {
        return .2126 * channel((color >> 16) & 255) + .7152 * channel((color >> 8) & 255) + .0722 * channel(color & 255);
    }

    private static double channel(int component) {
        double value = component / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private void buttonNode(View view, String name, boolean selected) {
        checkTouch(view);
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        check(node.isVisibleToUser() && node.isClickable() && node.isSelected() == selected
                && Button.class.getName().contentEquals(node.getClassName()) && name.contentEquals(nodeName(node)),
                "attached accessible button " + name);
    }

    private void assertWindowTraversal(String first, String second) {
        AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
        check(root != null && app.getPackageName().contentEquals(root.getPackageName()),
                "active accessibility window is the app");
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collectTraversalButtons(root, first, second, nodes);
        check(nodes.size() == 2 && first.contentEquals(nodeName(nodes.get(0)))
                && second.contentEquals(nodeName(nodes.get(1))), "window node order " + first + " → " + second);
        check(nodes.get(0).equals(nodes.get(1).getTraversalAfter()), "window traversal " + first + " → " + second);
    }

    private static void collectTraversalButtons(AccessibilityNodeInfo node, String first, String second,
            List<AccessibilityNodeInfo> nodes) {
        CharSequence name = nodeName(node);
        if (name != null && (first.contentEquals(name) || second.contentEquals(name))
                && node.isVisibleToUser() && Button.class.getName().contentEquals(node.getClassName())) {
            nodes.add(node);
        }
        for (int child = 0; child < node.getChildCount(); child++) {
            AccessibilityNodeInfo next = node.getChild(child);
            if (next != null) collectTraversalButtons(next, first, second, nodes);
        }
    }

    private static CharSequence nodeName(AccessibilityNodeInfo node) {
        return node.getContentDescription() == null ? node.getText() : node.getContentDescription();
    }

    private View find(String tag) {
        return ability == null ? null : ability.getWindow().getDecorView().findViewWithTag(PREFIX + tag);
    }

    private static int countTag(View view, String tag) {
        int count = tag.equals(view.getTag()) ? 1 : 0;
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) count += countTag(group.getChildAt(i), tag);
        }
        return count;
    }

    private View view(String tag) throws Exception {
        return await(() -> {
            View view = find(tag);
            return view != null && view.isLaidOut() && view.isShown() ? view : null;
        }, tag);
    }

    private void complete(String tag, String expected) throws Exception {
        TextView text = await(() -> find(tag) instanceof TextView candidate && candidate.isShown()
                && candidate.isLaidOut() && !candidate.isLayoutRequested() && candidate.getLayout() != null
                ? candidate : null, "laid-out text " + tag);
        reveal(text);
        ui(() -> {
            verifyLayout(text, expected);
            return null;
        });
    }

    private void completeHistory(String metric, String amount, String date) throws Exception {
        String tag = "previous:" + metric + ":1";
        complete(tag, amount);
        complete(tag + ":date", date);
        ui(() -> {
            View value = find(tag);
            TextView recorded = (TextView) find(tag + ":date");
            check(value.getBottom() <= recorded.getTop() && recorded.getLineCount() == 1,
                    "history date fits together below the amount: " + date);
            return null;
        });
    }

    private static void verifyLayout(TextView view, String expected) {
        fullBounds(view);
        check(expected.contentEquals(view.getText()), "expected visible text " + expected);
        var layout = view.getLayout();
        check(layout != null && view.getLineCount() > 0 && layout.getLineCount() == view.getLineCount(),
                "final line count " + expected);
        int last = view.getLineCount() - 1;
        check(layout.getLineEnd(last) == expected.length() && layout.getLineBottom(last)
                <= view.getHeight() - view.getCompoundPaddingTop() - view.getCompoundPaddingBottom(),
                "last character fits " + expected);
        int availableWidth = view.getWidth() - view.getCompoundPaddingLeft() - view.getCompoundPaddingRight();
        for (int line = 0; line <= last; line++) {
            check(layout.getEllipsisCount(line) == 0, "ellipsis on line " + line + " of " + expected);
            // A soft wrap can retain trailing spaces in the line width even though they are not drawn.
            float visibleWidth = layout.getLineMax(line);
            check(visibleWidth <= availableWidth + 1,
                    "unclipped line " + line + " of " + expected + " (visible width " + visibleWidth
                            + ", available " + availableWidth + ")");
        }
    }

    private void checkTouch(View view) {
        int minimum = Foundation.size(view.getContext(), R.dimen.touch);
        check(view.getWidth() >= minimum && view.getHeight() >= minimum, "48dp touch target " + view.getTag());
    }

    private static Rect fullBounds(View view) {
        Rect bounds = new Rect();
        check(view.isShown() && view.getGlobalVisibleRect(bounds) && bounds.width() == view.getWidth()
                && bounds.height() == view.getHeight(), "view fully visible " + view.getTag());
        return bounds;
    }

    private void reveal(View view) throws Exception {
        CountDownLatch frame = new CountDownLatch(1);
        runOnMainSync(() -> {
            check(view.isAttachedToWindow(), "reveal view is in the window");
            ScrollView scroll = scrollParent(view);
            if (scroll != null) {
                Rect bounds = new Rect();
                view.getDrawingRect(bounds);
                scroll.offsetDescendantRectToMyCoords(view, bounds);
                scroll.scrollTo(0, bounds.top - scroll.getPaddingTop());
            }
            View root = view.getRootView();
            root.getViewTreeObserver().registerFrameCommitCallback(frame::countDown);
            root.postInvalidateOnAnimation();
        });
        check(frame.await(5, TimeUnit.SECONDS), "submitted frame for " + view.getTag());
        ui(() -> fullBounds(view));
    }

    private static ScrollView scrollParent(View view) {
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView scroll) return scroll;
        }
        return null;
    }

    private void tap(View view) throws Exception {
        reveal(view);
        int[] center = ui(() -> {
            checkTouch(view);
            int[] location = new int[2];
            view.getLocationOnScreen(location);
            location[0] += view.getWidth() / 2;
            location[1] += view.getHeight() / 2;
            return location;
        });
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center[0], center[1], 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        waitForIdleSync();
    }

    private void screenshot(String tag, String section) throws Exception {
        View card = view(tag);
        reveal(card);
        ui(() -> {
            verifyCardText(card);
            return null;
        });
        Bitmap image = getUiAutomation().takeScreenshot();
        check(image != null, "captured screenshot");
        File folder = new File(app.getCacheDir(), "ability");
        String filename = "ability-" + theme + (large ? "-200-" : "-100-") + section + ".png";
        try {
            check(folder.isDirectory() || folder.mkdir(), "screenshot directory");
            try (FileOutputStream output = new FileOutputStream(new File(folder, filename))) {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "saved " + filename);
            }
        } finally {
            image.recycle();
        }
    }

    private static void verifyCardText(View view) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView text && text.getText().length() > 0) {
            verifyLayout(text, text.getText().toString());
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) verifyCardText(group.getChildAt(i));
        }
    }

    private <T> T await(Callable<T> ready, String description) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            T result = ui(ready);
            if (result != null) return result;
            SystemClock.sleep(30);
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        runOnMainSync(task);
        return task.get();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
