package org.adaptivefit.mobile;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Independent v1–5 fixture, using the DDL present before the catalog. */
final class LegacyWorkoutFixture {
    private LegacyWorkoutFixture() {}

    static void create(SQLiteDatabase db, int version) {
        db.execSQL("CREATE TABLE exercise (name TEXT PRIMARY KEY, weight TEXT NOT NULL, "
                + "goal INTEGER NOT NULL CHECK(goal BETWEEN 1 AND 100))");
        db.execSQL("CREATE TABLE actual (id INTEGER PRIMARY KEY, "
                + "exercise TEXT NOT NULL REFERENCES exercise(name), weight TEXT NOT NULL, "
                + "reps INTEGER NOT NULL CHECK(reps BETWEEN 1 AND 100), "
                + "partial INTEGER NOT NULL CHECK(partial BETWEEN 0 AND reps), recorded_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX actual_exercise ON actual(exercise, id)");
        if (version >= 2) sessions(db);
        if (version >= 3) dailyGoals(db);
        if (version >= 4) feedback(db);
        if (version >= 5) db.execSQL("ALTER TABLE daily_goal ADD COLUMN revision INTEGER NOT NULL DEFAULT 0");
        db.setVersion(version);
    }

    private static void sessions(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE workout_session (id INTEGER PRIMARY KEY, kind TEXT NOT NULL, "
                + "request_key TEXT NOT NULL UNIQUE, ended_at INTEGER, cardio_minutes INTEGER, "
                + "CHECK((kind='weight' AND cardio_minutes IS NULL) OR "
                + "(kind='cardio' AND ended_at IS NOT NULL AND cardio_minutes IS NOT NULL "
                + "AND typeof(cardio_minutes)='integer' AND cardio_minutes BETWEEN 1 AND 2147483647)))");
        db.execSQL("CREATE UNIQUE INDEX open_weight ON workout_session(kind) WHERE ended_at IS NULL");
        db.execSQL("ALTER TABLE actual ADD COLUMN session_id INTEGER REFERENCES workout_session(id)");
        db.execSQL("CREATE INDEX actual_time ON actual(recorded_at)");
        db.execSQL("CREATE INDEX actual_session ON actual(session_id)");
        db.execSQL("CREATE INDEX session_end ON workout_session(kind,ended_at,id)");
        db.execSQL("CREATE TABLE cardio_draft (slot INTEGER PRIMARY KEY CHECK(slot=1), "
                + "request_key TEXT UNIQUE NOT NULL,input TEXT NOT NULL,receipt_id INTEGER REFERENCES workout_session(id))");
        db.execSQL("CREATE TABLE receipt (kind TEXT PRIMARY KEY, session_id INTEGER NOT NULL REFERENCES workout_session(id))");
    }

    private static void dailyGoals(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE daily_goal (day TEXT NOT NULL, kind TEXT NOT NULL, exercise TEXT NOT NULL,"
                + " weight TEXT, reps INTEGER NOT NULL, sets INTEGER NOT NULL, minutes INTEGER NOT NULL,"
                + " PRIMARY KEY(day,kind,exercise),"
                + " CHECK((kind='weight' AND exercise<>'' AND weight IS NOT NULL AND reps BETWEEN 1 AND 100"
                + " AND sets>0 AND minutes=0) OR (kind='cardio' AND exercise='' AND weight IS NULL"
                + " AND reps=0 AND sets=0 AND minutes>0)))");
    }

    private static void feedback(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE daily_goal ADD COLUMN feedback TEXT");
        db.execSQL("ALTER TABLE daily_goal ADD COLUMN citations TEXT");
    }

    /** Rebuilds only the synthetic test fixture with an earlier schema and the same projected rows. */
    static void project(Context target, int version) throws IOException {
        File source = target.getDatabasePath("workouts.db");
        File older = new File(target.getCacheDir(), "legacy-workouts.db");
        try {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(older, null)) {
                create(db, version);
                db.execSQL("ATTACH DATABASE ? AS current_workouts", new Object[]{source.getPath()});
                db.execSQL("INSERT INTO exercise SELECT * FROM current_workouts.exercise");
                db.execSQL("INSERT INTO workout_session SELECT id,kind,request_key,ended_at,cardio_minutes"
                        + " FROM current_workouts.workout_session");
                db.execSQL("INSERT INTO actual SELECT * FROM current_workouts.actual");
                db.execSQL("INSERT INTO cardio_draft SELECT slot,request_key,input,receipt_id"
                        + " FROM current_workouts.cardio_draft");
                db.execSQL("INSERT INTO receipt SELECT * FROM current_workouts.receipt");
                if (version >= 3) {
                    String columns = "day,kind,exercise,weight,reps,sets,minutes";
                    if (version >= 4) columns += ",feedback,citations";
                    db.execSQL("INSERT INTO daily_goal SELECT " + columns + " FROM current_workouts.daily_goal");
                }
                db.execSQL("DETACH DATABASE current_workouts");
            }
            if (!target.deleteDatabase("workouts.db")) throw new IOException("Cannot replace synthetic workout fixture");
            Files.move(older.toPath(), source.toPath());
        } finally {
            SQLiteDatabase.deleteDatabase(older);
        }
    }
}
