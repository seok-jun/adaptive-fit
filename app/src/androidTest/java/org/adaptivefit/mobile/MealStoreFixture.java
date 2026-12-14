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

    static void verifyDaily(Context app) throws Exception {
        legacyUpgrade(app, false);
        legacyUpgrade(app, true);
        malformedLegacy(app, true);
        malformedLegacy(app, false);
        dailyTransactions(app);
    }

    static void verifyPhotoHistory(Context app) throws Exception {
        legacyUpgrade(app, false);
        photoHistoryV2(app);
        String name = "fixture-history-" + UUID.randomUUID() + ".db";
        File file = app.getDatabasePath(name);
        try (MealStore fixture = new MealStore(app, name)) {
            require(fixture.photoHistory(DAY, 0).equals(new MealStore.Recent(0, List.of())) && !file.exists(),
                    "history on an empty installation is read only");
            var earlier = new MealLog.Entry(DAY.minusDays(1), MealLog.Slot.LUNCH, List.of(
                    new MealLog.FoodInput("국수", "52", "g", null, MealLog.Basis.COOKED).confirmedFood()));
            long previous = fixture.create(0, earlier, SEOUL, MIDNIGHT);
            long edited = fixture.create(1, example(DAY), SEOUL, MIDNIGHT);
            long future = fixture.create(2, example(DAY.plusDays(1)), SEOUL, MIDNIGHT);
            long older = fixture.create(3, example(DAY.minusDays(2)), SEOUL, MIDNIGHT);
            require(ids(fixture.photoHistory(DAY, edited)).equals(List.of(previous, older)),
                    "past edit target excludes its original ID and future days");
            require(ids(fixture.photoHistory(DAY, 0)).equals(List.of(edited, previous, older)),
                    "same-date copy includes original, date ordering takes priority over ID");
            require(ids(fixture.photoHistory(DAY.plusDays(1), 0)).get(0) == future,
                    "future rows appear only for an appropriate target date");
            var earlierSnapshot = fixture.photoHistory(DAY, edited);
            long epoch = fixture.verifyPhotoHistory(earlierSnapshot.revision());
            require(MealStore.isPhotoHistoryCurrent(epoch), "confirmation sees one stored revision");
            var replacement = new MealLog.Entry(DAY.minusDays(1), MealLog.Slot.LUNCH, List.of(
                    new MealLog.FoodInput("오트밀", "41", "g", null, MealLog.Basis.DRY).confirmedFood()));
            fixture.update(4, previous, replacement);
            require(!MealStore.isPhotoHistoryCurrent(epoch) && fixture.verifyPhotoHistory(4) < 0,
                    "updated food invalidates a prior confirmation");
            var revised = fixture.photoHistory(DAY, edited).meals().get(0).entry();
            require(revised.equals(replacement) && revised.foods().get(0).source().equals(MealLog.Source.UNKNOWN),
                    "requery uses updated food and its actual dry quantity without requiring a photo marker");
            fixture.delete(5, previous);
            require(ids(fixture.photoHistory(DAY, edited)).equals(List.of(older)), "deleted meals stop appearing");
            for (int revision = 6; revision < 68; revision++) fixture.create(revision, example(DAY), SEOUL, MIDNIGHT);
        }
        try (MealStore reopened = new MealStore(app, name)) {
            MealStore.Recent capped = reopened.photoHistory(DAY, 0);
            require(capped.revision() == 68 && capped.meals().size() == 60
                    && capped.meals().get(0).id() == 68 && capped.meals().get(59).id() == 9
                    && capped.meals().stream().allMatch(meal -> meal.entry().day().equals(DAY)),
                    "60 eligible records in descending date/ID order after reopening");
        } finally {
            app.deleteDatabase(name);
        }
    }

    private static List<Long> ids(MealStore.Recent history) {
        return history.meals().stream().map(MealLog.Meal::id).toList();
    }

    private static void photoHistoryV2(Context app) throws Exception {
        String name = "fixture-history-v2-" + UUID.randomUUID() + ".db";
        File file = app.getDatabasePath(name);
        try (MealStore fixture = new MealStore(app, name)) {
            createLegacy(file, false);
            exec(file, "CREATE TABLE meal_day_completion (local_day TEXT NOT NULL PRIMARY KEY)");
            exec(file, "PRAGMA user_version=2");
            exec(file, "UPDATE meal_state SET revision=7");
            exec(file, "INSERT INTO meal VALUES (2,'" + DAY + "','Asia/Seoul'," + MIDNIGHT.toEpochMilli() + ",'LUNCH')");
            exec(file, "INSERT INTO meal_day_completion VALUES ('" + DAY + "')");
            exec(file, "INSERT INTO meal_food (meal_id,position,name,amount,unit,method,calories,source_kind,"
                    + "basis_amount,basis_unit,recognition) VALUES (2,0,'합성두유','20.50','mL','CATALOG','8.75',"
                    + "'PRODUCT','100','mL','SELECTED')");
            byte[] before = Files.readAllBytes(file.toPath());
            var previous = fixture.day(DAY);
            var snapshot = fixture.photoHistory(DAY, 0);
            var oldFood = previous.meals().get(0).entry().foods().get(0);
            require(previous.revision() == 7 && previous.completion() == MealLog.DayCompletion.COMPLETE
                    && snapshot.equals(new MealStore.Recent(7, previous.meals()))
                    && oldFood.basis() == MealLog.Basis.UNSPECIFIED && version(file) == 2
                    && Arrays.equals(before, Files.readAllBytes(file.toPath())), "v2 read keeps bytes and old nullable basis");
            var newFood = new MealLog.FoodInput("오트밀", "32", "g", null, MealLog.Basis.DRY).confirmedFood();
            long inserted = fixture.create(7, new MealLog.Entry(DAY.plusDays(1), MealLog.Slot.SNACK, List.of(newFood)),
                    SEOUL, MIDNIGHT);
            var after = fixture.day(DAY);
            require(after.revision() == 8 && after.meals().equals(previous.meals())
                    && after.completion() == previous.completion()
                    && fixture.status(inserted).meal().entry().foods().equals(List.of(newFood))
                    && version(file) == MealStore.VERSION && count(file, "PRAGMA foreign_key_check") == 0,
                    "v2 first write adds V3 basis and preserves legacy rows and completion");
        } finally {
            app.deleteDatabase(name);
        }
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
        for (int version : new int[]{-1, 0, MealStore.VERSION + 1}) {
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

    private static void legacyUpgrade(Context app, boolean abortMealWrite) throws Exception {
        String name = "fixture-legacy-" + UUID.randomUUID() + ".db";
        File file = app.getDatabasePath(name);
        LocalDate day = DAY.minusDays(1);
        try (MealStore fixture = new MealStore(app, name)) {
            createLegacy(file, false);
            exec(file, "UPDATE meal_state SET revision=7");
            exec(file, "INSERT INTO meal (id,local_day,zone_id,created_at,slot) VALUES (3,'" + day
                    + "','Asia/Seoul'," + MIDNIGHT.minusSeconds(60).toEpochMilli() + ",'DINNER')");
            exec(file, "INSERT INTO meal_food (meal_id,position,name,amount,unit,method,calories,protein,sugar,"
                    + "sodium,source_kind,provider,data_id,data_version,basis_amount,basis_unit,source_link,"
                    + "recognition,correction) VALUES (3,0,'fixture','12.500','g','CATALOG','0.005','0',NULL,"
                    + "'10.25','PRODUCT','fixture provider','legacy-id','test-v1','100','g',"
                    + "'https://example.test/catalog','SELECTED','checked')");
            byte[] beforeRead = Files.readAllBytes(file.toPath());
            MealLog.Day oldDay = fixture.day(day);
            MealLog.Meal oldMeal = oldDay.meals().get(0);
            require(oldMeal.id() == 3 && oldMeal.zone().equals(SEOUL)
                    && oldMeal.createdAt().equals(MIDNIGHT.minusSeconds(60)), "v1 date and identity");
            var food = oldMeal.entry().foods().get(0);
            require(food.amount().equals(new BigDecimal("12.500"))
                    && food.nutrients().calories().equals(new BigDecimal("0.005"))
                    && food.nutrients().protein().equals(BigDecimal.ZERO) && food.nutrients().sugar() == null
                    && food.nutrients().sodium().equals(new BigDecimal("10.25"))
                    && food.source().equals(new MealLog.Source("PRODUCT", "fixture provider", "legacy-id",
                        "test-v1", new BigDecimal("100"), "g", "https://example.test/catalog", "SELECTED", "checked")),
                    "v1 preserved food, nutrition and source snapshot");
            require(oldDay.revision() == 7 && oldDay.completion() == MealLog.DayCompletion.UNASSESSED
                    && fixture.day(DAY).meals().isEmpty()
                    && fixture.recent().equals(new MealStore.Recent(7, List.of(oldMeal)))
                    && fixture.status(3).equals(new MealStore.Status(7, oldMeal))
                    && version(file) == 1 && Arrays.equals(beforeRead, Files.readAllBytes(file.toPath())),
                    "v1 reads preserve bytes and expose an unassessed stored day");
            if (abortMealWrite) {
                exec(file, "CREATE TRIGGER fail_legacy_food BEFORE INSERT ON meal_food "
                        + "BEGIN SELECT RAISE(ABORT,'fixture'); END");
                rejects(SQLiteException.class, () -> fixture.create(7, example(DAY), SEOUL, MIDNIGHT));
                require(fixture.day(day).equals(oldDay) && fixture.day(DAY).meals().isEmpty(),
                        "first request rollback preserves v1 food, revision and unassessed days");
                require(count(file, "SELECT * FROM meal_day_completion") == 0,
                        "first request rollback leaves no completion rows");
            } else {
                require(fixture.markComplete(7, day) == 8
                        && fixture.day(day).equals(new MealLog.Day(day, 8, List.of(oldMeal), MealLog.DayCompletion.COMPLETE))
                        && fixture.recent().equals(new MealStore.Recent(8, List.of(oldMeal)))
                        && fixture.status(3).equals(new MealStore.Status(8, oldMeal)),
                        "first completion updates revision and preserves all legacy records");
            }
            require(version(file) == MealStore.VERSION && count(file, "PRAGMA foreign_key_check") == 0,
                    "first write installs complete v3 schema without breaking existing relations");
        } finally {
            app.deleteDatabase(name);
        }
    }

    private static void malformedLegacy(Context app, boolean missingColumn) throws Exception {
        String name = "fixture-malformed-legacy-" + UUID.randomUUID() + ".db";
        File file = app.getDatabasePath(name);
        try (MealStore fixture = new MealStore(app, name)) {
            createLegacy(file, missingColumn);
            if (!missingColumn) exec(file, "DELETE FROM meal_state");
            byte[] before = Files.readAllBytes(file.toPath());
            rejects(SQLiteException.class, () -> fixture.create(0, example(DAY), SEOUL, MIDNIGHT));
            require(version(file) == 1 && Arrays.equals(before, Files.readAllBytes(file.toPath()))
                    && count(file, "SELECT * FROM sqlite_master WHERE name='meal_day_completion'") == 0,
                    "malformed v1 stays byte-identical before any writable upgrade");
        } finally {
            app.deleteDatabase(name);
        }
    }

    private static void createLegacy(File file, boolean missingCalories) {
        require(file.getParentFile().isDirectory() || file.getParentFile().mkdirs(), "fixture DB directory");
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            db.execSQL("CREATE TABLE meal_state (singleton INTEGER PRIMARY KEY CHECK(singleton=1), "
                    + "revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
            db.execSQL("INSERT INTO meal_state(singleton,revision) VALUES(1,0)");
            db.execSQL("CREATE TABLE meal (id INTEGER PRIMARY KEY CHECK(id>0), local_day TEXT NOT NULL, "
                    + "zone_id TEXT NOT NULL, created_at INTEGER NOT NULL, "
                    + "slot TEXT NOT NULL CHECK(slot IN ('BREAKFAST','LUNCH','DINNER','SNACK')))");
            db.execSQL("CREATE INDEX meal_local_day ON meal(local_day,id DESC)");
            db.execSQL("CREATE TABLE meal_food (meal_id INTEGER NOT NULL REFERENCES meal(id) ON DELETE CASCADE, "
                    + "position INTEGER NOT NULL CHECK(position>=0), name TEXT NOT NULL, amount TEXT NOT NULL, "
                    + "unit TEXT NOT NULL, method TEXT NOT NULL, " + (missingCalories ? "" : "calories TEXT, ")
                    + "carbohydrate TEXT, protein TEXT, fat TEXT, sugar TEXT, fiber TEXT, saturated_fat TEXT, sodium TEXT, "
                    + "cholesterol TEXT, source_kind TEXT, provider TEXT, data_id TEXT, data_version TEXT, "
                    + "basis_amount TEXT, basis_unit TEXT, source_link TEXT, recognition TEXT, correction TEXT, "
                    + "PRIMARY KEY(meal_id,position))");
            db.setVersion(1);
        }
    }

    private static void dailyTransactions(Context app) {
        String name = "fixture-daily-" + UUID.randomUUID() + ".db";
        File file = app.getDatabasePath(name);
        LocalDate beforeMidnight = MealLog.localDay(MIDNIGHT.minusSeconds(60), SEOUL);
        LocalDate afterMidnight = MealLog.localDay(MIDNIGHT, SEOUL);
        LocalDate unrelated = afterMidnight.plusDays(5);
        try (MealStore fixture = new MealStore(app, name)) {
            var early = intakeEntry(beforeMidnight, "0.005");
            var late = intakeEntry(afterMidnight, "9");
            var moved = new MealLog.Entry(afterMidnight, early.slot(), early.foods());
            long earlyId = fixture.create(0, early, SEOUL, MIDNIGHT.minusSeconds(60));
            long lateId = fixture.create(1, late, SEOUL, MIDNIGHT);
            long remainingId = fixture.create(2, intakeEntry(beforeMidnight, "3"), ZoneId.of("UTC"), MIDNIGHT);
            fixture.create(3, example(unrelated), SEOUL, MIDNIGHT);
            require(fixture.day(beforeMidnight).meals().stream().map(MealLog.Meal::id).toList()
                    .equals(List.of(remainingId, earlyId))
                    && fixture.day(afterMidnight).meals().stream().map(MealLog.Meal::id).toList().equals(List.of(lateId)),
                    "midnight records separate by stored date, including when queried in a different time zone");
            requireCalories(fixture.day(beforeMidnight), "3.005");
            requireCalories(fixture.day(afterMidnight), "9");
            rejects(MealStore.Conflict.class, () -> fixture.markComplete(4, unrelated.plusDays(1)));

            MealLog.Day before = fixture.day(beforeMidnight);
            exec(file, "CREATE TRIGGER fail_completion BEFORE INSERT ON meal_day_completion "
                    + "BEGIN SELECT RAISE(ABORT,'fixture'); END");
            rejects(SQLiteException.class, () -> fixture.markComplete(4, beforeMidnight));
            require(fixture.day(beforeMidnight).equals(before), "completion INSERT rollback preserves full snapshot");
            exec(file, "DROP TRIGGER fail_completion");
            require(fixture.markComplete(4, beforeMidnight) == 5, "completion increments shared revision once");
            rejects(MealStore.Conflict.class, () -> fixture.markComplete(4, beforeMidnight));
            rejects(MealStore.Conflict.class, () -> fixture.markComplete(5, beforeMidnight));
            rejects(MealStore.Conflict.class, () -> fixture.create(4, example(unrelated), SEOUL, MIDNIGHT));
            rejects(MealStore.Conflict.class, () -> fixture.update(4, earlyId, moved));
            rejects(MealStore.Conflict.class, () -> fixture.delete(4, lateId));
            fixture.markComplete(5, afterMidnight);
            fixture.markComplete(6, unrelated);
            var sourceBefore = fixture.day(beforeMidnight);
            var destinationBefore = fixture.day(afterMidnight);
            var unrelatedBefore = fixture.day(unrelated);
            require(sourceBefore.completion() == MealLog.DayCompletion.COMPLETE
                    && destinationBefore.completion() == MealLog.DayCompletion.COMPLETE
                    && unrelatedBefore.completion() == MealLog.DayCompletion.COMPLETE,
                    "stale requests preserve all completion markers");

            exec(file, "CREATE TRIGGER fail_destination BEFORE DELETE ON meal_day_completion "
                    + "WHEN OLD.local_day='" + afterMidnight + "' BEGIN SELECT RAISE(ABORT,'fixture'); END");
            rejects(SQLiteException.class, () -> fixture.update(7, earlyId, moved));
            rejects(SQLiteException.class, () -> fixture.create(7, late, SEOUL, MIDNIGHT));
            rejects(SQLiteException.class, () -> fixture.delete(7, lateId));
            require(fixture.day(beforeMidnight).equals(sourceBefore)
                    && fixture.day(afterMidnight).equals(destinationBefore)
                    && fixture.day(unrelated).equals(unrelatedBefore),
                    "failed writes restore both markers, their food and the shared revision");
            exec(file, "DROP TRIGGER fail_destination");

            fixture.update(7, earlyId, moved);
            var sourceAfter = fixture.day(beforeMidnight);
            var destinationAfter = fixture.day(afterMidnight);
            require(sourceAfter.revision() == 8 && sourceAfter.completion() == MealLog.DayCompletion.UNASSESSED
                    && destinationAfter.revision() == 8
                    && destinationAfter.completion() == MealLog.DayCompletion.UNASSESSED
                    && sourceAfter.meals().stream().map(MealLog.Meal::id).toList().equals(List.of(remainingId))
                    && destinationAfter.meals().stream().map(MealLog.Meal::id).toList().equals(List.of(lateId, earlyId))
                    && fixture.status(earlyId).meal().createdAt().equals(MIDNIGHT.minusSeconds(60)),
                    "successful date move clears both days and keeps a single identity");
            requireCalories(sourceAfter, "3");
            requireCalories(destinationAfter, "9.005");

            fixture.markComplete(8, afterMidnight);
            fixture.update(9, lateId, intakeEntry(afterMidnight, "19"));
            require(fixture.day(afterMidnight).completion() == MealLog.DayCompletion.UNASSESSED, "same-day edit clears completion");
            fixture.markComplete(10, afterMidnight);
            long newId = fixture.create(11, late, SEOUL, MIDNIGHT);
            require(fixture.day(afterMidnight).completion() == MealLog.DayCompletion.UNASSESSED, "add clears completion");
            fixture.markComplete(12, afterMidnight);
            fixture.delete(13, newId);
            var finalDay = fixture.day(afterMidnight);
            require(finalDay.revision() == 14 && finalDay.completion() == MealLog.DayCompletion.UNASSESSED
                    && fixture.day(unrelated).completion() == MealLog.DayCompletion.COMPLETE
                    && fixture.day(unrelated).meals().equals(unrelatedBefore.meals()),
                    "delete clears completion for the affected day and preserves the unrelated date");
            requireCalories(finalDay, "19.005");
        } finally {
            app.deleteDatabase(name);
        }
    }

    private static MealLog.Entry intakeEntry(LocalDate day, String calories) {
        var input = new MealLog.FoodInput("합성 음식", "1", "인분", null);
        var food = input.withManualNutrition(new MealLog.Nutrients(new BigDecimal(calories), null, BigDecimal.ZERO,
                null, null, null, null, null, null));
        return new MealLog.Entry(day, MealLog.Slot.SNACK, List.of(food));
    }

    private static void requireCalories(MealLog.Day day, String expected) {
        var calories = MealIntake.from(day).total(MealIntake.Nutrient.CALORIES);
        require(calories.sum().equals(new BigDecimal(expected)) && !calories.partial(), "confirmed day calorie sum");
    }

    private static int version(File file) {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            return db.getVersion();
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
