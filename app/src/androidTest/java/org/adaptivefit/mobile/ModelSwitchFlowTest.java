package org.adaptivefit.mobile;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exercises #50 with synthetic records and an in-process HTTP connector. */
public final class ModelSwitchFlowTest extends Instrumentation {
    private static final CoachModels.Vendor OPENAI = CoachModels.Vendor.OPENAI;
    private static final CoachModels.Vendor CLAUDE = CoachModels.Vendor.ANTHROPIC;
    private static final String OPENAI_KEY = "fixture-only-model-switch-openai";
    private static final String CLAUDE_FRAGMENT = "fixturefiftysecret";
    private static final String CLAUDE_KEY = "synthetic-" + CLAUDE_FRAGMENT + "-suffix";
    private static final String SECOND_CLAUDE_KEY = "fixture-only-model-switch-claude-alternate";
    private static final String OPENAI_MODEL = "gpt-6.2-sol-2026-10-01";
    private static final String CLAUDE_MODEL = "claude-sonnet-9";
    private static final String CATALOG_MODEL = "claude-anniversary-9";
    private static final String ECHO = "claude-sonnet-" + CLAUDE_FRAGMENT;
    private static final String PLACEHOLDER = "저장된 모델";
    private static final String EXERCISE = "벤치 프레스";
    private static final List<String> LEVELS = List.of("low", "medium", "high");
    private static final String INFO = "model_switch_fixture";
    private static final long UI_TIMEOUT = 8000;
    private final AtomicInteger decrypts = new AtomicInteger();
    private final AtomicInteger admitted = new AtomicInteger();
    private final List<Activity> activities = new ArrayList<>();
    private Bundle arguments;
    private Context app;
    private FakeHttp http;
    private UiAutomation automation;
    private String stage = "setup";
    private String targetState = "target=none screen=unavailable scroll=unavailable";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        arguments = args == null ? Bundle.EMPTY : args;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        Runnable originalKeyCheck = CoachSettings.onModelKeyCheck;
        try {
            app = getTargetContext().getApplicationContext();
            CoachSettings.onModelKeyCheck = decrypts::incrementAndGet;
            http = new FakeHttp(exchange -> { throw new AssertionError("unexpected HTTP"); });
            CoachHttp.connector = http;
            String phase = arguments.getString("phase", "");
            String restart = arguments.getString("restart", "");
            switch (phase) {
                case "storage" -> storage();
                case "requests" -> requests();
                case "catalog" -> catalog(restart);
                case "ui" -> layout(restart);
                default -> throw new AssertionError("unknown phase");
            }
            result.putString("stream", "PASS model switch " + phase + (restart.isEmpty() ? "" : " " + restart) + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            String diagnostic = failureDetails(failure);
            result.putString("stream", diagnostic + captureFailure(diagnostic));
        } finally {
            CoachModelCatalog.beforeReplace = null;
            CoachSettings.modelCommit = null;
            CoachSettings.onModelKeyCheck = originalKeyCheck;
            for (Activity activity : activities) runOnMainSync(activity::finish);
            waitForIdleSync();
            CoachHttp.connector = original;
        }
        finish(status, result);
    }

    private void storage() throws Exception {
        stage = "numberless active v1, no list";
        save(OPENAI, OPENAI_MODEL, "low", OPENAI_KEY);
        JSONObject v1 = active();
        v1.remove("number");
        check(prefs().edit().putString("active", v1.toString()).commit(), "v1 fixture");
        CoachSettings.reload();
        SettingsActivity host = launch(SettingsActivity.class);
        CoachModelSettingsActivity editor = editor(host);
        text(editor, R.id.model_switch_model, OPENAI_MODEL);
        check(ui(() -> editor.findViewById(R.id.model_switch_choose) == null), "model change without a list");
        check(ui(() -> editor.getWindow().getDecorView().findViewWithTag("model_effort_none") == null),
                "unsupported effort exposed");
        tapTag(editor, "model_effort_high");
        check(ui(() -> ((RadioButton) tag(editor, "model_effort_high")).isChecked()), "high not selected");

        stage = "A7 first commit failure keeps this draft, then retries";
        String before = prefs().getString("active", null);
        Map<String, ?> revoked = new HashMap<>(revocations().getAll());
        Path preferenceFile = app.getDataDir().toPath().resolve("shared_prefs/coach_connection.xml");
        byte[] previousDisk = Files.readAllBytes(preferenceFile);
        File directory = new File(app.getDataDir(), "shared_prefs");
        AtomicInteger attempted = new AtomicInteger();
        CoachSettings.modelCommit = forward -> {
            if (attempted.incrementAndGet() != 1) return forward.commit();
            check(directory.setWritable(false, false), "preferences failure fixture");
            try {
                return forward.commit();
            } finally {
                check(directory.setWritable(true, true), "restore preferences permissions before rollback");
            }
        };
        try {
            tap(editor, R.id.model_switch_save);
            text(editor, R.id.model_switch_status, app.getString(R.string.model_switch_save_failed));
            check(ui(editor::hasWindowFocus), "failed save closed the editor");
            check(ui(() -> ((RadioButton) tag(editor, "model_effort_high")).isChecked()), "failed save lost the draft");
            check(Objects.equals(before, prefs().getString("active", null)), "failed save changed the active slot");
            check("low".equals(CoachSettings.cardConnection(app).effort()) && attempted.get() == 1,
                    "failed save published the draft or committed again");
        } finally {
            CoachSettings.modelCommit = null;
        }
        tap(editor, R.id.model_switch_save);
        awaitUi(host::hasWindowFocus, "retry returns to Settings");
        JSONObject saved = active();
        sameSeal(v1, saved);
        check(!saved.has("number") && saved.getString("model").equals(OPENAI_MODEL)
                && saved.getString("effort").equals("high"), "retry changed the wrong v1 fields");
        check(revoked.equals(revocations().getAll()), "retry changed revocation state");
        CoachSettings.reload();
        check("high".equals(CoachSettings.cardConnection(app).effort()), "retry did not survive disk read");
        stage = "backup read, conflicting slot and failed draft isolation";
        Path backup = preferenceFile.resolveSibling("coach_connection.xml.bak");
        Files.write(backup, previousDisk);
        try {
            check("low".equals(CoachSettings.cardConnection(app).effort())
                    && Files.isRegularFile(backup), "read-only backup was ignored or recovered");
        } finally {
            Files.delete(backup);
        }
        CoachSettings.ModelOption conflict = option(OPENAI);
        CoachSettings.ModelSession conflictedSession = confirm(conflict);
        check(prefs().edit().putString("saved.1", saved.toString()).commit(), "fixture conflicting slot");
        check(change(conflict, conflictedSession, "medium") == CoachSettings.ModelSave.CHANGED, "conflicting slot saved");
        check(prefs().edit().remove("saved.1").commit(), "remove fixture conflict");
        CoachSettings.modelCommit = forward -> {
            check(directory.setWritable(false, false), "second preferences failure fixture");
            try {
                return forward.commit();
            } finally {
                check(directory.setWritable(true, true), "restore second preferences failure fixture");
            }
        };
        try {
            check(change(conflict, conflictedSession, "medium") == CoachSettings.ModelSave.FAILED,
                    "failed write reported success");
        } finally {
            CoachSettings.modelCommit = null;
        }
        check(http.opened.isEmpty(), "offline save sent HTTP");

        stage = "archived slot confirmation and stale input";
        save(CLAUDE, CLAUDE_MODEL, "low", CLAUDE_KEY);
        String prior = prefs().getString("active", null);
        JSONObject archived = new JSONObject(prefs().getString("saved.1", null));
        sameSeal(saved, archived);
        check("high".equals(archived.getString("effort")), "failed draft leaked into a later successful write");
        CoachModelSettingsActivity switching = editor(host);
        decrypts.set(0);
        tapTag(switching, "model_vendor_OPENAI");
        text(switching, R.id.model_switch_model, OPENAI_MODEL);
        check(decrypts.get() == 0 && !enabled(switching, R.id.model_switch_save), "unconfirmed archived key used");
        tap(switching, R.id.model_switch_confirm);
        check(decrypts.get() == 0, "confirmation read the key");
        tap(switching, R.id.model_switch_save);
        awaitUi(host::hasWindowFocus, "archived switch returns to Settings");
        sameSeal(archived, active());
        check(Objects.equals(prior, prefs().getString("saved.2", null)), "archive move changed its original record");
        check(!active().has("number"), "v1 archived number changed");

        CoachSettings.ModelOption stale = option(CLAUDE);
        CoachSettings.ModelSession session = confirm(stale);
        save(CLAUDE, CLAUDE_MODEL, "low", SECOND_CLAUDE_KEY);
        check(change(stale, session, "high") == CoachSettings.ModelSave.CHANGED, "stale activation allowed");
        check(http.opened.isEmpty(), "selection or save sent HTTP");

        stage = "redacted saved model can change effort and is sent unchanged";
        save(CLAUDE, ECHO, "low", CLAUDE_KEY);
        CoachModelSettingsActivity redacted = editor(host);
        text(redacted, R.id.model_switch_model, PLACEHOLDER);
        cleanTree(ui(() -> redacted.getWindow().getDecorView()));
        tapTag(redacted, "model_effort_high");
        tap(redacted, R.id.model_switch_save);
        awaitUi(host::hasWindowFocus, "redacted draft saves");
        check(active().getString("model").equals(ECHO) && active().getString("effort").equals("high"),
                "redacted model lost its stored value");
        seed();
        http.script(this::reply);
        DailyCoachActivity manual = launch(DailyCoachActivity.class);
        awaitConnection(manual, PLACEHOLDER);
        cleanTree(ui(() -> manual.getWindow().getDecorView()));
        sendQuestion(manual);
        await(() -> admitted.get() == 1, "manual POST");
        assertPost(http.last(), CLAUDE, ECHO, "high");
        awaitTag(manual, "daily_feedback");
    }

