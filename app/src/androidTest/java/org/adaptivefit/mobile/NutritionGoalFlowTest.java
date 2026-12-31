package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.NutritionGoal.Purpose;
import org.adaptivefit.mobile.NutritionGoalStore.SaveResult;
import org.adaptivefit.mobile.NutritionGoalStore.Status;

import static org.adaptivefit.mobile.TabsMyPageFlowTest.require;

final class NutritionGoalFlowTest {
    private static final NutritionGoal TODAY = new NutritionGoal(Purpose.FITNESS,
            new BigDecimal("2000"), null, new BigDecimal("100"), null);
    private static final NutritionGoal EARLIER = new NutritionGoal(Purpose.WEIGHT_LOSS,
            new BigDecimal("1800"), null, null, null);
    private static final NutritionGoal RESERVED = new NutritionGoal(Purpose.MUSCLE_GAIN,
            new BigDecimal("2100.25"), null, new BigDecimal("100"), null);
    private static final DailyCoach.Target WORKOUT_GOAL = new DailyCoach.Target(new BigDecimal("70.5"), 8, 3, 0);

    private final TabsMyPageFlowTest runner;
    private final Context app;
    private final MealStore meals;
    private final String exercise;
    private final LocalDate day = LocalDate.now();
    private final LocalDate prior = day.minusDays(1);
    private final LocalDate future = day.plusDays(2);

    NutritionGoalFlowTest(TabsMyPageFlowTest runner, Context app) {
        this.runner = runner;
        this.app = app;
        meals = new MealStore(app);
        exercise = app.getResources().getStringArray(R.array.exercises)[0];
    }

    void beforeRestart() throws Exception {
        require(meals.day(day).meals().isEmpty(), "start with synthetic empty app data");
        MealActivity meal = openMeal();
        awaitText(meal, R.id.nutrition_goal_summary_status, R.string.nutrition_goal_absent);
        physicalCorruption(meal);
        firstPublication();
        malformedStorage();
        seedWorkoutGoals();
        initializeAtMeal(meal);
        require(NutritionGoalStore.write(app, prior, EARLIER, () -> prior) == SaveResult.SAVED,
                "create the historical fixture with its original local date");
        scheduleFuture(meal);
        compareAndReopen(meal);
        clearToday(meal);
        verifyHistory();
        verifyWorkoutGoals();
    }

