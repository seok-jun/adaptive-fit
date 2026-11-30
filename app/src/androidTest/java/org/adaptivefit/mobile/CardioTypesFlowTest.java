package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class CardioTypesFlowTest extends Instrumentation {
    private Activity page;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        Context context = getTargetContext();
        try (WorkoutStore store = new WorkoutStore(context)) {
            check(!ExerciseCatalog.hasDatabaseDirectory(context) && store.cardioTypesForScreen().size() == 5
                    && !ExerciseCatalog.hasDatabaseDirectory(context), "virtual default cardio types");
            checkLegacy(store);
            checkManagement(store);
            checkCompletion(store);
            result.putString("stream", "PASS v2–5, reserved names, type selection, completion and idempotency");
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        } finally {
            closePage();
        }
        finish(code, result);
    }

    private void checkLegacy(WorkoutStore store) throws Exception {
        File file = getTargetContext().getDatabasePath("workouts.db");
        for (int version = 2; version <= 5; version++) {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                LegacyWorkoutFixture.create(db, version);
                db.execSQL("INSERT INTO workout_session VALUES(9,'cardio','old-receipt',1,5)");
                db.execSQL("INSERT INTO cardio_draft VALUES(1,'old-draft','013',NULL)");
            }
            byte[] before = Files.readAllBytes(file.toPath());
            check(store.cardioTypesForScreen().size() == 5, "legacy defaults " + version);
            openCardio("old-receipt");
            runOnMainSync(() -> check(getTargetContext().getString(R.string.catalog_unspecified_cardio)
                    .contentEquals(text("feedback_cardio_receipt_type").getText()), "legacy receipt type"));
            openCardio("old-draft");
            runOnMainSync(() -> check("013".contentEquals(text("feedback_minutes").getText())
                    && spinner(page).getSelectedItemPosition() == 0, "legacy draft round trip"));
            closePage();
            check(Arrays.equals(before, Files.readAllBytes(file.toPath())), "viewing legacy cardio changed DB");
            store.selectCardioType("old-draft", 1);
            check(store.getWritableDatabase().getVersion() == 6 && store.cardioInput("old-draft").type() == 1L,
                    "selection migrates legacy draft");
            long id = store.finishCardio("old-draft");
            check(id != 9 && store.finishCardio("old-receipt", "invalid", 3L) == 9, "legacy replay");
            store.close();
            check(getTargetContext().deleteDatabase("workouts.db"), "remove synthetic fixture");
        }
    }

    private void checkManagement(WorkoutStore store) {
        open(new Intent(getTargetContext(), ExerciseCatalogActivity.class));
        for (String reserved : new String[]{"웨이트", " 웨 이 트 ", "유산소 전체", " 종류 없 음 ", "유산소"}) {
            runOnMainSync(() -> {
                EditText field = (EditText) text("catalog_cardio_name");
                field.setText(reserved);
                page.getWindow().getDecorView().findViewWithTag("catalog_cardio_save").performClick();
                check(getTargetContext().getString(R.string.catalog_reserved_cardio).contentEquals(field.getError()),
                        "reserved cardio name");
            });
        }
        check(store.cardioTypesForScreen().size() == 5, "reserved attempts changed list");
        check(store.registerCardioType("Recovery Ride") == 6, "stable type id");
        try {
            store.registerCardioType(" RECOVERY ride ");
            throw new AssertionError("duplicate type accepted");
        } catch (CardioTypes.DuplicateName expected) {
            check(store.cardioTypesForScreen().size() == 6, "duplicate changed list");
        }
    }

    private void checkCompletion(WorkoutStore store) throws Exception {
        String key = store.newCardio();
        store.editCardio(key, "17");
        openCardio(key);
        runOnMainSync(() -> page.getWindow().getDecorView().findViewWithTag("feedback_finish_cardio").performClick());
        check(store.cardioReceipt(key) == 0 && store.cardioInput(key).type() == null, "unselected completion accepted");
        select(this, page, 6);
        check(store.cardioInput(key).type() == 6L, "UI saves selected type");
        openCardio(key);
        runOnMainSync(() -> check(spinner(page).getSelectedItemPosition() == 6, "UI restores selected type"));
        try {
            store.finishCardio(key, "17", 5L);
            throw new AssertionError("unexpected type change was accepted");
        } catch (WorkoutStore.CardioSelectionChanged expected) {
            check(store.cardioReceipt(key) == 0, "changed selection completed a session");
        }
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_cardio_finish BEFORE INSERT ON workout_session "
                + "BEGIN SELECT RAISE(ABORT,'synthetic failure'); END");
        try {
            store.finishCardio(key, "22", 6L);
            throw new AssertionError("expected failed write");
        } catch (SQLiteException expected) {
            check(store.cardioReceipt(key) == 0 && "17".equals(store.cardioInput(key).minutes()), "partial finish");
        } finally {
            db.execSQL("DROP TRIGGER reject_cardio_finish");
        }
        runOnMainSync(() -> page.getWindow().getDecorView().findViewWithTag("feedback_finish_cardio").performClick());
        waitForIdleSync();
        long first = store.cardioReceipt(key);
        check(first > 0 && store.latestReceipt("cardio") == first, "receipt missing");
        runOnMainSync(() -> check("Recovery Ride".contentEquals(text("feedback_cardio_receipt_type").getText()),
                "receipt type name"));
        String next = store.newCardio();
        check(store.finishCardio(key, "bad input", 5L) == first && store.cardioInput(next).receipt() == 0
                && store.latestReceipt("cardio") == first, "replay altered new slot or latest receipt");
        store.selectCardioType(next, 2);
        store.editCardio(next, "5");
        ExecutorService writers = Executors.newFixedThreadPool(2);
        try {
            Future<Long> a = writers.submit(() -> store.finishCardio(next, null, 2L));
            Future<Long> b = writers.submit(() -> store.finishCardio(next, null, 2L));
            long id = a.get(5, TimeUnit.SECONDS);
            check(id > first && id == b.get(5, TimeUnit.SECONDS) && store.latestReceipt("cardio") == id,
                    "simultaneous finish created distinct receipts");
        } finally {
            writers.shutdownNow();
        }
    }

    static void select(Instrumentation test, Activity page, int item) {
        test.runOnMainSync(() -> spinner(page).setSelection(item));
        test.waitForIdleSync();
    }

    private static Spinner spinner(Activity page) {
        Spinner view = page.getWindow().getDecorView().findViewWithTag("feedback_cardio_type");
        check(view != null, "missing cardio picker");
        return view;
    }

    private TextView text(String tag) {
        TextView view = page.getWindow().getDecorView().findViewWithTag(tag);
        check(view != null, tag);
        return view;
    }

    private void openCardio(String key) {
        open(new Intent(getTargetContext(), FeedbackActivity.class).putExtra("mode", "cardio").putExtra("key", key));
    }

    private void open(Intent intent) {
        closePage();
        page = startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
    }

    private void closePage() {
        if (page == null) return;
        runOnMainSync(page::finish);
        waitForIdleSync();
        page = null;
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
