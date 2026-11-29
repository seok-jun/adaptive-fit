package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/** Runs with locally generated fixtures after clearing the target app's data. */
public final class BodyRecordsScreenTest extends Instrumentation
        implements Application.ActivityLifecycleCallbacks {
    private final AtomicInteger requests = new AtomicInteger();
    private Context target;
    private volatile DashboardActivity home;
    private volatile BodyDetailActivity detail;
    // Only accessed on the main thread.
    private BodyDetailActivity detailToSave;
    private Bundle savedDetail;
    private LocalDate today;
    private String theme;
    private boolean large;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args.getString("theme", "light");
        large = "large".equals(args.getString("font"));
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector connector = CoachHttp.connector;
        Application app = null;
        try {
            target = getTargetContext();
            app = (Application) target.getApplicationContext();
            Configuration configuration = target.getResources().getConfiguration();
            check("light".equals(theme) || "dark".equals(theme), "theme argument");
            check(((configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
                    == "dark".equals(theme), "device theme matches argument");
            check(large ? configuration.fontScale >= 1.99f : Math.abs(configuration.fontScale - 1f) < .01f,
                    "device font scale matches argument");
            today = LocalDate.now();
            app.registerActivityLifecycleCallbacks(this);
            CoachHttp.connector = url -> {
                requests.incrementAndGet();
                return new FakeHttp.Exchange(url, exchange -> FakeHttp.Answer.status(503, "{}"), null);
            };
            verifyFreshInstall();
            verifyLegacyOnly();
            verifyCombined();
            check(requests.get() == 0, "body screens sent a provider request");
            report.putString("stream", "PASS fresh and populated store fingerprints, DB precedence and legacy backup, "
                    + "periods, missing lines and average, optional records, rendered text, accessibility, "
                    + "contrast, tap targets, rotation and zero provider requests\n"
                    + "Screenshots in cache/body-spec/: " + name("home") + ", " + name("detail") + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + Log.getStackTraceString(failure));
        } finally {
            closeScreens();
            if (app != null) app.unregisterActivityLifecycleCallbacks(this);
            CoachHttp.connector = connector;
        }
        finish(status, report);
    }

    private void verifyFreshInstall() throws Exception {
        Map<String, String> before = fingerprint();
        check(before.isEmpty(), "fresh install data directories");
        BodyCard card = openHome(R.id.body_status, target.getString(R.string.body_empty));
        ui(() -> {
            completeText(card.findViewById(R.id.body_status), target.getString(R.string.body_empty));
            return null;
        });
        openDetail();
        await(() -> detail.findViewById(R.id.body_status) != null
                && detail.findViewById(R.id.body_weight_chart) != null, "detail empty chart");
        View panel = detail.findViewById(R.id.body_chart_panel);
        reveal(panel);
        ui(() -> {
            completeText(panel.findViewById(R.id.body_status), target.getString(R.string.body_empty));
            check(pixelCount(plot(detail), R.color.chart_grid) > 0, "empty chart axis is visible");
            check(pixelCount(plot(detail), R.color.chart_body_soft) == 0, "empty chart has no measurement");
            return null;
        });
        check(before.equals(fingerprint()) && requests.get() == 0, "fresh screens changed stores or called provider");
        closeScreens();
    }

    private void verifyLegacyOnly() throws Exception {
        check(target.getSharedPreferences("coaching", Context.MODE_PRIVATE).edit()
                .putString(today.minusDays(1).toString(), "74.8").commit(), "seed preferences");
        Map<String, String> before = fingerprint();
        BodyCard card = openHome(R.id.body_latest, "74.8 kg");
        ui(() -> {
            completeText(card.findViewById(R.id.body_latest), "74.8 kg");
            return null;
        });
        openDetail();
        await(() -> chartSummary().contains("74.8 kg"), "legacy detail weight");
        tap(detail.findViewById(R.id.body_measurements));
        verifyRow(0, today.minusDays(1), "74.8 kg");
        check(before.equals(fingerprint()) && requests.get() == 0, "legacy-only screens changed stores or called provider");
        closeScreens();
    }

    private void verifyCombined() throws Exception {
        Path data = target.getDataDir().toPath();
        Files.createDirectories(data.resolve("databases"));
        try (CoachingStore coaching = new CoachingStore(target)) {
            coaching.saveWeight(today, kg("74.2"));
            coaching.saveWeight(today.minusDays(2), kg("75"));
            coaching.saveWeight(today.minusDays(90), kg("81"));
            coaching.saveWeight(today.minusYears(1).plusDays(1), kg("82"));
            coaching.saveWeight(today.minusYears(1), kg("83"));
            coaching.saveWeight(today.plusDays(1), kg("66"));
        }

        CoachSettings.save(target, CoachModels.Vendor.OPENAI, "body-fixture", null,
                List.of(), false, "synthetic-body-credential");
        check(CoachSettings.generation(target) != null, "synthetic coach connection is active");

        // A pending preferences backup is the logical store. Read it without restoring it.
        StringBuilder legacy = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><map>");
        entry(legacy, today, "99.9");
        entry(legacy, today.minusDays(1), "74.8");
        entry(legacy, today.minusDays(5), "75.4");
        entry(legacy, today.minusDays(6), "75.6");
        entry(legacy, today.minusDays(29), "76.1");
        entry(legacy, today.minusDays(30), "78");
        entry(legacy, today.minusDays(89), "80");
        Files.write(data.resolve("shared_prefs/coaching.xml.bak"),
                legacy.append("</map>").toString().getBytes(StandardCharsets.UTF_8));
        Map<String, String> before = fingerprint();
        BodyCard card = openHome(R.id.body_latest, "74.2 kg");
        ui(() -> {
            fullView(card);
            completeText(card.findViewById(R.id.body_latest), "74.2 kg");
            completeText(card.findViewById(R.id.body_date), date(today));
            check(touchSize(card), "home body card target");
            check(card.findViewById(R.id.body_bmi) == null && card.findViewById(R.id.body_height) == null
                    && card.findViewById(R.id.body_goal) == null && card.findViewById(R.id.body_remaining) == null
                    && card.findViewById(R.id.body_fat) == null && card.findViewById(R.id.body_muscle) == null,
                    "default home hides optional items");
            assertNode(card, "최근 체중 74.2kg, 30일간 1.9kg 감소", true);
            check(pixelCount(plot(home), R.color.chart_body_soft) > 0, "home has soft measurement points");
            return null;
        });
        screenshot(card, "home");
        openDetail();
        await(() -> chartSummary().contains("6건"), "30-day detail measurements");
        View panel = detail.findViewById(R.id.body_chart_panel);
        reveal(panel);
        ui(() -> {
            check(detail.findViewById(R.id.body_fat_chart) == null
                    && detail.findViewById(R.id.body_muscle_chart) == null, "default optional charts hidden");
            check(!chartSummary().contains("목표선"), "default target line hidden");
            assertContrast();
            verifyPlot();
            return null;
        });
        screenshot(panel, "detail");
        verifyPeriodsAndState();

        BodyRecords synthetic = BodyRecords.read(target, today, last ->
                new BodyRecords.Extras(kg("175"), kg("72"),
                        Map.of(today.minusDays(2), kg("22.4"), today, kg("22.1")),
                        Map.of(today.minusDays(1), kg("36.4"))));
        ui(() -> {
            detail.showRecords(synthetic);
            check(detail.findViewById(R.id.body_fat_chart) != null
                    && detail.findViewById(R.id.body_muscle_chart) != null, "supplied optional charts");
            check(chartSummary().contains("목표선 72.0 kg"), "supplied target line legend");
            return null;
        });
        reveal(plot(detail));
        ui(() -> {
            check(pixelCount(plot(detail), R.color.ink) > 0, "supplied dashed target line");
            return null;
        });
        finishDetail();
        await(() -> home != null && home.hasWindowFocus() && hasText(home, R.id.body_latest, "74.2 kg"),
                "home returned and focused");
        // Refresh publishes the body first and replaces the report link after the last workout card.
        View initial = ui(() -> {
            View reports = home.findViewById(R.id.home_exercise_reports_slot);
            home.refresh();
            return reports;
        });
        await(() -> {
            View reports = home.findViewById(R.id.home_exercise_reports_slot);
            return reports != null && reports != initial;
        }, "home reloaded");
        BodyCard resumedCard = ui(() -> {
            BodyCard current = home.findViewById(R.id.home_body_slot);
            current.bind(synthetic);
            return current;
        });
        reveal(resumedCard.findViewById(R.id.body_latest));
        ui(() -> {
            assertNode(resumedCard, "최근 체중 74.2kg, 30일간 1.9kg 감소, 목표 72.0kg까지 2.2kg", true);
            return null;
        });
        verifyChip(resumedCard, R.id.body_height, "키 175.0 cm");
        verifyChip(resumedCard, R.id.body_bmi, "BMI 24.2");
        verifyChip(resumedCard, R.id.body_fat, "체지방률 22.1%");
        verifyChip(resumedCard, R.id.body_muscle, "골격근량 36.4 kg");
        verifyChip(resumedCard, R.id.body_goal, "목표 체중 72.0 kg");
        verifyChip(resumedCard, R.id.body_remaining, "목표까지 -2.2 kg");
        check(before.equals(fingerprint()) && requests.get() == 0, "populated screens changed stores or called provider");
    }

    private void verifyPeriodsAndState() throws Exception {
        int[] identifiers = {R.id.body_30_days, R.id.body_90_days, R.id.body_year};
        String[] labels = {"30일", "90일", "1년"};
        reveal((View) detail.findViewById(R.id.body_30_days).getParent());
        ui(() -> {
            Rect previous = new Rect();
            for (int i = 0; i < identifiers.length; i++) {
                TextView button = detail.findViewById(identifiers[i]);
                completeText(button, labels[i]);
                check(touchSize(button), "period target " + labels[i]);
                Rect bounds = new Rect();
                check(button.getGlobalVisibleRect(bounds) && !Rect.intersects(bounds, previous), "period overlap");
                assertNode(button, labels[i], true);
                previous = bounds;
            }
            return null;
        });
        tap(detail.findViewById(R.id.body_measurements));
        verifyRow(0, today, "74.2 kg");
        verifyRow(1, today.minusDays(1), "74.8 kg");
        verifyRow(2, today.minusDays(2), "75.0 kg");
        verifyRow(3, today.minusDays(5), "75.4 kg");
        verifyRow(4, today.minusDays(6), "75.6 kg");
        verifyRow(5, today.minusDays(29), "76.1 kg");
        check(rowCount() == 6, "30-day starts at day -29");
        tap(detail.findViewById(R.id.body_90_days));
        await(() -> chartSummary().contains("8건"), "90-day chart");
        verifyRow(6, today.minusDays(30), "78.0 kg");
        verifyRow(7, today.minusDays(89), "80.0 kg");
        check(rowCount() == 8, "90-day starts at day -89");
        tap(detail.findViewById(R.id.body_year));
        await(() -> chartSummary().contains("10건"), "year chart");
        verifyRow(8, today.minusDays(90), "81.0 kg");
        verifyRow(9, today.minusYears(1).plusDays(1), "82.0 kg");
        check(rowCount() == 10, "year starts after the anniversary");
        tap(detail.findViewById(R.id.body_30_days));
        await(() -> chartSummary().contains("6건"), "return to 30-day chart");
        tap(detail.findViewById(R.id.body_year));
        BodyDetailActivity old = detail;
        int orientation = ui(() -> old.getResources().getConfiguration().orientation);
        runOnMainSync(() -> {
            savedDetail = null;
            detailToSave = old;
            old.setRequestedOrientation(orientation == Configuration.ORIENTATION_PORTRAIT
                    ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        });
        await(() -> detail != old && detail.getResources().getConfiguration().orientation != orientation
                && chartSummary().contains("10건"), "rotated and reloaded detail");
        ui(() -> {
            check(detail.findViewById(R.id.body_year).isSelected(), "year selection restored");
            check(detail.findViewById(R.id.body_measurement_list) != null, "expanded measurement list restored");
            check(savedDetail != null, "rotation captured outgoing detail state");
            check("YEAR".equals(savedDetail.getString("period")), "rotation saved selected period");
            check(savedDetail.getBoolean("expanded"), "rotation saved expanded measurement list");
            for (String key : savedDetail.keySet()) {
                check(!key.toLowerCase(java.util.Locale.ROOT).contains("weight")
                        && !"74.2".equals(String.valueOf(savedDetail.get(key))), "body weight in activity bundle");
            }
            return null;
        });
        BodyDetailActivity rotated = detail;
        runOnMainSync(() -> rotated.setRequestedOrientation(orientation == Configuration.ORIENTATION_PORTRAIT
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(() -> detail != rotated && detail.hasWindowFocus()
                && detail.getResources().getConfiguration().orientation == orientation
                && chartSummary().contains("10건"), "restored original orientation");
    }

    private void verifyPlot() {
        View plot = plot(detail);
        Bitmap pixels = bitmap(plot);
        try {
            int soft = plot.getContext().getColor(R.color.chart_body_soft);
            int mean = plot.getContext().getColor(R.color.chart_body);
            int inset = Math.round(5 * plot.getResources().getDisplayMetrics().density);
            int gap = inset + (int) ((29 - 3.5) / 29 * (pixels.getWidth() - 2 * inset));
            int joined = inset + (int) ((29 - 0.5) / 29 * (pixels.getWidth() - 2 * inset));
            check(!columnHas(pixels, gap, soft) && !columnHas(pixels, gap, mean), "missing dates break both lines");
            check(columnHas(pixels, joined, soft) && columnHas(pixels, joined, mean),
                    "consecutive observations show measured and moving-average strokes");
        } finally {
            pixels.recycle();
        }
    }

    private static boolean columnHas(Bitmap pixels, int x, int color) {
        for (int y = 0; y < pixels.getHeight(); y++) if (pixels.getPixel(x, y) == color) return true;
        return false;
    }

    private void assertContrast() {
        BodyChart chart = detail.findViewById(R.id.body_weight_chart);
        int background = ((ColorDrawable) chart.getBackground()).getColor();
        Context context = chart.getContext();
        for (int token : new int[]{R.color.chart_body_soft, R.color.chart_body}) {
            check(contrast(context.getColor(token), background) >= 3, "measurement contrast");
        }
        for (int token : new int[]{R.color.ink, R.color.muted}) {
            check(contrast(context.getColor(token), background) >= 4.5, "text contrast");
        }
        check(contrast(context.getColor(R.color.on_active), context.getColor(R.color.active)) >= 4.5,
                "selected period contrast");
        check(contrast(context.getColor(R.color.ink), context.getColor(R.color.action_secondary)) >= 4.5,
                "unselected period and chip text contrast");
    }

    private static double contrast(int first, int second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private static double luminance(int color) {
        return .2126 * channel(color >> 16) + .7152 * channel(color >> 8) + .0722 * channel(color);
    }

    private static double channel(int color) {
        double component = (color & 255) / 255.0;
        return component <= .04045 ? component / 12.92 : Math.pow((component + .055) / 1.055, 2.4);
    }

    private static int pixelCount(View plot, int token) {
        Bitmap bitmap = bitmap(plot);
        try {
            int color = plot.getContext().getColor(token);
            int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
            bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
            int count = 0;
            for (int pixel : pixels) if (pixel == color) count++;
            return count;
        } finally {
            bitmap.recycle();
        }
    }

    private static Bitmap bitmap(View view) {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }

    private BodyCard openHome(int id, String expected) throws Exception {
        Intent intent = new Intent(target, DashboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        home = (DashboardActivity) startActivitySync(intent);
        await(() -> hasText(home, id, expected)
                        && home.findViewById(R.id.home_selected_volume) != null
                        && home.findViewById(R.id.home_exercise_reports_slot) != null,
                "dashboard body and all workout cards");
        BodyCard card = ui(() -> home.findViewById(R.id.home_body_slot));
        reveal(card);
        return card;
    }

    private void openDetail() throws Exception {
        ActivityMonitor monitor = addMonitor(BodyDetailActivity.class.getName(), null, false);
        try {
            tap(home.findViewById(R.id.home_body_slot));
            detail = (BodyDetailActivity) waitForMonitorWithTimeout(monitor, 5_000);
            check(detail != null, "body card opens detail");
        } finally {
            removeMonitor(monitor);
        }
    }

    private void finishDetail() {
        BodyDetailActivity current = detail;
        if (current != null) runOnMainSync(current::finish);
        detail = null;
        waitForIdleSync();
    }

    private void closeScreens() {
        if (home != null) runOnMainSync(home::finish);
        finishDetail();
        home = null;
    }

    private void verifyRow(int index, LocalDate day, String amount) throws Exception {
        TextView row = ui(() -> (TextView) ((ViewGroup) detail.findViewById(R.id.body_measurement_list)).getChildAt(index));
        reveal(row);
        ui(() -> {
            completeText(row, date(day) + " · " + amount);
            return null;
        });
    }

    private int rowCount() throws Exception {
        return ui(() -> ((ViewGroup) detail.findViewById(R.id.body_measurement_list)).getChildCount());
    }

    private void verifyChip(View card, int id, String expected) throws Exception {
        TextView chip = card.findViewById(id);
        reveal(chip);
        ui(() -> {
            completeText(chip, expected);
            return null;
        });
    }

    private String chartSummary() {
        BodyChart graph = detail == null ? null : detail.findViewById(R.id.body_weight_chart);
        return graph == null ? "" : graph.summary().toString();
    }

    private static View plot(Activity activity) {
        View graph = activity.findViewById(R.id.body_weight_chart);
        return graph.findViewById(R.id.body_chart_plot);
    }

    private static boolean hasText(Activity activity, int id, String expected) {
        TextView label = activity.findViewById(id);
        return label != null && expected.contentEquals(label.getText());
    }

    private static void assertNode(View view, String expected, boolean clickable) {
        check(view.isAttachedToWindow(), "accessibility node attached");
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        try {
            CharSequence label = node.getContentDescription() == null ? node.getText() : node.getContentDescription();
            check(label != null && label.toString().contains(expected) && node.isClickable() == clickable
                    && node.isVisibleToUser(), "accessibility label and action " + expected);
        } finally {
            node.recycle();
        }
    }

    private static void completeText(TextView view, String expected) {
        fullView(view);
        check(expected.contentEquals(view.getText()), "expected visible text " + expected);
        check(view.getLayout() != null && view.getLayout().getLineCount() == view.getLineCount()
                && view.getLineCount() > 0, "nonempty final text layout " + expected);
        int last = view.getLineCount() - 1;
        check(view.getLayout().getLineEnd(last) == expected.length()
                && view.getLayout().getLineBottom(last) <= view.getHeight() - view.getCompoundPaddingTop()
                - view.getCompoundPaddingBottom(), "last character and line visible " + expected);
        for (int i = 0; i <= last; i++) {
            check(view.getLayout().getEllipsisCount(i) == 0
                    && view.getLayout().getLineWidth(i) <= view.getWidth() - view.getCompoundPaddingLeft()
                    - view.getCompoundPaddingRight() + 1, "text fits available width " + expected);
        }
    }

    private static void fullView(View view) {
        Rect visible = new Rect();
        check(view.getLocalVisibleRect(visible) && visible.width() == view.getWidth()
                && visible.height() == view.getHeight(), "view fully visible: " + view
                + " visible=" + visible + " size=" + view.getWidth() + "x" + view.getHeight());
    }

    private static boolean touchSize(View view) {
        int minimum = Foundation.size(view.getContext(), R.dimen.body_touch);
        return view.getWidth() >= minimum && view.getHeight() >= minimum;
    }

    private void reveal(View view) throws Exception {
        check(view != null, "view exists");
        CountDownLatch frame = new CountDownLatch(1);
        await(() -> {
            View root = view.getRootView();
            if (!view.isAttachedToWindow() || !view.isShown() || !view.isLaidOut()
                    || view.getWidth() == 0 || view.getHeight() == 0
                    || view.isLayoutRequested() || root.isLayoutRequested()) return false;

            ScrollView scroll = scrollParent(view);
            if (scroll.isLayoutRequested()) return false;
            Rect bounds = new Rect();
            view.getDrawingRect(bounds);
            scroll.offsetDescendantRectToMyCoords(view, bounds);
            // Align inside the inset padding. ScrollView clamps at the bottom of the page.
            scroll.scrollTo(0, bounds.top - scroll.getPaddingTop());
            if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated()) {
                root.getViewTreeObserver().registerFrameCommitCallback(frame::countDown);
            } else {
                root.postOnAnimation(() -> root.postOnAnimation(frame::countDown));
            }
            root.invalidate();
            return true;
        }, "layout ready to reveal " + view);
        check(frame.await(5, TimeUnit.SECONDS), "frame submitted after revealing " + view);
        ui(() -> {
            fullView(view);
            return null;
        });
    }

    private static ScrollView scrollParent(View view) {
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView scroll) return scroll;
        }
        throw new AssertionError("scroll container for " + view);
    }

    private void tap(View view) throws Exception {
        reveal(view);
        int[] screen = ui(() -> {
            fullView(view);
            check(touchSize(view), "touch target at least 48dp");
            int[] location = new int[2];
            view.getLocationOnScreen(location);
            location[0] += view.getWidth() / 2;
            location[1] += view.getHeight() / 2;
            return location;
        });
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, screen[0], screen[1], 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        waitForIdleSync();
    }

    private void screenshot(View section, String name) throws Exception {
        reveal(section);
        Bitmap image = getUiAutomation().takeScreenshot();
        check(image != null, "window screenshot");
        File folder = new File(target.getCacheDir(), "body-spec");
        check(folder.isDirectory() || folder.mkdir(), "screenshot folder");
        try (FileOutputStream file = new FileOutputStream(new File(folder, name(name)))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, file), "screenshot saved");
        } finally {
            image.recycle();
        }
    }

    private String name(String section) {
        return "body-spec-" + theme + (large ? "-200" : "") + "-" + section + ".png";
    }

    private Map<String, String> fingerprint() throws Exception {
        Map<String, String> hash = new TreeMap<>();
        Path data = target.getDataDir().toPath();
        for (String directory : new String[]{"databases", "shared_prefs"}) {
            Path root = data.resolve(directory);
            if (!Files.exists(root)) continue;
            try (Stream<Path> contents = Files.walk(root)) {
                for (Path path : contents.toArray(Path[]::new)) {
                    byte[] bytes = Files.isDirectory(path) ? null : Files.readAllBytes(path);
                    hash.put(data.relativize(path).toString(), bytes == null ? "directory"
                            : Arrays.toString(MessageDigest.getInstance("SHA-256").digest(bytes)));
                }
            }
        }
        return hash;
    }

    private static void entry(StringBuilder xml, LocalDate date, String value) {
        xml.append("<string name=\"").append(date).append("\">").append(value).append("</string>");
    }

    private String date(LocalDate value) { return ExerciseRecordsDates.format(value, today); }

    private static BigDecimal kg(String value) { return new BigDecimal(value); }

    private void await(Callable<Boolean> ready, String message) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        do {
            if (ui(ready)) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(message);
    }

    private <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> call = new FutureTask<>(action);
        runOnMainSync(call);
        return call.get();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @Override public void onActivityResumed(Activity activity) {
        if (activity instanceof BodyDetailActivity body) detail = body;
        if (activity instanceof DashboardActivity dashboard) home = dashboard;
    }

    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {
        if (Build.VERSION.SDK_INT < 29 && activity == detailToSave) {
            // Before API 29, defer the copy until the current save call has returned.
            new Handler(Looper.getMainLooper()).post(() -> captureSavedDetail(activity, state));
        }
    }

    @Override public void onActivityPostSaveInstanceState(Activity activity, Bundle state) {
        captureSavedDetail(activity, state);
    }

    private void captureSavedDetail(Activity activity, Bundle state) {
        if (activity == detailToSave) {
            savedDetail = new Bundle(state);
            detailToSave = null;
        }
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
