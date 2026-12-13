package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.adaptivefit.mobile.TabsMyPageFlowTest.require;

final class MealStoreFixture {
    private static final LocalDate DAY = LocalDate.of(2025, 3, 7);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Instant MIDNIGHT = Instant.parse("2025-03-06T15:00:00Z");

    static void verify(Context app) throws Exception {
        roundTrip(app);
        unsupportedDatabases(app);
    }

    private static void roundTrip(Context app) {
        String name = "fixture-meal-" + UUID.randomUUID() + ".db";
        File file = app.getDatabasePath(name);
        MealLog.Entry originalRequest;
        long deletedId;
        try (MealStore fixture = new MealStore(app, name)) {
            LocalDate original = DAY.minusDays(1);
            require(fixture.day(original).revision() == 0 && !file.exists(), "missing fixture remains absent on read");
            var source = new MealLog.Source("CATALOG", "fixture", "item-1", "v2", new BigDecimal("12.500"),
                    "g", "https://example.test/data", "OBSERVED", "corrected");
            var nutrients = new MealLog.Nutrients(BigDecimal.ZERO, new BigDecimal("0.125"), new BigDecimal("1.0"),
                    new BigDecimal("2.5"), null, new BigDecimal("0.0501"), new BigDecimal("0.1"),
                    new BigDecimal("3.44"), new BigDecimal("5.01"));
            var first = new MealLog.Food("사과", new BigDecimal("0.250"), "개", "CATALOG", nutrients, source);
            var second = new MealLog.Food("사과", new BigDecimal("13.75"), "g", "LABEL",
                    new MealLog.Nutrients(null, null, null, null, BigDecimal.ZERO, null, null, null, null),
                    new MealLog.Source("LABEL", "label", "item-2", "v1", BigDecimal.ONE, "개", null, null, null));
            var entry = new MealLog.Entry(original, MealLog.Slot.SNACK, List.of(first, second));
            long id = fixture.create(0, entry, SEOUL, MIDNIGHT.minusSeconds(60));
            originalRequest = entry;
            deletedId = id;
            rejects(MealStore.Conflict.class, () -> fixture.create(0, entry, SEOUL, MIDNIGHT));
            require(fixture.day(original).meals().size() == 1 && fixture.day(original).revision() == 1, "duplicate create rejected");
            long other = fixture.create(1, entry, ZoneId.of("UTC"), MIDNIGHT);
            require(fixture.day(original).meals().stream().map(MealLog.Meal::id).toList().equals(List.of(other, id)),
                    "same-day meals remain distinct and newest first");
            var moved = new MealLog.Entry(DAY, MealLog.Slot.BREAKFAST, List.of(first, second));
            fixture.update(2, id, moved);
            rejects(MealStore.Conflict.class, () -> fixture.update(2, id, entry));
            var restored = fixture.status(id).meal();
            require(restored.entry().equals(moved) && restored.zone().equals(SEOUL)
                    && restored.createdAt().equals(MIDNIGHT.minusSeconds(60)) && restored.complete(),
                    "date and slot edit preserves all snapshot columns, zone and time");
            require(fixture.day(original).meals().get(0).id() == other && fixture.day(DAY).meals().size() == 1
                    && fixture.day(DAY).completion() == MealLog.DayCompletion.UNASSESSED, "stored-day equality and daily state");
            require(restored.entry().foods().get(0).nutrients().calories().equals(BigDecimal.ZERO)
                    && restored.entry().foods().get(0).nutrients().sugar() == null, "known zero and unknown differ");

            var changed = new MealLog.FoodInput(first.name(), "1.5", first.unit(), first).confirmedFood();
            var reordered = new MealLog.Entry(DAY, MealLog.Slot.BREAKFAST, List.of(second, changed));
            fixture.update(3, id, reordered);
            require(fixture.status(id).meal().entry().equals(reordered) && changed.source().equals(MealLog.Source.UNKNOWN)
                    && changed.nutrients().equals(MealLog.Nutrients.UNKNOWN), "only changed row invalidates its snapshot");

            exec(file, "CREATE TRIGGER fail_second BEFORE INSERT ON meal_food WHEN NEW.position=1 "
                    + "BEGIN SELECT RAISE(ABORT,'fixture'); END");
            rejects(SQLiteException.class, () -> fixture.create(4, entry, SEOUL, MIDNIGHT));
            require(fixture.day(original).meals().size() == 1 && fixture.status(id).revision() == 4, "failed new meal rolls back");
            rejects(SQLiteException.class, () -> fixture.update(4, id, moved));
            require(fixture.status(id).meal().entry().equals(reordered) && fixture.status(id).revision() == 4, "failed edit rolls back");
            exec(file, "DROP TRIGGER fail_second");
            var removed = new MealLog.Entry(DAY, MealLog.Slot.BREAKFAST, List.of(second));
            fixture.update(4, id, removed);
            require(fixture.status(id).meal().entry().equals(removed) && fixture.status(id).revision() == 5
                    && count(file, "SELECT * FROM meal_food WHERE meal_id=" + id) == 1, "explicit retry removes old food row");

            fixture.delete(5, other);
            exec(file, "CREATE TRIGGER fail_delete AFTER DELETE ON meal_food BEGIN SELECT RAISE(ABORT,'fixture'); END");
            rejects(SQLiteException.class, () -> fixture.delete(6, id));
            require(fixture.status(id).meal().entry().equals(removed) && fixture.status(id).revision() == 6, "failed deletion rolls back");
            exec(file, "DROP TRIGGER fail_delete");
            fixture.delete(6, id);
        }
        try (MealStore reopened = new MealStore(app, name)) {
            require(reopened.day(DAY).revision() == 7 && reopened.day(DAY).meals().isEmpty(), "deletion survives reopening");
            rejects(MealStore.Conflict.class, () -> reopened.create(0, originalRequest, SEOUL, MIDNIGHT.minusSeconds(60)));
            require(count(file, "SELECT * FROM meal") == 0 && count(file, "SELECT * FROM meal_food") == 0,
                    "stale producer cannot resurrect deleted rows");
            MealLog.Entry replacementEntry = example(originalRequest.day());
            long replacement = reopened.create(7, replacementEntry, SEOUL, MIDNIGHT);
            var replacementBefore = reopened.status(replacement);
            rejects(MealStore.Conflict.class, () -> reopened.create(0, originalRequest, SEOUL, MIDNIGHT.minusSeconds(60)));
            rejects(MealStore.Conflict.class, () -> reopened.update(6, deletedId, example(DAY)));
            rejects(MealStore.Conflict.class, () -> reopened.delete(6, deletedId));
            rejects(MealStore.Conflict.class, () -> reopened.update(8, deletedId, example(DAY)));
            require(replacement != deletedId && reopened.status(replacement).equals(replacementBefore)
                    && reopened.status(deletedId).meal() == null && count(file, "SELECT * FROM meal_food WHERE meal_id=" + deletedId) == 0
                    && count(file, "PRAGMA foreign_key_check") == 0, "old commands cannot change replacement or leave orphans");
            exec(file, "UPDATE meal_state SET revision=9223372036854775807");
            rejects(SQLiteException.class, () -> reopened.create(Long.MAX_VALUE, example(DAY), SEOUL, MIDNIGHT));
            require(reopened.status(replacement).revision() == Long.MAX_VALUE
                    && reopened.status(replacement).meal().equals(replacementBefore.meal()), "revision limit preserves meal");
        } finally {
            app.deleteDatabase(name);
        }
    }

