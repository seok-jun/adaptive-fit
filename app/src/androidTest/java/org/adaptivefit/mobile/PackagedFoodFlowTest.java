package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.provider.Settings;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import com.google.mlkit.vision.common.InputImage;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.PackagedFood.Basis;
import org.adaptivefit.mobile.PackagedFood.Product;
import org.adaptivefit.mobile.PackagedFood.Unit;
import org.adaptivefit.mobile.PackagedFoodRecognition.Label;

public final class PackagedFoodFlowTest extends Instrumentation {
    private static final String RETAIL = "8801234567893";
    private static final String SECOND = "96385074";
    private static final String LABEL_NAME = "합성 라벨 식품";
    private static final String FRACTION_NAME = "합성 분수 식품";
    private static final String CATALOG_NAME = "강두유 마카다미아 호두와 아몬드 두유";
    private static final LocalDate TODAY = LocalDate.now();
    private static final int W = 640;
    private static final int H = 320;

    private Context app;
    private MealStore meals;
    private PackagedFoodRegistry registry;
    private String phase;
    private String stage;
    private String recognitionReport = "";

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phase = arguments == null ? "beforeRestart" : arguments.getString("phase", "beforeRestart");
        start();
    }

    @Override public void onStart() {
        int status = Activity.RESULT_CANCELED;
        Bundle report = new Bundle();
        app = getTargetContext();
        try (MealStore store = new MealStore(app); PackagedFoodRegistry products = new PackagedFoodRegistry(app)) {
            meals = store;
            registry = products;
            stage = "guarded offline fixture environment";
            check(Settings.Global.getInt(app.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1,
                    "run this fixture on the offline synthetic emulator");
            switch (phase) {
                case "beforeRestart" -> beforeRestart();
                case "afterRestart" -> afterRestart();
                default -> throw new AssertionError("unknown fixture phase");
            }
            report.putString("stream", "PASS packaged food " + phase + "\n" + recognitionReport);
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL packaged food " + stage + "\n" + recognitionReport + "\n"
                    + android.util.Log.getStackTraceString(failure));
        }
        finish(status, report);
    }

    private void beforeRestart() throws Exception {
        stage = "real barcode decoding and OCR field accuracy";
        check(meals.day(TODAY).meals().isEmpty() && registry.read(RETAIL) == null && registry.read(SECOND) == null,
                "start beforeRestart with fresh synthetic app data");
        String barcode = barcodeSamples();
        Label label = labelSamples();
        hundredGramLabelSample();

        stage = "secure capture and permission denial";
        MealActivity editor = startMeal();
        click(editor, R.id.meal_add);
        PackagedFoodActivity capture = openPackage(editor);
        verifySecureScreen(capture);
        click(capture, R.id.packaged_scan_barcode);
        verifySecureScreen(capture);
        verifyPreview(capture);
        denyCameraPermission(capture);
        click(capture, R.id.packaged_return);
        await(() -> visible(editor, R.id.meal_editor), "existing editor survives refusal");
        check(meals.day(TODAY).meals().isEmpty() && registry.read(barcode) == null, "refusal writes nothing");

        stage = "unregistered direct entry, opt-out, and cancellation";
        capture = openPackage(editor);
        scanned(capture, barcode);
        awaitText(capture, R.id.packaged_screen, "이 기기에 등록된 제품이 없습니다");
        click(capture, R.id.packaged_manual);
        fillManual(capture, LABEL_NAME, "1", Unit.SERVINGS, "2", "150");
        check(ui(() -> (view(editor, R.id.meal_editor).getId() == R.id.meal_editor)), "same meal draft");
        click(capture, R.id.packaged_use_once);
        awaitText(editor, R.id.meal_nutrition_preview, "300 kcal");
        check(registry.read(barcode) == null && meals.day(TODAY).meals().isEmpty(),
                "use once changes only the unsaved row");
        click(editor, R.id.meal_cancel);
        await(() -> visible(editor, R.id.meal_add), "cancel returns to list");

        stage = "a ranged OCR basis and attached energy require explicit correction";
        correctRangedLabel(editor);

        stage = "actual OCR data, explicit registry registration and meal provenance";
        click(editor, R.id.meal_add);
        capture = openPackage(editor);
        scanned(capture, barcode);
        confirmLabel(capture, label, LABEL_NAME, "2");
        click(capture, R.id.packaged_register);
        awaitText(editor, R.id.meal_nutrition_preview, "300 kcal");
        awaitText(editor, R.id.meal_nutrition_preview, "2 회 / 1 회");
        check(meals.day(TODAY).meals().isEmpty(), "confirmed row leaves saved daily totals unchanged");
        check(registry.read(barcode).product().label() && registry.read(barcode).revision() == 1,
                "explicit confirmation registers the original label");
        click(editor, R.id.meal_save);
        awaitText(editor, R.id.meal_nutrition_saved, "2 회 / 1 회");
        Food labelFood = saved(LABEL_NAME);
        check("LABEL".equals(labelFood.method()) && PackagedFood.LABEL.equals(labelFood.source().kind())
                && PackagedFood.CONFIRMED.equals(labelFood.source().recognition())
                && amount(labelFood.source().basisAmount(), "1") && "회".equals(labelFood.source().basisUnit())
                && labelFood.source().dataId() == null && labelFood.source().link() == null
                && amount(labelFood.nutrients().calories(), "300") && amount(labelFood.nutrients().sodium(), "250")
                && amount(labelFood.nutrients().carbohydrate(), "3.6"), "exact saved label provenance and values");
        check(amount(MealIntake.from(meals.day(TODAY)).total(MealIntake.Nutrient.CALORIES).sum(), "300"),
                "saved meal contributes to daily caloric total");

        stage = "known barcode compare, conflict, failed writes, and separate mapping replacement";
        checkRegisteredReplacement(editor, barcode, labelFood);
        rescanFallback(editor, barcode);

        stage = "stored fractional label and exact decimal provenance";
        click(editor, R.id.meal_add);
        capture = openPackage(editor);
        Product fractional = new Product(FRACTION_NAME, new Basis(new BigDecimal("3"), Unit.SERVINGS),
                nutrients("1", "0", "12"), true, true);
        returnSynthetic(capture, fractional, "1");
        awaitText(editor, R.id.meal_nutrition_preview, "0.33 kcal");
        click(editor, R.id.meal_save);
        awaitText(editor, R.id.meal_nutrition_saved, "0.33 kcal");
        Food fraction = saved(FRACTION_NAME);
        check(amount(fraction.nutrients().calories(), "0.3333333333333333333333333333333333")
                && PackagedFood.CORRECTED.equals(fraction.source().correction())
                && amount(fraction.source().basisAmount(), "3"), "precision and correction stored exactly");

        stage = "stale, duplicate, and discarded-row capture results";
        staleResults(editor);
        stage = "app files contain only the explicitly registered identifier";
        verifyPrivateFiles();
    }

    private void afterRestart() throws Exception {
        stage = "restarted registry and unchanged recorded food";
        Food original = saved(LABEL_NAME);
        check(amount(original.nutrients().calories(), "300"), "past label survives restart and registry replacement");
        Food fraction = saved(FRACTION_NAME);
        check(amount(fraction.nutrients().calories(), "0.3333333333333333333333333333333333"),
                "unrounded decimal survives restart");
        check(amount(registry.read(RETAIL).product().nutrients().calories(), "125"),
                "replacement survives restart without replacing stored meal");
        MealActivity editor = startMeal();
        awaitText(editor, R.id.meal_nutrition_saved, "0.33 kcal");
        checkRegistryLivesThroughDelete(editor);

        stage = "copy and quantity change require renewed package confirmation";
        click(editor, R.id.meal_recent);
        select(editor, FRACTION_NAME);
        awaitText(editor, R.id.meal_nutrition_preview, "0.33 kcal");
        click(editor, R.id.meal_food_half);
        awaitText(editor, R.id.meal_food_amount, "0.5");
        check(ui(() -> !visible(editor, R.id.meal_nutrition_preview)), "existing label is not recomputed on copy edit");
        click(editor, R.id.meal_cancel);
        await(() -> visible(editor, R.id.meal_add), "copy canceled");
        check(saved(FRACTION_NAME).equals(fraction), "canceling copy preserves the label snapshot");

        stage = "saved LABEL clear and PACKAGED_MANUAL replacement";
        sourceClear(editor, fraction);
        stage = "catalog comparison across pause, redraw, edit, and copy";
        catalogCompare(editor);
    }

    private void verifySecureScreen(PackagedFoodActivity capture) throws Exception {
        boolean secure = ui(() -> (capture.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0
                && view(capture, R.id.packaged_screen).getImportantForAutofill()
                        == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                && view(capture, R.id.packaged_screen).getImportantForContentCapture()
                        == View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        check(secure, "capture window excludes screenshots, autofill and content capture");
        check(!app.getPackageManager().getActivityInfo(new ComponentName(app, PackagedFoodActivity.class),
                PackageManager.GET_META_DATA).exported, "capture activity is private");
    }

    private void verifyPreview(PackagedFoodActivity capture) throws Exception {
        check(ui(() -> capture.findViewById(R.id.packaged_preview) instanceof SurfaceView), "protected preview view");
    }

    private void correctRangedLabel(MealActivity editor) throws Exception {
        click(editor, R.id.meal_add);
        PackagedFoodActivity capture = openPackage(editor);
        Label ambiguous = PackagedFoodRecognition.label(List.of("50~100 g당 150 kcal"));
        check(ambiguous.hasSuggestion(), "recognized basis structure opens an editable label review");
        call(capture, "form", new Class<?>[]{Label.class, boolean.class}, ambiguous, true);
        check(ui(() -> text(view(capture, R.id.packaged_basis)).isEmpty()
                && text(view(capture, R.id.packaged_calories)).isEmpty()
                && ((Spinner) view(capture, R.id.packaged_unit)).getSelectedItemPosition() == 0),
                "the basis, unit and attached calories remain unfilled");
        fillManual(capture, "합성 범위 확인 식품", "100", Unit.GRAMS, "150", "150");
        click(capture, R.id.packaged_use_once);
        awaitText(editor, R.id.meal_nutrition_preview, "225 kcal");
        awaitText(editor, R.id.meal_nutrition_preview, "이번에 읽은 라벨");
        check(meals.day(TODAY).meals().isEmpty(), "explicit corrections remain in the unsaved meal");
        click(editor, R.id.meal_cancel);
        awaitVisible(editor, R.id.meal_add);
    }

    private void denyCameraPermission(PackagedFoodActivity capture) throws Exception {
        long end = android.os.SystemClock.uptimeMillis() + 8000;
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (ui(() -> visible(capture, R.id.packaged_manual))) break;
            AccessibilityNodeInfo deny = permissionDenyButton();
            if (deny != null && deny.performAction(AccessibilityNodeInfo.ACTION_CLICK)) break;
            android.os.SystemClock.sleep(100);
        }
        await(() -> visible(capture, R.id.packaged_manual), "direct entry after camera permission denial");
        check(ui(() -> text(view(capture, R.id.packaged_screen)).contains(
                app.getString(R.string.camera_permission_denied))), "actual permission-denied status");
    }

    private AccessibilityNodeInfo permissionDenyButton() {
        var root = getUiAutomation().getRootInActiveWindow();
        if (root == null) return null;
        List<AccessibilityNodeInfo> controls = root.findAccessibilityNodeInfosByViewId(
                "com.android.permissioncontroller:id/permission_deny_button");
        return controls.isEmpty() ? null : controls.get(0);
    }

    private void checkRegisteredReplacement(MealActivity editor, String code, Food original) throws Exception {
        click(editor, R.id.meal_add);
        PackagedFoodActivity capture = openPackage(editor);
        String rescanned = PackagedFoodRecognition.barcode(renderCode(code, BarcodeFormat.EAN_13, false), W, H);
        check(code.equals(rescanned), "actual EAN13 rescans to its registered key");
        scanned(capture, rescanned);
        awaitVisible(capture, R.id.packaged_use_known);
        recognitionReport += "registered rescan 1/1 valid decode, 1/1 saved mapping found\n";
        Product changed = new Product(LABEL_NAME, new Basis(BigDecimal.ONE, Unit.SERVINGS),
                nutrients("125", "9", "30"), true, true);
        call(capture, "compareOrConfirm", new Class<?>[]{Product.class, BigDecimal.class}, changed, BigDecimal.valueOf(2));
        awaitText(capture, R.id.packaged_screen, "기기에 저장한 제품");
        awaitText(capture, R.id.packaged_screen, "이번에 읽은 라벨");
        awaitText(capture, R.id.packaged_screen, "150 kcal");
        awaitText(capture, R.id.packaged_screen, "125 kcal");
        click(capture, R.id.packaged_keep_saved);
        awaitText(capture, R.id.packaged_consumed, "300 kcal");
        click(capture, R.id.packaged_return);
        await(() -> visible(editor, R.id.meal_editor), "return without changing row");
        check(amount(registry.read(code).product().nutrients().calories(), "150"), "retaining source is not replacement");

        capture = openPackage(editor);
        scanned(capture, code);
        call(capture, "compareOrConfirm", new Class<?>[]{Product.class, BigDecimal.class}, changed, BigDecimal.valueOf(2));
        click(capture, R.id.packaged_use_new);
        awaitText(capture, R.id.packaged_consumed, "250 kcal");
        var first = registry.read(code);
        check(registry.save(code, first, first.product()), "concurrent revision updates");
        click(capture, R.id.packaged_register);
        awaitText(capture, R.id.packaged_screen, "기기 연결 다시 확인");
        check(amount(registry.read(code).product().nutrients().calories(), "150"), "stale replace preserves latest");
        clickText(capture, "기기 연결 다시 확인");
        click(capture, R.id.packaged_use_new);
        registry.getWritableDatabase().execSQL("CREATE TRIGGER fit99_reject_update BEFORE UPDATE ON confirmed_products"
                + " BEGIN SELECT RAISE(ABORT, 'synthetic rejection'); END");
        try {
            click(capture, R.id.packaged_register);
            awaitVisible(capture, R.id.packaged_use_once);
            awaitText(capture, R.id.packaged_screen, "기기 연결을 확인하거나 저장할 수 없습니다");
            check(amount(registry.read(code).product().nutrients().calories(), "150"), "failed write retains product");
        } finally {
            registry.getWritableDatabase().execSQL("DROP TRIGGER fit99_reject_update");
        }
        clickText(capture, "기기 연결 다시 확인");
        click(capture, R.id.packaged_use_new);
        click(capture, R.id.packaged_register);
        awaitText(editor, R.id.meal_nutrition_preview, "250 kcal");
        click(editor, R.id.meal_cancel);
        await(() -> visible(editor, R.id.meal_add), "canceled meal does not undo explicit registration");
        check(amount(registry.read(code).product().nutrients().calories(), "125"), "explicit new link survives cancel");
        check(saved(LABEL_NAME).equals(original), "prior meal is an immutable provenance snapshot");
    }

    private void staleResults(MealActivity editor) throws Exception {
        Product candidate = new Product("늦게 온 값", new Basis(BigDecimal.ONE, Unit.SERVINGS),
                nutrients("10", null, "5"), true, false);
        click(editor, R.id.meal_add);
        set(editor, R.id.meal_food_name, "기존 값");
        set(editor, R.id.meal_food_amount, "1");
        set(editor, R.id.meal_food_unit, "회");
        PackagedFoodActivity capture = openPackage(editor);
        set(editor, R.id.meal_food_amount, "2");
        set(editor, R.id.meal_food_unit, "g");
        set(editor, R.id.meal_food_amount, "1");
        set(editor, R.id.meal_food_unit, "회");
        returnSynthetic(capture, candidate, "2");
        awaitText(editor, R.id.meal_food_name, "기존 값");

        click(editor, R.id.meal_food_add);
        Instrumentation.ActivityMonitor monitor = addMonitor(PackagedFoodActivity.class.getName(), null, false);
        clickNth(editor, R.id.meal_packaged_open, 1);
        capture = (PackagedFoodActivity) waitForMonitorWithTimeout(monitor, 5000);
        check(capture != null, "second row launched its private capture");
        clickNth(editor, R.id.meal_food_remove, 1);
        click(editor, R.id.meal_food_add);
        returnSynthetic(capture, candidate, "2");
        await(() -> {
            var current = views(view(editor, R.id.meal_editor), R.id.meal_food_name);
            return current.size() == 2 && current.stream().noneMatch(name -> text(name).contains(candidate.name()));
        }, "removed target and replacement row reject a late capture");

        capture = openPackage(editor);
        int request = requestCode(editor);
        Intent result = confirmed(capture, candidate, "2");
        ui(() -> {
            editor.onActivityResult(request, Activity.RESULT_OK, result);
            editor.onActivityResult(request, Activity.RESULT_OK, result);
            return null;
        });
        click(capture, R.id.packaged_return);
        awaitText(editor, R.id.meal_food_name, candidate.name());
        set(editor, R.id.meal_food_amount, "3");
        ui(() -> {
            editor.onActivityResult(request, Activity.RESULT_OK, result);
            return null;
        });
        awaitText(editor, R.id.meal_food_amount, "3");
        awaitText(editor, R.id.meal_nutrition_preview, "30 kcal");

        capture = openPackage(editor);
        click(editor, R.id.meal_cancel);
        returnSynthetic(capture, candidate, "4");
        await(() -> visible(editor, R.id.meal_add), "late result for canceled draft leaves listing intact");
        check(meals.day(TODAY).meals().size() == 2, "none of the capture races writes a meal");
    }

    private void rescanFallback(MealActivity editor, String code) throws Exception {
        getUiAutomation().grantRuntimePermission(app.getPackageName(), android.Manifest.permission.CAMERA);
        click(editor, R.id.meal_add);
        PackagedFoodActivity capture = openPackage(editor);
        scanned(capture, code);
        awaitVisible(capture, R.id.packaged_use_known);
        click(capture, R.id.packaged_scan_barcode);
        scanned(capture, null);
        awaitVisible(capture, R.id.packaged_manual);
        click(capture, R.id.packaged_manual);
        fillManual(capture, "합성 재촬영 대체값", "1", Unit.PACKAGES, "1", "80");
        check(ui(() -> !visible(capture, R.id.packaged_register) && !visible(capture, R.id.packaged_code)),
                "rescan fallback cannot attach a different package to the previous barcode");
        click(capture, R.id.packaged_use_once);
        awaitText(editor, R.id.meal_nutrition_preview, "80 kcal");
        click(editor, R.id.meal_cancel);
        awaitVisible(editor, R.id.meal_add);
        check(amount(registry.read(code).product().nutrients().calories(), "125"),
                "rescan and fallback leave the prior confirmed link intact");
    }

    private void checkRegistryLivesThroughDelete(MealActivity editor) throws Exception {
        var listing = meals.day(TODAY);
        long id = listing.meals().stream()
                .filter(meal -> meal.entry().foods().get(0).name().equals(LABEL_NAME)).findFirst().orElseThrow().id();
        meals.delete(listing.revision(), id);
        click(editor, R.id.meal_today);
        check(registry.read(RETAIL) != null && meals.status(id).meal() == null, "deleting meal leaves registered product");
    }

    private void verifyPrivateFiles() throws Exception {
        Path database = app.getDatabasePath(PackagedFoodRegistry.DATABASE_NAME).toPath();
        try (var rows = registry.getReadableDatabase().rawQuery("SELECT code, product FROM confirmed_products", null)) {
            check(rows.getCount() == 1 && rows.moveToFirst() && RETAIL.equals(rows.getString(0))
                    && !rows.getString(1).contains(RETAIL), "one explicit code is confined to its database key");
        }
        try (var paths = Files.walk(app.getDataDir().toPath())) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String name = path.getFileName().toString();
                check(!name.matches("(?i).+\\.(?:png|jpe?g|webp|nv21|yuv)"), "capture made no image file");
                // The SQLite registry and any journal belong to the declared registry storage.
                boolean registryFile = path.getParent().equals(database.getParent())
                        && name.startsWith(PackagedFoodRegistry.DATABASE_NAME);
                if (registryFile) continue;
                String body = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                check(!body.contains(RETAIL) && !body.contains("나트륨 0.125 g"),
                        "registered identifier and original OCR line absent outside registry");
            }
        }
        recognitionReport += "storage: 1 explicit key, no frame file or original OCR line outside registry\n";
    }

    private void sourceClear(MealActivity editor, Food fraction) throws Exception {
        click(editor, R.id.meal_edit);
        awaitText(editor, R.id.meal_nutrition_preview, "0.33 kcal");
        click(editor, R.id.meal_nutrition_clear);
        check(ui(() -> !visible(editor, R.id.meal_nutrition_preview) && !visible(editor, R.id.meal_nutrition_clear)),
                "clear drops preview, source, and the clear affordance");
        check(saved(FRACTION_NAME).equals(fraction), "clear only changes the current draft before save");
        click(editor, R.id.meal_save);
        await(() -> visible(editor, R.id.meal_add), "saved cleared label");
        check(saved(FRACTION_NAME).source().equals(MealLog.Source.UNKNOWN)
                && saved(FRACTION_NAME).nutrients().equals(Nutrients.UNKNOWN), "no resurrection with unchanged inputs");

        click(editor, R.id.meal_add);
        PackagedFoodActivity capture = openPackage(editor);
        Product manual = new Product("합성 수동 포장", new Basis(new BigDecimal("100"), Unit.GRAMS),
                nutrients("100", "5", "200"), false, false);
        returnSynthetic(capture, manual, "50");
        awaitText(editor, R.id.meal_nutrition_preview, "50 kcal");
        click(editor, R.id.meal_save);
        await(() -> visible(editor, R.id.meal_add), "saved packaged manual food");
        check(PackagedFood.MANUAL.equals(saved(manual.name()).source().kind()), "manual packaged source is distinct");
        click(editor, R.id.meal_edit);
        click(editor, R.id.meal_nutrition_clear);
        click(editor, R.id.meal_save);
        awaitVisible(editor, R.id.meal_add);
        check(saved(manual.name()).source().equals(MealLog.Source.UNKNOWN)
                && saved(manual.name()).nutrients().equals(Nutrients.UNKNOWN), "clear also discards PACKAGED_MANUAL");

        click(editor, R.id.meal_edit);
        capture = openPackage(editor);
        returnSynthetic(capture, manual, "50");
        awaitText(editor, R.id.meal_nutrition_preview, "50 kcal");
        click(editor, R.id.meal_save);
        awaitVisible(editor, R.id.meal_add);
        click(editor, R.id.meal_edit);
        click(editor, R.id.meal_nutrition_edit);
        AlertDialog dialog = waitForDialog(editor);
        ui(() -> {
            ((EditText) view(dialog.getWindow().getDecorView(), R.id.meal_manual_calories)).setText("42");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return null;
        });
        awaitText(editor, R.id.meal_nutrition_preview, "42 kcal");
        click(editor, R.id.meal_save);
        await(() -> visible(editor, R.id.meal_add), "saved generic manual food");
        Food ordinary = saved(manual.name());
        check(ordinary.source().equals(MealLog.Source.UNKNOWN) && amount(ordinary.nutrients().calories(), "42")
                && ordinary.nutrients().sugar() == null && ordinary.nutrients().sodium() == null,
                "ordinary manual edit saves only confirmed fields and no packaged source");
    }

    private void catalogCompare(MealActivity editor) throws Exception {
        click(editor, R.id.meal_add);
        set(editor, R.id.meal_food_name, CATALOG_NAME);
        set(editor, R.id.meal_food_amount, "75");
        set(editor, R.id.meal_food_unit, "mL");
        click(editor, R.id.meal_nutrition_lookup);
        select(editor, "20200401439349");
        awaitText(editor, R.id.meal_nutrition_preview, "44.25 kcal");
        Product label = new Product(CATALOG_NAME, new Basis(new BigDecimal("100"), Unit.MILLILITRES),
                nutrients("260", "5", "120"), true, false);
        PackagedFoodActivity capture = openPackage(editor);
        deliverBeforeResume(editor, capture, label, "40");
        AlertDialog compare = waitForDialog(editor);
        check(compareText(compare).contains("20200401439349") && compareText(compare).contains("260 kcal")
                && compareText(compare).contains("배포 수정일"), "active #95 compare includes product maker and version");
        call(editor, "render", new Class<?>[]{});
        compare = waitForDialog(editor);
        check(compareText(compare).contains("260 kcal"), "comparison survives a render after return");
        press(compare, AlertDialog.BUTTON_NEGATIVE);
        awaitText(editor, R.id.meal_food_amount, "75");
        click(editor, R.id.meal_save);
        await(() -> visible(editor, R.id.meal_add), "stored #95 historical snapshot");
        Food original = saved(CATALOG_NAME);

        click(editor, R.id.meal_edit);
        reselectAndClearProduct(editor);
        capture = openPackage(editor);
        returnSynthetic(capture, label, "40");
        compare = waitForDialog(editor);
        check(compareText(compare).contains("75 mL") && compareText(compare).contains("44.25 kcal")
                && compareText(compare).contains(original.source().dataId()),
                "clearing the reselected product makes the saved source available for comparison");
        press(compare, AlertDialog.BUTTON_NEGATIVE);
        awaitText(editor, R.id.meal_food_amount, "75");
        click(editor, R.id.meal_save);
        awaitVisible(editor, R.id.meal_add);
        check(saved(CATALOG_NAME).equals(original), "keeping the restored product preserves the original snapshot");

        click(editor, R.id.meal_edit);
        set(editor, R.id.meal_food_amount, "55");
        capture = openPackage(editor);
        returnSynthetic(capture, label, "40");
        compare = waitForDialog(editor);
        check(compareText(compare).contains("75 mL") && compareText(compare).contains("44.25 kcal")
                && compareText(compare).contains("195 kcal") && compareText(compare).contains(original.source().dataId()),
                "historical #95 comparison uses stored portion, data ID and values");
        press(compare, AlertDialog.BUTTON_NEUTRAL);
        awaitText(editor, R.id.meal_food_amount, "55");
        check(saved(CATALOG_NAME).equals(original), "cancel retains edited draft portion and old saved meal");
        click(editor, R.id.meal_cancel);
        await(() -> visible(editor, R.id.meal_add), "cancel edit");

        click(editor, R.id.meal_recent);
        select(editor, CATALOG_NAME);
        reselectAndClearProduct(editor);
        capture = openPackage(editor);
        returnSynthetic(capture, label, "40");
        compare = waitForDialog(editor);
        check(compareText(compare).contains("75 mL") && compareText(compare).contains("44.25 kcal"),
                "a copied row still offers its original product after reselection and clearing");
        press(compare, AlertDialog.BUTTON_NEUTRAL);
        awaitText(editor, R.id.meal_food_amount, "75");
        check(saved(CATALOG_NAME).equals(original), "canceling restored-source comparison preserves the source meal");
        click(editor, R.id.meal_food_half);
        capture = openPackage(editor);
        returnSynthetic(capture, label, "40");
        compare = waitForDialog(editor);
        set(editor, R.id.meal_food_amount, "38");
        set(editor, R.id.meal_food_amount, "37.5");
        press(compare, AlertDialog.BUTTON_POSITIVE);
        awaitText(editor, R.id.meal_food_amount, "37.5");
        check(saved(CATALOG_NAME).equals(original), "delayed comparison choice checks exact row edit generation");

        capture = openPackage(editor);
        returnSynthetic(capture, label, "40");
        press(waitForDialog(editor), AlertDialog.BUTTON_POSITIVE);
        awaitText(editor, R.id.meal_food_amount, "40");
        awaitText(editor, R.id.meal_nutrition_preview, "104 kcal");
        click(editor, R.id.meal_save);
        awaitText(editor, R.id.meal_nutrition_saved, "104 kcal");
        check(amount(saved(CATALOG_NAME).nutrients().calories(), "104"), "choosing label uses newly confirmed 40 mL");
        check(meals.day(TODAY).meals().stream().anyMatch(meal -> meal.entry().foods().contains(original)),
                "source meal survives copied-row replacement");

        // Manual override breaks historical comparison even if further edits clear that manual draft value.
        clickNth(editor, R.id.meal_edit, 1);
        overrideCatalogManually(editor);
        capture = openPackage(editor);
        returnSynthetic(capture, label, "40");
        awaitText(editor, R.id.meal_nutrition_preview, "104 kcal");
        check(ui(() -> field(editor, "dialog") == null), "explicit manual override excludes historical comparison");
        click(editor, R.id.meal_cancel);
        awaitVisible(editor, R.id.meal_add);

        long originalId = meals.day(TODAY).meals().stream()
                .filter(meal -> meal.entry().foods().contains(original)).findFirst().orElseThrow().id();
        clickNth(editor, R.id.meal_edit, 1);
        overrideCatalogManually(editor);
        click(editor, R.id.meal_save);
        awaitVisible(editor, R.id.meal_add);
        Food overridden = meals.status(originalId).meal().entry().foods().get(0);
        check(amount(overridden.amount(), "75") && overridden.source().equals(MealLog.Source.UNKNOWN)
                && overridden.nutrients().equals(Nutrients.UNKNOWN),
                "returning to the old portion after manual override cannot restore the old product");
    }

    private void reselectAndClearProduct(MealActivity editor) throws Exception {
        click(editor, R.id.meal_nutrition_lookup);
        select(editor, "20200401439349");
        awaitText(editor, R.id.meal_nutrition_preview, "44.25 kcal");
        click(editor, R.id.meal_nutrition_clear);
        check(ui(() -> !visible(editor, R.id.meal_nutrition_clear)), "explicit catalog candidate was cleared");
    }

    private void overrideCatalogManually(MealActivity editor) throws Exception {
        click(editor, R.id.meal_nutrition_edit);
        AlertDialog ordinary = waitForDialog(editor);
        ui(() -> {
            ((EditText) view(ordinary.getWindow().getDecorView(), R.id.meal_manual_calories)).setText("22");
            ordinary.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return null;
        });
        set(editor, R.id.meal_food_amount, "76");
        set(editor, R.id.meal_food_amount, "75");
    }

    private String barcodeSamples() throws Exception {
        int successes = 0;
        int unregistered = 0;
        String key = PackagedFoodRecognition.barcode(renderCode(RETAIL, BarcodeFormat.EAN_13, false), W, H);
        check(RETAIL.equals(key), "actual EAN13 decode");
        successes++;
        if (registry.read(key) == null) unregistered++;
        String other = PackagedFoodRecognition.barcode(renderCode(SECOND, BarcodeFormat.EAN_8, false), W, H);
        check(SECOND.equals(other), "actual second EAN8 decode");
        successes++;
        if (registry.read(other) == null) unregistered++;
        check(PackagedFoodRecognition.barcode(renderCode(RETAIL, BarcodeFormat.EAN_13, true), W, H) == null,
                "invalid EAN check digit is not a valid unregistered barcode");
        byte[] blank = new byte[W * H];
        Arrays.fill(blank, (byte) 255);
        check(PackagedFoodRecognition.barcode(blank, W, H) == null, "blank image cannot establish an identifier");
        recognitionReport = "barcode valid samples decoded " + successes + "/2, initial unregistered "
                + unregistered + "/" + successes + ", invalid or blank samples rejected 2/2\n";
        return key;
    }

    private Label labelSamples() throws Exception {
        Bitmap clear = labelBitmap("1회당", "열량 150 kcal", "탄수화물 1800 mg", "단백질 0 g", "지방 5 g",
                "당류 3 g", "식이섬유 2 g", "포화지방 1 g", "나트륨 0.125 g", "콜레스테롤 0 mg");
        Label result;
        Bitmap unreadable = Bitmap.createScaledBitmap(clear, 18, 22, true);
        Bitmap blurred = Bitmap.createScaledBitmap(unreadable, clear.getWidth(), clear.getHeight(), true);
        try {
            result = PackagedFoodActivity.readLabel(InputImage.fromBitmap(clear, 0));
            Label ambiguous = PackagedFoodActivity.readLabel(InputImage.fromBitmap(blurred, 0));
            String[] fields = {"basisQuantity", "basisUnit", "calories", "carbohydrate", "protein", "fat",
                    "sugar", "fiber", "saturatedFat", "sodium", "cholesterol"};
            Object[] expected = {BigDecimal.ONE, Unit.SERVINGS, new BigDecimal("150"), new BigDecimal("1.8"),
                    BigDecimal.ZERO, new BigDecimal("5"), new BigDecimal("3"), new BigDecimal("2"),
                    BigDecimal.ONE, new BigDecimal("125"), BigDecimal.ZERO};
            Object[] observed = measurements(result);
            Object[] blurredValues = measurements(ambiguous);
            int correct = 0;
            int wrong = 0;
            int unknown = 0;
            int withheld = 0;
            StringBuilder breakdown = new StringBuilder();
            for (int i = 0; i < fields.length; i++) {
                Object actual = observed[i];
                if (actual == null) {
                    unknown++;
                } else if (sameMeasurement(expected[i], actual)) {
                    correct++;
                } else {
                    wrong++;
                }
                if (blurredValues[i] == null) withheld++;
                breakdown.append(fields[i]).append('=').append(actual == null ? "unknown"
                        : sameMeasurement(expected[i], actual) ? "correct" : "wrong").append(' ');
            }
            recognitionReport += "OCR " + correct + " correct, " + wrong + " wrong, " + unknown + " unknown / "
                    + fields.length + "\n" + breakdown + "\nblurred withheld " + withheld + "/" + fields.length
                    + ", false values " + (fields.length - withheld) + "\n";
            check(wrong == 0 && withheld == fields.length && result.basis() != null
                    && result.basis().unit() == Unit.SERVINGS && amount(result.nutrients().calories(), "150")
                    && amount(result.nutrients().sodium(), "125") && amount(result.nutrients().carbohydrate(), "1.8")
                    && amount(result.nutrients().protein(), "0"), "real Korean OCR preserves key fixture fields");
        } finally {
            clear.recycle();
            unreadable.recycle();
            blurred.recycle();
        }
        return result;
    }

    private void hundredGramLabelSample() throws Exception {
        Bitmap bitmap = labelBitmap("총 내용량 200 g", "100 g당", "열량 150 kcal");
        try {
            Label label = PackagedFoodActivity.readLabel(InputImage.fromBitmap(bitmap, 0));
            check(label.basis() != null && amount(label.basis().quantity(), "100")
                    && label.basis().unit() == Unit.GRAMS && amount(label.nutrients().calories(), "150"),
                    "real OCR distinguishes 100 g reference from 200 g package weight");
            Product product = new Product("합성 100 g 식품", label.basis(), label.nutrients(), true, false);
            check(amount(product.forQuantity(new BigDecimal("150"), Unit.GRAMS).calories(), "225"),
                    "real OCR of 100 g basis converts 150 g to 225 kcal");
            recognitionReport += "100 g sample: basis quantity, basis unit and energy correct 3/3."
                    + " 150 g selection yields 225 kcal\n";
        } finally {
            bitmap.recycle();
        }
    }

    private static Bitmap labelBitmap(String... lines) {
        Bitmap bitmap = Bitmap.createBitmap(920, 1080, Bitmap.Config.ARGB_8888);
        Canvas paper = new Canvas(bitmap);
        paper.drawColor(Color.WHITE);
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.BLACK);
        ink.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        ink.setTextSize(61);
        for (int i = 0; i < lines.length; i++) {
            int baseline = 90 + 96 * i;
            check(65 + ink.measureText(lines[i]) < bitmap.getWidth()
                    && baseline + ink.descent() < bitmap.getHeight(), "fixture text fits the bitmap");
            paper.drawText(lines[i], 65, baseline, ink);
        }
        return bitmap;
    }

    private static Object[] measurements(Label label) {
        Object[] result = new Object[11];
        if (label.basis() != null) {
            result[0] = label.basis().quantity();
            result[1] = label.basis().unit();
        }
        System.arraycopy(PackagedFood.fields(label.nutrients()), 0, result, 2, result.length - 2);
        return result;
    }

    private static boolean sameMeasurement(Object left, Object right) {
        return left instanceof BigDecimal a && right instanceof BigDecimal b ? a.compareTo(b) == 0
                : Objects.equals(left, right);
    }

    private static byte[] renderCode(String code, BarcodeFormat format, boolean changeCheck) throws Exception {
        int modules = format == BarcodeFormat.EAN_13 ? 95 : 67;
        MultiFormatWriter writer = new MultiFormatWriter();
        Map<EncodeHintType, Integer> hints = Map.of(EncodeHintType.MARGIN, 0);
        BitMatrix pattern = writer.encode(code, format, modules, 1, hints);
        BitMatrix change = changeCheck ? writer.encode("4006381333931", format, modules, 1, hints) : pattern;
        byte[] image = new byte[W * H];
        Arrays.fill(image, (byte) 255);
        for (int x = 0; x < modules; x++) {
            BitMatrix source = changeCheck && x >= 85 && x < 92 ? change : pattern;
            if (!source.get(x, 0)) continue;
            int start = (W - modules * 5) / 2 + x * 5;
            for (int y = 50; y < 270; y++) Arrays.fill(image, y * W + start, y * W + start + 5, (byte) 0);
        }
        return image;
    }

    private void deliverBeforeResume(MealActivity editor, PackagedFoodActivity capture, Product label, String amount)
            throws Exception {
        int code = requestCode(editor);
        Intent data = confirmed(capture, label, amount);
        ui(() -> {
            check(!(boolean) field(editor, "resumed"), "capture is covering the meal activity");
            editor.onActivityResult(code, Activity.RESULT_OK, data);
            check(field(editor, "dialog") == null && field(field(editor, "screen"), "packageComparison") != null,
                    "valid pre-resume result persists pending comparison in the draft");
            editor.onActivityResult(code, Activity.RESULT_OK, data);
            return null;
        });
        click(capture, R.id.packaged_return);
    }

    private static Intent confirmed(PackagedFoodActivity capture, Product product, String amount) {
        return new Intent().putExtra(PackagedFoodActivity.REQUEST,
                capture.getIntent().getLongExtra(PackagedFoodActivity.REQUEST, 0))
                .putExtra(PackagedFoodActivity.PRODUCT, PackagedFoodRegistry.encode(product))
                .putExtra(PackagedFoodActivity.QUANTITY, amount);
    }

    private int requestCode(MealActivity editor) throws Exception {
        return ui(() -> {
            Object request = field(field(editor, "screen"), "packageRequest");
            Method code = request.getClass().getDeclaredMethod("requestCode");
            code.setAccessible(true);
            return (int) code.invoke(request);
        });
    }

    private void fillManual(PackagedFoodActivity capture, String name, String basis, Unit unit, String portion,
                            String calories) throws Exception {
        set(capture, R.id.packaged_name, name);
        verifyKeyboard(capture);
        set(capture, R.id.packaged_basis, basis);
        ui(() -> {
            ((Spinner) view(capture, R.id.packaged_unit)).setSelection(unit.ordinal() + 1);
            return null;
        });
        set(capture, R.id.packaged_quantity, portion);
        set(capture, R.id.packaged_calories, calories);
        click(capture, R.id.packaged_apply);
        await(() -> visible(capture, R.id.packaged_use_once), "prepared packaged result");
    }

    private void verifyKeyboard(PackagedFoodActivity capture) throws Exception {
        check(ui(() -> (((EditText) view(capture, R.id.packaged_basis)).getImeOptions()
                & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0), "numeric IME skips personalized learning");
    }

    private void confirmLabel(PackagedFoodActivity capture, Label parsed, String name, String quantity)
            throws Exception {
        call(capture, "form", new Class<?>[]{Label.class, boolean.class}, parsed, true);
        set(capture, R.id.packaged_name, name);
        set(capture, R.id.packaged_quantity, quantity);
        click(capture, R.id.packaged_apply);
        awaitText(capture, R.id.packaged_consumed, "300 kcal");
    }

    private void scanned(PackagedFoodActivity capture, String code) throws Exception {
        call(capture, "barcodeRead", new Class<?>[]{String.class}, code);
    }

    private void returnSynthetic(PackagedFoodActivity capture, Product product, String quantity) throws Exception {
        call(capture, "finishWith", new Class<?>[]{Product.class, BigDecimal.class}, product, new BigDecimal(quantity));
    }

    private MealActivity startMeal() throws Exception {
        var editor = (MealActivity) startActivitySync(new Intent(app, MealActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(() -> visible(editor, R.id.meal_add), "meal list available");
        return editor;
    }

    private PackagedFoodActivity openPackage(MealActivity editor) throws Exception {
        ActivityMonitor monitor = addMonitor(PackagedFoodActivity.class.getName(), null, false);
        click(editor, R.id.meal_packaged_open);
        var capture = (PackagedFoodActivity) waitForMonitorWithTimeout(monitor, 5000);
        check(capture != null, "meal row opens private packaged activity");
        await(() -> visible(capture, R.id.packaged_scan_barcode), "capture landing ready");
        return capture;
    }

    private Food saved(String name) {
        return meals.day(TODAY).meals().stream().flatMap(meal -> meal.entry().foods().stream())
                .filter(food -> food.name().equals(name)).findFirst().orElseThrow();
    }

    private static Nutrients nutrients(String calories, String sugar, String sodium) {
        return new Nutrients(new BigDecimal(calories), null, null, null, sugar == null ? null : new BigDecimal(sugar),
                null, null, new BigDecimal(sodium), null);
    }

    private static boolean amount(BigDecimal value, String expected) {
        return value != null && value.compareTo(new BigDecimal(expected)) == 0;
    }

    private void set(Activity activity, int id, String value) throws Exception {
        await(() -> view(activity, id) instanceof EditText, "edit field");
        ui(() -> {
            ((EditText) view(activity, id)).setText(value);
            return null;
        });
    }

    private void click(Activity activity, int id) throws Exception {
        await(() -> {
            View target = view(activity, id);
            return target != null && target.isEnabled();
        }, "button " + app.getResources().getResourceEntryName(id));
        ui(() -> {
            check(view(activity, id).performClick(), "click has a listener");
            return null;
        });
        waitForIdleSync();
    }

    private void clickNth(Activity activity, int id, int which) throws Exception {
        ui(() -> {
            var targets = views(activity.getWindow().getDecorView(), id);
            check(targets.size() > which && targets.get(which).performClick(), "row-specific click");
            return null;
        });
        waitForIdleSync();
    }

    private void clickText(Activity activity, String caption) throws Exception {
        ui(() -> {
            View result = findText(activity.getWindow().getDecorView(), caption);
            check(result != null && result.performClick(), "click visible action by text");
            return null;
        });
        waitForIdleSync();
    }

    private static View findText(View root, String caption) {
        if (root instanceof TextView label && caption.contentEquals(label.getText())) return root;
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View hit = findText(group.getChildAt(i), caption);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private AlertDialog waitForDialog(MealActivity editor) throws Exception {
        await(() -> field(editor, "dialog") instanceof AlertDialog dialog && dialog.isShowing(), "relevant review dialog");
        return ui(() -> (AlertDialog) field(editor, "dialog"));
    }

    private void select(MealActivity editor, String part) throws Exception {
        AlertDialog dialog = waitForDialog(editor);
        ui(() -> {
            ListView items = dialog.getListView();
            for (int i = 0; i < items.getCount(); i++) {
                if (items.getItemAtPosition(i).toString().contains(part)) {
                    items.performItemClick(items.getAdapter().getView(i, null, items), i, items.getItemIdAtPosition(i));
                    return null;
                }
            }
            throw new AssertionError("expected selected candidate in the picker");
        });
        waitForIdleSync();
    }

    private void press(AlertDialog dialog, int which) throws Exception {
        ui(() -> {
            dialog.getButton(which).performClick();
            return null;
        });
        waitForIdleSync();
    }

    private String compareText(AlertDialog dialog) throws Exception {
        return ui(() -> text(dialog.getWindow().getDecorView()));
    }

    private void awaitText(Activity activity, int id, String expected) throws Exception {
        await(() -> views(activity.getWindow().getDecorView(), id).stream()
                .anyMatch(target -> target.isShown() && text(target).contains(expected)), expected);
    }

    private void awaitVisible(Activity activity, int id) throws Exception {
        await(() -> visible(activity, id), app.getResources().getResourceEntryName(id));
    }

    private static boolean visible(Activity activity, int id) {
        View view = view(activity, id);
        return view != null && view.isShown();
    }

    private static View view(Activity activity, int id) {
        return activity.findViewById(id);
    }

    private static View view(View root, int id) {
        return root.findViewById(id);
    }

    private static List<View> views(View root, int id) {
        var result = new java.util.ArrayList<View>();
        collect(root, id, result);
        return result;
    }

    private static void collect(View root, int id, List<View> out) {
        if (root.getId() == id) out.add(root);
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), id, out);
        }
    }

    private static String text(View view) {
        if (view instanceof TextView label) return label.getText().toString();
        StringBuilder result = new StringBuilder();
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) result.append(text(group.getChildAt(i))).append('\n');
        }
        return result.toString();
    }

    private void call(Object owner, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = owner.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        ui(() -> method.invoke(owner, args));
        waitForIdleSync();
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private void await(Callable<Boolean> expected, String why) throws Exception {
        long end = android.os.SystemClock.uptimeMillis() + 8000;
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (ui(expected)) return;
            android.os.SystemClock.sleep(65);
        }
        throw new AssertionError("timed out: " + why);
    }

    private <T> T ui(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        runOnMainSync(task);
        return task.get(8, TimeUnit.SECONDS);
    }

    private static void check(boolean accepted, String message) {
        if (!accepted) throw new AssertionError(message);
    }
}
