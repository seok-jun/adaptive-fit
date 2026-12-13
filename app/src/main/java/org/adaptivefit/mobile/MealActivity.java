package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import org.adaptivefit.mobile.MealLog.Entry;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Meal;
import org.adaptivefit.mobile.MealLog.Slot;

public final class MealActivity extends AppThemeActivity {
    private static final ExecutorService DATABASE = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] SLOT_LABELS = {R.string.meal_breakfast, R.string.meal_lunch,
            R.string.meal_dinner, R.string.meal_snack};

    // Holds only in-memory UI state across configuration changes. All mutations are on the main thread.
    private static final class Screen {
        LocalDate day = MealLog.localDay(Instant.now(), ZoneId.systemDefault());
        MealLog.Day listing;
        Draft draft;
        boolean editorOpen;
        boolean readFailed;
        long readGeneration;
        Notice notice;
        Write pending;
        Write unchecked;
        MealActivity owner;

        void redraw() {
            if (owner != null) owner.render();
        }
    }

    private static final class Draft {
        final LocalDate origin;
        final long id;
        final long revision;
        final List<FoodInput> rows = new ArrayList<>();
        LocalDate day;
        Slot slot;
        ZoneId zone;
        Instant created;
        boolean stale;
        int invalidRow = -1;

        Draft(LocalDate origin, long revision, Meal meal) {
            this.origin = origin;
            this.revision = revision;
            id = meal == null ? 0 : meal.id();
            day = origin;
            slot = meal == null ? Slot.BREAKFAST : meal.entry().slot();
            if (meal == null) rows.add(FoodInput.blank());
            else for (Food food : meal.entry().foods()) rows.add(FoodInput.from(food));
        }
    }

    private record Notice(int message, LocalDate day) {}
    private record Write(long id, long revision, Entry entry, ZoneId zone, Instant created, LocalDate origin) {
        boolean deleting() { return entry == null; }
    }

    private Screen screen;
    private MealStore store;
    private int viewGeneration;
    private AlertDialog dialog;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Object retained = getLastNonConfigurationInstance();
        screen = retained instanceof Screen existing ? existing : new Screen();
        screen.owner = this;
        store = new MealStore(getApplicationContext());
        TopLevelTabs.registerBack(this, this::back);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onPause() {
        dismissDialog();
        super.onPause();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (TopLevelTabs.firstScreen(intent)) showListing();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return screen;
    }

    @Override protected void onDestroy() {
        dismissDialog();
        if (screen.owner == this) screen.owner = null;
        super.onDestroy();
    }

    @SuppressLint("GestureBackNavigation") // API 33+ uses the registered callback.
    @Override public void onBackPressed() {
        back();
    }

    private void back() {
        if (screen.editorOpen) showListing();
        else TopLevelTabs.back(this, TopLevelTabs.Tab.MEAL, false, () -> {});
    }

    private void showListing() {
        hideKeyboard();
        screen.editorOpen = false;
        render();
    }

    private boolean busy() {
        return screen.pending != null;
    }

    private void refresh() {
        if (busy()) return;
        if (screen.unchecked != null) {
            checkWrite();
            return;
        }
        Screen target = screen;
        MealStore database = store;
        LocalDate day = target.day;
        Draft draft = target.draft;
        long generation = ++target.readGeneration;
        target.listing = null;
        target.readFailed = false;
        target.redraw();
        DATABASE.execute(() -> {
            MealLog.Day listing;
            MealStore.Status status = null;
            try {
                listing = database.day(day);
                if (draft != null && draft.id != 0 && draft.revision != listing.revision()) {
                    status = database.status(draft.id);
                }
            } catch (RuntimeException failure) {
                listing = null;
            }
            MealLog.Day result = listing;
            MealStore.Status known = status;
            MAIN.post(() -> {
                if (target.readGeneration != generation) return;
                target.listing = result;
                target.readFailed = result == null;
                if (result != null && draft != null && target.draft == draft && draft.revision != result.revision()) {
                    stale(target, draft.id, draft.origin, known);
                }
                target.redraw();
            });
        });
    }

    private void navigate(LocalDate next) {
        screen.day = next;
        if (screen.draft == null) screen.notice = null;
        refresh();
    }

    private void openEditor(Meal meal) {
        if (screen.listing == null || screen.draft != null || busy()) return;
        screen.notice = null;
        screen.draft = new Draft(screen.day, screen.listing.revision(), meal);
        screen.editorOpen = true;
        render();
    }

    private void cancelDraft() {
        Draft draft = screen.draft;
        if (draft == null || busy()) return;
        hideKeyboard();
        screen.draft = null;
        screen.editorOpen = false;
        screen.notice = null;
        screen.unchecked = null;
        navigate(draft.origin);
    }

    private void save(Draft draft) {
        if (busy() || screen.listing == null || screen.draft != draft || draft.stale || screen.unchecked != null) return;
        List<Food> foods = new ArrayList<>();
        for (int index = 0; index < draft.rows.size(); index++) {
            FoodInput row = draft.rows.get(index);
            if (row.invalidField() != null) {
                draft.invalidRow = index;
                render();
                return;
            }
            foods.add(row.confirmedFood());
        }
        draft.invalidRow = -1;
        if (draft.zone == null) {
            draft.zone = ZoneId.systemDefault();
            draft.created = Instant.now();
        }
        hideKeyboard();
        perform(new Write(draft.id, draft.revision, new Entry(draft.day, draft.slot, foods),
                draft.zone, draft.created, draft.origin));
    }

    private void confirmDelete(Meal meal) {
        if (busy() || screen.listing == null || screen.draft != null) return;
        long revision = screen.listing.revision();
        LocalDate day = screen.day;
        AlertDialog confirm = new AlertDialog.Builder(this)
                .setTitle(R.string.meal_delete_title)
                .setMessage(getString(R.string.meal_delete_message, day, slotLabel(meal.entry().slot()), foods(meal)))
                .setNegativeButton(R.string.meal_cancel, null)
                .setPositiveButton(R.string.meal_delete, (source, which) -> {
                    if (dialog != source || busy() || screen.listing == null || screen.draft != null
                            || screen.listing.revision() != revision || !screen.day.equals(day)) return;
                    perform(new Write(meal.id(), revision, null, null, null, day));
                }).create();
        present(confirm);
    }

    private void perform(Write request) {
        Screen target = screen;
        MealStore database = store;
        target.pending = request;
        target.notice = null;
        ++target.readGeneration;
        render();
        DATABASE.execute(() -> {
            try {
                if (request.deleting()) database.delete(request.revision(), request.id());
                else if (request.id() == 0) database.create(request.revision(), request.entry(), request.zone(), request.created());
                else database.update(request.revision(), request.id(), request.entry());
            } catch (RuntimeException failure) {
                inspect(target, database, request, failure instanceof MealStore.Conflict);
                return;
            }
            MAIN.post(() -> {
                if (target.pending != request) return;
                target.pending = null;
                target.draft = null;
                target.editorOpen = false;
                target.day = request.deleting() ? request.origin() : request.entry().day();
                target.listing = null;
                if (target.owner != null) target.owner.refresh();
            });
        });
    }

    private void checkWrite() {
        Screen target = screen;
        MealStore database = store;
        Write request = target.unchecked;
        target.unchecked = null;
        target.pending = request;
        render();
        DATABASE.execute(() -> inspect(target, database, request, false));
    }

    private static void inspect(Screen target, MealStore database, Write request, boolean conflict) {
        MealStore.Status status;
        try {
            status = database.status(request.id());
        } catch (RuntimeException failure) {
            status = null;
        }
        MealStore.Status result = status;
        MAIN.post(() -> {
            if (target.pending != request) return;
            target.pending = null;
            if (result == null) {
                target.unchecked = request;
                target.notice = new Notice(R.string.meal_write_check, null);
                target.redraw();
                return;
            }
            if (conflict || request.revision() != result.revision()
                    || (request.id() != 0 && result.meal() == null)) {
                stale(target, request.id(), request.origin(), result);
            } else {
                target.notice = new Notice(R.string.meal_write_failed, null);
            }
            if (target.owner != null) target.owner.refresh();
        });
    }

    private static void stale(Screen target, long id, LocalDate origin, MealStore.Status known) {
        if (id != 0 && known != null && known.meal() == null) {
            target.notice = new Notice(R.string.meal_deleted, null);
            target.draft = null;
            target.editorOpen = false;
            return;
        }
        LocalDate destination = known == null || known.meal() == null ? origin : known.meal().entry().day();
        target.notice = destination.equals(origin) ? new Notice(R.string.meal_conflict, null)
                : new Notice(R.string.meal_moved, destination);
        if (target.draft != null) target.draft.stale = true;
    }

    private void render() {
        ++viewGeneration;
        dismissDialog();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setId(R.id.meal_screen);
        scroll.setSaveFromParentEnabled(false);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        LinearLayout page = column();
        Foundation.pad(page, R.dimen.page_margin);
        page.setFocusableInTouchMode(true);
        scroll.addView(page);
        if (screen.editorOpen && screen.draft != null) {
            page.setId(R.id.meal_editor);
            editor(page, screen.draft, scroll);
        } else {
            page.setId(R.id.meal_list);
            listing(page);
        }
        TopLevelTabs.show(this, scroll, TopLevelTabs.Tab.MEAL, this::showListing);
    }

    private void listing(LinearLayout page) {
        title(page, R.string.meal_title);
        LinearLayout dates = new LinearLayout(this);
        dates.setBaselineAligned(false);
        Button previous = button(R.id.meal_previous, "‹", false, !busy() && screen.unchecked == null,
                () -> navigate(screen.day.minusDays(1)));
        previous.setContentDescription(getString(R.string.meal_previous));
        dates.addView(previous, new LinearLayout.LayoutParams(-2, -2));
        Button date = dateButton(R.id.meal_list_date, screen.day, !busy() && screen.unchecked == null, this::navigate);
        dates.addView(date, new LinearLayout.LayoutParams(0, -2, 1));
        Button next = button(R.id.meal_next, "›", false, !busy() && screen.unchecked == null,
                () -> navigate(screen.day.plusDays(1)));
        next.setContentDescription(getString(R.string.meal_next));
        dates.addView(next, new LinearLayout.LayoutParams(-2, -2));
        add(page, dates);
        action(page, R.id.meal_today, R.string.meal_today, false, !busy() && screen.unchecked == null,
                () -> navigate(LocalDate.now()));
        status(page);

        if (screen.draft != null) {
            Draft draft = screen.draft;
            LinearLayout card = card(page);
            label(card, getString(R.string.meal_draft, draft.day, slotLabel(draft.slot)));
            action(card, R.id.meal_resume, R.string.meal_resume, true, !busy(), () -> {
                screen.editorOpen = true;
                render();
            });
            action(card, R.id.meal_cancel, R.string.meal_cancel, false, !busy(), this::cancelDraft);
        } else {
            action(page, R.id.meal_add, R.string.meal_add, true, screen.listing != null && !busy()
                    && screen.unchecked == null, () -> openEditor(null));
        }
        if (screen.listing == null) return;
        if (screen.listing.meals().isEmpty()) label(page, getString(R.string.meal_empty));
        for (Meal meal : screen.listing.meals()) {
            LinearLayout card = card(page);
            card.setId(R.id.meal_item);
            TextView slot = Foundation.text(this, R.style.FitHeading, true);
            slot.setText(slotLabel(meal.entry().slot()));
            add(card, slot);
            label(card, foods(meal));
            if (meal.entry().foods().stream().anyMatch(food -> food.nutrients().hasUnknown())) {
                label(card, getString(R.string.meal_food_unknown));
            }
            boolean enabled = screen.draft == null && !busy() && screen.unchecked == null;
            Button edit = action(card, R.id.meal_edit, R.string.meal_edit, false, enabled, () -> openEditor(meal));
            Button delete = action(card, R.id.meal_delete, R.string.meal_delete, false, enabled, () -> confirmDelete(meal));
            String foodNames = TextUtils.join(", ", meal.entry().foods().stream().map(Food::name).toArray());
            edit.setContentDescription(getString(R.string.meal_item_action, slot.getText(), foodNames, edit.getText()));
            delete.setContentDescription(getString(R.string.meal_item_action, slot.getText(), foodNames, delete.getText()));
        }
    }

    private void editor(LinearLayout page, Draft draft, ScrollView scroll) {
        boolean editable = !busy() && !draft.stale && screen.unchecked == null;
        title(page, draft.id == 0 ? R.string.meal_add : R.string.meal_edit_title);
        status(page);
        label(page, getString(R.string.meal_date_label));
        add(page, dateButton(R.id.meal_edit_date, draft.day, editable, day -> {
            draft.day = day;
            render();
        }));
        label(page, getString(R.string.meal_slot_label));
        Spinner slot = new Spinner(this);
        slot.setId(R.id.meal_slot);
        slot.setSaveEnabled(false);
        slot.setContentDescription(getString(R.string.meal_slot_label));
        slot.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        String[] labels = new String[SLOT_LABELS.length];
        for (Slot value : Slot.values()) labels[value.ordinal()] = slotLabel(value);
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        slot.setAdapter(adapter);
        slot.setSelection(draft.slot.ordinal());
        slot.setEnabled(editable);
        int generation = viewGeneration;
        slot.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View item, int position, long id) {
                if (viewGeneration == generation && editable) draft.slot = Slot.values()[position];
            }

            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        add(page, slot);
        if (draft.invalidRow >= 0) label(page, getString(R.string.meal_form_error, draft.invalidRow + 1));
        for (int index = 0; index < draft.rows.size(); index++) {
            foodFields(page, draft, index, editable, scroll);
        }
        action(page, R.id.meal_food_add, R.string.meal_food_add, false, editable, () -> {
            draft.rows.add(FoodInput.blank());
            render();
        });
        action(page, R.id.meal_save, R.string.meal_save, true, editable && screen.listing != null, () -> save(draft));
        action(page, R.id.meal_cancel, R.string.meal_cancel, false, !busy(), this::cancelDraft);
    }

    private void foodFields(LinearLayout page, Draft draft, int index, boolean editable, ScrollView scroll) {
        FoodInput row = draft.rows.get(index);
        LinearLayout card = card(page);
        TextView heading = Foundation.text(this, R.style.FitHeading, true);
        heading.setText(getString(R.string.meal_food_number, index + 1));
        add(card, heading);
        EditText name = field(card, R.id.meal_food_name, R.string.meal_food_name, row.name(), index, false, editable);
        EditText amount = field(card, R.id.meal_food_amount, R.string.meal_food_amount, row.amount(), index, true, editable);
        EditText unit = field(card, R.id.meal_food_unit, R.string.meal_food_unit, row.unit(), index, false, editable);
        TextView changed = label(card, getString(R.string.meal_food_snapshot_change));
        changed.setVisibility(row.changesOriginal() ? View.VISIBLE : View.GONE);
        int generation = viewGeneration;
        Runnable capture = () -> {
            if (generation != viewGeneration) return;
            FoodInput current = new FoodInput(name.getText().toString(), amount.getText().toString(),
                    unit.getText().toString(), row.original());
            draft.rows.set(index, current);
            changed.setVisibility(current.changesOriginal() ? View.VISIBLE : View.GONE);
        };
        for (EditText input : new EditText[]{name, amount, unit}) {
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                    input.setError(null);
                    capture.run();
                }
                @Override public void afterTextChanged(Editable value) {}
            });
        }
        MealLog.Field invalid = draft.invalidRow == index ? row.invalidField() : null;
        if (invalid != null) {
            EditText incorrect = switch (invalid) {
                case NAME -> name;
                case AMOUNT -> amount;
                case UNIT -> unit;
            };
            int error = switch (invalid) {
                case NAME -> R.string.meal_food_name_error;
                case AMOUNT -> R.string.meal_food_amount_error;
                case UNIT -> R.string.meal_food_unit_error;
            };
            label(card, getString(error));
            incorrect.setError(getString(error));
            scroll.post(() -> {
                if (viewGeneration == generation) scroll.smoothScrollTo(0, card.getTop());
            });
        }
        if (draft.rows.size() > 1) {
            add(card, button(R.id.meal_food_remove, getString(R.string.meal_food_remove, index + 1), false,
                    editable, () -> {
                        draft.rows.remove(index);
                        draft.invalidRow = -1;
                        render();
                    }));
        }
    }

    private EditText field(LinearLayout page, int id, int prompt, String value, int index, boolean numeric, boolean enabled) {
        EditText input = new EditText(this);
        input.setId(id);
        input.setSingleLine(true);
        input.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        input.setSaveFromParentEnabled(false);
        input.setEnabled(enabled);
        input.setHint(prompt);
        input.setContentDescription(getString(R.string.meal_food_accessibility, index + 1, getString(prompt)));
        input.setText(value);
        input.setMinHeight(Foundation.size(this, R.dimen.touch));
        add(page, input);
        return input;
    }

    private void status(LinearLayout page) {
        Notice notice = screen.notice;
        if (busy()) {
            label(page, getString(R.string.meal_writing)).setId(R.id.meal_notice);
        } else {
            if (notice != null) {
                String message = notice.day() == null ? getString(notice.message()) : getString(notice.message(), notice.day());
                label(page, message).setId(R.id.meal_notice);
            }
            if (screen.unchecked != null || screen.readFailed) {
                if (screen.readFailed) label(page, getString(R.string.meal_load_failed));
                action(page, R.id.meal_retry, R.string.meal_retry, false, true, this::refresh);
            } else if (screen.listing == null) {
                label(page, getString(R.string.meal_loading));
            }
        }
    }

    private Button dateButton(int id, LocalDate day, boolean enabled, Consumer<LocalDate> selected) {
        Button date = button(id, day.toString(), false, enabled, () -> chooseDate(day, selected));
        date.setContentDescription(getString(R.string.meal_date, day));
        return date;
    }

    private void chooseDate(LocalDate day, Consumer<LocalDate> selected) {
        hideKeyboard();
        DatePickerDialog picker = new DatePickerDialog(this, null,
                day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
        picker.setOnDateSetListener((view, year, month, date) -> {
            if (dialog == picker && !busy()) selected.accept(LocalDate.of(year, month + 1, date));
        });
        present(picker);
    }

    private void present(AlertDialog next) {
        dismissDialog();
        dialog = next;
        next.setOnDismissListener(ignored -> {
            if (dialog == next) dialog = null;
        });
        next.show();
    }

    private void dismissDialog() {
        AlertDialog previous = dialog;
        dialog = null;
        if (previous != null) previous.dismiss();
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    private String slotLabel(Slot slot) {
        return getString(SLOT_LABELS[slot.ordinal()]);
    }

    private String foods(Meal meal) {
        List<String> lines = new ArrayList<>();
        for (Food food : meal.entry().foods()) {
            lines.add(getString(R.string.meal_food_display, food.name(), food.amount().toPlainString(), food.unit()));
        }
        return TextUtils.join("\n", lines);
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout card = column();
        Foundation.card(card);
        add(parent, card);
        return card;
    }

    private void title(LinearLayout page, int resource) {
        TextView title = Foundation.text(this, R.style.FitTitle, true);
        title.setText(resource);
        add(page, title);
    }

    private TextView label(LinearLayout page, String text) {
        TextView label = Foundation.text(this, R.style.FitBody, false);
        label.setText(text);
        add(page, label);
        return label;
    }

    private Button action(LinearLayout page, int id, int text, boolean primary, boolean enabled, Runnable click) {
        Button button = button(id, getString(text), primary, enabled, click);
        add(page, button);
        return button;
    }

    private Button button(int id, String text, boolean primary, boolean enabled, Runnable click) {
        Button button = new Button(this);
        button.setId(id);
        button.setText(text);
        button.setEnabled(enabled);
        Foundation.setAction(button, primary, R.style.FitLabel, R.dimen.touch);
        int generation = viewGeneration;
        button.setOnClickListener(view -> {
            if (generation == viewGeneration && view.isEnabled()) click.run();
        });
        return button;
    }

    private void add(LinearLayout page, View view) {
        Foundation.add(page, view, R.dimen.space_small);
    }
}
