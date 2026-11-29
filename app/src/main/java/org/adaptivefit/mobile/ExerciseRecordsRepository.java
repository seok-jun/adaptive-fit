package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;
import android.os.Looper;

import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

final class ExerciseRecordsRepository {
    interface Goals {
        Map<String, ExerciseRecordsData.GoalProgress> read(DashboardAggregation.Snapshot snapshot, LocalDate today);
    }

    // #32 supplies the published fulfillment results here when its read contract is available.
    private static final Goals NO_GOAL_RESULTS = (snapshot, today) -> Collections.emptyMap();

    private final Context context;
    private final Goals goals;

    ExerciseRecordsRepository(Context context) {
        this(context, NO_GOAL_RESULTS);
    }

    ExerciseRecordsRepository(Context context, Goals goals) {
        this.context = context.getApplicationContext();
        this.goals = goals;
    }

    ExerciseRecordsData read(LocalDate today, ZoneId zone) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Exercise records reads require a worker thread");
        }
        DashboardDateRange week = DashboardDateRange.week(today, zone);
        Metadata metadata = new Metadata(week.start().minusWeeks(11));
        File path = new File(new File(context.getDataDir(), "databases"), "workouts.db");
        if (path.exists()) {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                    damaged -> { throw new SQLiteDatabaseCorruptException("Cannot access exercise records"); })) {
                readMetadata(db, week, metadata);
            }
        }
        DashboardAggregation.Snapshot snapshot = new DashboardRepository(context)
                .read(new DashboardDateRange(metadata.first, week.end(), zone));
        return new ExerciseRecordsData(today, snapshot, metadata.sessionIds, metadata.cardioSessions,
                ExerciseBodyPart.forCatalog(context.getResources()), goals.read(snapshot, today));
    }

    private static void readMetadata(SQLiteDatabase db, DashboardDateRange week, Metadata result) {
        if (Build.VERSION.SDK_INT >= 35) {
            db.beginTransactionReadOnly();
            try {
                query(db, week, result);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } else {
            // Same private read-only, one-connection snapshot as DashboardRepository.
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT records_metadata");
            query(db, week, result);
            db.execSQL("RELEASE SAVEPOINT records_metadata");
        }
    }

    private static void query(SQLiteDatabase db, DashboardDateRange week, Metadata result) {
        if (db.getVersion() != 5) throw new SQLiteException("Exercise records database schema is not ready");
        String until = Long.toString(week.until());
        String sql = "SELECT 0, id, recorded_at, session_id, NULL FROM actual WHERE recorded_at < ? "
                + "UNION ALL SELECT 1, id, ended_at, cardio_minutes, NULL FROM workout_session "
                + "WHERE kind='cardio' AND ended_at < ? "
                + "UNION ALL SELECT 2, 0, 0, NULL, MIN(day) FROM daily_goal";
        try (Cursor rows = db.rawQuery(sql, new String[]{until, until})) {
            while (rows.moveToNext()) {
                int kind = rows.getInt(0);
                if (kind == 2) {
                    if (!rows.isNull(4)) result.include(LocalDate.parse(rows.getString(4)));
                    continue;
                }
                LocalDate date = Instant.ofEpochMilli(rows.getLong(2)).atZone(week.zone()).toLocalDate();
                result.include(date);
                if (kind == 0 && !rows.isNull(3)) result.sessionIds.put(rows.getLong(1), rows.getLong(3));
                if (kind == 1) {
                    result.cardioSessions.merge(date, new ExerciseRecordsData.CardioSessions(rows.getLong(3), 1),
                            (first, next) -> new ExerciseRecordsData.CardioSessions(
                                    first.minutes() + next.minutes(), first.count() + next.count()));
                }
            }
        }
    }

    private static final class Metadata {
        LocalDate first;
        final Map<Long, Long> sessionIds = new HashMap<>();
        final Map<LocalDate, ExerciseRecordsData.CardioSessions> cardioSessions = new HashMap<>();

        Metadata(LocalDate first) { this.first = first; }
        void include(LocalDate date) { if (date.isBefore(first)) first = date; }
    }
}
