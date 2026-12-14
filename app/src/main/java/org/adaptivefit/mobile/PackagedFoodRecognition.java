package org.adaptivefit.mobile;

import android.graphics.Rect;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.GenericMultipleBarcodeReader;
import com.google.mlkit.vision.text.Text;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.PackagedFood.Basis;
import org.adaptivefit.mobile.PackagedFood.Unit;

final class PackagedFoodRecognition {
    private static final List<BarcodeFormat> FORMATS = List.of(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A);
    private static final Map<DecodeHintType, ?> HINTS = Map.of(DecodeHintType.POSSIBLE_FORMATS, FORMATS,
            DecodeHintType.TRY_HARDER, Boolean.TRUE, DecodeHintType.ALSO_INVERTED, Boolean.TRUE);

    private static final String DECIMAL = "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]+)?";
    private static final String NUMBER_START = "(?<![a-z0-9.,])";
    private static final String MASS_BASIS = NUMBER_START + "(" + DECIMAL + ")\\s*(g|ml)\\s*(?:당|기준)";
    private static final String SERVING_BASIS = NUMBER_START + "1\\s*회\\s*(?:제공량\\s*(?:\\([^)]*\\)\\s*)?)?"
            + "(?:당|기준)";
    private static final String PACKAGE_BASIS = "(?:포장\\s*전체\\s*(?:당|기준)?|총\\s*내용량\\s*(?:당|기준)"
            + "|" + NUMBER_START + "1\\s*포장\\s*(?:당|기준))";
    private static final Pattern BASIS = Pattern.compile(MASS_BASIS + "|" + SERVING_BASIS + "|" + PACKAGE_BASIS);
    private static final Pattern BASIS_MODIFIER = Pattern.compile(
            "(?:[+±∓\\p{Pd}−~∼〜/<>≤≥≈]|[0-9]\\s*(?:g|ml|회|포장)?\\s*(?:부터|에서|또는|to|or))\\s*$");
    private static final Pattern NAME = Pattern.compile("^제품\\s*명\\s*[:：]\\s*([^\\d].+)$");
    private static final Pattern FIELD = Pattern.compile("^(열량|에너지|칼로리|탄수화물|단백질|포화\\s*지방|지방|"
            + "당류|식이\\s*섬유|나트륨|콜레스테롤)\\s*[:=]?\\s*(.*)$");
    private static final Pattern VALUE = Pattern.compile("^(" + DECIMAL + ")\\s*(kcal|mg|g)"
            + "(?:\\s*(?:[0-9]+(?:\\.[0-9]+)?\\s*%|\\([0-9]+(?:\\.[0-9]+)?\\s*%\\)))?$");

    record Label(String name, Basis basis, Nutrients nutrients, boolean ambiguousBasis) {
        boolean hasSuggestion() {
            return !name.isEmpty() || basis != null || ambiguousBasis || !nutrients.equals(Nutrients.UNKNOWN);
        }
    }

    static String retailCode(BarcodeFormat format, String text) {
        if (text == null) return null;
        String key = switch (format) {
            case EAN_8 -> text.length() == 8 ? text : null;
            case EAN_13 -> text.length() == 13 ? text : null;
            case UPC_A -> text.length() == 12 ? "0" + text : null;
            default -> null;
        };
        return PackagedFood.validKey(key) ? key : null;
    }

