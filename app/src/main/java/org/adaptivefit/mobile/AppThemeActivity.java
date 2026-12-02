package org.adaptivefit.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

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
