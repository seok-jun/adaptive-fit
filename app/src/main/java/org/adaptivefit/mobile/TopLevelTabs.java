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
        HOME(R.id.tab_home, R.string.tab_home),
        WORKOUT(R.id.tab_workout, R.string.tab_workout),
        MY(R.id.tab_my, R.string.tab_my);

        final int id;
        final int label;

        Tab(int id, int label) {
            this.id = id;
            this.label = label;
        }

        Back back(boolean exerciseOpen) {
            return switch (this) {
                case HOME -> Back.BACKGROUND;
                case WORKOUT -> exerciseOpen ? Back.EXERCISE_CHOOSER : Back.HOME;
                case MY -> Back.HOME;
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
        Foundation.pad(bar, R.dimen.space_small);
        for (Tab tab : Tab.values()) {
            boolean active = tab == selected;
            Button item = new Button(activity);
            item.setId(tab.id);
            item.setText(tab.label);
            item.setTextAppearance(R.style.FitBody);
            item.setTextColor(activity.getColor(active ? R.color.on_active : R.color.ink));
            item.setSelected(active);
            item.setSaveEnabled(false);
            item.setAllCaps(false);
            item.setGravity(Gravity.CENTER);
            item.setMinWidth(Foundation.size(activity, R.dimen.touch));
            item.setMinimumWidth(0);
            item.setMinHeight(Foundation.size(activity, R.dimen.touch));
            item.setMinimumHeight(0);
            item.setStateListAnimator(null);
            item.setBackgroundTintList(null);
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(activity.getColor(active ? R.color.active : R.color.surface));
            fill.setCornerRadius(Foundation.size(activity, R.dimen.radius_control));
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(activity.getColor(
                    active ? R.color.on_active : R.color.control_track)), fill, null));
            Foundation.pad(item, R.dimen.space_small);
            item.setOnClickListener(view -> {
                if (active) reselect.run();
                else open(activity, tab, true);
            });
            bar.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        activity.setContentView(root);
        Foundation.applySystemBars(activity.getWindow(), root, true);
    }

    static void open(Activity from, Tab tab, boolean firstScreen) {
        Intent intent = switch (tab) {
            case HOME -> new Intent(from, DashboardActivity.class);
            case WORKOUT -> MainActivity.forRecording(from);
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
