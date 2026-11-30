package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Build;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class AbilityStore {
    private static final String FILE_NAME = "ability.db";
    private static final String TABLE = "ability_entry";
    private static final int VERSION = 1;

    private record Key(AbilityEntry.Metric metric, String subject) {}

    static final class History {
        private final Map<Key, List<AbilityEntry>> entries = new HashMap<>();

        private void add(AbilityEntry entry) {
            entries.computeIfAbsent(new Key(entry.metric(), entry.subject()), key -> new ArrayList<>()).add(entry);
        }

        List<AbilityEntry> entries(AbilityEntry.Metric metric, String subject) {
            return entries.getOrDefault(new Key(metric, subject), Collections.emptyList());
        }
    }

    private AbilityStore() {}

    static History read(Context context) {
        File path = new File(context.getDataDir(), "databases/" + FILE_NAME);
        if (!path.exists()) return new History();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read ability history"); })) {
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    History history = readRows(db);
                    db.setTransactionSuccessful();
                    return history;
                } finally {
                    db.endTransaction();
                }
            }
            // Keep cursor-window refills on the same private read-only connection.
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT ability_read");
            History history = readRows(db);
            db.execSQL("RELEASE SAVEPOINT ability_read");
            return history;
        }
    }

    private static History readRows(SQLiteDatabase db) {
        if (db.getVersion() != VERSION) throw new SQLiteException("Unsupported ability database schema");
        History history = new History();
        try (Cursor cursor = db.query(TABLE, new String[]{"metric", "subject", "value", "reps", "day"},
                null, null, null, null, "id DESC")) {
            while (cursor.moveToNext()) {
                history.add(new AbilityEntry(AbilityEntry.Metric.fromKey(cursor.getString(0)),
                        cursor.getString(1), cursor.getString(2), cursor.isNull(3) ? null : cursor.getInt(3),
                        LocalDate.parse(cursor.getString(4))));
            }
        }
        return history;
    }

    static void append(Context context, AbilityEntry entry, String requestKey) {
        try (Writer writer = new Writer(context)) {
            SQLiteDatabase db = writer.getWritableDatabase();
            // Android 26's SQLite predates UPSERT. Serialize the existence check and insertion.
            db.beginTransaction();
            try {
                try (Cursor cursor = db.rawQuery("SELECT 1 FROM " + TABLE + " WHERE request_key=?",
                        new String[]{requestKey})) {
                    if (cursor.moveToFirst()) {
                        db.setTransactionSuccessful();
                        return;
                    }
                }
                db.execSQL("INSERT INTO " + TABLE + "(metric,subject,value,reps,day,request_key) VALUES(?,?,?,?,?,?)",
                        new Object[]{entry.metric().key, entry.subject(), entry.value(), entry.repetitions(),
                                entry.date().toString(), requestKey});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    private static final class Writer extends SQLiteOpenHelper {
        Writer(Context context) {
            super(context, FILE_NAME, null, VERSION,
                    damaged -> { throw new SQLiteDatabaseCorruptException("Cannot save ability history"); });
        }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE " + TABLE + " (id INTEGER PRIMARY KEY, metric TEXT NOT NULL,"
                    + " subject TEXT NOT NULL, value TEXT NOT NULL, reps INTEGER, day TEXT NOT NULL,"
                    + " request_key TEXT NOT NULL UNIQUE)");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new SQLiteException("Unsupported ability database upgrade");
        }
    }
}
