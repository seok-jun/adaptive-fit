package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.res.Configuration;
import android.database.DatabaseUtils;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZonedDateTime;

import static org.adaptivefit.mobile.CatalogScreenEvidence.check;

/** Fresh synthetic API 36 install. Compare daily work, weekly goals and the saved rows separately. */
public final class WorkoutProgressFlowTest extends Instrumentation {
    private static final String LEG = "레그 프레스";
    private static final BigDecimal KG = BigDecimal.valueOf(80);
    private DashboardActivity home;
    private MainActivity input;
    private CatalogScreenEvidence screen;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        screen = new CatalogScreenEvidence(this, args);
        start();
    }

    @Override public void onStart() {
        var clock = DashboardActivity.clock;
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try (WorkoutStore store = new WorkoutStore(getTargetContext())) {
            check(!getTargetContext().getDatabasePath("workouts.db").exists(), "requires empty synthetic app");
            home = DashboardHomeFlowTest.launch(this);
            Configuration config = home.getResources().getConfiguration();
            screen.record(config.screenWidthDp + "dp font=" + config.fontScale + " night="
                    + ((config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES));
            label("한 세트부터 시작해요.");
            tag(home, "goal_achievement_empty");
            check(screen.ui(() -> root(home).findViewWithTag("goal_achievement_average") == null),
                    "no percentage without goals");
            capture("first");

            store.configure(LEG, KG, 8);
            new DailyGoals(store).save(LEG, LocalDate.now(), new DailyCoach.Target(KG, 8, 4, 0));
            for (int i = 0; i < 3; i++) store.record(LEG, KG, 8, 0);
            runOnMainSync(home::refresh);
            verify(store, 3, 3, "partial");

            ActivityMonitor monitor = addMonitor(MainActivity.class.getName(), null, false);
            try {
                tap(tag(home, "home_weight"));
                input = (MainActivity) waitForMonitorWithTimeout(monitor, 5000);
                check(input != null, "resume weight");
            } finally {
                removeMonitor(monitor);
            }
            focus(input);
            View eight = tag(input, 8);
            runOnMainSync(() -> {
                eight.performClick();
                eight.performClick();
            });
            waitForIdleSync();
            check(screen.ui(() -> find(root(input), "이 종목 4세트 완료") != null), "one save for two clicks");
            screen.tap(input.findViewById(R.id.tab_home));
            focus(home);
            verify(store, 4, 4, "reached");

            tap(tag(home, "home_weight"));
            focus(input);
            tap(tag(input, "set_undo"));
            screen.tap(input.findViewById(R.id.tab_home));
            focus(home);
            verify(store, 3, 3, "undo");

            try (var row = store.latest(LEG)) {
                check(row.moveToFirst() && store.edit(WorkoutStore.SavedSet.from(row), KG, 7, 0), "edit last");
            }
            store.finishWeight(store.openWeight());
            runOnMainSync(home::refresh);
            verify(store, 3, 2, "corrected");
            tag(home, "home_today");
            screen.await(() -> screen.ui(() -> {
                TextView volume = home.findViewById(R.id.home_volume_metric);
                return volume != null && volume.getText().toString().contains("1,840") ? volume : null;
            }), "80 kg x (8 + 8 + 7)");

            ZonedDateTime nextWeek = ZonedDateTime.now().plusWeeks(1);
            DashboardActivity.clock = () -> nextWeek;
            runOnMainSync(home::refresh);
            label("다시 만나 반가워요!");
            label("이번 주에는 아직 기록이 없어요.");
            check(screen.ui(() -> ((TextView) home.findViewById(R.id.home_delta))
                    .getText().toString().contains("-1,840")), "neutral week-over-week decrease");
            capture("return");
            result.putString("stream", "PASS first, 3/4 → 4/4 → undo 3/4 → edit 2/4 with 3 actual sets, return"
                    + screen.report());
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            screen.captureFailure("progress", failure);
            result.putString("stream", "FAIL workout progress" + screen.report());
        } finally {
            DashboardActivity.clock = clock;
            if (input != null) runOnMainSync(input::finish);
            if (home != null) runOnMainSync(home::finish);
        }
        finish(status, result);
    }

    private void verify(WorkoutStore store, int sets, int met, String state) throws Exception {
        check(DatabaseUtils.queryNumEntries(store.getReadableDatabase(), "actual") == sets, state + " saved sets");
        TextView today = label("오늘 " + sets + "세트를 해냈어요");
        runOnMainSync(() -> HomeFolds.open(home));
        TextView row = label((met == 4 ? "목표 달성 " : "목표 충족 ") + met + "/4세트 · " + met * 25 + "%");
        check(screen.ui(() -> "goal_achievement_amount".equals(row.getTag())
                && (row.getCompoundDrawablesRelative()[0] != null) == (met == 4)
                && today.getCompoundDrawablesRelative()[0] != null), state + " goal and actual checks");
        screen.await(() -> screen.ui(() -> {
            TextView count = home.findViewById(R.id.home_sets_metric);
            return count != null && (sets + "세트").contentEquals(count.getText()) ? count : null;
        }), "weekly sets");
        screen.revealInScrollViewport(today);
        capture(state);
        screen.revealInScrollViewport(row);
        capture(state + "-goal");
        runOnMainSync(() -> ((ScrollView) home.findViewById(R.id.home_dashboard)).scrollTo(0, 0));
    }

    private void focus(Activity page) throws Exception {
        screen.await(() -> screen.ui(() -> page.hasWindowFocus() ? page : null), "focus " + page);
        waitForIdleSync();
    }

    private void tap(View view) throws Exception {
        screen.revealInScrollViewport(view);
        screen.tap(view);
    }

    private View root(Activity page) { return page.getWindow().getDecorView(); }

    private View tag(Activity page, Object tag) throws Exception {
        return screen.await(() -> screen.ui(() -> root(page).findViewWithTag(tag)), tag.toString());
    }

    private TextView label(String value) throws Exception {
        return screen.await(() -> screen.ui(() -> find(root(home), value)), value);
    }

    private TextView find(View view, String value) {
        if (!view.isShown()) return null;
        if (view instanceof TextView text && value.equals(text.getText().toString().replace("\u2060", ""))) return text;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView child = find(group.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }

    private void capture(String name) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(250);
        Bitmap image = getUiAutomation().takeScreenshot();
        try (var out = new FileOutputStream(new File(home.getCacheDir(), "progress-" + name + ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out), name);
        } finally {
            image.recycle();
        }
    }
}
