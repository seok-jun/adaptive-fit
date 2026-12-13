package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.security.KeyStore;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Stored connection (real Android Keystore), consent, daily cap and stale-settings fences through the
 * production DefaultCoach, DailyCoachActivity, settings screen and vendor adapters. Only the HTTP
 * connection is injected. Run on a fresh synthetic install, then force-stop and run phase=afterRestart.
 */
public final class CoachConnectionFlowTest extends Instrumentation {
    private static final String BENCH = "벤치 프레스", SQUAT = "스쿼트", LEG = "레그 프레스", PULL = "랫 풀다운";
    private static final String CURL = "덤벨 컬", ROW = "합성 로우", CLOCK = "합성 시계 종목";
    private static final String FIXTURE = "coach_flow_fixture";
    private static final String KEY = "synthetic-openai-key-0000", KEY2 = "synthetic-claude-key-1111";
    private static final List<String> SIXTH = Arrays.asList("low", "medium", "high", "xhigh", "max");
    private static final List<String> OPUS = Arrays.asList("low", "medium", "high", "max");
    private static final String FEEDBACK = "합성 연결 코칭";
    private final LocalDate today = LocalDate.now();
    private final LocalDate yesterday = today.minusDays(1);
    private final ZoneId zone = ZoneId.systemDefault();
    private Context context;
    private WorkoutStore workouts;
    private CoachingStore coaching;
    private DailyGoals goals;
    private FakeHttp http;
    private Activity page;
    private String phase, stage = "";
    // Typed into the next settings screen right after its onCreate, before any layout pass.
    private volatile String typeOnCreate;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args == null ? "" : args.getString("phase", "");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        Function<CoachSettings.Connection, DailyCoach.Provider> providers = CoachLink.providers;
        try {
            context = getTargetContext();
            CoachLink.providers = CoachLink::provider;
            // Unexpected requests fail like a network error; every step asserts the number of opened exchanges.
            http = new FakeHttp(exchange -> FakeHttp.Answer.fail(new IOException("unexpected request")));
            CoachHttp.connector = http;
            if ("prepareFailedSave".equals(phase)) {
                prepareFailedSave();
            } else if ("checkFailedSave".equals(phase)) {
                checkFailedSaveAfterRestart();
            } else if ("afterRestart".equals(phase)) {
                open();
                checkAfterRestart();
            } else {
                check(phase.isEmpty(), "unknown phase");
                stage = "fixture preflight";
                check(!context.getDatabasePath("workouts.db").exists(), "fresh test install required");
                check(CoachSettings.active(context) == null, "pre-existing connection");
                open();
                seed();
                checkConsentGating();
                checkSavedKeySelection();
                checkAutomaticOpenAi();
                checkDailyCapAfterFailure();
                checkClaimsAcrossClockJumps();
                checkAutomaticBeyondFormerCeilings();
                checkDeliveryWithoutObservers();
                checkRevokeBeforeCompletion();
                checkGoalChangeBeforeCompletion();
                checkUnsentAfterRevoke();
                checkHandoffFences();
                checkDispatchFreshness();
                checkManualFences();
                checkSettingsScreen();
                checkUnreadableSettings();
                checkDurableRevocation();
            }
            for (FakeHttp.Exchange exchange : http.opened) check(!exchange.onMain, "network on main thread");
            result.putString("stream", "PASS coach connection " + (phase.isEmpty() ? "flows" : phase));
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            String trace = android.util.Log.getStackTraceString(failure).replace(KEY, "<redacted>")
                    .replace(KEY2, "<redacted>");
            result.putString("stream", "FAIL " + stage + "\n" + trace);
        } finally {
            CoachHttp.connector = original;
            CoachLink.providers = providers;
            if (context != null) preferences().setWritable(true, true);
            if (page != null) runOnMainSync(page::finish);
            waitForIdleSync();
            if (workouts != null) workouts.close();
            if (coaching != null) coaching.close();
        }
        finish(status, result);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private void open() {
        workouts = new WorkoutStore(context);
        coaching = new CoachingStore(context);
        goals = new DailyGoals(workouts);
    }

