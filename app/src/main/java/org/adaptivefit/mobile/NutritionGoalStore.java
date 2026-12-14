package org.adaptivefit.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import java.util.function.Supplier;

final class NutritionGoalStore {
    static final String DATABASE = "nutrition_goals.db";
    static final String TABLE = "nutrition_goals";
    private static final int VERSION = 1;
    private static final String CREATE_TABLE = "CREATE TABLE " + TABLE + " (effective_day INTEGER PRIMARY KEY,"
            + " purpose TEXT, calories_kcal TEXT, carbohydrate_g TEXT, protein_g TEXT, fat_g TEXT)";
    private static final String[] COLUMNS = {"effective_day", "purpose", "calories_kcal",
            "carbohydrate_g", "protein_g", "fat_g"};
    private static final String SELECT = "SELECT " + String.join(", ", COLUMNS) + " FROM " + TABLE;

    enum Status { ACTIVE, ABSENT, UNREADABLE }
    enum SaveResult { SAVED, DATE_CHANGED, FAILED }

    record DayGoal(LocalDate day, Status status, LocalDate effectiveDay, NutritionGoal goal) {}
    record ScheduledChange(LocalDate effectiveDay, boolean unreadable) {}
    private record Entry(LocalDate day, NutritionGoal goal) {}

    private NutritionGoalStore() {}

