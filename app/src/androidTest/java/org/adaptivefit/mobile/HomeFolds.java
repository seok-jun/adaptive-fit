package org.adaptivefit.mobile;

import android.view.View;
import android.view.ViewGroup;

/** Opens the summary lines of the home screen, as a person does before reading the details. */
final class HomeFolds {
    private HomeFolds() {}

    /** Call on the main thread. */
    static void open(DashboardActivity home) {
        for (String key : new String[]{"energy", "achievement", "consistency", "balance"}) {
            View header = home.getWindow().getDecorView().findViewWithTag("fold:" + key);
            if (((ViewGroup) header.getParent()).getChildAt(1).getVisibility() != View.VISIBLE) header.performClick();
        }
    }
}
