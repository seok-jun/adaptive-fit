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
import android.widget.TextView;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class MealPhotoReview {
    private static final class Portion {
        final MealPhotoResult.Candidate candidate;
        final boolean fromPhoto;
        String name, direct = "", share = "100", leftover = "0";
        boolean included = true;
        boolean adjusting;

        Portion(MealPhotoResult.Candidate candidate, boolean fromPhoto) {
            this.candidate = candidate;
            this.fromPhoto = fromPhoto;
            this.name = candidate.name();
            MealPhotoResult.Question question = candidate.question();
            adjusting = candidate.visible() == null || question == MealPhotoResult.Question.AMOUNT
                    || question == MealPhotoResult.Question.BOTH;
        }

        BigDecimal amount() {
            if (!direct.trim().isEmpty()) return MealPhotoResult.grams(direct.trim());
            if (!share.matches("[0-9]{1,3}") || !leftover.matches("[0-9]{1,3}")) return null;
            return MealPhotoResult.eaten(candidate.visible(), Integer.parseInt(share), Integer.parseInt(leftover), "");
        }

        MealPhotoResult.Row row() {
            BigDecimal amount = amount();
            boolean corrected = fromPhoto && (!name.trim().equals(candidate.name())
                    || (amount != null && (candidate.visible() == null || amount.compareTo(candidate.visible()) != 0)));
            return new MealPhotoResult.Row(name.trim(), amount, fromPhoto, corrected);
        }
    }

    private final MealPhotoActivity activity;
    private final List<Portion> portions = new ArrayList<>();
    private AlertDialog picker;
    private boolean closed;

    MealPhotoReview(MealPhotoActivity activity, List<MealPhotoResult.Candidate> candidates) {
        this.activity = activity;
        for (MealPhotoResult.Candidate candidate : candidates) portions.add(new Portion(candidate, true));
    }

    void render() {
        if (closed) return;
        activity.show(R.string.meal_photo_review, true);
        LinearLayout page = activity.page;
        activity.text(page, activity.getString(R.string.meal_photo_review_help), false);
        TextView issue = activity.text(page, "", false);
        issue.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        for (int i = 0; i < portions.size(); i++) reviewRow(portions.get(i), i + 1);
        if (portions.size() < MealPhotoResult.MAX_ROWS) {
            activity.button(page, View.NO_ID, R.string.meal_food_add, false, this::addRow);
        }
        activity.button(page, R.id.meal_photo_apply, R.string.meal_photo_apply, true, () -> apply(issue));
        activity.manual();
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
        include.setOnCheckedChangeListener((v, checked) -> row.included = checked);
        Foundation.add(card, include, R.dimen.space_small);
        int question = switch (row.candidate.question()) {
            case NONE -> 0;
            case NAME -> R.string.meal_photo_question_name;
            case AMOUNT -> R.string.meal_photo_question_amount;
            case BOTH -> R.string.meal_photo_question_both;
        };
        if (question != 0) activity.text(card, activity.getString(question), false);
        field(card, R.string.meal_food_name, row.name, false, 60, value -> row.name = value);
        TextView portion = activity.text(card, "", false);
        Runnable refresh = () -> {
            BigDecimal amount = row.amount();
            portion.setText(amount == null ? activity.getString(R.string.meal_photo_need_amount)
                    : activity.getString(R.string.meal_photo_eaten, amount.toPlainString()));
        };
        refresh.run();
        LinearLayout amounts = new LinearLayout(activity);
        amounts.setOrientation(LinearLayout.VERTICAL);
        if (row.candidate.visible() != null) {
            activity.text(amounts, activity.getString(R.string.meal_photo_visible, row.candidate.visible().toPlainString()), false);
            field(amounts, R.string.meal_photo_share, row.share, true, 3, value -> { row.share = value; refresh.run(); });
            field(amounts, R.string.meal_photo_left, row.leftover, true, 3, value -> { row.leftover = value; refresh.run(); });
        }
        field(amounts, R.string.meal_photo_direct, row.direct, true, 9, value -> { row.direct = value; refresh.run(); });
        if (!row.adjusting) {
            Button adjust = activity.button(card, View.NO_ID, R.string.meal_photo_adjust, false,
                    () -> { row.adjusting = true; amounts.setVisibility(View.VISIBLE); });
            amounts.addOnLayoutChangeListener((view, a, b, c, d, e, f, g, h) -> {
                if (row.adjusting) adjust.setVisibility(View.GONE);
            });
        }
        Foundation.add(card, amounts, R.dimen.space_small);
        amounts.setVisibility(row.adjusting ? View.VISIBLE : View.GONE);
        if (!row.fromPhoto) {
            Button remove = activity.button(card, View.NO_ID, R.string.meal_photo_remove, false,
                    () -> { portions.remove(row); render(); });
            remove.setContentDescription(activity.getString(R.string.meal_food_remove, index));
        }
    }

    private void addRow() {
        MealPhotoResult.Kind[] kinds = MealPhotoResult.Kind.values();
        String[] labels = new String[kinds.length];
        for (int i = 0; i < labels.length; i++) labels[i] = activity.getString(kindLabel(kinds[i]));
        picker = new AlertDialog.Builder(activity).setTitle(R.string.meal_food_add).setItems(labels, (dialog, which) -> {
            portions.add(new Portion(new MealPhotoResult.Candidate(which == 0 ? "" : labels[which], kinds[which],
                    null, false, false, false), false));
            render();
        }).show();
    }

    private int kindLabel(MealPhotoResult.Kind kind) {
        return switch (kind) {
            case FOOD -> R.string.meal_photo_kind_food;
            case OIL -> R.string.meal_photo_kind_oil;
            case SAUCE -> R.string.meal_photo_kind_sauce;
            case BROTH -> R.string.meal_photo_kind_broth;
        };
    }

    private void apply(TextView issue) {
        List<MealPhotoResult.Row> rows = new ArrayList<>();
        for (int i = 0; i < portions.size(); i++) {
            if (!portions.get(i).included) continue;
            MealPhotoResult.Row row = portions.get(i).row();
            if (!MealPhotoResult.validRow(row)) {
                issue.setText(activity.getString(R.string.meal_photo_row_invalid, i + 1));
                issue.requestFocus();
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

    void close() {
        closed = true;
        if (picker != null) picker.dismiss();
        portions.clear();
    }

    private void field(LinearLayout parent, int hint, String initial, boolean number, int length,
                       Consumer<String> change) {
        EditText input = new EditText(activity);
        TextView label = activity.text(parent, activity.getString(hint), false);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setSaveEnabled(false);
        input.setSingleLine(true);
        input.setInputType(number ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                : InputType.TYPE_CLASS_TEXT);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        input.setText(initial);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence v, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence v, int start, int before, int count) { change.accept(v.toString()); }
            @Override public void afterTextChanged(Editable value) {}
        });
        Foundation.add(parent, input, R.dimen.space_small);
    }
}
