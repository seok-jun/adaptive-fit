package org.adaptivefit.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;
import java.io.File;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Objects;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.math.BigDecimal;
import java.time.LocalDate;

final class WorkoutStore extends SQLiteOpenHelper {
    static final int VERSION = 6;
    private final Context context;

    WorkoutStore(Context context) {
        super(context, "workouts.db", null, VERSION, db -> {
            throw new android.database.sqlite.SQLiteDatabaseCorruptException("Cannot access damaged workout database");
        });
        this.context = context;
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE exercise (name TEXT PRIMARY KEY, weight TEXT NOT NULL, "
                + "goal INTEGER NOT NULL CHECK(goal BETWEEN 1 AND 100))");
        db.execSQL("CREATE TABLE actual (id INTEGER PRIMARY KEY, "
                + "exercise TEXT NOT NULL REFERENCES exercise(name), weight TEXT NOT NULL, "
                + "reps INTEGER NOT NULL CHECK(reps BETWEEN 1 AND 100), "
                + "partial INTEGER NOT NULL CHECK(partial BETWEEN 0 AND reps), recorded_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX actual_exercise ON actual(exercise, id)");
        addSessions(db);
        addDailyGoals(db);
        addDailyFeedback(db);
        addGoalRevision(db);
        addCatalogV6(db);
    }

    private void addSessions(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE workout_session (id INTEGER PRIMARY KEY, kind TEXT NOT NULL, "
                + "request_key TEXT NOT NULL UNIQUE, ended_at INTEGER, cardio_minutes INTEGER, "
                + "CHECK((kind='weight' AND cardio_minutes IS NULL) OR "
                + "(kind='cardio' AND ended_at IS NOT NULL AND cardio_minutes IS NOT NULL "
                + "AND typeof(cardio_minutes)='integer' AND cardio_minutes BETWEEN 1 AND 2147483647)))");
        db.execSQL("CREATE UNIQUE INDEX open_weight ON workout_session(kind) WHERE ended_at IS NULL");
        db.execSQL("ALTER TABLE actual ADD COLUMN session_id INTEGER REFERENCES workout_session(id)");
        db.execSQL("CREATE INDEX actual_time ON actual(recorded_at)");
        db.execSQL("CREATE INDEX actual_session ON actual(session_id)");
        db.execSQL("CREATE INDEX session_end ON workout_session(kind,ended_at,id)");
        db.execSQL("CREATE TABLE cardio_draft (slot INTEGER PRIMARY KEY CHECK(slot=1), "
                + "request_key TEXT UNIQUE NOT NULL,input TEXT NOT NULL,receipt_id INTEGER REFERENCES workout_session(id))");
        db.execSQL("CREATE TABLE receipt (kind TEXT PRIMARY KEY, session_id INTEGER NOT NULL REFERENCES workout_session(id))");
    }

    private void addDailyGoals(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE daily_goal (day TEXT NOT NULL, kind TEXT NOT NULL, exercise TEXT NOT NULL,"
                + " weight TEXT, reps INTEGER NOT NULL, sets INTEGER NOT NULL, minutes INTEGER NOT NULL,"
                + " PRIMARY KEY(day,kind,exercise),"
                + " CHECK((kind='weight' AND exercise<>'' AND weight IS NOT NULL AND reps BETWEEN 1 AND 100"
                + " AND sets>0 AND minutes=0) OR (kind='cardio' AND exercise='' AND weight IS NULL"
                + " AND reps=0 AND sets=0 AND minutes>0)))");
    }

    private void addDailyFeedback(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE daily_goal ADD COLUMN feedback TEXT");
        db.execSQL("ALTER TABLE daily_goal ADD COLUMN citations TEXT");
    }

    // Every daily goal write takes a new database-wide revision, so a value written back (A→B→A) still differs.
    private void addGoalRevision(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE daily_goal ADD COLUMN revision INTEGER NOT NULL DEFAULT 0");
    }

