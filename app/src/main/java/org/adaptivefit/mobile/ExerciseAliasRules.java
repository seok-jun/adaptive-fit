package org.adaptivefit.mobile;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

final class ExerciseAliasRules {
    record Link(String label, String exercise) {}

    private static final Pattern NAME = Pattern.compile("[\\p{IsLatin}\\p{IsHangul}0-9 \\-]+");
    private static final Pattern BRAND = Pattern.compile(
            "^(lifefitness|라이프피트니스|technogym|테크노짐|matrix|매트릭스|hammerstrength|해머스트렝스"
                    + "|precor|프리코|cybex|사이벡스|nautilus|노틸러스|panatta|파나타|hoist|호이스트)");
    private static final Pattern MULTIPLE = Pattern.compile("(?i)(?:^|[ -])(?:and|or|dual|및|또는)(?:$|[ -])");
    private static final Pattern PREFIX = Pattern.compile("^(?:lifefitness|라이프피트니스)[|:·]*");

    private ExerciseAliasRules() {}

    static String key(String label, UnaryOperator<String> compare) {
        return ExerciseNameMatcher.normalize(compare.apply(label));
    }

    static boolean valid(String label, UnaryOperator<String> compare) {
        if (label.codePointCount(0, label.length()) > 48 || !NAME.matcher(label).matches()
                || label.codePoints().noneMatch(Character::isLetter) || MULTIPLE.matcher(label).find()) return false;
        String key = key(label, compare);
        return !key.isEmpty() && !BRAND.matcher(key).find() && !key.contains("serial") && !key.contains("일련번호")
                && !key.startsWith("dual") && !key.matches(".+reardelt.*|reardelt(?:oid)?.*(?:fly|deck).*")
                && !ExerciseNameMatcher.combined(key);
    }

    static ExerciseNameMatcher.Result resolve(List<List<String>> blocks, Map<String, Link> links,
            List<ExerciseCatalog.Entry> entries, ExerciseNameMatcher.Result ordinary, UnaryOperator<String> compare) {
        if (links.isEmpty() || ordinary.allowsShape() || ordinary == ExerciseNameMatcher.Result.HIDDEN
                || ordinary == ExerciseNameMatcher.Result.CONFLICT) return ordinary;
        StringBuilder plate = new StringBuilder();
        int groups = 0;
        boolean partial = false;
        for (List<String> block : blocks) {
            StringBuilder group = new StringBuilder();
            boolean prefixMatch = false;
            for (String line : block) {
                String part = key(line, compare);
                if (part.isEmpty() || part.matches("serial[0-9]+") || PREFIX.matcher(part).matches()) continue;
                // A remembered line or prefix followed by another name is not a unique plate.
                if (prefixMatch || (group.length() > 0 && links.containsKey(PREFIX.matcher(part).replaceFirst("")))) {
                    return ExerciseNameMatcher.Result.CONFLICT;
                }
                group.append(part);
                prefixMatch = links.containsKey(PREFIX.matcher(group).replaceFirst(""));
            }
            String text = PREFIX.matcher(group).replaceFirst("");
            if (!text.isEmpty()) {
                groups++;
                plate.append(text);
                partial |= links.containsKey(text);
            }
        }
        String label = plate.toString();
        Link link = links.get(label);
        if (groups == 1 && link != null) {
            if (!ExerciseCatalog.isVisible(entries, link.exercise())) return ExerciseNameMatcher.Result.HIDDEN;
            return new ExerciseNameMatcher.Result(link.exercise());
        }
        // Match whole components only. A short alias like "A" must not suppress "Squat".
        if (partial || link != null) return ExerciseNameMatcher.Result.CONFLICT;
        for (String component : label.split("[/&+|·]")) {
            if (links.containsKey(component)) return ExerciseNameMatcher.Result.CONFLICT;
        }
        return ordinary;
    }
}
