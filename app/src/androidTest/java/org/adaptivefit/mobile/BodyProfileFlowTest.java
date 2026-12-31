package org.adaptivefit.mobile;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import static org.adaptivefit.mobile.BodyProfileInput.Field;

/** Synthetic fixtures. Run each independent phase on cleared target app data. */
public final class BodyProfileFlowTest extends Instrumentation implements Application.ActivityLifecycleCallbacks {
    private static final int[] INPUTS = {R.id.profile_weight, R.id.profile_fat, R.id.profile_muscle,
            R.id.profile_height, R.id.profile_goal_weight};
    private static final int[] SAVES = {R.string.save_body_weight, R.string.profile_save_fat,
            R.string.profile_save_muscle, R.string.profile_save_height, R.string.profile_save_goal_weight};
    private static final String[] STORED = {"80", "25.6", "32.4", "160", "72.25"};
    private static final String[] DRAFTS = {"83.46", "28.7", "", "169.9", "74.65"};
    private static final String[] PRIVATE_VALUES = {"82.63", "24.7", "33.9", "174.8", "74.81"};
    private static final String ROLLOVER_WEIGHT = "84.68", ROLLOVER_LEGACY_WEIGHT = "89.63";
    private static final long WAIT = 10_000;
    private static final long CLOCK_TOLERANCE_MILLIS = 2_000;
    private static final int FRAME_RGB_TOLERANCE = 4;
    private static final int FRAME_EDGE_CONTRAST = 48;
    private static final double FRAME_MIN_MATCH = .98;
    private static final double FRAME_MIN_EDGE_MATCH = .90;

