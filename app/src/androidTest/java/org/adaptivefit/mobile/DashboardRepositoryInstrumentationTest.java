package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.CursorWindow;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Runs against unique synthetic files under the target cache, isolated from app records. */
public final class DashboardRepositoryInstrumentationTest extends Instrumentation {
    private static final String EXERCISE = "합성 스쿼트";
    private static final LocalDate MONDAY = LocalDate.of(2026, 6, 1);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int DAYS = 1000, SETS_PER_DAY = 30;
    private static final long TIMEOUT_SECONDS = 30;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        TimeZone previous = TimeZone.getDefault();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Fixture fixture = new Fixture(getTargetContext());
        try (WorkoutStore workouts = new WorkoutStore(fixture);
             CoachingStore coaching = new CoachingStore(fixture)) {
            TimeZone.setDefault(TimeZone.getTimeZone(SEOUL.getId()));
            verifyRealEmpty(getTargetContext(), worker);
            check(fixture.directory.mkdir(), "synthetic cache directory");
            DashboardRepository repository = new DashboardRepository(fixture);
            verifyEmpty(repository, fixture, worker);
            check(fixture.databases.mkdir(), "create synthetic databases directory");
            SQLiteDatabase db = workouts.getWritableDatabase();
            insertRecords(db, fixture, coaching);
            FeedbackRepository feedback = new FeedbackRepository(workouts, coaching);
            verifyFeedback(repository, feedback, worker);
            check(new File(fixture.prefs, "coaching.xml.bak").exists(), "read renamed backup");
            verifyConcurrentSnapshot(fixture, db, worker);
            insertBulk(db);
            long elapsedMs = verifyStrictMode(repository, fixture, worker);
            result.putString("stream", "PASS: unchanged real empty-store tree, legacy cursor snapshot with WAL insert, "
                    + "day, week and month parity, zone change, goals and weight fallback. "
                    + "30,000 synthetic sets, 0 main-thread StrictMode violations, elapsed_ms=" + elapsedMs + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL\n" + Log.getStackTraceString(failure));
        } finally {
            worker.shutdownNow();
            fixture.remove();
            TimeZone.setDefault(previous);
        }
        finish(status, result);
    }

    private static void verifyRealEmpty(Context target, ExecutorService worker) throws Exception {
        Context application = target.getApplicationContext();
        Path root = application.getDataDir().toPath();
        Path databases = root.resolve("databases");
        check(Files.notExists(databases), "clear the test app's data before the real empty-store check");
        Set<Path> before = fileTree(root);
        DashboardAggregation.Snapshot empty = new DashboardRepository(application)
                .readAsync(MONDAY, MONDAY.plusDays(1), worker).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        check(empty.days().isEmpty(), "real empty-store result");
        check(Files.notExists(databases) && before.equals(fileTree(root)), "real empty read changed the file tree");
    }

