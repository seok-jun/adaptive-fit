package org.adaptivefit.mobile;

import android.content.res.Resources;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public enum ExerciseBodyPart {
    LOWER(R.string.chart_lower_label, R.color.chart_lower, R.color.chart_on_lower),
    CHEST(R.string.chart_chest_label, R.color.chart_chest, R.color.chart_on_chest),
    BACK(R.string.chart_back_label, R.color.chart_back, R.color.chart_on_back),
    SHOULDER(R.string.chart_shoulder_label, R.color.chart_shoulder, R.color.chart_on_lower),
    ARM(R.string.chart_arm_label, R.color.chart_arm, R.color.chart_on_chest),
    CORE(R.string.chart_core_label, R.color.chart_core, R.color.chart_on_lower);

    public final int labelResource;
    public final int colorResource;
    public final int textColorResource;

    ExerciseBodyPart(int labelResource, int colorResource, int textColorResource) {
        this.labelResource = labelResource;
        this.colorResource = colorResource;
        this.textColorResource = textColorResource;
    }

    /** Maps all catalog names. A caller can retain an unknown historical name without classifying it. */
    public static Map<String, ExerciseBodyPart> forCatalog(Resources resources) {
        Map<String, ExerciseBodyPart> result = new LinkedHashMap<>();
        result.put(resources.getString(R.string.exercise_leg_press), LOWER);
        result.put(resources.getString(R.string.exercise_bench_press), CHEST);
        result.put(resources.getString(R.string.exercise_lat_pulldown), BACK);
        result.put(resources.getString(R.string.exercise_squat), LOWER);
        return Collections.unmodifiableMap(result);
    }
}
