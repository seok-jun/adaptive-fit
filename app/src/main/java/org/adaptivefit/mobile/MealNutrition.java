package org.adaptivefit.mobile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.MealLog.Source;

final class MealNutrition {
    static final String ASSET = "meal_nutrition.tsv";
    static final String CONVERTED = "FIT95_V1_USER_SELECTED_CONVERTED";
    static final String HEADER = "kind\tFOOD_CD\tFOOD_NM\tMFR_NM\tITEM_MNFTR_RPT_NO\tCRTR_YMD"
            + "\tNUT_CON_SRTR_QUA\tENERC\tCHOCDF\tPROT\tFATCE\tSUGAR\tFIBTG\tFASAT\tNAT\tCHOLE";

    private static final BigDecimal BASIS = new BigDecimal("100");

    enum Kind {
        STANDARD("농촌진흥청 국립식량과학원", "2025-12-24", "https://www.data.go.kr/en/data/15100065/standard.do"),
        PRODUCT("식품의약품안전처", "2026-11-30", "https://www.data.go.kr/en/data/15100066/standard.do");

        final String provider;
        final String revision;
        final String link;

        Kind(String provider, String revision, String link) {
            this.provider = provider;
            this.revision = revision;
            this.link = link;
        }
    }

    interface Asset {
        InputStream open() throws IOException;
    }

    record Candidate(Kind kind, String id, String name, String maker, String productNumber,
                     LocalDate referenceDate, String basisUnit, Nutrients nutrients) {
        Source source() {
            String version = "배포 수정일 " + kind.revision + " · 식품 기준일 " + referenceDate;
            return new Source(kind.name(), kind.provider, id, version, BASIS, basisUnit, kind.link, CONVERTED, null);
        }

        boolean sameSource(Source previous) {
            Source current = source();
            return current.kind().equals(previous.kind()) && current.provider().equals(previous.provider())
                    && current.dataId().equals(previous.dataId()) && current.dataVersion().equals(previous.dataVersion())
                    && sameBasis(previous, current.basisUnit()) && BASIS.compareTo(previous.basisAmount()) == 0;
        }

        boolean supportsBasis(Basis basis) {
            if (basis == Basis.UNSPECIFIED) return true;
            if (kind != Kind.STANDARD || !"g".equals(basisUnit)) return false;
            String[] parts = name.split("[,(_)]");
            boolean dry = false;
            boolean cooked = false;
            boolean raw = false;
            for (int i = 1; i < parts.length; i++) {
                String state = MealLog.clean(parts[i]).replace(" ", "");
                dry |= state.equals("건조") || state.equals("말린것");
                cooked |= state.equals("조리") || state.equals("조리한것") || state.equals("삶은것")
                        || state.equals("말린것을삶은것") || state.equals("데친것") || state.equals("밥");
                raw |= state.equals("생것");
            }
            String food = MealLog.clean(parts.length == 0 ? "" : parts[0]);
            if (!dry && !raw && (food.equals("멥쌀밥") || food.equals("귀리밥") || food.equals("찹쌀밥"))) {
                cooked = parts.length > 1 && !name.contains("누룽지");
            }
            return !raw && (basis == Basis.DRY ? dry && !cooked : cooked && !dry);
        }

        Nutrients forInput(FoodInput input) {
            if (!name.equals(MealLog.clean(input.name())) || input.invalidField() != null
                    || !basisUnit.equals(unit(input.unit())) || !supportsBasis(input.basis())) return null;
            BigDecimal amount = new BigDecimal(MealLog.clean(input.amount()));
            BigDecimal ratio = amount.movePointLeft(2);
            return new Nutrients(times(nutrients.calories(), ratio), times(nutrients.carbohydrate(), ratio),
                    times(nutrients.protein(), ratio), times(nutrients.fat(), ratio), times(nutrients.sugar(), ratio),
                    times(nutrients.fiber(), ratio), times(nutrients.saturatedFat(), ratio),
                    times(nutrients.sodium(), ratio), times(nutrients.cholesterol(), ratio));
        }

        Food confirm(FoodInput input) {
            Nutrients converted = forInput(input);
            if (converted == null) return input.confirmedFood();
            return new Food(input.name(), new BigDecimal(MealLog.clean(input.amount())), basisUnit,
                    "CATALOG", converted, source(), input.basis());
        }
    }

