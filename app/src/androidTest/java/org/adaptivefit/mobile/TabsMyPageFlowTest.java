package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.text.Layout;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** API 36. Start with cleared app data and use only the fixtures defined here. */
public final class TabsMyPageFlowTest extends Instrumentation {
    private static final int[] MENU_IDS = {
            R.id.my_personal, R.id.my_energy, R.id.my_ability, R.id.my_exercises, R.id.my_settings
    };
    private static final int[] MENU_TITLES = {
            R.string.my_personal, R.string.energy_title, R.string.my_ability, R.string.my_exercises, R.string.my_settings
    };

    private final AtomicReference<Activity> resumed = new AtomicReference<>();
    private final AtomicInteger providerRequests = new AtomicInteger();
    private final List<Activity> opened = new ArrayList<>();
    private final Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityCreated(Activity activity, Bundle state) { opened.add(activity); }
        @Override public void onActivityResumed(Activity activity) { resumed.set(activity); }
        @Override public void onActivityPaused(Activity activity) { resumed.compareAndSet(activity, null); }
        @Override public void onActivityDestroyed(Activity activity) { opened.remove(activity); }
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    };

    private Context app;
    private String theme;
    private float scale;
    private boolean switchTheme;
    private boolean displayOnly;
    private String mealPhase;
    private String exercise;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        theme = arguments == null ? "light" : arguments.getString("theme", "light");
        scale = arguments == null ? 1f : Float.parseFloat(arguments.getString("scale",
                "large".equals(arguments.getString("font")) ? "2.0" : "1.0"));
        switchTheme = arguments != null && "true".equals(arguments.getString("switchTheme"));
        String phase = arguments == null ? "" : arguments.getString("phase", "");
        displayOnly = "display".equals(phase);
        mealPhase = phase.startsWith("meal") || phase.startsWith("nutritionGoal") ? phase : null;
        start();
    }

    @Override public void onStart() {
        app = getTargetContext();
        Application application = (Application) app.getApplicationContext();
        var previousConnector = CoachHttp.connector;
        Bundle report = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try {
            application.registerActivityLifecycleCallbacks(lifecycle);
            CoachHttp.connector = url -> {
                providerRequests.incrementAndGet();
                throw new AssertionError("unexpected external provider attempt");
            };
            exercise = app.getResources().getStringArray(R.array.exercises)[0];
            verifyConfiguration();
            String outcome;
            if (mealPhase != null) {
                switch (mealPhase) {
                    case "mealNutrition" -> new MealNutritionFlowTest(this, app).beforeRestart();
                    case "mealNutritionAfterRestart" -> new MealNutritionFlowTest(this, app).afterRestart();
                    case "mealOfflineCopy" -> new MealNutritionFlowTest(this, app).offlineEntryAndCopy();
                    case "mealOfflineCopyAfterRestart" -> new MealNutritionFlowTest(this, app).offlineCopyAfterRestart();
                    case "mealEnergyComparison" -> new EnergyComparisonFlowTest(this, app).run();
                    case "nutritionGoalBeforeRestart" -> new NutritionGoalFlowTest(this, app).beforeRestart();
                    case "nutritionGoalAfterRestart" -> new NutritionGoalFlowTest(this, app).afterRestart();
                    case "nutritionGoalTrends" -> new NutritionTrendsFlowTest(this, app).run();
                    default -> new MealFlowTest(this, app, exercise).run(mealPhase);
                }
                outcome = "PASS " + mealPhase + "\n";
            } else {
                DashboardActivity home = verifyEmptyAndNavigation();
                long session = seed();
                if (!displayOnly) verifyStoredProfile(home);
                verifyExerciseDraft(session);
                outcome = (displayOnly ? "PASS tabs display and keyboard\n"
                        : "PASS tabs, back, draft and session, read-only profile, accessibility and layout\n")
                        + "Screenshots: cache/tabs-mypage/" + prefix() + "-*.png\n";
            }
            require(providerRequests.get() == 0, "provider requests for this synthetic flow");
            report.putString("stream", outcome);
            result = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + Log.getStackTraceString(failure));
        } finally {
            CoachHttp.connector = previousConnector;
            runOnMainSync(() -> new ArrayList<>(opened).forEach(Activity::finish));
            application.unregisterActivityLifecycleCallbacks(lifecycle);
        }
        finish(result, report);
    }

    private void verifyConfiguration() {
        require("light".equals(theme) || "dark".equals(theme), "theme argument");
        Configuration config = app.getResources().getConfiguration();
        boolean night = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        require(night == "dark".equals(theme), "device theme matches runner argument");
        if (switchTheme && !displayOnly) {
            int mode = app.getSystemService(UiModeManager.class).getNightMode();
            require(mode == (night ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO),
                    "switchTheme requires a fixed light or dark mode on the test device");
        }
        require(Math.abs(config.fontScale - scale) < .01f, "device font scale matches runner argument");
    }

    private DashboardActivity verifyEmptyAndNavigation() throws Exception {
        Map<String, String> before = storage();
        require(before.isEmpty(), "runner must start with cleared databases and preferences");
        Intent launch = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
        require(launch != null, "app launcher");
        startActivitySync(launch);
        DashboardActivity home = screen(DashboardActivity.class);
        waitForDashboard(home);
        verifyTabs(home, TopLevelTabs.Tab.HOME);
        screenshot(home, "home", home.findViewById(R.id.home_record));

        tap(home.findViewById(R.id.tab_my));
        MyPageActivity my = screen(MyPageActivity.class);
        verifyProfile(my, app.getString(R.string.my_goal_empty), app.getString(R.string.my_weight_empty));
        verifyTabs(my, TopLevelTabs.Tab.MY);
        screenshot(my, "my-empty", my.findViewById(R.id.my_profile));
        if (!displayOnly) verifyMenus(my);
        tap(my.findViewById(R.id.tab_my));
        await(() -> scroll(my).getScrollY() == 0, "reselected My scrolls to its first screen");
        require(screen(MyPageActivity.class) == my, "My reselect must reuse its Activity");

        tap(my.findViewById(R.id.tab_workout));
        MainActivity workout = screen(MainActivity.class);
        verifyChooser(workout);
        verifyTabs(workout, TopLevelTabs.Tab.WORKOUT);
        screenshot(workout, "workout", button(workout, exercise));
        back();
        require(screen(DashboardActivity.class) == home, "workout back uses Home, not previous My");
        waitForDashboard(home);
        require(before.equals(storage()) && providerRequests.get() == 0, "fresh tabs changed storage or sent a request");
        return home;
    }

    private long seed() throws Exception {
        LocalDate earlier = LocalDate.of(LocalDate.now().getYear() - 1, 11, 29);
        try (CoachingStore coaching = new CoachingStore(app); WorkoutStore store = new WorkoutStore(app)) {
            coaching.saveGoal(CoachingStore.GROWTH);
            coaching.saveWeight(earlier.minusDays(1), BigDecimal.valueOf(63));
            coaching.saveWeight(earlier, new BigDecimal("64.5"));
            coaching.saveWeight(LocalDate.now().plusDays(1), BigDecimal.valueOf(99));
            store.configure(exercise, BigDecimal.valueOf(100), 8);
            store.record(exercise, BigDecimal.valueOf(100), 8, 0);
            long id = store.openWeight();
            require(id != 0, "seed opened a session");
            return id;
        }
    }

    private void verifyStoredProfile(DashboardActivity home) throws Exception {
        Map<String, String> before = storage();
        tap(home.findViewById(R.id.tab_my));
        MyPageActivity my = screen(MyPageActivity.class);
        int priorYear = LocalDate.now().getYear() - 1;
        String purpose = app.getString(R.string.goal_growth);
        verifyProfile(my, purpose, "64.5 kg · " + priorYear + "년 11월 29일");
        screenshot(my, "my-populated", my.findViewById(R.id.my_profile));
        back();
        require(screen(DashboardActivity.class) == home, "My back returns Home");
        waitForDashboard(home);
        require(before.equals(storage()) && providerRequests.get() == 0, "populated My changed storage or sent a request");

        LocalDate today = LocalDate.now();
        try (CoachingStore coaching = new CoachingStore(app)) {
            coaching.saveWeight(today, new BigDecimal("65.25"));
        }
        before = storage();
        tap(home.findViewById(R.id.tab_my));
        require(screen(MyPageActivity.class) == my, "My Activity is reused");
        verifyProfile(my, purpose, "65.25 kg · " + today.getMonthValue() + "월 " + today.getDayOfMonth() + "일");
        require(before.equals(storage()), "same-year refresh changed storage");
        back();
        screen(DashboardActivity.class);
    }

    void awaitWeightKeyboard(View weight, boolean open) throws Exception {
        // Toggling partial repetitions hides the keyboard and moves the tab bar.
        await(() -> weight.getRootWindowInsets().isVisible(WindowInsets.Type.ime()) == open,
                open ? "weight keyboard opens" : "weight keyboard closes before switching tabs");
        getUiAutomation().waitForIdle(200, 5000);
    }

    private void verifyExerciseDraft(long session) throws Exception {
        DashboardActivity home = screen(DashboardActivity.class);
        if (!displayOnly) verifyLegacyWorkoutStatuses(home);
        tap(home.findViewById(R.id.home_record));
        MainActivity workout = screen(MainActivity.class);
        verifyChooser(workout);
        tap(button(workout, exercise));
        SetInputView input = setInput(workout);
        require(ui(() -> input.findViewWithTag(7) != null), "planned repetition choices");
        tap(button(workout, app.getString(R.string.edit_weight, "100")));
        EditText edit = descendant(input, EditText.class, view -> true);
        awaitWeightKeyboard(edit, true);
        runOnMainSync(() -> edit.setText("92.5"));
        screenshot(workout, "keyboard", edit);
        verifyTabs(workout, TopLevelTabs.Tab.WORKOUT);
        require(ui(() -> {
            Rect bar = visible(input.getRootView().findViewById(R.id.top_level_tabs));
            int keyboard = edit.getRootWindowInsets().getInsets(WindowInsets.Type.ime()).bottom;
            return visible(edit).bottom <= bar.top && bar.bottom <= input.getRootView().getHeight() - keyboard;
        }), "weight input above tabs and tabs above keyboard");
        if (displayOnly) return;
        tap(descendant(input, Switch.class, view -> true));
        awaitWeightKeyboard(edit, false);
        Spinner partial = descendant(input, Spinner.class, view -> true);
        runOnMainSync(() -> partial.setSelection(2));
        verifyDraft(workout);
        require(actuals(session).equals(List.of("100|8|0|" + session)), "editing does not save a set");

        tap(workout.findViewById(R.id.tab_home));
        require(screen(DashboardActivity.class) == home, "Home Activity is reused");
        tap(home.findViewById(R.id.tab_my));
        MyPageActivity my = screen(MyPageActivity.class);
        tap(my.findViewById(R.id.tab_workout));
        require(screen(MainActivity.class) == workout, "Workout Activity is reused");
        verifyChooser(workout);
        MainActivity beforeRecreate = workout;
        runOnMainSync(beforeRecreate::recreate);
        workout = screen(MainActivity.class, screen -> screen != beforeRecreate);
        verifyChooser(workout);
        tap(button(workout, exercise));
        verifyDraft(workout);

        tap(workout.findViewById(R.id.tab_workout));
        verifyChooser(workout);
        tap(button(workout, exercise));
        verifyDraft(workout);
        if (switchTheme) workout = verifyThemeChange(workout);
        tap(button(workout, app.getString(R.string.coaching_title)));
        Activity coaching = screen(BodyProfileActivity.class);
        require(ui(() -> coaching.findViewById(R.id.top_level_tabs) == null), "no tabs on coaching child");
        back();
        require(screen(MainActivity.class) == workout, "child Back returns to set input");
        verifyDraft(workout);

        require(actuals(session).equals(List.of("100|8|0|" + session)), "navigation must preserve session without saving");
        SetInputView restoredInput = setInput(workout);
        View actual = ui(() -> restoredInput.findViewWithTag(7));
        tap(actual);
        require(actuals(session).equals(List.of("100|8|0|" + session, "92.5|7|3|" + session)),
                "restored draft must save exactly once with actual reps and the original session");
        back();
        verifyChooser(workout);
        back();
        require(screen(DashboardActivity.class) == home, "Back from chooser returns Home");
        ScrollView dashboard = home.findViewById(R.id.home_dashboard);
        runOnMainSync(() -> dashboard.scrollTo(0, dashboard.getChildAt(0).getHeight()));
        await(() -> dashboard.getScrollY() > 0, "dashboard scroll before selected tab reset");
        tap(home.findViewById(R.id.tab_home));
        await(() -> dashboard.getScrollY() == 0, "reselected Home scrolls to initial screen");
        back();
        await(() -> !home.hasWindowFocus() && resumed.get() == null, "Home back backgrounds task without visiting other tabs");
    }

    private MainActivity verifyThemeChange(MainActivity initial) throws Exception {
        boolean dark = "dark".equals(theme);
        try {
            setNightMode(!dark);
            MainActivity changed = screen(MainActivity.class, current -> current != initial
                    && current.getResources().getConfiguration().isNightModeActive() != dark);
            verifyTabs(changed, TopLevelTabs.Tab.WORKOUT);
            verifyDraft(changed);
        } finally {
            setNightMode(dark);
        }
        MainActivity restored = screen(MainActivity.class, current -> current != initial
                && current.getResources().getConfiguration().isNightModeActive() == dark);
        verifyTabs(restored, TopLevelTabs.Tab.WORKOUT);
        verifyDraft(restored);
        return restored;
    }

    private void setNightMode(boolean dark) throws Exception {
        try (var output = new ParcelFileDescriptor.AutoCloseInputStream(
                getUiAutomation().executeShellCommand("cmd uimode night " + (dark ? "yes" : "no")))) {
            while (output.read() != -1) { }
        }
    }

    private void verifyLegacyWorkoutStatuses(DashboardActivity home) throws Exception {
        File file = new File(app.getDataDir(), "databases/workouts.db");
        try {
            for (int version = 1; version <= 4; version++) {
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                    db.setVersion(version);
                }
                Map<String, String> before = storage();
                tap(home.findViewById(R.id.tab_workout));
                MainActivity workout = screen(MainActivity.class);
                verifyChooser(workout);
                boolean finishOffered = ui(() -> root(workout).findViewWithTag("feedback_finish_weight") != null);
                require(finishOffered == (version >= 2), "workout actions for schema " + version);
                require(before.equals(storage()), "opening Workout wrote or migrated schema " + version);
                back();
                require(screen(DashboardActivity.class) == home, "Back after legacy read");
                waitForDashboard(home);
            }
        } finally {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                db.setVersion(6);
            }
        }
    }

    void verifyChooser(MainActivity workout) throws Exception {
        await(() -> setInputOnMain(workout) == null && findButton(workout, exercise) != null,
                "exercise selector opens at its first screen");
    }

    private void verifyDraft(MainActivity workout) throws Exception {
        SetInputView input = setInput(workout);
        await(() -> {
            EditText edit = descendant(input, EditText.class, view -> true);
            Spinner partial = descendant(input, Spinner.class, view -> true);
            CharSequence description = partial.getContentDescription();
            return edit.isShown() && "92.5".contentEquals(edit.getText())
                    && partial.isShown() && description != null
                    && app.getString(R.string.partial_value, 3).contentEquals(description);
        }, "restored weight editor and three partial repetitions");
    }

    List<String> actuals(long expectedSession) {
        ArrayList<String> rows = new ArrayList<>();
        try (WorkoutStore store = new WorkoutStore(app);
             Cursor cursor = store.getReadableDatabase().rawQuery(
                     "SELECT weight,reps,partial,session_id FROM actual ORDER BY id", null)) {
            require(store.openWeight() == expectedSession, "same open weight session");
            while (cursor.moveToNext()) {
                rows.add(cursor.getString(0) + "|" + cursor.getInt(1) + "|" + cursor.getInt(2) + "|" + cursor.getLong(3));
            }
        }
        return rows;
    }

    private void verifyProfile(MyPageActivity my, String expectedGoal, String expectedWeight) throws Exception {
        TextView goal = my.findViewById(R.id.my_goal);
        TextView weight = my.findViewById(R.id.my_weight);
        await(() -> expectedGoal.contentEquals(goal.getText()) && expectedWeight.contentEquals(weight.getText()),
                "profile purpose and latest weight with Korean date");
        reveal(my.findViewById(R.id.my_profile));
        ui(() -> {
            verifyText(goal);
            verifyText(weight);
            return null;
        });
    }

    private void verifyMenus(MyPageActivity my) throws Exception {
        for (int i = 0; i < MENU_IDS.length; i++) {
            int id = MENU_IDS[i];
            ViewGroup row = my.findViewById(id);
            reveal(row);
            String name = app.getString(MENU_TITLES[i]);
            boolean opensAbility = row.getId() == R.id.my_ability;
            ui(() -> {
                require(row.isAttachedToWindow() && row.getHeight() >= Foundation.size(my, R.dimen.touch)
                        && row.getWidth() >= Foundation.size(my, R.dimen.touch), "menu target at least 48dp");
                TextView label = (TextView) row.getChildAt(0);
                require(name.contentEquals(label.getText()), "menu name");
                var symbols = label.getCompoundDrawablesRelative();
                require(symbols[0] != null && symbols[2] != null, "menu icon and direction for " + name);
                verifyText(label);
                AccessibilityNodeInfo node = row.createAccessibilityNodeInfo();
                if (id == R.id.my_personal || id == R.id.my_energy) {
                    require(row.getChildCount() == 1 && node.isVisibleToUser() && node.isClickable()
                            && name.contentEquals(node.getContentDescription()), "accessible entry for " + name);
                } else if (id == R.id.my_exercises || id == R.id.my_settings) {
                    require(row.getChildCount() == 1 && node.isVisibleToUser() && node.isClickable()
                            && name.contentEquals(node.getContentDescription()), "active My menu is an accessible entry");
                } else if (opensAbility) {
                    require(row.getChildCount() == 1 && node.isVisibleToUser() && node.isClickable()
                            && name.contentEquals(node.getContentDescription()), "ability menu accessible and available");
                } else {
                    TextView status = (TextView) row.getChildAt(1);
                    String unavailable = app.getString(R.string.my_unavailable);
                    require(unavailable.contentEquals(status.getText()), "menu availability");
                    verifyText(status);
                    require(node.isVisibleToUser() && !node.isClickable()
                            && app.getString(R.string.my_menu_accessibility, name, unavailable)
                            .contentEquals(node.getContentDescription()), "menu accessible name and availability");
                }
                ViewGroup parent = (ViewGroup) row.getParent();
                int index = parent.indexOfChild(row);
                require(parent.getChildAt(index - 1).getBottom() <= row.getTop(), "menu targets do not overlap");
                return null;
            });
            tap(row);
            if (id == R.id.my_personal) {
                BodyProfileActivity profile = screen(BodyProfileActivity.class);
                ui(() -> {
                    TextView heading = profile.findViewById(R.id.profile_heading);
                    require(name.contentEquals(heading.getText()), "personal screen heading");
                    require(profile.findViewById(R.id.top_level_tabs) == null, "personal has no tabs");
                    return null;
                });
                back();
                require(screen(MyPageActivity.class) == my, "Personal Back returns to My");
            } else if (id == R.id.my_energy) {
                screen(EnergyExpenditureActivity.class);
                back();
                require(screen(MyPageActivity.class) == my, "energy settings return to My");
            } else if (id == R.id.my_exercises) {
                screen(ExerciseCatalogActivity.class);
                back();
                require(screen(MyPageActivity.class) == my, "Catalog Back returns to My");
            } else if (id == R.id.my_settings) {
                screen(SettingsActivity.class);
                back();
                require(screen(MyPageActivity.class) == my, "Settings Back returns to My");
            } else if (opensAbility) {
                screen(AbilityActivity.class);
                back();
                require(screen(MyPageActivity.class) == my, "ability returns to its parent");
            } else {
                require(screen(MyPageActivity.class) == my, "placeholder must not launch another screen");
            }
        }
    }

    void verifyTabs(Activity activity, TopLevelTabs.Tab selected) throws Exception {
        ui(() -> {
            int touch = Foundation.size(activity, R.dimen.touch);
            ViewGroup bar = activity.findViewById(R.id.top_level_tabs);
            int surface = ((ColorDrawable) bar.getBackground()).getColor();
            require(bar.getChildCount() == 4, "four tabs");
            String[] labels = {"홈", "운동", "식단", "마이"};
            int selectedCount = 0;
            Rect previous = new Rect();
            for (TopLevelTabs.Tab tab : TopLevelTabs.Tab.values()) {
                Button button = activity.findViewById(tab.id);
                boolean active = tab == selected;
                AccessibilityNodeInfo node = button.createAccessibilityNodeInfo();
                require(bar.getChildAt(tab.ordinal()) == button && button.isAttachedToWindow()
                        && node.isVisibleToUser() && node.isClickable() && node.getChildCount() == 0
                        && labels[tab.ordinal()].contentEquals(node.getText())
                        && node.getContentDescription() == null && node.getStateDescription() == null
                        && node.isSelected() == active, "attached tab name and selected state for " + tab);
                verifyText(button);
                require(button.getLineCount() == 1 && labels[tab.ordinal()].contentEquals(button.getText())
                        && button.getTypeface().isBold() == active, "visible tab caption " + tab);
                require(contrast(button.getCurrentTextColor(), surface) >= 4.5, "tab caption contrast");
                if (node.isSelected()) selectedCount++;
                Rect bounds = visible(button);
                require(bounds.width() >= touch && bounds.height() >= touch
                        && bounds.left >= previous.right, "nonoverlapping 48dp tab targets");
                previous.set(bounds);
                require(bounds.width() == button.getWidth() && bounds.height() == button.getHeight(),
                        "whole tab visible");
                var icon = button.getCompoundDrawables()[1];
                require(icon != null && icon.getBounds().width() <= bounds.width()
                        && icon.getBounds().height() + button.getLayout().getHeight() <= bounds.height(), "icon fits");
                GradientDrawable fill = (GradientDrawable) ((RippleDrawable) button.getBackground()).getDrawable(0);
                int background = fill.getColor().getDefaultColor();
                require(contrast(button.getCompoundDrawableTintList().getDefaultColor(), background) >= 4.5,
                        "icon contrast");
                if (active) {
                    require(contrast(background, surface) >= 3.0 && fill.getCornerRadius() > 0
                            && fill.getBounds().width() > fill.getBounds().height()
                            && fill.getBounds().height() >= icon.getBounds().height(), "selected pill");
                } else require(background == surface, "unselected tab has no pill");
            }
            require(selectedCount == 1, "one selected tab");
            return null;
        });
    }

    private static void verifyText(TextView view) {
        Rect bounds = visible(view);
        require(bounds.width() == view.getWidth() && bounds.height() == view.getHeight(), "text fully visible");
        Layout layout = view.getLayout();
        require(layout != null && layout.getLineCount() > 0
                && layout.getHeight() <= view.getHeight() - view.getTotalPaddingTop() - view.getTotalPaddingBottom(),
                "text has a full layout");
        for (int line = 0; line < layout.getLineCount(); line++) {
            require(layout.getEllipsisCount(line) == 0 && layout.getLineMax(line) <= layout.getWidth() + .5f,
                    "text line fits without ellipsis");
        }
        require(layout.getLineEnd(layout.getLineCount() - 1) == view.length(), "layout includes final character");
    }

    private static double contrast(int foreground, int background) {
        double a = luminance(foreground);
        double b = luminance(background);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private static double luminance(int color) {
        return .2126 * channel((color >> 16) & 255) + .7152 * channel((color >> 8) & 255) + .0722 * channel(color & 255);
    }

    private static double channel(int value) {
        double s = value / 255.0;
        return s <= .04045 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4);
    }

    private String prefix() {
        return scale == 1f ? theme : theme + "-" + Math.round(scale * 100);
    }

    private void screenshot(Activity screen, String page, View area) throws Exception {
        reveal(area);
        require(ui(() -> {
            Rect bounds = visible(area);
            return bounds.width() == area.getWidth() && bounds.height() == area.getHeight();
        }), "screenshot area fully visible for " + page);
        CountDownLatch submitted = new CountDownLatch(1);
        runOnMainSync(() -> {
            View decor = root(screen);
            decor.getViewTreeObserver().registerFrameCommitCallback(submitted::countDown);
            decor.postInvalidateOnAnimation();
        });
        require(submitted.await(5, TimeUnit.SECONDS), "frame submitted for " + page);
        Bitmap bitmap = getUiAutomation().takeScreenshot();
        require(bitmap != null, "screenshot for " + page);
        try {
            File folder = new File(app.getCacheDir(), "tabs-mypage");
            require(folder.isDirectory() || folder.mkdir(), "screenshot directory");
            String name = prefix() + "-" + page + ".png";
            try (FileOutputStream output = new FileOutputStream(new File(folder, name))) {
                require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output), "screenshot saved: " + name);
            }
        } finally {
            bitmap.recycle();
        }
    }

    private Map<String, String> storage() throws Exception {
        Map<String, String> files = new TreeMap<>();
        Path data = app.getDataDir().toPath();
        for (String folder : List.of("databases", "shared_prefs")) {
            Path directory = data.resolve(folder);
            if (!Files.isDirectory(directory)) continue;
            try (Stream<Path> paths = Files.walk(directory)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
                    files.put(data.relativize(file).toString(), Arrays.toString(digest));
                }
            }
        }
        return files;
    }

    private void waitForDashboard(DashboardActivity home) throws Exception {
        await(() -> home.findViewById(R.id.home_exercise_reports_slot) != null, "dashboard finished its reads");
    }

    private ScrollView scroll(Activity activity) {
        return descendant(root(activity), ScrollView.class, view -> true);
    }

    SetInputView setInput(MainActivity activity) throws Exception {
        await(() -> setInputOnMain(activity) != null, "set input open");
        return ui(() -> setInputOnMain(activity));
    }

    private static SetInputView setInputOnMain(MainActivity activity) {
        return descendant(root(activity), SetInputView.class, view -> true);
    }

    Button button(Activity activity, String text) throws Exception {
        await(() -> findButton(activity, text) != null, "button " + text);
        return ui(() -> findButton(activity, text));
    }

    private static Button findButton(Activity activity, String text) {
        return descendant(root(activity), Button.class, button -> text.contentEquals(button.getText()));
    }

    static <T extends View> T descendant(View root, Class<T> type, Predicate<T> matches) {
        if (type.isInstance(root) && matches.test(type.cast(root))) return type.cast(root);
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = descendant(group.getChildAt(i), type, matches);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static View root(Activity activity) {
        return activity.getWindow().getDecorView();
    }

    static Rect visible(View view) {
        Rect bounds = new Rect();
        require(view != null && view.getGlobalVisibleRect(bounds), "view must be visible on screen");
        return bounds;
    }

    private void reveal(View view) throws Exception {
        require(view != null, "view to reveal");
        runOnMainSync(() -> view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true));
        waitForIdleSync();
    }

    void tap(View view) throws Exception {
        reveal(view);
        Rect bounds = ui(() -> visible(view));
        long down = SystemClock.uptimeMillis();
        sendTouch(down, MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY());
        sendTouch(down, MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY());
        waitForIdleSync();
    }

    private void sendTouch(long down, int action, int x, int y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    void back() {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        waitForIdleSync();
    }

    <T extends Activity> T screen(Class<T> type) throws Exception {
        return screen(type, view -> true);
    }

    <T extends Activity> T screen(Class<T> type, Predicate<T> match) throws Exception {
        await(() -> {
            T current = screenNow(type);
            return current != null && current.hasWindowFocus() && match.test(current);
        }, type.getSimpleName() + " on screen");
        return screenNow(type);
    }

    private <T extends Activity> T screenNow(Class<T> type) {
        Activity current = resumed.get();
        return type.isInstance(current) ? type.cast(current) : null;
    }

    void await(Callable<Boolean> ready, String description) throws Exception {
        long until = SystemClock.uptimeMillis() + 7000;
        do {
            if (ui(ready)) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError(description);
    }

    <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        runOnMainSync(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    /** What a person reads: cells of a line separated by spaces, lines of a list by line breaks. */
    static String lines(View view) {
        if (view instanceof TextView text) return text.getText().toString();
        if (!(view instanceof ViewGroup group)) return "";
        boolean list = group instanceof android.widget.LinearLayout column
                && column.getOrientation() == android.widget.LinearLayout.VERTICAL;
        java.util.StringJoiner result = new java.util.StringJoiner(list ? "\n" : " ");
        for (int index = 0; index < group.getChildCount(); index++) result.add(lines(group.getChildAt(index)));
        return result.toString();
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
