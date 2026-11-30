package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.adaptivefit.mobile.DashboardAggregation.DailyGoal;
import static org.adaptivefit.mobile.DashboardAggregation.SetPoint;

/** Calculates a single result per stored date and exercise. The empty exercise key is cardio. */
final class GoalAchievement {
    static final String CARDIO = "";
    static final int WEEKS = 12;

    enum State { COMPLETE, PARTIAL, MISSED, IN_PROGRESS }

    record Day(LocalDate date, String exercise, long actual, long target, boolean hasRecords,
               boolean includesPartialReps, Set<Long> matchingSetIds, State state) {
        long met() { return Math.min(actual, target); }
        long excess() { return actual - met(); }
    }

    record Amount(long met, long target) {
        Ratio ratio() { return new Ratio(met, target); }
    }

    // Reduce after each operation to keep denominators from growing with repeated goals.
    record Ratio(BigInteger numerator, BigInteger denominator) {
        Ratio {
            BigInteger divisor = numerator.gcd(denominator);
            numerator = numerator.divide(divisor);
            denominator = denominator.divide(divisor);
        }

        Ratio(long numerator, long denominator) {
            this(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
        }

        Ratio add(Ratio other) {
            return new Ratio(numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                    denominator.multiply(other.denominator));
        }

        Ratio subtract(Ratio other) {
            return add(new Ratio(other.numerator.negate(), other.denominator));
        }

        Ratio divide(int count) {
            return new Ratio(numerator, denominator.multiply(BigInteger.valueOf(count)));
        }

        int percent() {
            return new BigDecimal(numerator).movePointRight(2)
                    .divide(new BigDecimal(denominator), 0, RoundingMode.HALF_UP).intValueExact();
        }

        double doubleValue() {
            return new BigDecimal(numerator).divide(new BigDecimal(denominator), MathContext.DECIMAL64).doubleValue();
        }
    }

    record Week(LocalDate monday, Ratio average, int count, Map<State, Integer> states,
                Map<String, Amount> exercises) {}

    private final List<Day> days;

    private GoalAchievement(List<Day> days) {
        this.days = Collections.unmodifiableList(days);
    }

    static GoalAchievement calculate(DashboardAggregation.Snapshot snapshot, LocalDate today) {
        Map<LocalDate, Map<String, DailyGoal>> plans = new TreeMap<>();
        snapshot.days().forEach((date, day) -> {
            if (date.isAfter(today) || day.goals().isEmpty()) return;
            Map<String, DailyGoal> byExercise = new TreeMap<>();
            for (DailyGoal plan : day.goals()) {
                String exercise = switch (plan.kind()) {
                    case "weight" -> plan.exercise();
                    case "cardio" -> CARDIO;
                    default -> throw new IllegalArgumentException("Unknown daily goal kind");
                };
                byExercise.put(exercise, plan);
            }
            plans.put(date, byExercise);
        });

        Map<LocalDate, Map<String, List<SetPoint>>> performed = new TreeMap<>();
        for (SetPoint point : snapshot.sets()) {
            Map<String, DailyGoal> datePlans = plans.get(point.date());
            if (datePlans != null && datePlans.containsKey(point.exercise())) {
                performed.computeIfAbsent(point.date(), date -> new TreeMap<>())
                        .computeIfAbsent(point.exercise(), exercise -> new ArrayList<>()).add(point);
            }
        }

        List<Day> days = new ArrayList<>();
        plans.forEach((date, byExercise) -> byExercise.forEach((exercise, plan) -> {
            if (exercise.equals(CARDIO)) {
                long minutes = snapshot.days().get(date).cardioMinutes();
                days.add(result(date, exercise, minutes, plan.minutes(), minutes > 0, false,
                        Collections.emptySet(), today));
            } else {
                List<SetPoint> sets = performed.getOrDefault(date, Collections.emptyMap())
                        .getOrDefault(exercise, Collections.emptyList());
                days.add(judgeSets(date, exercise, plan, sets, today));
            }
        }));
        return new GoalAchievement(days);
    }

    private static Day judgeSets(LocalDate date, String exercise, DailyGoal plan, List<SetPoint> sets,
                                 LocalDate today) {
        Set<Long> matching = new HashSet<>();
        boolean partialReps = false;
        for (SetPoint set : sets) {
            if (set.kg().compareTo(plan.kg()) >= 0 && set.totalReps() >= plan.reps()) matching.add(set.id());
            partialReps |= set.hasPartialReps();
        }
        return result(date, exercise, matching.size(), plan.sets(), !sets.isEmpty(), partialReps,
                Collections.unmodifiableSet(matching), today);
    }

    private static Day result(LocalDate date, String exercise, long actual, long target, boolean hasRecords,
                              boolean includesPartialReps, Set<Long> matching, LocalDate today) {
        if (target <= 0 || actual < 0) throw new IllegalArgumentException("Invalid daily fulfillment amounts");
        State state;
        if (date.equals(today)) state = State.IN_PROGRESS;
        else if (actual >= target) state = State.COMPLETE;
        else if (actual > 0) state = State.PARTIAL;
        else state = State.MISSED;
        return new Day(date, exercise, actual, target, hasRecords, includesPartialReps, matching, state);
    }

    List<Day> days() { return days; }

    Week week(LocalDate monday) {
        LocalDate end = monday.plusWeeks(1);
        Map<State, Integer> states = new EnumMap<>(State.class);
        Map<String, Amount> exercises = new TreeMap<>();
        int count = 0;
        Ratio sum = new Ratio(0, 1);
        for (Day day : days) {
            if (day.date().isBefore(monday)) continue;
            if (!day.date().isBefore(end)) break;
            count++;
            sum = sum.add(new Ratio(day.met(), day.target()));
            states.merge(day.state(), 1, Integer::sum);
            exercises.merge(day.exercise(), new Amount(day.met(), day.target()),
                    (first, next) -> new Amount(first.met() + next.met(), first.target() + next.target()));
        }
        return new Week(monday, count == 0 ? null : sum.divide(count), count,
                Collections.unmodifiableMap(states), Collections.unmodifiableMap(exercises));
    }

    List<Week> recentWeeks(LocalDate monday) {
        List<Week> weeks = new ArrayList<>(WEEKS);
        for (int remaining = WEEKS - 1; remaining >= 0; remaining--) weeks.add(week(monday.minusWeeks(remaining)));
        return Collections.unmodifiableList(weeks);
    }

}
