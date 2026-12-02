package org.adaptivefit.mobile;

import static org.adaptivefit.mobile.AppTheme.Choice.DARK;
import static org.adaptivefit.mobile.AppTheme.Choice.DEVICE;
import static org.adaptivefit.mobile.AppTheme.Choice.LIGHT;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.text.Layout;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Each phase runs against synthetic app data in its own instrumentation invocation. */
@TargetApi(36)
public final class AppThemeFlowTest extends Instrumentation {
    private static final long TIMEOUT_MS = 8000;
    private static final int LIGHT_BARS = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
    private static final String THEME_XML = "shared_prefs/" + AppTheme.PREFERENCES + ".xml";
    private static final Map<Class<? extends Activity>, Function<Activity, TextView>> BODY_LABELS = Map.ofEntries(
            Map.entry(AbilityActivity.class, activity -> content(activity).findViewWithTag("ability_title")),
            Map.entry(BodyDetailActivity.class, activity -> activity.findViewById(R.id.body_status)),
            Map.entry(BodyProfileActivity.class, activity -> activity.findViewById(R.id.profile_heading)),
            Map.entry(CameraSelectionActivity.class, activity -> bodyText(activity, R.string.camera_guide)),
            Map.entry(CoachModelSettingsActivity.class, activity -> bodyText(activity, R.string.model_switch_consent)),
            Map.entry(CoachSettingsActivity.class, activity -> bodyText(activity, R.string.coach_settings_byok)),
            Map.entry(DailyCoachActivity.class, activity -> bodyText(activity, R.string.daily_coach_title)),
            Map.entry(DashboardActivity.class, activity -> activity.findViewById(R.id.home_goal)),
            Map.entry(ExerciseCatalogActivity.class, activity -> bodyText(activity, R.string.catalog_weight_section)),
            Map.entry(ExerciseRecordsActivity.class, activity -> content(activity).findViewWithTag("records_title")),
            Map.entry(FeedbackActivity.class, activity -> content(activity).findViewWithTag("feedback_goal")),
            Map.entry(MainActivity.class, activity -> bodyText(activity, R.string.choose_exercise)),
            Map.entry(MyPageActivity.class, activity -> activity.findViewById(R.id.my_goal)),
            Map.entry(SettingsActivity.class, activity -> activity.findViewById(R.id.settings_status)),
            Map.entry(ThemeSettingsActivity.class, activity -> activity.findViewById(R.id.theme_device)));

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Activity> open = new ArrayList<>();
    private final AtomicInteger providerCalls = new AtomicInteger();
    private final ExecutorService automation = Executors.newCachedThreadPool(task -> {
        Thread worker = new Thread(task, "app-theme-automation");
        worker.setDaemon(true);
        return worker;
    });
    private volatile Activity resumed;
    private Bundle args;
    private Context app;
    private String route;
    private String stage = "setup";
    private int originalNight = -1;
    private long waitDeadline = Long.MAX_VALUE;

