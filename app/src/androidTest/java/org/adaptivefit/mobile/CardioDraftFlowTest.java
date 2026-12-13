package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import org.adaptivefit.mobile.WorkoutStore.CardioDraft;

import static org.adaptivefit.mobile.CatalogScreenEvidence.named;

/** Run only on a fresh synthetic API 36 device. Restart pairs keep the same app data. */
public final class CardioDraftFlowTest extends Instrumentation {
    private static final String NEW = "feedback_new_cardio", RESUME = "feedback_resume_cardio";
    private static final String SAVE = "feedback_finish_cardio", RETRY = "feedback_retry";
    private static final String RUN = "러닝 25분", DISCARD = "버리고 새로 입력";
    private static final String EXERCISE = "합성 스쿼트";
    private static final String LONG_NAME = "한강 자전거 도로를 따라 천천히 달리는 아침 러닝";
    private String scenario, phase;
    private Context app;
    private WorkoutStore store;
    private CatalogScreenEvidence screen;
    private Activity page;
    private boolean exercise;
    private long originalId, originalTime, secondId;
    private String originalKey;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase", "beforeRestart");
        scenario = args.getString("scenario", "direct");
        exercise = scenario.startsWith("exercise");
        screen = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        app = getTargetContext();
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try (WorkoutStore database = new WorkoutStore(app)) {
            store = database;
            if ("afterRestart".equals(phase)) {
                afterRestart();
            } else {
                check("beforeRestart".equals(phase) && !app.getDatabasePath("workouts.db").exists(),
                        "requires a fresh synthetic fixture");
                switch (scenario) {
                    case "direct" -> direct();
                    case "legacy2", "legacy3", "legacy4", "legacy5" -> legacy(Integer.parseInt(scenario.substring(6)));
                    case "choice", "exercise" -> entryCases();
                    case "matrix" -> matrix();
                    case "choiceCancel", "choiceBack", "choiceFailure", "exerciseCancel", "exerciseBack",
                            "exerciseFailure", "directFailure", "unsaved" -> beforeRestart();
                    default -> throw new AssertionError("Unknown scenario");
                }
            }
            result.putString("stream", "PASS " + scenario + " " + phase + screen.report());
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + scenario + " " + phase + " "
                    + android.util.Log.getStackTraceString(failure) + screen.report());
        } finally {
            if (page != null) runOnMainSync(page::finish);
        }
        finish(code, result);
    }

    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static void rejected(Runnable request) {
        try {
            request.run();
            throw new AssertionError("accepted unconfirmed or stale request");
        } catch (IllegalStateException expected) { /* Guard refused the old state. */ }
    }

    private CardioDraft slot() {
        try (Cursor row = store.cardioDraft()) {
            if (!row.moveToFirst()) return null;
            check(row.getCount() == 1, "single slot");
            return new CardioDraft(row.getString(0), row.getString(1),
                    row.isNull(3) ? null : row.getLong(3), row.isNull(2) ? null : row.getLong(2));
        }
    }

    private void baseline(String key) {
        store.selectCardioType(key, 1);
        store.editCardio(key, "20");
        originalKey = key;
        originalId = store.finishCardio(key);
        originalTime = store.read((db, version) -> {
            try (Cursor row = db.rawQuery("SELECT ended_at FROM workout_session WHERE id=" + originalId, null)) {
                check(row.moveToFirst(), "missing 20-minute session");
                return row.getLong(0);
            }
        });
        state(new CardioDraft(key, "20", 1L, originalId));
    }

    private void state(CardioDraft expected) {
        check(Objects.equals(expected, slot()), "draft differs from expected " + expected + " actual " + slot());
        if (originalId == 0) return;
        long total = secondId == 0 ? 20 : 45;
        store.read((db, version) -> {
            try (Cursor row = db.rawQuery("SELECT request_key,ended_at,cardio_minutes,cardio_type_id "
                    + "FROM workout_session WHERE kind='cardio' AND id=" + originalId, null)) {
                check(row.moveToFirst() && originalKey.equals(row.getString(0)) && originalTime == row.getLong(1)
                        && row.getInt(2) == 20 && row.getLong(3) == 1, "original session changed");
            }
            try (Cursor row = db.rawQuery("SELECT COUNT(*),SUM(cardio_minutes) FROM workout_session "
                    + "WHERE kind='cardio'", null)) {
                check(row.moveToFirst() && row.getInt(0) == (secondId == 0 ? 1 : 2) && row.getLong(1) == total,
                        "duplicate or altered completion");
            }
            return null;
        });
        check(store.latestReceipt("cardio") == (secondId == 0 ? originalId : secondId), "latest receipt");
        try (CoachingStore coaching = new CoachingStore(app)) {
            FeedbackRepository feedback = new FeedbackRepository(store, coaching);
            FeedbackRepository.Result receipt = feedback.receipt(originalId);
            check(receipt.current().minutes() == 20 && "러닝".equals(receipt.cardioType())
                    && feedback.period(LocalDate.now(), FeedbackRepository.Unit.DAY).current().minutes() == total,
                    "receipt or daily sum");
            if (secondId != 0) check(feedback.receipt(secondId).current().minutes() == 25, "second receipt");
        }
    }

    private CardioDraft fill(String key, Long type, String minutes) {
        if (type != null) store.selectCardioType(key, type);
        store.editCardio(key, minutes);
        CardioDraft expected = new CardioDraft(key, minutes, type, null);
        state(expected);
        return expected;
    }

    private void rejectOldKey(String key) {
        rejected(() -> store.editCardio(key, "26"));
        rejected(() -> store.selectCardioType(key, 2));
        rejected(() -> store.finishCardio(key));
    }

    private void direct() {
        check(slot() == null, "initially absent");
        String first = store.newCardio(null);
        rejected(() -> store.newCardio(null));
        state(new CardioDraft(first, "", null, null));
        String next = store.newCardio();
        check(!first.equals(next), "direct blank replacement rotates the key");
        rejectOldKey(first);
        baseline(next);
        CardioDraft completed = slot();
        String empty = store.newCardio(completed);
        rejected(() -> store.newCardio(completed));
        state(new CardioDraft(empty, "", null, null));
        CardioDraft blank = slot();
        CardioDraft partial = fill(empty, null, "013");
        rejected(() -> store.newCardio(blank));
        refuseUnconfirmed(partial);
        CardioDraft typeOnly = fill(store.discardCardio(partial), 1L, "");
        refuseUnconfirmed(typeOnly);
        CardioDraft confirmed = fill(typeOnly.key(), 1L, "25");
        refuseUnconfirmed(confirmed);
        try (WorkoutStore other = new WorkoutStore(app)) {
            other.editCardio(confirmed.key(), "26");
            rejected(() -> store.discardCardio(confirmed));
            state(new CardioDraft(confirmed.key(), "26", 1L, null));
            other.editCardio(confirmed.key(), "25");
            other.selectCardioType(confirmed.key(), 2);
            rejected(() -> store.discardCardio(confirmed));
            state(new CardioDraft(confirmed.key(), "25", 2L, null));
            other.selectCardioType(confirmed.key(), 1);
            // Commit discard first, then completion. Reverse the order on the identical new input.
            String replacement = store.discardCardio(confirmed);
            rejected(() -> other.discardCardio(confirmed));
            rejected(() -> other.finishCardio(confirmed.key()));
            state(new CardioDraft(replacement, "", null, null));
            CardioDraft newer = fill(replacement, 1L, "25");
            rejected(() -> other.discardCardio(confirmed));
            state(newer);
            secondId = other.finishCardio(replacement);
            rejected(() -> store.discardCardio(newer));
            state(new CardioDraft(replacement, "25", 1L, secondId));
            String last = store.newCardio();
            check(other.finishCardio(replacement) == secondId, "completion replay");
            state(new CardioDraft(last, "", null, null));
        }
    }

    private void refuseUnconfirmed(CardioDraft draft) {
        rejected(store::newCardio);
        rejected(() -> store.newCardio(draft));
        state(draft);
    }

    private void legacy(int version) throws Exception {
        File file = app.getDatabasePath("workouts.db");
        for (boolean failWrite : new boolean[]{false, true}) {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                LegacyWorkoutFixture.create(db, version);
                db.execSQL("INSERT INTO workout_session VALUES(9,'cardio','previous',?,20)",
                        new Object[]{System.currentTimeMillis()});
                db.execSQL("INSERT INTO receipt VALUES('cardio',9)");
                db.execSQL("INSERT INTO cardio_draft VALUES(1,'legacy','013',NULL)");
                if (failWrite) trigger(db, "request_key");
            }
            CardioDraft old = new CardioDraft("legacy", "013", null, null);
            entry();
            confirm("013분");
            check(dialogText("종류 미입력") != null, "missing type");
            cancel(false);
            runOnMainSync(page::finish);
            waitForIdleSync();
            check(store.read((db, current) -> current == version), "cancel migrated legacy data");
            state(old);
            if (failWrite) {
                try {
                    failedWrite(old);
                } finally {
                    dropTrigger();
                }
            } else {
                rejected(store::newCardio);
            }
            state(old);
            check(store.getWritableDatabase().getVersion() == 6 && store.latestReceipt("cardio") == 9
                    && store.cardioReceipt("previous") == 9, "legacy upgrade or receipt");
            try (CoachingStore coaching = new CoachingStore(app)) {
                FeedbackRepository feedback = new FeedbackRepository(store, coaching);
                check(feedback.receipt(9).current().minutes() == 20 && feedback.receipt(9).cardioType() == null
                        && feedback.period(LocalDate.now(), FeedbackRepository.Unit.DAY).current().minutes() == 20,
                        "legacy total or type");
            }
            if (!failWrite) {
                store.close();
                check(app.deleteDatabase("workouts.db"), "remove synthetic legacy fixture");
            }
        }
    }

    private static void trigger(SQLiteDatabase db, String column) {
        db.execSQL("CREATE TRIGGER reject_draft BEFORE UPDATE OF " + column + " ON cardio_draft "
                + "BEGIN SELECT RAISE(ABORT,'synthetic failure'); END");
    }

    private void dropTrigger() {
        store.getWritableDatabase().execSQL("DROP TRIGGER reject_draft");
    }

    private void failedWrite(CardioDraft draft) {
        try {
            store.discardCardio(draft);
            throw new AssertionError("trigger did not reject replacement");
        } catch (SQLiteException expected) {
            state(draft);
        }
    }

    private void entry() throws Exception {
        page = startActivitySync(MainActivity.forRecording(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        focus();
        if (exercise) click(screen.ui(() -> findText(root(), EXERCISE)));
    }

    private void focus() throws Exception {
        waitForIdleSync();
        screen.await(() -> screen.ui(() -> page.hasWindowFocus() ? page : null), "await activity focus");
    }

    private View root() {
        return page.getWindow().getDecorView();
    }

    private static TextView findText(View view, String value) {
        if (view instanceof TextView label && value.contentEquals(label.getText())) return label;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), value);
                if (found != null) return found;
            }
        }
        return null;
    }

    private TextView dialogText(String name) throws Exception {
        return screen.ui(() -> {
            TextView match = null;
            for (View view : WindowInspector.getGlobalWindowViews()) {
                if (view == root() || !view.isShown()) continue;
                TextView found = findText(view, name);
                if (found == null) continue;
                check(match == null, "duplicate dialog " + name);
                match = found;
            }
            return match;
        });
    }

    private View tagged(String tag) throws Exception {
        return screen.ui(() -> root().findViewWithTag(tag));
    }

    private TextView text(String tag) throws Exception {
        TextView view = (TextView) tagged(tag);
        check(view != null, "missing " + tag);
        return view;
    }

    private void click(View view) throws Exception {
        check(screen.ui(() -> view != null && view.isEnabled() && view.performClick()), "click failed");
        waitForIdleSync();
    }

    private void twice(View view) {
        check(view.performClick(), "first tap");
        view.performClick();
    }

    private void openFeedback(View button) throws Exception {
        ActivityMonitor monitor = addMonitor(FeedbackActivity.class.getName(), null, false);
        try {
            screen.ui(() -> { twice(button); return null; });
            page = waitForMonitorWithTimeout(monitor, 5000);
            check(page != null, "feedback not opened");
            focus();
            check(monitor.getHits() == 1, "duplicate navigation");
        } finally {
            removeMonitor(monitor);
        }
    }

    private void summary(String label) throws Exception {
        TextView resume = text(RESUME), start = text(NEW);
        check(screen.ui(() -> (label + " 이어서").contentEquals(resume.getText())
                && "새로 입력".contentEquals(start.getText()) && resume.isEnabled() && start.isEnabled()
                && ((ViewGroup) resume.getParent()).indexOfChild(resume)
                < ((ViewGroup) start.getParent()).indexOfChild(start)), "resume must come first: " + label);
    }

    private TextView confirm(String label) throws Exception {
        summary(label);
        View start = text(NEW);
        screen.ui(() -> { twice(start); return null; });
        waitForIdleSync();
        TextView question = screen.await(() -> dialogText(label + " 입력을 버릴까요?"), "discard summary " + label);
        check(dialogText("취소") != null && dialogText(DISCARD) != null, "confirmation actions");
        return question;
    }

    private void cancel(boolean back) throws Exception {
        TextView stale = dialogText(DISCARD);
        if (back) sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        else click(dialogText("취소"));
        focus();
        check(dialogText(DISCARD) == null, "confirmed instead of dismissed");
        click(stale);
        focus();
    }

    private void message(int expected) throws Exception {
        TextView status = text("cardio_message");
        check(screen.ui(() -> app.getString(expected).contentEquals(status.getText())), "wrong recovery message");
    }

    private void form(CardioDraft draft) throws Exception {
        check("cardio".equals(page.getIntent().getStringExtra("mode"))
                && draft.key().equals(page.getIntent().getStringExtra("key")), "form key");
        Spinner picker = (Spinner) tagged("feedback_cardio_type");
        EditText input = (EditText) text("feedback_minutes");
        check(screen.ui(() -> picker.getSelectedItemPosition() == (draft.type() == null ? 0 : draft.type())
                && draft.minutes().contentEquals(input.getText()) && findText(root(), "유산소 기록") != null
                && findText(root(), "기록 저장") != null), "restored form " + draft);
        state(draft);
    }

    private void blank(CardioDraft expected) throws Exception {
        String tag = exercise && expected != null && !expected.completed() ? RESUME : NEW;
        TextView action = text(tag);
        check(tagged(tag.equals(NEW) ? RESUME : NEW) == null
                && screen.ui(() -> "유산소 기록".contentEquals(action.getText())), "one empty action");
        openFeedback(action);
        String key = page.getIntent().getStringExtra("key");
        if (expected != null) check(expected.completed() != expected.key().equals(key), "incorrect key reuse");
        form(new CardioDraft(key, "", null, null));
    }

    private void input(int type, String raw) throws Exception {
        if (type != 0) {
            CardioTypesFlowTest.select(this, page, type);
            screen.await(() -> Objects.equals(slot().type(), (long) type) ? true : null, "selected type");
        }
        EditText minutes = (EditText) text("feedback_minutes");
        screen.ui(() -> { minutes.setText(raw); return null; });
        waitForIdleSync();
    }

    private void returnToEntry(Activity previous) throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        if (exercise) {
            page = previous;
            focus();
        } else {
            screen.await(() -> screen.ui(() -> {
                for (View view : WindowInspector.getGlobalWindowViews()) {
                    View workout = view.findViewById(R.id.tab_workout);
                    if (view.hasWindowFocus() && workout != null && view.findViewById(R.id.home_record) != null) {
                        return workout;
                    }
                }
                return null;
            }), "home after back");
            ActivityMonitor monitor = addMonitor(MainActivity.class.getName(), null, false);
            try {
                screen.ui(() -> {
                    for (View view : WindowInspector.getGlobalWindowViews()) {
                        if (view.hasWindowFocus()) return view.findViewById(R.id.tab_workout).performClick();
                    }
                    return false;
                });
                page = waitForMonitorWithTimeout(monitor, 5000);
                check(page != null, "workout tab");
                focus();
            } finally {
                removeMonitor(monitor);
            }
        }
    }

    private void beforeRestart() throws Exception {
        baseline(store.newCardio());
        store.configure(EXERCISE, BigDecimal.TEN, 10);
        CardioDraft draft;
        if (scenario.equals("directFailure")) {
            draft = fill(store.newCardio(), 1L, "25");
            trigger(store.getWritableDatabase(), "request_key");
            try {
                failedWrite(draft);
            } finally {
                dropTrigger();
            }
            entry();
            openFeedback(text(RESUME));
            form(draft);
        } else {
            entry();
            Activity previous = page;
            blank(slot());
            input(1, "25");
            draft = new CardioDraft(page.getIntent().getStringExtra("key"), "25", 1L, null);
            form(draft);
            if (scenario.equals("unsaved")) {
                unsaved(draft);
            } else {
                returnToEntry(previous);
                confirm(RUN);
                if (scenario.endsWith("Failure")) {
                    discardFailure(draft);
                    confirm(RUN);
                    cancel(false);
                } else {
                    cancel(scenario.endsWith("Back"));
                }
                state(draft);
                summary(RUN);
                openFeedback(text(RESUME));
                form(draft);
            }
        }
        check(app.getSharedPreferences("cardio-draft-test", 0).edit().putString("scenario", scenario)
                .putString("draft", draft.key()).putString("original", originalKey)
                .putLong("id", originalId).putLong("ended", originalTime).commit(), "restart evidence");
    }

    private void afterRestart() throws Exception {
        SharedPreferences before = app.getSharedPreferences("cardio-draft-test", 0);
        check(scenario.equals(before.getString("scenario", null)), "missing beforeRestart");
        originalId = before.getLong("id", 0);
        originalTime = before.getLong("ended", 0);
        originalKey = before.getString("original", null);
        check(originalId > 0 && originalTime > 0, "baseline missing");
        CardioDraft draft = new CardioDraft(before.getString("draft", null), "25", 1L, null);
        state(draft);
        entry();
        summary(RUN);
        openFeedback(text(RESUME));
        form(draft);
        check(screen.ui(() -> ((EditText) root().findViewWithTag("feedback_minutes")).getError() == null),
                "unsaved value leaked past restart");
    }

    private void unsaved(CardioDraft draft) throws Exception {
        trigger(store.getWritableDatabase(), "input");
        try {
            input(0, "26");
            for (int pass = 0; pass < 2; pass++) {
                if (pass == 1) {
                    ActivityMonitor monitor = addMonitor(FeedbackActivity.class.getName(), null, false);
                    try {
                        runOnMainSync(page::recreate);
                        Activity recreated = waitForMonitorWithTimeout(monitor, 5000);
                        check(recreated != null && recreated != page, "activity recreation");
                        page = recreated;
                        focus();
                    } finally {
                        removeMonitor(monitor);
                    }
                }
                EditText minutes = (EditText) text("feedback_minutes");
                check(screen.ui(() -> "26".contentEquals(minutes.getText()) && minutes.getError() != null),
                        "unsaved minutes or error missing");
                state(draft);
            }
        } finally {
            dropTrigger();
        }
    }

    private void discardFailure(CardioDraft draft) throws Exception {
        trigger(store.getWritableDatabase(), "request_key");
        try {
            click(dialogText(DISCARD));
            focus();
            state(draft);
            message(R.string.cardio_discard_failed);
        } finally {
            dropTrigger();
        }
    }

    private void entryCases() throws Exception {
        store.configure(EXERCISE, BigDecimal.TEN, 10);
        entry();
        String appeared = store.newCardio();
        click(text(NEW));
        message(R.string.cardio_draft_changed);
        state(new CardioDraft(appeared, "", null, null));
        // Reset the synthetic empty slot to exercise creation with an absent row.
        check(store.getWritableDatabase().delete("cardio_draft", "request_key=?", new String[]{appeared}) == 1,
                "fixture setup");
        entry();
        blank(null);
        baseline(slot().key());
        entry();
        blank(slot());
        entry();
        blank(slot());
        CardioDraft empty = slot();
        entry();
        CardioDraft minutes = fill(empty.key(), null, "013");
        openFeedback(text(exercise ? RESUME : NEW));
        form(minutes);
        partial(minutes, "013분", "종류 미입력");
        CardioDraft type = fill(store.discardCardio(minutes), 1L, "");
        partial(type, "러닝", "시간 미입력");
        CardioDraft draft = fill(type.key(), 1L, "25");

        entry();
        try (WorkoutStore other = new WorkoutStore(app)) {
            confirm(RUN);
            other.editCardio(draft.key(), "26");
            stale(new CardioDraft(draft.key(), "26", 1L, null));
            confirm("러닝 26분");
            other.selectCardioType(draft.key(), 2);
            stale(new CardioDraft(draft.key(), "26", 2L, null));
            confirm("사이클 26분");
            String key = other.discardCardio(slot());
            draft = fill(key, 1L, "25");
            stale(draft);
            confirm(RUN);
            secondId = other.finishCardio(key);
            stale(new CardioDraft(key, "25", 1L, secondId));
            blank(slot());
            input(1, "25");
            CardioDraft old = slot();
            String replacement = other.discardCardio(old);
            CardioDraft newer = fill(replacement, 2L, "31");
            input(0, "27");
            CardioTypesFlowTest.select(this, page, 3);
            click(text(SAVE));
            state(newer);
            check(screen.ui(() -> ((EditText) root().findViewWithTag("feedback_minutes")).getError() != null
                    && ((Spinner) root().findViewWithTag("feedback_cardio_type")).getSelectedItemPosition() == 1),
                    "expired form write or missing rollback");
        }
        entry();
        confirm("사이클 31분");
        openFeedback(dialogText(DISCARD));
        CardioDraft cleared = slot();
        form(new CardioDraft(cleared.key(), "", null, null));
        readFailure(fill(cleared.key(), 1L, "25"));
        isolatedFailure(fill(slot().key(), 1L, "25"));
        collision();
    }

    private void partial(CardioDraft draft, String label, String missing) throws Exception {
        entry();
        confirm(label);
        check(dialogText(missing) != null, "missing field " + missing);
        cancel(false);
        state(draft);
        openFeedback(text(RESUME));
        form(draft);
    }

    private void stale(CardioDraft latest) throws Exception {
        click(dialogText(DISCARD));
        focus();
        message(R.string.cardio_draft_changed);
        state(latest);
    }

    private void version(int version) {
        store.close();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(app.getDatabasePath("workouts.db").getPath(),
                null, SQLiteDatabase.OPEN_READWRITE)) {
            db.setVersion(version);
        }
    }

    private void readFailure(CardioDraft draft) throws Exception {
        version(99);
        try {
            // Unsupported versions also prevent exercise selection, so open the chooser for this check.
            boolean original = exercise;
            exercise = false;
            entry();
            exercise = original;
            readOnlyError();
        } finally {
            version(6);
        }
        click(text(RETRY));
        summary(RUN);
        state(draft);
        String key = store.discardCardio(draft);
        CardioDraft blank = new CardioDraft(key, "", null, null);
        state(blank);
        version(99);
        try {
            page = startActivitySync(new Intent(app, FeedbackActivity.class).putExtra("mode", "cardio")
                    .putExtra("key", key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            focus();
            check(tagged(RETRY) != null && tagged(SAVE) == null, "post-commit read failure");
        } finally {
            version(6);
        }
        click(text(RETRY));
        form(blank);
    }

    private void readOnlyError() throws Exception {
        message(R.string.cardio_read_failed);
        check(tagged(NEW) == null && tagged(RESUME) == null && tagged(RETRY) != null, "unsafe action on read error");
        click(text(RETRY));
        message(R.string.cardio_read_failed);
    }

    private void reference(long type) {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(app.getDatabasePath("workouts.db").getPath(),
                null, SQLiteDatabase.OPEN_READWRITE)) {
            db.setForeignKeyConstraintsEnabled(false);
            db.execSQL("UPDATE cardio_draft SET cardio_type_id=? WHERE slot=1", new Object[]{type});
        }
    }

    private void isolatedFailure(CardioDraft draft) throws Exception {
        store.record(EXERCISE, BigDecimal.TEN, 10, 0);
        long closed = store.finishWeight(store.openWeight());
        store.record(EXERCISE, BigDecimal.TEN, 9, 0);
        long open = store.openWeight();
        reference(9999);
        try {
            entry();
            readOnlyError();
            for (String tag : new String[]{"feedback_latest_weight", "feedback_latest_cardio", "feedback_finish_weight"}) {
                TextView button = text(tag);
                check(screen.ui(() -> button.isEnabled() && button.isClickable()), "missing shared action " + tag);
                long id = tag.equals("feedback_latest_weight") ? closed
                        : tag.equals("feedback_latest_cardio") ? secondId : open;
                ActivityMonitor monitor = addMonitor(FeedbackActivity.class.getName(), null, false);
                Activity child;
                try {
                    click(button);
                    child = waitForMonitorWithTimeout(monitor, 5000);
                } finally {
                    removeMonitor(monitor);
                }
                check(child != null && child.getIntent().getLongExtra("id", 0) == id, "target " + tag);
                runOnMainSync(child::finish);
                focus();
            }
        } finally {
            reference(1);
        }
        click(text(RETRY));
        summary(RUN);
        state(draft);
    }

    private void collision() throws Exception {
        long id = store.registerCardioType("종류 선택");
        String key = store.discardCardio(slot());
        entry();
        blank(slot());
        Spinner picker = (Spinner) tagged("feedback_cardio_type");
        check(screen.ui(() -> "종류 선택".equals(picker.getSelectedItem())), "prompt");
        input((int) id, "25");
        String name = "종류 선택 (2)";
        check(screen.ui(() -> name.equals(picker.getSelectedItem())
                && picker.getContentDescription().toString().endsWith(name)), "registered choice");
        CardioDraft draft = new CardioDraft(key, "25", id, null);
        state(draft);
        entry();
        String label = name + " 25분";
        node(text(RESUME), label + " 이어서");
        node(confirm(label), label + " 입력을 버릴까요?");
        cancel(false);
        openFeedback(text(RESUME));
        form(draft);
        click(text(SAVE));
        check(screen.ui(() -> "종류 선택".contentEquals(((TextView) root()
                .findViewWithTag("feedback_cardio_receipt_type")).getText())), "original receipt name");
    }

    private void node(TextView view, String name) throws Exception {
        screen.revealInScrollViewport(view);
        List<AccessibilityNodeInfo> nodes = screen.window(list -> {
            AccessibilityNodeInfo target = named(list, name);
            return target != null && target.isVisibleToUser();
        }, "visible node " + name);
        AccessibilityNodeInfo target = named(nodes, name);
        check(target.isEnabled() && (!(view instanceof Button) || target.isClickable()), "node state " + name);
        check(screen.ui(() -> {
            if (view.getLayout() == null) return false;
            for (int line = 0; line < view.getLayout().getLineCount(); line++) {
                if (view.getLayout().getEllipsisCount(line) != 0) return false;
            }
            return true;
        }), "ellipsized " + name);
        screen.order(name, nodes, target);
    }

    private void order(String first, String last) throws Exception {
        List<AccessibilityNodeInfo> nodes = screen.window(list -> named(list, first) != null
                && named(list, last) != null, "ordered actions " + first + " and " + last);
        screen.order("actions", nodes, named(nodes, first), named(nodes, last));
    }

    private void capture(String name) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(300);
        File dir = new File(app.getCacheDir(), "cardio-draft");
        check(dir.isDirectory() || dir.mkdir(), "capture directory");
        File target = new File(dir, (exercise ? "exercise-" : "choice-") + name + ".png");
        Bitmap bitmap = getUiAutomation().takeScreenshot();
        check(bitmap != null, "screen capture");
        try (FileOutputStream out = new FileOutputStream(target)) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out), "save screenshot");
        } finally {
            bitmap.recycle();
        }
    }

    private void matrix() throws Exception {
        baseline(store.newCardio());
        store.configure(EXERCISE, BigDecimal.TEN, 10);
        long type = store.registerCardioType(LONG_NAME);
        String key = store.newCardio();
        for (boolean inExercise : new boolean[]{false, true}) {
            exercise = inExercise;
            fill(key, 1L, "25");
            entry();
            node(text(RESUME), RUN + " 이어서");
            node(text(NEW), "새로 입력");
            capture("running");
            CardioDraft draft = fill(key, type, "25");
            entry();
            String label = LONG_NAME + " 25분";
            node(text(RESUME), label + " 이어서");
            node(text(NEW), "새로 입력");
            order(label + " 이어서", "새로 입력");
            capture("summary");
            TextView question = confirm(label);
            node(question, label + " 입력을 버릴까요?");
            node(dialogText("취소"), "취소");
            node(dialogText(DISCARD), DISCARD);
            order("취소", DISCARD);
            capture("confirm");
            screen.tap(dialogText("취소"));
            focus();
            state(draft);
            confirm(label);
            discardFailure(draft);
            node(text("cardio_message"), app.getString(R.string.cardio_discard_failed));
            capture("error");
            confirm(label);
            openFeedback(dialogText(DISCARD));
            key = page.getIntent().getStringExtra("key");
            check(!draft.key().equals(key), "discard reused old key");
            form(new CardioDraft(key, "", null, null));
            input(1, "25");
            node(text(SAVE), "기록 저장");
            capture("save");
            if (exercise) {
                View save = text(SAVE);
                screen.ui(() -> { twice(save); return null; });
                waitForIdleSync();
                secondId = store.cardioReceipt(key);
                check(secondId > 0 && secondId != originalId, "save did not finish");
                state(new CardioDraft(key, "25", 1L, secondId));
            }
        }
    }
}
