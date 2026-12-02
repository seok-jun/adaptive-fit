package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Edits a local draft without receiving authentication material. */
public final class CoachModelSettingsActivity extends Activity {
    private final ExecutorService storage = Executors.newSingleThreadExecutor();
    private final CoachSettings.ModelSession session = new CoachSettings.ModelSession();
    private ScrollView scroll;
    private LinearLayout page;
    private CoachSettings.ModelSettings settings;
    private CoachSettings.ModelOption option;
    private AlertDialog modelPicker;
    private CoachModels.Vendor vendor;
    private String effort;
    private int modelIndex = -1;
    private boolean effortSelected;
    private boolean confirmed;
    private SaveOperation saveOperation;
    private boolean resumed;
    private int reading;
    private boolean readingSettings;
    private int message;
    private Bundle restoration;
    private CoachSettings.ModelSelection restoringSelection;
    private CoachSettings.ModelRefresh refresh;

    private record Retained(CoachSettings.ModelSelection selection, SaveOperation save) {}

    /** Both result delivery and observer changes happen on the main thread. */
    private static final class SaveOperation {
        private CoachSettings.ModelSave result;
        private Consumer<CoachSettings.ModelSave> observer;

        void observe(Consumer<CoachSettings.ModelSave> observer) {
            this.observer = observer;
            deliver();
        }

        void complete(CoachSettings.ModelSave result) {
            this.result = result;
            deliver();
        }

        private void deliver() {
            if (result == null || observer == null) return;
            Consumer<CoachSettings.ModelSave> recipient = observer;
            observer = null;
            recipient.accept(result);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        restoration = state == null ? null : state.getBundle("draft");
        if (getLastNonConfigurationInstance() instanceof Retained retained) {
            restoringSelection = retained.selection();
            saveOperation = retained.save();
        }
        scroll = new ScrollView(this);
        scroll.setId(R.id.model_switch_scroll);
        scroll.setSaveEnabled(false);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (saveOperation == null) read();
        else saveOperation.observe(this::onSaveFinished);
    }

    @Override protected void onPause() {
        resumed = false;
        dismissModelPicker();
        ++reading;
        cancelRefresh();
        confirmed = false;
        if (saveOperation == null) session.select(null);
        else saveOperation.observe(null);
        super.onPause();
    }

    @Override protected void onDestroy() {
        storage.shutdown();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        Bundle draft = restoration == null ? new Bundle() : new Bundle(restoration);
        state.putBundle("draft", draft);
        if (restoration != null) return;
        draft.putInt("position", scroll.getScrollY());
        if (vendor != null) draft.putString("vendor", vendor.name());
        if (option == null || option.selection().generation() == null) return;
        draft.putInt("number", option.number());
        draft.putString("active", option.selection().activeGeneration());
        draft.putString("target", option.selection().generation());
        draft.putString("catalog", option.catalogRevision());
        draft.putInt("model", modelIndex);
        draft.putString("effort", effort);
        draft.putBoolean("effortSelected", effortSelected);
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return new Retained(option == null ? restoringSelection : option.selection(), saveOperation);
    }

    private void read() {
        int id = ++reading;
        readingSettings = true;
        render();
        storage.execute(() -> {
            CoachSettings.ModelSettings fresh = CoachSettings.readModelSettings(getApplicationContext());
            runOnUiThread(() -> {
                if (!resumed || id != reading) return;
                bind(fresh);
            });
        });
    }

    private void bind(CoachSettings.ModelSettings fresh) {
        dismissModelPicker();
        settings = fresh;
        int status = message;
        CoachSettings.ModelOption selected = null;
        CoachSettings.ModelOption current = null;
        for (CoachSettings.ModelOption candidate : fresh.options()) {
            if (candidate.active()) current = candidate;
            if (option != null && option.selection().same(candidate.selection())) selected = candidate;
        }
        if (restoration != null) {
            restore(current);
        } else if (selected != null) {
            if (!Objects.equals(selected.catalogRevision(), option.catalogRevision())) setModelDefaults(selected);
            option = selected;
        } else if (option != null || vendor == null || options(vendor).isEmpty()) {
            vendor = current == null ? null : current.vendor();
            setOption(current);
        }
        session.select(option == null ? null : option.selection());
        readingSettings = false;
        message = status;
        render();
    }

