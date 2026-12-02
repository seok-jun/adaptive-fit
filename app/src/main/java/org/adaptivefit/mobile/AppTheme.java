package org.adaptivefit.mobile;

import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;

import java.io.File;

final class AppTheme {
    static final String PREFERENCES = "app_theme";
    static final String KEY = "choice";

    enum Choice {
        LIGHT("light", R.string.theme_light, Configuration.UI_MODE_NIGHT_NO),
        DARK("dark", R.string.theme_dark, Configuration.UI_MODE_NIGHT_YES),
        DEVICE("device", R.string.theme_device, Configuration.UI_MODE_NIGHT_UNDEFINED);

        final String value;
        final int label;
        final int nightOverride;

        Choice(String value, int label, int nightOverride) {
            this.value = value;
            this.label = label;
            this.nightOverride = nightOverride;
        }

        static Choice read(Object stored) {
            for (Choice choice : values()) {
                if (choice.value.equals(stored)) return choice;
            }
            return DEVICE;
        }
    }

    record Decision(boolean platform, int nightOverride) {
        int platformMode() {
            return switch (nightOverride) {
                case Configuration.UI_MODE_NIGHT_NO -> UiModeManager.MODE_NIGHT_NO;
                case Configuration.UI_MODE_NIGHT_YES -> UiModeManager.MODE_NIGHT_YES;
                default -> UiModeManager.MODE_NIGHT_AUTO;
            };
        }
    }

    private static boolean platformInitialized;
    private static boolean forceLegacy;

    private AppTheme() {}

    static Decision decide(Choice choice, int sdk, boolean forceLegacy) {
        return new Decision(sdk >= Build.VERSION_CODES.S && !forceLegacy, choice.nightOverride);
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    static Choice selected(Context context) {
        File directory = new File(context.getDataDir(), "shared_prefs");
        // Opening a SharedPreferences instance can create its directory even on a read.
        // Allow the framework to recover a backup left by an interrupted write.
        if (!new File(directory, PREFERENCES + ".xml").exists()
                && !new File(directory, PREFERENCES + ".xml.bak").exists()) return Choice.DEVICE;
        return selected(preferences(context));
    }

    static Choice selected(SharedPreferences preferences) {
        return Choice.read(preferences.getAll().get(KEY));
    }

    static boolean save(SharedPreferences preferences, Choice choice) {
        Object previous = preferences.getAll().get(KEY);
        if (choice.value.equals(previous)) return true;
        if (preferences.edit().putString(KEY, choice.value).commit()) return true;

        // A failed commit can still publish its value in memory. Revert the cached selection.
        SharedPreferences.Editor rollback = preferences.edit();
        if (previous instanceof String value) rollback.putString(KEY, value);
        else rollback.remove(KEY);
        rollback.apply();
        return false;
    }

    static Context attach(Context base) {
        Decision decision = currentDecision(selected(base));
        if (decision.platform()) {
            if (!platformInitialized) {
                // The OS retains its own copy across process restarts, including when the app key is absent.
                applyPlatform(base, decision);
                platformInitialized = true;
            }
        } else if (decision.nightOverride() != Configuration.UI_MODE_NIGHT_UNDEFINED) {
            Configuration override = new Configuration();
            override.uiMode = decision.nightOverride();
            return base.createConfigurationContext(override);
        }
        return base;
    }

    static Decision currentDecision(Choice choice) {
        return decide(choice, Build.VERSION.SDK_INT, forceLegacy);
    }

    static void applyPlatform(Context context, Decision decision) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(UiModeManager.class).setApplicationNightMode(decision.platformMode());
        }
    }

    // Instrumentation sets this before opening the first Activity in its process.
    static void forceLegacyForTests(boolean enabled) {
        forceLegacy = enabled;
    }
}
