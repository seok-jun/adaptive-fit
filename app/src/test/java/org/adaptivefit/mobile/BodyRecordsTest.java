package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.adaptivefit.mobile.BodyRecords.Period.DAYS_30;
import static org.adaptivefit.mobile.BodyRecords.Period.DAYS_90;
import static org.adaptivefit.mobile.BodyRecords.Period.YEAR;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BodyRecordsTest {
    private static final LocalDate TODAY = LocalDate.of(2024, 11, 29);

    @Test public void periodBoundsAreInclusiveAndLeapYearIsCalendarBased() {
        Map<LocalDate, BigDecimal> weights = Map.of(
                TODAY.minusYears(1), kg("80"),
                TODAY.minusYears(1).plusDays(1), kg("79"),
                TODAY.minusDays(90), kg("78"),
                TODAY.minusDays(89), kg("77"),
                TODAY.minusDays(30), kg("76"),
                TODAY.minusDays(29), kg("75"),
                TODAY, kg("74"),
                TODAY.plusDays(1), kg("73"));
        BodyRecords records = records(weights);
        assertEquals(TODAY.minusDays(29), records.weight(DAYS_30).first());
        assertEquals(List.of(kg("75"), kg("74")), values(records.weight(DAYS_30)));
        assertEquals(TODAY.minusDays(89), records.weight(DAYS_90).first());
        assertEquals(List.of(kg("77"), kg("76"), kg("75"), kg("74")), values(records.weight(DAYS_90)));
        assertEquals(LocalDate.of(2023, 11, 30), records.weight(YEAR).first());
        assertEquals(366, records.weight(YEAR).last().toEpochDay() - records.weight(YEAR).first().toEpochDay() + 1);
        assertEquals(List.of(kg("79"), kg("78"), kg("77"), kg("76"), kg("75"), kg("74")),
                values(records.weight(YEAR)));
        assertEquals(LocalDate.of(2023, 3, 1), YEAR.first(LocalDate.of(2024, 2, 29)));
        assertEquals(TODAY, records.latest().getKey());
        assertEquals(kg("74"), records.latest().getValue());
    }

    @Test public void trailingSevenCalendarDaysUseTwoOrMoreMeasurementsAndKeepGaps() {
        Map<LocalDate, BigDecimal> weights = Map.of(
                TODAY.minusDays(10), kg("90"),
                TODAY.minusDays(9), kg("88"),
                TODAY.minusDays(4), kg("74"),
                TODAY.minusDays(3), kg("72"),
                TODAY.minusDays(2), kg("70"),
                TODAY, kg("68"));
        List<BodyRecords.Point> points = records(weights).weight(DAYS_30).points();
        assertNull(points.get(0).average());
        decimal("89", points.get(1).average());
        decimal("84", points.get(2).average());
        decimal("78", points.get(3).average());
        decimal("72", points.get(4).average());
        decimal("71", points.get(5).average());
        assertFalse(points.get(0).follows(null));
        assertTrue(points.get(1).follows(points.get(0)));
        assertFalse(points.get(2).follows(points.get(1)));
        assertTrue(points.get(3).follows(points.get(2)));
        assertTrue(points.get(4).follows(points.get(3)));
        assertFalse(points.get(5).follows(points.get(4)));
        BodyRecords sparse = records(Map.of(TODAY.minusDays(7), kg("88"), TODAY, kg("70")));
        assertNull(sparse.weight(DAYS_30).points().get(1).average());
    }

    @Test public void firstVisibleDayHasSixDaysOfAverageHistory() {
        var first = DAYS_30.first(TODAY);
        var data = records(Map.of(first.minusDays(7), kg("90"), first.minusDays(6), kg("80"), first, kg("70")));
        assertEquals(List.of(kg("70")), values(data.weight(DAYS_30)));
        decimal("75", data.weight(DAYS_30).points().get(0).average());
        decimal("75", data.weight(DAYS_90).points().get(2).average());
        assertNull(data.monthlyChange());
    }

    @Test public void firstVisibleAverageKeepsFullPrecisionForChartCoordinates() {
        BodyRecords data = records(Map.of(TODAY.minusDays(33), kg("74"),
                TODAY.minusDays(30), kg("74"), TODAY.minusDays(27), kg("73")));
        BodyRecords.Point first = data.weight(DAYS_30).points().get(0);
        assertEquals(TODAY.minusDays(27), first.date());
        assertEquals(kg("221").divide(kg("3"), MathContext.DECIMAL64), first.average());
    }

    @Test public void latestCanPredateAllChartsAndEmptyOptionalsStayAbsent() {
        LocalDate old = TODAY.minusYears(2);
        BodyRecords data = records(Map.of(old, kg("74.20")));
        assertEquals(old, data.latest().getKey());
        decimal("74.2", data.latest().getValue());
        assertTrue(data.weight(YEAR).points().isEmpty());
        assertTrue(data.fat(YEAR).points().isEmpty());
        assertTrue(data.muscle(YEAR).points().isEmpty());
        assertNull(data.height());
        assertNull(data.goal());
        assertNull(data.latestFat());
        assertNull(data.latestMuscle());
        assertNull(data.remaining());
        assertNull(data.bmi());
        assertNull(data.monthlyChange());
        assertNull(data.weight(YEAR).goal());
        assertNull(records(Map.of()).latest());
    }

    @Test public void optionalSourceFeedsChipsGoalLineAndPeriodSpecificTrends() {
        BodyRecords.OptionalSource source = last -> {
            assertEquals(TODAY, last);
            return new BodyRecords.Extras(kg("175"), kg("72.0"),
                    Map.of(TODAY.minusDays(31), kg("24.1"), TODAY, kg("23.0")),
                    Map.of(TODAY.minusDays(31), kg("35.6")));
        };
        var data = new BodyRecords(TODAY,
                Map.of(TODAY.minusDays(29), kg("76.1"), TODAY, kg("74.2")), source);
        decimal("175", data.height());
        decimal("72", data.goal());
        decimal("72", data.weight(DAYS_30).goal());
        decimal("72", data.weight(YEAR).goal());
        decimal("-2.2", data.remaining());
        decimal("-1.9", data.monthlyChange());
        assertEquals(24.22857, data.bmi().doubleValue(), 0.00001);
        decimal("23", data.latestFat());
        decimal("35.6", data.latestMuscle());
        assertEquals(1, data.fat(DAYS_30).points().size());
        assertEquals(2, data.fat(DAYS_90).points().size());
        assertTrue(data.muscle(DAYS_30).points().isEmpty());
        assertEquals(1, data.muscle(DAYS_90).points().size());
        assertNull(data.fat(DAYS_30).points().get(0).average());
        assertNull(data.fat(DAYS_30).goal());
        var noWeight = new BodyRecords(TODAY, Map.of(), source);
        assertNull(noWeight.bmi());
        assertNull(noWeight.remaining());
        assertTrue(noWeight.weight(DAYS_30).points().isEmpty());
        decimal("2", new BodyRecords(TODAY, Map.of(TODAY, kg("70")), source).remaining());
        decimal("0", new BodyRecords(TODAY, Map.of(TODAY, kg("72")), source).remaining());
        assertNull(new BodyRecords(TODAY, Map.of(TODAY, kg("72")),
                last -> new BodyRecords.Extras(kg("0"), null, Map.of(), Map.of())).bmi());
    }

    @Test public void monthlyChangeUsesVisibleBoundsAndKeepsZeroAndGain() {
        var data = records(Map.of(TODAY.minusDays(30), kg("50"), TODAY.minusDays(29), kg("74"),
                TODAY.minusDays(1), kg("73"), TODAY, kg("74")));
        decimal("0", data.monthlyChange());
        decimal("1.2", records(Map.of(TODAY.minusDays(29), kg("73"), TODAY, kg("74.2"))).monthlyChange());
    }

    @Test public void displayUsesKoreanDatesAndPreservesStoredDecimalPrecision() {
        assertEquals("11월 29일", ExerciseRecordsDates.format(TODAY, TODAY));
        assertEquals("2023년 11월 29일", ExerciseRecordsDates.format(TODAY.minusYears(1), TODAY));
        assertEquals("72.0", BodyRecords.formatNumber(kg("72")));
        assertEquals("74.235", BodyRecords.formatNumber(kg("74.23500")));
    }

    private static List<BigDecimal> values(BodyRecords.Trend trend) {
        return trend.points().stream().map(BodyRecords.Point::value).toList();
    }

    private static BodyRecords records(Map<LocalDate, BigDecimal> weights) {
        return new BodyRecords(TODAY, weights, last -> BodyRecords.Extras.EMPTY);
    }

    private static BigDecimal kg(String value) { return new BigDecimal(value); }

    private static void decimal(String expected, BigDecimal actual) {
        assertEquals(0, kg(expected).compareTo(actual));
    }
}
