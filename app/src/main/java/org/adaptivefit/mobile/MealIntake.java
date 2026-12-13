package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;

import org.adaptivefit.mobile.MealLog.Day;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.Meal;
import org.adaptivefit.mobile.MealLog.Nutrients;

record MealIntake(LocalDate day, DayCompletion completion, Map<Nutrient, Total> amounts) {
    enum Nutrient {
        CALORIES(Nutrients::calories), CARBOHYDRATE(Nutrients::carbohydrate), PROTEIN(Nutrients::protein),
        FAT(Nutrients::fat), SUGAR(Nutrients::sugar), SODIUM(Nutrients::sodium), FIBER(Nutrients::fiber),
        SATURATED_FAT(Nutrients::saturatedFat), CHOLESTEROL(Nutrients::cholesterol);

        final Function<Nutrients, BigDecimal> value;

        Nutrient(Function<Nutrients, BigDecimal> value) {
            this.value = value;
        }
    }

    record Total(BigDecimal sum, int knownFoods, int totalFoods) {
        boolean partial() {
            return knownFoods > 0 && knownFoods < totalFoods;
        }
    }

    MealIntake {
        amounts = Map.copyOf(amounts);
    }

    Total total(Nutrient nutrient) {
        return amounts.get(nutrient);
    }

    static BigDecimal displayed(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    static MealIntake from(Day day) {
        Nutrient[] nutrients = Nutrient.values();
        BigDecimal[] sums = new BigDecimal[nutrients.length];
        int[] known = new int[nutrients.length];
        int foodCount = 0;
        for (Meal meal : day.meals()) {
            for (Food food : meal.entry().foods()) {
                foodCount++;
                for (int i = 0; i < nutrients.length; i++) {
                    BigDecimal value = nutrients[i].value.apply(food.nutrients());
                    if (value == null) continue;
                    sums[i] = sums[i] == null ? value : sums[i].add(value);
                    known[i]++;
                }
            }
        }
        Map<Nutrient, Total> amounts = new EnumMap<>(Nutrient.class);
        for (int i = 0; i < nutrients.length; i++) {
            amounts.put(nutrients[i], new Total(sums[i], known[i], foodCount));
        }
        return new MealIntake(day.day(), day.completion(), amounts);
    }
}
