package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.NumberFormat;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;

import org.adaptivefit.mobile.AbilityEntry.Metric;

public final class AbilityActivity extends AppThemeActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final EnumSet<Metric> expanded = EnumSet.noneOf(Metric.class);
    private ScrollView scroll;
    private LinearLayout page;
    private EditText first;
    private EditText second;
    private TextView error;
    private boolean cardio;
    private String exercise;
    private Metric editing;
    private String firstDraft = "";
    private String secondDraft = "";
    private int errorMessage;
    private String requestKey;
    private String submittedFirst;
    private String submittedSecond;
    private FutureTask<Void> pendingSave;
    private boolean loading = true;
    private AbilityStore.History history;
    private AbilityCatalog.Snapshot catalog;
    private DashboardDateRange requestedWeek;
    private DashboardDateRange catalogWeek;
    private TextView estimateLabel;
    private Clock clock = Clock.systemUTC();
    private LocalDate today;
    private boolean destroyed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) restore(state);
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof FutureTask<?>) {
            @SuppressWarnings("unchecked")
            FutureTask<Void> save = (FutureTask<Void>) retained;
            pendingSave = save;
        }
        int y = state == null ? 0 : state.getInt("scroll");
        ZoneId zone = ZoneId.systemDefault();
        LocalDate date = LocalDate.now(clock.withZone(zone));
        today = date;
        DashboardDateRange week = DashboardDateRange.week(date, zone);
        requestedWeek = week;
        render(y);
        TopLevelTabs.registerBack(this, this::back);
        Context context = getApplicationContext();
        worker.execute(() -> {
            AbilityCatalog.Snapshot options = AbilityCatalog.read(context, date, zone);
            AbilityStore.History entries = readHistory(context);
            runOnUiThread(() -> {
                if (destroyed) return;
                catalog = options;
                catalogWeek = week;
                history = entries;
                loading = false;
                render(y);
            });
        });
        if (pendingSave != null) observeSave(context, pendingSave);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    @Override protected void onResume() {
        super.onResume();
        refreshEstimateWeek();
    }

    private void refreshEstimateWeek() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate date = LocalDate.now(clock.withZone(zone));
        today = date;
        DashboardDateRange week = DashboardDateRange.week(date, zone);
        if (week.equals(requestedWeek)) return;
        requestedWeek = week;
        updateEstimate();
        Context context = getApplicationContext();
        worker.execute(() -> {
            AbilityCatalog.Snapshot options = AbilityCatalog.read(context, date, zone);
            runOnUiThread(() -> {
                if (destroyed || requestedWeek != week) return;
                catalog = options;
                catalogWeek = week;
                updateEstimate();
            });
        });
    }

    private void restore(Bundle state) {
        cardio = state.getBoolean("cardio");
        exercise = state.getString("exercise");
        String metric = state.getString("editing");
        if (metric != null) editing = Metric.fromKey(metric);
        firstDraft = state.getString("first", "");
        secondDraft = state.getString("second", "");
        errorMessage = state.getInt("error");
        requestKey = state.getString("request");
        submittedFirst = state.getString("submittedFirst");
        submittedSecond = state.getString("submittedSecond");
        int opened = state.getInt("expanded");
        for (Metric item : Metric.values()) {
            if ((opened & (1 << item.ordinal())) != 0) expanded.add(item);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        captureDraft();
        state.putBoolean("cardio", cardio);
        state.putString("exercise", exercise);
        if (editing != null) state.putString("editing", editing.key);
        state.putString("first", firstDraft);
        state.putString("second", secondDraft);
        state.putInt("error", errorMessage);
        state.putString("request", requestKey);
        state.putString("submittedFirst", submittedFirst);
        state.putString("submittedSecond", submittedSecond);
        state.putInt("scroll", scroll.getScrollY());
        int opened = 0;
        for (Metric item : expanded) opened |= 1 << item.ordinal();
        state.putInt("expanded", opened);
    }

    @SuppressWarnings("deprecation")
    @Override public Object onRetainNonConfigurationInstance() {
        return pendingSave;
    }

    @Override protected void onDestroy() {
        destroyed = true;
        worker.shutdown();
        super.onDestroy();
    }

    @SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() {
        back();
    }

    private void back() {
        if (pendingSave != null) return;
        if (editing != null) {
            closeEditor();
            render(0);
        } else if (!cardio && exercise != null) {
            chooseExercise(null);
        } else {
            finish();
        }
    }

    @SuppressWarnings("deprecation")
    private void render(int y) {
        first = null;
        second = null;
        error = null;
        estimateLabel = null;
        scroll = new ScrollView(this);
        scroll.setTag("ability_scroll");
        scroll.setFillViewport(true);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        page = column();
        page.setFocusableInTouchMode(true);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        heading(page, getString(R.string.my_ability), "ability_title", R.style.FitTitle);
        if (loading) {
            text(page, getString(R.string.ability_loading), "ability_loading", R.style.FitBody);
        } else if (editing != null) {
            editor();
        } else {
            categories();
            if (cardio || exercise != null) detail();
            else exerciseList();
        }
        setContentView(scroll);
        View back = findViewById(R.id.screen_back);
        back.setTag("ability_back");
        back.setContentDescription(getString(editing != null ? R.string.ability_cancel
                : !cardio && exercise != null ? R.string.ability_choose_back : R.string.ability_back));
        Foundation.applySystemBars(getWindow(), scroll, true);
        ScrollView screen = scroll;
        if (y > 0) screen.post(() -> screen.scrollTo(0, y));
    }

    private void categories() {
        LinearLayout tabs = new LinearLayout(this);
        Foundation.add(page, tabs, R.dimen.space_medium);
        Button weights = action(getString(R.string.ability_weights), "ability_weights", !cardio,
                () -> chooseCategory(false));
        Button aerobic = action(getString(R.string.ability_cardio), "ability_cardio", cardio,
                () -> chooseCategory(true));
        EntryStyle.choice(weights, !cardio);
        EntryStyle.choice(aerobic, cardio);
        linkAccessibilityOrder(weights, aerobic);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1);
        left.setMarginEnd(Foundation.size(this, R.dimen.space_small));
        tabs.addView(weights, left);
        tabs.addView(aerobic, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void chooseCategory(boolean chooseCardio) {
        if (chooseCardio == cardio) return;
        cardio = chooseCardio;
        exercise = null;
        expanded.clear();
        render(0);
    }

    private void chooseExercise(String name) {
        exercise = name;
        expanded.clear();
        render(0);
    }

    private void exerciseList() {
        LinearLayout list = card(page, "ability_exercises");
        heading(list, getString(R.string.ability_choose), "ability_choose", R.style.FitHeading);
        if (catalog.catalogFailed()) {
            text(list, getString(R.string.ability_catalog_failed), "ability_catalog_failed", R.style.FitLabel);
        }
        for (String name : catalog.weights()) {
            Button item = action(name, "ability_exercise:" + name, false, () -> chooseExercise(name));
            EntryStyle.link(item, 0);
            list.addView(item, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private String subject() {
        return cardio ? AbilityCatalog.COMMON_CARDIO : exercise;
    }

    private String subjectLabel() {
        return cardio ? getString(R.string.ability_cardio) : exercise;
    }

    private void detail() {
        heading(page, subjectLabel(), "ability_subject", R.style.FitHeading);
        if (history == null) {
            text(page, getString(R.string.ability_read_failed), "ability_read_failed", R.style.FitBody);
            button(page, getString(R.string.ability_retry), "ability_retry", false, this::reloadHistory);
        } else if (cardio) {
            metric(Metric.TIME);
            metric(Metric.DISTANCE);
        } else {
            metric(Metric.WORKING);
            metric(Metric.MAXIMUM);
        }
        estimate();
    }

    private void reloadHistory() {
        Context context = getApplicationContext();
        worker.execute(() -> {
            AbilityStore.History entries = readHistory(context);
            runOnUiThread(() -> {
                if (destroyed) return;
                history = entries;
                render(0);
            });
        });
    }

    private void metric(Metric metric) {
        LinearLayout section = card(page, "ability_card:" + metric.key);
        heading(section, getString(title(metric)), "ability_metric:" + metric.key, R.style.FitHeading);
        List<AbilityEntry> records = history.entries(metric, subject());
        AbilityEntry latest = records.isEmpty() ? null : records.get(0);
        if (latest == null) {
            text(section, getString(R.string.ability_empty), "ability_empty:" + metric.key, R.style.FitBody);
        } else {
            text(section, amount(latest), "ability_latest:" + metric.key, R.style.FitHeading);
            text(section, date(latest), "ability_date:" + metric.key, R.style.FitLabel);
        }
        Button edit = button(section, getString(latest == null ? R.string.ability_add : R.string.ability_edit),
                "ability_edit:" + metric.key, false, () -> openEditor(metric, latest));
        EntryStyle.quiet(edit);
        edit.setContentDescription(getString(latest == null ? R.string.ability_add_named
                : R.string.ability_edit_named, getString(title(metric))));
        if (records.size() < 2) return;
        boolean visible = expanded.contains(metric);
        Button toggle = button(section, getString(visible ? R.string.ability_hide_history : R.string.ability_show_history),
                "ability_history:" + metric.key, false, () -> {
                    if (!expanded.remove(metric)) expanded.add(metric);
                    render(scroll.getScrollY());
                });
        EntryStyle.quiet(toggle);
        toggle.setContentDescription(getString(visible ? R.string.ability_hide_history_named
                : R.string.ability_show_history_named, getString(title(metric))));
        linkAccessibilityOrder(edit, toggle);
        if (visible) {
            for (int i = 1; i < records.size(); i++) {
                AbilityEntry earlier = records.get(i);
                String tag = "ability_previous:" + metric.key + ":" + i;
                text(section, amount(earlier), tag, R.style.FitBody);
                text(section, date(earlier), tag + ":date", R.style.FitLabel);
            }
        }
    }

    private void estimate() {
        LinearLayout section = card(page, "ability_estimates");
        heading(section, getString(R.string.ability_estimates), "ability_estimate_heading", R.style.FitHeading);
        estimateLabel = text(section, "", "ability_estimate", R.style.FitBody);
        updateEstimate();
    }

    private void updateEstimate() {
        if (estimateLabel == null) return;
        if (!requestedWeek.equals(catalogWeek)) {
            estimateLabel.setText(R.string.ability_loading);
            return;
        }
        Number estimate = cardio ? catalog.cardioAverage() : catalog.weightEstimate(exercise);
        String label;
        if (catalog.records() == null) {
            label = getString(R.string.ability_estimate_failed);
        } else if (estimate == null) {
            label = getString(R.string.ability_no_estimate);
        } else {
            NumberFormat number = NumberFormat.getNumberInstance(getResources().getConfiguration().getLocales().get(0));
            number.setMaximumFractionDigits(2);
            label = getString(cardio ? R.string.ability_cardio_average : R.string.ability_estimated_max,
                    number.format(estimate));
        }
        estimateLabel.setText(label);
    }

    private void openEditor(Metric metric, AbilityEntry latest) {
        editing = metric;
        firstDraft = latest == null ? "" : latest.value();
        secondDraft = latest == null || latest.repetitions() == null ? "" : latest.repetitions().toString();
        render(0);
    }

    private void editor() {
        LinearLayout section = card(page, "ability_editor");
        heading(section, subjectLabel(), "ability_subject", R.style.FitHeading);
        heading(section, getString(title(editing)), "ability_editor_title", R.style.FitHeading);
        int field = switch (editing) {
            case WORKING, MAXIMUM -> R.string.ability_input_kg;
            case TIME -> R.string.ability_input_min;
            case DISTANCE -> R.string.ability_input_km;
        };
        first = field(section, field, "ability_first", firstDraft, editing != Metric.TIME);
        if (editing == Metric.WORKING) {
            second = field(section, R.string.ability_input_reps, "ability_second", secondDraft, false);
        }
        error = text(section, "", "ability_error", R.style.FitBody);
        error.setTextColor(getColor(R.color.error));
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        showError(errorMessage);
        updateEditorControls(section);
    }

    private void updateEditorControls(LinearLayout section) {
        boolean saving = pendingSave != null;
        first.setEnabled(!saving);
        if (second != null) second.setEnabled(!saving);
        button(section, getString(saving ? R.string.ability_saving : R.string.ability_save),
                "ability_save", true, this::save).setEnabled(!saving);
        Button cancel = button(section, getString(R.string.ability_cancel), "ability_cancel", false, this::back);
        EntryStyle.quiet(cancel);
        cancel.setEnabled(!saving);
    }

    private EditText field(LinearLayout section, int labelId, String tag, String value, boolean decimal) {
        TextView label = text(section, getString(labelId), tag + "_label", R.style.FitBody);
        EditText field = new EditText(this);
        field.setTag(tag);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setRawInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        field.setTextAppearance(R.style.FitBody);
        field.setText(value);
        field.setMinHeight(Foundation.size(this, R.dimen.touch));
        field.setMinWidth(Foundation.size(this, R.dimen.touch));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, inputSurface(R.color.active));
        background.addState(new int[]{}, inputSurface(R.color.muted));
        field.setBackgroundTintList(null);
        field.setBackground(background);
        Foundation.pad(field, R.dimen.space_small);
        Foundation.add(section, field, R.dimen.space_small);
        return field;
    }

    private GradientDrawable inputSurface(int outline) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(getColor(R.color.surface));
        background.setCornerRadius(Foundation.size(this, R.dimen.radius_control));
        background.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)), getColor(outline));
        return background;
    }

    private void showError(int message) {
        errorMessage = message;
        error.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        if (message != 0) error.setText(message);
    }

    private void captureDraft() {
        if (first != null) firstDraft = first.getText().toString();
        if (second != null) secondDraft = second.getText().toString();
    }

    private void save() {
        if (pendingSave != null) return;
        captureDraft();
        AbilityEntry entry;
        try {
            entry = AbilityEntry.parse(editing, subject(), firstDraft, secondDraft,
                    LocalDate.now(clock.withZone(ZoneId.systemDefault())));
        } catch (AbilityEntry.InvalidInput invalid) {
            showError(switch (invalid.problem) {
                case WEIGHT -> R.string.ability_invalid_kg;
                case REPETITIONS -> R.string.ability_invalid_reps;
                case TIME -> R.string.ability_invalid_min;
                case DISTANCE -> R.string.ability_invalid_km;
            });
            return;
        }
        if (requestKey == null || !firstDraft.equals(submittedFirst) || !secondDraft.equals(submittedSecond)) {
            requestKey = UUID.randomUUID().toString();
            submittedFirst = firstDraft;
            submittedSecond = secondDraft;
        }
        String request = requestKey;
        Context context = getApplicationContext();
        pendingSave = new FutureTask<>(() -> {
            AbilityStore.append(context, entry, request);
            return null;
        });
        errorMessage = 0;
        hideKeyboard();
        worker.execute(pendingSave);
        observeSave(context, pendingSave);
        render(scroll.getScrollY());
    }

    private void observeSave(Context context, FutureTask<Void> save) {
        worker.execute(() -> {
            try {
                save.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                runOnUiThread(() -> finishSave(false, null));
                return;
            } catch (ExecutionException failure) {
                runOnUiThread(() -> finishSave(false, null));
                return;
            }
            AbilityStore.History entries = readHistory(context);
            runOnUiThread(() -> finishSave(true, entries));
        });
    }

    private void finishSave(boolean saved, AbilityStore.History entries) {
        if (destroyed) return;
        pendingSave = null;
        if (saved) {
            history = entries;
            refreshEstimateWeek();
            closeEditor();
        } else {
            errorMessage = R.string.ability_save_failed;
        }
        render(0);
    }

    private static AbilityStore.History readHistory(Context context) {
        try {
            return AbilityStore.read(context);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private void closeEditor() {
        hideKeyboard();
        editing = null;
        firstDraft = "";
        secondDraft = "";
        requestKey = null;
        submittedFirst = null;
        submittedSecond = null;
        errorMessage = 0;
    }

    private void hideKeyboard() {
        if (first != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(first.getWindowToken(), 0);
        }
    }

    private String amount(AbilityEntry entry) {
        return switch (entry.metric()) {
            case WORKING -> getString(R.string.ability_working_amount, entry.value(), entry.repetitions());
            case MAXIMUM -> getString(R.string.ability_max_amount, entry.value());
            case TIME -> getString(R.string.ability_min_amount, entry.value());
            case DISTANCE -> getString(R.string.ability_km_amount, entry.value());
        };
    }

    private String date(AbilityEntry entry) {
        return getString(R.string.ability_date, ExerciseRecordsDates.format(entry.date(), today));
    }

    private static int title(Metric metric) {
        return switch (metric) {
            case WORKING -> R.string.ability_working;
            case MAXIMUM -> R.string.ability_maximum;
            case TIME -> R.string.ability_time;
            case DISTANCE -> R.string.ability_distance;
        };
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout card(LinearLayout parent, String tag) {
        LinearLayout section = column();
        section.setTag(tag);
        Foundation.card(section);
        Foundation.add(parent, section, R.dimen.space_medium);
        return section;
    }

    private TextView text(LinearLayout parent, String value, String tag, int style) {
        return label(parent, value, tag, style, false);
    }

    private void heading(LinearLayout parent, String value, String tag, int style) {
        label(parent, value, tag, style, true);
    }

    private TextView label(LinearLayout parent, String value, String tag, int style, boolean heading) {
        TextView label = Foundation.text(this, style, heading);
        label.setText(value);
        label.setTag(tag);
        Foundation.add(parent, label, R.dimen.space_small);
        return label;
    }

    private Button button(LinearLayout parent, String label, String tag, boolean active, Runnable click) {
        Button button = action(label, tag, active, click);
        Foundation.add(parent, button, R.dimen.space_small);
        return button;
    }

    private static void linkAccessibilityOrder(View first, View second) {
        first.setId(View.generateViewId());
        second.setAccessibilityTraversalAfter(first.getId());
    }

    private Button action(String label, String tag, boolean active, Runnable click) {
        Button button = new Button(this);
        Foundation.repAction(button, active);
        button.setTextAppearance(R.style.FitBody);
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{getColor(R.color.inactive), getColor(active ? R.color.on_active : R.color.ink)}));
        button.setAllCaps(false);
        button.setText(label);
        button.setTag(tag);
        button.setSelected(active && ("ability_weights".equals(tag) || "ability_cardio".equals(tag)));
        button.setOnClickListener(view -> click.run());
        return button;
    }
}
