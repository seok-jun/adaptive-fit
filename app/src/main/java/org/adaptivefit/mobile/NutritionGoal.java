package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import org.adaptivefit.mobile.MealIntake.Nutrient;

/** User-entered daily targets in kcal and grams. Null denotes an unspecified target. */
record NutritionGoal(Purpose purpose, BigDecimal calories, BigDecimal carbohydrate,
                     BigDecimal protein, BigDecimal fat) {
    enum Purpose { WEIGHT_LOSS, MAINTENANCE, MUSCLE_GAIN, FITNESS }

    private static final Pattern DECIMAL = Pattern.compile("[0-9]{1,9}(?:\\.[0-9]{1,2})?");

    NutritionGoal {
        Objects.requireNonNull(purpose);
        if (calories == null && carbohydrate == null && protein == null && fat == null) {
            throw new IllegalArgumentException("At least one target is required");
        }
        requireQuantity(calories);
        requireQuantity(carbohydrate);
        requireQuantity(protein);
        requireQuantity(fat);
    }

    static BigDecimal parseOptional(String input, Locale locale) {
        String value = input.trim();
        if (value.isEmpty()) return null;
        char separator = DecimalFormatSymbols.getInstance(locale).getDecimalSeparator();
        if (!DECIMAL.matcher(value).matches()) {
            value = value.replace(separator, '.');
        }
        return parseQuantity(value);
    }

    // Storage always uses the decimal point, independent of the input locale.
    static BigDecimal parseQuantity(String value) {
        if (!DECIMAL.matcher(value).matches()) throw new IllegalArgumentException("Invalid decimal target");
        BigDecimal quantity = new BigDecimal(value);
        requireQuantity(quantity);
        return quantity;
    }

    private static void requireQuantity(BigDecimal value) {
        if (value != null && (value.signum() <= 0 || value.scale() < 0 || value.scale() > 2
                || value.precision() - value.scale() > 9)) {
            throw new IllegalArgumentException("Invalid nutrition target");
        }
    }

    BigDecimal amount(Nutrient nutrient) {
        return switch (nutrient) {
            case CALORIES -> calories;
            case CARBOHYDRATE -> carbohydrate;
            case PROTEIN -> protein;
            case FAT -> fat;
            default -> null;
        };
    }

    BigDecimal percentage(LocalDate day, MealIntake intake, Nutrient nutrient) {
        BigDecimal target = amount(nutrient);
        if (target == null || intake == null || !day.equals(intake.day())
                || intake.completion() != MealLog.DayCompletion.COMPLETE) return null;
        MealIntake.Total total = intake.total(nutrient);
        if (total == null || total.totalFoods() <= 0 || total.knownFoods() != total.totalFoods()
                || total.sum() == null) return null;
        return total.sum().movePointRight(2).divide(target, 0, RoundingMode.HALF_UP);
    }
}
