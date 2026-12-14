package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Objects;

import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.MealLog.Source;

final class PackagedFood {
    static final String LABEL = "LABEL";
    static final String MANUAL = "PACKAGED_MANUAL";
    static final String CONFIRMED = "FIT99_V1_USER_CONFIRMED";
    static final String CORRECTED = "FIT99_V1_USER_CORRECTED";

    enum Unit {
        GRAMS("g"), MILLILITRES("mL"), SERVINGS("회"), PACKAGES("포장");

        final String text;

        Unit(String text) { this.text = text; }

        static Unit of(String text) {
            if (text == null) return null;
            String clean = MealLog.clean(text);
            if (clean.equalsIgnoreCase("ml")) return MILLILITRES;
            for (Unit unit : values()) if (unit.text.equals(clean)) return unit;
            return null;
        }
    }

    record Basis(BigDecimal quantity, Unit unit) {
        Basis {
            if (quantity.signum() <= 0) throw new IllegalArgumentException("basis quantity");
            Objects.requireNonNull(unit);
        }
    }

    record Product(String name, Basis basis, Nutrients nutrients, boolean label, boolean corrected) {
        Product {
            name = MealLog.clean(name);
            if (name.isEmpty() || (!label && corrected)) throw new IllegalArgumentException("product");
            Objects.requireNonNull(basis);
            Objects.requireNonNull(nutrients);
        }

        Nutrients forQuantity(BigDecimal quantity, Unit unit) {
            if (quantity == null || quantity.signum() <= 0 || unit != basis.unit()) return null;
            BigDecimal[] values = fields(nutrients);
            for (int i = 0; i < values.length; i++) {
                if (values[i] != null) {
                    values[i] = values[i].multiply(quantity).divide(basis.quantity(), MathContext.DECIMAL128)
                            .stripTrailingZeros();
                }
            }
            return PackagedFood.nutrients(values);
        }

        Food confirm(FoodInput input) {
            if (!name.equals(MealLog.clean(input.name()))) return input.confirmedFood();
            Unit unit = Unit.of(input.unit());
            BigDecimal quantity = input.positiveAmount();
            Nutrients consumed = forQuantity(quantity, unit);
            if (consumed == null) return input.confirmedFood();
            Source source = new Source(label ? LABEL : MANUAL, null, null, null,
                    basis.quantity(), basis.unit().text, null, CONFIRMED, corrected ? CORRECTED : null);
            return new Food(name, quantity, unit.text, label ? LABEL : "MANUAL", consumed, source);
        }

        boolean sameValues(Product other) {
            return name.equals(other.name) && basis.unit() == other.basis.unit()
                    && basis.quantity().compareTo(other.basis.quantity()) == 0
                    && Arrays.equals(normalized(nutrients), normalized(other.nutrients));
        }
    }

    static String display(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    static boolean hasSource(Food food) {
        if (food == null) return false;
        return (LABEL.equals(food.method()) && LABEL.equals(food.source().kind()))
                || ("MANUAL".equals(food.method()) && MANUAL.equals(food.source().kind()));
    }

    static boolean showsConversion(Food food) {
        if (!hasSource(food)) return false;
        Source source = food.source();
        Unit unit = Unit.of(source.basisUnit());
        return CONFIRMED.equals(source.recognition()) && source.basisAmount() != null
                && unit != null && unit == Unit.of(food.unit());
    }

    static BigDecimal[] fields(Nutrients values) {
        return new BigDecimal[]{values.calories(), values.carbohydrate(), values.protein(), values.fat(),
                values.sugar(), values.fiber(), values.saturatedFat(), values.sodium(), values.cholesterol()};
    }

    static Nutrients nutrients(BigDecimal[] values) {
        return new Nutrients(values[0], values[1], values[2], values[3], values[4], values[5],
                values[6], values[7], values[8]);
    }

    private static BigDecimal[] normalized(Nutrients values) {
        return Arrays.stream(fields(values)).map(value -> value == null ? null : value.stripTrailingZeros())
                .toArray(BigDecimal[]::new);
    }

    static boolean validKey(String code) {
        if (code == null || !code.matches("(?:[0-9]{8}|[0-9]{13})")) return false;
        int sum = 0;
        int weight = 1;
        for (int i = code.length() - 1; i >= 0; i--) {
            sum += (code.charAt(i) - '0') * weight;
            weight = 4 - weight;
        }
        return sum % 10 == 0;
    }

    private PackagedFood() {}
}
