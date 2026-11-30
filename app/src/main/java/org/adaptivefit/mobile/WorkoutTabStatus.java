package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;

import java.io.File;

/** The existing workout actions can be offered without opening a writable store. */
record WorkoutTabStatus(long openWeight, String cardioDraft, long weightReceipt, long cardioReceipt) {
    private static final WorkoutTabStatus EMPTY = new WorkoutTabStatus(0, null, 0, 0);

    static WorkoutTabStatus read(Context context) {
        File file = new File(context.getDataDir(), "databases/workouts.db");
        if (!file.isFile()) return EMPTY;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read workout actions"); })) {
            int version = db.getVersion();
            if (version == 1) return EMPTY;
            if (version < 2 || version > WorkoutStore.VERSION) throw new SQLiteException("Unsupported workout database schema");
            try (Cursor row = db.rawQuery("SELECT"
                    + " (SELECT id FROM workout_session WHERE kind='weight' AND ended_at IS NULL),"
                    + " (SELECT request_key FROM cardio_draft WHERE slot=1 AND receipt_id IS NULL),"
                    + " (SELECT session_id FROM receipt WHERE kind='weight'),"
                    + " (SELECT session_id FROM receipt WHERE kind='cardio')", null)) {
                return row.moveToFirst() ? new WorkoutTabStatus(row.getLong(0), row.getString(1),
                        row.getLong(2), row.getLong(3)) : EMPTY;
            }
        }
    }
}
