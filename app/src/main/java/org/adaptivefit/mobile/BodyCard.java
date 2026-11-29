package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.adaptivefit.mobile.BodyRecords.formatNumber;

final class BodyCard extends LinearLayout {
    private final LinearLayout body;
    private final Runnable open;
    private final Runnable retry;

    BodyCard(Context context, Runnable open, Runnable retry) {
        super(context);
        this.open = open;
        this.retry = retry;
        setId(R.id.home_body_slot);
        Foundation.card(this);
        setBackground(new RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.action_secondary)),
                getBackground(), null));
        setMinimumHeight(Foundation.size(context, R.dimen.body_touch));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        body = new LinearLayout(context);
        body.setOrientation(VERTICAL);
        body.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(body);
        loading();
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(Button.class.getName());
    }

    void loading() { status(R.string.body_loading, open); }

    void showError() { status(R.string.body_error, retry); }

    void bind(BodyRecords records) {
        begin(open);
        List<String> spoken = new ArrayList<>(List.of(text(R.string.body_title)));
        Map.Entry<LocalDate, BigDecimal> latest = records.latest();
        if (latest == null) {
            label(R.id.body_status, R.style.FitBody, text(R.string.body_empty));
            spoken.add(text(R.string.body_empty));
        } else {
            String value = formatNumber(latest.getValue());
            label(R.id.body_latest, R.style.FitMetric, text(R.string.body_weight_amount, value));
            String date = ExerciseRecordsDates.format(latest.getKey(), records.today());
            label(R.id.body_date, R.style.FitLabel, date);
            spoken.add(text(R.string.body_recent_a11y, value));
            BigDecimal change = records.monthlyChange();
            if (change != null) {
                int phrase = change.signum() < 0 ? R.string.body_month_down
                        : change.signum() > 0 ? R.string.body_month_up : R.string.body_month_equal;
                String caption = text(phrase, formatNumber(change.abs()));
                label(R.id.body_month_change, R.style.FitBody, caption);
                spoken.add(caption);
            }
            BigDecimal remaining = records.remaining();
            if (remaining != null) {
                String sign = remaining.signum() > 0 ? "+" : "";
                label(R.id.body_remaining, R.style.FitBody,
                        text(R.string.body_remaining, text(R.string.body_weight_amount, sign + formatNumber(remaining))));
                spoken.add(text(R.string.body_goal_a11y, formatNumber(records.goal()), formatNumber(remaining.abs())));
            }
            spoken.add(date);
        }
        BodyRecords.Trend month = records.weight(BodyRecords.Period.DAYS_30);
        if (latest != null || month.goal() != null) {
            BodyChart chart = new BodyChart(getContext(), month, records.today(), R.string.body_weight,
                    R.string.body_weight_amount, true);
            chart.setId(R.id.body_weight_chart);
            Foundation.add(body, chart, R.dimen.space_small);
        }
        chip(R.id.body_height, R.string.body_height_value, R.string.body_cm, records.height(), spoken);
        BigDecimal bmi = records.bmi();
        chip(R.id.body_bmi, R.string.body_bmi_value, 0,
                bmi == null ? null : bmi.setScale(1, RoundingMode.HALF_UP), spoken);
        chip(R.id.body_fat, R.string.body_fat_value, R.string.body_percent, records.latestFat(), spoken);
        chip(R.id.body_muscle, R.string.body_muscle_value, R.string.body_weight_amount, records.latestMuscle(), spoken);
        chip(R.id.body_goal, R.string.body_goal_value, R.string.body_weight_amount, records.goal(), spoken);
        Button detail = new Button(getContext());
        detail.setId(R.id.body_open_detail);
        Foundation.repAction(detail, false);
        detail.setTextAppearance(R.style.FitBody);
        detail.setTextColor(getContext().getColor(R.color.ink));
        detail.setMinHeight(Foundation.size(getContext(), R.dimen.body_touch));
        detail.setAllCaps(false);
        detail.setText(R.string.body_open_detail);
        detail.setOnClickListener(view -> performClick());
        detail.setFocusable(false);
        Foundation.add(body, detail, R.dimen.space_small);
        setContentDescription(String.join(", ", spoken));
    }

    private void chip(int id, int title, int unit, BigDecimal value, List<String> spoken) {
        if (value == null) return;
        String display = unit == 0 ? formatNumber(value) : text(unit, formatNumber(value));
        String caption = text(title, display);
        TextView chip = Foundation.text(getContext(), R.style.FitBody, false);
        chip.setId(id);
        chip.setText(caption);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(getContext().getColor(R.color.action_secondary));
        shape.setCornerRadius(Foundation.size(getContext(), R.dimen.radius_control));
        chip.setBackground(shape);
        Foundation.pad(chip, R.dimen.space_small);
        Foundation.add(body, chip, R.dimen.space_small);
        spoken.add(caption);
    }

    private void status(int label, Runnable action) {
        begin(action);
        label(R.id.body_status, R.style.FitBody, text(label));
        String summary = text(R.string.body_title) + ", " + text(label);
        if (action == retry) {
            label(0, R.style.FitLabel, text(R.string.body_retry));
            summary += ", " + text(R.string.body_retry);
        }
        setContentDescription(summary);
    }

    private void begin(Runnable action) {
        body.removeAllViews();
        TextView heading = Foundation.text(getContext(), R.style.FitHeading, true);
        heading.setText(R.string.body_title);
        body.addView(heading);
        setOnClickListener(view -> action.run());
        setFocusable(true);
    }

    private void label(int id, int style, CharSequence caption) {
        TextView label = Foundation.text(getContext(), style, false);
        if (id != 0) label.setId(id);
        label.setText(caption);
        Foundation.add(body, label, R.dimen.space_small);
    }

    private String text(int id, Object... values) { return getResources().getString(id, values); }
}
