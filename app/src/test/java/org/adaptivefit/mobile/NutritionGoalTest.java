package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealIntake.Total;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.NutritionGoal.Purpose;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public final class NutritionGoalTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);
    private static final NutritionGoal TARGET = new NutritionGoal(Purpose.FITNESS,
            new BigDecimal("2000"), null, new BigDecimal("100"), null);

    @Test public void parsesOptionalPositiveTargetsInFixedUnits() {
        assertNull(NutritionGoal.parseOptional(" \t ", Locale.KOREA));
        assertEquals(new BigDecimal("999999999.99"), NutritionGoal.parseOptional(" 999999999.99 ", Locale.KOREA));
        assertEquals(new BigDecimal("0.01"), NutritionGoal.parseOptional("0,01", Locale.GERMANY));
        assertEquals(new BigDecimal("2.50"), NutritionGoal.parseOptional("2.50", Locale.GERMANY));
        assertEquals(new BigDecimal("7.25"), NutritionGoal.parseOptional("7٫25", Locale.forLanguageTag("ar")));
        assertEquals(new BigDecimal("2000"), TARGET.amount(Nutrient.CALORIES));
        assertEquals(new BigDecimal("100"), TARGET.amount(Nutrient.PROTEIN));
        assertNull(TARGET.amount(Nutrient.FAT));
        assertNull(TARGET.amount(Nutrient.SUGAR));
    }

    @Test public void rejectsTheEntireInvalidInputRatherThanChangingTheNumber() {
        for (String value : new String[]{"0", "0.00", "-1", "+1", "1e3", "1,000", "1 000", "12 kcal", "8g",
                "NaN", "Infinity", "1234567890", "2.501", "2.", "1,2.3", "1\n2"}) {
            assertThrows(value, IllegalArgumentException.class, () -> NutritionGoal.parseOptional(value, Locale.US));
        }
        assertThrows(IllegalArgumentException.class, () -> NutritionGoal.parseQuantity("1,25"));
        assertThrows(IllegalArgumentException.class, () -> new NutritionGoal(Purpose.FITNESS, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new NutritionGoal(Purpose.FITNESS, null, null, new BigDecimal("-1"), null));
    }

    @Test public void comparesOnlyCompletedMatchingDaysWithCompleteNutrientCoverage() {
        Total complete = new Total(new BigDecimal("1500"), 2, 2);
        Total partial = new Total(new BigDecimal("1500"), 1, 2);
        Total unknown = new Total(null, 0, 2);
        Total empty = new Total(BigDecimal.ZERO, 0, 0);
        assertEquals(new BigDecimal("75"), ratio(DAY, DayCompletion.COMPLETE, complete));
        assertNull(ratio(DAY, DayCompletion.UNASSESSED, complete));
        assertNull(ratio(DAY, DayCompletion.COMPLETE, partial));
        assertNull(ratio(DAY, DayCompletion.COMPLETE, unknown));
        assertNull(ratio(DAY, DayCompletion.COMPLETE, empty));
        assertNull(ratio(DAY.minusDays(1), DayCompletion.COMPLETE, complete));
        var intake = new MealIntake(DAY, DayCompletion.COMPLETE, Map.of(Nutrient.FAT, complete));
        assertNull(TARGET.percentage(DAY, intake, Nutrient.FAT));
    }

    @Test public void roundsOnlyTheFinalRatioAndKeepsZeroAndAmountsOverTarget() {
        var intake = new MealIntake(DAY, DayCompletion.COMPLETE, Map.of(
                Nutrient.CALORIES, new Total(new BigDecimal("2509.999"), 1, 1),
                Nutrient.PROTEIN, new Total(BigDecimal.ZERO, 1, 1)));
        assertEquals(new BigDecimal("125"), TARGET.percentage(DAY, intake, Nutrient.CALORIES));
        assertEquals(BigDecimal.ZERO, TARGET.percentage(DAY, intake, Nutrient.PROTEIN));
        assertEquals(new BigDecimal("126"),
                ratio(DAY, DayCompletion.COMPLETE, new Total(new BigDecimal("2510"), 1, 1)));
    }

    private static BigDecimal ratio(LocalDate expectedDay, DayCompletion completion, Total total) {
        return TARGET.percentage(expectedDay, new MealIntake(DAY, completion, Map.of(Nutrient.CALORIES, total)),
                Nutrient.CALORIES);
    }
}
