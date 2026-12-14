package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Source;
import org.junit.Test;

public class MealNutritionTest {
    @Test public void scalesExactlyAndPreservesNullsAndZeros() throws IOException {
        var candidate = catalog("STANDARD\tR-test\t합성 음식\t\t\t2025-12-23\t100g"
                + "\t200\t20.001\t0\t\t5\t\t1.56\t10\t0.00").lookup(" \u00a0합성 음식\t").get(0);
        Food food = candidate.confirm(new FoodInput("합성 음식", "75", " g ", null));
        assertEquals("CATALOG", food.method());
        assertEquals("g", food.unit());
        assertDecimal("150", food.nutrients().calories());
        assertDecimal("15.00075", food.nutrients().carbohydrate());
        assertDecimal("0", food.nutrients().protein());
        assertNull(food.nutrients().fat());
        assertDecimal("3.75", food.nutrients().sugar());
        assertNull(food.nutrients().fiber());
        assertDecimal("1.17", food.nutrients().saturatedFat());
        assertDecimal("7.5", food.nutrients().sodium());
        assertDecimal("0", food.nutrients().cholesterol());
        assertEquals(MealNutrition.CONVERTED, food.source().recognition());
        assertNull(food.source().correction());
        assertTrue(MealNutrition.showsConversion(food));
        assertTrue(candidate.sameSource(food.source()));
        assertFalse(candidate.sameSource(new Source("STANDARD", food.source().provider(), "R-test",
                "이전 버전", new BigDecimal("100"), "g", null, null, null)));
    }

    @Test public void searchesNamesAndRequiresCompatibleUnits() throws IOException {
        var nutrition = catalog("STANDARD\tR-test\t합성 음식\t\t\t2025-12-23\t100g\t200\t\t\t\t\t\t\t\t",
                "PRODUCT\tP-test\t합성 음료\t제조사\t123\t2026-11-24\t100ml\t200\t\t\t\t\t\t\t\t",
                "PRODUCT\tP-second\t합성 음료\t다른 제조사\t456\t2026-11-24\t100mL\t205\t\t\t\t\t\t\t\t");
        assertEquals(3, nutrition.lookup("합성").size());
        assertEquals("R-test", nutrition.lookup("음식").get(0).id());
        assertTrue(nutrition.lookup(" \t").isEmpty());
        assertTrue(nutrition.lookup("합성  음식").isEmpty());
        var grams = nutrition.lookup("합성 음식").get(0);
        assertNull(grams.forInput(new FoodInput("합성 음식", "75", "mL", null)));
        assertNull(grams.forInput(new FoodInput("합성 음식", "75", "개", null)));
        assertNull(grams.forInput(new FoodInput("다른 음식", "75", "g", null)));
        assertNull(grams.forInput(new FoodInput("합성 음식", "0", "g", null)));
        assertNull(grams.forInput(new FoodInput("합성 음식", "3e2", "g", null)));
        assertNull(grams.forInput(new FoodInput("합성 음식", "2", "", null)));
        var drinks = nutrition.lookup("합성 음료");
        assertEquals(2, drinks.size());
        assertEquals("456", drinks.get(1).productNumber());
        assertNull(drinks.get(0).forInput(new FoodInput("합성 음료", "75", "g", null)));
        assertEquals("MANUAL", drinks.get(0).confirm(new FoodInput("합성 음료", "75", "g", null)).method());
        Food drink = drinks.get(0).confirm(new FoodInput("합성 음료", "75.125", " ML ", null));
        assertDecimal("150.25", drink.nutrients().calories());
        assertEquals("mL", drink.unit());
    }

    @Test public void ranksExactThenPrefixThenOtherMatches() throws IOException {
        var nutrition = catalog("STANDARD\tR-contains\t구운_두부\t\t\t2025-12-23\t100g"
                        + "\t200\t\t\t\t\t\t\t\t",
                "STANDARD\tR-prefix\t두부 조림\t\t\t2025-12-23\t100g"
                        + "\t200\t\t\t\t\t\t\t\t",
                "STANDARD\tR-exact\t두부\t\t\t2025-12-23\t100g"
                        + "\t200\t\t\t\t\t\t\t\t");
        assertEquals(java.util.List.of("R-exact", "R-prefix", "R-contains"),
                nutrition.lookup("두부").stream().map(MealNutrition.Candidate::id).toList());
        assertEquals("R-contains", nutrition.lookup("구운 두부").get(0).id());
    }

    @Test public void rejectsBadAssetRowsAndSurfacesLoadFailures() throws IOException {
        var nutrition = catalog("STANDARD\tR-good\t좋은 행\t\t\t2025-12-23\t100g\t200\t\t\t\t\t\t\t\t",
                "PRODUCT\tP-nomaker\t제조사 없음\t\t123\t2026-11-24\t100ml\t200\t\t\t\t\t\t\t\t",
                "PRODUCT\tP-nonumber\t번호 없음\t제조사\t\t2026-11-24\t100ml\t200\t\t\t\t\t\t\t\t",
                "STANDARD\tR-date\t날짜 오류\t\t\t2025-02-29\t100g\t200\t\t\t\t\t\t\t\t",
                "STANDARD\tR-unit\t단위 오류\t\t\t2025-12-23\t100개\t200\t\t\t\t\t\t\t\t",
                "STANDARD\tR-values\t값 오류\t\t\t2025-12-23\t100g\t-1\t\t\t\t\t\t\t\t",
                "OTHER\tR-kind\t종류 오류\t\t\t2025-12-23\t100g\t200\t\t\t\t\t\t\t\t",
                "STANDARD\tR-good\t중복 코드\t\t\t2025-12-23\t100g\t200\t\t\t\t\t\t\t\t",
                "too\tfew\tcolumns");
        assertEquals(1, nutrition.lookup("좋은 행").size());
        for (String name : new String[]{"제조사 없음", "번호 없음", "날짜 오류", "단위 오류", "값 오류",
                "종류 오류", "중복 코드"}) assertTrue(nutrition.lookup(name).isEmpty());
        var missing = new MealNutrition(() -> { throw new IOException("fixture"); });
        assertThrows(IOException.class, () -> missing.lookup("합성 음식"));
        var wrongHeader = new MealNutrition(() -> new ByteArrayInputStream(new byte[]{65, 10}));
        assertThrows(IOException.class, () -> wrongHeader.lookup("합성 음식"));
        assertThrows(IOException.class, () -> catalog("too\tfew\tcolumns").lookup("합성 음식"));
    }

