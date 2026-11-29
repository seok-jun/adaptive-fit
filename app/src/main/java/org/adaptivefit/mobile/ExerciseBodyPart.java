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
        String[] names = resources.getStringArray(R.array.exercises);
        String[] parts = resources.getStringArray(R.array.chart_exercise_body_parts);
        if (names.length != parts.length) throw new IllegalStateException("Exercise body part mapping is incomplete");
        Map<String, ExerciseBodyPart> result = new LinkedHashMap<>();
        for (int i = 0; i < names.length; i++) result.put(names[i], valueOf(parts[i]));
        return Collections.unmodifiableMap(result);
    }
}
