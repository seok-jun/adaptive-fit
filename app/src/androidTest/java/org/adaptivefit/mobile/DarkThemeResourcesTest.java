package org.adaptivefit.mobile;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import java.util.concurrent.FutureTask;

/** Run on a fresh API 36 fixture, once per device theme, with camera permission granted. */
@TargetApi(36)
public final class DarkThemeResourcesTest extends Instrumentation {
    private static final int STATUS = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
    private static final int NAVIGATION = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
    private static final int[] COLORS = {
            R.color.canvas, R.color.surface, R.color.ink, R.color.muted, R.color.active, R.color.on_active,
            R.color.inactive, R.color.error, R.color.control_track, R.color.action_secondary, R.color.disabled_surface
    };
    private static final int[] LIGHT = {
            0xfff3f5ef, 0xffffffff, 0xff152b22, 0xff465c50, 0xff185a41, 0xffffffff,
            0xff525d56, 0xff9b282e, 0xffe2e9e3, 0xffe7eee8, 0xffe4e6e3
    };
    private static final int[] DARK = {
            0xff0f1412, 0xff1a211e, 0xffe8efea, 0xff9db0a6, 0xff2fb57a, 0xff0b1410,
            0xff8a9a92, 0xffff7a7a, 0xff2c3631, 0xff232b27, 0xff252c29
    };
    private String expectedMode;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        expectedMode = args == null ? null : args.getString("theme");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            require(Build.VERSION.SDK_INT >= 36, "requires API 36 or later");
            require("light".equals(expectedMode) || "dark".equals(expectedMode), "supply -e theme light|dark");
            require(!getTargetContext().getDatabasePath("workouts.db").exists()
                    && !getTargetContext().getDatabasePath("coaching.db").exists(), "requires a fresh fixture");
            require(getTargetContext().checkSelfPermission(Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED, "grant camera permission to the synthetic fixture");
            boolean dark = "dark".equals(expectedMode);
            verify(MainActivity.class, dark, false);
            verify(BodyProfileActivity.class, dark, false);
            verify(FeedbackActivity.class, dark, false);
            verify(DailyCoachActivity.class, dark, false);
            verify(CoachSettingsActivity.class, dark, true);
            verify(CameraSelectionActivity.class, dark, true);
            result.putString("stream", "PASS " + expectedMode + " palettes, system bars and protected screens");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void verify(Class<? extends Activity> type, boolean dark, boolean secure) throws Exception {
        Activity screen = startActivitySync(new Intent(getTargetContext(), type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            waitForIdleSync();
            onMain(this, () -> {
                String name = type.getSimpleName();
                require(isDark(screen) == dark, name + " configuration");
                int[] expected = dark ? DARK : LIGHT;
                for (int i = 0; i < COLORS.length; i++) {
                    require(screen.getColor(COLORS[i]) == expected[i],
                            name + " " + screen.getResources().getResourceEntryName(COLORS[i]));
                }

                ViewGroup content = screen.findViewById(android.R.id.content);
                View root = content.getChildAt(0);
                require(root.getBackground() instanceof ColorDrawable canvas && canvas.getColor() == expected[0],
                        name + " screen canvas");
                TypedValue background = new TypedValue();
                for (int attr : new int[]{android.R.attr.windowBackground, android.R.attr.statusBarColor,
                        android.R.attr.navigationBarColor}) {
                    require(screen.getTheme().resolveAttribute(attr, background, true)
                                    && background.data == expected[0],
                            name + " " + screen.getResources().getResourceEntryName(attr) + " canvas");
                }
                int appearance = screen.getWindow().getInsetsController().getSystemBarsAppearance();
                require((appearance & (STATUS | NAVIGATION)) == (dark ? 0 : STATUS | NAVIGATION),
                        name + " both bar icon requests match the " + expectedMode + " canvas");
                require(((screen.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0)
                        == secure, name + " capture policy");

                require(screen.getTheme().resolveAttribute(android.R.attr.colorBackground, background, true)
                        && background.data == (dark ? 0xff303030 : 0xfffafafa), name + " Material theme background");
                Button recommended = new Button(screen);
                Foundation.repAction(recommended, true);
                require(recommended.getCurrentTextColor() == expected[5], name + " recommended button text");
            });
        } finally {
            onMain(this, screen::finish);
            waitForIdleSync();
        }
    }

    static boolean isDark(Activity activity) {
        return (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static void onMain(Instrumentation instrumentation, Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        instrumentation.runOnMainSync(task);
        task.get();
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
