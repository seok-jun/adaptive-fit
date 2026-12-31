package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.database.DatabaseUtils;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static org.adaptivefit.mobile.CatalogScreenEvidence.bounds;
import static org.adaptivefit.mobile.CatalogScreenEvidence.check;

/** Use an empty synthetic device for the full or display run. Keep display data for afterRestart. */
public final class HomeWorkoutFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스";
    private CatalogScreenEvidence screen;
    private String phase;
    private WorkoutStore store;
    private DashboardActivity home;
    private Activity main;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        screen = new CatalogScreenEvidence(this, args);
        phase = args.getString("phase", "full");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        var beforeClock = DashboardActivity.clock;
        var beforeCheck = DashboardActivity.cardCheck;
        try (WorkoutStore db = new WorkoutStore(getTargetContext())) {
            store = db;
            home = DashboardHomeFlowTest.launch(this);
            focus(home);
            if ("afterRestart".equals(phase)) {
                verifyRestart();
            } else if ("corrections".equals(phase)) {
                firstSet();
                corrections();
            } else {
                firstSet();
                String key = both();
                if ("full".equals(phase)) {
                    unavailable(key);
                    DashboardActivity.cardCheck = beforeCheck;
                    completed(key);
                }
            }
            status = Activity.RESULT_OK;
            result.putString("stream", "PASS home " + phase + screen.report());
        } catch (Throwable failure) {
            screen.captureFailure("home-workout", failure);
            result.putString("stream", "FAIL home " + phase + screen.report());
        } finally {
            DashboardActivity.clock = beforeClock;
            DashboardActivity.cardCheck = beforeCheck;
            if (main != null) runOnMainSync(main::finish);
            if (home != null) runOnMainSync(home::finish);
        }
        finish(status, result);
    }

    private void firstSet() throws Exception {
        TextView first = label(home, "첫 운동 기록하기");
        label(home, "운동 목적 설정 (선택)");
        capture("first", first);
        TextView week = label(home, home.getString(R.string.home_volume));
        screen.ui(() -> {
            View volume = home.findViewById(R.id.home_volume);
            View energy = (View) home.getWindow().getDecorView().findViewWithTag("fold:energy").getParent();
            check(volume.getBottom() <= energy.getTop(), "weekly records precede energy guidance");
            var config = home.getResources().getConfiguration();
            if (config.fontScale <= 1f && config.screenWidthDp >= 360 && config.screenHeightDp >= 560) {
                check(week.getHeight() > 0 && bounds(week).height() == week.getHeight(), "week visible at launch");
            }
            return null;
        });
        TextView date = label(home, LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", Locale.KOREAN)));
        check(screen.ui(() -> date.getLineCount() == 1), "date fits on one line");
        if ("full".equals(phase)) {
            launch(BodyProfileActivity.class, home.findViewById(R.id.home_goal));
            back(home);
            first = label(home, "첫 운동 기록하기");
        }
        main = launch(MainActivity.class, first);
        tap(tag(main, "exercise:" + LEG));
        for (int id : new int[]{R.string.initial_weight, R.string.goal}) {
            TextView title = label(main, main.getString(id));
            runOnMainSync(() -> ((EditText) main.findViewById(title.getLabelFor())).setText(
                    id == R.string.initial_weight ? "100" : "8"));
        }
        tap(label(main, main.getString(R.string.start_sets)));
        tap(tag(main, 7));
        onlySet();
        returnHome();
        TextView last = label(home, home.getString(R.string.home_last_set, home.getString(R.string.result, "100", 7)));
        TextView next = label(home, home.getString(R.string.home_next_set, home.getString(R.string.result, "100", 8)));
        TextView weight = label(home, LEG + " 이어하기");
        capture("saved", weight);
        check(screen.ui(() -> last.getLineCount() == 1 && next.getLineCount() == 1), "each set fits on one line");
        tap(weight);
        focus(main);
        tap(label(main, main.getString(R.string.edit_weight, "100")));
        TextView editor = label(main, main.getString(R.string.weight));
        runOnMainSync(() -> ((EditText) main.findViewById(editor.getLabelFor())).setText("92.5"));
        onlySet();
        screen.record("two taps to exercise, 100 kg x 7 vs 8 planned, same editor");
    }

    private void corrections() throws Exception {
        EditText weight = (EditText) label(main, "92.5");
        runOnMainSync(() -> weight.setText("95"));
        tap(tag(main, 7));
        label(main, main.getString(R.string.edit_weight, "95"));
        check(DatabaseUtils.queryNumEntries(store.getReadableDatabase(), "actual") == 2, "second set");
        tap(tag(main, "set_undo"));
        onlySet();
        returnHome();
        resumeAndSave("undo", "100", 7, 8);
        try (var row = store.latest(LEG)) {
            check(row.moveToFirst() && store.edit(WorkoutStore.SavedSet.from(row),
                    new java.math.BigDecimal("90"), 8, 0), "correct last set");
        }
        returnHome();
        resumeAndSave("corrected", "90", 8, 7);
        check(DatabaseUtils.queryNumEntries(store.getReadableDatabase(), "actual") == 3, "extra save");
        new DailyGoals(store).save(LEG, LocalDate.now(),
                new DailyCoach.Target(new java.math.BigDecimal("80"), 6, 3, 0));
        returnHome();
        label(home, home.getString(R.string.home_next_set, home.getString(R.string.result, "80", 6)));
        tap(tag(home, "home_weight"));
        focus(main);
        label(main, main.getString(R.string.edit_weight, "80"));
        tag(main, 6);
        screen.record("undo and correction: last 100/90, next and saved 95, new target 80 x 6");
    }

    private void resumeAndSave(String stage, String last, int reps, int next) throws Exception {
        label(home, home.getString(R.string.home_last_set, home.getString(R.string.result, last, reps)));
        TextView resume = label(home, LEG + " 이어하기");
        capture(stage, resume);
        label(home, home.getString(R.string.home_next_set, home.getString(R.string.result, "95", 8)));
        tap(resume);
        focus(main);
        label(main, main.getString(R.string.edit_weight, "95"));
        tap(tag(main, next));
        try (var row = store.latest(LEG)) {
            check(row.moveToFirst() && "95".equals(row.getString(0)) && row.getInt(1) == next, stage);
        }
    }

    private String both() throws Exception {
        String key = store.newCardio();
        store.selectCardioType(key, 1);
        store.editCardio(key, "20");
        returnHome();
        label(home, home.getString(R.string.home_edit_set, home.getString(R.string.result, "92.5", 8)));
        TextView weight = label(home, LEG + " 이어하기");
        TextView cardio = label(home, "러닝 20분 이어하기");
        check(screen.ui(() -> bounds(weight).top < bounds(cardio).top
                && bounds(cardio).height() == cardio.getHeight()
                && weight.getLineCount() == 1), "both visible, weight then cardio");
        capture("both", weight);
        verifyCardio(key);
        tap(tag(home, "home_weight"));
        focus(main);
        check(label(main, "92.5") instanceof EditText, "same weight draft");
        returnHome();
        tag(home, "home_weight");
        tag(home, "home_cardio");
        onlySet();
        check("20".equals(store.cardioInput(key).minutes()), "cardio changed");
        screen.record("one tap each, 92.5 preserved, running 20, one set");
        return key;
    }

    private void verifyCardio(String key) throws Exception {
        Activity cardio = launch(FeedbackActivity.class, tag(home, "home_cardio"));
        check(key.equals(cardio.getIntent().getStringExtra("key")), "draft key");
        TextView minutes = (TextView) tag(cardio, "feedback_minutes");
        Spinner type = (Spinner) tag(cardio, "feedback_cardio_type");
        check(screen.ui(() -> "20".contentEquals(minutes.getText()) && type.getSelectedItemPosition() == 1),
                "running 20 restored");
        back(home);
    }

    private void unavailable(String key) throws Exception {
        View previous = tag(home, "home_weight");
        store.setExerciseHidden(LEG, true);
        tap(previous);
        label(home, home.getString(R.string.home_hidden));
        check(absent("home_weight"), "hidden exercise opened");
        verifyCardio(key);
        label(home, home.getString(R.string.home_hidden));
        tap(home.findViewById(R.id.home_record));
        focus(main);
        label(main, main.getString(R.string.catalog_resume_set, LEG));
        tag(main, "exercise:벤치 프레스");
        store.setExerciseHidden(LEG, false);
        var db = store.getWritableDatabase();
        db.execSQL("ALTER TABLE receipt RENAME TO broken_receipt");
        try {
            returnHome();
            tag(home, "home_workout_retry");
            check(absent("home_weight") && absent("home_cardio"), "stale actions on failure");
            tap(home.findViewById(R.id.home_record));
            focus(main);
            tag(main, "exercise:벤치 프레스");
        } finally {
            db.execSQL("ALTER TABLE broken_receipt RENAME TO receipt");
        }
        DashboardActivity.cardCheck = card -> { if (card == R.id.home_volume) throw new IllegalStateException(); };
        returnHome();
        label(home, home.getString(R.string.home_card_error));
        tag(home, "home_weight");
        tap(home.findViewById(R.id.home_record));
        focus(main);
        tag(main, "exercise:벤치 프레스");
        returnHome();
        tap(tag(home, "home_weight"));
        focus(main);
        check(label(main, "92.5") instanceof EditText, "draft lost on chooser route");
        onlySet();
        screen.record("hidden at click, manual choice on read and chart failures, tab draft preserved");
    }

    private void completed(String key) throws Exception {
        Activity receipt = launch(FeedbackActivity.class, tag(main, "feedback_finish_weight"));
        tap(tag(receipt, "finish_home"));
        focus(home);
        tag(home, "home_cardio");
        check(absent("home_weight"), "closed session offered");
        Activity cardio = launch(FeedbackActivity.class, tag(home, "home_cardio"));
        tap(tag(cardio, "feedback_finish_cardio"));
        tap(tag(cardio, "finish_home"));
        focus(home);
        TextView today = label(home, "오늘 기록 보기");
        label(home, "웨이트 1세트 · 유산소 20분");
        label(home, "새 운동");
        capture("done", today);
        check(absent("home_weight") && absent("home_cardio") && store.openWeight() == 0
                && store.cardioInput(key).receipt() > 0, "completed state");
        Activity day = launch(FeedbackActivity.class, today);
        check(LocalDate.now().toString().equals(day.getIntent().getStringExtra("day")), "wrong day");
        tag(day, "feedback_date");
        back(home);
        tap(label(home, "새 운동"));
        focus(main);
        tag(main, "exercise:" + LEG);
        returnHome();
        label(home, "오늘 기록 보기");
        check(absent("home_weight"), "closed edit reappeared after opening chooser");
        DashboardActivity.clock = () -> ZonedDateTime.now().plusDays(1);
        runOnMainSync(home::refresh);
        label(home, "운동 시작하기");
        check(absent("home_today"), "yesterday summary");
        tap(home.findViewById(R.id.home_record));
        focus(main);
        tag(main, "exercise:" + LEG);
        check(store.openWeight() == 0, "choosing created session");
        onlySet();
        screen.record("closed, daily summary, midnight, new workout without auto save");
    }

    private void verifyRestart() throws Exception {
        String key = WorkoutTabStatus.read(getTargetContext()).draft().key();
        verifyCardio(key);
        label(home, home.getString(R.string.home_next_set, home.getString(R.string.result, "100", 8)));
        main = launch(MainActivity.class, tag(home, "home_weight"));
        label(main, LEG);
        tag(main, 8);
        onlySet();
        screen.record("fresh process resumed both saved targets");
    }

    private void onlySet() {
        var db = store.getReadableDatabase();
        check(DatabaseUtils.queryNumEntries(db, "actual") == 1 && DatabaseUtils.queryNumEntries(db, "actual",
                "exercise=? AND weight='100' AND reps=7", new String[]{LEG}) == 1, "expected only 100 kg x 7");
    }

    private void returnHome() throws Exception {
        screen.tap(main.findViewById(R.id.tab_home));
        focus(home);
    }

    private void capture(String name, TextView primary) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(450);
        Bitmap image = getUiAutomation().takeScreenshot();
        try (var out = new FileOutputStream(new File(getTargetContext().getCacheDir(), "home-" + name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out), name);
            var box = screen.ui(() -> bounds(primary));
            check(!box.isEmpty() && box.height() == primary.getHeight()
                    && box.height() >= Foundation.size(home, R.dimen.touch)
                    && image.getPixel(box.left + 10, box.centerY()) == home.getColor(R.color.active)
                    && screen.ui(primary::getCurrentTextColor) == home.getColor(R.color.on_active),
                    "visible primary action and contrast " + name);
        } finally {
            image.recycle();
        }
    }

    private void back(Activity page) throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        focus(page);
    }

    private void focus(Activity page) throws Exception {
        screen.await(() -> screen.ui(() -> page.hasWindowFocus() ? page : null), "focus " + page);
        waitForIdleSync();
    }

    private void tap(View view) throws Exception {
        screen.revealInScrollViewport(view);
        screen.tap(view);
    }

    private Activity launch(Class<? extends Activity> type, View view) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            tap(view);
            Activity page = waitForMonitorWithTimeout(monitor, 5000);
            check(page != null, "missing " + type);
            focus(page);
            return page;
        } finally {
            removeMonitor(monitor);
        }
    }

    private boolean absent(String tag) throws Exception {
        return screen.ui(() -> home.getWindow().getDecorView().findViewWithTag(tag) == null);
    }

    private View tag(Activity page, Object tag) throws Exception {
        return screen.await(() -> screen.ui(() -> page.getWindow().getDecorView().findViewWithTag(tag)), "tag " + tag);
    }

    private TextView label(Activity page, String value) throws Exception {
        return screen.await(() -> screen.ui(() -> find(page.getWindow().getDecorView(), value)), value);
    }

    private TextView find(View view, String value) {
        if (view instanceof TextView text && value.contentEquals(text.getText()) && text.isShown()) return text;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView child = find(group.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }
}
