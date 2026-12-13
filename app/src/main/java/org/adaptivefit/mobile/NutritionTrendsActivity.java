package org.adaptivefit.mobile;

import android.app.DatePickerDialog;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.contentcapture.ContentCaptureManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.NutritionTrends.Mean;

public final class NutritionTrendsActivity extends AppThemeActivity {
    private static final String SELECTED = "nutritionTrendsDate";
    private static final String MONTH = "nutritionTrendsMonth";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> pending;
    private int request;
    private LocalDate selected;
    private boolean month;
    private Button dateButton;
    private TextView period;
    private TextView status;
    private LinearLayout results;
    private DatePickerDialog picker;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentCaptureManager capture = getSystemService(ContentCaptureManager.class);
            if (capture != null) capture.setContentCaptureEnabled(false);
        }
        selected = state != null && state.containsKey(SELECTED)
                ? LocalDate.ofEpochDay(state.getLong(SELECTED)) : LocalDate.now();
        month = state != null && state.getBoolean(MONTH);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            scroll.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout page = column();
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        line(page, R.style.FitTitle, true, R.id.nutrition_trends_title, getString(R.string.nutrition_trends_title));

        RadioGroup modes = new RadioGroup(this);
        modes.setOrientation(RadioGroup.HORIZONTAL);
        addMode(modes, R.id.nutrition_trends_week, R.string.nutrition_trends_week);
        addMode(modes, R.id.nutrition_trends_month, R.string.nutrition_trends_month);
        modes.check(month ? R.id.nutrition_trends_month : R.id.nutrition_trends_week);
        modes.setOnCheckedChangeListener((group, checked) -> {
            month = checked == R.id.nutrition_trends_month;
            refresh();
        });
        Foundation.add(page, modes, R.dimen.space_medium);

        dateButton = new Button(this);
        dateButton.setId(R.id.nutrition_trends_date);
        Foundation.setAction(dateButton, false, R.style.FitBody, R.dimen.touch);
        Foundation.koreanLines(dateButton);
        dateButton.setOnClickListener(view -> pickDate());
        Foundation.add(page, dateButton, R.dimen.space_small);
        period = line(page, R.style.FitHeading, true, R.id.nutrition_trends_period, "");
        status = line(page, R.style.FitBody, false, R.id.nutrition_trends_status, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        results = column();
        page.addView(results);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onPause() {
        request++;
        if (pending != null) pending.cancel(true);
        if (picker != null) picker.dismiss();
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(SELECTED, selected.toEpochDay());
        state.putBoolean(MONTH, month);
    }

    private void addMode(RadioGroup group, int id, int label) {
        RadioButton button = new RadioButton(this);
        button.setId(id);
        button.setTextAppearance(R.style.FitBody);
        button.setText(label);
        button.setMinHeight(getResources().getDimensionPixelSize(R.dimen.touch));
        group.addView(button, new RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1));
    }

    private void pickDate() {
        LocalDate today = LocalDate.now();
        DatePickerDialog dialog = new DatePickerDialog(this, (view, year, month, day) -> {
            selected = LocalDate.of(year, month + 1, day);
            refresh();
        }, selected.getYear(), selected.getMonthValue() - 1, selected.getDayOfMonth());
        picker = dialog;
        dialog.setOnDismissListener(closed -> { if (picker == dialog) picker = null; });
        dialog.getDatePicker().setMaxDate(today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
        dialog.show();
    }

    private void refresh() {
        LocalDate today = LocalDate.now();
        if (selected.isAfter(today)) selected = today;
        DashboardDateRange range = NutritionTrends.period(selected, today, ZoneId.systemDefault(), month);
        int days = (int) ChronoUnit.DAYS.between(range.start(), range.end());
        dateButton.setText(getString(R.string.nutrition_trends_pick, selected.toString()));
        period.setText(getString(R.string.nutrition_trends_period, range.start().toString(),
                range.end().minusDays(1).toString(), days));
        results.removeAllViews();
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.nutrition_trends_loading);
        int reading = ++request;
        if (pending != null) pending.cancel(true);
        pending = worker.submit(() -> {
            NutritionTrends result;
            try {
                result = NutritionTrends.read(getApplicationContext(), range);
            } catch (RuntimeException failure) {
                result = null;
            }
            NutritionTrends snapshot = result;
            runOnUiThread(() -> {
                if (reading != request) return;
                if (snapshot == null) status.setText(R.string.nutrition_trends_error);
                else render(snapshot, days);
            });
        });
    }

    private void render(NutritionTrends trends, int days) {
        status.setVisibility(View.GONE);
        LinearLayout intake = card(R.string.nutrition_trends_intake);
        for (Nutrient metric : NutritionTrends.METRICS) {
            NutritionTrends.Intake row = trends.intake().get(metric);
            String name = metricName(metric);
            String unit = getString(metric == Nutrient.CALORIES ? R.string.nutrition_trends_kcal : R.string.nutrition_trends_g);
            line(intake, R.style.FitBody, false, 0, mean(name, row.average(), days, unit, false));
            line(intake, R.style.FitLabel, false, 0, getString(R.string.nutrition_trends_intake_excluded,
                    row.unlogged(), row.incomplete(), row.missing(), row.unreadable()));
        }

        LinearLayout energy = card(R.string.nutrition_trends_energy);
        String kcal = getString(R.string.nutrition_trends_kcal);
        NutritionTrends.Energy comparison = trends.energy();
        String estimated = getString(R.string.nutrition_trends_expenditure);
        line(energy, R.style.FitBody, false, 0, mean(estimated, comparison.expenditure(), days, kcal, false));
        line(energy, R.style.FitLabel, false, 0, getString(R.string.nutrition_trends_expenditure_excluded,
                comparison.unavailable(), comparison.unreadable()));
        String difference = getString(R.string.nutrition_trends_energy_diff);
        line(energy, R.style.FitBody, false, 0, mean(difference, comparison.difference(), days, kcal, true));
        int kcalDays = trends.intake().get(Nutrient.CALORIES).average().days();
        line(energy, R.style.FitLabel, false, 0, getString(R.string.nutrition_trends_energy_excluded,
                days - kcalDays, comparison.pairedUnavailable(), comparison.pairedUnreadable()));

        LinearLayout goals = card(R.string.nutrition_trends_goals);
        for (Nutrient metric : NutritionTrends.METRICS) {
            NutritionTrends.Intake row = trends.intake().get(metric);
            NutritionTrends.Goal goal = row.goal();
            String name = metricName(metric);
            String unit = getString(metric == Nutrient.CALORIES ? R.string.nutrition_trends_kcal : R.string.nutrition_trends_g);
            String goalText = goal.difference().days() == 0
                    ? mean(name, goal.difference(), days, unit, true)
                    : getString(R.string.nutrition_trends_goal_compare, name, number(goal.actual().value()),
                    number(goal.target().value()), signed(goal.difference().value()), unit, goal.difference().days(), days);
            line(goals, R.style.FitBody, false, 0, goalText);
            line(goals, R.style.FitLabel, false, 0, getString(R.string.nutrition_trends_goal_excluded,
                    days - row.average().days(), goal.noTarget(), goal.unreadable()));
        }

        LinearLayout weight = card(R.string.nutrition_trends_weight);
        NutritionTrends.Weight measured = trends.weight();
        if (measured.days() == 0) {
            line(weight, R.style.FitBody, false, 0, getString(R.string.nutrition_trends_weight_empty, days));
        } else {
            line(weight, R.style.FitBody, false, 0, getString(R.string.nutrition_trends_weight_days, measured.days(), days));
            if (measured.days() == 1) {
                line(weight, R.style.FitBody, false, 0, getString(R.string.nutrition_trends_weight_single,
                        measured.first().day().toString(), number(measured.first().kg())));
            } else {
                line(weight, R.style.FitBody, false, 0, getString(R.string.nutrition_trends_weight_span,
                        measured.first().day().toString(), number(measured.first().kg()),
                        measured.last().day().toString(), number(measured.last().kg()), signed(measured.difference())));
            }
        }
        if (measured.unreadable() > 0) {
            line(weight, R.style.FitLabel, false, 0,
                    getString(R.string.nutrition_trends_weight_failed, measured.unreadable()));
        }
        if (measured.historyUnreadable()) {
            line(weight, R.style.FitLabel, false, 0, getString(R.string.nutrition_trends_weight_history_failed));
        }
    }

    private String metricName(Nutrient metric) {
        return getString(switch (metric) {
            case CALORIES -> R.string.nutrition_trends_calories;
            case CARBOHYDRATE -> R.string.nutrition_trends_carbohydrate;
            case PROTEIN -> R.string.nutrition_trends_protein;
            case FAT -> R.string.nutrition_trends_fat;
            default -> throw new IllegalArgumentException("Unsupported nutrition trend");
        });
    }

    private String mean(String name, Mean mean, int days, String unit, boolean difference) {
        if (mean.value() == null) return getString(R.string.nutrition_trends_mean_empty, name, days);
        return getString(R.string.nutrition_trends_mean, name,
                difference ? signed(mean.value()) : number(mean.value()), unit, mean.days(), days);
    }

    private static String number(BigDecimal value) { return EnergyComparison.number(value); }

    private static String signed(BigDecimal value) {
        String sign = value.signum() < 0 ? "−" : value.signum() > 0 ? "+" : "";
        return sign + number(value.abs());
    }

    private LinearLayout card(int heading) {
        LinearLayout card = column();
        Foundation.card(card);
        line(card, R.style.FitHeading, true, 0, getString(heading));
        Foundation.add(results, card, R.dimen.space_medium);
        return card;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private TextView line(LinearLayout parent, int style, boolean heading, int id, String value) {
        TextView view = Foundation.text(this, style, heading);
        if (id != 0) view.setId(id);
        view.setText(value);
        Foundation.add(parent, view, R.dimen.space_small);
        return view;
    }
}
