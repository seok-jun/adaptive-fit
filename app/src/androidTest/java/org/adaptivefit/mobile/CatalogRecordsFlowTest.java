package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.adaptivefit.mobile.ExerciseRecordsData.Category;

public final class CatalogRecordsFlowTest extends Instrumentation {
    private final ZoneId zone = ZoneId.systemDefault();
    private final LocalDate today = LocalDate.now(zone);
    private ExerciseRecordsActivity page;
    private CatalogScreenEvidence visual;
    private static final String WEIGHT = "Synthetic Catalog Lift";
    private static final String TYPE = "Recovery Ride";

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
            File file = context.getDatabasePath("workouts.db");
            check(!file.exists(), "requires a fresh synthetic installation");
            for (int version = 2; version <= 5; version++) {
                visual.record("Legacy report v" + version);
                checkLegacy(context, store, file, version);
            }
            store.setWriteAheadLoggingEnabled(true);
            SQLiteDatabase writer = store.getWritableDatabase();
            visual.record("Typed category report");
            checkTyped(context, store, writer);
            String snapshot = checkSnapshot(context, writer);
            result.putString("stream", "PASS legacy reports, scoped cardio, category nodes, evidence and WAL snapshot"
                    + " API " + Build.VERSION.SDK_INT + "\n" + snapshot + visual.report());
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            visual.captureFailure("records-flow-failure", failure);
            result.putString("stream", "FAIL " + android.util.Log.getStackTraceString(failure));
        } finally {
            closePage();
        }
        finish(code, result);
    }

    private void checkLegacy(Context context, WorkoutStore store, File file, int version) throws Exception {
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            LegacyWorkoutFixture.create(db, version);
            db.execSQL("INSERT INTO workout_session VALUES(3,'cardio','legacy-cardio',?,5)",
                    new Object[]{millis(today)});
            if (version >= 3) {
                db.execSQL("INSERT INTO daily_goal(day,kind,exercise,reps,sets,minutes) VALUES(?,'cardio','',0,0,4)",
                        new Object[]{today.toString()});
            }
        }
        byte[] before = Files.readAllBytes(file.toPath());
        checkLegacyReport(context, version);
        check(Arrays.equals(before, Files.readAllBytes(file.toPath())), "legacy report wrote schema " + version);
        check(store.getWritableDatabase().getVersion() == 6, "legacy migration");
        checkLegacyReport(context, version);
        store.close();
        check(context.deleteDatabase("workouts.db"), "remove isolated legacy fixture");
    }

    private void checkLegacyReport(Context context, int version) throws Exception {
        ExerciseRecordsData data = new ExerciseRecordsRepository(context, new GoalAchievementRecords()).read(today, zone);
        check(data.categories.equals(Arrays.asList(Category.CARDIO_ALL, Category.CARDIO_UNSPECIFIED)),
                "legacy category order");
        checkCardio(data.cardio(Category.CARDIO_ALL), 5, 5, version >= 3);
        checkCardio(data.cardio(Category.CARDIO_UNSPECIFIED), 5, 5, false);
        open(ExerciseRecordsActivity.intent(context));
        click("records_cardio");
        requireTag("records_cardio_total");
        check(visual.ui(() -> find("records_cardio_goal_day") != null) == (version >= 3), "legacy goal verdict");
        click("records_cardio_unspecified");
        requireTag("records_cardio_total");
        check(visual.ui(() -> find("records_cardio_goal_day") == null), "legacy scope inherited goal");
        closePage();
    }

    private void checkTyped(Context context, WorkoutStore store, SQLiteDatabase writer) throws Exception {
        store.registerExercise(WEIGHT, ExerciseBodyPart.SHOULDER, BigDecimal.TEN, 10);
        store.record(WEIGHT, BigDecimal.TEN, 7, 2);
        long extra = store.registerCardioType(TYPE);
        LocalDate previousWeek = ExerciseRecordsData.mondayOf(today).minusWeeks(1);
        insertCardio(writer, 21, today, 10, extra);
        insertCardio(writer, 22, today, 15, 2L);
        insertCardio(writer, 23, today, 5, null);
        insertCardio(writer, 24, previousWeek, 7, 3L);
        new DailyGoals(store).save(null, today, new DailyCoach.Target(null, 0, 0, 25));

        ExerciseRecordsData data = new ExerciseRecordsRepository(context, new GoalAchievementRecords()).read(today, zone);
        check(data.categories.equals(Arrays.asList(Category.WEIGHT, Category.CARDIO_ALL, Category.cardio(2L),
                Category.cardio(3L), Category.cardio(extra), Category.CARDIO_UNSPECIFIED)), "typed category order");
        checkCardio(data.cardio(Category.CARDIO_ALL), 30, 10, true);
        checkCardio(data.cardio(Category.cardio(extra)), 10, 10, false);
        checkCardio(data.cardio(Category.cardio(2L)), 15, 15, false);
        checkCardio(data.cardio(Category.CARDIO_UNSPECIFIED), 5, 5, false);
        check(data.cardioStart(Category.cardio(3L)).equals(previousWeek), "historical type starts at latest actual week");

        open(ExerciseRecordsActivity.evidenceIntent(context, null, today, new long[]{21, 22, 24, 99}));
        requireTag("records_evidence_banner");
        SystemClock.sleep(150);
        check(visual.ui(() -> find("records_cardio").isSelected() && find("records_cardio_goal_day") != null),
                "cardio evidence enters all with a goal");
        List<TabState> tabs = visual.ui(() -> {
            ViewGroup row = (ViewGroup) find("records_weight").getParent();
            List<TabState> states = new ArrayList<>();
            for (int i = 0; i < row.getChildCount(); i++) states.add(tabState(row, i));
            return states;
        });
        assertTab(tabs.get(0), "웨이트", false);
        assertTab(tabs.get(1), "유산소 전체", true);
        assertTab(tabs.get(4), TYPE, false);
        assertTab(tabs.get(5), "종류 없음", false);
        visual.capture(page, "records-all");
        click("records_clear");
        check(visual.ui(() -> find("records_evidence_banner") == null && find("records_cardio").isSelected()
                && find("records_cardio_period") != null), "clearing evidence preserves category and period");
        String typeTag = "records_cardio_type_" + extra;
        scrollToAndTapType(typeTag);
        assertVisibleType(typeTag);
        check(visual.ui(() -> find(typeTag).isSelected() && find("records_cardio_goal_day") == null
                && find("records_evidence_banner") == null), "scope has neither goal nor mixed evidence");
        visual.capture(page, "records-type");
        Activity old = page;
        Instrumentation.ActivityMonitor monitor = addMonitor(ExerciseRecordsActivity.class.getName(), null, false);
        try {
            runOnMainSync(old::recreate);
            Activity recreated = waitForMonitorWithTimeout(monitor, 5000);
            check(recreated instanceof ExerciseRecordsActivity && recreated != old, "expected recreated activity");
            page = (ExerciseRecordsActivity) recreated;
            requireTag(typeTag);
            assertVisibleType(typeTag);
            visual.capture(page, "records-type-restored");
        } finally {
            removeMonitor(monitor);
        }
        closePage();
    }

    private String checkSnapshot(Context context, SQLiteDatabase writer) {
        Set<Long> evidence = new HashSet<>(Arrays.asList(21L, 36L));
        AtomicBoolean committed = new AtomicBoolean();
        ExerciseRecordsRepository repository = new ExerciseRecordsRepository(context, new GoalAchievementRecords(), () -> {
            if (!committed.compareAndSet(false, true)) return;
            writer.beginTransaction();
            try {
                writer.execSQL("UPDATE exercise_catalog SET body_part='CORE' WHERE name=?", new Object[]{WEIGHT});
                writer.execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at,session_id) "
                        + " SELECT exercise,weight,9,0,recorded_at,session_id FROM actual WHERE exercise=? LIMIT 1",
                        new Object[]{WEIGHT});
                writer.execSQL("INSERT INTO cardio_type(id,name) VALUES(19,'Synthetic Type')");
                insertCardio(writer, 36, today, 4, 19L);
                writer.execSQL("UPDATE daily_goal SET minutes=35 WHERE kind='cardio' AND day=?",
                        new Object[]{today.toString()});
                writer.setTransactionSuccessful();
            } finally {
                writer.endTransaction();
            }
        });
        String path = Build.VERSION.SDK_INT >= 35 ? "beginTransactionReadOnly" : "SAVEPOINT records_read";
        visual.record("Reading the WAL snapshot through " + path);
        ExerciseRecordsData before = repository.read(today, zone, evidence);
        visual.record("First snapshot: " + facts(before));
        check(committed.get(), "writer did not reach the interval between reads");
        check(before.exercise(WEIGHT).part == ExerciseBodyPart.SHOULDER
                && before.exercise(WEIGHT).latestSession.size() == 1, "snapshot mixed updated weight metadata");
        check(before.cardio(Category.CARDIO_ALL).total() == 30 && !before.categories.contains(Category.cardio(19L))
                && before.cardioCitationDates().equals(Collections.singletonMap(21L, today))
                && todayTarget(before) == 25, "snapshot mixed updated cardio facts");

        ExerciseRecordsData after = repository.read(today, zone, evidence);
        visual.record("Second snapshot: " + facts(after));
        Map<Long, LocalDate> citations = new HashMap<>(before.cardioCitationDates());
        citations.put(36L, today);
        check(after.exercise(WEIGHT).part == ExerciseBodyPart.CORE
                && after.exercise(WEIGHT).latestSession.size() == 2, "next snapshot missed committed weight data");
        check(after.cardio(Category.CARDIO_ALL).total() == 34 && after.categories.contains(Category.cardio(19L))
                && after.cardioCitationDates().equals(citations) && todayTarget(after) == 35,
                "next snapshot missed committed cardio data");
        return path + "\nBefore commit visible: " + facts(before) + "\nAfter commit visible: " + facts(after);
    }

    private String facts(ExerciseRecordsData data) {
        ExerciseRecordsData.Exercise weight = data.exercise(WEIGHT);
        return "part=" + weight.part + ", sets=" + weight.latestSession.size() + ", types=" + data.categories
                + ", cardio minutes=" + data.cardio(Category.CARDIO_ALL).total() + ", target=" + todayTarget(data)
                + ", cited dates=" + data.cardioCitationDates();
    }

    private int todayTarget(ExerciseRecordsData data) {
        return data.cardio(Category.CARDIO_ALL).days().stream().filter(day -> today.equals(day.date()))
                .findFirst().get().target();
    }

    private long millis(LocalDate day) { return day.atStartOfDay(zone).toInstant().toEpochMilli(); }

    private void insertCardio(SQLiteDatabase db, long id, LocalDate day, int minutes, Long type) {
        db.execSQL("INSERT INTO workout_session(id,kind,request_key,ended_at,cardio_minutes,cardio_type_id)"
                + " VALUES(?,'cardio',?,?,?,?)", new Object[]{id, "synthetic-" + id, millis(day), minutes, type});
    }

    private static void checkCardio(ExerciseRecordsData.Cardio report, long minutes, double average, boolean goal) {
        check(report != null && report.total() == minutes && Double.valueOf(average).equals(report.average())
                && report.days().stream().anyMatch(day -> day.target() != null) == goal, "cardio report values");
    }

    private record TabState(String name, boolean button, boolean selected, boolean touchAndOrder) {}

    private TabState tabState(ViewGroup tabs, int index) {
        View child = tabs.getChildAt(index);
        AccessibilityNodeInfo node = child.createAccessibilityNodeInfo();
        int touch = Foundation.size(page, R.dimen.touch);
        return new TabState(String.valueOf(node.getText()), "android.widget.Button".contentEquals(node.getClassName())
                && node.isClickable(), node.isSelected(), child.getWidth() >= touch && child.getHeight() >= touch
                && (index == 0 || tabs.getChildAt(index - 1).getRight() <= child.getLeft()));
    }

    private static void assertTab(TabState tab, String name, boolean selected) {
        check(name.equals(tab.name()) && tab.button() && tab.selected() == selected, "category accessibility: " + tab);
        check(tab.touchAndOrder(), "category touch size/order: " + tab);
    }

    private record TapTarget(Rect visible, int scrollX) {}

    private void scrollToAndTapType(String tag) throws Exception {
        Rect viewport = visual.ui(() -> CatalogScreenEvidence.bounds((View) find(tag).getParent().getParent()));
        check(!viewport.isEmpty(), "category viewport");
        for (int attempt = 0; attempt < 6; attempt++) {
            TapTarget target = visual.ui(() -> {
                View tab = find(tag);
                HorizontalScrollView scroll = (HorizontalScrollView) tab.getParent().getParent();
                return new TapTarget(CatalogScreenEvidence.bounds(tab), scroll.getScrollX());
            });
            Rect visible = target.visible();
            if (attempt > 0 && target.scrollX() > 0 && visible.width() >= Foundation.size(page, R.dimen.touch)) {
                long now = SystemClock.uptimeMillis();
                pointer(now, MotionEvent.ACTION_DOWN, visible.centerX(), visible.centerY());
                pointer(now, MotionEvent.ACTION_UP, visible.centerX(), visible.centerY());
                waitForIdleSync();
                return;
            }
            long down = SystemClock.uptimeMillis();
            float start = viewport.right - viewport.width() * .10f;
            float distance = viewport.width() * .72f;
            pointer(down, MotionEvent.ACTION_DOWN, start, viewport.centerY());
            for (int step = 1; step <= 12; step++) {
                SystemClock.sleep(25);
                pointer(down, MotionEvent.ACTION_MOVE, start - distance * step / 12, viewport.centerY());
            }
            // Finish the drag at rest so a fling cannot consume the next tap.
            SystemClock.sleep(150);
            pointer(down, MotionEvent.ACTION_MOVE, start - distance, viewport.centerY());
            pointer(down, MotionEvent.ACTION_UP, start - distance, viewport.centerY());
            SystemClock.sleep(350);
        }
        throw new AssertionError("could not swipe to " + tag);
    }

    private void pointer(long down, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        try {
            sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private record TypeVisibility(String name, boolean selected, boolean visibleToUser, int scrollX, Rect viewport,
                                  Rect button, List<Rect> lines, boolean completeText) {}

    private void assertVisibleType(String tag) throws Exception {
        waitForIdleSync();
        TypeVisibility state = visual.await(() -> visual.ui(() -> {
            TextView tab = (TextView) find(tag);
            if (tab == null || !page.hasWindowFocus() || !tab.isLaidOut() || tab.isLayoutRequested()
                    || tab.getLayout() == null) return null;
            HorizontalScrollView scroll = (HorizontalScrollView) tab.getParent().getParent();
            Rect viewport = CatalogScreenEvidence.bounds(scroll);
            int[] origin = new int[2];
            scroll.getLocationOnScreen(origin);
            if (scroll.getClipToPadding() && !viewport.intersect(origin[0] + scroll.getPaddingLeft(),
                    origin[1] + scroll.getPaddingTop(), origin[0] + scroll.getWidth() - scroll.getPaddingRight(),
                    origin[1] + scroll.getHeight() - scroll.getPaddingBottom())) viewport.setEmpty();
            Rect button = CatalogScreenEvidence.bounds(tab);
            AccessibilityNodeInfo node = tab.createAccessibilityNodeInfo();
            tab.getLocationOnScreen(origin);
            int x = origin[0] + tab.getCompoundPaddingLeft() - tab.getScrollX();
            int y = origin[1] + tab.getTotalPaddingTop() - tab.getScrollY();
            Layout layout = tab.getLayout();
            List<Rect> lines = new ArrayList<>();
            boolean complete = TYPE.contentEquals(layout.getText());
            for (int line = 0; line < layout.getLineCount(); line++) {
                if (layout.getEllipsisCount(line) != 0) complete = false;
                lines.add(new Rect(x + (int) Math.floor(layout.getLineLeft(line)), y + layout.getLineTop(line),
                        x + (int) Math.ceil(layout.getLineRight(line)), y + layout.getLineBottom(line)));
            }
            complete &= !lines.isEmpty() && layout.getLineEnd(lines.size() - 1) == TYPE.length();
            return new TypeVisibility(String.valueOf(node.getText()), tab.isSelected() && node.isSelected(),
                    node.isVisibleToUser(), scroll.getScrollX(), viewport, button, lines, complete);
        }), "selected category layout " + tag);
        visual.record(state.toString());
        check(state.selected() && state.visibleToUser() && TYPE.equals(state.name()) && state.completeText(),
                "selected category must expose the complete name");
        check(state.lines().stream().allMatch(line -> !line.isEmpty()
                        && state.viewport().contains(line) && state.button().contains(line)),
                "selected type name must fit inside visible category viewport");
    }

    private void open(Intent intent) {
        closePage();
        page = (ExerciseRecordsActivity) startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
    }

    private void closePage() {
        if (page == null) return;
        runOnMainSync(page::finish);
        waitForIdleSync();
        page = null;
    }

    private View find(String tag) {
        return page.getWindow().getDecorView().findViewWithTag(tag);
    }

    private void requireTag(String tag) throws Exception {
        visual.await(() -> visual.ui(() -> find(tag)), "missing " + tag);
    }

    private void click(String tag) throws Exception {
        requireTag(tag);
        check(visual.ui(() -> find(tag).performClick()), tag);
        waitForIdleSync();
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
