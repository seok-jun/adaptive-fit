package org.adaptivefit.mobile;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The request fields both vendors receive and the strict reply both must return. */
final class CoachJson {
    static final String INSTRUCTIONS = String.join("\n",
            "당신은 운동 코칭 도우미입니다. 사용자 메시지의 JSON만 근거로 한국어로 답합니다.",
            "목표(target)는 계획이고 evidence는 실제 수행 기록입니다. 둘을 구분하고 기록에 없는 수행을 만들지 마세요.",
            "question에 답하고, 필요하면 오늘 하루의 목표를 제안합니다. 의료적 진단은 하지 않습니다.",
            "출력은 설명이나 코드 블록 없이 아래 키만 가진 JSON 객체 하나입니다.",
            "{\"requestId\": 입력 requestId 그대로, \"feedback\": 한국어 코칭 문장,"
                    + " \"refs\": 답변 근거로 쓴 evidence ref 문자열 배열(1개 이상, 입력에 있는 값만),"
                    + " \"proposal\": null 또는 오늘 목표}",
            "kind가 weight이면 proposal은 {\"kg\": 0 이상 숫자, \"reps\": 1~100 정수, \"sets\": 1 이상 정수}.",
            "kind가 cardio이면 proposal은 {\"minutes\": 1 이상 정수}. 다른 단위나 키를 섞지 마세요.");
    // The reply text is already inside a size-bounded envelope; these bound what one reply may hold.
    private static final int MAX_FEEDBACK = 4000, MAX_TEXT = 64 * 1024, MAX_REFS = 64, MAX_NUMBER = 32;
    // Structure, JSON whitespace, number characters and the letters of true, false and null.
    private static final String OUTSIDE_STRINGS = "{}[]:, \t\n\r0123456789+-.eEtrufalsn";
    private static final Pattern INTEGER = Pattern.compile("-?(?:0|[1-9][0-9]*)");
    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

    private CoachJson() {}