    private void catalog(String restart) throws Exception {
        if ("afterRestart".equals(restart)) {
            stage = "cold catalog attribution after legacy revocation";
            assertRestart();
            check(!active().getBoolean("consented") && http.opened.isEmpty(), "restart fixture");
            SettingsActivity host = launch(SettingsActivity.class);
            text(host, R.id.settings_model, CATALOG_MODEL);
            check(decrypts.get() == 0 && http.opened.isEmpty(), "revoked cold summary opened a key or HTTP");
            return;
        }
        check(restart.isEmpty() || "prepare".equals(restart), "unknown catalog restart phase");
        stage = "explicit OpenAI lookup, one GET, model must be selected";
        save(OPENAI, OPENAI_MODEL, "low", OPENAI_KEY);
        SettingsActivity host = launch(SettingsActivity.class);
        CoachModelSettingsActivity editor = editor(host);
        check(http.opened.isEmpty(), "entry fetched a list");
        http.script(exchange -> {
            countGet(exchange, CoachHttp.OPENAI);
            return FakeHttp.Answer.ok("{\"data\":[{\"id\":\"gpt-6.2-sol\"}]}");
        });
        clickRefresh(editor);
        check(admitted.get() == 1 && http.opened.size() == 1 && !enabled(editor, R.id.model_switch_save),
                "OpenAI refresh count or missing model");
        pickModel(editor, "gpt-6.2-sol");
        text(editor, R.id.model_switch_model, "gpt-6.2-sol");
        check(!enabled(editor, R.id.model_switch_save), "old effort was silently copied to another model");
        tapTag(editor, "model_effort_high");
        tap(editor, R.id.model_switch_save);
        awaitUi(host::hasWindowFocus, "catalog choice saved");
        text(host, R.id.settings_model, "gpt-6.2-sol");
        check(admitted.get() == 1, "saving sent another request");

        stage = "Claude two pages, mixed authentication echo, and disk attribution";
        save(CLAUDE, CATALOG_MODEL, null, CLAUDE_KEY);
        CoachModelSettingsActivity claude = editor(host);
        text(claude, R.id.model_switch_model, PLACEHOLDER);
        AtomicInteger page = new AtomicInteger();
        http.script(exchange -> {
            countGet(exchange, CoachHttp.ANTHROPIC);
            if (page.getAndIncrement() == 0) {
                check(!exchange.getURL().getQuery().contains("after_id"), "first page has a cursor");
                return list(true, "fixture-page-two", CLAUDE_MODEL);
            }
            check(exchange.getURL().getQuery().contains("after_id=fixture-page-two"), "second page missed its cursor");
            return list(false, null, CATALOG_MODEL, ECHO);
        });
        clickRefresh(claude);
        text(claude, R.id.model_switch_model, CATALOG_MODEL);
        assertCleanCatalog();
        cleanTree(ui(() -> claude.getWindow().getDecorView()));
        inspectCatalogDialog(claude);
        check(page.get() == 2 && admitted.get() == 3 && http.opened.size() == 3, "Claude lookup count");
        back(host);
        CoachModelSettingsActivity reopened = editor(host);
        text(reopened, R.id.model_switch_model, CATALOG_MODEL);
        assertCleanCatalog();
        cleanTree(ui(() -> reopened.getWindow().getDecorView()));
        inspectCatalogDialog(reopened);
        verifyDiagnosticLog();
        check(admitted.get() == 3, "reentry fetched again");

        stage = "A8 same key and number resealed by existing editor";
        JSONObject old = active();
        String oldSeal = catalogSeal(old.getInt("number"));
        back(host);
        CoachSettingsActivity legacy = open(host, R.id.settings_connection, CoachSettingsActivity.class);
        check(ui(() -> ((EditText) tag(legacy, "settings_key")).getText().length() == 0), "key field was not blank");
        awaitTag(legacy, "settings_consent_text");
        check(ui(() -> ((TextView) tag(legacy, "settings_consent_text")).getText().toString().contains("다시 동의하지 않아도")),
                "legacy consent notice");
        tapTag(legacy, "settings_consent");
        tapTag(legacy, "settings_save");
        await(() -> !old.optString("generation").equals(activeUnchecked().optString("generation")), "legacy reseal");
        JSONObject resealed = active();
        check(old.getInt("number") == resealed.getInt("number")
                && old.getString("model").equals(resealed.getString("model"))
                && !old.getString("iv").equals(resealed.getString("iv"))
                && !old.getString("key").equals(resealed.getString("key")), "same number was not resealed");
        back(host);
        text(host, R.id.settings_model, PLACEHOLDER);
        CoachModelSettingsActivity refreshed = editor(host);
        text(refreshed, R.id.model_switch_model, PLACEHOLDER);
        check(ui(() -> refreshed.findViewById(R.id.model_switch_choose) == null), "old catalog available after reseal");
        http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CATALOG_MODEL); });
        clickRefresh(refreshed);
        text(refreshed, R.id.model_switch_model, CATALOG_MODEL);
        check(!oldSeal.equals(catalogSeal(resealed.getInt("number"))), "same-key reseal retained catalog attribution");

        if (restart.isEmpty()) {
            stage = "catalog failure, empty success and page cap";
            catalogFailures(refreshed);
            stage = "superseded refresh before atomic move";
            catalogRace(host, refreshed);
            CoachModelSettingsActivity recatalog = editor(host);
            http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CATALOG_MODEL); });
            clickRefresh(recatalog);
        }

        stage = "legacy revocation retains the same seal's catalog";
        back(host);
        CoachSettingsActivity legacyRevocation = open(host, R.id.settings_connection, CoachSettingsActivity.class);
        JSONObject beforeRevoke = active();
        int requests = admitted.get();
        tapTag(legacyRevocation, "settings_revoke");
        await(() -> !activeUnchecked().optBoolean("consented", true), "legacy revocation");
        JSONObject revoked = active();
        check(revoked.getInt("number") == beforeRevoke.getInt("number")
                && !revoked.getString("generation").equals(beforeRevoke.getString("generation"))
                && revoked.getString("key").equals(beforeRevoke.getString("key"))
                && revoked.getString("iv").equals(beforeRevoke.getString("iv")), "revocation changed the seal");
        decrypts.set(0);
        back(host);
        text(host, R.id.settings_model, CATALOG_MODEL);
        check(requests == admitted.get() && decrypts.get() == 0, "revoked summary did external work");
        if ("prepare".equals(restart)) markRestart();
        if (restart.isEmpty()) {
            stage = "different key, same number invalidates attribution";
            CoachSettings.SavedKey numbered = CoachSettings.savedKeys(app, CLAUDE).stream()
                    .filter(CoachSettings.SavedKey::active).findFirst().orElseThrow();
            CoachSettings.save(app, CLAUDE, CATALOG_MODEL, null, List.of(), false, SECOND_CLAUDE_KEY, numbered);
            SettingsActivity cold = launch(SettingsActivity.class);
            text(cold, R.id.settings_model, PLACEHOLDER);
            CoachModelSettingsActivity replacement = editor(cold);
            text(replacement, R.id.model_switch_model, PLACEHOLDER);
            http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CATALOG_MODEL); });
            clickRefresh(replacement);
            text(replacement, R.id.model_switch_model, CATALOG_MODEL);
        }
    }

    private void catalogFailures(CoachModelSettingsActivity editor) throws Exception {
        String before = catalogText();
        AtomicInteger pages = new AtomicInteger();
        http.script(exchange -> {
            countGet(exchange, CoachHttp.ANTHROPIC);
            return pages.incrementAndGet() == 1 ? list(true, "fixture-next", CLAUDE_MODEL)
                    : FakeHttp.Answer.status(503, "{}");
        });
        tap(editor, R.id.model_switch_refresh);
        text(editor, R.id.model_switch_status, app.getString(R.string.coach_error_server));
        check(pages.get() == 2 && before.equals(catalogText()), "partial failure published a catalog");

        File dir = catalogFile().toFile().getParentFile();
        check(dir.setWritable(false, false), "catalog file failure fixture");
        try {
            http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CLAUDE_MODEL); });
            tap(editor, R.id.model_switch_refresh);
            text(editor, R.id.model_switch_status, app.getString(R.string.model_switch_refresh_failed));
            check(before.equals(catalogText()), "failed catalog write replaced last success");
        } finally {
            check(dir.setWritable(true, true), "restore catalog directory");
        }

        pages.set(0);
        http.script(exchange -> {
            countGet(exchange, CoachHttp.ANTHROPIC);
            return list(true, "fixture-page-" + pages.incrementAndGet(), CLAUDE_MODEL);
        });
        clickRefresh(editor);
        check(pages.get() == 10, "Claude pagination cap");
        check(!enabled(editor, R.id.model_switch_save), "cap result without saved model allowed save");
        pages.set(0);
        http.script(exchange -> {
            countGet(exchange, CoachHttp.ANTHROPIC);
            pages.incrementAndGet();
            return list(true, "fixture-repeated", CLAUDE_MODEL);
        });
        clickRefresh(editor);
        check(pages.get() == 2, "repeated cursor did not terminate");
        pages.set(0);
        http.script(exchange -> {
            countGet(exchange, CoachHttp.ANTHROPIC);
            pages.incrementAndGet();
            return list(true, null);
        });
        clickRefresh(editor);
        check(pages.get() == 1 && !enabled(editor, R.id.model_switch_save), "empty response did not block save");
        check(ui(() -> editor.findViewById(R.id.model_switch_choose) == null), "empty success kept old choices");
        Files.write(catalogFile(), "{damaged".getBytes(StandardCharsets.UTF_8));
        CoachSettings.ModelOption damaged = option(CLAUDE);
        check(damaged.catalogRevision() == null, "damaged list retained authority");
    }

    private void catalogRace(SettingsActivity host, CoachModelSettingsActivity oldEditor) throws Exception {
        CountDownLatch staged = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        CoachModelCatalog.beforeReplace = () -> {
            if (writes.incrementAndGet() == 1) new FakeHttp.Hold(staged, release).await();
        };
        try {
            http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CLAUDE_MODEL); });
            tap(oldEditor, R.id.model_switch_refresh);
            check(staged.await(8, TimeUnit.SECONDS), "old catalog staged before final lock");
            back(host);
            CoachModelSettingsActivity fresh = editor(host);
            http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CATALOG_MODEL); });
            clickRefresh(fresh);
            text(fresh, R.id.model_switch_model, CATALOG_MODEL);
            String accepted = catalogText();
            release.countDown();
            await(() -> noTemporaryCatalog(), "old catalog was discarded");
            back(host);
            CoachModelSettingsActivity reentered = editor(host);
            text(reentered, R.id.model_switch_model, CATALOG_MODEL);
            check(accepted.equals(catalogText()), "old completion replaced the newest list");
            back(host);
        } finally {
            release.countDown();
            CoachModelCatalog.beforeReplace = null;
        }
    }

    private boolean noTemporaryCatalog() {
        File[] files = catalogFile().toFile().getParentFile().listFiles(
                (directory, name) -> name.startsWith("model-switch-") && name.endsWith(".tmp"));
        return files != null && files.length == 0;
    }

    private FakeHttp.Answer list(boolean more, String cursor, String... ids) throws Exception {
        JSONArray data = new JSONArray();
        for (String id : ids) {
            data.put(new JSONObject().put("id", id).put("display_name", CLAUDE_KEY));
        }
        JSONObject list = new JSONObject().put("data", data).put("has_more", more);
        if (cursor != null) list.put("last_id", cursor);
        return FakeHttp.Answer.ok(list.toString());
    }

    private void countGet(FakeHttp.Exchange exchange, String host) {
        check("GET".equals(exchange.getRequestMethod()) && host.equals(exchange.getURL().getHost())
                && exchange.sent.size() == 0 && !exchange.onMain, "GET admission, host or body");
        admitted.incrementAndGet();
    }

    private void clickRefresh(Activity editor) throws Exception {
        tap(editor, R.id.model_switch_refresh);
        text(editor, R.id.model_switch_status, app.getString(R.string.model_switch_updated));
        await(() -> enabled(editor, R.id.model_switch_refresh), "refresh button re-enabled");
    }

    private void inspectCatalogDialog(Activity activity) throws Exception {
        openModelDialog(activity);
        long stop = SystemClock.uptimeMillis() + UI_TIMEOUT;
        boolean found = false;
        do {
            AccessibilityNodeInfo root = activeWindow();
            if (root != null) found = inspectCatalogNodes(root);
            if (!found) SystemClock.sleep(25);
        } while (!found && SystemClock.uptimeMillis() < stop);
        check(found, "catalog did not expose provider model in the real list");
        back(activity);
    }

    private boolean inspectCatalogNodes(AccessibilityNodeInfo root) {
        clean(root.getText());
        clean(root.getContentDescription());
        boolean found = root.getText() != null && CATALOG_MODEL.contentEquals(root.getText());
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo child = root.getChild(i);
            if (child != null) found |= inspectCatalogNodes(child);
        }
        return found;
    }

    private void assertCleanCatalog() throws Exception {
        String catalog = catalogText();
        check(catalog.contains(CATALOG_MODEL) && !catalog.contains(ECHO), "catalog filter dropped valid ID or kept echo");
        clean(catalog);
    }

    private String catalogText() throws IOException {
        return new String(Files.readAllBytes(catalogFile()), StandardCharsets.UTF_8);
    }

    private String catalogSeal(int number) throws Exception {
        JSONArray entries = new JSONObject(catalogText()).getJSONArray("entries");
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            if (entry.getInt("number") == number && CLAUDE.name().equals(entry.getString("vendor"))) {
                return entry.getString("seal");
            }
        }
        throw new AssertionError("catalog owner absent");
    }

    private Path catalogFile() {
        return app.getDataDir().toPath().resolve("files/model-switch-models.json");
    }

    private void requests() throws Exception {
        seed();
        stage = "old authorization cannot return, re-confirmed authorization follows parked key";
        save(OPENAI, OPENAI_MODEL, "low", OPENAI_KEY);
        CoachLink.Link retired = CoachLink.connect(app);
        save(CLAUDE, CLAUDE_MODEL, "low", CLAUDE_KEY);
        switchTo(OPENAI, "low");
        CoachLink.Link captured = CoachLink.connect(app);
        check(captured != null && captured.valid(app) && retired != null && !retired.valid(app), "capture lineage");
        switchTo(OPENAI, "high");
        CoachLink.Link updated = CoachLink.connect(app);
        check(updated != null && updated.valid(app) && captured.valid(app), "same-seal edit cut off a capture");
        switchTo(CLAUDE, "medium");
        check(captured.valid(app), "reconfirmed key lost authorization after archiving");
        http.script(this::reply);
        rejected(retired);
        check(http.opened.isEmpty(), "revoked capture registered a transport");
        syncPost(captured);
        assertPost(http.last(), OPENAI, OPENAI_MODEL, "low");
        syncPost(updated);
        assertPost(http.last(), OPENAI, OPENAI_MODEL, "high");
        syncPost(CoachLink.connect(app));
        assertPost(http.last(), CLAUDE, CLAUDE_MODEL, "medium");

        stage = "automatic answer stays with the workout after a fast switch and rebind";
        switchTo(OPENAI, "high");
        CountDownLatch replying = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        http.script(FakeHttp.held(replying, release, this::reply));
        int automaticCalls = http.opened.size();
        MainActivity workout = launch(MainActivity.class);
        View exercise = ui(() -> buttonNamed(workout.getWindow().getDecorView(), EXERCISE));
        tap(exercise, "workout exercise button");
        try {
            check(replying.await(8, TimeUnit.SECONDS), "automatic request not holding a reply");
            assertPost(http.last(), OPENAI, OPENAI_MODEL, "high");
            SettingsActivity host = settingsOver(workout);
            CoachModelSettingsActivity fresh = editor(host);
            tapTag(fresh, "model_vendor_ANTHROPIC");
            tap(fresh, R.id.model_switch_confirm);
            tapTag(fresh, "model_effort_medium");
            tap(fresh, R.id.model_switch_save);
            awaitUi(host::hasWindowFocus, "fast change returns to Settings");
            back(workout);
            check(http.opened.size() == automaticCalls + 1, "same workout rebound with a second send");
            release.countDown();
            View target = awaitTag(workout, "default_target");
            try (WorkoutStore store = new WorkoutStore(app)) {
                DefaultCoach.State stored = new DailyGoals(store).saved(EXERCISE, LocalDate.now());
                check(stored != null && stored.target().kg().compareTo(new BigDecimal("42.5")) == 0,
                        "rebound workout did not save the target");
                String expected = app.getString(R.string.daily_lift_target, stored.target().sets(),
                        stored.target().kg().toPlainString(), stored.target().reps());
                check(ui(() -> expected.contentEquals(((TextView) target).getText())),
                        "rebound workout did not show the stored target");
            }
            check(http.opened.size() == automaticCalls + 1, "rebound automatic call sent again");
            check(CoachAttempts.claimed(app, EXERCISE, LocalDate.now())
                    && app.getSharedPreferences("coach_attempts", 0).getAll().size() == 1,
                    "automatic rebind changed the daily ledger");
        } finally {
            release.countDown();
            runOnMainSync(workout::finish);
        }

        stage = "manual proposal accepts after switch while the screen stays open";
        CountDownLatch manualReply = new CountDownLatch(1);
        CountDownLatch letManualReply = new CountDownLatch(1);
        http.script(FakeHttp.held(manualReply, letManualReply, this::reply));
        DailyCoachActivity manual = launch(DailyCoachActivity.class);
        sendQuestion(manual);
        try {
            check(manualReply.await(8, TimeUnit.SECONDS), "manual request not holding a reply");
            assertPost(http.last(), CLAUDE, CLAUDE_MODEL, "medium");
            switchTo(OPENAI, "high");
        } finally {
            letManualReply.countDown();
        }
        awaitTag(manual, "daily_apply");
        switchTo(CLAUDE, "low");
        runOnMainSync(() -> ((EditText) tag(manual, "daily_kg")).setText("47.5"));
        tapTag(manual, "daily_apply");
        await(() -> {
            try (WorkoutStore store = new WorkoutStore(app)) {
                DailyCoach.Target saved = new DailyGoals(store).target(EXERCISE, LocalDate.now());
                return saved != null && saved.kg().compareTo(new BigDecimal("47.5")) == 0;
            }
        }, "old manual proposal applied an edited target");
        switchTo(OPENAI, "high");
        http.script(this::reply);
        int posts = admitted.get();
        sendQuestion(manual);
        await(() -> admitted.get() == posts + 1, "next manual send");
        assertPost(http.last(), OPENAI, OPENAI_MODEL, "high");

        stage = "parked key deletion stops its admission and leaves active key allowed";
        CoachLink.Link parked = CoachLink.connect(app);
        switchTo(CLAUDE, "medium");
        CoachLink.Link unaffected = CoachLink.connect(app);
        CountDownLatch preAdmission = new CountDownLatch(1);
        CountDownLatch letSend = new CountDownLatch(1);
        http.hold(new FakeHttp.Hold(preAdmission, letSend));
        CompletableFuture<DailyCoach.Response> stopped = post(parked);
        try {
            check(preAdmission.await(8, TimeUnit.SECONDS), "parked transport not waiting for admission");
            FakeHttp.Exchange waiting = http.last();
            http.hold(null);
            check(CoachSettings.deleteSelected(app, archived(OPENAI)), "parked key deletion");
            check(waiting.disconnected && waiting.sent.size() == 0 && !parked.valid(app)
                    && unaffected.valid(app), "parked deletion crossed key boundaries");
            syncPost(unaffected);
            assertPost(http.last(), CLAUDE, CLAUDE_MODEL, "medium");
            letSend.countDown();
            rejects(stopped);
            check(waiting.sent.size() == 0, "cancelled transport admitted a body");
        } finally {
            http.hold(null);
            letSend.countDown();
        }
        save(OPENAI, OPENAI_MODEL, "low", OPENAI_KEY);
        switchTo(CLAUDE, "medium");
        CoachLink.Link inFlightA = CoachLink.connect(app);
        switchTo(OPENAI, "high");
        CoachLink.Link inFlightB = CoachLink.connect(app);
        CountDownLatch replyBegun = new CountDownLatch(1);
        CountDownLatch releaseReply = new CountDownLatch(1);
        http.script(exchange -> {
            new FakeHttp.Hold(replyBegun, releaseReply).await();
            return reply(exchange);
        });
        CompletableFuture<DailyCoach.Response> late = post(inFlightA);
        try {
            check(replyBegun.await(8, TimeUnit.SECONDS), "parked call did not send before cancellation");
            FakeHttp.Exchange sent = http.last();
            check(sent.sent.size() > 0, "parked request body not sent");
            check(CoachSettings.deleteSelected(app, archived(CLAUDE)), "delete parked sending key");
            check(sent.disconnected && inFlightB.valid(app), "sent parked call not cut off or active cut off");
            releaseReply.countDown();
            rejects(late);
        } finally {
            releaseReply.countDown();
        }

        stage = "legacy revoke invalidates the whole continuous window";
        save(CLAUDE, CLAUDE_MODEL, "low", CLAUDE_KEY);
        switchTo(OPENAI, "low");
        CoachLink.Link old = CoachLink.connect(app);
        switchTo(CLAUDE, "low");
        CoachLink.Link current = CoachLink.connect(app);
        CoachSettings.revoke(app);
        check(!old.valid(app) && !current.valid(app), "legacy revoke did not clear the window");
        rejected(old);
        rejected(current);
    }

    private void syncPost(CoachLink.Link link) throws Exception {
        check(post(link).get(8, TimeUnit.SECONDS).proposal() != null, "coaching proposal missing");
    }

    private void rejected(CoachLink.Link link) throws Exception {
        rejects(post(link));
    }

    private void rejects(CompletableFuture<DailyCoach.Response> call) throws Exception {
        try {
            call.get(8, TimeUnit.SECONDS);
            throw new AssertionError("cancelled response accepted");
        } catch (java.util.concurrent.ExecutionException stopped) {
            check(stopped.getCause() instanceof DailyCoach.Failure failure
                    && failure.kind == DailyCoach.Failure.Kind.CHANGED, "wrong cancellation outcome");
        }
    }

    private CompletableFuture<DailyCoach.Response> post(CoachLink.Link link) {
        check(link != null, "missing captured connection");
        ZoneId zone = ZoneId.systemDefault();
        LocalDate day = LocalDate.now(zone);
        DailyCoach.Request request = new DailyCoach.Request(UUID.randomUUID().toString(), EXERCISE, "합성 질문",
                CoachingStore.GROWTH, day, zone, null, null, List.of(
                new DailyCoach.Evidence(DailyGoals.totalRef(EXERCISE, day.minusDays(1)), "합성 운동 실적")));
        CompletableFuture<DailyCoach.Response> future = new CompletableFuture<>();
        new Thread(() -> {
            try {
                future.complete(CoachLink.sendSynthetic(app, link, request));
            } catch (Throwable invalid) {
                future.completeExceptionally(invalid);
            }
        }, "fixture-model-post").start();
        return future;
    }

    private FakeHttp.Answer reply(FakeHttp.Exchange exchange) throws Exception {
        check("POST".equals(exchange.getRequestMethod()) && !exchange.onMain, "coaching transport method or thread");
        boolean openAi = CoachHttp.OPENAI.equals(exchange.getURL().getHost());
        JSONObject body = new JSONObject(exchange.body());
        JSONObject input = new JSONObject(openAi ? body.getString("input")
                : body.getJSONArray("messages").getJSONObject(0).getString("content"));
        LocalDate day = LocalDate.parse(input.getString("date"));
        String ref = DailyGoals.totalRef(input.getString("exercise"), day.minusDays(1));
        JSONObject proposal = new JSONObject().put("kg", new BigDecimal("42.5")).put("reps", 8).put("sets", 3);
        JSONObject result = new JSONObject().put("requestId", input.getString("requestId")).put("feedback", "합성 코칭")
                .put("refs", new JSONArray().put(ref)).put("proposal", proposal);
        admitted.incrementAndGet();
        if (openAi) {
            JSONObject content = new JSONObject().put("type", "output_text").put("text", result.toString());
            JSONObject message = new JSONObject().put("role", "assistant").put("type", "message")
                    .put("status", "completed").put("content", new JSONArray().put(content));
            return FakeHttp.Answer.ok(new JSONObject().put("status", "completed")
                    .put("output", new JSONArray().put(message)).toString());
        }
        JSONObject content = new JSONObject().put("type", "text").put("text", result.toString());
        return FakeHttp.Answer.ok(new JSONObject().put("type", "message").put("role", "assistant")
                .put("stop_reason", "end_turn").put("content", new JSONArray().put(content)).toString());
    }

    private void assertPost(FakeHttp.Exchange exchange, CoachModels.Vendor vendor, String model, String effort)
            throws Exception {
        JSONObject body = new JSONObject(exchange.body());
        String config = vendor == OPENAI ? "reasoning" : "output_config";
        check((vendor == OPENAI ? CoachHttp.OPENAI : CoachHttp.ANTHROPIC).equals(exchange.getURL().getHost())
                && model.equals(body.getString("model"))
                && (effort == null ? !body.has(config) : effort.equals(body.getJSONObject(config).getString("effort"))),
                "POST did not use its captured model and level");
        if (vendor == CLAUDE) check("adaptive".equals(body.getJSONObject("thinking").getString("type")),
                "Claude adaptive setting lost");
    }

    private void seed() {
        ZoneId zone = ZoneId.systemDefault();
        long recorded = LocalDate.now(zone).minusDays(1).atTime(18, 0).atZone(zone).toInstant().toEpochMilli();
        try (WorkoutStore workouts = new WorkoutStore(app); CoachingStore coaching = new CoachingStore(app)) {
            workouts.configure(EXERCISE, new BigDecimal("40"), 8);
            workouts.getWritableDatabase().execSQL("INSERT INTO actual(exercise,weight,reps,partial,recorded_at)"
                    + " VALUES(?, '40', 8, 0, ?)", new Object[]{EXERCISE, recorded});
            coaching.saveGoal(CoachingStore.GROWTH);
        }
    }

    private void sendQuestion(DailyCoachActivity activity) throws Exception {
        int posts = admitted.get();
        tapTag(activity, "daily_suggest_0");
        check(ui(activity::hasWindowFocus) && admitted.get() >= posts, "question left the caller");
    }

    private void awaitConnection(DailyCoachActivity activity, String part) throws Exception {
        View label = awaitTag(activity, "daily_connection");
        awaitUi(() -> ((TextView) label).getText().toString().contains(part), "manual connection display");
        expose(label);
        check(ui(() -> {
            AccessibilityNodeInfo node = label.createAccessibilityNodeInfo();
            return node.isVisibleToUser() && node.getText() != null && node.getText().toString().contains(part);
        }), "manual connection accessibility display");
    }

    private CoachSettings.ModelOption option(CoachModels.Vendor vendor) {
        return CoachSettings.readModelSettings(app).options().stream().filter(item -> item.vendor() == vendor)
                .findFirst().orElseThrow(() -> new AssertionError("stored option unavailable"));
    }

    private CoachSettings.ModelSession confirm(CoachSettings.ModelOption option) {
        CoachSettings.ModelSession session = new CoachSettings.ModelSession();
        session.select(option.selection());
        if (!option.active()) check(CoachSettings.confirmModelSelection(app, session, option.selection()),
                "archived confirmation failed");
        return session;
    }

    private CoachSettings.ModelSave change(CoachSettings.ModelOption option, CoachSettings.ModelSession session,
                                           String effort) {
        return CoachSettings.saveModelSettings(app, session, option.selection(), option.catalogRevision(),
                option.savedIndex(), effort);
    }

    private void switchTo(CoachModels.Vendor vendor, String level) {
        CoachSettings.ModelOption option = option(vendor);
        check(change(option, confirm(option), level) == CoachSettings.ModelSave.SAVED, "fast edit or switch failed");
    }

    private CoachSettings.SavedKey archived(CoachModels.Vendor vendor) {
        return CoachSettings.savedKeys(app, vendor).stream().filter(key -> !key.active()).findFirst()
                .orElseThrow(() -> new AssertionError("archived fixture unavailable"));
    }

    private void layout(String restart) throws Exception {
        if (!restart.isEmpty()) {
            manualRestart(restart);
            return;
        }
        stage = "device configuration and fresh navigation";
        Configuration config = app.getResources().getConfiguration();
        boolean dark = "dark".equals(arguments.getString("theme", "light"));
        boolean large = "large".equals(arguments.getString("font", ""));
        check((config.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == (dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO), "device theme argument");
        check(Math.abs(config.fontScale - (large ? 2f : 1f)) < .01f, "device font argument");

        Map<String, byte[]> before = storedFiles();
        check(before.isEmpty(), "clear test data for layout");
        DashboardActivity home = launch(DashboardActivity.class);
        MyPageActivity my = open(home, R.id.tab_my, MyPageActivity.class);
        SettingsActivity host = open(my, R.id.my_settings, SettingsActivity.class);
        View row = host.findViewById(R.id.settings_model_inference);
        capture(host, row, "entry");
        CoachModelSettingsActivity fresh = open(host, R.id.settings_model_inference, CoachModelSettingsActivity.class);
        await(() -> !enabled(fresh, R.id.model_switch_save) && treeContains(fresh, "사용 중인 연결이 없어요"),
                "empty screen status");
        check(!enabled(fresh, R.id.model_switch_refresh) && http.opened.isEmpty(), "fresh screen can fetch or save");
        check(equalFiles(before, storedFiles()), "fresh model navigation wrote data");
        back(host);

        stage = "warm and cold stored display, archived selection and accessible restoration";
        save(CLAUDE, "claude-sonnet-9-preview-latest-instruct-turbo-2026-10-01", "high", CLAUDE_KEY);
        save(CLAUDE, "claude-sonnet-12345-preview", "low", SECOND_CLAUDE_KEY);
        save(OPENAI, OPENAI_MODEL, "low", OPENAI_KEY);
        back(my);
        host = open(my, R.id.my_settings, SettingsActivity.class);
        text(host, R.id.settings_model, OPENAI_MODEL);
        final SettingsActivity layoutHost = host;
        CoachModelSettingsActivity editor = editor(host);
        verifyAction(editor.findViewById(R.id.model_switch_refresh), "목록 새로고침", "Button", false, false);
        verifyAction(editor.findViewById(R.id.model_switch_save), "저장", "Button", false, false);
        View heading = editor.findViewById(R.id.model_switch_title);
        expose(heading);
        check(ui(() -> heading.createAccessibilityNodeInfo().isHeading()), "editor heading semantics");
        verifyOrdering(editor);
        check(treeContains(editor, "다시 동의하지 않아도"), "editor consent notice");
        verifyAction(tag(editor, "model_vendor_OPENAI"), "OpenAI", "RadioButton", true, true);
        verifyAction(tag(editor, "model_vendor_ANTHROPIC"), "Anthropic Claude", "RadioButton", true, false);
        tapTag(editor, "model_vendor_ANTHROPIC");
        check(!enabled(editor, R.id.model_switch_save), "multiple archived keys silently selected");
        View next = awaitTag(editor, "model_key_2");
        capture(editor, next, "selection");
        decrypts.set(0);
        tap(next);
        text(editor, R.id.model_switch_model, PLACEHOLDER);
        check(decrypts.get() == 0 && !treeContains(editor, "12345"), "number selection exposed key material");
        View confirmation = editor.findViewById(R.id.model_switch_confirm);
        verifyAction(confirmation, "이 키의 전송 동의를 확인했어요", "CheckBox", true, false);
        capture(editor, confirmation, "confirmation");
        editor = recreate(editor);
        text(editor, R.id.model_switch_model, PLACEHOLDER);
        check(!enabled(editor, R.id.model_switch_refresh) && decrypts.get() == 0
                && !treeContains(editor, "12345"), "unconfirmed recreation used key material");
        tapTag(editor, "model_key_1");
        text(editor, R.id.model_switch_model, "claude-sonnet-9-preview-latest-instruct-turbo-2026-10-01");
        assertTextFit(editor.findViewById(R.id.model_switch_model));
        check(decrypts.get() == 0 && http.opened.isEmpty(), "choosing before confirmation read key or network");
        tap(editor, R.id.model_switch_confirm);
        verifyAction(editor.findViewById(R.id.model_switch_confirm), "이 키의 전송 동의를 확인했어요", "CheckBox", true, true);
        http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return list(false, null, CLAUDE_MODEL); });
        clickRefresh(editor);
        check(!enabled(editor, R.id.model_switch_save), "missing saved model allowed commit");
        capture(editor, editor.findViewById(R.id.model_switch_model), "missing");
        http.script(exchange -> { countGet(exchange, CoachHttp.ANTHROPIC); return FakeHttp.Answer.status(401, "{}"); });
        tap(editor, R.id.model_switch_refresh);
        text(editor, R.id.model_switch_status, app.getString(R.string.coach_error_auth));
        capture(editor, editor.findViewById(R.id.model_switch_status), "error");
        cleanTree(ui(() -> layoutHost.getWindow().getDecorView()));
        back(host);
        check(admitted.get() == 2, "viewing plus two explicit refreshes did not produce exactly two GETs");

        stage = "v1 fallback cases and revoked cold and warm editor";
        displayMatrix(host);
        check(admitted.get() == 2, "display cases caused HTTP");
        verifyDiagnosticLog();
    }

    private void displayMatrix(SettingsActivity host) throws Exception {
        for (String id : List.of("gpt-6.9-sol", OPENAI_MODEL, "claude-sonnet-9-20261001", "claude-haiku-v2.1",
                ECHO, "claude-" + CLAUDE_FRAGMENT.substring(0, 10), "gpt-a1b2c3d4e5f6g7h8",
                "claude-sonnet-12345-preview", "gpt-12.345-mini")) {
            String display = List.of("gpt-6.9-sol", OPENAI_MODEL, "claude-sonnet-9-20261001",
                    "claude-haiku-v2.1").contains(id) ? id : PLACEHOLDER;
            for (boolean cold : new boolean[]{false, true}) {
                save(OPENAI, id, "low", OPENAI_KEY);
                if (cold) CoachSettings.reload();
                DashboardActivity dashboard = launch(DashboardActivity.class);
                View cardModel = awaitTag(dashboard, "coach_card_model");
                awaitUi(() -> display.contentEquals(((TextView) cardModel).getText()), "dashboard model display");
                cleanTree(ui(() -> dashboard.getWindow().getDecorView()));
                MyPageActivity my = open(dashboard, R.id.tab_my, MyPageActivity.class);
                SettingsActivity summary = open(my, R.id.my_settings, SettingsActivity.class);
                text(summary, R.id.settings_model, display);
                CoachModelSettingsActivity settings = editor(summary);
                text(settings, R.id.model_switch_model, display);
                assertTextFit(settings.findViewById(R.id.model_switch_model));
                cleanTree(ui(() -> settings.getWindow().getDecorView()));
                back(summary);
                text(summary, R.id.settings_model, display);
                back(my);
                back(dashboard);
                cleanTree(ui(() -> dashboard.getWindow().getDecorView()));
                runOnMainSync(dashboard::finish);
                awaitUi(host::hasWindowFocus, "return after display fixture");
            }
        }
        CoachSettings.save(app, OPENAI, OPENAI_MODEL, "fixtureunknown", List.of("low", "fixtureunknown"),
                false, OPENAI_KEY);
        CoachModelSettingsActivity unknown = editor(host);
        check(treeContains(unknown, "저장된 추론 수준") && !enabled(unknown, R.id.model_switch_save),
                "unknown effort was exposed or selected");
        back(host);
        save(OPENAI, OPENAI_MODEL, "low", OPENAI_KEY);
        CoachSettings.revoke(app);
        for (boolean cold : new boolean[]{false, true}) {
            if (cold) CoachSettings.reload();
            decrypts.set(0);
            CoachModelSettingsActivity editor = open(host, R.id.settings_model_inference, CoachModelSettingsActivity.class);
            await(() -> treeContains(editor, "전송 동의가 철회됐어요"), "quick edit revocation state");
            check(!enabled(editor, R.id.model_switch_refresh) && !enabled(editor, R.id.model_switch_save)
                    && decrypts.get() == 0, "revoked editor fetched or made a key available");
            back(host);
        }
    }

    private void manualRestart(String step) throws Exception {
        stage = "manual cold " + step;
        boolean prepare = step.startsWith("prepare");
        String variant = prepare ? step.substring("prepare".length()) : step;
        check(List.of("False", "Tombstone", "Valid").contains(variant), "unknown manual restart variant");
        if (prepare) {
            seed();
            save(CLAUDE, ECHO, "high", CLAUDE_KEY);
            JSONObject record = active();
            if ("False".equals(variant)) {
                check(prefs().edit().putString("active", record.put("consented", false).toString()).commit(),
                        "consent-only fixture");
            } else if ("Tombstone".equals(variant)) {
                check(revocations().edit().putLong(record.getString("generation"), 1L).commit(), "tombstone-only fixture");
            }
            markRestart();
            return;
        }
        assertRestart();
        boolean valid = "Valid".equals(variant);
        check(decrypts.get() == 0 && http.opened.isEmpty(), "first screen fixture already did work");
        DailyCoachActivity manual = launch(DailyCoachActivity.class);
        awaitConnection(manual, valid ? PLACEHOLDER : "전송 동의 철회됨");
        cleanTree(ui(() -> manual.getWindow().getDecorView()));
        check(http.opened.isEmpty() && (valid ? decrypts.get() > 0 : decrypts.get() == 0),
                "incorrect first manual screen key permissions or HTTP");
        if (valid) {
            http.script(this::reply);
            sendQuestion(manual);
            awaitTag(manual, "daily_feedback");
            check(admitted.get() == 1, "manual valid entry or send count");
            assertPost(http.last(), CLAUDE, ECHO, "high");
        } else {
            View status = awaitTag(manual, "daily_status");
            awaitUi(() -> app.getString(R.string.daily_coach_no_provider).contentEquals(((TextView) status).getText()),
                    "revocation unavailable detail");
        }
    }

    private void verifyOrdering(Activity editor) throws Exception {
        EditorOrder order = ui(() -> {
            View first = editor.findViewById(R.id.model_switch_title);
            ViewGroup group = (ViewGroup) first.getParent();
            ArrayList<View> ordered = new ArrayList<>();
            group.addChildrenForAccessibility(ordered);
            String overlap = null;
            for (int i = 1; i < group.getChildCount(); i++) {
                View before = group.getChildAt(i - 1);
                View after = group.getChildAt(i);
                if (before.getBottom() > after.getTop()) {
                    overlap = targetSnapshot(before) + " with " + targetSnapshot(after);
                    break;
                }
            }
            return new EditorOrder(ordered.indexOf(first), ordered.indexOf(editor.findViewById(R.id.model_switch_refresh)),
                    ordered.indexOf(editor.findViewById(R.id.model_switch_save)),
                    ordered.indexOf(editor.findViewById(R.id.model_switch_connection)), overlap);
        });
        check(order.title() >= 0 && order.title() < order.refresh() && order.refresh() < order.save()
                && order.save() < order.connection(), "editor traversal order " + order);
        check(order.overlap() == null, "editor children overlap " + order.overlap());
    }

    private record EditorOrder(int title, int refresh, int save, int connection, String overlap) {}

    private void verifyAction(View view, String name, String classSuffix, boolean checkable, boolean checked)
            throws Exception {
        assertTextFit(view);
        ActionInfo action = ui(() -> {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            double tintContrast = Double.POSITIVE_INFINITY;
            double drawnContrast = Double.POSITIVE_INFINITY;
            if (view instanceof CompoundButton choice) {
                int tint = choice.getButtonTintList().getColorForState(choice.getDrawableState(), Color.TRANSPARENT);
                int canvas = view.getContext().getColor(R.color.canvas);
                tintContrast = contrast(tint, canvas);
                Bitmap indicator = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
                try {
                    android.graphics.Canvas capture = new android.graphics.Canvas(indicator);
                    capture.drawColor(canvas);
                    android.graphics.drawable.Drawable drawable = choice.getButtonDrawable().getConstantState()
                            .newDrawable(view.getResources(), view.getContext().getTheme()).mutate();
                    drawable.setTint(tint);
                    drawable.setState(choice.getDrawableState());
                    drawable.setBounds(0, 0, 32, 32);
                    drawable.draw(capture);
                    drawnContrast = 1;
                    for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
                        drawnContrast = Math.max(drawnContrast, contrast(indicator.getPixel(x, y), canvas));
                    }
                } finally {
                    indicator.recycle();
                }
            }
            return new ActionInfo(node.isVisibleToUser(), node.isEnabled(), Objects.toString(node.getText(), ""),
                    Objects.toString(node.getClassName(), ""), node.isCheckable(), node.isChecked(), view.getHeight(),
                    Foundation.size(view.getContext(), R.dimen.touch), tintContrast, drawnContrast);
        });
        check(action.visible() && action.enabled() && name.equals(action.label()) && action.role().endsWith(classSuffix),
                "action accessibility label or role");
        check(action.checkable() == checkable && (!checkable || action.checked() == checked), "selection semantics");
        check(action.height() >= action.minHeight(), "control smaller than 48dp");
        check(action.tintContrast() >= 3, "selection indicator contrast");
        check(action.drawnContrast() >= 3, "rendered selection indicator contrast");
    }

    private record ActionInfo(boolean visible, boolean enabled, String label, String role,
                              boolean checkable, boolean checked, int height, int minHeight,
                              double tintContrast, double drawnContrast) {}

    private void assertTextFit(View view) throws Exception {
        expose(view);
        TextFit fit = ui(() -> {
            TextView text = (TextView) view;
            android.text.Layout layout = text.getLayout();
            int lines = layout == null ? 0 : layout.getLineCount();
            int ellipsized = 0;
            for (int i = 0; i < lines; i++) ellipsized += layout.getEllipsisCount(i);
            int surface = text instanceof CompoundButton ? R.color.canvas
                    : text instanceof android.widget.Button ? R.color.action_secondary : R.color.canvas;
            return new TextFit(lines, lines == 0 ? -1 : layout.getLineEnd(lines - 1), text.getText().length(),
                    ellipsized, contrast(text.getCurrentTextColor(), text.getContext().getColor(surface)));
        });
        check(fit.lines() > 0, "text layout missing");
        check(fit.lastEnd() == fit.length(), "last character missing");
        check(fit.ellipsized() == 0, "text ellipsized");
        check(fit.contrast() >= 4.5, "text contrast");
    }

    private record TextFit(int lines, int lastEnd, int length, int ellipsized, double contrast) {}

    private static double contrast(int a, int b) {
        double first = luminance(a);
        double second = luminance(b);
        return (Math.max(first, second) + .05) / (Math.min(first, second) + .05);
    }

    private static double luminance(int color) {
        return .2126 * linear(Color.red(color)) + .7152 * linear(Color.green(color)) + .0722 * linear(Color.blue(color));
    }

    private static double linear(int channel) {
        double value = channel / 255d;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private void capture(Activity activity, View section, String name) throws Exception {
        expose(section);
        Bitmap bitmap = getUiAutomation().takeScreenshot();
        check(bitmap != null && ui(activity::hasWindowFocus), "capture test window");
        File directory = new File(app.getCacheDir(), "model-switch");
        check(directory.isDirectory() || directory.mkdirs(), "screenshot directory");
        String theme = arguments.getString("theme", "light");
        String size = "large".equals(arguments.getString("font")) ? "200" : "100";
        File output = new File(directory, "model-switch-" + theme + "-" + size + "-" + name + ".png");
        try (FileOutputStream stream = new FileOutputStream(output)) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream), "screenshot saved");
        } finally {
            bitmap.recycle();
        }
    }

    private String failureDetails(Throwable failure) {
        StringBuilder detail = new StringBuilder("FAIL model switch ").append(arguments.getString("phase", ""))
                .append('/').append(arguments.getString("restart", "")).append(" · ").append(stage)
                .append(" · ").append(failure.getClass().getSimpleName());
        if (failure instanceof AssertionError) detail.append(" · ").append(failure.getMessage());
        detail.append("\n").append(targetState).append("\n");
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause != failure) detail.append("caused by ").append(cause.getClass().getName()).append("\n");
            for (StackTraceElement frame : cause.getStackTrace()) detail.append("  at ").append(frame).append("\n");
        }
        return redact(detail.toString());
    }

    private String captureFailure(String diagnostic) {
        File directory = new File(app.getCacheDir(), "model-switch");
        if (!directory.isDirectory() && !directory.mkdirs()) return "failure capture directory unavailable\n";
        String prefix = "failure-" + arguments.getString("phase", "unknown") + "-"
                + arguments.getString("restart", "regular") + "-" + arguments.getString("theme", "light")
                + ("large".equals(arguments.getString("font")) ? "-200" : "-100");
        prefix = prefix.replaceAll("[^A-Za-z0-9_-]", "_");
        StringBuilder nodes = new StringBuilder(diagnostic).append("\nActive window nodes\n");
        ArrayList<Rect> sensitive = new ArrayList<>();
        try {
            AccessibilityNodeInfo root = activeWindow();
            if (root == null) nodes.append("No active window root\n");
            else appendNodes(root, 0, nodes, sensitive);
        } catch (RuntimeException failure) {
            nodes.append("Node capture failed: ").append(failure.getClass().getSimpleName()).append("\n");
        }
        StringBuilder status = new StringBuilder();
        try (FileOutputStream stream = new FileOutputStream(new File(directory, prefix + ".txt"))) {
            stream.write(nodes.toString().getBytes(StandardCharsets.UTF_8));
            status.append("cache/model-switch/").append(prefix).append(".txt\n");
        } catch (IOException failure) {
            status.append("failure node dump write failed\n");
        }
        try {
            Bitmap bitmap = windowAutomation().takeScreenshot();
            if (bitmap == null) return status.append("failure screenshot unavailable\n").toString();
            try {
                if (!sensitive.isEmpty()) {
                    Bitmap masked = bitmap.copy(Bitmap.Config.ARGB_8888, true);
                    bitmap.recycle();
                    bitmap = masked;
                    Canvas canvas = new Canvas(bitmap);
                    android.graphics.Paint mask = new android.graphics.Paint();
                    mask.setColor(Color.BLACK);
                    for (Rect bounds : sensitive) canvas.drawRect(bounds, mask);
                }
                try (FileOutputStream stream = new FileOutputStream(new File(directory, prefix + ".png"))) {
                    if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                        status.append("cache/model-switch/").append(prefix).append(".png\n");
                    } else {
                        status.append("failure screenshot encoding failed\n");
                    }
                }
            } finally {
                bitmap.recycle();
            }
        } catch (IOException | RuntimeException failure) {
            status.append("failure screenshot capture failed\n");
        }
        return status.toString();
    }

    private static void appendNodes(AccessibilityNodeInfo node, int depth, StringBuilder output, List<Rect> sensitive) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (node.isPassword() || credentialIn(node.getText()) || credentialIn(node.getContentDescription())
                || credentialIn(node.getStateDescription())) sensitive.add(bounds);
        for (int i = 0; i < depth; i++) output.append("  ");
        output.append(node.getClassName()).append(" id=").append(node.getViewIdResourceName())
                .append(" screen=").append(bounds).append(" visible=").append(node.isVisibleToUser())
                .append(" enabled=").append(node.isEnabled()).append(" clickable=").append(node.isClickable())
                .append(" focus=").append(node.isFocused()).append(" selected=").append(node.isSelected())
                .append(" checkable=").append(node.isCheckable()).append(" checked=").append(node.isChecked())
                .append(" scrollable=").append(node.isScrollable())
                .append(" actions=").append(node.getActions()).append("\n");
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) appendNodes(child, depth + 1, output, sensitive);
        }
    }

    private void verifyDiagnosticLog() throws Exception {
        Process logs = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "--pid=" + android.os.Process.myPid()});
        try (java.io.BufferedReader lines = new java.io.BufferedReader(
                new java.io.InputStreamReader(logs.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = lines.readLine()) != null) clean(line);
        } finally {
            logs.destroy();
        }
    }

    private void markRestart() {
        check(app.getSharedPreferences(INFO, 0).edit().putInt("pid", android.os.Process.myPid()).commit(),
                "write synthetic restart marker");
    }

    private void assertRestart() {
        int pid = app.getSharedPreferences(INFO, 0).getInt("pid", -1);
        check(pid != -1, "restart marker missing; preparation did not reach markRestart");
        check(pid != android.os.Process.myPid(), "restart marker matches the current process");
    }

    private boolean treeContains(Activity activity, String value) throws Exception {
        return ui(() -> viewContains(activity.getWindow().getDecorView(), value));
    }

    private boolean viewContains(View view, String value) {
        if (view instanceof TextView text && text.getText().toString().contains(value)) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) if (viewContains(group.getChildAt(i), value)) return true;
        }
        return false;
    }

    private void cleanTree(View view) throws Exception {
        check(!ui(() -> hasCredentialInView(view)), "credential material reached a visible or diagnostic surface");
    }

    private boolean hasCredentialInView(View view) {
        if (view instanceof TextView text && credentialIn(text.getText())) return true;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node != null && (credentialIn(node.getText()) || credentialIn(node.getContentDescription())
                || credentialIn(node.getStateDescription()))) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasCredentialInView(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void clean(CharSequence text) {
        check(!credentialIn(text), "credential material reached a visible or diagnostic surface");
    }

    private static boolean credentialIn(CharSequence text) {
        return text != null && !text.toString().equals(redact(text.toString()));
    }

    private static String redact(String text) {
        if (text == null) return "";
        return text.replace(OPENAI_KEY, "[redacted]").replace(CLAUDE_KEY, "[redacted]")
                .replace(SECOND_CLAUDE_KEY, "[redacted]").replace(CLAUDE_FRAGMENT, "[redacted]")
                .replace(CLAUDE_FRAGMENT.substring(0, 10), "[redacted]");
    }

    private Map<String, byte[]> storedFiles() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        Path root = app.getDataDir().toPath();
        for (String directory : List.of("shared_prefs", "databases", "files")) {
            Path folder = root.resolve(directory);
            if (!Files.isDirectory(folder)) continue;
            try (Stream<Path> entries = Files.walk(folder)) {
                for (Path path : entries.filter(Files::isRegularFile).collect(java.util.stream.Collectors.toList())) {
                    files.put(root.relativize(path).toString(), Files.readAllBytes(path));
                }
            }
        }
        return files;
    }

    private static boolean equalFiles(Map<String, byte[]> a, Map<String, byte[]> b) {
        if (!a.keySet().equals(b.keySet())) return false;
        for (String path : a.keySet()) if (!Arrays.equals(a.get(path), b.get(path))) return false;
        return true;
    }

    private SharedPreferences prefs() {
        return app.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);
    }

    private SharedPreferences revocations() {
        return app.getSharedPreferences("coach_revoked", Context.MODE_PRIVATE);
    }

    private JSONObject active() throws Exception {
        return new JSONObject(prefs().getString("active", null));
    }

    private JSONObject activeUnchecked() {
        try {
            return active();
        } catch (Exception invalid) {
            return new JSONObject();
        }
    }

    private void save(CoachModels.Vendor vendor, String model, String effort, String key) throws Exception {
        CoachSettings.save(app, vendor, model, effort, LEVELS, vendor == CLAUDE, key);
    }

    private static void sameSeal(JSONObject a, JSONObject b) throws Exception {
        for (String field : List.of("key", "iv", "consented", "generation", "version", "vendor")) {
            Object original = a.get(field);
            Object stored = b.get(field);
            check(original.getClass() == stored.getClass() && original.equals(stored)
                    && Arrays.equals(original.toString().getBytes(StandardCharsets.UTF_8),
                                    stored.toString().getBytes(StandardCharsets.UTF_8)), "stored fields changed");
        }
        for (String field : List.of("key", "iv")) {
            check(Arrays.equals(android.util.Base64.decode(a.getString(field), android.util.Base64.NO_WRAP),
                    android.util.Base64.decode(b.getString(field), android.util.Base64.NO_WRAP)), "seal bytes changed");
        }
    }

    private <T extends Activity> T launch(Class<T> type) throws Exception {
        Intent intent = new Intent(app, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (type == DailyCoachActivity.class) intent.putExtra("exercise", EXERCISE);
        T activity = type.cast(startActivitySync(intent));
        activities.add(activity);
        awaitUi(activity::hasWindowFocus, "first window focus");
        return activity;
    }

    private CoachModelSettingsActivity editor(SettingsActivity host) throws Exception {
        CoachModelSettingsActivity result = open(host, R.id.settings_model_inference, CoachModelSettingsActivity.class);
        awaitUi(() -> tag(result, "model_vendor_OPENAI") != null || tag(result, "model_vendor_ANTHROPIC") != null,
                "model options loaded");
        return result;
    }

    private SettingsActivity settingsOver(Activity caller) throws Exception {
        ActivityMonitor monitor = addMonitor(SettingsActivity.class.getName(), null, false);
        try {
            runOnMainSync(() -> caller.startActivity(new Intent(caller, SettingsActivity.class)));
            Activity screen = waitForMonitorWithTimeout(monitor, 8000);
            check(screen instanceof SettingsActivity, "open Settings over workout");
            activities.add(screen);
            awaitUi(screen::hasWindowFocus, "Settings over workout focus");
            return (SettingsActivity) screen;
        } finally {
            removeMonitor(monitor);
        }
    }

    private View buttonNamed(View view, String label) {
        if (view instanceof android.widget.Button button && label.contentEquals(button.getText())) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = buttonNamed(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private <T extends Activity> T open(Activity parent, int action, Class<T> type) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            tap(parent, action);
            Activity screen = waitForMonitorWithTimeout(monitor, 8000);
            check(type.isInstance(screen), "navigation did not launch the expected activity");
            T activity = type.cast(screen);
            activities.add(activity);
            awaitUi(activity::hasWindowFocus, "new window focus");
            return activity;
        } finally {
            removeMonitor(monitor);
        }
    }

    private CoachModelSettingsActivity recreate(CoachModelSettingsActivity original) throws Exception {
        CompletableFuture<CoachModelSettingsActivity> next = new CompletableFuture<>();
        Application application = original.getApplication();
        Application.ActivityLifecycleCallbacks observe = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) {
                if (activity != original && activity instanceof CoachModelSettingsActivity created) next.complete(created);
            }
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        };
        application.registerActivityLifecycleCallbacks(observe);
        try {
            runOnMainSync(original::recreate);
            CoachModelSettingsActivity recreated = next.get(8, TimeUnit.SECONDS);
            activities.add(recreated);
            awaitUi(recreated::hasWindowFocus, "recreated window focus");
            return recreated;
        } finally {
            application.unregisterActivityLifecycleCallbacks(observe);
        }
    }

    private void back(Activity target) throws Exception {
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        awaitUi(target::hasWindowFocus, "system Back returned to the expected screen");
    }

    private void openModelDialog(Activity editor) throws Exception {
        windowAutomation(); // Receive window events before the picker takes focus.
        tap(editor, R.id.model_switch_choose);
        awaitUi(() -> !editor.hasWindowFocus(), "model picker did not take window focus");
    }

    private void pickModel(Activity editor, String model) throws Exception {
        openModelDialog(editor);
        String picker = targetState;
        long stop = SystemClock.uptimeMillis() + UI_TIMEOUT;
        do {
            AccessibilityNodeInfo root = activeWindow();
            if (root != null) {
                AccessibilityNodeInfo list = findNode(root,
                        node -> "android.widget.ListView".contentEquals(node.getClassName()));
                String target = "target=model picker row " + model;
                targetState = target + " screen=unavailable scroll=unavailable opener={" + picker + "}";
                if (list != null) {
                    Rect viewport = new Rect();
                    list.getBoundsInScreen(viewport);
                    String scroll = " scroll={viewport=" + viewport + " scrollable=" + list.isScrollable()
                            + " actions=" + list.getActions() + "} opener={" + picker + "}";
                    AccessibilityNodeInfo row = findNode(list,
                            node -> node.getText() != null && model.contentEquals(node.getText()));
                    if (row == null) {
                        targetState = target + " screen=unavailable" + scroll;
                    } else {
                        Rect bounds = new Rect();
                        row.getBoundsInScreen(bounds);
                        targetState = target + " screen=" + bounds + " visible=" + row.isVisibleToUser()
                                + " enabled=" + row.isEnabled() + scroll;
                        if (row.isVisibleToUser() && row.isEnabled() && !bounds.isEmpty() && viewport.contains(bounds)) {
                            tapScreen(bounds);
                            awaitUi(editor::hasWindowFocus, "model picker did not close after the row tap");
                            return;
                        }
                    }
                }
            }
            SystemClock.sleep(25);
        } while (SystemClock.uptimeMillis() < stop);
        throw new AssertionError("exact model picker row never became visible and enabled");
    }

    private static AccessibilityNodeInfo findNode(AccessibilityNodeInfo root, Predicate<AccessibilityNodeInfo> match) {
        if (match.test(root)) return root;
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo child = root.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findNode(child, match);
            if (found != null) return found;
        }
        return null;
    }

    private UiAutomation windowAutomation() {
        if (automation == null) {
            automation = getUiAutomation();
            AccessibilityServiceInfo service = automation.getServiceInfo();
            service.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(service);
        }
        return automation;
    }

    private AccessibilityNodeInfo activeWindow() {
        UiAutomation window = windowAutomation();
        for (AccessibilityWindowInfo candidate : window.getWindows()) {
            if (candidate.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && candidate.isFocused()) {
                AccessibilityNodeInfo root = candidate.getRoot();
                if (root != null) return root;
            }
        }
        return window.getRootInActiveWindow();
    }

    private void text(Activity activity, int id, String expected) throws Exception {
        awaitView(() -> activity.findViewById(id), activity.getResources().getResourceEntryName(id),
                view -> view instanceof TextView text && expected.contentEquals(text.getText()), "expected window text");
    }

    private boolean enabled(Activity activity, int id) throws Exception {
        return ui(() -> {
            View action = activity.findViewById(id);
            return action != null && action.isEnabled();
        });
    }

    private View tag(Activity activity, String name) {
        return activity.getWindow().getDecorView().findViewWithTag(name);
    }

    private View awaitTag(Activity activity, String name) throws Exception {
        return awaitView(() -> tag(activity, name), name, view -> view != null && view.isShown(),
                "expected tagged view");
    }

    private View awaitView(Callable<View> find, String name, Predicate<View> ready, String detail)
            throws Exception {
        long stop = SystemClock.uptimeMillis() + UI_TIMEOUT;
        do {
            View found = ui(() -> {
                View view = find.call();
                return ready.test(view) ? view : null;
            });
            if (found != null) {
                targetState = ui(() -> targetSnapshot(found).toString());
                return found;
            }
            SystemClock.sleep(25);
        } while (SystemClock.uptimeMillis() < stop);
        targetState = ui(() -> {
            View view = find.call();
            return view == null ? missingTarget(name) : targetSnapshot(view).toString();
        });
        throw new AssertionError(detail);
    }

    private void tap(View view) throws Exception {
        tap(view, "unnamed view");
    }

    private void tap(Activity activity, int id) throws Exception {
        tap(ui(() -> activity.findViewById(id)), activity.getResources().getResourceEntryName(id));
    }

    private void tapTag(Activity activity, String name) throws Exception {
        tap(ui(() -> tag(activity, name)), name);
    }

    private void tap(View view, String name) throws Exception {
        Rect coordinates = expose(view, name);
        Target target = ui(() -> targetSnapshot(view));
        targetState = target.toString();
        check(target.enabled() && target.focused(), "tap target disabled or its window lacks focus");
        check(target.fullyVisible() && target.bounds().equals(coordinates), "tap target moved after exposure");
        tapScreen(coordinates);
    }

    private void tapScreen(Rect coordinates) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent pointer = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                    coordinates.centerX(), coordinates.centerY(), 0);
            try {
                sendPointerSync(pointer);
            } finally {
                pointer.recycle();
            }
        }
        waitForIdleSync();
    }

    private Rect expose(View view) throws Exception {
        return expose(view, "unnamed view");
    }

    private Rect expose(View view, String name) throws Exception {
        targetState = missingTarget(name);
        check(view != null, "visible target absent");
        targetState = ui(() -> targetSnapshot(view).toString());
        awaitUi(() -> view.isAttachedToWindow() && view.isLaidOut() && !view.isLayoutRequested()
                && view.getWidth() > 0 && view.getHeight() > 0, "target layout not ready");
        runOnMainSync(() -> {
            view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
            scrollIntoViewport(view);
        });
        awaitFrame(view);
        Target target = ui(() -> targetSnapshot(view));
        targetState = target.toString();
        check(target.fullyVisible(), "target not fully visible after scrolling");
        return target.bounds();
    }

    private static void scrollIntoViewport(View view) {
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (!(parent instanceof ScrollView scroll)) continue;
            // ScrollView's rectangle request can stop inside the system-bar padding.
            Rect viewport = scrollViewport(scroll);
            Rect target = screenBounds(view);
            int lastVisibleTop = Math.max(viewport.top, viewport.bottom - target.height());
            int targetTop = Math.max(viewport.top, Math.min(target.top, lastVisibleTop));
            scroll.scrollBy(0, target.top - targetTop);
        }
    }

    private static Target targetSnapshot(View view) {
        Rect bounds = screenBounds(view);
        Rect visible = new Rect();
        Point offset = new Point();
        Rect window = new Rect();
        view.getWindowVisibleDisplayFrame(window);
        if (view.getGlobalVisibleRect(visible, offset)) {
            visible.offset(bounds.left - offset.x - view.getScrollX(), bounds.top - offset.y - view.getScrollY());
            if (!visible.intersect(window)) visible.setEmpty();
        } else {
            visible.setEmpty();
        }
        ArrayList<String> scrollers = new ArrayList<>();
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView scroll) {
                Rect viewport = scrollViewport(scroll);
                scrollers.add(viewName(scroll) + " position=" + scroll.getScrollY() + " viewport=" + viewport
                        + " up=" + scroll.canScrollVertically(-1) + " down=" + scroll.canScrollVertically(1));
                if (!visible.intersect(viewport)) visible.setEmpty();
            }
        }
        return new Target(viewName(view), bounds, visible, window, view.isShown(), view.isEnabled(),
                view.hasWindowFocus(), scrollers);
    }

    private record Target(String name, Rect bounds, Rect visible, Rect window, boolean shown,
                          boolean enabled, boolean focused, List<String> scrollers) {
        boolean fullyVisible() {
            return shown && !bounds.isEmpty() && bounds.equals(visible);
        }

        @Override public String toString() {
            return "target=" + name + " screen=" + bounds + " visible=" + visible + " window=" + window
                    + " shown=" + shown + " enabled=" + enabled + " focused=" + focused + " scroll=" + scrollers;
        }
    }

    private static String missingTarget(String name) {
        return "target=" + name + " screen=unavailable scroll=unavailable";
    }

    private static Rect scrollViewport(ScrollView scroll) {
        Rect viewport = screenBounds(scroll);
        if (scroll.getClipToPadding()) {
            viewport.left += scroll.getPaddingLeft();
            viewport.top += scroll.getPaddingTop();
            viewport.right -= scroll.getPaddingRight();
            viewport.bottom -= scroll.getPaddingBottom();
        }
        return viewport;
    }

    private static Rect screenBounds(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return new Rect(location[0], location[1], location[0] + view.getWidth(), location[1] + view.getHeight());
    }

    private static String viewName(View view) {
        String name = view.getClass().getSimpleName();
        if (view.getId() != View.NO_ID) {
            try {
                name += "#" + view.getResources().getResourceEntryName(view.getId());
            } catch (android.content.res.Resources.NotFoundException ignored) {
                name += "#" + view.getId();
            }
        }
        if (view.getTag() instanceof String tag) name += "[" + tag + "]";
        return name;
    }

    private void awaitFrame(View view) throws Exception {
        CountDownLatch frame = new CountDownLatch(1);
        runOnMainSync(() -> view.postOnAnimation(() -> view.postOnAnimation(frame::countDown)));
        check(frame.await(UI_TIMEOUT, TimeUnit.MILLISECONDS), "wait for target frame");
    }

    private void awaitUi(Callable<Boolean> condition, String detail) throws Exception {
        await(() -> ui(condition), detail);
    }

    private void await(Callable<Boolean> condition, String detail) throws Exception {
        long stop = SystemClock.uptimeMillis() + UI_TIMEOUT;
        do {
            if (condition.call()) return;
            SystemClock.sleep(25);
        } while (SystemClock.uptimeMillis() < stop);
        throw new AssertionError(detail);
    }

    private <T> T ui(Callable<T> operation) throws Exception {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return operation.call();
        CompletableFuture<T> value = new CompletableFuture<>();
        runOnMainSync(() -> {
            try {
                value.complete(operation.call());
            } catch (Throwable failure) {
                value.completeExceptionally(failure);
            }
        });
        try {
            return value.get(8, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException failure) {
            if (failure.getCause() instanceof AssertionError error) throw error;
            if (failure.getCause() instanceof Exception error) throw error;
            throw failure;
        }
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
