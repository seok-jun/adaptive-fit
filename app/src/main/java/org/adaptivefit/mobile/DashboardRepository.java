package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;
import android.os.Looper;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Reads existing data without opening either store's create or upgrade path. */
public final class DashboardRepository {
    private final Context context;
    private final boolean forceLegacySnapshot;
    private final SQLiteDatabase.CursorFactory workoutCursorFactory;

    public DashboardRepository(Context context) {
        this(context, false, null);
    }

    // Lets instrumentation exercise the legacy snapshot and control cursor-window refills.
    DashboardRepository(Context context, boolean forceLegacySnapshot, SQLiteDatabase.CursorFactory workoutCursorFactory) {
        this.context = context.getApplicationContext();
        this.forceLegacySnapshot = forceLegacySnapshot;
        this.workoutCursorFactory = workoutCursorFactory;
    }

    /**
     * Schedules a half-open date range on a caller-owned worker executor. An absent DB is empty.
     * SQLite and data errors complete the future exceptionally. UI consumers must post back to main.
     */
    public CompletableFuture<DashboardAggregation.Snapshot> readAsync(
            LocalDate start, LocalDate end, Executor worker) {
        DashboardDateRange range = new DashboardDateRange(start, end, ZoneId.systemDefault());
        return CompletableFuture.supplyAsync(() -> read(range), worker);
    }

    DashboardAggregation.Snapshot read(DashboardDateRange range) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Dashboard database reads require a worker thread");
        }
        DashboardAggregation.Builder result = new DashboardAggregation.Builder(range);
        try (SQLiteDatabase workouts = open("workouts.db")) {
            if (workouts != null) {
                readSnapshot(workouts, 5, () -> readWorkouts(workouts, range, result));
            }
        }
        readWeights(range, result);
        return result.build();
    }

    private SQLiteDatabase open(String name) {
        // Context.getDatabasePath() can create the databases directory even for a path lookup.
        File path = new File(new File(context.getDataDir(), "databases"), name);
        if (!path.exists()) return null;
        return SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot access dashboard database"); });
    }

    private void readSnapshot(SQLiteDatabase db, int version, Runnable query) {
        if (Build.VERSION.SDK_INT >= 35 && !forceLegacySnapshot) {
            db.beginTransactionReadOnly();
            try {
                readVersioned(db, version, query);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } else {
            // A top-level SAVEPOINT starts a deferred transaction. Disable Android's WAL
            // connection pooling on this private, read-only handle so each refill uses the
            // same connection. This handle cannot change the file's journal mode.
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT dashboard_read");
            readVersioned(db, version, query);
            db.execSQL("RELEASE SAVEPOINT dashboard_read");
            // If reading fails, the caller closes the handle and SQLite discards the transaction.
        }
    }

    private static void readVersioned(SQLiteDatabase db, int version, Runnable query) {
        int actual = db.getVersion();
        if (actual != version && !(version == 5 && actual == WorkoutStore.VERSION)) {
            throw new SQLiteException("Dashboard database schema is not ready");
        }
        query.run();
    }

    // The transaction keeps every window of this query on the same snapshot.
    private static final String WORKOUTS =
            "SELECT 0, recorded_at, id, exercise, weight, reps, partial, NULL, NULL FROM actual "
            + "WHERE recorded_at>=? AND recorded_at<? "
            + "UNION ALL SELECT 1, ended_at, id, NULL, NULL, cardio_minutes, 0, NULL, NULL FROM workout_session "
            + "WHERE kind='cardio' AND ended_at>=? AND ended_at<? "
            + "UNION ALL SELECT 2, 0, 0, exercise, weight, reps, sets, kind, day FROM daily_goal "
            + "WHERE kind='weight' AND day>=? AND day<? "
            + "UNION ALL SELECT 3, 0, 0, exercise, weight, minutes, 0, kind, day FROM daily_goal "
            + "WHERE kind='cardio' AND day>=? AND day<? "
            + "ORDER BY 1, 2, 3, 9, 4";

    private void readWorkouts(SQLiteDatabase db, DashboardDateRange range, DashboardAggregation.Builder result) {
        String from = Long.toString(range.from()), until = Long.toString(range.until());
        String start = range.start().toString(), end = range.end().toString();
        String[] args = {from, until, from, until, start, end, start, end};
        try (Cursor rows = db.rawQueryWithFactory(workoutCursorFactory, WORKOUTS, args, null)) {
            while (rows.moveToNext()) {
                switch (rows.getInt(0)) {
                    case 0 -> result.set(rows.getLong(2), rows.getLong(1), rows.getString(3),
                            new BigDecimal(rows.getString(4)), rows.getInt(5), rows.getInt(6));
                    case 1 -> result.cardio(rows.getLong(1), rows.getLong(5));
                    case 2 -> result.goal(LocalDate.parse(rows.getString(8)), new DashboardAggregation.DailyGoal(
                            rows.getString(7), rows.getString(3), new BigDecimal(rows.getString(4)),
                            rows.getInt(5), rows.getInt(6), 0));
                    case 3 -> result.goal(LocalDate.parse(rows.getString(8)), new DashboardAggregation.DailyGoal(
                            rows.getString(7), rows.getString(3), null, 0, 0, rows.getInt(5)));
                    default -> throw new IllegalStateException("Unknown dashboard row");
                }
            }
        }
    }

    private void readWeights(DashboardDateRange range, DashboardAggregation.Builder result) {
        String start = range.start().toString(), end = range.end().toString();
        Map<String, String> values = new TreeMap<>();
        try (SQLiteDatabase coaching = open("coaching.db")) {
            if (coaching != null) {
                readSnapshot(coaching, 1, () -> {
                    try (Cursor rows = coaching.rawQuery("SELECT key,value FROM coaching WHERE key>=? AND key<?",
                            new String[]{start, end})) {
                        while (rows.moveToNext()) values.put(rows.getString(0), rows.getString(1));
                    }
                });
            }
        }
        readLegacyWeights(start, end, values);
        values.forEach((key, value) ->
                result.weight(LocalDate.parse(key), CoachingStore.positiveDecimal(value, '.')));
    }
    // SharedPreferences can restore its backup by renaming it. Read the settled legacy file
    // directly so that a dashboard read can never perform that recovery write.
    private void readLegacyWeights(String start, String end, Map<String, String> values) {
        File prefs = new File(context.getDataDir(), "shared_prefs");
        File backup = new File(prefs, "coaching.xml.bak");
        File file = backup.exists() ? backup : new File(prefs, "coaching.xml");
        if (!file.exists()) return;
        try (FileInputStream input = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(input, null);
            parser.nextTag();
            parser.require(XmlPullParser.START_TAG, null, "map");
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.getEventType() != XmlPullParser.START_TAG || parser.getDepth() != 2) continue;
                String key = parser.getAttributeValue(null, "name");
                if (key == null || key.compareTo(start) < 0 || key.compareTo(end) >= 0 || values.containsKey(key)) {
                    continue;
                }
                parser.require(XmlPullParser.START_TAG, null, "string");
                values.put(key, parser.nextText());
            }
        } catch (IOException | XmlPullParserException failure) {
            throw new IllegalStateException("Cannot read legacy dashboard measurements", failure);
        }
    }
}
