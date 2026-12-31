package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.provider.Settings;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Parcel;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

import static org.adaptivefit.mobile.TabsMyPageFlowTest.require;

final class MealFlowTest {
    private static final LocalDate MOVED = LocalDate.of(2025, 3, 7);
    private static final String FIRST = "사과";
    private static final String SECOND = "두유";
    private static final String PRIVATE_MARKER = "PrivateMealDraftFixture";

    private final TabsMyPageFlowTest runner;
    private final Context app;
    private final String exercise;
    private final MealStore store;

    MealFlowTest(TabsMyPageFlowTest runner, Context app, String exercise) {
        this.runner = runner;
        this.app = app;
        this.exercise = exercise;
        store = new MealStore(app);
    }

    void run(String phase) throws Exception {
        switch (phase) {
            case "mealUpgrade" -> upgrade();
            case "mealBeforeRestart" -> beforeRestart();
            case "mealAfterRestart" -> afterRestart();
            case "mealAfterDelete" -> afterDelete();
            case "mealDailyStore" -> MealStoreFixture.verifyDaily(app);
            case "mealDailyBeforeRestart" -> dailyBeforeRestart();
            case "mealDailyAfterRestart" -> dailyAfterRestart();
            case "mealStore" -> {
                MealStoreFixture.verify(app);
                screenFailures();
            }
            default -> throw new AssertionError("Unknown meal phase: " + phase);
        }
    }

    private void upgrade() throws Exception {
        File workouts = app.getDatabasePath("workouts.db");
        File coaching = app.getDatabasePath("coaching.db");
        Map<String, List<String>> workoutBefore = contents(workouts, 6);
        Map<String, List<String>> coachingBefore = contents(coaching, 1);
        require(workoutBefore.get("actual").size() == 2 && workoutBefore.get("workout_session").size() == 1,
                "prior installation has two sets in one session");
        require(coachingBefore.get("coaching").size() == 5, "prior installation has five coaching values");
        long session = openWeight();
        require(runner.actuals(session).equals(List.of("100|8|0|" + session, "92.5|7|3|" + session)),
                "prior set values and relation preserved");
        try (CoachingStore prior = new CoachingStore(app)) {
            LocalDate today = LocalDate.now();
            LocalDate earlier = LocalDate.of(today.getYear() - 1, 11, 29);
            require(CoachingStore.GROWTH.equals(prior.goal())
                    && decimalEquals(prior.weight(earlier.minusDays(1)), "63")
                    && decimalEquals(prior.weight(earlier), "64.5")
                    && decimalEquals(prior.weight(today), "65.25")
                    && decimalEquals(prior.weight(today.plusDays(1)), "99"), "prior goal and dated weights");
        }
        MealActivity meal = openMeal();
        LocalDate date = LocalDate.now();
        require(store.day(date).revision() == 0 && store.day(date).meals().isEmpty()
                && !app.getDatabasePath(MealStore.DATABASE_NAME).exists(), "first read leaves database absent");
        startEditor(meal);
        editFood(meal, 0, FIRST, "1", "개");
        click(meal, R.id.meal_cancel);
        awaitList(meal);
        require(store.day(date).revision() == 0, "cancelling initial entry leaves revision unchanged");
        startEditor(meal);
        editFood(meal, 0, FIRST, "1", "개");
        click(meal, R.id.meal_save);
        awaitList(meal);
        require(store.day(date).meals().size() == 1, "first meal confirms");
        delete(meal, true);
        awaitList(meal);
        require(store.day(date).meals().isEmpty(), "first meal deletes");
        require(workoutBefore.equals(contents(workouts, 6)) && coachingBefore.equals(contents(coaching, 1)),
                "meal create and delete preserve every previous workout and coaching table row");
        runner.back();
        runner.screen(DashboardActivity.class);
    }

