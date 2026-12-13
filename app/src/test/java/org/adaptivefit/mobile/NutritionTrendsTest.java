package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.adaptivefit.mobile.BodyProfileInput.Field;
import org.adaptivefit.mobile.CoachingStore.Profile;
import org.adaptivefit.mobile.CoachingStore.ProfileValue;
import org.adaptivefit.mobile.DailyEnergyExpenditure.Result;
import org.adaptivefit.mobile.DailyEnergyExpenditure.UnavailableReason;
import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.NutritionGoal.Purpose;
import org.adaptivefit.mobile.NutritionGoalStore.DayGoal;
import org.adaptivefit.mobile.NutritionGoalStore.Status;
import org.adaptivefit.mobile.NutritionTrends.Day;
import org.adaptivefit.mobile.NutritionTrends.Mean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class NutritionTrendsTest {
    private static final LocalDate MONDAY = LocalDate.of(2024, 2, 26);
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    @Test public void calendarPeriodsUseLocalBoundariesAndExcludeFutureDays() {
        LocalDate leapDay = MONDAY.plusDays(3);
        assertEquals(new DashboardDateRange(MONDAY, leapDay.plusDays(1), ZONE),
                NutritionTrends.period(leapDay, leapDay, ZONE, false));
        assertEquals(new DashboardDateRange(leapDay.withDayOfMonth(1), leapDay.plusDays(1), ZONE),
                NutritionTrends.period(leapDay.plusMonths(2), leapDay, ZONE, true));
        LocalDate march = leapDay.plusDays(1);
        assertEquals(new DashboardDateRange(march, march.plusMonths(1), ZONE),
                NutritionTrends.period(march.plusDays(10), march.plusMonths(1), ZONE, true));
        assertEquals(new DashboardDateRange(MONDAY, MONDAY.plusWeeks(1), ZONE),
                NutritionTrends.period(leapDay, MONDAY.plusWeeks(1), ZONE, false));
    }

    @Test public void averagesThreeOfSevenDaysAndKeepsZeroPartialAndMissingDistinct() {
        var week = NutritionTrends.summarize(List.of(
                read(0, true, known("1000", "0", "40"), "2000", active(0, "2000", "100")),
                read(1, true, known("0", "120", null), "2700", active(1, "1000", null)),
                read(2, true, known("2000", "200", "90"), null, goal(2, Status.ABSENT)),
                read(3, false, null, "2300", goal(3, Status.ABSENT)),
                read(4, false, known("9000", "900", "900"), null, goal(4, Status.ABSENT)),
                read(5, false, null, null, goal(5, Status.ABSENT)),
                new Day(null, unavailable(MONDAY.plusDays(6), UnavailableReason.BODY_UNREADABLE),
                        goal(6, Status.UNREADABLE))), null);

        var calories = week.intake().get(Nutrient.CALORIES);
        assertMean("1000", 3, calories.average());
        assertEquals(2, calories.unlogged());
        assertEquals(1, calories.incomplete());
        assertEquals(0, calories.missing());
        assertEquals(1, calories.unreadable());
        assertMean("106.67", 3, week.intake().get(Nutrient.CARBOHYDRATE).average());
        assertMean("65", 2, week.intake().get(Nutrient.PROTEIN).average());
        assertEquals(1, week.intake().get(Nutrient.PROTEIN).missing());
        assertMean(null, 0, week.intake().get(Nutrient.FAT).average());

        var energy = week.energy();
        assertMean("2333.33", 3, energy.expenditure());
        assertEquals(3, energy.unavailable());
        assertEquals(1, energy.unreadable());
        assertMean("-1850", 2, energy.difference());
        assertEquals(1, energy.pairedUnavailable());
        assertEquals(0, energy.pairedUnreadable());

        var goal = calories.goal();
        assertMean("500", 2, goal.actual());
        assertMean("1500", 2, goal.target());
        assertMean("-1000", 2, goal.difference());
        assertEquals(1, goal.noTarget());
        var carbGoal = week.intake().get(Nutrient.CARBOHYDRATE).goal();
        assertMean("0", 1, carbGoal.actual());
        assertMean("-100", 1, carbGoal.difference());
        assertEquals(2, carbGoal.noTarget());
    }

    @Test public void pairedReadsRejectPartialNutrientsAndDistinguishReadFailuresFromAbsentTargets() {
        LocalDate first = MONDAY;
        var completePartial = intake(first, true, List.of(known("500", "20", "50"), known(null, "40", "20")));
        var zero = intake(first.plusDays(1), true, List.of(known("0", "0", "0")));
        var trends = NutritionTrends.summarize(List.of(
                new Day(completePartial, estimate(first, "2200"), active(0, "2000", "60")),
                new Day(zero, unavailable(first.plusDays(1), UnavailableReason.SETTINGS_UNREADABLE),
                        goal(1, Status.UNREADABLE))), null);
        var calories = trends.intake().get(Nutrient.CALORIES);
        assertEquals(1, calories.missing());
        assertMean("0", 1, calories.average());
        assertMean(null, 0, calories.goal().difference());
        assertEquals(1, calories.goal().unreadable());
        assertEquals(0, calories.goal().noTarget());
        assertMean(null, 0, trends.energy().difference());
        assertEquals(1, trends.energy().pairedUnreadable());
        assertMean("0", 1, trends.intake().get(Nutrient.CARBOHYDRATE).goal().difference());
    }

    @Test public void weightUsesFirstAndLastDatedMeasurementsWithinPeriod() {
        var measurements = new TreeMap<LocalDate, Map<Field, ProfileValue>>();
        measurements.put(MONDAY.minusDays(1), Map.of(Field.WEIGHT, new ProfileValue(decimal("80"), false)));
        measurements.put(MONDAY, Map.of(Field.WEIGHT, new ProfileValue(decimal("76.2"), false)));
        measurements.put(MONDAY.plusDays(2), Map.of(Field.WEIGHT, new ProfileValue(null, true)));
        measurements.put(MONDAY.plusDays(3), Map.of(Field.WEIGHT, new ProfileValue(decimal("75.6"), false)));
        measurements.put(MONDAY.plusWeeks(1), Map.of(Field.WEIGHT, new ProfileValue(decimal("95"), false)));
        var profile = new Profile(null, false, false, Map.of(), measurements);

        var week = DashboardDateRange.week(MONDAY, ZONE);
        var weight = NutritionTrends.weight(week, profile);
        assertEquals(2, weight.days());
        assertEquals(1, weight.unreadable());
        assertEquals(MONDAY, weight.first().day());
        assertEquals(MONDAY.plusDays(3), weight.last().day());
        assertEquals(decimal("-0.6"), weight.difference());
        assertNull(NutritionTrends.weight(DashboardDateRange.day(MONDAY, ZONE), profile).difference());
        assertEquals(0, NutritionTrends.weight(DashboardDateRange.day(MONDAY.plusDays(1), ZONE), profile).days());
        assertTrue(NutritionTrends.weight(week, null).historyUnreadable());
    }

    private static Day read(int day, boolean complete, MealLog.Food food, String kcal, DayGoal goal) {
        LocalDate date = MONDAY.plusDays(day);
        List<MealLog.Food> foods = food == null ? List.of() : List.of(food);
        Result expenditure = kcal == null ? unavailable(date, UnavailableReason.WEIGHT_MISSING) : estimate(date, kcal);
        return new Day(intake(date, complete, foods), expenditure, goal);
    }

    private static MealIntake intake(LocalDate day, boolean complete, List<MealLog.Food> foods) {
        var meals = foods.isEmpty() ? List.<MealLog.Meal>of()
                : List.of(new MealLog.Meal(1, new MealLog.Entry(day, MealLog.Slot.LUNCH, foods), ZONE, Instant.EPOCH));
        return MealIntake.from(new MealLog.Day(day, 1, meals,
                complete ? DayCompletion.COMPLETE : DayCompletion.UNASSESSED));
    }

    private static MealLog.Food known(String calories, String carb, String protein) {
        return new MealLog.FoodInput("fixture", "1", "g", null).withManualNutrition(new MealLog.Nutrients(
                decimal(calories), decimal(carb), decimal(protein), null, null, null, null, null, null));
    }

    private static DayGoal active(int day, String calories, String carb) {
        LocalDate date = MONDAY.plusDays(day);
        var goal = new NutritionGoal(Purpose.MAINTENANCE, decimal(calories), decimal(carb), null, null);
        return new DayGoal(date, Status.ACTIVE, date, goal);
    }

    private static DayGoal goal(int day, Status status) {
        return new DayGoal(MONDAY.plusDays(day), status, null, null);
    }

    private static Result estimate(LocalDate date, String kcal) {
        return new Result(date, date, date, decimal("175"), decimal(kcal), decimal(kcal), null);
    }

    private static Result unavailable(LocalDate date, UnavailableReason reason) {
        return new Result(date, null, null, null, null, null, reason);
    }

    private static BigDecimal decimal(String value) { return value == null ? null : new BigDecimal(value); }

    private static void assertMean(String value, int days, Mean mean) {
        assertEquals(days, mean.days());
        if (value == null) assertNull(mean.value());
        else assertEquals(0, decimal(value).compareTo(mean.value()));
    }
}