    @Override public void onCreate(Bundle input) {
        super.onCreate(input);
        args = input == null ? new Bundle() : input;
        start();
    }

    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        open.add(activity);
        super.callActivityOnCreate(activity, state);
    }

    @Override public void callActivityOnResume(Activity activity) {
        super.callActivityOnResume(activity);
        resumed = activity;
    }

    @Override public void callActivityOnDestroy(Activity activity) {
        super.callActivityOnDestroy(activity);
        open.remove(activity);
    }

    @Override public void onStart() {
        String phase = args.getString("phase", "");
        Bundle report = new Bundle();
        CoachHttp.Connector originalConnector = CoachHttp.connector;
        Throwable failure = null;
        try {
            app = getTargetContext().getApplicationContext();
            check(Build.VERSION.SDK_INT >= 36, "requires API 36 or later");
            route = args.getString("route", "platform");
            check(route.equals("platform") || route.equals("legacy"), "supply route platform or legacy");
            originalNight = app.getSystemService(UiModeManager.class).getNightMode();
            check(originalNight == UiModeManager.MODE_NIGHT_NO || originalNight == UiModeManager.MODE_NIGHT_YES,
                    "set explicit device night yes or no before running");
            ui(() -> {
                AppTheme.forceLegacyForTests(route.equals("legacy"));
                check(AppTheme.currentDecision(DARK).platform() == route.equals("platform"), "theme route");
                return null;
            });
            CoachHttp.connector = url -> {
                providerCalls.incrementAndGet();
                throw new IOException("unexpected provider call in synthetic theme test");
            };
            if (!phase.equals("afterRestart")) check(storage().isEmpty(), "clear app data before this phase");
            switch (phase) {
                case "matrix" -> matrix();
                case "draft" -> draft();
                case "display" -> display();
                case "prepare" -> prepareRestart();
                case "afterRestart" -> afterRestart();
                case "prepareStale" -> prepareStale();
                case "afterStaleRestart" -> afterStaleRestart();
                default -> throw new AssertionError(
                        "supply phase matrix, draft, display, prepare, afterRestart, prepareStale or afterStaleRestart");
            }
        } catch (Throwable error) {
            failure = error;
        } finally {
            try {
                cleanup(phase.equals("prepareStale") && failure == null);
                check(providerCalls.get() == 0, "opening screens or changing a theme contacted a provider");
            } catch (Throwable cleanupError) {
                if (failure == null) failure = cleanupError;
                else failure.addSuppressed(cleanupError);
            } finally {
                CoachHttp.connector = originalConnector;
                automation.shutdownNow();
            }
        }
        if (failure == null) {
            report.putString("stream", "PASS app theme " + phase + " " + route + "\n");
            finish(Activity.RESULT_OK, report);
        } else {
            String lastScreen = resumed == null ? "none" : resumed.getClass().getSimpleName();
            String diagnostic = "FAIL app theme " + phase + " " + route + " " + stage
                    + " (last resumed " + lastScreen + ")\n" + android.util.Log.getStackTraceString(failure);
            writeFailure(phase, diagnostic);
            report.putString("stream", diagnostic);
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private void cleanup(boolean keepStaleMode) throws Exception {
        try {
            ui(() -> {
                new ArrayList<>(open).forEach(Activity::finish);
                return null;
            });
            await(() -> ui(open::isEmpty), "all test Activities destroyed");
        } finally {
            try {
                ui(() -> {
                    // Reset the OS copy while keeping the persisted choice available for the restart pair.
                    if ("platform".equals(route) && !keepStaleMode) applyPlatform(DEVICE);
                    return null;
                });
            } finally {
                if (originalNight == UiModeManager.MODE_NIGHT_NO || originalNight == UiModeManager.MODE_NIGHT_YES) {
                    requestNight(originalNight == UiModeManager.MODE_NIGHT_YES);
                }
            }
        }
    }

    private void matrix() throws Exception {
        stage = "manifest coverage and camera permission";
        check(app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
                "grant CAMERA to the synthetic fixture");
        ActivityInfo[] manifest = app.getPackageManager().getPackageInfo(
                app.getPackageName(), PackageManager.GET_ACTIVITIES).activities;
        Set<String> declared = Arrays.stream(manifest).map(info -> info.name)
                .filter(name -> name.startsWith(app.getPackageName() + ".")).collect(Collectors.toSet());
        List<Class<? extends Activity>> screens = new ArrayList<>(BODY_LABELS.keySet());
        screens.sort(Comparator.comparing(Class::getName));
        check(declared.equals(screens.stream().map(Class::getName).collect(Collectors.toSet())),
                "matrix includes every app Activity in the manifest");

        for (boolean deviceDark : new boolean[]{false, true}) {
            stage = "device theme " + (deviceDark ? "dark" : "light");
            requestNight(deviceDark);
            launch(ThemeSettingsActivity.class);
            close(screen(ThemeSettingsActivity.class, view -> DarkThemeResourcesTest.isDark(view) == deviceDark));
            for (AppTheme.Choice choice : new AppTheme.Choice[]{LIGHT, DARK, DEVICE}) {
                stage = "matrix deviceDark=" + deviceDark + " choice=" + choice;
                boolean dark = expectedDark(choice, deviceDark);
                ThemeSettingsActivity picker = select(launch(ThemeSettingsActivity.class), choice, dark);
                assertPalette(picker, dark);
                close(picker);
                for (Class<? extends Activity> type : screens) {
                    if (type == ThemeSettingsActivity.class) continue;
                    stage = "matrix deviceDark=" + deviceDark + " choice=" + choice + " " + type.getSimpleName();
                    Activity activity = launch(type);
                    assertPalette(activity, dark);
                    if (activity instanceof SettingsActivity settings) assertSummary(settings, choice);
                    close(activity);
                }
            }
        }

        stage = "follow device night in the open picker after returning from an explicit choice";
        ThemeSettingsActivity picker = launch(ThemeSettingsActivity.class);
        picker = select(picker, LIGHT, false);
        picker = select(picker, DEVICE, true);
        assertPalette(picker, true);
        picker = followDeviceNight(picker, false);
        close(followDeviceNight(picker, true));
    }

    private ThemeSettingsActivity followDeviceNight(ThemeSettingsActivity previous, boolean dark) throws Exception {
        requestNight(dark);
        ThemeSettingsActivity picker = screen(ThemeSettingsActivity.class, screen -> screen != previous
                && DarkThemeResourcesTest.isDark(screen) == dark);
        assertPalette(picker, dark);
        assertOptionsInWindow(picker, DEVICE);
        return picker;
    }

    private void draft() throws Exception {
        stage = "open a synthetic weight session in the workout tab";
        requestNight(false);
        String exercise = app.getResources().getStringArray(R.array.exercises)[0];
        try (WorkoutStore workouts = new WorkoutStore(app)) {
            workouts.configure(exercise, new BigDecimal("100"), 8);
            MainActivity original = launch(MainActivity.class, MainActivity.forRecording(app));
            ui(() -> {
                button(original, exercise).performClick();
                check(content(original).findViewWithTag(8).performClick(), "save first set");
                return null;
            });
            long session = workouts.openWeight();
            check(session > 0, "weight session opened");
            assertRows(workouts, session, false);
            ui(() -> {
                button(original, original.getString(R.string.edit_weight, "100")).performClick();
                first(original, EditText.class).setText("95");
                first(original, Switch.class).setChecked(true);
                first(original, Spinner.class).setSelection(2);
                original.startActivity(new Intent(original, SettingsActivity.class));
                return null;
            });

            stage = "change theme with set input in the back stack";
            SettingsActivity settings = screen(SettingsActivity.class, view -> true);
            close(select(openPicker(settings), DARK, true));
            settings = screen(SettingsActivity.class, DarkThemeResourcesTest::isDark);
            assertSummary(settings, DARK);
            close(settings);
            MainActivity replacement = screen(MainActivity.class, view -> view != original
                    && DarkThemeResourcesTest.isDark(view));

            stage = "read and save the restored draft";
            check(workouts.openWeight() == session, "same open weight session after recreation");
            assertRows(workouts, session, false);
            ui(() -> {
                EditText weight = first(replacement, EditText.class);
                Spinner partial = first(replacement, Spinner.class);
                check(weight.isShown() && TextUtils.equals("95", weight.getText()), "weight and open editor restored");
                check(first(replacement, Switch.class).isChecked()
                        && partial.isShown() && partial.getSelectedItemPosition() == 2, "partial reps restored");
                View reps = content(replacement).findViewWithTag(7);
                check(reps.isEnabled() && reps.performClick(), "save seven reps from restored draft");
                return null;
            });
            check(workouts.openWeight() == session, "saving used the original session");
            assertRows(workouts, session, true);
            close(replacement);
        }
    }

    private static void assertRows(WorkoutStore workouts, long session, boolean afterSave) {
        try (Cursor rows = workouts.getReadableDatabase().rawQuery(
                "SELECT weight,reps,partial,session_id FROM actual ORDER BY id", null)) {
            check(rows.getCount() == (afterSave ? 2 : 1), "exact set count");
            check(rows.moveToFirst() && "100".equals(rows.getString(0)) && rows.getInt(1) == 8
                    && rows.getInt(2) == 0 && rows.getLong(3) == session, "first set unchanged");
            if (afterSave) {
                check(rows.moveToNext() && "95".equals(rows.getString(0)) && rows.getInt(1) == 7
                        && rows.getInt(2) == 3 && rows.getLong(3) == session, "95 kg x 7, partial 3, same session");
            }
        }
    }

    private void display() throws Exception {
        AppTheme.Choice choice = choice();
        check(choice != DEVICE, "display requires -e theme light or dark");
        String font = args.getString("font", "default");
        check(font.equals("default") || font.equals("large"), "font must be default or large");
        stage = "fresh launcher, My, Settings, and picker";
        ThemeSettingsActivity fresh = freshPicker();
        stage = "choose " + choice.value + " at font " + font;
        ThemeSettingsActivity picker = select(fresh, choice, choice == DARK);
        checkOnlyThemePreferences(choice);
        assertPalette(picker, choice == DARK);
        ui(() -> {
            picker.findViewById(R.id.theme_scroll).scrollTo(0, 0);
            return null;
        });
        awaitFrame(picker);
        assertPickerLayout(picker, font.equals("large") ? 2.0 : 1.0);
        assertOptionsInWindow(picker, choice);
        saveScreenshot(choice.value + "-" + font + "-" + route + ".png");
        close(picker);
        assertSummary(screen(SettingsActivity.class, view -> true), choice);
    }

    private ThemeSettingsActivity freshPicker() throws Exception {
        Map<String, String> before = storage();
        check(before.isEmpty(), "fresh app has no databases or shared_prefs directory");
        SettingsActivity settings = fromHomeToSettings(launch(DashboardActivity.class));
        assertSummary(settings, DEVICE);
        ThemeSettingsActivity picker = openPicker(settings);
        assertOptionsInWindow(picker, DEVICE);
        check(before.equals(storage()) && providerCalls.get() == 0, "reading app or theme settings must not write");
        return picker;
    }

    private SettingsActivity fromHomeToSettings(DashboardActivity home) throws Exception {
        tap(home.findViewById(R.id.tab_my));
        MyPageActivity my = screen(MyPageActivity.class, view -> true);
        tap(my.findViewById(R.id.my_settings));
        return screen(SettingsActivity.class, view -> true);
    }

    private void prepareRestart() throws Exception {
        AppTheme.Choice choice = choice();
        stage = "select a theme and write the process restart marker";
        requestNight(choice == LIGHT);
        ThemeSettingsActivity picker = freshPicker();
        boolean dark = expectedDark(choice, choice == LIGHT);
        assertPalette(select(picker, choice, dark), dark);
        checkOnlyThemePreferences(choice);
        Files.write(restartMarker(choice).toPath(), processIdentity().getBytes(StandardCharsets.UTF_8));
    }

    private void afterRestart() throws Exception {
        AppTheme.Choice choice = choice();
        stage = "confirm a new process and reopen the saved theme";
        File marker = restartMarker(choice);
        String previous = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8);
        check(!previous.equals(processIdentity()), "process was not restarted");
        checkOnlyThemePreferences(choice);
        requestNight(choice == LIGHT);
        boolean dark = expectedDark(choice, choice == LIGHT);
        launch(DashboardActivity.class);
        DashboardActivity home = screen(DashboardActivity.class, view -> DarkThemeResourcesTest.isDark(view) == dark);
        assertPalette(home, dark);
        SettingsActivity settings = fromHomeToSettings(home);
        assertSummary(settings, choice);
        ThemeSettingsActivity picker = openPicker(settings);
        assertPalette(picker, dark);
        assertOptionsInWindow(picker, choice);
        checkOnlyThemePreferences(choice);
        Files.delete(marker.toPath());
    }

    private void prepareStale() throws Exception {
        stage = "leave the OS in dark mode with no app preference";
        check(route.equals("platform") && originalNight == UiModeManager.MODE_NIGHT_NO,
                "stale-mode pair requires route platform and device night no");
        ui(() -> {
            applyPlatform(DARK);
            return null;
        });
        check(storage().isEmpty(), "seeding the OS mode must leave app storage empty");
        Files.write(staleMarker().toPath(), processIdentity().getBytes(StandardCharsets.UTF_8));
    }

    private void afterStaleRestart() throws Exception {
        stage = "repair stale platform dark on the first screen with no stored choice";
        check(route.equals("platform") && originalNight == UiModeManager.MODE_NIGHT_NO,
                "stale-mode pair requires route platform and device night no");
        File marker = staleMarker();
        String previous = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8);
        check(!previous.equals(processIdentity()), "process was not restarted after seeding the OS mode");
        DashboardActivity home = launch(DashboardActivity.class);
        assertPalette(home, false);
        SettingsActivity settings = fromHomeToSettings(home);
        assertSummary(settings, DEVICE);
        assertPalette(settings, false);
        ThemeSettingsActivity picker = openPicker(settings);
        assertPalette(picker, false);
        assertOptionsInWindow(picker, DEVICE);
        check(storage().isEmpty(), "startup repair must leave app storage empty");

        stage = "reselect device with stale platform dark and no saved key";
        picker = changePlatformMode(picker, DARK, DEVICE, true);
        picker = select(picker, DEVICE, false);
        assertPalette(picker, false);
        checkOnlyThemePreferences(DEVICE);

        stage = "reselect saved dark with stale platform device mode";
        picker = select(picker, DARK, true);
        picker = changePlatformMode(picker, DEVICE, DARK, false);
        picker = select(picker, DARK, true);
        assertPalette(picker, true);
        assertOptionsInWindow(picker, DARK);
        checkOnlyThemePreferences(DARK);
        close(picker);
        settings = screen(SettingsActivity.class, DarkThemeResourcesTest::isDark);
        assertSummary(settings, DARK);
        assertPalette(settings, true);
        Files.delete(marker.toPath());
    }

    private ThemeSettingsActivity changePlatformMode(ThemeSettingsActivity previous, AppTheme.Choice mode,
                                                     AppTheme.Choice selected, boolean dark) throws Exception {
        ui(() -> {
            applyPlatform(mode);
            return null;
        });
        ThemeSettingsActivity picker = screen(ThemeSettingsActivity.class, screen -> screen != previous
                && DarkThemeResourcesTest.isDark(screen) == dark);
        assertPalette(picker, dark);
        assertOptionsInWindow(picker, selected);
        check(AppTheme.selected(app) == selected, "OS-only change must preserve the app selection");
        return picker;
    }

    private void applyPlatform(AppTheme.Choice choice) {
        AppTheme.applyPlatform(app, AppTheme.currentDecision(choice));
    }

    private File staleMarker() throws IOException {
        return new File(directory(), "restart-platform-stale.txt");
    }

    private File restartMarker(AppTheme.Choice choice) throws IOException {
        return new File(directory(), "restart-" + route + "-" + choice.value + ".txt");
    }

    private static String processIdentity() {
        return Process.myPid() + ":" + Process.getStartElapsedRealtime();
    }

    private AppTheme.Choice choice() {
        String token = args.getString("theme", "");
        AppTheme.Choice choice = AppTheme.Choice.read(token);
        check(token.equals(choice.value), "supply -e theme light, dark or device");
        return choice;
    }

    private void checkOnlyThemePreferences(AppTheme.Choice choice) throws Exception {
        check(storage().keySet().equals(Set.of("shared_prefs/", THEME_XML)),
                "only the shared_prefs directory and theme preferences file may be created");
        check(AppTheme.preferences(app).getAll().equals(Map.of(AppTheme.KEY, choice.value)), "one persisted choice");
    }

    private ThemeSettingsActivity openPicker(SettingsActivity settings) throws Exception {
        tap(settings.findViewById(R.id.settings_theme));
        return screen(ThemeSettingsActivity.class, view -> true);
    }

    private ThemeSettingsActivity select(ThemeSettingsActivity picker, AppTheme.Choice choice, boolean dark)
            throws Exception {
        AppTheme.Choice previous = AppTheme.selected(app);
        boolean recreate = ui(() -> DarkThemeResourcesTest.isDark(picker) != dark)
                || (previous != choice && route.equals("legacy"));
        tap(picker.findViewById(optionId(choice)));
        return screen(ThemeSettingsActivity.class, view -> (!recreate || view != picker)
                && DarkThemeResourcesTest.isDark(view) == dark
                && ((RadioButton) view.findViewById(optionId(choice))).isChecked()
                && AppTheme.selected(app) == choice);
    }

    private static boolean expectedDark(AppTheme.Choice choice, boolean deviceDark) {
        return choice == DARK || (choice == DEVICE && deviceDark);
    }

    private static int optionId(AppTheme.Choice choice) {
        return switch (choice) {
            case LIGHT -> R.id.theme_light;
            case DARK -> R.id.theme_dark;
            case DEVICE -> R.id.theme_device;
        };
    }

    private void assertSummary(SettingsActivity settings, AppTheme.Choice expected) throws Exception {
        ui(() -> {
            ViewGroup row = settings.findViewById(R.id.settings_theme);
            String choice = settings.getString(expected.label);
            check(TextUtils.equals(choice, ((TextView) row.getChildAt(1)).getText()), "settings theme summary text");
            check(TextUtils.equals(settings.getString(R.string.my_menu_accessibility,
                    settings.getString(R.string.settings_theme), choice), row.getContentDescription()),
                    "accessible settings theme summary");
            return null;
        });
    }

    private void assertPalette(Activity activity, boolean dark) throws Exception {
        ui(() -> {
            String name = activity.getClass().getSimpleName();
            int canvas = dark ? 0xff0f1412 : 0xfff3f5ef;
            int ink = dark ? 0xffe8efea : 0xff152b22;
            int muted = dark ? 0xff9db0a6 : 0xff465c50;
            check(DarkThemeResourcesTest.isDark(activity) == dark, name + " effective night");
            check(activity.getColor(R.color.canvas) == canvas && activity.getColor(R.color.ink) == ink,
                    name + " resolves the expected resources");
            View root = content(activity).getChildAt(0);
            check(root.getBackground() instanceof ColorDrawable background && background.getColor() == canvas,
                    name + " actual root background");
            TypedValue value = new TypedValue();
            check(activity.getTheme().resolveAttribute(android.R.attr.windowBackground, value, true)
                    && value.data == canvas, name + " window background");
            TextView label = BODY_LABELS.get(activity.getClass()).apply(activity);
            check(label != null && label.isShown() && label.length() > 0, name + " representative body label");
            int foreground = activity instanceof SettingsActivity ? muted : ink;
            check(label.getCurrentTextColor() == foreground, name + " body label uses its expected role color");
            int actual = activity.getWindow().getInsetsController().getSystemBarsAppearance() & LIGHT_BARS;
            check(actual == (dark ? 0 : LIGHT_BARS), name + " status and navigation icon appearance");
            return null;
        });
    }

    private static TextView bodyText(Activity activity, int text) {
        String label = activity.getString(text);
        return find(content(activity), TextView.class, view -> view.getClass() == TextView.class
                && TextUtils.equals(label, view.getText()));
    }

    private void assertPickerLayout(ThemeSettingsActivity picker, double font) throws Exception {
        ui(() -> {
            check(Math.abs(picker.getResources().getConfiguration().fontScale - font) < 0.01,
                    "unexpected font scale");
            int touch = Foundation.size(picker, R.dimen.touch);
            TextView title = picker.findViewById(R.id.theme_title);
            assertUnclipped(title, picker.getString(R.string.settings_theme));
            check(contrast(title.getCurrentTextColor(), picker.getColor(R.color.canvas)) >= 4.5, "title contrast");
            int surface = picker.getColor(R.color.surface);
            for (AppTheme.Choice choice : AppTheme.Choice.values()) {
                RadioButton option = picker.findViewById(optionId(choice));
                assertUnclipped(option, picker.getString(choice.label));
                check(option.getWidth() >= touch && option.getHeight() >= touch, "48dp option " + choice);
                check(contrast(option.getCurrentTextColor(), surface) >= 4.5, "label contrast " + choice);
                int mark = option.getButtonTintList().getColorForState(option.getDrawableState(), 0);
                check(contrast(mark, surface) >= 3.0, "radio indicator contrast " + choice);
            }
            return null;
        });
    }

    private static void assertUnclipped(TextView label, String expected) {
        Layout layout = label.getLayout();
        check(TextUtils.equals(expected, label.getText()) && layout != null && layout.getLineCount() == 1,
                expected + " full label and line count");
        check(layout.getEllipsisCount(0) == 0 && layout.getLineEnd(0) == expected.length()
                && layout.getLineBottom(0) <= label.getHeight() - label.getTotalPaddingTop()
                        - label.getTotalPaddingBottom(), expected + " final character and no clipping");
        check(label.isShown() && fullyVisible(label), expected + " entire view on screen");
    }

    private void assertOptionsInWindow(ThemeSettingsActivity picker, AppTheme.Choice selected) throws Exception {
        String heading = picker.getString(R.string.settings_theme);
        await(() -> automate(() -> {
            AccessibilityNodeInfo window = getUiAutomation().getRootInActiveWindow();
            if (window == null || !TextUtils.equals(app.getPackageName(), window.getPackageName())
                    || findNode(window, node -> node.isVisibleToUser() && node.isHeading()
                            && TextUtils.equals(heading, node.getText())) == null) return false;
            int lastBottom = 0;
            for (AppTheme.Choice option : AppTheme.Choice.values()) {
                String label = picker.getString(option.label);
                AccessibilityNodeInfo node = findNode(window, candidate -> TextUtils.equals(label, candidate.getText()));
                if (node == null || !node.isVisibleToUser()) return false;
                check(node.isEnabled() && node.isClickable()
                        && TextUtils.equals(RadioButton.class.getName(), node.getClassName()) && node.isCheckable()
                        && node.isChecked() == (selected == option), "radio role, name and checked state " + label);
                Rect bounds = new Rect();
                node.getBoundsInScreen(bounds);
                check(bounds.top >= lastBottom, "radio order " + label);
                lastBottom = bounds.bottom;
            }
            return true;
        }), "picker heading and radio options in actual window");
    }

    private static AccessibilityNodeInfo findNode(AccessibilityNodeInfo node, Predicate<AccessibilityNodeInfo> test) {
        if (node == null || test.test(node)) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo match = findNode(node.getChild(i), test);
            if (match != null) return match;
        }
        return null;
    }

    private void requestNight(boolean dark) throws Exception {
        int mode = dark ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO;
        if (app.getSystemService(UiModeManager.class).getNightMode() == mode) return;
        automate(() -> {
            try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
                    getUiAutomation().executeShellCommand("cmd uimode night " + (dark ? "yes" : "no")))) {
                output.transferTo(OutputStream.nullOutputStream());
            }
            return null;
        });
        await(() -> app.getSystemService(UiModeManager.class).getNightMode() == mode, "device night mode " + dark);
    }

    private <T extends Activity> T launch(Class<T> type) throws Exception {
        return launch(type, new Intent(app, type));
    }

    private <T extends Activity> T launch(Class<T> type, Intent intent) throws Exception {
        Activity previous = resumed;
        ui(() -> {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return null;
        });
        return screen(type, candidate -> candidate != previous);
    }

    private <T extends Activity> T screen(Class<T> type, Predicate<T> ready) throws Exception {
        return await(() -> ui(() -> {
            Activity candidate = resumed;
            if (!type.isInstance(candidate) || candidate.isFinishing() || candidate.isDestroyed()
                    || !candidate.hasWindowFocus()) return null;
            View root = content(candidate).getChildAt(0);
            return root != null && root.isLaidOut() && ready.test(type.cast(candidate))
                    ? type.cast(candidate) : null;
        }), type.getSimpleName() + " focused and laid out");
    }

    private void close(Activity activity) throws Exception {
        ui(() -> {
            activity.finish();
            return null;
        });
        await(() -> ui(activity::isDestroyed), activity.getClass().getSimpleName() + " destroyed");
    }

    private void tap(View target) throws Exception {
        check(target != null, "tap target exists");
        Rect bounds = await(() -> ui(() -> {
            Rect local = new Rect(0, 0, target.getWidth(), target.getHeight());
            if (!fullyVisible(target)) target.requestRectangleOnScreen(local, true);
            if (!target.hasWindowFocus() || !fullyVisible(target)) return null;
            int[] origin = new int[2];
            target.getLocationOnScreen(origin);
            local.offsetTo(origin[0], origin[1]);
            return local;
        }), "tap target is fully visible");
        automate(() -> {
            long down = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(),
                        action, bounds.exactCenterX(), bounds.exactCenterY(), 0);
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                try {
                    check(getUiAutomation().injectInputEvent(event, true), "tap injection");
                } finally {
                    event.recycle();
                }
            }
            return null;
        });
    }

    private static boolean fullyVisible(View view) {
        Rect visible = new Rect();
        return view.getGlobalVisibleRect(visible) && visible.width() == view.getWidth()
                && visible.height() == view.getHeight();
    }

    private void awaitFrame(ThemeSettingsActivity picker) throws Exception {
        CountDownLatch submitted = new CountDownLatch(1);
        ui(() -> {
            View root = picker.getWindow().getDecorView();
            root.getViewTreeObserver().registerFrameCommitCallback(submitted::countDown);
            root.invalidate();
            return null;
        });
        check(submitted.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "picker frame was submitted");
    }

    private void saveScreenshot(String name) throws Exception {
        Bitmap image = automate(() -> getUiAutomation().takeScreenshot());
        check(image != null, "picker screenshot");
        try (OutputStream output = Files.newOutputStream(new File(directory(), name).toPath())) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "write picker screenshot");
        } finally {
            image.recycle();
        }
    }

    private File directory() throws IOException {
        File directory = new File(app.getCacheDir(), "app-theme");
        Files.createDirectories(directory.toPath());
        return directory;
    }

    private void writeFailure(String phase, String diagnostic) {
        if (app == null) return;
        try {
            String safePhase = phase.replaceAll("[^A-Za-z0-9_-]", "_");
            File file = new File(directory(), "failure-" + safePhase + "-" + SystemClock.uptimeMillis() + ".txt");
            Files.write(file.toPath(), diagnostic.getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            android.util.Log.e("AppThemeFlowTest", "Could not write failure diagnostics", error);
        }
    }

    private Map<String, String> storage() throws Exception {
        Map<String, String> files = new TreeMap<>();
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        for (String name : List.of("databases", "shared_prefs")) {
            File directory = new File(app.getDataDir(), name);
            if (!directory.exists()) continue;
            files.put(name + "/", "");
            File[] entries = directory.listFiles();
            check(entries != null, "list " + name + " directory");
            for (File entry : entries) {
                byte[] digest = sha256.digest(Files.readAllBytes(entry.toPath()));
                files.put(name + "/" + entry.getName(), Arrays.toString(digest));
            }
        }
        return files;
    }

    private static ViewGroup content(Activity activity) {
        return activity.findViewById(android.R.id.content);
    }

    private static Button button(Activity activity, String title) {
        Button result = find(content(activity), Button.class, view -> TextUtils.equals(title, view.getText()));
        check(result != null, "button " + title);
        return result;
    }

    private static <T extends View> T first(Activity activity, Class<T> type) {
        T result = find(content(activity), type, view -> true);
        check(result != null, type.getSimpleName() + " in " + activity.getClass().getSimpleName());
        return result;
    }

    private static <T extends View> T find(View root, Class<T> type, Predicate<T> predicate) {
        if (type.isInstance(root) && predicate.test(type.cast(root))) return type.cast(root);
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = find(group.getChildAt(i), type, predicate);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static double contrast(int a, int b) {
        double first = luminance(a);
        double second = luminance(b);
        return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * linear((color >> 16) & 255) + 0.7152 * linear((color >> 8) & 255)
                + 0.0722 * linear(color & 255);
    }

    private static double linear(int channel) {
        double srgb = channel / 255.0;
        return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    private <T> T await(Callable<T> operation, String message) throws Exception {
        long previous = waitDeadline;
        waitDeadline = Math.min(previous, SystemClock.uptimeMillis() + TIMEOUT_MS);
        try {
            do {
                T value = operation.call();
                if (value != null && !Boolean.FALSE.equals(value)) return value;
                SystemClock.sleep(Math.min(25, remainingWait()));
            } while (SystemClock.uptimeMillis() < waitDeadline);
            throw new AssertionError("timeout waiting for " + message);
        } finally {
            waitDeadline = previous;
        }
    }

    private long remainingWait() {
        return Math.max(0, Math.min(TIMEOUT_MS, waitDeadline - SystemClock.uptimeMillis()));
    }

    private <T> T ui(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(operation);
        check(main.post(task), "post to main");
        return result(task);
    }

    private <T> T automate(Callable<T> operation) throws Exception {
        return result(automation.submit(operation));
    }

    private <T> T result(Future<T> value) throws Exception {
        try {
            return value.get(remainingWait(), TimeUnit.MILLISECONDS);
        } finally {
            if (!value.isDone()) value.cancel(false);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
