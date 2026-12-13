package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.Assert.*;

public final class MealLogTest {
    @Test public void midnightUsesTheOriginalZone() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        Instant before = Instant.parse("2025-03-06T14:59:00Z");
        Instant after = before.plusSeconds(60);
        LocalDate selected = LocalDate.of(2025, 3, 7);
        assertEquals(selected.minusDays(1), MealLog.localDay(before, seoul));
        assertEquals(selected, MealLog.localDay(after, seoul));
        assertEquals(selected.minusDays(1), MealLog.localDay(after, ZoneId.of("UTC")));
        var entry = new MealLog.Entry(selected, MealLog.Slot.SNACK,
                List.of(new MealLog.FoodInput("사과", "0.125", "개", null).confirmedFood()));
        var meal = new MealLog.Meal(1, entry, seoul, after);
        assertEquals(selected, meal.entry().day());
        assertTrue(meal.confirmed());
        assertTrue(meal.complete());
        assertEquals(MealLog.DayCompletion.UNASSESSED, MealLog.Day.of(selected, 1, List.of(meal)).completion());
        assertTrue(MealLog.Day.of(selected.minusDays(1), 1, List.of()).meals().isEmpty());
    }

    @Test public void manualInputsPreserveDecimalAndRejectInvalidFields() {
        var food = new MealLog.FoodInput("  빵  ", " 0.250 ", " 개 ", null).confirmedFood();
        assertEquals("빵", food.name());
        assertEquals(new BigDecimal("0.250"), food.amount());
        assertEquals("개", food.unit());
        assertEquals(MealLog.Nutrients.UNKNOWN, food.nutrients());
        assertEquals(MealLog.Source.UNKNOWN, food.source());
        assertEquals(MealLog.Field.NAME, new MealLog.FoodInput(" ", "1", "개", null).invalidField());
        assertEquals(MealLog.Field.UNIT, new MealLog.FoodInput("빵", "1", " ", null).invalidField());
        for (String invalid : List.of("", "0", "0.000", "-1", "+1", "1e3", "a", "1,2", "1.")) {
            assertEquals(MealLog.Field.AMOUNT, new MealLog.FoodInput("빵", invalid, "개", null).invalidField());
        }
    }

    @Test public void unchangedRowKeepsItsOwnSnapshotAndChangesInvalidateOnlyThatRow() {
        var zero = new MealLog.Nutrients(BigDecimal.ZERO, null, null, null, null, null, null, null, null);
        var source = new MealLog.Source("label", "fixture", "1", "2", BigDecimal.TEN, "g",
                "https://example.test", "manual review", "checked");
        var original = new MealLog.Food("빵", new BigDecimal("0.25"), "개", "LABEL", zero, source);
        var untouched = new MealLog.FoodInput(" 빵 ", "0.250", " 개 ", original);
        assertSame(original, untouched.confirmedFood());
        assertEquals(BigDecimal.ZERO, untouched.confirmedFood().nutrients().calories());
        assertNull(untouched.confirmedFood().nutrients().protein());
        for (var edited : List.of(new MealLog.FoodInput("밥", "0.25", "개", original),
                new MealLog.FoodInput("빵", "1", "개", original),
                new MealLog.FoodInput("빵", "0.25", "g", original))) {
            assertTrue(edited.changesOriginal());
            assertEquals("MANUAL", edited.confirmedFood().method());
            assertEquals(MealLog.Nutrients.UNKNOWN, edited.confirmedFood().nutrients());
            assertEquals(MealLog.Source.UNKNOWN, edited.confirmedFood().source());
        }
    }
}
