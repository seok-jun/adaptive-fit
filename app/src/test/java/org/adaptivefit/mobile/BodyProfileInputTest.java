package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class BodyProfileInputTest {
    @Test public void boundsAreInclusiveForEveryField() {
        for (BodyProfileInput.Field field : BodyProfileInput.Field.values()) {
            assertEquals(Integer.toString(field.min), parse(field, Integer.toString(field.min), '.'));
            assertEquals(Integer.toString(field.max), parse(field, Integer.toString(field.max), '.'));
            rejects(field, Integer.toString(field.min - 1), '.', BodyProfileInput.Reason.RANGE);
            rejects(field, Integer.toString(field.max + 1), '.', BodyProfileInput.Reason.RANGE);
        }
    }

    @Test public void validatesWrittenPrecisionBeforeRemovingTrailingZeroes() {
        for (BodyProfileInput.Field field : BodyProfileInput.Field.values()) {
            assertEquals(Integer.toString(field.min), parse(field, field.min + "." + "0".repeat(field.precision), '.'));
            rejects(field, field.min + "." + "0".repeat(field.precision + 1), '.', BodyProfileInput.Reason.PRECISION);
        }
    }

    @Test public void localDecimalAndDotAreAcceptedWithoutGroupingOrUnits() {
        var weight = BodyProfileInput.Field.WEIGHT;
        assertEquals("79.25", parse(weight, " 79,25 ", ','));
        assertEquals("79.25", parse(weight, "79.25", ','));
        assertEquals("79.25", parse(weight, "٧٩٫٢٥", '٫'));
        for (String invalid : new String[]{"", " ", "0", "-20", "20 kg", "2e1", "20,5.0", "1 00", "1,2,3"}) {
            rejects(weight, invalid, ',', BodyProfileInput.Reason.NUMBER);
        }
        rejects(weight, "79,25", '.', BodyProfileInput.Reason.NUMBER);
    }

    @Test public void storageBoundaryValidatesDecimalArguments() {
        var height = BodyProfileInput.Field.HEIGHT;
        assertEquals("170", height.validate(new BigDecimal("170.0")).toPlainString());
        try {
            height.validate(new BigDecimal("170.00"));
            fail("Direct decimal argument must obey precision");
        } catch (BodyProfileInput.Invalid invalid) {
            assertEquals(BodyProfileInput.Reason.PRECISION, invalid.reason);
        }
    }

    @Test public void supplementaryPlaneDigitsFailAsInvalidNumbers() {
        rejects(BodyProfileInput.Field.WEIGHT, "𝟠𝟘", '.', BodyProfileInput.Reason.NUMBER);
    }

    private static String parse(BodyProfileInput.Field field, String value, char separator) {
        return BodyProfileInput.parse(field, value, separator).toPlainString();
    }

    private static void rejects(BodyProfileInput.Field field, String value, char separator,
                                BodyProfileInput.Reason reason) {
        try {
            parse(field, value, separator);
            fail("Accepted " + value + " for " + field);
        } catch (BodyProfileInput.Invalid invalid) {
            assertEquals(reason, invalid.reason);
        }
    }
}
