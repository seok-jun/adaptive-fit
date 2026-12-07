package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.adaptivefit.mobile.ExerciseAliasRules.Link;

final class ExerciseAliasStore extends SQLiteOpenHelper {
    static final String FILE = "exercise-aliases.db";
    private final Context context;

    ExerciseAliasStore(Context context) {
        super(context, FILE, null, 1, db -> { throw damaged(); });
        this.context = context;
    }

    private static SQLiteException damaged() {
        return new SQLiteDatabaseCorruptException("Cannot read exercise links");
    }

    private static boolean emptySchema(SQLiteDatabase db) {
        try (Cursor rows = db.rawQuery("SELECT 1 FROM sqlite_master WHERE name != 'android_metadata'"
                + " AND name NOT GLOB 'sqlite_*' LIMIT 1", null)) {
            return !rows.moveToFirst();
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        if (!emptySchema(db)) throw damaged();
        db.execSQL("CREATE TABLE links(label TEXT PRIMARY KEY NOT NULL, exercise TEXT NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new SQLiteException("Unsupported exercise link version");
    }

    Map<String, Link> read() {
        File file = new File(context.getDataDir(), "databases/" + FILE);
        if (!file.exists()) return new LinkedHashMap<>();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY, ignored -> { throw damaged(); })) {
            // An interrupted first creation can leave an empty database before user_version is set.
            if (db.getVersion() == 0 && emptySchema(db)) return new LinkedHashMap<>();
            if (db.getVersion() != 1) throw new SQLiteException("Unsupported exercise link version");
            return links(db);
        }
    }

    private static Map<String, Link> links(SQLiteDatabase db) {
        Map<String, Link> links = new LinkedHashMap<>();
        try (Cursor rows = db.rawQuery("SELECT label, exercise FROM links ORDER BY label", null)) {
            while (rows.moveToNext()) {
                String label = rows.getString(0), name = rows.getString(1);
                if (label == null || name == null || name.isEmpty()
                        || !ExerciseAliasRules.valid(label, ExerciseCatalog::comparisonName)
                        || links.put(key(label), new Link(label, name)) != null) throw damaged();
            }
        }
        return links;
    }

    private static String key(String label) {
        return ExerciseAliasRules.key(label, ExerciseCatalog::comparisonName);
    }

    // null expected means create only. null destination means unlink only.
    boolean change(String label, Link expected, String destination) {
        if (!ExerciseAliasRules.valid(label, ExerciseCatalog::comparisonName)) return false;
        if (destination != null) {
            try (WorkoutStore workouts = new WorkoutStore(context)) {
                if (!ExerciseCatalog.isVisible(workouts.catalogForScreen(), destination)) return false;
            }
        } else if (expected == null) return false;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            Link current = links(db).get(key(label));
            if (!java.util.Objects.equals(current, expected)) return false;
            if (current == null) {
                db.execSQL("INSERT INTO links(label,exercise) VALUES(?,?)", new Object[]{label, destination});
            } else if (destination == null) {
                db.execSQL("DELETE FROM links WHERE label=?", new Object[]{current.label()});
            } else {
                db.execSQL("UPDATE links SET exercise=? WHERE label=?", new Object[]{destination, current.label()});
            }
            if (!java.util.Objects.equals(links(db).get(key(label)),
                    destination == null ? null : new Link(label, destination))) return false;
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }
}
