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
            weights.addAll(configuredWeights(context));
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

    private static Set<String> configuredWeights(Context context) {
        File path = new File(context.getDataDir(), "databases/workouts.db");
        Set<String> names = new LinkedHashSet<>();
        if (!path.isFile()) return names;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read exercise catalog"); });
             Cursor cursor = db.rawQuery("SELECT name FROM exercise ORDER BY name", null)) {
            while (cursor.moveToNext()) {
                String name = cursor.getString(0);
                if (name != null && !name.trim().isEmpty()) names.add(name);
            }
        }
        return names;
    }
}
