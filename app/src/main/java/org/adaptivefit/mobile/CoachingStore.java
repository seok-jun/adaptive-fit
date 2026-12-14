package org.adaptivefit.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.os.Build;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class CoachingStore extends SQLiteOpenHelper {
    static final String LOSS = "loss", GROWTH = "growth", MAINTAIN = "maintain";
    private static final Pattern DECIMAL = Pattern.compile("(?:\\p{Nd}+(?:\\.\\p{Nd}*)?|\\.\\p{Nd}+)");
    private static final String FIRST_DATE = "0001-01-01", LAST_DATE = "9999-12-31";
    private static final Object PROFILE_WRITES = new Object();
    private final Context context;

    CoachingStore(Context context) {
        super(context, "coaching.db", null, 1, db -> {
            // The platform default deletes the file and retries with an empty database.
            throw new SQLiteDatabaseCorruptException("Cannot access damaged coaching database");
        });
        this.context = context;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE coaching (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("Unsupported coaching database version");
    }

    private String read(String key) {
        try (Cursor row = getReadableDatabase().rawQuery(
                "SELECT value FROM coaching WHERE key = ?", new String[]{key})) {
            if (row.moveToFirst()) return row.getString(0);
        }
        SharedPreferences legacy = context.getSharedPreferences("coaching", Context.MODE_PRIVATE);
        return legacy.getString(key, null);
    }

    private void write(String key, String value, boolean nutritionInput) {
        if (nutritionInput) NutritionCoaching.beginChange();
        try (SQLiteStatement statement = getWritableDatabase().compileStatement(
                "INSERT OR REPLACE INTO coaching (key, value) VALUES (?, ?)")) {
            statement.bindString(1, key);
            statement.bindString(2, value);
            if (statement.executeInsert() == -1) throw new SQLiteException("Coaching write failed");
        } finally {
            if (nutritionInput) NutritionCoaching.endChange();
        }
    }

    private static String validGoal(String value) {
        if (LOSS.equals(value) || GROWTH.equals(value) || MAINTAIN.equals(value)) return value;
        throw new IllegalArgumentException("Unknown coaching goal");
    }

    String goal() {
        String value = read("goal");
        return value == null ? null : validGoal(value);
    }

    void saveGoal(String value) {
        synchronized (PROFILE_WRITES) {
            write("goal", validGoal(value), true);
        }
    }

    static BigDecimal positiveDecimal(String text, char decimalSeparator) {
        String plain = text.replace(decimalSeparator, '.');
        if (!DECIMAL.matcher(plain).matches()) throw new NumberFormatException();
        BigDecimal value = new BigDecimal(plain);
        if (value.signum() <= 0) throw new NumberFormatException();
        return value.stripTrailingZeros();
    }

    SortedSet<LocalDate> measurementDates(LocalDate first, LocalDate until) {
        // A weight session can stay open for years. Visit stored date keys only.
        SortedSet<LocalDate> dates = new TreeSet<>();
        String start = first.toString(), end = until.toString();
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT key FROM coaching WHERE key >= ? AND key < ?", new String[]{start, end})) {
            while (rows.moveToNext()) dates.add(LocalDate.parse(rows.getString(0)));
        }
        SharedPreferences legacy = context.getSharedPreferences("coaching", Context.MODE_PRIVATE);
        for (String key : legacy.getAll().keySet()) {
            if (key.compareTo(start) >= 0 && key.compareTo(end) < 0) dates.add(LocalDate.parse(key));
        }
        return dates;
    }

    BigDecimal weight(LocalDate day) {
        String value = read(day.toString());
        return value == null ? null : positiveDecimal(value, '.');
    }

    static NavigableMap<LocalDate, BigDecimal> readWeights(Context context, LocalDate today) {
        // Neither a database path lookup nor SharedPreferences backup recovery may create files.
        File data = context.getDataDir();
        File database = new File(data, "databases/coaching.db");
        Map<String, String> raw = new TreeMap<>();
        String first = LocalDate.of(1, 1, 1).toString(), last = today.toString();
        if (database.exists()) {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY,
                    damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read coaching measurements"); })) {
                if (Build.VERSION.SDK_INT >= 35) {
                    db.beginTransactionReadOnly();
                    try {
                        readWeightRows(db, first, last, raw);
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                } else {
                    // Keep cursor window refills on the same read-only connection and snapshot.
                    db.disableWriteAheadLogging();
                    db.execSQL("SAVEPOINT body_read");
                    readWeightRows(db, first, last, raw);
                    db.execSQL("RELEASE SAVEPOINT body_read");
                }
            }
        }
        readLegacyWeights(data, first, last, raw);
        NavigableMap<LocalDate, BigDecimal> result = new TreeMap<>();
        raw.forEach((key, value) -> {
            if (value == null) throw new SQLiteException("Cannot read body weight");
            result.put(LocalDate.parse(key), positiveDecimal(value, '.'));
        });
        return result;
    }

    private static void readWeightRows(SQLiteDatabase db, String first, String last, Map<String, String> raw) {
        if (db.getVersion() != 1) throw new SQLiteException("Unsupported coaching database version");
        // Keep a damaged SQLite key authoritative without asking Cursor to convert a BLOB to text.
        try (Cursor rows = db.rawQuery("SELECT key, CASE WHEN typeof(value) = 'text' THEN value END"
                + " FROM coaching WHERE key >= ? AND key <= ?",
                new String[]{first, last})) {
            while (rows.moveToNext()) raw.put(rows.getString(0), rows.getString(1));
        }
    }

    private static void readLegacyWeights(File data, String first, String last, Map<String, String> raw) {
        File prefs = new File(data, "shared_prefs");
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
                if (key == null || key.compareTo(first) < 0 || key.compareTo(last) > 0 || raw.containsKey(key)) {
                    continue;
                }
                parser.require(XmlPullParser.START_TAG, null, "string");
                raw.put(key, parser.nextText());
            }
        } catch (IOException | XmlPullParserException failure) {
            throw new IllegalStateException("Cannot read legacy coaching measurements", failure);
        }
    }

    void saveWeight(LocalDate day, BigDecimal kg) {
        if (kg.signum() <= 0) throw new IllegalArgumentException("Expected positive weight");
        synchronized (PROFILE_WRITES) {
            write(day.toString(), kg.toPlainString(), true);
        }
    }

    record ProfileValue(BigDecimal number, boolean error) {}

    record Profile(String goal, boolean goalError, boolean legacyError,
                   Map<BodyProfileInput.Field, ProfileValue> scalars,
                   NavigableMap<LocalDate, Map<BodyProfileInput.Field, ProfileValue>> measurements) {
        ProfileValue value(BodyProfileInput.Field field, LocalDate date) {
            Map<BodyProfileInput.Field, ProfileValue> values = field.dated ? measurements.get(date) : scalars;
            ProfileValue result = values == null ? null : values.get(field);
            return result == null
                    ? new ProfileValue(null, legacyError && field == BodyProfileInput.Field.WEIGHT)
                    : result;
        }
    }

    static Profile readProfile(Context context) {
        return readProfile(context, false);
    }

    static Profile readEnergyProfile(Context context) {
        return readProfile(context, true);
    }

    private static Profile readProfile(Context context, boolean energyOnly) {
        synchronized (PROFILE_WRITES) {
            Map<String, String> raw = new HashMap<>();
            readProfileDatabase(context, db -> {
                readWeightRows(db, FIRST_DATE, LAST_DATE, raw);
                if (energyOnly) {
                    readExtraRows(db, BodyProfileInput.Field.HEIGHT, LAST_DATE, raw);
                } else {
                    readExact(db, "goal", raw);
                    readExtrasRows(db, LAST_DATE, raw);
                }
            });
            boolean legacyError = false;
            try {
                readProfileLegacy(context, key -> (!energyOnly && "goal".equals(key)) || profileDate(key) != null)
                        .forEach((key, value) -> {
                            if (!raw.containsKey(key)) raw.put(key, value);
                        });
            } catch (IllegalStateException failure) {
                legacyError = true;
            }
            return decodeProfile(raw, legacyError);
        }
    }

    private static Profile decodeProfile(Map<String, String> raw, boolean legacyError) {
        Map<BodyProfileInput.Field, ProfileValue> scalars = new EnumMap<>(BodyProfileInput.Field.class);
        NavigableMap<LocalDate, Map<BodyProfileInput.Field, ProfileValue>> measurements = new TreeMap<>();
        for (BodyProfileInput.Field field : BodyProfileInput.Field.values()) {
            if (!field.dated) {
                if (raw.containsKey(field.key)) scalars.put(field, decodeValue(field, raw.get(field.key)));
                continue;
            }
            raw.forEach((key, value) -> {
                if (!key.startsWith(field.key)) return;
                LocalDate day = profileDate(key.substring(field.key.length()));
                if (day != null) {
                    measurements.computeIfAbsent(day, ignored -> new EnumMap<>(BodyProfileInput.Field.class))
                            .put(field, decodeValue(field, value));
                }
            });
        }
        String goal = raw.get("goal");
        boolean goalError = legacyError && !raw.containsKey("goal");
        if (raw.containsKey("goal")) {
            try {
                validGoal(goal);
            } catch (IllegalArgumentException invalid) {
                goal = null;
                goalError = true;
            }
        }
        return new Profile(goal, goalError, legacyError, scalars, measurements);
    }

    private static ProfileValue decodeValue(BodyProfileInput.Field field, String value) {
        if (value == null) return new ProfileValue(null, true);
        try {
            BigDecimal number = field == BodyProfileInput.Field.WEIGHT
                    ? positiveDecimal(value, '.') : BodyProfileInput.parse(field, value, '.');
            return new ProfileValue(number, false);
        } catch (IllegalArgumentException invalid) {
            return new ProfileValue(null, true);
        }
    }

    private static LocalDate profileDate(String key) {
        if (key.length() != 10 || key.compareTo(FIRST_DATE) < 0 || key.compareTo(LAST_DATE) > 0) return null;
        try {
            LocalDate date = LocalDate.parse(key);
            return date.toString().equals(key) ? date : null;
        } catch (java.time.format.DateTimeParseException invalid) {
            return null;
        }
    }

    private static void readProfileDatabase(Context context, java.util.function.Consumer<SQLiteDatabase> read) {
        File database = new File(context.getDataDir(), "databases/coaching.db");
        if (!database.exists()) return;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null, SQLiteDatabase.OPEN_READONLY,
                damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read body profile"); })) {
            if (Build.VERSION.SDK_INT >= 35) {
                db.beginTransactionReadOnly();
                try {
                    requireVersion(db);
                    read.accept(db);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } else {
                db.disableWriteAheadLogging();
                db.execSQL("SAVEPOINT body_profile");
                requireVersion(db);
                read.accept(db);
                db.execSQL("RELEASE SAVEPOINT body_profile");
            }
        }
    }

    private static void requireVersion(SQLiteDatabase db) {
        if (db.getVersion() != 1) throw new SQLiteException("Unsupported coaching database version");
    }

    private static void readExact(SQLiteDatabase db, String key, Map<String, String> raw) {
        try (Cursor row = db.rawQuery("SELECT value FROM coaching WHERE key = ?", new String[]{key})) {
            if (row.moveToFirst()) raw.put(key, row.getString(0));
        }
    }

    private static void readExtrasRows(SQLiteDatabase db, String last, Map<String, String> raw) {
        for (BodyProfileInput.Field field : BodyProfileInput.Field.values()) {
            if (field == BodyProfileInput.Field.WEIGHT) continue;
            readExtraRows(db, field, last, raw);
        }
    }

    private static void readExtraRows(SQLiteDatabase db, BodyProfileInput.Field field,
                                      String last, Map<String, String> raw) {
        String firstKey = field.dated ? field.key + FIRST_DATE : field.key;
        String lastKey = field.dated ? field.key + last : field.key;
        // Keep a present damaged key as null without loading a non-text value into the cursor.
        try (Cursor rows = db.rawQuery("SELECT key, CASE WHEN typeof(value) = 'text' THEN value END "
                + "FROM coaching WHERE key >= ? AND key <= ?", new String[]{firstKey, lastKey})) {
            while (rows.moveToNext()) raw.put(rows.getString(0), rows.getString(1));
        }
    }

    static BodyRecords.Extras readProfileExtras(Context context, LocalDate today) {
        Map<String, String> raw = new HashMap<>();
        try {
            readProfileDatabase(context, db -> readExtrasRows(db, today.toString(), raw));
        } catch (SQLiteException failure) {
            return BodyRecords.Extras.EMPTY;
        }
        Profile decoded = decodeProfile(raw, false);
        Map<LocalDate, BigDecimal> fat = new TreeMap<>();
        Map<LocalDate, BigDecimal> muscle = new TreeMap<>();
        decoded.measurements().forEach((day, values) -> {
            BigDecimal fatValue = decoded.value(BodyProfileInput.Field.FAT, day).number();
            BigDecimal muscleValue = decoded.value(BodyProfileInput.Field.MUSCLE, day).number();
            if (fatValue != null) fat.put(day, fatValue);
            if (muscleValue != null) muscle.put(day, muscleValue);
        });
        return new BodyRecords.Extras(decoded.value(BodyProfileInput.Field.HEIGHT, null).number(),
                decoded.value(BodyProfileInput.Field.GOAL, null).number(), fat, muscle);
    }

    private static Map<String, String> readProfileLegacy(Context context, String onlyKey) {
        return readProfileLegacy(context, onlyKey::equals);
    }

    private static Map<String, String> readProfileLegacy(Context context, Predicate<String> include) {
        File prefs = new File(context.getDataDir(), "shared_prefs");
        File backup = new File(prefs, "coaching.xml.bak");
        File file = backup.exists() ? backup : new File(prefs, "coaching.xml");
        Map<String, String> raw = new HashMap<>();
        if (!file.exists()) return raw;
        try (FileInputStream input = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(input, null);
            parser.nextTag();
            parser.require(XmlPullParser.START_TAG, null, "map");
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.getEventType() != XmlPullParser.START_TAG || parser.getDepth() != 2) continue;
                String key = parser.getAttributeValue(null, "name");
                if (key == null || !include.test(key)) continue;
                String value = "string".equals(parser.getName()) ? readLegacyString(parser) : null;
                raw.put(key, value);
            }
        } catch (IOException | XmlPullParserException failure) {
            throw new IllegalStateException("Cannot read legacy body profile", failure);
        }
        return raw;
    }

    private static String readLegacyString(XmlPullParser parser) throws IOException, XmlPullParserException {
        StringBuilder value = new StringBuilder();
        boolean nested = false;
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            int event = parser.getEventType();
            if (event == XmlPullParser.END_TAG && parser.getDepth() == 2) {
                return nested ? null : value.toString();
            }
            if (event == XmlPullParser.START_TAG) nested = true;
            if (event == XmlPullParser.TEXT && !nested) value.append(parser.getText());
        }
        throw new XmlPullParserException("Unclosed legacy value");
    }

    void saveProfileScalar(BodyProfileInput.Field field, BigDecimal value) {
        if (field.dated) throw new IllegalArgumentException("Expected a single profile value");
        BigDecimal checked = field.validate(value);
        synchronized (PROFILE_WRITES) {
            write(field.key, checked.toPlainString(), field == BodyProfileInput.Field.HEIGHT);
        }
    }

    void saveProfileMeasurement(BodyProfileInput.Field field, LocalDate day, BigDecimal value) {
        if (!field.dated || profileDate(day.toString()) == null) {
            throw new IllegalArgumentException("Expected a dated profile value");
        }
        BigDecimal checked = field.validate(value);
        synchronized (PROFILE_WRITES) {
            if (day.isAfter(LocalDate.now())) {
                if (field != BodyProfileInput.Field.WEIGHT
                        || readProfile(context).value(field, day).number() == null) {
                    throw new FutureMeasurement();
                }
            }
            write(field.key + day, checked.toPlainString(), field == BodyProfileInput.Field.WEIGHT);
        }
    }

    static final class FutureMeasurement extends IllegalArgumentException {}

    enum Deletion { DELETED, NOT_FUTURE, ABSENT }

    Deletion deleteProfileWeight(LocalDate day) {
        String key = day.toString();
        if (profileDate(key) == null) throw new IllegalArgumentException("Invalid measurement date");
        synchronized (PROFILE_WRITES) {
            if (!day.isAfter(LocalDate.now())) return Deletion.NOT_FUTURE;
            Map<String, String> database = new HashMap<>();
            readProfileDatabase(context, db -> readExact(db, key, database));
            Map<String, String> legacy = readProfileLegacy(context, key);
            boolean hasDatabase = database.containsKey(key);
            boolean hasLegacy = legacy.containsKey(key);
            String value = hasDatabase ? database.get(key) : legacy.get(key);
            if (decodeValue(BodyProfileInput.Field.WEIGHT, value).number() == null) return Deletion.ABSENT;
            if (!day.isAfter(LocalDate.now())) return Deletion.NOT_FUTURE;
            NutritionCoaching.beginChange();
            try {
                if (!hasDatabase) {
                    removeLegacyWeight(key, legacy.get(key));
                    return Deletion.DELETED;
                }

                SQLiteDatabase db = getWritableDatabase();
                db.beginTransaction();
                try {
                    if (!day.isAfter(LocalDate.now())) return Deletion.NOT_FUTURE;
                    if (db.delete("coaching", "key = ?", new String[]{key}) != 1) {
                        throw new SQLiteException("Body profile weight changed");
                    }
                    if (hasLegacy) {
                        if (!day.isAfter(LocalDate.now())) return Deletion.NOT_FUTURE;
                        removeLegacyWeight(key, legacy.get(key));
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                return Deletion.DELETED;
            } finally {
                NutritionCoaching.endChange();
            }
        }
    }

    private void removeLegacyWeight(String key, String expected) {
        SharedPreferences prefs = context.getSharedPreferences("coaching", Context.MODE_PRIVATE);
        Object memory = prefs.getAll().get(key);
        Map<String, String> disk = readProfileLegacy(context, key);
        if (!disk.containsKey(key) || !java.util.Objects.equals(expected, disk.get(key))
                || !prefs.contains(key)
                || (expected == null ? memory instanceof String : !expected.equals(memory))) {
            throw new IllegalStateException("Legacy body profile weight changed");
        }
        boolean removed = prefs.edit().remove(key).commit();
        disk = readProfileLegacy(context, key);
        if (removed && !disk.containsKey(key)) return;
        if (disk.containsKey(key)) {
            String authoritative = disk.get(key);
            restoreLegacyValue(prefs, key, authoritative == null ? memory : authoritative);
        }
        throw new IllegalStateException("Legacy body profile weight could not be removed");
    }

    @SuppressWarnings("unchecked")
    private static void restoreLegacyValue(SharedPreferences prefs, String key, Object value) {
        SharedPreferences.Editor edit = prefs.edit();
        if (value instanceof String text) edit.putString(key, text);
        else if (value instanceof Integer number) edit.putInt(key, number);
        else if (value instanceof Long number) edit.putLong(key, number);
        else if (value instanceof Float number) edit.putFloat(key, number);
        else if (value instanceof Boolean flag) edit.putBoolean(key, flag);
        else if (value instanceof java.util.Set<?> set) edit.putStringSet(key, (java.util.Set<String>) set);
        edit.commit();
    }
}
