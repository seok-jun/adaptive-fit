package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.adaptivefit.mobile.ExerciseRecordsData.Category;
import static org.adaptivefit.mobile.ExerciseRecordsData.Period;
import static org.adaptivefit.mobile.ExerciseRecordsData.Verdict;
import static org.junit.Assert.*;

public final class ExerciseRecordsDataTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    private static final LocalDate TODAY = MONDAY.plusDays(6);
    private static final String BENCH = "벤치 프레스";

    @Test public void categoriesAndBodyPartChipsRequireActuals() {
        DashboardAggregation.Builder builder = builder();
        builder.goal(MONDAY, cardioGoal(20));
        ExerciseRecordsData empty = data(builder);
        assertTrue(empty.categories.isEmpty());
        assertTrue(empty.bodyParts().isEmpty());

        set(builder, 1, MONDAY, BENCH, 1, 8, 0);
        set(builder, 2, MONDAY, "분류 없음", 1, 8, 0);
        set(builder, 3, MONDAY, "스쿼트", 1, 8, 0);
        ExerciseRecordsData weights = data(builder);
        assertEquals(List.of(Category.WEIGHT), weights.categories);
        assertEquals(List.of(ExerciseBodyPart.CHEST, ExerciseBodyPart.LOWER), weights.bodyParts());
        assertEquals(List.of(BENCH), names(weights.visibleExercises(ExerciseBodyPart.CHEST, true)));
        assertEquals(List.of("스쿼트", "분류 없음", BENCH), names(weights.visibleExercises(null, true)));
    }

    @Test public void allBodyPartChipsFollowIssueDisplayOrder() {
        List<ExerciseBodyPart> expected = List.of(ExerciseBodyPart.CHEST, ExerciseBodyPart.BACK,
                ExerciseBodyPart.SHOULDER, ExerciseBodyPart.ARM, ExerciseBodyPart.LOWER, ExerciseBodyPart.CORE);
        DashboardAggregation.Builder builder = builder();
        Map<String, ExerciseBodyPart> catalog = new HashMap<>();
        for (ExerciseBodyPart part : ExerciseBodyPart.values()) {
            catalog.put(part.name(), part);
            set(builder, part.ordinal() + 1, MONDAY, part.name(), 1, 8, 0);
        }
        ExerciseRecordsData records = new ExerciseRecordsData(TODAY, builder.build(), Map.of(), Map.of(), catalog,
                Map.of(), true);
        assertEquals(expected, records.bodyParts());
    }

    @Test public void previewAndExpandedUseSameNewestFirstOrderAndLatestSession() {
        DashboardAggregation.Builder builder = builder();
        for (int id = 1; id <= 7; id++) set(builder, id, MONDAY.plusDays(id / 2), "운동 " + id, id, 8, 0);
        set(builder, 8, MONDAY.plusDays(3), "운동 6", 6, 8, 0);
        set(builder, 9, MONDAY.plusDays(3), "운동 6", 6, 7, 0);
        ExerciseRecordsData records = new ExerciseRecordsData(TODAY, builder.build(),
                Map.of(6L, 1L, 8L, 2L, 9L, 2L), Map.of(), Map.of(), Map.of(), true);
        assertEquals(List.of("운동 6", "운동 7", "운동 5", "운동 4", "운동 3"),
                names(records.visibleExercises(null, false)));
        assertEquals(List.of("운동 6", "운동 7", "운동 5", "운동 4", "운동 3", "운동 2", "운동 1"),
                names(records.visibleExercises(null, true)));
        assertEquals(List.of(8L, 9L), ids(records.exercise("운동 6").latestSession));
    }

    @Test public void personalBestAndVolumeUseSharedSetValuesAndEarliestTie() {
        ExerciseRecordsData.Exercise bench = weightRecords().exercise(BENCH);
        ExerciseRecordsData.KeyNumbers key = bench.key;
        assertEquals(new BigDecimal("100"), key.maxKg());
        assertEquals(MONDAY.minusWeeks(8), key.firstMax());
        assertEquals(new BigDecimal("126.67"), key.oneRepMax().setScale(2, RoundingMode.HALF_UP));
        assertEquals(new BigDecimal("2380"), key.fourWeeks());
        assertEquals(new BigDecimal("800"), key.previousFourWeeks());
        assertEquals(197.5, key.changePercent().doubleValue(), 0.001);
        assertEquals(key.firstMax(), bench.report(Period.ALL, Set.of()).points().stream()
                .filter(point -> point.kg().compareTo(key.maxKg()) == 0).findFirst().orElseThrow().date());
        assertEquals(8, bench.trend().size());
        assertEquals(key.oneRepMax().doubleValue(), bench.trend().get(7).value(), 0.001);
    }

    @Test public void periodsFilterPointsAndWeeklyBarsAndCountPartialReps() {
        ExerciseRecordsData.Exercise bench = weightRecords().exercise(BENCH);
        ExerciseRecordsData.Report four = bench.report(Period.FOUR, Set.of());
        ExerciseRecordsData.Report eight = bench.report(Period.EIGHT, Set.of());
        ExerciseRecordsData.Report twelve = bench.report(Period.TWELVE, Set.of());
        ExerciseRecordsData.Report all = bench.report(Period.ALL, Set.of());
        assertEquals(List.of(4L, 5L, 6L), ids(four.points()));
        assertEquals(List.of(3L, 4L, 5L, 6L), ids(eight.points()));
        assertEquals(List.of(2L, 3L, 4L, 5L, 6L), ids(twelve.points()));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L), ids(all.points()));
        assertEquals(List.of(4, 8, 12, 15), List.of(four.weeks().size(), eight.weeks().size(),
                twelve.weeks().size(), all.weeks().size()));
        assertEquals(23, four.fullReps());
        assertEquals(2, four.partialReps());
        assertTrue(four.points().get(2).hasPartialReps());
        ExerciseRecordsData.Weekly thisWeek = four.weeks().get(3);
        assertEquals(new BigDecimal("1880"), thisWeek.actual());
        assertEquals(new BigDecimal("4800"), thisWeek.planned());
        assertEquals(1L, four.sessions().stream().filter(session -> session.verdict() == Verdict.MISSED).count());
        assertEquals(MONDAY.plusDays(3), four.sessions().get(0).date());

        DashboardAggregation.Builder builder = builder();
        set(builder, 77, MONDAY.minusWeeks(13), BENCH, 100, 8, 0);
        ExerciseRecordsData.Report empty = data(builder).exercise(BENCH).report(Period.EIGHT, Set.of());
        assertTrue(empty.points().isEmpty());
        assertTrue(empty.weeks().stream().allMatch(week -> week.actual().signum() == 0 && week.planned() == null));
    }

    @Test public void evidenceUsesOnlyKnownIdsAndPassedGoalResults() {
        ExerciseRecordsData.Exercise bench = weightRecords().exercise(BENCH);
        Set<Long> incoming = Set.of(5L, 999L);
        List<DashboardAggregation.SetPoint> citations = bench.evidence(incoming);
        assertEquals(List.of(5L), ids(citations));
        assertEquals(Long.valueOf(1), bench.evidenceMet(citations));
        assertEquals(new ExerciseRecordsData.WeekGoal(1, 6, 16.7), bench.progress.week());
        List<ExerciseRecordsData.Session> rows = bench.report(Period.EIGHT, incoming).sessions();
        assertEquals(1L, rows.stream().filter(ExerciseRecordsData.Session::evidence).count());
        assertTrue(rows.stream().noneMatch(row -> row.evidence() && row.verdict() != Verdict.PARTIAL));
        assertTrue(bench.report(Period.EIGHT, Set.of()).sessions().stream()
                .noneMatch(ExerciseRecordsData.Session::evidence));
    }

    @Test public void evidenceDistinguishesMissingJudgmentFromSuppliedZero() {
        DashboardAggregation.Builder builder = builder();
        set(builder, 1, MONDAY, BENCH, 60, 7, 0);
        set(builder, 2, TODAY, BENCH, 60, 8, 0);
        ExerciseRecordsData.Exercise unavailable = data(builder).exercise(BENCH);
        assertNull(unavailable.progress.week());
        assertNull(unavailable.evidenceMet(unavailable.evidence(Set.of(1L))));

        ExerciseRecordsData.WeekGoal week = new ExerciseRecordsData.WeekGoal(0, 3, 0);
        ExerciseRecordsData.GoalProgress progress = new ExerciseRecordsData.GoalProgress(week,
                Map.of(MONDAY, new ExerciseRecordsData.GoalDay(Verdict.BELOW, Set.of())));
        ExerciseRecordsData.Exercise supplied = new ExerciseRecordsData(TODAY, builder.build(), Map.of(), Map.of(),
                Map.of(), Map.of(BENCH, progress), true).exercise(BENCH);
        assertEquals(week, supplied.progress.week());
        assertEquals(Long.valueOf(0), supplied.evidenceMet(supplied.evidence(Set.of(1L))));
        assertNull(supplied.evidenceMet(supplied.evidence(Set.of(1L, 2L))));
    }

    @Test public void reportDatesUseKoreanWithYearOnlyOutsideTheCurrentYear() {
        assertEquals("11월 29일", ExerciseRecordsDates.format(TODAY, TODAY));
        assertEquals("2025년 11월 29일", ExerciseRecordsDates.format(TODAY.minusYears(1), TODAY));
        LocalDate start = Period.FOUR.start(MONDAY, MONDAY);
        assertEquals("11월 2일 – 11월 29일",
                ExerciseRecordsDates.format(start, TODAY) + " – " + ExerciseRecordsDates.format(TODAY, TODAY));
    }

    @Test public void cardioUsesSessionsNotActiveDaysAndCountsConsecutiveCalendarWeeks() {
        DashboardAggregation.Builder builder = builder();
        for (int weeks : new int[]{0, 1, 2, 4}) builder.cardio(millis(MONDAY.minusWeeks(weeks)), 20);
        builder.cardio(millis(MONDAY) + 1, 10);
        builder.cardio(millis(MONDAY.plusDays(1)), 15);
        builder.goal(MONDAY, cardioGoal(25));
        ExerciseRecordsData records = new ExerciseRecordsData(TODAY, builder.build(), Map.of(),
                Map.of(MONDAY, new ExerciseRecordsData.CardioSessions(30, 2),
                        MONDAY.plusDays(1), new ExerciseRecordsData.CardioSessions(15, 1)), Map.of(), Map.of(), true);
        assertEquals(List.of(Category.cardio(null)), records.categories);
        ExerciseRecordsData.Cardio cardio = records.cardio(Category.cardio(null));
        assertEquals(45, cardio.total());
        assertEquals(15, cardio.average(), 0.001);
        assertEquals(3, cardio.streak());
        assertEquals(new ExerciseRecordsData.CardioDay(MONDAY, 30, 25), cardio.days().get(0));
        assertEquals(7, cardio.days().size());

        ExerciseRecordsData differentSnapshots = new ExerciseRecordsData(TODAY, builder.build(), Map.of(),
                Map.of(MONDAY, new ExerciseRecordsData.CardioSessions(20, 1),
                        MONDAY.plusDays(1), new ExerciseRecordsData.CardioSessions(15, 1)), Map.of(), Map.of(), true);
        assertNull(differentSnapshots.cardio(Category.cardio(null)).average());
        assertEquals(45, differentSnapshots.cardio(Category.cardio(null)).total());
    }

    private static ExerciseRecordsData weightRecords() {
        DashboardAggregation.Builder builder = builder();
        set(builder, 1, MONDAY.minusWeeks(14), BENCH, 90, 3, 0);
        set(builder, 2, MONDAY.minusWeeks(8), BENCH, 100, 6, 0);
        set(builder, 3, MONDAY.minusWeeks(4), BENCH, 80, 10, 0);
        set(builder, 4, MONDAY.minusWeeks(2), BENCH, 100, 5, 0);
        set(builder, 5, MONDAY, BENCH, 100, 8, 0);
        set(builder, 6, MONDAY.plusDays(1), BENCH, 90, 12, 2);
        DashboardAggregation.DailyGoal plan = new DashboardAggregation.DailyGoal("weight", BENCH,
                new BigDecimal("100"), 8, 3, 0);
        builder.goal(MONDAY, plan);
        builder.goal(MONDAY.plusDays(3), plan);
        ExerciseRecordsData.GoalProgress progress = new ExerciseRecordsData.GoalProgress(
                new ExerciseRecordsData.WeekGoal(1, 6, 16.7),
                Map.of(MONDAY, new ExerciseRecordsData.GoalDay(Verdict.PARTIAL, Set.of(5L))));
        return new ExerciseRecordsData(TODAY, builder.build(), Map.of(), Map.of(), Map.of(), Map.of(BENCH, progress),
                true);
    }

    private static ExerciseRecordsData data(DashboardAggregation.Builder builder) {
        return new ExerciseRecordsData(TODAY, builder.build(), Map.of(), Map.of(),
                Map.of(BENCH, ExerciseBodyPart.CHEST, "스쿼트", ExerciseBodyPart.LOWER), Map.of(), true);
    }

    private static DashboardAggregation.Builder builder() {
        return new DashboardAggregation.Builder(new DashboardDateRange(
                MONDAY.minusWeeks(20), MONDAY.plusWeeks(1), ZoneOffset.UTC));
    }

    private static void set(DashboardAggregation.Builder builder, long id, LocalDate day,
                            String name, int kg, int reps, int partial) {
        builder.set(id, millis(day) + id, name, BigDecimal.valueOf(kg), reps, partial);
    }

    private static long millis(LocalDate day) { return day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(); }

    private static DashboardAggregation.DailyGoal cardioGoal(int minutes) {
        return new DashboardAggregation.DailyGoal("cardio", "", null, 0, 0, minutes);
    }

    private static List<String> names(List<ExerciseRecordsData.Exercise> values) {
        return values.stream().map(exercise -> exercise.name).toList();
    }

    private static List<Long> ids(List<DashboardAggregation.SetPoint> values) {
        return values.stream().map(DashboardAggregation.SetPoint::id).toList();
    }
}
