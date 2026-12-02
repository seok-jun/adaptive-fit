package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.KeyEvent;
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
            checkPickerNameCollision(store);
            result.putString("stream", "PASS v2–5, reserved names, type selection, name collision, completion and idempotency"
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
        checkReservedName(store, "웨이트", "cardio-reserved-name");
        checkReservedName(store, " 웨 이 트 ", "cardio-reserved-name-spaced");
        checkReservedName(store, "유산소 전체", "cardio-reserved-name-total");
        checkReservedName(store, " 종류 없 음 ", "cardio-reserved-name-unspecified");
        checkReservedName(store, "유산소", "cardio-reserved-name-cardio");
        check(store.registerCardioType("Recovery Ride") == 6, "stable type id");
        try {
            store.registerCardioType(" RECOVERY ride ");
            throw new AssertionError("duplicate type accepted");
        } catch (CardioTypes.DuplicateName expected) {
            check(store.cardioTypesForScreen().size() == 6, "duplicate changed list");
        }
    }

    private void checkReservedName(WorkoutStore store, String reserved, String capture) throws Exception {
        Button add = enterCardioName(reserved);
        visual.tap(add);
        Context context = getTargetContext();
        String label = context.getString(R.string.catalog_cardio_name);
        String action = context.getString(R.string.catalog_add_cardio);
        String message = "운동별 기록에 사용하는 이름입니다. 다른 이름을 입력해 주세요.";
        TextView inlineError = visual.ui(() -> text("catalog_cardio_name:error"));
        visual.await(() -> visual.ui(() -> inlineError.isShown() && !inlineError.isLayoutRequested()
                && inlineError.getLayout() != null && message.contentEquals(inlineError.getText())
                ? inlineError : null), "laid out cardio registration error for " + reserved);
        Rect buttonBounds = visual.revealInScrollViewport(add);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> {
            AccessibilityNodeInfo input = cardioNameInput(list, label);
            AccessibilityNodeInfo button = CatalogScreenEvidence.named(list, action);
            Rect nodeBounds = new Rect();
            if (button != null) button.getBoundsInScreen(nodeBounds);
            return input != null && input.getText() != null && reserved.contentEquals(input.getText())
                    && CatalogScreenEvidence.named(list, message) != null && button != null
                    && button.isVisibleToUser() && buttonBounds.equals(nodeBounds);
        }, "active cardio registration error and scrolled add button for " + reserved);
        AccessibilityNodeInfo input = cardioNameInput(nodes, label);
        AccessibilityNodeInfo inputLabel = input.getLabeledBy();
        AccessibilityNodeInfo error = CatalogScreenEvidence.named(nodes, message);
        AccessibilityNodeInfo save = CatalogScreenEvidence.named(nodes, action);
        check(inputLabel != null && inputLabel.isVisibleToUser(), "visible cardio input label");
        check(input.isVisibleToUser() && input.isEditable() && input.isEnabled() && input.isFocused()
                && input.isContentInvalid() && input.getError() != null && message.contentEquals(input.getError()),
                "labelled cardio input with invalid state and expected error for " + reserved);
        check(error.isVisibleToUser() && TextView.class.getName().contentEquals(error.getClassName()),
                "visible cardio registration error text");
        check(save != null && save.isVisibleToUser() && Button.class.getName().contentEquals(save.getClassName())
                && save.isEnabled() && save.isClickable(), "visible and enabled cardio add button");
        visual.order(capture, nodes, inputLabel, input, error, save);
        if (visual.enabled()) visual.captureDialog(page, capture, List.of(error));
        check(store.cardioTypesForScreen().size() == 5, "reserved attempt changed list for " + reserved);
    }

    private Button enterCardioName(String name) throws Exception {
        return visual.ui(() -> {
            ((EditText) text("catalog_cardio_name")).setText(name);
            return page.getWindow().getDecorView().findViewWithTag("catalog_cardio_save");
        });
    }

    private static AccessibilityNodeInfo cardioNameInput(List<AccessibilityNodeInfo> nodes, String label) {
        return CatalogScreenEvidence.find(nodes, node -> EditText.class.getName().contentEquals(node.getClassName())
                && CatalogScreenEvidence.labelled(node, label));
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
            List<AccessibilityNodeInfo> nodes = captureChoices(picker, label, names,
                    hasSelection ? selected : names.get(0),
                    hasSelection ? "cardio-options-selected" : "cardio-options-unselected");
            if (!hasSelection) {
                choose(picker, nodes, selected);
            } else {
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            }
        }
        capturePicker("cardio-picker-selected", label, selected, picker);
        String description = pickerDescription(label, selected);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> pickerNode(list, description) != null,
                "cardio form visible after closing the picker");
        AccessibilityNodeInfo selector = pickerNode(nodes, description);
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

    private void checkPickerNameCollision(WorkoutStore store) throws Exception {
        String original = "종류 선택";
        String distinct = "종류 선택 (2)";
        open(new Intent(getTargetContext(), ExerciseCatalogActivity.class));
        visual.tap(enterCardioName(original));
        CardioTypes.Type registered = store.cardioTypesForScreen().stream().filter(type -> original.equals(type.name()))
                .findFirst().orElseThrow(() -> new AssertionError("cardio name not stored as entered"));

        String key = store.newCardio();
        store.editCardio(key, "11");
        openCardio(key);
        Spinner picker = spinner(page);
        String label = getTargetContext().getString(R.string.catalog_cardio_name);
        List<String> names = new ArrayList<>();
        names.add(original);
        for (CardioTypes.Type type : store.cardioTypesForScreen()) {
            names.add(type.id() == registered.id() ? distinct : type.name());
        }
        capturePicker("cardio-name-collision-picker-unselected", label, original, picker);
        List<AccessibilityNodeInfo> nodes = captureChoices(picker, label, names, original,
                "cardio-name-collision-options-unselected");
        choose(picker, nodes, distinct);
        capturePicker("cardio-name-collision-picker-selected", label, distinct, picker);
        check(store.cardioInput(key).type() != null && store.cardioInput(key).type() == registered.id(),
                "colliding name stored the selected type ID in the draft");
        nodes = captureChoices(picker, label, names, distinct, "cardio-name-collision-options-selected");
        check(option(nodes, original).performAction(AccessibilityNodeInfo.ACTION_CLICK), "tap the unselected prompt");
        capturePicker("cardio-name-collision-picker-restored", label, distinct, picker);
        openCardio(key);
        capturePicker("cardio-name-collision-picker-reopened", label, distinct, spinner(page));
        clickFinish();
        long receipt = store.cardioReceipt(key);
        check(receipt > 0, "colliding name completion receipt");
        try (Cursor session = store.getReadableDatabase().rawQuery(
                "SELECT cardio_type_id FROM workout_session WHERE id=?", new String[]{Long.toString(receipt)})) {
            check(session.moveToFirst() && !session.isNull(0) && session.getLong(0) == registered.id(),
                    "completed session retains registered cardio type ID " + registered.id());
        }
        check(visual.ui(() -> original.contentEquals(text("feedback_cardio_receipt_type").getText())),
                "receipt shows the original cardio name");
        visual.record("Cardio name collision stored raw name=" + original + ", type ID=" + registered.id()
                + ", receipt ID=" + receipt);
    }

    private List<AccessibilityNodeInfo> captureChoices(Spinner picker, String label, List<String> names,
            String selected, String capture) throws Exception {
        visual.tap(picker);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> names.stream().allMatch(name -> option(list, name) != null),
                "cardio choices in the active dialog for " + capture);
        AccessibilityNodeInfo title = CatalogScreenEvidence.named(nodes, label);
        check(title != null && title.isVisibleToUser() && TextView.class.getName().contentEquals(title.getClassName()),
                "named cardio choice dialog");
        List<AccessibilityNodeInfo> rows = new ArrayList<>();
        for (String name : names) {
            AccessibilityNodeInfo row = option(nodes, name);
            check(row.isVisibleToUser() && row.isEnabled() && row.isCheckable(), "visible and enabled cardio choice " + name);
            check(row.isChecked() == name.equals(selected), "checked cardio option " + name);
            rows.add(row);
        }
        List<AccessibilityNodeInfo> ordered = new ArrayList<>();
        ordered.add(title);
        ordered.addAll(rows);
        visual.order(capture, nodes, ordered.toArray(new AccessibilityNodeInfo[0]));
        visual.captureCardioChoices(page, capture, title, rows, selected);
        return nodes;
    }

    private void choose(Spinner picker, List<AccessibilityNodeInfo> nodes, String name) throws Exception {
        check(option(nodes, name).performAction(AccessibilityNodeInfo.ACTION_CLICK), "choose " + name);
        visual.await(() -> visual.ui(() -> name.equals(picker.getSelectedItem()) ? picker : null),
                "selected cardio value " + name);
    }

    private void capturePicker(String capture, String label, String value, Spinner picker) throws Exception {
        visual.reveal(picker);
        String description = pickerDescription(label, value);
        List<AccessibilityNodeInfo> nodes = visual.window(list -> pickerNode(list, description) != null,
                "named cardio spinner in the active window with value " + value);
        AccessibilityNodeInfo node = pickerNode(nodes, description);
        check(node.isClickable() && node.isEnabled() && value.equals(visual.ui(picker::getSelectedItem)),
                "cardio picker state " + value);
        TextView item = visual.ui(() -> (TextView) picker.getSelectedView());
        check(visual.ui(() -> item != null && value.contentEquals(item.getText()) && item.isShown()
                && !CatalogScreenEvidence.bounds(item).isEmpty() && item.getLayout() != null
                && item.getLayout().getLineCount() == 1 && item.getLayout().getEllipsisCount(0) == 0
                && item.getLayout().getLineEnd(0) == value.length()), "closed cardio picker displays " + value);
        visual.record(capture + " visible value=" + value);
        visual.order(capture, nodes, node);
        visual.capture(page, capture, item);
    }

    private String pickerDescription(String label, String value) {
        return getTargetContext().getString(R.string.catalog_cardio_picker_value, label, value);
    }

    private static AccessibilityNodeInfo pickerNode(List<AccessibilityNodeInfo> nodes, String description) {
        return CatalogScreenEvidence.find(nodes, node -> node.isVisibleToUser() && Spinner.class.getName()
                .contentEquals(node.getClassName()) && description.contentEquals(CatalogScreenEvidence.nodeName(node)));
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
