package org.adaptivefit.mobile;

import android.content.Context;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

final class BodyRecords {
    enum Period {
        DAYS_30(R.string.body_30_days), DAYS_90(R.string.body_90_days), YEAR(R.string.body_year);

        final int label;

        Period(int label) {
            this.label = label;
        }

        LocalDate first(LocalDate today) {
            return switch (this) {
                case DAYS_30 -> today.minusDays(29);
                case DAYS_90 -> today.minusDays(89);
                case YEAR -> today.minusYears(1).plusDays(1);
            };
        }
    }

    interface OptionalSource {
        Extras read(LocalDate today);
    }

    record Extras(BigDecimal heightCm, BigDecimal goalKg, Map<LocalDate, BigDecimal> fatPercent,
                  Map<LocalDate, BigDecimal> muscleKg) {
        static final Extras EMPTY = new Extras(null, null, Collections.emptyMap(), Collections.emptyMap());
    }

    record Point(LocalDate date, BigDecimal value, BigDecimal average) {
        boolean follows(Point previous) {
            return previous != null && date.equals(previous.date.plusDays(1));
        }
    }

    record Trend(LocalDate first, LocalDate last, List<Point> points, BigDecimal goal) {}

    private final NavigableMap<LocalDate, BigDecimal> weights;
    private final NavigableMap<LocalDate, BigDecimal> fat;
    private final NavigableMap<LocalDate, BigDecimal> muscle;
    private final LocalDate today;
    private final BigDecimal height;
    private final BigDecimal goal;

    static BodyRecords read(Context context, LocalDate today) {
        return read(context, today, last -> CoachingStore.readProfileExtras(context, last));
    }

    static BodyRecords read(Context context, LocalDate today, OptionalSource source) {
        return new BodyRecords(today, CoachingStore.readWeights(context, today), source);
    }

    BodyRecords(LocalDate today, Map<LocalDate, BigDecimal> weights, OptionalSource source) {
        this.today = today;
        this.weights = new TreeMap<>(weights).headMap(today, true);
        Extras extras = source.read(today);
        fat = new TreeMap<>(extras.fatPercent()).headMap(today, true);
        muscle = new TreeMap<>(extras.muscleKg()).headMap(today, true);
        height = extras.heightCm();
        goal = extras.goalKg();
    }

    LocalDate today() { return today; }
    Map.Entry<LocalDate, BigDecimal> latest() { return weights.lastEntry(); }
    BigDecimal height() { return height; }
    BigDecimal goal() { return goal; }
    BigDecimal latestFat() { return latestValue(fat); }
    BigDecimal latestMuscle() { return latestValue(muscle); }

    static String formatNumber(BigDecimal value) {
        BigDecimal decimal = value.stripTrailingZeros();
        return decimal.setScale(Math.max(decimal.scale(), 1)).toPlainString();
    }

    BigDecimal remaining() {
        return goal == null || weights.isEmpty() ? null : goal.subtract(weights.lastEntry().getValue());
    }

    BigDecimal bmi() {
        if (height == null || height.signum() <= 0 || weights.isEmpty()) return null;
        BigDecimal metres = height.movePointLeft(2);
        return weights.lastEntry().getValue().divide(metres.multiply(metres), MathContext.DECIMAL64);
    }

    BigDecimal monthlyChange() {
        NavigableMap<LocalDate, BigDecimal> month = weights.tailMap(Period.DAYS_30.first(today), true);
        return month.size() < 2 ? null : month.lastEntry().getValue().subtract(month.firstEntry().getValue());
    }

    Trend weight(Period period) {
        return trend(weights, period, goal, true);
    }

    Trend fat(Period period) {
        return trend(fat, period, null, false);
    }

    Trend muscle(Period period) {
        return trend(muscle, period, null, false);
    }

    private Trend trend(NavigableMap<LocalDate, BigDecimal> values, Period period, BigDecimal target,
                        boolean average) {
        LocalDate first = period.first(today);
        List<Point> points = new ArrayList<>();
        values.tailMap(first, true).forEach((date, value) ->
                points.add(new Point(date, value, average ? average(values, date) : null)));
        return new Trend(first, today, Collections.unmodifiableList(points), target);
    }

    private static BigDecimal average(NavigableMap<LocalDate, BigDecimal> values, LocalDate date) {
        Map<LocalDate, BigDecimal> window = values.subMap(date.minusDays(6), true, date, true);
        if (window.size() < 2) return null;
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal measurement : window.values()) sum = sum.add(measurement);
        return sum.divide(BigDecimal.valueOf(window.size()), MathContext.DECIMAL64);
    }

    private static BigDecimal latestValue(NavigableMap<LocalDate, BigDecimal> values) {
        return values.isEmpty() ? null : values.lastEntry().getValue();
    }
}
