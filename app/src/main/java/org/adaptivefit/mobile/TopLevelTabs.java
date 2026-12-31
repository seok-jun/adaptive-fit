package org.adaptivefit.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.window.OnBackInvokedDispatcher;

final class TopLevelTabs {
    enum Back { BACKGROUND, HOME, EXERCISE_CHOOSER }

    enum Tab {
        HOME(R.id.tab_home, R.string.tab_home, R.drawable.ic_tab_home, R.drawable.ic_tab_home_active),
        WORKOUT(R.id.tab_workout, R.string.tab_workout, R.drawable.ic_tab_workout, R.drawable.ic_tab_workout_active),
        MEAL(R.id.tab_meal, R.string.tab_meal, R.drawable.ic_tab_meal, R.drawable.ic_tab_meal_active),
        MY(R.id.tab_my, R.string.tab_my, R.drawable.ic_tab_my, R.drawable.ic_tab_my_active);

        final int id;
        final int label;
        final int icon;
        final int activeIcon;

        Tab(int id, int label, int icon, int activeIcon) {
            this.id = id;
            this.label = label;
            this.icon = icon;
            this.activeIcon = activeIcon;
        }

        Back back(boolean exerciseOpen) {
            return switch (this) {
                case HOME -> Back.BACKGROUND;
                case WORKOUT -> exerciseOpen ? Back.EXERCISE_CHOOSER : Back.HOME;
                case MEAL, MY -> Back.HOME;
            };
        }
    }

    private static final String FIRST_SCREEN = "org.adaptivefit.mobile.TAB_FIRST_SCREEN";

    private TopLevelTabs() {}

    static void show(Activity activity, View content, Tab selected, Runnable reselect) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.canvas));
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets insets = windowInsets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            } else {
                view.setPadding(windowInsets.getSystemWindowInsetLeft(), windowInsets.getSystemWindowInsetTop(),
                        windowInsets.getSystemWindowInsetRight(), windowInsets.getSystemWindowInsetBottom());
            }
            return windowInsets;
        });
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bar = new LinearLayout(activity);
        bar.setId(R.id.top_level_tabs);
        bar.setBaselineAligned(false);
        bar.setBackgroundColor(activity.getColor(R.color.surface));
        View edge = new View(activity);
        edge.setBackgroundColor(activity.getColor(R.color.entry_line));
        root.addView(edge, new LinearLayout.LayoutParams(-1, Math.max(1, EntryStyle.dp(activity, 1))));
        int inset = Foundation.size(activity, R.dimen.space_small);
        bar.setPadding(inset, inset / 2, inset, inset / 2);
        int touch = Foundation.size(activity, R.dimen.touch);
        for (Tab tab : Tab.values()) {
            boolean active = tab == selected;
            Button item = new Button(activity);
            item.setId(tab.id);
            // The caption itself names the button. A second description would repeat it.
            item.setText(tab.label);
            item.setAllCaps(false);
            item.setTextSize(12);
            item.setTextColor(activity.getColor(active ? R.color.active : R.color.muted));
            item.setTypeface(android.graphics.Typeface.DEFAULT, active
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            item.setIncludeFontPadding(false);
            item.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            item.setCompoundDrawablesWithIntrinsicBounds(0, active ? tab.activeIcon : tab.icon, 0, 0);
            item.setCompoundDrawableTintList(ColorStateList.valueOf(activity.getColor(
                    active ? R.color.on_active : R.color.muted)));
            item.setCompoundDrawablePadding(inset);
            item.setSelected(active);
            item.setSaveEnabled(false);
            item.setStateListAnimator(null);
            item.setElevation(0);
            item.setBackgroundTintList(null);
            item.setBackground(indicator(activity, active));
            int top = (Foundation.size(activity, R.dimen.tab_indicator_height)
                    - item.getCompoundDrawables()[1].getIntrinsicHeight()) / 2;
            item.setPadding(0, top, 0, inset / 2);
            item.setMinHeight(touch);
            item.setMinWidth(touch);
            item.setOnClickListener(view -> {
                if (active) reselect.run();
                else open(activity, tab, true);
            });
            bar.addView(item, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        activity.setContentView(root);
        Foundation.applySystemBars(activity.getWindow(), root, true);
    }

    private static RippleDrawable indicator(Activity activity, boolean active) {
        // The pill stays compact while the whole tab remains tappable.
        int height = Foundation.size(activity, R.dimen.tab_indicator_height);
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(height / 2f);
        fill.setColor(activity.getColor(active ? R.color.active : R.color.surface));
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(activity.getColor(
                active ? R.color.on_active : R.color.control_track)), fill, null);
        ripple.setLayerSize(0, Foundation.size(activity, R.dimen.tab_indicator_width), height);
        ripple.setLayerGravity(0, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        return ripple;
    }

    static void open(Activity from, Tab tab, boolean firstScreen) {
        Intent intent = switch (tab) {
            case HOME -> new Intent(from, DashboardActivity.class);
            case WORKOUT -> MainActivity.forRecording(from);
            case MEAL -> new Intent(from, MealActivity.class);
            case MY -> new Intent(from, MyPageActivity.class);
        };
        from.startActivity(intent.putExtra(FIRST_SCREEN, firstScreen)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }

    static boolean firstScreen(Intent intent) {
        return intent.getBooleanExtra(FIRST_SCREEN, false);
    }

    static void registerBack(Activity activity, Runnable action) {
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, action::run);
        }
    }

    static void back(Activity activity, Tab tab, boolean exerciseOpen, Runnable chooseExercise) {
        switch (tab.back(exerciseOpen)) {
            case BACKGROUND -> activity.moveTaskToBack(true);
            case HOME -> open(activity, Tab.HOME, false);
            case EXERCISE_CHOOSER -> chooseExercise.run();
        }
    }
}
