package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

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
    private static final List<String> KEYS = Arrays.asList("requestId", "feedback", "refs", "proposal");
    private static final int MAX_FEEDBACK = 4000;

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

    /** Reads the assistant text into a response and rejects anything the app could not verify. */
    static DailyCoach.Response reply(String text, DailyCoach.Request request) throws DailyCoach.Failure {
        try {
            String body = text.trim();
            if (body.startsWith("```")) {
                int start = body.indexOf('\n');
                if (start < 0 || !body.endsWith("```")) throw invalid();
                body = body.substring(start + 1, body.length() - 3).trim();
            }
            JSONTokener tokens = new JSONTokener(body);
            Object value = tokens.nextValue();
            if (!(value instanceof JSONObject json) || tokens.nextClean() != '\0') throw invalid();
            for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
                if (!KEYS.contains(keys.next())) throw invalid();
            }
            if (!(json.opt("requestId") instanceof String id) || !(json.opt("feedback") instanceof String feedback)
                    || feedback.length() > MAX_FEEDBACK || !(json.opt("refs") instanceof JSONArray array)) {
                throw invalid();
            }
            List<String> refs = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                if (!(array.opt(i) instanceof String ref)) throw invalid();
                if (!refs.contains(ref)) refs.add(ref);
            }
            Object proposal = json.opt("proposal");
            DailyCoach.Target target = proposal == null || proposal == JSONObject.NULL ? null
                    : proposal(proposal, request.exercise() == null);
            DailyCoach.Response response = new DailyCoach.Response(id, feedback.trim(), refs, target);
            if (!response.valid(request)) throw invalid();
            return response;
        } catch (JSONException malformed) {
            throw invalid();
        }
    }

    private static DailyCoach.Target proposal(Object value, boolean cardio) throws DailyCoach.Failure {
        if (!(value instanceof JSONObject json)) throw invalid();
        List<String> keys = new ArrayList<>();
        for (Iterator<String> names = json.keys(); names.hasNext(); ) keys.add(names.next());
        // DailyCoach.Target.valid owns the ranges; parsing only refuses values the app cannot represent.
        DailyCoach.Target target;
        if (cardio) {
            if (!keys.equals(Collections.singletonList("minutes"))) throw invalid();
            target = new DailyCoach.Target(null, 0, 0, integer(json.opt("minutes")));
        } else {
            if (keys.size() != 3 || !keys.containsAll(Arrays.asList("kg", "reps", "sets"))) throw invalid();
            Object kg = json.opt("kg");
            // org.json yields Integer, Long or Double, so the digits of a weight stay bounded by a double.
            if (!(kg instanceof Integer || kg instanceof Long || kg instanceof Double real && Double.isFinite(real))) {
                throw invalid();
            }
            BigDecimal weight = new BigDecimal(kg.toString()).stripTrailingZeros();
            if (weight.scale() < 0) weight = weight.setScale(0);
            target = new DailyCoach.Target(weight, integer(json.opt("reps")), integer(json.opt("sets")), 0);
        }
        if (!target.valid(cardio)) throw invalid();
        return target;
    }

    private static int integer(Object value) throws DailyCoach.Failure {
        // org.json keeps 8 as Integer/Long and 8.0 as Double, so a decimal count is rejected here.
        if (!(value instanceof Integer || value instanceof Long)) throw invalid();
        long number = ((Number) value).longValue();
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) throw invalid();
        return (int) number;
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
