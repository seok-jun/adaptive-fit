package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.DailyEnergyExpenditure.UnavailableReason;
import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.NutritionCoaching.Cue;
import org.adaptivefit.mobile.NutritionCoaching.Day;
import org.adaptivefit.mobile.NutritionCoaching.MealStatus;
import org.adaptivefit.mobile.NutritionGoalStore.DayGoal;
import org.adaptivefit.mobile.NutritionGoalStore.Status;

import static org.junit.Assert.*;

public final class NutritionCoachingTest {
    private static final LocalDate TODAY = LocalDate.of(2024, 3, 3);
    private static final DayGoal ABSENT = new DayGoal(TODAY, Status.ABSENT, null, null);
    private static final Nutrient CALORIES = Nutrient.CALORIES;

    @Test public void goalUsesOnlyCompleteConfiguredNutrientsAndKeepsConfirmedZero() {
        var target = new NutritionGoal(NutritionGoal.Purpose.WEIGHT_LOSS, decimal("1300"), decimal("90"),
                decimal("70"), decimal("40"));
        var goal = new DayGoal(TODAY, Status.ACTIVE, TODAY.minusDays(4), target);
        var intake = new MealIntake(TODAY, DayCompletion.COMPLETE, Map.of(
                CALORIES, total("1300.004", 2, 2), Nutrient.CARBOHYDRATE, total("0", 2, 2),
                Nutrient.PROTEIN, total("60", 1, 2), Nutrient.FAT, total(null, 0, 2)));
        // An inapplicable estimate does not affect the goal path or qualify for a different cue.
        Day day = new Day(TODAY, 8, intake, unavailable(TODAY, UnavailableReason.NOT_APPLICABLE));
        var report = NutritionCoaching.evaluate(goal, List.of(day));
        assertEquals(TODAY.minusDays(4), report.goal().effectiveDay());
        assertEquals(TODAY, report.summary().startDate());
        assertEquals(1, report.summary().completedDays());
        assertEquals(Map.of(CALORIES, decimal("1300.00"), Nutrient.CARBOHYDRATE, decimal("0.00")),
                report.summary().totals());
        assertEquals(decimal("-90.00"), report.summary().goalDeltas().get(Nutrient.CARBOHYDRATE));
        assertEquals(MealStatus.PARTIAL, day.status(Nutrient.PROTEIN));
        assertEquals(MealStatus.UNKNOWN, day.status(Nutrient.FAT));
        assertEquals(Cue.REVIEW_GOAL, report.summary().cue());

        assertNull(NutritionCoaching.evaluate(goal,
                List.of(day(TODAY, "1300", DayCompletion.UNASSESSED, null))).summary());
        assertNull(NutritionCoaching.evaluate(goal,
                List.of(day(TODAY, null, DayCompletion.UNASSESSED, null))).summary());
    }

    @Test public void unreadableGoalDoesNotSwitchToSevenDayRecommendation() {
        var unreadable = new DayGoal(TODAY, Status.UNREADABLE, null, null);
        var report = NutritionCoaching.evaluate(unreadable, paired(3));
        assertNull(report.week());
        assertNull(report.summary());
    }

    @Test public void lastSevenDaysOnlyCountCompleteSameDatePairs() {
        assertNull(NutritionCoaching.evaluate(ABSENT, paired(2)).summary());
        var rows = new java.util.ArrayList<>(paired(3));
        rows.add(day(TODAY.minusDays(3), "3500", DayCompletion.COMPLETE, energy(TODAY.minusDays(2))));
        rows.add(day(TODAY.minusDays(4), "0", DayCompletion.COMPLETE,
                unavailable(TODAY.minusDays(4), UnavailableReason.WEIGHT_MISSING)));
        rows.add(day(TODAY.minusDays(5), "5500", DayCompletion.UNASSESSED, energy(TODAY.minusDays(5))));
        rows.add(day(TODAY.minusDays(6), null, DayCompletion.UNASSESSED, null));
        rows.add(day(TODAY.minusDays(7), "7000", DayCompletion.COMPLETE, energy(TODAY.minusDays(7))));
        var report = NutritionCoaching.evaluate(ABSENT, rows);
        assertEquals(TODAY.minusDays(6), report.summary().startDate());
        assertEquals(TODAY, report.summary().endDate());
        assertEquals(3, report.summary().completedDays());
        assertEquals(decimal("2400.00"), report.summary().totals().get(CALORIES));
        assertEquals(decimal("800.00"), report.week().averageIntake());
        assertEquals(decimal("2300.00"), report.week().averageEnergy());
        assertTrue(report.summary().goalDeltas().isEmpty());
        assertNull(NutritionCoaching.difference(rows.get(3)));
        assertEquals(MealStatus.UNRECORDED, rows.get(6).status(CALORIES));
        assertEquals(Cue.REVIEW_WEEK, report.summary().cue());
        assertEquals(Cue.REVIEW_ROUTINE, NutritionCoaching.evaluate(ABSENT, paired(7)).summary().cue());
    }

