package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

final class MealLog {
    enum Slot { BREAKFAST, LUNCH, DINNER, SNACK }
    enum DayCompletion { UNASSESSED, COMPLETE }
    enum Field { NAME, AMOUNT, UNIT }

    enum Basis {
        UNSPECIFIED, DRY, COOKED;

        static boolean grams(String unit) {
            String value = clean(unit);
            return "g".equalsIgnoreCase(value) || "그램".equals(value);
        }

        Basis forUnit(String unit) {
            return grams(unit) ? this : UNSPECIFIED;
        }
    }

    private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");

    record Nutrients(BigDecimal calories, BigDecimal carbohydrate, BigDecimal protein, BigDecimal fat,
                     BigDecimal sugar, BigDecimal fiber, BigDecimal saturatedFat, BigDecimal sodium,
                     BigDecimal cholesterol) {
        static final Nutrients UNKNOWN = new Nutrients(null, null, null, null, null, null, null, null, null);

        Nutrients {
            for (BigDecimal value : new BigDecimal[]{calories, carbohydrate, protein, fat, sugar,
                    fiber, saturatedFat, sodium, cholesterol}) {
                if (value != null && value.signum() < 0) throw new IllegalArgumentException("nutrient");
            }
        }

        boolean hasUnknown() {
            return calories == null || carbohydrate == null || protein == null || fat == null
                    || sugar == null || fiber == null || saturatedFat == null || sodium == null
                    || cholesterol == null;
        }
    }

    record Source(String kind, String provider, String dataId, String dataVersion,
                  BigDecimal basisAmount, String basisUnit, String link, String recognition,
                  String correction) {
        static final Source UNKNOWN = new Source(null, null, null, null, null, null, null, null, null);

        Source {
            if (basisAmount != null && basisAmount.signum() <= 0) throw new IllegalArgumentException("basis amount");
        }
    }

    record Food(String name, BigDecimal amount, String unit, String method, Nutrients nutrients, Source source,
                Basis basis) {
        Food(String name, BigDecimal amount, String unit, String method, Nutrients nutrients, Source source) {
            this(name, amount, unit, method, nutrients, source, Basis.UNSPECIFIED);
        }

        Food {
            name = clean(name);
            unit = clean(unit);
            if (name.isEmpty() || amount.signum() <= 0 || unit.isEmpty() || clean(method).isEmpty()) {
                throw new IllegalArgumentException("food");
            }
            Objects.requireNonNull(nutrients);
            Objects.requireNonNull(source);
            if (Objects.requireNonNull(basis).forUnit(unit) != basis) {
                throw new IllegalArgumentException("food basis");
            }
        }
    }

    // A draft row carries the exact food it came from even if it changes position.
    record FoodInput(String name, String amount, String unit, Food original, Basis basis) {
        FoodInput(String name, String amount, String unit, Food original) {
            this(name, amount, unit, original, Basis.UNSPECIFIED);
        }

        static FoodInput from(Food food) {
            return new FoodInput(food.name(), food.amount().toPlainString(), food.unit(), food, food.basis());
        }

        Field invalidField() {
            if (clean(name).isEmpty()) return Field.NAME;
            if (positiveAmount() == null) return Field.AMOUNT;
            return clean(unit).isEmpty() || basis.forUnit(unit) != basis ? Field.UNIT : null;
        }

        BigDecimal positiveAmount() {
            String value = clean(amount);
            if (!isDecimal(value)) return null;
            BigDecimal parsed = new BigDecimal(value);
            return parsed.signum() > 0 ? parsed : null;
        }

        boolean changesOriginal() {
            if (original == null) return false;
            return !original.name().equals(clean(name)) || !original.unit().equals(clean(unit))
                    || original.basis() != basis || !isDecimal(clean(amount))
                    || original.amount().compareTo(new BigDecimal(clean(amount))) != 0;
        }

        Food confirmedFood() {
            if (original != null && !changesOriginal()) return original;
            return withManualNutrition(Nutrients.UNKNOWN);
        }

        Food withManualNutrition(Nutrients nutrients) {
            if (invalidField() != null) throw new IllegalArgumentException("food input");
            return new Food(name, positiveAmount(), unit, "MANUAL", nutrients, Source.UNKNOWN, basis);
        }
    }

    record Entry(LocalDate day, Slot slot, List<Food> foods) {
        Entry {
            Objects.requireNonNull(day);
            Objects.requireNonNull(slot);
            foods = Collections.unmodifiableList(new ArrayList<>(foods));
            if (foods.isEmpty()) throw new IllegalArgumentException("empty meal");
        }
    }

    record Meal(long id, Entry entry, ZoneId zone, Instant createdAt) {
        boolean confirmed() { return true; }
        boolean complete() { return true; }
    }

    record Day(LocalDate day, long revision, List<Meal> meals, DayCompletion completion) {
        Day {
            meals = Collections.unmodifiableList(new ArrayList<>(meals));
        }

        static Day of(LocalDate day, long revision, List<Meal> meals) {
            return new Day(day, revision, meals, DayCompletion.UNASSESSED);
        }
    }

    static LocalDate localDay(Instant time, ZoneId zone) {
        return time.atZone(zone).toLocalDate();
    }

    static boolean isDecimal(String text) {
        return DECIMAL.matcher(text).matches();
    }

    static String clean(String input) {
        int start = 0;
        int end = input.length();
        while (start < end && isSpace(input.charAt(start))) start++;
        while (end > start && isSpace(input.charAt(end - 1))) end--;
        return input.substring(start, end);
    }

    private static boolean isSpace(char character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character);
    }


    private MealLog() {}
}
