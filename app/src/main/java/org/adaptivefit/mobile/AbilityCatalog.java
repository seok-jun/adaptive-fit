package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;

import java.io.File;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class AbilityCatalog {
    // Cardio has one common subject until the exercise management lane supplies type IDs.
    static final String COMMON_CARDIO = "common";
    private static final ExerciseRecordsData.Category CARDIO = ExerciseRecordsData.Category.cardio(null);

    record Snapshot(List<String> weights, boolean catalogFailed, ExerciseRecordsData records) {
        BigDecimal weightEstimate(String exercise) {
            ExerciseRecordsData.Exercise result = records == null ? null : records.exercise(exercise);
            return result == null ? null : result.key.oneRepMax();
        }

        Double cardioAverage() {
            ExerciseRecordsData.Cardio result = records == null ? null : records.cardio(CARDIO);
            return result == null ? null : result.average();
        }
    }

    private AbilityCatalog() {}

    static Snapshot read(Context context, LocalDate today, ZoneId zone) {
        Set<String> weights = new LinkedHashSet<>(Arrays.asList(context.getResources().getStringArray(R.array.exercises)));
        boolean catalogFailed = false;
        try {
            readWeights(context, weights);
        } catch (SQLiteException failure) {
            catalogFailed = true;
        }
        ExerciseRecordsData records;
        try {
            records = new ExerciseRecordsRepository(context).read(today, zone);
        } catch (RuntimeException failure) {
            records = null;
        }
        return new Snapshot(Collections.unmodifiableList(new ArrayList<>(weights)), catalogFailed, records);
    }

    private static void readWeights(Context context, Set<String> weights) {
        File path = new File(context.getDataDir(), "databases/workouts.db");
        Set<String> names = new LinkedHashSet<>();
        if (!path.isFile()) return;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read exercise catalog"); })) {
            try (Cursor cursor = db.rawQuery("SELECT name FROM exercise ORDER BY name", null)) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    if (name != null && !name.trim().isEmpty()) names.add(name);
                }
            }
            Set<String> hidden = new LinkedHashSet<>();
            if (hasVisibility(db)) {
                try (Cursor cursor = db.rawQuery("SELECT name FROM exercise_catalog WHERE hidden = 1", null)) {
                    while (cursor.moveToNext()) hidden.add(cursor.getString(0));
                }
            }
            weights.addAll(names);
            weights.removeAll(hidden);
        }
    }

    private static boolean hasVisibility(SQLiteDatabase db) {
        try (Cursor columns = db.rawQuery("PRAGMA table_info(exercise_catalog)", null)) {
            int name = columns.getColumnIndexOrThrow("name");
            while (columns.moveToNext()) if ("hidden".equals(columns.getString(name))) return true;
        }
        return false;
    }
}