    private static Set<Path> fileTree(Path root) throws Exception {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.map(root::relativize).collect(Collectors.toSet());
        }
    }

    private static void verifyEmpty(DashboardRepository repository, Fixture fixture, ExecutorService worker)
            throws Exception {
        DashboardAggregation.Snapshot empty = repository.readAsync(MONDAY, MONDAY.plusDays(1), worker)
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        check(empty.days().isEmpty(), "empty result");
        check(!fixture.getDatabasePath("workouts.db").exists(), "read created workouts.db");
        check(!fixture.getDatabasePath("coaching.db").exists(), "read created coaching.db");
        check(!fixture.prefs.exists(), "read created preference directory");
    }

    private static void insertRecords(SQLiteDatabase db, Fixture fixture, CoachingStore coaching) throws Exception {
        long monday = DashboardDateRange.day(MONDAY, SEOUL).from();
        db.execSQL("INSERT INTO exercise VALUES(?, '60', 10)", new Object[]{EXERCISE});
        db.execSQL("INSERT INTO workout_session(id,kind,request_key,ended_at,cardio_minutes) VALUES(1,'weight','synthetic-weight',?,NULL)", new Object[]{monday});
        db.execSQL("INSERT INTO workout_session(id,kind,request_key,ended_at,cardio_minutes) VALUES(2,'cardio','synthetic-cardio',?,17)", new Object[]{monday});
        db.execSQL("INSERT INTO actual VALUES(1,?, '60',15,5,?,1)", new Object[]{EXERCISE, monday - 1});
        db.execSQL("INSERT INTO actual VALUES(2,?, '65',10,0,?,1)", new Object[]{EXERCISE, monday});
        db.execSQL("INSERT INTO actual VALUES(3,?, '70',5,0,?,NULL)", new Object[]{EXERCISE, monday});
        db.execSQL("INSERT INTO daily_goal(day,kind,exercise,weight,reps,sets,minutes) VALUES "
                + "(?,'weight',?,'75',8,3,0),(?,'cardio','',NULL,0,0,30)", new Object[]{MONDAY.toString(), EXERCISE, MONDAY.toString()});
        fixture.writeLegacyWeights();
        coaching.saveWeight(MONDAY, BigDecimal.valueOf(63));
    }

    private static void verifyFeedback(DashboardRepository repository, FeedbackRepository feedback,
                                       ExecutorService worker) throws Exception {
        for (LocalDate day : new LocalDate[]{MONDAY.minusDays(1), MONDAY}) {
            for (FeedbackRepository.Unit unit : FeedbackRepository.Unit.values()) {
                FeedbackRepository.Result expected = feedback.period(day, unit);
                DashboardAggregation.Snapshot actual = repository.readAsync(
                                expected.range().start(), expected.range().end(), worker)
                        .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                check(expected.current().sets() == actual.sets().size(), unit + " set count");
                check(expected.current().minutes() == actual.cardioMinutes(), unit + " minutes");
                check(expected.current().exercises().get(EXERCISE).volume()
                        .compareTo(actual.exercises().get(EXERCISE).volume()) == 0, unit + " volume");
            }
        }
        DashboardAggregation.Snapshot days = repository.readAsync(MONDAY, MONDAY.plusDays(2), worker)
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        check(days.days().get(MONDAY).goals().size() == 2, "daily goal rows");
        check(days.days().get(MONDAY).goals().get(1).minutes() == 30, "cardio goal minutes");
        check(days.days().get(MONDAY).weightKg().compareTo(BigDecimal.valueOf(63)) == 0, "DB weight wins");
        check(days.days().get(MONDAY.plusDays(1)).weightKg().compareTo(new BigDecimal("62.5")) == 0,
                "legacy weight fallback");
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
        try {
            DashboardAggregation.Snapshot moved = repository.readAsync(MONDAY.minusDays(1), MONDAY, worker)
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            check(moved.range().zone().equals(ZoneId.of("America/New_York")), "query captures the current zone");
            check(moved.sets().size() == 3 && moved.cardioMinutes() == 17, "same records now fall on Sunday");
        } finally {
            TimeZone.setDefault(TimeZone.getTimeZone(SEOUL.getId()));
        }
    }

    private static void insertBulk(SQLiteDatabase db) {
        LocalDate start = MONDAY.plusMonths(2);
        db.beginTransaction();
        try (SQLiteStatement insert = db.compileStatement(
                "INSERT INTO actual(exercise,weight,reps,partial,recorded_at) VALUES(?, '60', 15, 5, ?)")) {
            insert.bindString(1, EXERCISE);
            for (int day = 0; day < DAYS; day++) {
                long date = DashboardDateRange.day(start.plusDays(day), SEOUL).from();
                for (int set = 0; set < SETS_PER_DAY; set++) {
                    insert.bindLong(2, date + set * 60_000L);
                    insert.executeInsert();
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static void verifyConcurrentSnapshot(Fixture fixture, SQLiteDatabase writer, ExecutorService worker)
            throws Exception {
        check(writer.enableWriteAheadLogging(), "WAL writer must commit between cursor windows");
        LocalDate day = MONDAY.plusDays(7);
        long start = DashboardDateRange.day(day, SEOUL).from();
        int initialSets = 256;
        writer.execSQL("WITH RECURSIVE sets(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM sets WHERE i<?) "
                        + "INSERT INTO actual(exercise,weight,reps,partial,recorded_at) SELECT ?, '60', 10, 0, ?+i FROM sets",
                new Object[]{initialSets, EXERCISE, start});
        writer.execSQL("INSERT INTO daily_goal(day,kind,exercise,weight,reps,sets,minutes) VALUES "
                + "(?,'weight',?,'75',8,3,0)", new Object[]{day.toString(), EXERCISE});

        AtomicInteger inserts = new AtomicInteger();
        DashboardRepository legacy = new DashboardRepository(fixture, true, (reader, driver, table, query) -> {
            check(reader.isReadOnly(), "legacy reader opened a writable database");
            SQLiteCursor cursor = new SQLiteCursor(driver, table, query) {
                @Override public boolean onMove(int oldPosition, int newPosition) {
                    CursorWindow window = getWindow();
                    if (oldPosition >= 0 && newPosition >= window.getStartPosition() + window.getNumRows()
                            && inserts.get() == 0) {
                        // Sort the committed row before every original set so the last goal would shift out.
                        writer.execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at)"
                                + " VALUES(?, '100', 10, 0, ?)", new Object[]{EXERCISE, start});
                        inserts.incrementAndGet();
                    }
                    return super.onMove(oldPosition, newPosition);
                }
            };
            cursor.setWindow(new CursorWindow("legacy dashboard snapshot", 4096));
            return cursor;
        });

        DashboardAggregation.Snapshot snapshot = legacy.readAsync(day, day.plusDays(1), worker)
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        check(inserts.get() == 1, "fixture did not insert at a cursor-window boundary");
        BigDecimal volume = BigDecimal.valueOf(initialSets * 600L);
        check(snapshot.sets().size() == initialSets
                        && snapshot.exercises().get(EXERCISE).volume().compareTo(volume) == 0,
                "legacy snapshot mixed pre- and post-insert sets");
        check(snapshot.days().get(day).goals().equals(List.of(new DashboardAggregation.DailyGoal(
                "weight", EXERCISE, new BigDecimal("75"), 8, 3, 0))), "legacy snapshot lost the existing goal");

        DashboardAggregation.Snapshot next = new DashboardRepository(fixture).readAsync(day, day.plusDays(1), worker)
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        check(next.sets().size() == initialSets + 1
                        && next.exercises().get(EXERCISE).volume().compareTo(volume.add(BigDecimal.valueOf(1000))) == 0,
                "fresh read did not see the committed set");
    }

    private long verifyStrictMode(DashboardRepository repository, Fixture fixture, ExecutorService worker)
            throws Exception {
        check(Build.VERSION.SDK_INT >= 28, "StrictMode listener requires API 28");
        if (Build.VERSION.SDK_INT < 28) throw new IllegalStateException("StrictMode listener unavailable");

        LocalDate start = MONDAY.plusMonths(2);
        AtomicReference<CompletableFuture<DashboardAggregation.Snapshot>> pending = new AtomicReference<>();
        AtomicReference<StrictMode.ThreadPolicy> previous = new AtomicReference<>();
        AtomicInteger diskViolations = new AtomicInteger();
        CountDownLatch marker = new CountDownLatch(1);
        fixture.readGate = marker;
        long before = SystemClock.elapsedRealtime();
        try {
            runOnMainSync(() -> {
                previous.set(StrictMode.getThreadPolicy());
                StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites()
                        .penaltyListener(Runnable::run, violation -> diskViolations.incrementAndGet()).build());
                pending.set(repository.readAsync(start, start.plusDays(DAYS), worker));
                new Handler(Looper.getMainLooper()).post(marker::countDown);
            });
            DashboardAggregation.Snapshot snapshot = pending.get().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            check(marker.getCount() == 0, "main event processed while query was pending");
            check(snapshot.sets().size() == DAYS * SETS_PER_DAY && snapshot.days().size() == DAYS, "bulk fixture count");
            check(diskViolations.get() == 0, "main thread disk violations: " + diskViolations.get());
            return SystemClock.elapsedRealtime() - before;
        } finally {
            fixture.readGate = null;
            if (previous.get() != null) runOnMainSync(() -> StrictMode.setThreadPolicy(previous.get()));
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Fixture extends ContextWrapper {
        final String name = "chart-test-" + UUID.randomUUID();
        final File directory, databases, prefs;
        volatile CountDownLatch readGate;

        Fixture(Context context) {
            super(context);
            directory = new File(context.getCacheDir(), name);
            databases = new File(directory, "databases");
            prefs = new File(directory, "shared_prefs");
        }

        @Override public Context getApplicationContext() { return this; }
        @Override public File getDataDir() {
            CountDownLatch gate = readGate;
            if (gate != null) {
                check(Looper.myLooper() != Looper.getMainLooper(), "database path requested on main");
                try {
                    check(gate.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "main thread did not process marker");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
            return directory;
        }

        void writeLegacyWeights() throws Exception {
            check(prefs.mkdir(), "create synthetic preferences directory");
            Files.write(new File(prefs, "coaching.xml.bak").toPath(),
                    ("<map><string name=\"" + MONDAY + "\">61</string><string name=\""
                            + MONDAY.plusDays(1) + "\">62.5</string></map>")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        @Override public File getDatabasePath(String file) { return new File(databases, file); }

        @Override public SQLiteDatabase openOrCreateDatabase(String file, int mode, SQLiteDatabase.CursorFactory factory,
                                                              DatabaseErrorHandler errors) {
            return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(file).getPath(), factory, errors);
        }

        @Override public SharedPreferences getSharedPreferences(String file, int mode) {
            return super.getSharedPreferences(name + "-" + file, mode);
        }

        void remove() {
            SQLiteDatabase.deleteDatabase(getDatabasePath("workouts.db"));
            SQLiteDatabase.deleteDatabase(getDatabasePath("coaching.db"));
            databases.delete();
            new File(prefs, "coaching.xml.bak").delete();
            prefs.delete();
            directory.delete();
            super.deleteSharedPreferences(name + "-coaching");
        }
    }
}
