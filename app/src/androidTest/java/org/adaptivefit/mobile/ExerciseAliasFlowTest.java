package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.TrafficStats;
import android.os.Bundle;
import android.os.Process;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.adaptivefit.mobile.ExerciseAliasRules.Link;

public final class ExerciseAliasFlowTest extends Instrumentation {
    private static final String LABEL = "Moon Arc", A = "레그 프레스", B = "벤치 프레스";
    private CatalogScreenEvidence ui;
    private String phase;
    private Context context;
    private Activity screen;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase");
        ui = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        context = getTargetContext();
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        long tx = TrafficStats.getUidTxBytes(Process.myUid());
        try (ExerciseAliasStore aliases = new ExerciseAliasStore(context);
             WorkoutStore workouts = new WorkoutStore(context)) {
            switch (phase) {
                case "cancel" -> cancel(aliases);
                case "remember" -> remember(aliases);
                case "restart" -> restart(aliases, workouts);
                case "upgrade" -> upgrade(aliases, workouts);
                default -> throw new AssertionError("phase");
            }
            long after = TrafficStats.getUidTxBytes(Process.myUid());
            check(tx >= 0 && tx == after, "unexpected UID bytes " + tx + " to " + after);
            result.putString("stream", "PASS " + phase + " UID " + Process.myUid() + " tx " + tx + " to " + after);
            code = Activity.RESULT_OK;
        } catch (Throwable error) {
            ui.captureFailure("alias-" + phase, error);
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(error));
        } finally {
            if (screen != null) runOnMainSync(screen::finish);
        }
        finish(code, result);
    }

    private File aliasFile() {
        return new File(context.getDataDir(), "databases/" + ExerciseAliasStore.FILE);
    }

    private void upgrade(ExerciseAliasStore aliases, WorkoutStore workouts) throws Exception {
        check(!aliasFile().exists() && aliases.read().isEmpty(), "new storage on upgrade");
        check(count(workouts) == 1, "v6 fixture");
        check(aliases.change(LABEL, null, "펙덱 플라이"), "link v6 entry");
        check("펙덱 플라이".equals(readPlate(workouts).exercise), "same saved v6 key");
        check(count(workouts) == 1, "candidate changed history");
        check(aliases.change(LABEL, new Link(LABEL, "펙덱 플라이"), null), "unlink v6");
    }

    private long count(WorkoutStore workouts) {
        return workouts.read((db, version) -> db == null ? 0L : DatabaseUtils.queryNumEntries(db, "actual"));
    }

    private void select() throws Exception {
        screen = startActivitySync(MainActivity.forRecording(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Intent data = new Intent().putExtra(CameraSelectionActivity.EXTRA_EXERCISE, A);
        ActivityMonitor camera = addMonitor(CameraSelectionActivity.class.getName(),
                new ActivityResult(Activity.RESULT_OK, data), true);
        try {
            ui.ui(() -> button(root(), context.getString(R.string.camera_entry)).performClick());
            ui.await(() -> ui.ui(() -> root().findViewWithTag("alias_remember")), "remember at setup");
        } finally {
            removeMonitor(camera);
        }
    }

    private void cancel(ExerciseAliasStore aliases) throws Exception {
        check(!aliasFile().exists(), "requires clean install");
        select();
        editLabel();
        tapButton(android.R.string.cancel);
        waitForIdleSync();
        check(aliases.read().isEmpty() && !aliasFile().exists(), "cancel created storage");
    }

    private void remember(ExerciseAliasStore aliases) throws Exception {
        check(aliases.read().isEmpty() && !aliasFile().exists(), "cancel persisted across restart");
        select();
        ui.ui(() -> {
            List<EditText> fields = new ArrayList<>();
            collect(root(), fields);
            fields.get(0).setText("30");
            fields.get(1).setText("10");
            return button(root(), context.getString(R.string.start_sets)).performClick();
        });
        check(ui.ui(() -> root().findViewWithTag(10) != null && root().findViewWithTag("alias_remember") != null),
                "remember after setup");
        editLabel();
        typeLabel("Moon Arc SERIAL 87362941");
        tap(R.string.alias_save);
        ui.window(nodes -> CatalogScreenEvidence.find(nodes, n -> n.isEditable() && n.getError() != null) != null,
                "reject serial before opening storage");
        check(!aliasFile().exists(), "invalid input created storage");
        typeLabel(LABEL);
        // Fail the first open without touching workouts.db, then simulate an interrupted v0 creation.
        File file = aliasFile();
        check(file.mkdir(), "block first create");
        tap(R.string.alias_save);
        ui.window(nodes -> CatalogScreenEvidence.find(nodes, n -> n.isEditable() && n.getError() != null
                && LABEL.contentEquals(n.getText())) != null, "input retained");
        check(file.delete(), "remove synthetic obstruction");
        try (SQLiteDatabase empty = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            check(empty.getVersion() == 0, "interrupted version");
        }
        tap(R.string.alias_save);
        ui.await(() -> new Link(LABEL, A).equals(aliases.read().get("moonarc")) ? true : null, "saved");
        check(!aliases.change("m OON arc", null, B), "silent overwrite");
    }

    private void editLabel() throws Exception {
        ui.ui(() -> root().findViewWithTag("alias_remember").performClick());
        typeLabel(LABEL);
    }

    private void typeLabel(String value) throws Exception {
        List<AccessibilityNodeInfo> nodes = ui.window(list ->
                CatalogScreenEvidence.find(list, AccessibilityNodeInfo::isEditable) != null
                        && CatalogScreenEvidence.named(list, context.getString(R.string.alias_save)) != null, "editor");
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        check(CatalogScreenEvidence.find(nodes, AccessibilityNodeInfo::isEditable)
                .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args), "enter label");
        waitForIdleSync();
    }

    private void restart(ExerciseAliasStore aliases, WorkoutStore workouts) throws Exception {
        screen = startActivitySync(new Intent(context, ExerciseCatalogActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        check(A.equals(readPlate(workouts).exercise) && count(workouts) == 0, "restart and candidate");
        workouts.setExerciseHidden(A, true);
        check(readPlate(workouts) == ExerciseNameMatcher.Result.HIDDEN, "hidden target");
        check(!ExerciseCatalog.isVisible(workouts.catalogForScreen(), A), "auto restore");
        workouts.setExerciseHidden(A, false);
        SQLiteDatabase db = aliases.getWritableDatabase();
        db.execSQL("CREATE TRIGGER synthetic BEFORE UPDATE ON links BEGIN SELECT RAISE(ABORT,'fixture'); END");
        manage(A);
        tap(R.string.alias_change);
        tap(B);
        tapButton(R.string.alias_change);
        named(context.getString(R.string.feedback_retry));
        check(A.equals(readPlate(workouts).exercise), "failed replacement");
        db.execSQL("DROP TRIGGER synthetic");
        tap(R.string.feedback_retry);
        waitForIdleSync();
        check(B.equals(readPlate(workouts).exercise), "changed target");
        check(!aliases.change(LABEL, new Link(LABEL, A), null), "stale removal");
        manage(B);
        tap(R.string.alias_remove);
        tapButton(R.string.alias_remove);
        waitForIdleSync();
        check(aliases.read().isEmpty() && readPlate(workouts).exercise == null && count(workouts) == 0, "unlink");
        db.execSQL("INSERT INTO links VALUES('Moon Arc', ?),('MOONARC', ?)", new Object[]{A, B});
        try {
            aliases.read();
            throw new AssertionError("conflicting labels accepted");
        } catch (android.database.sqlite.SQLiteException expected) {
            check(DatabaseUtils.queryNumEntries(db, "links") == 2, "conflict erased data");
        }
        db.execSQL("DELETE FROM links");
        db.setVersion(2);
        try (ExerciseAliasStore unsupported = new ExerciseAliasStore(context)) {
            unsupported.change(LABEL, null, A);
            throw new AssertionError("unsupported schema overwritten");
        } catch (android.database.sqlite.SQLiteException expected) {
            check(db.getVersion() == 2 && DatabaseUtils.queryNumEntries(db, "links") == 0,
                    "unsupported version mutated");
        } finally {
            db.setVersion(1);
        }
    }

    private void manage(String target) throws Exception {
        ui.await(() -> ui.ui(() -> screen.hasWindowFocus() ? root().findViewWithTag("alias_manage") : null), "My");
        ui.ui(() -> root().findViewWithTag("alias_manage").performClick());
        tap(context.getString(R.string.alias_pair, LABEL, target));
    }

    private ExerciseNameMatcher.Result readPlate(WorkoutStore workouts) throws Exception {
        Bitmap image = Bitmap.createBitmap(1200, 440, Bitmap.Config.ARGB_8888);
        try (TextRecognizer reader = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build())) {
            Canvas canvas = new Canvas(image);
            canvas.drawColor(Color.WHITE);
            Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
            ink.setTextSize(110);
            canvas.drawText("MOON ARC", 40, 160, ink);
            ink.setTextSize(64);
            canvas.drawText("SERIAL 87362941", 40, 360, ink);
            Text text = Tasks.await(reader.process(InputImage.fromBitmap(image, 0)), 30, TimeUnit.SECONDS);
            check(text.getText().contains("87362941"), "synthetic serial missing");
            return CameraSelectionActivity.readCatalogName(context, text, workouts.catalogForScreen());
        } finally {
            image.recycle();
        }
    }

    private View root() { return screen.getWindow().getDecorView(); }

    private static void collect(View view, List<EditText> fields) {
        if (view instanceof EditText input) fields.add(input);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), fields);
        }
    }

    private static Button button(View view, String title) {
        if (view instanceof Button b && title.contentEquals(b.getText())) return b;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = button(group.getChildAt(i), title);
                if (found != null) return found;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo named(String title) throws Exception {
        return CatalogScreenEvidence.named(ui.window(nodes -> CatalogScreenEvidence.named(nodes, title) != null,
                title), title);
    }

    private void tapButton(int id) throws Exception {
        String name = context.getString(id);
        java.util.function.Predicate<AccessibilityNodeInfo> button = node ->
                name.equalsIgnoreCase(String.valueOf(node.getText())) && node.isClickable()
                        && "android.widget.Button".contentEquals(node.getClassName());
        List<AccessibilityNodeInfo> nodes = ui.window(list -> CatalogScreenEvidence.find(list, button) != null, name);
        check(CatalogScreenEvidence.find(nodes, button).performAction(AccessibilityNodeInfo.ACTION_CLICK), name);
        waitForIdleSync();
    }

    private void tap(int id) throws Exception { tap(context.getString(id)); }

    private void tap(String title) throws Exception {
        AccessibilityNodeInfo node = named(title);
        while (node != null && !node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
            node = node.getParent();
        }
        check(node != null && node.performAction(AccessibilityNodeInfo.ACTION_CLICK), title);
        waitForIdleSync();
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
