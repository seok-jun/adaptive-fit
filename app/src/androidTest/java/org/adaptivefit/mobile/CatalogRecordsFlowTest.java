package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.adaptivefit.mobile.ExerciseRecordsData.Category;

public final class CatalogRecordsFlowTest extends Instrumentation {
    private final ZoneId zone = ZoneId.systemDefault();
    private final LocalDate today = LocalDate.now(zone);
    private ExerciseRecordsActivity page;
    private String theme, font;
    private static final String WEIGHT = "Synthetic Catalog Lift";
    private static final String TYPE = "Recovery Ride";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args == null ? "" : args.getString("theme", "");
        font = args == null ? "" : args.getString("font", "");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        Context context = getTargetContext();
        try (WorkoutStore store = new WorkoutStore(context)) {
            File file = context.getDatabasePath("workouts.db");
            check(!file.exists(), "requires a fresh synthetic installation");
            for (int version = 2; version <= 5; version++) checkLegacy(context, store, file, version);
            store.setWriteAheadLoggingEnabled(true);
            SQLiteDatabase writer = store.getWritableDatabase();
            checkTyped(context, store, writer);
            String snapshot = checkSnapshot(context, writer);
            result.putString("stream", "PASS legacy reports, scoped cardio, category nodes, evidence and WAL snapshot"
                    + " API " + Build.VERSION.SDK_INT + "\n" + snapshot);
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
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

    private void checkLegacyReport(Context context, int version) {
        ExerciseRecordsData data = new ExerciseRecordsRepository(context, new GoalAchievementRecords()).read(today, zone);
        check(data.categories.equals(Arrays.asList(Category.CARDIO_ALL, Category.CARDIO_UNSPECIFIED)),
                "legacy category order");
        checkCardio(data.cardio(Category.CARDIO_ALL), 5, 5, version >= 3);
        checkCardio(data.cardio(Category.CARDIO_UNSPECIFIED), 5, 5, false);
        open(ExerciseRecordsActivity.intent(context));
        click("records_cardio");
        requireTag("records_cardio_total");
        runOnMainSync(() -> check((find("records_cardio_goal_day") != null) == (version >= 3), "legacy goal verdict"));
        click("records_cardio_unspecified");
        requireTag("records_cardio_total");
        runOnMainSync(() -> check(find("records_cardio_goal_day") == null, "legacy scope inherited goal"));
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
        runOnMainSync(() -> {
            check(find("records_cardio").isSelected() && find("records_cardio_goal_day") != null,
                    "cardio evidence enters all with a goal");
            ViewGroup tabs = (ViewGroup) find("records_weight").getParent();
            assertTab(tabs, 0, "웨이트", false);
            assertTab(tabs, 1, "유산소 전체", true);
            assertTab(tabs, 4, TYPE, false);
            assertTab(tabs, 5, "종류 없음", false);
        });
        capture("records-all");
        click("records_clear");
        runOnMainSync(() -> check(find("records_evidence_banner") == null && find("records_cardio").isSelected()
                && find("records_cardio_period") != null, "clearing evidence preserves category and period"));
        String typeTag = "records_cardio_type_" + extra;
        scrollToAndTapType(typeTag);
        assertVisibleType(typeTag);
        runOnMainSync(() -> check(find("records_cardio_type_" + extra).isSelected()
                && find("records_cardio_goal_day") == null && find("records_evidence_banner") == null,
                "scope has neither goal nor mixed evidence"));
        capture("records-type");
        Activity old = page;
        Instrumentation.ActivityMonitor monitor = addMonitor(ExerciseRecordsActivity.class.getName(), null, false);
        try {
            runOnMainSync(old::recreate);
            Activity recreated = waitForMonitorWithTimeout(monitor, 5000);
            check(recreated instanceof ExerciseRecordsActivity && recreated != old, "expected recreated activity");
            page = (ExerciseRecordsActivity) recreated;
            requireTag(typeTag);
            assertVisibleType(typeTag);
            capture("records-type-restored");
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
        ExerciseRecordsData before = repository.read(today, zone, evidence);
        check(committed.get(), "writer did not reach the interval between reads");
        check(before.exercise(WEIGHT).part == ExerciseBodyPart.SHOULDER
                && before.exercise(WEIGHT).latestSession.size() == 1, "snapshot mixed updated weight metadata");
        check(before.cardio(Category.CARDIO_ALL).total() == 30 && !before.categories.contains(Category.cardio(19L))
                && before.cardioCitationDates().equals(Collections.singletonMap(21L, today))
                && todayTarget(before) == 25, "snapshot mixed updated cardio facts");

        ExerciseRecordsData after = repository.read(today, zone, evidence);
        Map<Long, LocalDate> citations = new HashMap<>(before.cardioCitationDates());
        citations.put(36L, today);
        check(after.exercise(WEIGHT).part == ExerciseBodyPart.CORE
                && after.exercise(WEIGHT).latestSession.size() == 2, "next snapshot missed committed weight data");
        check(after.cardio(Category.CARDIO_ALL).total() == 34 && after.categories.contains(Category.cardio(19L))
                && after.cardioCitationDates().equals(citations) && todayTarget(after) == 35,
                "next snapshot missed committed cardio data");
        String path = Build.VERSION.SDK_INT >= 35 ? "beginTransactionReadOnly" : "SAVEPOINT records_read";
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

    private void assertTab(ViewGroup tabs, int index, String name, boolean selected) {
        View child = tabs.getChildAt(index);
        AccessibilityNodeInfo node = child.createAccessibilityNodeInfo();
        check(name.contentEquals(node.getText()) && "android.widget.Button".contentEquals(node.getClassName())
                && node.isClickable() && node.isSelected() == selected, "category accessibility: " + name);
        int touch = Foundation.size(page, R.dimen.touch);
        check(child.getWidth() >= touch && child.getHeight() >= touch
                && (index == 0 || tabs.getChildAt(index - 1).getRight() <= child.getLeft()),
                "category touch size/order: " + name);
    }

    private void scrollToAndTapType(String tag) {
        Rect viewport = new Rect();
        runOnMainSync(() -> visibleBounds((View) find(tag).getParent().getParent(), viewport));
        check(!viewport.isEmpty(), "category viewport");
        for (int attempt = 0; attempt < 6; attempt++) {
            Rect visible = new Rect();
            AtomicBoolean scrolled = new AtomicBoolean();
            runOnMainSync(() -> {
                View tab = find(tag);
                HorizontalScrollView scroll = (HorizontalScrollView) tab.getParent().getParent();
                scrolled.set(scroll.getScrollX() > 0);
                visibleBounds(tab, visible);
            });
            if (attempt > 0 && scrolled.get() && visible.width() >= Foundation.size(page, R.dimen.touch)) {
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

    private void assertVisibleType(String tag) {
        waitForIdleSync();
        runOnMainSync(() -> {
            TextView tab = (TextView) find(tag);
            Rect visible = new Rect();
            visibleBounds(tab, visible);
            Rect viewport = new Rect();
            visibleBounds((View) tab.getParent().getParent(), viewport);
            AccessibilityNodeInfo node = tab.createAccessibilityNodeInfo();
            check(tab.isSelected() && node.isSelected() && node.isVisibleToUser() && TYPE.contentEquals(node.getText())
                    && viewport.contains(visible) && visible.width() == tab.getWidth()
                    && visible.height() == tab.getHeight(), "selected type name must fit inside visible category viewport");
            for (int line = 0; line < tab.getLayout().getLineCount(); line++) {
                check(tab.getLayout().getEllipsisCount(line) == 0, "selected category name is ellipsized");
            }
        });
    }

    private static void visibleBounds(View view, Rect bounds) {
        if (!view.getLocalVisibleRect(bounds)) {
            bounds.setEmpty();
            return;
        }
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        bounds.offset(location[0], location[1]);
    }

    private void capture(String name) throws Exception {
        if (theme.isEmpty()) return;
        Configuration config = page.getResources().getConfiguration();
        boolean dark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        check((dark ? "dark" : "light").equals(theme), "device theme argument");
        check(Math.abs(config.fontScale - ("large".equals(font) ? 2f : 1f)) < .01f, "expected font scale");
        SystemClock.sleep(250);
        Bitmap bitmap = getUiAutomation().takeScreenshot();
        check(bitmap != null, "screenshot unavailable");
        File directory = new File(getTargetContext().getCacheDir(), "exercise-catalog");
        check(directory.isDirectory() || directory.mkdirs(), "screenshot directory");
        File image = new File(directory, name + "-" + theme + ("large".equals(font) ? "-large" : "") + ".png");
        try (FileOutputStream out = new FileOutputStream(image)) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out), "screenshot write");
        } finally {
            bitmap.recycle();
        }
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

    private void requireTag(String tag) {
        long end = SystemClock.elapsedRealtime() + 5000;
        do {
            AtomicBoolean present = new AtomicBoolean();
            runOnMainSync(() -> present.set(find(tag) != null));
            if (present.get()) return;
            SystemClock.sleep(40);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("missing " + tag);
    }

    private void click(String tag) {
        requireTag(tag);
        runOnMainSync(() -> check(find(tag).performClick(), tag));
        waitForIdleSync();
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
