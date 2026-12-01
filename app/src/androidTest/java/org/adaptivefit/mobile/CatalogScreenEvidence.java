package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;

final class CatalogScreenEvidence {
    private final Instrumentation test;
    private final String theme;
    private final boolean large;
    private final StringBuilder log = new StringBuilder();
    private boolean failureSaved;

    CatalogScreenEvidence(Instrumentation test, Bundle args) {
        this.test = test;
        theme = args == null ? "" : args.getString("theme", "");
        large = args != null && "large".equals(args.getString("font"));
    }

    boolean enabled() { return !theme.isEmpty(); }

    String report() { return log.toString(); }

    void record(String text) { log.append('\n').append(text); }

    void captureFailure(String name, Throwable failure) {
        if (failureSaved) return;
        failureSaved = true;
        Configuration config = test.getTargetContext().getResources().getConfiguration();
        record("API " + Build.VERSION.SDK_INT + " theme=" + theme + " uiMode=" + config.uiMode
                + " fontScale=" + config.fontScale + "\n" + Log.getStackTraceString(failure));
        try {
            Bitmap bitmap = test.getUiAutomation().takeScreenshot();
            if (bitmap == null) {
                record("Failure screenshot unavailable");
            } else {
                try {
                    save(bitmap, name);
                } finally {
                    bitmap.recycle();
                }
            }
        } catch (Exception | AssertionError error) {
            record("Could not save failure screenshot: " + error);
        }
        try {
            AccessibilityNodeInfo root = test.getUiAutomation().getRootInActiveWindow();
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            collect(root, nodes);
            record("Active window: " + (root == null ? "(none)" : root.getPackageName()));
            for (AccessibilityNodeInfo node : nodes) {
                Rect bounds = new Rect();
                node.getBoundsInScreen(bounds);
                record(bounds.toShortString() + " " + node.getClassName() + " " + nodeName(node)
                        + " enabled=" + node.isEnabled() + " selected=" + node.isSelected()
                        + " checked=" + node.isChecked() + " focused=" + node.isFocused()
                        + " error=" + node.getError());
            }
        } catch (Exception | AssertionError error) {
            record("Could not read active window: " + error);
        }
        try {
            Files.write(artifact(name, ".txt").toPath(), report().getBytes(StandardCharsets.UTF_8));
        } catch (Exception | AssertionError error) {
            record("Could not save failure state: " + error);
        }
    }