    private void beforeRestart() throws Exception {
        DashboardActivity home = launchHome();
        runner.await(() -> home.findViewById(R.id.home_record) != null, "dashboard workout entry ready");
        runner.tap(home.findViewById(R.id.home_record));
        MainActivity workout = runner.screen(MainActivity.class);
        if (runner.ui(() -> TabsMyPageFlowTest.descendant(workout.getWindow().getDecorView(),
                SetInputView.class, view -> true) == null)) {
            runner.verifyChooser(workout);
            runner.tap(runner.button(workout, exercise));
        }
        SetInputView input = runner.setInput(workout);
        String weightSuffix = app.getString(R.string.edit_weight, "");
        runner.await(() -> TabsMyPageFlowTest.descendant(input, Button.class,
                view -> view.getText().toString().endsWith(weightSuffix)) != null, "workout weight control");
        runner.tap(runner.ui(() -> TabsMyPageFlowTest.descendant(input, Button.class,
                view -> view.getText().toString().endsWith(weightSuffix))));
        EditText weight = TabsMyPageFlowTest.descendant(input, EditText.class, view -> true);
        runner.runOnMainSync(() -> weight.setText("91.25"));
        runner.awaitWeightKeyboard(weight, true);
        runner.tap(TabsMyPageFlowTest.descendant(input, Switch.class, view -> true));
        runner.awaitWeightKeyboard(weight, false);
        Spinner partial = TabsMyPageFlowTest.descendant(input, Spinner.class, view -> true);
        runner.runOnMainSync(() -> partial.setSelection(2));
        long session = openWeight();
        List<String> prior = runner.actuals(session);
        require(prior.size() == 2, "start with the two preserved sets");

        runner.tap(workout.findViewById(R.id.tab_meal));
        MealActivity meal = runner.screen(MealActivity.class);
        awaitList(meal);
        runner.verifyTabs(meal, TopLevelTabs.Tab.MEAL);
        LocalDate original = LocalDate.now().minusDays(1);
        click(meal, R.id.meal_previous);
        awaitList(meal);
        requireDate(meal, R.id.meal_list_date, original);
        fillSnack(meal);
        editFood(meal, 0, PRIVATE_MARKER, "0", "개");
        verifyPrivateEditor(meal);
        click(meal, R.id.meal_save);
        runner.await(() -> foodField(meal, R.id.meal_food_amount, 0).getError() != null, "explicit invalid amount error");
        require(store.day(original).meals().isEmpty(), "invalid amount never persists");
        runner.tap(meal.findViewById(R.id.tab_meal));
        runner.await(() -> meal.findViewById(R.id.meal_resume) != null, "reselect shows listing with draft");
        click(meal, R.id.meal_today);
        requireDate(meal, R.id.meal_list_date, LocalDate.now());
        runner.runOnMainSync(meal::recreate);
        MealActivity recreated = runner.screen(MealActivity.class, activity -> activity != meal);
        click(recreated, R.id.meal_resume);
        requireDate(recreated, R.id.meal_edit_date, original);
        require(runner.ui(() -> PRIVATE_MARKER.contentEquals(foodField(recreated, R.id.meal_food_name, 0).getText())
                && "200.5".contentEquals(foodField(recreated, R.id.meal_food_amount, 1).getText())),
                "both food rows survive reselect, date navigation and recreation");
        runner.back();
        runner.await(() -> recreated.findViewById(R.id.meal_resume) != null, "editor Back returns to listing");
        click(recreated, R.id.meal_cancel);
        awaitList(recreated);
        requireDate(recreated, R.id.meal_list_date, original);
        require(store.day(original).meals().isEmpty(), "cancel discards both food rows");

        fillSnack(recreated);
        long revision = store.day(original).revision();
        // Hold the storage lock until Android replaces the activity while the save is queued.
        var lock = MealStore.class.getDeclaredField("ACCESS");
        lock.setAccessible(true);
        MealActivity saved;
        synchronized (lock.get(null)) {
            View save = runner.ui(() -> recreated.findViewById(R.id.meal_save));
            runner.runOnMainSync(() -> {
                save.performClick();
                save.performClick();
                recreated.recreate();
            });
            saved = runner.screen(MealActivity.class, current -> current != recreated);
        }
        awaitList(saved);
        requireDate(saved, R.id.meal_list_date, original);
        var once = store.day(original);
        require(once.revision() == revision + 1 && once.meals().size() == 1
                && once.meals().get(0).entry().foods().size() == 2, "double tap and recreation write one complete meal");
        require(runner.ui(() -> saved.findViewById(R.id.meal_item) != null), "latest committed meal visible");

        runner.tap(saved.findViewById(R.id.tab_workout));
        MainActivity restored = runner.screen(MainActivity.class);
        runner.verifyChooser(restored);
        runner.tap(runner.button(restored, exercise));
        SetInputView restoredInput = runner.setInput(restored);
        runner.await(() -> {
            EditText edit = TabsMyPageFlowTest.descendant(restoredInput, EditText.class, view -> true);
            Spinner count = TabsMyPageFlowTest.descendant(restoredInput, Spinner.class, view -> true);
            return edit != null && edit.isShown() && "91.25".contentEquals(edit.getText()) && count.isShown()
                    && app.getString(R.string.partial_value, 3).contentEquals(count.getContentDescription());
        }, "same exercise restores weight and partial repetitions");
        require(prior.equals(runner.actuals(session)), "meal path does not save an exercise set");
        runner.tap(runner.ui(() -> restoredInput.findViewWithTag(7)));
        var expected = new ArrayList<>(prior);
        expected.add("91.25|7|3|" + session);
        require(expected.equals(runner.actuals(session)), "one explicit set in the original session");

        runner.tap(restored.findViewById(R.id.tab_meal));
        MealActivity editing = runner.screen(MealActivity.class);
        awaitList(editing);
        click(editing, R.id.meal_edit);
        editFood(editing, 0, FIRST, "2", "개");
        click(editing, R.id.meal_cancel);
        awaitList(editing);
        require(store.day(original).equals(once), "edit cancellation preserves the full meal");
        click(editing, R.id.meal_edit);
        pickDate(editing, R.id.meal_edit_date, MOVED);
        editFood(editing, 0, FIRST, "2.5", "개");
        click(editing, R.id.meal_save);
        awaitList(editing);
        requireDate(editing, R.id.meal_list_date, MOVED);
        require(store.day(original).meals().isEmpty(), "date move clears previous day");
        verifyMoved(store.day(MOVED));
    }

