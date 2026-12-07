package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/** On a fresh emulator only. Substitute the camera result, keeping Android's actual return path. */
public final class CameraCatalogTest extends Instrumentation {
    private static final String NAME = "My Row";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        Context context = getTargetContext();
        int code = Activity.RESULT_CANCELED;
        try (WorkoutStore store = new WorkoutStore(context)) {
            check(!context.getDatabasePath("workouts.db").exists(), "requires a fresh fixture");
            String[] defaults = ExerciseCatalog.visibleNames(store.catalogForScreen());
            check(defaults.length == 4, "default catalog");
            // Launch the app before asking its startup provider for the ML Kit context.
            deliver(Activity.RESULT_CANCELED, false);
            checkChestFly(defaults);
            checkPermissionDenied();
            check(!context.getDatabasePath("workouts.db").exists(), "cancel created a database");
            store.registerExercise(NAME, ExerciseBodyPart.BACK, BigDecimal.valueOf(23), 10);
            String[] names = ExerciseCatalog.visibleNames(store.catalogForScreen());
            check(NAME.equals(ExerciseNameMatcher.match(Collections.singletonList(
                    Arrays.asList("MY", "row")), names, ExerciseCatalog::comparisonName).exercise), "saved key");
            deliver(Activity.RESULT_OK, true);
            store.setExerciseHidden(NAME, true);
            check(!Arrays.asList(ExerciseCatalog.visibleNames(store.catalogForScreen())).contains(NAME), "hidden");
            deliver(Activity.RESULT_OK, false);
            try (android.database.Cursor history = store.history(NAME)) {
                check(history.getCount() == 0, "unexpected set");
            }
            report.putString("stream", "PASS denial/manual, hidden alias, synthetic ML Kit CHEST FLY, cancel, custom name, draft restored, stale hidden result, no sets");
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        }
        finish(code, report);
    }

    private void checkChestFly(String[] defaults) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(1100, 340, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        paint.setTextSize(120);
        canvas.drawText("CHEST FLY", 90, 210, paint);
        try (TextRecognizer reader = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build())) {
            Text text = Tasks.await(reader.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS);
            ExerciseNameMatcher.Result result = CameraSelectionActivity.readName(text, defaults);
            check(!result.allowsShape() && result.exercise == null, "unregistered chest fly must stop");
            check("펙덱 플라이".equals(CameraSelectionActivity.suggestion(text)), "fly suggestion");
            canvas.drawColor(Color.WHITE);
            canvas.drawText("LEG EXTENSION", 30, 210, paint);
            Text leg = Tasks.await(reader.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS);
            check("레그 익스텐션".equals(CameraSelectionActivity.suggestion(leg)), "leg suggestion");
            ExerciseNameMatcher.Result hidden = CameraSelectionActivity.readCatalogName(text, Arrays.asList(
                    new ExerciseCatalog.Entry("Chest Fly", ExerciseBodyPart.CHEST, true),
                    new ExerciseCatalog.Entry("펙덱 플라이", ExerciseBodyPart.CHEST, false)));
            check(hidden == ExerciseNameMatcher.Result.HIDDEN && !hidden.allowsShape(), "hidden alias");
            String[] registered = {"레그 프레스", "체스트 플라이"};
            check("체스트 플라이".equals(CameraSelectionActivity.readName(text, registered).exercise),
                    "registered chest fly must use saved name");
        } finally {
            bitmap.recycle();
        }
    }

    // The test device denies CAMERA with user-fixed before this runner starts.
    private void checkPermissionDenied() {
        Context context = getTargetContext();
        check(context.checkSelfPermission(android.Manifest.permission.CAMERA)
                != android.content.pm.PackageManager.PERMISSION_GRANTED, "requires CAMERA denied, user-fixed");
        Activity screen = startActivitySync(MainActivity.forRecording(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            View root = screen.getWindow().getDecorView();
            runOnMainSync(() -> find(root, context.getString(R.string.camera_entry)).performClick());
            long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
            boolean[] ready = {false};
            do {
                android.os.SystemClock.sleep(150);
                runOnMainSync(() -> ready[0] = screen.hasWindowFocus()
                        && find(root, context.getString(R.string.camera_entry)) != null);
            } while (!ready[0] && android.os.SystemClock.elapsedRealtime() < deadline);
            check(ready[0], "permission denial did not return");
            runOnMainSync(() -> find(root, context.getString(R.string.exercise_leg_press)).performClick());
            waitForIdleSync();
            runOnMainSync(() -> ready[0] = visibleInput(root) != null);
            check(ready[0], "manual entry after denial");
        } finally {
            runOnMainSync(screen::finish);
            waitForIdleSync();
        }
    }

    private void deliver(int result, boolean opens) {
        Context context = getTargetContext();
        Activity screen = startActivitySync(MainActivity.forRecording(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Intent data = new Intent().putExtra(CameraSelectionActivity.EXTRA_EXERCISE, NAME);
        ActivityMonitor monitor = addMonitor(CameraSelectionActivity.class.getName(),
                new ActivityResult(result, data), true);
        try {
            waitForIdleSync();
            View root = screen.getWindow().getDecorView();
            runOnMainSync(() -> {
                Button camera = find(root, context.getString(R.string.camera_entry));
                if (camera != null) camera.performClick();
            });
            waitForIdleSync();
            check(monitor.getHits() == 1, "camera not launched");
            boolean[] ui = new boolean[2];
            runOnMainSync(() -> {
                ui[0] = find(root, context.getString(R.string.camera_entry)) != null;
                ui[1] = find(root, context.getString(R.string.edit_weight, "23")) != null;
            });
            check(ui[0] != opens && ui[1] == opens, "wrong return screen " + Arrays.toString(ui));
            if (opens) {
                runOnMainSync(() -> {
                    find(root, context.getString(R.string.edit_weight, "23")).performClick();
                    visibleInput(root).setText("24.25");
                    screen.findViewById(R.id.tab_workout).performClick();
                    find(root, context.getString(R.string.camera_entry)).performClick();
                });
                waitForIdleSync();
                String[] restored = new String[1];
                runOnMainSync(() -> {
                    EditText input = visibleInput(root);
                    if (input != null) restored[0] = input.getText().toString();
                });
                check(monitor.getHits() == 2 && "24.25".equals(restored[0]), "camera lost edited weight");
            }
        } finally {
            removeMonitor(monitor);
            runOnMainSync(screen::finish);
            waitForIdleSync();
        }
    }

    private static EditText visibleInput(View view) {
        if (view instanceof EditText input && input.isShown()) return input;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = visibleInput(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Button find(View view, String text) {
        if (view instanceof Button button && text.contentEquals(button.getText())) return button;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = find(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
