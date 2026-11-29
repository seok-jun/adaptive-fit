package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Both vendor adapters against an injected connection, with the device's real org.json. */
public final class CoachProviderTest extends Instrumentation {
    private static final String KEY = "synthetic-test-key-0000";
    private static final LocalDate DAY = LocalDate.of(2026, 11, 29);
    private static final String CARDIO_REF = "day:cardio:2026-11-28";
    private static final String WEIGHT_REF = "day:weight:벤치 프레스:2026-11-28";
    private String stage = "";
    private FakeHttp http;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        try {
            checkOpenAiRequestAndParse();
            checkOpenAiReplyRejections();
            checkAnthropicRequestAndParse();
            checkJsonStringEscapes();
            checkTransportFailures();
            checkModelLists();
            checkMainThreadGuard();
            result.putString("stream", "PASS coach providers: requests, headers, parsing, errors, model lists");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            String trace = android.util.Log.getStackTraceString(failure).replace(KEY, "<redacted>");
            result.putString("stream", "FAIL " + stage + "\n" + trace);
        } finally {
            CoachHttp.connector = original;
        }
        finish(status, result);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static DailyCoach.Request cardio() {
        return new DailyCoach.Request("req-cardio-1", null, "오늘 유산소 목표 시간을 제안해 주세요.", CoachingStore.MAINTAIN,
                DAY, ZoneId.of("Asia/Seoul"), new DailyCoach.Target(null, 0, 0, 30), null,
                Arrays.asList(new DailyCoach.Evidence(CARDIO_REF, "2026-11-28 유산소 실제 합계 20분"),
                        new DailyCoach.Evidence("cardio:7", "2026-11-28T19:00:00+09:00 유산소 실제 20분")));
    }

    private static DailyCoach.Request weight() {
        return new DailyCoach.Request("req-weight-1", "벤치 프레스", "오늘 목표?", CoachingStore.GROWTH, DAY,
                ZoneId.of("Asia/Seoul"), new DailyCoach.Target(new BigDecimal("45"), 10, 4, 0), null,
                Arrays.asList(new DailyCoach.Evidence(WEIGHT_REF, "2026-11-28 벤치 프레스 실제 합계 3세트"),
                        new DailyCoach.Evidence("set:3", "2026-11-28T18:00:00+09:00 벤치 프레스 실제 40kg × 8회")));
    }

    private static String reply(String id, String refs, String proposal) {
        return "{\"requestId\":\"" + id + "\",\"feedback\":\"어제 목표 30분 중 20분을 했어요.\",\"refs\":" + refs
                + ",\"proposal\":" + proposal + "}";
    }

    private static String openAi(String text) throws Exception {
        JSONObject message = new JSONObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .put("content", new JSONArray().put(new JSONObject().put("type", "output_text").put("text", text)
                        .put("annotations", new JSONArray())));
        JSONObject reasoning = new JSONObject().put("type", "reasoning").put("id", "rs_1")
                .put("summary", new JSONArray());
        // The top-level output_text is an SDK convenience; a valid-looking decoy proves it is not read.
        return new JSONObject().put("id", "resp_1").put("object", "response").put("status", "completed")
                .put("output_text", reply("req-cardio-1", "[\"" + CARDIO_REF + "\"]", "{\"minutes\":45}"))
                .put("output", new JSONArray().put(reasoning).put(message)).toString();
    }

    private static String anthropic(String text, String stop) throws Exception {
        return new JSONObject().put("id", "msg_1").put("type", "message").put("role", "assistant")
                .put("model", "claude-opus-5-5").put("stop_reason", stop)
                .put("content", new JSONArray()
                        .put(new JSONObject().put("type", "thinking").put("thinking", "{\"requestId\":\"decoy\"}")
                                .put("signature", "sig"))
                        .put(new JSONObject().put("type", "text").put("text", text))).toString();
    }

    private DailyCoach.Failure.Kind failure(DailyCoach.Provider provider, DailyCoach.Request request) {
        try {
            provider.answer(request);
        } catch (DailyCoach.Failure failure) {
            return failure.kind;
        } catch (Exception other) {
            throw new AssertionError("untyped failure " + other.getClass().getSimpleName());
        }
        return null;
    }

    private void install(FakeHttp.Script script) {
        http = new FakeHttp(script);
        CoachHttp.connector = http;
    }