    private void afterRestart() throws Exception {
        MealActivity meal = openMeal();
        pickDate(meal, R.id.meal_list_date, MOVED);
        awaitList(meal);
        MealLog.Day before = store.day(MOVED);
        MealLog.Meal entry = verifyMoved(before);
        require(runner.ui(() -> textVisible(meal, "사과 · 2.5 개") && textVisible(meal, "두유 · 200.5 mL")),
                "restart shows both foods and corrected amount");
        delete(meal, false);
        require(store.day(MOVED).equals(before), "negative deletion action preserves meal");
        delete(meal, true);
        awaitList(meal);
        require(store.status(entry.id()).meal() == null && store.day(MOVED).revision() == before.revision() + 1,
                "confirmed deletion removes the target and advances revision");
        emptyStore();
    }

    private void afterDelete() throws Exception {
        MealActivity meal = openMeal();
        pickDate(meal, R.id.meal_list_date, MOVED);
        awaitList(meal);
        require(runner.ui(() -> meal.findViewById(R.id.meal_item) == null
                && textVisible(meal, app.getString(R.string.meal_day_unrecorded))), "deleted meal absent after force stop");
        emptyStore();
    }

    private void screenFailures() throws Exception {
        MealActivity meal = openMeal();
        File file = app.getDatabasePath(MealStore.DATABASE_NAME);
        require(file.isFile(), "screen fault tests run after synthetic restart and deletion phases");
        LocalDate today = LocalDate.now();
        long revision = store.day(today).revision();
        require(store.day(today).meals().isEmpty(), "screen fault-test day empty");
        MealStoreFixture.exec(file, "CREATE TRIGGER fail_save BEFORE INSERT ON meal_food BEGIN SELECT RAISE(ABORT,'fixture'); END");
        try {
            startEditor(meal);
            editFood(meal, 0, FIRST, "3", "개");
            click(meal, R.id.meal_save);
            runner.await(() -> textVisible(meal, app.getString(R.string.meal_write_failed))
                    && meal.findViewById(R.id.meal_save).isEnabled(), "failed save is retryable");
            require(runner.ui(() -> "3".contentEquals(foodField(meal, R.id.meal_food_amount, 0).getText()))
                    && store.day(today).revision() == revision, "failure retains input and revision");
        } finally {
            MealStoreFixture.exec(file, "DROP TRIGGER fail_save");
        }
        click(meal, R.id.meal_save);
        awaitList(meal);
        var written = store.day(today);
        require(written.meals().size() == 1 && written.revision() == revision + 1, "manual retry succeeds once");
        var previous = written.meals().get(0);
        click(meal, R.id.meal_edit);
        editFood(meal, 0, FIRST, "4", "개");
        LocalDate moved = today.minusDays(3);
        store.update(written.revision(), previous.id(), MealStoreFixture.example(moved));
        click(meal, R.id.meal_save);
        runner.await(() -> textVisible(meal, app.getString(R.string.meal_moved, moved)), "conflict distinguishes date move");
        require(runner.ui(() -> !meal.findViewById(R.id.meal_save).isEnabled()
                && "4".contentEquals(foodField(meal, R.id.meal_food_amount, 0).getText())), "stale input readable and blocked");
        click(meal, R.id.meal_cancel);
        awaitList(meal);
        pickDate(meal, R.id.meal_list_date, moved);
        awaitList(meal);
        click(meal, R.id.meal_edit);
        store.delete(written.revision() + 1, previous.id());
        click(meal, R.id.meal_save);
        runner.await(() -> textVisible(meal, app.getString(R.string.meal_deleted))
                && meal.findViewById(R.id.meal_editor) == null && meal.findViewById(R.id.meal_item) == null,
                "external deletion closes stale editor and removes list item");
        awaitList(meal);
        MealStoreFixture.exec(file, "PRAGMA user_version=" + (MealStore.VERSION + 1));
        try {
            click(meal, R.id.meal_today);
            runner.await(() -> textVisible(meal, app.getString(R.string.meal_load_failed))
                    && !meal.findViewById(R.id.meal_add).isEnabled() && meal.findViewById(R.id.meal_retry) != null,
                    "read errors have retry and disable writes");
            require(runner.ui(() -> !textVisible(meal, app.getString(R.string.meal_day_unrecorded))), "read error differs from empty");
        } finally {
            MealStoreFixture.exec(file, "PRAGMA user_version=" + MealStore.VERSION);
        }
        click(meal, R.id.meal_retry);
        awaitList(meal);
        emptyStore();
    }

