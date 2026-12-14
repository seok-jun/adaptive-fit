package org.adaptivefit.mobile;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** OpenAI Responses API with the user's own key. Knows neither the database nor any Activity. */
final class OpenAiCoach implements DailyCoach.Provider {
    static final String MODELS = "https://" + CoachHttp.OPENAI + "/v1/models";
    static final String RESPONSES = "https://" + CoachHttp.OPENAI + "/v1/responses";
    static final int REPLY_BYTES = 512 * 1024, LIST_BYTES = 1024 * 1024;
    private final String key, model, effort;

    OpenAiCoach(String key, String model, String effort) {
        this.key = key;
        this.model = model;
        this.effort = effort;
    }

    private static Map<String, String> headers(String key, boolean json) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + key);
        headers.put("Accept", "application/json");
        if (json) headers.put("Content-Type", "application/json");
        return headers;
    }

    /** Sends only the key. The account's list is intersected with the coaching text models. */
    static List<CoachModels.Choice> models(String key) throws DailyCoach.Failure {
        CoachHttp.Reply reply = CoachHttp.exchange(MODELS, "GET", headers(key, false), null, LIST_BYTES);
        if (reply.status() != 200) throw DailyCoach.Failure.forStatus(reply.status());
        List<CoachModels.Choice> choices = new ArrayList<>();
        try {
            JSONArray data = new JSONObject(reply.body()).getJSONArray("data");
            List<Long> created = new ArrayList<>();
            Instant now = Instant.now();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null || !(item.opt("id") instanceof String id)) continue;
                if (CoachModels.shutDown(item.opt("shutdown_date"), now)) continue;
                CoachModels.Choice choice = CoachModels.openAi(id);
                if (choice == null) continue;
                long time = item.optLong("created");
                int at = 0;
                while (at < created.size() && created.get(at) >= time) at++;
                created.add(at, time);
                choices.add(at, choice);
            }
        } catch (JSONException malformed) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        }
        return choices;
    }

    String body(DailyCoach.Request request) throws JSONException {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("instructions", CoachJson.instructions(request));
        body.put("input", CoachJson.input(request));
        body.put("store", false);
        body.put("max_output_tokens", CoachModels.outputBudget(effort));
        if (effort != null) body.put("reasoning", new JSONObject().put("effort", effort));
        return body.toString();
    }

    @Override public DailyCoach.Response answer(DailyCoach.Request request) throws DailyCoach.Failure {
        byte[] payload;
        try {
            payload = body(request).getBytes(StandardCharsets.UTF_8);
        } catch (JSONException unexpected) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        }
        CoachHttp.Reply reply = CoachHttp.exchange(RESPONSES, "POST", headers(key, true), payload, REPLY_BYTES);
        if (reply.status() != 200) throw DailyCoach.Failure.forStatus(reply.status());
        return CoachJson.reply(text(reply.body()), request);
    }

    /** The assistant message in the raw output array. The SDK-only output_text field is not read. */
    static String text(String body) throws DailyCoach.Failure {
        try {
            JSONObject root = new JSONObject(body);
            String status = root.optString("status");
            if ("incomplete".equals(status)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.TRUNCATED);
            if (!"completed".equals(status)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
            JSONArray output = root.getJSONArray("output");
            StringBuilder text = new StringBuilder();
            boolean refused = false;
            for (int i = 0; i < output.length(); i++) {
                JSONObject item = output.getJSONObject(i);
                // Reasoning items and anything else besides the assistant message are discarded.
                if (!"message".equals(item.optString("type")) || !"assistant".equals(item.optString("role"))) continue;
                if (item.has("status") && !"completed".equals(item.optString("status"))) {
                    throw new DailyCoach.Failure(DailyCoach.Failure.Kind.TRUNCATED);
                }
                JSONArray content = item.getJSONArray("content");
                for (int j = 0; j < content.length(); j++) {
                    JSONObject part = content.getJSONObject(j);
                    String type = part.optString("type");
                    if ("refusal".equals(type)) refused = true;
                    else if ("output_text".equals(type) && part.opt("text") instanceof String value) text.append(value);
                }
            }
            if (refused) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.REFUSED);
            if (text.length() == 0) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
            return text.toString();
        } catch (JSONException malformed) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        }
    }

    @Override public String toString() {
        return "OpenAI " + model + " " + (effort == null ? "default" : effort);
    }
}
