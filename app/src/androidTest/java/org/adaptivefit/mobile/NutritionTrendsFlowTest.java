package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel.INACTIVE;
import static org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup.MALE;
import static org.adaptivefit.mobile.TabsMyPageFlowTest.require;

final class NutritionTrendsFlowTest {
    private static final LocalDate MONDAY = LocalDate.of(2024, 2, 26);
    private static final LocalDate THURSDAY = MONDAY.plusDays(3);
    private final TabsMyPageFlowTest runner;
    private final Context app;

    NutritionTrendsFlowTest(TabsMyPageFlowTest runner, Context app) {
        this.runner = runner;
        this.app = app;
    }

    void run() throws Exception {
        for (String database : List.of(MealStore.DATABASE_NAME, NutritionGoalStore.DATABASE,
                EnergyEstimateSettingsStore.DATABASE, "coaching.db", "workouts.db")) {
            require(!app.getDatabasePath(database).exists(), "fresh synthetic target required");
        }
        runner.startActivitySync(new Intent(app, DashboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        DashboardActivity home = runner.screen(DashboardActivity.class);
        NutritionTrendsActivity trends = open(home);
        awaitText(trends, "열량 데이터 부족");
        awaitText(trends, "기록된 측정 없음");
        LocalDate today = LocalDate.now();
        awaitText(trends, DashboardDateRange.week(today, ZoneId.systemDefault()).start() + " ~ " + today);
        runner.back();
        runner.screen(DashboardActivity.class);

        long edited;
        try (MealStore meals = new MealStore(app); CoachingStore body = new CoachingStore(app)) {
            edited = saveMeal(meals, MONDAY, "1000", "0", "50", true);
            saveMeal(meals, MONDAY.plusDays(1), "0", "100", "0", true);
            saveMeal(meals, MONDAY.plusDays(2), "2000", "200", null, true);
            saveMeal(meals, THURSDAY, "9000", "900", "900", false);
            saveMeal(meals, THURSDAY.plusDays(1), "9999", "999", "999", false);

            body.saveProfileScalar(BodyProfileInput.Field.HEIGHT, new BigDecimal("175"));
            body.saveWeight(MONDAY.minusMonths(1), new BigDecimal("80"));
            body.saveWeight(MONDAY, new BigDecimal("76.2"));
            body.saveWeight(THURSDAY, new BigDecimal("75.6"));
            body.saveWeight(THURSDAY.plusDays(1), new BigDecimal("95"));
        }
        require(EnergyEstimateSettingsStore.save(app, MONDAY,
                new EnergyEstimateSettingsStore.Settings(true, 30, MALE, INACTIVE),
                () -> MONDAY) == EnergyEstimateSettingsStore.SaveResult.SAVED, "saved synthetic effort estimate");
        saveGoal(MONDAY, "2000", "100");
        saveGoal(MONDAY.plusDays(1), "1000", null);
        saveGoal(MONDAY.plusDays(2), null, null);

        trends = open(home);
        pick(trends, THURSDAY);
        awaitText(trends, "2024-02-26 ~ 2024-03-03 · 7일");
        awaitText(trends, "열량 1000 kcal · 3/7일");
        awaitText(trends, "단백질 25 g · 2/7일");
        awaitText(trends, "제외 · 미기록 2일 · 미완료 2일\n");
        awaitText(trends, "탄수화물 −100 g · 1/7일\n평균 섭취 0 g · 평균 목표 100 g");
        awaitText(trends, "열량 −1000 kcal · 2/7일\n평균 섭취 500 kcal · 평균 목표 1500 kcal");
        awaitText(trends, "하루 평균 섭취−소모");
        awaitText(trends, "제외 · 유효 섭취 없음 4일\n");

        click(trends, R.id.nutrition_trends_month);
        awaitText(trends, "2024-02-01 ~ 2024-02-29 · 29일");
        awaitText(trends, "열량 1000 kcal · 3/29일");
        awaitText(trends, "측정 2/29일");
        awaitText(trends, "2024-02-29 75.6 kg");
        awaitText(trends, "기간 중 변화 −0.6 kg");
        NutritionTrendsActivity previous = trends;
        runner.runOnMainSync(previous::recreate);
        trends = runner.screen(NutritionTrendsActivity.class, screen -> screen != previous);
        awaitText(trends, "2024-02-01 ~ 2024-02-29 · 29일");
        awaitText(trends, "열량 1000 kcal · 3/29일");

        runner.back();
        runner.screen(DashboardActivity.class);
        try (MealStore meals = new MealStore(app)) {
            meals.update(meals.day(MONDAY).revision(), edited, entry(MONDAY, "1400", "0", "50"));
        }
        trends = open(home);
        pick(trends, THURSDAY);
        awaitText(trends, "열량 1000 kcal · 2/7일");
        awaitText(trends, "열량 −1000 kcal · 1/7일\n평균 섭취 0 kcal · 평균 목표 1000 kcal");
        awaitText(trends, "제외 · 미기록 2일 · 미완료 3일\n");
    }

    private NutritionTrendsActivity open(DashboardActivity home) throws Exception {
        runner.await(() -> home.findViewById(R.id.home_nutrition_trends) != null, "home loaded");
        runner.runOnMainSync(() -> HomeFolds.open(home));
        click(home, R.id.home_nutrition_trends);
        return runner.screen(NutritionTrendsActivity.class);
    }

    private void pick(NutritionTrendsActivity screen, LocalDate date) throws Exception {
        click(screen, R.id.nutrition_trends_date);
        var field = NutritionTrendsActivity.class.getDeclaredField("picker");
        field.setAccessible(true);
        runner.await(() -> field.get(screen) instanceof DatePickerDialog dialog && dialog.isShowing(), "date picker");
        DatePickerDialog picker = runner.ui(() -> (DatePickerDialog) field.get(screen));
        runner.runOnMainSync(() -> {
            picker.getDatePicker().updateDate(date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth());
            picker.getButton(DatePickerDialog.BUTTON_POSITIVE).performClick();
        });
    }

    private static long saveMeal(MealStore store, LocalDate date, String kcal, String carbs, String protein,
                                 boolean complete) {
        long id = store.create(store.day(date).revision(), entry(date, kcal, carbs, protein),
                ZoneId.systemDefault(), Instant.now());
        require(id > 0, "saved synthetic meal");
        if (complete) {
            store.markComplete(store.day(date).revision(), date);
            require(store.day(date).completion() == MealLog.DayCompletion.COMPLETE, "completed synthetic meal");
        }
        return id;
    }

    private void saveGoal(LocalDate date, String calories, String carbohydrates) {
        var result = calories == null ? NutritionGoalStore.clear(app, date, () -> date)
                : NutritionGoalStore.write(app, date, new NutritionGoal(NutritionGoal.Purpose.MAINTENANCE,
                        decimal(calories), decimal(carbohydrates), null, null), () -> date);
        require(result == NutritionGoalStore.SaveResult.SAVED, "saved synthetic dated goal change");
    }

    private static MealLog.Entry entry(LocalDate date, String kcal, String carbohydrates, String protein) {
        var food = new MealLog.FoodInput("합성 식사", "1", "인분", null).withManualNutrition(
                new MealLog.Nutrients(decimal(kcal), decimal(carbohydrates), decimal(protein),
                        null, null, null, null, null, null));
        return new MealLog.Entry(date, MealLog.Slot.LUNCH, List.of(food));
    }

    private static BigDecimal decimal(String value) { return value == null ? null : new BigDecimal(value); }

    private void click(Activity activity, int resource) throws Exception {
        runner.await(() -> activity.findViewById(resource) != null
                && activity.findViewById(resource).isEnabled(), "enabled control " + resource);
        runner.tap(runner.ui(() -> activity.findViewById(resource)));
    }

    private void awaitText(Activity activity, String value) throws Exception {
        runner.await(() -> {
            View content = activity.findViewById(android.R.id.content);
            return TabsMyPageFlowTest.lines(content).contains(value);
        }, "displayed " + value);
    }
}
