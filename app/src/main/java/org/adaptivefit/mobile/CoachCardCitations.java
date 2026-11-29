package org.adaptivefit.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The local daily_goal.citations column. Provider requests and replies have their own contract. */
final class CoachCardCitations {
    private record Citation(String text, String ref) {}

    private final List<Citation> citations;

    private CoachCardCitations(List<Citation> citations) {
        this.citations = citations;
    }

    static String write(List<DailyCoach.Evidence> evidence, List<String> refs) {
        JSONArray saved = new JSONArray();
        try {
            for (DailyCoach.Evidence item : evidence) {
                if (refs.contains(item.ref())) {
                    saved.put(new JSONObject().put("ref", item.ref()).put("text", item.text()));
                }
            }
            return saved.toString();
        } catch (JSONException invalid) {
            throw new IllegalStateException("Invalid daily coaching evidence", invalid);
        }
    }

    static CoachCardCitations read(String saved) {
        List<Citation> citations = new ArrayList<>();
        if (saved != null) {
            try {
                JSONArray array = new JSONArray(saved);
                for (int i = 0; i < array.length(); i++) {
                    if (array.get(i) instanceof JSONObject item) {
                        citations.add(new Citation(item.getString("text"), item.getString("ref")));
                    } else {
                        citations.add(new Citation(array.getString(i), null));
                    }
                }
            } catch (JSONException invalid) {
                throw new IllegalStateException("Invalid daily coaching evidence", invalid);
            }
        }
        return new CoachCardCitations(citations);
    }

    List<String> texts() {
        List<String> texts = new ArrayList<>(citations.size());
        for (Citation citation : citations) texts.add(citation.text());
        return Collections.unmodifiableList(texts);
    }

    boolean hasRefs() {
        for (Citation citation : citations) if (citation.ref() != null) return true;
        return false;
    }

    Set<Long> recordIds(boolean cardio) {
        String prefix = cardio ? "cardio:" : "set:";
        Set<Long> ids = new LinkedHashSet<>();
        for (Citation citation : citations) {
            String ref = citation.ref();
            if (ref == null || !ref.startsWith(prefix)) continue;
            String suffix = ref.substring(prefix.length());
            try {
                long id = Long.parseLong(suffix);
                if (id > 0 && Long.toString(id).equals(suffix)) ids.add(id);
            } catch (NumberFormatException ignored) {
                // A ref outside the record ID format cannot link to a workout row.
            }
        }
        return ids;
    }
}
