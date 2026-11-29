package org.adaptivefit.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.LocalDate;
import java.util.Map;

/**
 * At most one automatic send per exercise and local day. The claim is committed before the
 * first byte is sent and outlives failures, process death and connection changes.
 */
final class CoachAttempts {
    private static final String PREFS = "coach_attempts";

    private CoachAttempts() {}

    static String key(String exercise, LocalDate day) {
        return day + (exercise == null ? "|cardio|" : "|weight|" + exercise);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean claimed(Context context, String exercise, LocalDate day) {
        synchronized (CoachSettings.LOCK) {
            return prefs(context).contains(key(exercise, day));
        }
    }

    /** False when today's automatic attempt is already used or cannot be recorded durably. */
    static boolean claim(Context context, String exercise, LocalDate day) {
        synchronized (CoachSettings.LOCK) {
            SharedPreferences prefs = prefs(context);
            String key = key(exercise, day);
            if (prefs.contains(key)) return false;
            SharedPreferences.Editor edit = prefs.edit().putLong(key, System.currentTimeMillis());
            String oldest = day.minusDays(2).toString();
            for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                if (entry.getKey().compareTo(oldest) < 0) edit.remove(entry.getKey());
            }
            return edit.commit();
        }
    }
}
