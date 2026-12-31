package org.adaptivefit.mobile;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Captures the rendered app windows on a fresh synthetic fixture, once per device theme. */
@TargetApi(36)
public class DarkThemeScreenshotTest extends Instrumentation {
    private static final int TIMEOUT_SECONDS = 10;
    private static final int REPS = 8;
    private static final BigDecimal LOAD = new BigDecimal("100");

    record WindowSample(int x, int y, int width, int height) {}
    record CaptureOutput(String directory, String prefix, String successLabel) {}

    private final StringBuilder evidence = new StringBuilder();
    private String theme;
    private int nightConfiguration;
    private int canvas;
    private File directory;
    private CaptureOutput output;
    private boolean capturesPassed = true;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args == null ? null : args.getString("theme");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        String summary;
        try {
            Context target = getTargetContext();
            require(Build.VERSION.SDK_INT == 36, "requires an API 36 device");
            require("light".equals(theme) || "dark".equals(theme), "supply -e theme light|dark");
            boolean dark = "dark".equals(theme);
            int deviceMode = dark ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO;
            nightConfiguration = dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
            canvas = dark ? 0xff0f1412 : 0xffffffff;
            require(target.getSystemService(UiModeManager.class).getNightMode() == deviceMode,
                    "set cmd uimode night " + (dark ? "yes" : "no") + " for " + theme);
            verifyTheme(target, "target context");
            require(!target.getDatabasePath("workouts.db").exists()
                            && !target.getDatabasePath("coaching.db").exists()
                            && !target.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).contains("exercise")
                            && target.getSharedPreferences("coach_connection", Context.MODE_PRIVATE).getAll().isEmpty(),
                    "requires fresh synthetic app data with no coaching connection");

