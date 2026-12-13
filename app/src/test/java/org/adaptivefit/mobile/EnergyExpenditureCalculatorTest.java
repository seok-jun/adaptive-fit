package org.adaptivefit.mobile;

import static org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel.INACTIVE;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup.FEMALE;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup.MALE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.math.BigDecimal;

import org.junit.Test;

public final class EnergyExpenditureCalculatorTest {
    private static final BigDecimal HEIGHT = new BigDecimal("175");
    private static final BigDecimal WEIGHT = new BigDecimal("76.9");

    @Test public void matchesAllEightAdultEquations() {
        checkLevels(MALE, new String[]{"2649.960", "2857.956", "3044.399", "3358.529"},
                new int[]{2650, 2858, 3044, 3359});
        checkLevels(FEMALE, new String[]{"2276.099", "2454.036", "2593.396", "2854.644"},
                new int[]{2276, 2454, 2593, 2855});
    }

    @Test public void roundsOnlyFinalValueAndPreservesLegacyWeightPrecision() {
        assertEstimate("1578.500", 1579, EnergyExpenditureCalculator.estimate(
                30, MALE, INACTIVE, new BigDecimal("175.13"), new BigDecimal("0.85")));
        assertEstimate("1578.4935", 1578, EnergyExpenditureCalculator.estimate(
                30, MALE, INACTIVE, new BigDecimal("175.129"), new BigDecimal("0.85")));
        assertEstimate("5867.9325", 5868, EnergyExpenditureCalculator.estimate(
                30, MALE, INACTIVE, HEIGHT, new BigDecimal("305.125")));
    }

    @Test public void requiresAdultAndAllPositiveInputs() {
        assertNotNull(EnergyExpenditureCalculator.estimate(19, MALE, INACTIVE, HEIGHT, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(18, MALE, INACTIVE, HEIGHT, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(null, MALE, INACTIVE, HEIGHT, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(30, null, INACTIVE, HEIGHT, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(30, MALE, null, HEIGHT, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(30, MALE, INACTIVE, null, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(30, MALE, INACTIVE, HEIGHT, null));
        assertNull(EnergyExpenditureCalculator.estimate(30, MALE, INACTIVE, BigDecimal.ZERO, WEIGHT));
        assertNull(EnergyExpenditureCalculator.estimate(30, MALE, INACTIVE, HEIGHT, WEIGHT.negate()));
        assertNull(EnergyExpenditureCalculator.estimate(70, MALE, INACTIVE,
                new BigDecimal("0.1"), new BigDecimal("0.3")));
    }

    private static void checkLevels(EnergyExpenditureCalculator.EquationGroup group,
                                    String[] raw, int[] rounded) {
        EnergyExpenditureCalculator.ActivityLevel[] levels =
                EnergyExpenditureCalculator.ActivityLevel.values();
        for (int i = 0; i < levels.length; i++) {
            assertEstimate(raw[i], rounded[i],
                    EnergyExpenditureCalculator.estimate(30, group, levels[i], HEIGHT, WEIGHT));
        }
    }

    private static void assertEstimate(String raw, int rounded, EnergyExpenditureCalculator.Estimate actual) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(raw).compareTo(actual.rawKcal()));
        assertEquals(BigDecimal.valueOf(rounded), actual.roundedKcal());
    }
}