    void afterRestart() throws Exception {
        verifyHistory();
        verifyWorkoutGoals();
        MealActivity meal = openMeal();
        awaitText(meal, R.id.nutrition_goal_summary_status, R.string.nutrition_goal_absent);
        awaitText(meal, R.id.nutrition_goal_schedule, future.toString());
        awaitText(meal, R.id.meal_day_totals, "2200 kcal");
        require(runner.ui(() -> !text(meal, R.id.nutrition_goal_targets).contains("목표")),
                "a completed meal with a cleared target has no ratio after restart");
        click(meal, R.id.meal_previous);
        awaitText(meal, R.id.nutrition_goal_summary_status, prior.toString());
        awaitText(meal, R.id.nutrition_goal_targets, "목표 1800 kcal");
        NutritionGoalActivity editor = openEditor(meal);
        awaitText(editor, R.id.nutrition_goal_date, day.toString());
        require(runner.ui(() -> field(editor, R.id.nutrition_goal_calories).length() == 0),
                "open a past day at today with the cleared values");
        click(editor, R.id.nutrition_goal_cancel);
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.meal_list_date, MealActivity.dayLabel(prior));
        click(meal, R.id.meal_list_date);
        pick(meal, future);
        awaitText(meal, R.id.nutrition_goal_targets, "목표 2100.25 kcal");
        require(runner.ui(() -> !text(meal, R.id.nutrition_goal_targets).contains("%")),
                "a scheduled active goal without meals has no ratio");
    }

    private void initializeAtMeal(MealActivity meal) throws Exception {
        NutritionGoalActivity editor = openEditor(meal);
        awaitText(editor, R.id.nutrition_goal_date, day.toString());
        require(runner.ui(() -> field(editor, R.id.nutrition_goal_calories).length() == 0
                && !((RadioButton) editor.findViewById(R.id.nutrition_goal_fitness)).isChecked()),
                "first goal has no suggested value or purpose");
        click(editor, R.id.nutrition_goal_save);
        awaitText(editor, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_select_purpose);
        click(editor, R.id.nutrition_goal_fitness);
        click(editor, R.id.nutrition_goal_save);
        awaitText(editor, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_need_amount);
        paste(editor, R.id.nutrition_goal_calories, "2000 kcal");
        require(runner.ui(() -> field(editor, R.id.nutrition_goal_calories).getText().toString().equals("2000 kcal")),
                "numeric keyboard keeps the pasted unit for validation");
        click(editor, R.id.nutrition_goal_save);
        awaitText(editor, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_invalid);
        assertDay(app, day, Status.ABSENT, null, null);
        require(!NutritionGoalStore.path(app).exists(), "invalid input leaves the unpublished file absent");
        paste(editor, R.id.nutrition_goal_calories, "2000");
        paste(editor, R.id.nutrition_goal_protein, "100");
        click(editor, R.id.nutrition_goal_save);
        confirm(editor, day, false);
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.nutrition_goal_targets, "목표 2000 kcal");
        assertDay(app, day, Status.ACTIVE, day, TODAY);
        require(rowCount(NutritionGoalStore.path(app)) == 1, "retry publishes exactly one first row");
    }

    private void scheduleFuture(MealActivity meal) throws Exception {
        NutritionGoalActivity editor = openEditor(meal);
        paste(editor, R.id.nutrition_goal_calories, "2100.25");
        click(editor, R.id.nutrition_goal_muscle);
        click(editor, R.id.nutrition_goal_date);
        pick(editor, future);
        awaitText(editor, R.id.nutrition_goal_date, future.toString());
        require(runner.ui(() -> field(editor, R.id.nutrition_goal_calories).getText().toString().equals("2100.25")
                && field(editor, R.id.nutrition_goal_protein).getText().toString().equals("100")),
                "choosing a date retains both changed and inherited values");
        click(editor, R.id.nutrition_goal_save);
        AlertDialog confirmation = confirmation(editor, future);
        // Pause the write at the store entrance while Android recreates the editor.
        synchronized (NutritionGoalStore.class) {
            runner.runOnMainSync(() -> {
                View submit = confirmation.getButton(AlertDialog.BUTTON_POSITIVE);
                submit.performClick();
                submit.performClick();
                editor.recreate();
            });
            NutritionGoalActivity replaced = runner.screen(NutritionGoalActivity.class, screen -> screen != editor);
            awaitText(replaced, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_saving);
            require(runner.ui(() -> !replaced.findViewById(R.id.nutrition_goal_save).isEnabled()),
                    "replacement screen does not accept a duplicate save");
        }
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.meal_list_date, MealActivity.dayLabel(day));
        awaitText(meal, R.id.nutrition_goal_schedule, future.toString());
        assertDay(app, day, Status.ACTIVE, day, TODAY);
        assertDay(app, future, Status.ACTIVE, future, RESERVED);
        require(rowCount(NutritionGoalStore.path(app)) == 3, "the future date has a single row after duplicate submission");
    }

    private void compareAndReopen(MealActivity meal) throws Exception {
        addMeal(prior, MealLog.Slot.BREAKFAST, "과거 합성 식사", "900");
        MealLog.Day history = meals.day(prior);
        String breakfast = "오전 합성 식사";
        long first = addMeal(day, MealLog.Slot.BREAKFAST, breakfast, "1000");
        long second = addMeal(day, MealLog.Slot.LUNCH, "점심 합성 식사", "500");
        MealLog.Meal unchanged = meals.status(second).meal();
        click(meal, R.id.meal_today);
        awaitText(meal, R.id.meal_day_totals, "1500 kcal");
        require(runner.ui(() -> !text(meal, R.id.nutrition_goal_targets).contains("%")),
                "incomplete day has targets and no ratio");
        click(meal, R.id.meal_mark_complete);
        awaitText(meal, R.id.nutrition_goal_targets, "· 75%");
        awaitText(meal, R.id.nutrition_goal_targets, "· 0%");

        String breakfastEdit = meal.getString(R.string.meal_item_action,
                meal.getString(R.string.meal_breakfast), breakfast, meal.getString(R.string.meal_edit));
        require(runner.ui(() -> {
            View edit = TabsMyPageFlowTest.descendant(meal.getWindow().getDecorView(), View.class,
                    view -> view.getId() == R.id.meal_edit && breakfastEdit.equals(view.getContentDescription()));
            return edit != null && edit.isEnabled() && edit.performClick();
        }), "edit the 1000 kcal breakfast");
        click(meal, R.id.meal_nutrition_edit);
        AlertDialog nutrients = waitForDialog(meal);
        runner.runOnMainSync(() -> {
            nutrients.<EditText>findViewById(R.id.meal_manual_calories).setText("1700");
            nutrients.<EditText>findViewById(R.id.meal_manual_protein).setText("");
            nutrients.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        click(meal, R.id.meal_save);
        awaitText(meal, R.id.meal_day_totals, "2200 kcal");
        require(runner.ui(() -> !text(meal, R.id.nutrition_goal_targets).contains("%")),
                "editing removes the live ratio until completion");
        click(meal, R.id.meal_mark_complete);
        awaitText(meal, R.id.nutrition_goal_targets, "· 110%");
        require(runner.ui(() -> !text(meal, R.id.nutrition_goal_targets).contains("· 0%")),
                "partially known protein no longer has a ratio");
        require(meals.status(first).meal().entry().foods().get(0).nutrients().protein() == null
                && meals.status(second).meal().equals(unchanged) && sameDayContents(history, meals.day(prior)),
                "only the edited meal changes and unrelated historical meals are preserved");

        NutritionGoalActivity editor = openEditor(meal);
        paste(editor, R.id.nutrition_goal_calories, "1800 kcal");
        click(editor, R.id.nutrition_goal_save);
        awaitText(editor, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_invalid);
        assertDay(app, day, Status.ACTIVE, day, TODAY);
        click(editor, R.id.nutrition_goal_cancel);
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.nutrition_goal_targets, "· 110%");
        editor = openEditor(meal);
        paste(editor, R.id.nutrition_goal_calories, "2200");
        click(editor, R.id.nutrition_goal_save);
        confirm(editor, day, false);
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.nutrition_goal_targets, "· 100%");
        require(rowCount(NutritionGoalStore.path(app)) == 3 && sameDayContents(history, meals.day(prior)),
                "a same-day save replaces one goal row and preserves earlier meal totals");
    }

    private static boolean sameDayContents(MealLog.Day expected, MealLog.Day actual) {
        // The store revision advances on writes to any date.
        return expected.day().equals(actual.day()) && expected.meals().equals(actual.meals())
                && expected.completion() == actual.completion();
    }

    private void clearToday(MealActivity meal) throws Exception {
        require(NutritionGoalStore.write(app, prior, TODAY) == SaveResult.DATE_CHANGED
                && NutritionGoalStore.clear(app, prior) == SaveResult.DATE_CHANGED,
                "the real write and clear entry points reject yesterday");
        NutritionGoalActivity editor = openEditor(meal);
        click(editor, R.id.nutrition_goal_clear);
        confirm(editor, day, true);
        assertDay(app, day, Status.ACTIVE, day, new NutritionGoal(Purpose.FITNESS,
                new BigDecimal("2200"), null, new BigDecimal("100"), null));
        click(editor, R.id.nutrition_goal_clear);
        confirm(editor, day, false);
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.nutrition_goal_summary_status, R.string.nutrition_goal_absent);
        awaitText(meal, R.id.nutrition_goal_schedule, future.toString());
        require(meals.day(day).completion() == MealLog.DayCompletion.COMPLETE,
                "clearing a target leaves the completed day intact");
    }

    private void verifyHistory() {
        assertDay(app, prior.minusDays(1), Status.ABSENT, null, null);
        assertDay(app, prior, Status.ACTIVE, prior, EARLIER);
        assertDay(app, day, Status.ABSENT, null, null);
        assertDay(app, day.plusDays(1), Status.ABSENT, null, null);
        assertDay(app, future, Status.ACTIVE, future, RESERVED);
        assertDay(app, future.plusDays(1), Status.ACTIVE, future, RESERVED);
        require(meals.day(day).meals().size() == 2 && meals.day(day).completion() == MealLog.DayCompletion.COMPLETE
                && MealIntake.from(meals.day(prior)).total(Nutrient.CALORIES).sum().compareTo(new BigDecimal("900")) == 0,
                "completed and historical meal totals survived all goal changes");
    }

    private void physicalCorruption(MealActivity meal) throws Exception {
        File path = NutritionGoalStore.path(app);
        require(!path.exists(), "empty goal lookup must not create the file");
        require(path.getParentFile().isDirectory() || path.getParentFile().mkdirs(), "synthetic database directory");
        byte[] original = "synthetic non-SQLite goal file".getBytes(StandardCharsets.UTF_8);
        Files.write(path.toPath(), original);
        failWithoutMutation(app, day, original);
        click(meal, R.id.meal_today);
        awaitText(meal, R.id.nutrition_goal_summary_status, R.string.nutrition_goal_unreadable);
        awaitEnabled(meal, R.id.meal_add);
        NutritionGoalActivity editor = openEditor(meal, false);
        awaitText(editor, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_unreadable);
        click(editor, R.id.nutrition_goal_retry);
        awaitText(editor, R.id.nutrition_goal_editor_status, R.string.nutrition_goal_unreadable);
        click(editor, R.id.nutrition_goal_cancel);
        runner.screen(MealActivity.class);
        awaitText(meal, R.id.nutrition_goal_summary_status, R.string.nutrition_goal_unreadable);
        require(Arrays.equals(original, Files.readAllBytes(path.toPath())) && path.delete(),
                "remove only the test's unchanged corrupt fixture after reopening");
        click(meal, R.id.meal_today);
        awaitText(meal, R.id.nutrition_goal_summary_status, R.string.nutrition_goal_absent);
    }

    private void firstPublication() {
        File path = NutritionGoalStore.path(app);
        AtomicInteger clockReads = new AtomicInteger();
        SaveResult aborted = NutritionGoalStore.write(app, day, TODAY, () -> {
            if (clockReads.incrementAndGet() < 3) return day;
            File[] pending = path.getParentFile().listFiles((dir, name) -> name.endsWith(".pending"));
            require(pending != null && pending.length == 1 && rowCount(pending[0]) == 1 && !path.exists(),
                    "first transaction is committed to the pending file before the clock changes");
            assertDay(app, day, Status.ABSENT, null, null);
            return day.plusDays(1);
        });
        require(aborted == SaveResult.DATE_CHANGED && clockReads.get() == 3 && !path.exists(),
                "first transaction aborts publication and stays absent on reopen");
        assertDay(app, day, Status.ABSENT, null, null);

        Context firstClear = isolated("clear");
        File cleared = NutritionGoalStore.path(firstClear);
        require(!cleared.exists(), "clear fixture starts without a file");
        clockReads.set(0);
        require(NutritionGoalStore.clear(firstClear, day, () -> clockReads.incrementAndGet() < 3
                ? day : day.plusDays(1)) == SaveResult.DATE_CHANGED && !cleared.exists(),
                "first clear obeys the same publication check");
        require(NutritionGoalStore.clear(firstClear, day) == SaveResult.SAVED && rowCount(cleared) == 1,
                "a successful first clear publishes a single unset row");
        assertDay(firstClear, day, Status.ABSENT, null, null);
    }

    private void malformedStorage() throws Exception {
        Context unsupported = isolated("version");
        File unsupportedPath = NutritionGoalStore.path(unsupported);
        require(NutritionGoalStore.write(unsupported, day, TODAY) == SaveResult.SAVED, "schema version seed");
        try (SQLiteDatabase db = open(unsupportedPath, SQLiteDatabase.OPEN_READWRITE)) {
            db.setVersion(8);
        }
        failWithoutMutation(unsupported, day, Files.readAllBytes(unsupportedPath.toPath()));

        Context damagedSchema = isolated("schema");
        File schemaPath = NutritionGoalStore.path(damagedSchema);
        require(NutritionGoalStore.write(damagedSchema, day, TODAY) == SaveResult.SAVED, "schema shape seed");
        try (SQLiteDatabase db = open(schemaPath, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("ALTER TABLE nutrition_goals RENAME COLUMN fat_g TO wrong_unit");
        }
        failWithoutMutation(damagedSchema, day, Files.readAllBytes(schemaPath.toPath()));

        Context extraConstraint = isolated("purpose-uniqueness");
        File constraintPath = NutritionGoalStore.path(extraConstraint);
        require(NutritionGoalStore.write(extraConstraint, prior, TODAY, () -> prior) == SaveResult.SAVED,
                "uniqueness fixture starts with a valid previous row of the same purpose");
        try (SQLiteDatabase db = open(constraintPath, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE UNIQUE INDEX unique_goal_purpose ON NUTRITION_GOALS(purpose)");
        }
        byte[] constrained = Files.readAllBytes(constraintPath.toPath());
        require(NutritionGoalStore.readNextAfter(extraConstraint, prior.minusDays(1)).unreadable(),
                "scheduled lookup rejects unsupported uniqueness");
        failWithoutMutation(extraConstraint, future, constrained);
        try (SQLiteDatabase db = open(constraintPath, SQLiteDatabase.OPEN_READONLY);
             Cursor rows = db.rawQuery("SELECT effective_day, purpose, calories_kcal FROM nutrition_goals", null)) {
            require(rows.moveToFirst() && rows.getLong(0) == prior.toEpochDay()
                            && TODAY.purpose().name().equals(rows.getString(1))
                            && TODAY.calories().toPlainString().equals(rows.getString(2)) && !rows.moveToNext(),
                    "write and clear rejection preserve the previous date and its goal");
        }

        Context badRows = isolated("rows");
        File rowPath = NutritionGoalStore.path(badRows);
        require(NutritionGoalStore.write(badRows, prior, EARLIER, () -> prior) == SaveResult.SAVED,
                "malformed fixture starts with an independent valid previous row");
        try (SQLiteDatabase db = open(rowPath, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("INSERT INTO nutrition_goals (effective_day, purpose, calories_kcal) VALUES (?, ?, ?)",
                    new Object[]{day.toEpochDay(), "INVALID_PURPOSE", "2000"});
            db.execSQL("INSERT INTO nutrition_goals (effective_day, purpose, calories_kcal) VALUES (?, ?, ?)",
                    new Object[]{future.toEpochDay(), Purpose.FITNESS.name(), "1400 kcal"});
        }
        byte[] rows = Files.readAllBytes(rowPath.toPath());
        assertDay(badRows, prior, Status.ACTIVE, prior, EARLIER);
        require(NutritionGoalStore.readNextAfter(badRows, prior).unreadable(),
                "a damaged scheduled change does not erase the applied goal");
        failWithoutMutation(badRows, day, rows);
        failWithoutMutation(badRows, future, rows);
        assertDay(badRows, prior, Status.ACTIVE, prior, EARLIER);
        require(rowCount(rowPath) == 3, "failed mutations preserve all original rows");
    }

    private void failWithoutMutation(Context context, LocalDate date, byte[] original) throws Exception {
        assertDay(context, date, Status.UNREADABLE, null, null);
        require(NutritionGoalStore.write(context, date, TODAY) == SaveResult.FAILED, "reject overwriting damaged data");
        require(NutritionGoalStore.clear(context, date) == SaveResult.FAILED, "reject clearing damaged data");
        assertDay(context, date, Status.UNREADABLE, null, null);
        require(Arrays.equals(original, Files.readAllBytes(NutritionGoalStore.path(context).toPath())),
                "read, write rejection and clear rejection leave the existing file byte-for-byte intact");
    }

    private Context isolated(String fixture) {
        File root = new File(app.getCacheDir(), "nutrition-goal-" + fixture);
        return new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getDataDir() { return root; }
        };
    }

    private static SQLiteDatabase open(File file, int flags) {
        return SQLiteDatabase.openDatabase(file.getPath(), null, flags | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
    }

    private static int rowCount(File file) {
        try (SQLiteDatabase db = open(file, SQLiteDatabase.OPEN_READONLY);
             Cursor rows = db.rawQuery("SELECT count(*) FROM nutrition_goals", null)) {
            require(rows.moveToFirst(), "fixture row count is readable");
            return rows.getInt(0);
        }
    }

    private static void assertDay(Context context, LocalDate day, Status status, LocalDate applied, NutritionGoal goal) {
        var expected = new NutritionGoalStore.DayGoal(day, status, applied, goal);
        require(expected.equals(NutritionGoalStore.readForDay(context, day)), "expected dated lookup " + expected);
    }

    private long addMeal(LocalDate date, MealLog.Slot slot, String name, String calories) {
        MealLog.Food food = new MealLog.FoodInput(name, "1", "인분", null).withManualNutrition(
                new MealLog.Nutrients(new BigDecimal(calories), null, BigDecimal.ZERO, null, null, null, null, null, null));
        return meals.create(meals.day(date).revision(), new MealLog.Entry(date, slot, List.of(food)),
                ZoneId.systemDefault(), Instant.now());
    }

    private void seedWorkoutGoals() {
        try (CoachingStore coaching = new CoachingStore(app); WorkoutStore workouts = new WorkoutStore(app)) {
            coaching.saveGoal(CoachingStore.GROWTH);
            new DailyGoals(workouts).save(exercise, day, WORKOUT_GOAL);
        }
    }

    private void verifyWorkoutGoals() {
        try (CoachingStore coaching = new CoachingStore(app); WorkoutStore workouts = new WorkoutStore(app)) {
            require(CoachingStore.GROWTH.equals(coaching.goal())
                    && WORKOUT_GOAL.equals(new DailyGoals(workouts).target(exercise, day)),
                    "exercise purpose and daily workout goal are independent");
        }
    }

    private MealActivity openMeal() throws Exception {
        runner.startActivitySync(app.getPackageManager().getLaunchIntentForPackage(app.getPackageName()));
        DashboardActivity home = runner.screen(DashboardActivity.class);
        runner.tap(home.findViewById(R.id.tab_meal));
        return runner.screen(MealActivity.class);
    }

    private NutritionGoalActivity openEditor(MealActivity meal) throws Exception {
        return openEditor(meal, true);
    }

    private NutritionGoalActivity openEditor(MealActivity meal, boolean editable) throws Exception {
        click(meal, R.id.nutrition_goal_manage);
        NutritionGoalActivity editor = runner.screen(NutritionGoalActivity.class);
        if (editable) awaitEnabled(editor, R.id.nutrition_goal_save);
        return editor;
    }

    private AlertDialog waitForDialog(Activity activity) throws Exception {
        var field = activity.getClass().getDeclaredField("dialog");
        field.setAccessible(true);
        runner.await(() -> field.get(activity) instanceof AlertDialog dialog && dialog.isShowing(),
                "expected open dialog");
        return runner.ui(() -> (AlertDialog) field.get(activity));
    }

    private void pick(Activity activity, LocalDate chosen) throws Exception {
        DatePickerDialog picker = (DatePickerDialog) waitForDialog(activity);
        runner.runOnMainSync(() -> {
            picker.getDatePicker().updateDate(chosen.getYear(), chosen.getMonthValue() - 1, chosen.getDayOfMonth());
            picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
    }

    private AlertDialog confirmation(Activity activity, LocalDate day) throws Exception {
        AlertDialog dialog = waitForDialog(activity);
        require(runner.ui(() -> TabsMyPageFlowTest.descendant(dialog.getWindow().getDecorView(), TextView.class,
                label -> label.getText().toString().contains(day.toString())) != null),
                "confirmation names the exact application date");
        return dialog;
    }

    private void confirm(Activity activity, LocalDate day, boolean cancel) throws Exception {
        AlertDialog dialog = confirmation(activity, day);
        runner.runOnMainSync(() -> dialog.getButton(
                cancel ? AlertDialog.BUTTON_NEGATIVE : AlertDialog.BUTTON_POSITIVE).performClick());
    }

    private void paste(Activity activity, int id, String value) {
        runner.runOnMainSync(() -> {
            var input = field(activity, id).getText();
            input.replace(0, input.length(), value);
        });
    }

    private void click(Activity activity, int id) throws Exception {
        awaitEnabled(activity, id);
        runner.ui(() -> activity.findViewById(id).performClick());
        runner.waitForIdleSync();
    }

    private void awaitEnabled(Activity activity, int id) throws Exception {
        runner.await(() -> activity.findViewById(id) != null && activity.findViewById(id).isEnabled(),
                "enabled " + app.getResources().getResourceEntryName(id));
    }

    private void awaitText(Activity activity, int id, int message) throws Exception {
        awaitText(activity, id, app.getString(message));
    }

    private void awaitText(Activity activity, int id, String value) throws Exception {
        runner.await(() -> text(activity, id).contains(value), "expected UI text " + value);
    }

    private static EditText field(Activity activity, int id) {
        return activity.findViewById(id);
    }

    private static String text(Activity activity, int id) {
        View view = activity.findViewById(id);
        // Once a meal is saved, its amounts and the day's targets share the same lines.
        if (view == null && id == R.id.nutrition_goal_targets) view = activity.findViewById(R.id.meal_day_totals);
        return view == null || !view.isShown() ? "" : TabsMyPageFlowTest.lines(view);
    }
}