    private Context app;
    private Bundle args;
    private LocalDate today;
    private volatile Activity resumed;
    private volatile int pauses;
    private BodyProfileActivity page;
    private String stage = "initialization";

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override public void onStart() {
        app = getTargetContext().getApplicationContext();
        Application application = (Application) app;
        application.registerActivityLifecycleCallbacks(this);
        today = LocalDate.now();
        var originalConnector = CoachHttp.connector;
        AtomicInteger unexpected = new AtomicInteger();
        CoachHttp.connector = url -> {
            unexpected.incrementAndGet();
            return new FakeHttp.Exchange(url, exchange -> FakeHttp.Answer.status(503, "{}"), null);
        };
        String phase = args.getString("phase", "");
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            if (args.containsKey("today")) check(today.equals(LocalDate.parse(args.getString("today"))), "initial local date");
            stage = phase;
            switch (phase) {
                case "fresh" -> fresh();
                case "storage" -> storage();
                case "reviewStorage" -> reviewStorage();
                case "dates" -> dates();
                case "display" -> display();
                case "beforeRestart" -> beforeRestart();
                case "afterRestart" -> afterRestart();
                case "afterUpgrade" -> afterUpgrade();
                case "deleteRollover" -> deleteRollover();
                case "foregroundRollover" -> foregroundRollover();
                case "coach" -> coach(unexpected);
                default -> throw new AssertionError("Select a phase");
            }
            if (!"foregroundRollover".equals(phase)) {
                check(today.equals(LocalDate.now()), "local date remained fixed for phase");
            }
            check(unexpected.get() == 0, "unexpected provider request");
            result.putString("stream", "\nPASS body profile " + phase + " on " + today + "\n");
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            if ("display".equals(phase)) captureDisplayFailure(failure);
            result.putString("stream", "\nFAIL body profile " + stage + " · "
                    + android.util.Log.getStackTraceString(failure) + "\n");
        } finally {
            application.unregisterActivityLifecycleCallbacks(this);
            CoachHttp.connector = originalConnector;
        }
        finish(code, result);
    }

    private void fresh() throws Exception {
        Map<String, String> initial = dataFiles(app);
        check(initial.isEmpty(), "fresh app data");
        DashboardActivity home = launchHome();
        await(() -> home.findViewById(R.id.body_status) != null
                && text(home.findViewById(R.id.body_status)).equals(app.getString(R.string.body_empty)), "first home read");
        MyPageActivity my = clickAndScreen(home.findViewById(R.id.tab_my), MyPageActivity.class);
        check(initial.equals(dataFiles(app)), "my first read leaves files intact");
        page = clickAndScreen(my.findViewById(R.id.my_personal), BodyProfileActivity.class);
        assertHeading();
        check(initial.equals(dataFiles(app)), "profile first read leaves files intact");
        input(0, "");
        tap(findText(page, app.getString(R.string.save_body_weight)));
        check(hasText(page, app.getString(R.string.invalid_body_kg)), "invalid weight feedback");
        check(initial.equals(dataFiles(app)), "invalid input leaves files intact");
        backTo(my);
        tap(my.findViewById(R.id.tab_home));
        await(() -> resumed == home && hasText(home, app.getString(R.string.body_empty)), "same home updated");
        check(initial.equals(dataFiles(app)), "home return leaves files intact");

        MainActivity chooser = clickAndScreen(home.findViewById(R.id.tab_workout), MainActivity.class);
        check(!hasText(chooser, app.getString(R.string.coaching_title)), "no body profile in exercise chooser");
        check(!hasText(chooser, app.getString(R.string.coach_settings_title)), "#49 moved connection from chooser");
        tap(chooser.findViewById(R.id.tab_my));
        my = screen(MyPageActivity.class);
        SettingsActivity settings = clickAndScreen(my.findViewById(R.id.my_settings), SettingsActivity.class);
        check(hasText(settings, app.getString(R.string.coach_settings_title)), "#49 connection available in Settings");
        backTo(my);
        page = clickAndScreen(my.findViewById(R.id.my_personal), BodyProfileActivity.class);
        check(initial.equals(dataFiles(app)), "navigation leaves files intact");
        if ("number".equals(args.getString("firstWrite"))) save(0, "80");
        else tap(findText(page, app.getString(R.string.goal_growth)));
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database(app).getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            check(db.getVersion() == 1 && DatabaseUtils.queryNumEntries(db, "coaching") == 1, "first valid write creates v1");
        }
    }

    private void storage() throws Exception {
        readOnlyFixtures();
        if ("readOnly".equals(args.getString("scope"))) return;
        corruptScreen();
        LocalDate past = today.minusDays(2);
        LocalDate dbOnly = today.plusDays(2), legacyOnly = today.plusDays(3), overlap = today.plusDays(4);
        LocalDate failed = today.plusDays(5), interrupted = today.plusDays(6);
        SharedPreferences preferences = prefs(app);
        check(preferences.edit().putString(legacyOnly.toString(), "88.3").commit(), "legacy-only fixture");
        try (CoachingStore store = new CoachingStore(app)) {
            check(store.deleteProfileWeight(legacyOnly) == CoachingStore.Deletion.DELETED, "legacy-only delete");
            check(!database(app).exists() && !preferences.contains(legacyOnly.toString()), "legacy-only delete creates no DB");
            check(preferences.edit().putString("goal", CoachingStore.LOSS).putString(past.toString(), "91.4")
                    .putString(legacyOnly.toString(), "88.3").putString(overlap.toString(), "89.3")
                    .putString(failed.toString(), "90.3").putString(interrupted.toString(), "94.3").commit(), "legacy fixture");
            store.saveWeight(dbOnly, decimal("305.125"));
            store.saveWeight(overlap, decimal("84.3"));
            store.saveWeight(failed, decimal("85.3"));
            store.saveWeight(interrupted, decimal("86.3"));
            store.saveWeight(today, decimal("80"));
            expect(CoachingStore.FutureMeasurement.class,
                    () -> store.saveProfileMeasurement(Field.WEIGHT, today.plusDays(1), decimal("80")));
            expect(CoachingStore.FutureMeasurement.class,
                    () -> store.saveProfileMeasurement(Field.FAT, dbOnly, decimal("20")));
            check(store.deleteProfileWeight(today) == CoachingStore.Deletion.NOT_FUTURE, "today cannot be deleted");

            page = openFromMy(launchHome());
            check(row(dbOnly) != null && find(row(dbOnly), view -> text(view).contains("305.125")) != null,
                    "out-of-range existing weight visible unrounded");
            tap(row(dbOnly).findViewById(R.id.profile_row_edit));
            check(raw(0).equals("305.125") && !page.findViewById(R.id.profile_fat).isShown(), "future editing offers weight");
            save(0, "84.2");
            tap(row(overlap).findViewById(R.id.profile_row_compare));
            check(text(page.findViewById(R.id.profile_comparison)).contains("-0.1"), "future comparison");
            confirm(dbOnly, false);
            check(row(dbOnly) != null, "cancel keeps DB-only row");
            for (LocalDate day : List.of(dbOnly, legacyOnly, overlap)) {
                confirm(day, true);
                check(row(day) == null, "deleted row removed " + day);
                check(!CoachingStore.readWeights(app, day).containsKey(day)
                        && !store.measurementDates(day, day.plusDays(1)).contains(day)
                        && store.weight(day) == null, "deleted weight absent from all consumers");
            }
            check(CoachingStore.LOSS.equals(store.goal()) && store.weight(past).compareTo(decimal("91.4")) == 0,
                    "deletions preserve other keys");
            check(store.getWritableDatabase().getVersion() == 1, "v1 preserved");

            stage = "storage failure injection";
            store.getWritableDatabase().execSQL("CREATE TRIGGER body_profile_reject BEFORE DELETE ON coaching "
                    + "WHEN OLD.key = '" + failed + "' BEGIN SELECT RAISE(ABORT, 'fixture'); END");
            expect(RuntimeException.class, () -> store.deleteProfileWeight(failed));
            check(preferences.contains(failed.toString()) && store.weight(failed).compareTo(decimal("85.3")) == 0,
                    "SQL failure leaves both copies");
            store.getWritableDatabase().execSQL("DROP TRIGGER body_profile_reject");
            Context failingCommit = wrappedCommit(failed, () -> {}, true);
            try (CoachingStore writer = new CoachingStore(failingCommit)) {
                expect(IllegalStateException.class, () -> writer.deleteProfileWeight(failed));
            }
            check(preferences.getString(failed.toString(), "").equals("90.3")
                    && store.weight(failed).compareTo(decimal("85.3")) == 0, "failed legacy commit restores memory and rolls back SQL");
            check(store.deleteProfileWeight(failed) == CoachingStore.Deletion.DELETED, "legacy failure explicit retry");

            try (CoachingStore writer = new CoachingStore(wrappedCommit(interrupted, () -> {
                throw new IllegalStateException("fixture interruption");
            }, false))) {
                expect(IllegalStateException.class, () -> writer.deleteProfileWeight(interrupted));
            }
            check(!preferences.contains(interrupted.toString()) && store.weight(interrupted).compareTo(decimal("86.3")) == 0,
                    "interrupted call leaves DB authoritative");
            check(store.deleteProfileWeight(interrupted) == CoachingStore.Deletion.DELETED, "DB-only explicit retry");

            stage = "storage direct consumer compatibility";
            try (WorkoutStore workouts = new WorkoutStore(app)) {
                var feedback = new FeedbackRepository(workouts, store);
                var range = FeedbackRepository.Unit.MONTH;
                String cardio = workouts.newCardio();
                workouts.editCardio(cardio, "15");
                workouts.selectCardioType(cardio, 1);
                long receipt = workouts.finishCardio(cardio);
                var dashboard = new DashboardRepository(app);
                var dates = new DashboardDateRange(past, today.plusDays(1), ZoneId.systemDefault());
                var beforeDays = dashboard.read(dates).days();
                var before = feedback.period(today, range);
                var beforeReceipt = feedback.receipt(receipt);
                store.saveProfileScalar(Field.HEIGHT, decimal("160"));
                store.saveProfileScalar(Field.GOAL, decimal("72.25"));
                store.saveProfileMeasurement(Field.FAT, today, decimal("25.6"));
                store.saveProfileMeasurement(Field.MUSCLE, past, decimal("32.4"));
                var after = feedback.period(today, range);
                var afterReceipt = feedback.receipt(receipt);
                check(before.weights().equals(after.weights()) && before.goal().equals(after.goal())
                        && beforeReceipt.weights().equals(afterReceipt.weights())
                        && beforeReceipt.goal().equals(afterReceipt.goal()), "local period and receipt unchanged");
                var days = dashboard.read(dates).days();
                check(days.equals(beforeDays) && days.get(past).weightKg().compareTo(decimal("91.4")) == 0
                        && days.get(today).weightKg().compareTo(decimal("80")) == 0, "dashboard half-open range unchanged");
                var weights = CoachingStore.readWeights(app, today);
                check(weights.keySet().equals(Set.of(past, today)) && weights.get(past).compareTo(decimal("91.4")) == 0
                                && weights.get(today).compareTo(decimal("80")) == 0,
                        "new v1 keys stay outside weight range");
            }
        }
    }

    private void corruptScreen() throws Exception {
        File original = database(app);
        check(!original.exists() && (original.getParentFile().isDirectory() || original.getParentFile().mkdirs()),
                "no coaching database before corrupt fixture");
        write(original, "synthetic invalid SQLite content");
        var before = dataFiles(app);
        try {
            DashboardActivity home = launchHome();
            page = openFromMy(home);
            check(hasText(page, app.getString(R.string.coaching_read_failed)), "corrupt profile read visible");
            tap(findText(page, app.getString(R.string.profile_retry)));
            check(hasText(page, app.getString(R.string.coaching_read_failed)), "corrupt retry still reports read failure");
            input(0, "80");
            tap(findText(page, app.getString(R.string.save_body_weight)));
            check(hasText(page, app.getString(R.string.coaching_save_failed)) && raw(0).equals("80"),
                    "corrupt save preserves draft");
            DashboardActivity updated = goHome();
            await(() -> hasText(updated, app.getString(R.string.body_error)), "corrupt first home read reported");
            check(before.equals(dataFiles(app)), "real screen and home preserve corrupt file bytes");
        } finally {
            check(SQLiteDatabase.deleteDatabase(original), "remove synthetic corrupt fixture");
        }
    }

    private void reviewStorage() throws Exception {
        String heightKey = Field.HEIGHT.key;
        LocalDate previous = today.minusDays(1);
        String fatKey = Field.FAT.key + previous;
        String rowValue = "SELECT typeof(value) || ':' || hex(value) FROM coaching WHERE key = ?";
        try (CoachingStore store = new CoachingStore(app)) {
            store.saveGoal(CoachingStore.LOSS);
            store.saveWeight(today, decimal("80"));
            store.saveProfileScalar(Field.GOAL, decimal("72.25"));
            store.saveProfileMeasurement(Field.FAT, today, decimal("25.6"));
            store.saveProfileMeasurement(Field.MUSCLE, today, decimal("32.4"));
            SQLiteDatabase db = store.getWritableDatabase();
            check(db.getVersion() == 1, "v1 corrupt-row fixture");
            db.execSQL("INSERT INTO coaching VALUES (?, X'31373000')", new Object[]{heightKey});
            db.execSQL("INSERT INTO coaching VALUES (?, X'32312E32')", new Object[]{fatKey});

            DashboardActivity home = launchHome();
            composition(home, "25.6", "32.4", "normal composition with damaged rows");
            page = openFromMy(home);
            assertHeading();
            String readError = app.getString(R.string.coaching_read_failed);
            View height = (View) page.findViewById(R.id.profile_height).getParent().getParent();
            check(!findText(page, app.getString(R.string.profile_retry)).isShown()
                    && find(height, view -> text(view).equals(app.getString(R.string.profile_current, readError))) != null
                    && find(row(previous), view -> text(view).equals(app.getString(R.string.profile_item,
                            app.getString(R.string.profile_fat), readError))) != null, "damaged keys show field errors");
            assertInputs(new String[]{"80", "25.6", "32.4", "", "72.25"});

            String supplementaryDigits = "𝟠𝟘";
            input(0, supplementaryDigits);
            tap(findText(page, app.getString(R.string.save_body_weight)));
            await(() -> resumed == page && page.hasWindowFocus()
                    && hasText(page, app.getString(R.string.invalid_body_kg)), "invalid number on the same screen");
            check(raw(0).equals(supplementaryDigits) && store.weight(today).compareTo(decimal("80")) == 0,
                    "invalid draft stays visible and stored weight is unchanged");

            save(0, "81.25");
            save(1, "26.1");
            save(4, "73");
            tap(findText(page, app.getString(R.string.goal_growth)));
            var saved = CoachingStore.readProfile(app);
            check(CoachingStore.GROWTH.equals(saved.goal())
                    && saved.value(Field.WEIGHT, today).number().compareTo(decimal("81.25")) == 0
                    && saved.value(Field.GOAL, null).number().compareTo(decimal("73")) == 0
                    && saved.value(Field.FAT, today).number().compareTo(decimal("26.1")) == 0,
                    "normal values remain writable");
            check(saved.value(Field.HEIGHT, null).error() && saved.value(Field.FAT, previous).error()
                    && DatabaseUtils.stringForQuery(db, rowValue, new String[]{heightKey}).equals("blob:31373000")
                    && DatabaseUtils.stringForQuery(db, rowValue, new String[]{fatKey}).equals("blob:32312E32"),
                    "both damaged values retain their original storage type and bytes");
            DashboardActivity updated = goHome();
            composition(updated, "26.1", "32.4", "edited composition after refresh");
        }
    }

    private void readOnlyFixtures() throws Exception {
        File directory = Files.createTempDirectory(app.getCacheDir().toPath(), "body-profile-read").toFile();
        Context isolated = new ContextWrapper(app) {
            @Override public File getDataDir() { return directory; }
            @Override public File getDatabasePath(String name) { return new File(directory, "databases/" + name); }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                throw new AssertionError("read path used SharedPreferences");
            }
        };
        LocalDate previous = today.minusDays(1);
        File xml = new File(directory, "shared_prefs/coaching.xml");
        File bak = new File(xml.getPath() + ".bak");
        File dbFile = database(isolated);
        try {
            check(xml.getParentFile().mkdirs() && dbFile.getParentFile().mkdirs(), "fixture directories");
            check(CoachingStore.readProfile(isolated).measurements().isEmpty() && !dbFile.exists(), "empty isolated read");
            write(xml, legacyXml(previous, "82.1"));
            assertReadOnly(isolated, previous, "82.1");
            write(bak, legacyXml(previous, "305.125"));
            assertReadOnly(isolated, previous, "305.125");
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)) {
                new CoachingStore(isolated).onCreate(db);
                db.setVersion(1);
                db.execSQL("INSERT INTO coaching VALUES (?, ?)", new Object[]{previous.toString(), "81.4"});
            }
            assertReadOnly(isolated, previous, "81.4");
            write(bak, "<map><string");
            check(CoachingStore.readProfile(isolated).value(Field.WEIGHT, previous).number().compareTo(decimal("81.4")) == 0
                    && CoachingStore.readProfile(isolated).value(Field.WEIGHT, today).error(), "malformed fallback is scoped");
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                db.setVersion(2);
            }
            assertUnreadable(isolated);
            write(dbFile, "invalid SQLite content");
            assertUnreadable(isolated);
        } finally {
            Files.deleteIfExists(bak.toPath());
            Files.deleteIfExists(xml.toPath());
            SQLiteDatabase.deleteDatabase(dbFile);
            Files.deleteIfExists(xml.getParentFile().toPath());
            Files.deleteIfExists(dbFile.getParentFile().toPath());
            Files.deleteIfExists(directory.toPath());
        }
    }

    private void assertReadOnly(Context context, LocalDate day, String expected) throws Exception {
        var before = dataFiles(context);
        var profile = CoachingStore.readProfile(context);
        check(CoachingStore.LOSS.equals(profile.goal()) && profile.value(Field.WEIGHT, day).number()
                .compareTo(decimal(expected)) == 0 && profile.value(Field.WEIGHT, day.plusDays(1)).error(),
                "authoritative scoped legacy values");
        check(before.equals(dataFiles(context)), "read-only fixture files and hashes");
    }

    private static void assertUnreadable(Context context) throws Exception {
        var before = dataFiles(context);
        expect(RuntimeException.class, () -> CoachingStore.readProfile(context));
        check(before.equals(dataFiles(context)), "unreadable file is preserved");
    }

    private static String legacyXml(LocalDate date, String weight) {
        return "<map><string name=\"goal\">loss</string><string name=\"" + date + "\">" + weight
                + "</string><int name=\"" + date.plusDays(1) + "\" value=\"73\"/></map>";
    }

    private void dates() throws Exception {
        check(today.equals(LocalDate.of(2027, 1, 9)), "set AVD date to 2027-01-09");
        check(!Locale.KOREAN.getLanguage().equals(Locale.getDefault().getLanguage()), "non-Korean device locale");
        LocalDate currentYear = LocalDate.of(2027, 1, 8), priorYear = LocalDate.of(2026, 1, 8);
        try (CoachingStore store = new CoachingStore(app)) {
            store.saveWeight(currentYear, decimal("79.2"));
            store.saveWeight(priorYear, decimal("80.5"));
        }
        page = openFromMy(launchHome());
        tap(row(currentYear).findViewById(R.id.profile_row_edit));
        tap(row(priorYear).findViewById(R.id.profile_row_compare));
        assertDates(currentYear, "1월 8일", "79.2", priorYear, "2026년 1월 8일", "80.5", "-1.3");
        tap(row(priorYear).findViewById(R.id.profile_row_edit));
        tap(row(currentYear).findViewById(R.id.profile_row_compare));
        assertDates(priorYear, "2026년 1월 8일", "80.5", currentYear, "1월 8일", "79.2", "+1.3");
        check(CoachingStore.readWeights(app, today).keySet().equals(Set.of(priorYear, currentYear)), "ISO database keys");
    }

    private void assertDates(LocalDate selected, String selectedLabel, String selectedWeight,
                             LocalDate baseline, String baselineLabel, String baselineWeight, String difference) {
        String comparison = text(page.findViewById(R.id.profile_comparison));
        signal("PROFILE_COMPARISON selected=" + selected + " baseline=" + baseline + "\n" + comparison);
        check(text(page.findViewById(R.id.profile_selected)).equals(app.getString(R.string.record_date, selectedLabel))
                && text(page.findViewById(R.id.profile_baseline)).equals(app.getString(R.string.reference_date, baselineLabel)),
                "Korean date controls");
        String expected = app.getString(R.string.weight_comparison,
                baselineLabel, app.getString(R.string.value_kg, baselineWeight),
                selectedLabel, app.getString(R.string.value_kg, selectedWeight),
                app.getString(R.string.value_kg, difference));
        check(expected.equals(comparison), "Korean date comparison and sign; expected:\n" + expected
                + "\nactual:\n" + comparison);
        check(find(row(selected), view -> text(view).equals(selectedLabel)) != null
                && find(row(baseline), view -> text(view).equals(baselineLabel)) != null, "Korean history dates");
        Bundle bundle = saved();
        check(selected.toString().equals(bundle.getString("selected")) && baseline.toString().equals(bundle.getString("baseline")),
                "ISO Bundle dates");
    }

    private void beforeRestart() throws Exception {
        page = openFromMy(launchHome());
        saveProfile();
        for (int index = 0; index < INPUTS.length; index++) input(index, DRAFTS[index]);
        assertPrivateState();
    }

    private void afterRestart() throws Exception {
        page = openFromMy(launchHome());
        assertInputs(STORED);
        check(((RadioButton) findText(page, app.getString(R.string.goal_growth))).isChecked(), "stored goal restored");
    }

    private void afterUpgrade() throws Exception {
        LocalDate legacyDay = LocalDate.of(2026, 1, 6), dbDay = LocalDate.of(2026, 1, 8);
        Map<String, String> before = legacyHashes();
        check(!before.isEmpty(), "upgraded authoritative preferences supplied");
        page = openFromMy(launchHome());
        check(((RadioButton) findText(page, app.getString(R.string.goal_maintain))).isChecked(), "upgraded goal");
        tap(row(dbDay).findViewById(R.id.profile_row_edit));
        check(raw(0).equals("79.2"), "DB overrides legacy after upgrade");
        tap(row(legacyDay).findViewById(R.id.profile_row_edit));
        check(raw(0).equals("305.125"), "legacy-only weight survived update");
        save(0, "78.41");
        check(before.equals(legacyHashes())
                && CoachingStore.readWeights(app, today).get(legacyDay).compareTo(decimal("78.41")) == 0,
                "DB correction preserves legacy key");
        try (CoachingStore store = new CoachingStore(app)) {
            check(store.getWritableDatabase().getVersion() == 1, "updated schema remains v1");
        }
    }

    private Map<String, String> legacyHashes() throws Exception {
        Map<String, String> files = dataFiles(app);
        files.keySet().removeIf(path -> !path.startsWith("shared_prefs/coaching.xml"));
        return files;
    }

    private void display() throws Exception {
        String theme = args.getString("theme", "light");
        float font = "large".equals(args.getString("font")) ? 2f : 1f;
        boolean real = "real".equals(args.getString("recreate"));
        try (AutoCloseable unfreeze = real ? () -> setRotation(UiAutomation.ROTATION_UNFREEZE) : null) {
            if (real) setRotation(UiAutomation.ROTATION_FREEZE_0);
            display(theme, font, real);
        }
    }

    private void display(String theme, float font, boolean real) throws Exception {
        configureAccessibility();
        DashboardActivity home = launchHome();
        page = openFromMy(home);
        Configuration setup = page.getResources().getConfiguration();
        check(night(setup).equals(theme) && Math.abs(setup.fontScale - font) < .01f, "requested theme and font");
        if (real) check(setup.orientation == Configuration.ORIENTATION_PORTRAIT, "initial portrait configuration");
        assertHeading();
        // Keep today's composition empty so the first chart has exactly one point.
        tap(findText(page, app.getString(R.string.goal_growth)));
        save(0, STORED[0]);
        save(3, STORED[3]);
        save(4, STORED[4]);
        LocalDate first = today.minusDays(8), second = today.minusDays(6), third = today.minusDays(5);
        pick(first);
        save(1, "27.1");
        save(2, "29.1");
        DashboardActivity visibleHome = goHome();
        await(() -> visibleHome.findViewById(R.id.body_latest) != null, "first normal home refresh");
        BodyDetailActivity single = clickAndScreen(visibleHome.findViewById(R.id.home_body_slot), BodyDetailActivity.class);
        verifyPlot(single, R.id.body_fat_chart, "single-fat", new int[]{8}, new double[]{27.1});
        verifyPlot(single, R.id.body_muscle_chart, "single-muscle", new int[]{8}, new double[]{29.1});
        backTo(visibleHome);
        page = openFromMy(visibleHome);
        pick(second);
        save(1, "19.4");
        save(2, "37.2");
        pick(third);
        save(0, "81.5");
        save(1, "25.6");
        save(2, "32.4");
        save(3, "161.2");
        save(3, "160");
        save(4, "73.10");
        save(4, "72.25");
        pick(today);
        input(0, "301");
        tap(findText(page, app.getString(R.string.save_body_weight)));
        View error = findText(page, app.getString(R.string.profile_bad_range, 20, 300));
        check(error != null, "range error shown");
        screenshot(error, "error");
        assertTextLayout((TextView) error);
        pick(third);
        tap(row(today).findViewById(R.id.profile_row_compare));
        for (int index = 0; index < DRAFTS.length; index++) input(index, DRAFTS[index]);
        String comparison = text(page.findViewById(R.id.profile_comparison));
        check(comparison.equals(app.getString(R.string.weight_comparison,
                ExerciseRecordsDates.format(today, today), app.getString(R.string.value_kg, "80"),
                ExerciseRecordsDates.format(third, today), app.getString(R.string.value_kg, "81.5"),
                app.getString(R.string.value_kg, "+1.5"))), "confirmed weight comparison before recreation");
        assertPrivateState();
        assertAccessibility();
        screenshot(page.findViewById(R.id.profile_heading), "entry");
        screenshot(row(third), "history");
        if (real) {
            rotateProfile(UiAutomation.ROTATION_FREEZE_90, Configuration.ORIENTATION_LANDSCAPE, "landscape");
            assertDisplayState(comparison, "rotation to landscape");
            assertLandscapeTargets();
            try (AutoCloseable restoreTheme = () -> setNightMode(theme)) {
                String other = theme.equals("light") ? "dark" : "light";
                for (String next : List.of(other, theme)) {
                    BodyProfileActivity prior = page;
                    setNightMode(next);
                    waitForRecreation("theme " + next, prior,
                            activity -> night(activity.getResources().getConfiguration()).equals(next));
                    assertDisplayState(comparison, "theme " + next);
                    assertPrivateState();
                }
            }
            rotateProfile(UiAutomation.ROTATION_FREEZE_0, Configuration.ORIENTATION_PORTRAIT, "portrait");
            assertDisplayState(comparison, "rotation to portrait");
        } else {
            BodyProfileActivity prior = page;
            runOnMainSync(prior::recreate);
            await(() -> resumed instanceof BodyProfileActivity && resumed != prior, "configuration recreation");
            page = (BodyProfileActivity) resumed;
            reveal(page.findViewById(R.id.profile_heading));
            assertDisplayState(comparison, "recreation");
        }
        DashboardActivity updated = goHome();
        await(() -> text(updated.findViewById(R.id.body_remaining)).contains("-7.75"),
                "first home refresh after committed profile");
        BodyDetailActivity detail = clickAndScreen(updated.findViewById(R.id.home_body_slot), BodyDetailActivity.class);
        await(() -> text(detail.findViewById(R.id.body_bmi)).contains("31.3")
                && text(detail.findViewById(R.id.body_height)).contains("160")
                && text(detail.findViewById(R.id.body_fat)).contains("25.6")
                && text(detail.findViewById(R.id.body_muscle)).contains("32.4")
                && text(detail.findViewById(R.id.body_goal)).contains("72.25"), "operational values and BMI");
        View weight = detail.findViewById(R.id.body_weight_chart);
        check(weight.getContentDescription().toString().contains(
                app.getString(R.string.body_goal_legend, app.getString(R.string.body_weight_amount, "72.25"))), "goal legend");
        try (Capture capture = capture(weight, weight.findViewById(R.id.body_chart_plot), detail.getWindow(),
                "weight")) {
            int inset = plotInset(detail);
            Rect plot = capture.sample();
            int color = detail.getColor(R.color.ink);
            int y = plot.bottom - inset;
            if (!horizontalDashes(capture.image(), plot, y, color, inset)) {
                throw plotFailure("weight", capture, "goal dashes at screen y=" + y + " expected " + argb(color));
            }
        }
        verifyPlot(detail, R.id.body_fat_chart, "detail", new int[]{8, 6, 5}, new double[]{27.1, 19.4, 25.6});
        verifyPlot(detail, R.id.body_muscle_chart, "detail-muscle", new int[]{8, 6, 5}, new double[]{29.1, 37.2, 32.4});
    }

    /** Home shows the weight. Its line leads to the rest of the body values. */
    private void composition(DashboardActivity home, String fat, String muscle, String label) throws Exception {
        await(() -> home.findViewById(R.id.body_latest) != null, label + ", home line");
        BodyDetailActivity detail = clickAndScreen(home.findViewById(R.id.home_body_slot), BodyDetailActivity.class);
        await(() -> text(detail.findViewById(R.id.body_fat)).contains(fat)
                && text(detail.findViewById(R.id.body_muscle)).contains(muscle), label);
        backTo(home);
    }

    private DashboardActivity goHome() throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        MyPageActivity my = screen(MyPageActivity.class);
        return clickAndScreen(my.findViewById(R.id.tab_home), DashboardActivity.class);
    }

    private static String night(Configuration configuration) {
        return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES ? "dark" : "light";
    }

    private void assertDisplayState(String comparison, String change) throws Exception {
        assertInputs(DRAFTS);
        check(comparison.equals(text(page.findViewById(R.id.profile_comparison))), change + " preserves confirmed comparison");
    }

    private void setRotation(int rotation) {
        check(getUiAutomation().setRotation(rotation), "UiAutomation.setRotation(" + rotation + ")");
    }

    private void rotateProfile(int rotation, int orientation, String direction) throws Exception {
        BodyProfileActivity prior = page;
        setRotation(rotation);
        waitForRecreation("rotation to " + direction, prior,
                activity -> activity.getResources().getConfiguration().orientation == orientation);
    }

    private void setNightMode(String theme) throws Exception {
        String mode = theme.equals("dark") ? "yes" : "no";
        try (var output = new ParcelFileDescriptor.AutoCloseInputStream(
                getUiAutomation().executeShellCommand("cmd uimode night " + mode))) {
            // EOF means the shell command has finished; recreation still requires a new Activity and uiMode.
            while (output.read() != -1) { }
        }
    }

    private void waitForRecreation(String change, BodyProfileActivity previous, Predicate<Activity> configuration)
            throws Exception {
        long end = SystemClock.uptimeMillis() + 90_000;
        while (SystemClock.uptimeMillis() < end) {
            Activity activity = resumed;
            if (activity instanceof BodyProfileActivity current && activity != previous && configuration.test(current)) {
                page = current;
                reveal(page.findViewById(R.id.profile_heading));
                signal("RECREATED " + change);
                return;
            }
            SystemClock.sleep(75);
        }
        throw new AssertionError("AVD did not apply " + change);
    }

    private void assertLandscapeTargets() throws Exception {
        List<View> controls = new ArrayList<>();
        runOnMainSync(() -> collectVisibleControls(page.findViewById(android.R.id.content), controls));
        check(!controls.isEmpty(), "landscape profile controls present");
        for (View control : controls) {
            Rect bounds = reveal(control);
            check(bounds.width() == control.getWidth() && bounds.height() == control.getHeight(),
                    "landscape profile control fully visible: " + targetName(control));
        }
        signal("LANDSCAPE profile controls reachable: " + controls.size());
    }

    private static void collectVisibleControls(View view, List<View> controls) {
        if (!view.isShown()) return;
        if (view instanceof Button || view instanceof EditText) controls.add(view);
        if (view instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                collectVisibleControls(group.getChildAt(index), controls);
            }
        }
    }

    private void assertAccessibility() throws Exception {
        View heading = page.findViewById(R.id.profile_heading);
        reveal(heading);
        var headingNodes = awaitWindowNodes(R.id.profile_heading);
        check(headingNodes.size() == 1 && headingNodes.get(0).isHeading()
                && app.getString(R.string.my_personal).contentEquals(headingNodes.get(0).getText()),
                "profile window accessible heading");
        assertEditorTraversal();
        int[] labels = {R.string.body_kg, R.string.profile_fat, R.string.profile_muscle,
                R.string.profile_height, R.string.profile_goal_weight};
        for (int index = 0; index < INPUTS.length; index++) {
            View editor = page.findViewById(INPUTS[index]);
            View group = (View) editor.getParent();
            reveal(group, true);
            var nodes = awaitWindowNodes(INPUTS[index]);
            check(nodes.size() == 1, "one node for input " + index);
            var node = nodes.get(0);
            var label = node.getLabeledBy();
            check(node.isEditable() && node.isVisibleToUser() && EditText.class.getName().contentEquals(node.getClassName()),
                    "numeric editor role");
            check(label != null && app.getString(labels[index]).contentEquals(label.getText()), "unit-bearing accessibility label");
            checkTarget(editor);
            Button save = (Button) findText(page, app.getString(SAVES[index]));
            reveal(save);
            checkTarget(save);
            assertTextLayout(save);
        }
        View selected = findText(page, app.getString(R.string.goal_growth));
        reveal(selected);
        String goal = app.getString(R.string.goal_growth);
        AccessibilityNodeInfo radio = awaitWindowNodes(goal, root -> root.findAccessibilityNodeInfosByText(goal)).stream()
                .filter(node -> RadioButton.class.getName().contentEquals(node.getClassName())).findFirst().orElse(null);
        check(radio != null && radio.isCheckable() && radio.isChecked(), "selected goal accessibility role and state");
        checkTarget(selected);
        check(contrast(page.getColor(R.color.ink), page.getColor(R.color.surface)) >= 4.5
                && contrast(page.getColor(R.color.ink), page.getColor(R.color.canvas)) >= 4.5
                && contrast(page.getColor(R.color.active), page.getColor(R.color.surface)) >= 3, "theme contrast tokens");
        assertHistoryAction(R.id.profile_row_edit, R.string.profile_edit_date);
        assertHistoryAction(R.id.profile_row_compare, R.string.profile_compare_date);
    }

    private void assertEditorTraversal() {
        String heading = app.getResources().getResourceName(R.id.profile_heading);
        var traversal = awaitWindowNodes("profile window traversal", root -> {
            if (root.findAccessibilityNodeInfosByViewId(heading).isEmpty()) return List.of();
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            collectWindowNodes(root, nodes);
            return nodes;
        });
        var actual = traversal.stream().filter(AccessibilityNodeInfo::isEditable)
                .map(AccessibilityNodeInfo::getViewIdResourceName).toList();
        var expected = Arrays.stream(INPUTS).mapToObj(app.getResources()::getResourceName).toList();
        check(actual.equals(expected), "editable window traversal expected " + expected + ", observed " + actual);
        for (int index = 0; index < traversal.size(); index++) {
            AccessibilityNodeInfo node = traversal.get(index);
            AccessibilityNodeInfo before = node.getTraversalBefore();
            AccessibilityNodeInfo after = node.getTraversalAfter();
            check((before == null || traversal.indexOf(before) > index)
                            && (after == null || traversal.indexOf(after) < index),
                    "explicit accessibility traversal conflicts with window order at " + node.getViewIdResourceName());
        }
    }

    private static void collectWindowNodes(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> nodes) {
        nodes.add(node);
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) collectWindowNodes(child, nodes);
        }
    }

    private void assertHistoryAction(int id, int label) throws Exception {
        Button button = row(today).findViewById(id);
        reveal(button, true);
        checkTarget(button);
        assertTextLayout(button);
        int ink = button.getCurrentTextColor();
        check(ink == page.getColor(R.color.active) && contrast(ink, page.getColor(R.color.canvas)) >= 4.5,
                "history action text contrast: " + targetName(button));
        String action = app.getString(label, ExerciseRecordsDates.format(today, today));
        check(awaitWindowNodes(action, root -> root.findAccessibilityNodeInfosByText(action)).stream()
                .anyMatch(node -> node.isClickable() && action.contentEquals(CatalogScreenEvidence.nodeName(node))), "dated record action: " + action);
    }

    private void checkTarget(View view) {
        int minimum = Foundation.size(page, R.dimen.touch);
        check(view.getWidth() >= minimum && view.getHeight() >= minimum, "48dp target");
    }

    private void configureAccessibility() {
        UiAutomation automation = getUiAutomation();
        var info = automation.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
    }

    private List<AccessibilityNodeInfo> awaitWindowNodes(int id) {
        String name = app.getResources().getResourceName(id);
        return awaitWindowNodes(name, root -> root.findAccessibilityNodeInfosByViewId(name));
    }

    private List<AccessibilityNodeInfo> awaitWindowNodes(String target,
            Function<AccessibilityNodeInfo, List<AccessibilityNodeInfo>> findNodes) {
        UiAutomation automation = getUiAutomation();
        long end = SystemClock.uptimeMillis() + WAIT;
        CharSequence activePackage;
        do {
            AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            activePackage = root == null ? null : root.getPackageName();
            var nodes = findAppWindowNodes(root, findNodes);
            if (!nodes.isEmpty()) return nodes;
            for (AccessibilityWindowInfo window : automation.getWindows()) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !window.isFocused()) continue;
                nodes = findAppWindowNodes(window.getRoot(), findNodes);
                if (!nodes.isEmpty()) return nodes;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("Timed out waiting for app accessibility node " + target
                + "; active package=" + activePackage);
    }

    private List<AccessibilityNodeInfo> findAppWindowNodes(AccessibilityNodeInfo root,
            Function<AccessibilityNodeInfo, List<AccessibilityNodeInfo>> findNodes) {
        return root != null && TextUtils.equals(app.getPackageName(), root.getPackageName())
                ? findNodes.apply(root) : List.of();
    }

    private void assertTextLayout(TextView label) {
        Layout layout = label.getLayout();
        check(layout != null && layout.getLineCount() > 0, "visible text layout");
        int last = layout.getLineCount() - 1;
        check(layout.getLineEnd(last) >= label.getText().length()
                && layout.getLineBottom(last) + label.getCompoundPaddingTop() <= label.getHeight(), "complete visible text");
        for (int line = 0; line <= last; line++) check(layout.getEllipsisCount(line) == 0, "no ellipsis");
    }

    private static double contrast(int a, int b) {
        double first = luminance(a), second = luminance(b);
        return (Math.max(first, second) + .05) / (Math.min(first, second) + .05);
    }

    private static double luminance(int color) {
        double red = linear((color >> 16) & 255), green = linear((color >> 8) & 255), blue = linear(color & 255);
        return .2126 * red + .7152 * green + .0722 * blue;
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private void verifyPlot(BodyDetailActivity detail, int chartId, String name, int[] offsets, double[] values)
            throws Exception {
        await(() -> detail.findViewById(chartId) != null, "body composition chart " + chartId);
        BodyChart chart = detail.findViewById(chartId);
        try (Capture capture = capture((View) chart.getParent(), chart.findViewById(R.id.body_chart_plot),
                detail.getWindow(), name)) {
            Rect plot = capture.sample();
            int inset = plotInset(detail);
            int color = detail.getColor(R.color.chart_body_soft);
            double low = Arrays.stream(values).min().orElseThrow(), high = Arrays.stream(values).max().orElseThrow();
            double[] x = new double[values.length], y = new double[values.length];
            for (int index = 0; index < values.length; index++) {
                x[index] = plot.left + inset + (29 - offsets[index]) * (plot.width() - 2.0 * inset) / 29;
                y[index] = low == high ? plot.exactCenterY() : plot.bottom - inset
                        - (values[index] - low) / (high - low) * (plot.height() - 2.0 * inset);
                assertPlotPixel(name, capture, color, x[index], y[index], true,
                        "measurement point " + index + " (today-" + offsets[index] + ", value=" + values[index] + ")");
            }
            for (int index = 1; index < values.length; index++) {
                for (double fraction : new double[]{.37, .63}) {
                    double px = x[index - 1] + fraction * (x[index] - x[index - 1]);
                    double py = y[index - 1] + fraction * (y[index] - y[index - 1]);
                    assertPlotPixel(name, capture, color, px, py, offsets[index - 1] - offsets[index] == 1,
                            "line exists only on consecutive dates (segment " + index + ", fraction=" + fraction + ")");
                }
            }
            int last = values.length - 1;
            String summary = detail.getString(R.string.body_chart_summary,
                    detail.getString(chartId == R.id.body_fat_chart ? R.string.body_fat : R.string.body_muscle),
                    values.length, ExerciseRecordsDates.format(today.minusDays(offsets[last]), today),
                    detail.getString(chartId == R.id.body_fat_chart ? R.string.body_percent : R.string.body_weight_amount,
                            BodyRecords.formatNumber(BigDecimal.valueOf(values[last]))));
            if (!chart.summary().toString().contains(summary)) {
                throw plotFailure(name, capture, "expected chart summary " + summary + ", actual " + chart.summary());
            }
            if (values.length > 1) savePng(capture.image(), name);
        }
    }

    private void assertPlotPixel(String name, Capture capture, int color, double x, double y, boolean present,
                                 String label) {
        Bitmap image = capture.image();
        if (pixelNear(image, color, x, y) == present) return;
        int px = (int) Math.round(x), py = (int) Math.round(y);
        StringBuilder pixels = new StringBuilder();
        for (int cy = Math.max(0, py - 1); cy <= Math.min(image.getHeight() - 1, py + 1); cy++) {
            pixels.append("\n  y=").append(cy).append(':');
            for (int cx = Math.max(0, px - 1); cx <= Math.min(image.getWidth() - 1, px + 1); cx++) {
                pixels.append(' ').append(cx).append('=').append(argb(image.getPixel(cx, cy)));
            }
        }
        throw plotFailure(name, capture, label + " at screen (" + x + ", " + y + "), expected "
                + argb(color) + (present ? " present" : " absent") + "; nearby pixels:" + pixels);
    }

    private static String argb(int color) {
        return String.format(Locale.ROOT, "#%08X", color);
    }

    private static boolean pixelNear(Bitmap image, int color, double x, double y) {
        int px = (int) Math.round(x), py = (int) Math.round(y);
        for (int cy = Math.max(0, py - 1); cy <= Math.min(image.getHeight() - 1, py + 1); cy++) {
            for (int cx = Math.max(0, px - 1); cx <= Math.min(image.getWidth() - 1, px + 1); cx++) {
                if (image.getPixel(cx, cy) == color) return true;
            }
        }
        return false;
    }

    private static int plotInset(Context context) {
        return Math.round(BodyChart.PLOT_INSET_DP * context.getResources().getDisplayMetrics().density);
    }

    private static boolean horizontalDashes(Bitmap image, Rect plot, int y, int color, int inset) {
        int changes = 0;
        boolean last = false;
        for (int x = plot.left + inset + 3; x < plot.right - inset - 3; x++) {
            boolean current = image.getPixel(x, y) == color || image.getPixel(x, y - 1) == color;
            if (current != last) changes++;
            last = current;
        }
        return changes >= 4;
    }

    private record Capture(Bitmap image, Rect target, Rect sample) implements AutoCloseable {
        @Override public void close() { image.recycle(); }
    }

    private Capture capture(View target, View sample, Window window, String name) throws Exception {
        Rect bounds = reveal(target, true);
        AtomicReference<Rect> sampleBounds = new AtomicReference<>();
        runOnMainSync(() -> sampleBounds.set(screenBounds(sample)));
        Rect plot = sampleBounds.get();
        Bitmap image = window == null ? takeScreenshot() : takePresentedScreenshot(window, target, bounds, name);
        AtomicReference<Boolean> stable = new AtomicReference<>();
        runOnMainSync(() -> {
            stable.set(layoutReady(target) && layoutReady(sample)
                    && bounds.equals(revealBounds(target, windowViewport(target.getRootView()), true))
                    && plot.equals(screenBounds(sample)));
        });
        Capture frame = new Capture(image, bounds, plot);
        if (!stable.get() || !new Rect(0, 0, image.getWidth(), image.getHeight()).contains(bounds)
                || plot.isEmpty() || !bounds.contains(plot)) {
            try (frame) {
                throw plotFailure(targetName(sample).replace('/', '-'), frame, "capture target moved or was clipped");
            }
        }
        return frame;
    }

    private Bitmap takePresentedScreenshot(Window window, View target, Rect bounds, String name) throws Exception {
        Bitmap submitted = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888);
        try {
            CountDownLatch copied = new CountDownLatch(1);
            AtomicInteger result = new AtomicInteger();
            runOnMainSync(() -> {
                int[] location = new int[2];
                target.getLocationInWindow(location);
                Rect source = new Rect(bounds);
                source.offsetTo(location[0], location[1]);
                PixelCopy.request(window, source, submitted, status -> {
                    result.set(status);
                    copied.countDown();
                }, new Handler(Looper.getMainLooper()));
            });
            check(copied.await(WAIT, TimeUnit.MILLISECONDS) && result.get() == PixelCopy.SUCCESS,
                    "copy of submitted chart window: " + targetName(target));

            int width = bounds.width(), height = bounds.height();
            int[] windowPixels = new int[width * height], screenPixels = new int[windowPixels.length];
            // getPixels returns non-premultiplied sRGB for both sources.
            submitted.getPixels(windowPixels, 0, width, 0, 0, width, height);
            // The window can submit a scrolled frame before the display compositor presents it.
            long end = SystemClock.uptimeMillis() + WAIT;
            do {
                Bitmap raw = takeScreenshot();
                Bitmap image = raw;
                boolean presented = false;
                try {
                    if (raw.getConfig() == Bitmap.Config.HARDWARE) {
                        Bitmap readable = raw.copy(Bitmap.Config.ARGB_8888, false);
                        check(readable != null, "software copy of screen capture");
                        image = readable;
                    }
                    FrameMatch match = null;
                    if (new Rect(0, 0, image.getWidth(), image.getHeight()).contains(bounds)) {
                        image.getPixels(screenPixels, 0, width, bounds.left, bounds.top, width, height);
                        match = compareFrame(windowPixels, screenPixels, width);
                        if (match.presented()) {
                            presented = true;
                            return image;
                        }
                    }
                    if (SystemClock.uptimeMillis() >= end) {
                        throw presentationFailure(name, new Capture(image, bounds, bounds), submitted, raw, match);
                    }
                } finally {
                    if (image != raw) raw.recycle();
                    if (!presented) image.recycle();
                }
                SystemClock.sleep(35);
            } while (true);
        } finally {
            submitted.recycle();
        }
    }

    private record FrameMatch(double pixels, double edges, int edgeCount) {
        boolean presented() {
            return pixels >= FRAME_MIN_MATCH && edges >= FRAME_MIN_EDGE_MATCH;
        }

        String describe() {
            return String.format(Locale.ROOT,
                    "RGB match %.4f%% (min %.0f%%, tolerance %d/255), "
                            + "high-contrast edge match %.4f%% (min %.0f%%, %d edge pixels)",
                    pixels * 100, FRAME_MIN_MATCH * 100, FRAME_RGB_TOLERANCE,
                    edges * 100, FRAME_MIN_EDGE_MATCH * 100, edgeCount);
        }
    }

    private static FrameMatch compareFrame(int[] submitted, int[] shown, int width) {
        int matched = 0, edges = 0, matchedEdges = 0;
        for (int i = 0; i < submitted.length; i++) {
            int pixel = submitted[i];
            boolean close = rgbDistance(pixel, shown[i]) <= FRAME_RGB_TOLERANCE;
            if (close) matched++;
            // Strong edges give the labels and chart content a vote independent of the flat background.
            boolean edge = (i % width != 0 && rgbDistance(pixel, submitted[i - 1]) >= FRAME_EDGE_CONTRAST)
                    || (i >= width && rgbDistance(pixel, submitted[i - width]) >= FRAME_EDGE_CONTRAST);
            if (edge) {
                edges++;
                if (close) matchedEdges++;
            }
        }
        return new FrameMatch((double) matched / submitted.length, edges == 0 ? 0 : (double) matchedEdges / edges,
                edges);
    }

    private static int rgbDistance(int first, int second) {
        int red = Math.abs(((first >>> 16) & 255) - ((second >>> 16) & 255));
        int green = Math.abs(((first >>> 8) & 255) - ((second >>> 8) & 255));
        int blue = Math.abs((first & 255) - (second & 255));
        return Math.max(red, Math.max(green, blue));
    }

    private AssertionError presentationFailure(String name, Capture frame, Bitmap submitted, Bitmap raw,
                                               FrameMatch match) {
        String prefix = "failure-" + name + "-presentation";
        Bitmap image = frame.image();
        Rect shownBounds = new Rect(frame.target());
        boolean hasCrop = shownBounds.intersect(0, 0, image.getWidth(), image.getHeight());
        String description = "display has not presented the submitted chart window region"
                + "\nsubmitted: " + bitmapFormat(submitted) + "\nscreen: " + bitmapFormat(raw)
                + (raw == image ? "" : "\nsoftware screen: " + bitmapFormat(image))
                + "\nscreen crop: " + (hasCrop ? shownBounds : "outside screen")
                + "\n" + (match == null ? "RGB match unavailable (target clipped)" : match.describe());
        AssertionError failure = plotFailure(name + "-presentation", frame, description);
        Bitmap shown = null;
        try {
            savePng(submitted, prefix + "-submitted");
            if (hasCrop) {
                shown = Bitmap.createBitmap(image, shownBounds.left, shownBounds.top,
                        shownBounds.width(), shownBounds.height());
                savePng(shown, prefix + "-shown");
            }
        } catch (Exception | AssertionError evidenceFailure) {
            failure.addSuppressed(evidenceFailure);
        } finally {
            if (shown != null && shown != image) shown.recycle();
        }
        return failure;
    }

    private static String bitmapFormat(Bitmap bitmap) {
        return "config=" + bitmap.getConfig() + ", colorSpace=" + bitmap.getColorSpace()
                + ", hasAlpha=" + bitmap.hasAlpha() + ", premultiplied=" + bitmap.isPremultiplied();
    }

    private Bitmap takeScreenshot() {
        Bitmap image = getUiAutomation().takeScreenshot();
        check(image != null, "screen capture");
        return image;
    }

    private void screenshot(View target, String name) throws Exception {
        try (Capture frame = capture(target, target, null, name)) {
            savePng(frame.image(), name);
        }
    }

    private File captureFile(String name, String extension) {
        File directory = new File(app.getCacheDir(), "body-profile");
        check(directory.isDirectory() || directory.mkdirs(), "capture directory");
        String theme = args.getString("theme", "light");
        int font = "large".equals(args.getString("font")) ? 200 : 100;
        return new File(directory, theme + "-" + font + "-" + name + extension);
    }

    private void savePng(Bitmap image, String name) throws Exception {
        try (FileOutputStream output = new FileOutputStream(captureFile(name, ".png"))) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "capture saved");
        }
    }

    private AssertionError plotFailure(String name, Capture capture, String message) {
        String description = message + "\ntarget=" + capture.target() + ", sample=" + capture.sample()
                + ", screenshot=" + capture.image().getWidth() + "x" + capture.image().getHeight();
        AssertionError failure = new AssertionError(description);
        try {
            savePng(capture.image(), "failure-" + name);
            write(captureFile("failure-" + name, ".txt"), description);
        } catch (Exception | AssertionError evidenceFailure) {
            failure.addSuppressed(evidenceFailure);
        }
        return failure;
    }

    private void captureDisplayFailure(Throwable failure) {
        Bitmap image = null;
        try {
            image = takeScreenshot();
            savePng(image, "failure");
        } catch (Exception | AssertionError evidenceFailure) {
            failure.addSuppressed(evidenceFailure);
        } finally {
            if (image != null) image.recycle();
        }
    }

    private void foregroundRollover() throws Exception {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                "foreground rollover requires API 34 shell error output");
        LocalDate next = today.plusDays(1);

        long originalElapsed = SystemClock.elapsedRealtime();
        long originalTime = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        long fixtureStart = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        boolean automatic = isAutomaticTimeEnabled();
        // Resources close in reverse order and preserve the phase failure if either restore fails.
        try (AutoCloseable restoreAutomaticTime = () -> {
                 if (automatic) setAutomaticTime(true);
             };
             AutoCloseable restoreClock = () -> setClock(originalElapsed, originalTime)) {
            if (automatic) setAutomaticTime(false);
            setClock(SystemClock.elapsedRealtime(), fixtureStart);
            try (CoachingStore store = new CoachingStore(app)) {
                store.saveWeight(next, decimal(ROLLOVER_WEIGHT));
            }
            page = openFromMy(launchHome());
            BodyProfileActivity original = page;
            tap(row(next).findViewById(R.id.profile_row_edit));
            input(0, "83.46");
            input(3, "169.9");
            check(row(next).findViewById(R.id.profile_row_delete) != null
                            && !original.findViewById(R.id.profile_fat).isShown()
                            && !original.findViewById(R.id.profile_muscle).isShown(), "future editor before midnight");
            View confirmation = openDeleteConfirmation(next);
            int pausesBeforeRollover = pauses;

            signal("FOREGROUND_ROLLOVER " + today + " -> " + next);
            setClock(SystemClock.elapsedRealtime(), next.atTime(12, 0).atZone(zone).toInstant().toEpochMilli());
            await(() -> LocalDate.now().equals(next) && resumed == original && original.hasWindowFocus()
                    && !confirmation.isAttachedToWindow()
                    && row(next) != null && row(next).findViewById(R.id.profile_row_delete) == null
                    && original.findViewById(R.id.profile_fat).isShown()
                    && original.findViewById(R.id.profile_muscle).isShown(),
                    "date change closes delete confirmation and updates the same foreground editor");
            check(pauses == pausesBeforeRollover && raw(0).equals("83.46") && raw(3).equals("169.9")
                    && text(page.findViewById(R.id.profile_selected)).equals(app.getString(R.string.record_date,
                            ExerciseRecordsDates.format(next, next))), "selection and drafts survive without resuming");
            check(CoachingStore.readProfile(app).value(Field.WEIGHT, next).number().compareTo(decimal(ROLLOVER_WEIGHT)) == 0,
                    "date change did not save the draft");
            save(1, "26.4");
            check(CoachingStore.readProfile(app).value(Field.FAT, next).number().compareTo(decimal("26.4")) == 0
                    && raw(0).equals("83.46") && raw(3).equals("169.9"), "arrived date accepts composition without saving other drafts");

            setClock(SystemClock.elapsedRealtime(), fixtureStart);
            await(() -> LocalDate.now().equals(today) && original.hasWindowFocus()
                    && !confirmation.isAttachedToWindow() && row(next) != null
                    && row(next).findViewById(R.id.profile_row_delete) != null,
                    "return to the preceding date requires a new delete confirmation");

            View beforeStop = openDeleteConfirmation(next);
            runOnMainSync(() -> original.startActivity(new Intent(original, MyPageActivity.class)));
            MyPageActivity cover = screen(MyPageActivity.class);
            await(() -> !beforeStop.isAttachedToWindow(), "onStop removes the delete window");
            runOnMainSync(cover::finish);
            await(() -> resumed == original && original.hasWindowFocus(), "same editor resumes without the delete window");

            View beforeRecreate = openDeleteConfirmation(next);
            runOnMainSync(original::recreate);
            await(() -> resumed instanceof BodyProfileActivity && resumed != original && resumed.hasWindowFocus()
                    && original.isDestroyed() && !beforeRecreate.isAttachedToWindow(),
                    "recreated editor has no pending delete window");
            page = (BodyProfileActivity) resumed;
            check(raw(0).equals("83.46") && raw(3).equals("169.9")
                    && CoachingStore.readProfile(app).value(Field.WEIGHT, next).number().compareTo(decimal(ROLLOVER_WEIGHT)) == 0,
                    "activity stop and recreation preserve drafts and saved weight");
            signal("DELETE_CONFIRMATION_CLOSED rollover, clock rollback, stop, recreation");
        }
    }

    private void setClock(long elapsed, long millis) throws Exception {
        timeCommand("set_time_state_for_tests --elapsed_realtime " + elapsed
                + " --unix_epoch_time " + millis + " --user_should_confirm_time false");
        await(() -> {
            long expected = millis + (SystemClock.elapsedRealtime() - elapsed);
            LocalDate expectedDate = Instant.ofEpochMilli(expected).atZone(ZoneId.systemDefault()).toLocalDate();
            return Math.abs(System.currentTimeMillis() - expected) <= CLOCK_TOLERANCE_MILLIS
                    && LocalDate.now().equals(expectedDate);
        }, "time_detector clock reaches epoch millis " + millis + " plus elapsed time and its local date");
    }

    private boolean isAutomaticTimeEnabled() {
        return Settings.Global.getInt(app.getContentResolver(), Settings.Global.AUTO_TIME, 0) != 0;
    }

    private void setAutomaticTime(boolean enabled) throws Exception {
        timeCommand("set_auto_detection_enabled " + enabled);
        await(() -> isAutomaticTimeEnabled() == enabled, "time_detector automatic time becomes " + enabled);
    }

    @TargetApi(34) // foregroundRollover checks the API level before issuing time commands.
    private void timeCommand(String command) throws Exception {
        ParcelFileDescriptor[] streams = getUiAutomation().executeShellCommandRwe("cmd time_detector " + command);
        try (var output = new ParcelFileDescriptor.AutoCloseInputStream(streams[0]);
             var error = new ParcelFileDescriptor.AutoCloseInputStream(streams[2])) {
            streams[1].close();
            // Drain both pipes concurrently so the command can complete even when stderr is full.
            FutureTask<byte[]> stderr = new FutureTask<>(error::readAllBytes);
            new Thread(stderr, "time-detector-stderr").start();
            String response = new String(output.readAllBytes(), StandardCharsets.UTF_8).trim();
            String errors = new String(stderr.get(), StandardCharsets.UTF_8).trim();
            String normalized = response.toLowerCase(Locale.ROOT);
            boolean reportsError = normalized.matches(
                    "(?s).*\\b(error|\\w*exception|failed|failure|unknown|invalid|denied|usage)\\b.*");
            check(errors.isEmpty() && !reportsError,
                    "time_detector " + command + " stdout=" + response + " stderr=" + errors);
        }
    }

    private void deleteRollover() throws Exception {
        LocalDate day = LocalDate.parse(args.getString("date"));
        LocalDate previous = day.minusDays(2);
        String step = args.getString("step", "");
        if ("interrupt".equals(step)) {
            check(today.equals(day.minusDays(1)), "interruption is run on d-1");
            check(prefs(app).edit().putString(day.toString(), ROLLOVER_LEGACY_WEIGHT).commit(), "rollover legacy seed");
            try (CoachingStore store = new CoachingStore(app)) {
                store.saveWeight(previous, decimal("76.12"));
                store.saveWeight(day, decimal(ROLLOVER_WEIGHT));
            }
            page = openFromMy(launchHome());
            Context interrupted = wrappedCommit(day, () -> {
                check(LocalDate.now().equals(today), "date remained d-1 at interrupt checkpoint");
                signal("INTERRUPT " + day + " legacy copy removed; SQLite commit pending");
                android.os.Process.killProcess(android.os.Process.myPid());
                throw new AssertionError("process must stop before commit");
            }, false);
            var storeField = BodyProfileActivity.class.getDeclaredField("records");
            storeField.setAccessible(true);
            try (CoachingStore writer = new CoachingStore(interrupted)) {
                runOnMainSync(() -> {
                    try {
                        ((CoachingStore) storeField.get(page)).close();
                        storeField.set(page, writer);
                    } catch (IllegalAccessException impossible) {
                        throw new AssertionError(impossible);
                    }
                });
                confirm(day, true);
            }
            throw new AssertionError("missing process interruption");
        }

        boolean retry = "retry".equals(step);
        boolean arrived = "arrived".equals(step);
        check(retry || arrived || "afterRetryOnDate".equals(step), "rollover step");
        check(today.equals(retry ? day.minusDays(1) : day), "resume date");
        // Both built-in HOME reads run before profile, diagnostics, or any writable helper.
        DashboardActivity home = launchHome();
        await(() -> home.findViewById(R.id.body_latest) != null || hasText(home, app.getString(R.string.body_error)),
                "operational first read");
        String first = text(home.findViewById(R.id.body_latest));
        boolean goalError = text(home.findViewById(R.id.home_goal)).equals(app.getString(R.string.home_goal_error));
        signal("FIRST_READ date=" + today + " target=" + day + " latest=" + first
                + " goalError=" + goalError + " bodyError=" + hasText(home, app.getString(R.string.body_error)));
        check(!goalError && !hasText(home, app.getString(R.string.body_error))
                && first.contains(arrived ? ROLLOVER_WEIGHT : "76.12"), "first operational read outcome");
        page = openFromMy(home);
        check(row(previous) != null && row(previous).findViewById(R.id.profile_row_delete) == null, "past row has no delete action");
        if (retry) {
            check(row(day) != null && row(day).findViewById(R.id.profile_row_delete) != null, "future retry exposed");
            check(find(row(day), view -> text(view).contains(ROLLOVER_WEIGHT)) != null, "DB remains authoritative");
            confirm(day, true);
            check(row(day) == null, "explicit retry completed");
        } else if (arrived) {
            check(row(day) != null && row(day).findViewById(R.id.profile_row_delete) == null
                    && !hasText(page, app.getString(R.string.profile_delete_failed)), "arrived row cannot resume deletion");
            tap(row(day).findViewById(R.id.profile_row_edit));
            check(raw(0).equals(ROLLOVER_WEIGHT), "arrived list and home agree");
            save(0, "83.47");
            check(find(row(day), view -> text(view).contains("83.47")) != null, "regular edit updates list");
            DashboardActivity updated = goHome();
            await(() -> text(updated.findViewById(R.id.body_latest)).contains("83.47"), "regular edit updates home");
        } else {
            check(row(day) == null, "completed retry remains absent on d");
        }
    }

    private Context wrappedCommit(LocalDate day, Runnable afterRemoval, boolean fail) {
        SharedPreferences target = prefs(app);
        File xml = legacy(app);
        return new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if (!"coaching".equals(name)) return super.getSharedPreferences(name, mode);
                return (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class},
                        (proxy, method, arguments) -> {
                            if (!method.getName().equals("edit")) return invoke(method, target, arguments);
                            SharedPreferences.Editor delegate = target.edit();
                            boolean[] removing = {false};
                            return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class},
                                    (editor, operation, values) -> {
                                        if (operation.getName().equals("remove") && day.toString().equals(values[0])) removing[0] = true;
                                        if (operation.getName().equals("commit") && removing[0]) {
                                            byte[] before = Files.readAllBytes(xml.toPath());
                                            check(delegate.commit(), "platform fixture commit");
                                            if (fail) {
                                                Files.write(xml.toPath(), before);
                                                return false;
                                            }
                                            check(!new String(Files.readAllBytes(xml.toPath()), StandardCharsets.UTF_8)
                                                    .contains("name=\"" + day + "\""), "authoritative disk copy removed");
                                            afterRemoval.run();
                                            return true;
                                        }
                                        Object value = invoke(operation, delegate, values);
                                        return value == delegate ? editor : value;
                                    });
                        });
            }
        };
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private void signal(String message) {
        Bundle status = new Bundle();
        status.putString("stream", "\n" + message + "\n");
        sendStatus(2, status);
    }

    private void coach(AtomicInteger unexpected) throws Exception {
        String exercise = app.getResources().getStringArray(R.array.exercises)[0];
        DailyCoachActivity blank = launchCoach(exercise);
        View pick = find(blank.getWindow().getDecorView(), view -> "daily_pick_goal".equals(view.getTag()));
        page = clickAndScreen(pick, BodyProfileActivity.class);
        assertHeading();
        backTo(blank);
        check(unexpected.get() == 0, "empty goal navigation sends nothing");
        try (WorkoutStore workouts = new WorkoutStore(app)) {
            workouts.configure(exercise, decimal("43.25"), 8);
            long time = today.minusDays(1).atStartOfDay(ZoneId.systemDefault()).plusHours(12).toInstant().toEpochMilli();
            workouts.getWritableDatabase().execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at)"
                    + " VALUES(?, '43.25', 8, 0, ?)", new Object[]{exercise, time});
        }
        page = openFromMy(launchHome());
        tap(findText(page, app.getString(R.string.goal_growth)));
        for (int index = 0; index < PRIVATE_VALUES.length; index++) save(index, PRIVATE_VALUES[index]);

        var captured = new ArrayList<FakeHttp.Exchange>();
        CountDownLatch openAi = new CountDownLatch(1), anthropic = new CountDownLatch(1);
        CoachHttp.connector = new FakeHttp(exchange -> {
            synchronized (captured) { captured.add(exchange); }
            if (CoachHttp.OPENAI.equals(exchange.getURL().getHost())) openAi.countDown();
            else anthropic.countDown();
            return FakeHttp.Answer.status(503, "{}");
        });
        CoachSettings.save(app, CoachModels.Vendor.OPENAI, "synthetic-model", null, List.of(), false,
                "synthetic-test-key-0000");
        MainActivity workout = (MainActivity) startActivitySync(MainActivity.forRecording(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        tap(findText(workout, exercise));
        check(openAi.await(12, TimeUnit.SECONDS), "automatic OpenAI request captured");
        CoachSettings.save(app, CoachModels.Vendor.ANTHROPIC, "synthetic-model", null, List.of(), false,
                "synthetic-test-key-0001");
        DailyCoachActivity daily = launchCoach(exercise);
        EditText question = (EditText) find(daily.getWindow().getDecorView(), view -> "daily_question".equals(view.getTag()));
        runOnMainSync(() -> question.setText("합성 질문"));
        tap(find(daily.getWindow().getDecorView(), view -> "daily_ask".equals(view.getTag())));
        check(anthropic.await(12, TimeUnit.SECONDS), "manual Anthropic request captured");
        synchronized (captured) {
            check(captured.size() == 2, "exactly two synthetic exchanges");
            for (var exchange : captured) assertCoachBody(exchange, exercise);
        }
    }

    private DailyCoachActivity launchCoach(String exercise) {
        return (DailyCoachActivity) startActivitySync(new Intent(app, DailyCoachActivity.class).putExtra("exercise", exercise)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private static void assertCoachBody(FakeHttp.Exchange exchange, String exercise) throws Exception {
        boolean openAi = CoachHttp.OPENAI.equals(exchange.getURL().getHost());
        JSONObject body = new JSONObject(exchange.body());
        inspectJson(body);
        JSONObject input = new JSONObject(openAi ? body.getString("input")
                : body.getJSONArray("messages").getJSONObject(0).getString("content"));
        check(jsonKeys(input).equals(Set.of("requestId", "kind", "exercise", "question", "goal", "date", "timeZone",
                "yesterdayTarget", "todayTarget", "evidence")), "provider input fields");
        check("weight".equals(input.getString("kind")) && exercise.equals(input.getString("exercise"))
                && CoachingStore.GROWTH.equals(input.getString("goal")), "coaching goal and exercise transmitted");
        JSONArray evidence = input.getJSONArray("evidence");
        boolean actual = false;
        for (int index = 0; index < evidence.length(); index++) {
            JSONObject item = evidence.getJSONObject(index);
            check(jsonKeys(item).equals(Set.of("ref", "text")) && !item.getString("ref").isEmpty(), "evidence record shape");
            if (item.getString("ref").startsWith("set:") && item.getString("text").contains("43.25kg × 8회")) actual = true;
        }
        check(actual, "synthetic workout load and reps transmitted as evidence");
    }

    private static Set<String> jsonKeys(JSONObject json) {
        Set<String> keys = new HashSet<>();
        var iterator = json.keys();
        while (iterator.hasNext()) keys.add(iterator.next());
        return keys;
    }

    private static void inspectJson(Object value) throws Exception {
        if (value instanceof JSONObject map) {
            for (String key : jsonKeys(map)) {
                String normalized = key.toLowerCase(Locale.ROOT).replace("_", "").replace(":", "");
                check(!Set.of("weight", "height", "heightcm", "goalweight", "goalkg", "fatpct", "fatpercent",
                        "musclekg", "bodyweight", "bodyfat", "skeletalmuscle", "bodyheightcm", "bodygoalkg",
                        "bodyfatpct", "bodymusclekg").contains(normalized)
                        && !key.startsWith("body:"), "no profile fields in payload");
                inspectJson(map.get(key));
            }
        } else if (value instanceof JSONArray array) {
            for (int index = 0; index < array.length(); index++) inspectJson(array.get(index));
        } else if (value != null) {
            String text = value.toString();
            for (String number : PRIVATE_VALUES) check(!text.contains(number), "no profile values in payload");
            if (value instanceof String && text.trim().startsWith("{")) inspectJson(new JSONObject(text));
            else if (value instanceof String && text.trim().startsWith("[")) inspectJson(new JSONArray(text));
        }
    }

    private void assertHeading() {
        check(page.findViewById(R.id.top_level_tabs) == null
                && text(page.findViewById(R.id.profile_heading)).equals(app.getString(R.string.my_personal)),
                "internal profile heading and no tabs");
    }

    private void saveProfile() throws Exception {
        tap(findText(page, app.getString(R.string.goal_growth)));
        for (int index = 0; index < STORED.length; index++) save(index, STORED[index]);
    }

    private void save(int index, String value) throws Exception {
        input(index, value);
        tap(findText(page, app.getString(SAVES[index])));
        check(find(field(index), view -> text(view).equals(app.getString(R.string.weight_saved))) != null, "field saved " + index);
    }

    /** The name, saved value, input, button and message of one value. */
    private View field(int index) {
        return (View) page.findViewById(INPUTS[index]).getParent().getParent();
    }

    private void input(int index, String value) {
        runOnMainSync(() -> ((EditText) page.findViewById(INPUTS[index])).setText(value));
    }

    private String raw(int index) {
        return text(page.findViewById(INPUTS[index]));
    }

    private void assertInputs(String[] expected) {
        for (int index = 0; index < expected.length; index++) check(expected[index].equals(raw(index)), "input " + index);
    }

    private Bundle saved() {
        Bundle state = new Bundle();
        runOnMainSync(() -> callActivityOnSaveInstanceState(page, state));
        return state;
    }

    private void assertPrivateState() {
        Bundle state = saved();
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(state);
            byte[] bytes = parcel.marshall();
            String encoded = new String(bytes, StandardCharsets.UTF_16LE);
            String utf8 = new String(bytes, StandardCharsets.UTF_8);
            for (String value : List.of("83.46", "28.7", "169.9", "74.65", "25.6",
                    "32.4", "72.25", "81.5", "160", "80")) {
                check(!containsParcelString(bytes, value), "state contains no parcelled profile draft/value");
                if (value.length() > 3) {
                    check(!encoded.contains(value) && !utf8.contains(value), "state contains no embedded profile draft/value");
                }
            }
            Bundle hierarchy = state.getBundle("android:viewHierarchyState");
            if (hierarchy != null) {
                var views = hierarchy.getSparseParcelableArray("android:views");
                if (views != null) for (int id : INPUTS) check(views.get(id) == null, "no input hierarchy state");
            }
            check(state.containsKey("selected") && state.containsKey("baseline"), "date coordinates retained");
        } finally {
            parcel.recycle();
        }
    }

    private static boolean containsParcelString(byte[] bytes, String value) {
        byte[] text = value.getBytes(StandardCharsets.UTF_16LE);
        byte[] pattern = ByteBuffer.allocate(4 + text.length + 2).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(value.length()).put(text).putShort((short) 0).array();
        for (int offset = 0; offset <= bytes.length - pattern.length; offset++) {
            if (Arrays.equals(bytes, offset, offset + pattern.length, pattern, 0, pattern.length)) return true;
        }
        return false;
    }

    private Activity resumed() { return resumed; }

    private DashboardActivity launchHome() {
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(app, DashboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return (DashboardActivity) startActivitySync(launcher);
    }

    private BodyProfileActivity openFromMy(DashboardActivity home) throws Exception {
        MyPageActivity my = clickAndScreen(home.findViewById(R.id.tab_my), MyPageActivity.class);
        View personal = my.findViewById(R.id.my_personal);
        if ("display".equals(args.getString("phase"))) {
            reveal(personal);
            var nodes = awaitWindowNodes(R.id.my_personal);
            check(nodes.size() == 1 && nodes.get(0).isClickable() && nodes.get(0).isFocusable()
                    && Button.class.getName().contentEquals(nodes.get(0).getClassName())
                    && app.getString(R.string.my_personal).contentEquals(nodes.get(0).getContentDescription()),
                    "My profile row has one accessible button with a name");
        }
        return clickAndScreen(personal, BodyProfileActivity.class);
    }

    private <A extends Activity> A clickAndScreen(View view, Class<A> type) throws Exception {
        tap(view);
        return screen(type);
    }

    private <A extends Activity> A screen(Class<A> type) throws Exception {
        await(() -> type.isInstance(resumed()), "screen " + type.getSimpleName());
        return type.cast(resumed);
    }

    private void backTo(Activity parent) throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> resumed == parent, "same parent restored");
    }

    private void tap(View target) throws Exception {
        Rect bounds = reveal(target);
        long time = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                    bounds.centerX(), bounds.centerY(), 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                sendPointerSync(event);
            } catch (IllegalArgumentException failure) {
                throw new AssertionError("Input rejected for " + targetName(target) + " at " + bounds
                        + " (" + MotionEvent.actionToString(action) + ")", failure);
            } finally {
                event.recycle();
            }
        }
        waitForIdleSync();
    }

    private Rect reveal(View target) throws Exception {
        return reveal(target, false);
    }

    private Rect reveal(View target, boolean full) throws Exception {
        check(target != null, "target exists");
        long end = SystemClock.uptimeMillis() + WAIT;
        AtomicReference<Rect> observed = new AtomicReference<>();
        while (SystemClock.uptimeMillis() < end) {
            CountDownLatch submitted = new CountDownLatch(1);
            runOnMainSync(() -> {
                observed.set(null);
                if (!layoutReady(target)) return;
                View root = target.getRootView();
                Rect viewport = windowViewport(root);
                if (viewport.isEmpty()) return;
                target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
                scrollIntoViewport(target, viewport);
                Rect bounds = revealBounds(target, viewport, full);
                if (bounds == null) return;
                observed.set(bounds);
                if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated()) {
                    root.getViewTreeObserver().registerFrameCommitCallback(submitted::countDown);
                } else {
                    root.postOnAnimation(() -> root.postOnAnimation(submitted::countDown));
                }
                target.invalidate();
            });
            Rect before = observed.get();
            if (before != null && submitted.await(1, TimeUnit.SECONDS)) {
                runOnMainSync(() -> observed.set(layoutReady(target)
                        ? revealBounds(target, windowViewport(target.getRootView()), full) : null));
                if (before.equals(observed.get())) return before;
            }
            SystemClock.sleep(35);
        }
        throw new AssertionError("Timed out waiting for a focused, " + (full ? "fully " : "")
                + "visible frame for " + targetName(target));
    }

    private static boolean layoutReady(View target) {
        return target.isAttachedToWindow() && target.hasWindowFocus() && target.isShown() && target.isLaidOut()
                && target.getWidth() > 0 && target.getHeight() > 0
                && !target.isLayoutRequested() && !target.getRootView().isLayoutRequested();
    }

    private static Rect windowViewport(View root) {
        Rect viewport = new Rect();
        root.getWindowVisibleDisplayFrame(viewport);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsets insets = root.getRootWindowInsets();
            if (insets == null) return new Rect();
            var covered = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            int[] screen = new int[2], window = new int[2];
            root.getLocationOnScreen(screen);
            root.getLocationInWindow(window);
            int left = screen[0] - window[0], top = screen[1] - window[1];
            if (!viewport.intersect(left + covered.left, top + covered.top,
                    left + root.getWidth() - covered.right, top + root.getHeight() - covered.bottom)) {
                viewport.setEmpty();
            }
        }
        return viewport;
    }

    private static void scrollIntoViewport(View target, Rect viewport) {
        int[] location = new int[2];
        for (ViewParent parent = target.getParent(); parent != null; parent = parent.getParent()) {
            if (!(parent instanceof ScrollView scroll)) continue;
            // ScrollView's rectangle request uses its full height, including clipped padding.
            scroll.getLocationOnScreen(location);
            int top = Math.max(viewport.top, location[1] + scroll.getPaddingTop());
            int bottom = Math.min(viewport.bottom, location[1] + scroll.getHeight() - scroll.getPaddingBottom());
            if (top >= bottom) continue;
            target.getLocationOnScreen(location);
            int lastVisibleTop = Math.max(top, bottom - target.getHeight());
            int targetTop = Math.max(top, Math.min(location[1], lastVisibleTop));
            scroll.scrollBy(0, location[1] - targetTop);
        }
    }

    private static Rect visibleBounds(View target, Rect viewport) {
        Rect visible = new Rect();
        if (!target.getLocalVisibleRect(visible)) return null;
        int[] screen = new int[2];
        target.getLocationOnScreen(screen);
        // The local visible rectangle uses content coordinates, including the view's own scroll.
        visible.offset(screen[0] - target.getScrollX(), screen[1] - target.getScrollY());
        return visible.intersect(viewport) ? visible : null;
    }

    private static Rect revealBounds(View target, Rect viewport, boolean full) {
        Rect shown = visibleBounds(target, viewport);
        return full && !screenBounds(target).equals(shown) ? null : shown;
    }

    private static Rect screenBounds(View target) {
        int[] location = new int[2];
        target.getLocationOnScreen(location);
        return new Rect(location[0], location[1], location[0] + target.getWidth(), location[1] + target.getHeight());
    }

    private static String targetName(View target) {
        if (target.getId() != View.NO_ID) {
            try {
                return target.getResources().getResourceName(target.getId());
            } catch (Resources.NotFoundException generatedId) {
                return target.getClass().getSimpleName() + " id=" + target.getId();
            }
        }
        return target.getClass().getSimpleName();
    }

    private void await(BooleanSupplier predicate, String description) throws Exception {
        long end = SystemClock.uptimeMillis() + WAIT;
        while (SystemClock.uptimeMillis() < end) {
            AtomicReference<Boolean> ready = new AtomicReference<>();
            runOnMainSync(() -> ready.set(predicate.getAsBoolean()));
            if (ready.get()) return;
            SystemClock.sleep(35);
        }
        throw new AssertionError("Timed out: " + description);
    }

    private View row(LocalDate date) {
        return find(page.findViewById(R.id.profile_records), view -> date.equals(view.getTag()));
    }

    @TargetApi(29)
    private void pick(LocalDate day) throws Exception {
        tap(page.findViewById(R.id.profile_selected));
        AtomicReference<View> ok = new AtomicReference<>();
        await(() -> {
            for (View window : WindowInspector.getGlobalWindowViews()) {
                if (!window.hasWindowFocus()) continue;
                View picker = find(window, view -> view instanceof DatePicker);
                View positive = window.findViewById(android.R.id.button1);
                if (picker == null || positive == null) continue;
                ((DatePicker) picker).updateDate(day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
                ok.set(positive);
                return true;
            }
            return false;
        }, "focused date picker for " + day);
        tap(ok.get());
    }

    @TargetApi(29)
    private void confirm(LocalDate day, boolean delete) throws Exception {
        View window = openDeleteConfirmation(day);
        tap(window.findViewById(delete ? android.R.id.button1 : android.R.id.button2));
    }

    @TargetApi(29)
    private View openDeleteConfirmation(LocalDate day) throws Exception {
        tap(row(day).findViewById(R.id.profile_row_delete));
        AtomicReference<View> confirmation = new AtomicReference<>();
        await(() -> {
            for (View window : WindowInspector.getGlobalWindowViews()) {
                View button = window.findViewById(android.R.id.button1);
                if (window.hasWindowFocus() && button != null && button.isShown() && button.isEnabled()
                        && text(button).equals(app.getString(R.string.profile_delete))) {
                    confirmation.set(window);
                    return true;
                }
            }
            return false;
        }, "focused delete confirmation for " + day);
        return confirmation.get();
    }

    private static View findText(Activity activity, String value) {
        return find(activity.findViewById(android.R.id.content), view -> value.equals(text(view)));
    }

    private static boolean hasText(Activity activity, String value) { return findText(activity, value) != null; }

    private static String text(View view) { return view instanceof TextView label ? label.getText().toString() : ""; }

    private static View find(View view, Predicate<View> match) {
        if (view == null || match.test(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                View found = find(group.getChildAt(index), match);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("coaching", Context.MODE_PRIVATE);
    }

    private static File database(Context context) { return new File(context.getDataDir(), "databases/coaching.db"); }

    private static File legacy(Context context) { return new File(context.getDataDir(), "shared_prefs/coaching.xml"); }

    private static void write(File file, String value) throws Exception {
        Files.write(file.toPath(), value.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> dataFiles(Context context) throws Exception {
        Map<String, String> result = new TreeMap<>();
        for (String folder : new String[]{"databases", "shared_prefs"}) {
            File[] files = new File(context.getDataDir(), folder).listFiles(File::isFile);
            if (files == null) continue;
            for (File file : files) result.put(folder + "/" + file.getName(), Arrays.toString(MessageDigest
                    .getInstance("SHA-256").digest(Files.readAllBytes(file.toPath()))));
        }
        return result;
    }

    private static BigDecimal decimal(String number) { return new BigDecimal(number); }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    @Override public void onActivityResumed(Activity activity) { resumed = activity; }
    @Override public void onActivityPaused(Activity activity) {
        pauses++;
        if (resumed == activity) resumed = null;
    }
    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
