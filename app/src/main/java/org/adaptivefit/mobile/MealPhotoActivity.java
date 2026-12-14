package org.adaptivefit.mobile;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@SuppressWarnings("deprecation") // Same in-memory preview API as PackagedFoodActivity.
public final class MealPhotoActivity extends AppThemeActivity {
    private static final int PICK = 1, PERMISSION = 2;
    private static final long READ_MS = 25_000;
    private static final String REQUEST = "meal_photo_request", LABEL = "meal_photo_label";
    private static final String TARGET_DAY = "meal_photo_target_day", EDIT_ID = "meal_photo_edit_id";
    private static final String UNITS = "meal_photo_units", BASES = "meal_photo_bases";
    private static final String ORIGIN_NAMES = "meal_photo_origin_names", ORIGIN_AMOUNTS = "meal_photo_origin_amounts";
    private static final String NAMES = "meal_photo_names", AMOUNTS = "meal_photo_amounts", FLAGS = "meal_photo_flags";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newFixedThreadPool(2);
    static final ExecutorService HISTORY = Executors.newSingleThreadExecutor();

    private record Prepared(MealPhotoImage image, MealPhotoClassifier.Decision decision,
                            MealPhotoProvider.Connection connection, MealPhotoQuota.Status quota) {}
    private interface Reader { MealPhotoImage read() throws IOException; }
    private record Source(Reader reader, Runnable cancel) {}

    private record CameraFrame(AtomicReference<byte[]> bytes, int width, int height, int rotation) {
        MealPhotoImage read() throws IOException {
            byte[] pixels = bytes.getAndSet(null);
            if (pixels == null) throw new IOException();
            try {
                return MealPhotoImage.camera(pixels, width, height, rotation);
            } finally {
                Arrays.fill(pixels, (byte) 0);
            }
        }

        void cancel() {
            byte[] pixels = bytes.getAndSet(null);
            if (pixels != null) Arrays.fill(pixels, (byte) 0);
        }
    }

    LinearLayout page;
    private ImageView previewImage;
    private SurfaceView surface;
    private FrameLayout cameraFrame;
    private Camera camera;
    private Camera.Size size;
    private Button shutter;
    private int rotation;
    private boolean resumed, picking, askingPermission, resetOnResume;
    private volatile long selection;
    private long request, previewDeadline;
    private Prepared prepared;
    private Source reading;
    private MealPhotoProvider.Attempt sending;
    private Runnable deadline;
    private MealPhotoReview review;

    private MealPhotoHistory.Target historyTarget;

    static Intent launch(Context context, long request, LocalDate day, long editId) {
        return new Intent(context, MealPhotoActivity.class).putExtra(REQUEST, request)
                .putExtra(TARGET_DAY, day.toString()).putExtra(EDIT_ID, editId);
    }

    static boolean matches(Intent intent, long request) {
        return intent != null && intent.getLongExtra(REQUEST, 0) == request;
    }

    static boolean label(Intent data) { return data.getBooleanExtra(LABEL, false); }