    private void checkJsonStringEscapes() throws Exception {
        String template = reply("req-cardio-1", "[\"" + CARDIO_REF + "\"]", "{\"minutes\":20}");
        String feedback = "어제 목표 30분 중 20분을 했어요.";
        List<DailyCoach.Provider> providers = Arrays.asList(
                new OpenAiCoach(KEY, "gpt-6.2-sol", null),
                new AnthropicCoach(KEY, "claude-opus-5-5", null, false));
        for (DailyCoach.Provider provider : providers) {
            stage = provider.getClass().getSimpleName() + " JSON string escapes";
            for (String invalid : Arrays.asList("\\q", "\n", "\t", "\0", "\\u12", "\\u00G0", "\\u１２３４")) {
                String text = template.replace(feedback, "prefix" + invalid + "suffix");
                installVendorReply(text);
                check(failure(provider, cardio()) == DailyCoach.Failure.Kind.INVALID, stage);
            }
            String escaped = "before\\\"\\\\\\/\\b\\f\\n\\r\\t\\uD55Cafter";
            installVendorReply(template.replace(feedback, escaped));
            check("before\"\\/\b\f\n\r\t한after".equals(provider.answer(cardio()).feedback()), stage);
        }
    }

    private void installVendorReply(String text) {
        install(exchange -> FakeHttp.Answer.ok(exchange.getURL().getHost().equals(CoachHttp.OPENAI)
                ? openAi(text) : anthropic(text, "end_turn")));
    }

    private void checkOpenAiRequestAndParse() throws Exception {
        stage = "OpenAI Responses request mapping and raw output parsing";
        String text = reply("req-cardio-1", "[\"" + CARDIO_REF + "\"]", "{\"minutes\":20}");
        install(exchange -> FakeHttp.Answer.ok(openAi(text)));
        DailyCoach.Response response = new OpenAiCoach(KEY, "gpt-6.2-sol", "xhigh").answer(cardio());
        FakeHttp.Exchange sent = http.last();
        check(http.opened.size() == 1, "one exchange per answer");
        check(sent.getURL().toString().equals("https://api.openai.com/v1/responses"), "endpoint " + sent.redacted());
        check("POST".equals(sent.getRequestMethod()), "method");
        check(("Bearer " + KEY).equals(sent.headers.get("Authorization")), "bearer header " + sent.redacted());
        check(!sent.headers.containsKey("x-api-key"), "anthropic header on OpenAI " + sent.redacted());
        check("application/json".equals(sent.headers.get("Content-Type")), "content type");
        check(!sent.getInstanceFollowRedirects() && !sent.getUseCaches(), "redirects or cache enabled");
        check(sent.fixedLength() == sent.sent.size() && sent.fixedLength() > 0, "body not fixed-length streamed");
        check(sent.connectTimeoutSet > 0 && sent.readTimeoutSet > 0, "unbounded timeouts");
        check(!sent.onMain && sent.disconnected, "network on main or connection left open");
        JSONObject body = new JSONObject(sent.body());
        check("gpt-6.2-sol".equals(body.getString("model")), "model");
        check(!body.getBoolean("store"), "store must be false");
        check("xhigh".equals(body.getJSONObject("reasoning").getString("effort")), "effort");
        check(body.getInt("max_output_tokens") == CoachModels.outputBudget("xhigh"), "output budget");
        Set<String> keys = keys(body);
        check(keys.equals(new HashSet<>(Arrays.asList("model", "instructions", "input", "store",
                "max_output_tokens", "reasoning"))), "unexpected request fields " + keys);
        JSONObject input = new JSONObject(body.getString("input"));
        check(keys(input).equals(new HashSet<>(Arrays.asList("requestId", "kind", "exercise", "question", "goal",
                "date", "timeZone", "yesterdayTarget", "todayTarget", "evidence"))), "input fields " + keys(input));
        check("req-cardio-1".equals(input.getString("requestId")) && "cardio".equals(input.getString("kind"))
                && input.getJSONObject("yesterdayTarget").getInt("minutes") == 30
                && input.getJSONArray("evidence").length() == 2, "input content");
        check("req-cardio-1".equals(response.requestId()) && response.refs().equals(Collections.singletonList(CARDIO_REF))
                && response.proposal().minutes() == 20 && response.proposal().kg() == null, "parsed cardio reply");

        install(exchange -> FakeHttp.Answer.ok(openAi(text)));
        new OpenAiCoach(KEY, "gpt-4.1", null).answer(cardio());
        JSONObject plain = new JSONObject(http.last().body());
        check(!plain.has("reasoning") && plain.getInt("max_output_tokens") == CoachModels.outputBudget(null),
                "default effort must omit the reasoning field");
        install(exchange -> { throw new AssertionError("unsupported effort was sent"); });
        check(failure(CoachLink.provider(new CoachSettings.Connection("g", CoachModels.Vendor.OPENAI, "gpt-4.1",
                "high", Collections.emptyList(), false, true, KEY)), cardio()) == DailyCoach.Failure.Kind.MODEL
                && http.opened.isEmpty(), "unsupported effort must fail before sending");
    }

