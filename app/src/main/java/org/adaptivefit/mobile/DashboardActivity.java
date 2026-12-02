package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class DashboardActivity extends Activity {
    interface CardCheck { void before(int card); }

    // The app uses the system clock and stored workout actuals. Instrumentation can
    // advance civil time and simulate an isolated calculation failure.
    static volatile Supplier<ZonedDateTime> clock = ZonedDateTime::now;
    static volatile CardCheck cardCheck = card -> {};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable midnight = this::refresh;
    private final BroadcastReceiver timeChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };
    private DashboardHomeView home;
    private int request;
    private boolean visible;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        home = new DashboardHomeView(this, state,
                () -> TopLevelTabs.open(this, TopLevelTabs.Tab.WORKOUT, true),
                day -> startActivity(FeedbackActivity.forDay(this, day)),
                () -> startActivity(ExerciseRecordsActivity.intent(this)),
                part -> startActivity(ExerciseRecordsActivity.bodyPartIntent(this, part)), this::refresh,
                () -> startActivity(new Intent(this, BodyDetailActivity.class)),
                () -> startActivity(new Intent(this, CoachSettingsActivity.class)),
                coaching -> startActivity(ExerciseRecordsActivity.evidenceIntent(this, coaching.exercise(),
                        coaching.date(), coaching.ids().stream().mapToLong(Long::longValue).toArray())));
        TopLevelTabs.show(this, home, TopLevelTabs.Tab.HOME, home::resetNavigation);
        TopLevelTabs.registerBack(this, this::backFromHome);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (TopLevelTabs.firstScreen(intent)) home.resetNavigation();
    }

    @SuppressLint("GestureBackNavigation") // API 33+ gestures use the registered platform callback.
    @Override public void onBackPressed() {
        backFromHome();
    }

    private void backFromHome() {
        TopLevelTabs.back(this, TopLevelTabs.Tab.HOME, false, null);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        home.save(state);
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeChanged, filter);
        visible = true;
        refresh();
    }

    @Override protected void onPause() {
        visible = false;
        main.removeCallbacks(midnight);
        unregisterReceiver(timeChanged);
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    void refresh() {
        if (!visible) return;
        int loading = ++request;
        ZonedDateTime now = clock.get();
        DashboardHomeData.Dates dates = new DashboardHomeData.Dates(now.toLocalDate(), now.getZone());
        home.showDate(dates);
        main.removeCallbacks(midnight);
        long delay = Duration.between(now, dates.today().plusDays(1).atStartOfDay(dates.zone())).toMillis();
        main.postDelayed(midnight, Math.max(1, delay));
        worker.execute(() -> {
            try {
                String purpose = DashboardHomeGoal.read(getApplicationContext());
                publish(loading, () -> home.showGoal(purpose));
            } catch (Exception failure) {
                publish(loading, home::showGoalError);
            }
            load(loading, R.id.home_goal_slot, () -> {
                DashboardAggregation.Snapshot goals = new ExerciseRecordsRepository(getApplicationContext())
                        .readGoalWindow(dates.today(), dates.zone());
                return GoalAchievement.calculate(goals, dates.today()).recentWeeks(dates.monday());
            }, home::showAchievement);
            try {
                BodyRecords body = BodyRecords.read(getApplicationContext(), dates.today());
                publish(loading, () -> home.showBody(body));
            } catch (RuntimeException failure) {
                publish(loading, home::showBodyError);
            }
            CoachCardData coach = CoachCardData.read(getApplicationContext(), dates.today(), dates.zone());
            publish(loading, () -> home.showCoach(coach, dates.today()));
            DashboardHomeWorkouts.Snapshot workout;
            try {
                workout = DashboardHomeWorkouts.read(getApplicationContext(), dates.range());
            } catch (RuntimeException failure) {
                publish(loading, home::showReadError);
                return;
            }
            DashboardAggregation.Snapshot snapshot = workout.aggregation();
            load(loading, R.id.home_volume, () -> DashboardHomeData.volume(dates, snapshot,
                    workout.parts()), home::showVolume);
            load(loading, R.id.home_consistency, () -> DashboardHomeData.consistency(dates, snapshot),
                    home::showConsistency);
            load(loading, R.id.home_balance, () -> DashboardHomeData.balance(dates, snapshot,
                    workout.parts()), home::showBalance);
        });
    }

    private <T> void load(int loading, int card, Supplier<T> calculate, Consumer<T> display) {
        T value;
        try {
            cardCheck.before(card);
            value = calculate.get();
        } catch (RuntimeException failure) {
            publish(loading, () -> home.showError(card));
            return;
        }
        publish(loading, () -> display.accept(value));
    }

    private void publish(int loading, Runnable update) {
        main.post(() -> {
            if (visible && request == loading) update.run();
        });
    }
}
