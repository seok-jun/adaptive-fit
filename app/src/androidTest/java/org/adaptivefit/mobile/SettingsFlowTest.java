package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.text.Layout;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

public final class SettingsFlowTest extends Instrumentation {
    private static final String KEY_PREFIX = "fixture49-head";
    private static final String KEY_SUFFIX = "fixture49-tail";
    private static final String KEY = KEY_PREFIX + "-synthetic-" + KEY_SUFFIX;
    private static final String OPENAI_MODEL = "gpt-synthetic-settings-snapshot-with-a-long-model-name-2026-11-30";
    private static final String CLAUDE_MODEL = "claude-synthetic-settings";
    private static final List<String> LEVELS = List.of("low", "high");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final AtomicInteger requests = new AtomicInteger();
    private Context app;
    private DashboardActivity home;
    private MyPageActivity my;
    private SettingsActivity settings;
    private String theme;
    private boolean large;
    private String stage;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args == null ? "light" : args.getString("theme", "light");
        large = args != null && "large".equals(args.getString("font"));
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int outcome = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        try {
            app = getTargetContext();
            stage = "device theme and font";
            Configuration config = app.getResources().getConfiguration();
            int night = config.uiMode & Configuration.UI_MODE_NIGHT_MASK;
            check(night == ("dark".equals(theme) ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO),
                    "device theme matches the runner argument");
            check(Math.abs(config.fontScale - (large ? 2f : 1f)) < .01f, "device font matches the runner argument");
            CoachHttp.connector = url -> {
                requests.incrementAndGet();
                return new FakeHttp.Exchange(url, ignored -> FakeHttp.Answer.status(503, "{}"), null);
            };

            verifyFresh();
            verifyConnections();
            verifyLayout();
            verifyNavigation();
            stage = "provider access and synthetic credential logs";
            check(requests.get() == 0, "opening settings or navigation contacted a provider");
            verifyNoKeysInLog();
            outcome = Activity.RESULT_OK;
            report.putString("stream", "PASS settings: navigation, resume, four connection states, both providers, "
                    + "read-only storage, zero provider calls, accessibility, contrast and screenshots.\n");
        } catch (Throwable failure) {
            report.putString("stream", "FAIL settings " + stage + "\n" + android.util.Log.getStackTraceString(failure));
        } finally {
            CoachHttp.connector = original;
            if (settings != null) runOnMainSync(settings::finish);
            if (my != null) runOnMainSync(my::finish);
            if (home != null) runOnMainSync(home::finish);
        }
        finish(outcome, report);
    }

    private void verifyFresh() throws Exception {
        stage = "fresh My and Settings";
        Map<String, String> before = storage();
        check(before.isEmpty(), "clear the test app before launching");
        Intent launch = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
        check(launch != null, "launcher intent");
        home = (DashboardActivity) startActivitySync(launch);
        my = open(MyPageActivity.class, home.findViewById(R.id.tab_my));
        settings = open(SettingsActivity.class, my.findViewById(R.id.my_settings));
        summary("아직 연결하지 않았어요. 운동은 바로 기록할 수 있어요.", null, null);
        check(before.equals(storage()) && requests.get() == 0, "fresh Settings created files or sent a request");

        stage = "model editor and theme picker";
        verifyOptions();
        CoachModelSettingsActivity editor = open(CoachModelSettingsActivity.class,
                settings.findViewById(R.id.settings_model_inference));
        ui(() -> {
            check("AI 모델·추론".contentEquals(((TextView) editor.findViewById(R.id.model_switch_title)).getText()),
                    "model editor heading");
            check("AI 코칭 연결".contentEquals(((TextView) editor.findViewById(R.id.model_switch_connection))
                    .createAccessibilityNodeInfo().getText()), "model editor connection action");
            return null;
        });
        backTo(settings);
        ThemeSettingsActivity picker = open(ThemeSettingsActivity.class, settings.findViewById(R.id.settings_theme));
        check(ui(() -> ((RadioButton) picker.findViewById(R.id.theme_device)).isChecked()),
                "device theme is selected");
        backTo(settings);
        check(before.equals(storage()) && requests.get() == 0, "settings entries changed files or made a request");
    }

    private void verifyConnections() throws Exception {
        stage = "connect from Settings and refresh on Back";
        CoachSettingsActivity editor = open(CoachSettingsActivity.class, settings.findViewById(R.id.settings_connection));
        verifyEditor(editor);
        save(CoachModels.Vendor.OPENAI, OPENAI_MODEL);
        Map<String, String> before = storage();
        backTo(settings);
        summary("연결됨", "OpenAI", "저장된 모델");
        check(before.equals(storage()), "post-save Settings wrote to storage");

        stage = "change provider and revoke in the existing editor";
        editor = open(CoachSettingsActivity.class, settings.findViewById(R.id.settings_connection));
        save(CoachModels.Vendor.ANTHROPIC, CLAUDE_MODEL);
        backTo(settings);
        summary("연결됨", "Anthropic Claude", "저장된 모델");
        editor = open(CoachSettingsActivity.class, settings.findViewById(R.id.settings_connection));
        SharedPreferences prefs = app.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);
        String consented = prefs.getString("active", null);
        check(consented != null, "consented fixture exists");
        tap(editor.getWindow().getDecorView().findViewWithTag("settings_revoke"));
        before = storage();
        backTo(settings);
        summary("전송 동의를 철회했어요.", "Anthropic Claude", "저장된 모델");
        check(before.equals(storage()), "revoked Settings wrote to storage");

        stage = "cold revocation and tombstone-only revocation";
        verifyColdRevocation();
        check(prefs.edit().putString("active", consented).commit(), "prepare tombstone-only fixture");
        verifyColdRevocation();

        stage = "unreadable key and valid preference backup";
        save(CoachModels.Vendor.OPENAI, OPENAI_MODEL);
        String active = prefs.getString("active", null);
        Path directory = app.getDataDir().toPath().resolve("shared_prefs");
        byte[] validXml = Files.readAllBytes(directory.resolve("coach_connection.xml"));
        check(prefs.edit().putString("active", new JSONObject(active).put("iv", "AAAA").toString()).commit(),
                "prepare unreadable synthetic key fixture");
        Path backup = directory.resolve("coach_connection.xml.bak");
        Files.write(backup, validXml);
        try {
            reopenCold("연결됨", "OpenAI", "저장된 모델");
        } finally {
            Files.delete(backup);
        }
        reopenCold("키를 불러오지 못했어요. AI 코칭 연결에서 확인해 주세요.", null, null);
        check(prefs.edit().putString("active", active).commit(), "restore synthetic connection");
        reopenCold("연결됨", "OpenAI", "저장된 모델");
    }

    private void save(CoachModels.Vendor provider, String model) throws Exception {
        CoachSettings.save(app, provider, model, "high", LEVELS, false, KEY);
    }

    private void verifyColdRevocation() throws Exception {
        CoachSettings.reload();
        AtomicInteger checks = new AtomicInteger();
        check(CoachSettings.cardConnection(app, checks::incrementAndGet).status() == CoachSettings.CardStatus.REVOKED
                && checks.get() == 0, "revocation read checked the key");
        reopenCold("전송 동의를 철회했어요.", "Anthropic Claude", "저장된 모델");
    }

    private void reopenCold(String expected, String provider, String model) throws Exception {
        CoachSettings.reload();
        Map<String, String> before = storage();
        backTo(my);
        settings = open(SettingsActivity.class, my.findViewById(R.id.my_settings));
        summary(expected, provider, model);
        check(before.equals(storage()) && requests.get() == 0, "cold Settings changed files or made a request");
    }

    private void summary(String expected, String provider, String model) throws Exception {
        TextView status = settings.findViewById(R.id.settings_status);
        await(() -> expected.contentEquals(status.getText()), "connection state " + expected);
        ViewGroup row = settings.findViewById(R.id.settings_connection);
        expose(row, row);
        ui(() -> {
            TextView providerView = settings.findViewById(R.id.settings_provider);
            TextView modelView = settings.findViewById(R.id.settings_model);
            verifyMetadata(providerView, provider);
            verifyMetadata(modelView, model);
            String name = "AI 코칭 연결";
            if (provider != null) name += ", " + provider;
            if (model != null) name += ", " + model;
            verifyRow(row, name + ", " + expected);
            verifyText((TextView) row.getChildAt(0), "AI 코칭 연결", R.color.surface);
            verifyText(status, expected, R.color.surface);
            verifyNoKeys(settings.getWindow().getDecorView());
            return null;
        });
    }

    private void verifyMetadata(TextView view, String expected) {
        if (expected == null) {
            check(view.getVisibility() == View.GONE && view.getText().length() == 0, "absent metadata is hidden");
        } else {
            verifyText(view, expected, R.color.surface);
        }
    }

    private void verifyLayout() throws Exception {
        stage = "actual text, accessibility order, and screenshots";
        TextView title = settings.findViewById(R.id.settings_title);
        ViewGroup row = settings.findViewById(R.id.settings_connection);
        expose(title, row);
        ui(() -> {
            verifyText(title, "설정", R.color.canvas);
            AccessibilityNodeInfo node = title.createAccessibilityNodeInfo();
            check(node.isVisibleToUser() && "설정".contentEquals(node.getText()), "Settings heading is exposed");
            if (Build.VERSION.SDK_INT >= 28) check(node.isHeading(), "Settings accessibility heading");
            return null;
        });
        capture(row, row, "connection");
        verifyOptions();
        View firstOption = settings.findViewById(R.id.settings_model_inference);
        View secondOption = settings.findViewById(R.id.settings_theme);
        capture(firstOption, secondOption, "options");

        stage = "recreation preserves the view position and re-reads the summary";
        ScrollView scroll = scrollFor(row);
        int position = ui(scroll::getScrollY);
        Map<String, String> before = storage();
        settings = recreate(settings);
        await(settings::hasWindowFocus, "recreated Settings focus");
        TextView state = settings.findViewById(R.id.settings_status);
        await(() -> "연결됨".contentEquals(state.getText()), "reloaded connection state");
        waitForFrame(state.getRootView());
        check(ui(() -> scrollFor(state).getScrollY()) == position, "Settings lost its scroll position");
        summary("연결됨", "OpenAI", "저장된 모델");
        check(before.equals(storage()), "Settings recreation changed files");
    }

    private SettingsActivity recreate(SettingsActivity original) throws Exception {
        CompletableFuture<SettingsActivity> recreated = new CompletableFuture<>();
        Application application = original.getApplication();
        Application.ActivityLifecycleCallbacks callbacks = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) {
                if (activity != original && activity instanceof SettingsActivity replacement) {
                    recreated.complete(replacement);
                }
            }
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        };
        application.registerActivityLifecycleCallbacks(callbacks);
        try {
            runOnMainSync(original::recreate);
            return recreated.get(8, TimeUnit.SECONDS);
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks);
        }
    }

    private void verifyOptions() throws Exception {
        ViewGroup model = settings.findViewById(R.id.settings_model_inference);
        ViewGroup theme = settings.findViewById(R.id.settings_theme);
        View connection = settings.findViewById(R.id.settings_connection);
        View title = settings.findViewById(R.id.settings_title);
        expose(model, theme);
        ui(() -> {
            verifyRow(model, "AI 모델·추론");
            verifyText((TextView) model.getChildAt(0), "AI 모델·추론", R.color.surface);
            verifyThemeRow(theme);
            ViewGroup page = (ViewGroup) title.getParent();
            ArrayList<View> order = new ArrayList<>();
            page.addChildrenForAccessibility(order);
            check(order.equals(List.of(title, connection, model, theme)), "accessibility traversal follows page order");
            check(title.getBottom() <= connection.getTop() && connection.getBottom() <= model.getTop()
                    && model.getBottom() <= theme.getTop(), "settings rows do not overlap");
            return null;
        });
    }

    private void verifyThemeRow(ViewGroup row) {
        verifyRow(row, "화면 테마, 기기 설정");
        verifyText((TextView) row.getChildAt(0), "화면 테마", R.color.surface);
        verifyText((TextView) row.getChildAt(1), "기기 설정", R.color.surface);
    }

    private void verifyRow(ViewGroup row, String expected) {
        AccessibilityNodeInfo node = row.createAccessibilityNodeInfo();
        check(row.isAttachedToWindow() && node.isVisibleToUser() && node.isClickable()
                && node.isEnabled() && Button.class.getName().contentEquals(node.getClassName())
                && expected.contentEquals(node.getContentDescription()), "attached button name and summary");
        int touch = Foundation.size(settings, R.dimen.touch);
        check(row.getWidth() >= touch && row.getHeight() >= touch, "target is at least 48dp");
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            check(!child.isClickable() && child.getImportantForAccessibility() == View.IMPORTANT_FOR_ACCESSIBILITY_NO,
                    "row has a single accessible touch target");
        }
    }

    private void verifyText(TextView view, String expected, int background) {
        Layout layout = view.getLayout();
        check(expected.contentEquals(view.getText()) && layout != null && layout.getLineCount() > 0,
                "label string and layout");
        int last = layout.getLineCount() - 1;
        check(layout.getLineVisibleEnd(last) == expected.length()
                        && layout.getLineBottom(last) <= view.getHeight() - view.getTotalPaddingBottom(),
                "label ends on its final glyph");
        for (int line = 0; line <= last; line++) {
            check(layout.getEllipsisCount(line) == 0 && layout.getLineLeft(line) >= -1f
                            && layout.getLineRight(line) <= layout.getWidth() + 1f,
                    "label wraps within its width without ellipsis");
        }
        fullBounds(view);
        double fg = luminance(view.getCurrentTextColor());
        double bg = luminance(settings.getColor(background));
        check((Math.max(fg, bg) + .05) / (Math.min(fg, bg) + .05) >= 4.5, "text contrast at least 4.5:1");
    }

    private static double luminance(int color) {
        return .2126 * linear(Color.red(color)) + .7152 * linear(Color.green(color)) + .0722 * linear(Color.blue(color));
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private void verifyNavigation() throws Exception {
        stage = "Workout chooser and retained Dashboard connection entry";
        backTo(my);
        MainActivity workout = open(MainActivity.class, my.findViewById(R.id.tab_workout));
        check(ui(() -> findText(workout.getWindow().getDecorView(), workout.getString(R.string.choose_exercise))),
                "Workout chooser is open");
        check(ui(() -> !findText(workout.getWindow().getDecorView(), "AI 코칭 연결")),
                "removed connection shortcut in Workout chooser");
        backTo(home);
        View decor = home.getWindow().getDecorView();
        await(() -> decor.findViewWithTag("coach_card_settings") instanceof TextView button
                        && "AI 코칭 연결".contentEquals(button.getText()), "Dashboard connection settings");
        CoachSettingsActivity editor = open(CoachSettingsActivity.class, decor.findViewWithTag("coach_card_settings"));
        verifyEditor(editor);
        backTo(home);
    }

    private void verifyEditor(CoachSettingsActivity editor) throws Exception {
        check(ui(() -> editor.getWindow().getDecorView().findViewWithTag("settings_key") != null),
                "original connection editor exposes its key input");
    }

    private static boolean findText(View view, String expected) {
        if (view instanceof TextView text && expected.contentEquals(text.getText())) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (findText(group.getChildAt(i), expected)) return true;
            }
        }
        return false;
    }

    private static void verifyNoKeys(View view) {
        if (view instanceof TextView text) verifyNoKey(text.getText());
        verifyNoKey(view.getContentDescription());
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        verifyNoKey(node.getText());
        verifyNoKey(node.getContentDescription());
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) verifyNoKeys(group.getChildAt(i));
        }
    }

    private static void verifyNoKey(CharSequence value) {
        if (value == null) return;
        String text = value.toString();
        check(!text.contains(KEY_PREFIX) && !text.contains(KEY_SUFFIX), "synthetic credential fragment was exposed");
    }

    private void verifyNoKeysInLog() throws Exception {
        String sampleMarker = "Settings credential log sample " + SystemClock.uptimeMillis();
        Log.i("SettingsFlowTest", sampleMarker);
        ParcelFileDescriptor logs = getUiAutomation().executeShellCommand("logcat -d --pid=" + Process.myPid());
        boolean sampled = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ParcelFileDescriptor.AutoCloseInputStream(logs), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                verifyNoKey(line);
                sampled |= line.contains(sampleMarker);
            }
        }
        check(sampled, "read log entries from the test process");
    }

    private <T extends Activity> T open(Class<T> type, View action) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            tap(action);
            Activity next = waitForMonitorWithTimeout(monitor, 8000);
            check(type.isInstance(next), "open " + type.getSimpleName());
            await(next::hasWindowFocus, type.getSimpleName() + " focus");
            return type.cast(next);
        } finally {
            removeMonitor(monitor);
        }
    }

    private void backTo(Activity activity) throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(activity::hasWindowFocus, "Back to " + activity.getClass().getSimpleName());
    }

    private void tap(View action) throws Exception {
        Rect bounds = expose(action, action);
        long time = SystemClock.uptimeMillis();
        pointer(time, MotionEvent.ACTION_DOWN, bounds);
        pointer(time, MotionEvent.ACTION_UP, bounds);
        waitForIdleSync();
    }

    private void pointer(long time, int action, Rect bounds) {
        MotionEvent event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                bounds.centerX(), bounds.centerY(), 0);
        try {
            sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private Rect expose(View first, View last) throws Exception {
        check(first != null && last != null, "find the attached target");
        await(() -> first.isLaidOut() && last.isLaidOut() && first.hasWindowFocus()
                && !first.isLayoutRequested() && !last.isLayoutRequested()
                && !first.getRootView().isLayoutRequested(), "target layout and focus");
        ui(() -> {
            ScrollView scroll = scrollFor(first);
            if (scroll == null) return null;
            Rect viewport = onScreen(scroll);
            viewport.top += scroll.getPaddingTop();
            viewport.bottom -= scroll.getPaddingBottom();
            int top = onScreen(first).top;
            int bottom = onScreen(last).bottom;
            check(bottom - top <= viewport.height(), "capture or touch targets fit the viewport");
            int delta = top < viewport.top ? top - viewport.top : Math.max(0, bottom - viewport.bottom);
            scroll.scrollBy(0, delta);
            return null;
        });
        waitForFrame(first.getRootView());
        return ui(() -> {
            Rect bounds = fullBounds(first);
            fullBounds(last);
            return bounds;
        });
    }

    private static ScrollView scrollFor(View view) {
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView scroll) return scroll;
        }
        return null;
    }

    private static Rect onScreen(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return new Rect(location[0], location[1], location[0] + view.getWidth(), location[1] + view.getHeight());
    }

    private static Rect fullBounds(View view) {
        Rect visible = new Rect();
        check(view.getGlobalVisibleRect(visible) && visible.width() == view.getWidth()
                && visible.height() == view.getHeight(), "view is fully visible on screen");
        return onScreen(view);
    }

    private void waitForFrame(View root) throws Exception {
        CompletableFuture<Void> frame = new CompletableFuture<>();
        runOnMainSync(() -> {
            if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated()) {
                root.getViewTreeObserver().registerFrameCommitCallback(() -> frame.complete(null));
            } else {
                root.postOnAnimation(() -> root.postOnAnimation(() -> frame.complete(null)));
            }
            root.invalidate();
        });
        frame.get(8, TimeUnit.SECONDS);
    }

    private void capture(View first, View last, String section) throws Exception {
        expose(first, last);
        View decor = settings.getWindow().getDecorView();
        Bitmap image = ui(() -> Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888));
        try {
            CompletableFuture<Integer> copied = new CompletableFuture<>();
            PixelCopy.request(settings.getWindow(), image, copied::complete, MAIN);
            check(copied.get(8, TimeUnit.SECONDS) == PixelCopy.SUCCESS, "capture Settings window");
            File directory = new File(app.getCacheDir(), "settings");
            check(directory.isDirectory() || directory.mkdir(), "create settings screenshot directory");
            String name = "settings-" + theme + (large ? "-200-" : "-100-") + section + ".png";
            try (FileOutputStream out = new FileOutputStream(new File(directory, name))) {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, out), "write Settings screenshot");
            }
        } finally {
            image.recycle();
        }
    }

    private Map<String, String> storage() throws Exception {
        Path root = app.getDataDir().toPath();
        Map<String, String> snapshot = new TreeMap<>();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String name : List.of("databases", "shared_prefs")) {
            Path directory = root.resolve(name);
            if (!Files.exists(directory)) continue;
            try (Stream<Path> walk = Files.walk(directory)) {
                for (Path path : (Iterable<Path>) walk::iterator) {
                    snapshot.put(root.relativize(path).toString(), Files.isDirectory(path)
                            ? "directory" : Arrays.toString(digest.digest(Files.readAllBytes(path))));
                }
            }
        }
        return snapshot;
    }

    private void await(Callable<Boolean> ready, String reason) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 8000;
        do {
            if (ui(ready)) return;
            SystemClock.sleep(32);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("timed out waiting for " + reason);
    }

    private <T> T ui(Callable<T> callable) throws Exception {
        FutureTask<T> operation = new FutureTask<>(callable);
        runOnMainSync(operation);
        return operation.get(8, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
