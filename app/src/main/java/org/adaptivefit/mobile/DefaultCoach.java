package org.adaptivefit.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * One in-flight default per workout scope and connection generation. Main-thread owned.
 * A started job belongs to the application: it saves a still-valid reply once even if every screen left.
 */
final class DefaultCoach {
    enum Status { READY, LOADING, NO_PROVIDER, NO_GOAL, NO_RECORDS, ATTEMPTED, FAILED }
    record State(Status status, DailyCoach.Target target, String feedback, List<String> citations,
                 DailyCoach.Failure.Kind failure) {
        State(Status status, DailyCoach.Target target, String feedback, List<String> citations) {
            this(status, target, feedback, citations, null);
        }
    }
    private record Scope(String database, String exercise, LocalDate day, ZoneId zone, String goal,
                         String generation) {
        Scope withGeneration(String value) { return new Scope(database, exercise, day, zone, goal, value); }

        boolean sameWorkout(Scope other) {
            return other != null && database.equals(other.database) && Objects.equals(exercise, other.exercise)
                    && day.equals(other.day) && zone.equals(other.zone) && Objects.equals(goal, other.goal);
        }
    }

    static final long TIMEOUT_MS = 90_000;
    private static final Map<Scope, Job> pending = new HashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final DailyGoals goals;
    private Scope scope;
    private Consumer<State> render;
    private State state;
    private Job job;

    DefaultCoach(Context context, WorkoutStore workouts) {
        this.context = context.getApplicationContext();
        goals = new DailyGoals(workouts);
    }

    void unbind() {
        if (job != null) job.observers.remove(this);
        scope = null;
        render = null;
        state = null;
        job = null;
    }

    private static Scope scope(Context context, String exercise, String generation) {
        ZoneId zone = ZoneId.systemDefault();
        try (CoachingStore coaching = new CoachingStore(context)) {
            return new Scope(context.getDatabasePath("workouts.db").getPath(), exercise,
                    LocalDate.now(zone), zone, coaching.goal(), generation);
        }
    }

    void bind(String exercise, Consumer<State> listener) {
        try {
            Scope workout = scope(context, exercise, null);
            State stored = goals.saved(exercise, workout.day());
            if (stored != null) {
                unbind();
                scope = workout;
                render = listener;
                show(stored);
                return;
            }
            CoachLink.Link link = CoachLink.connect(context);
            Scope next = workout.withGeneration(link == null ? null : link.generation());
            Job existing = pending.get(next);
            if (existing == null || !existing.link.valid(context)) {
                existing = null;
                for (Job candidate : pending.values()) {
                    if (next.sameWorkout(candidate.scope) && candidate.link.valid(context)) {
                        existing = candidate;
                        break;
                    }
                }
            }
            Scope observed = existing == null ? next : existing.scope;
            if (!observed.equals(scope) || (job != null && job != existing)) unbind();
            scope = observed;
            render = listener;
            if (existing == null) {
                if (next.goal() == null) { show(empty(Status.NO_GOAL)); return; }
                if (link == null || !link.valid(context)) { show(empty(Status.NO_PROVIDER)); return; }
                if (state != null && state.status() == Status.FAILED) { show(state); return; }
                String question = exercise == null ? "오늘 유산소 목표 시간을 제안해 주세요."
                        : "오늘 " + exercise + "의 무게, 반복 횟수와 세트 수를 제안해 주세요.";
                DailyCoach.Request request = goals.request(exercise, question, next.goal(), next.day(), next.zone());
                if (request.evidence().isEmpty()) { show(empty(Status.NO_RECORDS)); return; }
                if (!CoachAttempts.claim(context, exercise, next.day())) { show(empty(Status.ATTEMPTED)); return; }
                existing = new Job(context, next, request, link);
                pending.put(next, existing);
                existing.start();
            }
            job = existing;
            if (!job.observers.contains(this)) job.observers.add(this);
            show(empty(Status.LOADING));
        } catch (RuntimeException failure) {
            unbind();
            render = listener;
            show(empty(Status.FAILED));
        }
    }

    private static State empty(Status status) {
        return new State(status, null, null, Collections.emptyList());
    }

    private void show(State value) {
        state = value;
        render.accept(value);
    }

    private void complete(Job source, DailyCoach.Failure.Kind failure) {
        if (job != source || render == null) return;
        job = null;
        try {
            if (!Objects.equals(scope, source.scope)
                    || !source.scope.equals(scope(context, source.scope.exercise(), source.link.generation()))
                    || !source.link.valid(context)) {
                show(new State(Status.FAILED, null, null, Collections.emptyList(), DailyCoach.Failure.Kind.CHANGED));
                return;
            }
            State stored = goals.saved(scope.exercise(), scope.day());
            show(stored != null ? stored : new State(Status.FAILED, null, null, Collections.emptyList(), failure));
        } catch (RuntimeException unreadable) {
            show(empty(Status.FAILED));
        }
    }

    private static final class Job {
        final Context app;
        final Scope scope;
        final DailyCoach.Request request;
        final CoachLink.Link link;
        final List<DefaultCoach> observers = new ArrayList<>();
        final Runnable timeout = () -> finish(null, DailyCoach.Failure.Kind.TIMEOUT);
        Thread worker;
        // Set on the main thread when the job ends; a worker still before the handoff then sends nothing.
        volatile boolean done;

        Job(Context app, Scope scope, DailyCoach.Request request, CoachLink.Link link) {
            this.app = app;
            this.scope = scope;
            this.request = request;
            this.link = link;
        }

        void start() {
            worker = new Thread(() -> {
                DailyCoach.Response result = null;
                DailyCoach.Failure.Kind kind = null;
                try {
                    result = CoachLink.send(app, link, request, () -> !done);
                    if (result.proposal() == null) kind = DailyCoach.Failure.Kind.INVALID;
                } catch (Exception failure) {
                    // Keep ordinary workout entry usable if the provider fails.
                    kind = DailyCoach.Failure.of(failure);
                }
                DailyCoach.Response response = kind == null ? result : null;
                DailyCoach.Failure.Kind error = kind;
                main.post(() -> finish(response, error));
            }, "default-workout-coach");
            worker.start();
            main.postDelayed(timeout, TIMEOUT_MS);
        }

        void finish(DailyCoach.Response response, DailyCoach.Failure.Kind failure) {
            if (pending.get(scope) != this) return;
            pending.remove(scope);
            done = true;
            main.removeCallbacks(timeout);
            worker.interrupt();
            CoachHttp.abort(worker);
            DailyCoach.Failure.Kind result = failure;
            if (response != null) {
                // Saved once here, not per screen. The date, zone, coaching goal and connection must still hold.
                synchronized (CoachSettings.LOCK) {
                    try {
                        if (scope.equals(DefaultCoach.scope(app, scope.exercise(), link.generation()))
                                && link.valid(app)) {
                            try (WorkoutStore store = new WorkoutStore(app)) {
                                new DailyGoals(store).saveFirst(request, response);
                            }
                        } else {
                            result = DailyCoach.Failure.Kind.CHANGED;
                        }
                    } catch (RuntimeException unsaved) {
                        result = null;
                    }
                }
            }
            for (DefaultCoach observer : new ArrayList<>(observers)) observer.complete(this, result);
            observers.clear();
        }
    }
}
