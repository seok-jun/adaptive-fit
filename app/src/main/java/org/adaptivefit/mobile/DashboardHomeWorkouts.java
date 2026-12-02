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
import java.util.Map;

/** Reads the actual sets and completed cardio used by the home dashboard. */
final class DashboardHomeWorkouts {
    private DashboardHomeWorkouts() {}

    record Snapshot(DashboardAggregation.Snapshot aggregation, Map<String, ExerciseBodyPart> parts) {}

    static Snapshot read(Context context, DashboardDateRange range) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Dashboard database reads require a worker thread");
        }
        DashboardAggregation.Builder result = new DashboardAggregation.Builder(range);
        File path = new File(context.getDataDir(), "databases/workouts.db");
        if (!path.exists()) return new Snapshot(result.build(), ExerciseBodyPart.forCatalog(context.getResources()));
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read workout records"); })) {
            Map<String, ExerciseBodyPart> parts;
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    parts = readActuals(context, db, range, result);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } else {
                // Keep cursor-window refills on the same read-only connection.
                db.disableWriteAheadLogging();
                db.execSQL("SAVEPOINT dashboard_home");
                parts = readActuals(context, db, range, result);
                db.execSQL("RELEASE SAVEPOINT dashboard_home");
            }
            return new Snapshot(result.build(), parts);
        }
    }

    private static Map<String, ExerciseBodyPart> readActuals(Context context, SQLiteDatabase db,
            DashboardDateRange range, DashboardAggregation.Builder result) {
        int version = db.getVersion();
        if (version < 1 || version > WorkoutStore.VERSION) throw new SQLiteException("Unsupported workout database schema");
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
