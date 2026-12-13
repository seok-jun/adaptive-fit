package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.CheckBox;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.adaptivefit.mobile.DailyEnergyExpenditure.UnavailableReason.*;
import static org.adaptivefit.mobile.DailyEnergyExpenditure.WorkoutStatus.*;
import static org.adaptivefit.mobile.EnergyEstimateSettingsStore.SaveResult.DATE_CHANGED;
import static org.adaptivefit.mobile.EnergyEstimateSettingsStore.SaveResult.FAILED;
import static org.adaptivefit.mobile.EnergyEstimateSettingsStore.SaveResult.SAVED;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel.*;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup.*;

import org.adaptivefit.mobile.EnergyEstimateSettingsStore.Settings;

/** Synthetic fixtures on app data cleared before energyStore and energyBeforeRestart. */
public final class EnergyExpenditureFlowTest extends Instrumentation {
    private static final Settings ADULT = new Settings(true, 30, MALE, INACTIVE);
    private static final Settings OTHER_ADULT = new Settings(true, 30, FEMALE, ACTIVE);
    private static final byte[] CORRUPT = "synthetic corrupt database".getBytes(StandardCharsets.UTF_8);

    private Context app;
    private LocalDate today;
    private String phase;
    private String stage = "starting";
    private EnergyExpenditureActivity page;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phase = arguments == null ? "" : arguments.getString("phase", "");
        start();
    }

    @Override public void onStart() {
        app = getTargetContext().getApplicationContext();
        today = LocalDate.now();
        Bundle result = new Bundle();
        try {
            switch (phase) {
                case "energyStore" -> {
                    fresh();
                    settingsHistory();
                    bodyHistory();
                    workoutReference();
                }
                case "energyBeforeRestart" -> {
                    fresh();
                    beforeRestart();
                }
                case "energyAfterRestart" -> afterRestart();
                default -> throw new AssertionError("Select an energy phase");
            }
            check(today.equals(LocalDate.now()), "test stays within one local date");
            result.putString("stream", "PASS " + phase + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + phase + " / " + stage + " / " + failure + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void fresh() {
        check(!settingsDb().exists() && !db("coaching.db").exists() && !db("workouts.db").exists()
                && !legacy().exists(), "fresh synthetic target required");
    }

    private void settingsHistory() throws Exception {
        stage = "settings history and first-save rollover";
        LocalDate first = today.minusDays(3), second = first.plusDays(1);
        var directory = settingsDb().getParentFile();
        boolean existed = directory.exists();
        unavailable(today, SETTINGS_MISSING);
        check(!settingsDb().exists() && directory.exists() == existed, "absent settings read creates nothing");
        AtomicInteger clockCalls = new AtomicInteger();
        check(EnergyEstimateSettingsStore.save(app, first, ADULT,
                () -> clockCalls.getAndIncrement() == 0 ? first : second) == DATE_CHANGED,
                "rollover detected inside the first transaction");
        check(clockCalls.get() == 2, "rollover rejected after schema creation");
        assertNoInitialFiles();
        unavailable(first, SETTINGS_MISSING);
        clockCalls.set(0);
        check(EnergyEstimateSettingsStore.save(app, first, ADULT,
                () -> clockCalls.getAndIncrement() < 2 ? first : second) == DATE_CHANGED,
                "rollover after staging commits still prevents publication");
        assertNoInitialFiles();

        stage = "first transaction failure leaves the live path retryable";
        clockCalls.set(0);
        check(EnergyEstimateSettingsStore.save(app, first, ADULT, () -> {
            if (clockCalls.getAndIncrement() == 0) return first;
            throw new IllegalStateException("synthetic failure after schema creation");
        }) == FAILED, "first transaction rejected after creating schema");
        check(clockCalls.get() == 2, "failure reached the in-transaction date check");
        assertNoInitialFiles();
        unavailable(first, SETTINGS_MISSING);
        save(first, ADULT);
        check(EnergyEstimateSettingsStore.read(app, first).settings().equals(ADULT), "first valid retry published");
        unavailable(first.minusDays(1), SETTINGS_MISSING);
        unavailable(today.plusDays(1), FUTURE_DATE);

        save(second, Settings.fromInput(true, "18", FEMALE, ACTIVE));
        assertUnderageRow(second);
        unavailable(second, NOT_APPLICABLE);
        check(EnergyEstimateSettingsStore.read(app, first).settings().equals(ADULT),
                "new effective day masks the adult result and leaves the earlier day intact");
        for (String invalid : new String[]{"20 years", "-1", "2147483648"}) {
            rejectAge(invalid);
        }
        check(Settings.fromInput(true, "0", MALE, INACTIVE).equals(Settings.NOT_APPLICABLE), "age zero is underage");
        check(Settings.fromInput(false, "30", MALE, INACTIVE).equals(Settings.NOT_APPLICABLE), "applicability revoked");

        Settings onlyGroup = Settings.fromInput(true, "", FEMALE, null);
        save(second, onlyGroup);
        unavailable(second, AGE_MISSING);
        check(EnergyEstimateSettingsStore.read(app, first).settings().equals(ADULT), "first setting retained");
        save(second, OTHER_ADULT);
        check(countSettings() == 2, "same-day replacement leaves exactly one row per day");
        check(EnergyEstimateSettingsStore.save(app, first, OTHER_ADULT, () -> first) == DATE_CHANGED,
                "clock behind newest day");
        check(EnergyEstimateSettingsStore.save(app, second, ADULT, () -> today) == DATE_CHANGED,
                "form date expired");
        check(EnergyEstimateSettingsStore.read(app, second).settings().equals(OTHER_ADULT), "prior state intact");

        stage = "settings transaction failure";
        settingsSql("CREATE TRIGGER reject_synthetic BEFORE INSERT ON " + EnergyEstimateSettingsStore.TABLE
                + " BEGIN SELECT RAISE(ABORT,'synthetic write failure'); END");
        check(EnergyEstimateSettingsStore.save(app, second, ADULT, () -> second) == FAILED, "failed write");
        check(EnergyEstimateSettingsStore.read(app, second).settings().equals(OTHER_ADULT)
                && countSettings() == 2, "failed replacement preserves both rows");
        settingsSql("DROP TRIGGER reject_synthetic");

        stage = "settings damaged or unsupported file preservation";
        settingsSql("UPDATE " + EnergyEstimateSettingsStore.TABLE + " SET equation_group='unsupported'"
                + " WHERE effective_day=" + second.toEpochDay());
        unreadableSettings();
        check(EnergyEstimateSettingsStore.read(app, first).settings().equals(ADULT),
                "malformed latest row never changes a valid earlier read");
        settingsSql("UPDATE " + EnergyEstimateSettingsStore.TABLE + " SET equation_group='FEMALE'"
                + " WHERE effective_day=" + second.toEpochDay());
        settingsSql("PRAGMA user_version=200");
        unreadableSettings();
        settingsSql("PRAGMA user_version=1");
        check(EnergyEstimateSettingsStore.read(app, second).settings().equals(OTHER_ADULT),
                "supported version restores full history");
        Files.write(settingsDb().toPath(), CORRUPT);
        unreadableSettings();
        check(app.deleteDatabase(EnergyEstimateSettingsStore.DATABASE), "clear the corrupt synthetic fixture");
    }

    private void bodyHistory() throws Exception {
        stage = "legacy precision, authoritative weights, current height";
        LocalDate first = today.minusDays(3), middle = today.minusDays(1);
        save(first, ADULT);
        try (CoachingStore profile = new CoachingStore(app)) {
            profile.saveProfileScalar(BodyProfileInput.Field.HEIGHT, new BigDecimal("175"));
            profile.saveProfileMeasurement(BodyProfileInput.Field.FAT, middle, new BigDecimal("22"));
            profile.saveWeight(today.plusDays(1), new BigDecimal("86"));
            profile.getWritableDatabase().execSQL("INSERT INTO coaching VALUES (?, X'0102')",
                    new Object[]{first.minusDays(1).toString()});
        }
        legacyXml("<map><string name=\"" + first + "\">305.125</string></map>");
        var legacy = estimate(middle);
        check(legacy.weightMeasuredDay().equals(first) && legacy.effectiveDay().equals(first),
                "future weight and newer body fat do not replace the measured date");
        exact(legacy.rawKcal(), "5867.9325", "legacy weight precision preserved");
        exact(legacy.roundedKcal(), "5868", "legacy final display");

        try (CoachingStore profile = new CoachingStore(app)) {
            profile.getWritableDatabase().execSQL("INSERT INTO coaching VALUES (?, X'0102')",
                    new Object[]{middle.toString()});
        }
        legacyXml("<map><string name=\"" + first + "\">305.125</string>"
                + "<string name=\"" + middle + "\">76.9</string></map>");
        unavailable(middle, BODY_UNREADABLE);
        exact(estimate(first).rawKcal(), "5867.9325", "a newer damaged row cannot affect historical lookup");

        stage = "unreadable legacy history with a same-day SQLite weight";
        legacyXml("<map><string");
        try (CoachingStore profile = new CoachingStore(app)) {
            profile.saveWeight(middle, new BigDecimal("76.9"));
            profile.getWritableDatabase().execSQL("INSERT INTO coaching VALUES ('goal', X'0102')");
        }
        var withDamagedGoal = estimate(middle);
        check(middle.equals(withDamagedGoal.weightMeasuredDay()), "same-day SQLite weight remains authoritative");
        exact(withDamagedGoal.roundedKcal(), "2650", "unrelated goal BLOB does not affect energy");
        unavailable(today, BODY_UNREADABLE);
        try (CoachingStore profile = new CoachingStore(app)) {
            profile.saveProfileScalar(BodyProfileInput.Field.HEIGHT, new BigDecimal("174"));
        }
        exact(estimate(middle).currentHeightCm(), "174", "past date uses current height");
        exact(estimate(middle).rawKcal(), "2643.46", "past result recomputed with current height");
        try (CoachingStore profile = new CoachingStore(app)) {
            profile.saveProfileScalar(BodyProfileInput.Field.HEIGHT, new BigDecimal("175"));
            profile.saveWeight(today, new BigDecimal("76.9"));
        }
    }

    private void workoutReference() throws Exception {
        stage = "empty, current, v1 and failed workout reads";
        File workout = db("workouts.db");
        ZoneId zone = ZoneId.systemDefault();
        DashboardDateRange range = DashboardDateRange.day(today, zone);
        verifyWorkout(NO_RECORDS, 0, 0, zone);
        check(!workout.exists(), "absent workout file stays absent");
        try (WorkoutStore store = new WorkoutStore(app)) {
            SQLiteDatabase db = store.getWritableDatabase();
            verifyWorkout(NO_RECORDS, 0, 0, zone);
            db.execSQL("INSERT INTO exercise(name, weight, goal) VALUES ('스쿼트','20',10)");
            addSet(db, range.from() - 1);
            addSet(db, range.from());
            addCardio(db, "inside", range.until() - 1, 20);
            addCardio(db, "tomorrow", range.until(), 35);
            store.editCardio(store.newCardio(), "45");
        }
        verifyWorkout(AVAILABLE, 1, 20, zone);
        check(app.deleteDatabase("workouts.db"), "clear current workout fixture");
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(workout, null)) {
            LegacyWorkoutFixture.create(db, 1);
        }
        verifyWorkout(CARDIO_UNAVAILABLE, 0, 0, zone);
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(workout.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("INSERT INTO exercise(name, weight, goal) VALUES ('스쿼트','20',10)");
            addSet(db, range.from());
        }
        byte[] legacy = Files.readAllBytes(workout.toPath());
        verifyWorkout(CARDIO_UNAVAILABLE, 1, 0, zone);
        check(Arrays.equals(legacy, Files.readAllBytes(workout.toPath())), "v1 workout store stays unchanged");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(workout.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            db.setVersion(WorkoutStore.VERSION + 1);
        }
        byte[] unsupported = Files.readAllBytes(workout.toPath());
        verifyWorkout(READ_FAILED, 0, 0, zone);
        check(Arrays.equals(unsupported, Files.readAllBytes(workout.toPath())), "unsupported workout store preserved");
        Files.write(workout.toPath(), CORRUPT);
        verifyWorkout(READ_FAILED, 0, 0, zone);
        check(Arrays.equals(CORRUPT, Files.readAllBytes(workout.toPath())), "corrupt workout store preserved");
    }

    private void beforeRestart() throws Exception {
        stage = "My page entry and skipping settings";
        openFromMy();
        text(R.id.energy_result, R.string.energy_missing_settings);
        text(R.id.energy_workout_result, R.string.energy_workout_empty);
        clickDialog(openEditor(), false);
        await(() -> energyEditorWindow() == null, "cancelled empty form");
        check(!settingsDb().exists(), "cancel leaves no settings file");

        LocalDate yesterday = today.minusDays(1);
        save(yesterday, ADULT);
        View editor = openEditor();
        main(() -> {
            edit(editor, "");
            return editor.findViewById(android.R.id.button1).performClick();
        });
        text(R.id.energy_result, R.string.energy_missing_age);
        saveTodayInEditor("30", true, 0, 0);
        text(R.id.energy_result, R.string.energy_missing_body);

        stage = "body link and displayed basis";
        BodyProfileActivity body = openByClick(page, R.id.energy_open_body, BodyProfileActivity.class);
        try (CoachingStore profile = new CoachingStore(app)) {
            profile.saveProfileScalar(BodyProfileInput.Field.HEIGHT, new BigDecimal("175"));
            profile.saveWeight(yesterday, new BigDecimal("76.9"));
            profile.saveWeight(today, new BigDecimal("78.9"));
        }
        main(() -> { body.finish(); return null; });
        text(R.id.energy_result, app.getString(R.string.energy_kcal, "2678"));
        text(R.id.energy_basis, app.getString(R.string.energy_basis, today.toString(), today.toString(), "175.0"));
        check(main(() -> find(page.getWindow().getDecorView(), R.string.energy_uncertainty)), "uncertainty displayed");

        stage = "invalid text and cancel do not overwrite";
        View invalid = openEditor();
        main(() -> { edit(invalid, "18x"); return null; });
        clickDialog(invalid, true);
        await(() -> ((EditText) invalid.findViewById(R.id.energy_age)).getError() != null, "malformed age message");
        check(EnergyEstimateSettingsStore.read(app, today).settings().equals(ADULT), "invalid input preserves row");
        main(() -> { edit(invalid, "18"); return null; });
        clickDialog(invalid, false);
        await(() -> energyEditorWindow() == null, "cancelled edit");
        text(R.id.energy_result, app.getString(R.string.energy_kcal, "2678"));
        check(EnergyEstimateSettingsStore.read(app, today).settings().equals(ADULT), "cancel preserves row");

        stage = "same-day underage setting masks adult and earlier date stays valid";
        View underage = openEditor();
        check(main(() -> ((CheckBox) underage.findViewById(R.id.energy_adult)).isChecked()), "previous adult checked");
        main(() -> { edit(underage, "18"); return null; });
        submitUnderageAndRecreate(underage);
        text(R.id.energy_result, R.string.energy_not_applicable);
        assertUnderageRow(today);
        unavailable(today, NOT_APPLICABLE);
        pickDate(yesterday);
        text(R.id.energy_result, app.getString(R.string.energy_kcal, "2650"));
        text(R.id.energy_basis, app.getString(R.string.energy_basis, yesterday.toString(), yesterday.toString(), "175.0"));

        stage = "past query never becomes settings application date";
        saveTodayInEditor("30", true, 1, 2);
        await(() -> energyEditorWindow() == null, "saved while viewing the past");
        check(EnergyEstimateSettingsStore.read(app, today).settings().equals(OTHER_ADULT), "today differs");
        check(EnergyEstimateSettingsStore.read(app, yesterday).settings().equals(ADULT), "yesterday untouched");
        pickDate(today);
        text(R.id.energy_result, app.getString(R.string.energy_kcal, "2618"));

        stage = "next day underage masks the latest prior setting";
        LocalDate simulated = today.plusDays(1);
        save(simulated, Settings.fromInput(true, "18", FEMALE, ACTIVE));
        assertUnderageRow(simulated);
        check(EnergyEstimateSettingsStore.read(app, simulated).settings().equals(Settings.NOT_APPLICABLE),
                "next effective day masks preceding adult row");
        check(EnergyEstimateSettingsStore.read(app, today).settings().equals(OTHER_ADULT), "prior effective day retained");
        unavailable(simulated, FUTURE_DATE);
    }

    private void submitUnderageAndRecreate(View editor) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> firstSettled = new AtomicReference<>();
        String loading = app.getString(R.string.energy_loading);
        EnergyExpenditureActivity.JOBS.execute(() -> {
            started.countDown();
            try {
                release.await(25, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            check(started.await(5, TimeUnit.SECONDS), "blocker ahead of queued save");
            clickDialog(editor, true);
            check(main(() -> !editor.findViewById(android.R.id.button1).isEnabled()), "underage save submitted");
            page = recreatePage();
            check(EnergyEstimateSettingsStore.read(app, today).settings().equals(ADULT),
                    "saved row still adult while submitted edit is blocked");
            main(() -> {
                TextView result = page.findViewById(R.id.energy_result);
                check(loading.contentEquals(result.getText()), "replacement never presents the stale adult result");
                result.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                        if (!loading.contentEquals(s)) firstSettled.compareAndSet(null, s.toString());
                    }
                    @Override public void afterTextChanged(Editable text) {}
                });
                return null;
            });
        } finally {
            release.countDown();
        }
        text(R.id.energy_result, R.string.energy_not_applicable);
        check(app.getString(R.string.energy_not_applicable).equals(firstSettled.get()),
                "first settled replacement result reflects submitted underage state");
    }

    private EnergyExpenditureActivity recreatePage() throws Exception {
        EnergyExpenditureActivity original = page;
        var result = new CompletableFuture<EnergyExpenditureActivity>();
        Application application = original.getApplication();
        var listener = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                if (activity != original && activity instanceof EnergyExpenditureActivity replacement) {
                    result.complete(replacement);
                }
            }
            @Override public void onActivityCreated(Activity activity, Bundle state) {}
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        };
        application.registerActivityLifecycleCallbacks(listener);
        try {
            runOnMainSync(original::recreate);
            return result.get(10, TimeUnit.SECONDS);
        } finally {
            application.unregisterActivityLifecycleCallbacks(listener);
        }
    }

    private void afterRestart() throws Exception {
        stage = "restored date-specific estimates";
        openFromMy();
        text(R.id.energy_result, app.getString(R.string.energy_kcal, "2618"));
        text(R.id.energy_basis, app.getString(R.string.energy_basis, today.toString(), today.toString(), "175.0"));
        assertUnderageRow(today.plusDays(1));
        pickDate(today.minusDays(1));
        text(R.id.energy_result, app.getString(R.string.energy_kcal, "2650"));
        check(EnergyEstimateSettingsStore.read(app, today).settings().equals(OTHER_ADULT), "today's settings survived");
    }

    private static void rejectAge(String input) {
        try {
            Settings.fromInput(true, input, MALE, INACTIVE);
            throw new AssertionError("malformed age should be rejected");
        } catch (IllegalArgumentException expected) {
            // A rejected input never reaches the persistence path.
        }
    }

    private void assertUnderageRow(LocalDate day) {
        try (var db = SQLiteDatabase.openDatabase(settingsDb().getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor row = db.rawQuery("SELECT applicable,age_years,equation_group,activity_level FROM "
                     + EnergyEstimateSettingsStore.TABLE + " WHERE effective_day=?",
                     new String[]{Long.toString(day.toEpochDay())})) {
            check(row.moveToFirst() && row.getInt(0) == 0 && row.isNull(1) && row.isNull(2) && row.isNull(3),
                    "underage setting holds only a false bit");
        }
    }

    private void verifyWorkout(DailyEnergyExpenditure.WorkoutStatus status, long sets, long minutes, ZoneId zone) {
        var result = DailyEnergyExpenditure.workoutReference(app, today, zone);
        check(result.equals(new DailyEnergyExpenditure.WorkoutReference(status, sets, minutes)), "workout " + status);
        exact(estimate(today).rawKcal(), "2649.960", "workouts do not change the estimate");
    }

    private void assertNoInitialFiles() {
        check(!settingsDb().exists(), "no live database from a refused or failed first save");
        File[] pending = settingsDb().getParentFile().listFiles((dir, name) ->
                name.startsWith(EnergyEstimateSettingsStore.DATABASE + "-") && name.contains(".pending"));
        check(pending != null && pending.length == 0, "owned staging files cleaned up");
    }

    private void unreadableSettings() throws Exception {
        byte[] stored = Files.readAllBytes(settingsDb().toPath());
        unavailable(today, SETTINGS_UNREADABLE);
        check(EnergyEstimateSettingsStore.save(app, today, ADULT, () -> today) == FAILED, "unreadable save fails");
        check(Arrays.equals(stored, Files.readAllBytes(settingsDb().toPath())), "original settings bytes preserved");
    }

    private void legacyXml(String fixture) throws Exception {
        Files.createDirectories(legacy().getParentFile().toPath());
        Files.write(legacy().toPath(), fixture.getBytes(StandardCharsets.UTF_8));
    }

    private static void addSet(SQLiteDatabase db, long at) {
        db.execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at) VALUES ('스쿼트','20',10,0,?)",
                new Object[]{at});
    }

    private static void addCardio(SQLiteDatabase db, String key, long at, long minutes) {
        db.execSQL("INSERT INTO workout_session(kind,request_key,ended_at,cardio_minutes) VALUES ('cardio',?,?,?)",
                new Object[]{key, at, minutes});
    }

    private File settingsDb() { return db(EnergyEstimateSettingsStore.DATABASE); }
    private File db(String name) { return new File(app.getDataDir(), "databases/" + name); }
    private File legacy() { return new File(app.getDataDir(), "shared_prefs/coaching.xml"); }

    private int countSettings() {
        try (var db = SQLiteDatabase.openDatabase(settingsDb().getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor row = db.rawQuery("SELECT COUNT(*) FROM " + EnergyEstimateSettingsStore.TABLE, null)) {
            check(row.moveToFirst(), "count row exists");
            return row.getInt(0);
        }
    }

    private void settingsSql(String sql) {
        try (var db = SQLiteDatabase.openDatabase(settingsDb().getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL(sql);
        }
    }

    private void save(LocalDate day, Settings settings) {
        check(EnergyEstimateSettingsStore.save(app, day, settings, () -> day) == SAVED, "save synthetic day");
    }

    private DailyEnergyExpenditure.Result estimate(LocalDate day) {
        return DailyEnergyExpenditure.estimate(app, day);
    }

    private void unavailable(LocalDate day, DailyEnergyExpenditure.UnavailableReason expected) {
        var result = estimate(day);
        check(result.rawKcal() == null && result.roundedKcal() == null && result.unavailableReason() == expected,
                "no estimate: " + expected + " (got " + result.unavailableReason() + ")");
    }

    private void openFromMy() throws Exception {
        MyPageActivity my = (MyPageActivity) startActivitySync(new Intent(app, MyPageActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        page = openByClick(my, R.id.my_energy, EnergyExpenditureActivity.class);
    }

    private <T extends Activity> T openByClick(Activity from, int id, Class<T> type) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        click(from, id);
        Activity opened = waitForMonitorWithTimeout(monitor, 10_000);
        check(type.isInstance(opened), "opened " + type.getSimpleName());
        return type.cast(opened);
    }

    private View openEditor() throws Exception {
        click(page, R.id.energy_open_settings);
        await(() -> energyEditorWindow() != null, "settings editor");
        return main(this::energyEditorWindow);
    }

    private View energyEditorWindow() {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            if (root.findViewById(R.id.energy_age) != null) return root;
        }
        return null;
    }

    private void saveTodayInEditor(String age, boolean adult, int group, int level) throws Exception {
        View root = openEditor();
        main(() -> {
            edit(root, age);
            ((CheckBox) root.findViewById(R.id.energy_adult)).setChecked(adult);
            select(root, R.id.energy_group_options, group);
            select(root, R.id.energy_level_options, level);
            return null;
        });
        clickDialog(root, true);
    }

    private static void select(View root, int id, int index) {
        RadioGroup group = root.findViewById(id);
        group.check(group.getChildAt(index).getId());
    }

    private static void edit(View root, String text) {
        EditText field = root.findViewById(R.id.energy_age);
        field.setText(text);
    }

    private void click(Activity view, int id) throws Exception {
        await(() -> view.findViewById(id) != null && view.findViewById(id).isEnabled(), "button #" + id);
        main(() -> { view.findViewById(id).performClick(); return null; });
    }

    private void clickDialog(View dialog, boolean accept) throws Exception {
        main(() -> { dialog.findViewById(accept ? android.R.id.button1 : android.R.id.button2).performClick(); return null; });
    }

    private void pickDate(LocalDate day) throws Exception {
        click(page, R.id.energy_date);
        await(() -> datePicker() != null, "date picker");
        main(() -> {
            DatePicker picker = datePicker();
            picker.updateDate(day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
            picker.getRootView().findViewById(android.R.id.button1).performClick();
            return null;
        });
        text(R.id.energy_date, app.getString(R.string.energy_date_selection, day.toString()));
    }

    private DatePicker datePicker() {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            DatePicker found = datePicker(root);
            if (found != null) return found;
        }
        return null;
    }

    private static DatePicker datePicker(View view) {
        if (view instanceof DatePicker picker) return picker;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                DatePicker found = datePicker(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean find(View view, int expected) {
        if (view instanceof TextView text && app.getString(expected).contentEquals(text.getText())) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (find(group.getChildAt(i), expected)) return true;
            }
        }
        return false;
    }

    private void text(int id, int expected) throws Exception { text(id, app.getString(expected)); }

    private void text(int id, String expected) throws Exception {
        await(() -> {
            TextView view = page.findViewById(id);
            return view != null && view.isShown() && expected.contentEquals(view.getText());
        }, expected);
    }

    private void await(BooleanSupplier condition, String description) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        do {
            if (main(condition::getAsBoolean)) return;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Timed out: " + description);
    }

    private <T> T main(Callable<T> operation) throws Exception {
        FutureTask<T> result = new FutureTask<>(operation);
        runOnMainSync(result);
        return result.get();
    }

    private static void exact(BigDecimal actual, String expected, String label) {
        check(actual != null && actual.compareTo(new BigDecimal(expected)) == 0, label);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
