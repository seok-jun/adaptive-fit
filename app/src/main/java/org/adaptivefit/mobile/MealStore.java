package org.adaptivefit.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.MealLog.Entry;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.Meal;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.MealLog.Source;

final class MealStore extends SQLiteOpenHelper {
    static final String DATABASE_NAME = "meals.db";
    static final int VERSION = 3;
    private static final int HISTORY_LIMIT = 60;
    private static final String BASIS = "preparation_basis";
    private static final Object ACCESS = new Object();
    private static volatile long photoHistoryEpoch;
    // A failed open must preserve the user's database and its journals for recovery.
    private static final DatabaseErrorHandler KEEP_DATABASE = db -> {};
    private static final String DAY_COMPLETION_TABLE = "meal_day_completion";
    private static final String SNAPSHOT = "SELECT s.revision,m.id,m.local_day,m.zone_id,m.created_at,m.slot,f.*%s "
            + "FROM meal_state s LEFT JOIN meal m ON %s LEFT JOIN meal_food f ON f.meal_id=m.id "
            + "WHERE s.singleton=1 ORDER BY %s,f.position ASC";
    private static final String RECENT_ORDER = "m.id DESC";
    private static final String DAY_COMPLETION = ", EXISTS (SELECT 1 FROM meal_day_completion "
            + "WHERE local_day=?) AS day_complete";

    static final class Conflict extends RuntimeException {}

    record Status(long revision, Meal meal) {}

    record Recent(long revision, List<Meal> meals) {
        Recent {
            meals = List.copyOf(meals);
        }
    }

    private final File file;
    private boolean mayCreate;

    MealStore(Context context) {
        this(context, DATABASE_NAME);
    }

    MealStore(Context context, String name) {
        super(context, name, null, VERSION, KEEP_DATABASE);
        // Context.getDatabasePath() can create the databases directory even for a path lookup.
        file = new File(context.getDataDir(), "databases/" + name);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        if (!mayCreate) throw new SQLiteException("Existing meal database has no version");
        db.execSQL("CREATE TABLE meal_state (singleton INTEGER PRIMARY KEY CHECK(singleton=1), "
                + "revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT INTO meal_state(singleton,revision) VALUES(1,0)");
        db.execSQL("CREATE TABLE meal (id INTEGER PRIMARY KEY CHECK(id>0), local_day TEXT NOT NULL, "
                + "zone_id TEXT NOT NULL, created_at INTEGER NOT NULL, "
                + "slot TEXT NOT NULL CHECK(slot IN ('BREAKFAST','LUNCH','DINNER','SNACK')))");
        db.execSQL("CREATE INDEX meal_local_day ON meal(local_day,id DESC)");
        db.execSQL("CREATE TABLE meal_food (meal_id INTEGER NOT NULL REFERENCES meal(id) ON DELETE CASCADE, "
                + "position INTEGER NOT NULL CHECK(position>=0), name TEXT NOT NULL, amount TEXT NOT NULL, "
                + "unit TEXT NOT NULL, method TEXT NOT NULL, "
                + "calories TEXT, carbohydrate TEXT, protein TEXT, fat TEXT, sugar TEXT, fiber TEXT, "
                + "saturated_fat TEXT, sodium TEXT, cholesterol TEXT, source_kind TEXT, provider TEXT, "
                + "data_id TEXT, data_version TEXT, basis_amount TEXT, basis_unit TEXT, source_link TEXT, "
                + "recognition TEXT, correction TEXT, " + basisColumn() + ", PRIMARY KEY(meal_id,position))");
        createCompletionTable(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if ((from != 1 && from != 2) || to != VERSION) {
            throw new SQLiteException("Unsupported meal database version");
        }
        if (from == 1) createCompletionTable(db);
        db.execSQL("ALTER TABLE meal_food ADD COLUMN " + basisColumn());
    }

    private static String basisColumn() {
        return BASIS + " TEXT CHECK(" + BASIS + " IN ('DRY','COOKED'))";
    }

    private static void createCompletionTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE meal_day_completion (local_day TEXT NOT NULL PRIMARY KEY)");
    }

    @Override public void onDowngrade(SQLiteDatabase db, int from, int to) {
        throw new SQLiteException("Unsupported meal database version");
    }

