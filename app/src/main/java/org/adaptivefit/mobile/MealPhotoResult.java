package org.adaptivefit.mobile;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealLog.FoodInput;

final class MealPhotoResult {
    static final String CONFIRMED = "FIT123_PHOTO_CONFIRMED";
    static final String CORRECTED = "FIT123_PHOTO_CORRECTED";
    static final int MAX_ROWS = 20;
    static final int HISTORY_NAME_LIMIT = 160;
    static final int HISTORY_AMOUNT_LIMIT = 64;
    private static final int HISTORY_UNIT_LIMIT = 32;
    private static final BigDecimal MAX_GRAMS = BigDecimal.valueOf(10_000);
    private static final Pattern NAME = Pattern.compile("[가-힣ㄱ-ㅎㅏ-ㅣA-Za-z0-9 ()·,/%+&_-]{1,60}");
    private static final Pattern KOREAN = Pattern.compile("[가-힣]");
    private static final Pattern GRAMS = Pattern.compile("[0-9]{1,5}(?:\\.[0-9]{1,3})?");

    enum Kind { FOOD, OIL, SAUCE, BROTH }
    enum Question { NONE, NAME, AMOUNT, BOTH }

    record Candidate(String name, Kind kind, BigDecimal visible, boolean unsureName, boolean unsureAmount,
                     boolean highImpact) {
        Question question() {
            if (!highImpact) return Question.NONE;
            if (unsureName && unsureAmount) return Question.BOTH;
            if (unsureName) return Question.NAME;
            return unsureAmount ? Question.AMOUNT : Question.NONE;
        }
    }

    record Origin(String name, BigDecimal visible) {
        boolean changed(String chosenName, BigDecimal amount, String unit, Basis basis) {
            return !name.equals(MealLog.clean(chosenName)) || !"g".equals(MealLog.clean(unit))
                    || basis != Basis.UNSPECIFIED || visible == null || amount == null
                    || visible.compareTo(amount) != 0;
        }
    }

    record Row(String name, BigDecimal amount, String unit, Basis basis, boolean fromHistory,
               boolean fromPhoto, boolean corrected, Origin origin) {
        Row(String name, BigDecimal grams, boolean fromPhoto, boolean corrected) {
            this(name, grams, "g", Basis.UNSPECIFIED, false, fromPhoto, corrected, null);
        }

        static Row reviewed(String name, BigDecimal amount, String unit, Basis basis, boolean fromHistory,
                            Origin origin) {
            boolean corrected = origin != null && origin.changed(name, amount, unit, basis);
            return new Row(name, amount, unit, basis, fromHistory, origin != null, corrected, origin);
        }
    }

    private MealPhotoResult() {}

    static BigDecimal grams(String text) {
        if (!GRAMS.matcher(text).matches()) return null;
        BigDecimal value = new BigDecimal(text);
        return value.signum() > 0 && value.compareTo(MAX_GRAMS) <= 0 ? value : null;
    }

    static BigDecimal eaten(BigDecimal visible, int share, int leftover, String direct) {
        if (!direct.isEmpty()) return grams(direct);
        if (visible == null || share <= 0 || share > 100 || leftover < 0 || leftover >= 100) return null;
        BigDecimal amount = visible.multiply(BigDecimal.valueOf((long) share * (100 - leftover), 4))
                .setScale(3, RoundingMode.HALF_UP).stripTrailingZeros();
        return amount.signum() > 0 ? amount : null;
    }

    static boolean validName(String name) { return NAME.matcher(name).matches(); }

    static boolean validRow(Row row) {
        if (row == null || row.name() == null || row.amount() == null || row.unit() == null
                || row.basis() == null || (!row.fromPhoto() && row.corrected())) return false;
        Origin origin = row.origin();
        if (origin != null && (!row.fromPhoto() || !validName(origin.name())
                || (origin.visible() != null && grams(origin.visible().toPlainString()) == null)
                || origin.changed(row.name(), row.amount(), row.unit(), row.basis()) != row.corrected())) return false;
        if (!row.fromHistory()) {
            return validName(row.name()) && "g".equals(row.unit()) && grams(row.amount().toPlainString()) != null;
        }
        return row.name().length() <= HISTORY_NAME_LIMIT && row.unit().length() <= HISTORY_UNIT_LIMIT
                && boundedDecimal(row.amount())
                && new FoodInput(row.name(), row.amount().toPlainString(), row.unit(), null,
                        row.basis()).invalidField() == null;
    }

    static BigDecimal historyAmount(String value) {
        if (value.length() > HISTORY_AMOUNT_LIMIT || !MealLog.isDecimal(value)) return null;
        BigDecimal amount = new BigDecimal(value);
        return amount.signum() > 0 ? amount : null;
    }

    private static boolean boundedDecimal(BigDecimal amount) {
        long digits = Math.max((long) amount.precision() - amount.scale(), 1);
        long fraction = Math.max(amount.scale(), 0);
        return amount.signum() > 0 && digits + (fraction > 0 ? fraction + 1 : 0) <= HISTORY_AMOUNT_LIMIT;
    }

    static List<Candidate> parse(String text) throws IOException {
        if (text.length() > 16_384 || !CoachJson.plainJson(text)) throw new IOException();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.beginObject();
            if (!reader.hasNext() || !"rows".equals(reader.nextName())) throw new IOException();
            reader.beginArray();
            List<Candidate> rows = new ArrayList<>();
            while (reader.hasNext()) {
                if (rows.size() >= MAX_ROWS) throw new IOException();
                rows.add(row(reader));
            }
            reader.endArray();
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException();
            return Collections.unmodifiableList(rows);
        } catch (IllegalStateException | IllegalArgumentException invalid) {
            throw new IOException();
        }
    }

    private static Candidate row(JsonReader reader) throws IOException {
        String name = null;
        Kind kind = null;
        BigDecimal grams = null;
        Boolean unsureName = null, unsureAmount = null, highImpact = null;
        Set<String> keys = new HashSet<>();
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if (!keys.add(key)) throw new IOException();
            switch (key) {
                case "name" -> {
                    if (reader.peek() != JsonToken.STRING) throw new IOException();
                    name = reader.nextString();
                    if (!validName(name) || !name.equals(name.trim()) || !KOREAN.matcher(name).find()) {
                        throw new IOException();
                    }
                }
                case "kind" -> {
                    if (reader.peek() != JsonToken.STRING) throw new IOException();
                    kind = switch (reader.nextString()) {
                        case "food" -> Kind.FOOD;
                        case "oil" -> Kind.OIL;
                        case "sauce" -> Kind.SAUCE;
                        case "broth" -> Kind.BROTH;
                        default -> throw new IOException();
                    };
                }
                case "grams" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull();
                    } else {
                        if (reader.peek() != JsonToken.NUMBER) throw new IOException();
                        grams = grams(reader.nextString());
                        if (grams == null) throw new IOException();
                    }
                }
                case "unsureName" -> unsureName = bool(reader);
                case "unsureAmount" -> unsureAmount = bool(reader);
                case "highImpact" -> highImpact = bool(reader);
                default -> throw new IOException();
            }
        }
        reader.endObject();
        if (name == null || kind == null || unsureName == null || unsureAmount == null || highImpact == null) {
            throw new IOException();
        }
        return new Candidate(name, kind, grams, unsureName, unsureAmount, highImpact);
    }

    private static boolean bool(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.BOOLEAN) throw new IOException();
        return reader.nextBoolean();
    }
}
