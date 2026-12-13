package org.adaptivefit.mobile;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A stable section on the exercise screen. Updating it leaves the actual-input draft in place. */
final class DefaultCoachView extends LinearLayout {
    private final boolean cardio;
    private final TextView target, feedback;
    private final Button settings;

    DefaultCoachView(Context context, boolean cardio) {
        super(context);
        this.cardio = cardio;
        setOrientation(VERTICAL);
        target = Foundation.text(context, R.style.FitHeading, true);
        target.setTag("default_target");
        target.setVisibility(GONE);
        Foundation.add(this, target, R.dimen.space_small);
        feedback = Foundation.text(context, R.style.FitBody, false);
        feedback.setTag("default_feedback");
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(this, feedback, R.dimen.space_small);
        settings = new Button(context);
        settings.setTag("default_coach_settings");
        settings.setText(R.string.coach_settings_open);
        settings.setOnClickListener(v -> context.startActivity(new Intent(context, CoachSettingsActivity.class)));
        settings.setVisibility(GONE);
        Foundation.add(this, settings, R.dimen.space_small);
    }

    static int failure(DailyCoach.Failure.Kind kind, int fallback) {
        if (kind == null) return fallback;
        return switch (kind) {
            case AUTH -> R.string.coach_error_auth;
            case RATE_LIMIT -> R.string.coach_error_rate;
            case OFFLINE -> R.string.coach_error_offline;
            case TIMEOUT -> R.string.coach_error_timeout;
            case MODEL -> R.string.coach_error_model;
            case SERVER -> R.string.coach_error_server;
            case INVALID -> R.string.coach_error_invalid;
            case TRUNCATED -> R.string.coach_error_truncated;
            case REFUSED -> R.string.coach_error_refused;
            case CHANGED -> R.string.coach_error_changed;
        };
    }

    // An automatic attempt cannot be retried today. A new question is a separate request.
    static int automaticFailure(DailyCoach.Failure.Kind kind) {
        if (kind == null) return R.string.default_coach_failed;
        return switch (kind) {
            case AUTH, MODEL -> failure(kind, R.string.default_coach_failed);
            case RATE_LIMIT -> R.string.default_coach_rate;
            case OFFLINE -> R.string.default_coach_offline;
            case TIMEOUT -> R.string.default_coach_timeout;
            case SERVER -> R.string.default_coach_server;
            case INVALID -> R.string.default_coach_invalid;
            case TRUNCATED -> R.string.default_coach_truncated;
            case REFUSED -> R.string.default_coach_refused;
            case CHANGED -> R.string.default_coach_changed;
        };
    }

    /** Problems the user can only fix in the connection settings. */
    static boolean needsSettings(DailyCoach.Failure.Kind kind) {
        return kind == DailyCoach.Failure.Kind.AUTH || kind == DailyCoach.Failure.Kind.MODEL;
    }

    void show(DefaultCoach.State state) {
        DailyCoach.Target plan = state.target();
        if (plan != null) {
            target.setText(cardio ? getContext().getString(R.string.daily_minutes_target, plan.minutes())
                    : getContext().getString(R.string.daily_lift_target, plan.sets(), plan.kg().toPlainString(), plan.reps()));
        }
        target.setVisibility(plan == null ? GONE : VISIBLE);
        if (state.feedback() != null) {
            StringBuilder text = new StringBuilder(state.feedback());
            if (!state.citations().isEmpty()) {
                text.append("\n").append(getResources().getString(R.string.daily_coach_citations));
                for (String citation : state.citations()) {
                    text.append("\n").append(FeedbackText.evidence(citation, java.time.ZoneId.systemDefault()));
                }
            }
            feedback.setText(text);
        } else {
            int message = switch (state.status()) {
                case READY -> 0;
                case LOADING -> R.string.default_coach_requesting;
                case NO_PROVIDER -> R.string.default_coach_disconnected;
                case NO_GOAL -> CoachSettings.generation(getContext()) == null
                        ? R.string.default_coach_optional : R.string.daily_coach_need_goal;
                case NO_RECORDS -> cardio ? R.string.daily_coach_no_cardio : R.string.daily_coach_no_weight;
                case ATTEMPTED -> R.string.default_coach_attempted;
                case FAILED -> automaticFailure(state.failure());
            };
            feedback.setText(message == 0 ? "" : getResources().getString(message));
        }
        feedback.setVisibility(feedback.length() == 0 ? GONE : VISIBLE);
        settings.setVisibility(!cardio || state.status() == DefaultCoach.Status.NO_PROVIDER || needsSettings(state.failure())
                ? VISIBLE : GONE);
    }
}
