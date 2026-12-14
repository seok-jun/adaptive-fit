package org.adaptivefit.mobile;

import android.content.Context;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.NutritionGoalStore.DayGoal;

/** Read-only, dated nutrition evidence. Only Summary is part of the coaching payload. */
final class NutritionCoaching {
    static final int DAYS = 7;
    static final int MIN_PAIRED_DAYS = 3;
    static final String REF = "nutrition-summary";
    static final String QUESTION = "확인한 식단 요약과 운동 기록을 바탕으로 운동 코칭을 해 주세요.";
    static final List<Nutrient> NUTRIENTS = List.of(
            Nutrient.CALORIES, Nutrient.CARBOHYDRATE, Nutrient.PROTEIN, Nutrient.FAT);

    enum Cue { REVIEW_GOAL, REVIEW_WEEK, REVIEW_ROUTINE }
    enum MealStatus { COMPLETE, UNREADABLE, UNRECORDED, UNFINISHED, UNKNOWN, PARTIAL }

    record Summary(LocalDate startDate, LocalDate endDate, int completedDays,
                   Map<Nutrient, BigDecimal> totals, Map<Nutrient, BigDecimal> goalDeltas) {
        Summary {
            totals = Map.copyOf(totals);
            goalDeltas = Map.copyOf(goalDeltas);
        }

        Cue cue() {
            if (goalDeltas.isEmpty()) return completedDays < DAYS ? Cue.REVIEW_WEEK : Cue.REVIEW_ROUTINE;
            return goalDeltas.values().stream().anyMatch(delta -> delta.signum() != 0)
                    ? Cue.REVIEW_GOAL : Cue.REVIEW_ROUTINE;
        }
    }

    record Day(LocalDate date, long mealRevision, MealIntake intake, Result energy) {
        MealStatus status(Nutrient nutrient) {
            if (intake == null || !date.equals(intake.day())) return MealStatus.UNREADABLE;
            var total = intake.total(nutrient);
            if (total == null) return MealStatus.UNKNOWN;
            if (total.totalFoods() == 0) return MealStatus.UNRECORDED;
            if (intake.completion() != MealLog.DayCompletion.COMPLETE) return MealStatus.UNFINISHED;
            if (total.sum() == null || total.knownFoods() == 0) return MealStatus.UNKNOWN;
            return total.knownFoods() == total.totalFoods() ? MealStatus.COMPLETE : MealStatus.PARTIAL;
        }

        boolean energyReadError() {
            if (energy == null) return false;
            var reason = energy.unavailableReason();
            return reason == DailyEnergyExpenditure.UnavailableReason.SETTINGS_UNREADABLE
                    || reason == DailyEnergyExpenditure.UnavailableReason.BODY_UNREADABLE;
        }
    }

    record Comparison(BigDecimal total, BigDecimal target, BigDecimal delta) {}
    record Week(int pairedDays, BigDecimal intakeTotal, BigDecimal energyTotal) {
        BigDecimal averageIntake() { return average(intakeTotal, pairedDays); }
        BigDecimal averageEnergy() { return average(energyTotal, pairedDays); }
    }

    record Report(DayGoal goal, List<Day> days, Map<Nutrient, Comparison> comparisons,
                  Week week, Summary summary) {
        Report {
            days = List.copyOf(days);
            comparisons = Map.copyOf(comparisons);
        }
    }

    record Snapshot(long stamp, Report report) {
        Summary shareable() { return stamp >= 0 ? report.summary() : null; }

        boolean matches(Snapshot other) {
            return shareable() != null && equals(other);
        }
    }

    // This monitor orders the handoff against writers without being held over database or network I/O.
    private static final Object CHANGES = new Object();
    private static long revision;
    private static int writing;

    private NutritionCoaching() {}

    static void beginChange() {
        synchronized (CHANGES) {
            revision++;
            writing++;
        }
    }

    static void endChange() {
        synchronized (CHANGES) {
            writing--;
            revision++;
        }
    }

    private static long stamp() {
        synchronized (CHANGES) {
            return writing == 0 ? revision : -1;
        }
    }

    static boolean withCurrentStamp(long expected, BooleanSupplier wanted, Runnable action) {
        synchronized (CHANGES) {
            if (expected < 0 || writing != 0 || expected != revision || !wanted.getAsBoolean()) return false;
            action.run();
            return true;
        }
    }