    @Test public void displaysConversionOnlyForCompatibleMarkedCatalogSnapshots() throws IOException {
        var candidate = catalog("STANDARD\tR-test\t합성 음식\t\t\t2025-12-23\t100g"
                + "\t200\t\t\t\t\t\t\t\t").lookup("합성 음식").get(0);
        Food current = candidate.confirm(new FoodInput("합성 음식", "75", "g", null));
        assertTrue(MealNutrition.showsConversion(current));
        assertFalse(MealNutrition.showsConversion(withSource(current, "CATALOG", "STANDARD", "기존 인식", "g")));
        assertFalse(MealNutrition.showsConversion(withSource(current, "CATALOG", "STANDARD", null, "g")));
        assertFalse(MealNutrition.showsConversion(withSource(current, "CATALOG", "STANDARD",
                "FIT95_V2_USER_SELECTED_CONVERTED", "g")));
        assertFalse(MealNutrition.showsConversion(withSource(current, "CATALOG", "STANDARD", MealNutrition.CONVERTED, "mL")));
        assertFalse(MealNutrition.showsConversion(withSource(current, "CATALOG", "UNKNOWN", MealNutrition.CONVERTED, "g")));
        assertFalse(MealNutrition.showsConversion(withSource(current, "LABEL", "STANDARD", MealNutrition.CONVERTED, "g")));
    }

    @Test public void requiresExplicitPreparationAndInvalidatesSameNameAndWeight() throws IOException {
        var nutrition = catalog(
                "STANDARD\tR-dry\t국수_말린것\t\t\t2025-12-23\t100g\t368\t\t\t\t\t\t\t\t",
                "STANDARD\tR-cooked\t국수_말린것을 삶은것\t\t\t2025-12-23\t100g\t123\t\t\t\t\t\t\t\t",
                "STANDARD\tR-fresh\t국수_생것\t\t\t2025-12-23\t100g\t125\t\t\t\t\t\t\t\t",
                "STANDARD\tR-rice\t멥쌀밥_백미\t\t\t2025-12-23\t100g\t146\t\t\t\t\t\t\t\t",
                "PRODUCT\tP-hidden\t합성_건조\t합성제조\t123\t2026-11-24\t100g\t200\t\t\t\t\t\t\t\t");
        var basis = MealLog.Basis.DRY;
        var dry = nutrition.lookup("국수 말린것").get(0);
        var cooked = nutrition.lookup("국수 말린것을 삶은것").get(0);
        var dryInput = new FoodInput(dry.name(), "50", "g", null, basis);
        Food food = dry.confirm(dryInput);
        assertDecimal("184", food.nutrients().calories());
        assertEquals(basis, food.basis());
        assertEquals("R-dry", food.source().dataId());
        FoodInput changed = new FoodInput(food.name(), "50.00", "g", food, MealLog.Basis.COOKED);
        assertTrue(changed.changesOriginal());
        assertNull(dry.forInput(changed));
        assertEquals(MealLog.Nutrients.UNKNOWN, changed.confirmedFood().nutrients());
        assertEquals(Source.UNKNOWN, changed.confirmedFood().source());
        assertEquals(MealLog.Basis.COOKED, changed.confirmedFood().basis());
        var unknown = new FoodInput(cooked.name(), "50", "g", null, basis);
        assertNull(cooked.forInput(unknown));
        assertDecimal("61.5", cooked.confirm(new FoodInput(cooked.name(), "50", "g", null,
                MealLog.Basis.COOKED)).nutrients().calories());
        assertFalse(nutrition.lookup("국수 생것").get(0).supportsBasis(basis));
        assertTrue(nutrition.lookup("멥쌀밥 백미").get(0).supportsBasis(MealLog.Basis.COOKED));
        assertFalse(nutrition.lookup("합성 건조").get(0).supportsBasis(basis));
        var manual = dryInput.withManualNutrition(food.nutrients());
        var manualChanged = new FoodInput(manual.name(), "50", "g", manual, MealLog.Basis.COOKED);
        assertEquals(MealLog.Nutrients.UNKNOWN, manualChanged.confirmedFood().nutrients());
        assertEquals(MealLog.Field.UNIT, new FoodInput("국수", "50", "mL", null, basis).invalidField());
    }

    private static Food withSource(Food food, String method, String kind, String recognition, String basisUnit) {
        Source source = food.source();
        return new Food(food.name(), food.amount(), food.unit(), method, food.nutrients(),
                new Source(kind, source.provider(), source.dataId(), source.dataVersion(), source.basisAmount(),
                        basisUnit, source.link(), recognition, source.correction()));
    }

    private static MealNutrition catalog(String... lines) {
        byte[] bytes = (MealNutrition.HEADER + "\n" + String.join("\n", lines)).getBytes(StandardCharsets.UTF_8);
        return new MealNutrition(() -> new ByteArrayInputStream(bytes));
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
