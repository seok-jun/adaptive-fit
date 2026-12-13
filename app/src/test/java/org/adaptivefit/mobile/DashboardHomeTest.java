package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class DashboardHomeTest {
    @Test public void draftAndCompletedTotalsAreIndependent() {
        var input = new DashboardHomeData.SetValues("92.5", 8);
        var weight = new DashboardHomeData.Weight(0, "leg", null, input, true);
        var editing = new DashboardHomeData.Today(false, 0, 0, weight, null, false, false);
        assertTrue(editing.inProgress());
        assertFalse(editing.recordedToday());
        var done = new DashboardHomeData.Today(true, 0, 20, null, null, false, false);
        assertFalse(done.inProgress());
        assertTrue(done.recordedToday());
        assertTrue(DashboardHomeData.Today.UNAVAILABLE.readError());
        assertFalse(DashboardHomeData.Today.EMPTY.readError());
    }

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    private static final Map<String, ExerciseBodyPart> PARTS = Map.of(
            "leg", ExerciseBodyPart.LOWER, "bench", ExerciseBodyPart.CHEST);

    @Test public void currentWeekUsesPerformedValuesAndComparesSameWeekday() {
        DashboardHomeData.Dates dates = new DashboardHomeData.Dates(MONDAY.plusDays(2), ZONE);
        DashboardAggregation.Builder source = new DashboardAggregation.Builder(dates.range());
        set(source, MONDAY, "leg", 80, 8, 3);
        set(source, MONDAY, "bench", 50, 10, 0);
        set(source, MONDAY, "legacy", 70, 2, 0);
        source.cardio(epoch(MONDAY.plusDays(1)), 30);
        source.goal(MONDAY.plusDays(2), new DashboardAggregation.DailyGoal("cardio", "", null, 0, 0, 40));
        source.weight(MONDAY.plusDays(2), new BigDecimal("72.5"));
        set(source, MONDAY.minusWeeks(1), "leg", 75, 8, 0);
        source.cardio(epoch(MONDAY.minusDays(3)), 50); // Thursday of the previous week

        DashboardAggregation.Snapshot snapshot = source.build();
        DashboardHomeData.Volume volume = DashboardHomeData.volume(dates, snapshot, PARTS);
        assertEquals(new DashboardHomeData.Totals(2, new BigDecimal("1280"), 30), volume.current());
        assertEquals(new DashboardHomeData.Totals(1, new BigDecimal("600"), 0), volume.previous());
        assertEquals(Map.of(ExerciseBodyPart.LOWER, new BigDecimal("640"),
                ExerciseBodyPart.CHEST, new BigDecimal("500")), volume.days().get(0).volumes(PARTS));
        assertFalse(volume.days().get(2).active());
        assertEquals(7, volume.days().size());
        assertEquals(4, DashboardHomeData.balance(dates, snapshot, PARTS).size());
        assertEquals(Map.of(ExerciseBodyPart.CHEST, 1L, ExerciseBodyPart.LOWER, 1L),
                DashboardHomeData.balance(dates, snapshot, PARTS).get(0).sets());
    }

    @Test public void comparisonUsesActualActivityEvenWhenVolumeIsZero() {
        var dates = new DashboardHomeData.Dates(MONDAY.plusDays(2), ZONE);
        var source = new DashboardAggregation.Builder(dates.range());
        source.cardio(epoch(MONDAY.minusDays(4)), 30); // Last Thursday is outside the comparison window.
        source.weight(MONDAY.minusWeeks(1), new BigDecimal("72.5"));
        source.goal(MONDAY.minusWeeks(1), new DashboardAggregation.DailyGoal("cardio", "", null, 0, 0, 40));
        set(source, MONDAY, "leg", 80, 8, 0);
        assertFalse(DashboardHomeData.volume(dates, source.build(), PARTS).hasComparison());

        set(source, MONDAY.minusWeeks(1), "leg", 0, 8, 0);
        var comparison = DashboardHomeData.volume(dates, source.build(), PARTS);
        assertTrue(comparison.hasComparison());
        assertEquals(BigDecimal.ZERO, comparison.previous().volume());

        var cardio = new DashboardAggregation.Builder(dates.range());
        cardio.cardio(epoch(MONDAY.minusDays(5)), 20);
        assertTrue(DashboardHomeData.volume(dates, cardio.build(), PARTS).hasComparison());
    }

    @Test public void sundayIsTheOnlyActiveDateAndKeepsAllThreeSets() {
        LocalDate sunday = MONDAY.plusDays(6);
        var dates = new DashboardHomeData.Dates(sunday, ZONE);
        var source = new DashboardAggregation.Builder(dates.range());
        for (int i = 0; i < 3; i++) set(source, sunday, "leg", 80, 8, 0);
        source.cardio(epoch(sunday), 20);
        var volume = DashboardHomeData.volume(dates, source.build(), PARTS);
        assertEquals(3L, volume.sets());
        assertEquals(new DashboardHomeData.Totals(1, new BigDecimal("1920"), 20), volume.current());
        assertFalse(volume.hasComparison());
        for (int i = 0; i < 7; i++) {
            assertEquals(MONDAY.plusDays(i), volume.days().get(i).date());
            assertEquals(i == 6, volume.days().get(i).active());
        }
    }

    @Test public void quartilesExcludeEmptyDaysAndKeepEqualScoresTogether() {
        DashboardHomeData.Dates dates = new DashboardHomeData.Dates(MONDAY, ZONE);
        DashboardAggregation.Builder source = new DashboardAggregation.Builder(dates.range());
        for (int day = 0; day < 8; day++) source.cardio(epoch(dates.firstMonday().plusDays(day)), (day + 1) * 5);
        set(source, MONDAY, "leg", 0, 8, 0); // 1 set has the same score as 10 cardio minutes.
        DashboardHomeData.Consistency consistency = DashboardHomeData.consistency(dates, source.build());
        assertEquals(84, consistency.days().size());
        assertEquals(9, consistency.levels().size());
        assertEquals(1, (int) consistency.levels().get(dates.firstMonday()));
        assertEquals(consistency.levels().get(dates.firstMonday().plusDays(1)), consistency.levels().get(MONDAY));
        assertEquals(2, (int) consistency.levels().get(dates.firstMonday().plusDays(2)));
        assertEquals(3, (int) consistency.levels().get(dates.firstMonday().plusDays(4)));
        assertEquals(4, (int) consistency.levels().get(dates.firstMonday().plusDays(7)));
        assertFalse(consistency.levels().containsKey(MONDAY.plusDays(1)));
    }

    @Test public void midnightAndZoneShiftTheTwelveWeekRange() {
        Instant timestamp = Instant.parse("2026-11-22T15:01:00Z");
        DashboardHomeData.Dates seoul = new DashboardHomeData.Dates(timestamp.atZone(ZONE).toLocalDate(), ZONE);
        DashboardHomeData.Dates utc = new DashboardHomeData.Dates(timestamp.atZone(ZoneOffset.UTC).toLocalDate(), ZoneOffset.UTC);
        assertEquals(MONDAY, seoul.monday());
        assertEquals(MONDAY.minusWeeks(1), utc.monday());
        assertEquals(seoul.firstMonday().minusWeeks(1), utc.firstMonday());
        assertEquals(MONDAY, seoul.range().date(timestamp.toEpochMilli()));
        assertEquals(MONDAY.minusDays(1), utc.range().date(timestamp.toEpochMilli()));
    }

    @Test public void paletteMeetsContrastInBothThemes() throws Exception {
        String[] parts = {"chest", "back", "shoulder", "arm", "lower", "core"};
        String[] foreground = {"chest", "back", "lower", "chest", "lower", "lower"};
        for (String theme : new String[]{"values", "values-night"}) {
            Map<String, Integer> colors = new HashMap<>();
            readColors(theme, "chart_tokens.xml", colors);
            readColors(theme, "foundation.xml", colors);
            for (int i = 0; i < parts.length; i++) {
                String name = "chart_" + parts[i];
                contrast(colors, name, "surface", 3);
                contrast(colors, name, "chart_on_" + foreground[i], 4.5);
                if (i > 0) contrast(colors, name, "chart_" + parts[i - 1], 1.3);
            }
            for (int i = 1; i <= 4; i++) contrast(colors, "chart_heat_" + i, "surface", 3);
            contrast(colors, "chart_cell_edge", "surface", 3);
        }
        assertEquals(6, DashboardHomeData.PARTS.size());
    }

    private static void set(DashboardAggregation.Builder source, LocalDate date, String exercise,
                            int kg, int reps, int partial) {
        source.set(0, epoch(date), exercise, BigDecimal.valueOf(kg), reps, partial);
    }

    private static long epoch(LocalDate day) { return day.atStartOfDay(ZONE).toInstant().toEpochMilli(); }

    private static void readColors(String theme, String file, Map<String, Integer> colors) throws Exception {
        DocumentBuilderFactory parser = DocumentBuilderFactory.newInstance();
        parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList nodes = parser.newDocumentBuilder().parse(Path.of("src/main/res", theme, file).toFile())
                .getElementsByTagName("color");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            String value = node.getTextContent().trim();
            if (value.matches("#[0-9a-fA-F]{6}")) {
                colors.put(node.getAttribute("name"), Integer.parseInt(value.substring(1), 16));
            }
        }
    }

    private static void contrast(Map<String, Integer> colors, String front, String back, double threshold) {
        double a = luminance(colors.get(front));
        double b = luminance(colors.get(back));
        assertTrue(front + " / " + back, (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05) >= threshold);
    }

    private static double luminance(int rgb) {
        return 0.2126 * linear(rgb >> 16) + 0.7152 * linear((rgb >> 8) & 255) + 0.0722 * linear(rgb & 255);
    }

    private static double linear(int component) {
        double channel = component / 255.0;
        return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}
