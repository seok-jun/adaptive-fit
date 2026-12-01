package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import java.io.File;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

public final class WorkoutCatalogMigrationTest extends Instrumentation {
    private static final String NAME = "합성 미분류";
    private static final LocalDate DAY = LocalDate.of(2025, 1, 6);
    private static final ZoneId ZONE = ZoneId.systemDefault();

    private String phase;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args == null ? "" : args.getString("phase", "");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            if (phase.isEmpty()) {
                checkMigrationsWithCoachConnection();
                checkFailureAndRetry();
                checkInitialSetScreens();
            } else if ("blankPeriod".equals(phase) || "blankCoach".equals(phase)) {
                checkBlankScreen("blankCoach".equals(phase));
            } else {
                throw new AssertionError("Unexpected phase");
            }
            result.putString("stream", phase.isEmpty()
                    ? "PASS independent v1–5, initial set screens, preservation, rollback, retry and downgrade"
                    : "PASS " + phase + ", workouts.db absent, coaching.db v1 and no provider calls");
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        }
        finish(code, result);
    }

    private void checkMigrationsWithCoachConnection() throws Exception {
        Context context = getTargetContext();
        check(CoachSettings.cardConnection(context).status() == CoachSettings.CardStatus.DISCONNECTED
                && CoachSettings.savedKeys(context, null).isEmpty(), "requires a fresh synthetic coach connection");
        CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", null,
                List.of(), false, "synthetic-catalog-migration-key");
        try {
            for (int version = 1; version <= 5; version++) checkMigration(version);
        } finally {
            check(CoachSettings.delete(context), "remove synthetic coach connection");
        }
    }

    private void checkInitialSetScreens() throws Exception {
        Context context = getTargetContext();
        File file = context.getDatabasePath("workouts.db");
        check(!file.exists(), "requires an empty synthetic workout database");
        for (int version = 1; version <= 2; version++) {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                LegacyWorkoutFixture.create(db, version);
                seed(db, version);
            }
            try (WorkoutStore store = new WorkoutStore(context)) {
                checkSetScreen(file);
                store.getWritableDatabase();
                store.close();
                checkSetScreen(file);
            } finally {
                check(context.deleteDatabase("workouts.db"), "remove synthetic initial input fixture");
            }
        }
    }

    private void checkSetScreen(File file) throws Exception {
        byte[] original = Files.readAllBytes(file.toPath());
        Activity workout = startActivitySync(MainActivity.forRecording(getTargetContext()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            waitForIdleSync();
            runOnMainSync(() -> {
                View root = workout.getWindow().getDecorView();
                Button exercise = namedButton(root, NAME);
                check(exercise != null && exercise.performClick(), "legacy exercise selector");
                Button expected = root.findViewWithTag(10);
                check(expected != null && getTargetContext().getString(R.string.recommended, 10)
                        .contentEquals(expected.getText()), "legacy screen repetition target");
                check(namedButton(root, getTargetContext().getString(R.string.edit_weight, "45")) != null,
                        "legacy screen weight is 45 kg");
            });
            waitForIdleSync();
            check(Arrays.equals(original, Files.readAllBytes(file.toPath())), "opening set screen wrote to workout data");
        } finally {
            runOnMainSync(workout::finish);
            waitForIdleSync();
        }
    }

    private void checkBlankScreen(boolean coach) throws Exception {
        Context context = getTargetContext();
        File databases = new File(context.getDataDir(), "databases");
        File workouts = new File(databases, "workouts.db");
        File coaching = new File(databases, "coaching.db");
        check(!databases.exists(), "blank phase needs fresh app data");
        AtomicInteger providers = new AtomicInteger();
        Function<CoachSettings.Connection, DailyCoach.Provider> previous = CoachLink.providers;
        CoachLink.providers = connection -> {
            providers.incrementAndGet();
            throw new AssertionError("unexpected provider connection");
        };
        Activity main = null;
        Activity opened = null;
        Class<? extends Activity> type = coach ? DailyCoachActivity.class : FeedbackActivity.class;
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            Activity workout = startActivitySync(MainActivity.forRecording(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            main = workout;
            waitForIdleSync();
            check(!databases.exists(), "first workout chooser created databases directory");
            runOnMainSync(() -> {
                View entry = workout.getWindow().getDecorView().findViewWithTag(coach ? "daily_entry" : "feedback_period");
                check(entry != null && entry.performClick(), "blank screen entry point");
            });
            opened = waitForMonitorWithTimeout(monitor, 5000);
            check(opened != null, "destination activity did not open");
            waitForIdleSync();
            Activity destination = opened;
            runOnMainSync(() -> {
                View root = destination.getWindow().getDecorView();
                if (coach) {
                    ViewGroup details = root.findViewWithTag("daily_details");
                    ViewGroup evidence = root.findViewWithTag("daily_evidence");
                    check(details != null && details.getChildCount() > 1 && evidence != null
                            && hasText(evidence, context.getString(R.string.daily_coach_unconfirmed)), "empty coaching preview");
                } else {
                    check(root.findViewWithTag("feedback_goal") != null && root.findViewWithTag("feedback_body") != null,
                            "empty summary did not render");
                    for (String option : new String[]{"WEEK", "MONTH", "DAY"}) {
                        View button = root.findViewWithTag("feedback_" + option);
                        check(button != null && button.performClick(), "period " + option);
                        root = destination.getWindow().getDecorView();
                        check(root.findViewWithTag("feedback_body") != null, "period render " + option);
                    }
                }
            });
            check(!workouts.exists() && coaching.isFile() && providers.get() == 0, "blank screen file/provider effects");
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(coaching.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                check(db.getVersion() == 1, "coaching schema");
            }
        } finally {
            removeMonitor(monitor);
            if (opened != null) runOnMainSync(opened::finish);
            if (main != null) runOnMainSync(main::finish);
            waitForIdleSync();
            CoachLink.providers = previous;
        }
    }

    private static Button namedButton(View view, String name) {
        if (view instanceof Button button && name.contentEquals(button.getText())) return button;
        if (view instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                Button match = namedButton(group.getChildAt(index), name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static boolean hasText(ViewGroup group, String text) {
        for (int index = 0; index < group.getChildCount(); index++) {
            if (group.getChildAt(index) instanceof TextView label && text.contentEquals(label.getText())) return true;
        }
        return false;
    }

    private Context location(File file) {
        return new ContextWrapper(getTargetContext()) {
            @Override public File getDatabasePath(String name) {
                return "workouts.db".equals(name) ? file : super.getDatabasePath(name);
            }
        };
    }

    private static void seed(SQLiteDatabase db, int version) {
        long timestamp = DAY.atStartOfDay(ZONE).toInstant().toEpochMilli();
        db.execSQL("INSERT INTO exercise VALUES(?,'40',10),(NULL,'20',8)", new Object[]{NAME});
        db.execSQL("INSERT INTO actual(id,exercise,weight,reps,partial,recorded_at) VALUES(17,?,'45',7,2,?)",
                new Object[]{NAME, timestamp});
        if (version >= 2) {
            db.execSQL("INSERT INTO workout_session VALUES(11,'weight','finished-weight',?,NULL),"
                    + "(12,'weight','open-weight',NULL,NULL),(13,'cardio','finished-cardio',?,25)",
                    new Object[]{timestamp, timestamp});
            db.execSQL("UPDATE actual SET session_id=11 WHERE id=17");
            db.execSQL("INSERT INTO cardio_draft VALUES(1,'pending-cardio','13',NULL)");
            db.execSQL("INSERT INTO receipt VALUES('weight',11),('cardio',13)");
        }
        if (version >= 3) {
            db.execSQL("INSERT INTO daily_goal(day,kind,exercise,weight,reps,sets,minutes)"
                    + " VALUES(?,'weight',?,'40',10,2,0),(?,'cardio','',NULL,0,0,30)",
                    new Object[]{DAY.toString(), NAME, DAY.toString()});
        }
        if (version >= 4) db.execSQL("UPDATE daily_goal SET feedback='synthetic',citations='[]'");
        if (version >= 5) db.execSQL("UPDATE daily_goal SET revision=7");
    }

    private void checkMigration(int version) throws Exception {
        Context context = getTargetContext();
        File file = context.getDatabasePath("workouts.db");
        File clean = new File(getTargetContext().getCacheDir(), "catalog-clean.db");
        try (WorkoutStore store = new WorkoutStore(context);
             WorkoutStore fresh = new WorkoutStore(location(clean))) {
            check(!file.exists(), "requires an isolated synthetic fixture");
            try (Cursor absent = store.plan(NAME)) {
                check(!absent.moveToFirst() && !file.exists(), "empty plan created file");
            }
            List<String> before;
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                LegacyWorkoutFixture.create(db, version);
                seed(db, version);
                check(db.getVersion() == version && number(db, "SELECT COUNT(*) FROM sqlite_master "
                        + "WHERE name IN ('exercise_catalog','cardio_type')") == 0, "fixture shape " + version);
                before = projection(db, version);
            }
            byte[] original = Files.readAllBytes(file.toPath());
            checkReaders(context, store, version, version);
            checkPlan(store);
            check(store.openWeight() == (version >= 2 ? 12 : 0), "legacy open weight");
            check(store.latestReceipt("cardio") == (version >= 2 ? 13 : 0), "legacy cardio receipt");
            DailyGoals.Snapshot state = new DailyGoals(store).snapshot(NAME, "", "", DAY, ZONE);
            check(state.revision() == (version >= 5 ? 7 : version >= 3 ? 0 : -1), "legacy goal revision");
            check(Arrays.equals(original, Files.readAllBytes(file.toPath())), "read changed file " + version);

            SQLiteDatabase db = store.getWritableDatabase();
            check(db.getVersion() == 6 && projection(db, version).equals(before), "legacy projection changed");
            check(number(db, "SELECT COUNT(*) FROM exercise_catalog WHERE body_part IS NOT NULL") == 4,
                    "built-in catalog metadata");
            check(number(db, "SELECT COUNT(*) FROM exercise_catalog WHERE body_part IS NULL") == 1,
                    "unclassified historical metadata");
            check(number(db, "SELECT COUNT(*) FROM cardio_type") == 5, "fixed cardio seeds");
            check(number(db, "SELECT COUNT(*) FROM workout_session WHERE cardio_type_id IS NOT NULL") == 0,
                    "invented legacy cardio type");
            try (Cursor foreignKeys = db.rawQuery("PRAGMA foreign_key_check", null)) {
                check(!foreignKeys.moveToFirst(), "broken migrated reference");
            }
            checkPlan(store);
            checkReaders(context, store, 6, version);
            if (version == 5) check(schema(db).equals(schema(fresh.getWritableDatabase())), "fresh and migrated DDL");
            store.close();
            check(projection(store.getWritableDatabase(), version).equals(before), "repeat open changed rows");
        } finally {
            SQLiteDatabase.deleteDatabase(file);
            SQLiteDatabase.deleteDatabase(clean);
        }
    }

    private static void checkReaders(Context context, WorkoutStore store, int schema, int fixtureVersion) {
        DashboardHomeData.Dates dates = new DashboardHomeData.Dates(DAY, ZONE);
        DashboardHomeWorkouts.Snapshot home = DashboardHomeWorkouts.read(context, dates.range());
        DashboardHomeData.Volume volume = DashboardHomeData.volume(dates, home.aggregation(), home.parts());
        long cardio = fixtureVersion >= 2 ? 25 : 0;
        check(volume.current().volume().intValueExact() == 315 && volume.current().activeDays() == 1
                && volume.current().cardio() == cardio, "home read schema " + schema);
        try {
            DashboardAggregation.Snapshot comparison = new DashboardRepository(context).read(dates.range());
            check(schema >= 5 && comparison.days().get(DAY).cardioMinutes() == cardio, "strict dashboard v5/v6");
        } catch (SQLiteException expected) {
            check(schema < 5, "strict dashboard unexpectedly rejected supported schema " + schema);
        }
        ExerciseRecordsData records = new ExerciseRecordsRepository(context, new GoalAchievementRecords()).read(DAY, ZONE);
        check(records.exercise(NAME).latestSession.size() == 1 && records.dailyPlansAvailable == (schema >= 3),
                "records snapshot and plan availability");
        WorkoutTabStatus status = WorkoutTabStatus.read(context);
        check(status.openWeight() == (fixtureVersion >= 2 ? 12 : 0), "tab matches stored open weight state");
        CoachCardData coach = CoachCardData.read(context, DAY, ZONE);
        String coachFixture = " (schema=" + schema + ", fixture=v" + fixtureVersion
                + ", connection=" + coach.connection().status() + ", unavailable=" + coach.historyUnavailable()
                + ", latest=" + (coach.latest() == null ? "none" : coach.latest().date()) + ")";
        check(coach.connection().status() == CoachSettings.CardStatus.CONNECTED && !coach.historyUnavailable(),
                "coaching history reader" + coachFixture);
        check((coach.latest() != null) == (fixtureVersion >= 4), "coaching evidence availability" + coachFixture);
        try (CoachingStore coaching = new CoachingStore(context)) {
            FeedbackRepository.Result period = new FeedbackRepository(store, coaching).period(DAY, FeedbackRepository.Unit.DAY);
            check(period.current().sets() == 1 && period.current().minutes() == cardio
                    && period.current().full() == 5 && period.current().partial() == 2, "feedback totals schema " + schema);
        }
    }

    private void checkFailureAndRetry() {
        File file = new File(getTargetContext().getCacheDir(), "catalog-rollback.db");
        Context context = location(file);
        try (WorkoutStore store = new WorkoutStore(context)) {
            List<String> expected;
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                LegacyWorkoutFixture.create(db, 5);
                seed(db, 5);
                expected = projection(db, 5);
                db.execSQL("ALTER TABLE cardio_draft ADD COLUMN cardio_type_id INTEGER");
            }
            try {
                store.getWritableDatabase();
                throw new AssertionError("conflicting ALTER was accepted");
            } catch (SQLiteException expectedFailure) {
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                    check(db.getVersion() == 5 && projection(db, 5).equals(expected), "partial migration");
                    check(number(db, "SELECT COUNT(*) FROM sqlite_master WHERE name='exercise_catalog'") == 0,
                            "metadata CREATE survived rollback");
                    db.execSQL("ALTER TABLE cardio_draft DROP COLUMN cardio_type_id");
                }
            }
            check(projection(store.getWritableDatabase(), 5).equals(expected), "retry changed records");
            store.close();
            try (SQLiteOpenHelper old = new SQLiteOpenHelper(context, "workouts.db", null, 5) {
                @Override public void onCreate(SQLiteDatabase db) { throw new AssertionError("missing fixture"); }
                @Override public void onUpgrade(SQLiteDatabase db, int from, int to) { throw new AssertionError("upgrade"); }
            }) {
                try {
                    old.getWritableDatabase();
                    throw new AssertionError("v5 helper accepted v6");
                } catch (SQLiteException expectedFailure) {
                    check(projection(store.getWritableDatabase(), 5).equals(expected), "downgrade altered rows");
                }
            }
        } finally {
            SQLiteDatabase.deleteDatabase(file);
        }
    }

    private static void checkPlan(WorkoutStore store) {
        try (Cursor plan = store.plan(NAME)) {
            check(plan.moveToFirst() && "45".equals(plan.getString(0)) && plan.getInt(1) == 10, "initial plan");
        }
    }

    private static List<String> schema(SQLiteDatabase db) {
        List<String> rows = new ArrayList<>();
        capture(db, "SELECT name,sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY name", rows);
        return rows;
    }

    private static List<String> projection(SQLiteDatabase db, int version) {
        List<String> rows = new ArrayList<>();
        capture(db, "SELECT * FROM exercise ORDER BY name", rows);
        capture(db, "SELECT id,exercise,weight,reps,partial,recorded_at" + (version >= 2 ? ",session_id" : "")
                + " FROM actual ORDER BY id", rows);
        if (version >= 2) {
            capture(db, "SELECT id,kind,request_key,ended_at,cardio_minutes FROM workout_session ORDER BY id", rows);
            capture(db, "SELECT slot,request_key,input,receipt_id FROM cardio_draft ORDER BY slot", rows);
            capture(db, "SELECT * FROM receipt ORDER BY kind", rows);
        }
        if (version >= 3) {
            capture(db, "SELECT day,kind,exercise,weight,reps,sets,minutes"
                    + (version >= 4 ? ",feedback,citations" : "") + (version >= 5 ? ",revision" : "")
                    + " FROM daily_goal ORDER BY day,kind,exercise", rows);
        }
        return rows;
    }

    private static void capture(SQLiteDatabase db, String query, List<String> rows) {
        try (Cursor cursor = db.rawQuery(query, null)) {
            while (cursor.moveToNext()) {
                List<String> fields = new ArrayList<>();
                for (int column = 0; column < cursor.getColumnCount(); column++) fields.add(cursor.getString(column));
                rows.add(fields.toString());
            }
        }
    }

    private static long number(SQLiteDatabase db, String query) {
        try (Cursor cursor = db.rawQuery(query, null)) {
            check(cursor.moveToFirst(), query);
            return cursor.getLong(0);
        }
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
