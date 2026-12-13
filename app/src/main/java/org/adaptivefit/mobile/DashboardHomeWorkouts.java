package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;
import android.os.Looper;

import java.io.File;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.adaptivefit.mobile.DashboardHomeData.*;

/** Reads the actual sets and completed cardio used by the home dashboard. */
final class DashboardHomeWorkouts {
    private DashboardHomeWorkouts() {}

    record Snapshot(DashboardAggregation.Snapshot aggregation, Map<String, ExerciseBodyPart> parts,
                    boolean completedCardioSupported) {}

    // Independent of the weekly charts. Read the open session, plan and totals in one snapshot.
    static Today today(Context context, Dates dates, Input input) {
        if (!ExerciseCatalog.hasDatabaseDirectory(context)) return Today.EMPTY;
        DashboardDateRange day = DashboardDateRange.day(dates.today(), dates.zone());
        try (WorkoutStore store = new WorkoutStore(context)) {
            return store.read((db, version) -> {
                if (db == null) return Today.EMPTY;
                WorkoutTabStatus status = WorkoutTabStatus.read(db, version);
                Cardio cardio = status.draft() != null && status.draft().protectedInput()
                        ? new Cardio(status.draft(), status.cardioSummary(context)) : null;
                String[] range = {Long.toString(day.from()), Long.toString(day.until())};
                long sets = scalar(db, "SELECT COUNT(*) FROM actual WHERE recorded_at>=? AND recorded_at<?", range);
                long minutes = version < 2 ? 0 : scalar(db, "SELECT SUM(cardio_minutes) FROM workout_session"
                        + " WHERE kind='cardio' AND ended_at>=? AND ended_at<?", range);
                boolean history = scalar(db, "SELECT EXISTS(SELECT 1 FROM actual)") != 0
                        || (version >= 2 && scalar(db, "SELECT EXISTS(SELECT 1 FROM workout_session"
                        + " WHERE kind='cardio')") != 0);
                long session = status.openWeight();
                String name = input != null && input.editing() ? input.name() : null;
                if (session != 0 && name == null) {
                    try (Cursor row = db.rawQuery("SELECT exercise FROM actual WHERE session_id=?"
                            + " ORDER BY id DESC LIMIT 1", new String[]{Long.toString(session)})) {
                        if (row.moveToFirst()) name = row.getString(0);
                    }
                }
                Weight weight = null;
                boolean hidden = false;
                if (name != null) {
                    List<ExerciseCatalog.Entry> entries = ExerciseCatalog.entries(context.getResources(), db, version);
                    hidden = !ExerciseCatalog.isVisible(entries, name);
                    if (!hidden) weight = weight(db, version, day, session, name, input);
                }
                return new Today(history, sets, minutes, weight, cardio, hidden, status.cardioError());
            });
        }
    }

    private static long scalar(SQLiteDatabase db, String sql, String... args) {
        try (Cursor row = db.rawQuery(sql, args)) {
            row.moveToFirst();
            return row.getLong(0);
        }
    }

    private static Weight weight(SQLiteDatabase db, int version, DashboardDateRange day, long session,
                                 String name, Input input) {
        SetValues last = null;
        if (session != 0) {
            try (Cursor row = db.rawQuery("SELECT weight,reps FROM actual WHERE session_id=? AND exercise=?"
                    + " ORDER BY id DESC LIMIT 1", new String[]{Long.toString(session), name})) {
                if (row.moveToFirst()) last = values(row);
            }
        }
        if (input != null && name.equals(input.name())) {
            if (input.editing()) return new Weight(session, name, last, input.values(), true);
            // MainActivity keeps an idle input only until the day or daily target changes.
            if (day.start().equals(input.day()) && sameTarget(db, version, input)) {
                return new Weight(session, name, last, input.values(), false);
            }
        }
        try (Cursor plan = WorkoutStore.plan(db, version, name, day.start())) {
            if (!plan.moveToFirst()) throw new SQLiteException("Missing exercise plan");
            return new Weight(session, name, last, values(plan), false);
        }
    }

    private static boolean sameTarget(SQLiteDatabase db, int version, Input input) {
        if (version < 3) return input.target() == null;
        try (Cursor row = db.rawQuery("SELECT weight,reps,sets,minutes FROM daily_goal"
                + " WHERE day=? AND kind='weight' AND exercise=?",
                new String[]{input.day().toString(), input.name()})) {
            if (!row.moveToFirst()) return input.target() == null;
            return new DailyCoach.Target(new BigDecimal(row.getString(0)), row.getInt(1), row.getInt(2),
                    row.getInt(3)).equals(input.target());
        }
    }

    private static SetValues values(Cursor row) {
        return new SetValues(new BigDecimal(row.getString(0)).toPlainString(), row.getInt(1));
    }

    static Snapshot read(Context context, DashboardDateRange range) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Dashboard database reads require a worker thread");
        }
        DashboardAggregation.Builder result = new DashboardAggregation.Builder(range);
        File path = new File(context.getDataDir(), "databases/workouts.db");
        if (!path.exists()) {
            return new Snapshot(result.build(), ExerciseBodyPart.forCatalog(context.getResources()), true);
        }
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read workout records"); })) {
            Map<String, ExerciseBodyPart> parts;
            int version;
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    version = readVersion(db);
                    parts = readActuals(context, db, range, result, version);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } else {
                // Keep cursor-window refills on the same read-only connection.
                db.disableWriteAheadLogging();
                db.execSQL("SAVEPOINT dashboard_home");
                version = readVersion(db);
                parts = readActuals(context, db, range, result, version);
                db.execSQL("RELEASE SAVEPOINT dashboard_home");
            }
            return new Snapshot(result.build(), parts, version >= 2);
        }
    }

    private static int readVersion(SQLiteDatabase db) {
        int version = db.getVersion();
        if (version < 1 || version > WorkoutStore.VERSION) throw new SQLiteException("Unsupported workout database schema");
        return version;
    }

    private static Map<String, ExerciseBodyPart> readActuals(Context context, SQLiteDatabase db,
            DashboardDateRange range, DashboardAggregation.Builder result, int version) {
        String from = Long.toString(range.from()), until = Long.toString(range.until());
        try (Cursor sets = db.rawQuery("SELECT id,recorded_at,exercise,weight,reps,partial FROM actual"
                + " WHERE recorded_at>=? AND recorded_at<? ORDER BY recorded_at,id", new String[]{from, until})) {
            while (sets.moveToNext()) {
                result.set(sets.getLong(0), sets.getLong(1), sets.getString(2),
                        new BigDecimal(sets.getString(3)), sets.getInt(4), sets.getInt(5));
            }
        }
        if (version >= 2) {
            try (Cursor cardio = db.rawQuery("SELECT ended_at,cardio_minutes FROM workout_session"
                    + " WHERE kind='cardio' AND ended_at>=? AND ended_at<?", new String[]{from, until})) {
                while (cardio.moveToNext()) result.cardio(cardio.getLong(0), cardio.getLong(1));
            }
        }
        return ExerciseCatalog.parts(context.getResources(), db, version);
    }
}
