package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DashboardAggregationTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final LocalDate MONDAY = LocalDate.of(2026, 6, 1);
    private static final String SQUAT = "스쿼트";

    @Test public void sharedDayWeekAndMonthMatchFeedbackAtMidnight() {
        LocalDate sunday = MONDAY.minusDays(1);
        assertEquals(MONDAY.minusWeeks(1), DashboardDateRange.week(sunday, SEOUL).start());
        assertEquals(MONDAY, DashboardDateRange.week(MONDAY.plusDays(6), SEOUL).start());
        for (LocalDate day : new LocalDate[]{sunday, MONDAY}) {
            assertShared(DashboardDateRange.day(day, SEOUL), day, FeedbackRepository.Unit.DAY);
            assertShared(DashboardDateRange.week(day, SEOUL), day, FeedbackRepository.Unit.WEEK);
            assertShared(DashboardDateRange.month(day, SEOUL), day, FeedbackRepository.Unit.MONTH);
        }
        long midnight = DashboardDateRange.day(MONDAY, SEOUL).from();
        DashboardDateRange range = new DashboardDateRange(sunday, MONDAY.plusDays(1), SEOUL);
        DashboardAggregation.Builder builder = new DashboardAggregation.Builder(range);
        builder.set(1, midnight - 1, SQUAT, BigDecimal.TEN, 5, 0);
        builder.set(2, midnight, SQUAT, BigDecimal.TEN, 6, 0);
        builder.cardio(midnight, 15);
        DashboardAggregation.Snapshot result = builder.build();
        assertEquals(sunday, result.sets().get(0).date());
        assertEquals(MONDAY, result.sets().get(1).date());
        assertEquals(0, result.days().get(sunday).cardioMinutes());
        assertEquals(15, result.days().get(MONDAY).cardioMinutes());
        assertEquals(DashboardDateRange.week(MONDAY, SEOUL).from(),
                DashboardDateRange.week(sunday, SEOUL).until());
        assertEquals(midnight, DashboardDateRange.month(sunday, SEOUL).until());
    }

    @Test public void sameInstantMovesWhenTheQueryZoneChanges() {
        long instant = Instant.parse("2026-05-31T15:00:00Z").toEpochMilli();
        DashboardAggregation.Builder seoul = new DashboardAggregation.Builder(DashboardDateRange.week(MONDAY, SEOUL));
        DashboardAggregation.Builder newYork = new DashboardAggregation.Builder(
                DashboardDateRange.week(MONDAY.minusDays(1), NEW_YORK));
        seoul.set(1, instant, SQUAT, BigDecimal.TEN, 5, 0);
        newYork.set(1, instant, SQUAT, BigDecimal.TEN, 5, 0);
        assertEquals(MONDAY, seoul.build().sets().get(0).date());
        assertEquals(MONDAY.minusDays(1), newYork.build().sets().get(0).date());
        DashboardDateRange dst = DashboardDateRange.day(LocalDate.of(2026, 3, 8), NEW_YORK);
        assertEquals(23 * 60 * 60 * 1000L, dst.until() - dst.from());
    }

    @Test public void volumeAndEstimateUseAllRepsAndRetainThePartialSet() {
        DashboardDateRange range = DashboardDateRange.day(MONDAY, SEOUL);
        DashboardAggregation.Builder builder = new DashboardAggregation.Builder(range);
        builder.set(41, range.from(), SQUAT, BigDecimal.valueOf(60), 15, 5);
        DashboardAggregation.SetPoint partial = builder.build().sets().get(0);
        assertEquals(41, partial.id());
        assertEquals(15, partial.totalReps());
        assertEquals(5, partial.partialReps());
        assertTrue(partial.hasPartialReps());
        assertEquals(0, partial.volume().compareTo(BigDecimal.valueOf(900)));
        assertEquals(0, partial.estimatedOneRepMax().compareTo(BigDecimal.valueOf(90)));
        builder.set(42, range.from(), SQUAT, BigDecimal.valueOf(75), 3, 0);
        DashboardAggregation.Snapshot snapshot = builder.build();
        assertFalse(snapshot.sets().get(1).hasPartialReps());
        DashboardAggregation.ExerciseTotals exercise = snapshot.days().get(MONDAY).exercises().get(SQUAT);
        assertEquals(2, exercise.sets());
        assertEquals(1, exercise.partialSets());
        assertEquals(0, exercise.volume().compareTo(BigDecimal.valueOf(1125)));
        assertEquals(0, exercise.maxKg().compareTo(BigDecimal.valueOf(75)));
        assertEquals(0, exercise.estimatedOneRepMax().compareTo(BigDecimal.valueOf(90)));
        assertEquals(exercise, snapshot.exercises().get(SQUAT));
    }

    private static void assertShared(DashboardDateRange dashboard, LocalDate day, FeedbackRepository.Unit unit) {
        FeedbackRepository.Range feedback = FeedbackRepository.Range.of(day, unit, SEOUL);
        assertEquals(feedback.start(), dashboard.start());
        assertEquals(feedback.end(), dashboard.end());
        assertEquals(feedback.from(), dashboard.from());
        assertEquals(feedback.until(), dashboard.until());
    }
}
