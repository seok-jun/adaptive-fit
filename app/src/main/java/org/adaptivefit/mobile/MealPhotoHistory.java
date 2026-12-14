package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.Meal;
import org.adaptivefit.mobile.MealPhotoResult.Candidate;
import org.adaptivefit.mobile.MealPhotoResult.Kind;
import org.adaptivefit.mobile.MealPhotoResult.Row;

final class MealPhotoHistory {
    private static final int CHOICE_LIMIT = 3;
    private static final Pattern SEPARATORS = Pattern.compile("[\\p{P}\\p{Z}\\s]+");
    private static final Pattern PREPARATION = Pattern.compile("(조리전|조리후|건조|말린것|삶은것|생것|dry|cooked)$");
    private static final Set<String> GRAINS = names("쌀", "백미", "현미", "멥쌀", "찹쌀", "귀리", "귀리쌀",
            "오트", "오트밀", "rolledoats", "oatmeal", "oats", "rice", "brownrice",
            "밥", "쌀밥", "백미밥", "현미밥", "멥쌀밥", "찹쌀밥", "귀리밥", "보리밥", "잡곡밥",
            "오트밀죽", "귀리죽", "국수", "소면", "면", "메밀국수", "냉면", "쌀국수", "우동",
            "라면", "파스타", "스파게티", "스파게티면", "당면", "pasta", "spaghetti", "noodle", "noodles");
    private static final Set<String> SAUCES = names("소스", "케첩", "케찹", "토마토케첩", "토마토케찹",
            "스리라차", "스리라차소스", "고추장", "초고추장", "간장", "마요네즈", "머스타드", "머스터드",
            "칠리소스", "핫소스", "드레싱", "바베큐소스", "돈가스소스", "데리야키소스",
            "sauce", "ketchup", "tomatoketchup", "sriracha", "gochujang", "soysauce", "mayonnaise");

    enum Role { GRAIN, SAUCE, OTHER }

    record Target(LocalDate day, long excludeId) {
        static Target read(String date, long editId) {
            if (date == null || date.length() != 10 || editId < 0) return null;
            try {
                LocalDate day = LocalDate.parse(date);
                return day.getYear() > 0 && day.toString().equals(date) ? new Target(day, editId) : null;
            } catch (DateTimeParseException invalid) {
                return null;
            }
        }
    }

    record Choice(Food food, int meals) {}
    record Suggestion(Meal meal, int overlap, boolean corrected, int exactNames) {}
    record HistoryMeal(List<Row> rows, int skipped, boolean available) {}

    private record PortionKey(BigDecimal amount, String unit, Basis basis) {}
    private record Combination(Role role, String name) {}
    private record Foods(Set<String> names, Set<String> ordinary, Set<Combination> combinations) {}

    private final Map<String, List<Choice>> choices;
    private final Suggestion suggestion;

    MealPhotoHistory(List<Meal> meals, List<Candidate> candidates) {
        Map<String, Map<PortionKey, Choice>> counts = new LinkedHashMap<>();
        List<String> candidateNames = candidates.stream().map(Candidate::name).collect(Collectors.toList());
        List<Kind> candidateKinds = candidates.stream().map(Candidate::kind).collect(Collectors.toList());
        Foods photo = foods(candidateNames, candidateKinds);
        Suggestion closest = null;
        // Store supplies newest day and ID first, with foods in their stored row order.
        for (Meal meal : meals) {
            Map<String, Set<PortionKey>> seen = new LinkedHashMap<>();
            for (Food food : meal.entry().foods()) {
                String name = key(food.name());
                if (name.isEmpty() || !MealPhotoResult.validRow(row(food))) continue;
                PortionKey portion = new PortionKey(food.amount().stripTrailingZeros(), food.unit(), food.basis());
                if (!seen.computeIfAbsent(name, unused -> new HashSet<>()).add(portion)) continue;
                counts.computeIfAbsent(name, unused -> new LinkedHashMap<>()).compute(portion,
                        (unused, choice) -> choice == null ? new Choice(food, 1) : new Choice(choice.food(), choice.meals() + 1));
            }
            Suggestion match = score(photo, meal);
            if (match != null && (closest == null || order(match, closest) > 0)) closest = match;
        }
        choices = new LinkedHashMap<>();
        counts.forEach((name, portions) -> choices.put(name, portions.values().stream()
                .sorted(Comparator.comparingInt(Choice::meals).reversed()).limit(CHOICE_LIMIT).collect(Collectors.toList())));
        suggestion = closest;
    }

