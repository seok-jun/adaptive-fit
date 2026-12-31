package org.adaptivefit.mobile;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.adaptivefit.mobile.MealLog.Entry;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.MealLog.Slot;
import org.adaptivefit.mobile.MealLog.Source;

import static org.adaptivefit.mobile.TabsMyPageFlowTest.require;

final class MealNutritionFlowTest {
    private static final String EGG = "달걀_삶은것";
    private static final String PRODUCT = "강두유 마카다미아 호두와 아몬드 두유";
    private static final String DEMO = "합성 환산 음식";
    private static final String MANUAL = "합성 직접 입력 식품";
    private static final String FIRST_DATE = "2025-12-23";
    private static final String SECOND_DATE = "2025-12-30";
    private static final String RATIO = "75 g / 100 g";

    private final TabsMyPageFlowTest runner;
    private final Context app;
    private final MealStore store;
    private final LocalDate today = LocalDate.now();
    private final LocalDate yesterday = today.minusDays(1);

    MealNutritionFlowTest(TabsMyPageFlowTest runner, Context app) {
        this.runner = runner;
        this.app = app;
        store = new MealStore(app);
    }

    void beforeRestart() throws Exception {
        verifyAsset();
        MealActivity meal = openMeal();
        MealNutrition bundled = readCatalog(meal);
        mixedMeal(meal, bundled);
        staleLookups(meal, bundled);
        snapshotsBeforeRestart(meal);
    }

    void afterRestart() throws Exception {
        MealActivity meal = openMeal();
        List<Food> mixed = store.day(today).meals().get(0).entry().foods();
        require(mixed.size() == 3 && decimalEquals(mixed.get(1).nutrients().calories(), "108.75")
                && decimalEquals(mixed.get(2).nutrients().calories(), "44.25"), "mixed meal survives force stop");
        MealLog.Meal before = store.day(yesterday).meals().get(0);
        pickDay(meal, R.id.meal_list_date, yesterday);
        verifySnapshots(meal);
        replaceCatalog(meal, () -> fixture(SECOND_DATE, "240"));
        click(meal, R.id.meal_add, 0);
        edit(meal, 0, DEMO, "75", "g");
        pick(meal, 0, "R-fixture");
        awaitText(meal, R.id.meal_nutrition_preview, 0, "180 kcal");
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        require(store.status(before.id()).meal().equals(before), "new catalog leaves older database rows unchanged");
        var entries = store.day(yesterday).meals();
        require(entries.size() == 2, "old and new version coexist");
        Food updated = entries.stream().filter(entry -> entry.id() != before.id()).findFirst().orElseThrow()
                .entry().foods().get(0);
        require(decimalEquals(updated.nutrients().calories(), "180")
                && updated.source().dataVersion().contains(SECOND_DATE)
                && MealNutrition.showsConversion(updated), "explicit replacement selection records new version");
        verifySnapshots(meal);
    }

