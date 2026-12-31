package org.adaptivefit.mobile;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealPhotoHistory.Choice;
import org.adaptivefit.mobile.MealPhotoResult.Candidate;
import org.adaptivefit.mobile.MealPhotoResult.Kind;
import org.adaptivefit.mobile.MealPhotoResult.Origin;
import org.adaptivefit.mobile.MealPhotoResult.Row;

final class MealPhotoReview {
    private static final class Portion {
        final Candidate candidate;
        final Origin origin;
        final boolean added;
        String name, direct = "", share = "100", leftover = "0", unit = "g";
        Basis basis = Basis.UNSPECIFIED;
        boolean included = true;
        boolean adjusting, measured, history;

        Portion(Candidate candidate, boolean added) {
            this.candidate = candidate;
            this.added = added;
            this.origin = added ? null : new Origin(candidate.name(), candidate.visible());
            this.name = candidate.name();
            var question = candidate.question();
            adjusting = candidate.visible() == null || question == MealPhotoResult.Question.AMOUNT
                    || question == MealPhotoResult.Question.BOTH;
        }

        Portion(Row row) {
            candidate = new Candidate(row.name(), Kind.FOOD, null, false, false, false);
            added = false;
            origin = null;
            selectHistory(row);
        }

        void selectHistory(Row row) {
            name = row.name();
            direct = row.amount().toPlainString();
            unit = row.unit();
            basis = row.basis();
            history = true;
            measured = true;
            adjusting = true;
        }

        BigDecimal amount() {
            String input = MealLog.clean(direct);
            if (measured || !input.isEmpty()) {
                return history ? MealPhotoResult.historyAmount(input) : MealPhotoResult.grams(input);
            }
            if (!share.matches("[0-9]{1,3}") || !leftover.matches("[0-9]{1,3}")) return null;
            return MealPhotoResult.eaten(candidate.visible(), Integer.parseInt(share), Integer.parseInt(leftover), "");
        }

        Row row() {
            return Row.reviewed(MealLog.clean(name), amount(), unit, basis, history, origin);
        }
    }

    private record RowControls(Portion portion, Button historyChoice) {}

    private final MealPhotoActivity activity;
    private final List<Candidate> candidates;
    private final List<Portion> portions = new ArrayList<>();
    private final List<RowControls> controls = new ArrayList<>();
    private MealPhotoHistory history;
    private long historyRevision = -1, historySelection, edits;
    private TextView issue;
    private LinearLayout historyPanel;
    private AlertDialog picker;
    private boolean closed, historyHidden;
    private int historyMessage;

    MealPhotoReview(MealPhotoActivity activity, List<Candidate> candidates) {
        this.activity = activity;
        this.candidates = List.copyOf(candidates);
        for (Candidate candidate : candidates) portions.add(new Portion(candidate, false));
    }

    void render() {
        if (closed) return;
        int scroll = activity.page != null && activity.page.getParent() instanceof ScrollView previous
                ? previous.getScrollY() : 0;
        activity.show(R.string.meal_photo_review, true);
        LinearLayout page = activity.page;
        activity.text(page, activity.getString(R.string.meal_photo_review_help), false);
        issue = activity.text(page, "", false);
        issue.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        historyPanel = new LinearLayout(activity);
        historyPanel.setOrientation(LinearLayout.VERTICAL);
        historyPanel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Foundation.add(page, historyPanel, R.dimen.space_small);
        controls.clear();
        for (int i = 0; i < portions.size(); i++) reviewRow(portions.get(i), i + 1);
        if (portions.size() < MealPhotoResult.MAX_ROWS) {
            activity.button(page, View.NO_ID, R.string.meal_food_add, false, this::addRow);
        }
        activity.button(page, R.id.meal_photo_apply, R.string.meal_photo_apply, true, this::apply);
        activity.manual();
        refreshHistoryControls();
        if (page.getParent() instanceof ScrollView scroller) scroller.post(() -> scroller.scrollTo(0, scroll));
    }

    void historyLoaded(MealPhotoHistory result, long revision) {
        if (closed) return;
        history = result;
        historyRevision = revision;
        historyMessage = result == null ? R.string.meal_photo_history_unavailable : 0;
        refreshHistoryControls();
    }

