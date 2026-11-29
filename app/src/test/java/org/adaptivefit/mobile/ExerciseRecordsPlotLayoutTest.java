package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.adaptivefit.mobile.DashboardAggregation.SetPoint;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ExerciseRecordsPlotLayoutTest {
    private static final LocalDate END = LocalDate.of(2026, 11, 29);
    private static final LocalDate START = END.minusDays(27);
    private static final float SPACING = 48;

    @Test public void adjacentDatesAtRightEdgeKeepFourDistinctTargets() {
        LocalDate prior = END.minusDays(1);
        List<SetPoint> points = List.of(point(1, prior, 60), point(2, prior, 60),
                point(3, END, 60), point(4, END, 60));

        assertFalse(ExerciseRecordsPlotLayout.isCrowded(points.size(), 240, SPACING));
        float[] x = centers(points, 240);
        assertArrayEquals(new float[]{96, 144, 192, 240}, x, 0f);
        assertOrderedAndSpaced(x, SPACING);

        // A span of exactly three target widths still fits all four centers.
        assertFalse(ExerciseRecordsPlotLayout.isCrowded(points.size(), 144, SPACING));
        assertArrayEquals(new float[]{0, 48, 96, 144}, centers(points, 144), 0f);
    }

    @Test public void aDayWithChangingWeightsKeepsRecordingOrderAroundItsDate() {
        LocalDate date = START.plusDays(12);
        List<SetPoint> points = List.of(point(9, date, 60), point(4, date, 65), point(2, date, 60));

        float[] x = ExerciseRecordsPlotLayout.centers(points, START, END, 43, 313, SPACING);

        assertArrayEquals(new float[]{115, 163, 211}, x, 0f);
        assertOrderedAndSpaced(x, SPACING);
    }

    @Test public void sparseDatesKeepTheirDatePositions() {
        List<SetPoint> points = List.of(point(1, START, 60), point(2, START.plusDays(9), 60),
                point(3, END, 60));

        assertArrayEquals(new float[]{43, 133, 313},
                ExerciseRecordsPlotLayout.centers(points, START, END, 43, 313, SPACING), 0f);
        assertArrayEquals(new float[]{178},
                ExerciseRecordsPlotLayout.centers(List.of(point(1, END, 60)), END, END, 43, 313, SPACING), 0f);
        assertEquals(0, centers(List.of(), 240).length);
    }

    @Test public void narrowPlotSpreadsManySetsAcrossItsFullWidthInOrder() {
        List<SetPoint> points = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            points.add(point(i + 1, END.minusDays(1 - i / 16), 60));
        }

        assertTrue(ExerciseRecordsPlotLayout.isCrowded(points.size(), 240, SPACING));
        float[] x = centers(points, 240);
        assertEquals(points.size(), x.length);
        assertEquals(0f, x[0], 0f);
        assertEquals(240f, x[x.length - 1], 0f);
        assertOrderedAndSpaced(x, 0f);
        for (int i = 1; i < x.length; i++) {
            assertEquals(240f / 31, x[i] - x[i - 1], 0.0001f);
        }
    }

    private static float[] centers(List<SetPoint> points, float width) {
        return ExerciseRecordsPlotLayout.centers(points, START, END, 0, width, SPACING);
    }

    private static void assertOrderedAndSpaced(float[] x, float minimumGap) {
        for (int i = 1; i < x.length; i++) {
            assertTrue(x[i] > x[i - 1]);
            assertTrue(x[i] - x[i - 1] >= minimumGap);
        }
    }

    private static SetPoint point(long id, LocalDate date, int kg) {
        return new SetPoint(id, date, "벤치 프레스", BigDecimal.valueOf(kg), 8, 0);
    }
}
