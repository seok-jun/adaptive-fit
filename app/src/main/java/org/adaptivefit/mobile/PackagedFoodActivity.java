package org.adaptivefit.mobile;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.PackagedFood.Basis;
import org.adaptivefit.mobile.PackagedFood.Product;
import org.adaptivefit.mobile.PackagedFood.Unit;
import org.adaptivefit.mobile.PackagedFoodRecognition.Label;
import org.adaptivefit.mobile.PackagedFoodRegistry.Mapping;

@SuppressWarnings("deprecation") // The bundled OCR consumes the same NV21 format as the exercise preview.
public final class PackagedFoodActivity extends AppThemeActivity {
    static final String REQUEST = "packaged_request";
    static final String PRODUCT = "packaged_product";
    static final String QUANTITY = "packaged_quantity";
    private static final String NAME = "packaged_name";
    private static final int CAMERA_PERMISSION = 1;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // There is no queue of captured images. A new attempt can retry once the prior frame has been released.
    private static final ThreadPoolExecutor READER = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>());
    private static final Unit[] UNITS = Unit.values();
    private static final int[] UNIT_LABELS = {R.string.packaged_grams, R.string.packaged_millilitres,
            R.string.packaged_servings, R.string.packaged_packages};
    private static final int[] FIELD_LABELS = {R.string.meal_nutrition_calories, R.string.meal_nutrition_carbohydrate,
            R.string.meal_nutrition_protein, R.string.meal_nutrition_fat, R.string.meal_nutrition_sugar,
            R.string.meal_nutrition_fiber, R.string.meal_nutrition_saturated_fat, R.string.meal_nutrition_sodium,
            R.string.meal_nutrition_cholesterol};

    private enum Mode { BARCODE, LABEL }

    record Confirmed(Product product, BigDecimal quantity) {}

    private long request;
    private String draftName;
    private String code;
    private Mapping mapping;
    private boolean registryRead;
    private PackagedFoodRegistry registry;
    private LinearLayout page;
    private boolean resumed;
    private Mode previewMode;
    private long attempt;
    private boolean reading;
    private SurfaceView surface;
    private FrameLayout preview;
    private TextView previewStatus;
    private Button capture;
    private Camera camera;
    private Camera.Size size;
    private int rotation;
    private Runnable frameTimeout;

    static Intent open(Context context, long request, String draftName) {
        return new Intent(context, PackagedFoodActivity.class).putExtra(REQUEST, request).putExtra(NAME, draftName);
    }

    static Confirmed result(Intent data) {
        try {
            String encoded = data.getStringExtra(PRODUCT);
            String quantityText = data.getStringExtra(QUANTITY);
            if (encoded == null || quantityText == null || !MealLog.isDecimal(quantityText)) return null;
            BigDecimal quantity = new BigDecimal(quantityText);
            return quantity.signum() > 0 ? new Confirmed(PackagedFoodRegistry.decode(encoded), quantity) : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        request = getIntent().getLongExtra(REQUEST, 0);
        String name = getIntent().getStringExtra(NAME);
        draftName = name == null ? "" : MealLog.clean(name);
        registry = new PackagedFoodRegistry(getApplicationContext());
        showChoices(0);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        openCamera();
    }

    @Override protected void onPause() {
        resumed = false;
        stopAttempt();
        super.onPause();
    }

    @Override protected void onDestroy() {
        stopAttempt();
        registry.close();
        super.onDestroy();
    }

    @SuppressLint("GestureBackNavigation") // System back cancels this Activity through Activity's default behavior.
    @Override public void onBackPressed() {
        finish();
    }

    private void showChoices(int notice) {
        showPage(R.string.packaged_title);
        if (notice != 0) text(getString(notice));
        if (code != null) {
            text(getString(R.string.packaged_code_display, code)).setId(R.id.packaged_code);
            if (mapping != null) {
                text(getString(R.string.packaged_saved_product));
                describe(mapping.product());
                button(R.id.packaged_use_known, R.string.packaged_use_known, true,
                        () -> knownQuantity(mapping.product()));
            }
        }
        button(R.id.packaged_scan_barcode, R.string.packaged_scan_barcode, code == null,
                () -> cameraPage(Mode.BARCODE));
        EntryStyle.link(button(R.id.packaged_scan_label, R.string.packaged_scan_label, false,
                () -> cameraPage(Mode.LABEL)), R.drawable.ic_tab_camera);
        EntryStyle.link(button(R.id.packaged_manual, R.string.packaged_manual, false,
                () -> form(null, false)), R.drawable.entry_edit);
        returnToEditor();
    }

    private void barcodeRead(String value) {
        if (value == null) {
            failedCapture(R.string.packaged_barcode_failed);
            return;
        }
        code = value;
        if (!readMapping()) showChoices(R.string.packaged_registry_error);
        else showChoices(mapping == null ? R.string.packaged_unregistered : 0);
    }

    private boolean readMapping() {
        registryRead = false;
        mapping = null;
        try {
            mapping = registry.read(code);
            registryRead = true;
        } catch (RuntimeException unavailable) {
            // The user can still confirm package values for the meal.
        }
        return registryRead;
    }

    private void cameraPage(Mode mode) {
        if (mode == Mode.BARCODE) {
            code = null;
            mapping = null;
            registryRead = false;
        }
        showPage(mode == Mode.BARCODE ? R.string.packaged_scan_barcode : R.string.packaged_scan_label, false);
        previewMode = mode;
        int guide = mode == Mode.BARCODE ? R.string.packaged_barcode_guide : R.string.packaged_label_guide;
        previewStatus = text(getString(guide));
        previewStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        preview = new FrameLayout(this);
        page.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        surface = new SurfaceView(this);
        surface.setSecure(true);
        surface.setId(R.id.packaged_preview);
        SurfaceHolder current = surface.getHolder();
        current.addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { openIfCurrent(holder); }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                openIfCurrent(holder);
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                if (surface != null && holder == surface.getHolder()) releaseCamera();
            }
        });
        preview.addView(surface);
        preview.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)
                -> fitPreview());
        capture = button(R.id.packaged_capture, R.string.packaged_capture, true, this::captureFrame);
        capture.setEnabled(false);
        button(View.NO_ID, R.string.packaged_options, false, () -> showChoices(0));
        returnToEditor();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        } else {
            openCamera();
        }
    }

    @Override public void onRequestPermissionsResult(int requested, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requested, permissions, results);
        if (requested != CAMERA_PERMISSION || previewMode == null) return;
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
            failedCapture(R.string.camera_permission_denied);
        } else {
            openCamera();
        }
    }

    private void openIfCurrent(SurfaceHolder holder) {
        if (surface != null && holder == surface.getHolder()) openCamera();
    }

    private void openCamera() {
        if (!resumed || previewMode == null || surface == null || camera != null || reading
                || !surface.getHolder().getSurface().isValid()
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            int back = -1;
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                    back = i;
                    break;
                }
            }
            if (back < 0) {
                failedCapture(R.string.camera_unavailable);
                return;
            }
            camera = Camera.open(back);
            Camera.Parameters settings = camera.getParameters();
            size = chooseSize(settings.getSupportedPreviewSizes());
            settings.setPreviewSize(size.width, size.height);
            settings.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = settings.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                settings.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(settings);
            int display = getWindowManager().getDefaultDisplay().getRotation() * 90;
            rotation = (info.orientation - display + 360) % 360;
            camera.setDisplayOrientation(rotation);
            camera.setErrorCallback((error, source) -> {
                if (source == camera) failedCapture(R.string.camera_unavailable);
            });
            camera.setPreviewDisplay(surface.getHolder());
            camera.startPreview();
            fitPreview();
            capture.setEnabled(true);
            previewStatus.setText(previewMode == Mode.BARCODE
                    ? R.string.packaged_barcode_guide : R.string.packaged_label_guide);
        } catch (IOException | RuntimeException unavailable) {
            failedCapture(R.string.camera_unavailable);
        }
    }

    private static Camera.Size chooseSize(List<Camera.Size> sizes) {
        Camera.Size best = sizes.get(0);
        long target = 1280L * 960;
        for (Camera.Size option : sizes) {
            if (Math.abs((long) option.width * option.height - target)
                    < Math.abs((long) best.width * best.height - target)) best = option;
        }
        return best;
    }

    private void fitPreview() {
        if (size == null || preview == null || preview.getWidth() == 0 || preview.getHeight() == 0) return;
        boolean portrait = rotation % 180 != 0;
        int width = portrait ? size.height : size.width;
        int height = portrait ? size.width : size.height;
        double scale = Math.min((double) preview.getWidth() / width, (double) preview.getHeight() / height);
        FrameLayout.LayoutParams fit = new FrameLayout.LayoutParams((int) (width * scale), (int) (height * scale),
                Gravity.CENTER);
        surface.setLayoutParams(fit);
    }

    private void captureFrame() {
        if (camera == null || !resumed || previewMode == null || reading) return;
        reading = true;
        capture.setEnabled(false);
        previewStatus.setText(R.string.packaged_reading);
        long token = ++attempt;
        Mode mode = previewMode;
        int width = size.width;
        int height = size.height;
        int orientation = rotation;
        frameTimeout = () -> {
            if (token == attempt) failedCapture(R.string.camera_unavailable);
        };
        MAIN.postDelayed(frameTimeout, 3000);
        try {
            camera.setOneShotPreviewCallback((pixels, source) -> {
                if (source != camera || token != attempt || !resumed) {
                    if (pixels != null) Arrays.fill(pixels, (byte) 0);
                    return;
                }
                cancelFrameTimeout();
                releaseCamera();
                if (pixels == null) failedCapture(R.string.camera_unavailable);
                else {
                    frameTimeout = () -> {
                        if (token == attempt) failedCapture(R.string.packaged_read_timeout);
                    };
                    MAIN.postDelayed(frameTimeout, 20_000);
                    readFrame(new WeakReference<>(this), token, mode, pixels, width, height, orientation);
                }
            });
        } catch (RuntimeException unavailable) {
            failedCapture(R.string.camera_unavailable);
        }
    }

    private static void readFrame(WeakReference<PackagedFoodActivity> owner, long token, Mode mode, byte[] pixels,
                                  int width, int height, int rotation) {
        try {
            READER.execute(() -> {
                String code = null;
                Label label = null;
                try {
                    if (mode == Mode.BARCODE) code = PackagedFoodRecognition.barcode(pixels, width, height);
                    else label = readLabel(InputImage.fromByteArray(pixels, width, height, rotation, ImageFormat.NV21));
                } catch (Exception | LinkageError unavailable) {
                    // A missing frame or local reader uses the same retry and manual entry path.
                } finally {
                    Arrays.fill(pixels, (byte) 0);
                }
                String readCode = code;
                Label readLabel = label;
                MAIN.post(() -> {
                    PackagedFoodActivity screen = owner.get();
                    if (screen != null && screen.resumed && screen.reading && screen.attempt == token
                            && screen.previewMode == mode && !screen.isFinishing()) {
                        if (mode == Mode.BARCODE) screen.barcodeRead(readCode);
                        else if (readLabel == null || !readLabel.hasSuggestion()) {
                            screen.failedCapture(R.string.packaged_label_failed);
                        }
                        else screen.form(readLabel, true);
                    }
                });
            });
        } catch (RejectedExecutionException busy) {
            Arrays.fill(pixels, (byte) 0);
            PackagedFoodActivity screen = owner.get();
            if (screen != null) screen.failedCapture(R.string.packaged_reader_busy);
        }
    }

    static Label readLabel(InputImage image) throws Exception {
        try (var recognizer = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build())) {
            return PackagedFoodRecognition.label(Tasks.await(recognizer.process(image)));
        }
    }

    private void failedCapture(int message) {
        Mode retry = previewMode;
        if (retry == null) return;
        showPage(R.string.packaged_title);
        text(getString(message));
        button(View.NO_ID, R.string.packaged_retry, true, () -> cameraPage(retry));
        if (retry == Mode.BARCODE) {
            button(R.id.packaged_scan_label, R.string.packaged_scan_label, false, () -> cameraPage(Mode.LABEL));
        }
        button(R.id.packaged_manual, R.string.packaged_manual, false, () -> form(null, false));
        button(View.NO_ID, R.string.packaged_options, false, () -> showChoices(0));
        returnToEditor();
    }

    private void stopAttempt() {
        ++attempt;
        reading = false;
        cancelFrameTimeout();
        releaseCamera();
    }

    private void cancelFrameTimeout() {
        if (frameTimeout != null) MAIN.removeCallbacks(frameTimeout);
        frameTimeout = null;
    }

    private void releaseCamera() {
        Camera open = camera;
        camera = null;
        size = null;
        if (capture != null) capture.setEnabled(false);
        if (open == null) return;
        try {
            open.setOneShotPreviewCallback(null);
            open.stopPreview();
        } catch (RuntimeException disconnected) {
            // Preview may already have been stopped by the device.
        }
        try {
            open.release();
        } catch (RuntimeException disconnected) {
            // The camera reference is already invalidated.
        }
    }

    private void form(Label label, boolean captured) {
        showPage(captured ? R.string.packaged_review_label : R.string.packaged_manual);
        text(getString(R.string.packaged_check_values));
        String prefill = label == null || label.name().isEmpty()
                ? mapping == null ? draftName : mapping.product().name() : label.name();
        EditText name = entry(R.id.packaged_name, getString(R.string.meal_food_name), prefill, false);
        Basis detectedBasis = label == null ? null : label.basis();
        EditText basis = entry(R.id.packaged_basis, getString(R.string.packaged_basis_label),
                detectedBasis == null ? "" : detectedBasis.quantity().toPlainString(), true);
        Spinner units = units(detectedBasis == null ? null : detectedBasis.unit());
        EditText consumed = entry(R.id.packaged_quantity, getString(R.string.packaged_quantity_label), "", true);
        text(getString(R.string.packaged_reference_values));
        Nutrients recognized = label == null ? Nutrients.UNKNOWN : label.nutrients();
        BigDecimal[] recognizedValues = PackagedFood.fields(recognized);
        EditText[] fields = new EditText[recognizedValues.length];
        for (int i = 0; i < fields.length; i++) {
            BigDecimal value = recognizedValues[i];
            fields[i] = entry(i == 0 ? R.id.packaged_calories : View.NO_ID, fieldName(this, i),
                    value == null ? "" : value.toPlainString(), true);
        }
        button(R.id.packaged_apply, R.string.packaged_review_values, true, () -> {
            String productName = MealLog.clean(name.getText().toString());
            if (productName.isEmpty()) {
                name.setError(getString(R.string.meal_food_name_error));
                return;
            }
            BigDecimal quantity = positive(basis);
            if (quantity == null) return;
            if (units.getSelectedItemPosition() <= 0) {
                ((TextView) units.getSelectedView()).setError(getString(R.string.packaged_choose_unit));
                return;
            }
            Unit unit = UNITS[units.getSelectedItemPosition() - 1];
            BigDecimal amount = positive(consumed);
            if (amount == null) return;
            BigDecimal[] values = new BigDecimal[fields.length];
            boolean corrected = label != null && ((!label.name().isEmpty() && !label.name().equals(productName))
                    || detectedBasis == null || detectedBasis.unit() != unit
                    || detectedBasis.quantity().compareTo(quantity) != 0);
            for (int i = 0; i < fields.length; i++) {
                String value = MealLog.clean(fields[i].getText().toString());
                if (!value.isEmpty()) {
                    if (!MealLog.isDecimal(value)) {
                        fields[i].setError(getString(R.string.meal_manual_value_error));
                        return;
                    }
                    values[i] = new BigDecimal(value).stripTrailingZeros();
                }
                corrected |= !java.util.Objects.equals(values[i], recognizedValues[i]);
            }
            Product product = new Product(productName, new Basis(quantity, unit), PackagedFood.nutrients(values),
                    captured, captured && corrected);
            compareOrConfirm(product, amount);
        });
        if (captured) button(R.id.packaged_scan_label, R.string.packaged_retry, false, () -> cameraPage(Mode.LABEL));
        button(View.NO_ID, R.string.packaged_options, false, () -> showChoices(0));
        returnToEditor();
    }

    private void knownQuantity(Product product) {
        showPage(R.string.packaged_saved_product);
        describe(product);
        EditText consumed = entry(R.id.packaged_quantity, getString(R.string.packaged_quantity_for_unit,
                product.basis().unit().text), "", true);
        button(R.id.packaged_apply, R.string.packaged_review_values, true, () -> {
            BigDecimal amount = positive(consumed);
            if (amount != null) confirm(product, amount, false);
        });
        button(View.NO_ID, R.string.packaged_options, false, () -> showChoices(0));
        returnToEditor();
    }

    private void compareOrConfirm(Product product, BigDecimal amount) {
        if (mapping == null || mapping.product().sameValues(product)) {
            confirm(product, amount, true);
            return;
        }
        Product prior = mapping.product();
        showPage(R.string.packaged_compare);
        text(getString(R.string.packaged_saved_product));
        describe(prior);
        text(getString(sourceLabel(product)));
        describe(product);
        if (prior.basis().unit() == product.basis().unit()) {
            Basis basis = product.basis();
            text(getString(R.string.packaged_comparison_equivalent, basis.quantity().toPlainString(), basis.unit().text,
                    nutrientSummary(this, prior.forQuantity(basis.quantity(), basis.unit()))));
        } else {
            text(getString(R.string.packaged_compare_units));
        }
        button(R.id.packaged_keep_saved, R.string.packaged_keep_saved, false, () -> {
            if (prior.basis().unit() == product.basis().unit()) confirm(prior, amount, false);
            else knownQuantity(prior);
        });
        button(R.id.packaged_use_new, R.string.packaged_use_new, true, () -> confirm(product, amount, true));
        button(View.NO_ID, R.string.meal_cancel, false, () -> showChoices(0));
        returnToEditor();
    }

    private void confirm(Product product, BigDecimal amount, boolean mayRegister) {
        showPage(R.string.packaged_review_values);
        text(getString(mayRegister ? sourceLabel(product) : R.string.packaged_saved_product));
        describe(product);
        Unit unit = product.basis().unit();
        text(getString(R.string.packaged_consumed_display, amount.toPlainString(), unit.text,
                nutrientSummary(this, product.forQuantity(amount, unit)))).setId(R.id.packaged_consumed);
        button(R.id.packaged_use_once, R.string.packaged_use_once, true, () -> finishWith(product, amount));
        if (mayRegister && code != null) {
            text(getString(R.string.packaged_code_display, code)).setId(R.id.packaged_code);
            if (registryRead) {
                Mapping expected = mapping;
                button(R.id.packaged_register, expected == null ? R.string.packaged_register : R.string.packaged_replace,
                        false, () -> saveMapping(product, amount, expected));
            } else {
                text(getString(R.string.packaged_registry_error));
                button(View.NO_ID, R.string.packaged_reload, false, () -> {
                    readMapping();
                    compareOrConfirm(product, amount);
                });
            }
        }
        button(View.NO_ID, R.string.packaged_options, false, () -> showChoices(0));
        returnToEditor();
    }

    private void saveMapping(Product product, BigDecimal amount, Mapping expected) {
        try {
            if (registry.save(code, expected, product)) {
                finishWith(product, amount);
                return;
            }
        } catch (RuntimeException unavailable) {
            registryRead = false;
            confirm(product, amount, true);
            return;
        }
        showPage(R.string.packaged_compare);
        text(getString(R.string.packaged_registry_changed));
        button(View.NO_ID, R.string.packaged_reload, true, () -> {
            readMapping();
            compareOrConfirm(product, amount);
        });
        button(R.id.packaged_use_once, R.string.packaged_use_once, false, () -> finishWith(product, amount));
        returnToEditor();
    }

    private void finishWith(Product product, BigDecimal amount) {
        setResult(RESULT_OK, new Intent().putExtra(REQUEST, request)
                .putExtra(PRODUCT, PackagedFoodRegistry.encode(product))
                .putExtra(QUANTITY, amount.toPlainString()));
        finish();
    }

    static int sourceLabel(Product product) {
        return product.label() ? R.string.packaged_review_label : R.string.packaged_manual;
    }

    private void describe(Product product) {
        text(product.name());
        text(getString(R.string.meal_nutrition_basis, product.basis().quantity().toPlainString()
                + " " + product.basis().unit().text));
        text(nutrientSummary(this, product.nutrients()));
    }

    static String nutrientSummary(Context context, Nutrients nutrients) {
        BigDecimal[] values = PackagedFood.fields(nutrients);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                parts.add(context.getString(R.string.meal_nutrition_value, context.getString(FIELD_LABELS[i]),
                        PackagedFood.display(values[i]), fieldUnit(i)));
            }
        }
        if (parts.isEmpty()) return context.getString(R.string.meal_nutrition_all_unknown);
        if (nutrients.hasUnknown()) parts.add(context.getString(R.string.meal_food_unknown));
        return String.join(" · ", parts);
    }

    private static String fieldName(Context context, int index) {
        return context.getString(R.string.packaged_field, context.getString(FIELD_LABELS[index]), fieldUnit(index));
    }

    private static String fieldUnit(int index) {
        if (index == 0) return "kcal";
        return index >= 7 ? "mg" : "g";
    }

    private Spinner units(Unit selected) {
        text(getString(R.string.packaged_basis_unit));
        Spinner selector = new Spinner(this);
        selector.setId(R.id.packaged_unit);
        selector.setContentDescription(getString(R.string.packaged_basis_unit));
        String[] options = new String[UNITS.length + 1];
        options[0] = getString(R.string.packaged_choose_unit);
        for (int i = 0; i < UNITS.length; i++) options[i + 1] = getString(UNIT_LABELS[i]);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        selector.setAdapter(adapter);
        selector.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        selector.setSelection(selected == null ? 0 : selected.ordinal() + 1);
        add(selector);
        return selector;
    }

    private BigDecimal positive(EditText input) {
        String value = MealLog.clean(input.getText().toString());
        if (MealLog.isDecimal(value)) {
            BigDecimal parsed = new BigDecimal(value);
            if (parsed.signum() > 0) return parsed;
        }
        input.setError(getString(R.string.meal_food_amount_error));
        return null;
    }

    private EditText entry(int id, String label, String value, boolean numeric) {
        TextView caption = text(label);
        EditText input = new EditText(this);
        if (id == View.NO_ID) id = View.generateViewId();
        input.setId(id);
        caption.setLabelFor(id);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(value);
        add(input);
        return input;
    }

    private void showPage(int heading) {
        showPage(heading, true);
    }

    private void showPage(int heading, boolean scrolls) {
        View focus = getCurrentFocus();
        if (focus instanceof EditText) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
        stopAttempt();
        previewMode = null;
        surface = null;
        preview = null;
        previewStatus = null;
        capture = null;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        page.setBackgroundColor(getColor(R.color.canvas));
        Foundation.pad(page, R.dimen.page_margin);
        View content = page;
        if (scrolls) {
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.addView(page);
            content = scroll;
        }
        content.setSaveFromParentEnabled(false);
        content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 30) {
            content.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        content.setId(R.id.packaged_screen);
        int margin = scrolls ? 0 : Foundation.size(this, R.dimen.page_margin);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                view.setPadding(margin + safe.left, margin + safe.top, margin + safe.right, margin + safe.bottom);
            } else {
                view.setPadding(margin + insets.getSystemWindowInsetLeft(), margin + insets.getSystemWindowInsetTop(),
                        margin + insets.getSystemWindowInsetRight(), margin + insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(content);
        Foundation.applySystemBars(getWindow(), content, true);
        TextView title = Foundation.text(this, R.style.FitTitle, true);
        title.setText(heading);
        add(title);
    }

    private TextView text(String value) {
        TextView text = Foundation.text(this, R.style.FitBody, false);
        text.setText(value);
        add(text);
        return text;
    }

    private void returnToEditor() {
        EntryStyle.quiet(button(R.id.packaged_return, R.string.packaged_return, false, this::finish));
    }

    private Button button(int id, int label, boolean primary, Runnable click) {
        Button button = new Button(this);
        button.setId(id);
        button.setText(label);
        Foundation.setAction(button, primary, R.style.FitLabel, R.dimen.touch);
        LinearLayout owner = page;
        button.setOnClickListener(view -> {
            if (owner == page && resumed && !isFinishing()) click.run();
        });
        add(button);
        return button;
    }

    private void add(View view) {
        Foundation.add(page, view, R.dimen.space_small);
    }
}