            output = captureOutput(target, theme);
            directory = new File(target.getCacheDir(), output.directory());
            require(directory.isDirectory() || directory.mkdirs(), "create " + directory);
            captureScreens(target);
            if (capturesPassed) {
                summary = "PASS " + output.prefix() + " six " + output.successLabel();
                status = Activity.RESULT_OK;
            } else {
                summary = "FAIL " + output.prefix() + " screenshot assertions";
            }
        } catch (Throwable error) {
            summary = "FAIL " + theme + " " + Log.getStackTraceString(error);
        }
        result.putString("stream", summary + "\n" + evidence);
        finish(status, result);
    }

    CaptureOutput captureOutput(Context target, String deviceTheme) {
        return new CaptureOutput("theme-shots", deviceTheme, "window screenshots");
    }

    private void captureScreens(Context target) throws Exception {
        String exercise = target.getResources().getStringArray(R.array.exercises)[0];
        LocalDate today = LocalDate.now();
        try (CoachingStore coaching = new CoachingStore(target)) {
            coaching.saveWeight(today.minusDays(1), new BigDecimal("73"));
            coaching.saveWeight(today, new BigDecimal("72.5"));
        }

        long session;
        try (WorkoutStore workouts = new WorkoutStore(target)) {
            workouts.configure(exercise, LOAD, REPS);
            Activity main = startActivitySync(intent(MainActivity.class));
            try {
                capture(main, "exercise-selection", main.getString(R.string.choose_exercise), null);
                onMain(() -> {
                    Button choice = findText(content(main), Button.class, exercise);
                    require(choice != null && choice.performClick(), "select the synthetic exercise");
                });
                capture(main, "set-input", exercise, REPS);
                onMain(() -> {
                    Button reps = content(main).findViewWithTag(REPS);
                    require(reps.isEnabled() && reps.performClick(), "record the synthetic set");
                });
                session = workouts.openWeight();
                require(session > 0, "synthetic set opened a weight session");
            } finally {
                onMain(main::finish);
            }
        }

        captureActivity(intent(FeedbackActivity.class).putExtra("mode", "weight").putExtra("id", session),
                "workout-summary", R.string.feedback_weight);
        captureActivity(intent(FeedbackActivity.class).putExtra("mode", "period").putExtra("day", today.toString()),
                "history-summary", R.string.feedback_period);
        captureActivity(intent(BodyProfileActivity.class), "coaching", R.string.my_personal);
        captureActivity(intent(DailyCoachActivity.class).putExtra("exercise", exercise),
                "daily-coaching", R.string.daily_coach_title);
    }

    private Intent intent(Class<? extends Activity> activity) {
        return new Intent(getTargetContext(), activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private void captureActivity(Intent intent, String name, int heading) throws Exception {
        Activity activity = startActivitySync(intent);
        try {
            capture(activity, name, activity.getString(heading), null);
        } finally {
            onMain(activity::finish);
        }
    }

    private void capture(Activity activity, String name, String heading, Integer revealTag) throws Exception {
        waitForWindow(activity, name);
        View decor = activity.getWindow().getDecorView();
        CompletableFuture<WindowSample> frame = new CompletableFuture<>();
        onMain(() -> {
            verifyTheme(activity, name);
            View candidate = content(activity).getChildAt(0);
            if (candidate instanceof ViewGroup tabs && tabs.findViewById(R.id.top_level_tabs) != null) {
                candidate = tabs.getChildAt(0);
            }
            ScrollView root = TabsMyPageFlowTest.descendant(candidate, ScrollView.class, view -> true);
            require(root != null, name + " scroll root");
            require(findText(root, TextView.class, heading) != null, name + " screen heading");
            require(root.getBackground() instanceof ColorDrawable background && background.getColor() == canvas,
                    name + " root canvas drawable");
            if (revealTag != null) {
                View control = root.findViewWithTag(revealTag);
                require(control != null && control.getWidth() > 0 && control.getHeight() > 0, name + " set controls");
                control.requestRectangleOnScreen(new Rect(0, 0, control.getWidth(), control.getHeight()), true);
                Rect visible = new Rect();
                require(control.getLocalVisibleRect(visible) && visible.contains(control.getWidth() / 2,
                        control.getHeight() / 2), name + " visible set control");
            }

            // The column's left padding exposes the scroll root's canvas, even when scrolled.
            View column = root.getChildAt(0);
            int[] origin = new int[2];
            root.getLocationInWindow(origin);
            WindowSample sample = new WindowSample(origin[0] + root.getPaddingLeft() + column.getPaddingLeft() / 2,
                    origin[1] + root.getPaddingTop() + column.getPaddingTop() / 2,
                    decor.getWidth(), decor.getHeight());
            require(decor.isHardwareAccelerated(), name + " hardware-rendered window");
            decor.getViewTreeObserver().registerFrameCommitCallback(() -> frame.complete(sample));
            root.invalidate();
        });
        WindowSample sample = frame.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        capturesPassed &= captureFrame(activity, name, sample);
    }

    boolean captureFrame(Activity activity, String name, WindowSample sample) throws Exception {
        Bitmap png = Bitmap.createBitmap(sample.width(), sample.height(), Bitmap.Config.ARGB_8888);
        CompletableFuture<Integer> copy = new CompletableFuture<>();
        try {
            Handler main = new Handler(Looper.getMainLooper());
            onMain(() -> PixelCopy.request(activity.getWindow(), png, status -> copy.complete(status), main));
            int status = copy.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            require(status == PixelCopy.SUCCESS, name + " PixelCopy status " + status);
            int pixel = png.getPixel(sample.x(), sample.y());
            require(pixel == canvas, name + " canvas pixel " + rgb(pixel) + ", expected " + rgb(canvas));
            File pngFile = savePng(png, name);
            recordEvidence("PASS " + name + " canvas=" + rgb(pixel) + " x=" + sample.x() + " y=" + sample.y()
                    + " PNG=" + pngFile.getAbsolutePath());
            return true;
        } finally {
            if (copy.isDone()) png.recycle();
        }
    }

    final File savePng(Bitmap png, String name) throws Exception {
        File file = new File(directory, output.prefix() + "-" + name + ".png");
        try (FileOutputStream stream = new FileOutputStream(file)) {
            require(png.compress(Bitmap.CompressFormat.PNG, 100, stream), "write " + file);
        }
        return file;
    }

    final void recordEvidence(String line) {
        evidence.append(line).append('\n');
    }

    private void waitForWindow(Activity activity, String name) throws Exception {
        long deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        do {
            waitForIdleSync();
            FutureTask<Boolean> ready = new FutureTask<>(() -> {
                View decor = activity.getWindow().getDecorView();
                View root = content(activity).getChildAt(0);
                return decor.hasWindowFocus() && decor.getWidth() > 0 && decor.getHeight() > 0
                        && root != null && root.isLaidOut() && !root.isLayoutRequested();
            });
            runOnMainSync(ready);
            if (ready.get()) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(name + " window did not become ready");
    }

    private void verifyTheme(Context context, String name) {
        int actual = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        require(actual == nightConfiguration, name + " uiMode=" + actual + ", expected " + theme);
    }

    private void onMain(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        runOnMainSync(task);
        task.get();
    }

    private static ViewGroup content(Activity activity) {
        return activity.findViewById(android.R.id.content);
    }

    private static <T extends TextView> T findText(View view, Class<T> type, String text) {
        if (type.isInstance(view) && text.contentEquals(type.cast(view).getText())) return type.cast(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = findText(group.getChildAt(i), type, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    static String rgb(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xffffff);
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