    /** Reads a dated target without creating a database or changing the file on a read failure. */
    static synchronized DayGoal readForDay(Context context, LocalDate day) {
        try {
            File path = path(context);
            if (path.exists()) {
                try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READONLY)) {
                    requireSchema(db);
                    Entry entry = find(db, day, false);
                    if (entry != null && entry.goal() != null) {
                        return new DayGoal(day, Status.ACTIVE, entry.day(), entry.goal());
                    }
                }
            }
            return new DayGoal(day, Status.ABSENT, null, null);
        } catch (RuntimeException failure) {
            return new DayGoal(day, Status.UNREADABLE, null, null);
        }
    }

    static synchronized ScheduledChange readNextAfter(Context context, LocalDate day) {
        try {
            File path = path(context);
            if (!path.exists()) return new ScheduledChange(null, false);
            try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READONLY)) {
                requireSchema(db);
                Entry next = find(db, day, true);
                return new ScheduledChange(next == null ? null : next.day(), false);
            }
        } catch (RuntimeException failure) {
            return new ScheduledChange(null, true);
        }
    }

    static SaveResult write(Context context, LocalDate day, NutritionGoal goal) {
        return write(context, day, goal, LocalDate::now);
    }

    static SaveResult write(Context context, LocalDate day, NutritionGoal goal, Supplier<LocalDate> today) {
        return save(context, day, Objects.requireNonNull(goal), today);
    }

    static SaveResult clear(Context context, LocalDate day) {
        return clear(context, day, LocalDate::now);
    }

    static SaveResult clear(Context context, LocalDate day, Supplier<LocalDate> today) {
        return save(context, day, null, today);
    }

    private static synchronized SaveResult save(Context context, LocalDate day, NutritionGoal goal,
                                                Supplier<LocalDate> today) {
        NutritionCoaching.beginChange();
        try {
            try {
                if (day.isBefore(today.get())) return SaveResult.DATE_CHANGED;
                File path = path(context);
                if (!path.exists()) return saveFirst(path, day, goal, today);

                // Reject an unsupported schema or malformed effective row before opening for writes.
                try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READONLY)) {
                    requireSchema(db);
                    find(db, day, false);
                }
                try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READWRITE)) {
                    return writeRow(db, day, goal, today, false);
                }
            } catch (IOException | ErrnoException | RuntimeException failure) {
                return SaveResult.FAILED;
            }
        } finally {
            NutritionCoaching.endChange();
        }
    }

    private static SaveResult saveFirst(File path, LocalDate day, NutritionGoal goal, Supplier<LocalDate> today)
            throws IOException, ErrnoException {
        File parent = path.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) return SaveResult.FAILED;
        File pending = File.createTempFile(DATABASE + "-", ".pending", parent);
        try {
            try (SQLiteDatabase db = open(pending, SQLiteDatabase.OPEN_READWRITE)) {
                db.disableWriteAheadLogging();
                SaveResult result = writeRow(db, day, goal, today, true);
                if (result != SaveResult.SAVED) return result;
            }
            if (day.isBefore(today.get())) return SaveResult.DATE_CHANGED;
            // Keep the process-wide store lock through publication, as for first energy settings.
            if (path.exists()) return SaveResult.FAILED;
            Os.rename(pending.getPath(), path.getPath());
            return SaveResult.SAVED;
        } finally {
            SQLiteDatabase.deleteDatabase(pending);
        }
    }

    private static SaveResult writeRow(SQLiteDatabase db, LocalDate day, NutritionGoal goal,
                                       Supplier<LocalDate> today, boolean initial) {
        db.beginTransaction();
        try {
            if (initial) create(db);
            requireSchema(db);
            if (!initial) find(db, day, false);
            if (day.isBefore(today.get())) return SaveResult.DATE_CHANGED;
            db.replaceOrThrow(TABLE, null, values(day, goal));
            db.setTransactionSuccessful();
            return SaveResult.SAVED;
        } finally {
            db.endTransaction();
        }
    }

    static File path(Context context) {
        return new File(context.getApplicationContext().getDataDir(), "databases/" + DATABASE);
    }

    private static SQLiteDatabase open(File path, int flags) {
        return SQLiteDatabase.openDatabase(path.getPath(), null, flags | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot open nutrition goals"); });
    }

    private static void create(SQLiteDatabase db) {
        db.execSQL(CREATE_TABLE);
        db.setVersion(VERSION);
    }

    private static void requireSchema(SQLiteDatabase db) {
        if (db.getVersion() != VERSION) throw malformed();
        // The v1 table has no additional constraints, indexes or triggers that could affect other dates.
        try (Cursor row = db.rawQuery(
                "SELECT type, name, sql FROM sqlite_master WHERE tbl_name = ? COLLATE NOCASE",
                new String[]{TABLE})) {
            if (!row.moveToFirst() || !"table".equals(row.getString(0)) || !TABLE.equals(row.getString(1))
                    || !CREATE_TABLE.equals(row.getString(2)) || row.moveToNext()) throw malformed();
        }
    }

    private static Entry find(SQLiteDatabase db, LocalDate day, boolean next) {
        String order = next ? " WHERE effective_day > ? ORDER BY effective_day ASC LIMIT 1"
                : " WHERE effective_day <= ? ORDER BY effective_day DESC LIMIT 1";
        try (Cursor row = db.rawQuery(SELECT + order, new String[]{Long.toString(day.toEpochDay())})) {
            if (!row.moveToFirst()) return null;
            if (row.getType(0) != Cursor.FIELD_TYPE_INTEGER) throw malformed();
            LocalDate applied = LocalDate.ofEpochDay(row.getLong(0));
            String purpose = text(row, 1);
            BigDecimal calories = quantity(row, 2);
            BigDecimal carbohydrate = quantity(row, 3);
            BigDecimal protein = quantity(row, 4);
            BigDecimal fat = quantity(row, 5);
            if (purpose != null) {
                return new Entry(applied, new NutritionGoal(NutritionGoal.Purpose.valueOf(purpose),
                        calories, carbohydrate, protein, fat));
            }
            if (calories != null || carbohydrate != null || protein != null || fat != null) throw malformed();
            return new Entry(applied, null);
        }
    }

    private static BigDecimal quantity(Cursor row, int index) {
        String value = text(row, index);
        return value == null ? null : NutritionGoal.parseQuantity(value);
    }

    private static String text(Cursor row, int index) {
        if (row.isNull(index)) return null;
        if (row.getType(index) != Cursor.FIELD_TYPE_STRING) throw malformed();
        return row.getString(index);
    }

    private static SQLiteException malformed() {
        return new SQLiteException("Invalid nutrition goal storage");
    }

    private static ContentValues values(LocalDate day, NutritionGoal goal) {
        ContentValues values = new ContentValues();
        values.put("effective_day", day.toEpochDay());
        // The v1 identifiers and units remain stable across localizations.
        values.put("purpose", goal == null ? null : goal.purpose().name());
        values.put("calories_kcal", goal == null || goal.calories() == null ? null : goal.calories().toPlainString());
        values.put("carbohydrate_g",
                goal == null || goal.carbohydrate() == null ? null : goal.carbohydrate().toPlainString());
        values.put("protein_g", goal == null || goal.protein() == null ? null : goal.protein().toPlainString());
        values.put("fat_g", goal == null || goal.fat() == null ? null : goal.fat().toPlainString());
        return values;
    }
}
