package org.adaptivefit.mobile;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Which listed models can coach, and the reasoning options each one accepts. Pure Java. */
final class CoachModels {
    enum Vendor { OPENAI, ANTHROPIC }

    /** An empty effort list means only the provider default (the effort field is omitted). */
    record Choice(String id, String label, List<String> efforts, boolean adaptive) {
        Choice {
            efforts = Collections.unmodifiableList(new ArrayList<>(efforts));
        }
    }

    static final List<String> LEVELS = Arrays.asList("none", "minimal", "low", "medium", "high", "xhigh", "max");
    private static final Pattern SNAPSHOT = Pattern.compile("-\\d{4}-\\d{2}-\\d{2}$");
    // Text model families documented for the Responses API. Variants such as -codex, -pro, -audio,
    // -realtime, -search or image models do not match, so they are never offered.
    private static final Pattern FAMILY = Pattern.compile(
            "^(gpt-6(\\.\\d+)?-(astra|sol|terra|luna)|gpt-5(\\.\\d+)?(-(mini|nano|sol|terra|luna))?)$");
    private static final Map<String, List<String>> OPENAI = new HashMap<>();

    static {
        // OpenAI's model list has no capabilities, so known efforts come from the official model pages,
        // https://developers.openai.com/api/docs/models/<id>, and the latest-model guide.
        List<String> upper = Arrays.asList("low", "medium", "high", "xhigh", "max");
        List<String> full = Arrays.asList("none", "low", "medium", "high", "xhigh", "max");
        List<String> noMax = Arrays.asList("none", "low", "medium", "high", "xhigh");
        for (String id : new String[]{"gpt-6.2-astra", "gpt-6.2-sol", "gpt-6-astra", "gpt-6.1-sol"}) {
            OPENAI.put(id, upper);
        }
        for (String id : new String[]{"gpt-6.1-terra", "gpt-6-luna", "gpt-6-sol",
                "gpt-5.6", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna"}) {
            OPENAI.put(id, full);
        }
        for (String id : new String[]{"gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.2"}) {
            OPENAI.put(id, noMax);
        }
        OPENAI.put("gpt-5.1", Arrays.asList("none", "low", "medium", "high"));
        for (String id : new String[]{"gpt-5", "gpt-5-mini", "gpt-5-nano"}) {
            OPENAI.put(id, Arrays.asList("minimal", "low", "medium", "high"));
        }
        for (String id : new String[]{"o3", "o4-mini"}) OPENAI.put(id, Arrays.asList("low", "medium", "high"));
        for (String id : new String[]{"gpt-4.1", "gpt-4.1-mini", "gpt-4.1-nano", "gpt-4o", "gpt-4o-mini"}) {
            OPENAI.put(id, Collections.emptyList());
        }
    }

    private CoachModels() {}

    /** Null when the listed OpenAI model is not a coaching text model. */
    static Choice openAi(String id) {
        if (id == null) return null;
        String base = SNAPSHOT.matcher(id).replaceFirst("");
        if (!base.equals(base.toLowerCase(Locale.ROOT))) return null;
        List<String> efforts = OPENAI.get(base);
        if (efforts == null) {
            if (!FAMILY.matcher(base).matches()) return null;
            // An unknown member of a known family is offered with the provider default only.
            efforts = Collections.emptyList();
        }
        return new Choice(id, id, efforts, false);
    }

    /**
     * True when a listed OpenAI model's optional shutdown_date has passed. An integer is read as Unix seconds
     * like created, a ten-character string as the start of that UTC day, any other string as an ISO instant.
     * Absent or unreadable dates keep the model: the provider still decides at call time (MODEL on refusal).
     */
    static boolean shutDown(Object shutdown, Instant now) {
        try {
            Instant at;
            if (shutdown instanceof Integer || shutdown instanceof Long) {
                at = Instant.ofEpochSecond(((Number) shutdown).longValue());
            } else if (shutdown instanceof String text) {
                at = text.length() == 10 ? LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant()
                        : Instant.parse(text);
            } else {
                return false;
            }
            return !now.isBefore(at);
        } catch (DateTimeException unreadable) {
            return false;
        }
    }

    /** Anthropic marks a model that can no longer be called as retired. Deprecated models are still offered. */
    static boolean retired(String lifecycle) {
        return "retired".equals(lifecycle);
    }

    /** Anthropic reports capabilities per model. Missing capabilities mean the default only. */
    static Choice anthropic(String id, String name, Map<String, Boolean> efforts, boolean effortSupported,
                            boolean adaptive) {
        if (id == null || !id.startsWith("claude-")) return null;
        List<String> levels = new ArrayList<>();
        if (effortSupported) {
            for (String level : LEVELS) if (Boolean.TRUE.equals(efforts.get(level))) levels.add(level);
            for (Map.Entry<String, Boolean> entry : efforts.entrySet()) {
                if (!LEVELS.contains(entry.getKey()) && Boolean.TRUE.equals(entry.getValue())
                        && entry.getKey().matches("[a-z]{1,16}")) levels.add(entry.getKey());
            }
        }
        return new Choice(id, name == null || name.trim().isEmpty() ? id : name.trim(), levels, adaptive);
    }

    /** Output token cap including reasoning tokens. */
    static int outputBudget(String effort) {
        if (effort == null) return 8192;
        return switch (effort) {
            case "none", "minimal", "low" -> 4096;
            case "medium" -> 8192;
            case "high" -> 16384;
            default -> 32000;
        };
    }

    static boolean selectable(List<String> efforts, String effort) {
        return effort == null || efforts.contains(effort);
    }
}
