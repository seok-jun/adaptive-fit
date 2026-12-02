package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;
import android.os.Looper;

import java.io.File;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class ExerciseRecordsRepository {
    interface Goals {
        Map<String, ExerciseRecordsData.GoalProgress> read(DashboardAggregation.Snapshot snapshot, LocalDate today);
    }

    private record WorkoutSnapshot(DashboardAggregation.Snapshot aggregation, boolean hasDailyPlans,
                                   Map<String, ExerciseBodyPart> parts,
                                   Map<ExerciseRecordsData.Category, ExerciseRecordsData.CardioTypeSessions> cardioTypes) {}

    // A caller can read records without a fulfillment provider.
    private static final Goals NO_GOAL_RESULTS = (snapshot, today) -> Collections.emptyMap();

    private final Context context;
    private final Goals goals;
    private final Runnable afterRangeRead;

    ExerciseRecordsRepository(Context context) {
        this(context, NO_GOAL_RESULTS);
    }

    ExerciseRecordsRepository(Context context, Goals goals) {
        this(context, goals, null);
    }

    // Instrumentation can commit a concurrent workout after the first SELECT.
    ExerciseRecordsRepository(Context context, Goals goals, Runnable afterRangeRead) {
        this.context = context.getApplicationContext();
        this.goals = goals;
        this.afterRangeRead = afterRangeRead;
    }

    ExerciseRecordsData read(LocalDate today, ZoneId zone) {
        return read(today, zone, Collections.emptySet());
    }

    ExerciseRecordsData read(LocalDate today, ZoneId zone, Set<Long> cardioEvidence) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Exercise records reads require a worker thread");
        }
        DashboardDateRange week = DashboardDateRange.week(today, zone);
        Map<Long, Long> sessionIds = new HashMap<>();
        Map<LocalDate, ExerciseRecordsData.CardioSessions> cardioSessions = new HashMap<>();
        Map<Long, LocalDate> citedDates = new HashMap<>();
        WorkoutSnapshot workouts = readWorkouts(goalRange(week), sessionIds, cardioSessions,
                cardioEvidence, citedDates, true);
        DashboardAggregation.Snapshot snapshot = workouts.aggregation();
        return new ExerciseRecordsData(today, snapshot, sessionIds, cardioSessions,
                workouts.parts(), goals.read(snapshot, today),
                workouts.hasDailyPlans(), citedDates, workouts.cardioTypes());
    }

    DashboardAggregation.Snapshot readGoalWindow(LocalDate today, ZoneId zone) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Goal reads require a worker thread");
        }
        return readWorkouts(goalRange(DashboardDateRange.week(today, zone)),
                new HashMap<>(), new HashMap<>(), Collections.emptySet(), new HashMap<>(), false).aggregation();
    }

    private static DashboardDateRange goalRange(DashboardDateRange week) {
        return new DashboardDateRange(week.start().minusWeeks(GoalAchievement.WEEKS - 1L), week.end(), week.zone());
    }

    private WorkoutSnapshot readWorkouts(DashboardDateRange fallback, Map<Long, Long> sessionIds,
            Map<LocalDate, ExerciseRecordsData.CardioSessions> cardioSessions,
            Set<Long> cardioEvidence, Map<Long, LocalDate> citedDates, boolean includeHistory) {
        File path = new File(context.getDataDir(), "databases/workouts.db");
        if (!path.exists()) return new WorkoutSnapshot(new DashboardAggregation.Builder(fallback).build(), false,
                ExerciseBodyPart.forCatalog(context.getResources()), Collections.emptyMap());
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot access exercise records"); })) {
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    WorkoutSnapshot snapshot = query(db, fallback, sessionIds, cardioSessions,
                            cardioEvidence, citedDates, includeHistory);
                    db.setTransactionSuccessful();
                    return snapshot;
                } finally {
                    db.endTransaction();
                }
            }
            // Keep all cursors and window refills on the private read-only connection.
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT records_read");
            WorkoutSnapshot snapshot = query(db, fallback, sessionIds, cardioSessions,
                    cardioEvidence, citedDates, includeHistory);
            db.execSQL("RELEASE SAVEPOINT records_read");
            return snapshot;
        }
    }

    private WorkoutSnapshot query(SQLiteDatabase db, DashboardDateRange fallback,
            Map<Long, Long> sessionIds, Map<LocalDate, ExerciseRecordsData.CardioSessions> cardioSessions,
            Set<Long> cardioEvidence, Map<Long, LocalDate> citedDates, boolean includeHistory) {
        int version = db.getVersion();
        if (version < 1 || version > WorkoutStore.VERSION) throw new SQLiteException("Unsupported workout database schema");
        boolean hasSessions = version >= 2;
        boolean hasPlans = version >= 3;
        DashboardDateRange range = includeHistory ? historyRange(db, fallback, hasSessions, hasPlans) : fallback;
        if (afterRangeRead != null) afterRangeRead.run();
        DashboardAggregation.Builder result = new DashboardAggregation.Builder(range);
        String[] times = {Long.toString(range.from()), Long.toString(range.until())};
        String sessionColumn = hasSessions ? "session_id" : "NULL";
        try (Cursor sets = db.rawQuery("SELECT id,recorded_at,exercise,weight,reps,partial," + sessionColumn
                + " FROM actual WHERE recorded_at>=? AND recorded_at<? ORDER BY recorded_at,id", times)) {
            while (sets.moveToNext()) {
                long id = sets.getLong(0);
                result.set(id, sets.getLong(1), sets.getString(2), new BigDecimal(sets.getString(3)),
                        sets.getInt(4), sets.getInt(5));
                if (!sets.isNull(6)) sessionIds.put(id, sets.getLong(6));
            }
        }
        Map<ExerciseRecordsData.Category, ExerciseRecordsData.CardioTypeSessions> types = new LinkedHashMap<>();
        if (hasSessions) {
            String sessions = version >= WorkoutStore.VERSION && includeHistory
                    ? "SELECT s.ended_at,s.cardio_minutes,s.id,s.cardio_type_id,t.name FROM workout_session s "
                        + "LEFT JOIN cardio_type t ON t.id=s.cardio_type_id "
                        + "WHERE s.kind='cardio' AND s.ended_at>=? AND s.ended_at<? "
                        + "ORDER BY s.cardio_type_id IS NULL,s.cardio_type_id"
                    : "SELECT ended_at,cardio_minutes,id,NULL,NULL FROM workout_session "
                        + "WHERE kind='cardio' AND ended_at>=? AND ended_at<?";
            try (Cursor cardio = db.rawQuery(sessions, times)) {
                while (cardio.moveToNext()) {
                    long endedAt = cardio.getLong(0), minutes = cardio.getLong(1);
                    result.cardio(endedAt, minutes);
                    if (!includeHistory) continue;
                    LocalDate date = range.date(endedAt);
                    long id = cardio.getLong(2);
                    if (cardioEvidence.contains(id)) citedDates.put(id, date);
                    ExerciseRecordsData.CardioSessions session = new ExerciseRecordsData.CardioSessions(minutes, 1);
                    cardioSessions.merge(date, session, ExerciseRecordsData.CardioSessions::plus);
                    ExerciseRecordsData.Category category = ExerciseRecordsData.Category.CARDIO_UNSPECIFIED;
                    String name = null;
                    if (!cardio.isNull(3)) {
                        if (cardio.isNull(4)) throw new SQLiteException("Missing cardio type");
                        category = ExerciseRecordsData.Category.cardio(cardio.getLong(3));
                        name = cardio.getString(4);
                    }
                    ExerciseRecordsData.CardioTypeSessions type = types.get(category);
                    if (type == null) {
                        type = new ExerciseRecordsData.CardioTypeSessions(name, new HashMap<>());
                        types.put(category, type);
                    }
                    type.sessions().merge(date, session, ExerciseRecordsData.CardioSessions::plus);
                }
            }
        }
        if (hasPlans) readPlans(db, range, result);
        return new WorkoutSnapshot(result.build(), hasPlans, includeHistory
                ? ExerciseCatalog.parts(context.getResources(), db, version) : Collections.emptyMap(), types);
    }

    private static DashboardDateRange historyRange(SQLiteDatabase db, DashboardDateRange fallback,
                                                   boolean hasSessions, boolean hasPlans) {
        String cardioMin = hasSessions ? "(SELECT MIN(ended_at) FROM workout_session WHERE kind='cardio')" : "NULL";
        String planMin = hasPlans ? "(SELECT MIN(day) FROM daily_goal)" : "NULL";
        LocalDate first = fallback.start();
        try (Cursor row = db.rawQuery("SELECT (SELECT MIN(recorded_at) FROM actual)," + cardioMin + "," + planMin,
                null)) {
            if (row.moveToFirst()) {
                if (!row.isNull(0)) first = earlier(first, fallback.date(row.getLong(0)));
                if (!row.isNull(1)) first = earlier(first, fallback.date(row.getLong(1)));
                if (!row.isNull(2)) first = earlier(first, LocalDate.parse(row.getString(2)));
            }
        }
        return new DashboardDateRange(first, fallback.end(), fallback.zone());
    }

    private static LocalDate earlier(LocalDate first, LocalDate candidate) {
        return candidate.isBefore(first) ? candidate : first;
    }

    private static void readPlans(SQLiteDatabase db, DashboardDateRange range, DashboardAggregation.Builder result) {
        String[] dates = {range.start().toString(), range.end().toString()};
        try (Cursor goals = db.rawQuery("SELECT day,kind,exercise,weight,reps,sets,minutes FROM daily_goal"
                + " WHERE day>=? AND day<? ORDER BY day,kind,exercise", dates)) {
            while (goals.moveToNext()) {
                BigDecimal kg = goals.isNull(3) ? null : new BigDecimal(goals.getString(3));
                result.goal(LocalDate.parse(goals.getString(0)), new DashboardAggregation.DailyGoal(
                        goals.getString(1), goals.getString(2), kg, goals.getInt(4), goals.getInt(5), goals.getInt(6)));
            }
        }
    }
}
