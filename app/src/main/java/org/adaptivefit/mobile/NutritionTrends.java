package org.adaptivefit.mobile;

import android.content.Context;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import org.adaptivefit.mobile.CoachingStore.Profile;
import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.NutritionGoalStore.DayGoal;

record NutritionTrends(Map<Nutrient, Intake> intake, Energy energy, Weight weight) {
    static final List<Nutrient> METRICS = List.of(
            Nutrient.CALORIES, Nutrient.CARBOHYDRATE, Nutrient.PROTEIN, Nutrient.FAT);

    record Mean(BigDecimal value, int days) {}
    record Intake(Mean average, int unlogged, int incomplete, int missing, int unreadable, Goal goal) {}
    record Goal(Mean actual, Mean target, Mean difference, int noTarget, int unreadable) {}
    record Energy(Mean expenditure, int unavailable, int unreadable, Mean difference,
                  int pairedUnavailable, int pairedUnreadable) {}
    record Measurement(LocalDate day, BigDecimal kg) {}
    record Weight(Measurement first, Measurement last, int days, int unreadable, boolean historyUnreadable) {
        BigDecimal difference() {
            return days < 2 ? null : last.kg().subtract(first.kg());
        }
    }

    record Day(MealIntake intake, Result expenditure, DayGoal goal) {}
    private record IntakeDay(BigDecimal value, IntakeExclusion exclusion) {}
    private enum IntakeExclusion { UNLOGGED, INCOMPLETE, MISSING, UNREADABLE }

    static DashboardDateRange period(LocalDate selected, LocalDate today, ZoneId zone, boolean month) {
        LocalDate anchor = selected.isAfter(today) ? today : selected;
        DashboardDateRange full = month ? DashboardDateRange.month(anchor, zone) : DashboardDateRange.week(anchor, zone);
        return full.end().isAfter(today.plusDays(1))
                ? new DashboardDateRange(full.start(), today.plusDays(1), zone) : full;
    }

    static NutritionTrends read(Context context, DashboardDateRange range) {
        List<Day> days = new ArrayList<>();
        try (MealStore meals = new MealStore(context)) {
            for (LocalDate date = range.start(); date.isBefore(range.end()); date = date.plusDays(1)) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                days.add(new Day(readIntake(meals, date), DailyEnergyExpenditure.estimate(context, date),
                        NutritionGoalStore.readForDay(context, date)));
            }
        }
        Profile body;
        try {
            body = CoachingStore.readEnergyProfile(context);
        } catch (RuntimeException failure) {
            body = null;
        }
        return summarize(days, weight(range, body));
    }

    private static MealIntake readIntake(MealStore store, LocalDate date) {
        try {
            return MealIntake.from(store.day(date));
        } catch (RuntimeException failure) {
            return null;
        }
    }

    static Weight weight(DashboardDateRange range, Profile profile) {
        if (profile == null) return new Weight(null, null, 0, 0, true);
        Measurement first = null;
        Measurement last = null;
        int count = 0;
        int unreadable = 0;
        var measurements = profile.measurements().subMap(range.start(), true, range.end(), false);
        for (var entry : measurements.entrySet()) {
            var weight = entry.getValue().get(BodyProfileInput.Field.WEIGHT);
            if (weight == null) continue;
            if (weight.error()) {
                unreadable++;
                continue;
            }
            last = new Measurement(entry.getKey(), weight.number());
            if (first == null) first = last;
            count++;
        }
        return new Weight(first, last, count, unreadable, profile.legacyError());
    }

    static NutritionTrends summarize(List<Day> days, Weight weight) {
        Map<Nutrient, Intake> intake = new EnumMap<>(Nutrient.class);
        for (Nutrient metric : METRICS) intake.put(metric, intake(days, metric));
        return new NutritionTrends(Map.copyOf(intake), energy(days), weight);
    }

    private static Intake intake(List<Day> days, Nutrient metric) {
        Totals recorded = new Totals();
        Totals pairedActual = new Totals();
        Totals pairedTarget = new Totals();
        Totals goalDifference = new Totals();
        int[] exclusions = new int[IntakeExclusion.values().length];
        int noTarget = 0;
        int goalUnreadable = 0;
        for (Day day : days) {
            IntakeDay source = intake(day.intake(), metric);
            if (source.exclusion() != null) {
                exclusions[source.exclusion().ordinal()]++;
                continue;
            }
            BigDecimal value = source.value();
            recorded.add(value);
            DayGoal goal = day.goal();
            if (goal.status() == NutritionGoalStore.Status.UNREADABLE) {
                goalUnreadable++;
                continue;
            }
            BigDecimal target = goal.goal() == null ? null : goal.goal().amount(metric);
            if (target == null) {
                noTarget++;
                continue;
            }
            pairedActual.add(value);
            pairedTarget.add(target);
            goalDifference.add(value.subtract(target));
        }
        Goal goal = new Goal(pairedActual.mean(), pairedTarget.mean(), goalDifference.mean(), noTarget, goalUnreadable);
        return new Intake(recorded.mean(), exclusions[IntakeExclusion.UNLOGGED.ordinal()],
                exclusions[IntakeExclusion.INCOMPLETE.ordinal()], exclusions[IntakeExclusion.MISSING.ordinal()],
                exclusions[IntakeExclusion.UNREADABLE.ordinal()], goal);
    }

    private static IntakeDay intake(MealIntake intake, Nutrient metric) {
        if (intake == null) return new IntakeDay(null, IntakeExclusion.UNREADABLE);
        var total = intake.total(metric);
        if (total.totalFoods() == 0) return new IntakeDay(null, IntakeExclusion.UNLOGGED);
        if (intake.completion() != DayCompletion.COMPLETE) return new IntakeDay(null, IntakeExclusion.INCOMPLETE);
        if (total.sum() == null || total.knownFoods() != total.totalFoods()) {
            return new IntakeDay(null, IntakeExclusion.MISSING);
        }
        return new IntakeDay(total.sum(), null);
    }

    private static Energy energy(List<Day> days) {
        Totals expenditure = new Totals();
        Totals difference = new Totals();
        int unavailable = 0;
        int unreadable = 0;
        int pairedUnavailable = 0;
        int pairedUnreadable = 0;
        for (Day day : days) {
            Result estimate = day.expenditure();
            BigDecimal calories = intake(day.intake(), Nutrient.CALORIES).value();
            if (estimate.unavailableReason() == null) {
                expenditure.add(estimate.roundedKcal());
                if (calories != null) difference.add(calories.subtract(estimate.roundedKcal()));
            } else {
                switch (estimate.unavailableReason()) {
                    case SETTINGS_UNREADABLE, BODY_UNREADABLE -> {
                        unreadable++;
                        if (calories != null) pairedUnreadable++;
                    }
                    default -> {
                        unavailable++;
                        if (calories != null) pairedUnavailable++;
                    }
                }
            }
        }
        return new Energy(expenditure.mean(), unavailable, unreadable, difference.mean(),
                pairedUnavailable, pairedUnreadable);
    }

    private static final class Totals {
        private BigDecimal sum = BigDecimal.ZERO;
        private int days;

        void add(BigDecimal value) {
            sum = sum.add(value);
            days++;
        }

        Mean mean() {
            return new Mean(days == 0 ? null : sum.divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP), days);
        }
    }
}
