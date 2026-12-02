package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.util.regex.Pattern;

final class BodyProfileInput {
    private static final Pattern DECIMAL = Pattern.compile("(?:\\p{Nd}+(?:\\.\\p{Nd}*)?|\\.\\p{Nd}+)");

    enum Field {
        WEIGHT("", 20, 300, 2, true),
        FAT("body:fat_pct:", 2, 70, 1, true),
        MUSCLE("body:muscle_kg:", 10, 100, 1, true),
        HEIGHT("body:height_cm", 100, 250, 1, false),
        GOAL("body:goal_kg", 20, 300, 2, false);

        final String key;
        final int min;
        final int max;
        final int precision;
        final boolean dated;

        Field(String key, int min, int max, int precision, boolean dated) {
            this.key = key;
            this.min = min;
            this.max = max;
            this.precision = precision;
            this.dated = dated;
        }

        BigDecimal validate(BigDecimal value) {
            if (value == null || value.signum() <= 0) throw new Invalid(Reason.NUMBER);
            if (value.scale() > precision) throw new Invalid(Reason.PRECISION);
            if (value.compareTo(BigDecimal.valueOf(min)) < 0 || value.compareTo(BigDecimal.valueOf(max)) > 0) {
                throw new Invalid(Reason.RANGE);
            }
            return value.stripTrailingZeros();
        }
    }

    enum Reason { NUMBER, PRECISION, RANGE }

    static final class Invalid extends IllegalArgumentException {
        final Reason reason;

        Invalid(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

    static BigDecimal parse(Field field, String text, char separator) {
        String plain = text.trim();
        if (separator != '.' && plain.indexOf(separator) >= 0 && plain.indexOf('.') >= 0) {
            throw new Invalid(Reason.NUMBER);
        }
        plain = plain.replace(separator, '.');
        if (!DECIMAL.matcher(plain).matches()) throw new Invalid(Reason.NUMBER);
        BigDecimal number;
        try {
            number = new BigDecimal(plain);
        } catch (NumberFormatException invalid) {
            throw new Invalid(Reason.NUMBER);
        }
        return field.validate(number);
    }

    private BodyProfileInput() {}
}
