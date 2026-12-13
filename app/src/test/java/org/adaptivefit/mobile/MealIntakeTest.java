package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealIntake.Total;

import static org.junit.Assert.*;

public final class MealIntakeTest {
    private static final LocalDate DAY = LocalDate.of(2025, 3, 7);
    private static final Instant MIDNIGHT = Instant.parse("2025-03-06T15:00:00Z");
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Test public void sumsSavedValuesAtFullPrecisionAndCountsEachNutrientIndependently() {
        var source = new MealLog.Source("PRODUCT", "fixture", "food-1", "v1", new BigDecimal("100"), "g",
                "https://example.test/product", null, null);
        var product = new MealLog.Food("제품", new BigDecimal("50"), "g", "CATALOG",
                new MealLog.Nutrients(new BigDecimal("0.005"), new BigDecimal("2.5"), BigDecimal.ZERO, null,
                        new BigDecimal("2"), new BigDecimal("1.25"), new BigDecimal("0.6"),
                        new BigDecimal("17.2"), new BigDecimal("3")), source);
        var input = new MealLog.FoodInput("직접 입력", "1", "인분", null);
        var manual = input.withManualNutrition(new MealLog.Nutrients(new BigDecimal("0.005"), null,
                BigDecimal.ZERO, new BigDecimal("4.5"), null, null, null, null, null));
        var unknown = new MealLog.FoodInput("미확인", "1", "인분", null).confirmedFood();
        var snapshot = new MealLog.Day(DAY, 9,
                List.of(meal(1, DAY, product, manual), meal(8, DAY, unknown)), MealLog.DayCompletion.COMPLETE);

        MealIntake result = MealIntake.from(snapshot);

        assertEquals(DAY, result.day());
        assertEquals(MealLog.DayCompletion.COMPLETE, result.completion());
        assertTotal(result, Nutrient.CALORIES, "0.010", 2, 3);
        assertTotal(result, Nutrient.CARBOHYDRATE, "2.5", 1, 3);
        assertTotal(result, Nutrient.PROTEIN, "0", 2, 3);
        assertTotal(result, Nutrient.FAT, "4.5", 1, 3);
        assertTotal(result, Nutrient.SUGAR, "2", 1, 3);
        assertTotal(result, Nutrient.FIBER, "1.25", 1, 3);
        assertTotal(result, Nutrient.SATURATED_FAT, "0.6", 1, 3);
        assertTotal(result, Nutrient.SODIUM, "17.2", 1, 3);
        assertTotal(result, Nutrient.CHOLESTEROL, "3", 1, 3);
        assertSame(source, snapshot.meals().get(0).entry().foods().get(0).source());
        assertSame(product, snapshot.meals().get(0).entry().foods().get(0));
    }

    @Test public void unrecordedAndUnknownStayNullWhileAConfirmedZeroHasFullCoverage() {
        MealIntake empty = MealIntake.from(MealLog.Day.of(DAY, 4, List.of()));
        assertEquals(MealLog.DayCompletion.UNASSESSED, empty.completion());
        for (Nutrient nutrient : Nutrient.values()) assertTotal(empty, nutrient, null, 0, 0);

        var food = new MealLog.FoodInput("수동", "1", "인분", null).withManualNutrition(
                new MealLog.Nutrients(null, null, BigDecimal.ZERO, null, null, null, null, null, null));
        MealIntake recorded = MealIntake.from(MealLog.Day.of(DAY, 5, List.of(meal(5, DAY, food))));
        assertTotal(recorded, Nutrient.CALORIES, null, 0, 1);
        assertTotal(recorded, Nutrient.PROTEIN, "0", 1, 1);
        assertTotal(recorded, Nutrient.SODIUM, null, 0, 1);
    }

    private static MealLog.Meal meal(long id, LocalDate day, MealLog.Food... foods) {
        return new MealLog.Meal(id, new MealLog.Entry(day, MealLog.Slot.SNACK, List.of(foods)), SEOUL, MIDNIGHT);
    }

    private static void assertTotal(MealIntake intake, Nutrient nutrient, String sum, int known, int count) {
        Total total = intake.total(nutrient);
        assertEquals(new Total(sum == null ? null : new BigDecimal(sum), known, count), total);
        assertEquals(known > 0 && known < count, total.partial());
    }
}