    private void restore(CoachSettings.ModelOption current) {
        Bundle saved = restoration;
        restoration = null;
        vendor = current == null ? null : current.vendor();
        CoachSettings.ModelOption restored = current;
        CoachSettings.ModelSelection retained = restoringSelection;
        restoringSelection = null;
        String savedVendor = saved.getString("vendor");
        String target = saved.getString("target");
        boolean matched = false;
        for (CoachSettings.ModelOption candidate : settings.options()) {
            if (!candidate.vendor().name().equals(savedVendor)) continue;
            if (target == null) {
                vendor = candidate.vendor();
                restored = null;
                break;
            }
            if (candidate.number() == saved.getInt("number")
                    && target.equals(candidate.selection().generation())
                    && Objects.equals(candidate.selection().activeGeneration(), saved.getString("active"))
                    && (retained == null || retained.same(candidate.selection()))) {
                restored = candidate;
                matched = true;
                vendor = candidate.vendor();
                break;
            }
        }
        setOption(restored);
        if (matched && Objects.equals(restored.catalogRevision(), saved.getString("catalog"))) {
            int index = saved.getInt("model", -1);
            if (index >= -1 && index < restored.choices().size()
                    && (index >= 0 || restored.savedIndex() == -1)) {
                modelIndex = index;
                String priorEffort = saved.getString("effort");
                effortSelected = saved.getBoolean("effortSelected")
                        && (priorEffort == null || efforts().contains(priorEffort));
                effort = effortSelected ? priorEffort : null;
            }
        }
        int position = saved.getInt("position");
        scroll.post(() -> scroll.scrollTo(0, position));
    }

    private List<CoachSettings.ModelOption> options(CoachModels.Vendor forVendor) {
        List<CoachSettings.ModelOption> found = new ArrayList<>();
        for (CoachSettings.ModelOption candidate : settings.options()) {
            if (candidate.vendor() == forVendor) found.add(candidate);
        }
        return found;
    }

    private void selectVendor(CoachModels.Vendor selected) {
        if (vendor == selected || saveOperation != null) return;
        vendor = selected;
        List<CoachSettings.ModelOption> choices = options(vendor);
        setOption(choices.size() == 1 ? choices.get(0) : null);
        render();
    }

    private void selectKey(CoachSettings.ModelOption selected) {
        if (selected == option || saveOperation != null) return;
        setOption(selected);
        render();
    }

    private void setOption(CoachSettings.ModelOption selected) {
        cancelRefresh();
        option = selected;
        confirmed = false;
        message = 0;
        session.select(selected == null ? null : selected.selection());
        setModelDefaults(selected);
    }

    private void setModelDefaults(CoachSettings.ModelOption selected) {
        modelIndex = selected == null ? -1 : selected.savedIndex();
        effortSelected = selected != null && selected.savedEffortValid();
        effort = effortSelected ? selected.effort() : null;
    }

    private List<String> efforts() {
        return modelIndex == -1 ? option.efforts() : option.choices().get(modelIndex).efforts();
    }

    private String currentModel() {
        return modelIndex == -1 ? option.model() : option.choices().get(modelIndex).title();
    }

    private boolean canEdit() {
        return !readingSettings && option != null && (option.active() || confirmed);
    }

    private void confirm(boolean checked) {
        if (checked && CoachSettings.confirmModelSelection(this, session, option.selection())) {
            confirmed = true;
        } else {
            session.select(null);
            session.select(option.selection());
            confirmed = false;
            cancelRefresh();
            if (checked) {
                message = R.string.model_switch_changed;
                read();
                return;
            }
        }
        render();
    }

