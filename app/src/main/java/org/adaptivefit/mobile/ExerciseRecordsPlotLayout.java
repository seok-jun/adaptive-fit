package org.adaptivefit.mobile;

import java.time.LocalDate;
import java.util.List;

import static org.adaptivefit.mobile.DashboardAggregation.SetPoint;

final class ExerciseRecordsPlotLayout {
    private ExerciseRecordsPlotLayout() {}

    static boolean isCrowded(int count, float width, float spacing) {
        return (count - 1d) * spacing > width;
    }

    /** Returns one x per point in the report's chronological order. */
    static float[] centers(List<SetPoint> points, LocalDate start, LocalDate end,
                           float left, float right, float spacing) {
        int count = points.size();
        float[] centers = new float[count];
        if (count == 0) return centers;
        double width = (double) right - left;
        if (isCrowded(count, right - left, spacing)) {
            for (int i = 0; i < count; i++) {
                centers[i] = (float) (left + width * i / (count - 1));
            }
            return centers;
        }

        long firstDay = start.toEpochDay();
        long days = end.toEpochDay() - firstDay;
        double[] ideal = new double[count];
        for (int i = 0; i < count; i++) {
            double fraction = days == 0 ? 0.5 : (points.get(i).date().toEpochDay() - firstDay) / (double) days;
            ideal[i] = left + width * fraction;
        }

        // Both sweeps satisfy the same bounds and spacing. Averaging centers crowded groups
        // around their dates when there is room on both sides.
        double[] fromRight = new double[count];
        double upper = right;
        for (int i = count - 1; i >= 0; i--) {
            fromRight[i] = Math.max(left + (double) i * spacing, Math.min(ideal[i], upper));
            upper = fromRight[i] - spacing;
        }
        double lower = left;
        for (int i = 0; i < count; i++) {
            double rightLimit = right - (count - 1d - i) * spacing;
            double fromLeft = Math.max(lower, Math.min(ideal[i], rightLimit));
            centers[i] = (float) ((fromLeft + fromRight[i]) / 2);
            lower = fromLeft + spacing;
        }
        return centers;
    }
}
