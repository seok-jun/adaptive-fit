package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class DarkThemeContrastTest {
    @Test
    public void lightPaletteMeetsContrast() throws Exception {
        checkPalette("values", 0x000000);
    }

    @Test
    public void darkPaletteMeetsContrast() throws Exception {
        checkPalette("values-night", 0xffffff);
    }

    private static void checkPalette(String qualifier, int systemIcon) throws Exception {
        Map<String, Integer> colors = readColors(qualifier);
        assertEquals("Foundation color count in " + qualifier, 11, colors.size());

        checkPairs(qualifier, colors, 4.5, new String[][]{
                {"ink", "canvas"}, {"ink", "surface"}, {"muted", "canvas"}, {"muted", "surface"},
                {"active", "canvas"}, {"active", "surface"}, {"error", "canvas"}, {"error", "surface"},
                {"on_active", "active"}, {"ink", "action_secondary"}, {"inactive", "disabled_surface"}
        });
        checkPairs(qualifier, colors, 3.0, new String[][]{
                {"active", "canvas"}, {"active", "surface"},
                {"inactive", "surface"}, {"active", "control_track"}, {"inactive", "control_track"}
        });
        check(qualifier + " system icon / canvas", systemIcon, colors.get("canvas"), 3.0);
    }

    private static Map<String, Integer> readColors(String qualifier) throws Exception {
        Path file = Path.of("src", "main", "res", qualifier, "foundation.xml");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList nodes = factory.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("color");
        Map<String, Integer> colors = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element color = (Element) nodes.item(i);
            String value = color.getTextContent().trim();
            assertTrue("expected an opaque RGB token: " + value, value.matches("#[0-9a-fA-F]{6}"));
            colors.put(color.getAttribute("name"), Integer.parseInt(value.substring(1), 16));
        }
        return colors;
    }

    private static void checkPairs(String qualifier, Map<String, Integer> colors, double minimum, String[][] pairs) {
        for (String[] pair : pairs) {
            check(qualifier + " " + pair[0] + " / " + pair[1], colors.get(pair[0]), colors.get(pair[1]), minimum);
        }
    }

    private static void check(String pair, int foreground, int background, double minimum) {
        double first = luminance(foreground);
        double second = luminance(background);
        double ratio = (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
        assertTrue(pair + " contrast " + ratio + " must reach " + minimum, ratio >= minimum);
    }

    private static double luminance(int rgb) {
        return 0.2126 * linear((rgb >> 16) & 0xff)
                + 0.7152 * linear((rgb >> 8) & 0xff) + 0.0722 * linear(rgb & 0xff);
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }
}
