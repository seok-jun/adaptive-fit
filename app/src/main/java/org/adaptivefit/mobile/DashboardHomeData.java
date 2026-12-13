package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DashboardHomeData {
    static final int WEEKS = CalendarHeatmap.WEEKS;
    static final List<ExerciseBodyPart> PARTS = Collections.unmodifiableList(Arrays.asList(
            ExerciseBodyPart.CHEST, ExerciseBodyPart.BACK, ExerciseBodyPart.SHOULDER, ExerciseBodyPart.ARM,
            ExerciseBodyPart.LOWER, ExerciseBodyPart.CORE));

    record Dates(LocalDate today, ZoneId zone) {
        LocalDate monday() { return DashboardDateRange.week(today, zone).start(); }
        LocalDate firstMonday() { return monday().minusWeeks(WEEKS - 1); }
        DashboardDateRange range() { return new DashboardDateRange(firstMonday(), today.plusDays(1), zone); }
    }

    record SetValues(String weight, int reps) {}
    record Input(String name, SetValues values, boolean editing, LocalDate day, DailyCoach.Target target) {}
    record Weight(long session, String name, SetValues last, SetValues next, boolean editing) {}
    record Cardio(WorkoutStore.CardioDraft draft, String summary) {}

    record Today(boolean hasHistory, long sets, long minutes, Weight weight, Cardio cardio,
                 boolean hidden, boolean readError) {
        static final Today EMPTY = new Today(false, 0, 0, null, null, false, false);
        static final Today UNAVAILABLE = new Today(false, 0, 0, null, null, false, true);

        boolean inProgress() { return weight != null || cardio != null; }
        boolean recordedToday() { return sets > 0 || minutes > 0; }
    }

    record Day(LocalDate date, Map<String, DashboardAggregation.ExerciseTotals> exercises, long cardio) {
        long sets() {
            return exercises.values().stream().mapToLong(DashboardAggregation.ExerciseTotals::sets).sum();
        }

        boolean active() { return !exercises.isEmpty() || cardio > 0; }

        long activity() { return sets() * 10 + cardio; }

        BigDecimal volume() {
            return exercises.values().stream().map(DashboardAggregation.ExerciseTotals::volume)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        Map<ExerciseBodyPart, BigDecimal> volumes(Map<String, ExerciseBodyPart> catalog) {
            Map<ExerciseBodyPart, BigDecimal> result = new EnumMap<>(ExerciseBodyPart.class);
            exercises.forEach((name, exercise) -> {
                ExerciseBodyPart part = catalog.get(name);
                if (part != null) result.merge(part, exercise.volume(), BigDecimal::add);
            });
            return result;
        }
    }

    record Totals(int activeDays, BigDecimal volume, long cardio) {}

    record Volume(List<Day> days, Totals current, Totals previous, Map<String, ExerciseBodyPart> catalog) {
        boolean hasComparison() { return previous.activeDays() > 0; }

        long sets() { return days.stream().mapToLong(Day::sets).sum(); }
    }

    record Consistency(Map<LocalDate, Day> days, Map<LocalDate, Integer> levels) {}

    record BalanceWeek(LocalDate monday, Map<ExerciseBodyPart, Long> sets) {}

    static Volume volume(Dates dates, DashboardAggregation.Snapshot snapshot, Map<String, ExerciseBodyPart> catalog) {
        List<Day> current = week(snapshot, dates.monday());
        return new Volume(current, totals(current, dates.today()),
                totals(week(snapshot, dates.monday().minusWeeks(1)), dates.today().minusWeeks(1)), catalog);
    }

    static Consistency consistency(Dates dates, DashboardAggregation.Snapshot snapshot) {
        Map<LocalDate, Day> days = new LinkedHashMap<>();
        List<Long> activities = new ArrayList<>();
        for (LocalDate monday = dates.firstMonday(); !monday.isAfter(dates.monday()); monday = monday.plusWeeks(1)) {
            for (Day day : week(snapshot, monday)) {
                days.put(day.date(), day);
                if (day.active()) activities.add(day.activity());
            }
        }
        activities.sort(Comparator.naturalOrder());
        Map<LocalDate, Integer> levels = new LinkedHashMap<>();
        if (!activities.isEmpty()) {
            long q1 = activities.get((activities.size() - 1) / 4);
            long q2 = activities.get((activities.size() - 1) / 2);
            long q3 = activities.get((int) (((long) activities.size() - 1) * 3 / 4));
            for (Day day : days.values()) {
                if (day.active()) {
                    long activity = day.activity();
                    levels.put(day.date(), activity <= q1 ? 1 : activity <= q2 ? 2 : activity <= q3 ? 3 : 4);
                }
            }
        }
        return new Consistency(days, levels);
    }

    static List<BalanceWeek> balance(Dates dates, DashboardAggregation.Snapshot snapshot,
                                     Map<String, ExerciseBodyPart> catalog) {
        List<BalanceWeek> result = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            LocalDate monday = dates.monday().minusWeeks(i);
            Map<ExerciseBodyPart, Long> sets = new EnumMap<>(ExerciseBodyPart.class);
            for (Day day : week(snapshot, monday)) {
                day.exercises().forEach((name, exercise) -> {
                    ExerciseBodyPart part = catalog.get(name);
                    if (part != null && exercise.sets() > 0) sets.merge(part, exercise.sets(), Long::sum);
                });
            }
            result.add(new BalanceWeek(monday, sets));
        }
        return result;
    }

    private static List<Day> week(DashboardAggregation.Snapshot snapshot, LocalDate monday) {
        List<Day> result = new ArrayList<>(7);
        for (int offset = 0; offset < 7; offset++) {
            LocalDate date = monday.plusDays(offset);
            DashboardAggregation.Day day = snapshot.days().get(date);
            result.add(day == null ? new Day(date, Collections.emptyMap(), 0)
                    : new Day(date, day.exercises(), day.cardioMinutes()));
        }
        return result;
    }

    private static Totals totals(List<Day> week, LocalDate through) {
        int activeDays = 0;
        BigDecimal volume = BigDecimal.ZERO;
        long cardio = 0;
        for (Day day : week) {
            if (day.date().isAfter(through)) break;
            if (day.active()) activeDays++;
            volume = volume.add(day.volume());
            cardio += day.cardio();
        }
        return new Totals(activeDays, volume, cardio);
    }
}