    @Test public void readErrorsBlockSharingEvenWhenThreeGoodPairsRemain() {
        LocalDate fourth = TODAY.minusDays(3);
        for (var reason : List.of(UnavailableReason.SETTINGS_UNREADABLE, UnavailableReason.BODY_UNREADABLE,
                UnavailableReason.NOT_APPLICABLE, UnavailableReason.AGE_MISSING)) {
            var rows = new java.util.ArrayList<>(paired(3));
            rows.add(day(fourth, "430", DayCompletion.COMPLETE, unavailable(fourth, reason)));
            var report = NutritionCoaching.evaluate(ABSENT, rows);
            assertEquals(3, report.week().pairedDays());
            assertEquals(reason, report.days().get(3).energy().unavailableReason());
            if (rows.get(3).energyReadError()) assertNull(report.summary());
            else assertNotNull(report.summary());
        }
        var rows = new java.util.ArrayList<>(paired(3));
        rows.add(new Day(fourth, -1, null, null));
        assertNull(NutritionCoaching.evaluate(ABSENT, rows).summary());
    }

    @Test public void replyRequiresTheExactCueAndBothActualEvidenceTypes() {
        var target = new NutritionGoal(NutritionGoal.Purpose.FITNESS, decimal("1200"), null, null, null);
        var goal = new DayGoal(TODAY, Status.ACTIVE, TODAY, target);
        var goalRoutine = NutritionCoaching.evaluate(goal,
                List.of(day(TODAY, "1200", DayCompletion.COMPLETE, null))).summary();
        var goalDifference = NutritionCoaching.evaluate(goal,
                List.of(day(TODAY, "600", DayCompletion.COMPLETE, null))).summary();
        String workout = "set:12";
        var ordinary = new DailyCoach.Request("test", "운동", "free question", CoachingStore.MAINTAIN, TODAY,
                ZoneId.of("Asia/Seoul"), null, null, List.of(new DailyCoach.Evidence(workout, "actual")));
        var refs = List.of(workout, NutritionCoaching.REF);
        for (var summary : List.of(goalRoutine, goalDifference, NutritionCoaching.evaluate(ABSENT, paired(3)).summary(),
                NutritionCoaching.evaluate(ABSENT, paired(7)).summary())) {
            var request = ordinary.withNutrition(summary);
            assertEquals(NutritionCoaching.QUESTION, request.question());
            for (Cue cue : Cue.values()) {
                assertEquals(cue == summary.cue(),
                        new DailyCoach.Response("test", null, refs, null, cue).valid(request));
            }
            assertFalse(new DailyCoach.Response("test", "저녁을 거르세요.", refs, null, summary.cue()).valid(request));
            assertFalse(new DailyCoach.Response("test", null, List.of(workout), null, summary.cue()).valid(request));
            assertFalse(new DailyCoach.Response("test", null, List.of(NutritionCoaching.REF),
                    null, summary.cue()).valid(request));
            assertFalse(new DailyCoach.Response("test", null, List.of(NutritionCoaching.REF, "unknown"),
                    null, summary.cue()).valid(request));
            assertFalse(new DailyCoach.Response("other", null, refs, null, summary.cue()).valid(request));
        }
        assertTrue(new DailyCoach.Response("test", "운동 피드백", List.of(workout), null).valid(ordinary));
    }

    private static List<Day> paired(int count) {
        return java.util.stream.IntStream.range(0, count).mapToObj(offset -> {
            LocalDate day = TODAY.minusDays(offset);
            return day(day, offset == 0 ? "0" : "1200.0035", DayCompletion.COMPLETE, energy(day));
        }).toList();
    }

    private static Day day(LocalDate date, String kcal, DayCompletion completion, Result estimate) {
        return new Day(date, 8, new MealIntake(date, completion,
                Map.of(CALORIES, total(kcal, kcal == null ? 0 : 1, kcal == null ? 0 : 1))), estimate);
    }

    private static MealIntake.Total total(String value, int known, int count) {
        return new MealIntake.Total(value == null ? null : decimal(value), known, count);
    }

    private static Result energy(LocalDate day) {
        return new Result(day, day, day, null, decimal("2300.3"), decimal("2300"), null);
    }

    private static Result unavailable(LocalDate day, UnavailableReason reason) {
        return new Result(day, null, null, null, null, null, reason);
    }

    private static BigDecimal decimal(String value) { return new BigDecimal(value); }
}