    private void addCatalogV6(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE exercise_catalog (name TEXT NOT NULL PRIMARY KEY, "
                + "body_part TEXT CHECK (body_part IN ('LOWER','CHEST','BACK','SHOULDER','ARM','CORE')), "
                + "hidden INTEGER NOT NULL DEFAULT 0 CHECK (typeof(hidden)='integer' AND hidden IN (0,1)))");
        db.execSQL("INSERT INTO exercise_catalog(name) SELECT name FROM exercise WHERE name IS NOT NULL "
                + "UNION SELECT exercise FROM daily_goal WHERE kind='weight'");
        for (Map.Entry<String, ExerciseBodyPart> seed :
                ExerciseBodyPart.forCatalog(context.getResources()).entrySet()) {
            db.execSQL("INSERT OR IGNORE INTO exercise_catalog(name) VALUES (?)", new Object[]{seed.getKey()});
            db.execSQL("UPDATE exercise_catalog SET body_part=? WHERE name=?",
                    new Object[]{seed.getValue().name(), seed.getKey()});
        }
        db.execSQL("CREATE TABLE cardio_type (id INTEGER PRIMARY KEY, "
                + "name TEXT NOT NULL CHECK (length(name)>0))");
        CardioTypes.seed(db);
        db.execSQL("ALTER TABLE workout_session ADD COLUMN cardio_type_id INTEGER REFERENCES cardio_type(id) "
                + "CHECK (kind='cardio' OR cardio_type_id IS NULL)");
        db.execSQL("ALTER TABLE cardio_draft ADD COLUMN cardio_type_id INTEGER REFERENCES cardio_type(id)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (to != VERSION || from < 1 || from >= VERSION) {
            throw new IllegalStateException("Unknown workout database upgrade " + from + " → " + to);
        }
        if (from == 1) addSessions(db);
        if (from < 3) addDailyGoals(db);
        if (from < 4) addDailyFeedback(db);
        if (from < 5) addGoalRevision(db);
        addCatalogV6(db);
    }

    interface Reader<T> {
        T query(SQLiteDatabase db, int version);
    }

