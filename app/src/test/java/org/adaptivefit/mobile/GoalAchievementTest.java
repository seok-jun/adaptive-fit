package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.adaptivefit.mobile.DashboardAggregation.DailyGoal;
import static org.adaptivefit.mobile.GoalAchievement.State;
import static org.junit.Assert.*;

public final class GoalAchievementTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    private static final LocalDate FRIDAY = MONDAY.plusDays(4);
    private static final LocalDate TODAY = MONDAY.plusDays(6);
    private static final String LIFT = "레그 프레스";
    private static final String OTHER = "벤치 프레스";

    private final DashboardAggregation.Builder fixture = new DashboardAggregation.Builder(
            new DashboardDateRange(MONDAY.minusWeeks(11), MONDAY.plusWeeks(1), ZoneOffset.UTC));

    @Test public void weightAndTotalRepsUseInclusiveBoundaries() {
        weightGoal(MONDAY, LIFT, 3);
        set(1, MONDAY, LIFT, "50.00", 8, 0);
        set(2, MONDAY, LIFT, "49.999", 10, 0);
        set(3, MONDAY, LIFT, "51", 7, 0);
        set(4, MONDAY, LIFT, "50", 8, 3);
        set(5, MONDAY, OTHER, "99", 10, 0);
        set(6, FRIDAY, LIFT, "99", 10, 0);
        GoalAchievement.Day day = calculate().days().get(0);
        assertEquals(Set.of(1L, 4L), day.matchingSetIds());
        assertTrue(day.includesPartialReps());
        assertEquals(2, day.met());
        assertEquals(3, day.target());
        assertEquals(State.PARTIAL, day.state());
    }

    @Test public void finalGoalWinsForEachDateAndExercise() {
        weightGoal(MONDAY, LIFT, 1);
        fixture.goal(MONDAY, new DailyGoal("weight", LIFT, new BigDecimal("55"), 9, 4, 0));
        weightGoal(MONDAY, OTHER, 2);
        set(1, MONDAY, LIFT, "50", 8, 0);
        set(2, MONDAY, LIFT, "55", 9, 0);
        GoalAchievement.Week week = calculate().week(MONDAY);
        assertEquals(2, week.count());
        assertEquals(new GoalAchievement.Amount(1, 4), week.exercises().get(LIFT));
        assertEquals(new GoalAchievement.Amount(0, 2), week.exercises().get(OTHER));
    }

    @Test public void arithmeticAverageAndExerciseRatioUseDifferentDenominators() {
        weightGoal(MONDAY, LIFT, 1);
        weightGoal(FRIDAY, LIFT, 3);
        qualify(MONDAY, 1, 1);
        qualify(FRIDAY, 2, 1);
        GoalAchievement.Week week = calculate().week(MONDAY);
        assertEquals(67, week.average().percent());
        GoalAchievement.Amount row = week.exercises().get(LIFT);
        assertEquals(new GoalAchievement.Amount(2, 4), row);
        assertEquals(50, row.ratio().percent());
    }

    @Test public void excessDoesNotOffsetAnotherDaysShortfall() {
        weightGoal(MONDAY, LIFT, 4);
        weightGoal(FRIDAY, LIFT, 4);
        qualify(MONDAY, 1, 5);
        qualify(FRIDAY, 6, 3);
        GoalAchievement result = calculate();
        assertEquals(new GoalAchievement.Amount(7, 8), result.week(MONDAY).exercises().get(LIFT));
        assertEquals(1, result.days().get(0).excess());
        assertEquals(0, result.days().get(1).excess());
        assertEquals(5, result.days().get(0).matchingSetIds().size());
    }

    @Test public void decimalHalfPercentRoundsUpInBothScreens() {
        weightGoal(MONDAY, LIFT, 200);
        qualify(MONDAY, 1, 29);
        DashboardAggregation.Snapshot snapshot = fixture.build();
        GoalAchievement.Week home = GoalAchievement.calculate(snapshot, TODAY).week(MONDAY);
        ExerciseRecordsData.WeekGoal report = new GoalAchievementRecords().read(snapshot, TODAY).get(LIFT).week();
        assertEquals(15, home.average().percent());
        assertEquals(15, home.exercises().get(LIFT).ratio().percent());
        assertEquals(15, report.roundedPercent());
    }

    @Test public void meanKeepsTheHalfPercentBoundaryInTheTwelveWeekSeries() {
        weightGoal(MONDAY, LIFT, 2);
        weightGoal(FRIDAY, LIFT, 5);
        weightGoal(TODAY, LIFT, 8);
        qualify(MONDAY, 1, 1);
        qualify(FRIDAY, 2, 1);
        qualify(TODAY, 3, 1);

        GoalAchievement result = calculate();
        GoalAchievement.Ratio average = result.week(MONDAY).average();
        assertEquals(new GoalAchievement.Ratio(11, 40), average);
        assertEquals(28, average.percent());
        assertEquals(28, result.recentWeeks(MONDAY.plusWeeks(1)).get(10).average().percent());
    }

    @Test public void weekChangeRoundsTheExactDifferenceBeforeDisplay() {
        LocalDate previousMonday = MONDAY.minusWeeks(1);
        weightGoal(previousMonday, LIFT, 5);
        qualify(previousMonday, 1, 4);
        weightGoal(MONDAY, LIFT, 8);
        qualify(MONDAY, 5, 7);

        GoalAchievement result = calculate();
        GoalAchievement.Ratio previous = result.week(previousMonday).average();
        GoalAchievement.Ratio current = result.week(MONDAY).average();
        assertEquals(80, previous.percent());
        assertEquals(88, current.percent());
        assertEquals(new GoalAchievement.Ratio(3, 40), current.subtract(previous));
        assertEquals(8, current.subtract(previous).percent());
        assertEquals(-8, previous.subtract(current).percent());
    }

    @Test public void datesOnlyAreUnavailableWhileSuppliedZeroAndConfirmedAbsenceAreDistinct() {
        weightGoal(MONDAY, LIFT, 3);
        weightGoal(MONDAY.minusWeeks(1), OTHER, 2);
        var report = new GoalAchievementRecords().read(fixture.build(), TODAY);
        var actualZero = report.get(LIFT);
        var datesOnly = new ExerciseRecordsData.GoalProgress(null, actualZero.days());

        assertNull(datesOnly.week());
        assertFalse(datesOnly.supplied());
        assertFalse(datesOnly.hasNoWeekGoals());
        assertEquals(ExerciseRecordsData.Verdict.MISSED, datesOnly.days().get(MONDAY).verdict());
        assertTrue(actualZero.supplied());
        assertFalse(actualZero.hasNoWeekGoals());
        assertEquals(0, actualZero.week().met());
        assertEquals(3, actualZero.week().planned());
        assertEquals(0, actualZero.week().roundedPercent());
        assertTrue(report.get(OTHER).hasNoWeekGoals());
        assertTrue(report.get(OTHER).days().containsKey(MONDAY.minusWeeks(1)));
        assertTrue(ExerciseRecordsData.GoalProgress.NO_GOALS.hasNoWeekGoals());
        assertFalse(ExerciseRecordsData.GoalProgress.EMPTY.hasNoWeekGoals());
    }

    @Test public void cardioSumsCompletedMinutesAndCapsEachDate() {
        cardioGoal(MONDAY, 30);
        cardioGoal(FRIDAY, 20);
        cardioGoal(TODAY, 10);
        fixture.cardio(time(MONDAY, ZoneOffset.UTC), 11);
        fixture.cardio(time(MONDAY, ZoneOffset.UTC) + 3600000, 25);
        fixture.cardio(time(FRIDAY, ZoneOffset.UTC), 10);
        fixture.cardio(time(TODAY.minusDays(1), ZoneOffset.UTC), 80);
        GoalAchievement result = calculate();
        assertEquals(6, result.days().get(0).excess());
        assertEquals(State.IN_PROGRESS, result.days().get(2).state());
        assertEquals(new GoalAchievement.Amount(40, 60), result.week(MONDAY).exercises().get(GoalAchievement.CARDIO));
        assertEquals(50, result.week(MONDAY).average().percent());
    }

    @Test public void statusCountsPartitionGoalsAndOmitZeroCategories() {
        weightGoal(MONDAY, LIFT, 1);
        qualify(MONDAY, 1, 1);
        weightGoal(MONDAY.plusDays(1), LIFT, 2);
        qualify(MONDAY.plusDays(1), 2, 1);
        weightGoal(MONDAY.plusDays(2), OTHER, 2);
        weightGoal(TODAY, LIFT, 1);
        qualify(TODAY, 3, 1);
        weightGoal(TODAY, OTHER, 1);
        weightGoal(TODAY.plusDays(1), OTHER, 1);
        GoalAchievement.Week week = calculate().week(MONDAY);
        assertEquals(Map.of(State.COMPLETE, 1, State.PARTIAL, 1, State.MISSED, 1, State.IN_PROGRESS, 2), week.states());
        assertEquals(week.count(), week.states().values().stream().mapToInt(Integer::intValue).sum());
        GoalAchievement.Week empty = calculate().week(MONDAY.minusWeeks(1));
        assertNull(empty.average());
        assertTrue(empty.states().isEmpty());
        assertTrue(empty.exercises().isEmpty());
        assertEquals(0.5, week.average().doubleValue(), 1e-10);
    }

    @Test public void twelveWeeksDistinguishGapsFromZeroAndIgnoreRecordOnlyDays() {
        weightGoal(MONDAY.minusWeeks(11), LIFT, 1);
        qualify(MONDAY.minusWeeks(11), 1, 1);
        qualify(MONDAY.minusWeeks(10), 2, 4);
        weightGoal(MONDAY.minusWeeks(9), LIFT, 2);
        weightGoal(TODAY, LIFT, 4);
        qualify(TODAY, 6, 1);
        List<GoalAchievement.Week> weeks = calculate().recentWeeks(MONDAY);
        assertEquals(12, weeks.size());
        assertEquals(MONDAY.minusWeeks(11), weeks.get(0).monday());
        assertEquals(1.0, weeks.get(0).average().doubleValue(), 1e-10);
        assertNull(weeks.get(1).average());
        assertEquals(0.0, weeks.get(2).average().doubleValue(), 1e-10);
        assertEquals(0.25, weeks.get(11).average().doubleValue(), 1e-10);
        assertEquals(Map.of(State.IN_PROGRESS, 1), weeks.get(11).states());
    }

    @Test public void reportUsesTheSameCappedTotalsAndDailyJudgments() {
        weightGoal(MONDAY, LIFT, 4);
        weightGoal(FRIDAY, LIFT, 5);
        weightGoal(MONDAY.minusWeeks(2), LIFT, 2);
        qualify(MONDAY, 1, 4);
        qualify(FRIDAY, 5, 1);
        set(6, TODAY, OTHER, "50", 8, 0);
        DashboardAggregation.Snapshot snapshot = fixture.build();
        Map<String, ExerciseRecordsData.GoalProgress> report = new GoalAchievementRecords().read(snapshot, TODAY);
        GoalAchievement.Amount home = GoalAchievement.calculate(snapshot, TODAY).week(MONDAY).exercises().get(LIFT);
        ExerciseRecordsData.GoalProgress progress = report.get(LIFT);
        assertEquals(new GoalAchievement.Amount(5, 9), home);
        assertEquals(home.met(), progress.week().met());
        assertEquals(home.target(), progress.week().planned());
        assertEquals(56, Math.round(progress.week().percent()));
        assertEquals(Set.of(5L), progress.days().get(FRIDAY).matchingSetIds());
        assertEquals(ExerciseRecordsData.Verdict.PARTIAL, progress.days().get(FRIDAY).verdict());
        ExerciseRecordsData.GoalDay missed = progress.days().get(MONDAY.minusWeeks(2));
        assertEquals(ExerciseRecordsData.Verdict.MISSED, missed.verdict());
        assertTrue(missed.matchingSetIds().isEmpty());
        assertNull(progress.days().get(TODAY));
        assertTrue(report.get(OTHER).supplied());
        assertNull(report.get(OTHER).week());
        assertFalse(ExerciseRecordsData.GoalProgress.EMPTY.supplied());
    }

    @Test public void datesFollowCivilBoundariesAtWorkoutAndCardioCompletion() {
        ZoneId zone = ZoneId.of("America/New_York");
        LocalDate date = LocalDate.of(2026, 11, 1);
        DashboardAggregation.Builder local = new DashboardAggregation.Builder(
                new DashboardDateRange(date.minusDays(1), date.plusDays(1), zone));
        local.goal(date, new DailyGoal("weight", LIFT, new BigDecimal("50"), 8, 2, 0));
        local.goal(date, new DailyGoal("cardio", "", null, 0, 0, 30));
        long start = time(date, zone);
        local.set(1, start - 1, LIFT, new BigDecimal("50"), 8, 0);
        local.set(2, start, LIFT, new BigDecimal("50"), 8, 5);
        local.cardio(start - 1, 10);
        local.cardio(time(date.plusDays(1), zone) - 1, 20);
        assertEquals(List.of(20L, 1L),
                GoalAchievement.calculate(local.build(), date).days().stream().map(GoalAchievement.Day::met).toList());
    }

    private void qualify(LocalDate date, long firstId, int count) {
        for (int i = 0; i < count; i++) set(firstId + i, date, LIFT, "50", 8, 0);
    }

    private void weightGoal(LocalDate date, String exercise, int sets) {
        fixture.goal(date, new DailyGoal("weight", exercise, new BigDecimal("50"), 8, sets, 0));
    }

    private void cardioGoal(LocalDate date, int minutes) {
        fixture.goal(date, new DailyGoal("cardio", "", null, 0, 0, minutes));
    }

    private void set(long id, LocalDate date, String exercise, String weight, int reps, int partial) {
        fixture.set(id, time(date, ZoneOffset.UTC), exercise, new BigDecimal(weight), reps, partial);
    }

    private static long time(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private GoalAchievement calculate() { return GoalAchievement.calculate(fixture.build(), TODAY); }
}
