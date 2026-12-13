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
import java.time.LocalDate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel;
import org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup;

final class EnergyEstimateSettingsStore {
    static final String DATABASE = "energy_estimate.db";
    static final String TABLE = "estimate_settings";
    private static final int VERSION = 1;
    private static final Pattern AGE = Pattern.compile("[0-9]+");
    private static final String SELECT = "SELECT effective_day, applicable, age_years, equation_group, activity_level"
            + " FROM " + TABLE;

    record Settings(boolean applicable, Integer age, EquationGroup group, ActivityLevel level) {
        static final Settings NOT_APPLICABLE = new Settings(false, null, null, null);

        static Settings fromInput(boolean applicable, String ageText, EquationGroup group, ActivityLevel level) {
            String trimmed = ageText.trim();
            Integer age = null;
            if (!trimmed.isEmpty()) {
                if (!AGE.matcher(trimmed).matches()) throw new IllegalArgumentException("Invalid age");
                try {
                    age = Integer.valueOf(trimmed);
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("Invalid age");
                }
            }
            if (!applicable || (age != null && age < EnergyExpenditureCalculator.ADULT_AGE)) {
                return NOT_APPLICABLE;
            }
            return new Settings(true, age, group, level);
        }
    }

    record Entry(LocalDate day, Settings settings) {}

    enum SaveResult { SAVED, DATE_CHANGED, FAILED }

    private EnergyEstimateSettingsStore() {}

    /** An absent file or date is distinct from an unreadable or malformed settings entry. */
    static synchronized Entry read(Context context, LocalDate date) {
        File path = path(context);
        if (!path.exists()) return null;
        try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READONLY)) {
            requireVersion(db);
            return latest(db, date);
        }
    }

    static SaveResult save(Context context, LocalDate day, Settings settings) {
        return save(context, day, settings, LocalDate::now);
    }

    static synchronized SaveResult save(Context context, LocalDate day, Settings settings, Supplier<LocalDate> today) {
        NutritionCoaching.beginChange();
        try {
            try {
                if (!day.equals(today.get())) return SaveResult.DATE_CHANGED;
                File path = path(context);
                if (!path.exists()) return saveFirst(path, day, settings, today);

                // Reject a damaged latest entry before opening the existing file for writes.
                try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READONLY)) {
                    requireVersion(db);
                    Entry newest = latest(db, null);
                    if (newest != null && day.isBefore(newest.day())) return SaveResult.DATE_CHANGED;
                }
                try (SQLiteDatabase db = open(path, SQLiteDatabase.OPEN_READWRITE)) {
                    return writeSettings(db, day, settings, today, false);
                }
            } catch (IOException | ErrnoException | RuntimeException failure) {
                return SaveResult.FAILED;
            }
        } finally {
            NutritionCoaching.endChange();
        }
    }

    private static SaveResult saveFirst(File path, LocalDate day, Settings settings, Supplier<LocalDate> today)
            throws IOException, ErrnoException {
        File parent = path.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) return SaveResult.FAILED;

        File pending = File.createTempFile(DATABASE + "-", ".pending", parent);
        try {
            try (SQLiteDatabase db = open(pending, SQLiteDatabase.OPEN_READWRITE)) {
                db.disableWriteAheadLogging();
                SaveResult result = writeSettings(db, day, settings, today, true);
                if (result != SaveResult.SAVED) return result;
            }
            if (!day.equals(today.get())) return SaveResult.DATE_CHANGED;
            // Hold the store lock through publication so no app writer can replace an existing database.
            if (path.exists()) return SaveResult.FAILED;
            Os.rename(pending.getPath(), path.getPath());
            return SaveResult.SAVED;
        } finally {
            SQLiteDatabase.deleteDatabase(pending);
        }
    }

    private static SaveResult writeSettings(SQLiteDatabase db, LocalDate day, Settings settings,
                                            Supplier<LocalDate> today, boolean initial) {
        db.beginTransaction();
        try {
            if (initial) create(db);
            requireVersion(db);
            Entry newest = initial ? null : latest(db, null);
            if (!day.equals(today.get()) || (newest != null && day.isBefore(newest.day()))) {
                return SaveResult.DATE_CHANGED;
            }
            db.replaceOrThrow(TABLE, null, values(day, settings));
            db.setTransactionSuccessful();
            return SaveResult.SAVED;
        } finally {
            db.endTransaction();
        }
    }

    private static File path(Context context) {
        return new File(context.getDataDir(), "databases/" + DATABASE);
    }

    private static SQLiteDatabase open(File path, int flags) {
        return SQLiteDatabase.openDatabase(path.getPath(), null, flags,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot open energy estimate settings"); });
    }

    private static void create(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE + " (effective_day INTEGER PRIMARY KEY,"
                + " applicable INTEGER NOT NULL, age_years INTEGER, equation_group TEXT, activity_level TEXT)");
        db.setVersion(VERSION);
    }

    private static void requireVersion(SQLiteDatabase db) {
        if (db.getVersion() != VERSION) throw new SQLiteException("Unsupported energy estimate settings schema");
    }

    private static Entry latest(SQLiteDatabase db, LocalDate day) {
        String where = day == null ? "" : " WHERE effective_day <= ?";
        String[] args = day == null ? null : new String[]{Long.toString(day.toEpochDay())};
        try (Cursor row = db.rawQuery(SELECT + where + " ORDER BY effective_day DESC LIMIT 1", args)) {
            return row.moveToFirst() ? decode(row) : null;
        }
    }

    private static Entry decode(Cursor row) {
        if (row.getType(0) != Cursor.FIELD_TYPE_INTEGER || row.getType(1) != Cursor.FIELD_TYPE_INTEGER) {
            throw malformed();
        }
        LocalDate day;
        try {
            day = LocalDate.ofEpochDay(row.getLong(0));
        } catch (java.time.DateTimeException invalid) {
            throw malformed();
        }
        long applicable = row.getLong(1);
        Integer age = null;
        if (!row.isNull(2)) {
            if (row.getType(2) != Cursor.FIELD_TYPE_INTEGER) throw malformed();
            long years = row.getLong(2);
            if (years < EnergyExpenditureCalculator.ADULT_AGE || years > Integer.MAX_VALUE) throw malformed();
            age = (int) years;
        }
        EquationGroup group = option(row, 3, EquationGroup.class);
        ActivityLevel level = option(row, 4, ActivityLevel.class);
        if ((applicable != 0 && applicable != 1) || (applicable == 0 && (age != null || group != null || level != null))) {
            throw malformed();
        }
        return new Entry(day, new Settings(applicable == 1, age, group, level));
    }

    // Enum names are the v1 persisted identifiers. Keep them stable across UI label changes.
    private static <T extends Enum<T>> T option(Cursor row, int index, Class<T> type) {
        if (row.isNull(index)) return null;
        if (row.getType(index) != Cursor.FIELD_TYPE_STRING) throw malformed();
        try {
            return Enum.valueOf(type, row.getString(index));
        } catch (IllegalArgumentException invalid) {
            throw malformed();
        }
    }

    private static SQLiteException malformed() {
        return new SQLiteException("Malformed energy estimate settings");
    }

    private static ContentValues values(LocalDate day, Settings settings) {
        ContentValues values = new ContentValues();
        values.put("effective_day", day.toEpochDay());
        values.put("applicable", settings.applicable() ? 1 : 0);
        values.put("age_years", settings.age());
        values.put("equation_group", settings.group() == null ? null : settings.group().name());
        values.put("activity_level", settings.level() == null ? null : settings.level().name());
        return values;
    }
}
