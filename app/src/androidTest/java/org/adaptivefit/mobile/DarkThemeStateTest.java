package org.adaptivefit.mobile;

import static org.adaptivefit.mobile.DarkThemeResourcesTest.isDark;
import static org.adaptivefit.mobile.DarkThemeResourcesTest.onMain;
import static org.adaptivefit.mobile.DarkThemeResourcesTest.require;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.TimeZone;
import java.util.function.Predicate;

/** Run on a fresh synthetic API 36 fixture with device night mode initially set to no. */
@TargetApi(36)
public final class DarkThemeStateTest extends Instrumentation {
    private volatile Activity lastResumed;
    private Activity screen;
    private boolean nightRequested;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void callActivityOnResume(Activity activity) {
        super.callActivityOnResume(activity);
        lastResumed = activity;
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context context = getTargetContext();
            require(Build.VERSION.SDK_INT >= 36, "requires API 36 or later");
            require(!context.getDatabasePath("workouts.db").exists()
                    && !context.getDatabasePath("coaching.db").exists(), "requires a fresh fixture");
            require(context.getSystemService(UiModeManager.class).getNightMode() == UiModeManager.MODE_NIGHT_NO,
                    "set the device to light with cmd uimode night no before running");
            try (WorkoutStore workouts = new WorkoutStore(context)) {
                verifyWeight(workouts);
                verifyDayRollover(workouts);
                verifyCardio(workouts);
            } finally {
                try {
                    closeScreen();
                } finally {
                    if (nightRequested) requestNight(false);
                }
            }
            result.putString("stream", "PASS set draft and session, cardio draft and receipt\n"
                    + "PASS previous day set draft saved once, next recommendation 8");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void verifyWeight(WorkoutStore workouts) throws Exception {
        String exercise = getTargetContext().getResources().getStringArray(R.array.exercises)[0];
        workouts.configure(exercise, new BigDecimal("100"), 8);
        open(screenIntent(MainActivity.class));
        onMain(this, () -> button(exercise).performClick());
        onMain(this, () -> screen.findViewById(android.R.id.content).findViewWithTag(8).performClick());
        long session = workouts.openWeight();
        require(session > 0, "first set opened a weight session");
        assertSetRows(workouts, session, false);
        onMain(this, () -> {
            button(screen.getString(R.string.edit_weight, "100")).performClick();
            first(EditText.class).setText("95");
            first(Switch.class).setChecked(true);
            first(Spinner.class).setSelection(2);
        });

        switchTheme(true);
        assertSetDraft(true);
        require(workouts.openWeight() == session, "weight session after switching to dark");
        onMain(this, () -> button(screen.getString(R.string.editing_weight)).performClick());
        switchTheme(false);
        assertSetDraft(false);
        require(workouts.openWeight() == session, "weight session after switching to light");
        assertSetRows(workouts, session, false);

        onMain(this, () -> {
            Button count = screen.findViewById(android.R.id.content).findViewWithTag(7);
            require(count.isEnabled(), "seven repetitions are permitted after draft restoration");
            count.performClick();
        });
        require(workouts.openWeight() == session, "saving the restored draft reused the session");
        assertSetRows(workouts, session, true);
        closeScreen();
    }

    private void assertSetDraft(boolean editorOpen) throws Exception {
        onMain(this, () -> {
            EditText weight = first(EditText.class);
            require("95".contentEquals(weight.getText()), "draft weight");
            require((weight.getVisibility() == View.VISIBLE) == editorOpen, "weight editor visibility");
            require(first(Switch.class).isChecked() && first(Spinner.class).getVisibility() == View.VISIBLE
                    && first(Spinner.class).getSelectedItemPosition() == 2, "three partial repetitions");
        });
    }

    private void verifyDayRollover(WorkoutStore workouts) throws Exception {
        String exercise = getTargetContext().getResources().getStringArray(R.array.exercises)[1];
        workouts.configure(exercise, new BigDecimal("100"), 8);
        TimeZone original = TimeZone.getDefault();
        // Use adjacent dates in this process and keep both well away from midnight.
        int utcHour = LocalTime.now(ZoneOffset.UTC).getHour();
        boolean nearNoon = utcHour >= 10 && utcHour < 14;
        TimeZone earlier = TimeZone.getTimeZone(nearNoon ? "GMT-18:00" : "GMT-12:00");
        TimeZone later = TimeZone.getTimeZone(nearNoon ? "GMT+06:00" : "GMT+12:00");
        try {
            TimeZone.setDefault(earlier);
            LocalDate yesterday = LocalDate.now();
            DailyGoals goals = new DailyGoals(workouts);
            goals.save(exercise, yesterday, new DailyCoach.Target(new BigDecimal("110"), 12, 3, 0));
            long session = workouts.openWeight();
            open(screenIntent(MainActivity.class));
            onMain(this, () -> {
                button(screen.getString(R.string.choose_exercise)).performClick();
                button(exercise).performClick();
                assertRecommendation(12);
                button(screen.getString(R.string.edit_weight, "110")).performClick();
                first(EditText.class).setText("95");
                first(Switch.class).setChecked(true);
                first(Spinner.class).setSelection(2);
            });
            TimeZone.setDefault(later);
            LocalDate today = LocalDate.now();
            require(today.equals(yesterday.plusDays(1)) && goals.target(exercise, today) == null,
                    "next day has no daily goal");
            switchTheme(true);
            assertSetDraft(true);
            onMain(this, () -> {
                Button count = assertRecommendation(12);
                require(count.isEnabled() && count.performClick(), "save the restored twelve-rep draft");
            });
            waitForIdleSync();
            try (Cursor rows = workouts.getReadableDatabase().rawQuery(
                    "SELECT weight,reps,partial,session_id FROM actual WHERE exercise=?", new String[]{exercise})) {
                require(rows.getCount() == 1 && rows.moveToFirst() && "95".equals(rows.getString(0))
                                && rows.getInt(1) == 12 && rows.getInt(2) == 3 && rows.getLong(3) == session,
                        "previous-day draft saved once as 95 kg, 12 reps, 3 partial in the open session");
            }
            onMain(this, () -> {
                assertRecommendation(8);
                require(screen.findViewById(android.R.id.content).findViewWithTag(12) == null,
                        "stale twelve-rep button removed");
                require(!first(Switch.class).isChecked() && "100".contentEquals(first(EditText.class).getText()),
                        "next set starts with the current plan");
            });
            switchTheme(false);
        } finally {
            TimeZone.setDefault(original);
            closeScreen();
        }
    }

    private Button assertRecommendation(int reps) {
        Button count = screen.findViewById(android.R.id.content).findViewWithTag(reps);
        require(count != null && screen.getString(R.string.recommended, reps).contentEquals(count.getText()),
                "recommended count is " + reps);
        return count;
    }

    private static void assertSetRows(WorkoutStore workouts, long session, boolean afterSave) {
        try (Cursor rows = workouts.getReadableDatabase().rawQuery(
                "SELECT weight,reps,partial,session_id FROM actual ORDER BY id", null)) {
            require(rows.getCount() == (afterSave ? 2 : 1), "exact number of saved sets");
            require(rows.moveToFirst() && "100".equals(rows.getString(0)) && rows.getInt(1) == 8
                    && rows.getInt(2) == 0 && rows.getLong(3) == session, "original set");
            if (afterSave) {
                require(rows.moveToNext() && "95".equals(rows.getString(0)) && rows.getInt(1) == 7
                        && rows.getInt(2) == 3 && rows.getLong(3) == session, "restored draft saved once in same session");
            }
        }
    }

    private void verifyCardio(WorkoutStore workouts) throws Exception {
        String key = workouts.newCardio();
        open(screenIntent(FeedbackActivity.class).putExtra("mode", "cardio").putExtra("key", key));
        onMain(this, () -> first(EditText.class).setText("17"));
        for (boolean dark : new boolean[]{true, false}) {
            switchTheme(dark);
            onMain(this, () -> require("17".contentEquals(first(EditText.class).getText()), "cardio input"));
            try (Cursor draft = workouts.cardioDraft()) {
                require(draft.moveToFirst() && key.equals(draft.getString(0))
                        && "17".equals(draft.getString(1)) && draft.isNull(2), "same unsubmitted cardio draft");
            }
        }
        CardioTypesFlowTest.select(this, screen, 1);
        onMain(this, () -> screen.findViewById(android.R.id.content).findViewWithTag("feedback_finish_cardio").performClick());
        long receipt = workouts.cardioReceipt(key);
        try (Cursor row = workouts.getReadableDatabase().rawQuery(
                "SELECT cardio_minutes FROM workout_session WHERE kind='cardio' AND id=?",
                new String[]{Long.toString(receipt)})) {
            require(receipt > 0 && row.moveToFirst() && row.getInt(0) == 17, "cardio receipt from restored draft");
        }
        closeScreen();
    }

    private Intent screenIntent(Class<? extends Activity> type) {
        return new Intent(getTargetContext(), type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private void open(Intent intent) throws Exception {
        screen = startActivitySync(intent);
        waitForIdleSync();
        onMain(this, () -> require(!isDark(screen), "screen starts in light mode"));
    }

    private void switchTheme(boolean dark) throws Exception {
        Activity previous = screen;
        requestNight(dark);
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            Activity replacement = lastResumed;
            if (replacement != null && replacement != previous && replacement.getClass() == previous.getClass()) {
                screen = replacement;
                waitForIdleSync();
                onMain(this, () -> require(isDark(screen) == dark, "recreated screen night mode"));
                return;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("theme toggle did not recreate " + previous.getClass().getSimpleName());
    }

    private void requestNight(boolean dark) throws IOException {
        if (dark) nightRequested = true;
        try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
                getUiAutomation().executeShellCommand("cmd uimode night " + (dark ? "yes" : "no")))) {
            output.transferTo(OutputStream.nullOutputStream());
        }
        int expected = dark ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO;
        require(getTargetContext().getSystemService(UiModeManager.class).getNightMode() == expected,
                "device did not accept the requested night mode");
        if (!dark) nightRequested = false;
    }

    private void closeScreen() throws Exception {
        if (screen == null) return;
        onMain(this, screen::finish);
        waitForIdleSync();
        screen = null;
    }

    private Button button(String label) {
        return view(Button.class, button -> label.contentEquals(button.getText()));
    }

    private <T extends View> T first(Class<T> type) {
        return view(type, ignored -> true);
    }

    private <T extends View> T view(Class<T> type, Predicate<T> predicate) {
        T found = find(screen.findViewById(android.R.id.content), type, predicate);
        require(found != null, "missing " + type.getSimpleName() + " in " + screen.getClass().getSimpleName());
        return found;
    }

    private static <T extends View> T find(View view, Class<T> type, Predicate<T> predicate) {
        if (type.isInstance(view) && predicate.test(type.cast(view))) return type.cast(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = find(group.getChildAt(i), type, predicate);
                if (found != null) return found;
            }
        }
        return null;
    }
}
