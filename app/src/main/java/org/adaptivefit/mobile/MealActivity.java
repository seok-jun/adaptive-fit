package org.adaptivefit.mobile;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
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

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import org.adaptivefit.mobile.MealIntake.Nutrient;
import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealLog.DayCompletion;
import org.adaptivefit.mobile.MealLog.Entry;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Meal;
import org.adaptivefit.mobile.MealLog.Nutrients;
import org.adaptivefit.mobile.MealLog.Source;
import org.adaptivefit.mobile.MealLog.Slot;

public final class MealActivity extends AppThemeActivity {
    static final int MEAL_PHOTO_REQUEST = 0x3300;
    private static final String MEAL_DAY = "org.adaptivefit.mobile.MEAL_DAY";
    private static final ExecutorService DATABASE = Executors.newSingleThreadExecutor();
    private static final ExecutorService CATALOG = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] SLOT_LABELS = {R.string.meal_breakfast, R.string.meal_lunch,
            R.string.meal_dinner, R.string.meal_snack};

    // Holds only in-memory UI state across configuration changes. All mutations are on the main thread.
    private static final class Screen {
        LocalDate day = MealLog.localDay(Instant.now(), ZoneId.systemDefault());
        MealLog.Day listing;
        EnergyComparison.Expenditure expenditure;
        NutritionGoalStore.DayGoal nutritionGoal;
        NutritionGoalStore.ScheduledChange nutritionGoalSchedule;
        LocalDate requestedDay;
        Draft draft;
        boolean editorOpen;
        boolean readFailed;
        long readGeneration;
        long photoSequence;
        PhotoRequest photoRequest;
        long packageSequence;
        PackageRequest packageRequest;
        PackageComparison packageComparison;
        Notice notice;
        Mutation pending;
        Readback unchecked;
        MealActivity owner;

        void redraw() {
            if (owner != null) owner.render();
        }
    }

    private static final class Draft {
        final LocalDate origin;
        final long id;
        final long revision;
        final List<DraftFood> rows = new ArrayList<>();
        DraftFood initialPlaceholder;
        LocalDate day;
        Slot slot;
        final boolean copied;
        ZoneId zone;
        Instant created;
        boolean stale;
        int invalidRow = -1;

        Draft(LocalDate origin, long revision, Meal meal, boolean copied) {
            this.origin = origin;
            this.revision = revision;
            this.copied = copied;
            id = meal == null || copied ? 0 : meal.id();
            day = origin;
            slot = meal == null ? Slot.BREAKFAST : meal.entry().slot();
            if (meal != null) {
                for (Food food : meal.entry().foods()) rows.add(new DraftFood(FoodInput.from(food)));
            }
        }
    }

    private static final class DraftFood {
        FoodInput input;
        MealNutrition.Candidate selected;
        PackagedFood.Product packaged;
        Nutrients manualNutrition;
        int lookupRevision;
        long editRevision;
        boolean savedPackageNeedsConfirmation;
        boolean photoSuggested, photoCorrected, fromHistory;
        MealPhotoResult.Origin photoOrigin;

        DraftFood(FoodInput input) {
            this.input = input;
        }

        void update(FoodInput next) {
            boolean changedName = !MealLog.clean(input.name()).equals(MealLog.clean(next.name()));
            boolean editedUnit = !MealLog.clean(input.unit()).equals(MealLog.clean(next.unit()));
            boolean changedUnit = editedUnit && (MealNutrition.unit(input.unit()).isEmpty()
                    || !MealNutrition.unit(input.unit()).equals(MealNutrition.unit(next.unit())));
            boolean changedAmount = !MealLog.clean(input.amount()).equals(MealLog.clean(next.amount()));
            boolean changedBasis = input.basis() != next.basis();
            if (!input.equals(next)) editRevision++;
            if (photoSuggested && (changedName || changedAmount || editedUnit || changedBasis)) photoCorrected = true;
            if (changedName || editedUnit || changedAmount || changedBasis) {
                manualNutrition = null;
                if (PackagedFood.hasSource(next.original()) && next.changesOriginal()) {
                    savedPackageNeedsConfirmation = true;
                }
            }
            if (changedName || changedUnit || changedBasis) lookupRevision++;
            // Unit edits can pass through blank or partial text. Preview and save check compatibility.
            if (changedName || changedBasis) selected = null;
            if (changedName || editedUnit || changedBasis) packaged = null;
            input = next;
            if (changedBasis) discardOriginal();
        }

        boolean hasPackageSource() {
            return packaged != null || PackagedFood.hasSource(input.original());
        }

        void clearPackageSource() {
            packaged = null;
            savedPackageNeedsConfirmation = false;
            if (PackagedFood.hasSource(input.original())) discardOriginal();
        }

        Food originalProduct() {
            Food original = input.original();
            return original != null && "CATALOG".equals(original.method()) && "PRODUCT".equals(original.source().kind())
                    ? original : null;
        }

        void discardOriginal() {
            input = new FoodInput(input.name(), input.amount(), input.unit(), null, input.basis());
        }

        Nutrients manualValues() {
            if (manualNutrition != null) return manualNutrition;
            Food original = input.original();
            if (original != null && "MANUAL".equals(original.method()) && !PackagedFood.hasSource(original)
                    && !input.changesOriginal()) {
                return original.nutrients();
            }
            return Nutrients.UNKNOWN;
        }

        Food confirmedFood() {
            if (packaged != null) return packaged.confirm(input);
            Food food;
            if (selected != null) food = selected.confirm(input);
            else if (manualNutrition != null) food = input.withManualNutrition(manualNutrition);
            else food = savedPackageNeedsConfirmation ? input.withManualNutrition(Nutrients.UNKNOWN) : input.confirmedFood();
            boolean corrected = photoOrigin == null ? photoCorrected
                    : photoOrigin.changed(food.name(), food.amount(), food.unit(), food.basis());
            return photoSuggested ? photoSource(food, corrected) : food;
        }

        Source sourceToReconfirm() {
            Food original = input.original();
            if (original == null || !input.changesOriginal() || !"CATALOG".equals(original.method())
                    || !original.name().equals(MealLog.clean(input.name()))
                    || !original.unit().equals(MealLog.clean(input.unit())) || original.basis() != input.basis()) return null;
            return original.source();
        }
    }

    private record PhotoRequest(long sequence, Draft draft, LocalDate day, Slot slot) {}

    private record PackageRequest(long sequence, Draft draft, DraftFood food, long editRevision) {
        int requestCode() { return 0x4000 + (int) (sequence % 0x4000); }
    }
    private record PackageComparison(PackageRequest request, PackagedFoodActivity.Confirmed confirmed,
                                     MealNutrition.Candidate candidate, Food historical) {}
    private record Notice(int message, LocalDate day) {}
    private sealed interface Mutation permits Write, Complete {}
    private record Write(long id, long revision, Entry entry, ZoneId zone, Instant created, LocalDate origin)
            implements Mutation {
        boolean deleting() { return entry == null; }
    }
    private record Complete(LocalDate day, long revision) implements Mutation {}
    private record Readback(Mutation request, Long savedRevision, boolean conflict) {}

    private Screen screen;
    private MealStore store;
    private MealNutrition nutrition;
    private boolean resumed;
    private int viewGeneration;
    private AlertDialog dialog;
    private DraftFood nutritionPickerFood;

    static Intent forDay(Context context, LocalDate day) {
        return new Intent(context, MealActivity.class).putExtra(MEAL_DAY, day.toEpochDay())
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Object retained = getLastNonConfigurationInstance();
        screen = retained instanceof Screen existing ? existing : new Screen();
        if (retained == null) {
            if (state != null && state.containsKey(MEAL_DAY)) {
                screen.day = LocalDate.ofEpochDay(state.getLong(MEAL_DAY));
            } else if (getIntent().hasExtra(MEAL_DAY)) {
                screen.day = LocalDate.ofEpochDay(getIntent().getLongExtra(MEAL_DAY, 0));
            }
        }
        screen.owner = this;
        store = new MealStore(getApplicationContext());
        var assets = getApplicationContext().getAssets();
        nutrition = new MealNutrition(() -> assets.open(MealNutrition.ASSET));
        TopLevelTabs.registerBack(this, this::back);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        refresh();
        showPendingPackageComparison();
    }

    @Override protected void onPause() {
        resumed = false;
        dismissDialog();
        super.onPause();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == MEAL_PHOTO_REQUEST) {
            receivePhoto(resultCode, data);
            return;
        }
        PackageRequest request = screen.packageRequest;
        if (request == null || request.requestCode() != requestCode) return;
        if (resultCode == RESULT_OK && (data == null || data.getLongExtra(PackagedFoodActivity.REQUEST, 0)
                != request.sequence())) return;
        screen.packageRequest = null;
        if (resultCode != RESULT_OK || !currentPackageRequest(request)) return;
        PackagedFoodActivity.Confirmed confirmed = PackagedFoodActivity.result(data);
        if (confirmed == null) return;
        DraftFood target = request.food();
        MealNutrition.Candidate selected = target.selected;
        if (selected != null && selected.kind() != MealNutrition.Kind.PRODUCT) selected = null;
        Food historical = historicalProduct(target);
        if (confirmed.product().label() && (selected != null || historical != null)) {
            screen.packageComparison = new PackageComparison(request, confirmed, selected, historical);
            showPendingPackageComparison();
        } else {
            applyPackagedFood(request, confirmed);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra(MEAL_DAY)) {
            screen.requestedDay = LocalDate.ofEpochDay(intent.getLongExtra(MEAL_DAY, 0));
            showListing();
            if (resumed) refresh();
        } else if (TopLevelTabs.firstScreen(intent)) {
            showListing();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(MEAL_DAY, screen.day.toEpochDay());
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
        screen.photoRequest = null;
        screen.packageRequest = null;
        screen.packageComparison = null;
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
        if (target.requestedDay != null) {
            target.day = target.requestedDay;
            target.requestedDay = null;
            if (target.draft == null) target.notice = null;
        }
        MealStore database = store;
        Context context = getApplicationContext();
        LocalDate day = target.day;
        ZoneId zone = ZoneId.systemDefault();
        Draft draft = target.draft;
        long generation = ++target.readGeneration;
        target.listing = null;
        target.expenditure = null;
        target.nutritionGoal = null;
        target.nutritionGoalSchedule = null;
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
            EnergyComparison.Expenditure expenditure = result == null ? null
                    : EnergyComparison.Expenditure.read(context, day, zone);
            NutritionGoalStore.DayGoal goal = NutritionGoalStore.readForDay(context, day);
            LocalDate today = LocalDate.now(zone);
            NutritionGoalStore.ScheduledChange schedule = NutritionGoalStore.readNextAfter(context,
                    day.isBefore(today) ? today : day);
            MAIN.post(() -> {
                if (target.readGeneration != generation || !target.day.equals(day)) return;
                target.listing = result;
                target.expenditure = expenditure;
                target.nutritionGoal = goal;
                target.nutritionGoalSchedule = schedule;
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

    private void openEditor(Meal meal, boolean copied) {
        if (screen.listing == null || screen.draft != null || busy() || screen.unchecked != null) return;
        screen.notice = null;
        screen.draft = new Draft(screen.day, screen.listing.revision(), meal, copied);
        if (meal == null) {
            screen.draft.initialPlaceholder = blankFood();
            screen.draft.rows.add(screen.draft.initialPlaceholder);
        }
        screen.editorOpen = true;
        render();
    }

    private DraftFood blankFood() {
        return new DraftFood(new FoodInput("", "", getString(R.string.meal_food_servings), null));
    }

    private void chooseRecentMeal(TextView status, int generation) {
        Button recent = findViewById(R.id.meal_recent);
        recent.setEnabled(false);
        setNutritionText(status, getString(R.string.meal_recent_loading));
        MealStore database = store;
        DATABASE.execute(() -> {
            MealStore.Recent result;
            try {
                result = database.recent();
            } catch (RuntimeException failure) {
                result = null;
            }
            MealStore.Recent snapshot = result;
            MAIN.post(() -> showRecentMeals(status, generation, snapshot));
        });
    }

    private void showRecentMeals(TextView status, int generation, MealStore.Recent recent) {
        if (!resumed || viewGeneration != generation || screen.listing == null || screen.draft != null
                || busy() || screen.unchecked != null) return;
        findViewById(R.id.meal_recent).setEnabled(true);
        if (recent == null || recent.meals().isEmpty()) {
            int message = recent == null ? R.string.meal_recent_failed : R.string.meal_recent_empty;
            setNutritionText(status, getString(message));
            return;
        }
        if (screen.listing.revision() != recent.revision()) {
            screen.notice = new Notice(R.string.meal_conflict, null);
            refresh();
            return;
        }
        setNutritionText(status, "");
        String[] labels = recent.meals().stream().map(meal -> getString(R.string.meal_recent_item,
                meal.entry().day().toString(), slotLabel(meal.entry().slot()), foods(meal))).toArray(String[]::new);
        present(new AlertDialog.Builder(this)
                .setTitle(R.string.meal_recent)
                .setItems(labels, (source, which) -> {
                    if (dialog == source && viewGeneration == generation) {
                        openEditor(recent.meals().get(which), true);
                    }
                })
                .setNegativeButton(R.string.meal_cancel, null)
                .create());
    }

    private void cancelDraft() {
        Draft draft = screen.draft;
        if (draft == null || busy()) return;
        hideKeyboard();
        screen.draft = null;
        screen.editorOpen = false;
        screen.packageRequest = null;
        screen.packageComparison = null;
        screen.notice = null;
        screen.unchecked = null;
        navigate(draft.origin);
    }

    private void save(Draft draft) {
        if (busy() || screen.listing == null || screen.draft != draft || draft.stale || screen.unchecked != null) return;
        List<Food> foods = new ArrayList<>();
        for (int index = 0; index < draft.rows.size(); index++) {
            DraftFood draftFood = draft.rows.get(index);
            FoodInput row = draftFood.input;
            if (row.invalidField() != null) {
                draft.invalidRow = index;
                render();
                return;
            }
            foods.add(draftFood.confirmedFood());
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

    private void completeDay(MealLog.Day snapshot) {
        if (busy() || screen.unchecked != null || screen.draft != null || screen.listing != snapshot
                || !screen.day.equals(snapshot.day()) || snapshot.meals().isEmpty()
                || snapshot.completion() == DayCompletion.COMPLETE) return;
        Screen target = screen;
        MealStore database = store;
        Complete request = new Complete(snapshot.day(), snapshot.revision());
        target.pending = request;
        target.notice = null;
        long generation = ++target.readGeneration;
        render();
        DATABASE.execute(() -> {
            Readback check;
            try {
                long savedRevision = database.markComplete(request.revision(), request.day());
                check = new Readback(request, savedRevision, false);
            } catch (RuntimeException failure) {
                check = new Readback(request, null, failure instanceof MealStore.Conflict);
            }
            inspectCompletion(target, database, request, check, generation);
        });
    }

    private void checkWrite() {
        Screen target = screen;
        MealStore database = store;
        Readback check = target.unchecked;
        target.unchecked = null;
        target.pending = check.request();
        long generation = ++target.readGeneration;
        render();
        DATABASE.execute(() -> {
            if (check.request() instanceof Complete request) {
                inspectCompletion(target, database, request, check, generation);
            } else {
                inspect(target, database, (Write) check.request(), false);
            }
        });
    }

    private static void inspectCompletion(Screen target, MealStore database, Complete request, Readback check,
                                          long generation) {
        MealLog.Day snapshot;
        try {
            snapshot = database.day(request.day());
        } catch (RuntimeException failure) {
            snapshot = null;
        }
        MealLog.Day result = snapshot;
        MAIN.post(() -> {
            if (target.pending != request || target.readGeneration != generation || !target.day.equals(request.day())) {
                return;
            }
            target.pending = null;
            target.listing = result;
            if (result == null) {
                target.unchecked = check;
                target.notice = new Notice(R.string.meal_write_check, null);
            } else {
                target.notice = completionNotice(request, check, result);
                if (target.requestedDay != null && target.owner != null) {
                    target.owner.refresh();
                    return;
                }
            }
            target.redraw();
        });
    }

    private static Notice completionNotice(Complete request, Readback check, MealLog.Day result) {
        if (check.savedRevision() != null) {
            if (check.savedRevision() == result.revision() && result.completion() == DayCompletion.COMPLETE) {
                return null;
            }
        } else if (!check.conflict() && request.revision() == result.revision()) {
            return new Notice(R.string.meal_write_failed, null);
        }
        return new Notice(R.string.meal_day_changed, null);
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
                target.unchecked = new Readback(request, null, false);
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
        showPendingPackageComparison();
    }

    private void listing(LinearLayout page) {
        boolean compact = getResources().getConfiguration().fontScale <= 1.2f
                && getResources().getConfiguration().screenWidthDp >= 360;
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setBaselineAligned(false);
        TextView heading = Foundation.text(this, R.style.FitTitle, true);
        heading.setText(R.string.meal_title);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        Button today = button(R.id.meal_today, getString(R.string.meal_today), false,
                !busy() && screen.unchecked == null, () -> navigate(LocalDate.now()));
        EntryStyle.quiet(today);
        if (compact) EntryStyle.symbols(today, R.drawable.entry_calendar, 0, R.color.active);
        header.addView(today);
        page.addView(header);

        LinearLayout dates = new LinearLayout(this);
        dates.setBaselineAligned(false);
        int touch = Foundation.size(this, R.dimen.touch);
        Button previous = button(R.id.meal_previous, "‹", false, !busy() && screen.unchecked == null,
                () -> navigate(screen.day.minusDays(1)));
        previous.setContentDescription(getString(R.string.meal_previous));
        EntryStyle.quiet(previous);
        previous.setTextSize(24);
        dates.addView(previous, new LinearLayout.LayoutParams(touch, -1));
        Button date = dateButton(R.id.meal_list_date, screen.day, !busy() && screen.unchecked == null, this::navigate);
        EntryStyle.quiet(date);
        date.setTextColor(getColor(R.color.ink));
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, -1, 1);
        middle.setMarginStart(EntryStyle.dp(this, 6));
        middle.setMarginEnd(EntryStyle.dp(this, 6));
        dates.addView(date, middle);
        Button next = button(R.id.meal_next, "›", false, !busy() && screen.unchecked == null,
                () -> navigate(screen.day.plusDays(1)));
        next.setContentDescription(getString(R.string.meal_next));
        EntryStyle.quiet(next);
        next.setTextSize(24);
        dates.addView(next, new LinearLayout.LayoutParams(touch, -1));
        add(page, dates);
        status(page);

        if (screen.draft != null) {
            Draft draft = screen.draft;
            LinearLayout card = card(page);
            label(card, getString(R.string.meal_draft, draft.day, slotLabel(draft.slot)));
            action(card, R.id.meal_resume, R.string.meal_resume, true, !busy(), () -> {
                screen.editorOpen = true;
                render();
            });
            EntryStyle.quiet(action(card, R.id.meal_cancel, R.string.meal_cancel, false, !busy(), this::cancelDraft));
        } else {
            boolean ready = screen.listing != null && !busy() && screen.unchecked == null;
            Button create = button(R.id.meal_add, getString(R.string.meal_add), true, ready,
                    () -> openEditor(null, false));
            create.setTextSize(16);
            create.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            EntryStyle.symbols(create, R.drawable.ic_tab_add, 0, R.color.on_active);
            EntryStyle.centered(create);
            TextView recentStatus = Foundation.text(this, R.style.FitBody, false);
            recentStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            setNutritionText(recentStatus, "");
            int generation = viewGeneration;
            Button copy = button(R.id.meal_recent, getString(R.string.meal_recent), false, ready,
                    () -> chooseRecentMeal(recentStatus, generation));
            EntryStyle.symbols(copy, R.drawable.entry_copy, 0, R.color.ink);
            EntryStyle.centered(copy);
            actionPair(page, create, copy, compact);
            add(page, recentStatus);
        }
        MealLog.Day snapshot = screen.listing;
        MealIntake intake = snapshot != null && screen.day.equals(snapshot.day()) ? MealIntake.from(snapshot) : null;
        if (intake != null) {
            dailySummary(page, snapshot, intake, compact);
            savedMeals(page, snapshot, compact);
        }
        nutritionGoalSummary(page);
        if (intake == null) return;
        EnergyComparisonView comparison = new EnergyComparisonView(this, false);
        comparison.bind(new EnergyComparison(intake, screen.expenditure), snapshot.day().equals(LocalDate.now()));
        add(page, comparison);
    }

    private void actionPair(LinearLayout page, Button first, Button second, boolean compact) {
        if (!compact) {
            add(page, first);
            add(page, second);
            return;
        }
        LinearLayout row = new LinearLayout(this);
        row.setBaselineAligned(false);
        row.addView(first, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -1, 1);
        right.setMarginStart(Foundation.size(this, R.dimen.space_small));
        row.addView(second, right);
        add(page, row);
    }

    private void savedMeals(LinearLayout page, MealLog.Day snapshot, boolean compact) {
        for (Meal meal : snapshot.meals()) {
            LinearLayout card = card(page);
            card.setId(R.id.meal_item);
            TextView slot = Foundation.text(this, R.style.FitHeading, true);
            slot.setText(slotLabel(meal.entry().slot()));
            boolean enabled = screen.draft == null && !busy() && screen.unchecked == null;
            Button edit = button(R.id.meal_edit, getString(R.string.meal_edit), false, enabled,
                    () -> openEditor(meal, false));
            Button delete = button(R.id.meal_delete, getString(R.string.meal_delete), false, enabled,
                    () -> confirmDelete(meal));
            EntryStyle.quiet(edit);
            EntryStyle.quiet(delete);
            edit.setTextSize(14);
            delete.setTextSize(14);
            if (enabled) delete.setTextColor(getColor(R.color.error));
            String foodNames = TextUtils.join(", ", meal.entry().foods().stream().map(Food::name).toArray());
            edit.setContentDescription(getString(R.string.meal_item_action, slot.getText(), foodNames, edit.getText()));
            delete.setContentDescription(getString(R.string.meal_item_action, slot.getText(), foodNames, delete.getText()));
            if (compact) {
                LinearLayout header = new LinearLayout(this);
                header.setBaselineAligned(false);
                header.setGravity(android.view.Gravity.CENTER_VERTICAL);
                header.addView(slot, new LinearLayout.LayoutParams(0, -2, 1));
                header.addView(edit);
                header.addView(delete);
                card.addView(header);
            } else {
                card.addView(slot);
                add(card, edit);
                add(card, delete);
            }
            for (Food food : meal.entry().foods()) {
                TextView name = label(card, foodTitle(food));
                name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                TextView nutrition = Foundation.text(this, R.style.FitLabel, false);
                nutrition.setId(R.id.meal_nutrition_saved);
                nutrition.setText(savedNutrition(food));
                card.addView(nutrition);
            }
        }
    }

    private void nutritionGoalSummary(LinearLayout page) {
        LinearLayout summary = card(page);
        Button manage = button(R.id.nutrition_goal_manage, getString(R.string.nutrition_goal_manage), false, !busy(),
                () -> startActivity(NutritionGoalActivity.forDay(this, screen.day)));
        EntryStyle.link(manage, R.drawable.entry_target);
        manage.setBackground(null);
        manage.setPadding(0, 0, 0, 0);
        summary.addView(manage, new LinearLayout.LayoutParams(-1, -2));
        var result = screen.nutritionGoal;
        if (result == null || !screen.day.equals(result.day())) {
            note(summary, getString(R.string.nutrition_goal_loading)).setId(R.id.nutrition_goal_summary_status);
        } else if (result.status() == NutritionGoalStore.Status.ACTIVE) {
            note(summary, getString(R.string.nutrition_goal_active,
                    getString(NutritionGoalActivity.purposeLabel(result.goal().purpose())),
                    result.effectiveDay().toString())).setId(R.id.nutrition_goal_summary_status);
        } else {
            int message = result.status() == NutritionGoalStore.Status.ABSENT
                    ? R.string.nutrition_goal_absent : R.string.nutrition_goal_unreadable;
            note(summary, getString(message)).setId(R.id.nutrition_goal_summary_status);
        }
        var schedule = screen.nutritionGoalSchedule;
        if (result != null && screen.day.equals(result.day()) && schedule != null) {
            if (schedule.effectiveDay() != null) {
                note(summary, getString(R.string.nutrition_goal_scheduled, schedule.effectiveDay().toString()))
                        .setId(R.id.nutrition_goal_schedule);
            } else if (schedule.unreadable() && result.status() != NutritionGoalStore.Status.UNREADABLE) {
                note(summary, getString(R.string.nutrition_goal_schedule_unreadable))
                        .setId(R.id.nutrition_goal_schedule);
            }
        }
    }

    private TextView note(LinearLayout parent, String text) {
        TextView note = Foundation.text(this, R.style.FitLabel, false);
        note.setText(text);
        parent.addView(note);
        return note;
    }

    /** What was eaten next to what was planned, one nutrient per line. */
    private void dailySummary(LinearLayout page, MealLog.Day snapshot, MealIntake intake, boolean compact) {
        LinearLayout summary = card(page);
        LinearLayout heading = new LinearLayout(this);
        TextView title = Foundation.text(this, R.style.FitHeading, true);
        title.setText(R.string.meal_day_summary);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        boolean empty = snapshot.meals().isEmpty();
        boolean complete = snapshot.completion() == DayCompletion.COMPLETE;
        TextView status = Foundation.text(this, R.style.FitLabel, false);
        status.setId(R.id.meal_day_status);
        status.setText(empty ? R.string.meal_day_unrecorded
                : complete ? R.string.meal_day_complete : R.string.meal_day_in_progress);
        if (complete) status.setTextColor(getColor(R.color.active));
        heading.addView(status);
        summary.addView(heading);

        var saved = screen.nutritionGoal;
        NutritionGoal goal = saved != null && screen.day.equals(saved.day())
                && saved.status() == NutritionGoalStore.Status.ACTIVE ? saved.goal() : null;
        LinearLayout amounts = column();
        for (var field : NutritionGoalActivity.FIELDS) {
            BigDecimal target = goal == null ? null : goal.amount(field.nutrient());
            if (empty && target == null) continue;
            String name = getString(field.label());
            // The value keeps its own wording for unknown and partly known amounts.
            String amount = empty ? "" : intakeValue(intake, field.nutrient(), field.label(), field.unit())
                    .substring(name.length()).trim();
            if (target != null) {
                String planned = getString(R.string.meal_day_target, decimal(target), field.unit());
                amount = amount.isEmpty() ? planned : getString(R.string.meal_day_against, amount, planned);
                BigDecimal percentage = goal.percentage(saved.day(), intake, field.nutrient());
                if (percentage != null) amount = getString(R.string.meal_day_ratio, amount, percentage.toPlainString());
            }
            LinearLayout row = EntryStyle.value(this, name, amount);
            if (field.nutrient() == Nutrient.CALORIES) {
                ((TextView) row.getTag()).setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            }
            Foundation.add(amounts, row, R.dimen.space_small);
        }
        if (amounts.getChildCount() > 0) {
            amounts.setId(empty ? R.id.nutrition_goal_targets : R.id.meal_day_totals);
            summary.addView(amounts);
        }
        if (empty) return;

        Button details = button(R.id.meal_day_details, getString(R.string.meal_day_details), false, !busy(),
                () -> showIntakeDetails(intake));
        EntryStyle.quiet(details);
        if (complete) {
            add(summary, details);
        } else {
            boolean enabled = screen.draft == null && !busy() && screen.unchecked == null && !screen.readFailed;
            Button finish = button(R.id.meal_mark_complete, getString(R.string.meal_mark_complete),
                    false, enabled, () -> completeDay(snapshot));
            actionPair(summary, details, finish, compact);
        }
    }

    private void showIntakeDetails(MealIntake intake) {
        String values = TextUtils.join("\n", List.of(
                intakeValue(intake, Nutrient.SUGAR, R.string.meal_nutrition_sugar, "g"),
                intakeValue(intake, Nutrient.SODIUM, R.string.meal_nutrition_sodium, "mg"),
                intakeValue(intake, Nutrient.FIBER, R.string.meal_nutrition_fiber, "g"),
                intakeValue(intake, Nutrient.SATURATED_FAT, R.string.meal_nutrition_saturated_fat, "g"),
                intakeValue(intake, Nutrient.CHOLESTEROL, R.string.meal_nutrition_cholesterol, "mg")));
        present(new AlertDialog.Builder(this)
                .setTitle(R.string.meal_day_details)
                .setMessage(values)
                .setPositiveButton(android.R.string.ok, null)
                .create());
    }

    private String intakeValue(MealIntake intake, Nutrient nutrient, int label, String unit) {
        MealIntake.Total total = intake.total(nutrient);
        if (total.sum() == null) return getString(R.string.meal_day_unknown, getString(label));
        String value = getString(R.string.meal_nutrition_value, getString(label),
                decimal(MealIntake.displayed(total.sum())), unit);
        return total.partial() ? getString(R.string.meal_day_partial, value) : value;
    }

    private void editor(LinearLayout page, Draft draft, ScrollView scroll) {
        boolean editable = !busy() && !draft.stale && screen.unchecked == null;
        int title = draft.copied ? R.string.meal_recent_title
                : draft.id == 0 ? R.string.meal_add : R.string.meal_edit_title;
        title(page, title);
        status(page);
        Button date = dateButton(R.id.meal_edit_date, draft.day, editable, day -> {
            draft.day = day;
            render();
        });
        EntryStyle.quiet(date);
        EntryStyle.symbols(date, R.drawable.entry_calendar, 0, R.color.active);
        date.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.START);
        date.setPadding(0, 0, 0, 0);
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
        // The day and the meal belong together. Both keep their full names for screen readers.
        LinearLayout when = new LinearLayout(this);
        when.setGravity(android.view.Gravity.CENTER_VERTICAL);
        if (EntryStyle.largeText(this)) {
            when.setOrientation(LinearLayout.VERTICAL);
            when.addView(date, new LinearLayout.LayoutParams(-1, -2));
            when.addView(slot, new LinearLayout.LayoutParams(-1, -2));
        } else {
            when.addView(date, new LinearLayout.LayoutParams(0, -2, 1));
            when.addView(slot, new LinearLayout.LayoutParams(0, -2, 1));
        }
        add(page, when);
        Button photo = button(R.id.meal_photo_open, getString(R.string.meal_photo_title), false, editable,
                () -> openPhoto(draft));
        EntryStyle.link(photo, R.drawable.ic_tab_camera);
        // The first food below starts with its own hairline.
        EntryStyle.row(photo, false);
        add(page, photo);
        if (draft.invalidRow >= 0) label(page, getString(R.string.meal_form_error, draft.invalidRow + 1));
        for (int index = 0; index < draft.rows.size(); index++) {
            foodFields(page, draft, index, editable, scroll);
        }
        Button another = action(page, R.id.meal_food_add, R.string.meal_food_add, false, editable, () -> {
            draft.rows.add(blankFood());
            render();
        });
        EntryStyle.quiet(another);
        action(page, R.id.meal_save, R.string.meal_save, true, editable && screen.listing != null, () -> save(draft));
        EntryStyle.quiet(action(page, R.id.meal_cancel, R.string.meal_cancel, false, !busy(), this::cancelDraft));
    }

    private void foodFields(LinearLayout page, Draft draft, int index, boolean editable, ScrollView scroll) {
        DraftFood draftFood = draft.rows.get(index);
        FoodInput row = draftFood.input;
        LinearLayout card = card(page);
        TextView heading = Foundation.text(this, R.style.FitHeading, true);
        heading.setText(getString(R.string.meal_food_number, index + 1));
        add(card, heading);
        TextView photoOrigin = label(card, "");
        if (draftFood.fromHistory) label(card, getString(R.string.meal_photo_history_selected));
        EditText name = field(card, R.id.meal_food_name, R.string.meal_food_name, row.name(), index, false, editable);
        EditText amount = field(card, R.id.meal_food_amount, R.string.meal_food_amount, row.amount(), index, true, editable);
        EditText unit = field(card, R.id.meal_food_unit, R.string.meal_food_unit, row.unit(), index, false, editable);
        if (!EntryStyle.largeText(this)) {
            card.removeView(amount);
            card.removeView(unit);
            LinearLayout portion = new LinearLayout(this);
            portion.addView(amount, new LinearLayout.LayoutParams(0, -2, 3));
            portion.addView(unit, new LinearLayout.LayoutParams(0, -2, 2));
            add(card, portion);
        }
        Button basis = action(card, R.id.meal_food_basis, R.string.meal_basis_label, false, editable, () -> {
            FoodInput input = draftFood.input;
            AlertDialog choices = new AlertDialog.Builder(this).setTitle(R.string.meal_basis_label)
                    .setSingleChoiceItems(MealPhotoReview.basisLabels(this), input.basis().ordinal(), (source, which) -> {
                        source.dismiss();
                        Basis selected = Basis.values()[which];
                        if (screen.draft != draft || !draft.rows.contains(draftFood) || draftFood.input != input
                                || !Basis.grams(input.unit()) || input.basis() == selected) return;
                        draftFood.update(new FoodInput(input.name(), "", input.unit(), input.original(), selected));
                        renderAtScroll();
                    }).setNegativeButton(R.string.meal_cancel, null).create();
            present(choices);
        });
        Button half = draft.copied ? action(card, R.id.meal_food_half, R.string.meal_food_half, false, editable, () -> {
            BigDecimal portion = draftFood.input.positiveAmount();
            if (portion != null) amount.setText(decimal(portion.divide(BigDecimal.valueOf(2))));
        }) : null;
        if (half != null) half.setContentDescription(getString(R.string.meal_food_accessibility,
                index + 1, half.getText()));
        TextView status = label(card, "");
        status.setId(R.id.meal_nutrition_status);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        TextView preview = label(card, "");
        preview.setId(R.id.meal_nutrition_preview);
        preview.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        EntryStyle.hideWhenEmpty(status);
        EntryStyle.hideWhenEmpty(preview);
        int generation = viewGeneration;
        Button packaged = action(card, R.id.meal_packaged_open, R.string.packaged_title, false, editable,
                () -> openPackagedFood(draft, draftFood));
        EntryStyle.quiet(packaged);
        packaged.setContentDescription(getString(R.string.meal_food_accessibility, index + 1, packaged.getText()));
        Button lookup = action(card, R.id.meal_nutrition_lookup, R.string.meal_nutrition_lookup, false, editable,
                () -> lookupNutrition(draft, draftFood, generation, status));
        lookup.setContentDescription(getString(R.string.meal_food_accessibility, index + 1, lookup.getText()));
        Button manual = action(card, R.id.meal_nutrition_edit, R.string.meal_nutrition_edit, false, editable,
                () -> editManualNutrition(draft, draftFood, generation));
        EntryStyle.quiet(manual);
        manual.setContentDescription(getString(R.string.meal_food_accessibility, index + 1, manual.getText()));
        if (!EntryStyle.largeText(this)) {
            // Search is the usual way. The other two sources share the line below it.
            card.removeView(packaged);
            card.removeView(manual);
            actionPair(card, packaged, manual, true);
        }
        TextView changed = label(card, getString(R.string.meal_food_snapshot_change));
        Button clearSelection = action(card, R.id.meal_nutrition_clear, R.string.meal_nutrition_clear, false, editable,
                () -> {
                    draftFood.lookupRevision++;
                    draftFood.editRevision++;
                    draftFood.selected = null;
                    draftFood.clearPackageSource();
                    render();
                });
        Runnable showPreview = () -> {
            Food existing = draftFood.input.original();
            boolean historicalPhoto = existing != null && hasPhotoSource(existing.source())
                    && !draftFood.input.changesOriginal();
            if (draftFood.photoSuggested || historicalPhoto) {
                boolean corrected = draftFood.photoOrigin != null ? draftFood.photoOrigin.changed(
                        draftFood.input.name(), draftFood.input.positiveAmount(), draftFood.input.unit(), draftFood.input.basis())
                        : draftFood.photoSuggested ? draftFood.photoCorrected
                        : MealPhotoResult.CORRECTED.equals(existing.source().correction());
                photoOrigin.setText(corrected ? R.string.meal_photo_origin_corrected : R.string.meal_photo_origin_confirmed);
                photoOrigin.setVisibility(View.VISIBLE);
            } else photoOrigin.setVisibility(View.GONE);
            basis.setVisibility(Basis.grams(draftFood.input.unit()) ? View.VISIBLE : View.GONE);
            basis.setText(getString(R.string.meal_basis_button,
                    getString(MealPhotoReview.basisLabel(draftFood.input.basis()))));
            basis.setContentDescription(getString(R.string.meal_food_accessibility, index + 1, basis.getText()));
            updateNutritionPreview(draftFood, preview);
            clearSelection.setVisibility(draftFood.selected != null || draftFood.hasPackageSource()
                    ? View.VISIBLE : View.GONE);
            manual.setEnabled(editable && draftFood.input.invalidField() == null);
            if (half != null) half.setEnabled(editable && draftFood.input.positiveAmount() != null);
            changed.setVisibility(draftFood.packaged == null && draftFood.selected == null
                    && draftFood.manualNutrition == null && (draftFood.input.changesOriginal()
                            || draftFood.savedPackageNeedsConfirmation) ? View.VISIBLE : View.GONE);
        };
        showPreview.run();
        Runnable capture = () -> {
            if (generation != viewGeneration) return;
            String unitText = unit.getText().toString();
            FoodInput prior = draftFood.input;
            FoodInput current = new FoodInput(name.getText().toString(), amount.getText().toString(),
                    unitText, prior.original(), prior.basis().forUnit(unitText));
            int revision = draftFood.lookupRevision;
            draftFood.update(current);
            if (revision != draftFood.lookupRevision) {
                setNutritionText(status, "");
                if (nutritionPickerFood == draftFood) dismissDialog();
            }
            showPreview.run();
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

    private void openPhoto(Draft draft) {
        if (!resumed || !screen.editorOpen || screen.draft != draft || draft.stale || screen.photoRequest != null
                || busy() || screen.unchecked != null) return;
        PhotoRequest request = new PhotoRequest(++screen.photoSequence, draft, draft.day, draft.slot);
        screen.photoRequest = request;
        hideKeyboard();
        startActivityForResult(MealPhotoActivity.launch(this, request.sequence(), request.day(), draft.id),
                MEAL_PHOTO_REQUEST);
    }

    private void receivePhoto(int resultCode, Intent data) {
        PhotoRequest request = screen.photoRequest;
        if (request == null || (resultCode == RESULT_OK && !MealPhotoActivity.matches(data, request.sequence()))) return;
        screen.photoRequest = null;
        Draft draft = request.draft();
        if (resultCode != RESULT_OK || screen.owner != this || !screen.editorOpen || screen.draft != draft
                || draft.stale || busy() || screen.unchecked != null || !request.day().equals(draft.day)
                || request.slot() != draft.slot) return;
        if (MealPhotoActivity.label(data)) {
            screen.notice = new Notice(R.string.meal_photo_label_help, null);
            render();
            return;
        }
        List<MealPhotoResult.Row> candidates = MealPhotoActivity.rows(data);
        if (candidates.isEmpty()) return;
        Set<String> existingNames = new HashSet<>();
        for (DraftFood row : draft.rows) existingNames.add(MealPhotoHistory.key(row.input.name()));
        List<DraftFood> additions = new ArrayList<>();
        boolean skipped = false;
        for (MealPhotoResult.Row candidate : candidates) {
            boolean newName = existingNames.add(MealPhotoHistory.key(candidate.name()));
            if (candidate.fromHistory() && !newName) {
                skipped = true;
                continue;
            }
            DraftFood row = new DraftFood(new FoodInput(candidate.name(), candidate.amount().toPlainString(),
                    candidate.unit(), null, candidate.basis()));
            row.photoSuggested = candidate.fromPhoto();
            row.photoCorrected = candidate.corrected();
            row.photoOrigin = candidate.origin();
            row.fromHistory = candidate.fromHistory();
            additions.add(row);
        }
        if (!additions.isEmpty()) {
            DraftFood initial = draft.initialPlaceholder;
            if (initial != null && initial.editRevision == 0 && initial.packaged == null
                    && initial.selected == null && initial.manualNutrition == null) draft.rows.remove(initial);
            draft.initialPlaceholder = null;
            draft.rows.addAll(additions);
        }
        screen.notice = skipped ? new Notice(R.string.meal_photo_history_draft_skipped, null) : null;
        draft.invalidRow = -1;
        render();
    }

    static Food photoSource(Food food, boolean corrected) {
        Source source = food.source();
        boolean catalog = "CATALOG".equals(food.method()) && MealNutrition.CONVERTED.equals(source.recognition());
        Source marked = new Source(source.kind(), source.provider(), source.dataId(), source.dataVersion(),
                source.basisAmount(), source.basisUnit(), source.link(),
                catalog ? source.recognition() : MealPhotoResult.CONFIRMED,
                corrected ? MealPhotoResult.CORRECTED : catalog ? MealPhotoResult.CONFIRMED : null);
        return new Food(food.name(), food.amount(), food.unit(), food.method(), food.nutrients(), marked, food.basis());
    }

    private static boolean hasPhotoSource(Source source) {
        return MealPhotoResult.CONFIRMED.equals(source.recognition())
                || MealPhotoResult.CONFIRMED.equals(source.correction())
                || MealPhotoResult.CORRECTED.equals(source.correction());
    }

    private void openPackagedFood(Draft draft, DraftFood food) {
        PackageRequest request = new PackageRequest(++screen.packageSequence, draft, food, food.editRevision);
        if (!resumed || !currentPackageRequest(request)) return;
        ++food.lookupRevision;
        screen.packageRequest = request;
        screen.packageComparison = null;
        hideKeyboard();
        startActivityForResult(PackagedFoodActivity.open(this, request.sequence(), food.input.name()),
                request.requestCode());
    }

    private boolean currentPackageRequest(PackageRequest request) {
        return screen.owner == this && screen.editorOpen && screen.draft == request.draft()
                && request.draft().rows.contains(request.food()) && request.editRevision() == request.food().editRevision
                && !request.draft().stale && !busy() && screen.unchecked == null;
    }

    private static Food historicalProduct(DraftFood row) {
        Food original = row.originalProduct();
        if (row.selected != null || original == null
                || !original.name().equals(MealLog.clean(row.input.name()))) return null;
        return original;
    }

    private void applyPackagedFood(PackageRequest request, PackagedFoodActivity.Confirmed confirmed) {
        if (!currentPackageRequest(request)) return;
        DraftFood row = request.food();
        PackagedFood.Product product = confirmed.product();
        row.input = new FoodInput(product.name(), confirmed.quantity().toPlainString(), product.basis().unit().text,
                null);
        row.packaged = product;
        row.photoSuggested = false;
        row.photoCorrected = false;
        row.photoOrigin = null;
        row.fromHistory = false;
        row.savedPackageNeedsConfirmation = false;
        row.selected = null;
        row.manualNutrition = null;
        ++row.editRevision;
        ++row.lookupRevision;
        renderAtScroll();
    }

    private void showPendingPackageComparison() {
        PackageComparison comparison = screen.packageComparison;
        if (comparison == null || !resumed) return;
        if (!currentPackageRequest(comparison.request())) {
            screen.packageComparison = null;
            return;
        }
        if (dialog != null) return;
        PackagedFood.Product product = comparison.confirmed().product();
        List<String> lines = new ArrayList<>();
        lines.add(getString(R.string.packaged_existing_catalog));
        MealNutrition.Candidate candidate = comparison.candidate();
        Food historical = comparison.historical();
        if (candidate != null) {
            lines.add(candidate.name());
            lines.add(getString(R.string.meal_nutrition_product_details, candidate.maker(), candidate.productNumber()));
            addSourceDetails(lines, candidate.source());
            lines.add(nutrientValues(candidate.nutrients()));
        } else {
            lines.add(historical.name());
            addSourceDetails(lines, historical.source());
            lines.add(getString(R.string.packaged_historical_quantity, decimal(historical.amount()), historical.unit(),
                    nutrientValues(historical.nutrients())));
        }
        lines.add("");
        lines.add(getString(R.string.packaged_review_label));
        lines.add(product.name());
        PackagedFood.Basis basis = product.basis();
        lines.add(getString(R.string.meal_nutrition_basis, decimal(basis.quantity()) + " " + basis.unit().text));
        lines.add(PackagedFoodActivity.nutrientSummary(this, product.nutrients()));
        BigDecimal compareAmount = candidate == null ? historical.amount() : candidate.source().basisAmount();
        String compareUnit = candidate == null ? historical.unit() : candidate.basisUnit();
        Nutrients equivalent = product.forQuantity(compareAmount, PackagedFood.Unit.of(compareUnit));
        if (equivalent == null) {
            lines.add(getString(R.string.packaged_compare_units));
        } else if (historical != null) {
            lines.add(getString(R.string.packaged_historical_equivalent, decimal(compareAmount), compareUnit,
                    PackagedFoodActivity.nutrientSummary(this, equivalent)));
        } else {
            lines.add(getString(R.string.packaged_label_equivalent, decimal(compareAmount), compareUnit,
                    PackagedFoodActivity.nutrientSummary(this, equivalent)));
        }
        AlertDialog compare = new AlertDialog.Builder(this).setTitle(R.string.packaged_compare)
                .setMessage(TextUtils.join("\n", lines))
                .setPositiveButton(R.string.packaged_use_label, (source, which) -> choosePackageComparison(comparison, true))
                .setNegativeButton(R.string.packaged_keep_catalog, (source, which) -> choosePackageComparison(comparison, false))
                .setNeutralButton(R.string.meal_cancel, (source, which) -> choosePackageComparison(comparison, false))
                .setOnCancelListener(source -> choosePackageComparison(comparison, false))
                .create();
        present(compare);
    }

    private void choosePackageComparison(PackageComparison comparison, boolean useLabel) {
        if (screen.packageComparison != comparison) return;
        screen.packageComparison = null;
        if (useLabel && currentPackageRequest(comparison.request())) {
            applyPackagedFood(comparison.request(), comparison.confirmed());
        }
    }

    private void lookupNutrition(Draft draft, DraftFood food, int generation, TextView status) {
        String name = MealLog.clean(food.input.name());
        if (name.isEmpty()) {
            setNutritionText(status, getString(R.string.meal_food_name_error));
            return;
        }
        hideKeyboard();
        int revision = ++food.lookupRevision;
        MealNutrition catalog = nutrition;
        Basis basis = food.input.basis();
        setNutritionText(status, getString(R.string.meal_nutrition_loading));
        CATALOG.execute(() -> {
            List<MealNutrition.Candidate> found;
            try {
                found = catalog.lookup(name).stream().filter(candidate -> candidate.supportsBasis(basis))
                        .collect(java.util.stream.Collectors.toList());
            } catch (IOException failure) {
                found = null;
            }
            List<MealNutrition.Candidate> matches = found;
            MAIN.post(() -> {
                if (!currentLookup(draft, food, generation, revision)) return;
                if (dialog != null) {
                    setNutritionText(status, "");
                    return;
                }
                if (matches == null || matches.isEmpty()) {
                    int message = matches == null ? R.string.meal_nutrition_failed : R.string.meal_nutrition_no_match;
                    setNutritionText(status, getString(message));
                    return;
                }
                setNutritionText(status, "");
                chooseNutrition(draft, food, generation, revision, matches);
            });
        });
    }

    private boolean currentLookup(Draft draft, DraftFood food, int generation, int revision) {
        return resumed && screen.owner == this && viewGeneration == generation && screen.editorOpen
                && screen.draft == draft && !draft.stale && !busy() && screen.unchecked == null
                && draft.rows.contains(food) && food.lookupRevision == revision;
    }

    private void chooseNutrition(Draft draft, DraftFood food, int generation, int revision,
                                 List<MealNutrition.Candidate> matches) {
        Source previous = food.sourceToReconfirm();
        List<MealNutrition.Candidate> ordered = new ArrayList<>(matches);
        if (previous != null) ordered.sort((left, right) ->
                Boolean.compare(right.sameSource(previous), left.sameSource(previous)));
        String[] labels = ordered.stream().map(candidate -> {
            String text = getString(R.string.meal_nutrition_candidate, candidate.name(),
                    getString(candidate.kind() == MealNutrition.Kind.PRODUCT ? R.string.meal_nutrition_product
                            : R.string.meal_nutrition_standard), candidate.id(), candidate.basisUnit());
            if (candidate.kind() == MealNutrition.Kind.PRODUCT) {
                text += "\n" + getString(R.string.meal_nutrition_product_details, candidate.maker(),
                        candidate.productNumber());
            }
            if (previous != null && candidate.sameSource(previous)) {
                text += "\n" + getString(R.string.meal_nutrition_previous);
            }
            return text;
        }).toArray(String[]::new);
        AlertDialog picker = new AlertDialog.Builder(this)
                .setTitle(R.string.meal_nutrition_choose)
                .setItems(labels, (source, which) -> {
                    if (dialog != source || !currentLookup(draft, food, generation, revision)) return;
                    MealNutrition.Candidate candidate = ordered.get(which);
                    FoodInput input = food.input;
                    food.update(new FoodInput(candidate.name(), input.amount(), input.unit(), input.original(), input.basis()));
                    food.editRevision++;
                    food.clearPackageSource();
                    food.manualNutrition = null;
                    food.selected = candidate;
                    renderAtScroll();
                })
                .setNegativeButton(R.string.meal_cancel, null)
                .create();
        present(picker);
        nutritionPickerFood = food;
    }

    @SuppressLint("CutPasteId") // Restore the scroll position on the newly rendered view.
    private void renderAtScroll() {
        View previous = findViewById(R.id.meal_screen);
        int y = previous.getScrollY();
        render();
        View replacement = findViewById(R.id.meal_screen);
        replacement.post(() -> replacement.scrollTo(0, y));
    }

    private void editManualNutrition(Draft draft, DraftFood food, int generation) {
        int revision = ++food.lookupRevision;
        if (!currentLookup(draft, food, generation, revision) || food.input.invalidField() != null) return;
        hideKeyboard();
        FoodInput portion = food.input;
        boolean replacesPackage = food.hasPackageSource();
        Nutrients values = food.manualValues();
        ScrollView scroll = new ScrollView(this);
        LinearLayout fields = column();
        Foundation.pad(fields, R.dimen.page_margin);
        scroll.addView(fields);
        label(fields, getString(R.string.meal_nutrition_manual_portion,
                MealLog.clean(portion.name()), decimal(portion.positiveAmount()), MealLog.clean(portion.unit())));
        int[] ids = {R.id.meal_manual_calories, R.id.meal_manual_carbohydrate,
                R.id.meal_manual_protein, R.id.meal_manual_fat};
        int[] prompts = {R.string.meal_manual_calories, R.string.meal_manual_carbohydrate,
                R.string.meal_manual_protein, R.string.meal_manual_fat};
        BigDecimal[] previous = {values.calories(), values.carbohydrate(), values.protein(), values.fat()};
        EditText[] inputs = new EditText[ids.length];
        for (int i = 0; i < ids.length; i++) {
            String value = previous[i] == null ? "" : decimal(previous[i]);
            inputs[i] = field(fields, ids[i], prompts[i], value, 0, true, true);
            inputs[i].setContentDescription(getString(prompts[i]));
        }
        AlertDialog inputDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.meal_nutrition_edit)
                .setView(scroll)
                .setNegativeButton(R.string.meal_cancel, null)
                .setPositiveButton(R.string.meal_nutrition_apply, null)
                .create();
        present(inputDialog);
        nutritionPickerFood = food;
        inputDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(pressed -> {
            if (dialog != inputDialog || !currentLookup(draft, food, generation, revision)
                    || !portion.equals(food.input)) return;
            BigDecimal[] entered = new BigDecimal[inputs.length];
            for (int i = 0; i < inputs.length; i++) {
                String value = MealLog.clean(inputs[i].getText().toString());
                if (value.isEmpty()) continue;
                if (!MealLog.isDecimal(value)) {
                    inputs[i].setError(getString(R.string.meal_manual_value_error));
                    return;
                }
                entered[i] = new BigDecimal(value);
            }
            food.selected = null;
            food.editRevision++;
            food.clearPackageSource();
            if (food.originalProduct() != null) food.discardOriginal();
            food.manualNutrition = new Nutrients(entered[0], entered[1], entered[2], entered[3],
                    replacesPackage ? null : values.sugar(),
                    replacesPackage ? null : values.fiber(), replacesPackage ? null : values.saturatedFat(),
                    replacesPackage ? null : values.sodium(), replacesPackage ? null : values.cholesterol());
            renderAtScroll();
        });
    }

    private void updateNutritionPreview(DraftFood food, TextView preview) {
        if (food.packaged != null) {
            PackagedFood.Product product = food.packaged;
            List<String> lines = new ArrayList<>();
            lines.add(getString(PackagedFoodActivity.sourceLabel(product)));
            PackagedFood.Basis basis = product.basis();
            lines.add(getString(R.string.meal_nutrition_basis, decimal(basis.quantity()) + " " + basis.unit().text));
            lines.add(getString(R.string.meal_nutrition_reference_values,
                    PackagedFoodActivity.nutrientSummary(this, product.nutrients())));
            BigDecimal amount = food.input.positiveAmount();
            Nutrients consumed = product.forQuantity(amount, PackagedFood.Unit.of(food.input.unit()));
            if (consumed == null) {
                lines.add(getString(R.string.meal_nutrition_enter_portion, basis.unit().text));
            } else {
                lines.add(getString(R.string.meal_nutrition_portion_values,
                        PackagedFoodActivity.nutrientSummary(this, consumed)));
                lines.add(getString(R.string.meal_nutrition_ratio, decimal(amount), basis.unit().text,
                        decimal(basis.quantity()), basis.unit().text));
            }
            setNutritionText(preview, TextUtils.join("\n", lines));
            return;
        }
        MealNutrition.Candidate selected = food.selected;
        if (selected == null) {
            if (PackagedFood.hasSource(food.input.original()) && !food.input.changesOriginal()
                    && !food.savedPackageNeedsConfirmation) {
                setNutritionText(preview, savedNutrition(food.input.original()));
                return;
            }
            Nutrients manual = food.manualValues();
            boolean hasManualValues = food.manualNutrition != null || !manual.equals(Nutrients.UNKNOWN);
            String text = hasManualValues ? getString(R.string.meal_nutrition_manual_preview, nutrientValues(manual)) : "";
            setNutritionText(preview, text);
            return;
        }
        Source source = selected.source();
        List<String> lines = new ArrayList<>();
        lines.add(getString(selected.kind() == MealNutrition.Kind.PRODUCT
                ? R.string.meal_nutrition_product : R.string.meal_nutrition_standard));
        if (selected.kind() == MealNutrition.Kind.PRODUCT) {
            lines.add(getString(R.string.meal_nutrition_product_details, selected.maker(), selected.productNumber()));
        }
        addSourceDetails(lines, source);
        lines.add(getString(R.string.meal_nutrition_reference_values, nutrientValues(selected.nutrients())));
        String unit = MealNutrition.unit(food.input.unit());
        Nutrients converted = selected.forInput(food.input);
        if (converted != null) {
            lines.add(getString(R.string.meal_nutrition_portion_values, nutrientValues(converted)));
        } else {
            int message = !MealLog.clean(food.input.unit()).isEmpty() && !unit.equals(selected.basisUnit())
                    ? R.string.meal_nutrition_unit_mismatch : R.string.meal_nutrition_enter_portion;
            lines.add(getString(message, selected.basisUnit()));
        }
        setNutritionText(preview, TextUtils.join("\n", lines));
    }

    private static void setNutritionText(TextView view, String text) {
        view.setText(text);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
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
            int writing = screen.pending instanceof Complete ? R.string.meal_day_writing : R.string.meal_writing;
            label(page, getString(writing)).setId(R.id.meal_notice);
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
        Button date = button(id, dayLabel(day), false, enabled, () -> chooseDate(day, selected));
        date.setContentDescription(getString(R.string.meal_date, day));
        return date;
    }

    /** The year appears only when it is not this year. */
    static String dayLabel(LocalDate day) {
        return ExerciseRecordsDates.format(day, LocalDate.now()) + day.format(
                java.time.format.DateTimeFormatter.ofPattern(" (E)", java.util.Locale.KOREAN));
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
            if (dialog == next) {
                dialog = null;
                nutritionPickerFood = null;
            }
        });
        next.show();
    }

    private void dismissDialog() {
        AlertDialog previous = dialog;
        dialog = null;
        nutritionPickerFood = null;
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
            lines.add(foodTitle(food));
        }
        return TextUtils.join("\n", lines);
    }

    private String foodTitle(Food food) {
        String title = getString(R.string.meal_food_display, food.name(), food.amount().toPlainString(), food.unit());
        return food.basis() == Basis.UNSPECIFIED ? title : getString(R.string.meal_quantity_basis,
                title, getString(MealPhotoReview.basisLabel(food.basis())));
    }

    private String savedNutrition(Food food) {
        Source source = food.source();
        String method = food.method();
        String kind = source.kind();
        int type = switch (method) {
            case "MANUAL" -> PackagedFood.MANUAL.equals(kind)
                    ? R.string.packaged_manual : R.string.meal_nutrition_manual;
            case "AI_ESTIMATE" -> R.string.meal_nutrition_ai;
            case "LABEL", "label" -> R.string.meal_nutrition_label;
            case "CATALOG" -> "PRODUCT".equals(kind) ? R.string.meal_nutrition_product
                    : "STANDARD".equals(kind) ? R.string.meal_nutrition_standard : R.string.meal_nutrition_catalog;
            default -> R.string.meal_nutrition_unclassified;
        };
        List<String> lines = new ArrayList<>();
        boolean packaged = PackagedFood.hasSource(food);
        lines.add((packaged ? PackagedFoodActivity.nutrientSummary(this, food.nutrients())
                : nutrientValues(food.nutrients(), true)) + " · " + getString(type));
        addSourceDetails(lines, source);
        boolean converted = MealNutrition.showsConversion(food);
        if (converted || PackagedFood.showsConversion(food)) {
            lines.add(getString(R.string.meal_nutrition_ratio, decimal(food.amount()), food.unit(),
                    decimal(source.basisAmount()), source.basisUnit()));
        }
        String recognition = converted ? getString(R.string.meal_nutrition_user_selected)
                : MealPhotoResult.CONFIRMED.equals(source.recognition())
                        ? getString(R.string.meal_photo_origin_confirmed)
                        : packaged && PackagedFood.CONFIRMED.equals(source.recognition())
                                ? getString(R.string.packaged_confirmed) : source.recognition();
        addSourceLine(lines, R.string.meal_nutrition_recognition, recognition);
        String correction = MealPhotoResult.CORRECTED.equals(source.correction())
                ? getString(R.string.meal_photo_origin_corrected)
                : MealPhotoResult.CONFIRMED.equals(source.correction())
                        ? getString(R.string.meal_photo_origin_confirmed)
                        : packaged && PackagedFood.CORRECTED.equals(source.correction())
                                ? getString(R.string.packaged_corrected) : source.correction();
        addSourceLine(lines, R.string.meal_nutrition_correction, correction);
        return TextUtils.join("\n", lines);
    }

    private void addSourceDetails(List<String> lines, Source source) {
        addSourceLine(lines, R.string.meal_nutrition_provider, source.provider());
        addSourceLine(lines, R.string.meal_nutrition_id, source.dataId());
        if (source.dataVersion() != null && !MealLog.clean(source.dataVersion()).isEmpty()) lines.add(source.dataVersion());
        if (source.basisAmount() != null) {
            String unit = source.basisUnit() == null ? "" : " " + source.basisUnit();
            addSourceLine(lines, R.string.meal_nutrition_basis, decimal(source.basisAmount()) + unit);
        } else {
            addSourceLine(lines, R.string.meal_nutrition_basis_unit, source.basisUnit());
        }
        addSourceLine(lines, R.string.meal_nutrition_original, source.link());
    }

    private void addSourceLine(List<String> lines, int resource, String value) {
        if (value != null && !MealLog.clean(value).isEmpty()) lines.add(getString(resource, value));
    }

    private String nutrientValues(Nutrients nutrients) {
        return nutrientValues(nutrients, false);
    }

    private String nutrientValues(Nutrients nutrients, boolean saved) {
        List<String> values = new ArrayList<>();
        addNutrient(values, R.string.meal_nutrition_calories, nutrients.calories(), "kcal");
        addNutrient(values, R.string.meal_nutrition_carbohydrate, nutrients.carbohydrate(), "g");
        addNutrient(values, R.string.meal_nutrition_protein, nutrients.protein(), "g");
        addNutrient(values, R.string.meal_nutrition_fat, nutrients.fat(), "g");
        addNutrient(values, R.string.meal_nutrition_sugar, nutrients.sugar(), "g");
        addNutrient(values, R.string.meal_nutrition_fiber, nutrients.fiber(), "g");
        addNutrient(values, R.string.meal_nutrition_saturated_fat, nutrients.saturatedFat(), "g");
        addNutrient(values, R.string.meal_nutrition_sodium, nutrients.sodium(), "mg");
        addNutrient(values, R.string.meal_nutrition_cholesterol, nutrients.cholesterol(), "mg");
        if (values.isEmpty()) return getString(R.string.meal_nutrition_all_unknown);
        // In the day's list, only a gap in the four totals above it needs a remark on every food.
        boolean gap = nutrients.calories() == null || nutrients.carbohydrate() == null
                || nutrients.protein() == null || nutrients.fat() == null;
        if (saved ? gap : nutrients.hasUnknown()) values.add(getString(R.string.meal_food_unknown));
        return TextUtils.join(" · ", values);
    }

    private void addNutrient(List<String> values, int label, BigDecimal value, String unit) {
        if (value != null) values.add(getString(R.string.meal_nutrition_value, getString(label), decimal(value), unit));
    }

    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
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
