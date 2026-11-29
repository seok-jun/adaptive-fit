package org.adaptivefit.mobile;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.UiAutomation;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.FutureTask;

/** Checks the system bars in composed display captures on a synthetic API 36 fixture. */
@TargetApi(36)
public final class SystemBarsScreenshotTest extends DarkThemeScreenshotTest {
    private record BarBounds(Rect display, int statusHeight, int navigationHeight) {}
    private record Contrast(int background, int icon, double ratio) {}

    private String nav;
    private boolean dark;

    @Override public void onCreate(Bundle args) {
        nav = args == null ? null : args.getString("nav");
        super.onCreate(args);
    }

    @Override CaptureOutput captureOutput(Context target, String deviceTheme) {
        require("gesture".equals(nav) || "threebutton".equals(nav), "supply -e nav gesture|threebutton");
        Resources resources = target.getResources();
        // This API 36 framework resource reflects the active navigation overlay.
        int modeId = resources.getIdentifier("config_navBarInteractionMode", "integer", "android");
        require(modeId != 0, "cannot read the device navigation mode");
        int mode = resources.getInteger(modeId);
        require(mode == ("gesture".equals(nav) ? 2 : 0),
                "device navigation mode is " + mode + ", expected " + nav + " (gesture=2, threebutton=0)");
        dark = "dark".equals(deviceTheme);
        return new CaptureOutput("systembars", deviceTheme + "-" + nav, "system bar screenshots");
    }

    @Override boolean captureFrame(Activity activity, String name, WindowSample sample) throws Exception {
        UiAutomation automation = getUiAutomation();
        automation.waitForIdle(300, 10_000);
        BarBounds bars = barBounds(activity, name);
        Bitmap png = automation.takeScreenshot();
        require(png != null, name + " full display screenshot");
        try {
            String path = savePng(png, name).getAbsolutePath();
            int width = png.getWidth();
            int height = png.getHeight();
            require(bars.display().equals(new Rect(0, 0, width, height)), name + " full-screen display bounds");
            // Sample the status indicators and the center of the bottom bar where the controls sit.
            // Skip the bar boundaries so a divider or a rounded display corner cannot count as an icon.
            int statusHeight = bars.statusHeight();
            Rect status = new Rect(width * 5 / 8, statusHeight / 5, width - 1, statusHeight * 4 / 5);
            Rect navigation = new Rect(width / 4, height - bars.navigationHeight() + 1, width * 3 / 4, height - 1);
            boolean statusPassed = checkBar(png, status, name, "status");
            boolean navigationPassed = checkBar(png, navigation, name, "navigation");
            recordEvidence(name + " PNG=" + path);
            return statusPassed && navigationPassed;
        } finally {
            png.recycle();
        }
    }

    private BarBounds barBounds(Activity activity, String name) throws Exception {
        FutureTask<BarBounds> task = new FutureTask<>(() -> {
            View decor = activity.getWindow().getDecorView();
            WindowInsets insets = decor.getRootWindowInsets();
            require(decor.hasWindowFocus() && insets != null, name + " focused window and bar insets");
            Insets status = insets.getInsets(WindowInsets.Type.statusBars());
            Insets navigation = insets.getInsets(WindowInsets.Type.navigationBars());
            require(status.top >= 5 && navigation.bottom >= 3 && navigation.left == 0 && navigation.right == 0
                    && !insets.isVisible(WindowInsets.Type.ime()), name + " visible top and bottom bars without IME");
            return new BarBounds(activity.getWindowManager().getCurrentWindowMetrics().getBounds(),
                    status.top, navigation.bottom);
        });
        runOnMainSync(task);
        return task.get();
    }

    private boolean checkBar(Bitmap png, Rect region, String name, String bar) {
        Contrast result = measure(png, region);
        boolean polarity = dark ? Color.luminance(result.icon()) > Color.luminance(result.background())
                : Color.luminance(result.icon()) < Color.luminance(result.background());
        boolean passed = polarity && result.ratio() >= 3.0;
        recordEvidence(String.format(Locale.ROOT, "%s %s %s background=%s icon=%s contrast=%.2f:1 region=%s",
                passed ? "PASS" : "FAIL", name, bar, rgb(result.background()), rgb(result.icon()),
                result.ratio(), region.toShortString()));
        return passed;
    }

    private static Contrast measure(Bitmap png, Rect region) {
        int[] pixels = new int[region.width() * region.height()];
        png.getPixels(pixels, 0, region.width(), region.left, region.top, region.width(), region.height());
        Map<Integer, Integer> histogram = new HashMap<>();
        int background = pixels[0];
        int highestFrequency = 0;
        for (int pixel : pixels) {
            int frequency = histogram.merge(pixel, 1, Integer::sum);
            if (frequency > highestFrequency) {
                background = pixel;
                highestFrequency = frequency;
            }
        }
        double backgroundLuminance = Color.luminance(background) + 0.05;
        double best = 1;
        int icon = background;
        for (int pixel : histogram.keySet()) {
            double luminance = Color.luminance(pixel) + 0.05;
            double ratio = Math.max(luminance, backgroundLuminance) / Math.min(luminance, backgroundLuminance);
            if (ratio > best) {
                best = ratio;
                icon = pixel;
            }
        }
        return new Contrast(background, icon, best);
    }
}