    static List<MealPhotoResult.Row> rows(Intent data) {
        ArrayList<String> names = data.getStringArrayListExtra(NAMES);
        ArrayList<String> amounts = data.getStringArrayListExtra(AMOUNTS);
        ArrayList<String> units = data.getStringArrayListExtra(UNITS);
        ArrayList<String> originNames = data.getStringArrayListExtra(ORIGIN_NAMES);
        ArrayList<String> originAmounts = data.getStringArrayListExtra(ORIGIN_AMOUNTS);
        int[] flags = data.getIntArrayExtra(FLAGS);
        int[] bases = data.getIntArrayExtra(BASES);
        if (flags == null || flags.length > MealPhotoResult.MAX_ROWS || bases == null || bases.length != flags.length
                || !sameSize(flags.length, names, amounts, units, originNames, originAmounts)) return List.of();
        List<MealPhotoResult.Row> rows = new ArrayList<>();
        for (int i = 0; i < flags.length; i++) {
            if (amounts.get(i) == null || flags[i] < 0 || flags[i] > 7
                    || bases[i] < 0 || bases[i] >= MealLog.Basis.values().length) return List.of();
            boolean history = (flags[i] & 4) != 0;
            BigDecimal amount = history ? MealPhotoResult.historyAmount(amounts.get(i))
                    : MealPhotoResult.grams(amounts.get(i));
            MealPhotoResult.Origin origin = null;
            if (originNames.get(i) != null) {
                String visibleText = originAmounts.get(i);
                BigDecimal visible = visibleText == null ? null : MealPhotoResult.grams(visibleText);
                if (visibleText != null && visible == null) return List.of();
                origin = new MealPhotoResult.Origin(originNames.get(i), visible);
            } else if (originAmounts.get(i) != null || (history && (flags[i] & 1) != 0)) {
                return List.of();
            }
            MealPhotoResult.Row row = new MealPhotoResult.Row(names.get(i), amount, units.get(i),
                    MealLog.Basis.values()[bases[i]], history, (flags[i] & 1) != 0, (flags[i] & 2) != 0, origin);
            if (!MealPhotoResult.validRow(row)) return List.of();
            rows.add(row);
        }
        return rows;
    }

    @SafeVarargs
    private static boolean sameSize(int size, List<String>... parts) {
        for (List<String> part : parts) if (part == null || part.size() != size) return false;
        return true;
    }