    static String barcode(byte[] pixels, int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > pixels.length) return null;
        Set<String> keys = new HashSet<>();
        decodeRegion(pixels, width, height, keys);
        if (keys.size() > 1) return null;
        byte[] rotated = new byte[width * height];
        try {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) rotated[x * height + height - 1 - y] = pixels[y * width + x];
            }
            decodeRegion(rotated, height, width, keys);
        } finally {
            Arrays.fill(rotated, (byte) 0);
        }
        return keys.size() == 1 ? keys.iterator().next() : null;
    }

    private static void decodeRegion(byte[] pixels, int width, int height, Set<String> keys) {
        PlanarYUVLuminanceSource image = new PlanarYUVLuminanceSource(pixels, width, height, 0, 0,
                width, height, false);
        decode(image, keys);
        // The multiple reader's minimum crop distance can miss an off-centre second barcode.
        for (int side = 0; width >= 96 && height >= 96 && keys.size() < 2 && side < 4; side++) {
            int left = side == 1 ? width / 2 : 0;
            int top = side == 3 ? height / 2 : 0;
            int span = side <= 1 ? width - width / 2 : width;
            int rows = side >= 2 ? height - height / 2 : height;
            decode(image.crop(left, top, span, rows), keys);
        }
    }

    private static void decode(LuminanceSource image, Set<String> keys) {
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(image));
        try {
            Result[] results = new GenericMultipleBarcodeReader(new MultiFormatReader()).decodeMultiple(bitmap, HINTS);
            for (Result result : results) {
                String key = retailCode(result.getBarcodeFormat(), result.getText());
                if (key != null) keys.add(key);
            }
        } catch (NotFoundException missing) {
            // Another region or orientation can still contain the supported code.
        }
    }

    private record Segment(Rect bounds, String text) {}

    static Label label(Text recognition) {
        List<Segment> segments = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (Text.TextBlock block : recognition.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                if (line.getBoundingBox() == null) lines.add(line.getText());
                else segments.add(new Segment(line.getBoundingBox(), line.getText()));
            }
        }
        segments.sort(Comparator.comparingInt(segment -> segment.bounds().centerY()));
        List<Segment> row = new ArrayList<>();
        for (Segment segment : segments) {
            if (!row.isEmpty()) {
                Rect first = row.get(0).bounds();
                Rect next = segment.bounds();
                int tolerance = Math.max(2, Math.min(first.height(), next.height()) / 3);
                if (Math.abs(first.centerY() - next.centerY()) > tolerance) {
                    lines.add(joinRow(row));
                    row.clear();
                }
            }
            row.add(segment);
        }
        if (!row.isEmpty()) lines.add(joinRow(row));
        return label(lines);
    }

    private static String joinRow(List<Segment> row) {
        row.sort(Comparator.comparingInt(segment -> segment.bounds().left));
        List<String> cells = new ArrayList<>();
        for (Segment segment : row) cells.add(segment.text());
        return String.join(" ", cells);
    }

    static Label label(List<String> lines) {
        Set<Basis> bases = new HashSet<>();
        BigDecimal[] values = PackagedFood.fields(Nutrients.UNKNOWN);
        boolean[] encountered = new boolean[values.length];
        String name = "";
        boolean conflictingName = false;
        boolean ambiguousBasis = false;
        for (String line : lines) {
            String normalized = Normalizer.normalize(line, Normalizer.Form.NFKC).trim();
            Matcher productName = NAME.matcher(normalized);
            if (productName.matches()) {
                String candidate = productName.group(1).trim();
                if (!name.isEmpty() && !name.equals(candidate)) conflictingName = true;
                name = candidate;
                continue;
            }
            String text = normalized.toLowerCase(java.util.Locale.ROOT);
            Matcher basis = BASIS.matcher(text);
            int end = -1;
            int matches = 0;
            boolean ambiguousRow = false;
            while (basis.find()) {
                Basis parsed = basis(basis);
                boolean modifiedQuantity = Character.isDigit(text.charAt(basis.start()))
                        && BASIS_MODIFIER.matcher(text).region(0, basis.start()).find();
                if (parsed == null || modifiedQuantity) ambiguousRow = true;
                else bases.add(parsed);
                end = basis.end();
                matches++;
            }
            if (ambiguousRow) {
                ambiguousBasis = true;
                continue;
            }
            if (matches == 1) {
                String suffix = text.substring(end).trim();
                Matcher direct = VALUE.matcher(suffix);
                if (direct.matches() && "kcal".equals(direct.group(2))) suffix = "열량 " + suffix;
                if (FIELD.matcher(suffix).matches()) text = suffix;
            }
            Matcher field = FIELD.matcher(text);
            if (!field.matches()) continue;
            int index = index(field.group(1).replaceAll("\\s", ""));
            BigDecimal value = value(index, field.group(2));
            if (encountered[index] && !java.util.Objects.equals(values[index], value)) values[index] = null;
            else if (!encountered[index]) values[index] = value;
            encountered[index] = true;
        }
        if (bases.size() > 1) Arrays.fill(values, null);
        ambiguousBasis |= bases.size() > 1;
        Basis detectedBasis = !ambiguousBasis && bases.size() == 1 ? bases.iterator().next() : null;
        return new Label(conflictingName ? "" : name, detectedBasis, PackagedFood.nutrients(values), ambiguousBasis);
    }

    private static Basis basis(Matcher match) {
        if (match.group(1) != null) {
            BigDecimal quantity = number(match.group(1));
            return quantity.signum() > 0 ? new Basis(quantity, Unit.of(match.group(2))) : null;
        }
        Unit unit = match.group().contains("회") ? Unit.SERVINGS : Unit.PACKAGES;
        return new Basis(BigDecimal.ONE, unit);
    }

    private static int index(String name) {
        return switch (name) {
            case "열량", "에너지", "칼로리" -> 0;
            case "탄수화물" -> 1;
            case "단백질" -> 2;
            case "지방" -> 3;
            case "당류" -> 4;
            case "식이섬유" -> 5;
            case "포화지방" -> 6;
            case "나트륨" -> 7;
            case "콜레스테롤" -> 8;
            default -> throw new IllegalArgumentException("nutrition field");
        };
    }

    private static BigDecimal value(int index, String text) {
        Matcher value = VALUE.matcher(text);
        if (!value.matches()) return null;
        BigDecimal amount = number(value.group(1));
        String unit = value.group(2);
        if (index == 0) return "kcal".equals(unit) ? amount : null;
        if ("kcal".equals(unit)) return null;
        if (index >= 7 && "g".equals(unit)) return amount.movePointRight(3).stripTrailingZeros();
        if (index < 7 && "mg".equals(unit)) return amount.movePointLeft(3).stripTrailingZeros();
        return amount;
    }

    private static BigDecimal number(String text) {
        return new BigDecimal(text.replace(",", "")).stripTrailingZeros();
    }

    private PackagedFoodRecognition() {}
}
