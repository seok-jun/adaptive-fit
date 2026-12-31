package org.adaptivefit.mobile;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

public final class ExerciseCatalogActivity extends AppThemeActivity {
    static final int RETAKE = RESULT_FIRST_USER + 1;
    private static final String FROM_CAMERA = "fromCamera";
    private static final String FROM_CHOOSER = "fromChooser";
    private boolean camera;
    private boolean direct;

    static Intent forChooser(Context context) {
        return new Intent(context, ExerciseCatalogActivity.class).putExtra(FROM_CHOOSER, true);
    }

    static Intent forCamera(Context context, String suggestion) {
        return new Intent(context, ExerciseCatalogActivity.class).putExtra(FROM_CAMERA, true)
                .putExtra(CameraSelectionActivity.SUGGESTION, suggestion);
    }

    private WorkoutStore store;
    private LinearLayout page;
    private EditText name, weight, goal, cardioName;
    private Spinner part;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new WorkoutStore(this);
        camera = getIntent().getBooleanExtra(FROM_CAMERA, false);
        direct = getIntent().getBooleanExtra(FROM_CHOOSER, false);
        if (camera && state == null) {
            String suggested = getIntent().getStringExtra(CameraSelectionActivity.SUGGESTION);
            if ("펙덱 플라이".equals(suggested) || "레그 익스텐션".equals(suggested)) {
                state = new Bundle();
                state.putString("name", suggested);
                state.putInt("part", ("펙덱 플라이".equals(suggested)
                        ? ExerciseBodyPart.CHEST : ExerciseBodyPart.LOWER).ordinal() + 1);
            }
        }
        render(state);
    }

    private void render(Bundle draft) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
        label(getString(direct ? R.string.catalog_save_exercise
                : camera ? R.string.camera_choose : R.string.my_exercises), true);
        if (camera) {
            button(getString(R.string.camera_retake), () -> {
                setResult(RETAKE);
                finish();
            }).setTag("camera_retake");
            label(getString(R.string.camera_pick_hint), false);
        }
        if (!direct) label(getString(R.string.catalog_weight_section), true);

        if (!camera && !direct) {
            try {
                for (ExerciseCatalog.Entry entry : store.catalogForScreen()) visibilityRow(entry);
            } catch (RuntimeException failure) {
                label(getString(R.string.coaching_read_failed), false);
                button(getString(R.string.feedback_retry), () -> render(draft));
                return;
            }
            Button aliases = button(getString(R.string.alias_manage), () -> new ExerciseAliasDialogs(this).manage());
            aliases.setTag("alias_manage");
            EntryStyle.link(aliases, R.drawable.ic_tab_camera);
            label(getString(R.string.catalog_new_section), true);
        }

        name = field(R.string.catalog_name, "catalog_name", InputType.TYPE_CLASS_TEXT, value(draft, "name", ""));
        part = new Spinner(this);
        part.setId(View.generateViewId());
        part.setTag("catalog_part");
        TextView partLabel = label(getString(R.string.catalog_body_part), false);
        partLabel.setLabelFor(part.getId());
        part.setContentDescription(partLabel.getText());
        part.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.catalog_pick_part));
        for (ExerciseBodyPart value : ExerciseBodyPart.values()) labels.add(getString(value.labelResource));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        part.setAdapter(adapter);
        part.setSelection(draft == null ? 0 : draft.getInt("part"));
        page.addView(part);
        weight = field(R.string.initial_weight, "catalog_weight",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, value(draft, "weight", ""));
        goal = field(R.string.goal, "catalog_goal", InputType.TYPE_CLASS_NUMBER, value(draft, "goal", "10"));
        Button save = button(getString(direct ? R.string.chooser_save
                : camera ? R.string.camera_register : R.string.catalog_save_exercise), this::register);
        save.setTag("catalog_save");
        Foundation.setAction(save, true, R.style.FitBody, R.dimen.touch);
        if (direct) {
            Button cancel = button(getString(R.string.chooser_back), this::finish);
            cancel.setTag("catalog_cancel");
            EntryStyle.quiet(cancel);
            return;
        }
        if (camera) {
            label(getString(R.string.camera_existing), true);
            try {
                for (ExerciseCatalog.Entry entry : store.catalogForScreen()) {
                    String title = entry.hidden() ? getString(R.string.camera_restore, entry.name()) : entry.name();
                    Button existing = button(title, () -> {
                        if (entry.hidden()) confirmRestore(entry.name(), entry.name());
                        else returnExercise(entry.name(), R.string.camera_selected);
                    });
                    existing.setTag("camera_item:" + entry.name());
                    EntryStyle.link(existing, 0);
                }
            } catch (RuntimeException failure) {
                label(getString(R.string.coaching_read_failed), false);
                button(getString(R.string.feedback_retry), () -> render(draft()));
            }
            return;
        }

        label(getString(R.string.catalog_cardio_section), true);
        try {
            for (CardioTypes.Type type : store.cardioTypesForScreen()) label(type.name(), false);
        } catch (RuntimeException failure) {
            label(getString(R.string.coaching_read_failed), false);
            button(getString(R.string.feedback_retry), () -> render(draft()));
            return;
        }
        cardioName = field(R.string.catalog_cardio_name, "catalog_cardio_name", InputType.TYPE_CLASS_TEXT,
                value(draft, "cardioName", ""));
        button(getString(R.string.catalog_add_cardio), this::registerCardio).setTag("catalog_cardio_save");
    }

    private void registerCardio() {
        String input = cardioName.getText().toString();
        String comparison = ExerciseCatalog.comparisonName(input);
        if (comparison.isEmpty()) {
            error(cardioName, R.string.catalog_name_required);
            return;
        }
        if (CardioTypes.reserved(comparison)) {
            error(cardioName, R.string.catalog_reserved_cardio);
            return;
        }
        try {
            store.registerCardioType(input);
            Bundle draft = draft();
            draft.remove("cardioName");
            render(draft);
        } catch (CardioTypes.DuplicateName duplicate) {
            error(cardioName, R.string.catalog_duplicate_cardio);
        } catch (RuntimeException failure) {
            showSaveFailure();
        }
    }

    private static String value(Bundle draft, String key, String fallback) {
        return draft == null ? fallback : draft.getString(key, fallback);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putAll(draft());
    }

    private Bundle draft() {
        Bundle state = new Bundle();
        if (name != null) {
            state.putString("name", name.getText().toString());
            state.putString("weight", weight.getText().toString());
            state.putString("goal", goal.getText().toString());
            state.putInt("part", part.getSelectedItemPosition());
        }
        if (cardioName != null) state.putString("cardioName", cardioName.getText().toString());
        return state;
    }

    @Override protected void onDestroy() {
        store.close();
        super.onDestroy();
    }

    private TextView label(String text, boolean heading) {
        // The first heading names the screen. The later ones start its parts.
        boolean first = page.getChildCount() == 0;
        TextView view = Foundation.text(this, !heading ? R.style.FitBody
                : first ? R.style.FitTitle : R.style.FitHeading, heading);
        view.setText(text);
        Foundation.add(page, view, heading && !first ? R.dimen.space_large : R.dimen.space_small);
        return view;
    }

    private EditText field(int caption, String tag, int type, String initial) {
        TextView label = label(getString(caption), false);
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        input.setTag(tag);
        input.setSingleLine(true);
        input.setInputType(type);
        input.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setText(initial);
        label.setLabelFor(input.getId());
        page.addView(input);
        TextView validation = label("", false);
        validation.setTag(tag + ":error");
        validation.setTextColor(getColor(R.color.error));
        validation.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        validation.setVisibility(View.GONE);
        input.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (validation.getVisibility() == View.VISIBLE) {
                    info.setContentInvalid(true);
                    info.setError(validation.getText());
                }
            }
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                validation.setVisibility(View.GONE);
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        return input;
    }

    private Button button(String text, Runnable action) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setMinHeight(Foundation.size(this, R.dimen.touch));
        if (action != null) view.setOnClickListener(button -> action.run());
        Foundation.add(page, view, R.dimen.space_small);
        return view;
    }

    /** The name is only information. The button beside it says what touching it does. */
    private void visibilityRow(ExerciseCatalog.Entry entry) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackground(new EntryStyle.Rule(this, false));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(0, Foundation.size(this, R.dimen.space_small), 0, Foundation.size(this, R.dimen.space_small));
        TextView exercise = Foundation.text(this, R.style.FitBody, false);
        exercise.setText(entry.name());
        texts.addView(exercise);
        texts.addView(Foundation.text(this, R.style.FitLabel, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        Button item = new Button(this);
        EntryStyle.quiet(item);
        item.setTag("catalog_item:" + entry.name());
        row.addView(item, new LinearLayout.LayoutParams(-2, -2));
        page.addView(row, new LinearLayout.LayoutParams(-1, -2));
        bindVisibility(item, entry);
    }

    private void bindVisibility(Button item, ExerciseCatalog.Entry entry) {
        String body = getString(entry.part() == null ? R.string.catalog_unclassified : entry.part().labelResource);
        int action = entry.hidden() ? R.string.catalog_show : R.string.catalog_hide;
        LinearLayout texts = (LinearLayout) ((LinearLayout) item.getParent()).getChildAt(0);
        ((TextView) texts.getChildAt(0)).setTextColor(getColor(entry.hidden() ? R.color.muted : R.color.ink));
        ((TextView) texts.getChildAt(1)).setText(entry.hidden()
                ? getString(R.string.catalog_hidden_part, body) : body);
        item.setText(action);
        item.setContentDescription(getString(R.string.catalog_entry_action, entry.name(), body, getString(action)));
        item.setOnClickListener(view -> changeVisibility(item, entry));
    }

    private void changeVisibility(Button item, ExerciseCatalog.Entry entry) {
        int title = entry.hidden() ? R.string.catalog_show_prompt : R.string.catalog_hide_prompt;
        int action = entry.hidden() ? R.string.catalog_show : R.string.catalog_hide;
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setMessage(entry.name())
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(action, (window, which) -> {
                    try {
                        boolean hidden = !entry.hidden();
                        store.setExerciseHidden(entry.name(), hidden);
                        bindVisibility(item, new ExerciseCatalog.Entry(entry.name(), entry.part(), hidden));
                    } catch (RuntimeException failure) {
                        showSaveFailure();
                    }
                }).create();
        dialog.setOnDismissListener(window -> item.post(item::requestFocus));
        showDialog(dialog);
    }

    static final String OUTCOME = "catalogOutcome";

    private void returnExercise(String saved, int outcome) {
        if (isFinishing()) return;
        setResult(RESULT_OK, new Intent().putExtra(CameraSelectionActivity.EXTRA_EXERCISE, saved)
                .putExtra(OUTCOME, outcome));
        finish();
    }

    private boolean offerExisting(String input) {
        String key = ExerciseCatalog.comparisonName(input);
        List<String> hidden = new ArrayList<>();
        for (ExerciseCatalog.Entry entry : store.catalogForScreen()) {
            if (!key.equals(ExerciseCatalog.comparisonName(entry.name()))) continue;
            if (!entry.hidden()) {
                confirm(R.string.catalog_duplicate, entry.name(), R.string.camera_confirm,
                        () -> returnExercise(entry.name(), R.string.camera_selected));
                return true;
            }
            hidden.add(entry.name());
        }
        if (hidden.isEmpty()) return false;
        showRegistration(input, new ExerciseCatalog.Registration(false, hidden));
        return true;
    }

    private void register() {
        if (isFinishing()) return;
        String input = name.getText().toString();
        String comparison = ExerciseCatalog.comparisonName(input);
        if (comparison.isEmpty()) {
            error(name, R.string.catalog_name_required);
            return;
        }
        if (comparison.equals(ExerciseCatalog.comparisonName(getString(R.string.daily_coach_cardio)))) {
            error(name, R.string.catalog_reserved_exercise);
            return;
        }
        if (camera || direct) {
            try {
                if (offerExisting(input)) return;
            } catch (RuntimeException failure) {
                showSaveFailure();
                return;
            }
        }
        int selected = part.getSelectedItemPosition();
        if (selected < 1) {
            part.performClick();
            return;
        }
        BigDecimal kg;
        int reps;
        try {
            kg = new BigDecimal(weight.getText().toString());
            if (kg.signum() < 0) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            error(weight, R.string.invalid_weight);
            return;
        }
        try {
            reps = Integer.parseInt(goal.getText().toString());
            if (reps < 1 || reps > 100) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            error(goal, R.string.goal_range);
            return;
        }
        try {
            ExerciseCatalog.Registration result = store.registerExercise(input,
                    ExerciseBodyPart.values()[selected - 1], kg, reps);
            showRegistration(input, result);
        } catch (RuntimeException failure) {
            showSaveFailure();
        }
    }

    private void showRegistration(String input, ExerciseCatalog.Registration result) {
        if (result == ExerciseCatalog.Registration.SUCCESS) {
            if (camera || direct) {
                returnExercise(ExerciseCatalog.displayName(input), R.string.camera_created);
                return;
            }
            Bundle fields = draft();
            fields.remove("name");
            fields.remove("weight");
            fields.remove("goal");
            fields.remove("part");
            render(fields);
        } else if (result.duplicate()) {
            if ((!camera && !direct) || !offerExisting(input)) error(name, R.string.catalog_duplicate);
        } else if (result.hiddenMatches().size() == 1) {
            confirmRestore(input, result.hiddenMatches().get(0));
        } else {
            String[] choices = result.hiddenMatches().toArray(new String[0]);
            showDialog(new AlertDialog.Builder(this).setTitle(R.string.catalog_choose_hidden)
                    .setItems(choices, (dialog, index) -> confirmRestore(input, choices[index]))
                    .setNegativeButton(android.R.string.cancel, null).create());
        }
    }

    private void confirmRestore(String input, String match) {
        confirm(R.string.catalog_show_prompt, match, R.string.catalog_show, () -> {
            try {
                ExerciseCatalog.Registration restored = store.restoreRegisteredExercise(input, match);
                if ((camera || direct) && restored == ExerciseCatalog.Registration.SUCCESS) {
                    returnExercise(match, R.string.camera_restored);
                } else showRegistration(input, restored);
            } catch (RuntimeException failure) {
                showSaveFailure();
            }
        });
    }

    private void confirm(int title, String target, int action, Runnable accepted) {
        showDialog(new AlertDialog.Builder(this).setTitle(title).setMessage(target)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(action, (dialog, which) -> accepted.run()).create());
    }

    private void showSaveFailure() {
        showDialog(new AlertDialog.Builder(this).setMessage(R.string.catalog_save_failed)
                .setPositiveButton(android.R.string.ok, null).create());
    }

    private void showDialog(AlertDialog dialog) {
        dialog.show();
        int ink = getColor(R.color.ink);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) cancel.setTextColor(ink);
        Button confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (confirm != null) confirm.setTextColor(ink);
    }

    private void error(EditText input, int message) {
        TextView validation = page.findViewWithTag(input.getTag() + ":error");
        validation.setText(message);
        validation.setVisibility(View.VISIBLE);
        input.requestFocus();
        validation.post(() -> validation.requestRectangleOnScreen(
                new Rect(0, 0, validation.getWidth(), validation.getHeight())));
    }
}
