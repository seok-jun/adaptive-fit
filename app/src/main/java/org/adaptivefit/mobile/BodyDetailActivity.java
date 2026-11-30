package org.adaptivefit.mobile;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class BodyDetailActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<BodyRecords.Period, Button> buttons = new EnumMap<>(BodyRecords.Period.class);
    final BroadcastReceiver timeChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refreshIfDateChanged(); }
    };
    private ScrollView scroll;
    private LinearLayout panel;
    private BodyRecords records;
    private LocalDate requestedDay;
    private BodyRecords.Period period = BodyRecords.Period.DAYS_30;
    private boolean expanded;
    private int restoreScroll;
    private int request;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            period = BodyRecords.Period.valueOf(state.getString("period", period.name()));
            expanded = state.getBoolean("expanded");
            restoreScroll = state.getInt("scroll");
        }
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout page = column();
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        page.addView(text(R.string.body_detail, R.style.FitTitle, true));

        LinearLayout periods = new LinearLayout(this);
        periods.setBaselineAligned(false);
        Foundation.add(page, periods, R.dimen.space_medium);
        for (BodyRecords.Period choice : BodyRecords.Period.values()) {
            Button button = button(choice.label, () -> {
                period = choice;
                updatePeriods();
                if (!refreshIfDateChanged()) render();
            });
            button.setId(switch (choice) {
                case DAYS_30 -> R.id.body_30_days;
                case DAYS_90 -> R.id.body_90_days;
                case YEAR -> R.id.body_year;
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            if (choice != BodyRecords.Period.DAYS_30) params.leftMargin = Foundation.size(this, R.dimen.space_small);
            periods.addView(button, params);
            buttons.put(choice, button);
        }
        updatePeriods();
        panel = column();
        Foundation.add(page, panel, R.dimen.space_medium);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeChanged, filter);
        refresh();
    }

    @Override protected void onPause() {
        unregisterReceiver(timeChanged);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("period", period.name());
        state.putBoolean("expanded", expanded);
        state.putInt("scroll", restoreScroll != 0 ? restoreScroll : scroll.getScrollY());
    }

    @Override protected void onDestroy() {
        request++;
        worker.shutdownNow();
        super.onDestroy();
    }

    private void refresh() {
        refresh(DashboardActivity.clock.get().toLocalDate());
    }

    private boolean refreshIfDateChanged() {
        LocalDate today = DashboardActivity.clock.get().toLocalDate();
        if (today.equals(requestedDay)) return false;
        refresh(today);
        return true;
    }

    private void refresh(LocalDate today) {
        int loading = ++request;
        requestedDay = today;
        if (records == null || !today.equals(records.today())) showStatus(R.string.body_loading);
        worker.execute(() -> {
            BodyRecords value;
            try {
                value = BodyRecords.read(getApplicationContext(), today);
            } catch (RuntimeException failure) {
                publish(loading, () -> showStatus(R.string.body_error));
                return;
            }
            publish(loading, () -> showRecords(value));
        });
    }

    private void publish(int loading, Runnable update) {
        runOnUiThread(() -> {
            if (!isFinishing() && request == loading) update.run();
        });
    }

    void showRecords(BodyRecords value) {
        records = value;
        render();
        if (restoreScroll != 0) {
            int position = restoreScroll;
            panel.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                                     int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    view.removeOnLayoutChangeListener(this);
                    restoreScroll = 0;
                    scroll.scrollTo(0, position);
                }
            });
        }
    }

    private void updatePeriods() {
        buttons.forEach((choice, button) -> {
            button.setSelected(choice == period);
            Foundation.repAction(button, choice == period);
        });
    }

    private void render() {
        if (records == null) return;
        panel.removeAllViews();
        BodyRecords.Trend weight = records.weight(period);
        LinearLayout chart = chart(R.id.body_weight_chart, R.string.body_weight, R.string.body_weight_amount, weight);
        if (weight.points().isEmpty()) {
            TextView empty = text(R.string.body_empty, R.style.FitBody, false);
            empty.setId(R.id.body_status);
            Foundation.add(chart, empty, R.dimen.space_small);
        } else {
            Button toggle = button(expanded ? R.string.body_hide_measurements : R.string.body_show_measurements, () -> {
                expanded = !expanded;
                render();
                Button replacement = findViewById(R.id.body_measurements);
                if (replacement != null) replacement.requestFocus();
            });
            toggle.setId(R.id.body_measurements);
            Foundation.add(chart, toggle, R.dimen.space_small);
            if (expanded) {
                LinearLayout measurements = column();
                measurements.setId(R.id.body_measurement_list);
                for (int i = weight.points().size() - 1; i >= 0; i--) {
                    BodyRecords.Point point = weight.points().get(i);
                    TextView row = Foundation.text(this, R.style.FitBody, false);
                    row.setText(getString(R.string.body_measurement,
                            ExerciseRecordsDates.format(point.date(), records.today()),
                            getString(R.string.body_weight_amount, BodyRecords.formatNumber(point.value()))));
                    Foundation.add(measurements, row, R.dimen.space_small);
                }
                Foundation.add(chart, measurements, R.dimen.space_small);
            }
        }
        BodyRecords.Trend fat = records.fat(period);
        if (!fat.points().isEmpty()) chart(R.id.body_fat_chart, R.string.body_fat, R.string.body_percent, fat);
        BodyRecords.Trend muscle = records.muscle(period);
        if (!muscle.points().isEmpty()) chart(R.id.body_muscle_chart, R.string.body_muscle, R.string.body_weight_amount, muscle);
    }

    private LinearLayout chart(int id, int title, int unit, BodyRecords.Trend trend) {
        LinearLayout card = column();
        if (id == R.id.body_weight_chart) card.setId(R.id.body_chart_panel);
        Foundation.card(card);
        card.addView(text(title, R.style.FitHeading, true));
        BodyChart chart = new BodyChart(this, trend, records.today(), title, unit, false);
        chart.setId(id);
        Foundation.add(card, chart, R.dimen.space_small);
        Foundation.add(panel, card, R.dimen.space_medium);
        return card;
    }

    private void showStatus(int status) {
        records = null;
        panel.removeAllViews();
        TextView label = text(status, R.style.FitBody, false);
        label.setId(R.id.body_status);
        panel.addView(label);
        if (status == R.string.body_error) {
            Foundation.add(panel, button(R.string.body_retry, this::refresh), R.dimen.space_small);
        }
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private TextView text(int resource, int style, boolean heading) {
        TextView label = Foundation.text(this, style, heading);
        label.setText(resource);
        return label;
    }

    private Button button(int label, Runnable action) {
        Button button = new Button(this);
        Foundation.repAction(button, false);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinWidth(Foundation.size(this, R.dimen.body_touch));
        button.setOnClickListener(view -> action.run());
        return button;
    }
}
