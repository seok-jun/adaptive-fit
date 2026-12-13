package org.adaptivefit.mobile;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;

/**
 * Connects one provider with the user's own key. Opening this screen sends nothing. Listing models
 * sends only the key to the chosen provider; workout data is sent only after the saved consent.
 */
public final class CoachSettingsActivity extends AppThemeActivity {
    private static final CoachModels.Vendor[] VENDORS = {CoachModels.Vendor.OPENAI, CoachModels.Vendor.ANTHROPIC};
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<CoachModels.Choice> models = new ArrayList<>();
    private final List<String> efforts = new ArrayList<>();
    private LinearLayout column;
    private TextView status, keyExpiry, listStatus, consentText, result;
    private Spinner vendorPicker, modelPicker, effortPicker;
    private EditText key;
    private CoachSettings.SavedKey selectedKey;
    private final EnumMap<CoachModels.Vendor, CoachSettings.SavedKey> lastSelection =
            new EnumMap<>(CoachModels.Vendor.class);
    private CheckBox consent, replaceKey;
    private Button savedKeysButton, deleteKey;
    private int vendor = -1, model = -1, effort = -1;
    // The provider the typed key was entered for; a key is never offered to another provider.
    private CoachModels.Vendor keyVendor;
    // Incremented whenever the draft provider or key changes, so a late model list is ignored.
    private int draft;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Keeps the key field out of screenshots and the recent apps preview.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setFocusableInTouchMode(true);
        Foundation.pad(column, R.dimen.page_margin);
        scroll.addView(column);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);

        label(getString(R.string.coach_settings_title), true);
        status = label("", false);
        status.setTag("settings_status");
        keyExpiry = label("", false);
        keyExpiry.setTag("settings_key_expiry");
        label(getString(R.string.coach_settings_byok), false);

        label(getString(R.string.coach_settings_vendor), false);
        vendorPicker = spinner("settings_vendor", getString(R.string.coach_settings_vendor),
                getResources().getStringArray(R.array.coach_vendors));
        savedKeysButton = button("settings_saved_keys", R.string.coach_saved_keys, this::chooseKey);
        TextView keyCaption = label(getString(R.string.coach_settings_key), false);
        key = new EditText(this);
        key.setId(View.generateViewId());
        keyCaption.setLabelFor(key.getId());
        key.setTag("settings_key");
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setSaveEnabled(false);
        key.setHint(R.string.coach_settings_key_hint);
        column.addView(key);
        replaceKey = new CheckBox(this);
        replaceKey.setTag("settings_replace_key");
        Foundation.add(column, replaceKey, R.dimen.space_small);
        replaceKey.setOnCheckedChangeListener((v, checked) -> consent.setChecked(false));
        deleteKey = button("settings_delete_selected", R.string.coach_delete_selected, this::confirmDeleteKey);
        button("settings_list", R.string.coach_settings_list, this::list);
        listStatus = label("", false);
        listStatus.setTag("settings_list_status");
        listStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        label(getString(R.string.coach_settings_model), false);
        modelPicker = spinner("settings_model", getString(R.string.coach_settings_model), new String[0]);
        label(getString(R.string.coach_settings_effort), false);
        effortPicker = spinner("settings_effort", getString(R.string.coach_settings_effort), new String[0]);

        label(getString(R.string.coach_consent_heading), true);
        consentText = label("", false);
        consentText.setTag("settings_consent_text");
        consent = new CheckBox(this);
        consent.setTag("settings_consent");
        consent.setText(R.string.coach_consent_agree);
        Foundation.add(column, consent, R.dimen.space_small);
        button("settings_save", R.string.coach_settings_save, this::save);
        result = label("", false);
        result.setTag("settings_result");
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        button("settings_revoke", R.string.coach_settings_revoke, this::revoke);
        button("settings_delete", R.string.coach_settings_delete, this::delete);

        CoachSettings.Connection saved = CoachSettings.active(this);
        vendor = saved != null && saved.vendor == CoachModels.Vendor.ANTHROPIC ? 1 : 0;
        vendorPicker.setSelection(vendor);
        restoreVendorDraft();
        vendorPicker.setOnItemSelectedListener(selected(position -> {
            // The first callback only reports the initial selection; it must not clear a key typed meanwhile.
            if (position == vendor) return;
            if (selectedKey != null) lastSelection.put(vendor(), selectedKey);
            vendor = position;
            // A key typed for the previous provider is discarded with its draft, not sent to this one.
            key.setText("");
            keyVendor = null;
            restoreVendorDraft();
        }));
        modelPicker.setOnItemSelectedListener(selected(position -> {
            if (position == model) return;
            model = position;
            showEfforts(null);
        }));
        effortPicker.setOnItemSelectedListener(selected(position -> {
            if (position == effort) return;
            effort = position;
            consent.setChecked(false);
            describe();
        }));
        key.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (s.length() == 0) replaceKey.setChecked(false);
                replaceKey.setVisibility(selectedKey != null && s.length() > 0 ? View.VISIBLE : View.GONE);
                keyVendor = s.length() == 0 ? null : vendor();
                invalidate();
            }
        });
        showStatus();
    }

    @Override protected void onDestroy() {
        draft++;
        super.onDestroy();
    }

    private interface Selection { void at(int position); }

    private static AdapterView.OnItemSelectedListener selected(Selection action) {
        return new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                action.at(position);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
    }

    private TextView label(String value, boolean heading) {
        TextView view = Foundation.text(this, heading ? R.style.FitHeading : R.style.FitBody, heading);
        view.setText(value);
        Foundation.add(column, view, R.dimen.space_small);
        return view;
    }

    private Button button(String tag, int text, Runnable action) {
        Button view = new Button(this);
        view.setText(text);
        view.setTag(tag);
        view.setOnClickListener(v -> action.run());
        Foundation.add(column, view, R.dimen.space_small);
        return view;
    }

    private Spinner spinner(String tag, String description, String[] items) {
        Spinner view = new Spinner(this);
        view.setTag(tag);
        view.setContentDescription(description);
        fill(view, items);
        Foundation.add(column, view, R.dimen.space_small);
        return view;
    }

    private void fill(Spinner view, String[] items) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        view.setAdapter(adapter);
    }

    private CoachModels.Vendor vendor() {
        return VENDORS[Math.max(0, vendor)];
    }

    /** Changing the provider or key discards the model list, choices and consent of the old draft. */
    private void invalidate() {
        draft++;
        models.clear();
        showModels(null, null);
        listStatus.setText("");
        result.setText("");
    }

    private void showModels(String selectId, String selectEffort) {
        String[] names = new String[models.size()];
        int index = models.isEmpty() ? -1 : 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = models.get(i).label().equals(models.get(i).id()) ? models.get(i).id()
                    : models.get(i).label() + " (" + models.get(i).id() + ")";
            if (models.get(i).id().equals(selectId)) index = i;
        }
        fill(modelPicker, names);
        model = index;
        if (index >= 0) modelPicker.setSelection(index);
        showEfforts(selectEffort);
    }

    private void showEfforts(String select) {
        efforts.clear();
        List<String> names = new ArrayList<>();
        CoachModels.Choice choice = choice();
        int index = -1;
        if (choice != null) {
            efforts.add(null);
            names.add(getString(R.string.coach_effort_default));
            for (String level : choice.efforts()) {
                efforts.add(level);
                names.add(effortName(level));
            }
            index = Math.max(0, efforts.indexOf(select));
        }
        fill(effortPicker, names.toArray(new String[0]));
        effort = index;
        if (index >= 0) effortPicker.setSelection(index);
        consent.setChecked(false);
        describe();
    }

    private String effortName(String level) {
        int resource = switch (level) {
            case "none" -> R.string.coach_effort_none;
            case "minimal" -> R.string.coach_effort_minimal;
            case "low" -> R.string.coach_effort_low;
            case "medium" -> R.string.coach_effort_medium;
            case "high" -> R.string.coach_effort_high;
            case "xhigh" -> R.string.coach_effort_xhigh;
            case "max" -> R.string.coach_effort_max;
            default -> 0;
        };
        return resource == 0 ? level : getString(resource, level);
    }

    private CoachModels.Choice choice() {
        return model >= 0 && model < models.size() ? models.get(model) : null;
    }

    private String selectedEffort() {
        return effort >= 0 && effort < efforts.size() ? efforts.get(effort) : null;
    }

    private void describe() {
        CoachModels.Choice choice = choice();
        String name = getResources().getStringArray(R.array.coach_vendors)[Math.max(0, vendor)];
        consentText.setText(getString(R.string.coach_consent_body, name,
                choice == null ? getString(R.string.coach_settings_no_model) : choice.id(),
                choice == null || selectedEffort() == null ? getString(R.string.coach_effort_default)
                        : effortName(selectedEffort())));
    }

    private void showStatus() {
        CoachSettings.Connection saved = CoachSettings.active(this);
        keyExpiry.setVisibility(saved == null ? View.GONE : View.VISIBLE);
        if (saved != null) {
            keyExpiry.setText(switch (saved.vendor) {
                case OPENAI -> R.string.coach_key_expiry_openai;
                case ANTHROPIC -> R.string.coach_key_expiry_anthropic;
            });
        }
        status.setText(saved == null ? getString(R.string.coach_settings_none)
                : saved.consented ? getString(R.string.coach_settings_current, CoachLink.label(saved))
                : getString(R.string.coach_settings_revoked, CoachLink.label(saved)));
    }

    /**
     * The key typed for this provider, or the saved key when it belongs to this provider. Which vendor a
     * key is for is tracked, never guessed from its prefix.
     */
    private String draftKey(CoachModels.Vendor target) {
        String typed = key.getText().toString().trim();
        if (!typed.isEmpty()) return keyVendor == target ? typed : null;
        if (selectedKey == null || selectedKey.vendor() != target) return null;
        CoachSettings.Connection connection = selectedKey.unlock(this);
        return connection == null ? null : connection.key();
    }

    private void restoreVendorDraft() {
        List<CoachSettings.SavedKey> keys = keysForVendor();
        CoachSettings.SavedKey preferred = keys.isEmpty() ? null : keys.get(0);
        CoachSettings.SavedKey remembered = lastSelection.get(vendor());
        for (CoachSettings.SavedKey item : keys) {
            if (item.active()) preferred = item;
            // Archiving moves the same snapshot to another slot when a different provider is saved.
            if (remembered != null && remembered.number() == item.number()
                    && remembered.snapshot().equals(item.snapshot())) {
                preferred = item;
                break;
            }
        }
        restoreSelection(preferred);
    }

    private void restoreSelection(CoachSettings.SavedKey item) {
        selectedKey = item;
        invalidate();
        updateKeyHint();
        if (item == null) return;
        CoachSettings.Connection connection = item.unlock(this);
        if (connection == null) {
            result.setText(R.string.coach_key_unavailable);
            return;
        }
        models.add(new CoachModels.Choice(connection.model, connection.model, connection.efforts, connection.adaptive));
        showModels(connection.model, connection.effort);
    }

    private List<CoachSettings.SavedKey> keysForVendor() {
        List<CoachSettings.SavedKey> keys = CoachSettings.savedKeys(this, vendor());
        savedKeysButton.setText(getString(R.string.coach_key_count, keys.size()));
        return keys;
    }

    private void selectActiveKey() {
        selectedKey = null;
        for (CoachSettings.SavedKey saved : keysForVendor()) {
            if (saved.active()) selectedKey = saved;
        }
        updateKeyHint();
    }

    private void updateKeyHint() {
        replaceKey.setChecked(false);
        replaceKey.setVisibility(selectedKey != null && key.length() > 0 ? View.VISIBLE : View.GONE);
        deleteKey.setVisibility(selectedKey == null ? View.GONE : View.VISIBLE);
        if (selectedKey != null) {
            replaceKey.setText(getString(R.string.coach_replace_key, selectedKey.number()));
            deleteKey.setText(getString(R.string.coach_delete_number, selectedKey.number()));
        }
        key.setHint(selectedKey == null ? getString(R.string.coach_settings_key_hint)
                : getString(R.string.coach_selected_key, selectedKey.number()));
    }

    private void chooseKey() {
        List<CoachSettings.SavedKey> saved = CoachSettings.savedKeys(this, vendor());
        if (saved.isEmpty()) {
            result.setText(R.string.coach_no_saved_keys);
            key.requestFocus();
            return;
        }
        String[] names = new String[saved.size()];
        for (int i = 0; i < names.length; i++) {
            CoachSettings.SavedKey item = saved.get(i);
            names[i] = getString(item.active() ? R.string.coach_key_active_entry : R.string.coach_key_entry,
                    item.number(), item.model());
        }
        new android.app.AlertDialog.Builder(this).setTitle(R.string.coach_saved_keys)
                .setItems(names, (dialog, index) -> {
                    key.setText("");
                    restoreSelection(saved.get(index));
                }).show();
    }

    private void list() {
        CoachModels.Vendor target = vendor();
        String secret = draftKey(target);
        if (secret == null) {
            if (selectedKey == null) key.setError(getString(R.string.coach_settings_key_missing));
            else result.setText(R.string.coach_key_unavailable);
            return;
        }
        if (!secret.matches("[\\x21-\\x7e]{8,512}")) {
            key.setError(getString(R.string.coach_settings_key_invalid));
            return;
        }
        int token = ++draft;
        listStatus.setText(R.string.coach_settings_listing);
        new Thread(() -> {
            List<CoachModels.Choice> found = Collections.emptyList();
            DailyCoach.Failure.Kind error = null;
            try {
                found = CoachLink.models(target, secret);
            } catch (DailyCoach.Failure failure) {
                error = failure.kind;
            } catch (RuntimeException failure) {
                error = DailyCoach.Failure.Kind.INVALID;
            }
            List<CoachModels.Choice> listed = found;
            DailyCoach.Failure.Kind kind = error;
            ui.post(() -> listed(token, listed, kind));
        }, "coach-model-list").start();
    }

    private void listed(int token, List<CoachModels.Choice> listed, DailyCoach.Failure.Kind error) {
        if (token != draft || isDestroyed()) return;
        String previous = choice() == null ? null : choice().id();
        models.clear();
        models.addAll(listed);
        showModels(previous, null);
        if (error == DailyCoach.Failure.Kind.INVALID) listStatus.setText(R.string.model_switch_refresh_failed);
        else if (error != null) listStatus.setText(DefaultCoachView.failure(error, R.string.coach_error_server));
        else listStatus.setText(listed.isEmpty() ? getString(R.string.coach_settings_empty)
                : getString(R.string.coach_settings_listed, listed.size()));
    }

    private void save() {
        CoachModels.Choice choice = choice();
        CoachModels.Vendor target = vendor();
        String secret = draftKey(target);
        if (choice == null) {
            result.setText(R.string.coach_settings_pick_model);
            return;
        }
        if (secret == null) {
            if (selectedKey == null) key.setError(getString(R.string.coach_settings_key_missing));
            else result.setText(R.string.coach_key_unavailable);
            return;
        }
        if (!consent.isChecked()) {
            result.setText(R.string.coach_settings_need_consent);
            return;
        }
        String level = selectedEffort();
        if (!CoachModels.selectable(choice.efforts(), level)) {
            result.setText(R.string.coach_error_model);
            return;
        }
        try {
            boolean useSelection = key.getText().toString().trim().isEmpty() || replaceKey.isChecked();
            CoachSettings.save(this, target, choice.id(), level, choice.efforts(), choice.adaptive(), secret,
                    useSelection ? selectedKey : null);
        } catch (IllegalArgumentException | IllegalStateException conflict) {
            result.setText(R.string.coach_key_conflict);
            return;
        } catch (Exception failure) {
            result.setText(R.string.coach_settings_save_failed);
            showStatus();
            return;
        }
        key.setText("");
        selectActiveKey();
        // Clearing the field invalidated the draft list; keep the saved choice selectable.
        models.add(choice);
        showModels(choice.id(), level);
        result.setText(R.string.coach_settings_saved);
        showStatus();
    }

    private void revoke() {
        try {
            CoachSettings.revoke(this);
            result.setText(R.string.coach_settings_revoked_done);
        } catch (Exception failure) {
            // Nothing is sent from now on in this process, but the device did not store the opt-out.
            result.setText(R.string.coach_settings_revoke_failed);
        }
        if (selectedKey != null && selectedKey.active()) selectActiveKey();
        consent.setChecked(false);
        showStatus();
    }

    private void confirmDeleteKey() {
        CoachSettings.SavedKey target = selectedKey;
        if (target == null) return;
        new android.app.AlertDialog.Builder(this)
                .setMessage(getString(target.active() ? R.string.coach_delete_active : R.string.coach_delete_saved,
                        target.number()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.coach_delete_selected, (dialog, which) -> {
                    if (CoachSettings.deleteSelected(this, target)) {
                        key.setText("");
                        selectActiveKey();
                        invalidate();
                        result.setText(R.string.coach_key_removed);
                    } else {
                        result.setText(R.string.coach_delete_selected_failed);
                    }
                    showStatus();
                }).show();
    }

    private void delete() {
        boolean removed = CoachSettings.delete(this);
        selectActiveKey();
        key.setText("");
        invalidate();
        result.setText(removed ? R.string.coach_settings_deleted : R.string.coach_settings_delete_failed);
        showStatus();
    }
}
