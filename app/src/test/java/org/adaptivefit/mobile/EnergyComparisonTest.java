package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.DailyEnergyExpenditure.WorkoutReference;
import org.adaptivefit.mobile.DailyEnergyExpenditure.WorkoutStatus;
import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealIntake.Total;
import org.adaptivefit.mobile.MealLog.DayCompletion;

import static org.adaptivefit.mobile.MealLog.DayCompletion.COMPLETE;
import static org.adaptivefit.mobile.MealLog.DayCompletion.UNASSESSED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class EnergyComparisonTest {
    private static final LocalDate DAY = LocalDate.of(2026, 11, 19);
    private static final Result ESTIMATE = new Result(DAY, DAY.minusDays(1), DAY.minusDays(2),
            new BigDecimal("175"), new BigDecimal("2649.96"), new BigDecimal("2650"), null);

    @Test public void computesSignedDifferenceUsingDisplayedValuesIndependentlyOfExercise() {
        var recordedWorkouts = new WorkoutReference(WorkoutStatus.AVAILABLE, 25, 60);
        assertEquals(new BigDecimal("-450.00"),
                new EnergyComparison(intake(COMPLETE, "2200", 2, 2), expenditure(ESTIMATE, recordedWorkouts))
                        .difference());
        assertEquals(new BigDecimal("50.01"), comparison(COMPLETE, "2700.005", 1, 1).difference());
        assertEquals(new BigDecimal("-2650.00"), comparison(COMPLETE, "0", 1, 1).difference());
    }

    @Test public void doesNotCompareIncompleteUnknownOrUnavailableInputs() {
        assertNull(comparison(UNASSESSED, "2200", 1, 1).difference());
        assertNull(comparison(COMPLETE, "2200", 1, 2).difference());
        assertNull(comparison(COMPLETE, null, 0, 2).difference());
        assertNull(comparison(UNASSESSED, null, 0, 0).difference());
        assertNull(new EnergyComparison(null, expenditure(ESTIMATE, null)).difference());
        assertNull(new EnergyComparison(intake(COMPLETE, "2200", 1, 1), null).difference());
        Result unavailable = new Result(DAY, null, null, null, null, null,
                DailyEnergyExpenditure.UnavailableReason.SETTINGS_MISSING);
        assertNull(new EnergyComparison(intake(COMPLETE, "2200", 1, 1), expenditure(unavailable, null)).difference());
    }

    @Test public void doesNotCompareInputsForDifferentDays() {
        Result previousDay = new Result(DAY.minusDays(1), ESTIMATE.effectiveDay(), ESTIMATE.weightMeasuredDay(),
                ESTIMATE.currentHeightCm(), ESTIMATE.rawKcal(), ESTIMATE.roundedKcal(), null);
        assertNull(new EnergyComparison(intake(COMPLETE, "2200", 1, 1), expenditure(previousDay, null)).difference());
    }

    private static EnergyComparison comparison(DayCompletion state, String sum, int known, int foods) {
        return new EnergyComparison(intake(state, sum, known, foods), expenditure(ESTIMATE, null));
    }

    private static EnergyComparison.Expenditure expenditure(Result estimate, WorkoutReference workout) {
        return new EnergyComparison.Expenditure(estimate, workout);
    }

    private static MealIntake intake(DayCompletion state, String sum, int known, int foods) {
        return new MealIntake(DAY, state, Map.of(Nutrient.CALORIES,
                new Total(sum == null ? null : new BigDecimal(sum), known, foods)));
    }
}