    static Snapshot read(Context context, LocalDate date) {
        long start = stamp();
        DayGoal goal = NutritionGoalStore.readForDay(context, date);
        List<Day> days = new ArrayList<>();
        boolean stable = false;
        if (goal.status() != NutritionGoalStore.Status.UNREADABLE) {
            try (MealStore store = new MealStore(context)) {
                Day today = readDay(store, context, date, goal.status() == NutritionGoalStore.Status.ABSENT);
                days.add(today);
                if (goal.status() == NutritionGoalStore.Status.ABSENT) {
                    for (int offset = 1; offset < DAYS; offset++) {
                        days.add(readDay(store, context, date.minusDays(offset), true));
                    }
                }
                long initial = today.mealRevision();
                stable = initial >= 0 && days.stream().allMatch(d -> d.mealRevision() == initial)
                        && store.day(date).revision() == initial;
            } catch (RuntimeException unreadable) {
                stable = false;
                if (days.isEmpty()) days.add(new Day(date, -1, null, null));
            }
        }
        DayGoal endingGoal = NutritionGoalStore.readForDay(context, date);
        long end = stamp();
        long verified = stable && start == end && Objects.equals(goal, endingGoal) ? end : -1;
        return new Snapshot(verified, evaluate(goal, days));
    }

    private static Day readDay(MealStore store, Context context, LocalDate date, boolean compareEnergy) {
        try {
            MealLog.Day entry = store.day(date);
            Day food = new Day(date, entry.revision(), MealIntake.from(entry), null);
            return compareEnergy && food.status(Nutrient.CALORIES) == MealStatus.COMPLETE
                    ? new Day(date, food.mealRevision(), food.intake(), DailyEnergyExpenditure.estimate(context, date))
                    : food;
        } catch (RuntimeException unreadable) {
            return new Day(date, -1, null, null);
        }
    }

    static Report evaluate(DayGoal goal, List<Day> days) {
        return switch (goal.status()) {
            case UNREADABLE -> new Report(goal, days, Map.of(), null, null);
            case ACTIVE -> compareGoal(goal, days);
            case ABSENT -> compareWeek(goal, days);
        };
    }

    private static Report compareGoal(DayGoal goal, List<Day> days) {
        EnumMap<Nutrient, Comparison> comparisons = new EnumMap<>(Nutrient.class);
        EnumMap<Nutrient, BigDecimal> totals = new EnumMap<>(Nutrient.class);
        EnumMap<Nutrient, BigDecimal> deltas = new EnumMap<>(Nutrient.class);
        if (!days.isEmpty() && goal.day().equals(days.get(0).date())) {
            Day day = days.get(0);
            for (Nutrient nutrient : NUTRIENTS) {
                BigDecimal target = goal.goal().amount(nutrient);
                if (target == null || day.status(nutrient) != MealStatus.COMPLETE) continue;
                BigDecimal total = MealIntake.displayed(day.intake().total(nutrient).sum());
                BigDecimal delta = total.subtract(target);
                comparisons.put(nutrient, new Comparison(total, target, delta));
                totals.put(nutrient, total);
                deltas.put(nutrient, delta);
            }
        }
        Summary summary = totals.isEmpty() ? null : new Summary(goal.day(), goal.day(), 1, totals, deltas);
        return new Report(goal, days, comparisons, null, summary);
    }

    private static Report compareWeek(DayGoal goal, List<Day> days) {
        LocalDate start = goal.day().minusDays(DAYS - 1);
        boolean unreadable = false;
        int paired = 0;
        BigDecimal intake = BigDecimal.ZERO;
        BigDecimal energy = BigDecimal.ZERO;
        for (Day day : days) {
            if (day.date().isBefore(start) || day.date().isAfter(goal.day())) continue;
            MealStatus status = day.status(Nutrient.CALORIES);
            if (status == MealStatus.UNREADABLE || day.energyReadError()) unreadable = true;
            BigDecimal difference = difference(day);
            if (difference == null) continue;
            paired++;
            BigDecimal estimate = day.energy().roundedKcal();
            energy = energy.add(estimate);
            intake = intake.add(difference.add(estimate));
        }
        Summary summary = unreadable || paired < MIN_PAIRED_DAYS ? null
                : new Summary(start, goal.day(), paired, Map.of(Nutrient.CALORIES, intake), Map.of());
        return new Report(goal, days, Map.of(), new Week(paired, intake, energy), summary);
    }

    static BigDecimal difference(Day day) {
        if (day.status(Nutrient.CALORIES) != MealStatus.COMPLETE || day.energy() == null) return null;
        return new EnergyComparison(day.intake(), new EnergyComparison.Expenditure(day.energy(), null)).difference();
    }

    static BigDecimal average(BigDecimal total, int days) {
        return days > 0 ? total.divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP) : null;
    }
}