    private void checkOpenAiReplyRejections() throws Exception {
        stage = "OpenAI and shared reply rejection";
        OpenAiCoach coach = new OpenAiCoach(KEY, "gpt-6.2-astra", null);
        String good = "[\"" + CARDIO_REF + "\"]";
        Object[][] cases = {
                {reply("req-other", good, "{\"minutes\":20}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", "[\"day:cardio:2020-01-01\"]", "{\"minutes\":20}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", "[]", "{\"minutes\":20}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "{\"minutes\":20.0}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "{\"minutes\":-5}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "{\"minutes\":20,\"kg\":40}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "{\"kg\":40,\"reps\":8,\"sets\":3}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "{\"minutes\":\"20\"}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "null").replace("}", ",\"extra\":1}"), DailyCoach.Failure.Kind.INVALID},
                {reply("req-cardio-1", good, "null") + " trailing", DailyCoach.Failure.Kind.INVALID},
                {"{\"requestId\":\"req-cardio-1\",\"feedback\":\"잘림", DailyCoach.Failure.Kind.INVALID},
        };
        for (Object[] item : cases) {
            install(exchange -> FakeHttp.Answer.ok(openAi((String) item[0])));
            check(failure(coach, cardio()) == item[1], "accepted invalid reply: " + item[0]);
        }

        stage = "strict reply JSON: what a lenient parser would accept is refused";
        String valid = reply("req-cardio-1", good, "{\"minutes\":20}");
        String[] lenient = {
                valid.replace("\"requestId\":", "requestId:"),
                valid.replace("\"minutes\":", "minutes:"),
                valid.replace('"', '\''),
                valid.replace("\"req-cardio-1\"", "'req-cardio-1'"),
                "/* note */" + valid,
                "// note\n" + valid,
                "# note\n" + valid,
                valid.replace("{\"minutes\":20}", "{\"minutes\":20 /* min */}"),
                valid.replace("\"feedback\":\"어제 목표 30분 중 20분을 했어요.\"", "\"feedback\":어제"),
                valid.replace("{\"minutes\":20}", "{\"minutes\":20,}"),
                valid.replace(good, "[\"" + CARDIO_REF + "\",]"),
                valid.replace("\"refs\":", "\"refs\"=>"),
                valid.replace(",\"refs\"", ";\"refs\""),
                valid.replace("\"requestId\":\"req-cardio-1\"", "\"requestId\":\"req-other\",\"requestId\":\"req-cardio-1\""),
                valid.replace("\"requestId\":\"req-cardio-1\"", "\"requestId\":\"req-cardio-1\",\"requestId\":\"req-cardio-1\""),
                reply("req-cardio-1", good, "{\"minutes\":20,\"minutes\":25}"),
                reply("req-cardio-1", good, "{\"minutes\":{\"value\":20}}"),
                reply("req-cardio-1", good, "{\"minutes\":[20]}"),
                reply("req-cardio-1", good, "{\"minutes\":" + nested(20_000) + "}"),
                valid.replace("{\"requestId\"", "{\"extra\":" + nested(20_000) + ",\"requestId\""),
                reply("req-cardio-1", good, nested(20_000)),
                reply("req-cardio-1", good, "{\"minutes\":2e1}"),
                reply("req-cardio-1", good, "{\"minutes\":020}"),
                reply("req-cardio-1", good, "{\"minutes\":+20}"),
                reply("req-cardio-1", good, "{\"minutes\":20e999999999}"),
                reply("req-cardio-1", good, "{\"minutes\":true}"),
                reply("req-cardio-1", good, "NULL"),
                reply("req-cardio-1", good, "Null"),
                valid + valid,
                "[" + valid + "]",
                "\"" + valid.replace("\"", "\\\"") + "\"",
        };
        for (String text : lenient) {
            install(exchange -> FakeHttp.Answer.ok(openAi(text)));
            check(failure(coach, cardio()) == DailyCoach.Failure.Kind.INVALID,
                    "accepted non-strict reply: " + (text.length() > 200 ? text.substring(0, 200) + "…" : text));
        }
        install(exchange -> FakeHttp.Answer.ok(openAi(" \n" + valid + "\n ")));
        check(coach.answer(cardio()).proposal().minutes() == 20, "surrounding whitespace is valid JSON");
        install(exchange -> FakeHttp.Answer.ok("```json\n" + "x" + "\n```"));
        check(failure(coach, cardio()) == DailyCoach.Failure.Kind.INVALID, "non-JSON body");

        install(exchange -> FakeHttp.Answer.ok(new JSONObject(openAi(reply("req-cardio-1", good, "null")))
                .put("status", "incomplete").toString()));
        check(failure(coach, cardio()) == DailyCoach.Failure.Kind.TRUNCATED, "incomplete response");
        install(exchange -> {
            JSONObject root = new JSONObject(openAi(reply("req-cardio-1", good, "null")));
            root.getJSONArray("output").getJSONObject(1).getJSONArray("content")
                    .put(new JSONObject().put("type", "refusal").put("refusal", "no"));
            return FakeHttp.Answer.ok(root.toString());
        });
        check(failure(coach, cardio()) == DailyCoach.Failure.Kind.REFUSED, "refusal");
        install(exchange -> FakeHttp.Answer.ok(new JSONObject(openAi(reply("req-cardio-1", good, "null")))
                .put("output", new JSONArray()).toString()));
        check(failure(coach, cardio()) == DailyCoach.Failure.Kind.INVALID, "SDK output_text must not be read");

        install(exchange -> FakeHttp.Answer.ok(openAi("```json\n" + reply("req-cardio-1", good, "null") + "\n```")));
        DailyCoach.Response feedbackOnly = coach.answer(cardio());
        check(feedbackOnly.proposal() == null && feedbackOnly.refs().equals(Collections.singletonList(CARDIO_REF)), "fenced feedback reply");
    }

    private void checkAnthropicRequestAndParse() throws Exception {
        stage = "Anthropic Messages request mapping and text block parsing";
        String text = reply("req-weight-1", "[\"" + WEIGHT_REF + "\",\"set:3\"]", "{\"kg\":47.5,\"reps\":8,\"sets\":3}");
        install(exchange -> FakeHttp.Answer.ok(anthropic(text, "end_turn")));
        DailyCoach.Response response = new AnthropicCoach(KEY, "claude-opus-5-5", "high", true).answer(weight());
        FakeHttp.Exchange sent = http.last();
        check(sent.getURL().toString().equals("https://api.anthropic.com/v1/messages"), "endpoint " + sent.redacted());
        check(KEY.equals(sent.headers.get("x-api-key")) && !sent.headers.containsKey("Authorization"),
                "anthropic key header " + sent.redacted());
        check(AnthropicCoach.VERSION.equals(sent.headers.get("anthropic-version")), "version header");
        check(!sent.getInstanceFollowRedirects() && sent.fixedLength() == sent.sent.size(), "redirect/streaming");
        JSONObject body = new JSONObject(sent.body());
        check("claude-opus-5-5".equals(body.getString("model"))
                && body.getInt("max_tokens") == CoachModels.outputBudget("high"), "model and max_tokens");
        check("high".equals(body.getJSONObject("output_config").getString("effort")), "effort");
        check("adaptive".equals(body.getJSONObject("thinking").getString("type")), "adaptive thinking");
        check(body.getJSONArray("messages").length() == 1
                && "user".equals(body.getJSONArray("messages").getJSONObject(0).getString("role")), "messages");
        check(keys(body).equals(new HashSet<>(Arrays.asList("model", "max_tokens", "system", "messages",
                "output_config", "thinking"))), "unexpected fields " + keys(body));
        DailyCoach.Target target = response.proposal();
        check(target.kg().compareTo(new BigDecimal("47.5")) == 0 && target.reps() == 8 && target.sets() == 3
                && target.minutes() == 0, "weight proposal units");
        check(response.refs().equals(Arrays.asList(WEIGHT_REF, "set:3")), "weight refs");

        install(exchange -> FakeHttp.Answer.ok(anthropic(text, "end_turn")));
        new AnthropicCoach(KEY, "claude-haiku-5-5", null, false).answer(weight());
        JSONObject plain = new JSONObject(http.last().body());
        check(!plain.has("output_config") && !plain.has("thinking"), "default must omit effort and thinking");

        AnthropicCoach coach = new AnthropicCoach(KEY, "claude-opus-5-5", null, false);
        install(exchange -> FakeHttp.Answer.ok(anthropic(text, "max_tokens")));
        check(failure(coach, weight()) == DailyCoach.Failure.Kind.TRUNCATED, "max_tokens stop");
        install(exchange -> FakeHttp.Answer.ok(anthropic(text, "refusal")));
        check(failure(coach, weight()) == DailyCoach.Failure.Kind.REFUSED, "refusal stop");
        install(exchange -> FakeHttp.Answer.ok(anthropic(reply("req-weight-1", "[\"" + WEIGHT_REF + "\"]",
                "{\"kg\":-1,\"reps\":8,\"sets\":3}"), "end_turn")));
        check(failure(coach, weight()) == DailyCoach.Failure.Kind.INVALID, "negative weight");
        install(exchange -> FakeHttp.Answer.ok(anthropic(reply("req-weight-1", "[\"" + WEIGHT_REF + "\"]",
                "{\"kg\":40,\"reps\":8.5,\"sets\":3}"), "end_turn")));
        check(failure(coach, weight()) == DailyCoach.Failure.Kind.INVALID, "decimal reps");
        install(exchange -> FakeHttp.Answer.ok(anthropic(reply("req-weight-1", "[\"" + WEIGHT_REF + "\"]",
                "{\"minutes\":20}"), "end_turn")));
        check(failure(coach, weight()) == DailyCoach.Failure.Kind.INVALID, "cardio unit on weight");
        // DailyCoach.Target.valid is the contract: no weight, precision, set or minute ceiling of the app's own.
        install(exchange -> FakeHttp.Answer.ok(anthropic(reply("req-weight-1", "[\"" + WEIGHT_REF + "\"]",
                "{\"kg\":1200.125,\"reps\":100,\"sets\":25}"), "end_turn")));
        DailyCoach.Target heavy = coach.answer(weight()).proposal();
        check(heavy.kg().compareTo(new BigDecimal("1200.125")) == 0 && heavy.reps() == 100 && heavy.sets() == 25,
                "valid weight proposal rejected " + heavy);
        install(exchange -> FakeHttp.Answer.ok(anthropic(reply("req-cardio-1", "[\"" + CARDIO_REF + "\"]",
                "{\"minutes\":700}"), "end_turn")));
        check(coach.answer(cardio()).proposal().minutes() == 700, "valid cardio proposal rejected");
        Object[][] unrepresentable = {
                {"req-weight-1", WEIGHT_REF, "{\"kg\":40,\"reps\":101,\"sets\":3}", "reps above the goal contract"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":40,\"reps\":8,\"sets\":0}", "zero sets"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":1e400,\"reps\":8,\"sets\":3}", "infinite weight"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":40,\"reps\":8,\"sets\":3000000000}", "sets beyond int"},
                {"req-cardio-1", CARDIO_REF, "{\"minutes\":3000000000}", "minutes beyond int"},
                {"req-cardio-1", CARDIO_REF, "{\"minutes\":0}", "zero minutes"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":1e-400,\"reps\":8,\"sets\":3}", "vanishing weight exponent"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":4e999999999,\"reps\":8,\"sets\":3}", "huge weight exponent"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":4e9999999999,\"reps\":8,\"sets\":3}", "exponent beyond int"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":1.0000000000000000000000000000001,\"reps\":8,\"sets\":3}",
                        "weight digits beyond the stored text"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":\"40\",\"reps\":8,\"sets\":3}", "weight as a string"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":40,\"reps\":8,\"sets\":3,\"kg\":41}", "duplicate weight"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":40,\"reps\":8e0,\"sets\":3}", "reps with an exponent"},
                {"req-weight-1", WEIGHT_REF, "{\"kg\":40,\"reps\":8,\"sets\":3,\"minutes\":20}", "mixed units"},
        };
        for (Object[] item : unrepresentable) {
            install(exchange -> FakeHttp.Answer.ok(anthropic(reply((String) item[0], "[\"" + item[1] + "\"]",
                    (String) item[2]), "end_turn")));
            check(failure(coach, "req-cardio-1".equals(item[0]) ? cardio() : weight())
                    == DailyCoach.Failure.Kind.INVALID, "accepted " + item[3]);
        }
        // Established valid weights keep working in every JSON number form.
        Object[][] weights = {{"4.75e1", "47.5"}, {"0", "0"}, {"0.0", "0"}, {"40.50", "40.5"}, {"1.2E3", "1200"},
                {"1200.125", "1200.125"}};
        for (Object[] item : weights) {
            install(exchange -> FakeHttp.Answer.ok(anthropic(reply("req-weight-1", "[\"" + WEIGHT_REF + "\"]",
                    "{\"kg\":" + item[0] + ",\"reps\":8,\"sets\":3}"), "end_turn")));
            BigDecimal kg = coach.answer(weight()).proposal().kg();
            check(kg.compareTo(new BigDecimal((String) item[1])) == 0 && kg.toPlainString().equals(item[1]),
                    "valid weight " + item[0] + " read as " + kg.toPlainString());
        }
    }

    /** Arrays nested {@code depth} deep, the kind of input a recursive parser descends into before validating. */
    private static String nested(int depth) {
        StringBuilder text = new StringBuilder(depth * 2);
        for (int i = 0; i < depth; i++) text.append('[');
        for (int i = 0; i < depth; i++) text.append(']');
        return text.toString();
    }

    private void checkTransportFailures() throws Exception {
        stage = "typed HTTP and network failures without retries";
        Object[][] cases = {
                {FakeHttp.Answer.status(401, "{\"error\":{\"type\":\"authentication_error\"}}"), DailyCoach.Failure.Kind.AUTH},
                {FakeHttp.Answer.status(403, "{}"), DailyCoach.Failure.Kind.AUTH},
                {FakeHttp.Answer.status(429, "{\"error\":{\"code\":\"insufficient_quota\"}}"), DailyCoach.Failure.Kind.RATE_LIMIT},
                {FakeHttp.Answer.status(404, "{\"error\":{\"code\":\"model_not_found\"}}"), DailyCoach.Failure.Kind.MODEL},
                {FakeHttp.Answer.status(400, "{\"error\":{\"param\":\"reasoning.effort\"}}"), DailyCoach.Failure.Kind.MODEL},
                {FakeHttp.Answer.status(500, "boom"), DailyCoach.Failure.Kind.SERVER},
                {FakeHttp.Answer.status(529, "{\"error\":{\"type\":\"overloaded_error\"}}"), DailyCoach.Failure.Kind.SERVER},
                {FakeHttp.Answer.status(307, ""), DailyCoach.Failure.Kind.SERVER},
                {FakeHttp.Answer.fail(new SocketTimeoutException("t")), DailyCoach.Failure.Kind.TIMEOUT},
                {FakeHttp.Answer.fail(new UnknownHostException("api.openai.com")), DailyCoach.Failure.Kind.OFFLINE},
                {FakeHttp.Answer.fail(new IOException("reset")), DailyCoach.Failure.Kind.OFFLINE},
                {FakeHttp.Answer.ok("{" + "\"pad\":\"" + new String(new char[Math.max(OpenAiCoach.REPLY_BYTES, AnthropicCoach.REPLY_BYTES)]).replace('\0', 'x') + "\"}"), DailyCoach.Failure.Kind.INVALID},
        };
        for (DailyCoach.Provider provider : new DailyCoach.Provider[]{new OpenAiCoach(KEY, "gpt-6.2-sol", "low"),
                new AnthropicCoach(KEY, "claude-opus-5-5", "low", false)}) {
            for (Object[] item : cases) {
                install(exchange -> (FakeHttp.Answer) item[0]);
                DailyCoach.Failure.Kind kind = failure(provider, provider instanceof OpenAiCoach ? cardio() : weight());
                check(kind == item[1], provider + " status " + ((FakeHttp.Answer) item[0]).status() + " → " + kind);
                check(http.opened.size() == 1, provider + " retried or followed a redirect");
                check(http.last().disconnected, "connection not closed after failure");
            }
        }
        DailyCoach.Failure typed = new DailyCoach.Failure(DailyCoach.Failure.Kind.AUTH);
        check(!String.valueOf(typed.getMessage()).contains(KEY) && typed.getCause() == null, "failure leaks detail");
        CoachSettings.Connection connection = new CoachSettings.Connection("g", CoachModels.Vendor.ANTHROPIC,
                "claude-opus-5-5", "high", Collections.singletonList("high"), true, true, KEY);
        check(!connection.toString().contains(KEY) && !new OpenAiCoach(KEY, "m", null).toString().contains(KEY)
                && !new AnthropicCoach(KEY, "m", null, false).toString().contains(KEY), "toString leaks the key");
        check(!CoachLink.label(connection).contains(KEY), "label leaks the key");
    }

    private void checkModelLists() throws Exception {
        stage = "OpenAI list filter and Anthropic pagination with capabilities";
        JSONArray data = new JSONArray();
        String[] ids = {"gpt-6.2-sol", "gpt-6.2-astra", "gpt-6.3-sol", "gpt-image-1", "whisper-1", "tts-1",
                "text-embedding-3-large", "gpt-4o-audio-preview", "gpt-realtime", "gpt-5-codex", "gpt-5.2-pro",
                "dall-e-3", "omni-moderation-latest", "gpt-5-mini"};
        for (int i = 0; i < ids.length; i++) {
            data.put(new JSONObject().put("id", ids[i]).put("object", "model").put("created", 1000 + i)
                    .put("owned_by", "system"));
        }
        // Named 5.6 models and snapshots are offered; a passed optional shutdown_date removes a model,
        // a future one keeps it callable. Modality variants of known families stay excluded.
        long past = 1_600_000_000L, future = 4_102_444_800L;
        data.put(new JSONObject().put("id", "gpt-5.6-sol").put("object", "model").put("created", 2000))
                .put(new JSONObject().put("id", "gpt-5.6-sol-2026-09-01").put("object", "model").put("created", 2001))
                .put(new JSONObject().put("id", "gpt-5.4-nano").put("object", "model").put("created", 2002))
                .put(new JSONObject().put("id", "gpt-6-luna").put("object", "model").put("created", 2003)
                        .put("shutdown_date", past))
                .put(new JSONObject().put("id", "gpt-5.2").put("object", "model").put("created", 2004)
                        .put("shutdown_date", "2020-01-01"))
                .put(new JSONObject().put("id", "gpt-5.5").put("object", "model").put("created", 2005)
                        .put("shutdown_date", future))
                .put(new JSONObject().put("id", "gpt-5.6-sol-realtime").put("object", "model").put("created", 2006));
        install(exchange -> FakeHttp.Answer.ok(new JSONObject().put("object", "list").put("data", data).toString()));
        List<CoachModels.Choice> openAi = OpenAiCoach.models(KEY);
        FakeHttp.Exchange list = http.last();
        check("GET".equals(list.getRequestMethod()) && list.sent.size() == 0 && !list.getDoOutput(), "list sent a body");
        check(list.getURL().toString().equals(OpenAiCoach.MODELS), "list endpoint");
        check(list.headers.keySet().equals(new HashSet<>(Arrays.asList("Authorization", "Accept"))),
                "list must send authentication only " + list.redacted());
        List<String> offered = new ArrayList<>();
        java.util.Map<String, List<String>> efforts = new java.util.HashMap<>();
        for (CoachModels.Choice choice : openAi) {
            offered.add(choice.id());
            efforts.put(choice.id(), choice.efforts());
        }
        check(offered.equals(Arrays.asList("gpt-5.5", "gpt-5.4-nano", "gpt-5.6-sol-2026-09-01", "gpt-5.6-sol",
                "gpt-5-mini", "gpt-6.3-sol", "gpt-6.2-astra", "gpt-6.2-sol")), "OpenAI offered " + offered);
        List<String> full = Arrays.asList("none", "low", "medium", "high", "xhigh", "max");
        check(efforts.get("gpt-6.2-sol").contains("max") && efforts.get("gpt-6.3-sol").isEmpty()
                && efforts.get("gpt-5.6-sol").equals(full) && efforts.get("gpt-5.6-sol-2026-09-01").equals(full)
                && efforts.get("gpt-5.4-nano").equals(full.subList(0, 5)) && efforts.get("gpt-5.5").equals(full.subList(0, 5)),
                "OpenAI efforts " + efforts);

        AtomicReference<String> secondUrl = new AtomicReference<>();
        install(exchange -> {
            String url = exchange.getURL().toString();
            check(KEY.equals(exchange.headers.get("x-api-key"))
                    && AnthropicCoach.VERSION.equals(exchange.headers.get("anthropic-version"))
                    && !exchange.headers.containsKey("Authorization"), "anthropic list headers " + exchange.redacted());
            if (!url.contains("after_id")) {
                JSONObject effort = new JSONObject().put("supported", true);
                for (String level : new String[]{"low", "medium", "high", "xhigh", "max"}) {
                    effort.put(level, new JSONObject().put("supported", !"xhigh".equals(level)));
                }
                JSONObject capabilities = new JSONObject().put("effort", effort).put("thinking", new JSONObject()
                        .put("supported", true).put("types", new JSONObject()
                                .put("adaptive", new JSONObject().put("supported", true))
                                .put("enabled", new JSONObject().put("supported", true))));
                return FakeHttp.Answer.ok(new JSONObject().put("data", new JSONArray()
                        .put(new JSONObject().put("type", "model").put("id", "claude-opus-5-5")
                                .put("display_name", "Claude Opus 5.5").put("capabilities", capabilities)))
                        .put("has_more", true).put("first_id", "claude-opus-5-5").put("last_id", "claude-opus-5-5")
                        .toString());
            }
            secondUrl.set(url);
            return FakeHttp.Answer.ok(new JSONObject().put("data", new JSONArray()
                    .put(new JSONObject().put("type", "model").put("id", "claude-haiku-5-5")
                            .put("display_name", "Claude Haiku 5.5"))
                    .put(new JSONObject().put("type", "model").put("id", "claude-sonnet-4-5")
                            .put("lifecycle", new JSONObject().put("status", "deprecated")))
                    .put(new JSONObject().put("type", "model").put("id", "claude-opus-4-1")
                            .put("lifecycle", new JSONObject().put("status", "retired")))
                    .put(new JSONObject().put("type", "model").put("id", "claude-3-haiku").put("lifecycle", "retired")))
                    .put("has_more", false).put("last_id", "claude-3-haiku").toString());
        });
        List<CoachModels.Choice> claude = AnthropicCoach.models(KEY);
        check(http.opened.size() == 2 && secondUrl.get().endsWith("after_id=claude-opus-5-5"), "pagination");
        check(claude.size() == 3 && claude.get(0).efforts().equals(Arrays.asList("low", "medium", "high", "max"))
                && claude.get(0).adaptive(), "Opus capabilities " + claude.get(0));
        check(claude.get(1).efforts().isEmpty() && !claude.get(1).adaptive(), "missing capabilities default only");
        check("claude-sonnet-4-5".equals(claude.get(2).id()), "deprecated but callable model dropped or retired kept");

        // Listing is not proof of callability: a model the provider no longer serves fails as MODEL at call time.
        install(exchange -> FakeHttp.Answer.status(404, "{\"type\":\"error\",\"error\":{\"type\":\"not_found_error\"}}"));
        check(failure(new AnthropicCoach(KEY, "claude-sonnet-4-5", null, false), weight()) == DailyCoach.Failure.Kind.MODEL,
                "deprecated model refused at call time");
        install(exchange -> FakeHttp.Answer.status(404, "{\"error\":{\"code\":\"model_not_found\"}}"));
        check(failure(new OpenAiCoach(KEY, "gpt-5.5", "xhigh"), cardio()) == DailyCoach.Failure.Kind.MODEL,
                "listed OpenAI model refused at call time");

        install(exchange -> FakeHttp.Answer.status(401, "{}"));
        try {
            AnthropicCoach.models(KEY);
            throw new AssertionError("unauthorised list accepted");
        } catch (DailyCoach.Failure failure) {
            check(failure.kind == DailyCoach.Failure.Kind.AUTH, "list auth failure");
        }
    }

    private void checkMainThreadGuard() throws Exception {
        stage = "network calls refused on the main thread";
        install(exchange -> FakeHttp.Answer.ok("{}"));
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        runOnMainSync(() -> {
            try {
                OpenAiCoach.models(KEY);
            } catch (Throwable failure) {
                thrown.set(failure);
            }
        });
        check(thrown.get() instanceof IllegalStateException && http.opened.isEmpty(), "main-thread network allowed");
        check(CoachHttp.https(new java.net.URL("https://api.openai.com/v1/models")) instanceof javax.net.ssl.HttpsURLConnection,
                "fixed host must open TLS");
        for (String blocked : new String[]{"http://api.openai.com/v1/models", "https://example.com/v1/models",
                "https://api.openai.com:8443/v1/models", "https://user@api.anthropic.com/v1/models"}) {
            try {
                CoachHttp.https(new java.net.URL(blocked));
                throw new AssertionError("opened " + blocked);
            } catch (IOException expected) {
                // Only the two fixed HTTPS hosts are reachable.
            }
        }
    }

    private static Set<String> keys(JSONObject json) {
        Set<String> keys = new HashSet<>();
        for (java.util.Iterator<String> names = json.keys(); names.hasNext(); ) keys.add(names.next());
        return keys;
    }
}
