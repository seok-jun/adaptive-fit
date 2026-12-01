package org.adaptivefit.mobile;

import java.time.LocalDate;

import org.junit.Test;

import static org.adaptivefit.mobile.AbilityEntry.Metric.DISTANCE;
import static org.adaptivefit.mobile.AbilityEntry.Metric.MAXIMUM;
import static org.adaptivefit.mobile.AbilityEntry.Metric.TIME;
import static org.adaptivefit.mobile.AbilityEntry.Metric.WORKING;
import org.adaptivefit.mobile.AbilityEntry.Problem;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class AbilityEntryTest {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 30);
    private static final String EXERCISE = "합성 종목";

    @Test public void workingWeightAndRepetitionsArePairedWithTheSubjectAndDate() {
        assertEquals(new AbilityEntry(WORKING, EXERCISE, "42.5", 8, DATE),
                parse(WORKING, "42.50", "8"));
    }

    @Test public void zeroWeightAndBothRepetitionEndpointsAreValid() {
        assertEquals(new AbilityEntry(WORKING, EXERCISE, "0", 1, DATE), parse(WORKING, "0", "1"));
        assertEquals(Integer.valueOf(100), parse(WORKING, "50", "100").repetitions());
    }

    @Test public void maximumAcceptsZeroAndFractionalWeightWithoutRepetitions() {
        assertEquals("0", parse(MAXIMUM, "0.0", "").value());
        assertEquals("0.5", parse(MAXIMUM, ".50", "").value());
        assertEquals("125.25", parse(MAXIMUM, "125.2500", "8").value());
        assertNull(parse(MAXIMUM, "125", "8").repetitions());
    }

    @Test public void weightsRejectEmptyNegativeExponentSpecialAndMalformedNumbers() {
        for (String input : new String[]{"", " ", "-0.01", "-0", "1e2", "NaN", "Infinity", "12 kg",
                "+1", "1.", ".", "1,2.3", "1 2"}) {
            assertInvalid(WORKING, input, "8", Problem.WEIGHT);
            assertInvalid(MAXIMUM, input, "", Problem.WEIGHT);
        }
    }

    @Test public void decimalsCountTheSameDigitsWithOrWithoutTheOptionalZero() {
        String boundary = "0.1234567890123456789012345678912";
        assertEquals(33, boundary.length());
        assertEquals(boundary, parse(MAXIMUM, boundary, "").value());
        assertEquals(boundary, parse(MAXIMUM, boundary.substring(1), "").value());
        assertEquals(boundary, parse(DISTANCE, boundary, "").value());
        assertInvalid(MAXIMUM, boundary + "1", "", Problem.WEIGHT);
        assertInvalid(MAXIMUM, boundary.substring(1) + "1", "", Problem.WEIGHT);
        assertInvalid(DISTANCE, boundary + "1", "", Problem.DISTANCE);
        assertInvalid(MAXIMUM, "1".repeat(33), "", Problem.WEIGHT);
    }

    @Test public void onlyRepetitionsCanChangeWhenEditingTheLongestWorkingFraction() {
        String input = "." + "1".repeat(31);
        AbilityEntry saved = parse(WORKING, input, "8");
        assertEquals("0" + input, saved.value());
        assertEquals(new AbilityEntry(WORKING, EXERCISE, saved.value(), 9, DATE),
                parse(WORKING, saved.value(), "9"));
    }

    @Test public void repetitionsRejectMissingFractionalNonPositiveAndOutOfRangeValues() {
        for (String input : new String[]{"", "1.0", "1,5", "-1", "0", "101", "4294967297", "1000000000000"}) {
            assertInvalid(WORKING, "20", input, Problem.REPETITIONS);
        }
    }

    @Test public void timeAcceptsPositiveIntEndpointsSeparatelyFromDistance() {
        assertEquals("1", parse(TIME, "1", "").value());
        assertEquals("2147483647", parse(TIME, "2147483647", "").value());
        assertNull(parse(TIME, "25", "3").repetitions());
    }

    @Test public void timeRejectsMissingFractionalNonPositiveAndOutOfRangeValues() {
        for (String input : new String[]{"", "0", "-1", "1.1", "1e2", "2147483648", "999999999999999999999"}) {
            assertInvalid(TIME, input, "", Problem.TIME);
        }
    }

    @Test public void distanceAcceptsSmallPositiveValuesAndRejectsZeroOrMissingWhenEditingDistance() {
        assertEquals("0.001", parse(DISTANCE, "0.0010", "").value());
        assertEquals("5", parse(DISTANCE, "5", "").value());
        for (String input : new String[]{"", "0", "0.0", "-1", "1e2", "1 km"}) {
            assertInvalid(DISTANCE, input, "", Problem.DISTANCE);
        }
    }

    @Test public void decimalAndIntegerInputsAcceptLocalizedDigitsAndSeparators() {
        assertEquals("42.5", parse(MAXIMUM, " ４２,５ ", "").value());
        assertEquals("2.5", parse(DISTANCE, "٢٫٥", "").value());
        assertEquals("25", parse(TIME, "٢٥", "").value());
    }

    @Test public void koreanDateUsesTheReferenceYearIndependentlyOfDeviceLocale() {
        assertEquals("11월 29일", ExerciseRecordsDates.format(DATE.minusDays(1), DATE));
        assertEquals("2025년 11월 29일", ExerciseRecordsDates.format(DATE.minusYears(1).minusDays(1), DATE));
    }

    private static AbilityEntry parse(AbilityEntry.Metric metric, String first, String second) {
        String subject = metric == TIME || metric == DISTANCE ? "common" : EXERCISE;
        return AbilityEntry.parse(metric, subject, first, second, DATE);
    }

    private static void assertInvalid(AbilityEntry.Metric metric, String first, String second, Problem expected) {
        assertEquals(expected, assertThrows(AbilityEntry.InvalidInput.class,
                () -> parse(metric, first, second)).problem);
    }
}
