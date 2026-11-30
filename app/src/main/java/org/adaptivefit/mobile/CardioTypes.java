package org.adaptivefit.mobile;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;

final class CardioTypes {
    record Type(long id, String name) {}

    private static final List<Type> DEFAULTS = Collections.unmodifiableList(Arrays.asList(
            new Type(1, "러닝"), new Type(2, "사이클"), new Type(3, "걷기"),
            new Type(4, "로잉"), new Type(5, "기타")));
    private static final String[] RESERVED = {"웨이트", "유산소 전체", "종류 없음", "유산소"};

    private CardioTypes() {}

    static List<Type> read(SQLiteDatabase db, int version) {
        if (version < WorkoutStore.VERSION) return DEFAULTS;
        List<Type> types = new ArrayList<>();
        try (Cursor rows = db.rawQuery("SELECT id,name FROM cardio_type ORDER BY id", null)) {
            while (rows.moveToNext()) types.add(new Type(rows.getLong(0), rows.getString(1)));
        }
        return Collections.unmodifiableList(types);
    }

    static void seed(SQLiteDatabase db) {
        for (Type type : DEFAULTS) {
            db.execSQL("INSERT INTO cardio_type(id,name) VALUES (?,?)", new Object[]{type.id(), type.name()});
        }
    }

    static boolean reserved(String comparison) {
        for (String name : RESERVED) {
            if (comparison.equals(ExerciseCatalog.comparisonName(name))) return true;
        }
        return false;
    }

    static final class DuplicateName extends IllegalArgumentException {}
}
