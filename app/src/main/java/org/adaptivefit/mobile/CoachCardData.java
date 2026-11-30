package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

record CoachCardData(CoachSettings.CardConnection connection, Coaching latest, boolean historyUnavailable) {
    record Coaching(LocalDate date, String exercise, boolean hasRefs, List<Long> ids) {}

    static CoachCardData read(Context context, LocalDate today, ZoneId zone) {
        CoachSettings.CardConnection connection = CoachSettings.cardConnection(context);
        if (connection.status() != CoachSettings.CardStatus.CONNECTED) {
            return new CoachCardData(connection, null, false);
        }
        try {
            return new CoachCardData(connection, readCoaching(context, today, zone), false);
        } catch (RuntimeException unreadable) {
            return new CoachCardData(connection, null, true);
        }
    }

    private static Coaching readCoaching(Context context, LocalDate today, ZoneId zone) {
        File file = new File(context.getDataDir(), "databases/workouts.db");
        if (!file.isFile()) return null;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot access coaching history"); })) {
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    Coaching result = latest(db, today, zone);
                    db.setTransactionSuccessful();
                    return result;
                } finally {
                    db.endTransaction();
                }
            }
            // Keep both queries on one private, read-only snapshot on older Android.
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT coach_card_read");
            Coaching result = latest(db, today, zone);
            db.execSQL("RELEASE SAVEPOINT coach_card_read");
            return result;
        }
    }

    private static Coaching latest(SQLiteDatabase db, LocalDate today, ZoneId zone) {
        int version = db.getVersion();
        if (version < 1 || version > WorkoutStore.VERSION) throw new SQLiteException("Unsupported workout database schema");
        if (version < 4) return null;
        String revision = version >= 5 ? "revision DESC," : "";
        try (Cursor row = db.rawQuery("SELECT day,kind,exercise,citations FROM daily_goal"
                + " WHERE feedback IS NOT NULL ORDER BY day DESC," + revision + "kind,exercise LIMIT 1", null)) {
            if (!row.moveToFirst()) return null;
            LocalDate date = LocalDate.parse(row.getString(0));
            String exercise = "cardio".equals(row.getString(1)) ? null : row.getString(2);
            CoachCardCitations citations = CoachCardCitations.read(row.getString(3));
            long until = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            return new Coaching(date, exercise, citations.hasRefs(),
                    existingIds(db, exercise, until, citations.recordIds(exercise == null)));
        }
    }

    private static List<Long> existingIds(SQLiteDatabase db, String exercise, long until, Set<Long> ids) {
        if (ids.isEmpty()) return Collections.emptyList();
        boolean cardio = exercise == null;
        String query = cardio
                ? "SELECT id FROM workout_session WHERE kind='cardio' AND ended_at<?"
                : "SELECT id FROM actual WHERE exercise=? AND recorded_at<?";
        List<String> args = new ArrayList<>();
        if (!cardio) args.add(exercise);
        args.add(Long.toString(until));
        for (long id : ids) args.add(Long.toString(id));
        query += " AND id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ") ORDER BY id";
        List<Long> surviving = new ArrayList<>();
        try (Cursor rows = db.rawQuery(query, args.toArray(new String[0]))) {
            while (rows.moveToNext()) surviving.add(rows.getLong(0));
        }
        return Collections.unmodifiableList(surviving);
    }
}