    /** Only the fields named in the consent screen. */
    static String input(DailyCoach.Request request) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("requestId", request.id());
        json.put("kind", request.exercise() == null ? "cardio" : "weight");
        json.put("exercise", request.exercise() == null ? JSONObject.NULL : request.exercise());
        json.put("question", request.question());
        json.put("goal", request.goal());
        json.put("date", request.day().toString());
        json.put("timeZone", request.zone().getId());
        json.put("yesterdayTarget", target(request.yesterdayTarget()));
        json.put("todayTarget", target(request.todayTarget()));
        JSONArray evidence = new JSONArray();
        for (DailyCoach.Evidence item : request.evidence()) {
            evidence.put(new JSONObject().put("ref", item.ref()).put("text", item.text()));
        }
        json.put("evidence", evidence);
        return json.toString();
    }

    private static Object target(DailyCoach.Target target) throws JSONException {
        if (target == null) return JSONObject.NULL;
        if (target.kg() == null) return new JSONObject().put("minutes", target.minutes());
        return new JSONObject().put("kg", target.kg()).put("reps", target.reps()).put("sets", target.sets());
    }

    /**
     * Reads the assistant text into a response and rejects anything the app could not verify. A strict
     * android.util.JsonReader follows the reply schema token by token: comments, single quotes, bare names,
     * unquoted values, trailing commas, duplicate or unknown keys and trailing input are refused, and no value
     * is entered deeper than the proposal object, so hostile nesting is refused before it is read.
     */
    static DailyCoach.Response reply(String text, DailyCoach.Request request) throws DailyCoach.Failure {
        String body = text.trim();
        if (body.startsWith("```")) {
            int start = body.indexOf('\n');
            if (start < 0 || !body.endsWith("```")) throw invalid();
            body = body.substring(start + 1, body.length() - 3).trim();
        }
        if (body.length() > MAX_TEXT || !plainJson(body)) throw invalid();
        boolean cardio = request.exercise() == null;
        String id = null, feedback = null;
        List<String> refs = null;
        DailyCoach.Target target = null;
        try (JsonReader json = new JsonReader(new StringReader(body))) {
            json.setLenient(false);
            json.beginObject();
            Set<String> seen = new HashSet<>();
            while (json.hasNext()) {
                String name = json.nextName();
                if (!seen.add(name)) throw invalid();
                switch (name) {
                    case "requestId" -> id = string(json);
                    case "feedback" -> feedback = string(json);
                    case "refs" -> refs = refs(json);
                    case "proposal" -> target = proposal(json, cardio);
                    default -> throw invalid();
                }
            }
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT) throw invalid();
        } catch (IOException | IllegalStateException | NumberFormatException malformed) {
            throw invalid();
        }
        if (id == null || feedback == null || feedback.length() > MAX_FEEDBACK || refs == null) throw invalid();
        DailyCoach.Response response = new DailyCoach.Response(id, feedback.trim(), refs, target);
        if (!response.valid(request)) throw invalid();
        return response;
    }

    /** Checks string escapes and token characters that Android's JsonReader can accept even in strict mode. */
    private static boolean plainJson(String body) {
        boolean quoted = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (quoted) {
                if (c < 0x20) return false;
                if (c == '"') {
                    quoted = false;
                } else if (c == '\\') {
                    if (++i == body.length()) return false;
                    char escape = body.charAt(i);
                    if (escape == 'u') {
                        if (i + 4 >= body.length()) return false;
                        for (int digit = 0; digit < 4; digit++) {
                            if ("0123456789abcdefABCDEF".indexOf(body.charAt(++i)) < 0) return false;
                        }
                    } else if ("\"\\/bfnrt".indexOf(escape) < 0) {
                        return false;
                    }
                }
            } else if (c == '"') {
                quoted = true;
            } else if (OUTSIDE_STRINGS.indexOf(c) < 0) {
                return false;
            }
        }
        return !quoted;
    }

    private static String string(JsonReader json) throws IOException, DailyCoach.Failure {
        if (json.peek() != JsonToken.STRING) throw invalid();
        return json.nextString();
    }

    private static List<String> refs(JsonReader json) throws IOException, DailyCoach.Failure {
        if (json.peek() != JsonToken.BEGIN_ARRAY) throw invalid();
        List<String> refs = new ArrayList<>();
        int count = 0;
        json.beginArray();
        while (json.hasNext()) {
            if (++count > MAX_REFS) throw invalid();
            String ref = string(json);
            if (!refs.contains(ref)) refs.add(ref);
        }
        json.endArray();
        return refs;
    }

    private static DailyCoach.Target proposal(JsonReader json, boolean cardio) throws IOException, DailyCoach.Failure {
        if (json.peek() == JsonToken.NULL) {
            json.nextNull();
            return null;
        }
        if (json.peek() != JsonToken.BEGIN_OBJECT) throw invalid();
        List<String> allowed = cardio ? Collections.singletonList("minutes") : Arrays.asList("kg", "reps", "sets");
        Map<String, String> fields = new HashMap<>();
        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            // Every field is a bare number; an object, array, string or literal is refused before it is read.
            if (!allowed.contains(name) || json.peek() != JsonToken.NUMBER || fields.containsKey(name)) throw invalid();
            // For a number token the reader returns the literal exactly as written.
            fields.put(name, json.nextString());
        }
        json.endObject();
        if (fields.size() != allowed.size()) throw invalid();
        // DailyCoach.Target.valid owns the ranges; parsing only refuses values the app cannot represent.
        DailyCoach.Target target = cardio ? new DailyCoach.Target(null, 0, 0, integer(fields.get("minutes")))
                : new DailyCoach.Target(weight(fields.get("kg")), integer(fields.get("reps")),
                        integer(fields.get("sets")), 0);
        if (!target.valid(cardio)) throw invalid();
        return target;
    }

    /** A count written as a plain JSON integer: 8, never 8.0, 8e0 or 08, and within int. */
    private static int integer(String literal) throws DailyCoach.Failure {
        if (literal.length() > 11 || !INTEGER.matcher(literal).matches()) throw invalid();
        long number = Long.parseLong(literal);
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) throw invalid();
        return (int) number;
    }

    /**
     * A weight in any JSON number form (40, 42.5, 4.75e1) whose plain decimal text, as the goal row stores
     * it, stays within MAX_NUMBER digits. An extreme exponent either way is refused without expanding it.
     */
    private static BigDecimal weight(String literal) throws DailyCoach.Failure {
        if (literal.length() > MAX_NUMBER || !NUMBER.matcher(literal).matches()) throw invalid();
        BigDecimal weight;
        try {
            weight = new BigDecimal(literal);
        } catch (NumberFormatException unrepresentable) {
            throw invalid();
        }
        if (weight.signum() == 0) return BigDecimal.ZERO;
        weight = weight.stripTrailingZeros();
        long integers = Math.max(1L, (long) weight.precision() - weight.scale());
        long decimals = Math.max(0L, weight.scale());
        if (integers + decimals > MAX_NUMBER) throw invalid();
        return weight.scale() < 0 ? weight.setScale(0) : weight;
    }

    private static DailyCoach.Failure invalid() {
        return new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
    }

    static String errorType(String body) {
        try {
            JSONObject error = new JSONObject(body).optJSONObject("error");
            if (error == null) return "";
            Object type = error.opt("type"), code = error.opt("code");
            return (type instanceof String ? type : "") + "|" + (code instanceof String ? code : "");
        } catch (JSONException notJson) {
            return "";
        }
    }

    static boolean flag(JSONObject json, String... path) {
        Object value = json;
        for (String key : path) {
            if (!(value instanceof JSONObject object)) return false;
            value = object.opt(key);
        }
        return Boolean.TRUE.equals(value);
    }
}