    private void refreshHistoryControls() {
        historyPanel.removeAllViews();
        if (historyHidden) {
            activity.button(historyPanel, R.id.meal_photo_history_show, R.string.meal_photo_history_show, false, () -> {
                historyHidden = false;
                refreshHistoryControls();
                activity.loadHistory(this, candidates);
            });
        } else if (historyMessage != 0) {
            activity.text(historyPanel, activity.getString(historyMessage), false);
        } else if (history != null && (history.suggestion() != null
                || controls.stream().anyMatch(control -> !choices(control.portion()).isEmpty()))) {
            activity.text(historyPanel, activity.getString(R.string.meal_photo_history_help), false);
            if (history.suggestion() != null) showMealSuggestion();
            activity.button(historyPanel, R.id.meal_photo_history_hide, R.string.meal_photo_history_hide, false, () -> {
                historyHidden = true;
                historySelection++;
                refreshHistoryControls();
            });
        }
        historyPanel.setVisibility(historyPanel.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        for (RowControls control : controls) refreshChoice(control);
    }

    private void showMealSuggestion() {
        var meal = history.suggestion().meal();
        if (wholeMeal(meal).available()) {
            Button button = activity.button(historyPanel, R.id.meal_photo_history_meal,
                    R.string.meal_photo_history_meal, false, () -> previewHistoryMeal(meal));
            button.setText(activity.getString(R.string.meal_photo_history_meal_date, meal.entry().day()));
        } else {
            activity.text(historyPanel, activity.getString(R.string.meal_photo_history_whole_unavailable), false);
        }
    }

    private List<Choice> choices(Portion portion) {
        if (history == null || historyHidden || !portion.included) return List.of();
        return history.choices(portion.name, portion.candidate.kind());
    }

    private void refreshChoice(RowControls control) {
        control.historyChoice().setVisibility(choices(control.portion()).isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void reviewRow(Portion row, int index) {
        LinearLayout card = new LinearLayout(activity);
        Foundation.card(card);
        Foundation.add(activity.page, card, R.dimen.space_medium);
        CheckBox include = new CheckBox(activity);
        include.setText(activity.getString(R.string.meal_photo_include, index,
                activity.getString(kindLabel(row.candidate.kind()))));
        include.setMinimumHeight(Foundation.size(activity, R.dimen.touch));
        include.setChecked(row.included);
        include.setSaveEnabled(false);
        Foundation.add(card, include, R.dimen.space_small);
        int question = switch (row.candidate.question()) {
            case NONE -> 0;
            case NAME -> R.string.meal_photo_question_name;
            case AMOUNT -> R.string.meal_photo_question_amount;
            case BOTH -> R.string.meal_photo_question_both;
        };
        if (question != 0 && !row.history) activity.text(card, activity.getString(question), false);
        if (row.history) activity.text(card, activity.getString(R.string.meal_photo_history_selected), false);
        EditText name = field(card, R.id.meal_photo_review_name, R.string.meal_food_name, row.name,
                false, row.history ? MealPhotoResult.HISTORY_NAME_LIMIT : 60);
        Button sauce = activity.button(card, R.id.meal_photo_sauce, R.string.meal_photo_sauce,
                false, () -> chooseSauce(name));
        Button basis = activity.button(card, R.id.meal_photo_review_basis, R.string.meal_basis_label,
                false, () -> chooseBasis(row));
        Button choose = activity.button(card, R.id.meal_photo_history_choice, R.string.meal_photo_history_choice,
                false, () -> chooseHistory(row));
        for (Button minor : new Button[]{sauce, basis, choose}) EntryStyle.quiet(minor);
        RowControls rowControls = new RowControls(row, choose);
        controls.add(rowControls);
        Runnable refreshName = () -> {
            var role = MealPhotoHistory.role(row.name, row.candidate.kind());
            sauce.setVisibility(role == MealPhotoHistory.Role.SAUCE ? View.VISIBLE : View.GONE);
            basis.setVisibility(Basis.grams(row.unit)
                    && (role == MealPhotoHistory.Role.GRAIN || row.basis != Basis.UNSPECIFIED)
                    ? View.VISIBLE : View.GONE);
            basis.setText(activity.getString(R.string.meal_basis_button, activity.getString(basisLabel(row.basis))));
        };
        refreshName.run();
        watch(name, value -> {
            row.name = value;
            edited();
            refreshName.run();
            refreshHistoryControls();
        });
        include.setOnCheckedChangeListener((v, checked) -> {
            row.included = checked;
            edited();
            refreshHistoryControls();
        });

        TextView portion = activity.text(card, "", false);
        Runnable refresh = () -> {
            BigDecimal amount = row.amount();
            portion.setText(amount == null ? activity.getString(R.string.meal_photo_need_amount)
                    : activity.getString(R.string.meal_photo_eaten, quantity(amount, row.unit, row.basis)));
        };
        refresh.run();
        LinearLayout amounts = new LinearLayout(activity);
        amounts.setOrientation(LinearLayout.VERTICAL);
        if (row.candidate.visible() != null && !row.measured) {
            activity.text(amounts, activity.getString(R.string.meal_photo_visible, row.candidate.visible().toPlainString()), false);
            watch(field(amounts, View.NO_ID, R.string.meal_photo_share, row.share, true, 3), value -> {
                row.share = value;
                edited();
                refresh.run();
            });
            watch(field(amounts, View.NO_ID, R.string.meal_photo_left, row.leftover, true, 3), value -> {
                row.leftover = value;
                edited();
                refresh.run();
            });
        }
        int directLabel = Basis.grams(row.unit) ? R.string.meal_photo_direct : R.string.meal_photo_history_direct;
        watch(field(amounts, R.id.meal_photo_review_amount, directLabel, row.direct,
                true, row.history ? MealPhotoResult.HISTORY_AMOUNT_LIMIT : 9), value -> {
            row.direct = value;
            edited();
            refresh.run();
        });
        if (!row.adjusting) {
            Button adjust = activity.button(card, R.id.meal_photo_review_adjust, R.string.meal_photo_adjust, false, () -> {
                row.adjusting = true;
                amounts.setVisibility(View.VISIBLE);
            });
            EntryStyle.quiet(adjust);
            amounts.addOnLayoutChangeListener((view, a, b, c, d, e, f, g, h) -> {
                if (row.adjusting) adjust.setVisibility(View.GONE);
            });
        }
        Foundation.add(card, amounts, R.dimen.space_small);
        amounts.setVisibility(row.adjusting ? View.VISIBLE : View.GONE);
        if (row.added) {
            Button remove = activity.button(card, View.NO_ID, R.string.meal_photo_remove, false, () -> {
                portions.remove(row);
                edited();
                render();
            });
            EntryStyle.quiet(remove);
            remove.setTextColor(activity.getColor(R.color.error));
            remove.setContentDescription(activity.getString(R.string.meal_food_remove, index));
        }
    }

    private void chooseSauce(EditText name) {
        int[] options = { R.string.meal_photo_ketchup, R.string.meal_photo_sriracha, R.string.meal_photo_gochujang,
                R.string.meal_photo_sauce_custom };
        String[] labels = new String[options.length];
        for (int i = 0; i < labels.length; i++) labels[i] = activity.getString(options[i]);
        showPicker(new AlertDialog.Builder(activity).setTitle(R.string.meal_photo_sauce)
                .setItems(labels, (dialog, which) -> {
                    if (picker != dialog) return;
                    if (which == labels.length - 1) {
                        name.requestFocus();
                        name.selectAll();
                        name.post(() -> activity.getSystemService(android.view.inputmethod.InputMethodManager.class)
                                .showSoftInput(name, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));
                    } else name.setText(labels[which]);
                }).setNegativeButton(R.string.meal_cancel, null));
    }

    private void chooseBasis(Portion row) {
        showPicker(new AlertDialog.Builder(activity).setTitle(R.string.meal_basis_label)
                .setSingleChoiceItems(basisLabels(activity), row.basis.ordinal(), (dialog, which) -> {
                    if (picker != dialog) return;
                    dialog.dismiss();
                    Basis next = Basis.values()[which];
                    if (next == row.basis) return;
                    row.basis = next;
                    row.direct = "";
                    row.measured = true;
                    row.adjusting = true;
                    edited();
                    render();
                    issue.setText(R.string.meal_photo_reenter_grams);
                }).setNegativeButton(R.string.meal_cancel, null));
    }

    private void chooseHistory(Portion portion) {
        List<Choice> options = choices(portion);
        if (options.isEmpty()) return;
        long revision = historyRevision;
        String[] labels = options.stream().map(choice -> {
            Row row = MealPhotoHistory.row(choice.food());
            String description = describe(row);
            return choice.meals() == 0 ? description
                    : activity.getString(R.string.meal_photo_history_frequency, description, choice.meals());
        }).toArray(String[]::new);
        showPicker(new AlertDialog.Builder(activity).setTitle(R.string.meal_photo_history_choice)
                .setItems(labels, (dialog, which) -> {
                    if (picker != dialog) return;
                    Row selected = MealPhotoHistory.row(options.get(which).food());
                    if (collision(portion, selected.name())) {
                        issue.setText(R.string.meal_photo_history_duplicate);
                        return;
                    }
                    verifyChoice(revision, () -> {
                        if (!portions.contains(portion) || !portion.included || collision(portion, selected.name())) return;
                        portion.selectHistory(selected);
                        edited();
                        render();
                    });
                }).setNegativeButton(R.string.meal_cancel, null));
    }

    private MealPhotoHistory.HistoryMeal wholeMeal(MealLog.Meal meal) {
        Set<String> existing = new HashSet<>();
        int reserved = 0;
        for (Portion portion : portions) {
            if (!portion.added) continue;
            reserved++;
            if (portion.included) existing.add(MealPhotoHistory.key(portion.name));
        }
        return MealPhotoHistory.wholeMeal(meal, existing, reserved);
    }

    private void previewHistoryMeal(MealLog.Meal meal) {
        var proposal = wholeMeal(meal);
        if (!proposal.available()) return;
        long revision = historyRevision;
        long previewEdits = edits;
        List<String> replaced = new ArrayList<>();
        for (Portion portion : portions) {
            if (!portion.added && portion.included && !MealLog.clean(portion.name).isEmpty()) {
                replaced.add(MealLog.clean(portion.name));
            }
        }
        List<String> details = new ArrayList<>();
        if (!replaced.isEmpty()) {
            details.add(activity.getString(R.string.meal_photo_history_replaces, String.join(", ", replaced)));
        }
        details.add(activity.getString(R.string.meal_photo_history_preview, meal.entry().day()));
        for (Row row : proposal.rows()) details.add(describe(row));
        if (proposal.skipped() > 0) details.add(activity.getString(R.string.meal_photo_history_skipped, proposal.skipped()));
        showPicker(new AlertDialog.Builder(activity).setTitle(R.string.meal_photo_history_meal)
                .setMessage(String.join("\n", details))
                .setPositiveButton(R.string.meal_photo_history_replace, (dialog, which) -> {
                    if (picker != dialog || previewEdits != edits) return;
                    verifyChoice(revision, () -> {
                        portions.removeIf(portion -> !portion.added);
                        List<Portion> replacement = proposal.rows().stream().map(Portion::new)
                                .collect(java.util.stream.Collectors.toList());
                        portions.addAll(0, replacement);
                        edited();
                        render();
                        if (proposal.skipped() > 0) {
                            issue.setText(activity.getString(R.string.meal_photo_history_skipped, proposal.skipped()));
                        }
                    });
                }).setNegativeButton(R.string.meal_cancel, null));
    }

    private void verifyChoice(long revision, Runnable apply) {
        long operation = ++historySelection, version = edits;
        activity.verifyHistory(this, revision, valid -> {
            if (closed || historyHidden || operation != historySelection) return;
            if (valid && version == edits && revision == historyRevision) {
                apply.run();
            } else {
                history = null;
                historyRevision = -1;
                historyMessage = R.string.meal_photo_history_changed;
                refreshHistoryControls();
                activity.loadHistory(this, candidates);
                issue.setText(R.string.meal_photo_history_changed);
            }
        });
    }

    private boolean collision(Portion target, String name) {
        String key = MealPhotoHistory.key(name);
        return portions.stream().anyMatch(portion -> portion != target && portion.included
                && key.equals(MealPhotoHistory.key(portion.name)));
    }

    private void apply() {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < portions.size(); i++) {
            Portion portion = portions.get(i);
            if (!portion.included) continue;
            Row row = portion.row();
            if (!MealPhotoResult.validRow(row)) {
                issue.setText(activity.getString(R.string.meal_photo_row_invalid, i + 1));
                issue.requestFocus();
                return;
            }
            if (row.fromHistory() && collision(portion, row.name())) {
                issue.setText(R.string.meal_photo_history_duplicate);
                return;
            }
            rows.add(row);
        }
        if (rows.isEmpty()) {
            issue.setText(R.string.meal_photo_select_rows);
            return;
        }
        activity.transfer(this, rows);
    }

    private void edited() {
        edits++;
        issue.setText("");
    }

    private void addRow() {
        Kind[] kinds = Kind.values();
        String[] labels = new String[kinds.length];
        for (int i = 0; i < labels.length; i++) labels[i] = activity.getString(kindLabel(kinds[i]));
        showPicker(new AlertDialog.Builder(activity).setTitle(R.string.meal_food_add).setItems(labels, (dialog, which) -> {
            if (picker != dialog) return;
            portions.add(new Portion(new Candidate(which == 0 ? "" : labels[which], kinds[which],
                    null, false, false, false), true));
            edited();
            render();
        }).setNegativeButton(R.string.meal_cancel, null));
    }

    private void showPicker(AlertDialog.Builder builder) {
        if (closed || picker != null) return;
        historySelection++;
        AlertDialog next = builder.create();
        picker = next;
        next.setOnDismissListener(dialog -> {
            if (picker == next) picker = null;
        });
        next.show();
    }

    void close() {
        closed = true;
        if (picker != null) picker.dismiss();
        picker = null;
        portions.clear();
        controls.clear();
        history = null;
    }

    private String describe(Row row) {
        return activity.getString(R.string.meal_photo_history_portion, row.name(), quantity(row.amount(), row.unit(), row.basis()));
    }

    private String quantity(BigDecimal amount, String unit, Basis basis) {
        String value = activity.getString(R.string.meal_quantity, amount.toPlainString(), unit);
        return basis == Basis.UNSPECIFIED ? value
                : activity.getString(R.string.meal_quantity_basis, value, activity.getString(basisLabel(basis)));
    }

    static int basisLabel(Basis basis) {
        return switch (basis) {
            case UNSPECIFIED -> R.string.meal_basis_unspecified;
            case DRY -> R.string.meal_basis_dry;
            case COOKED -> R.string.meal_basis_cooked;
        };
    }

    static String[] basisLabels(android.content.Context context) {
        Basis[] values = Basis.values();
        String[] names = new String[values.length];
        for (int i = 0; i < values.length; i++) names[i] = context.getString(basisLabel(values[i]));
        return names;
    }

    private int kindLabel(Kind kind) {
        return switch (kind) {
            case FOOD -> R.string.meal_photo_kind_food;
            case OIL -> R.string.meal_photo_kind_oil;
            case SAUCE -> R.string.meal_photo_kind_sauce;
            case BROTH -> R.string.meal_photo_kind_broth;
        };
    }

    private EditText field(LinearLayout parent, int id, int hint, String initial, boolean number, int length) {
        EditText input = new EditText(activity);
        TextView label = activity.text(parent, activity.getString(hint), false);
        input.setId(id == View.NO_ID ? View.generateViewId() : id);
        label.setLabelFor(input.getId());
        input.setSaveEnabled(false);
        input.setSingleLine(true);
        input.setInputType(number ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                : InputType.TYPE_CLASS_TEXT);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        input.setText(initial);
        Foundation.add(parent, input, R.dimen.space_small);
        return input;
    }

    private static void watch(EditText input, Consumer<String> change) {
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence v, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence v, int start, int before, int count) { change.accept(v.toString()); }
            @Override public void afterTextChanged(Editable value) {}
        });
    }
}
