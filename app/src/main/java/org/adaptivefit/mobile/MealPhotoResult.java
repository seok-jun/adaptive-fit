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

final class MealPhotoResult {
    static final String CONFIRMED = "FIT123_PHOTO_CONFIRMED";
    static final String CORRECTED = "FIT123_PHOTO_CORRECTED";
    static final int MAX_ROWS = 20;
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

    record Row(String name, BigDecimal grams, boolean fromPhoto, boolean corrected) {}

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
        return row != null && validName(row.name()) && row.grams() != null
                && grams(row.grams().toPlainString()) != null && (row.fromPhoto() || !row.corrected());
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
