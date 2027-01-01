package org.adaptivefit.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.adaptivefit.mobile.EnergyEstimateSettingsStore.SaveResult.SAVED;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel.INACTIVE;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup.MALE;
import static org.adaptivefit.mobile.TabsMyPageFlowTest.require;

final class EnergyComparisonFlowTest {
    private final TabsMyPageFlowTest runner;
    private final Context app;
    private final LocalDate today = LocalDate.now();
    private final ZoneId zone = ZoneId.systemDefault();

    EnergyComparisonFlowTest(TabsMyPageFlowTest runner, Context app) {
        this.runner = runner;
        this.app = app;
    }

    void run() throws Exception {
        for (String database : List.of(MealStore.DATABASE_NAME, EnergyEstimateSettingsStore.DATABASE,
                "coaching.db", "workouts.db")) {
            require(!app.getDatabasePath(database).exists(), "fresh synthetic target required");
        }

        LocalDate yesterday = today.minusDays(1);
        LocalDate measurement = yesterday.minusDays(1);
        settings(yesterday, 31);
        settings(today, 30);
        try (CoachingStore profile = new CoachingStore(app);
             WorkoutStore workouts = new WorkoutStore(app);
             MealStore meals = new MealStore(app)) {
            profile.saveProfileScalar(BodyProfileInput.Field.HEIGHT, new BigDecimal("175"));
            profile.saveWeight(measurement, new BigDecimal("76.9"));
            profile.saveWeight(today, new BigDecimal("76.9"));
            profile.saveWeight(today.plusDays(1), new BigDecimal("104"));

            long noon = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
            var workoutDb = workouts.getWritableDatabase();
            workoutDb.execSQL("INSERT INTO exercise(name, weight, goal) VALUES ('스쿼트','20',10)");
            workoutDb.execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at) VALUES ('스쿼트','20',10,0,?)",
                    new Object[]{noon});
            workoutDb.execSQL("INSERT INTO workout_session(kind,request_key,ended_at,cardio_minutes) VALUES ('cardio',?,?,?)",
                    new Object[]{"energy-comparison-fixture", noon, 20});

            long historical = meals.create(0, entry(yesterday, "2190", true), zone, Instant.now());
            require(historical != 0 && meals.markComplete(1, yesterday) == 2, "historical partial day saved");

            runner.startActivitySync(new Intent(app, DashboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            DashboardActivity home = runner.screen(DashboardActivity.class);
            contains(home, R.id.energy_balance_estimate, "오늘 하루 총소모 추정 2650 kcal");
            contains(home, R.id.energy_balance_intake, "미기록");
            absent(home, R.id.energy_balance_difference);
            contains(home, R.id.energy_balance_workout, "저장한 세트 1개 · 완료한 유산소 20분");

            runner.runOnMainSync(() -> HomeFolds.open(home));
            click(home, R.id.home_energy_meal);
            MealActivity meal = runner.screen(MealActivity.class);
            contains(meal, R.id.meal_list_date, MealActivity.dayLabel(today));
            contains(meal, R.id.energy_balance_estimate, "오늘 하루 총소모 추정 2650 kcal");
            click(meal, R.id.meal_previous);
            contains(meal, R.id.meal_list_date, MealActivity.dayLabel(yesterday));
            contains(meal, R.id.energy_balance_estimate, "하루 총소모 추정 2639 kcal");
            contains(meal, R.id.energy_balance_basis, "설정 적용일 " + yesterday);
            contains(meal, R.id.energy_balance_basis, "체중 측정일 " + measurement);
            contains(meal, R.id.energy_balance_basis, "키 175.0 cm (현재 프로필)");
            contains(meal, R.id.meal_day_totals, "열량 2190 kcal · 부분 합계");
            absent(meal, R.id.energy_balance_difference);

            click(meal, R.id.meal_previous);
            contains(meal, R.id.meal_list_date, MealActivity.dayLabel(measurement));
            contains(meal, R.id.energy_balance_estimate, "하루 총소모 추정 불가");
            absent(meal, R.id.energy_balance_difference);

            long id = meals.create(2, entry(today, "2200", false), zone, Instant.now());
            click(meal, R.id.tab_home);
            runner.screen(DashboardActivity.class);
            contains(home, R.id.energy_balance_intake, "오늘 지금까지 기록한 섭취 2200 kcal");
            absent(home, R.id.energy_balance_difference);

            runner.runOnMainSync(() -> HomeFolds.open(home));
            click(home, R.id.home_energy_meal);
            runner.screen(MealActivity.class);
            contains(meal, R.id.meal_list_date, MealActivity.dayLabel(today));
            contains(meal, R.id.meal_day_totals, "열량 2200 kcal");
            click(meal, R.id.meal_mark_complete);
            contains(meal, R.id.energy_balance_difference, "섭취 − 추정 소모 −450 kcal");

            click(meal, R.id.tab_home);
            runner.screen(DashboardActivity.class);
            contains(home, R.id.energy_balance_intake, "완료한 섭취 2200 kcal");
            contains(home, R.id.energy_balance_difference, "섭취 − 추정 소모 −450 kcal");

            meals.update(meals.day(today).revision(), id, entry(today, "2300", false));
            runner.runOnMainSync(() -> HomeFolds.open(home));
            click(home, R.id.home_energy_meal);
            runner.screen(MealActivity.class);
            contains(meal, R.id.meal_day_totals, "열량 2300 kcal");
            absent(meal, R.id.energy_balance_difference);
            click(meal, R.id.tab_home);
            runner.screen(DashboardActivity.class);
            contains(home, R.id.energy_balance_intake, "오늘 지금까지 기록한 섭취 2300 kcal");
            absent(home, R.id.energy_balance_difference);
        }
        require(today.equals(LocalDate.now()), "test stays within one local date");
    }

    private void settings(LocalDate day, int age) {
        require(EnergyEstimateSettingsStore.save(app, day,
                new EnergyEstimateSettingsStore.Settings(true, age, MALE, INACTIVE), () -> day) == SAVED,
                "synthetic settings on " + day);
    }

    private static MealLog.Entry entry(LocalDate day, String calories, boolean partial) {
        var food = new MealLog.FoodInput("합성 식사", "1", "인분", null).withManualNutrition(
                new MealLog.Nutrients(new BigDecimal(calories), null, null, null, null, null, null, null, null));
        List<MealLog.Food> foods = partial ? List.of(food,
                new MealLog.FoodInput("합성 간식", "1", "인분", null).confirmedFood()) : List.of(food);
        return new MealLog.Entry(day, MealLog.Slot.LUNCH, foods);
    }

    private void contains(Activity activity, int id, String value) throws Exception {
        runner.await(() -> {
            View view = activity.findViewById(id);
            return view != null && TabsMyPageFlowTest.lines(view).contains(value);
        }, "displayed " + value);
    }

    private void absent(Activity activity, int id) throws Exception {
        require(runner.ui(() -> activity.findViewById(id) == null), "no comparison when the inputs are incomplete");
    }

    private void click(Activity activity, int id) throws Exception {
        runner.await(() -> activity.findViewById(id) != null && activity.findViewById(id).isEnabled(), "button " + id);
        runner.tap(runner.ui(() -> activity.findViewById(id)));
    }
}