    private static void unsupportedDatabases(Context app) throws Exception {
        for (int version : new int[]{-1, 0, 2}) {
            String name = "fixture-invalid-" + UUID.randomUUID() + ".db";
            File file = app.getDatabasePath(name);
            require(file.getParentFile().isDirectory() || file.getParentFile().mkdirs(), "fixture DB directory");
            try {
                if (version == -1) {
                    Files.write(file.toPath(), "database bytes to preserve".getBytes(StandardCharsets.UTF_8));
                } else {
                    try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                        db.execSQL("CREATE TABLE evidence (value TEXT NOT NULL)");
                        db.execSQL("INSERT INTO evidence VALUES ('fixture')");
                        db.setVersion(version);
                    }
                }
                byte[] before = Files.readAllBytes(file.toPath());
                try (MealStore invalid = new MealStore(app, name)) {
                    rejects(SQLiteException.class, () -> invalid.day(DAY));
                    rejects(SQLiteException.class, () -> invalid.create(0, example(DAY), SEOUL, MIDNIGHT));
                }
                require(Arrays.equals(before, Files.readAllBytes(file.toPath())), "bad database preserved, version=" + version);
            } finally {
                app.deleteDatabase(name);
            }
        }
    }

    static MealLog.Entry example(LocalDate day) {
        return new MealLog.Entry(day, MealLog.Slot.SNACK,
                List.of(new MealLog.FoodInput("사과", "1", "개", null).confirmedFood()));
    }

    static void exec(File file, String sql) {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL(sql);
        }
    }

    static int count(File file, String sql) {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor rows = db.rawQuery(sql, null)) {
            return rows.getCount();
        }
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private MealStoreFixture() {}
}
