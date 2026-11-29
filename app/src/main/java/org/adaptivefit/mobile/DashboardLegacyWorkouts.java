package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;

import java.io.File;
import java.math.BigDecimal;

/** Dashboard projection of data from app versions before the current workout schema. */
final class DashboardLegacyWorkouts {
    private DashboardLegacyWorkouts() {}

    static DashboardAggregation.Snapshot read(Context context, DashboardDateRange range, SQLiteException original) {
        File path = new File(context.getDataDir(), "databases/workouts.db");
        if (!path.exists()) throw original;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read legacy workout records"); })) {
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    DashboardAggregation.Snapshot snapshot = readSnapshot(db, range, original);
                    db.setTransactionSuccessful();
                    return snapshot;
                } finally {
                    db.endTransaction();
                }
            }
            // As in DashboardRepository, keep cursor-window refills on the same read-only connection.
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT dashboard_legacy");
            DashboardAggregation.Snapshot snapshot = readSnapshot(db, range, original);
            db.execSQL("RELEASE SAVEPOINT dashboard_legacy");
            return snapshot;
        }
    }

    private static DashboardAggregation.Snapshot readSnapshot(SQLiteDatabase db, DashboardDateRange range,
                                                               SQLiteException original) {
        int version = db.getVersion();
        if (version < 1 || version > 4) throw original;
        String from = Long.toString(range.from()), until = Long.toString(range.until());
        DashboardAggregation.Builder result = new DashboardAggregation.Builder(range);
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
        return result.build();
    }
}