    MealLog.Day day(LocalDate day) {
        synchronized (ACCESS) {
            if (!file.exists()) return MealLog.Day.of(day, 0, List.of());
            try (SQLiteDatabase db = openReadOnly();
                 Cursor row = dayQuery(db, day.toString())) {
                long revision = revision(row);
                int completionColumn = row.getColumnIndex("day_complete");
                DayCompletion completion = completionColumn >= 0 && row.getInt(completionColumn) == 1
                        ? DayCompletion.COMPLETE : DayCompletion.UNASSESSED;
                List<Meal> meals = new ArrayList<>();
                while (!row.isAfterLast() && !row.isNull(1)) meals.add(readMeal(row, db.getVersion() >= 3));
                return new MealLog.Day(day, revision, meals, completion);
            }
        }
    }

    Recent recent() {
        synchronized (ACCESS) {
            if (!file.exists()) return new Recent(0, List.of());
            try (SQLiteDatabase db = openReadOnly();
                 Cursor row = query(db, "m.id IN (SELECT id FROM meal ORDER BY id DESC LIMIT ?)", "10")) {
                long revision = revision(row);
                List<Meal> meals = new ArrayList<>();
                while (!row.isAfterLast() && !row.isNull(1)) meals.add(readMeal(row, db.getVersion() >= 3));
                return new Recent(revision, meals);
            }
        }
    }

    Recent photoHistory(LocalDate through, long excludeId) {
        String join = "m.id IN (SELECT id FROM meal WHERE local_day<=? AND id<>? "
                + "ORDER BY local_day DESC,id DESC LIMIT " + HISTORY_LIMIT + ")";
        String sql = String.format(java.util.Locale.ROOT, SNAPSHOT, "", join, "m.local_day DESC,m.id DESC");
        synchronized (ACCESS) {
            if (!file.exists()) return new Recent(0, List.of());
            try (SQLiteDatabase db = openReadOnly();
                 Cursor row = db.rawQuery(sql, new String[]{through.toString(), Long.toString(excludeId)})) {
                long revision = revision(row);
                List<Meal> meals = new ArrayList<>();
                boolean hasBasis = db.getVersion() >= 3;
                while (!row.isAfterLast() && !row.isNull(1)) meals.add(readMeal(row, hasBasis));
                return new Recent(revision, meals);
            }
        }
    }

    long verifyPhotoHistory(long expected) {
        synchronized (ACCESS) {
            return status(0).revision() == expected ? photoHistoryEpoch : -1;
        }
    }

    static boolean isPhotoHistoryCurrent(long epoch) {
        return epoch >= 0 && epoch == photoHistoryEpoch;
    }

    Status status(long id) {
        synchronized (ACCESS) {
            if (!file.exists()) return new Status(0, null);
            try (SQLiteDatabase db = openReadOnly();
                 Cursor row = query(db, "m.id=?", Long.toString(id))) {
                long revision = revision(row);
                return new Status(revision, row.isNull(1) ? null : readMeal(row, db.getVersion() >= 3));
            }
        }
    }

