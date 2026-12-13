package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** The 2023 DRI estimated energy requirement equations for adults. */
final class EnergyExpenditureCalculator {
    static final int ADULT_AGE = 19;

    enum EquationGroup { MALE, FEMALE }

    enum ActivityLevel { INACTIVE, LOW_ACTIVE, ACTIVE, VERY_ACTIVE }

    record Estimate(BigDecimal rawKcal, BigDecimal roundedKcal) {}

    private record Equation(BigDecimal constant, BigDecimal height, BigDecimal weight) {
        Equation(String constant, String height, String weight) {
            this(new BigDecimal(constant), new BigDecimal(height), new BigDecimal(weight));
        }
    }

    private static final BigDecimal MALE_AGE_FACTOR = new BigDecimal("10.83");
    private static final BigDecimal FEMALE_AGE_FACTOR = new BigDecimal("7.01");

    private static final Equation MALE_INACTIVE = new Equation("753.07", "6.50", "14.10");
    private static final Equation MALE_LOW_ACTIVE = new Equation("581.47", "8.30", "14.94");
    private static final Equation MALE_ACTIVE = new Equation("1004.82", "6.52", "15.91");
    private static final Equation MALE_VERY_ACTIVE = new Equation("-517.88", "15.61", "19.11");

    private static final Equation FEMALE_INACTIVE = new Equation("584.90", "5.72", "11.71");
    private static final Equation FEMALE_LOW_ACTIVE = new Equation("575.77", "6.60", "12.14");
    private static final Equation FEMALE_ACTIVE = new Equation("710.25", "6.54", "12.34");
    private static final Equation FEMALE_VERY_ACTIVE = new Equation("511.83", "9.07", "12.56");

    private EnergyExpenditureCalculator() {}

    static Estimate estimate(Integer age, EquationGroup group, ActivityLevel level,
                             BigDecimal heightCm, BigDecimal weightKg) {
        if (age == null || age < ADULT_AGE || group == null || level == null
                || heightCm == null || heightCm.signum() <= 0
                || weightKg == null || weightKg.signum() <= 0) {
            return null;
        }

        Equation equation = switch (group) {
            case MALE -> switch (level) {
                case INACTIVE -> MALE_INACTIVE;
                case LOW_ACTIVE -> MALE_LOW_ACTIVE;
                case ACTIVE -> MALE_ACTIVE;
                case VERY_ACTIVE -> MALE_VERY_ACTIVE;
            };
            case FEMALE -> switch (level) {
                case INACTIVE -> FEMALE_INACTIVE;
                case LOW_ACTIVE -> FEMALE_LOW_ACTIVE;
                case ACTIVE -> FEMALE_ACTIVE;
                case VERY_ACTIVE -> FEMALE_VERY_ACTIVE;
            };
        };
        BigDecimal ageFactor = group == EquationGroup.MALE ? MALE_AGE_FACTOR : FEMALE_AGE_FACTOR;
        BigDecimal raw = equation.constant().subtract(ageFactor.multiply(BigDecimal.valueOf(age)))
                .add(equation.height().multiply(heightCm))
                .add(equation.weight().multiply(weightKg));
        BigDecimal rounded = raw.setScale(0, RoundingMode.HALF_UP);
        return rounded.signum() > 0 ? new Estimate(raw, rounded) : null;
    }
}
