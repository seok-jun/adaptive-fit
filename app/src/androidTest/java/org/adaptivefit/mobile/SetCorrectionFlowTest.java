package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.adaptivefit.mobile.CatalogScreenEvidence.check;
import static org.adaptivefit.mobile.CatalogScreenEvidence.named;

/** API 36 synthetic installation. Keep data only between beforeRestart and afterRestart. */
public final class SetCorrectionFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스", BENCH = "벤치 프레스";
    private static final BigDecimal KG = new BigDecimal("100");
    private static final DailyCoach.Target GOAL = new DailyCoach.Target(new BigDecimal("95"), 8, 2, 0);
    private final ZoneId zone = ZoneId.systemDefault();
    private final LocalDate today = LocalDate.now(zone);
    private final long stamp = today.atStartOfDay(zone).toInstant().toEpochMilli();
    private String phase;
    private Context app;
    private WorkoutStore store;
    private DailyGoals goals;
    private FeedbackRepository feedback;
    private Activity main;
    private CatalogScreenEvidence screen;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase", "beforeRestart");
        screen = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        app = getTargetContext();
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        AtomicInteger calls = new AtomicInteger();
        CoachHttp.connector = url -> {
            calls.incrementAndGet();
            return new FakeHttp.Exchange(url, ignored -> FakeHttp.Answer.status(503, "{}"), null);
        };
        try (WorkoutStore database = new WorkoutStore(app); CoachingStore coaching = new CoachingStore(app)) {
            store = database;
            feedback = new FeedbackRepository(database, coaching);
            goals = new DailyGoals(database);
            check(phase.equals("afterRestart") == app.getDatabasePath("workouts.db").exists(), "wrong fixture");
            switch (phase) {
                case "beforeRestart" -> beforeRestart();
                case "afterRestart" -> afterRestart();
                case "conflicts" -> conflicts();
                case "legacy" -> legacy();
                case "display" -> display();
                default -> throw new AssertionError("unknown phase " + phase);
            }
            check(calls.get() == 0, "correction triggered a coaching request");
            status = Activity.RESULT_OK;
            result.putString("stream", "PASS set correction " + phase + " HTTP=0" + screen.report());
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + phase + " " + android.util.Log.getStackTraceString(failure)
                    + screen.report());
        } finally {
            if (main != null) runOnMainSync(main::finish);
            CoachHttp.connector = original;
        }
        finish(status, result);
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

    private static Predicate<View> text(String value) {
        return v -> v instanceof TextView t && t.isShown() && value.contentEquals(t.getText());
    }

    private View dialog(Predicate<View> match, String description) throws Exception {
        return screen.await(() -> screen.ui(() -> {
            for (View view : WindowInspector.getGlobalWindowViews()) {
                if (view != root() && view.hasWindowFocus()) return find(view, match);
            }
            return null;
        }), description);
    }

    private View tagged(Object tag) throws Exception { return screen.ui(() -> root().findViewWithTag(tag)); }

    private View label(int resource, Object... args) throws Exception {
        return screen.ui(() -> find(root(), text(app.getString(resource, args))));
    }

    private void click(View view) throws Exception {
        check(screen.ui(() -> view != null && view.isShown() && view.isEnabled() && view.performClick()),
                "action unavailable " + view);
        waitForIdleSync();
    }

    private void open() throws Exception {
        main = startActivitySync(MainActivity.forRecording(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        screen.await(() -> screen.ui(() -> main.hasWindowFocus() ? main : null), "exercise picker");
        click(screen.ui(() -> find(root(), text(LEG))));
    }

    private void reenter() throws Exception {
        click(label(R.string.choose_exercise));
        click(screen.ui(() -> find(root(), text(LEG))));
    }

    private void weight(String from, String to) throws Exception {
        click(label(R.string.edit_weight, from));
        runOnMainSync(() -> ((EditText) find(root(), EditText.class::isInstance)).setText(to));
        click(label(R.string.editing_weight));
    }

    private void save(int reps) throws Exception {
        View button = screen.await(() -> screen.ui(() -> {
            View item = root().findViewWithTag(reps);
            return item != null && item.isEnabled() ? item : null;
        }), "ready for " + reps);
        screen.revealInScrollViewport(button);
        screen.tap(button);
    }

    private String editName(long id) {
        return app.getString(R.string.set_edit_target, app.getString(R.string.set_number, LEG, id));
    }

    private View editAction(long id) throws Exception {
        String name = editName(id);
        return dialog(v -> name.equals(v.getContentDescription()), name);
    }

    private EditText field(int name) throws Exception {
        TextView label = (TextView) dialog(text(app.getString(name)), "editor label " + app.getString(name));
        return screen.ui(() -> label.getRootView().findViewById(label.getLabelFor()));
    }

    private View confirm() throws Exception { return dialog(v -> v.getId() == android.R.id.button1, "save"); }

    private void fields(String kg, String actual, String segment) throws Exception {
        EditText weight = field(R.string.set_edit_weight);
        EditText reps = field(R.string.set_edit_reps);
        EditText partial = field(R.string.set_edit_partial);
        runOnMainSync(() -> {
            weight.setText(kg);
            reps.setText(actual);
            partial.setText(segment);
        });
    }

    private WorkoutStore.SavedSet row(String exercise, int position) {
        try (Cursor rows = store.history(exercise)) {
            check(rows.moveToPosition(position), "missing set " + position);
            return WorkoutStore.SavedSet.from(rows);
        }
    }

    private void count(int count) {
        try (Cursor rows = store.history(LEG)) { check(rows.getCount() == count, "expected " + count + " sets"); }
    }

    private void beforeRestart() throws Exception {
        store.configure(LEG, KG, 8);
        goals.save(LEG, today, GOAL);
        open();
        weight("95", "100");
        // Undo in the same main-loop turn, before SetInputView's completion callback runs.
        runOnMainSync(() -> {
            View seven = root().findViewWithTag(7);
            check(seven.performClick(), "one-tap save");
            View undo = root().findViewWithTag("set_undo");
            check(undo != null && undo.performClick(), "immediate undo");
            undo.performClick();
        });
        waitForIdleSync();
        count(0);
        check(store.openWeight() == 0 && store.latestReceipt("weight") == 0
                && tagged("feedback_finish_weight") == null, "empty workout");
        check(label(R.string.edit_weight, "100") != null && screen.ui(() -> root().findViewWithTag(8).isEnabled()),
                "undo did not restore immediate input at performed weight");
        save(8);
        count(1);
        check(row(LEG, 0).id() == 2 && store.openWeight() == 2, "reused deleted key");
        totals(1, 8, 0, 800);
        check(GOAL.equals(goals.target(LEG, today)), "changed daily target");
        weight("95", "100");
        save(8);
        check(row(LEG, 0).weight().equals("100") && row(LEG, 1).weight().equals("100"), "duplicate fixture");
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("UPDATE actual SET recorded_at=?", new Object[]{stamp});
        long session = store.finishWeight(store.openWeight());
        reenter();
        check(tagged("set_undo") == null && session == 2, "closed workout undo");
        click(label(R.string.history));
        editAction(3);
        click(editAction(2));
        fields("90.5", "10", "11");
        click(confirm());
        EditText partial = field(R.string.set_edit_partial);
        check(screen.ui(() -> app.getString(R.string.set_partial_error, 10).contentEquals(partial.getError())),
                "explanation missing");
        check(row(LEG, 1).reps() == 8, "invalid edit was stored");
        runOnMainSync(() -> partial.setText("2"));
        db.execSQL("CREATE TRIGGER reject_edit BEFORE UPDATE ON actual BEGIN SELECT RAISE(ABORT,'test'); END");
        try {
            click(confirm());
            dialog(text(app.getString(R.string.set_edit_failed)), "retry message");
            check(row(LEG, 1).reps() == 8 && row(LEG, 1).revision() == 1, "failed edit leaked");
        } finally {
            db.execSQL("DROP TRIGGER reject_edit");
        }
        View save = confirm();
        click(save);
        runOnMainSync(save::performClick);
        dialog(text(app.getString(R.string.past_workout, FeedbackText.date(today)) + "\n" + app.getString(R.string.result, "90.5", 10)
                + "\n" + app.getString(R.string.mixed, 8, 2)), "refreshed history");
        click(confirm());
        corrected(2);
        citations();
    }

    private void totals(int sets, int full, int partial, int volume) {
        for (FeedbackRepository.Unit unit : List.of(FeedbackRepository.Unit.DAY, FeedbackRepository.Unit.WEEK)) {
            var actual = feedback.period(today, unit).current().exercises().get(LEG);
            check(actual.sets() == sets && actual.full() == full && actual.partial() == partial
                    && actual.volume().compareTo(BigDecimal.valueOf(volume)) == 0, "period " + unit);
        }
        var week = DashboardDateRange.week(today, zone);
        var dashboard = new DashboardRepository(app).read(DashboardDateRange.day(today, zone));
        for (var data : List.of(dashboard, DashboardHomeWorkouts.read(app, week).aggregation())) {
            var total = data.exercises().get(LEG);
            check(total.sets() == sets && total.volume().compareTo(BigDecimal.valueOf(volume)) == 0
                    && total.partialSets() == (partial > 0 ? 1 : 0), "dashboard totals");
        }
        var exercise = new ExerciseRecordsRepository(app, new GoalAchievementRecords()).read(today, zone).exercise(LEG);
        check(exercise.points.size() == sets && exercise.key.fourWeeks().compareTo(BigDecimal.valueOf(volume)) == 0
                && exercise.progress.week().met() == 1 && exercise.progress.week().planned() == 2,
                "exercise volume or matched sets");
        screen.record("day/week/home/report " + sets + " sets " + full + "+" + partial + " volume=" + volume);
    }

    private void corrected(long revision) {
        count(2);
        var newer = row(LEG, 0);
        var older = row(LEG, 1);
        check(newer.id() == 3 && newer.weight().equals("100") && newer.reps() == 8 && newer.partial() == 0
                && older.id() == 2 && older.weight().equals("90.5") && older.reps() == 10 && older.partial() == 2,
                "wrong duplicate changed");
        check(newer.recordedAt() == stamp && older.recordedAt() == stamp && newer.session() == 2 && older.session() == 2
                && older.revision() == revision && !older.current() && !newer.current(), "lost original scope");
        check(GOAL.equals(goals.target(LEG, today)) && store.latestReceipt("weight") == 2, "changed goal or receipt");
        var receipt = feedback.receipt(2).current().exercises().get(LEG);
        check(receipt.sets() == 2 && receipt.full() == 16 && receipt.partial() == 2
                && receipt.volume().compareTo(new BigDecimal("1705")) == 0, "receipt");
        totals(2, 16, 2, 1705);
    }

    private DailyGoals.Snapshot snapshot() {
        return goals.snapshot(BENCH, "오늘 운동", "유지", today, zone);
    }

    private void citations() throws Exception {
        CoachSettings.save(app, CoachModels.Vendor.ANTHROPIC, "claude-synthetic-coach-card", null,
                List.of("low", "medium", "high", "max"), true, "synthetic-correction-fixture");
        store.configure(BENCH, KG, 8);
        long first = store.record(BENCH, KG, 7, 0);
        long last = store.record(BENCH, KG, 7, 0);
        var request = snapshot().request();
        check(store.undo(row(BENCH, 0)) && row(BENCH, 0).id() == first, "cancelled sibling");
        // The answer arrives after deletion. Keep its original data, never reassign the citation.
        var reply = new DailyCoach.Response(request.id(), "합성 코칭", List.of("set:" + first,
                "set:" + last, DailyGoals.totalRef(BENCH, today)), GOAL);
        check(goals.saveFirst(request, reply), "late response");
        check(store.edit(row(BENCH, 0), KG, 9, 1), "edit cited point");
        check(CoachCardData.read(app, today, zone).latest().ids().equals(List.of(first)), "removed point highlighted");
    }

    private void afterRestart() throws Exception {
        corrected(4); // Two more corrections in the coaching fixture.
        var before = goals.saved(BENCH, today);
        long revision = snapshot().revision();
        check(before.target().equals(GOAL) && before.citations().size() == 3
                && before.citations().stream().anyMatch(s -> s.contains("2세트") && s.contains("14회")),
                "historic citations");
        long replacement = store.record(BENCH, KG, 8, 0);
        check(replacement == 6 && goals.saved(BENCH, today).equals(before) && snapshot().revision() == revision,
                "deleted highest id reused or saved coaching changed");
        check(CoachCardData.read(app, today, zone).latest().ids().equals(List.of(4L)), "citation retargeted");
        var evidence = snapshot().request().evidence();
        check(evidence.stream().anyMatch(e -> e.ref().equals("set:4") && e.text().contains("9회"))
                && evidence.stream().noneMatch(e -> e.ref().equals("set:5"))
                && evidence.stream().anyMatch(e -> e.ref().equals("set:6")), "future request used stale evidence");
        var previous = feedback.receipt(store.finishWeight(store.openWeight())).previous().exercises().get(LEG);
        check(previous.volume().compareTo(new BigDecimal("1705")) == 0, "prior workout comparison");
        open();
        click(label(R.string.history));
        editAction(2);
        editAction(3);
        screen.record("restart preserved ids, timestamps, scopes, goal, late citations and prior summary");
    }

    private void conflicts() throws Exception {
        store.configure(LEG, KG, 8);
        store.configure(BENCH, KG, 8);
        goals.save(LEG, today, GOAL);
        SQLiteDatabase db = store.getWritableDatabase();
        open();
        // A second, identical row is present by the time MainActivity refreshes the saved card.
        db.execSQL("CREATE TRIGGER sibling AFTER INSERT ON actual WHEN NEW.id=1 BEGIN "
                + "INSERT INTO actual(exercise,weight,reps,partial,recorded_at,session_id) "
                + "VALUES(NEW.exercise,NEW.weight,NEW.reps,NEW.partial,NEW.recorded_at,NEW.session_id); END");
        try {
            save(7);
            count(2);
            check(tagged("set_undo") == null, "newest id was not this tap's id");
        } finally {
            db.execSQL("DROP TRIGGER sibling");
        }
        check(!store.undo(row(LEG, 1)), "older sibling removed");
        reenter();
        weight("95", "102");
        View toggle = screen.ui(() -> find(root(), Switch.class::isInstance));
        screen.revealInScrollViewport(toggle);
        screen.tap(toggle);
        runOnMainSync(() -> ((Spinner) find(root(), Spinner.class::isInstance)).setSelection(1));
        View undo = tagged("set_undo");
        click(undo);
        runOnMainSync(() -> {
            undo.performClick();
            callActivityOnPause(main);
            callActivityOnResume(main);
        });
        waitForIdleSync();
        count(1);
        check(tagged("set_undo") == null, "refresh rearmed undo for previous row");
        check(label(R.string.edit_weight, "102") != null && screen.ui(() ->
                ((Switch) find(root(), Switch.class::isInstance)).isChecked()
                && ((Spinner) find(root(), Spinner.class::isInstance)).getSelectedItemPosition() == 1),
                "draft lost");
        save(8);
        check(row(LEG, 0).weight().equals("102") && row(LEG, 0).partial() == 2, "draft values changed");
        click(tagged("set_undo"));
        reenter();
        long oldSession = store.openWeight();
        var old = row(LEG, 0);
        db.execSQL("CREATE TRIGGER reject_empty BEFORE DELETE ON workout_session BEGIN SELECT RAISE(ABORT,'test'); END");
        try {
            click(tagged("set_undo"));
            check(old.equals(row(LEG, 0)) && store.openWeight() == oldSession, "failed cleanup lost set");
        } finally {
            db.execSQL("DROP TRIGGER reject_empty");
        }
        click(tagged("set_undo"));
        check(store.openWeight() == 0 && !store.undo(old), "retry failed");
        save(8);
        try {
            store.finishWeight(oldSession);
            throw new AssertionError("stale finish closed a new workout");
        } catch (IllegalStateException expected) {
            check(store.openWeight() > oldSession, "new session vanished");
        }
        var pending = row(LEG, 0);
        store.finishWeight(store.openWeight());
        check(!store.undo(pending) && !store.edit(pending, KG, 5, 0), "obsolete request after finish");
        var closed = row(LEG, 0);
        check(!store.undo(closed) && store.edit(closed, KG, 10, 2)
                && store.edit(row(LEG, 0), new BigDecimal(closed.weight()), closed.reps(), closed.partial())
                && !store.edit(closed, KG, 5, 0), "stale edit after reversal");
        store.record(BENCH, KG, 7, 0);
        store.record(LEG, KG, 7, 0);
        long mixed = store.openWeight();
        check(store.undo(row(LEG, 0)) && store.openWeight() == mixed && row(BENCH, 0).current(),
                "removed another exercise");
        check(GOAL.equals(goals.target(LEG, today)), "changed goal");
        screen.record("duplicate id, draft, refresh, rollback, stale finish/edit and sibling exercise verified");
    }

    private void legacy() throws Exception {
        try (SQLiteDatabase db = app.openOrCreateDatabase("workouts.db", Context.MODE_PRIVATE, null)) {
            db.execSQL("CREATE TABLE exercise(name TEXT PRIMARY KEY, weight TEXT NOT NULL, goal INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE actual(id INTEGER PRIMARY KEY, exercise TEXT NOT NULL REFERENCES exercise(name), "
                    + "weight TEXT NOT NULL, reps INTEGER NOT NULL, partial INTEGER NOT NULL, recorded_at INTEGER NOT NULL)");
            db.execSQL("INSERT INTO exercise VALUES(?,'100',8)", new Object[]{LEG});
            for (int i : new int[]{41, 42}) {
                db.execSQL("INSERT INTO actual VALUES(?,?,'100',7,1,?)", new Object[]{i, LEG, stamp});
            }
            db.setVersion(1);
        }
        open();
        check(tagged("set_undo") == null, "legacy undo");
        click(label(R.string.history));
        editAction(42);
        click(editAction(41));
        fields("95", "9", "3");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        screen.await(() -> screen.ui(() -> main.hasWindowFocus() ? main : null), "back without writing");
        check(store.read((db, version) -> version) == 1 && row(LEG, 1).reps() == 7, "read migrated legacy data");
        click(label(R.string.history));
        click(editAction(41));
        fields("95", "9", "3");
        click(confirm());
        editAction(41);
        click(confirm());
        var edited = row(LEG, 1);
        var sibling = row(LEG, 0);
        check(store.read((db, version) -> version) == 6 && edited.session() == null && sibling.session() == null
                && edited.id() == 41 && edited.recordedAt() == stamp && edited.reps() == 9 && edited.partial() == 3
                && sibling.id() == 42 && sibling.reps() == 7 && sibling.partial() == 1 && !store.undo(edited),
                "legacy identity lost");
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("UPDATE set_correction SET revision=?", new Object[]{Long.MAX_VALUE});
        try {
            store.edit(row(LEG, 1), KG, 1, 0);
            throw new AssertionError("revision wrapped");
        } catch (SQLiteException expected) {
            check(row(LEG, 1).reps() == 9, "overflow leaked edit");
        }
        db.execSQL("DELETE FROM set_correction");
        try {
            store.record(LEG, KG, 8, 0);
            throw new AssertionError("corrupt metadata silently reset");
        } catch (SQLiteException expected) {
            check(store.openWeight() == 0, "corruption left empty session");
        }
        screen.record("v1 read, v6 edit, NULL session, revision rollback and metadata loss verified");
    }

    private void display() throws Exception {
        store.configure(LEG, KG, 8);
        open();
        save(7);
        View undo = tagged("set_undo");
        screen.revealInScrollViewport(undo);
        screen.revealInScrollViewport(screen.ui(() -> find(root(), SetRecordView.class::isInstance)));
        String title = app.getString(R.string.saved, 1);
        String target = app.getString(R.string.set_undo_target, LEG, app.getString(R.string.result, "100", 7));
        var nodes = screen.window(list -> named(list, title) != null && named(list, target) != null, "undo");
        screen.order("undo", nodes, named(nodes, title), named(nodes, target));
        capture("set-undo");
        screen.tap(undo);
        count(0);
        save(8);
        click(label(R.string.history));
        View edit = editAction(2);
        screen.window(list -> named(list, editName(2)) != null, "named edit");
        capture("set-history");
        click(edit);
        EditText weight = field(R.string.set_edit_weight);
        EditText actual = field(R.string.set_edit_reps);
        EditText segment = field(R.string.set_edit_partial);
        check(screen.ui(() -> weight.getText().toString().equals("100") && actual.getText().toString().equals("8")
                && segment.getText().toString().equals("0")), "pre-filled editor");
        screen.revealInScrollViewport(weight);
        capture("set-edit");
        screen.revealInScrollViewport(segment);
        screen.revealInScrollViewport(dialog(text(app.getString(R.string.set_coach_note)), "coach note"));
        capture("set-edit-fields");
        fields("97.5", "9", "2");
        click(confirm());
        editAction(2);
        click(confirm());
        var set = row(LEG, 0);
        check(set.weight().equals("97.5") && set.reps() == 9 && set.partial() == 2
                && label(R.string.mixed, 7, 2) != null, "updated card");
        var config = app.getResources().getConfiguration();
        screen.record("width=" + config.screenWidthDp + " font=" + config.fontScale + " uiMode=" + config.uiMode);
    }

    private void capture(String name) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(250);
        Bitmap bitmap = getUiAutomation().takeScreenshot();
        try (FileOutputStream out = new FileOutputStream(new File(app.getCacheDir(), name + ".png"))) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out), "screenshot " + name);
        } finally {
            bitmap.recycle();
        }
    }
}