    /** A missing file is represented by a null database and version zero. */
    <T> T read(Reader<T> reader) {
        File file = context.getDatabasePath("workouts.db");
        if (!file.exists()) return reader.query(null, 0);
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY, damaged -> {
                    throw new SQLiteDatabaseCorruptException("Cannot access damaged workout database");
                })) {
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    T result = readVersioned(db, reader);
                    db.setTransactionSuccessful();
                    return result;
                } finally {
                    db.endTransaction();
                }
            }
            db.disableWriteAheadLogging();
            db.execSQL("SAVEPOINT workouts_read");
            T result = readVersioned(db, reader);
            db.execSQL("RELEASE SAVEPOINT workouts_read");
            return result;
        }
    }

    private static <T> T readVersioned(SQLiteDatabase db, Reader<T> reader) {
        int version = db.getVersion();
        if (version < 1 || version > VERSION) throw new SQLiteException("Unsupported workout database schema");
        return reader.query(db, version);
    }

    private static MatrixCursor copyRows(Cursor source) {
        MatrixCursor result = new MatrixCursor(source.getColumnNames());
        while (source.moveToNext()) {
            MatrixCursor.RowBuilder row = result.newRow();
            for (int i = 0; i < source.getColumnCount(); i++) {
                row.add(switch (source.getType(i)) {
                    case Cursor.FIELD_TYPE_NULL -> null;
                    case Cursor.FIELD_TYPE_INTEGER -> source.getLong(i);
                    case Cursor.FIELD_TYPE_FLOAT -> source.getDouble(i);
                    case Cursor.FIELD_TYPE_BLOB -> source.getBlob(i);
                    default -> source.getString(i);
                });
            }
        }
        return result;
    }

    void configure(String exercise, BigDecimal weight, int goal) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            insertExercise(db, exercise, weight, goal);
            db.execSQL("INSERT OR IGNORE INTO exercise_catalog(name) VALUES (?)", new Object[]{exercise});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static void insertExercise(SQLiteDatabase db, String exercise, BigDecimal weight, int goal) {
        ContentValues values = new ContentValues();
        values.put("name", exercise);
        values.put("weight", weight.toPlainString());
        values.put("goal", goal);
        db.insertOrThrow("exercise", null, values);
    }

    List<ExerciseCatalog.Entry> catalog() {
        return read((db, version) -> ExerciseCatalog.entries(context.getResources(), db, version));
    }

    List<ExerciseCatalog.Entry> catalogForScreen() {
        return ExerciseCatalog.hasDatabaseDirectory(context) ? catalog()
                : ExerciseCatalog.entries(context.getResources(), null, 0);
    }

    ExerciseCatalog.Registration registerExercise(String input, ExerciseBodyPart part, BigDecimal weight, int goal) {
        String name = ExerciseCatalog.displayName(input);
        String key = ExerciseCatalog.comparisonName(name);
        if (key.isEmpty() || key.equals(ExerciseCatalog.comparisonName(context.getString(R.string.daily_coach_cardio)))
                || part == null || weight == null || weight.signum() < 0 || goal < 1 || goal > 100) {
            throw new IllegalArgumentException("Invalid catalog exercise");
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ExerciseCatalog.Registration result = registration(db, key);
            if (result == ExerciseCatalog.Registration.SUCCESS) {
                insertExercise(db, name, weight, goal);
                db.execSQL("INSERT INTO exercise_catalog(name,body_part) VALUES (?,?)",
                        new Object[]{name, part.name()});
            }
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    ExerciseCatalog.Registration restoreRegisteredExercise(String input, String name) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ExerciseCatalog.Registration result = registration(db, ExerciseCatalog.comparisonName(input));
            if (result.hiddenMatches().contains(name)) {
                setExerciseHidden(db, name, false);
                result = ExerciseCatalog.Registration.SUCCESS;
            } else if (result == ExerciseCatalog.Registration.SUCCESS) {
                throw new IllegalStateException("Catalog registration changed");
            }
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    private ExerciseCatalog.Registration registration(SQLiteDatabase db, String key) {
        List<String> hidden = new ArrayList<>();
        for (ExerciseCatalog.Entry entry : ExerciseCatalog.entries(context.getResources(), db, VERSION)) {
            if (!key.equals(ExerciseCatalog.comparisonName(entry.name()))) continue;
            if (!entry.hidden()) return ExerciseCatalog.Registration.DUPLICATE;
            hidden.add(entry.name());
        }
        return hidden.isEmpty() ? ExerciseCatalog.Registration.SUCCESS
                : new ExerciseCatalog.Registration(false, Collections.unmodifiableList(hidden));
    }

    void setExerciseHidden(String name, boolean hidden) {
        setExerciseHidden(getWritableDatabase(), name, hidden);
    }

    private static void setExerciseHidden(SQLiteDatabase db, String name, boolean hidden) {
        ContentValues values = new ContentValues();
        values.put("hidden", hidden ? 1 : 0);
        if (db.update("exercise_catalog", values, "name=?", new String[]{name}) != 1) {
            throw new IllegalStateException("Missing catalog exercise");
        }
    }

    Cursor plan(String exercise) {
        return read((db, version) -> {
            if (db == null) return new MatrixCursor(new String[]{"weight", "goal"}, 0);
            String lastWeight = "(SELECT weight FROM actual WHERE actual.exercise=e.name ORDER BY id DESC LIMIT 1)";
            String sql = version < 3
                    ? "SELECT COALESCE(" + lastWeight + ",e.weight) AS weight,e.goal FROM exercise e WHERE e.name=?"
                    : "SELECT COALESCE(d.weight," + lastWeight + ",e.weight) AS weight,COALESCE(d.reps,e.goal) AS goal "
                    + "FROM exercise e LEFT JOIN daily_goal d ON d.day=? AND d.kind='weight' AND d.exercise=e.name "
                    + "WHERE e.name=?";
            String[] args = version < 3 ? new String[]{exercise} : new String[]{LocalDate.now().toString(), exercise};
            try (Cursor source = db.rawQuery(sql, args)) {
                return copyRows(source);
            }
        });
    }

    void record(String exercise, BigDecimal weight, int reps, int partial) {
        ContentValues values = new ContentValues();
        values.put("exercise", exercise);
        values.put("weight", weight.toPlainString());
        values.put("reps", reps);
        values.put("partial", partial);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long session = id(db, OPEN_WEIGHT);
            if (session == 0) {
                ContentValues start = new ContentValues();
                start.put("kind", "weight");
                start.put("request_key", java.util.UUID.randomUUID().toString());
                session = db.insertOrThrow("workout_session", null, start);
            }
            values.put("session_id", session);
            values.put("recorded_at", System.currentTimeMillis());
            db.insertOrThrow("actual", null, values);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static final String OPEN_WEIGHT = "SELECT id FROM workout_session WHERE kind='weight' AND ended_at IS NULL";
    private static final String CARDIO_RECEIPT = "SELECT id FROM workout_session WHERE kind='cardio' AND request_key=?";
    private static final String[] CARDIO_DRAFT_COLUMNS = {"request_key", "input", "receipt_id", "cardio_type_id"};
    private static String cardioDraftQuery(int version) {
        return "SELECT request_key,input,receipt_id,"
                + (version >= VERSION ? "cardio_type_id" : "NULL AS cardio_type_id")
                + " FROM cardio_draft WHERE slot=1";
    }

    record CardioDraft(String key, String minutes, Long type, Long receipt) {
        boolean completed() { return receipt != null; }

        boolean protectedInput() {
            return !completed() && (type != null || !minutes.isEmpty());
        }

        static boolean mayReplace(CardioDraft current, CardioDraft expected, boolean discard) {
            if (!Objects.equals(current, expected)) return false;
            return discard ? current != null && current.protectedInput()
                    : current == null || current.completed();
        }
    }

    static CardioDraft readDraft(SQLiteDatabase db, int version) {
        try (Cursor row = db.rawQuery(cardioDraftQuery(version), null)) {
            if (!row.moveToFirst()) return null;
            return new CardioDraft(row.getString(0), row.getString(1),
                    row.isNull(3) ? null : row.getLong(3), row.isNull(2) ? null : row.getLong(2));
        }
    }

    private static long id(SQLiteDatabase db, String sql, String... args) {
        try (Cursor row = db.rawQuery(sql, args)) {
            return row.moveToFirst() ? row.getLong(0) : 0;
        }
    }

    private long id(String sql, String... args) {
        return read((db, version) -> version < 2 ? 0L : id(db, sql, args));
    }

    long openWeight() {
        return id(OPEN_WEIGHT);
    }

    long latestReceipt(String kind) {
        return id("SELECT session_id FROM receipt WHERE kind=?", kind);
    }

    private void receipt(SQLiteDatabase db, String kind, long session) {
        db.execSQL("INSERT OR REPLACE INTO receipt(kind,session_id) VALUES (?,?)", new Object[]{kind, session});
    }

    long finishWeight(long expectedId) {
        SQLiteDatabase db = getWritableDatabase();
        String[] args = {Long.toString(expectedId)};
        db.beginTransaction();
        try {
            ContentValues end = new ContentValues();
            end.put("ended_at", System.currentTimeMillis());
            if (db.update("workout_session", end, "id=? AND kind='weight' AND ended_at IS NULL "
                    + "AND EXISTS(SELECT 1 FROM actual WHERE session_id=workout_session.id)", args) == 1) {
                receipt(db, "weight", expectedId);
            } else if (id(db, "SELECT id FROM workout_session WHERE id=? AND kind='weight' AND ended_at IS NOT NULL", args) == 0) {
                throw new IllegalStateException("No weight session to finish");
            }
            db.setTransactionSuccessful();
            return expectedId;
        } finally {
            db.endTransaction();
        }
    }

    String newCardio() {
        return replaceCardio(null, CardioRequest.DIRECT);
    }

    String newCardio(CardioDraft expected) {
        return replaceCardio(expected, CardioRequest.CREATE);
    }

    String discardCardio(CardioDraft confirmed) {
        return replaceCardio(confirmed, CardioRequest.DISCARD);
    }

    private enum CardioRequest { DIRECT, CREATE, DISCARD }

    private String replaceCardio(CardioDraft expected, CardioRequest request) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            CardioDraft current = readDraft(db, VERSION);
            boolean allowed = request == CardioRequest.DIRECT
                    ? current == null || !current.protectedInput()
                    : CardioDraft.mayReplace(current, expected, request == CardioRequest.DISCARD);
            if (!allowed) throw new IllegalStateException("Cardio draft needs a new confirmation");

            String key = java.util.UUID.randomUUID().toString();
            ContentValues blank = new ContentValues();
            blank.put("request_key", key);
            blank.put("input", "");
            blank.putNull("receipt_id");
            blank.putNull("cardio_type_id");
            if (current == null) {
                blank.put("slot", 1);
                if (db.insertOrThrow("cardio_draft", null, blank) != 1) {
                    throw new SQLiteException("Missing cardio slot");
                }
            } else if (db.update("cardio_draft", blank, "slot=1", null) != 1) {
                throw new SQLiteException("Cardio slot was not updated");
            }
            if (!new CardioDraft(key, "", null, null).equals(readDraft(db, VERSION))) {
                throw new SQLiteException("Unexpected cardio draft");
            }
            db.setTransactionSuccessful();
            return key;
        } finally {
            db.endTransaction();
        }
    }

    Cursor cardioDraft() {
        return read((db, version) -> {
            if (version < 2) return new MatrixCursor(CARDIO_DRAFT_COLUMNS, 0);
            try (Cursor draft = db.rawQuery(cardioDraftQuery(version), null)) {
                return copyRows(draft);
            }
        });
    }

    record CardioInput(String key, String minutes, long receipt, Long type, List<CardioTypes.Type> types) {}

    CardioInput cardioInput(String key) {
        return read((db, version) -> {
            if (version < 2) throw new IllegalStateException("Expired cardio draft");
            long previous = key == null ? 0 : id(db, CARDIO_RECEIPT, key);
            if (previous != 0) return new CardioInput(key, null, previous, null, Collections.emptyList());
            CardioDraft draft = readDraft(db, version);
            if (draft == null || (key != null && !key.equals(draft.key()))) {
                throw new IllegalStateException("Expired cardio draft");
            }
            if (draft.completed()) {
                return new CardioInput(draft.key(), null, draft.receipt(), null, Collections.emptyList());
            }
            return new CardioInput(draft.key(), draft.minutes(), 0, draft.type(),
                    checkedTypes(db, version, draft));
        });
    }

    static List<CardioTypes.Type> checkedTypes(SQLiteDatabase db, int version, CardioDraft draft) {
        List<CardioTypes.Type> types = CardioTypes.read(db, version);
        if (draft != null && !draft.completed() && draft.type() != null
                && types.stream().noneMatch(choice -> choice.id() == draft.type())) {
            throw new SQLiteException("Missing cardio type");
        }
        return types;
    }

    List<CardioTypes.Type> cardioTypesForScreen() {
        return ExerciseCatalog.hasDatabaseDirectory(context) ? read(CardioTypes::read) : CardioTypes.read(null, 0);
    }

    long registerCardioType(String input) {
        String name = ExerciseCatalog.displayName(input);
        String comparison = ExerciseCatalog.comparisonName(name);
        if (comparison.isEmpty()) throw new IllegalArgumentException("Missing cardio type name");
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (CardioTypes.reserved(comparison)) throw new IllegalArgumentException("Reserved cardio type name");
            for (CardioTypes.Type type : CardioTypes.read(db, VERSION)) {
                if (comparison.equals(ExerciseCatalog.comparisonName(type.name()))) throw new CardioTypes.DuplicateName();
            }
            ContentValues values = new ContentValues();
            values.put("name", name);
            long id = db.insertOrThrow("cardio_type", null, values);
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    void selectCardioType(String key, long type) {
        ContentValues selection = new ContentValues();
        selection.put("cardio_type_id", type);
        if (getWritableDatabase().update("cardio_draft", selection, "request_key=? AND receipt_id IS NULL",
                new String[]{key}) != 1) throw new IllegalStateException("Expired cardio draft");
    }

    void editCardio(String key, String input) {
        ContentValues values = new ContentValues();
        values.put("input", input);
        if (getWritableDatabase().update("cardio_draft", values, "request_key=? AND receipt_id IS NULL",
                new String[]{key}) != 1) throw new IllegalStateException("Expired cardio draft");
    }

    long cardioReceipt(String key) {
        return id(CARDIO_RECEIPT, key);
    }

    static final class CardioSelectionChanged extends IllegalStateException {}
    static final class CardioSelectionRequired extends IllegalStateException {}

    long finishCardio(String key) {
        return finishCardio(key, null, null, false);
    }

    long finishCardio(String key, String unsaved, Long expectedType) {
        return finishCardio(key, unsaved, expectedType, true);
    }

    private long finishCardio(String key, String unsaved, Long expectedType, boolean compareSelection) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long session = id(db, CARDIO_RECEIPT, key);
            if (session == 0) {
                String input;
                Long type;
                try (Cursor draft = db.rawQuery(cardioDraftQuery(VERSION), null)) {
                    if (!draft.moveToFirst() || !key.equals(draft.getString(0)) || !draft.isNull(2)) {
                        throw new IllegalStateException("Expired cardio draft");
                    }
                    input = unsaved == null ? draft.getString(1) : unsaved;
                    type = draft.isNull(3) ? null : draft.getLong(3);
                }
                if (compareSelection && !Objects.equals(expectedType, type)) throw new CardioSelectionChanged();
                if (type == null) throw new CardioSelectionRequired();
                if (!input.matches("[0-9]+")) throw new NumberFormatException();
                int minutes = Integer.parseInt(input);
                if (minutes < 1) throw new NumberFormatException();

                ContentValues completed = new ContentValues();
                completed.put("request_key", key);
                completed.put("kind", "cardio");
                completed.put("ended_at", System.currentTimeMillis());
                completed.put("cardio_minutes", minutes);
                completed.put("cardio_type_id", type);
                session = db.insertOrThrow("workout_session", null, completed);
                db.execSQL("UPDATE cardio_draft SET input=?,receipt_id=? WHERE request_key=?",
                        new Object[]{input, session, key});
                receipt(db, "cardio", session);
            }
            db.setTransactionSuccessful();
            return session;
        } finally {
            db.endTransaction();
        }
    }

    /** The last set of this exercise in the open workout, or a historical set with sets=0. */
    Cursor latest(String exercise) {
        return read((db, version) -> {
            if (db == null) return new MatrixCursor(new String[]{"weight", "reps", "partial", "sets", "recorded_at"});
            String[] args = {exercise};
            if (version >= 2) {
                try (Cursor current = db.rawQuery("SELECT weight, reps, partial, "
                        + "(SELECT COUNT(*) FROM actual WHERE session_id=a.session_id AND exercise=a.exercise) AS sets, "
                        + "recorded_at FROM actual a WHERE exercise=? AND session_id=(" + OPEN_WEIGHT + ") "
                        + "ORDER BY id DESC LIMIT 1", args)) {
                    if (current.getCount() != 0) return copyRows(current);
                }
            }
            try (Cursor past = db.rawQuery("SELECT weight, reps, partial, 0 AS sets, recorded_at "
                    + "FROM actual WHERE exercise=? ORDER BY id DESC LIMIT 1", args)) {
                return copyRows(past);
            }
        });
    }

    Cursor history(String exercise) {
        return read((db, version) -> {
            if (db == null) return new MatrixCursor(new String[]{"weight", "reps", "partial", "recorded_at", "in_workout"});
            String current = version < 2 ? "0" : "CASE WHEN session_id=(" + OPEN_WEIGHT + ") THEN 1 ELSE 0 END";
            try (Cursor sets = db.rawQuery("SELECT weight, reps, partial, recorded_at, " + current
                    + " AS in_workout FROM actual WHERE exercise=? ORDER BY id DESC", new String[]{exercise})) {
                return copyRows(sets);
            }
        });
    }
}