    List<Choice> choices(String name, Kind kind) {
        String key = key(name);
        List<Choice> matches = choices.getOrDefault(key, List.of());
        Role role = role(name, kind);
        if (suggestion == null || role == Role.OTHER || matches.size() == CHOICE_LIMIT) return matches;
        List<Choice> withRelated = new ArrayList<>(matches);
        Set<String> names = new HashSet<>();
        names.add(key);
        for (Food food : suggestion.meal().entry().foods()) {
            if (!MealPhotoResult.validRow(row(food)) || role(food.name(), Kind.FOOD) != role
                    || !names.add(key(food.name()))) continue;
            withRelated.add(new Choice(food, 0));
            if (withRelated.size() == CHOICE_LIMIT) break;
        }
        return List.copyOf(withRelated);
    }

    Suggestion suggestion() {
        return suggestion;
    }

    static HistoryMeal wholeMeal(Meal meal, Set<String> protectedNames, int occupied) {
        Set<String> names = new HashSet<>(protectedNames);
        List<Row> rows = new ArrayList<>();
        int skipped = 0;
        for (Food food : meal.entry().foods()) {
            if (!names.add(key(food.name()))) {
                skipped++;
                continue;
            }
            Row row = row(food);
            if (!MealPhotoResult.validRow(row)) return new HistoryMeal(List.of(), skipped, false);
            rows.add(row);
        }
        boolean available = !rows.isEmpty() && rows.size() + occupied <= MealPhotoResult.MAX_ROWS;
        return new HistoryMeal(available ? List.copyOf(rows) : List.of(), skipped, available);
    }

    static Row row(Food food) {
        return Row.reviewed(food.name(), food.amount(), food.unit(), food.basis(), true, null);
    }

    static String key(String name) {
        return SEPARATORS.matcher(Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT))
                .replaceAll("");
    }

    private static Set<String> names(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }

    static Role role(String name, Kind kind) {
        if (kind == Kind.SAUCE) return Role.SAUCE;
        if (kind != Kind.FOOD) return Role.OTHER;
        String normalized = key(name);
        if (SAUCES.contains(normalized)) return Role.SAUCE;
        String unprepared = PREPARATION.matcher(normalized).replaceFirst("");
        int separator = name.indexOf('_');
        String catalogHead = separator < 0 ? "" : key(name.substring(0, separator));
        return GRAINS.contains(unprepared) || GRAINS.contains(catalogHead) ? Role.GRAIN : Role.OTHER;
    }

    private static Foods foods(List<String> names, List<Kind> kinds) {
        Map<String, Role> roles = new LinkedHashMap<>();
        Set<String> ordinary = new HashSet<>();
        for (int i = 0; i < names.size(); i++) {
            String original = names.get(i);
            String name = key(original);
            if (name.isEmpty()) continue;
            Kind kind = kinds.get(i);
            Role role = role(original, kind);
            if (kind == Kind.FOOD && role == Role.OTHER) ordinary.add(name);
            // One normalized food can only contribute one key, even if split rows received different kinds.
            roles.merge(name, role, (known, detected) -> known == Role.GRAIN || detected == Role.OTHER
                    ? known : detected);
        }
        Set<Combination> combinations = new HashSet<>();
        roles.forEach((name, role) -> {
            combinations.add(new Combination(role, role == Role.OTHER ? name : ""));
            if (role != Role.OTHER) ordinary.remove(name);
        });
        return new Foods(roles.keySet(), ordinary, combinations);
    }

    private static Suggestion score(Foods photo, Meal meal) {
        List<String> names = meal.entry().foods().stream().map(Food::name).collect(Collectors.toList());
        Foods saved = foods(names, Collections.nCopies(names.size(), Kind.FOOD));
        int exact = overlap(photo.names(), saved.names());
        int shared = overlap(photo.combinations(), saved.combinations());
        if (photo.names().size() == 1 && saved.names().size() == 1) {
            if (exact != 1) return null;
        } else if (overlap(photo.ordinary(), saved.ordinary()) == 0 || shared < 2
                || shared * 2 < photo.combinations().size() || shared * 2 < saved.combinations().size()) {
            return null;
        }
        boolean corrected = meal.entry().foods().stream()
                .anyMatch(food -> MealPhotoResult.CORRECTED.equals(food.source().correction()));
        return new Suggestion(meal, shared, corrected, exact);
    }

    private static <T> int overlap(Set<T> left, Set<T> right) {
        int count = 0;
        for (T value : left) if (right.contains(value)) count++;
        return count;
    }

    private static int order(Suggestion candidate, Suggestion previous) {
        int order = Integer.compare(candidate.overlap(), previous.overlap());
        if (order != 0) return order;
        order = Boolean.compare(candidate.corrected(), previous.corrected());
        return order != 0 ? order : Integer.compare(candidate.exactNames(), previous.exactNames());
    }
}
