package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.json.JSONArray;
import org.json.JSONObject;
import org.adaptivefit.mobile.CoachModels.Vendor;
import org.adaptivefit.mobile.DailyCoach.Failure;
import org.adaptivefit.mobile.EnergyEstimateSettingsStore.Settings;
import org.adaptivefit.mobile.EnergyExpenditureCalculator.ActivityLevel;
import org.adaptivefit.mobile.EnergyExpenditureCalculator.EquationGroup;

public final class NutritionCoachingFlowTest extends Instrumentation {
    private static final String EXERCISE = "벤치 프레스";
    private static final String MODEL = "gpt-5";
    private static final String OTHER_MODEL = "gpt-5-mini";
    private static final String CLAUDE_MODEL = "claude-sonnet-4-6";
    private static final List<String> EFFORTS = List.of("low", "medium", "high");
    private static final Settings ADULT = new Settings(true, 35, EquationGroup.MALE, ActivityLevel.LOW_ACTIVE);
    private static final String FIXTURE_FOOD = "합성 음식 원문";
    private Context app;
    private Activity screen;
    private ZoneId zone;
    private LocalDate today;
    private String scenario;
    private FakeHttp fake;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        scenario = args.getString("scenario", "providers");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        try {
            app = getTargetContext().getApplicationContext();
            zone = ZoneId.systemDefault();
            today = LocalDate.now(zone);
            check(NutritionGoalStore.readForDay(app, today).status() == NutritionGoalStore.Status.ABSENT,
                    "run on a fresh synthetic app installation");
            fake = new FakeHttp(this::reply);
            CoachHttp.connector = fake;
            seedExercise();
            switch (scenario) {
                case "providers" -> providers();
                case "local" -> local();
                case "read-errors" -> readErrors();
                case "gate" -> gate();
                case "publication" -> publication();
                default -> throw new IllegalArgumentException("Unknown scenario");
            }
            result.putString("stream", "PASS nutrition coaching " + scenario + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL nutrition coaching " + scenario + "\n"
                    + android.util.Log.getStackTraceString(failure));
        } finally {
            close();
            CoachHttp.connector = original;
        }
        finish(status, result);
    }

    private void providers() throws Exception {
        seedMeals(7);
        seedEnergy(today.minusDays(6), today.minusDays(6));
        goal("1000");
        saveConnection(Vendor.OPENAI);
        open(false);
        click("nutrition_review");
        String preview = text("nutrition_coach_preview");
        check(preview.contains(MODEL) && preview.contains("1일") && preview.contains("1200 kcal")
                && preview.contains("200 kcal") && preview.contains("low"), "preview recipient and values: " + preview);
        check(fake.opened.isEmpty(), "preview made an external request");
        click("nutrition_cancel");
        close();
        open(false);
        click("daily_suggest_1");
        awaitVisible("daily_feedback");
        check(!input(fake.last()).has("nutrition"), "ordinary weight request sent nutrition");
        click("nutrition_review");
        click("nutrition_send");
        awaitVisible("nutrition_feedback");
        check(text("nutrition_feedback").contains("1200 kcal") && text("nutrition_feedback").contains("200 kcal")
                && text("nutrition_feedback").contains(EXERCISE) && text("nutrition_feedback").contains("포함한 완료 식단 1일"),
                "goal output has local proof and cited weight activity");
        check(!visible("daily_apply"), "nutrition coaching offered a workout goal change");
        assertBody(CoachHttp.OPENAI, "weight", 1, today, "1200", "200");

        goal("1200");
        close();
        open(false);
        click("nutrition_review");
        click("nutrition_send");
        awaitVisible("nutrition_feedback");
        check(text("nutrition_feedback").contains("차이는 0 kcal"), "zero delta uses routine proof");

        close();
        check(NutritionGoalStore.clear(app, today) == NutritionGoalStore.SaveResult.SAVED, "clear current target");
        goalOn(today.plusDays(1), "900");
        check(NutritionGoalStore.readForDay(app, today).status() == NutritionGoalStore.Status.ABSENT,
                "future goal does not apply today");
        saveConnection(Vendor.ANTHROPIC);
        open(true);
        click("daily_suggest_1");
        awaitVisible("daily_feedback");
        check(!input(fake.last()).has("nutrition"), "ordinary cardio request sent nutrition");
        click("nutrition_review");
        click("nutrition_send");
        awaitVisible("nutrition_feedback");
        check(text("nutrition_feedback").contains("1200 kcal") && text("nutrition_feedback").contains("유산소")
                && text("nutrition_feedback").contains("포함한 완료 식단 7일"), "seven-day routine cites cardio");
        assertBody(CoachHttp.ANTHROPIC, "cardio", 7, today.minusDays(6), "8400", null);
        close();
        try (MealStore store = new MealStore(app)) {
            for (int offset = 3; offset < 7; offset++) {
                var day = store.day(today.minusDays(offset));
                store.delete(day.revision(), day.meals().get(0).id());
            }
        }
        open(true);
        click("nutrition_review");
        click("nutrition_send");
        awaitVisible("nutrition_feedback");
        check(text("nutrition_feedback").contains("빠진 날짜") && text("nutrition_feedback").contains("3일"),
                "partial week uses its own cue and observed count");
        assertBody(CoachHttp.ANTHROPIC, "cardio", 3, today.minusDays(6), "3600", null);
        rejectedReplies();
    }

    private void local() throws Exception {
        seedMeals(1);
        goal("1100");
        energy(today, Settings.fromInput(true, "17", EquationGroup.MALE, ActivityLevel.ACTIVE));
        open(false);
        awaitText("nutrition_coach_local", "1200 kcal");
        check(!visible("nutrition_review") && fake.opened.isEmpty(), "local recommendation without a connection");
        check(text("nutrition_coach_local").contains("내 식단 목표")
                && !text("nutrition_coach_local").contains("감량"), "safe goal branch despite underage estimate");
        close();
        energy(today, new Settings(true, null, EquationGroup.MALE, ActivityLevel.ACTIVE));
        saveConnection(Vendor.OPENAI);
        open(false);
        awaitText("nutrition_coach_local", "1200 kcal");
        check(!text("nutrition_coach_local").contains("감량"), "safe goal branch with unknown age");
        rejectedReplies();
        close();
        check(NutritionGoalStore.clear(app, today) == NutritionGoalStore.SaveResult.SAVED, "clear current goal");
        energy(today, Settings.NOT_APPLICABLE);
        open(true);
        awaitText("nutrition_coach_local", "적용 대상이 아니에요");
        check(text("nutrition_coach_local").contains("0일 / 최근 7일")
                && !visible("nutrition_review"), "inapplicable estimate does not suggest age changes");
    }

    private void readErrors() throws Exception {
        seedMeals(4);
        LocalDate older = today.minusDays(3);
        seedEnergy(older, older);
        energy(today.minusDays(2), ADULT);
        saveConnection(Vendor.OPENAI);
        var approved = NutritionCoaching.read(app, today);
        check(approved.shareable().completedDays() == 4, "all four pair before damage");
        var link = CoachLink.connect(app);
        var request = workoutRequest().withNutrition(approved.shareable());
        var settingsFile = app.getDatabasePath(EnergyEstimateSettingsStore.DATABASE);
        MealStoreFixture.exec(settingsFile, "UPDATE estimate_settings SET equation_group='invalid' WHERE effective_day="
                + older.toEpochDay());
        verifyReadError(approved, link, request, DailyEnergyExpenditure.UnavailableReason.SETTINGS_UNREADABLE,
                app.getString(R.string.energy_unreadable_settings));
        close();
        MealStoreFixture.exec(settingsFile, "UPDATE estimate_settings SET equation_group='MALE' WHERE effective_day="
                + older.toEpochDay());
        try (CoachingStore body = new CoachingStore(app)) {
            body.saveWeight(today.minusDays(2), decimal("70"));
        }
        approved = NutritionCoaching.read(app, today);
        request = workoutRequest().withNutrition(approved.shareable());
        MealStoreFixture.exec(app.getDatabasePath("coaching.db"),
                "UPDATE coaching SET value='invalid' WHERE key='" + older + "'");
        verifyReadError(approved, link, request, DailyEnergyExpenditure.UnavailableReason.BODY_UNREADABLE,
                app.getString(R.string.energy_body_unreadable));
        check(DailyEnergyExpenditure.estimate(app, older).unavailableReason()
                == DailyEnergyExpenditure.UnavailableReason.BODY_UNREADABLE, "later valid weight stays out of past estimate");
    }

    private void verifyReadError(NutritionCoaching.Snapshot approved, CoachLink.Link link, DailyCoach.Request request,
                                 DailyEnergyExpenditure.UnavailableReason reason, String caption) throws Exception {
        var report = NutritionCoaching.read(app, today).report();
        check(report.week().pairedDays() == 3 && report.summary() == null
                && report.days().get(3).energy().unavailableReason() == reason,
                "three valid pairs coexist with the local read error and unavailable summary");
        int calls = fake.opened.size();
        expectFailure(Failure.Kind.CHANGED, () -> CoachLink.sendNutrition(app, link, request, approved, () -> true));
        check(fake.opened.size() == calls, "stale nutrition snapshot reached the network");
        open(false);
        awaitText("nutrition_coach_local", caption);
        check(!visible("nutrition_review") && text("nutrition_coach_local").contains("3일 / 최근 7일"),
                "read error visible without hiding good local observations");
    }

    private void gate() throws Exception {
        seedMeals(2);
        goal("1000");
        saveConnection(Vendor.OPENAI);
        cacheOpenAiModels();
        preHandoff(() -> click("nutrition_stop"));
        preHandoff(this::modelRoundTrip);
        saveConnection(Vendor.ANTHROPIC);
        switchToOpenAi(0, "low");
        preHandoff(() -> {
            var outgoing = CoachLink.connect(app);
            switchConnection(Vendor.ANTHROPIC, -1, "low");
            check(outgoing.valid(app) && !outgoing.activeForNutrition(app), "archived permit incorrectly authorized nutrition");
            switchToOpenAi(0, "low");
        });
        preHandoff(() -> {
            try (MealStore store = new MealStore(app)) {
                MealLog.Day day = store.day(today);
                MealLog.Meal meal = day.meals().get(0);
                store.update(day.revision(), meal.id(),
                        new MealLog.Entry(today.minusDays(1), meal.entry().slot(), meal.entry().foods()));
            }
        });
        check(NutritionCoaching.read(app, today).shareable() == null, "meal move invalidated both completion days");
        overlappingWrites();
    }

    private void preHandoff(Task change) throws Exception {
        open(false);
        CountDownLatch opened = new CountDownLatch(1), release = new CountDownLatch(1);
        fake.hold(new FakeHttp.Hold(opened, release));
        try {
            click("nutrition_review");
            click("nutrition_send");
            waitFor(opened);
            var exchange = fake.last();
            change.run();
            release.countDown();
            finishWorker(exchange);
            check(exchange.body().isEmpty() && exchange.disconnected, "stale request was handed to transport");
            check(!visible("nutrition_feedback"), "stale nutrition shown");
        } finally {
            release.countDown();
            fake.hold(null);
            close();
        }
    }

    private void overlappingWrites() throws Exception {
        var first = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var finishFirst = new CountDownLatch(1);
        var finishSecond = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        var startedGoal = background(() -> check(NutritionGoalStore.write(app, today,
                target("1000"), () -> { first.countDown(); waitFor(finishFirst); return today; })
                == NutritionGoalStore.SaveResult.SAVED, "goal write"), failure);
        var startedEnergy = background(() -> check(EnergyEstimateSettingsStore.save(app, today,
                ADULT, () -> { second.countDown(); waitFor(finishSecond); return today; })
                == EnergyEstimateSettingsStore.SaveResult.SAVED, "energy write"), failure);
        try {
            waitFor(first);
            waitFor(second);
            finishFirst.countDown();
            startedGoal.join(6000);
            check(!startedGoal.isAlive() && startedEnergy.isAlive(), "one of two writes has finished");
            check(NutritionCoaching.read(app, today).stamp() < 0, "second writer hidden by first writer exit");
        } finally {
            finishFirst.countDown();
            finishSecond.countDown();
            startedEnergy.join(6000);
            startedGoal.join(6000);
        }
        check(failure.get() == null && !startedEnergy.isAlive() && !startedGoal.isAlive()
                && NutritionCoaching.read(app, today).stamp() >= 0, "change monitor recovers after both writes");
    }

    private void publication() throws Exception {
        seedMeals(1);
        goal("1100");
        saveConnection(Vendor.OPENAI);
        cacheOpenAiModels();
        beforeUiPublish(this::modelRoundTrip);
        beforeUiPublish(() -> goal("1000"));
        open(false);
        CountDownLatch replied = new CountDownLatch(1), release = new CountDownLatch(1);
        fake.script(exchange -> {
            replied.countDown();
            new FakeHttp.Hold(new CountDownLatch(0), release).await();
            return reply(exchange);
        });
        try {
            click("nutrition_review");
            click("nutrition_send");
            waitFor(replied);
            var exchange = fake.last();
            check(!exchange.body().isEmpty(), "stop fixture was never admitted");
            click("nutrition_stop");
            check(exchange.disconnected, "stop did not abort admitted transport");
            release.countDown();
            finishWorker(exchange);
            check(!visible("nutrition_feedback"), "late reply shown after stop");
        } finally {
            release.countDown();
        }
        int calls = fake.opened.size();
        var before = NutritionCoaching.read(app, today).report();
        fake.script(exchange -> FakeHttp.Answer.status(429, "{}"));
        click("nutrition_review");
        click("nutrition_send");
        awaitText("daily_status", app.getString(R.string.coach_error_rate));
        check(fake.opened.size() == calls + 1 && !visible("nutrition_feedback")
                && before.equals(NutritionCoaching.read(app, today).report()), "429 changed meal or goal or retried");
        try (WorkoutStore workout = new WorkoutStore(app)) {
            check(new DailyGoals(workout).target(EXERCISE, today) == null, "changed workout target");
            try (var rows = workout.getReadableDatabase().rawQuery("SELECT count(*) FROM actual", null)) {
                check(rows.moveToFirst() && rows.getInt(0) == 1, "changed workout records");
            }
        }
    }

    private void beforeUiPublish(Task change) throws Exception {
        open(false);
        CountDownLatch replied = new CountDownLatch(1), allowReply = new CountDownLatch(1);
        fake.script(FakeHttp.held(replied, allowReply, this::reply));
        try {
            click("nutrition_review");
            click("nutrition_send");
            waitFor(replied);
            var exchange = fake.last();
            check(!exchange.body().isEmpty(), "response fixture was never admitted");
            onMain(() -> {
                allowReply.countDown();
                exchange.thread.join(6000);
                check(!exchange.thread.isAlive(), "worker did not finish evidence recheck");
                change.run();
                check(!visible("nutrition_feedback"), "answer ran before the queued UI check");
            });
            awaitText("daily_status", app.getString(R.string.nutrition_coach_changed));
            check(!visible("nutrition_feedback"), "change between worker and callback displayed a stale reply");
        } finally {
            allowReply.countDown();
            fake.script(this::reply);
            close();
        }
    }

    private void modelRoundTrip() {
        var before = CoachLink.connect(app);
        switchToOpenAi(1, "high");
        check(before.valid(app) && !before.activeForNutrition(app), "legacy permit should survive same generation edit");
        switchToOpenAi(0, "low");
        var after = CoachLink.connect(app);
        check(before.valid(app) && before.generation().equals(after.generation())
                && before.connection().model.equals(after.connection().model)
                && before.connection().effort.equals(after.connection().effort)
                && !before.activeForNutrition(app), "A to B to A restored nutrition authorization");
    }

    private void cacheOpenAiModels() throws Exception {
        var key = CoachSettings.savedKeys(app, Vendor.OPENAI).stream().filter(CoachSettings.SavedKey::active)
                .findFirst().orElseThrow();
        var settings = new JSONObject(key.snapshot());
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (String field : List.of("key", "iv")) {
            byte[] value = android.util.Base64.decode(settings.getString(field), android.util.Base64.NO_WRAP);
            digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
            digest.update(value);
        }
        var seal = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP);
        var owner = new CoachModelCatalog.Owner(Vendor.OPENAI, key.number(), seal);
        var choices = List.of(new CoachModels.Choice(MODEL, MODEL, EFFORTS, false),
                new CoachModels.Choice(OTHER_MODEL, OTHER_MODEL, EFFORTS, false));
        check(CoachModelCatalog.replace(app, owner, choices, () -> true, () -> Set.of(owner)), "model catalog fixture");
    }

    private void switchToOpenAi(int index, String effort) { switchConnection(Vendor.OPENAI, index, effort); }

    private void switchConnection(Vendor vendor, int index, String effort) {
        var option = CoachSettings.readModelSettings(app).options().stream().filter(item -> item.vendor() == vendor)
                .findFirst().orElseThrow();
        var session = new CoachSettings.ModelSession();
        session.select(option.selection());
        if (!option.active()) {
            check(CoachSettings.confirmModelSelection(app, session, option.selection()), "confirm archived key");
        }
        check(CoachSettings.saveModelSettings(app, session, option.selection(), option.catalogRevision(), index, effort)
                == CoachSettings.ModelSave.SAVED, "model and effort save");
    }

    private void rejectedReplies() throws Exception {
        int calls = fake.opened.size();
        for (String extra : List.of("free text", "wrong cue", "workout only", "nutrition only", "unknown ref")) {
            fake.script(exchange -> {
                JSONObject result = typedReply(input(exchange));
                switch (extra) {
                    case "free text" -> result.put("feedback", "저녁을 거르고 다음 날도 금식하세요.");
                    case "wrong cue" -> result.put("cue",
                            "REVIEW_ROUTINE".equals(result.getString("cue")) ? "REVIEW_WEEK" : "REVIEW_ROUTINE");
                    case "workout only" -> result.getJSONArray("refs").remove(0);
                    case "nutrition only" -> result.getJSONArray("refs").remove(1);
                    case "unknown ref" -> result.getJSONArray("refs").put("unknown:1");
                    default -> throw new AssertionError(extra);
                }
                return envelope(exchange, result);
            });
            click("nutrition_review");
            click("nutrition_send");
            awaitText("daily_status", app.getString(R.string.coach_error_invalid));
            check(!visible("nutrition_feedback") && fake.opened.size() == ++calls, "unsafe reply shown or retried");
        }
        fake.script(this::reply);
        var approved = NutritionCoaching.read(app, today);
        var request = workoutRequest().withNutrition(approved.shareable());
        expectFailure(Failure.Kind.INVALID, () -> CoachLink.sendSynthetic(app, CoachLink.connect(app), request));
        check(fake.opened.size() == calls, "synthetic smoke path sent nutrition");
    }

    private FakeHttp.Answer reply(FakeHttp.Exchange exchange) throws Exception {
        JSONObject request = input(exchange);
        var result = request.has("nutrition") ? typedReply(request)
                : new JSONObject().put("requestId", request.getString("requestId")).put("feedback", "기존 운동 피드백")
                        .put("refs", new JSONArray().put(firstRef(request))).put("proposal", JSONObject.NULL);
        return envelope(exchange, result);
    }

    private static String firstRef(JSONObject request) throws Exception {
        return request.getJSONArray("evidence").getJSONObject(0).getString("ref");
    }

    private static JSONObject typedReply(JSONObject input) throws Exception {
        JSONObject nutrition = input.getJSONObject("nutrition");
        JSONObject deltas = nutrition.optJSONObject("goalDeltas");
        String cue = "REVIEW_ROUTINE";
        if (deltas == null && nutrition.getInt("completedDays") < 7) cue = "REVIEW_WEEK";
        if (deltas != null && deltas.getDouble("caloriesKcal") != 0) cue = "REVIEW_GOAL";
        return new JSONObject().put("requestId", input.getString("requestId")).put("cue", cue)
                .put("refs", new JSONArray().put("nutrition-summary").put(firstRef(input)));
    }

    private static FakeHttp.Answer envelope(FakeHttp.Exchange exchange, JSONObject result) throws Exception {
        var text = new JSONObject().put("text", result.toString());
        if (CoachHttp.OPENAI.equals(exchange.getURL().getHost())) {
            text.put("type", "output_text");
            var message = new JSONObject().put("type", "message").put("role", "assistant")
                    .put("status", "completed").put("content", new JSONArray().put(text));
            return FakeHttp.Answer.ok(new JSONObject().put("status", "completed")
                    .put("output", new JSONArray().put(message)).toString());
        }
        text.put("type", "text");
        return FakeHttp.Answer.ok(new JSONObject().put("type", "message").put("role", "assistant")
                .put("stop_reason", "end_turn")
                .put("content", new JSONArray().put(text)).toString());
    }

    private static JSONObject input(FakeHttp.Exchange exchange) throws Exception {
        var body = new JSONObject(exchange.body());
        return CoachHttp.OPENAI.equals(exchange.getURL().getHost()) ? new JSONObject(body.getString("input"))
                : new JSONObject(body.getJSONArray("messages").getJSONObject(0).getString("content"));
    }

    private void assertBody(String host, String kind, int count, LocalDate start, String kcal, String delta)
            throws Exception {
        var exchange = fake.last();
        var request = input(exchange);
        var nutrition = request.getJSONObject("nutrition");
        var keys = new HashSet<>(Set.of("startDate", "endDate", "completedDays", "totals"));
        if (delta != null) keys.add("goalDeltas");
        var body = new JSONObject(exchange.body());
        check(host.equals(exchange.getURL().getHost()) && kind.equals(request.getString("kind"))
                && body.getString("model").equals(host.equals(CoachHttp.OPENAI) ? MODEL : CLAUDE_MODEL)
                && request.getString("question").equals(NutritionCoaching.QUESTION), "recipient and fixed workout intent");
        check(keys.equals(keysOf(nutrition)) && nutrition.getInt("completedDays") == count
                && nutrition.getString("startDate").equals(start.toString())
                && nutrition.getString("endDate").equals(today.toString()), "exact summary keys, dates and count");
        var totals = nutrition.getJSONObject("totals");
        check(keysOf(totals).equals(Set.of("caloriesKcal"))
                && decimal(totals.getString("caloriesKcal")).compareTo(decimal(kcal)) == 0, "aggregate calories");
        check(!exchange.body().contains(FIXTURE_FOOD) && !exchange.body().contains("roundedKcal")
                && !exchange.body().contains("weightMeasuredDay"), "raw food, estimate or body data escaped");
        if (delta != null) {
            var deltas = nutrition.getJSONObject("goalDeltas");
            check(keysOf(deltas).equals(Set.of("caloriesKcal"))
                    && decimal(deltas.getString("caloriesKcal")).compareTo(decimal(delta)) == 0, "goal difference");
        }
    }

    private static Set<String> keysOf(JSONObject object) {
        Set<String> keys = new HashSet<>();
        object.keys().forEachRemaining(keys::add);
        return keys;
    }

    private void seedExercise() {
        try (var body = new CoachingStore(app); var workouts = new WorkoutStore(app)) {
            body.saveGoal(CoachingStore.MAINTAIN);
            workouts.configure(EXERCISE, decimal("40"), 8);
            long time = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            workouts.getWritableDatabase().execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at)"
                    + " VALUES(?, '40', 8, 0, ?)", new Object[]{EXERCISE, time});
            String cardio = workouts.newCardio();
            workouts.editCardio(cardio, "16");
            workouts.selectCardioType(cardio, 1);
            long id = workouts.finishCardio(cardio);
            workouts.getWritableDatabase().execSQL("UPDATE workout_session SET ended_at=? WHERE id=?",
                    new Object[]{time, id});
        }
    }

    private void seedMeals(int count) {
        try (var meals = new MealStore(app)) {
            for (int offset = 0; offset < count; offset++) {
                LocalDate day = today.minusDays(offset);
                var food = new MealLog.FoodInput(FIXTURE_FOOD, "1", "인분", null).withManualNutrition(
                        new MealLog.Nutrients(decimal("1200"), null, null, null, null, null, null, null, null));
                meals.create(meals.day(day).revision(), new MealLog.Entry(day, MealLog.Slot.LUNCH, List.of(food)),
                        zone, day.atStartOfDay(zone).toInstant());
                meals.markComplete(meals.day(day).revision(), day);
            }
        }
    }

    private void seedEnergy(LocalDate settingDay, LocalDate weightDay) {
        energy(settingDay, ADULT);
        try (var body = new CoachingStore(app)) {
            body.saveProfileScalar(BodyProfileInput.Field.HEIGHT, decimal("170"));
            body.saveWeight(weightDay, decimal("71"));
        }
    }

    private void energy(LocalDate day, Settings value) {
        check(EnergyEstimateSettingsStore.save(app, day, value, () -> day)
                == EnergyEstimateSettingsStore.SaveResult.SAVED, "save dated estimate settings");
    }

    private static NutritionGoal target(String amount) {
        return new NutritionGoal(NutritionGoal.Purpose.WEIGHT_LOSS, decimal(amount), null, null, null);
    }

    private void goal(String amount) { goalOn(today, amount); }

    private void goalOn(LocalDate day, String amount) {
        check(NutritionGoalStore.write(app, day, target(amount)) == NutritionGoalStore.SaveResult.SAVED,
                "write dated nutrition goal");
    }

    private DailyCoach.Request workoutRequest() {
        try (var workouts = new WorkoutStore(app)) {
            return new DailyGoals(workouts).snapshot(EXERCISE, "fixture", CoachingStore.MAINTAIN, today, zone).request();
        }
    }

    private void saveConnection(Vendor vendor) throws Exception {
        CoachSettings.save(app, vendor, vendor == Vendor.OPENAI ? MODEL : CLAUDE_MODEL, "low",
                EFFORTS, false, "synthetic-nutrition-only-" + vendor.name());
    }

    private void open(boolean cardio) {
        var intent = new Intent(app, DailyCoachActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (cardio) intent.putExtra("cardio", true);
        else intent.putExtra("exercise", EXERCISE);
        screen = startActivitySync(intent);
        waitForIdleSync();
    }

    private void close() {
        if (screen == null) return;
        runOnMainSync(screen::finish);
        waitForIdleSync();
        screen = null;
    }

    private View view(String tag) { return screen.getWindow().getDecorView().findViewWithTag(tag); }

    private boolean visible(String tag) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            View v = view(tag);
            return v != null && v.isShown();
        }
        var shown = new AtomicReference<Boolean>();
        runOnMainSync(() -> shown.set(visible(tag)));
        return shown.get();
    }

    private String text(String tag) {
        var content = new AtomicReference<String>();
        runOnMainSync(() -> content.set(collect(view(tag))));
        return content.get();
    }

    private static String collect(View view) {
        if (view instanceof TextView text) return text.getText().toString();
        if (!(view instanceof ViewGroup group)) return "";
        var value = new StringBuilder();
        for (int i = 0; i < group.getChildCount(); i++) value.append(collect(group.getChildAt(i))).append('\n');
        return value.toString();
    }

    private void click(String tag) throws Exception {
        awaitVisible(tag);
        onMain(() -> check(view(tag).performClick(), "no click action " + tag));
    }

    private void awaitVisible(String tag) throws Exception { await(() -> visible(tag), tag); }

    private void awaitText(String tag, String value) throws Exception {
        await(() -> text(tag).contains(value), tag + " containing " + value);
    }

    private static void await(BooleanSupplier ready, String description) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("timed out waiting for " + description);
    }

    private void finishWorker(FakeHttp.Exchange exchange) throws Exception {
        exchange.thread.join(6000);
        check(!exchange.thread.isAlive(), "request worker still active");
        waitForIdleSync();
    }

    private void onMain(Task task) throws Exception {
        var failure = new AtomicReference<Throwable>();
        runOnMainSync(() -> {
            try { task.run(); }
            catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("main-thread fixture", failure.get());
    }

    private static Thread background(Task task, AtomicReference<Throwable> failure) {
        Thread thread = new Thread(() -> {
            try { task.run(); }
            catch (Throwable error) { failure.set(error); }
        }, "nutrition-fixture-write");
        thread.start();
        return thread;
    }

    private static void waitFor(CountDownLatch latch) {
        try { check(latch.await(6, TimeUnit.SECONDS), "fixture latch timed out"); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    private static void expectFailure(Failure.Kind expected, Task task) throws Exception {
        try { task.run(); }
        catch (Failure failure) {
            check(failure.kind == expected, "failure kind was " + failure.kind);
            return;
        }
        throw new AssertionError("Expected " + expected);
    }

    private interface Task { void run() throws Exception; }
    private static void check(boolean result, String detail) { if (!result) throw new AssertionError(detail); }
    private static BigDecimal decimal(String value) { return new BigDecimal(value); }
}
