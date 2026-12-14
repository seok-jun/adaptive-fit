package org.adaptivefit.mobile;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;

import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.MealLog.Source;
import org.adaptivefit.mobile.PackagedFood.Basis;
import org.adaptivefit.mobile.PackagedFood.Product;
import org.adaptivefit.mobile.PackagedFood.Unit;
import org.junit.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public final class PackagedFoodTest {
    @Test public void retailFormatsRequireChecksumAndNormalizeUpcA() {
        assertEquals("0312345678913", PackagedFoodRecognition.retailCode(BarcodeFormat.UPC_A, "312345678913"));
        assertEquals("0312345678913", PackagedFoodRecognition.retailCode(BarcodeFormat.EAN_13, "0312345678913"));
        assertEquals("96385074", PackagedFoodRecognition.retailCode(BarcodeFormat.EAN_8, "96385074"));
        assertNull(PackagedFoodRecognition.retailCode(BarcodeFormat.EAN_13, "0312345678910"));
        assertNull(PackagedFoodRecognition.retailCode(BarcodeFormat.CODE_128, "0312345678913"));
        assertNull(PackagedFoodRecognition.retailCode(BarcodeFormat.EAN_13, "312345678913"));
        assertNull(PackagedFoodRecognition.retailCode(BarcodeFormat.EAN_8, "9638507４"));
    }

    @Test public void actualBarcodeDecoderChecksOneCodeAndRejectsConflictingCodes() throws Exception {
        int width = 640;
        int height = 320;
        byte[] pixels = new byte[width * height];
        Arrays.fill(pixels, (byte) 255);
        assertNull(PackagedFoodRecognition.barcode(pixels, width, height));
        drawBarcode(pixels, width, 0, 0, 320, 150, "8801234567893", BarcodeFormat.EAN_13);
        assertEquals("8801234567893", PackagedFoodRecognition.barcode(pixels, width, height));
        drawBarcode(pixels, width, 320, 160, 320, 150, "96385074", BarcodeFormat.EAN_8);
        assertNull(PackagedFoodRecognition.barcode(pixels, width, height));
    }

    @Test public void servingLabelPreservesZeroAndNormalizesMassBeforeConversion() {
        var label = PackagedFoodRecognition.label(List.of("제품명: 합성 포장", "한 포장에 2회분", "1회 제공량(30 g)당",
                "열량 150 kcal", "탄수화물 1800 mg", "나트륨 0.125 g", "단백질 0 g (0%)",
                "지방 2g(4%)", "콜레스테롤 0 mg"));
        assertEquals("합성 포장", label.name());
        assertEquals(new Basis(BigDecimal.ONE, Unit.SERVINGS), label.basis());
        var product = new Product(label.name(), label.basis(), label.nutrients(), true, true);
        var food = product.confirm(new FoodInput(label.name(), "2", "회", null));
        assertAmount("300", food.nutrients().calories());
        assertAmount("3.6", food.nutrients().carbohydrate());
        assertAmount("250", food.nutrients().sodium());
        assertAmount("4", food.nutrients().fat());
        assertAmount("0", food.nutrients().protein());
        assertAmount("0", food.nutrients().cholesterol());
        assertNull(food.nutrients().fiber());
        assertEquals("LABEL", food.method());
        assertEquals(PackagedFood.LABEL, food.source().kind());
        assertEquals(PackagedFood.CONFIRMED, food.source().recognition());
        assertEquals(PackagedFood.CORRECTED, food.source().correction());
        assertTrue(PackagedFood.showsConversion(food));
        assertNull(product.forQuantity(BigDecimal.ONE, Unit.GRAMS));
    }

    @Test public void packageNetWeightNeverBecomesTheReferenceBasis() {
        var label = PackagedFoodRecognition.label(List.of("총 내용량 200 g", "100 g당 150 kcal", "나트륨 10 mg"));
        assertEquals(Unit.GRAMS, label.basis().unit());
        assertAmount("100", label.basis().quantity());
        var product = new Product("합성", label.basis(), label.nutrients(), true, false);
        assertAmount("225", product.forQuantity(new BigDecimal("150"), Unit.GRAMS).calories());
        assertNull(PackagedFoodRecognition.label(List.of("총 내용량 200 g", "열량 150 kcal")).basis());
        assertNull(PackagedFoodRecognition.label(List.of("한 포장에 2회분", "열량 150 kcal")).basis());
        var packageTotal = PackagedFoodRecognition.label(List.of("포장 전체 기준", "열량 300 kcal"));
        assertEquals(new Basis(BigDecimal.ONE, Unit.PACKAGES), packageTotal.basis());
        var liquid = PackagedFoodRecognition.label(List.of("100 mL당", "열량 75 kcal"));
        assertEquals(Unit.MILLILITRES, liquid.basis().unit());
    }

    @Test public void ambiguousValuesAndMultipleReferenceColumnsRemainUnknown() {
        var label = PackagedFoodRecognition.label(List.of("1회당", "열량 15O kcal", "나트륨 12~20 mg",
                "당류 4 g 5 g", "단백질 2%", "식이섬유 5", "탄수화물 2 g", "탄수화물 3 g", "지방 0 g"));
        assertNull(label.nutrients().calories());
        assertNull(label.nutrients().sodium());
        assertNull(label.nutrients().sugar());
        assertNull(label.nutrients().protein());
        assertNull(label.nutrients().fiber());
        assertNull(label.nutrients().carbohydrate());
        assertAmount("0", label.nutrients().fat());
        var multiple = PackagedFoodRecognition.label(List.of("100 g당 포장 전체", "열량 150 kcal 300 kcal",
                "나트륨 0 mg"));
        assertNull(multiple.basis());
        assertEquals(Nutrients.UNKNOWN, multiple.nutrients());
    }

    @Test public void signedRangedAndNonPositiveMassBasesDoNotGiveAttachedCalories() {
        for (String line : List.of(
                "50~100 g당 150 kcal", "50 - 100 g당 열량 150 kcal", "50–100 g당 150 kcal",
                "50 ～ 100 mL당 150 kcal", "50 g〜100 g 기준 150 kcal", "50 mL에서 100 mL당 150 kcal",
                "-100 g당 150 kcal", "− 100 mL당 열량 150 kcal", "+100 g당 150 kcal",
                "±100 mL당 150 kcal", "100±5 g당 150 kcal", "≈100 g당 150 kcal", "0 g당 150 kcal")) {
            var label = PackagedFoodRecognition.label(List.of(line));
            assertNull(line, label.basis());
            assertNull(line, label.nutrients().calories());
            assertTrue(line, label.hasSuggestion());
        }
        var label = PackagedFoodRecognition.label(List.of("총 내용량 200 mL", "100 mL당 열량 150 kcal"));
        assertEquals(Unit.MILLILITRES, label.basis().unit());
        assertAmount("100", label.basis().quantity());
        assertAmount("150", label.nutrients().calories());
    }

    @Test public void rangedAndSignedServingAndPackageBasesAlsoStayBlank() {
        for (String line : List.of("0.5~1회당 150 kcal", "-1회당 150 kcal", "0.5포장부터 1포장당 150 kcal",
                "− 1포장 기준 150 kcal", "0.1포장당 150 kcal")) {
            var label = PackagedFoodRecognition.label(List.of(line));
            assertNull(line, label.basis());
            assertNull(line, label.nutrients().calories());
        }
        var serving = PackagedFoodRecognition.label(List.of("1회당 150 kcal"));
        assertEquals(new Basis(BigDecimal.ONE, Unit.SERVINGS), serving.basis());
        assertAmount("150", serving.nutrients().calories());
        var each = PackagedFoodRecognition.label(List.of("1포장당 150 kcal"));
        assertEquals(new Basis(BigDecimal.ONE, Unit.PACKAGES), each.basis());
        assertAmount("150", each.nutrients().calories());
    }

    @Test public void decimal128PersistsPrecisionAndDisplayRoundsSeparately() {
        var label = PackagedFoodRecognition.label(List.of("1회당", "열량 1 kcal"));
        var product = new Product("합성", new Basis(new BigDecimal("3"), Unit.SERVINGS), label.nutrients(),
                false, false);
        var food = product.confirm(new FoodInput("합성", "1", "회", null));
        assertAmount("0.3333333333333333333333333333333333", food.nutrients().calories());
        assertEquals("0.33", PackagedFood.display(food.nutrients().calories()));
        assertEquals("MANUAL", food.method());
        assertEquals(PackagedFood.MANUAL, food.source().kind());
        assertEquals(new BigDecimal("3"), food.source().basisAmount());
        assertNull(food.source().dataId());
        assertNull(food.source().link());
        assertEquals(Source.UNKNOWN, product.confirm(new FoodInput("합성", "1", "g", null)).source());
        assertEquals("0.01", PackagedFood.display(new BigDecimal("0.005")));
    }

    @Test public void ordinaryAndLegacyFoodsCanListWithoutAPackagingBasis() {
        var ordinary = new Food("일반 수동 음식", BigDecimal.ONE, "g", "MANUAL", Nutrients.UNKNOWN, Source.UNKNOWN);
        var legacySource = new Source(PackagedFood.LABEL, null, null, null, null, null, null, null, null);
        var legacy = new Food("이전 라벨 음식", BigDecimal.ONE, "g", PackagedFood.LABEL,
                Nutrients.UNKNOWN, legacySource);
        assertFalse(PackagedFood.showsConversion(ordinary));
        assertFalse(PackagedFood.showsConversion(legacy));
    }

    private static void drawBarcode(byte[] pixels, int stride, int x, int y, int width, int height, String code,
                                    BarcodeFormat format) throws Exception {
        var pattern = new MultiFormatWriter().encode(code, format, width, height);
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                if (pattern.get(col, row)) pixels[(y + row) * stride + x + col] = 0;
            }
        }
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
