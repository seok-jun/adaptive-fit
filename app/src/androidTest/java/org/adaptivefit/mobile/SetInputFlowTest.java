package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.function.Predicate;

import static org.adaptivefit.mobile.CatalogScreenEvidence.bounds;
import static org.adaptivefit.mobile.CatalogScreenEvidence.check;
import static org.adaptivefit.mobile.CatalogScreenEvidence.named;

/** Fresh synthetic API 36 install, with the on-screen numeric keyboard enabled. */
public final class SetInputFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스";
    private CatalogScreenEvidence screen;
    private MainActivity main;
    private WorkoutStore store;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        screen = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try (WorkoutStore db = new WorkoutStore(getTargetContext())) {
            store = db;
            check(!getTargetContext().getDatabasePath("workouts.db").exists(), "fresh install required");
            main = DashboardHomeFlowTest.launchRecording(this);
            screen.await(() -> screen.ui(() -> main.hasWindowFocus() ? main : null), "exercise chooser");
            startSets();
            repeatAndUndo();
            editAndSave();
            options();
            report.putString("stream", "PASS one-hand sets" + screen.report());
            result = Activity.RESULT_OK;
        } catch (Throwable error) {
            screen.captureFailure("sets", error);
            report.putString("stream", "FAIL one-hand sets" + screen.report());
        } finally {
            if (main != null) runOnMainSync(main::finish);
        }
        finish(result, report);
    }

    private View root() { return main.getWindow().getDecorView(); }

    private View find(View view, Predicate<View> match) {
        if (!view.isShown()) return null;
        if (match.test(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = find(group.getChildAt(i), match);
                if (child != null) return child;
            }
        }
        return null;
    }

    private TextView label(String text) throws Exception {
        return screen.await(() -> screen.ui(() -> (TextView) find(root(),
                v -> v instanceof TextView t && text.contentEquals(t.getText()))), text);
    }

    private View tagged(Object tag) throws Exception {
        return screen.await(() -> screen.ui(() -> {
            View view = root().findViewWithTag(tag);
            return view != null && view.isShown() && view.isEnabled() ? view : null;
        }), "enabled " + tag);
    }

    private Rect visible(View view) throws Exception {
        return screen.ui(() -> {
            Rect rect = bounds(view);
            int touch = Foundation.size(main, R.dimen.touch);
            check(rect.width() == view.getWidth() && rect.height() == view.getHeight()
                    && rect.width() >= touch && rect.height() >= touch, "clipped or small " + view + " " + rect);
            return rect;
        });
    }

    private void tap(Rect target) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.centerX(), target.centerY(), 0);
            try {
                sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        waitForIdleSync();
    }

    private void startSets() throws Exception {
        screen.tap(label(LEG));
        for (int id : new int[]{R.string.initial_weight, R.string.goal}) {
            TextView name = label(main.getString(id));
            runOnMainSync(() -> ((EditText) root().findViewById(name.getLabelFor()))
                    .setText(id == R.string.goal ? "8" : "100"));
        }
        screen.tap(label(main.getString(R.string.start_sets)));
        label(main.getString(R.string.tap_to_record));
        visible(tagged(8));
        rows(0, "", 0);
        screen.tap(label(main.getString(R.string.choose_exercise)));
        screen.tap(label(LEG));
        rows(0, "", 0);
    }

    private void repeatAndUndo() throws Exception {
        String change = main.getString(R.string.edit_weight, "100");
        String recommended = main.getString(R.string.recommended, 8);
        Rect weight = visible(label(change));
        Rect first = visible(tagged(8));
        check(weight.bottom <= first.top, "weight above choice");
        var nodes = screen.window(list -> named(list, change) != null && named(list, recommended) != null, "entry");
        screen.order("ready", nodes, named(nodes, change), named(nodes, recommended));
        capture("before");
        tap(first);
        rows(1, "100", 8);
        Rect second = visible(tagged(8));
        TextView progress = label(main.getString(R.string.first_set_saved));
        View undo = tagged("set_undo");
        check(screen.ui(() -> progress.getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE
                && progress.getCompoundDrawablesRelative()[0] != null
                && ((View) undo.getParent()).getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_NONE),
                "announce only the input result");
        check(screen.ui(() -> bounds(progress).height() == progress.getHeight()
                && bounds(progress).bottom <= second.top), "visible progress above recommendation");
        screen.record("before=" + first + " after=" + second);
        check(first.equals(second), "recommended button moved");
        capture("after");
        tap(first);
        rows(2, "100", 8);
        TextView repeat = label(main.getString(R.string.set_progress, 2));
        check(screen.ui(() -> repeat.getCompoundDrawablesRelative()[0] != null
                && repeat.getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE), "repeat saved");
        View cancel = tagged("set_undo");
        screen.revealInScrollViewport(cancel);
        tap(visible(cancel));
        rows(1, "100", 8);
        TextView remaining = label(main.getString(R.string.set_progress, 1));
        check(screen.ui(() -> remaining.getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_NONE),
                "undo must not repeat first save");
    }

    private void keyboard(boolean shown) throws Exception {
        screen.await(() -> screen.ui(() -> root().getRootWindowInsets().isVisible(WindowInsets.Type.ime())
                == shown ? true : null), "keyboard visible=" + shown);
        waitForIdleSync();
    }

    private void editAndSave() throws Exception {
        screen.tap(label(main.getString(R.string.edit_weight, "100")));
        keyboard(true);
        EditText weight = screen.ui(() -> (EditText) find(root(), EditText.class::isInstance));
        runOnMainSync(() -> weight.setText("95"));
        capture("keyboard");
        visible(weight);
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        keyboard(false);
        label(main.getString(R.string.edit_weight, "95"));
        rows(1, "100", 8);
        Rect seven = visible(tagged(7));
        capture("edited");
        store.getWritableDatabase().execSQL(
                "CREATE TRIGGER reject_set BEFORE INSERT ON actual BEGIN SELECT RAISE(ABORT,'test'); END");
        try {
            tap(seven);
            rows(1, "100", 8);
            TextView error = label(main.getString(R.string.save_failed));
            check(screen.ui(() -> error.getCompoundDrawablesRelative()[0] == null
                    && error.getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE), "error only");
            check(screen.ui(() -> bounds(error).height() == error.getHeight()), "visible retry guidance");
            check(seven.equals(visible(tagged(7))), "retry moved");
            capture("retry");
        } finally {
            store.getWritableDatabase().execSQL("DROP TRIGGER reject_set");
        }
        tap(seven);
        rows(2, "95", 7);
        screen.record("numeric keyboard dismissed, only 95 kg × 7 added");
    }

    private void options() throws Exception {
        for (int count : new int[]{8, 7, 9, 15}) {
            View choice = tagged(count);
            screen.revealInScrollViewport(choice);
            visible(choice);
        }
        screen.tap(label(main.getString(R.string.other_count)));
        screen.window(nodes -> named(nodes, main.getString(R.string.actual)) != null, "other counts");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        waitForIdleSync();
        screen.tap(label(main.getString(R.string.partial)));
        View partial = screen.ui(() -> find(root(), Spinner.class::isInstance));
        screen.revealInScrollViewport(partial);
        visible(partial);
        capture("options");
        rows(2, "95", 7);
        screen.record("other counts and partial repetitions reachable without saving");
    }

    private void rows(int size, String weight, int count) {
        try (Cursor rows = store.history(LEG)) {
            check(rows.getCount() == size, "expected " + size + " sets, got " + rows.getCount());
            if (size > 0) {
                check(rows.moveToFirst() && weight.equals(rows.getString(0)) && rows.getInt(1) == count
                        && rows.getInt(2) == 0, "wrong actual values " + weight + " × " + count);
            }
        }
    }

    private void capture(String name) throws Exception {
        SystemClock.sleep(550);
        Bitmap bitmap = getUiAutomation().takeScreenshot();
        try (FileOutputStream output = new FileOutputStream(new File(main.getCacheDir(), name + ".png"))) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output), name);
        } finally {
            bitmap.recycle();
        }
    }
}
