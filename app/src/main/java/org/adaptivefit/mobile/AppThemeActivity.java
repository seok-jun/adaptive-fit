package org.adaptivefit.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

abstract class AppThemeActivity extends Activity {
    // Accessed on the main thread. Legacy windows must attach a fresh base context.
    private static final Set<AppThemeActivity> legacyWindows = new LinkedHashSet<>();

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppTheme.attach(base));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!AppTheme.currentDecision(AppTheme.Choice.DEVICE).platform()) legacyWindows.add(this);
    }

    @Override protected void onDestroy() {
        legacyWindows.remove(this);
        super.onDestroy();
    }

    /** The four tabs draw their own navigation. Every other screen starts with the same back button. */
    @Override public void setContentView(View content) {
        super.setContentView(content.findViewById(R.id.top_level_tabs) == null ? withBackButton(content) : content);
    }

    /** Runs what the system back gesture runs on this screen. */
    protected void goBack() {
        onBackPressed();
    }

    private View withBackButton(View content) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.canvas));
        int touch = Foundation.size(this, R.dimen.touch);
        ImageButton back = new ImageButton(this, null, android.R.attr.borderlessButtonStyle);
        back.setId(R.id.screen_back);
        back.setImageResource(R.drawable.entry_back);
        back.setImageTintList(ColorStateList.valueOf(getColor(R.color.ink)));
        back.setContentDescription(getString(R.string.screen_back));
        back.setPadding(0, 0, 0, 0);
        back.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        back.setOnClickListener(view -> goBack());
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(touch, touch);
        // Line the arrow itself up with the page text below it.
        int start = Foundation.size(this, R.dimen.space_small);
        place.leftMargin = start;
        root.addView(back, place);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            view.setPadding(0, top, 0, 0);
            place.leftMargin = start + insets.getSystemWindowInsetLeft();
            back.setLayoutParams(place);
            // The page below still keeps clear of the sides, the keyboard and the navigation bar.
            return Build.VERSION.SDK_INT >= 29 ? insets.inset(0, top, 0, 0)
                    : insets.replaceSystemWindowInsets(insets.getSystemWindowInsetLeft(), 0,
                            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        });
        return root;
    }

    final boolean selectTheme(AppTheme.Choice choice) {
        SharedPreferences preferences = AppTheme.preferences(this);
        AppTheme.Choice previous = AppTheme.selected(preferences);
        if (!AppTheme.save(preferences, choice)) return false;

        AppTheme.Decision decision = AppTheme.currentDecision(choice);
        if (decision.platform()) {
            // Reassert the stored choice even on re-selection if the independent OS copy has drifted.
            AppTheme.applyPlatform(this, decision);
        } else if (previous != choice) {
            for (AppThemeActivity screen : new ArrayList<>(legacyWindows)) {
                if (!screen.isFinishing()) screen.recreate();
            }
        }
        return true;
    }
}