    private static MealPhotoHistory.Target historyTarget(Intent data) {
        try {
            return MealPhotoHistory.Target.read(data.getStringExtra(TARGET_DAY), data.getLongExtra(EDIT_ID, -1));
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        request = getIntent().getLongExtra(REQUEST, 0);
        historyTarget = request > 0 ? historyTarget(getIntent()) : null;
        TopLevelTabs.registerBack(this, this::cancelAndFinish);
        options(0);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (resetOnResume) {
            resetOnResume = false;
            options(R.string.meal_photo_closed);
        }
        openCamera();
    }

    @Override protected void onPause() {
        resumed = false;
        if (!picking && !askingPermission) {
            stop();
            resetOnResume = true;
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        stop();
        super.onDestroy();
    }

    @SuppressLint("GestureBackNavigation") // API 33+ registers the platform callback above.
    @Override public void onBackPressed() { cancelAndFinish(); }

    private void cancelAndFinish() {
        stop();
        finish();
    }

    private void options(int note) {
        stop();
        show(R.string.meal_photo_title, true);
        if (note != 0) text(page, getString(note), false);
        button(page, R.id.meal_photo_camera, R.string.meal_photo_camera, true, this::cameraPage);
        button(page, R.id.meal_photo_gallery, R.string.meal_photo_gallery, false, this::gallery);
        manual();
    }

    private void gallery() {
        stop();
        try {
            picking = true;
            startActivityForResult(MealPhotoGate.photoPicker(), PICK);
        } catch (RuntimeException unavailable) {
            picking = false;
            options(R.string.meal_photo_bad_image);
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK || !picking) return;
        picking = false;
        if (result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        var clips = data.getClipData();
        if (uri == null || (clips != null && (clips.getItemCount() != 1
                || !uri.equals(clips.getItemAt(0).getUri())))) {
            options(R.string.meal_photo_bad_image);
            return;
        }
        Context app = getApplicationContext();
        var read = new MealPhotoGate.Read();
        analyze(new Source(() -> MealPhotoGate.readLocal(app, uri, read), read::cancel));
    }

    private void cameraPage() {
        stop();
        show(R.string.meal_photo_camera, false);
        cameraFrame = new FrameLayout(this);
        page.addView(cameraFrame, new LinearLayout.LayoutParams(-1, 0, 1));
        surface = new SurfaceView(this);
        surface.setSecure(true);
        cameraFrame.addView(surface);
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { if (isCurrent(holder)) openCamera(); }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                if (isCurrent(holder)) openCamera();
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) { if (isCurrent(holder)) releaseCamera(); }
        });
        cameraFrame.addOnLayoutChangeListener((view, a, b, c, d, e, f, g, h) -> fitCamera());
        shutter = button(page, R.id.meal_photo_shutter, R.string.meal_photo_shutter, true, this::captureFrame);
        shutter.setEnabled(false);
        button(page, R.id.meal_photo_choose_again, R.string.meal_photo_reselect, false, () -> options(0));
        manual();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera();
        else {
            askingPermission = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, PERMISSION);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != PERMISSION || !askingPermission) return;
        askingPermission = false;
        if (grants.length == 0 || grants[0] != PackageManager.PERMISSION_GRANTED) {
            options(R.string.meal_photo_camera_denied);
        } else openCamera();
    }

    private boolean isCurrent(SurfaceHolder holder) { return surface != null && surface.getHolder() == holder; }

    private void openCamera() {
        if (!resumed || surface == null || shutter == null || camera != null
                || !surface.getHolder().getSurface().isValid()
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            int count = Camera.getNumberOfCameras(), back = 0;
            for (; back < count; back++) {
                Camera.getCameraInfo(back, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) break;
            }
            if (back == count) throw new IOException();
            camera = Camera.open(back);
            Camera.Parameters settings = camera.getParameters();
            size = settings.getSupportedPreviewSizes().get(0);
            long desired = 1280L * 960;
            for (Camera.Size candidate : settings.getSupportedPreviewSizes()) {
                if (Math.abs((long) candidate.width * candidate.height - desired)
                        < Math.abs((long) size.width * size.height - desired)) size = candidate;
            }
            settings.setPreviewSize(size.width, size.height);
            settings.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = settings.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                settings.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(settings);
            rotation = (info.orientation - getWindowManager().getDefaultDisplay().getRotation() * 90 + 360) % 360;
            camera.setDisplayOrientation(rotation);
            camera.setErrorCallback((error, from) -> { if (from == camera) options(R.string.meal_photo_camera_failed); });
            camera.setPreviewDisplay(surface.getHolder());
            camera.startPreview();
            fitCamera();
            shutter.setEnabled(true);
        } catch (IOException | RuntimeException failed) {
            options(R.string.meal_photo_camera_failed);
        }
    }

    private void fitCamera() {
        if (surface == null || size == null || cameraFrame.getWidth() == 0 || cameraFrame.getHeight() == 0) return;
        int w = rotation % 180 == 0 ? size.width : size.height;
        int h = rotation % 180 == 0 ? size.height : size.width;
        float scale = Math.min(cameraFrame.getWidth() / (float) w, cameraFrame.getHeight() / (float) h);
        surface.setLayoutParams(new FrameLayout.LayoutParams(Math.round(w * scale), Math.round(h * scale), Gravity.CENTER));
    }

    private void captureFrame() {
        if (!resumed || camera == null || !shutter.isEnabled()) return;
        shutter.setEnabled(false);
        long token = selection;
        int width = size.width, height = size.height, orientation = rotation;
        timeout(token, 3000L, R.string.meal_photo_camera_failed);
        try {
            camera.setOneShotPreviewCallback((pixels, from) -> {
                if (from != camera || token != selection || !resumed || pixels == null) {
                    if (pixels != null) Arrays.fill(pixels, (byte) 0);
                    return;
                }
                var frame = new CameraFrame(new AtomicReference<>(pixels), width, height, orientation);
                analyze(new Source(frame::read, frame::cancel));
            });
        } catch (RuntimeException failed) {
            options(R.string.meal_photo_camera_failed);
        }
    }

    private void releaseCamera() {
        Camera previous = camera;
        camera = null;
        if (previous != null) {
            try { previous.release(); } catch (RuntimeException closed) { /* Already detached. */ }
        }
    }

    private void analyze(Source source) {
        stop();
        reading = source;
        show(R.string.meal_photo_checking, true);
        manual();
        long token = selection;
        timeout(token, READ_MS, R.string.meal_photo_bad_image);
        Context app = getApplicationContext();
        WORK.execute(() -> {
            MealPhotoImage image = null;
            boolean handedOff = false;
            try {
                if (selection != token) return;
                image = source.reader().read();
                if (selection != token) return;
                MealPhotoClassifier.Decision decision = MealPhotoClassifier.classify(app.getAssets(), image.bitmap,
                        () -> selection == token);
                if (selection != token) return;
                boolean food = decision == MealPhotoClassifier.Decision.FOOD
                        || decision == MealPhotoClassifier.Decision.CONFIRM_FOOD;
                MealPhotoProvider.Connection connection = food ? MealPhotoProvider.capture(app) : null;
                MealPhotoQuota.Status status = MealPhotoQuota.Status.UNAVAILABLE;
                if (connection != null) {
                    try (MealPhotoQuota quota = MealPhotoQuota.open(app, image.fingerprint)) {
                        status = quota.check(LocalDate.now());
                    } catch (IOException unavailable) {
                        // Fail closed before asking for consent.
                    }
                }
                Prepared result = new Prepared(image, decision, connection, status);
                handedOff = MAIN.post(() -> accept(token, result));
            } catch (Exception failed) {
                MAIN.post(() -> { if (selection == token && resumed) options(R.string.meal_photo_bad_image); });
            } finally {
                if (!handedOff && image != null) image.close();
            }
        });
    }

    private void accept(long token, Prepared result) {
        if (!resumed || token != selection) {
            result.image().close();
            return;
        }
        clearTimeout();
        reading = null;
        prepared = result;
        if (result.decision() == MealPhotoClassifier.Decision.LABEL) {
            stop();
            show(R.string.meal_photo_label_title, true);
            text(page, getString(R.string.meal_photo_label_help), false);
            button(page, R.id.meal_photo_label, R.string.packaged_title, true, () -> {
                setResult(RESULT_OK, new Intent().putExtra(REQUEST, request).putExtra(LABEL, true));
                finish();
            });
            manual();
        } else if (result.decision() == MealPhotoClassifier.Decision.MANUAL) {
            options(R.string.meal_photo_bad_image);
        } else if (result.connection() == null || !result.connection().active()) {
            options(R.string.meal_photo_unsupported);
        } else if (result.quota() != MealPhotoQuota.Status.AVAILABLE) {
            options(quotaMessage(result.quota()));
        } else {
            previewDeadline = SystemClock.elapsedRealtime() + MealPhotoProvider.PREVIEW_MS;
            timeout(token, MealPhotoProvider.PREVIEW_MS, R.string.meal_photo_closed);
            preview(result.decision() == MealPhotoClassifier.Decision.CONFIRM_FOOD);
        }
    }

    private void preview(boolean needsFoodCheck) {
        Prepared shown = prepared;
        long token = selection;
        if (shown == null || !shown.connection().active() || SystemClock.elapsedRealtime() > previewDeadline) {
            options(R.string.meal_photo_closed);
            return;
        }
        show(needsFoodCheck ? R.string.meal_photo_food_check : R.string.meal_photo_preview_title, true);
        previewImage = new ImageView(this);
        previewImage.setId(R.id.meal_photo_preview);
        previewImage.setAdjustViewBounds(true);
        previewImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewImage.setMaxHeight(Foundation.size(this, R.dimen.meal_photo_preview_height));
        previewImage.setContentDescription(getString(R.string.meal_photo_selected));
        previewImage.setImageBitmap(shown.image().bitmap);
        Foundation.add(page, previewImage, R.dimen.space_small);
        if (needsFoodCheck) {
            text(page, getString(R.string.meal_photo_food_check_help), false);
            button(page, R.id.meal_photo_confirm_food, R.string.meal_photo_confirm_food, true, () -> {
                if (prepared == shown && selection == token) preview(false);
            });
        } else {
            MealPhotoProvider.Connection connection = shown.connection();
            text(page, getString(R.string.meal_photo_receiver, connection.vendor(), connection.chosen().model), true);
            text(page, getString(R.string.meal_photo_consent), false);
            text(page, getString(connection.chosen().vendor == CoachModels.Vendor.OPENAI
                    ? R.string.meal_photo_retention_openai : R.string.meal_photo_retention_claude), false);
            text(page, getString(R.string.meal_photo_limits), false);
            button(page, R.id.meal_photo_consent, R.string.meal_photo_send, true, () -> send(shown, token));
        }
        button(page, R.id.meal_photo_choose_again, R.string.meal_photo_reselect, false, () -> options(0));
        manual();
    }

    private void send(Prepared photo, long token) {
        if (!resumed || isFinishing() || prepared != photo || selection != token || sending != null) return;
        if (SystemClock.elapsedRealtime() > previewDeadline || !photo.connection().active()) {
            options(R.string.meal_photo_closed);
            return;
        }
        MealPhotoProvider.Attempt attempt = new MealPhotoProvider.Attempt(photo.connection(), photo.image(),
                () -> token == selection, SystemClock.elapsedRealtime() + MealPhotoProvider.SEND_MS);
        sending = attempt;
        prepared = null;
        show(R.string.meal_photo_sending, true);
        manual();
        timeout(token, MealPhotoProvider.SEND_MS, R.string.meal_photo_failed);
        Context app = getApplicationContext();
        WORK.execute(() -> {
            try (MealPhotoImage image = photo.image(); MealPhotoQuota quota = MealPhotoQuota.open(app, image.fingerprint)) {
                List<MealPhotoResult.Candidate> result = attempt.send(image, image.jpeg, quota::claim);
                MAIN.post(() -> displayResult(token, attempt, result));
            } catch (MealPhotoProvider.Denied denied) {
                MAIN.post(() -> { if (token == selection && resumed) options(quotaMessage(denied.status)); });
            } catch (Exception invalid) {
                MAIN.post(() -> { if (token == selection && resumed) options(R.string.meal_photo_failed); });
            }
        });
    }

    private void displayResult(long token, MealPhotoProvider.Attempt attempt, List<MealPhotoResult.Candidate> result) {
        if (token != selection || !resumed || sending != attempt) return;
        clearTimeout();
        if (!attempt.publish(() -> {
            if (result.isEmpty()) {
                options(R.string.meal_photo_no_rows);
            } else {
                review = new MealPhotoReview(this, result);
                review.render();
                loadHistory(review, result);
            }
        })) options(R.string.meal_photo_closed);
    }

    void transfer(MealPhotoReview shown, List<MealPhotoResult.Row> rows) {
        if (shown != review) return;
        MealPhotoProvider.Attempt attempt = sending;
        if (attempt == null || !resumed || !attempt.apply(() -> {
            setResult(RESULT_OK, resultIntent(request, rows));
            finish();
        })) options(R.string.meal_photo_closed);
    }

    void loadHistory(MealPhotoReview shown, List<MealPhotoResult.Candidate> candidates) {
        MealPhotoHistory.Target target = historyTarget;
        if (target == null) return;
        long token = selection;
        HISTORY.execute(() -> {
            MealStore.Recent snapshot = null;
            MealPhotoHistory proposals = null;
            try (MealStore store = new MealStore(getApplicationContext())) {
                snapshot = store.photoHistory(target.day(), target.excludeId());
                proposals = new MealPhotoHistory(snapshot.meals(), candidates);
            } catch (RuntimeException unavailable) {
                // Photo editing remains available when local history cannot be read.
            }
            long revision = snapshot == null ? -1 : snapshot.revision();
            MealPhotoHistory result = proposals;
            MAIN.post(() -> {
                if (currentReview(token, shown)) shown.historyLoaded(result, revision);
            });
        });
    }

    void verifyHistory(MealPhotoReview shown, long revision, Consumer<Boolean> checked) {
        long token = selection;
        HISTORY.execute(() -> {
            long epoch = -1;
            try (MealStore store = new MealStore(getApplicationContext())) {
                epoch = store.verifyPhotoHistory(revision);
            } catch (RuntimeException unavailable) {
                // A stale or unreadable suggestion will be refreshed.
            }
            long verified = epoch;
            MAIN.post(() -> {
                if (currentReview(token, shown)) checked.accept(MealStore.isPhotoHistoryCurrent(verified));
            });
        });
    }

    private boolean currentReview(long token, MealPhotoReview shown) {
        return token == selection && resumed && !isFinishing() && review == shown && sending != null;
    }

    static Intent resultIntent(long request, List<MealPhotoResult.Row> rows) {
        ArrayList<String> names = new ArrayList<>(), amounts = new ArrayList<>(), units = new ArrayList<>();
        ArrayList<String> originNames = new ArrayList<>(), originAmounts = new ArrayList<>();
        int[] flags = new int[rows.size()], bases = new int[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            MealPhotoResult.Row row = rows.get(i);
            flags[i] = (row.fromPhoto() ? 1 : 0) | (row.corrected() ? 2 : 0) | (row.fromHistory() ? 4 : 0);
            bases[i] = row.basis().ordinal();
            names.add(row.name());
            amounts.add(row.amount().toPlainString());
            units.add(row.unit());
            MealPhotoResult.Origin origin = row.origin();
            originNames.add(origin == null ? null : origin.name());
            originAmounts.add(origin == null || origin.visible() == null ? null : origin.visible().toPlainString());
        }
        return new Intent().putExtra(REQUEST, request).putStringArrayListExtra(NAMES, names)
                .putStringArrayListExtra(AMOUNTS, amounts).putStringArrayListExtra(UNITS, units)
                .putStringArrayListExtra(ORIGIN_NAMES, originNames).putStringArrayListExtra(ORIGIN_AMOUNTS, originAmounts)
                .putExtra(FLAGS, flags).putExtra(BASES, bases);
    }

    private void timeout(long token, long delay, int message) {
        clearTimeout();
        deadline = () -> { if (selection == token && !isFinishing()) options(message); };
        MAIN.postDelayed(deadline, delay);
    }

    private void clearTimeout() {
        if (deadline != null) MAIN.removeCallbacks(deadline);
        deadline = null;
    }

    private void stop() {
        selection++;
        Source source = reading;
        reading = null;
        if (source != null) source.cancel().run();
        clearTimeout();
        releaseCamera();
        surface = null;
        cameraFrame = null;
        shutter = null;
        clearPreview();
        if (prepared != null) prepared.image().close();
        prepared = null;
        MealPhotoProvider.Attempt attempt = sending;
        sending = null;
        if (attempt != null) attempt.cancel();
        if (review != null) review.close();
        review = null;
    }

    private void clearPreview() {
        if (previewImage != null) previewImage.setImageDrawable(null);
        previewImage = null;
    }

    private int quotaMessage(MealPhotoQuota.Status reason) {
        return switch (reason) {
            case DUPLICATE -> R.string.meal_photo_duplicate;
            case LIMIT -> R.string.meal_photo_limit;
            default -> R.string.meal_photo_failed;
        };
    }

    void manual() {
        button(page, R.id.meal_photo_manual, R.string.meal_photo_manual, false, this::cancelAndFinish);
    }

    void show(int heading, boolean scroll) {
        clearPreview();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(getColor(R.color.canvas));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        Foundation.pad(page, R.dimen.space_medium);
        if (scroll) {
            ScrollView scroller = new ScrollView(this);
            scroller.setFillViewport(true);
            scroller.addView(page, new ScrollView.LayoutParams(-1, -2));
            content.addView(scroller, new LinearLayout.LayoutParams(-1, -1));
        } else content.addView(page, new LinearLayout.LayoutParams(-1, -1));
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });
        setContentView(content);
        Foundation.applySystemBars(getWindow(), content, true);
        text(page, getString(heading), true);
        page.requestFocus();
    }

    TextView text(LinearLayout parent, String value, boolean heading) {
        TextView text = Foundation.text(this, heading ? R.style.FitHeading : R.style.FitBody, heading);
        text.setText(value);
        Foundation.add(parent, text, R.dimen.space_small);
        return text;
    }

    Button button(LinearLayout parent, int id, int label, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setId(id);
        button.setText(label);
        Foundation.setAction(button, primary, R.style.FitBody, R.dimen.touch);
        button.setOnClickListener(view -> action.run());
        Foundation.add(parent, button, R.dimen.space_small);
        return button;
    }
}
