package org.adaptivefit.mobile;

import android.content.Context;
import android.view.Gravity;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.adaptivefit.mobile.BodyRecords.formatNumber;

/** The latest weight and its change on one line of the home list. The chart is on the detail screen. */
final class BodyCard extends LinearLayout {
    private final LinearLayout body;
    private final Runnable open;
    private final Runnable retry;

    BodyCard(Context context, Runnable open, Runnable retry) {
        super(context);
        this.open = open;
        this.retry = retry;
        setId(R.id.home_body_slot);
        setOrientation(VERTICAL);
        // The coach part below starts with its own hairline.
        EntryStyle.row(this, false);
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
        Map.Entry<LocalDate, BigDecimal> latest = records.latest();
        if (latest == null) {
            status(R.string.body_empty, open);
            return;
        }
        List<String> spoken = new ArrayList<>(List.of(text(R.string.body_title)));
        String value = formatNumber(latest.getValue());
        begin(open, R.id.body_latest, text(R.string.body_weight_amount, value));
        String date = ExerciseRecordsDates.format(latest.getKey(), records.today());
        spoken.add(text(R.string.body_recent_a11y, value));
        BigDecimal change = records.monthlyChange();
        if (change != null) {
            int phrase = change.signum() < 0 ? R.string.body_month_down
                    : change.signum() > 0 ? R.string.body_month_up : R.string.body_month_equal;
            String caption = text(phrase, formatNumber(change.abs()));
            label(R.id.body_month_change, caption);
            spoken.add(caption);
        }
        BigDecimal remaining = records.remaining();
        if (remaining != null) {
            String sign = remaining.signum() > 0 ? "+" : "";
            label(R.id.body_remaining,
                    text(R.string.body_remaining, text(R.string.body_weight_amount, sign + formatNumber(remaining))));
            spoken.add(text(R.string.body_goal_a11y, formatNumber(records.goal()), formatNumber(remaining.abs())));
        }
        label(R.id.body_date, text(R.string.body_measured, date));
        spoken.add(date);
        setContentDescription(String.join(", ", spoken));
    }

    private void status(int label, Runnable action) {
        begin(action, 0, "");
        label(R.id.body_status, text(label));
        String summary = text(R.string.body_title) + ", " + text(label);
        if (action == retry) {
            label(0, text(R.string.body_retry));
            summary += ", " + text(R.string.body_retry);
        }
        setContentDescription(summary);
    }

    private void begin(Runnable action, int id, String amount) {
        body.removeAllViews();
        LinearLayout line = new LinearLayout(getContext());
        TextView heading = Foundation.text(getContext(), R.style.FitHeading, true);
        heading.setText(R.string.body_title);
        TextView value = Foundation.text(getContext(), R.style.FitHeading, false);
        if (id != 0) value.setId(id);
        value.setText(amount);
        value.setTextColor(getContext().getColor(R.color.active));
        EntryStyle.symbols(value, 0, R.drawable.entry_next, R.color.muted);
        if (EntryStyle.largeText(getContext())) {
            line.setOrientation(VERTICAL);
            line.addView(heading);
            line.addView(value, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else {
            line.addView(heading);
            value.setGravity(Gravity.END);
            line.addView(value, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        }
        body.addView(line);
        setOnClickListener(view -> action.run());
        setFocusable(true);
    }

    private void label(int id, CharSequence caption) {
        TextView label = Foundation.text(getContext(), R.style.FitLabel, false);
        if (id != 0) label.setId(id);
        label.setText(caption);
        body.addView(label);
    }

    private String text(int id, Object... values) { return getResources().getString(id, values); }
}
