package org.adaptivefit.mobile;

import android.content.Context;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigDecimal;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealLog.DayCompletion;

final class EnergyComparisonView extends LinearLayout {
    private final LinearLayout values;
    private final boolean home;
    private Button meal;
    private Button trends;

    EnergyComparisonView(Context context, boolean home) {
        super(context);
        this.home = home;
        setOrientation(VERTICAL);
        if (!home) {
            Foundation.card(this);
            TextView title = Foundation.text(context, R.style.FitHeading, true);
            title.setText(R.string.energy_balance_title);
            addView(title);
        }
        values = new LinearLayout(context);
        values.setOrientation(VERTICAL);
        addView(values);
        if (home) {
            meal = new Button(context);
            meal.setId(R.id.home_energy_meal);
            meal.setText(R.string.energy_balance_meal);
            EntryStyle.link(meal, R.drawable.ic_tab_meal);
            Foundation.add(this, meal, R.dimen.space_small);

            trends = new Button(context);
            trends.setId(R.id.home_nutrition_trends);
            trends.setText(R.string.nutrition_trends_open);
            EntryStyle.link(trends, R.drawable.entry_chart);
            addView(trends, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
    }

    void loading(Runnable openMeal, Runnable openTrends) {
        meal.setOnClickListener(view -> openMeal.run());
        trends.setOnClickListener(view -> openTrends.run());
        bind(null, true);
    }

    /** The one value worth reading while the details are closed. */
    String summary(EnergyComparison comparison) {
        MealIntake intake = comparison.intake();
        if (intake == null) return text(R.string.fold_failed);
        var calories = intake.total(Nutrient.CALORIES);
        if (calories.totalFoods() == 0) return text(R.string.energy_balance_no_meal);
        if (calories.sum() == null) return text(R.string.energy_balance_intake_unknown);
        return text(R.string.energy_balance_short,
                EnergyComparison.number(MealIntake.displayed(calories.sum())));
    }

    void showError() {
        values.removeAllViews();
        line(R.id.energy_balance_estimate, text(R.string.home_card_error), R.style.FitBody);
    }

    void bind(EnergyComparison comparison, boolean today) {
        values.removeAllViews();
        if (comparison == null || comparison.expenditure() == null) {
            line(R.id.energy_balance_estimate, text(R.string.energy_loading), R.style.FitBody);
            return;
        }

        Context context = getContext();
        MealIntake intake = comparison.intake();
        if (home) showIntake(intake, today);

        var expenditure = comparison.expenditure();
        var estimate = expenditure.estimate();
        int estimateLabel = today ? R.string.energy_balance_today_estimate : R.string.energy_balance_day_estimate;
        if (estimate.unavailableReason() == null) {
            line(R.id.energy_balance_estimate, text(estimateLabel, EnergyComparison.number(estimate.roundedKcal())),
                    R.style.FitBody).setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } else {
            line(R.id.energy_balance_estimate, text(R.string.energy_balance_estimate_missing), R.style.FitBody)
                    .setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            line(0, text(EnergyExpenditureActivity.reasonMessage(estimate.unavailableReason())), R.style.FitBody);
        }

        BigDecimal difference = comparison.difference();
        if (difference != null) {
            String sign = difference.signum() < 0 ? "−" : difference.signum() > 0 ? "+" : "";
            line(R.id.energy_balance_difference,
                    text(R.string.energy_balance_difference, sign + EnergyComparison.number(difference.abs())),
                    R.style.FitHeading).setTextColor(context.getColor(R.color.active));
        }
        if (estimate.unavailableReason() == null) {
            line(R.id.energy_balance_basis, text(R.string.energy_basis, estimate.effectiveDay().toString(),
                    estimate.weightMeasuredDay().toString(), BodyRecords.formatNumber(estimate.currentHeightCm())),
                    R.style.FitLabel);
        }
        line(R.id.energy_balance_workout, EnergyExpenditureActivity.workoutMessage(context, expenditure.workout()),
                R.style.FitLabel);
        line(0, text(R.string.energy_workout_explanation), R.style.FitLabel);
    }

    private void showIntake(MealIntake intake, boolean today) {
        if (intake == null) {
            line(R.id.energy_balance_intake, text(R.string.meal_load_failed), R.style.FitBody);
            return;
        }
        var calories = intake.total(Nutrient.CALORIES);
        if (calories.totalFoods() == 0) {
            line(R.id.energy_balance_intake, text(R.string.meal_day_unrecorded), R.style.FitBody);
            return;
        }
        boolean complete = intake.completion() == DayCompletion.COMPLETE;
        int label = complete ? R.string.energy_balance_complete_intake
                : today ? R.string.energy_balance_today_intake : R.string.energy_balance_logged_intake;
        String value = calories.sum() == null ? text(R.string.energy_balance_intake_unknown)
                : text(R.string.energy_balance_kcal, EnergyComparison.number(MealIntake.displayed(calories.sum())));
        String intakeText = text(label, value);
        if (calories.partial()) intakeText = text(R.string.meal_day_partial, intakeText);
        line(R.id.energy_balance_intake, intakeText, R.style.FitBody)
                .setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        if (!complete) line(0, text(R.string.meal_day_in_progress), R.style.FitLabel);
    }

    private TextView line(int id, String value, int style) {
        TextView view = Foundation.text(getContext(), style, false);
        if (id != 0) view.setId(id);
        view.setText(value);
        Foundation.add(values, view, R.dimen.space_small);
        return view;
    }

    private String text(int resource, Object... args) {
        return getResources().getString(resource, args);
    }
}