    private void dailyBeforeRestart() throws Exception {
        requireAirplaneMode();
        MealActivity meal = openMeal();
        awaitDayStatus(meal, R.string.meal_day_unrecorded);
        File file = app.getDatabasePath(MealStore.DATABASE_NAME);
        require(!file.exists() && runner.ui(() -> meal.findViewById(R.id.meal_day_totals) == null
                && meal.findViewById(R.id.meal_mark_complete) == null), "empty day has no totals or completion write");
        var product = new MealLog.Food("합성 제품", BigDecimal.ONE, "인분", "CATALOG",
                new MealLog.Nutrients(new BigDecimal("0.005"), new BigDecimal("2.5"), BigDecimal.ZERO, null,
                        new BigDecimal("2"), new BigDecimal("1.25"), new BigDecimal("0.6"),
                        new BigDecimal("17.2"), new BigDecimal("3")),
                new MealLog.Source("PRODUCT", "fixture", "product-1", "fixture-v1", BigDecimal.ONE,
                        "인분", "https://example.test/product", null, null));
        var manual = new MealLog.FoodInput("합성 직접 입력", "1", "인분", null).withManualNutrition(
                new MealLog.Nutrients(new BigDecimal("0.005"), null, BigDecimal.ZERO, null,
                        null, null, null, null, null));
        store.create(0, new MealLog.Entry(MOVED, MealLog.Slot.LUNCH, List.of(product)),
                ZoneId.of("Asia/Seoul"), Instant.parse("2025-03-07T03:00:00Z"));
        store.create(1, new MealLog.Entry(MOVED, MealLog.Slot.DINNER, List.of(manual)),
                ZoneId.of("UTC"), Instant.parse("2025-03-07T09:00:00Z"));
        pickDate(meal, R.id.meal_list_date, MOVED);
        awaitDayStatus(meal, R.string.meal_day_in_progress);
        requireDate(meal, R.id.meal_list_date, MOVED);
        assertDailyTotals(meal, false);
        runner.await(() -> {
            ViewGroup page = meal.findViewById(R.id.meal_list);
            if (page == null || page.isLayoutRequested()) return false;
            int meals = 0;
            int lastMealBottom = 0;
            int goalsTop = -1;
            int energyTop = -1;
            for (int i = 0; i < page.getChildCount(); i++) {
                View item = page.getChildAt(i);
                if (item.getId() == R.id.meal_item) {
                    View edit = item.findViewById(R.id.meal_edit);
                    View delete = item.findViewById(R.id.meal_delete);
                    View nutrition = item.findViewById(R.id.meal_nutrition_saved);
                    if (edit == null || delete == null || nutrition == null) return false;
                    int[] position = new int[2];
                    nutrition.getLocationOnScreen(position);
                    int nutritionTop = position[1];
                    for (View action : List.of(edit, delete)) {
                        action.getLocationOnScreen(position);
                        if (position[1] + action.getHeight() > nutritionTop) return false;
                    }
                    meals++;
                    lastMealBottom = item.getBottom();
                }
                if (item.findViewById(R.id.nutrition_goal_manage) != null) goalsTop = item.getTop();
                if (item instanceof EnergyComparisonView) energyTop = item.getTop();
            }
            return meals == 2 && lastMealBottom > 0 && lastMealBottom <= Math.min(goalsTop, energyTop);
        }, "meal actions before food details, both meals before goals and energy estimates");

        var beforeDraft = store.day(MOVED);
        startEditor(meal);
        editFood(meal, 0, "저장 전 입력", "9", "개");
        runner.back();
        runner.await(() -> meal.findViewById(R.id.meal_resume) != null
                && meal.findViewById(R.id.meal_mark_complete) != null
                && !meal.findViewById(R.id.meal_mark_complete).isEnabled(),
                "hidden draft prevents completion");
        assertDailyTotals(meal, false);
        require(store.day(MOVED).equals(beforeDraft), "draft is absent from the persisted day");
        click(meal, R.id.meal_cancel);
        awaitList(meal);
        require(store.day(MOVED).equals(beforeDraft), "cancelling a draft leaves the day unchanged");

        saveAcrossLocalDateChange(meal);
        var beforeCompletion = store.day(MOVED);
        require(beforeCompletion.revision() == 3 && beforeCompletion.meals().size() == 3
                && beforeCompletion.meals().get(0).entry().day().equals(MOVED)
                && beforeCompletion.meals().get(0).zone().equals(ZoneId.of("Pacific/Kiritimati")),
                "draft keeps the selected past date when the local date changes before save");
        assertDailyTotals(meal, true);
        showDailyDetails(meal);

        completionFailures(meal, file, beforeCompletion);
        require(store.markComplete(beforeCompletion.revision(), MOVED) == 4, "competing writer completes the day");
        click(meal, R.id.meal_mark_complete);
        awaitDayStatus(meal, R.string.meal_day_complete);
        require(runner.ui(() -> textVisible(meal, app.getString(R.string.meal_day_changed)))
                && store.day(MOVED).revision() == 4, "stale request displays the actual completed marker without rewriting it");

        click(meal, R.id.meal_edit);
        click(meal, R.id.meal_cancel);
        awaitDayStatus(meal, R.string.meal_day_complete);
        require(store.day(MOVED).revision() == 4, "cancelling an edit preserves explicit completion");
        click(meal, R.id.meal_edit);
        click(meal, R.id.meal_save);
        awaitDayStatus(meal, R.string.meal_day_in_progress);
        require(store.day(MOVED).revision() == 5, "same-date saved edit clears explicit completion");

        runner.runOnMainSync(() -> {
            View complete = meal.findViewById(R.id.meal_mark_complete);
            require(complete.isEnabled(), "completion is available for a settled nonempty day");
            complete.performClick();
            complete.performClick();
        });
        awaitDayStatus(meal, R.string.meal_day_complete);
        var completed = store.day(MOVED);
        require(completed.revision() == 6 && completed.meals().equals(beforeCompletion.meals())
                && completed.completion() == MealLog.DayCompletion.COMPLETE
                && runner.ui(() -> meal.findViewById(R.id.meal_mark_complete) == null),
                "touching completion twice commits once and preserves every meal");
        assertDailyTotals(meal, true);
    }

