package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

public final class CoachCardFlowTest extends Instrumentation {
    private static final String BENCH = "벤치 프레스";
    private static final String OPENAI_KEY = "synthetic-openai-card-credential-34";
    private static final String ANTHROPIC_KEY = "synthetic-anthropic-card-credential-34";
    private static final String CLAUDE = "claude-synthetic-coach-card";
    private static final List<String> OPENAI_LEVELS = List.of("low", "medium", "high", "xhigh", "max");
    private static final List<String> ANTHROPIC_LEVELS = List.of("low", "high", "max");

    private Context context;
    private DashboardActivity home;
    private boolean large;
    private String theme;
    private String stage;
    private ZoneId zone;
    private LocalDate today;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        theme = arguments == null ? "light" : arguments.getString("theme", "light");
        large = arguments != null && "large".equals(arguments.getString("font"));
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int status = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        try {
            stage = "fixture, theme and font";
            context = getTargetContext();
            zone = ZoneId.systemDefault();
            today = LocalDate.now(zone);
            Configuration configuration = context.getResources().getConfiguration();
            int night = configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK;
            check("light".equals(theme) && night == Configuration.UI_MODE_NIGHT_NO
                    || "dark".equals(theme) && night == Configuration.UI_MODE_NIGHT_YES, "set device theme");
            check(Math.abs(configuration.fontScale - (large ? 2f : 1f)) < 0.01f, "set device font scale");
            AtomicInteger calls = new AtomicInteger();
            CoachHttp.connector = url -> {
                calls.incrementAndGet();
                return new FakeHttp.Exchange(url, ignored -> FakeHttp.Answer.status(503, "{}"), null);
            };

            verifyConnections();
            try (WorkoutStore store = new WorkoutStore(context)) {
                verifyLegacy(store);
                verifyWeight(store);
                verifyCardio(store);
            }
            stage = "read-only HTTP guarantee";
            check(calls.get() == 0, "dashboard or report made a provider request");
            status = Activity.RESULT_OK;
            report.putString("stream", "PASS coach card: five states, two providers and resume, "
                    + "no revoked key checks, HTTP calls or store writes, "
                    + "citation compatibility, weight/cardio evidence and clear, accessibility and screenshots.\n");
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + stage + "\n" + android.util.Log.getStackTraceString(failure));
        } finally {
            CoachHttp.connector = original;
            if (home != null) runOnMainSync(home::finish);
        }
        finish(status, report);
    }

    private void verifyConnections() throws Exception {
        stage = "fresh dashboard and file digests";
        Map<String, String> before = storage();
        check(before.isEmpty(), "clear app data before running");
        home = (DashboardActivity) startActivitySync(new Intent(context, DashboardActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        awaitDashboard(null, null);
        awaitText(home, "coach_card_status", "아직 연결하지 않았어요. 운동은 바로 기록할 수 있어요.");
        awaitText(home, "coach_card_settings", "AI 코칭 연결");
        check(before.equals(storage()), "dashboard created a data file");

        stage = "settings return and OpenAI";
        CoachSettingsActivity settings = open(home, awaitTag(home, "coach_card_settings"), CoachSettingsActivity.class);
        CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", "medium", OPENAI_LEVELS, false, OPENAI_KEY);
        Map<String, String> connectedFiles = storage();
        returnToDashboard(settings);
        awaitText(home, "coach_card_provider", "OpenAI");
        awaitText(home, "coach_card_model", "gpt-6.2-sol");
        awaitText(home, "coach_card_effort", "추론 수준 medium");
        awaitText(home, "coach_card_history", "아직 코칭 기록이 없어요");
        verifyMeter(OPENAI_LEVELS, 2);
        check(connectedFiles.equals(storage()), "connected dashboard created or changed data");

        stage = "Anthropic default, supported levels, revoked and unreadable states";
        settings = open(home, awaitTag(home, "coach_card_settings"), CoachSettingsActivity.class);
        CoachSettings.save(context, CoachModels.Vendor.ANTHROPIC, CLAUDE, null, ANTHROPIC_LEVELS, true, ANTHROPIC_KEY);
        returnToDashboard(settings);
        awaitText(home, "coach_card_provider", "Anthropic Claude");
        awaitText(home, "coach_card_model", "저장된 모델");
        awaitText(home, "coach_card_effort", "추론 수준 기본값");
        check(ui(() -> tag(home, "coach_card_meter") == null), "default effort has meter cells");
        CoachSettings.save(context, CoachModels.Vendor.ANTHROPIC, CLAUDE, "max", ANTHROPIC_LEVELS, true, ANTHROPIC_KEY);
        refresh();
        awaitText(home, "coach_card_effort", "추론 수준 max");
        verifyMeter(ANTHROPIC_LEVELS, 3);
        SharedPreferences prefs = context.getSharedPreferences("coach_connection", Context.MODE_PRIVATE);
        String consented = prefs.getString("active", null);
        CoachSettings.revoke(context);
        refresh();
        awaitText(home, "coach_card_status", "전송 동의를 철회했어요.");
        awaitText(home, "coach_card_model", "저장된 모델");
        awaitText(home, "coach_card_settings", "AI 코칭 연결");

        stage = "cold revocation from stored consent";
        String revoked = prefs.getString("active", null);
        check(!new JSONObject(revoked).getBoolean("consented"), "revoked fixture kept consent");
        verifyColdRevocation();

        stage = "cold revocation from tombstone alone";
        check(prefs.edit().putString("active", consented).commit(), "restore consented snapshot for tombstone fixture");
        try {
            verifyColdRevocation();
        } finally {
            check(prefs.edit().putString("active", revoked).commit(), "restore revoked snapshot");
        }

        stage = "cold key readability with consent";
        CoachSettings.save(context, CoachModels.Vendor.OPENAI, "gpt-6.2-sol", "medium", OPENAI_LEVELS, false, OPENAI_KEY);
        String active = prefs.getString("active", null);
        String unreadable = new JSONObject(active).put("iv", "AAAA").toString();
        check(prefs.edit().putString("active", unreadable).commit(), "damage synthetic key fixture");
        CoachSettings.reload();
        refresh();
        awaitText(home, "coach_card_status", "키를 불러오지 못했어요. AI 코칭 연결에서 확인해 주세요.");
        awaitText(home, "coach_card_settings", "AI 코칭 연결");
        check(prefs.edit().putString("active", active).commit(), "restore synthetic key fixture");
        CoachSettings.reload();
        AtomicInteger keyChecks = new AtomicInteger();
        CoachSettings.CardConnection connected = CoachSettings.cardConnection(context, keyChecks::incrementAndGet);
        check(connected.status() == CoachSettings.CardStatus.CONNECTED && keyChecks.get() == 1,
                "cold consented connection did not check key readability");
        refresh();
        awaitText(home, "coach_card_status", "연결됨");

        stage = "preference backup read without recovery";
        Path directory = context.getDataDir().toPath().resolve("shared_prefs");
        Path backup = directory.resolve("coach_connection.xml.bak");
        Files.copy(directory.resolve("coach_connection.xml"), backup);
        try {
            Map<String, String> backupFiles = storage();
            CoachSettings.reload();
            refresh();
            awaitText(home, "coach_card_status", "연결됨");
            check(backupFiles.equals(storage()), "dashboard recovered or rewrote a preferences backup");
        } finally {
            Files.deleteIfExists(backup);
        }
    }

    private void verifyColdRevocation() throws Exception {
        CoachSettings.reload();
        AtomicInteger keyChecks = new AtomicInteger();
        CoachSettings.CardConnection revoked = CoachSettings.cardConnection(context, keyChecks::incrementAndGet);
        check(keyChecks.get() == 0, "cold revoked connection attempted a key check");
        check(revoked.status() == CoachSettings.CardStatus.REVOKED
                && revoked.vendor() == CoachModels.Vendor.ANTHROPIC && "저장된 모델".equals(revoked.model()),
                "cold revoked connection lost saved metadata");
        refresh();
        awaitText(home, "coach_card_status", "전송 동의를 철회했어요.");
        awaitText(home, "coach_card_provider", "Anthropic Claude");
        awaitText(home, "coach_card_model", "저장된 모델");
        awaitText(home, "coach_card_settings", "AI 코칭 연결");
    }

    private void verifyLegacy(WorkoutStore store) throws Exception {
        stage = "legacy rows before and after the citation schema";
        SQLiteDatabase db = store.getWritableDatabase();
        LocalDate day = today.minusDays(1);
        String sentence = "이전에 저장한 합성 인용";
        db.execSQL("INSERT INTO daily_goal(day,kind,exercise,reps,sets,minutes,feedback,citations) "
                + "VALUES(?,'cardio','',0,0,20,'이전 코칭',?)", new Object[]{day.toString(),
                new org.json.JSONArray().put(sentence).toString()});
        try {
            for (int version = 1; version <= 3; version++) {
                db.setVersion(version);
                check(CoachCardData.read(context, today, zone).latest() == null, "pre-coaching schema returned history");
            }
            db.setVersion(4);
            CoachCardData.Coaching oldCoaching = CoachCardData.read(context, today, zone).latest();
            check(oldCoaching != null && !oldCoaching.hasRefs() && oldCoaching.date().equals(day), "v4 coach history");
        } finally {
            db.setVersion(6);
        }

        DefaultCoach.State saved = new DailyGoals(store).saved(null, day);
        check(saved.citations().equals(List.of(sentence)), "legacy citation display text");
        verifyDefaultCoachText(saved);
        refresh();
        awaitText(home, "coach_card_evidence_status", "코칭에 참고한 기록을 찾을 수 없어요.");
        check(ui(() -> tag(home, "coach_card_evidence") == null), "legacy coaching shows an evidence button");
    }

    private void verifyWeight(WorkoutStore store) throws Exception {
        stage = "weight saveFirst compatibility, exact evidence and clear";
        LocalDate cited = ExerciseRecordsData.mondayOf(today).minusWeeks(9).plusDays(1);
        store.configure(BENCH, BigDecimal.valueOf(55), 8);
        SQLiteDatabase db = store.getWritableDatabase();
        addSet(db, 11, cited);
        addSet(db, 12, cited.plusDays(1));
        addSet(db, 13, cited);
        DailyGoals goals = new DailyGoals(store);
        DailyCoach.Request request = goals.request(BENCH, "합성 요청", "growth", today, zone);
        List<String> refs = List.of("set:11", "set:13", "set:11");
        DailyCoach.Target target = new DailyCoach.Target(BigDecimal.valueOf(60), 8, 2, 0);
        check(goals.saveFirst(request, new DailyCoach.Response(request.id(), "웨이트 코칭", refs, target)), "weight saveFirst");
        DefaultCoach.State saved = goals.saved(BENCH, today);
        check(saved.target().equals(target) && saved.citations().size() == 2
                && saved.citations().get(0).equals(saved.citations().get(1)), "same-looking citations retained in order");
        verifyDefaultCoachText(saved);
        db.execSQL("DELETE FROM actual WHERE id=13");
        store.close();
        Map<String, String> before = storage();

        refresh();
        awaitText(home, "coach_card_latest", "최근 코칭 " + ExerciseRecordsDates.format(today, today) + " · " + BENCH);
        awaitText(home, "coach_card_evidence", "근거 기록 1건");
        verifyAccessibleSummary(1);
        verifyCardLayout();
        capture(home, awaitView(home, R.id.home_coach_slot), "dashboard");

        ExerciseRecordsActivity report = open(home, awaitTag(home, "coach_card_evidence"), ExerciseRecordsActivity.class);
        awaitText(report, "records_report", BENCH);
        check(Arrays.equals(report.getIntent().getLongArrayExtra("citations"), new long[]{11}), "wrong surviving set ID");
        awaitTag(report, "records_evidence_banner");
        check(ui(() -> tag(report, "records_period_TWELVE").isSelected()), "first evidence period didn't include old set");
        check(ui(() -> taggedCount(report, "records_evidence_session") == 1), "wrong session highlight count");
        capture(report, awaitTag(report, "records_plot_surface"), "weight");
        tap(awaitTag(report, "records_clear"));
        awaitMissing(report, "records_evidence_banner");
        check(ui(() -> text(tag(report, "records_report")).equals(BENCH)
                && tag(report, "records_period_TWELVE").isSelected()
                && taggedCount(report, "records_evidence_session") == 0), "weight clear changed period or exercise");
        returnToDashboard(report);

        stage = "ordinary weight entry";
        ExerciseRecordsActivity normal = open(home, awaitView(home, R.id.home_exercise_reports_slot), ExerciseRecordsActivity.class);
        tap(awaitTag(normal, "records_exercise"));
        awaitText(normal, "records_report", BENCH);
        check(ui(() -> tag(normal, "records_evidence_banner") == null
                && taggedCount(normal, "records_evidence_session") == 0), "ordinary entry inherited weight evidence");
        returnToDashboard(normal);
        check(before.equals(storage()), "read-only weight route changed storage");
    }

    private void verifyCardio(WorkoutStore store) throws Exception {
        stage = "cardio citations, day total exclusion, same-day bars and historical weeks";
        LocalDate past = ExerciseRecordsData.mondayOf(today).minusWeeks(1).plusDays(2);
        SQLiteDatabase db = store.getWritableDatabase();
        addCardio(db, 11, past, 15);
        addCardio(db, 22, past, 13);
        addCardio(db, 23, past.plusDays(1), 20);
        addCardio(db, 24, today, 25);
        addCardio(db, 25, today, 25);
        DailyGoals goals = new DailyGoals(store);
        DailyCoach.Request request = goals.request(null, "합성 요청", "growth", today, zone);
        List<String> refs = List.of("cardio:11", "cardio:22", "cardio:24", "cardio:25", DailyGoals.totalRef(null, today));
        List<String> expected = new ArrayList<>();
        for (DailyCoach.Evidence item : request.evidence()) {
            if (refs.contains(item.ref())) expected.add(item.text());
        }
        check(goals.saveFirst(request, new DailyCoach.Response(request.id(), "유산소 코칭", refs,
                new DailyCoach.Target(null, 0, 0, 30))), "cardio saveFirst");
        DefaultCoach.State saved = goals.saved(null, today);
        check(saved.citations().equals(expected), "new citation display text or ordering");
        verifyDefaultCoachText(saved);
        db.execSQL("DELETE FROM workout_session WHERE id=25");
        store.close();

        Map<String, String> before = storage();
        refresh();
        awaitText(home, "coach_card_latest", "최근 코칭 " + ExerciseRecordsDates.format(today, today) + " · 유산소");
        awaitText(home, "coach_card_evidence", "근거 기록 3건");
        verifyAccessibleSummary(3);

        ExerciseRecordsActivity report = open(home, awaitTag(home, "coach_card_evidence"), ExerciseRecordsActivity.class);
        check(Arrays.equals(report.getIntent().getLongArrayExtra("citations"), new long[]{11, 22, 24}),
                "wrong surviving cardio IDs");
        awaitTag(report, "records_cardio_chart");
        List<String> periods = ui(() -> taggedTexts(report, "records_cardio_period"));
        check(periods.size() == 2, "cited weeks missing");
        List<View> highlights = verifyCardioHighlights(report, past);
        capture(report, highlights.get(0), "cardio");
        expose(highlights.get(1));

        stage = "cardio recreation and clear";
        ExerciseRecordsActivity resumed = recreate(report);
        awaitTag(resumed, "records_cardio_chart");
        for (View bar : verifyCardioHighlights(resumed, past)) expose(bar);
        tap(awaitTag(resumed, "records_clear"));
        awaitMissing(resumed, "records_evidence_banner");
        check(ui(() -> taggedCount(resumed, "records_cardio_evidence_bar") == 0
                && periods.equals(taggedTexts(resumed, "records_cardio_period"))
                && tag(resumed, "records_cardio").isSelected()), "cardio clear changed category or periods");
        returnToDashboard(resumed);
        check(before.equals(storage()), "read-only cardio route changed storage");

        stage = "zero remaining references";
        SQLiteDatabase writer = store.getWritableDatabase();
        writer.execSQL("DELETE FROM workout_session WHERE id IN (11,22,24)");
        store.close();
        refresh();
        awaitText(home, "coach_card_evidence_status", "근거 기록 0건");
        check(ui(() -> tag(home, "coach_card_evidence") == null), "zero remaining records still show a button");

        stage = "ordinary cardio entry";
        ExerciseRecordsActivity normal = open(home, awaitView(home, R.id.home_exercise_reports_slot), ExerciseRecordsActivity.class);
        tap(awaitTag(normal, "records_cardio"));
        awaitTag(normal, "records_cardio_chart");
        check(ui(() -> taggedCount(normal, "records_cardio_evidence_bar") == 0
                && taggedCount(normal, "records_cardio_period") == 0
                && tag(normal, "records_evidence_banner") == null), "ordinary entry inherited cardio evidence");
        returnToDashboard(normal);
    }

    private List<View> verifyCardioHighlights(ExerciseRecordsActivity report, LocalDate past) throws Exception {
        return ui(() -> {
            List<View> charts = tagged(report, "records_cardio_chart");
            check(charts.size() == 2, "wrong number of cited weeks");
            List<View> bars = tagged(report, "records_cardio_evidence_bar");
            check(bars.size() == 2, "one highlight per cited date");
            String recent = ((TargetBarChart) charts.get(0)).summary().toString();
            String historical = ((TargetBarChart) charts.get(1)).summary().toString();
            check(recent.contains(ExerciseRecordsDates.format(today, today) + " · 근거 기록"), "current cited date missing");
            check(historical.contains(ExerciseRecordsDates.format(past, today) + " · 근거 기록"), "historical date missing");
            check(!historical.contains(ExerciseRecordsDates.format(past.plusDays(1), today) + " · 근거 기록"),
                    "uncited date highlighted");
            return bars;
        });
    }

    private void verifyDefaultCoachText(DefaultCoach.State saved) throws Exception {
        ui(() -> {
            DefaultCoachView view = new DefaultCoachView(home, saved.target().kg() == null);
            view.show(saved);
            String expected = saved.feedback() + "\n" + home.getString(R.string.daily_coach_citations)
                    + "\n" + String.join("\n", saved.citations().stream().map(s -> FeedbackText.evidence(s, zone))
                            .collect(java.util.stream.Collectors.toList()));
            check(text(view.findViewWithTag("default_feedback")).equals(expected), "coaching sentence rendering changed");
            return null;
        });
    }

    private void addSet(SQLiteDatabase db, long id, LocalDate day) {
        db.execSQL("INSERT INTO actual(id,exercise,weight,reps,partial,recorded_at) VALUES(?,?,'55',8,0,?)",
                new Object[]{id, BENCH, atNoon(day)});
    }

    private void addCardio(SQLiteDatabase db, long id, LocalDate day, int minutes) {
        db.execSQL("INSERT INTO workout_session(id,kind,request_key,ended_at,cardio_minutes) VALUES(?,'cardio',?,?,?)",
                new Object[]{id, "coach-card-" + id, atNoon(day), minutes});
    }

    private long atNoon(LocalDate day) {
        return day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
    }

    private void verifyMeter(List<String> levels, int filled) throws Exception {
        ui(() -> {
            ViewGroup meter = (ViewGroup) tag(home, "coach_card_meter");
            check(meter != null && meter.getChildCount() == levels.size(), "wrong supported level count");
            for (int i = 0; i < levels.size(); i++) {
                View cell = meter.getChildAt(i);
                check(("coach_card_level_" + levels.get(i)).equals(cell.getTag())
                        && cell.isSelected() == (i < filled), "wrong meter position " + i);
            }
            return null;
        });
    }

    private void verifyAccessibleSummary(int expectedEvidenceCount) throws Exception {
        ui(() -> {
            View summary = tag(home, "coach_card_summary");
            AccessibilityNodeInfo node = summary.createAccessibilityNodeInfo();
            String content = String.valueOf(node.getContentDescription());
            check(node.isScreenReaderFocusable() && content.startsWith(
                    "AI 코치 OpenAI gpt-6.2-sol, 추론 수준 medium, 연결됨, 최근 코칭 근거 "
                            + expectedEvidenceCount + "건, "),
                    "wrong card spoken order or evidence count (expected " + expectedEvidenceCount + ")");
            checkNoKeys(home.findViewById(R.id.home_coach_slot));
            return null;
        });
    }

    private void checkNoKeys(View view) {
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        String visible = view instanceof TextView ? text(view) : "";
        String all = visible + " " + node.getText() + " " + node.getContentDescription();
        check(!all.contains(OPENAI_KEY) && !all.contains(ANTHROPIC_KEY)
                && !all.contains("card-credential") && !all.contains("credential-34"), "credential in view or accessibility");
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) checkNoKeys(group.getChildAt(i));
        }
    }

    private void verifyCardLayout() throws Exception {
        View card = awaitView(home, R.id.home_coach_slot);
        expose(card);
        ui(() -> {
            for (String tag : List.of("coach_card_title", "coach_card_provider", "coach_card_model", "coach_card_effort",
                    "coach_card_status", "coach_card_latest", "coach_card_evidence", "coach_card_settings")) {
                verifyLineLayout((TextView) tag(home, tag));
            }
            View evidence = tag(home, "coach_card_evidence"), settings = tag(home, "coach_card_settings");
            Rect first = bounds(evidence), second = bounds(settings);
            float density = home.getResources().getDisplayMetrics().density;
            check(first.height() >= 48 * density && first.width() >= 48 * density
                    && second.height() >= 48 * density && second.width() >= 48 * density
                    && !Rect.intersects(first, second), "overlapping or undersized card action");
            return null;
        });
    }

    private static void verifyLineLayout(TextView view) {
        check(view.getLayout() != null && view.getLineCount() > 0, "text has no lines");
        for (int line = 0; line < view.getLineCount(); line++) {
            check(view.getLayout().getEllipsisCount(line) == 0, "ellipsized text at " + view.getTag());
        }
        int end = view.getLayout().getLineEnd(view.getLineCount() - 1);
        check(end == view.length() && view.getText().charAt(end - 1) == view.getLayout().getText().charAt(end - 1),
                "missing final character at " + view.getTag());
        bounds(view);
    }

    private void refresh() throws Exception {
        awaitDashboardReload(home::refresh);
    }

    private void awaitDashboardReload(Runnable reload) throws Exception {
        View previous = ui(() -> tag(home, "coach_card_summary"));
        View previousReports = ui(() -> home.findViewById(R.id.home_exercise_reports_slot));
        runOnMainSync(reload);
        awaitDashboard(previous, previousReports);
    }

    private void awaitDashboard(View previousSummary, View previousReports) throws Exception {
        // The balance card is published last and replaces the reports button on each refresh.
        await(() -> {
            View summary = tag(home, "coach_card_summary");
            View reports = home.findViewById(R.id.home_exercise_reports_slot);
            return summary != null && summary != previousSummary && reports != null
                    && reports != previousReports && layoutReady(reports);
        }, "dashboard cards published and laid out");
    }

    private void awaitText(Activity page, String id, String expected) throws Exception {
        await(() -> tag(page, id) instanceof TextView label && text(label).equals(expected), id + " = " + expected);
    }

    private View awaitTag(Activity page, String id) throws Exception {
        await(() -> tag(page, id) != null, id);
        return ui(() -> tag(page, id));
    }

    private void awaitMissing(Activity page, String id) throws Exception {
        await(() -> tag(page, id) == null, "absence of " + id);
    }

    private View awaitView(Activity page, int id) throws Exception {
        await(() -> page.findViewById(id) != null && page.findViewById(id).getHeight() > 0, "view " + id);
        return ui(() -> page.findViewById(id));
    }

    private static View tag(Activity page, String id) {
        return page.getWindow().getDecorView().findViewWithTag(id);
    }

    private static String text(View view) {
        return ((TextView) view).getText().toString();
    }

    private static List<View> tagged(Activity page, String id) {
        List<View> result = new ArrayList<>();
        collect(page.getWindow().getDecorView(), id, result);
        return result;
    }

    private static int taggedCount(Activity page, String id) { return tagged(page, id).size(); }

    private static List<String> taggedTexts(Activity page, String id) {
        List<String> texts = new ArrayList<>();
        for (View view : tagged(page, id)) texts.add(text(view));
        return texts;
    }

    private static void collect(View view, String id, List<View> result) {
        if (id.equals(view.getTag())) result.add(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), id, result);
        }
    }

    private <T extends Activity> T open(Activity origin, View action, Class<T> type) throws Exception {
        check(ui(action::isAttachedToWindow), "detached action in " + origin.getClass().getSimpleName());
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            tap(action);
            T opened = type.cast(waitForMonitorWithTimeout(monitor, 5000));
            check(opened != null, "did not open " + type.getSimpleName());
            await(() -> opened.getWindow().getDecorView().hasWindowFocus(), "focused " + type.getSimpleName());
            return opened;
        } finally {
            removeMonitor(monitor);
        }
    }

    private ExerciseRecordsActivity recreate(ExerciseRecordsActivity page) throws Exception {
        CompletableFuture<ExerciseRecordsActivity> recreated = new CompletableFuture<>();
        android.app.Application application = page.getApplication();
        android.app.Application.ActivityLifecycleCallbacks callbacks = new android.app.Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) {
                if (activity != page && activity instanceof ExerciseRecordsActivity view) recreated.complete(view);
            }
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        };
        application.registerActivityLifecycleCallbacks(callbacks);
        try {
            runOnMainSync(page::recreate);
            return recreated.get(10, TimeUnit.SECONDS);
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks);
        }
    }

    private void returnToDashboard(Activity page) throws Exception {
        awaitDashboardReload(page::finish);
    }

    private static boolean layoutReady(View view) {
        return view.isAttachedToWindow() && view.hasWindowFocus() && view.isShown() && view.isLaidOut()
                && view.getWidth() > 0 && view.getHeight() > 0
                && !view.isLayoutRequested() && !view.getRootView().isLayoutRequested();
    }

    private Rect expose(View view) throws Exception {
        CompletableFuture<Void> frame = new CompletableFuture<>();
        await(() -> {
            if (!layoutReady(view)) return false;
            scrollIntoViewport(view);
            View root = view.getRootView();
            if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated()) {
                root.getViewTreeObserver().registerFrameCommitCallback(() -> frame.complete(null));
            } else {
                root.postOnAnimation(() -> root.postOnAnimation(() -> frame.complete(null)));
            }
            root.invalidate();
            return true;
        }, "layout ready for " + view);
        frame.get(10, TimeUnit.SECONDS);
        return ui(() -> bounds(view));
    }

    private static void scrollIntoViewport(View view) {
        int[] location = new int[2];
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (!(parent instanceof ScrollView scroll)) continue;
            // The rectangle request uses the full height, including the system-bar padding.
            scroll.getLocationOnScreen(location);
            int top = location[1] + scroll.getPaddingTop();
            int bottom = location[1] + scroll.getHeight() - scroll.getPaddingBottom();
            int lastVisibleTop = Math.max(top, bottom - view.getHeight());
            view.getLocationOnScreen(location);
            int targetTop = Math.max(top, Math.min(location[1], lastVisibleTop));
            scroll.scrollBy(0, location[1] - targetTop);
        }
    }

    private static Rect bounds(View view) {
        Rect visible = new Rect();
        check(view.getGlobalVisibleRect(visible) && visible.height() == view.getHeight()
                && visible.width() == view.getWidth(), "clipped view " + view.getTag());
        int[] screen = new int[2];
        view.getLocationOnScreen(screen);
        return new Rect(screen[0], screen[1], screen[0] + view.getWidth(), screen[1] + view.getHeight());
    }

    private void tap(View action) throws Exception {
        Rect bounds = expose(action);
        long time = SystemClock.uptimeMillis();
        event(time, MotionEvent.ACTION_DOWN, bounds);
        event(time, MotionEvent.ACTION_UP, bounds);
        waitForIdleSync();
    }

    private void event(long time, int type, Rect bounds) {
        MotionEvent event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), type, bounds.centerX(), bounds.centerY(), 0);
        try {
            sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private void capture(Activity page, View subject, String screen) throws Exception {
        expose(subject);
        View decor = page.getWindow().getDecorView();
        Bitmap image = ui(() -> Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888));
        try {
            CompletableFuture<Integer> copied = new CompletableFuture<>();
            PixelCopy.request(page.getWindow(), image, copied::complete, new Handler(Looper.getMainLooper()));
            check(copied.get(10, TimeUnit.SECONDS) == PixelCopy.SUCCESS, "screenshot capture " + screen);
            File folder = new File(context.getCacheDir(), "coach-card");
            check(folder.isDirectory() || folder.mkdir(), "screenshot directory");
            String name = "coach-card-" + theme + (large ? "-200-" : "-100-") + screen + ".png";
            try (FileOutputStream output = new FileOutputStream(new File(folder, name))) {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output), "write screenshot " + name);
            }
        } finally {
            image.recycle();
        }
    }

    private Map<String, String> storage() throws Exception {
        Map<String, String> files = new TreeMap<>();
        Path root = context.getDataDir().toPath();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (String name : List.of("databases", "shared_prefs")) {
            Path directory = root.resolve(name);
            if (!Files.exists(directory)) continue;
            try (Stream<Path> walk = Files.walk(directory)) {
                for (Path path : (Iterable<Path>) walk::iterator) {
                    files.put(root.relativize(path).toString(), Files.isDirectory(path) ? "directory"
                            : Arrays.toString(sha.digest(Files.readAllBytes(path))));
                }
            }
        }
        return files;
    }

    private void await(Callable<Boolean> ready, String reason) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 8000;
        do {
            if (ui(ready)) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("timed out waiting for " + reason);
    }

    private <T> T ui(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(operation);
        runOnMainSync(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
