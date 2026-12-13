package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.adaptivefit.mobile.CatalogScreenEvidence.check;

/** Run only on a fresh synthetic installation. Exercise screens never use a network provider. */
public final class KoreanDisplayFlowTest extends Instrumentation {
    private static final String NAME = "한쪽 다리씩 번갈아 하는 시티드 레그 프레스 10kg 기구";
    private Context app;
    private Activity page;
    private CatalogScreenEvidence screen;
    private boolean capture;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        screen = new CatalogScreenEvidence(this, arguments);
        capture = arguments != null && "yes".equals(arguments.getString("screens"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        app = getTargetContext();
        var original = CoachLink.providers;
        boolean connected = false;
        AtomicInteger sent = new AtomicInteger();
        try (WorkoutStore store = new WorkoutStore(app); CoachingStore profile = new CoachingStore(app)) {
            check(!app.getDatabasePath("workouts.db").exists() && !app.getDatabasePath("coaching.db").exists()
                    && CoachSettings.active(app) == null, "requires a fresh synthetic install");
            CoachLink.providers = connection -> request -> {
                sent.incrementAndGet();
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.OFFLINE);
            };
            check(store.registerExercise(NAME, ExerciseBodyPart.LOWER, new BigDecimal("0.5"), 1)
                    == ExerciseCatalog.Registration.SUCCESS, "synthetic exercise");
            page = DashboardHomeFlowTest.launchRecording(this);
            screen.tap(tag("exercise:" + NAME));
            TextView header = label(NAME);
            capture("exercise", header);
            check(screen.ui(() -> header.getLayout().getEllipsisCount(header.getLineCount() - 1) == 0),
                    "long exercise name truncated");
            View one = tag(1);
            var beforeFailure = screen.revealInScrollViewport(one);
            store.getWritableDatabase().execSQL(
                    "CREATE TRIGGER reject_display_test BEFORE INSERT ON actual BEGIN SELECT RAISE(ABORT,'test'); END");
            screen.tap(one);
            capture("save-error", label(app.getString(R.string.save_failed)));
            check(store.openWeight() == 0, "failure created a workout");
            check(beforeFailure.equals(screen.ui(() -> CatalogScreenEvidence.bounds(one))), "retry button moved");
            store.getWritableDatabase().execSQL("DROP TRIGGER reject_display_test");
            SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout() + 50L);
            screen.tap(one);
            TextView saved = label(app.getString(R.string.saved, 1));
            capture("saved", saved);
            check(screen.ui(() -> {
                Layout layout = saved.getLayout();
                String description = saved.getText().toString();
                int first = description.indexOf('완');
                int last = description.indexOf('료');
                return first >= 0 && last > first && layout.getLineForOffset(first) == layout.getLineForOffset(last);
            }), "완료 split between lines");
            try (Cursor actual = store.latest(NAME)) {
                check(actual.moveToFirst() && "0.5".equals(actual.getString(0)) && actual.getInt(1) == 1
                        && actual.getInt(3) == 1, "first set without purpose or AI");
            }

            open(new Intent(app, FeedbackActivity.class).putExtra("mode", "cardio")
                    .putExtra("key", store.newCardio()));
            Spinner type = (Spinner) tag("feedback_cardio_type");
            EditText minutes = (EditText) tag("feedback_minutes");
            screen.ui(() -> {
                type.setSelection(1);
                minutes.setText("10");
                return null;
            });
            capture("cardio", tag("feedback_finish_cardio"));
            screen.tap(tag("feedback_finish_cardio"));
            capture("receipt", label("10분 동안 운동했어요"));
            check(store.latestReceipt("cardio") != 0 && profile.goal() == null && CoachSettings.generation(app) == null,
                    "cardio did not save independently");

            Intent coaching = new Intent(app, DailyCoachActivity.class).putExtra("exercise", NAME);
            open(coaching);
            check(screen.ui(() -> !root().findViewWithTag("daily_ask").isShown()), "send available without AI");
            capture("offline", tag("daily_settings"));
            TextView evidence = labelContaining("0.5 kg × 1회");
            capture("evidence", evidence);
            check(screen.ui(() -> {
                Layout layout = evidence.getLayout();
                String text = evidence.getText().toString();
                int index = text.indexOf("1회");
                while (index >= 0) {
                    if (layout.getLineForOffset(index) != layout.getLineForOffset(index + 1)) return false;
                    index = text.indexOf("1회", index + 2);
                }
                return true;
            }), "1회 split in recent records");
            check(sent.get() == 0, "unexpected request");
            profile.saveGoal(CoachingStore.MAINTAIN);
            CoachSettings.save(app, CoachModels.Vendor.OPENAI, "synthetic-model", null,
                    Collections.emptyList(), false, "synthetic-test-key-0000");
            connected = true;
            open(new Intent(app, DailyCoachActivity.class).putExtra("exercise", NAME));
            EditText question = (EditText) tag("daily_question");
            screen.ui(() -> { question.setText("오늘 운동을 돌아볼까요?"); return null; });
            capture("connected", tag("daily_ask"));
            screen.tap(tag("daily_ask"));
            capture("send-error", label(app.getString(R.string.coach_error_offline)));
            check(sent.get() == 1 && screen.ui(() -> "오늘 운동을 돌아볼까요?".contentEquals(question.getText())
                    && root().findViewWithTag("daily_ask").isEnabled()), "retry not available after failure");
            screen.tap(tag("daily_ask"));
            screen.await(() -> sent.get() == 2 ? true : null, "retry");
            result.putString("stream", "PASS Korean display, first set and cardio, long name, retry and AI gating");
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        } finally {
            if (connected) CoachSettings.delete(app);
            CoachLink.providers = original;
            if (page != null) runOnMainSync(page::finish);
        }
        finish(code, result);
    }

    private void open(Intent intent) {
        page = startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitForIdleSync();
    }

    private View root() { return page.getWindow().getDecorView(); }

    private View tag(Object tag) throws Exception {
        return screen.await(() -> screen.ui(() -> {
            View view = root().findViewWithTag(tag);
            return view != null && view.isShown() && view.isEnabled() ? view : null;
        }), "available " + tag);
    }

    private TextView label(String text) throws Exception {
        return screen.await(() -> screen.ui(() -> find(root(), text, true)), text);
    }

    private TextView labelContaining(String text) throws Exception {
        return screen.await(() -> screen.ui(() -> find(root(), text, false)), text);
    }

    private static TextView find(View view, String text, boolean exact) {
        if (!view.isShown()) return null;
        if (view instanceof TextView label) {
            String value = label.getText().toString();
            if (exact ? value.equals(text) : value.contains(text)) return label;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView child = find(group.getChildAt(i), text, exact);
                if (child != null) return child;
            }
        }
        return null;
    }

    private void capture(String name, View anchor) throws Exception {
        screen.revealInScrollViewport(anchor);
        if (!capture) return;
        SystemClock.sleep(180);
        Bitmap image = getUiAutomation().takeScreenshot();
        try (FileOutputStream output = new FileOutputStream(new File(app.getCacheDir(), name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "screenshot " + name);
        } finally {
            image.recycle();
        }
    }
}