    private void seed() {
        stage = "synthetic history: yesterday cardio goal 30 minutes, actual 20 minutes";
        long before = yesterday.atStartOfDay(zone).plusHours(18).toInstant().toEpochMilli();
        for (String name : new String[]{BENCH, SQUAT, LEG, PULL, CURL, ROW}) {
            workouts.configure(name, new BigDecimal("40"), 8);
            workouts.getWritableDatabase().execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at)"
                    + " VALUES(?, '40', 8, 0, ?)", new Object[]{name, before});
        }
        String key = workouts.newCardio();
        workouts.editCardio(key, "20");
        workouts.selectCardioType(key, 1);
        long id = workouts.finishCardio(key);
        workouts.getWritableDatabase().execSQL("UPDATE workout_session SET ended_at=? WHERE id=?",
                new Object[]{before, id});
        goals.save(null, yesterday, new DailyCoach.Target(null, 0, 0, 30));
        coaching.saveGoal(CoachingStore.GROWTH);
    }

    // ---- fixtures for both vendors ----

    private static JSONObject input(FakeHttp.Exchange exchange) throws JSONException {
        JSONObject body = new JSONObject(exchange.body());
        return new JSONObject(CoachHttp.OPENAI.equals(exchange.getURL().getHost()) ? body.getString("input")
                : body.getJSONArray("messages").getJSONObject(0).getString("content"));
    }

    /** A provider reply in the vendor's own envelope that cites yesterday's total of the requested kind. */
    private FakeHttp.Answer answer(FakeHttp.Exchange exchange) throws IOException {
        return answer(exchange, "{\"kg\":42.5,\"reps\":8,\"sets\":3}", "{\"minutes\":15}");
    }

    /** The same reply with the given weight or cardio proposal as JSON text. */
    private FakeHttp.Answer answer(FakeHttp.Exchange exchange, String weight, String minutes) throws IOException {
        try {
            JSONObject input = input(exchange);
            boolean cardio = "cardio".equals(input.getString("kind"));
            String exercise = cardio ? null : input.getString("exercise");
            String ref = DailyGoals.totalRef(exercise, LocalDate.parse(input.getString("date")).minusDays(1));
            JSONObject reply = new JSONObject().put("requestId", input.getString("requestId")).put("feedback", FEEDBACK)
                    .put("refs", new JSONArray().put(ref))
                    .put("proposal", new JSONObject(cardio ? minutes : weight));
            String text = reply.toString();
            if (CoachHttp.OPENAI.equals(exchange.getURL().getHost())) {
                return FakeHttp.Answer.ok(new JSONObject().put("status", "completed").put("output", new JSONArray()
                        .put(new JSONObject().put("type", "reasoning").put("summary", new JSONArray()))
                        .put(new JSONObject().put("type", "message").put("role", "assistant").put("status", "completed")
                                .put("content", new JSONArray().put(new JSONObject().put("type", "output_text")
                                        .put("text", text))))).toString());
            }
            return FakeHttp.Answer.ok(new JSONObject().put("type", "message").put("role", "assistant")
                    .put("stop_reason", "end_turn").put("content", new JSONArray()
                            .put(new JSONObject().put("type", "thinking").put("thinking", "...").put("signature", "s"))
                            .put(new JSONObject().put("type", "text").put("text", text))).toString());
        } catch (JSONException malformed) {
            // Surfaces as a failed call on the production worker instead of crashing it.
            throw new IOException("request body was not the expected JSON");
        }
    }

    private void connectOpenAi() throws Exception {
        CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", "xhigh", SIXTH, false, KEY);
    }

    private void connectClaude() throws Exception {
        CoachSettings.save(context, CoachModels.Vendor.ANTHROPIC, "claude-opus-5-5", "max", OPUS, true, KEY2);
    }

    // ---- DefaultCoach bound on the main thread like an exercise screen ----

    private final class Watch {
        final AtomicReference<DefaultCoach.State> state = new AtomicReference<>();
        final DefaultCoach coach = new DefaultCoach(context, workouts);
    }

    private Watch bind(String exercise) {
        Watch watch = new Watch();
        runOnMainSync(() -> watch.coach.bind(exercise, watch.state::set));
        return watch;
    }

    private void unbind(Watch watch) {
        runOnMainSync(watch.coach::unbind);
    }

    private DefaultCoach.State await(Watch watch, DefaultCoach.Status status) {
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            DefaultCoach.State state = watch.state.get();
            if (state != null && state.status() == status) return state;
            SystemClock.sleep(40);
        }
        throw new AssertionError("expected " + status + " but was " + watch.state.get());
    }

    private void awaitDone(CountDownLatch release, Watch watch) {
        release.countDown();
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            DefaultCoach.State state = watch.state.get();
            if (state != null && state.status() != DefaultCoach.Status.LOADING) return;
            SystemClock.sleep(40);
        }
        throw new AssertionError("automatic job did not finish");
    }

    private static void entered(CountDownLatch latch) throws InterruptedException {
        check(latch.await(5, TimeUnit.SECONDS), "provider was not called");
    }

    // ---- flows ----

    private void checkConsentGating() throws Exception {
        stage = "nothing is sent without a stored, consented connection";
        check(bind(BENCH).state.get().status() == DefaultCoach.Status.NO_PROVIDER, "unconnected must not request");
        connectOpenAi();
        CoachSettings.revoke(context);
        check(CoachSettings.active(context) != null && CoachSettings.generation(context) == null, "revoke state");
        check(bind(BENCH).state.get().status() == DefaultCoach.Status.NO_PROVIDER, "revoked consent requested");
        check(CoachLink.connect(context) == null, "revoked connection still links");
        page = launch(new Intent(context, DailyCoachActivity.class).putExtra("exercise", BENCH));
        check(ui(() -> !tagged("daily_ask").isShown() && !tagged("daily_suggest_0").isShown()
                && !tagged("daily_suggest_1").isShown()), "revoked consent exposed a send action");
        edit("daily_question", "오늘 목표?");
        click("daily_ask");
        check(ui(() -> ((TextView) tagged("daily_status")).getText().toString())
                .equals(context.getString(R.string.daily_coach_no_provider)), "revoked manual question");
        check(ui(() -> tagged("daily_settings").isShown()), "settings not reachable from coaching");
        close();
        check(http.opened.isEmpty() && !CoachAttempts.claimed(context, BENCH, today), "sent or claimed without consent");

        stage = "disconnected exercise entry offers settings and keeps set input";
        CoachSettings.delete(context);
        page = DashboardHomeFlowTest.launchRecording(this);
        ui(() -> {
            View item = findText(page.getWindow().getDecorView(), BENCH);
            check(item != null && item.performClick(), "exercise selection");
            return null;
        });
        waitForIdleSync();
        check(ui(() -> tagged("default_coach_settings").isShown() && tagged(8).isEnabled()),
                "disconnected entry hides settings or blocks set input");
        close();
        check(http.opened.isEmpty(), "disconnected entry sent a request");
    }

    private void checkSavedKeySelection() throws Exception {
        stage = "legacy key and two new keys survive restart and can be selected independently";
        connectOpenAi();
        SharedPreferences prefs = context.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);
        CoachSettings.revoke(context);
        JSONObject legacy = new JSONObject(prefs.getString("active", null));
        legacy.remove("number");
        check(prefs.edit().putString("active", legacy.toString()).commit(), "legacy fixture");
        CoachSettings.reload();
        check(CoachSettings.generation(context) == null && CoachSettings.active(context) != null,
                "legacy revoked key acquired consent");
        CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", "low", SIXTH, false, KEY + "-second");
        connectClaude();
        CoachSettings.reload();
        List<CoachSettings.SavedKey> saved = CoachSettings.savedKeys(context, CoachModels.Vendor.OPENAI);
        check(saved.size() == 2 && KEY.equals(saved.get(0).unlock(context).key())
                && (KEY + "-second").equals(saved.get(1).unlock(context).key()), "OpenAI archive");
        page = launch(new Intent(context, CoachSettingsActivity.class));
        check(ui(() -> context.getString(R.string.coach_key_count, 1)
                .contentEquals(((TextView) tagged("settings_saved_keys")).getText())), "Claude saved count");
        select("settings_vendor", 0);
        check(ui(() -> context.getString(R.string.coach_key_count, 2)
                .contentEquals(((TextView) tagged("settings_saved_keys")).getText())), "OpenAI saved count");
        assertRestoredDraft("gpt-6.2-sol", SIXTH.indexOf("xhigh") + 1);
        select("settings_vendor", 1);
        assertRestoredDraft("claude-opus-5-5", OPUS.indexOf("max") + 1);
        select("settings_vendor", 0);
        check(http.opened.isEmpty(), "provider switching requested models");
        click("settings_saved_keys");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_MOVE_HOME);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER);
        waitForIdleSync();
        assertRestoredDraft("gpt-6.2-sol", SIXTH.indexOf("low") + 1);
        select("settings_vendor", 1);
        select("settings_vendor", 0);
        assertRestoredDraft("gpt-6.2-sol", SIXTH.indexOf("low") + 1);
        ui(() -> { ((CheckBox) tagged("settings_consent")).setChecked(true); return null; });
        click("settings_save");
        select("settings_vendor", 1);
        ui(() -> { ((CheckBox) tagged("settings_consent")).setChecked(true); return null; });
        click("settings_save");
        select("settings_vendor", 0);
        assertRestoredDraft("gpt-6.2-sol", SIXTH.indexOf("low") + 1);
        click("settings_saved_keys");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_MOVE_HOME);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER);
        waitForIdleSync();
        check(ui(() -> keyText().isEmpty() && ((Spinner) tagged("settings_model")).getCount() == 1
                && !((CheckBox) tagged("settings_consent")).isChecked()), "saved key draft");
        check(CoachSettings.active(context).vendor == CoachModels.Vendor.ANTHROPIC, "selection switched early");
        ui(() -> { ((CheckBox) tagged("settings_consent")).setChecked(true); return null; });
        click("settings_save");
        check(KEY.equals(CoachSettings.active(context).key()), "selected key did not activate");
        checkExpiryHint(R.string.coach_key_expiry_openai);
        click("settings_delete_selected");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitForIdleSync();
        check(KEY.equals(CoachSettings.active(context).key()), "cancel removed the selected key");
        http.script(exchange -> FakeHttp.Answer.status(200, "{}"));
        click("settings_list");
        awaitScreen("모델 목록을 불러오지 못했어요. 다시 시도해 주세요.");
        http.script(this::models);
        click("settings_list");
        awaitScreen(context.getString(R.string.coach_settings_listed, 1));
        check(ownKey(http.last()), "restored entry used a different credential");
        http.opened.clear();
        check(CoachSettings.savedKeys(context, CoachModels.Vendor.OPENAI).size() == 2
                && CoachSettings.savedKeys(context, CoachModels.Vendor.ANTHROPIC).size() == 1, "save duplicated key");
        close();
        stage = "rotate archived key and delete only the requested connection";
        saved = CoachSettings.savedKeys(context, CoachModels.Vendor.OPENAI);
        CoachSettings.SavedKey original = saved.get(1);
        try {
            CoachSettings.save(context, original.vendor(), "gpt-6.2-sol", "low", SIXTH, false, KEY, original);
            throw new AssertionError("duplicate replacement accepted");
        } catch (IllegalArgumentException expected) {
            check(KEY.equals(CoachSettings.active(context).key()), "duplicate affected active key");
        }
        CoachSettings.save(context, original.vendor(), "gpt-6.2-sol", "low", SIXTH, false, KEY + "-rotated", original);
        CoachSettings.reload();
        saved = CoachSettings.savedKeys(context, original.vendor());
        check(saved.size() == 2 && saved.get(1).active() && saved.get(1).number() == original.number()
                && (KEY + "-rotated").equals(CoachSettings.active(context).key()), "rotation lost key identity");
        check(!CoachSettings.deleteSelected(context, original), "stale deletion accepted");
        String generation = CoachSettings.generation(context);
        check(CoachSettings.deleteSelected(context, saved.get(0)) && CoachSettings.isCurrent(context, generation),
                "archived deletion affected active key");
        check(CoachSettings.deleteSelected(context, saved.get(1)), "active deletion failed");
        CoachSettings.reload();
        check(CoachSettings.active(context) == null && CoachSettings.savedKeys(context, original.vendor()).isEmpty()
                && CoachSettings.savedKeys(context, CoachModels.Vendor.ANTHROPIC).size() == 1, "deletion scope");
        check(CoachSettings.delete(context) && CoachSettings.savedKeys(context, null).isEmpty(), "clear archive");
    }

    private void checkAutomaticOpenAi() throws Exception {
        stage = "automatic OpenAI coaching through the production adapter";
        connectOpenAi();
        http.script(this::answer);
        Watch first = bind(BENCH);
        DefaultCoach.State state = await(first, DefaultCoach.Status.READY);
        check(http.opened.size() == 1, "one automatic call");
        FakeHttp.Exchange sent = http.last();
        check(("Bearer " + KEY).equals(sent.headers.get("Authorization")), "auth header " + sent.redacted());
        JSONObject body = new JSONObject(sent.body());
        check("gpt-6.2-sol".equals(body.getString("model"))
                && "xhigh".equals(body.getJSONObject("reasoning").getString("effort"))
                && !body.getBoolean("store"), "model/effort/store mapping");
        JSONObject input = input(sent);
        check(BENCH.equals(input.getString("exercise")) && CoachingStore.GROWTH.equals(input.getString("goal")),
                "request scope");
        DailyCoach.Target target = goals.target(BENCH, today);
        check(target.kg().compareTo(new BigDecimal("42.5")) == 0 && target.reps() == 8 && target.sets() == 3,
                "weight target in kg/reps/sets");
        check(FEEDBACK.equals(state.feedback()) && state.citations().size() == 1
                && state.citations().get(0).contains("실제 합계"), "cited actual record");
        unbind(first);
        check(bind(BENCH).state.get().status() == DefaultCoach.Status.READY && http.opened.size() == 1,
                "re-entry requested again");
    }

    private void checkDailyCapAfterFailure() throws Exception {
        stage = "failed automatic attempt still uses today's cap; questions still work";
        int before = http.opened.size();
        http.script(exchange -> FakeHttp.Answer.status(500, "{\"error\":{\"type\":\"api_error\"}}"));
        Watch failing = bind(SQUAT);
        DefaultCoach.State state = await(failing, DefaultCoach.Status.FAILED);
        check(state.failure() == DailyCoach.Failure.Kind.SERVER && goals.target(SQUAT, today) == null, "failure kind");
        for (DailyCoach.Failure.Kind kind : DailyCoach.Failure.Kind.values()) {
            if (!DefaultCoachView.needsSettings(kind)) {
                check(context.getString(DefaultCoachView.automaticFailure(kind)).contains("‘오늘의 운동 코칭’에서 직접 질문"),
                        "automatic failure lacks a manual path: " + kind);
            }
        }
        unbind(failing);
        check(bind(SQUAT).state.get().status() == DefaultCoach.Status.ATTEMPTED, "second automatic attempt");
        check(http.opened.size() == before + 1 && CoachAttempts.claimed(context, SQUAT, today), "cap not durable");

        http.script(this::answer);
        page = launch(new Intent(context, DailyCoachActivity.class).putExtra("exercise", SQUAT));
        edit("daily_question", "오늘 스쿼트 목표?");
        click("daily_ask");
        awaitScreen(FEEDBACK);
        check(http.opened.size() == before + 2, "manual question after failed automatic attempt");
        check(goals.target(SQUAT, today) == null, "question alone changed the goal");
        close();
    }

    private void checkClaimsAcrossClockJumps() {
        stage = "a claimed day is still claimed after the clock moves forward three days and back (A → A+3 → A)";
        LocalDate a = today.plusDays(40);
        check(CoachAttempts.claim(context, CLOCK, a), "first claim on day A");
        check(CoachAttempts.claim(context, CLOCK, a.plusDays(3)), "claim on day A+3");
        check(CoachAttempts.claim(context, null, a.plusDays(3)), "cardio claim on day A+3");
        check(!CoachAttempts.claim(context, CLOCK, a) && CoachAttempts.claimed(context, CLOCK, a),
                "day A could be billed again after the clock came back");
        check(CoachAttempts.claimed(context, SQUAT, today), "a later day pruned today's failed attempt");
        check(!CoachAttempts.claim(context, SQUAT, today), "today's failed attempt could be billed again");
    }

    private void checkAutomaticBeyondFormerCeilings() throws Exception {
        stage = "automatic proposal valid for a daily goal is saved without app-invented weight or set ceilings";
        int before = http.opened.size();
        http.script(exchange -> answer(exchange, "{\"kg\":1200.125,\"reps\":100,\"sets\":25}", "{\"minutes\":700}"));
        Watch screen = bind(CURL);
        DefaultCoach.State state = await(screen, DefaultCoach.Status.READY);
        DailyCoach.Target target = goals.target(CURL, today);
        check(target != null && target.kg().compareTo(new BigDecimal("1200.125")) == 0 && target.reps() == 100
                && target.sets() == 25 && state.target().equals(target), "valid proposal rejected or changed " + target);
        check(http.opened.size() == before + 1, "one automatic call");
        unbind(screen);
    }

    private void checkDeliveryWithoutObservers() throws Exception {
        stage = "reply saved once after every screen left, then reused on re-entry (Claude)";
        connectClaude();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        http.script(FakeHttp.held(entered, release, this::answer));
        int before = http.opened.size();
        Watch screen = bind(LEG);
        entered(entered);
        unbind(screen);
        release.countDown();
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        while (goals.target(LEG, today) == null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(40);
        check(goals.target(LEG, today) != null, "detached automatic reply not stored");
        FakeHttp.Exchange sent = http.last();
        check(KEY2.equals(sent.headers.get("x-api-key")) && AnthropicCoach.VERSION.equals(sent.headers.get("anthropic-version")),
                "Claude headers " + sent.redacted());
        JSONObject body = new JSONObject(sent.body());
        check("claude-opus-5-5".equals(body.getString("model"))
                && "max".equals(body.getJSONObject("output_config").getString("effort"))
                && "adaptive".equals(body.getJSONObject("thinking").getString("type")), "Claude model/effort mapping");
        DefaultCoach.State state = bind(LEG).state.get();
        check(state.status() == DefaultCoach.Status.READY && FEEDBACK.equals(state.feedback())
                && http.opened.size() == before + 1, "re-entry after detached delivery");
    }

    private void checkRevokeBeforeCompletion() throws Exception {
        stage = "consent revoked before the reply arrives: nothing saved";
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        http.script(FakeHttp.held(entered, release, this::answer));
        Watch screen = bind(PULL);
        entered(entered);
        CoachSettings.revoke(context);
        awaitDone(release, screen);
        check(screen.state.get().failure() == DailyCoach.Failure.Kind.CHANGED, "stale reply not reported");
        check(goals.target(PULL, today) == null, "revoked connection saved a goal");
        check(bind(PULL).state.get().status() == DefaultCoach.Status.NO_PROVIDER, "revoked state");
        connectClaude();
        check(bind(PULL).state.get().status() == DefaultCoach.Status.ATTEMPTED, "reconnecting reset the cap");
    }

    private void checkGoalChangeBeforeCompletion() throws Exception {
        stage = "coaching goal changed before the cardio reply arrives: nothing saved";
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        http.script(FakeHttp.held(entered, release, this::answer));
        Watch screen = bind(null);
        entered(entered);
        JSONObject input = input(http.last());
        check(input.getJSONObject("yesterdayTarget").getInt("minutes") == 30
                && evidenceText(input, DailyGoals.totalRef(null, yesterday)).contains("20분"),
                "cardio request must carry the 30 minute goal and 20 minute actual");
        coaching.saveGoal(CoachingStore.LOSS);
        awaitDone(release, screen);
        check(goals.target(null, today) == null, "goal change still saved the stale reply");
        coaching.saveGoal(CoachingStore.GROWTH);
        check(bind(null).state.get().status() == DefaultCoach.Status.ATTEMPTED, "cardio cap");
    }

    private static String evidenceText(JSONObject input, String ref) throws JSONException {
        JSONArray evidence = input.getJSONArray("evidence");
        for (int i = 0; i < evidence.length(); i++) {
            if (ref.equals(evidence.getJSONObject(i).getString("ref"))) return evidence.getJSONObject(i).getString("text");
        }
        throw new AssertionError("missing evidence " + ref);
    }

    private void checkUnsentAfterRevoke() throws Exception {
        stage = "a captured connection revoked before sending sends nothing";
        CoachLink.Link link = CoachLink.connect(context);
        check(link != null, "link");
        CoachSettings.revoke(context);
        int before = http.opened.size();
        DailyCoach.Request request = goals.request(BENCH, "질문", CoachingStore.GROWTH, today, zone);
        AtomicReference<DailyCoach.Failure.Kind> kind = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                CoachLink.send(context, link, request, () -> true);
            } catch (Exception failure) {
                kind.set(DailyCoach.Failure.of(failure));
            }
        });
        worker.start();
        worker.join(5000);
        check(kind.get() == DailyCoach.Failure.Kind.CHANGED && http.opened.size() == before, "revoked link sent");
        connectOpenAi();
    }

    /** One CoachLink.send on its own worker, like the screens. The outcome is the response or the throwable. */
    private Thread sending(CoachLink.Link link, AtomicReference<Object> outcome) {
        return sending(link, goals.request(BENCH, "질문", CoachingStore.GROWTH, today, zone), outcome);
    }

    private Thread sending(CoachLink.Link link, DailyCoach.Request request, AtomicReference<Object> outcome) {
        Thread worker = new Thread(() -> {
            try {
                outcome.set(CoachLink.send(context, link, request, () -> true));
            } catch (Throwable failure) {
                outcome.set(failure);
            }
        }, "handoff-check");
        worker.start();
        return worker;
    }

    private static DailyCoach.Failure.Kind kindOf(Object outcome) {
        return outcome instanceof Throwable failure ? DailyCoach.Failure.of(failure) : null;
    }

    /** Revokes from this thread and fails if the revoke had to wait for the worker's exchange. */
    private void revokePromptly() throws Exception {
        long start = SystemClock.elapsedRealtime();
        CoachSettings.revoke(context);
        check(SystemClock.elapsedRealtime() - start < 2000, "revoke waited on the network call");
    }

    private void checkHandoffFences() throws Exception {
        stage = "consent revoked after the provider was chosen and before transmission: no body is written";
        connectOpenAi();
        CoachLink.Link link = CoachLink.connect(context);
        check(link != null, "link");
        int before = http.opened.size();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Object> outcome = new AtomicReference<>();
        http.script(this::answer);
        http.hold(new FakeHttp.Hold(entered, release));
        Thread worker;
        try {
            worker = sending(link, outcome);
            entered(entered);
            revokePromptly();
        } finally {
            http.hold(null);
            release.countDown();
        }
        worker.join(5000);
        FakeHttp.Exchange held = http.last();
        check(!worker.isAlive() && http.opened.size() == before + 1, "held exchange did not finish");
        check(held.sent.size() == 0 && !held.getDoOutput() && held.disconnected, "revoked call wrote a body " + held.redacted());
        check(kindOf(outcome.get()) == DailyCoach.Failure.Kind.CHANGED, "handoff outcome " + outcome.get());

        stage = "consent revoked while an admitted call waits: the outdated exchange is closed";
        connectOpenAi();
        CoachLink.Link waiting = CoachLink.connect(context);
        CountDownLatch replying = new CountDownLatch(1), never = new CountDownLatch(1);
        outcome.set(null);
        http.script(FakeHttp.held(replying, never, this::answer));
        try {
            worker = sending(waiting, outcome);
            entered(replying);
            FakeHttp.Exchange inFlight = http.last();
            check(inFlight.sent.size() > 0 && !inFlight.disconnected, "admitted call");
            revokePromptly();
            check(inFlight.disconnected, "revoke left the outdated exchange open");
            worker.join(5000);
            check(!worker.isAlive() && kindOf(outcome.get()) == DailyCoach.Failure.Kind.CHANGED,
                    "cancelled call outcome " + outcome.get());
        } finally {
            never.countDown();
        }

        stage = "consent revoked as the reply arrives: the reply is not returned";
        connectOpenAi();
        CoachLink.Link late = CoachLink.connect(context);
        outcome.set(null);
        http.script(exchange -> {
            CoachSettings.revoke(context);
            return answer(exchange);
        });
        worker = sending(late, outcome);
        worker.join(5000);
        check(kindOf(outcome.get()) == DailyCoach.Failure.Kind.CHANGED, "reply after revoke " + outcome.get());
        http.script(exchange -> FakeHttp.Answer.fail(new IOException("unexpected request")));
        connectOpenAi();
    }

    /** Sends on a worker whose exchange is held before transmission, applies the change, then releases it. */
    private void heldSend(CoachLink.Link link, DailyCoach.Request request, Runnable change) throws Exception {
        int before = http.opened.size();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Object> outcome = new AtomicReference<>();
        http.hold(new FakeHttp.Hold(entered, release));
        Thread worker;
        try {
            worker = sending(link, request, outcome);
            entered(entered);
            change.run();
        } finally {
            http.hold(null);
            release.countDown();
        }
        worker.join(5000);
        FakeHttp.Exchange held = http.last();
        check(!worker.isAlive() && http.opened.size() == before + 1, "held exchange did not finish");
        check(held.sent.size() == 0 && !held.getDoOutput() && held.disconnected, "stale request wrote a body " + held.redacted());
        check(kindOf(outcome.get()) == DailyCoach.Failure.Kind.CHANGED, "stale request outcome " + outcome.get());
    }

    /** Waits until a cancelled worker has left its exchange; nothing signals the screen in that case. */
    private void awaitClosed(FakeHttp.Exchange exchange) {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (!exchange.disconnected) {
            check(SystemClock.elapsedRealtime() < deadline, "exchange left open");
            SystemClock.sleep(40);
        }
        SystemClock.sleep(300);
        waitForIdleSync();
    }

    private void checkDispatchFreshness() throws Exception {
        CoachLink.Link link = CoachLink.connect(context);
        check(link != null, "link");
        http.script(this::answer);

        stage = "coaching goal changed while the exchange waits before transmission: no body is written";
        heldSend(link, goals.request(BENCH, "질문", CoachingStore.GROWTH, today, zone),
                () -> coaching.saveGoal(CoachingStore.LOSS));
        coaching.saveGoal(CoachingStore.GROWTH);

        stage = "time zone changed while the exchange waits before transmission: no body is written";
        TimeZone original = TimeZone.getDefault();
        try {
            heldSend(link, goals.request(BENCH, "질문", CoachingStore.GROWTH, today, zone),
                    () -> TimeZone.setDefault(TimeZone.getTimeZone(
                            "Asia/Seoul".equals(zone.getId()) ? "America/New_York" : "Asia/Seoul")));
        } finally {
            TimeZone.setDefault(original);
        }

        stage = "a request captured for an earlier local day opens no exchange";
        int before = http.opened.size();
        AtomicReference<Object> outcome = new AtomicReference<>();
        Thread stale = sending(link, goals.request(BENCH, "질문", CoachingStore.GROWTH, yesterday, zone), outcome);
        stale.join(5000);
        check(kindOf(outcome.get()) == DailyCoach.Failure.Kind.CHANGED && http.opened.size() == before,
                "request for an earlier day was sent " + outcome.get());

        stage = "automatic job: coaching goal changed before transmission sends nothing and saves nothing";
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        http.hold(new FakeHttp.Hold(entered, release));
        Watch screen;
        FakeHttp.Exchange automatic;
        try {
            screen = bind(ROW);
            entered(entered);
            automatic = http.last();
            coaching.saveGoal(CoachingStore.LOSS);
        } finally {
            http.hold(null);
            release.countDown();
        }
        awaitDone(release, screen);
        check(automatic.sent.size() == 0 && !automatic.getDoOutput(), "automatic call sent after the goal changed");
        check(screen.state.get().failure() == DailyCoach.Failure.Kind.CHANGED && goals.target(ROW, today) == null,
                "stale automatic outcome " + screen.state.get());
        coaching.saveGoal(CoachingStore.GROWTH);
        unbind(screen);
        check(bind(ROW).state.get().status() == DefaultCoach.Status.ATTEMPTED, "refused send must still use the day's attempt");

        stage = "manual question edited while its exchange waits: the old question is not sent";
        page = launch(new Intent(context, DailyCoachActivity.class).putExtra("exercise", BENCH));
        edit("daily_question", "오늘 목표?");
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        http.hold(new FakeHttp.Hold(entered, release));
        FakeHttp.Exchange manual;
        try {
            click("daily_ask");
            entered(entered);
            manual = http.last();
            edit("daily_question", "다른 질문");
        } finally {
            http.hold(null);
            release.countDown();
        }
        awaitClosed(manual);
        check(manual.sent.size() == 0 && !manual.getDoOutput(), "an edited question was still sent");

        stage = "manual question: coaching goal changed while its exchange waits";
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        http.hold(new FakeHttp.Hold(entered, release));
        try {
            click("daily_ask");
            entered(entered);
            manual = http.last();
            coaching.saveGoal(CoachingStore.LOSS);
        } finally {
            http.hold(null);
            release.countDown();
        }
        awaitScreen(context.getString(R.string.daily_coach_changed));
        check(manual.sent.size() == 0 && !manual.getDoOutput(), "question sent after the goal changed");
        coaching.saveGoal(CoachingStore.GROWTH);
        close();
        http.script(exchange -> FakeHttp.Answer.fail(new IOException("unexpected request")));
    }

    private void checkManualFences() throws Exception {
        stage = "settings changed while a question is pending";
        page = launch(new Intent(context, DailyCoachActivity.class).putExtra("exercise", BENCH));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        http.script(FakeHttp.held(entered, release, this::answer));
        edit("daily_question", "오늘 목표를 바꿔 줘");
        click("daily_ask");
        entered(entered);
        connectOpenAi();
        release.countDown();
        awaitScreen(context.getString(R.string.coach_error_changed));
        check(ui(() -> page.getWindow().getDecorView().findViewWithTag("daily_apply") == null), "stale proposal shown");

        stage = "A→B→A on today's goal blocks the older suggestion";
        DailyCoach.Target original = goals.target(BENCH, today);
        http.script(this::answer);
        click("daily_ask");
        awaitScreen(FEEDBACK);
        edit("daily_kg", "50");
        goals.save(BENCH, today, new DailyCoach.Target(new BigDecimal("30"), 5, 5, 0));
        goals.save(BENCH, today, original);
        click("daily_apply");
        check(goals.target(BENCH, today).equals(original), "suggestion overwrote a concurrently edited goal");
        awaitScreen(context.getString(R.string.daily_coach_target_changed));

        stage = "consent revoked between suggestion and apply";
        click("daily_ask");
        awaitScreen(FEEDBACK);
        edit("daily_kg", "50");
        CoachSettings.revoke(context);
        click("daily_apply");
        check(goals.target(BENCH, today).equals(original), "revoked suggestion applied");
        awaitScreen(context.getString(R.string.coach_error_changed));

        stage = "current suggestion applies";
        connectOpenAi();
        click("daily_ask");
        awaitScreen(FEEDBACK);
        edit("daily_kg", "50");
        click("daily_apply");
        check(goals.target(BENCH, today).kg().compareTo(new BigDecimal("50")) == 0, "valid apply");
        close();
    }

    private void checkSettingsScreen() throws Exception {
        stage = "settings screen opens without network and protects the key field";
        int before = http.opened.size();
        page = launch(new Intent(context, CoachSettingsActivity.class));
        check(http.opened.size() == before, "opening settings sent a request");
        check(ui(() -> {
            EditText key = (EditText) tagged("settings_key");
            return key.getText().length() == 0
                    && (key.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0
                    && key.getImportantForAutofill() == View.IMPORTANT_FOR_AUTOFILL_NO && !key.isSaveEnabled()
                    && (page.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
        }), "key field exposes the key");
        check(ui(() -> ((Spinner) tagged("settings_model")).getCount() == 1
                && ((Spinner) tagged("settings_effort")).getCount() == SIXTH.size() + 1
                && !textOf(page.getWindow().getDecorView()).contains(KEY)), "saved choice or key shown");
        close();

        stage = "a key typed before the provider picker reports its initial selection is kept";
        // callActivityOnCreate types the key right after onCreate, before the first layout delivers the
        // picker's initial selection callback.
        int beforeExpiryHint = http.opened.size();
        typeOnCreate = KEY;
        page = launch(new Intent(context, CoachSettingsActivity.class));
        check(typeOnCreate == null, "fixture did not type the key");
        check(ui(() -> KEY.equals(keyText()) && ((Spinner) tagged("settings_vendor")).getSelectedItemPosition() == 0),
                "initial provider callback cleared the typed key");

        stage = "OpenAI key typed, provider switched to Claude: the key is cleared and nothing goes to Anthropic";
        int start = http.opened.size();
        check(start == beforeExpiryHint, "opening settings fetched expiry");
        http.script(this::models);
        select("settings_vendor", 1);
        checkExpiryHint(R.string.coach_key_expiry_openai);
        assertRestoredDraft("claude-opus-5-5", OPUS.indexOf("max") + 1);
        check(http.opened.size() == start, "provider change sent a key");

        stage = "Claude key typed, provider switched to OpenAI: the key is cleared and only the saved OpenAI key is used";
        edit("settings_key", KEY2);
        select("settings_vendor", 0);
        check(ui(() -> keyText().isEmpty()), "Claude key kept for OpenAI");
        click("settings_list");
        awaitScreen(context.getString(R.string.coach_settings_listed, 1));
        check(http.opened.size() == start + 1 && CoachHttp.OPENAI.equals(http.last().getURL().getHost()), "OpenAI list");

        stage = "an OpenAI list landing after the switch to Claude neither fills the picker nor clears the Claude key";
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        http.script(FakeHttp.held(entered, release, this::models));
        click("settings_list");
        entered(entered);
        select("settings_vendor", 1);
        edit("settings_key", KEY2);
        release.countDown();
        SystemClock.sleep(300);
        waitForIdleSync();
        check(ui(() -> ((Spinner) tagged("settings_model")).getCount() == 0 && KEY2.equals(keyText())),
                "late OpenAI list applied to the Claude draft or cleared its key");

        stage = "a Claude list landing after the switch to OpenAI is discarded as well";
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        http.script(FakeHttp.held(entered, release, this::models));
        click("settings_list");
        entered(entered);
        select("settings_vendor", 0);
        release.countDown();
        SystemClock.sleep(300);
        waitForIdleSync();
        assertRestoredDraft("gpt-6.2-sol", SIXTH.indexOf("xhigh") + 1);

        stage = "list, choose model and effort, consent, save";
        select("settings_vendor", 1);
        edit("settings_key", KEY2);
        http.script(this::models);
        click("settings_list");
        awaitModels();
        check(ui(() -> ((Spinner) tagged("settings_effort")).getCount()) == OPUS.size() + 1, "Opus efforts");
        select("settings_effort", 4);
        ui(() -> { ((CheckBox) tagged("settings_consent")).setChecked(true); return null; });
        select("settings_effort", 3);
        check(!ui(() -> ((CheckBox) tagged("settings_consent")).isChecked()), "effort change kept consent");
        select("settings_effort", 4);
        click("settings_save");
        check(CoachSettings.active(context).consented == false || CoachSettings.active(context).vendor
                != CoachModels.Vendor.ANTHROPIC, "saved without consent");
        ui(() -> { ((CheckBox) tagged("settings_consent")).setChecked(true); return null; });
        click("settings_save");
        CoachSettings.Connection saved = CoachSettings.active(context);
        check(saved.vendor == CoachModels.Vendor.ANTHROPIC && "claude-opus-5-5".equals(saved.model)
                && "max".equals(saved.effort) && saved.efforts.equals(OPUS) && saved.adaptive && saved.consented
                && KEY2.equals(saved.key()), "saved connection " + saved);
        check(ui(() -> ((EditText) tagged("settings_key")).getText().length() == 0), "key left in the field");
        String raw = context.getSharedPreferences("coach_connection", Context.MODE_PRIVATE).getString("active", "");
        check(!raw.contains(KEY2) && !raw.contains(KEY) && raw.contains("\"iv\""), "key stored without encryption");

        checkExpiryHint(R.string.coach_key_expiry_anthropic);
        stage = "every credential-bearing model list carried only its own provider's key";
        List<FakeHttp.Exchange> lists;
        synchronized (http.opened) {
            lists = new ArrayList<>(http.opened.subList(start, http.opened.size()));
        }
        int openAi = 0, claude = 0;
        for (FakeHttp.Exchange exchange : lists) {
            check(ownKey(exchange), "key sent to the wrong provider " + exchange.redacted());
            if (CoachHttp.OPENAI.equals(exchange.getURL().getHost())) openAi++;
            else claude++;
        }
        check(openAi >= 2 && claude >= 2, "both directions exercised: OpenAI " + openAi + ", Claude " + claude);
        close();

        stage = "with Claude saved, the picker's initial selection keeps a key typed during creation";
        typeOnCreate = KEY2;
        page = launch(new Intent(context, CoachSettingsActivity.class));
        check(typeOnCreate == null, "fixture did not type the key");
        check(ui(() -> KEY2.equals(keyText()) && ((Spinner) tagged("settings_vendor")).getSelectedItemPosition() == 1),
                "initial Claude selection cleared the typed key");
        close();
    }

    /** Types into the settings key field right after onCreate when {@link #typeOnCreate} is set. */
    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        super.callActivityOnCreate(activity, state);
        String typed = typeOnCreate;
        if (typed != null && activity instanceof CoachSettingsActivity) {
            typeOnCreate = null;
            ((EditText) activity.getWindow().getDecorView().findViewWithTag("settings_key")).setText(typed);
        }
    }

    private void assertRestoredDraft(String model, int effort) throws Exception {
        check(ui(() -> {
            Spinner models = (Spinner) tagged("settings_model");
            Spinner efforts = (Spinner) tagged("settings_effort");
            return models.getCount() == 1 && model.equals(models.getSelectedItem())
                    && efforts.getSelectedItemPosition() == effort && keyText().isEmpty()
                    && !((CheckBox) tagged("settings_consent")).isChecked();
        }), "saved model or reasoning level missing for " + model);
    }

    private void checkExpiryHint(int expected) throws Exception {
        check(ui(() -> {
            TextView hint = (TextView) tagged("settings_key_expiry");
            return hint.getVisibility() == View.VISIBLE && context.getString(expected).contentEquals(hint.getText());
        }), "expiry hint does not match saved connection");
    }

    private String keyText() {
        return ((EditText) tagged("settings_key")).getText().toString();
    }

    private void awaitModels() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (ui(() -> ((Spinner) tagged("settings_model")).getCount()) == 0) {
            check(SystemClock.elapsedRealtime() < deadline, "model list did not arrive");
            SystemClock.sleep(40);
        }
    }

    /** OpenAI requests may only carry the OpenAI key and Anthropic requests only the Claude key. */
    private static boolean ownKey(FakeHttp.Exchange exchange) {
        String host = exchange.getURL().getHost();
        if (CoachHttp.OPENAI.equals(host)) {
            return ("Bearer " + KEY).equals(exchange.headers.get("Authorization")) && !exchange.headers.containsKey("x-api-key");
        }
        return CoachHttp.ANTHROPIC.equals(host) && KEY2.equals(exchange.headers.get("x-api-key"))
                && !exchange.headers.containsKey("Authorization");
    }

    /** A model list in the envelope of whichever provider was called. */
    private FakeHttp.Answer models(FakeHttp.Exchange exchange) throws JSONException {
        if (CoachHttp.ANTHROPIC.equals(exchange.getURL().getHost())) return FakeHttp.Answer.ok(claudeModels());
        return FakeHttp.Answer.ok(new JSONObject().put("object", "list").put("data", new JSONArray()
                .put(new JSONObject().put("id", "gpt-6.2-sol").put("object", "model").put("created", 1))).toString());
    }

    private static String claudeModels() {
        try {
            JSONObject effort = new JSONObject().put("supported", true);
            for (String level : new String[]{"low", "medium", "high", "max"}) {
                effort.put(level, new JSONObject().put("supported", true));
            }
            effort.put("xhigh", new JSONObject().put("supported", false));
            return new JSONObject().put("has_more", false).put("data", new JSONArray().put(new JSONObject()
                    .put("type", "model").put("id", "claude-opus-5-5").put("display_name", "Claude Opus 5.5")
                    .put("capabilities", new JSONObject().put("effort", effort).put("thinking", new JSONObject()
                            .put("types", new JSONObject().put("adaptive", new JSONObject().put("supported", true)))))))
                    .toString();
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private void checkUnreadableSettings() throws Exception {
        stage = "damaged ciphertext reads as not connected";
        SharedPreferences prefs = context.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);
        String good = prefs.getString("active", null);
        JSONObject json = new JSONObject(good);
        String sealed = json.getString("key");
        json.put("key", (sealed.charAt(0) == 'A' ? "B" : "A") + sealed.substring(1));
        check(prefs.edit().putString("active", json.toString()).commit(), "fixture write");
        CoachSettings.reload();
        int before = http.opened.size();
        check(CoachSettings.active(context) == null && CoachLink.connect(context) == null, "damaged key still links");
        check(bind(BENCH).state.get().status() == DefaultCoach.Status.READY, "saved goal must stay visible");
        check(http.opened.size() == before, "damaged settings sent a request");
        check(prefs.edit().putString("active", good).commit(), "fixture restore");
        CoachSettings.reload();
        check(KEY2.equals(CoachSettings.active(context).key()), "restored settings");
    }

    private File preferences() {
        return new File(context.getApplicationInfo().dataDir, "shared_prefs");
    }

    private static JSONObject damaged(String snapshot) throws JSONException {
        JSONObject json = new JSONObject(snapshot);
        String sealed = json.getString("key");
        return json.put("key", (sealed.charAt(0) == 'A' ? "B" : "A") + sealed.substring(1));
    }

    private void checkDurableRevocation() throws Exception {
        SharedPreferences prefs = context.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);

        stage = "revoke records the opt-out without encrypting the key again";
        connectOpenAi();
        JSONObject before = new JSONObject(prefs.getString("active", null));
        CoachSettings.revoke(context);
        JSONObject after = new JSONObject(prefs.getString("active", null));
        check(!after.getBoolean("consented") && !after.getString("generation").equals(before.getString("generation"))
                && after.getString("iv").equals(before.getString("iv"))
                && after.getString("key").equals(before.getString("key")), "revoke re-encrypted the key or kept consent");
        CoachSettings.reload();
        CoachSettings.Connection revoked = CoachSettings.active(context);
        check(revoked != null && !revoked.consented && revoked.key() == null && CoachLink.connect(context) == null,
                "revocation lost on a cold read");

        stage = "a revoke or delete the device cannot store is reported, and sending stops anyway";
        connectOpenAi();
        page = launch(new Intent(context, CoachSettingsActivity.class));
        // A read-only preferences directory makes SharedPreferences commits fail like a failing disk.
        File dir = preferences();
        try {
            check(dir.setWritable(false, false), "fixture: read-only preferences");
            click("settings_revoke");
            check(CoachSettings.generation(context) == null && CoachLink.connect(context) == null,
                    "failed revoke left consent active");
            awaitScreen(context.getString(R.string.coach_settings_revoke_failed));
            click("settings_delete");
            check(CoachSettings.active(context) == null && CoachLink.connect(context) == null,
                    "failed delete left the connection in use");
            awaitScreen(context.getString(R.string.coach_settings_delete_failed));
        } finally {
            dir.setWritable(true, true);
        }
        click("settings_delete");
        awaitScreen(context.getString(R.string.coach_settings_deleted));
        check(ui(() -> tagged("settings_key_expiry").getVisibility() == View.GONE), "deleted key expiry visible");
        close();
        String xml = new String(Files.readAllBytes(new File(dir, "coach_connection.xml").toPath()), "UTF-8");
        KeyStore keystore = KeyStore.getInstance("AndroidKeyStore");
        keystore.load(null);
        check(!xml.contains("name=\"active\"") && !keystore.containsAlias("adaptivefit_coach_key"),
                "confirmed delete left the sealed key or its Keystore key");
        CoachSettings.reload();
        check(CoachSettings.active(context) == null, "deleted connection read back");

        stage = "revoke while the stored key cannot be decrypted; the consented snapshot later reads again";
        connectOpenAi();
        String consented = prefs.getString("active", null);
        check(prefs.edit().putString("active", damaged(consented).toString()).commit(), "fixture write");
        CoachSettings.reload();
        check(CoachSettings.active(context) == null, "fixture: unreadable key");
        CoachSettings.revoke(context);
        check(!new JSONObject(prefs.getString("active", null)).getBoolean("consented"),
                "opt-out not stored while the key was unreadable");
        // The older consented snapshot is what a failed snapshot write would have left on disk.
        check(prefs.edit().putString("active", consented).commit(), "fixture restore");
        CoachSettings.reload();
        CoachSettings.Connection back = CoachSettings.active(context);
        check(back != null && back.key() == null && !back.consented && CoachLink.connect(context) == null,
                "revoked consent came back");
        check(context.getSharedPreferences(FIXTURE, Context.MODE_PRIVATE).edit().putString("tombstoned", consented)
                .commit(), "fixture stash for the restart phase");

        stage = "connection and two saved OpenAI keys left for the restart phase";
        CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", "low", SIXTH, false, KEY + "-second");
        connectClaude();
    }

    private void checkRevocationAfterRestart() throws Exception {
        stage = "after a real cold start the durable tombstone alone keeps a revoked generation revoked";
        SharedPreferences prefs = context.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);
        String current = prefs.getString("active", null);
        String stale = context.getSharedPreferences(FIXTURE, Context.MODE_PRIVATE).getString("tombstoned", null);
        check(current != null && stale != null, "fixture from the first phase missing");
        try {
            check(prefs.edit().putString("active", stale).commit(), "fixture write");
            CoachSettings.reload();
            CoachSettings.Connection back = CoachSettings.active(context);
            check(back != null && back.key() == null && !back.consented && CoachLink.connect(context) == null,
                    "revoked consent returned after restart");
        } finally {
            prefs.edit().putString("active", current).commit();
            CoachSettings.reload();
        }
        check(CoachSettings.generation(context) != null, "restored connection");
    }

    // Run on synthetic storage, then force-stop before checkFailedSaveAfterRestart.
    private void prepareFailedSave() throws Exception {
        stage = "failed preferences writes cannot leak into the next successful commit";
        connectClaude();
        connectOpenAi();
        CoachSettings.SavedKey archived = CoachSettings.savedKeys(context, CoachModels.Vendor.ANTHROPIC).get(0);
        String generation = CoachSettings.generation(context);
        File dir = preferences();
        try {
            check(dir.setWritable(false, false), "make preferences read-only");
            check(!CoachSettings.deleteSelected(context, archived), "delete reported success on read-only storage");
            check(CoachSettings.isCurrent(context, generation), "archived deletion failure stopped active key");
            try {
                CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", "low", SIXTH, false, KEY + "-failed");
                throw new AssertionError("save reported success on read-only storage");
            } catch (java.security.GeneralSecurityException expected) {
                check(CoachLink.connect(context) == null, "failed save allowed coaching");
            }
        } finally {
            check(dir.setWritable(true, true), "restore preferences");
        }
        check(CoachSettings.deleteSelected(context, archived), "could not retry archived deletion");
    }

    private void checkFailedSaveAfterRestart() {
        stage = "independent cold read after a failed save and unrelated successful delete";
        List<CoachSettings.SavedKey> keys = CoachSettings.savedKeys(context, null);
        check(keys.size() == 1 && keys.get(0).active() && keys.get(0).vendor() == CoachModels.Vendor.OPENAI
                && KEY.equals(keys.get(0).unlock(context).key()), "uncommitted key persisted");
    }

    private void checkAfterRestart() throws Exception {
        stage = "cold start keeps the connection, capabilities and the daily cap";
        CoachSettings.Connection saved = CoachSettings.active(context);
        check(saved != null && saved.consented && saved.vendor == CoachModels.Vendor.ANTHROPIC
                && "max".equals(saved.effort) && saved.efforts.equals(OPUS) && saved.adaptive
                && KEY2.equals(saved.key()), "connection lost after restart");
        check(CoachAttempts.claimed(context, SQUAT, today), "daily attempt lost");
        check(bind(SQUAT).state.get().status() == DefaultCoach.Status.ATTEMPTED, "automatic call after restart");
        check(bind(BENCH).state.get().status() == DefaultCoach.Status.READY, "saved goal after restart");
        check(goals.target(BENCH, today).kg().compareTo(new BigDecimal("50")) == 0, "applied goal lost");
        check(CoachAttempts.claimed(context, CLOCK, today.plusDays(40)), "a claim of a later day was lost");
        List<CoachSettings.SavedKey> openAi = CoachSettings.savedKeys(context, CoachModels.Vendor.OPENAI);
        check(openAi.size() == 2 && KEY.equals(openAi.get(0).unlock(context).key())
                && (KEY + "-second").equals(openAi.get(1).unlock(context).key())
                && "low".equals(openAi.get(1).unlock(context).effort), "cold start lost saved keys or settings");
        checkRevocationAfterRestart();
        check(http.opened.isEmpty(), "restart sent a request");
    }

    // ---- UI helpers ----

    private Activity launch(Intent intent) {
        Activity activity = startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        return activity;
    }

    private void close() {
        runOnMainSync(page::finish);
        waitForIdleSync();
        page = null;
    }

    private <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        runOnMainSync(task);
        return task.get();
    }

    private View tagged(Object tag) {
        View view = page.getWindow().getDecorView().findViewWithTag(tag);
        check(view != null, "missing view " + tag);
        return view;
    }

    private void click(Object tag) throws Exception {
        ui(() -> {
            check(tagged(tag).performClick(), "cannot click " + tag);
            return null;
        });
        waitForIdleSync();
    }

    private void edit(String tag, String text) throws Exception {
        ui(() -> {
            ((EditText) tagged(tag)).setText(text);
            return null;
        });
        waitForIdleSync();
    }

    private void select(String tag, int position) throws Exception {
        ui(() -> {
            ((Spinner) tagged(tag)).setSelection(position);
            return null;
        });
        waitForIdleSync();
    }

    private void awaitScreen(String text) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 8000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ui(() -> findText(page.getWindow().getDecorView(), text) != null)) return;
            SystemClock.sleep(40);
        }
        throw new AssertionError("missing text " + text);
    }

    private static View findText(View view, String value) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView text && text.getText().toString().contains(value)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = findText(group.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static String textOf(View view) {
        StringBuilder all = new StringBuilder();
        if (view instanceof TextView text) all.append(text.getText()).append('\n');
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) all.append(textOf(group.getChildAt(i)));
        }
        return all.toString();
    }
}
