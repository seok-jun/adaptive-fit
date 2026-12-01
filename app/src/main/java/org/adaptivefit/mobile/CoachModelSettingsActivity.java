package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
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

/** Edits a local draft without receiving authentication material. */
public final class CoachModelSettingsActivity extends Activity {
    private final ExecutorService storage = Executors.newSingleThreadExecutor();
    private final CoachSettings.ModelSession session = new CoachSettings.ModelSession();
    private ScrollView scroll;
    private LinearLayout page;
    private CoachSettings.ModelSettings settings;
    private CoachSettings.ModelOption option;
    private CoachModels.Vendor vendor;
    private String effort;
    private int modelIndex = -1;
    private boolean effortSelected;
    private boolean confirmed;
    private boolean saving;
    private boolean resumed;
    private int reading;
    private int message;
    private Bundle restoration;
    private CoachSettings.ModelRefresh refresh;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        restoration = state;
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
        if (!saving) read();
    }

    @Override protected void onPause() {
        resumed = false;
        ++reading;
        cancelRefresh();
        confirmed = false;
        if (!saving) session.select(null);
        super.onPause();
    }

    @Override protected void onDestroy() {
        storage.shutdown();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("position", scroll.getScrollY());
        if (vendor != null) state.putString("vendor", vendor.name());
        if (option == null || option.selection().generation() == null) return;
        state.putInt("number", option.number());
        state.putString("active", option.selection().activeGeneration());
        state.putString("target", option.selection().generation());
        state.putString("catalog", option.catalogRevision());
        state.putInt("model", modelIndex);
        state.putString("effort", effort);
        state.putBoolean("effortSelected", effortSelected);
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return option == null ? null : option.selection();
    }

    private void read() {
        int id = ++reading;
        storage.execute(() -> {
            CoachSettings.ModelSettings fresh = CoachSettings.readModelSettings(getApplicationContext());
            runOnUiThread(() -> {
                if (!resumed || id != reading) return;
                bind(fresh);
            });
        });
    }

    private void bind(CoachSettings.ModelSettings fresh) {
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
        } else if (option != null) {
            vendor = current == null ? null : current.vendor();
            setOption(current);
        } else if (vendor == null && current != null) {
            vendor = current.vendor();
            setOption(current);
        }
        session.select(option == null ? null : option.selection());
        message = status;
        render();
    }

    private void restore(CoachSettings.ModelOption current) {
        Bundle saved = restoration;
        restoration = null;
        vendor = current == null ? null : current.vendor();
        CoachSettings.ModelOption restored = current;
        CoachSettings.ModelSelection retained = (CoachSettings.ModelSelection) getLastNonConfigurationInstance();
        boolean matched = false;
        for (CoachSettings.ModelOption candidate : settings.options()) {
            if (candidate.vendor().name().equals(saved.getString("vendor"))
                    && candidate.number() == saved.getInt("number")
                    && saved.getString("target") != null
                    && saved.getString("target").equals(candidate.selection().generation())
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
        if (vendor == selected || saving) return;
        vendor = selected;
        List<CoachSettings.ModelOption> choices = options(vendor);
        setOption(choices.size() == 1 ? choices.get(0) : null);
        render();
    }

    private void selectKey(CoachSettings.ModelOption selected) {
        if (selected == option || saving) return;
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
        return option != null && (option.active() || confirmed);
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
            }
        }
        render();
    }

    private void chooseModel() {
        String[] names = option.choices().stream().map(CoachSettings.ModelChoice::title).toArray(String[]::new);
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
        new AlertDialog.Builder(this).setTitle(R.string.coach_settings_model)
                .setSingleChoiceItems(rows, modelIndex, (dialog, index) -> {
                    if (index != modelIndex) {
                        modelIndex = index;
                        effort = null;
                        effortSelected = false;
                        message = 0;
                    }
                    dialog.dismiss();
                    render();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void refreshModels() {
        if (refresh != null || saving || !canEdit()) return;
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
        saving = true;
        message = 0;
        render();
        storage.execute(() -> {
            CoachSettings.ModelSave result = CoachSettings.saveModelSettings(getApplicationContext(), session,
                    selected.selection(), selected.catalogRevision(), index, level);
            runOnUiThread(() -> {
                saving = false;
                if (isDestroyed() || isFinishing()) return;
                if (result == CoachSettings.ModelSave.SAVED) {
                    finish();
                    return;
                }
                message = switch (result) {
                    case CHANGED -> R.string.model_switch_changed;
                    case KEY_UNREADABLE -> R.string.model_switch_unreadable;
                    case INVALID -> R.string.model_switch_invalid;
                    default -> R.string.model_switch_save_failed;
                };
                if (result == CoachSettings.ModelSave.CHANGED) read();
                render();
            });
        });
    }

    private boolean saveEnabled() {
        return canEdit() && !saving && refresh == null && effortSelected
                && (option.catalogRevision() == null || modelIndex >= 0);
    }

    private void render() {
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
                        () -> selectVendor(candidate), !saving);
            }
            if (vendor != null) renderSelection();
        }
        Button reload = button(R.id.model_switch_refresh, getString(R.string.model_switch_refresh), this::refreshModels);
        reload.setEnabled(canEdit() && refresh == null && !saving);
        TextView status = text(R.id.model_switch_status, message == 0 ? "" : getString(message), R.style.FitBody, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (message != 0) status.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        Button save = button(R.id.model_switch_save, getString(R.string.model_switch_save), this::save);
        save.setEnabled(saveEnabled());
        button(R.id.model_switch_connection, getString(R.string.model_switch_connection),
                () -> startActivity(new Intent(this, CoachSettingsActivity.class))).setEnabled(!saving);
        View focus = focusTag != null ? page.findViewWithTag(focusTag)
                : focusId == View.NO_ID ? null : page.findViewById(focusId);
        if (focus != null && focus.isEnabled()) focus.requestFocus();
    }

    private void renderSelection() {
        List<CoachSettings.ModelOption> keys = options(vendor);
        if (keys.size() > 1) {
            text(View.NO_ID, getString(R.string.model_switch_keys), R.style.FitHeading, true);
            for (CoachSettings.ModelOption choice : keys) {
                radio(getString(R.string.model_switch_key, choice.number(), choice.model()),
                        "model_key_" + choice.number(), choice == option, () -> selectKey(choice), !saving);
            }
        }
        if (option == null) return;
        if (!option.active()) {
            text(View.NO_ID, getString(R.string.model_switch_confirmation_body, provider(vendor), option.number()),
                    R.style.FitBody, false);
            CheckBox check = new CheckBox(this);
            check.setId(R.id.model_switch_confirm);
            setupChoice(check, getString(R.string.model_switch_confirm), confirmed);
            check.setEnabled(!saving);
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
                    .setEnabled(canEdit() && !saving && refresh == null);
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