    private void dailyAfterRestart() throws Exception {
        requireAirplaneMode();
        MealActivity meal = openMeal();
        pickDate(meal, R.id.meal_list_date, MOVED);
        awaitDayStatus(meal, R.string.meal_day_complete);
        var snapshot = store.day(MOVED);
        require(snapshot.revision() == 6 && snapshot.meals().size() == 3
                && snapshot.completion() == MealLog.DayCompletion.COMPLETE
                && snapshot.meals().get(2).entry().foods().get(0).source().dataId().equals("product-1"),
                "restart reads the persisted completion, unchanged meals and source");
        assertDailyTotals(meal, true);
        showDailyDetails(meal);
    }

    private void saveAcrossLocalDateChange(MealActivity meal) throws Exception {
        TimeZone original = TimeZone.getDefault();
        Instant boundary = Instant.now();
        ZoneId west = ZoneId.of("Etc/GMT+12");
        ZoneId east = ZoneId.of("Pacific/Kiritimati");
        require(MealLog.localDay(boundary, west).isBefore(MealLog.localDay(boundary, east)),
                "synthetic zone change crosses a local date boundary");
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(west));
            startEditor(meal);
            editFood(meal, 0, "날짜 변경 뒤 저장", "1", "개");
            requireDate(meal, R.id.meal_edit_date, MOVED);
            TimeZone.setDefault(TimeZone.getTimeZone(east));
            click(meal, R.id.meal_save);
            awaitList(meal);
            requireDate(meal, R.id.meal_list_date, MOVED);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    private void completionFailures(MealActivity meal, File file, MealLog.Day before) throws Exception {
        MealStoreFixture.exec(file, "CREATE TRIGGER fail_daily_completion BEFORE INSERT ON meal_day_completion "
                + "BEGIN SELECT RAISE(ABORT,'fixture'); END");
        try {
            click(meal, R.id.meal_mark_complete);
            runner.await(() -> textVisible(meal, app.getString(R.string.meal_write_failed)), "failed completion is reported");
            awaitDayStatus(meal, R.string.meal_day_in_progress);
            require(store.day(MOVED).equals(before), "failed INSERT preserves revision, marker and foods");
        } finally {
            MealStoreFixture.exec(file, "DROP TRIGGER fail_daily_completion");
        }

        MealStoreFixture.exec(file, "PRAGMA user_version=" + (MealStore.VERSION + 1));
        try {
            click(meal, R.id.meal_mark_complete);
            runner.await(() -> textVisible(meal, app.getString(R.string.meal_write_check))
                    && meal.findViewById(R.id.meal_retry) != null
                    && meal.findViewById(R.id.meal_mark_complete) == null
                    && meal.findViewById(R.id.meal_day_status) == null, "unreadable completion is unchecked");
        } finally {
            MealStoreFixture.exec(file, "PRAGMA user_version=" + MealStore.VERSION);
        }
        click(meal, R.id.meal_retry);
        awaitDayStatus(meal, R.string.meal_day_in_progress);
        require(store.day(MOVED).equals(before) && runner.ui(() -> meal.findViewById(R.id.meal_retry) == null
                && meal.findViewById(R.id.meal_mark_complete).isEnabled()),
                "retry reads the actual unmarked day at the unchanged revision without replaying the write");
    }