    void offlineEntryAndCopy() throws Exception {
        MealActivity meal = openMeal();
        click(meal, R.id.meal_add, 0);
        runner.runOnMainSync(() -> {
            ((EditText) view(meal, R.id.meal_food_name, 0)).setText(MANUAL);
            ((EditText) view(meal, R.id.meal_food_amount, 0)).setText("1");
            ((Spinner) view(meal, R.id.meal_slot, 0)).setSelection(Slot.LUNCH.ordinal());
        });
        click(meal, R.id.meal_nutrition_lookup, 0);
        awaitText(meal, R.id.meal_nutrition_status, 0, "검색 결과가 없어요");
        awaitText(meal, R.id.meal_food_name, 0, MANUAL);
        awaitText(meal, R.id.meal_food_unit, 0, "인분");

        click(meal, R.id.meal_food_add, 0);
        edit(meal, 1, "달걀 삶은", "75", "g");
        pick(meal, 1, "R210-003000046-0000");
        awaitText(meal, R.id.meal_food_name, 1, EGG);
        awaitText(meal, R.id.meal_nutrition_preview, 1, "108.75 kcal");
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        var initial = store.day(today).meals().get(0);
        require(initial.entry().slot() == Slot.LUNCH, "source slot is saved");
        require(initial.entry().foods().get(0).nutrients().equals(Nutrients.UNKNOWN),
                "name and amount save with unknown nutrition");

        click(meal, R.id.meal_edit, 0);
        click(meal, R.id.meal_nutrition_edit, 0);
        AlertDialog manual = waitForDialog(meal);
        runner.runOnMainSync(() -> {
            ((EditText) manual.findViewById(R.id.meal_manual_calories)).setText("120");
            ((EditText) manual.findViewById(R.id.meal_manual_carbohydrate)).setText("0");
            manual.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        awaitText(meal, R.id.meal_nutrition_preview, 0, "열량 120 kcal");
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        var source = store.status(initial.id()).meal();
        require(decimalEquals(source.entry().foods().get(0).nutrients().carbohydrate(), "0")
                && source.entry().foods().get(0).nutrients().protein() == null
                && source.entry().foods().get(0).source().equals(Source.UNKNOWN),
                "manual zero, omitted protein and absent provider are distinct");

        pickDay(meal, R.id.meal_list_date, yesterday);
        click(meal, R.id.meal_recent, 0);
        select(waitForDialog(meal), EGG);
        awaitText(meal, R.id.meal_edit_date, 0, MealActivity.dayLabel(yesterday));
        require(runner.ui(() -> ((Spinner) view(meal, R.id.meal_slot, 0)).getSelectedItemPosition())
                == Slot.LUNCH.ordinal(), "copy inherits the source slot");
        click(meal, R.id.meal_cancel, 0);
        awaitList(meal);
        require(store.day(yesterday).meals().isEmpty(), "cancel never writes a copy");

        click(meal, R.id.meal_recent, 0);
        select(waitForDialog(meal), EGG);
        editDate(meal, today);
        editDate(meal, yesterday);
        click(meal, R.id.meal_food_half, 0);
        click(meal, R.id.meal_food_half, 1);
        awaitText(meal, R.id.meal_food_amount, 0, "0.5");
        awaitText(meal, R.id.meal_food_amount, 1, "37.5");
        click(meal, R.id.meal_nutrition_lookup, 1);
        AlertDialog reconfirm = waitForDialog(meal);
        require(runner.ui(() -> candidateIndex(reconfirm.getListView(), "전에 저장한 기준 자료") == 0),
                "same catalog source is available to reconfirm");
        select(reconfirm, "R210-003000046-0000");
        awaitText(meal, R.id.meal_nutrition_preview, 1, "54.375 kcal");
        runner.runOnMainSync(() -> ((Spinner) view(meal, R.id.meal_slot, 0)).setSelection(Slot.SNACK.ordinal()));
        runner.waitForIdleSync();
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        require(store.status(source.id()).meal().equals(source), "copy leaves the complete source row intact");
        verifyOfflineCopy();
    }

    void offlineCopyAfterRestart() throws Exception {
        MealActivity meal = openMeal();
        verifyOfflineCopy();
        pickDay(meal, R.id.meal_list_date, yesterday);
        awaitText(meal, R.id.meal_nutrition_saved, 1, "37.5 g / 100 g");
    }

    private void verifyOfflineCopy() {
        var originalDay = store.day(today).meals();
        var copiedDay = store.day(yesterday).meals();
        require(originalDay.size() == 1 && copiedDay.size() == 1, "one meal per date");
        var source = originalDay.get(0);
        var copy = copiedDay.get(0);
        require(source.id() != copy.id() && source.entry().slot() == Slot.LUNCH
                && copy.entry().slot() == Slot.SNACK, "copy has new identity and editable slot");
        var sourceFoods = source.entry().foods();
        var copyFoods = copy.entry().foods();
        require(sourceFoods.size() == 2 && copyFoods.size() == 2, "copy keeps food order and all rows");
        require(decimalEquals(sourceFoods.get(0).amount(), "1") && decimalEquals(copyFoods.get(0).amount(), "0.5")
                && decimalEquals(sourceFoods.get(0).nutrients().calories(), "120")
                && copyFoods.get(0).nutrients().equals(Nutrients.UNKNOWN), "changed portion has no stale manual values");
        require(decimalEquals(sourceFoods.get(1).amount(), "75") && decimalEquals(copyFoods.get(1).amount(), "37.5")
                && decimalEquals(sourceFoods.get(1).nutrients().calories(), "108.75")
                && decimalEquals(copyFoods.get(1).nutrients().calories(), "54.375")
                && copyFoods.get(1).source().equals(sourceFoods.get(1).source()), "reconfirmed catalog proof is accurate");
    }

    private void mixedMeal(MealActivity meal, MealNutrition bundled) throws Exception {
        click(meal, R.id.meal_add, 0);
        edit(meal, 0, MANUAL, "1", "개");
        click(meal, R.id.meal_nutrition_lookup, 0);
        awaitText(meal, R.id.meal_nutrition_status, 0, "검색 결과가 없어요");
        replaceCatalog(meal, () -> { throw new IOException("fixture"); });
        click(meal, R.id.meal_nutrition_lookup, 0);
        awaitText(meal, R.id.meal_nutrition_status, 0, "영양자료를 열지 못했어요");
        setCatalog(meal, bundled);

        click(meal, R.id.meal_food_add, 0);
        edit(meal, 1, EGG, "75", "g");
        pick(meal, 1, "R210-003000046-0000");
        awaitText(meal, R.id.meal_nutrition_preview, 1, "145 kcal");
        awaitText(meal, R.id.meal_nutrition_preview, 1, "108.75 kcal");
        runner.runOnMainSync(() -> ((EditText) view(meal, R.id.meal_food_unit, 1)).setText("ml"));
        awaitText(meal, R.id.meal_nutrition_preview, 1, "기준 단위는 g");
        require(runner.ui(() -> !((TextView) view(meal, R.id.meal_nutrition_preview, 1))
                .getText().toString().contains("섭취량으로 환산")), "incompatible mL never previews grams");
        runner.runOnMainSync(() -> ((EditText) view(meal, R.id.meal_food_unit, 1)).setText(""));
        awaitText(meal, R.id.meal_nutrition_preview, 1, "단위 g를 입력");
        runner.runOnMainSync(() -> ((EditText) view(meal, R.id.meal_food_unit, 1)).append("g"));
        awaitText(meal, R.id.meal_nutrition_preview, 1, "108.75 kcal");
        edit(meal, 1, EGG, "50", "g");
        awaitText(meal, R.id.meal_nutrition_preview, 1, "72.5 kcal");
        edit(meal, 1, EGG, "75", "g");

        click(meal, R.id.meal_food_add, 0);
        edit(meal, 2, PRODUCT, "75", "g");
        click(meal, R.id.meal_nutrition_lookup, 2);
        AlertDialog choices = waitForDialog(meal);
        require(runner.ui(() -> choices.getListView().getCount() == 2
                && candidateIndex(choices.getListView(), "20200401439349") >= 0
                && candidateIndex(choices.getListView(), "20080395120906") >= 0), "same name shows two product identities");
        require(runner.ui(() -> view(meal, R.id.meal_nutrition_preview, 2).getVisibility() == View.GONE),
                "no product chosen automatically");
        select(choices, "20200401439349");
        awaitText(meal, R.id.meal_nutrition_preview, 2, "기준 단위는 mL");
        runner.runOnMainSync(() -> {
            EditText unit = (EditText) view(meal, R.id.meal_food_unit, 2);
            unit.setText("");
            unit.append("m");
        });
        awaitText(meal, R.id.meal_nutrition_preview, 2, "기준 단위는 mL");
        require(runner.ui(() -> !((TextView) view(meal, R.id.meal_nutrition_preview, 2))
                .getText().toString().contains("섭취량으로 환산")), "partial unit never previews a conversion");
        runner.runOnMainSync(() -> ((EditText) view(meal, R.id.meal_food_unit, 2)).append("l"));
        awaitText(meal, R.id.meal_nutrition_preview, 2, "44.25 kcal");
        click(meal, R.id.meal_save, 0);
        awaitList(meal);

        var saved = store.day(today).meals().get(0).entry().foods();
        require(saved.size() == 3 && "MANUAL".equals(saved.get(0).method())
                && saved.get(0).nutrients().equals(Nutrients.UNKNOWN)
                && saved.get(0).source().equals(Source.UNKNOWN), "no match and failed lookup keep manual input");
        require("R210-003000046-0000".equals(saved.get(1).source().dataId())
                && decimalEquals(saved.get(1).nutrients().calories(), "108.75")
                && "STANDARD".equals(saved.get(1).source().kind()), "standard record matches bundled row");
        require("P109-500050200-0615".equals(saved.get(2).source().dataId())
                && decimalEquals(saved.get(2).nutrients().calories(), "44.25")
                && "PRODUCT".equals(saved.get(2).source().kind())
                && "mL".equals(saved.get(2).unit()), "chosen product and mL match bundled row");
        require(saved.get(1).source().recognition().equals(MealNutrition.CONVERTED), "explicit selection is marked");
        awaitText(meal, R.id.meal_nutrition_saved, 1, RATIO);
        awaitText(meal, R.id.meal_nutrition_saved, 2, "75 mL / 100 mL");
    }

    private void staleLookups(MealActivity meal, MealNutrition bundled) throws Exception {
        click(meal, R.id.meal_add, 0);
        edit(meal, 0, DEMO, "75", "g");
        delayedLookup(meal, 0, () -> uncheckedEdit(meal, 0, MANUAL, "75", "g"));
        click(meal, R.id.meal_food_add, 0);
        edit(meal, 1, DEMO, "75", "g");
        delayedLookup(meal, 1, () -> {
            view(meal, R.id.meal_food_remove, 1).performClick();
            view(meal, R.id.meal_food_add, 0).performClick();
            uncheckedEdit(meal, 1, DEMO, "75", "g");
        });
        replaceCatalog(meal, () -> fixture(FIRST_DATE, "200"));
        click(meal, R.id.meal_nutrition_lookup, 1);
        AlertDialog oldChoices = waitForDialog(meal);
        edit(meal, 1, MANUAL, "76", "g");
        require(runner.ui(() -> !oldChoices.isShowing()), "changing name closes the old picker");
        select(oldChoices, "R-fixture");
        require(runner.ui(() -> view(meal, R.id.meal_nutrition_preview, 1).getVisibility() == View.GONE),
                "late selection does not attach previous evidence");
        edit(meal, 1, DEMO, "75", "g");
        pick(meal, 1, "R-fixture");
        awaitText(meal, R.id.meal_nutrition_preview, 1, "150 kcal");
        edit(meal, 1, MANUAL, "76", "g");
        require(runner.ui(() -> view(meal, R.id.meal_nutrition_preview, 1).getVisibility() == View.GONE),
                "editing name clears the already selected candidate");
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        var listing = store.day(today);
        var manual = listing.meals().stream().filter(entry -> entry.entry().foods().size() == 2).findFirst().orElseThrow();
        for (Food food : manual.entry().foods()) {
            require(food.name().equals(MANUAL) && food.source().equals(Source.UNKNOWN)
                    && food.nutrients().equals(Nutrients.UNKNOWN), "stale results never become saved evidence");
        }
        store.delete(listing.revision(), manual.id());
        setCatalog(meal, bundled);
        click(meal, R.id.meal_today, 0);
        awaitList(meal);
    }

    private void delayedLookup(MealActivity meal, int row, Runnable change) throws Exception {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        replaceCatalog(meal, () -> {
            reading.countDown();
            try {
                if (!release.await(8, TimeUnit.SECONDS)) throw new IOException("fixture timeout");
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException("fixture interrupted");
            }
            return fixture(FIRST_DATE, "200");
        });
        try {
            click(meal, R.id.meal_nutrition_lookup, row);
            require(reading.await(5, TimeUnit.SECONDS), "lookup reaches delayed asset off the main thread");
            runner.runOnMainSync(change);
        } finally {
            release.countDown();
        }
        var queue = MealActivity.class.getDeclaredField("CATALOG");
        queue.setAccessible(true);
        ((ExecutorService) queue.get(null)).submit(() -> {}).get(5, TimeUnit.SECONDS);
        runner.waitForIdleSync();
        require(runner.ui(() -> dialog(meal) == null
                && view(meal, R.id.meal_nutrition_status, row).getVisibility() == View.GONE
                && view(meal, R.id.meal_nutrition_preview, row).getVisibility() == View.GONE),
                "late asset result cannot bind to a renamed or reused row");
    }

    private void snapshotsBeforeRestart(MealActivity meal) throws Exception {
        replaceCatalog(meal, () -> fixture(FIRST_DATE, "200"));
        Source basis = readCatalog(meal).lookup(DEMO).get(0).source();
        Food legacy = oldFood(DEMO, "g", "CATALOG", basis, "구형 인식", "구형 보정");
        Food nullRecognition = oldFood(DEMO, "g", "CATALOG", basis, null, null);
        Food oldPieces = oldFood("합성 개수 기록", "개", "CATALOG", basis, "이전 자료", null);
        Food oldLabel = oldFood("합성 표시값", "g", "label", new Source("LABEL", null, null, null,
                BigDecimal.ONE, "개", null, null, null), "포장 표시", null);
        Food oldAi = oldFood("합성 추정값", "g", "AI_ESTIMATE", Source.UNKNOWN, "합성 인식", null);
        long revision = store.day(today).revision();
        LocalDate originalDay = yesterday.minusDays(1);
        long id = store.create(revision, new Entry(originalDay, Slot.LUNCH,
                List.of(legacy, nullRecognition, oldPieces, oldLabel, oldAi)), ZoneId.systemDefault(), Instant.now());
        pickDay(meal, R.id.meal_list_date, originalDay);
        click(meal, R.id.meal_edit, 0);
        click(meal, R.id.meal_food_add, 0);
        edit(meal, 5, DEMO, "75", "g");
        pick(meal, 5, "R-fixture");
        awaitText(meal, R.id.meal_nutrition_preview, 5, "150 kcal");
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        List<Food> saved = store.status(id).meal().entry().foods();
        require(saved.subList(0, 5).equals(List.of(legacy, nullRecognition, oldPieces, oldLabel, oldAi))
                && decimalEquals(saved.get(5).nutrients().calories(), "150")
                && MealNutrition.showsConversion(saved.get(5)), "new conversion coexists with equivalent legacy snapshots");
        verifySnapshots(meal);

        click(meal, R.id.meal_edit, 0);
        edit(meal, 5, DEMO, "50", "g");
        click(meal, R.id.meal_nutrition_lookup, 5);
        AlertDialog chooser = waitForDialog(meal);
        require(runner.ui(() -> candidateIndex(chooser.getListView(), "전에 저장한 기준 자료") == 0),
                "amount edit offers the identical catalog version for reconfirmation");
        select(chooser, "R-fixture");
        awaitText(meal, R.id.meal_nutrition_preview, 5, "100 kcal");
        click(meal, R.id.meal_cancel, 0);
        awaitList(meal);
        require(store.status(id).meal().entry().foods().equals(saved), "cancel retains all stored snapshots");

        click(meal, R.id.meal_edit, 0);
        editDate(meal, yesterday);
        runner.runOnMainSync(() -> ((Spinner) view(meal, R.id.meal_slot, 0)).setSelection(Slot.SNACK.ordinal()));
        runner.waitForIdleSync();
        click(meal, R.id.meal_save, 0);
        awaitList(meal);
        MealLog.Entry moved = store.status(id).meal().entry();
        require(moved.day().equals(yesterday) && moved.slot() == Slot.SNACK && moved.foods().equals(saved)
                && store.day(originalDay).meals().isEmpty(), "date and slot edits preserve v1 snapshots");
    }

    private void verifySnapshots(MealActivity meal) throws Exception {
        require(runner.ui(() -> {
            List<View> values = matches(meal, R.id.meal_nutrition_saved);
            List<String> lines = values.stream().map(v -> ((TextView) v).getText().toString()).toList();
            return lines.stream().filter(line -> line.contains("R-fixture") && line.contains(FIRST_DATE)
                    && line.contains(RATIO) && line.contains("150 kcal")).count() == 1
                    && lines.stream().filter(line -> line.contains("R-fixture") && line.contains("140 kcal")
                        && !line.contains("환산 근거")).count() == 3
                    && lines.stream().anyMatch(line -> line.contains("구형 인식") && line.contains("구형 보정"))
                    && lines.stream().anyMatch(line -> line.contains("제품 표시값") && line.contains("기준량 1 개"))
                    && lines.stream().anyMatch(line -> line.contains("AI 추정"));
        }), "saved evidence differentiates marked conversion, legacy recognition, label and AI");
    }

    private void verifyAsset() throws Exception {
        try (InputStream stream = app.getAssets().open(MealNutrition.ASSET)) {
            String data = new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder hash = new StringBuilder();
            for (byte b : digest) hash.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            require(hash.toString().equals("e7fd24bd7a4ac26eeeeb3ce83e3caba2ff8fb20fdc6810467299db0ca11b4f9f")
                    && data.lines().filter(line -> line.startsWith("STANDARD\t")).count() == 1835
                    && data.lines().filter(line -> line.startsWith("PRODUCT\t")).count() == 3263,
                    "packaged public dataset matches the reviewed LF content");
        }
    }

    private static Food oldFood(String name, String unit, String method, Source basis, String recognition, String correction) {
        return new Food(name, new BigDecimal("75"), unit, method,
                new Nutrients(new BigDecimal("140"), null, BigDecimal.ZERO, null, null, null, null, null, null),
                new Source(basis.kind(), basis.provider(), basis.dataId(), basis.dataVersion(), basis.basisAmount(),
                        basis.basisUnit(), basis.link(), recognition, correction));
    }

    private static boolean decimalEquals(BigDecimal value, String expected) {
        return value != null && value.compareTo(new BigDecimal(expected)) == 0;
    }

    private static ByteArrayInputStream fixture(String date, String calories) {
        String data = MealNutrition.HEADER + "\nSTANDARD\tR-fixture\t" + DEMO + "\t\t\t" + date
                + "\t100g\t" + calories + "\t7\t0\t\t\t\t\t10\t";
        return new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
    }

    private MealActivity openMeal() throws Exception {
        runner.startActivitySync(app.getPackageManager().getLaunchIntentForPackage(app.getPackageName()));
        var home = runner.screen(DashboardActivity.class);
        runner.tap(home.findViewById(R.id.tab_meal));
        MealActivity meal = runner.screen(MealActivity.class);
        awaitList(meal);
        return meal;
    }

    private void awaitList(MealActivity meal) throws Exception {
        runner.await(() -> {
            View add = meal.findViewById(R.id.meal_add);
            return add != null && add.isEnabled();
        }, "latest meal list available");
    }

    private void pickDay(MealActivity meal, int button, LocalDate date) throws Exception {
        chooseDate(meal, button, date);
        awaitList(meal);
    }

    private void chooseDate(MealActivity meal, int button, LocalDate date) throws Exception {
        click(meal, button, 0);
        var picker = (DatePickerDialog) waitForDialog(meal);
        runner.runOnMainSync(() -> {
            picker.getDatePicker().updateDate(date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth());
            picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
    }

    private void editDate(MealActivity meal, LocalDate date) throws Exception {
        chooseDate(meal, R.id.meal_edit_date, date);
        awaitText(meal, R.id.meal_edit_date, 0, MealActivity.dayLabel(date));
    }

    private void edit(MealActivity meal, int row, String name, String amount, String unit) {
        runner.runOnMainSync(() -> uncheckedEdit(meal, row, name, amount, unit));
    }

    private static void uncheckedEdit(MealActivity meal, int row, String name, String amount, String unit) {
        ((EditText) view(meal, R.id.meal_food_name, row)).setText(name);
        ((EditText) view(meal, R.id.meal_food_amount, row)).setText(amount);
        ((EditText) view(meal, R.id.meal_food_unit, row)).setText(unit);
    }

    private void click(MealActivity meal, int id, int index) throws Exception {
        runner.await(() -> {
            List<View> controls = matches(meal, id);
            return controls.size() > index && controls.get(index).isEnabled();
        }, "enabled " + app.getResources().getResourceEntryName(id));
        runner.runOnMainSync(() -> view(meal, id, index).performClick());
        runner.waitForIdleSync();
    }

    private void awaitText(MealActivity meal, int id, int index, String expected) throws Exception {
        runner.await(() -> {
            List<View> views = matches(meal, id);
            return views.size() > index && views.get(index).isShown()
                    && ((TextView) views.get(index)).getText().toString().contains(expected);
        }, expected);
    }

    private void pick(MealActivity meal, int row, String key) throws Exception {
        click(meal, R.id.meal_nutrition_lookup, row);
        select(waitForDialog(meal), key);
    }

    private void select(AlertDialog dialog, String key) {
        runner.runOnMainSync(() -> {
            ListView list = dialog.getListView();
            int index = candidateIndex(list, key);
            require(index >= 0, "candidate " + key);
            list.performItemClick(list.getAdapter().getView(index, null, list), index, list.getItemIdAtPosition(index));
        });
        runner.waitForIdleSync();
    }

    private static int candidateIndex(ListView list, String key) {
        for (int i = 0; i < list.getCount(); i++) {
            if (list.getItemAtPosition(i).toString().contains(key)) return i;
        }
        return -1;
    }

    private AlertDialog waitForDialog(MealActivity meal) throws Exception {
        runner.await(() -> {
            AlertDialog dialog = dialog(meal);
            return dialog != null && dialog.isShowing();
        }, "food evidence picker or date picker");
        return runner.ui(() -> dialog(meal));
    }

    private static AlertDialog dialog(MealActivity meal) throws ReflectiveOperationException {
        var field = MealActivity.class.getDeclaredField("dialog");
        field.setAccessible(true);
        return (AlertDialog) field.get(meal);
    }

    private MealNutrition readCatalog(MealActivity meal) throws Exception {
        var field = MealActivity.class.getDeclaredField("nutrition");
        field.setAccessible(true);
        return runner.ui(() -> (MealNutrition) field.get(meal));
    }

    private void replaceCatalog(MealActivity meal, MealNutrition.Asset asset) throws Exception {
        setCatalog(meal, new MealNutrition(asset));
    }

    private void setCatalog(MealActivity meal, MealNutrition catalog) throws Exception {
        var field = MealActivity.class.getDeclaredField("nutrition");
        field.setAccessible(true);
        runner.ui(() -> {
            field.set(meal, catalog);
            return null;
        });
    }

    private static View view(MealActivity meal, int id, int index) {
        return matches(meal, id).get(index);
    }

    private static List<View> matches(MealActivity meal, int id) {
        List<View> found = new ArrayList<>();
        collect(meal.getWindow().getDecorView(), id, found);
        return found;
    }

    private static void collect(View root, int id, List<View> found) {
        if (root.getId() == id) found.add(root);
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), id, found);
        }
    }
}
