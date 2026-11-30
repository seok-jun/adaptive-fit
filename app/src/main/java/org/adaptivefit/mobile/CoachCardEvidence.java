package org.adaptivefit.mobile;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

final class CoachCardEvidence {
    private CoachCardEvidence() {}

    /** TargetBarChart renders alternating row labels and plots, followed by its summary. */
    static void highlight(TargetBarChart chart, List<ExerciseRecordsData.CardioDay> days, Set<LocalDate> dates) {
        Context context = chart.getContext();
        int inset = Foundation.size(context, R.dimen.coach_card_bar_inset);
        for (int index = 0; index < days.size(); index++) {
            if (!dates.contains(days.get(index).date())) continue;
            TextView label = (TextView) chart.getChildAt(index * 2);
            View plot = chart.getChildAt(index * 2 + 1);
            label.setTextColor(context.getColor(R.color.chart_evidence_text));
            GradientDrawable outline = new GradientDrawable();
            outline.setStroke(Foundation.size(context, R.dimen.coach_card_bar_stroke),
                    context.getColor(R.color.chart_evidence));
            plot.setTag("records_cardio_evidence_bar");
            plot.setForeground(new InsetDrawable(outline, inset));
        }
    }
}
