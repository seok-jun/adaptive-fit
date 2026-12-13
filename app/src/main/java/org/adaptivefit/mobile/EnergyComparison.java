package org.adaptivefit.mobile;

import android.content.Context;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;

import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.DailyEnergyExpenditure.WorkoutReference;
import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealLog.DayCompletion;

record EnergyComparison(MealIntake intake, Expenditure expenditure) {
    record Expenditure(Result estimate, WorkoutReference workout) {
        static Expenditure read(Context context, LocalDate day, ZoneId zone) {
            return new Expenditure(DailyEnergyExpenditure.estimate(context, day),
                    DailyEnergyExpenditure.workoutReference(context, day, zone));
        }
    }

    static EnergyComparison read(Context context, LocalDate day, ZoneId zone) {
        MealIntake intake;
        try (MealStore store = new MealStore(context)) {
            intake = MealIntake.from(store.day(day));
        } catch (RuntimeException failure) {
            intake = null;
        }
        return new EnergyComparison(intake, Expenditure.read(context, day, zone));
    }

    BigDecimal difference() {
        if (expenditure == null || intake == null || intake.completion() != DayCompletion.COMPLETE) return null;
        Result estimate = expenditure.estimate();
        var calories = intake.total(Nutrient.CALORIES);
        if (!intake.day().equals(estimate.date()) || estimate.unavailableReason() != null
                || calories.sum() == null || calories.partial()) return null;
        // Use the same precision as the displayed intake and the displayed whole-kcal estimate.
        return MealIntake.displayed(calories.sum()).subtract(estimate.roundedKcal());
    }

    static String number(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
