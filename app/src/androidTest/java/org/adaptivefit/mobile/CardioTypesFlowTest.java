package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class CardioTypesFlowTest extends Instrumentation {
    private Activity page;
    private CatalogScreenEvidence visual;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        visual = new CatalogScreenEvidence(this, args);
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
            result.putString("stream", "PASS v2–5, reserved names, type selection, completion and idempotency"
                    + visual.report());
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            visual.captureFailure("cardio-types-flow-failure", failure);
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
            check(visual.ui(() -> getTargetContext().getString(R.string.catalog_unspecified_cardio)
                    .contentEquals(text("feedback_cardio_receipt_type").getText())), "legacy receipt type");
            openCardio("old-draft");
            check(visual.ui(() -> "013".contentEquals(text("feedback_minutes").getText())
                    && spinner(page).getSelectedItemPosition() == 0), "legacy draft round trip");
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

    private void checkManagement(WorkoutStore store) throws Exception {
        open(new Intent(getTargetContext(), ExerciseCatalogActivity.class));
        for (String reserved : new String[]{"웨이트", " 웨 이 트 ", "유산소 전체", " 종류 없 음 ", "유산소"}) {
            CharSequence error = visual.ui(() -> {
                EditText field = (EditText) text("catalog_cardio_name");
                field.setText(reserved);
                page.getWindow().getDecorView().findViewWithTag("catalog_cardio_save").performClick();
                return field.createAccessibilityNodeInfo().getError();
            });
            check(error != null && getTargetContext().getString(R.string.catalog_reserved_cardio)
                    .contentEquals(error), "reserved cardio name");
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
        clickFinish();
        check(store.cardioReceipt(key) == 0 && store.cardioInput(key).type() == null, "unselected completion accepted");
        if (visual.enabled()) checkPickerWindow(store);
        else select(this, page, 6);
        check(store.cardioInput(key).type() == 6L, "UI saves selected type");
        openCardio(key);
        check(visual.ui(() -> spinner(page).getSelectedItemPosition()) == 6, "UI restores selected type");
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
        clickFinish();
        waitForIdleSync();
        long first = store.cardioReceipt(key);
        check(first > 0 && store.latestReceipt("cardio") == first, "receipt missing");
        check(visual.ui(() -> "Recovery Ride".contentEquals(text("feedback_cardio_receipt_type").getText())),
                "receipt type name");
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

    private void checkPickerWindow(WorkoutStore store) throws Exception {
        Context context = getTargetContext();
        Spinner picker = spinner(page);
        EditText minutes = (EditText) text("feedback_minutes");
        Button finish = page.getWindow().getDecorView().findViewWithTag("feedback_finish_cardio");
        String label = context.getString(R.string.catalog_cardio_name);
        String minutesLabel = context.getString(R.string.feedback_minutes);
        String finishLabel = context.getString(R.string.feedback_finish_cardio);
        List<String> names = new ArrayList<>();
        names.add(context.getString(R.string.catalog_choose_cardio));
        for (CardioTypes.Type type : store.cardioTypesForScreen()) names.add(type.name());
        String selected = "Recovery Ride";
        visual.reveal(picker);
        capturePicker("cardio-picker-unselected", label, names.get(0), picker);
        for (boolean hasSelection : new boolean[]{false, true}) {
            visual.tap(picker);
            List<AccessibilityNodeInfo> nodes = visual.window(list -> option(list, names.get(0)) != null
                    && option(list, selected) != null, "cardio options in the active popup window");
            List<AccessibilityNodeInfo> rows = new ArrayList<>();
            AccessibilityNodeInfo title = CatalogScreenEvidence.named(nodes, label);
            check(title != null && title.isVisibleToUser() && TextView.class.getName().contentEquals(title.getClassName()),
                    "named cardio choice dialog");
            rows.add(title);
            for (String name : names) {
                AccessibilityNodeInfo node = option(nodes, name);
                check(node != null && node.isVisibleToUser() && node.isEnabled() && node.isCheckable(),
                        "visible and enabled cardio choice " + name);
                check(node.isChecked() == (hasSelection ? name.equals(selected) : name.equals(names.get(0))),
                        "checked cardio option " + name);
                rows.add(node);
            }
            visual.order(hasSelection ? "selected cardio option list" : "initial cardio option list", nodes,
                    rows.toArray(new AccessibilityNodeInfo[0]));
            visual.captureDialog(page, hasSelection ? "cardio-options-selected" : "cardio-options-unselected", rows);
            if (!hasSelection) {
                check(option(nodes, selected).performAction(AccessibilityNodeInfo.ACTION_CLICK), "choose cardio option");
                visual.await(() -> visual.ui(() -> picker.getSelectedItemPosition() == names.indexOf(selected) ? picker : null),
                        "selected cardio value in picker");
            } else {
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            }
        }
        capturePicker("cardio-picker-selected", label, selected, picker);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> pickerNode(list, label) != null,
                "cardio form visible after closing the picker");
        AccessibilityNodeInfo selector = pickerNode(nodes, label);
        AccessibilityNodeInfo input = CatalogScreenEvidence.find(nodes, node -> EditText.class.getName()
                .contentEquals(node.getClassName()) && CatalogScreenEvidence.labelled(node, minutesLabel));
        AccessibilityNodeInfo done = CatalogScreenEvidence.find(nodes, node -> Button.class.getName()
                .contentEquals(node.getClassName()) && finishLabel.contentEquals(CatalogScreenEvidence.nodeName(node)));
        check(input != null && input.isEnabled() && done != null && done.isClickable() && done.isEnabled(),
                "cardio minutes input and enabled finish button");
        visual.order("cardio form", nodes, selector, input, done);
        visual.reveal(minutes);
        visual.capture(page, "cardio-minutes", minutes);
        visual.reveal(finish);
        visual.capture(page, "cardio-finish", finish);
    }

    private void capturePicker(String capture, String label, String value, Spinner picker) throws Exception {
        visual.reveal(picker);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> pickerNode(list, label) != null,
                "named cardio spinner in the active window");
        AccessibilityNodeInfo node = pickerNode(nodes, label);
        check(node.isClickable() && node.isEnabled() && value.equals(visual.ui(picker::getSelectedItem)),
                "cardio picker state " + value);
        View item = visual.ui(picker::getSelectedView);
        check(item instanceof TextView, "visible cardio value");
        visual.record(capture + " visible value=" + value);
        visual.order(capture, nodes, node);
        visual.capture(page, capture, (TextView) item);
    }

    private static AccessibilityNodeInfo pickerNode(List<AccessibilityNodeInfo> nodes, String label) {
        return CatalogScreenEvidence.find(nodes, node -> node.isVisibleToUser() && Spinner.class.getName()
                .contentEquals(node.getClassName()) && label.contentEquals(CatalogScreenEvidence.nodeName(node)));
    }

    private static AccessibilityNodeInfo option(List<AccessibilityNodeInfo> nodes, String name) {
        return CatalogScreenEvidence.find(nodes, node -> CheckedTextView.class.getName()
                .contentEquals(node.getClassName()) && name.contentEquals(CatalogScreenEvidence.nodeName(node)));
    }

    static void select(Instrumentation test, Activity page, int item) {
        Spinner picker = spinner(page);
        check(picker != null, "missing cardio picker");
        test.runOnMainSync(() -> picker.setSelection(item));
        test.waitForIdleSync();
    }

    private static Spinner spinner(Activity page) {
        return page.getWindow().getDecorView().findViewWithTag("feedback_cardio_type");
    }

    private TextView text(String tag) {
        return page.getWindow().getDecorView().findViewWithTag(tag);
    }

    private void clickFinish() throws Exception {
        check(visual.ui(() -> page.getWindow().getDecorView().findViewWithTag("feedback_finish_cardio").performClick()),
                "finish cardio button");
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
