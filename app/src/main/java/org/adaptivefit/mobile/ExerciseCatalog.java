package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.Resources;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.icu.lang.UCharacter;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

final class ExerciseCatalog {
    record Entry(String name, ExerciseBodyPart part, boolean hidden) {}

    private ExerciseCatalog() {}

    static String displayName(String name) {
        int start = 0, end = name.length();
        while (start < end && UCharacter.isUWhiteSpace(name.codePointAt(start))) {
            start += Character.charCount(name.codePointAt(start));
        }
        while (end > start && UCharacter.isUWhiteSpace(name.codePointBefore(end))) {
            end -= Character.charCount(name.codePointBefore(end));
        }
        return name.substring(start, end);
    }

    static String comparisonName(String name) {
        StringBuilder compact = new StringBuilder();
        name.codePoints().filter(point -> !UCharacter.isUWhiteSpace(point)).forEach(compact::appendCodePoint);
        return UCharacter.foldCase(compact.toString(), true);
    }

    static String[] visibleNames(List<Entry> entries) {
        return entries.stream().filter(entry -> !entry.hidden()).map(Entry::name).toArray(String[]::new);
    }

    static boolean isVisible(List<Entry> entries, String name) {
        return entries.stream().anyMatch(entry -> !entry.hidden() && entry.name().equals(name));
    }

    static boolean hasDatabaseDirectory(Context context) {
        return new File(context.getDataDir(), "databases").isDirectory();
    }

    static List<Entry> entries(Resources resources, SQLiteDatabase db, int version) {
        Map<String, ExerciseBodyPart> defaults = ExerciseBodyPart.forCatalog(resources);
        Map<String, Entry> entries = new TreeMap<>();
        if (version < WorkoutStore.VERSION) {
            defaults.forEach((name, part) -> entries.put(name, new Entry(name, part, false)));
            if (db != null) {
                String names = "SELECT name FROM exercise WHERE name IS NOT NULL";
                if (version >= 3) names += " UNION SELECT exercise FROM daily_goal WHERE kind='weight'";
                try (Cursor rows = db.rawQuery(names, null)) {
                    while (rows.moveToNext()) {
                        String name = rows.getString(0);
                        add(entries, new Entry(name, defaults.get(name), false));
                    }
                }
            }
        } else {
            try (Cursor rows = db.rawQuery("SELECT name,body_part,hidden FROM exercise_catalog", null)) {
                while (rows.moveToNext()) {
                    ExerciseBodyPart part = rows.isNull(1) ? null : ExerciseBodyPart.valueOf(rows.getString(1));
                    add(entries, new Entry(rows.getString(0), part, rows.getInt(2) != 0));
                }
            }
        }
        List<Entry> ordered = new ArrayList<>();
        for (String name : defaults.keySet()) {
            Entry entry = entries.remove(name);
            if (entry != null) ordered.add(entry);
        }
        ordered.addAll(entries.values());
        return Collections.unmodifiableList(ordered);
    }

    private static void add(Map<String, Entry> entries, Entry entry) {
        if (!comparisonName(entry.name()).isEmpty()) entries.put(entry.name(), entry);
    }

    static Map<String, ExerciseBodyPart> parts(Resources resources, SQLiteDatabase db, int version) {
        if (version < WorkoutStore.VERSION) return ExerciseBodyPart.forCatalog(resources);
        Map<String, ExerciseBodyPart> parts = new LinkedHashMap<>();
        try (Cursor rows = db.rawQuery("SELECT name,body_part FROM exercise_catalog WHERE body_part IS NOT NULL", null)) {
            while (rows.moveToNext()) parts.put(rows.getString(0), ExerciseBodyPart.valueOf(rows.getString(1)));
        }
        return Collections.unmodifiableMap(parts);
    }

    record Registration(boolean duplicate, List<String> hiddenMatches) {
        static final Registration SUCCESS = new Registration(false, Collections.emptyList());
        static final Registration DUPLICATE = new Registration(true, Collections.emptyList());
    }
}
