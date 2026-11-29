package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Read models shared by dashboard screens. Dates and exercise names are in ascending order. */
public final class DashboardAggregation {
    private DashboardAggregation() {}

    public record SetPoint(long id, LocalDate date, String exercise, BigDecimal kg,
                           int totalReps, int partialReps) {
        public boolean hasPartialReps() { return partialReps > 0; }
        public BigDecimal volume() { return kg.multiply(BigDecimal.valueOf(totalReps)); }
        public BigDecimal estimatedOneRepMax() {
            return kg.multiply(BigDecimal.valueOf(30L + totalReps))
                    .divide(BigDecimal.valueOf(30), MathContext.DECIMAL128);
        }
    }

    public record ExerciseTotals(long sets, BigDecimal volume, BigDecimal maxKg,
                                 BigDecimal estimatedOneRepMax, long partialSets) {}

    public record DailyGoal(String kind, String exercise, BigDecimal kg, int reps, int sets, int minutes) {}

    /** Days without a record are absent. A null weight represents an unmeasured day. */
    public record Day(Map<String, ExerciseTotals> exercises, long cardioMinutes,
                      List<DailyGoal> goals, BigDecimal weightKg) {
        public Day {
            exercises = sortedCopy(exercises);
            goals = Collections.unmodifiableList(new ArrayList<>(goals));
        }
    }

    public record Snapshot(DashboardDateRange range, Map<LocalDate, Day> days,
                           Map<String, ExerciseTotals> exercises, List<SetPoint> sets, long cardioMinutes) {
        public Snapshot {
            days = sortedCopy(days);
            exercises = sortedCopy(exercises);
            sets = Collections.unmodifiableList(new ArrayList<>(sets));
        }
    }

    private static <K, V> Map<K, V> sortedCopy(Map<K, V> values) {
        return Collections.unmodifiableMap(new TreeMap<>(values));
    }

    static final class Builder {
        private final DashboardDateRange range;
        private final Map<LocalDate, DayRows> days = new TreeMap<>();
        private final Map<String, ExerciseRows> exercises = new TreeMap<>();
        private final List<SetPoint> sets = new ArrayList<>();
        private long cardioMinutes;

        Builder(DashboardDateRange range) { this.range = range; }

        void set(long id, long recordedAt, String exercise, BigDecimal kg, int reps, int partial) {
            LocalDate date = range.date(recordedAt);
            SetPoint point = new SetPoint(id, date, exercise, kg, reps, partial);
            BigDecimal volume = point.volume(), estimate = point.estimatedOneRepMax();
            sets.add(point);
            rows(date).exercises.computeIfAbsent(exercise, key -> new ExerciseRows()).add(point, volume, estimate);
            exercises.computeIfAbsent(exercise, key -> new ExerciseRows()).add(point, volume, estimate);
        }

        void cardio(long endedAt, long minutes) {
            rows(range.date(endedAt)).minutes += minutes;
            cardioMinutes += minutes;
        }

        void goal(LocalDate date, DailyGoal goal) { rows(date).goals.add(goal); }
        void weight(LocalDate date, BigDecimal kg) { rows(date).weight = kg; }

        Snapshot build() {
            Map<LocalDate, Day> result = new TreeMap<>();
            days.forEach((date, row) -> result.put(date,
                    new Day(totals(row.exercises), row.minutes, row.goals, row.weight)));
            return new Snapshot(range, result, totals(exercises), sets, cardioMinutes);
        }

        private DayRows rows(LocalDate date) { return days.computeIfAbsent(date, key -> new DayRows()); }
    }

    private static Map<String, ExerciseTotals> totals(Map<String, ExerciseRows> rows) {
        Map<String, ExerciseTotals> result = new TreeMap<>();
        rows.forEach((exercise, row) -> result.put(exercise, new ExerciseTotals(
                row.sets, row.volume, row.maxKg, row.estimate, row.partialSets)));
        return result;
    }

    private static final class DayRows {
        final Map<String, ExerciseRows> exercises = new TreeMap<>();
        final List<DailyGoal> goals = new ArrayList<>();
        long minutes;
        BigDecimal weight;
    }

    private static final class ExerciseRows {
        long sets, partialSets;
        BigDecimal volume = BigDecimal.ZERO, maxKg = BigDecimal.ZERO, estimate = BigDecimal.ZERO;

        void add(SetPoint point, BigDecimal setVolume, BigDecimal setEstimate) {
            sets++;
            if (point.hasPartialReps()) partialSets++;
            volume = volume.add(setVolume);
            maxKg = maxKg.max(point.kg());
            estimate = estimate.max(setEstimate);
        }
    }
}
