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
        static final Result HIDDEN = new Result(null);
        static final Result CONFLICT = new Result(null);
        final String exercise;

        boolean allowsShape() {
            return this == NO_NAME;
        }

        Result(String exercise) {
            this.exercise = exercise;
        }
    }

    private static void add(String key, String... names) {
        ALIASES.put(normalize(key), key);
        for (String name : names) ALIASES.put(normalize(name), key);
    }

    static String normalize(String line) {
        String normalized = Normalizer.normalize(line, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SEPARATORS.matcher(normalized).replaceAll("");
    }

    static boolean combined(String label) {
        for (String first : ALIASES.keySet()) {
            if (label.startsWith(first) && ALIASES.containsKey(label.substring(first.length()))) return true;
        }
        return false;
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
        for (List<String> block : blocks) {
            String[] lines = block.stream().map(compare).map(ExerciseNameMatcher::normalize)
                    .filter(line -> !line.isEmpty()).toArray(String[]::new);
            if (lines.length > 0) hasText = true;
            // Consume the entire plate. A known suffix alone (e.g. HACK / SQUAT) is unsafe.
            for (int start = 0; start < lines.length;) {
                if (BRAND.matcher(lines[start]).replaceFirst("").isEmpty()
                        || lines[start].matches("serial[0-9]+")) {
                    start++;
                    continue;
                }
                StringBuilder label = new StringBuilder();
                Result best = null;
                int next = start;
                for (int end = start; end < lines.length; end++) {
                    label.append(lines[end]);
                    int left = 0, right = label.length();
                    while (left < right && label.charAt(left) == '|') left++;
                    while (right > left && label.charAt(right - 1) == '|') right--;
                    if (left == right) break;
                    String text = BRAND.matcher(label.substring(left, right)).replaceFirst("");
                    if (text.length() > longest || text.contains("/")) break;
                    Result hit = index.get(ALIASES.getOrDefault(text, text));
                    if (hit != null) {
                        best = hit;
                        next = end + 1;
                    }
                    if (right < label.length()) break;
                }
                if (best == null) return Result.UNKNOWN_PLATE;
                if (candidate != null && candidate != best) return Result.CONFLICT;
                candidate = best;
                start = next;
            }
        }
        if (candidate != null) return candidate;
        return hasText ? Result.UNKNOWN_PLATE : Result.NO_NAME;
    }
}
