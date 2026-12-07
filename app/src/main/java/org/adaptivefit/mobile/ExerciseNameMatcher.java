package org.adaptivefit.mobile;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

final class ExerciseNameMatcher {
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\p{Z}\\p{Pd}]+");
    private static final Map<String, String> ALIASES = new HashMap<>();
    private static final Pattern BRAND = Pattern.compile("^(?:lifefitness|라이프피트니스)[|:·]*");

    static {
        add("레그 프레스", "leg press");
        add("벤치 프레스", "bench press");
        add("랫 풀다운", "lat pulldown");
        add("스쿼트", "squat");
        add("펙덱 플라이", "pec deck fly", "pec deck", "pec fly", "pectoral fly", "chest fly", "체스트 플라이",
                "펙덱 플라이 머신");
        add("레그 익스텐션", "leg extension", "leg extensions", "레그 익스텐션 머신");
    }

    private ExerciseNameMatcher() {}

    static final class Result {
        static final Result NO_NAME = new Result(null);
        static final Result UNKNOWN_PLATE = new Result(null);
        static final Result CONFLICT = new Result(null);
        final String exercise;

        boolean allowsShape() {
            return this == NO_NAME;
        }

        private Result(String exercise) {
            this.exercise = exercise;
        }
    }

    private static void add(String key, String... names) {
        ALIASES.put(normalize(key), key);
        for (String name : names) ALIASES.put(normalize(name), key);
    }

    private static String normalize(String line) {
        String normalized = Normalizer.normalize(line, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SEPARATORS.matcher(normalized).replaceAll("");
    }

    static Result match(List<List<String>> blocks, String[] catalog) {
        return match(blocks, catalog, ExerciseNameMatcher::normalize);
    }

    private static String key(String text, UnaryOperator<String> compare) {
        String label = normalize(compare.apply(text));
        return ALIASES.getOrDefault(label, label);
    }

    static Result match(List<List<String>> blocks, String[] catalog, UnaryOperator<String> compare) {
        Map<String, Result> index = new HashMap<>();
        int longest = 0;
        for (String name : catalog) {
            String key = key(name, compare);
            if (key.isEmpty()) continue;
            index.put(key, index.containsKey(key) ? Result.CONFLICT : new Result(name));
            longest = Math.max(longest, key.length());
        }
        for (String alias : ALIASES.keySet()) longest = Math.max(longest, alias.length());
        Result candidate = null;
        boolean hasText = false;
        boolean rearDelt = false;
        String recognized = null;
        for (List<String> block : blocks) {
            String[] lines = block.stream().map(compare).map(ExerciseNameMatcher::normalize).toArray(String[]::new);
            for (int start = 0; start < lines.length; start++) {
                if (!lines[start].isEmpty()) hasText = true;
                StringBuilder label = new StringBuilder();
                for (int end = start; end < lines.length; end++) {
                    if (lines[end].isEmpty()) break;
                    label.append(lines[end]);
                    int left = 0, right = label.length();
                    while (left < right && label.charAt(left) == '|') left++;
                    while (right > left && label.charAt(right - 1) == '|') right--;
                    if (left == right) break;
                    String text = BRAND.matcher(label.substring(left, right)).replaceFirst("");
                    if (text.contains("reardelt") || text.contains("리어델트")) rearDelt = true;
                    if (text.length() > longest) break;
                    String alias = ALIASES.get(text);
                    if (alias != null) {
                        // A second exercise on a plate matters even when it is absent from the catalog.
                        if (recognized != null && !recognized.equals(alias)) return Result.CONFLICT;
                        recognized = alias;
                    }
                    Result hit = index.get(alias == null ? text : alias);
                    if (hit != null) {
                        if (candidate != null && candidate != hit) return Result.CONFLICT;
                        candidate = hit;
                    }
                    if (right < label.length()) break;
                }
            }
        }
        if (candidate != null && recognized != null && (candidate.exercise == null
                || !recognized.equals(key(candidate.exercise, compare)))) return Result.CONFLICT;
        if (rearDelt && "펙덱 플라이".equals(recognized)) return Result.CONFLICT;
        if (candidate != null) return candidate;
        return hasText ? Result.UNKNOWN_PLATE : Result.NO_NAME;
    }
}