    private final Asset asset;
    private Map<String, List<Candidate>> byName;

    MealNutrition(Asset asset) {
        this.asset = asset;
    }

    synchronized List<Candidate> lookup(String name) throws IOException {
        String query = searchName(name);
        if (query.isEmpty()) return List.of();
        if (byName == null) byName = read();
        List<Candidate> exact = new ArrayList<>();
        List<Candidate> prefix = new ArrayList<>();
        List<Candidate> contains = new ArrayList<>();
        for (var entry : byName.entrySet()) {
            String candidate = entry.getKey();
            if (candidate.equals(query)) exact.addAll(entry.getValue());
            else if (candidate.startsWith(query)) prefix.addAll(entry.getValue());
            else if (candidate.contains(query)) contains.addAll(entry.getValue());
        }
        exact.addAll(prefix);
        exact.addAll(contains);
        return List.copyOf(exact);
    }

    private static String searchName(String name) {
        return MealLog.clean(name).replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    private Map<String, List<Candidate>> read() throws IOException {
        try (var input = asset.open();
             var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()
                     .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)))) {
            if (!HEADER.equals(reader.readLine())) throw new IOException("Nutrition catalog header");
            Map<String, List<Candidate>> index = new LinkedHashMap<>();
            Set<String> ids = new HashSet<>();
            for (String line; (line = reader.readLine()) != null;) {
                Candidate candidate = parse(line);
                if (candidate == null || !ids.add(candidate.id())) continue;
                index.computeIfAbsent(searchName(candidate.name()), name -> new ArrayList<>()).add(candidate);
            }
            if (index.isEmpty()) throw new IOException("Empty nutrition catalog");
            index.replaceAll((name, items) -> Collections.unmodifiableList(items));
            return index;
        }
    }

    private static Candidate parse(String line) {
        String[] columns = line.split("\t", -1);
        if (columns.length != 16 || MealLog.clean(columns[1]).isEmpty()
                || MealLog.clean(columns[2]).isEmpty()) return null;
        try {
            Kind kind = Kind.valueOf(columns[0]);
            if (kind == Kind.PRODUCT && (MealLog.clean(columns[3]).isEmpty()
                    || MealLog.clean(columns[4]).isEmpty())) return null;
            LocalDate date = LocalDate.parse(columns[5]);
            String unit = switch (columns[6]) {
                case "100g" -> "g";
                case "100ml", "100mL" -> kind == Kind.PRODUCT ? "mL" : null;
                default -> null;
            };
            if (unit == null) return null;
            return new Candidate(kind, columns[1], MealLog.clean(columns[2]), columns[3], columns[4], date, unit,
                    new Nutrients(value(columns[7]), value(columns[8]), value(columns[9]), value(columns[10]),
                            value(columns[11]), value(columns[12]), value(columns[13]), value(columns[14]),
                            value(columns[15])));
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            return null;
        }
    }

    private static BigDecimal value(String text) {
        if (text.isEmpty()) return null;
        if (!MealLog.isDecimal(text)) throw new IllegalArgumentException("Nutrition value");
        return new BigDecimal(text);
    }

    static String unit(String text) {
        String cleaned = MealLog.clean(text);
        return switch (cleaned) {
            case "g", "G", "그램" -> "g";
            case "ml", "mL", "Ml", "ML" -> "mL";
            default -> "";
        };
    }

    static boolean showsConversion(Food food) {
        Source source = food.source();
        return "CATALOG".equals(food.method()) && ("PRODUCT".equals(source.kind()) || "STANDARD".equals(source.kind()))
                && CONVERTED.equals(source.recognition()) && sameBasis(source, unit(food.unit()));
    }

    private static boolean sameBasis(Source source, String unit) {
        return !unit.isEmpty() && source.basisAmount() != null && source.basisAmount().signum() > 0
                && source.basisUnit() != null && unit.equals(unit(source.basisUnit()));
    }

    private static BigDecimal times(BigDecimal value, BigDecimal ratio) {
        return value == null ? null : value.multiply(ratio).stripTrailingZeros();
    }
}
