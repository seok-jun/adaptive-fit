package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.List;

@SuppressLint("ViewConstructor")
final class CoachCardView extends LinearLayout {
    interface EvidenceAction {
        void open(CoachCardData.Coaching coaching);
    }

    private final Runnable settings;
    private final EvidenceAction evidenceAction;

    CoachCardView(Context context, Runnable settings, EvidenceAction evidenceAction) {
        super(context);
        this.settings = settings;
        this.evidenceAction = evidenceAction;
        Foundation.card(this);
        setId(R.id.home_coach_slot);
    }

    void show(CoachCardData data, LocalDate today) {
        removeAllViews();
        Context context = getContext();
        LinearLayout summary = new LinearLayout(context);
        summary.setTag("coach_card_summary");
        summary.setOrientation(VERTICAL);
        summary.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (Build.VERSION.SDK_INT >= 28) summary.setScreenReaderFocusable(true);
        else summary.setFocusable(true);
        addView(summary);
        label(summary, R.style.FitHeading, text(R.string.coach_card_title), "coach_card_title");
        StringBuilder spoken = new StringBuilder(text(R.string.coach_card_title));

        CoachSettings.CardConnection connection = data.connection();
        boolean connected = connection.status() == CoachSettings.CardStatus.CONNECTED;
        if (connection.vendor() != null) {
            String provider = text(connection.vendor() == CoachModels.Vendor.OPENAI
                    ? R.string.coach_card_openai : R.string.coach_card_anthropic);
            label(summary, R.style.FitBody, provider, "coach_card_provider");
            TextView model = label(summary, R.style.FitBody, connection.model(), "coach_card_model");
            GradientDrawable chip = new GradientDrawable();
            chip.setColor(context.getColor(R.color.action_secondary));
            chip.setCornerRadius(Foundation.size(context, R.dimen.radius_control));
            model.setBackground(chip);
            Foundation.pad(model, R.dimen.space_small);
            if (!connected) model.setTextColor(context.getColor(R.color.muted));
            spoken.append(' ').append(provider).append(' ').append(connection.model());
        }

        if (connected) {
            String value = connection.effort() == null ? text(R.string.coach_card_default) : connection.effort();
            String effort = text(R.string.coach_card_effort, value);
            label(summary, R.style.FitBody, effort, "coach_card_effort");
            if (connection.effort() != null) showMeter(summary, connection.efforts(), connection.effort());
            append(spoken, effort);
        }

        int status = switch (connection.status()) {
            case DISCONNECTED -> R.string.coach_card_disconnected;
            case REVOKED -> R.string.coach_card_revoked;
            case KEY_UNREADABLE -> R.string.coach_card_key_unreadable;
            case CONNECTED -> R.string.coach_card_connected;
        };
        label(summary, R.style.FitLabel, text(status), "coach_card_status");
        append(spoken, text(status));

        CoachCardData.Coaching coaching = data.latest();
        if (coaching != null) {
            String date = ExerciseRecordsDates.format(coaching.date(), today);
            String exercise = coaching.exercise() == null ? text(R.string.records_cardio) : coaching.exercise();
            String recent = text(R.string.coach_card_latest, date, exercise);
            label(summary, R.style.FitBody, recent, "coach_card_latest");
            if (!coaching.hasRefs()) {
                label(summary, R.style.FitLabel, text(R.string.coach_card_legacy), "coach_card_evidence_status");
                append(spoken, text(R.string.coach_card_legacy));
            } else {
                int count = coaching.ids().size();
                append(spoken, text(R.string.coach_card_spoken_evidence, count));
                if (count == 0) {
                    label(summary, R.style.FitLabel, text(R.string.coach_card_evidence, 0), "coach_card_evidence_status");
                } else {
                    button(text(R.string.coach_card_evidence, count), "coach_card_evidence",
                            () -> evidenceAction.open(coaching));
                }
            }
            append(spoken, recent);
        } else if (connected) {
            String history = text(data.historyUnavailable() ? R.string.coach_card_history_unavailable
                    : R.string.coach_card_no_history);
            label(summary, R.style.FitBody, history, "coach_card_history");
            append(spoken, history);
        }
        summary.setContentDescription(spoken);
        button(text(connection.status() == CoachSettings.CardStatus.DISCONNECTED
                ? R.string.coach_card_connect : R.string.coach_card_settings), "coach_card_settings", settings);
    }

    static int filledLevels(List<String> supported, String selected) {
        return selected == null ? 0 : supported.indexOf(selected) + 1;
    }

    private void showMeter(LinearLayout summary, List<String> supported, String selected) {
        Context context = getContext();
        LinearLayout meter = new LinearLayout(context);
        meter.setTag("coach_card_meter");
        meter.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        int filled = filledLevels(supported, selected);
        for (int i = 0; i < supported.size(); i++) {
            View segment = new View(context);
            segment.setTag("coach_card_level_" + supported.get(i));
            segment.setSelected(i < filled);
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(Foundation.size(context, R.dimen.coach_card_meter_corner));
            shape.setColor(context.getColor(i < filled ? R.color.active : R.color.surface));
            shape.setStroke(Foundation.size(context, R.dimen.coach_card_meter_stroke),
                    context.getColor(i < filled ? R.color.active : R.color.muted));
            segment.setBackground(shape);
            LayoutParams place = new LayoutParams(0, Foundation.size(context, R.dimen.coach_card_meter_height), 1f);
            if (i > 0) place.setMarginStart(Foundation.size(context, R.dimen.coach_card_meter_gap));
            meter.addView(segment, place);
        }
        Foundation.add(summary, meter, R.dimen.space_small);
    }

    private TextView label(LinearLayout parent, int style, String value, String tag) {
        TextView label = Foundation.text(getContext(), style, false);
        label.setText(value);
        label.setTag(tag);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        Foundation.add(parent, label, R.dimen.space_small);
        return label;
    }

    private void button(String title, String tag, Runnable action) {
        Button button = new Button(getContext());
        Foundation.repAction(button, false);
        button.setAllCaps(false);
        button.setText(title);
        button.setTag(tag);
        button.setOnClickListener(view -> action.run());
        Foundation.add(this, button, R.dimen.space_small);
    }

    private String text(int resource, Object... args) {
        return getResources().getString(resource, args);
    }

    private static void append(StringBuilder spoken, String value) {
        spoken.append(", ").append(value);
    }
}