    <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        test.runOnMainSync(task);
        return task.get();
    }

    <T> T await(Callable<T> condition, String description) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            T value = condition.call();
            if (value != null) return value;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(description);
    }

    List<AccessibilityNodeInfo> window(Predicate<List<AccessibilityNodeInfo>> ready, String description)
            throws Exception {
        return await(() -> {
            AccessibilityNodeInfo root = test.getUiAutomation().getRootInActiveWindow();
            if (root == null || !test.getTargetContext().getPackageName().contentEquals(root.getPackageName())) {
                return null;
            }
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            collect(root, nodes);
            return ready.test(nodes) ? nodes : null;
        }, description);
    }

    private static void collect(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> nodes) {
        if (node == null) return;
        nodes.add(node);
        for (int index = 0; index < node.getChildCount(); index++) collect(node.getChild(index), nodes);
    }

    static AccessibilityNodeInfo named(List<AccessibilityNodeInfo> nodes, String name) {
        return find(nodes, node -> name.contentEquals(nodeName(node)));
    }

    static AccessibilityNodeInfo find(List<AccessibilityNodeInfo> nodes, Predicate<AccessibilityNodeInfo> match) {
        for (AccessibilityNodeInfo node : nodes) if (match.test(node)) return node;
        return null;
    }

    static CharSequence nodeName(AccessibilityNodeInfo node) {
        if (node.getContentDescription() != null) return node.getContentDescription();
        return node.getText() == null ? "" : node.getText();
    }

    static boolean labelled(AccessibilityNodeInfo node, String name) {
        AccessibilityNodeInfo label = node.getLabeledBy();
        return label != null && name.contentEquals(nodeName(label));
    }

    void order(String name, List<AccessibilityNodeInfo> nodes, AccessibilityNodeInfo... expected) {
        int previous = -1;
        StringBuilder ordered = new StringBuilder(name);
        for (AccessibilityNodeInfo node : expected) {
            int index = nodes.indexOf(node);
            check(index > previous, "window order " + name + " after " + ordered);
            previous = index;
            ordered.append(" → ").append(nodeName(node));
            AccessibilityNodeInfo label = node.getLabeledBy();
            if (label != null) ordered.append(" label=").append(nodeName(label));
            ordered.append(" [").append(node.getClassName()).append(", enabled=").append(node.isEnabled())
                    .append(", selected=").append(node.isSelected()).append(", checked=").append(node.isChecked())
                    .append(", focused=").append(node.isFocused()).append(", a11yFocused=")
                    .append(node.isAccessibilityFocused()).append(", error=").append(node.getError()).append(']');
        }
        record(ordered.toString());
    }

    void reveal(View view) throws Exception {
        ui(() -> {
            view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
            return null;
        });
        test.waitForIdleSync();
    }

    Rect revealInScrollViewport(View view) throws Exception {
        ScrollView scroll = ui(() -> {
            for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
                if (parent instanceof ScrollView viewport) return viewport;
            }
            return null;
        });
        check(scroll != null, "target has a vertical ScrollView");
        return await(() -> ui(() -> {
            if (scroll.isLayoutRequested() || view.isLayoutRequested() || !view.isShown()) return null;
            int[] origin = new int[2];
            scroll.getLocationOnScreen(origin);
            Rect viewport = bounds(scroll);
            Rect window = new Rect();
            scroll.getWindowVisibleDisplayFrame(window);
            if (!viewport.intersect(window) || !viewport.intersect(
                    origin[0] + scroll.getPaddingLeft(), origin[1] + scroll.getPaddingTop(),
                    origin[0] + scroll.getWidth() - scroll.getPaddingRight(),
                    origin[1] + scroll.getHeight() - scroll.getPaddingBottom())) return null;

            view.getLocationOnScreen(origin);
            Rect target = new Rect(origin[0], origin[1], origin[0] + view.getWidth(), origin[1] + view.getHeight());
            if (target.isEmpty()) return null;
            if (viewport.contains(target) && bounds(view).contains(target)) return target;
            if (target.bottom > viewport.bottom) {
                scroll.scrollBy(0, target.bottom - viewport.bottom);
            } else if (target.top < viewport.top) {
                scroll.scrollBy(0, target.top - viewport.top);
            }
            return null;
        }), "target fully visible inside the padded scroll viewport: " + ui(view::getTag));
    }

    void tap(View view) throws Exception {
        reveal(view);
        Rect bounds = ui(() -> bounds(view));
        check(!bounds.isEmpty(), "tap requires a visible target");
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    bounds.centerX(), bounds.centerY(), 0);
            try {
                test.sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        test.waitForIdleSync();
    }

    static Rect bounds(View view) {
        Rect rect = new Rect();
        if (!view.getLocalVisibleRect(rect)) return new Rect();
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        // A scrolling View returns its local visible rectangle in content coordinates.
        rect.offset(location[0] - view.getScrollX(), location[1] - view.getScrollY());
        return rect;
    }

    void capture(Activity activity, String name, TextView... text) throws Exception {
        if (!enabled()) return;
        Bitmap bitmap = screenshot(activity);
        try {
            save(bitmap, name);
            for (TextView view : text) {
                Rect region = ui(() -> bounds(view));
                textContrast(bitmap, region, ui(view::getCurrentTextColor), name + " " + ui(view::getText));
            }
        } finally {
            bitmap.recycle();
        }
    }

    void captureDialog(Activity activity, String name, List<AccessibilityNodeInfo> text) throws Exception {
        Bitmap bitmap = screenshot(activity);
        try {
            save(bitmap, name);
            for (AccessibilityNodeInfo node : text) {
                Rect region = new Rect();
                node.getBoundsInScreen(region);
                int[] colors = colors(bitmap, region);
                assertContrast(colors[1], colors[0], 4.5, name + " " + nodeName(node));
            }
        } finally {
            bitmap.recycle();
        }
    }

    void captureCardioChoices(Activity activity, String name, AccessibilityNodeInfo title,
            List<AccessibilityNodeInfo> rows, String selected) throws Exception {
        if (!enabled()) return;
        int size = Foundation.size(activity, R.dimen.space_medium);
        int ink = activity.getColor(R.color.ink);
        boolean rtl = ui(() -> activity.getWindow().getDecorView().getLayoutDirection()) == View.LAYOUT_DIRECTION_RTL;
        Bitmap bitmap = screenshot(activity);
        try {
            save(bitmap, name);
            Rect area = new Rect();
            title.getBoundsInScreen(area);
            int[] titleColors = colors(bitmap, area);
            assertContrast(titleColors[1], titleColors[0], 4.5, name + " " + nodeName(title));
            for (AccessibilityNodeInfo row : rows) {
                row.getBoundsInScreen(area);
                check(area.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight()), "visible choice " + nodeName(row));
                int markerLane = 2 * size + size / 2;
                Rect marker = new Rect(area);
                if (rtl) {
                    marker.right = area.left + markerLane;
                    area.left = marker.right;
                } else {
                    marker.left = area.right - markerLane;
                    area.right = marker.left;
                }
                String detail = name + " " + nodeName(row);
                int[] textColors = colors(bitmap, area);
                assertContrast(textColors[1], textColors[0], 4.5, detail);
                checkChoiceMarker(bitmap, marker, size, ink, selected.contentEquals(nodeName(row)), detail);
            }
        } finally {
            bitmap.recycle();
        }
    }

    private void checkChoiceMarker(Bitmap bitmap, Rect lane, int size, int ink, boolean selected, String name) {
        Rect mark = new Rect(lane.right, lane.bottom, lane.left, lane.top);
        for (int y = lane.top; y < lane.bottom; y++) {
            for (int x = lane.left; x < lane.right; x++) {
                if (bitmap.getPixel(x, y) != ink) continue;
                mark.left = Math.min(mark.left, x);
                mark.top = Math.min(mark.top, y);
                mark.right = Math.max(mark.right, x + 1);
                mark.bottom = Math.max(mark.bottom, y + 1);
            }
        }
        check(mark.width() >= size * 3 / 4 && mark.width() <= size
                && mark.height() >= size * 3 / 4 && mark.height() <= size, "painted choice marker " + name);
        int surface = bitmap.getPixel(lane.left, mark.centerY());
        int center = bitmap.getPixel(mark.centerX(), mark.centerY());
        record(name + " marker bounds=" + mark.toShortString() + " filled=" + (center == ink));
        check(center == (selected ? ink : surface), "rendered choice marker selection " + name);
        assertContrast(ink, surface, 3, name + " marker");
    }

    void graphic(Activity activity, String name, View graphic, int foreground, int background) throws Exception {
        Bitmap bitmap = screenshot(activity);
        try {
            Rect area = ui(() -> bounds(graphic));
            check(area.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight()), "visible graphic " + name);
            int y = area.top + area.height() / 4;
            int painted = bitmap.getPixel(area.left + area.width() / 8, y);
            int surrounding = bitmap.getPixel(Math.max(0, area.left - 4), y);
            check(painted == foreground && surrounding == background, "rendered graphic and surface colors " + name);
            assertContrast(painted, surrounding, 3, name);
        } finally {
            bitmap.recycle();
        }
    }

    private Bitmap screenshot(Activity activity) {
        Configuration config = activity.getResources().getConfiguration();
        boolean dark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        check(theme.equals(dark ? "dark" : "light"), "configured theme " + theme);
        check(Math.abs(config.fontScale - (large ? 2f : 1f)) < .01f, "configured font scale");
        test.waitForIdleSync();
        SystemClock.sleep(250);
        Bitmap bitmap = test.getUiAutomation().takeScreenshot();
        check(bitmap != null, "screenshot unavailable");
        return bitmap;
    }

    private void save(Bitmap bitmap, String name) throws IOException {
        File image = artifact(name, ".png");
        try (FileOutputStream out = new FileOutputStream(image)) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out), "screenshot write " + image.getName());
        }
    }

    private File artifact(String name, String extension) throws IOException {
        File directory = new File(test.getTargetContext().getCacheDir(), "exercise-catalog");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create " + directory);
        String suffix = theme.isEmpty() ? "-default" : "-" + theme;
        return new File(directory, name + suffix + (large ? "-large" : "") + extension);
    }

    private void textContrast(Bitmap bitmap, Rect region, int foreground, String name) {
        assertContrast(foreground, colors(bitmap, region)[0], 4.5, name);
    }

    // The modal's background and solid glyph pixels both come from the composed window.
    private static int[] colors(Bitmap bitmap, Rect region) {
        check(region.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight()), "contrast region outside screenshot");
        region.inset(region.width() / 12, region.height() / 8);
        Map<Integer, Integer> counts = new HashMap<>();
        for (int y = region.top; y < region.bottom; y++) {
            for (int x = region.left; x < region.right; x++) counts.merge(bitmap.getPixel(x, y), 1, Integer::sum);
        }
        int background = 0, most = 0;
        for (Map.Entry<Integer, Integer> pixel : counts.entrySet()) {
            if (pixel.getValue() <= most) continue;
            background = pixel.getKey();
            most = pixel.getValue();
        }
        int foreground = background;
        double strongest = 1;
        for (Map.Entry<Integer, Integer> pixel : counts.entrySet()) {
            double ratio = ratio(pixel.getKey(), background);
            if (pixel.getValue() >= 4 && ratio > strongest) {
                foreground = pixel.getKey();
                strongest = ratio;
            }
        }
        return new int[]{background, foreground};
    }

    private void assertContrast(int foreground, int background, double threshold, String name) {
        double measured = ratio(foreground, background);
        record(String.format(java.util.Locale.ROOT, "%s contrast %.2f:1 (#%08X / #%08X)",
                name, measured, foreground, background));
        check(measured >= threshold, name + " contrast " + measured + ":1, expected " + threshold);
    }

    private static double ratio(int foreground, int background) {
        double alpha = Color.alpha(foreground) / 255.0;
        int blended = Color.rgb((int) Math.round(Color.red(foreground) * alpha + Color.red(background) * (1 - alpha)),
                (int) Math.round(Color.green(foreground) * alpha + Color.green(background) * (1 - alpha)),
                (int) Math.round(Color.blue(foreground) * alpha + Color.blue(background) * (1 - alpha)));
        double a = luminance(blended), b = luminance(background);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private static double luminance(int color) {
        return .2126 * linear(Color.red(color)) + .7152 * linear(Color.green(color)) + .0722 * linear(Color.blue(color));
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
