package org.adaptivefit.mobile;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Anthropic Messages API with the user's own key. Knows neither the database nor any Activity. */
final class AnthropicCoach implements DailyCoach.Provider {
    static final String MODELS = "https://" + CoachHttp.ANTHROPIC + "/v1/models";
    static final String MESSAGES = "https://" + CoachHttp.ANTHROPIC + "/v1/messages";
    // The one stable Messages/Models version. Effort and capabilities are fields of this shape.
    static final String VERSION = "2023-06-01";
    static final int REPLY_BYTES = 1024 * 1024, LIST_BYTES = 1024 * 1024, MAX_PAGES = 10;
    private final String key, model, effort;
    private final boolean adaptive;

    AnthropicCoach(String key, String model, String effort, boolean adaptive) {
        this.key = key;
        this.model = model;
        this.effort = effort;
        this.adaptive = adaptive;
    }

    private static Map<String, String> headers(String key, boolean json) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-api-key", key);
        headers.put("anthropic-version", VERSION);
        headers.put("Accept", "application/json");
        if (json) headers.put("Content-Type", "application/json");
        return headers;
    }

    /** Follows the list pages. Capabilities decide the effort levels per model. */
    static List<CoachModels.Choice> models(String key) throws DailyCoach.Failure {
        List<CoachModels.Choice> choices = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String after = null;
        try {
            for (int page = 0; page < MAX_PAGES; page++) {
                String url = MODELS + "?limit=100"
                        + (after == null ? "" : "&after_id=" + URLEncoder.encode(after, "UTF-8"));
                CoachHttp.Reply reply = CoachHttp.exchange(url, "GET", headers(key, false), null, LIST_BYTES);
                if (reply.status() != 200) throw DailyCoach.Failure.forStatus(reply.status());
                JSONObject root = new JSONObject(reply.body());
                JSONArray data = root.getJSONArray("data");
                for (int i = 0; i < data.length(); i++) {
                    JSONObject item = data.optJSONObject(i);
                    if (item == null || !(item.opt("id") instanceof String id) || !seen.add(id)) continue;
                    CoachModels.Choice choice = choice(item, id);
                    if (choice != null) choices.add(choice);
                }
                Object last = root.opt("last_id");
                if (!CoachJson.flag(root, "has_more") || !(last instanceof String next) || next.equals(after)) break;
                after = next;
            }
        } catch (JSONException | java.io.UnsupportedEncodingException malformed) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        }
        return choices;
    }

    private static CoachModels.Choice choice(JSONObject item, String id) {
        // Lifecycle is optional, as a status string or an object with a status. Only retired is dropped.
        Object lifecycle = item.opt("lifecycle");
        if (lifecycle instanceof JSONObject fields) lifecycle = fields.opt("status");
        if (lifecycle instanceof String status && CoachModels.retired(status)) return null;
        JSONObject capabilities = item.optJSONObject("capabilities");
        Map<String, Boolean> levels = new LinkedHashMap<>();
        boolean effort = false, adaptive = false;
        if (capabilities != null) {
            effort = CoachJson.flag(capabilities, "effort", "supported");
            adaptive = CoachJson.flag(capabilities, "thinking", "types", "adaptive", "supported");
            JSONObject options = capabilities.optJSONObject("effort");
            if (options != null) {
                for (Iterator<String> names = options.keys(); names.hasNext(); ) {
                    String name = names.next();
                    if (!"supported".equals(name)) levels.put(name, CoachJson.flag(options, name, "supported"));
                }
            }
        }
        Object name = item.opt("display_name");
        return CoachModels.anthropic(id, name instanceof String text ? text : null, levels, effort, adaptive);
    }

    String body(DailyCoach.Request request) throws JSONException {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("max_tokens", CoachModels.outputBudget(effort));
        body.put("system", CoachJson.instructions(request));
        body.put("messages", new JSONArray().put(new JSONObject().put("role", "user")
                .put("content", CoachJson.input(request))));
        if (effort != null) body.put("output_config", new JSONObject().put("effort", effort));
        if (adaptive) body.put("thinking", new JSONObject().put("type", "adaptive"));
        return body.toString();
    }

    @Override public DailyCoach.Response answer(DailyCoach.Request request) throws DailyCoach.Failure {
        byte[] payload;
        try {
            payload = body(request).getBytes(StandardCharsets.UTF_8);
        } catch (JSONException unexpected) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        }
        CoachHttp.Reply reply = CoachHttp.exchange(MESSAGES, "POST", headers(key, true), payload, REPLY_BYTES);
        if (reply.status() != 200) throw DailyCoach.Failure.forStatus(reply.status());
        return CoachJson.reply(text(reply.body()), request);
    }

    /** Completed text blocks only. Thinking blocks are discarded. */
    static String text(String body) throws DailyCoach.Failure {
        try {
            JSONObject root = new JSONObject(body);
            if (!"message".equals(root.optString("type")) || !"assistant".equals(root.optString("role"))) {
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
            }
            String stop = root.optString("stop_reason");
            if ("max_tokens".equals(stop)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.TRUNCATED);
            if ("refusal".equals(stop)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.REFUSED);
            if (!"end_turn".equals(stop)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
            JSONArray content = root.getJSONArray("content");
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject block = content.getJSONObject(i);
                if ("text".equals(block.optString("type")) && block.opt("text") instanceof String value) {
                    text.append(value);
                }
            }
            if (text.length() == 0) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
            return text.toString();
        } catch (JSONException malformed) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        }
    }

    @Override public String toString() {
        return "Anthropic " + model + " " + (effort == null ? "default" : effort);
    }
}
