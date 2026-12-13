package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.function.Predicate;

import static org.adaptivefit.mobile.CatalogScreenEvidence.check;
import static org.adaptivefit.mobile.CatalogScreenEvidence.named;

/** Synthetic API 36 installation only. Keep app data between the three restart phases. */
public final class SessionSetFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스", BENCH = "벤치 프레스";
    private final LocalDate today = LocalDate.now();
    private String phase;
    private CatalogScreenEvidence screen;
    private Context app;
    private WorkoutStore store;
    private Activity main;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase", "beforeRestart");
        screen = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        app = getTargetContext();
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try (WorkoutStore database = new WorkoutStore(app)) {
            store = database;
            boolean restart = phase.equals("afterRestart") || phase.equals("afterFinish");
            check(restart == app.getDatabasePath("workouts.db").exists(), "wrong fixture for " + phase);
            switch (phase) {
                case "beforeRestart" -> beforeRestart();
                case "afterRestart" -> afterRestart();
                case "afterFinish" -> afterFinish();
                case "switch" -> switchExercises();
                case "legacy" -> legacy();
                case "display" -> display();
                default -> throw new AssertionError("unknown phase " + phase);
            }
            result.putString("stream", "PASS session sets " + phase + screen.report());
            code = Activity.RESULT_OK;
        } catch (Throwable error) {
            result.putString("stream", "FAIL " + phase + " " + android.util.Log.getStackTraceString(error)
                    + screen.report());
        } finally {
            if (main != null) runOnMainSync(main::finish);
        }
        finish(code, result);
    }

    private static View find(View view, Predicate<View> match) {
        if (match.test(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), match);
                if (result != null) return result;
            }
        }
        return null;
    }

    private View root() { return main.getWindow().getDecorView(); }

    private TextView label(String value) throws Exception {
        return screen.ui(() -> (TextView) find(root(), view -> view instanceof TextView text
                && text.isShown() && value.contentEquals(text.getText())));
    }

    private void click(View view) throws Exception {
        check(screen.ui(() -> view != null && view.isShown() && view.isEnabled() && view.performClick()),
                "action unavailable " + view);
        waitForIdleSync();
    }

    private void focus(Activity page) throws Exception {
        waitForIdleSync();
        screen.await(() -> screen.ui(() -> page.hasWindowFocus() ? page : null), "activity focus");
    }

    private void open() throws Exception {
        main = startActivitySync(MainActivity.forRecording(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        focus(main);
        click(label(LEG));
    }

    private void choose(String exercise) throws Exception {
        click(label(app.getString(R.string.choose_exercise)));
        click(label(exercise));
    }

    private Activity launch(Class<? extends Activity> type, View action) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            click(action);
            Activity page = waitForMonitorWithTimeout(monitor, 5000);
            check(page != null, "missing screen " + type);
            focus(page);
            return page;
        } finally {
            removeMonitor(monitor);
        }
    }

    private void tabs() throws Exception {
        Activity home = launch(DashboardActivity.class, screen.ui(() -> main.findViewById(R.id.tab_home)));
        click(screen.ui(() -> home.findViewById(R.id.tab_workout)));
        focus(main);
        click(label(LEG));
    }

    private void save(int reps) throws Exception {
        View button = screen.await(() -> screen.ui(() -> {
            View view = root().findViewWithTag(reps);
            return view != null && view.isEnabled() ? view : null;
        }), "enabled reps " + reps);
        screen.revealInScrollViewport(button);
        screen.tap(button);
    }

    private void edit(String from, String to) throws Exception {
        click(label(app.getString(R.string.edit_weight, from)));
        runOnMainSync(() -> ((EditText) find(root(), EditText.class::isInstance)).setText(to));
        click(label(app.getString(R.string.editing_weight)));
    }

    private void card(String exercise, int sets, LocalDate date, String kg, int reps, int partial) throws Exception {
        String expected = sets > 0 ? app.getString(R.string.saved, sets) : "지난 운동 · " + FeedbackText.date(date);
        if (sets > 0) check(expected.replace("\u2060", "").equals("이번 운동 · 이 종목 " + sets + "세트 완료"),
                "current set label " + expected);
        String total = app.getString(R.string.result, kg, reps);
        check(screen.ui(() -> {
            SetRecordView row = (SetRecordView) find(root(), SetRecordView.class::isInstance);
            return row != null && row.getChildCount() == (partial == 0 ? 2 : 3)
                    && expected.contentEquals(((TextView) row.getChildAt(0)).getText())
                    && total.contentEquals(((TextView) row.getChildAt(1)).getText())
                    && (partial == 0 || app.getString(R.string.mixed, reps - partial, partial)
                            .contentEquals(((TextView) row.getChildAt(2)).getText()));
        }), "expected " + expected + " " + total);
        try (Cursor row = store.latest(exercise)) {
            check(row.moveToFirst() && kg.equals(row.getString(0)) && row.getInt(1) == reps
                    && row.getInt(2) == partial && row.getInt(3) == sets, "latest " + exercise);
        }
        screen.record(exercise + " " + expected + " " + total);
    }

    private void summary(String tag, int sets, int reps) throws Exception {
        Activity page = launch(FeedbackActivity.class, screen.ui(() -> root().findViewWithTag(tag)));
        String actual = screen.ui(() -> ((TextView) page.getWindow().getDecorView()
                .findViewWithTag("feedback_body")).getText().toString());
        check(actual.contains(app.getString(R.string.feedback_sets, sets, reps, 0)), "summary " + actual);
        screen.record(tag + " total sets=" + sets + " reps=" + reps);
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        focus(main);
    }

    private void daily(int sets) {
        DashboardAggregation.Snapshot data = new DashboardRepository(app)
                .read(DashboardDateRange.day(today, ZoneId.systemDefault()));
        check(data.sets().size() == sets && data.exercises().get(LEG).sets() == sets, "dashboard day");
        screen.record("dashboard day " + sets);
    }

    private void history() throws Exception {
        click(label(app.getString(R.string.history)));
        String current = "이번 운동\n" + app.getString(R.string.result, "95", 8);
        String past = "지난 운동 · " + FeedbackText.date(today) + "\n" + app.getString(R.string.result, "95", 7);
        var entries = screen.window(list -> named(list, current) != null && named(list, past) != null,
                "current and previous sets in history");
        screen.order("history", entries, named(entries, current), named(entries, past));
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        focus(main);
    }

    private void secondWorkout(boolean open) {
        daily(3);
        try (Cursor rows = store.getReadableDatabase().rawQuery(
                "SELECT s.ended_at, COUNT(*), SUM(a.reps) FROM workout_session s JOIN actual a "
                        + "ON s.id=a.session_id WHERE s.kind='weight' GROUP BY s.id ORDER BY s.id", null)) {
            check(rows.getCount() == 2 && rows.moveToFirst() && !rows.isNull(0)
                    && rows.getInt(1) == 2 && rows.getInt(2) == 14, "first workout");
            check(rows.moveToNext() && rows.isNull(0) == open && rows.getInt(1) == 1
                    && rows.getInt(2) == 8, "second workout");
        }
        check((store.openWeight() != 0) == open, "open weight");
        try (Cursor history = store.history(LEG)) {
            check(history.getCount() == 3 && history.moveToFirst() && history.getInt(4) == (open ? 1 : 0)
                    && history.moveToNext() && history.getInt(4) == 0 && history.moveToNext()
                    && "100".equals(history.getString(0)) && history.getInt(4) == 0, "history and scope");
        }
    }

    private void beforeRestart() throws Exception {
        store.configure(LEG, new BigDecimal("100"), 8);
        open();
        check(screen.ui(() -> find(root(), SetRecordView.class::isInstance) == null), "phantom set");
        save(7);
        card(LEG, 1, today, "100", 7, 0);
        edit("100", "95");
        save(7);
        card(LEG, 2, today, "95", 7, 0);
        summary("feedback_finish_weight", 2, 14);
        card(LEG, 0, today, "95", 7, 0);
        tabs();
        card(LEG, 0, today, "95", 7, 0);
        check(label(app.getString(R.string.edit_weight, "95")) != null, "last weight");
        save(8);
        card(LEG, 1, today, "95", 8, 0);
        history();
        secondWorkout(true);
        edit("95", "91");
        summary("feedback_period", 3, 22);
        card(LEG, 1, today, "95", 8, 0);
        check(label(app.getString(R.string.edit_weight, "91")) != null, "resume discarded draft");
    }

    private void afterRestart() throws Exception {
        open();
        card(LEG, 1, today, "95", 8, 0);
        tabs();
        card(LEG, 1, today, "95", 8, 0);
        secondWorkout(true);
        summary("feedback_finish_weight", 1, 8);
        card(LEG, 0, today, "95", 8, 0);
        secondWorkout(false);
        summary("feedback_period", 3, 22);
    }

    private void afterFinish() throws Exception {
        open();
        card(LEG, 0, today, "95", 8, 0);
        summary("feedback_latest_weight", 1, 8);
        summary("feedback_period", 3, 22);
        card(LEG, 0, today, "95", 8, 0);
        secondWorkout(false);
    }

    private void switchExercises() throws Exception {
        store.configure(LEG, new BigDecimal("95"), 8);
        store.configure(BENCH, new BigDecimal("40"), 8);
        store.record(BENCH, new BigDecimal("45"), 9, 0);
        store.finishWeight(store.openWeight());
        open();
        save(8);
        long id = store.openWeight();
        choose(BENCH);
        card(BENCH, 0, today, "45", 9, 0);
        save(7);
        card(BENCH, 1, today, "45", 7, 0);
        choose(LEG);
        card(LEG, 1, today, "95", 8, 0);
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_set BEFORE INSERT ON actual BEGIN SELECT RAISE(ABORT,'test'); END");
        try {
            save(7);
            check(label(app.getString(R.string.save_failed)) != null, "failed save not reported");
            card(LEG, 1, today, "95", 8, 0);
        } finally {
            db.execSQL("DROP TRIGGER reject_set");
        }
        save(7);
        card(LEG, 2, today, "95", 7, 0);
        check(id != 0 && id == store.openWeight(), "exercise change split workout");
        summary("feedback_finish_weight", 3, 22);
        card(LEG, 0, today, "95", 7, 0);
    }

    private void legacy() throws Exception {
        LocalDate past = today.minusDays(2);
        try (SQLiteDatabase db = app.openOrCreateDatabase("workouts.db", Context.MODE_PRIVATE, null)) {
            db.execSQL("CREATE TABLE exercise(name TEXT PRIMARY KEY, weight TEXT NOT NULL, goal INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE actual(id INTEGER PRIMARY KEY, exercise TEXT NOT NULL REFERENCES exercise(name), "
                    + "weight TEXT NOT NULL, reps INTEGER NOT NULL, partial INTEGER NOT NULL, recorded_at INTEGER NOT NULL)");
            db.execSQL("INSERT INTO exercise VALUES(?,'100',8)", new Object[]{LEG});
            db.execSQL("INSERT INTO actual VALUES(91,?,'95',7,2,?)",
                    new Object[]{LEG, past.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()});
            db.setVersion(1);
        }
        open();
        card(LEG, 0, past, "95", 7, 2);
        try (Cursor rows = store.history(LEG)) {
            check(rows.moveToFirst() && rows.getInt(4) == 0 && store.read((db, version) -> version) == 1,
                    "reading old history must not migrate it");
        }
        save(8);
        card(LEG, 1, today, "95", 8, 0);
        daily(1);
        try (Cursor row = store.getReadableDatabase().rawQuery("SELECT session_id, partial FROM actual WHERE id=91", null);
             Cursor history = store.history(LEG)) {
            check(row.moveToFirst() && row.isNull(0) && row.getInt(1) == 2, "legacy row changed");
            check(history.getCount() == 2 && history.moveToLast() && history.getInt(4) == 0,
                    "legacy missing from history");
        }
        summary("feedback_finish_weight", 1, 8);
    }

    private void display() throws Exception {
        store.configure(LEG, new BigDecimal("100"), 8);
        store.record(LEG, new BigDecimal("95"), 7, 0);
        store.finishWeight(store.openWeight());
        open();
        card(LEG, 0, today, "95", 7, 0);
        capture("past", "지난 운동 · " + FeedbackText.date(today), "95", 7);
        save(8);
        card(LEG, 1, today, "95", 8, 0);
        capture("current", app.getString(R.string.saved, 1), "95", 8);
        daily(2);
    }

    private void capture(String name, String title, String kg, int reps) throws Exception {
        String total = app.getString(R.string.result, kg, reps);
        View row = screen.ui(() -> find(root(), SetRecordView.class::isInstance));
        screen.revealInScrollViewport(row);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            check(screen.ui(row::isScreenReaderFocusable), "set card must be a screen reader stop");
        }
        TextView status = label(title);
        if (name.equals("current")) {
            for (String word : new String[]{"종목", title.substring(title.indexOf('1'), title.indexOf('트') + 1)}) {
                int start = title.indexOf(word);
                check(screen.ui(() -> status.getLayout().getLineForOffset(start)
                        == status.getLayout().getLineForOffset(start + word.length() - 1)), "split word " + word);
            }
        }
        var nodes = screen.window(list -> named(list, title) != null && named(list, total) != null, title);
        screen.order(name, nodes, named(nodes, title), named(nodes, total));
        SystemClock.sleep(250);
        Bitmap image = getUiAutomation().takeScreenshot();
        try (FileOutputStream out = new FileOutputStream(new File(app.getCacheDir(), name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out), "screenshot");
        } finally {
            image.recycle();
        }
    }
}