    private SQLiteDatabase openReadOnly() {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY, KEEP_DATABASE);
        try {
            int version = db.getVersion();
            if (version < 1 || version > VERSION) throw new SQLiteException("Unsupported meal database version");
            return db;
        } catch (RuntimeException failure) {
            db.close();
            throw failure;
        }
    }

    private static Cursor dayQuery(SQLiteDatabase db, String day) {
        if (db.getVersion() == 1) return query(db, "m.local_day=?", day);
        String sql = String.format(java.util.Locale.ROOT, SNAPSHOT, DAY_COMPLETION, "m.local_day=?", RECENT_ORDER);
        return db.rawQuery(sql, new String[]{day, day});
    }

    private static Cursor query(SQLiteDatabase db, String join, String parameter) {
        return db.rawQuery(String.format(java.util.Locale.ROOT, SNAPSHOT, "", join, RECENT_ORDER), new String[]{parameter});
    }

    private static long revision(Cursor row) {
        if (!row.moveToFirst() || row.getType(0) != Cursor.FIELD_TYPE_INTEGER || row.getLong(0) < 0) {
            throw new SQLiteException("Invalid meal revision");
        }
        return row.getLong(0);
    }

    private static Meal readMeal(Cursor row, boolean hasBasis) {
        long id = row.getLong(1);
        LocalDate day = LocalDate.parse(row.getString(2));
        ZoneId zone = ZoneId.of(row.getString(3));
        Instant created = Instant.ofEpochMilli(row.getLong(4));
        MealLog.Slot slot = MealLog.Slot.valueOf(row.getString(5));
        List<Food> foods = new ArrayList<>();
        do {
            if (row.isNull(row.getColumnIndexOrThrow("position"))) throw new SQLiteException("Missing food");
            foods.add(readFood(row, hasBasis));
        } while (row.moveToNext() && !row.isNull(1) && row.getLong(1) == id);
        return new Meal(id, new Entry(day, slot, foods), zone, created);
    }

    private static Food readFood(Cursor row, boolean hasBasis) {
        Nutrients nutrients = new Nutrients(
                decimal(row, "calories"), decimal(row, "carbohydrate"), decimal(row, "protein"),
                decimal(row, "fat"), decimal(row, "sugar"), decimal(row, "fiber"),
                decimal(row, "saturated_fat"), decimal(row, "sodium"), decimal(row, "cholesterol"));
        Source source = new Source(
                value(row, "source_kind"), value(row, "provider"), value(row, "data_id"), value(row, "data_version"),
                decimal(row, "basis_amount"), value(row, "basis_unit"), value(row, "source_link"),
                value(row, "recognition"), value(row, "correction"));
        String basis = hasBasis ? value(row, BASIS) : null;
        return new Food(value(row, "name"), decimal(row, "amount"), value(row, "unit"),
                value(row, "method"), nutrients, source, basis == null ? Basis.UNSPECIFIED : Basis.valueOf(basis));
    }

    private static BigDecimal decimal(Cursor row, String column) {
        String value = value(row, column);
        return value == null ? null : new BigDecimal(value);
    }

    private static String value(Cursor row, String column) {
        return row.getString(row.getColumnIndexOrThrow(column));
    }

    long create(long expected, Entry entry, ZoneId zone, Instant created) {
        return write(expected, (db, next) -> {
            ContentValues parent = parentValues(entry);
            parent.put("id", next);
            parent.put("zone_id", zone.getId());
            parent.put("created_at", created.toEpochMilli());
            db.insertOrThrow("meal", null, parent);
            insertFoods(db, next, entry.foods());
            clearCompletion(db, entry.day().toString());
        });
    }

    void update(long expected, long id, Entry entry) {
        write(expected, (db, next) -> {
            String[] target = {Long.toString(id)};
            String originalDay = mealDay(db, target);
            if (db.update("meal", parentValues(entry), "id=?", target) != 1) throw new Conflict();
            db.delete("meal_food", "meal_id=?", target);
            insertFoods(db, id, entry.foods());
            clearCompletion(db, originalDay);
            String destination = entry.day().toString();
            if (!destination.equals(originalDay)) clearCompletion(db, destination);
        });
    }

    void delete(long expected, long id) {
        write(expected, (db, next) -> {
            String[] target = {Long.toString(id)};
            String originalDay = mealDay(db, target);
            if (db.delete("meal", "id=?", target) != 1) throw new Conflict();
            clearCompletion(db, originalDay);
        });
    }

    long markComplete(long expected, LocalDate day) {
        String localDay = day.toString();
        return write(expected, (db, next) -> {
            try (Cursor row = db.rawQuery("SELECT 1 FROM meal WHERE local_day=? LIMIT 1", new String[]{localDay})) {
                if (!row.moveToFirst()) throw new Conflict();
            }
            ContentValues values = new ContentValues();
            values.put("local_day", localDay);
            if (db.insertWithOnConflict(DAY_COMPLETION_TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1) {
                throw new Conflict();
            }
        });
    }

    private static String mealDay(SQLiteDatabase db, String[] target) {
        try (Cursor row = db.rawQuery("SELECT local_day FROM meal WHERE id=?", target)) {
            if (!row.moveToFirst()) throw new Conflict();
            return row.getString(0);
        }
    }

    private static void clearCompletion(SQLiteDatabase db, String day) {
        db.delete(DAY_COMPLETION_TABLE, "local_day=?", new String[]{day});
    }

    private interface Mutation {
        void apply(SQLiteDatabase db, long nextRevision);
    }

    private long write(long expected, Mutation mutation) {
        if (expected < 0) throw new IllegalArgumentException("expected revision");
        synchronized (ACCESS) {
            photoHistoryEpoch++;
            NutritionCoaching.beginChange();
            try {
                mayCreate = !file.exists();
                try {
                    if (mayCreate && expected != 0) throw new Conflict();
                    if (!mayCreate) {
                        try (SQLiteDatabase existing = openReadOnly()) {
                            if (existing.getVersion() < VERSION) validateLegacySchema(existing);
                        }
                    }
                    SQLiteDatabase db = getWritableDatabase();
                    db.beginTransaction();
                    try {
                        long current;
                        try (Cursor row = db.rawQuery("SELECT revision FROM meal_state WHERE singleton=1", null)) {
                            current = revision(row);
                        }
                        if (expected != current) throw new Conflict();
                        if (current == Long.MAX_VALUE) throw new SQLiteException("Meal revision limit reached");
                        long next = current + 1;
                        ContentValues values = new ContentValues();
                        values.put("revision", next);
                        if (db.update("meal_state", values, "singleton=1 AND revision=?",
                                new String[]{Long.toString(current)}) != 1) throw new Conflict();
                        mutation.apply(db, next);
                        db.setTransactionSuccessful();
                        return next;
                    } finally {
                        db.endTransaction();
                    }
                } finally {
                    mayCreate = false;
                    close();
                }
            } finally {
                photoHistoryEpoch++;
                NutritionCoaching.endChange();
            }
        }
    }

    private static void validateLegacySchema(SQLiteDatabase db) {
        validateColumns(db, "SELECT singleton,revision FROM meal_state LIMIT 0");
        validateColumns(db, "SELECT id,local_day,zone_id,created_at,slot FROM meal LIMIT 0");
        validateColumns(db, "SELECT meal_id,position,name,amount,unit,method,calories,carbohydrate,protein,"
                + "fat,sugar,fiber,saturated_fat,sodium,cholesterol,source_kind,provider,data_id,data_version,"
                + "basis_amount,basis_unit,source_link,recognition,correction FROM meal_food LIMIT 0");
        if (db.getVersion() == 2) validateColumns(db, "SELECT local_day FROM meal_day_completion LIMIT 0");
        try (Cursor row = db.rawQuery("SELECT revision FROM meal_state WHERE singleton=1", null)) {
            revision(row);
            if (row.moveToNext()) throw new SQLiteException("Invalid meal revision");
        }
    }

    private static void validateColumns(SQLiteDatabase db, String query) {
        try (Cursor row = db.rawQuery(query, null)) {
            // Preparing the query validates the explicit columns, even for empty legacy tables.
            row.getColumnNames();
        }
    }

    private static ContentValues parentValues(Entry entry) {
        ContentValues parent = new ContentValues();
        parent.put("local_day", entry.day().toString());
        parent.put("slot", entry.slot().name());
        return parent;
    }

    private static void insertFoods(SQLiteDatabase db, long id, List<Food> foods) {
        for (int position = 0; position < foods.size(); position++) {
            ContentValues values = foodValues(foods.get(position));
            values.put("meal_id", id);
            values.put("position", position);
            db.insertOrThrow("meal_food", null, values);
        }
    }

    private static ContentValues foodValues(Food food) {
        ContentValues values = new ContentValues();
        values.put("name", food.name());
        putDecimal(values, "amount", food.amount());
        values.put("unit", food.unit());
        values.put("method", food.method());
        if (food.basis() != Basis.UNSPECIFIED) values.put(BASIS, food.basis().name());
        Nutrients nutrients = food.nutrients();
        putDecimal(values, "calories", nutrients.calories());
        putDecimal(values, "carbohydrate", nutrients.carbohydrate());
        putDecimal(values, "protein", nutrients.protein());
        putDecimal(values, "fat", nutrients.fat());
        putDecimal(values, "sugar", nutrients.sugar());
        putDecimal(values, "fiber", nutrients.fiber());
        putDecimal(values, "saturated_fat", nutrients.saturatedFat());
        putDecimal(values, "sodium", nutrients.sodium());
        putDecimal(values, "cholesterol", nutrients.cholesterol());
        Source source = food.source();
        values.put("source_kind", source.kind());
        values.put("provider", source.provider());
        values.put("data_id", source.dataId());
        values.put("data_version", source.dataVersion());
        putDecimal(values, "basis_amount", source.basisAmount());
        values.put("basis_unit", source.basisUnit());
        values.put("source_link", source.link());
        values.put("recognition", source.recognition());
        values.put("correction", source.correction());
        return values;
    }

    private static void putDecimal(ContentValues values, String key, BigDecimal value) {
        values.put(key, value == null ? null : value.toPlainString());
    }
}