    private void assertDailyTotals(MealActivity meal, boolean unknownFood) throws Exception {
        String coverage = unknownFood ? " · 부분 합계" : "";
        String expected = String.join("\n", "열량 0.01 kcal" + coverage, "탄수화물 2.5 g · 부분 합계",
                "단백질 0 g" + coverage, "지방 미확인");
        require(runner.ui(() -> {
            View values = meal.findViewById(R.id.meal_day_totals);
            return values != null && expected.equals(TabsMyPageFlowTest.lines(values));
        }), "daily totals round once and distinguish zero, unknown and partial values");
    }

    private void showDailyDetails(MealActivity meal) throws Exception {
        click(meal, R.id.meal_day_details);
        AlertDialog details = activeDialog(meal);
        require(runner.ui(() -> {
            String message = ((TextView) details.findViewById(android.R.id.message)).getText().toString();
            return List.of("당류 2 g · 부분 합계", "나트륨 17.2 mg · 부분 합계", "식이섬유 1.25 g · 부분 합계",
                    "포화지방 0.6 g · 부분 합계", "콜레스테롤 3 mg · 부분 합계").stream().allMatch(message::contains);
        }), "all five detail nutrients use their own coverage and unit");
        runner.runOnMainSync(() -> details.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        runner.waitForIdleSync();
    }

    private void awaitDayStatus(MealActivity meal, int status) throws Exception {
        runner.await(() -> {
            var label = (TextView) meal.findViewById(R.id.meal_day_status);
            return label != null && app.getString(status).contentEquals(label.getText());
        }, "daily status " + app.getString(status));
    }

    private void requireAirplaneMode() {
        require(Settings.Global.getInt(app.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1,
                "daily flow requires its synthetic device to be offline");
    }

    private void verifyPrivateEditor(MealActivity meal) throws Exception {
        EditText field = runner.ui(() -> foodField(meal, R.id.meal_food_name, 0));
        runner.tap(field);
        runner.await(() -> field.getRootWindowInsets().isVisible(WindowInsets.Type.ime()), "meal keyboard visible");
        runner.verifyTabs(meal, TopLevelTabs.Tab.MEAL);
        require(runner.ui(() -> {
            Rect tab = TabsMyPageFlowTest.visible(meal.findViewById(R.id.top_level_tabs));
            return TabsMyPageFlowTest.visible(field).bottom <= tab.top && tab.bottom <= field.getRootView().getHeight()
                    - field.getRootWindowInsets().getInsets(WindowInsets.Type.ime()).bottom;
        }), "meal input and tabs appear above keyboard");
        require(runner.ui(() -> (field.getImeOptions() & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
                && (field.getInputType() & android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
                && field.getImportantForAutofill() == View.IMPORTANT_FOR_AUTOFILL_NO
                && !field.isSaveEnabled() && !field.isSaveFromParentEnabled()), "field restricts learning and autofill");
        byte[] saved = runner.ui(() -> {
            Bundle state = new Bundle();
            runner.callActivityOnSaveInstanceState(meal, state);
            Parcel parcel = Parcel.obtain();
            try {
                parcel.writeBundle(state);
                return parcel.marshall();
            } finally {
                parcel.recycle();
            }
        });
        require(!new String(saved, StandardCharsets.ISO_8859_1).replace("\u0000", "").contains(PRIVATE_MARKER),
                "draft text absent from Android saved state");
        require(runner.ui(() -> meal.getIntent().getExtras() == null
                || !meal.getIntent().getExtras().toString().contains(PRIVATE_MARKER)), "draft text absent from Intent");
        runner.back();
    }

    private DashboardActivity launchHome() throws Exception {
        runner.startActivitySync(app.getPackageManager().getLaunchIntentForPackage(app.getPackageName()));
        return runner.screen(DashboardActivity.class);
    }

    private MealActivity openMeal() throws Exception {
        DashboardActivity home = launchHome();
        runner.tap(home.findViewById(R.id.tab_meal));
        MealActivity meal = runner.screen(MealActivity.class);
        awaitList(meal);
        return meal;
    }

    private void startEditor(MealActivity meal) throws Exception {
        awaitList(meal);
        click(meal, R.id.meal_add);
    }

    private void fillSnack(MealActivity meal) throws Exception {
        startEditor(meal);
        runner.runOnMainSync(() -> ((Spinner) meal.findViewById(R.id.meal_slot)).setSelection(MealLog.Slot.SNACK.ordinal()));
        runner.waitForIdleSync();
        editFood(meal, 0, FIRST, "0.75", "개");
        click(meal, R.id.meal_food_add);
        editFood(meal, 1, SECOND, "200.5", "mL");
    }

    private void editFood(MealActivity meal, int index, String name, String amount, String unit) {
        runner.runOnMainSync(() -> {
            foodField(meal, R.id.meal_food_name, index).setText(name);
            foodField(meal, R.id.meal_food_amount, index).setText(amount);
            foodField(meal, R.id.meal_food_unit, index).setText(unit);
        });
    }

    private void pickDate(MealActivity meal, int button, LocalDate day) throws Exception {
        click(meal, button);
        var picker = (DatePickerDialog) activeDialog(meal);
        runner.runOnMainSync(() -> {
            picker.getDatePicker().updateDate(day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
            picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        runner.waitForIdleSync();
    }

    private void delete(MealActivity meal, boolean confirm) throws Exception {
        click(meal, R.id.meal_delete);
        AlertDialog dialog = activeDialog(meal);
        require(runner.ui(() -> dialog.isShowing()
                && TabsMyPageFlowTest.descendant(dialog.getWindow().getDecorView(), TextView.class,
                    text -> text.getText().toString().contains(FIRST)) != null), "delete identifies the chosen meal");
        runner.runOnMainSync(() -> dialog.getButton(confirm ? AlertDialog.BUTTON_POSITIVE : AlertDialog.BUTTON_NEGATIVE).performClick());
        runner.waitForIdleSync();
    }

    private AlertDialog activeDialog(MealActivity meal) throws Exception {
        var field = MealActivity.class.getDeclaredField("dialog");
        field.setAccessible(true);
        return runner.ui(() -> (AlertDialog) field.get(meal));
    }

    private void awaitList(MealActivity meal) throws Exception {
        runner.await(() -> {
            View add = meal.findViewById(R.id.meal_add);
            return add != null && add.isEnabled();
        }, "latest meal list available");
    }

    private void click(Activity activity, int id) throws Exception {
        runner.await(() -> activity.findViewById(id) != null && activity.findViewById(id).isEnabled(),
                "enabled meal action " + app.getResources().getResourceEntryName(id));
        runner.ui(() -> activity.findViewById(id).performClick());
        runner.waitForIdleSync();
    }

    private void requireDate(MealActivity meal, int id, LocalDate day) throws Exception {
        require(runner.ui(() -> MealActivity.dayLabel(day).contentEquals(((TextView) meal.findViewById(id)).getText())),
                "expected screen date " + day);
    }

    private static boolean textVisible(Activity activity, String expected) {
        return TabsMyPageFlowTest.descendant(activity.getWindow().getDecorView(), TextView.class,
                text -> text.isShown() && text.getText().toString().contains(expected)) != null;
    }

    private static EditText foodField(Activity activity, int id, int index) {
        List<EditText> matches = new ArrayList<>();
        findInputs(activity.getWindow().getDecorView(), id, matches);
        return matches.get(index);
    }

    private static void findInputs(View root, int id, List<EditText> matches) {
        if (root.getId() == id && root instanceof EditText input) matches.add(input);
        if (root instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) findInputs(group.getChildAt(index), id, matches);
        }
    }

    private long openWeight() {
        try (WorkoutStore workout = new WorkoutStore(app)) {
            return workout.openWeight();
        }
    }

    private static MealLog.Meal verifyMoved(MealLog.Day day) {
        require(day.meals().size() == 1, "exactly one moved meal");
        var meal = day.meals().get(0);
        var foods = meal.entry().foods();
        require(meal.entry().slot() == MealLog.Slot.SNACK && foods.size() == 2
                && foods.get(0).name().equals(FIRST) && decimalEquals(foods.get(0).amount(), "2.5")
                && foods.get(1).name().equals(SECOND) && decimalEquals(foods.get(1).amount(), "200.5"),
                "updated date retains slot, foods and corrected amount");
        return meal;
    }

    private void emptyStore() {
        File file = app.getDatabasePath(MealStore.DATABASE_NAME);
        require(MealStoreFixture.count(file, "SELECT * FROM meal") == 0
                && MealStoreFixture.count(file, "SELECT * FROM meal_food") == 0
                && MealStoreFixture.count(file, "PRAGMA foreign_key_check") == 0, "parent and associated rows gone");
    }

    private static boolean decimalEquals(BigDecimal value, String expected) {
        return value != null && value.compareTo(new BigDecimal(expected)) == 0;
    }

    private static Map<String, List<String>> contents(File file, int version) {
        Map<String, List<String>> snapshot = new TreeMap<>();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor integrity = db.rawQuery("PRAGMA integrity_check", null);
             Cursor tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name", null)) {
            require(db.getVersion() == version && integrity.moveToFirst() && "ok".equals(integrity.getString(0)),
                    "unchanged version and healthy prior database");
            while (tables.moveToNext()) {
                String name = tables.getString(0);
                List<String> values = new ArrayList<>();
                try (Cursor cursor = db.rawQuery("SELECT * FROM \"" + name.replace("\"", "\"\"") + "\" ORDER BY rowid", null)) {
                    while (cursor.moveToNext()) {
                        values.add(java.util.stream.IntStream.range(0, cursor.getColumnCount())
                                .mapToObj(col -> cursor.getColumnName(col) + "=" + cursor.getString(col))
                                .toList().toString());
                    }
                }
                snapshot.put(name, values);
            }
        }
        return snapshot;
    }
}