    private void chooseModel() {
        if (!canChooseModel() || modelPicker != null) return;
        CoachSettings.ModelOption displayed = option;
        String[] names = displayed.choices().stream().map(CoachSettings.ModelChoice::title).toArray(String[]::new);
        ArrayAdapter<String> rows = new ArrayAdapter<>(this, android.R.layout.simple_list_item_single_choice, names) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                CheckedTextView row = (CheckedTextView) super.getView(position, recycled, parent);
                row.setSingleLine(false);
                row.setEllipsize(null);
                row.setMinHeight(Foundation.size(CoachModelSettingsActivity.this, R.dimen.touch));
                row.setCheckMarkTintList(ColorStateList.valueOf(getColor(R.color.ink)));
                return row;
            }
        };
        modelPicker = new AlertDialog.Builder(this).setTitle(R.string.coach_settings_model)
                .setSingleChoiceItems(rows, modelIndex, (dialog, index) -> {
                    if (dialog != modelPicker || !modelPicker.isShowing()) return;
                    dismissModelPicker();
                    // The displayed option owns the slot, catalog revision, and immutable row mapping.
                    if (displayed != option || !canChooseModel()
                            || index < 0 || index >= displayed.choices().size()) return;
                    if (index != modelIndex) {
                        modelIndex = index;
                        effort = null;
                        effortSelected = false;
                        message = 0;
                    }
                    render();
                }).setNegativeButton(android.R.string.cancel, null).create();
        modelPicker.setOnDismissListener(dialog -> {
            if (dialog == modelPicker) modelPicker = null;
        });
        modelPicker.show();
    }

    private boolean canChooseModel() {
        return resumed && canEdit() && saveOperation == null && refresh == null && !option.choices().isEmpty();
    }

    private void dismissModelPicker() {
        AlertDialog picker = modelPicker;
        modelPicker = null;
        if (picker != null) picker.dismiss();
    }

    private void refreshModels() {
        if (refresh != null || saveOperation != null || !canEdit()) return;
        CoachSettings.ModelRefresh work = CoachSettings.beginModelRefresh(session, option.selection());
        if (work == null) return;
        refresh = work;
        message = R.string.model_switch_refreshing;
        render();
        new Thread(() -> {
            int result;
            try {
                CoachSettings.refreshModels(getApplicationContext(), work);
                result = R.string.model_switch_updated;
            } catch (DailyCoach.Failure failure) {
                result = switch (failure.kind) {
                    case CHANGED -> R.string.model_switch_changed;
                    case INVALID -> R.string.model_switch_refresh_failed;
                    default -> DefaultCoachView.failure(failure.kind, R.string.model_switch_refresh_failed);
                };
            }
            int status = result;
            CoachSettings.ModelSettings fresh = CoachSettings.readModelSettings(getApplicationContext());
            runOnUiThread(() -> {
                if (refresh != work) return;
                boolean latest = work.current();
                CoachSettings.endModelRefresh(work);
                refresh = null;
                if (!resumed) return;
                message = latest ? status : R.string.model_switch_changed;
                if (latest) bind(fresh);
                else read();
            });
        }, "coach-model-list").start();
    }

    private void cancelRefresh() {
        if (refresh == null) return;
        session.cancelRefresh();
        refresh = null;
        if (message == R.string.model_switch_refreshing) message = 0;
    }

    private void save() {
        if (!saveEnabled()) return;
        CoachSettings.ModelOption selected = option;
        int index = modelIndex;
        String level = effort;
        var app = getApplicationContext();
        CoachSettings.ModelSession authorizedSession = session;
        Handler main = new Handler(Looper.getMainLooper());
        SaveOperation work = new SaveOperation();
        saveOperation = work;
        work.observe(this::onSaveFinished);
        message = 0;
        render();
        storage.execute(() -> {
            CoachSettings.ModelSave result = CoachSettings.saveModelSettings(app, authorizedSession,
                    selected.selection(), selected.catalogRevision(), index, level);
            main.post(() -> work.complete(result));
        });
    }

    private void onSaveFinished(CoachSettings.ModelSave result) {
        saveOperation = null;
        if (isFinishing()) return;
        if (result == CoachSettings.ModelSave.SAVED) {
            finish();
            return;
        }
        if (!confirmed) session.select(null);
        message = switch (result) {
            case CHANGED -> R.string.model_switch_changed;
            case KEY_UNREADABLE -> R.string.model_switch_unreadable;
            case INVALID -> R.string.model_switch_invalid;
            default -> R.string.model_switch_save_failed;
        };
        if (settings == null || result == CoachSettings.ModelSave.CHANGED || !confirmed) read();
        else render();
    }

    private boolean saveEnabled() {
        return canEdit() && saveOperation == null && refresh == null && effortSelected
                && (option.catalogRevision() == null || modelIndex >= 0);
    }

    private void render() {
        boolean saving = saveOperation != null;
        boolean selectionEnabled = !saving && !readingSettings;
        View previousFocus = page.findFocus();
        int focusId = previousFocus == null ? View.NO_ID : previousFocus.getId();
        Object focusTag = previousFocus == null ? null : previousFocus.getTag();
        page.removeAllViews();
        text(R.id.model_switch_title, getString(R.string.settings_model_inference), R.style.FitTitle, true);
        int state = settings == null ? R.string.my_loading : switch (settings.status()) {
            case READY -> R.string.model_switch_connected;
            case DISCONNECTED -> R.string.model_switch_disconnected;
            case REVOKED -> R.string.model_switch_revoked;
            case UNREADABLE -> R.string.model_switch_unreadable;
        };
        text(View.NO_ID, getString(state), R.style.FitBody, false);
        text(View.NO_ID, getString(R.string.model_switch_consent), R.style.FitBody, false);
        if (settings != null && !settings.options().isEmpty()) {
            text(View.NO_ID, getString(R.string.model_switch_provider), R.style.FitHeading, true);
            for (CoachModels.Vendor candidate : CoachModels.Vendor.values()) {
                if (options(candidate).isEmpty()) continue;
                radio(provider(candidate), "model_vendor_" + candidate.name(), candidate == vendor,
                        () -> selectVendor(candidate), selectionEnabled);
            }
            if (vendor != null) renderSelection(selectionEnabled);
        }
        Button reload = button(R.id.model_switch_refresh, getString(R.string.model_switch_refresh), this::refreshModels);
        reload.setEnabled(canEdit() && refresh == null && !saving);
        int statusMessage = saving ? R.string.model_switch_saving : message;
        TextView status = text(R.id.model_switch_status, statusMessage == 0 ? "" : getString(statusMessage),
                R.style.FitBody, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (statusMessage != 0) status.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        Button save = button(R.id.model_switch_save, getString(R.string.model_switch_save), this::save);
        save.setEnabled(saveEnabled());
        button(R.id.model_switch_connection, getString(R.string.model_switch_connection),
                () -> startActivity(new Intent(this, CoachSettingsActivity.class))).setEnabled(!saving);
        View focus = focusTag != null ? page.findViewWithTag(focusTag)
                : focusId == View.NO_ID ? null : page.findViewById(focusId);
        if (focus != null && focus.isEnabled()) focus.requestFocus();
    }

    private void renderSelection(boolean selectionEnabled) {
        boolean saving = saveOperation != null;
        List<CoachSettings.ModelOption> keys = options(vendor);
        if (keys.size() > 1 || (option == null && !keys.isEmpty())) {
            text(View.NO_ID, getString(R.string.model_switch_keys), R.style.FitHeading, true);
            for (CoachSettings.ModelOption choice : keys) {
                radio(getString(R.string.model_switch_key, choice.number(), choice.model()),
                        "model_key_" + choice.number(), choice == option, () -> selectKey(choice), selectionEnabled);
            }
        }
        if (option == null) return;
        if (!option.active()) {
            text(R.id.model_switch_confirmation_body,
                    getString(R.string.model_switch_confirmation_body, provider(vendor), option.number()),
                    R.style.FitBody, false);
            CheckBox check = new CheckBox(this);
            check.setId(R.id.model_switch_confirm);
            setupChoice(check, getString(R.string.model_switch_confirm), confirmed);
            check.setEnabled(selectionEnabled);
            check.setOnCheckedChangeListener((view, checked) -> confirm(checked));
        }
        text(View.NO_ID, getString(R.string.coach_settings_model), R.style.FitHeading, true);
        text(R.id.model_switch_model, currentModel(), R.style.FitBody, false);
        if (option.catalogRevision() != null && modelIndex < 0) {
            int reason = option.choices().isEmpty() ? R.string.model_switch_empty_list : R.string.model_switch_missing;
            text(View.NO_ID, getString(reason), R.style.FitBody, false);
        } else if (option.catalogRevision() == null) {
            text(View.NO_ID, getString(R.string.model_switch_no_list), R.style.FitBody, false);
        }
        if (!option.choices().isEmpty()) {
            button(R.id.model_switch_choose, getString(R.string.model_switch_choose), this::chooseModel)
                    .setEnabled(canChooseModel());
        }
        text(View.NO_ID, getString(R.string.coach_settings_effort), R.style.FitHeading, true);
        if (!effortSelected && option.effort() != null) {
            text(View.NO_ID, option.effort(), R.style.FitBody, false);
            text(View.NO_ID, getString(R.string.model_switch_effort_needed), R.style.FitBody, false);
        }
        boolean enabled = canEdit() && !saving && refresh == null
                && (option.catalogRevision() == null || modelIndex >= 0);
        radio(getString(R.string.coach_effort_default), "model_effort_default",
                effortSelected && effort == null, () -> selectEffort(null), enabled);
        for (String level : efforts()) {
            radio(level, "model_effort_" + level, effortSelected && level.equals(effort),
                    () -> selectEffort(level), enabled);
        }
    }

    private void selectEffort(String level) {
        effort = level;
        effortSelected = true;
        message = 0;
        render();
    }

    private String provider(CoachModels.Vendor value) {
        return getResources().getStringArray(R.array.coach_vendors)[value.ordinal()];
    }

    private TextView text(int id, String value, int style, boolean heading) {
        TextView view = Foundation.text(this, style, heading);
        view.setId(id);
        view.setText(value);
        Foundation.add(page, view, R.dimen.space_small);
        return view;
    }

    private Button button(int id, String value, Runnable action) {
        Button view = new Button(this);
        view.setId(id);
        view.setText(value);
        view.setAllCaps(false);
        Foundation.repAction(view, false);
        view.setMinHeight(Foundation.size(this, R.dimen.touch));
        view.setOnClickListener(event -> action.run());
        Foundation.add(page, view, R.dimen.space_small);
        return view;
    }

    private void radio(String title, String tag, boolean selected, Runnable action, boolean enabled) {
        RadioButton view = new RadioButton(this);
        view.setTag(tag);
        setupChoice(view, title, selected);
        view.setEnabled(enabled);
        view.setOnClickListener(event -> action.run());
    }

    private void setupChoice(CompoundButton view, String title, boolean selected) {
        view.setSaveEnabled(false);
        view.setTextAppearance(R.style.FitBody);
        view.setText(title);
        view.setMinHeight(Foundation.size(this, R.dimen.touch));
        view.setButtonTintList(ColorStateList.valueOf(getColor(R.color.ink)));
        view.setChecked(selected);
        Foundation.add(page, view, R.dimen.space_small);
    }
}
