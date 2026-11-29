package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.UUID;

/**
 * Opt-in live check against the real provider (billed to the saved key). It reads only the
 * connection the tester saved in the app's own settings screen, and sends only the synthetic
 * request below. It never opens workouts.db, takes no key argument and never prints the key.
 * Its result is a protocol result (request ID, citation, unit); whether the feedback is right is a
 * separate check the tester records per provider.
 * Run with: am instrument -w -e confirm live-synthetic -e kind cardio|weight org.adaptivefit.mobile.test/org.adaptivefit.mobile.CoachLiveSmokeTest
 */
public final class CoachLiveSmokeTest extends Instrumentation {
    private String confirm, kind;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        confirm = args == null ? null : args.getString("confirm");
        kind = args == null ? "cardio" : args.getString("kind", "cardio");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        StringBuilder report = new StringBuilder();
        try {
            if (!"live-synthetic".equals(confirm)) throw new AssertionError("opt-in argument confirm=live-synthetic missing");
            if (CoachHttp.connector != CoachHttp.HTTPS) {
                throw new AssertionError("a test connector is installed");
            }
            CoachSettings.reload();
            CoachLink.providers = CoachLink::provider;
            CoachSettings.Connection connection = CoachSettings.active(getTargetContext());
            if (connection == null || !connection.consented) {
                throw new AssertionError("save a consented connection in the app's AI 코칭 연결 screen first");
            }
            boolean cardio = !"weight".equals(kind);
            LocalDate today = LocalDate.of(2026, 11, 29);
            LocalDate yesterday = today.minusDays(1);
            String total = DailyGoals.totalRef(cardio ? null : "벤치 프레스", yesterday);
            DailyCoach.Request request = cardio
                    ? new DailyCoach.Request(UUID.randomUUID().toString(), null, "오늘 유산소 목표 시간을 제안해 주세요.",
                            CoachingStore.MAINTAIN, today, ZoneId.of("Asia/Seoul"), new DailyCoach.Target(null, 0, 0, 30),
                            null, Arrays.asList(new DailyCoach.Evidence(total, yesterday + " 유산소 실제 합계 20분"),
                                    new DailyCoach.Evidence("cardio:9001", yesterday + "T19:30:00+09:00 유산소 실제 20분")))
                    : new DailyCoach.Request(UUID.randomUUID().toString(), "벤치 프레스",
                            "오늘 벤치 프레스의 무게, 반복 횟수와 세트 수를 제안해 주세요.", CoachingStore.GROWTH, today,
                            ZoneId.of("Asia/Seoul"), new DailyCoach.Target(new BigDecimal("45"), 10, 4, 0), null,
                            Arrays.asList(new DailyCoach.Evidence(total,
                                            yesterday + " 벤치 프레스 실제 합계 3세트 · 전 구간 24회 · 구간 반복 0회"),
                                    new DailyCoach.Evidence("set:9001", yesterday + "T18:00:00+09:00 벤치 프레스 실제 40kg × 8회")));
            CoachLink.Link link = CoachLink.connect(getTargetContext());
            report.append("vendor=").append(connection.vendor).append(" model=").append(connection.model)
                    .append(" effort=").append(connection.effort == null ? "default" : connection.effort)
                    .append(" adaptive=").append(connection.adaptive).append(" kind=").append(cardio ? "cardio" : "weight")
                    .append(" sdk=").append(android.os.Build.VERSION.SDK_INT).append('\n');
            long started = android.os.SystemClock.elapsedRealtime();
            DailyCoach.Response response;
            try {
                response = CoachLink.sendSynthetic(getTargetContext(), link, request);
            } catch (DailyCoach.Failure failure) {
                report.append("result=FAILED ").append(failure.kind).append('\n');
                throw new AssertionError(report.toString());
            }
            report.append("elapsedMs=").append(android.os.SystemClock.elapsedRealtime() - started).append('\n');
            report.append("requestIdMatches=").append(request.id().equals(response.requestId()))
                    .append(" refs=").append(response.refs()).append('\n');
            report.append("citesYesterdayTotal=").append(response.refs().contains(total)).append('\n');
            DailyCoach.Target target = response.proposal();
            report.append("proposal=").append(target == null ? "none" : cardio ? target.minutes() + "분"
                    : target.kg().toPlainString() + "kg × " + target.reps() + "회 × " + target.sets() + "세트").append('\n');
            report.append("feedback=").append(response.feedback()).append('\n');
            if (target == null || !target.valid(cardio)) throw new AssertionError("no proposal in the right unit\n" + report);
            if (!response.refs().contains(total)) throw new AssertionError("yesterday's total not cited\n" + report);
            // A valid citation ID says nothing about whether the sentence is right. Numbers are a hint only.
            String plan = cardio ? "30" : "45", done = cardio ? "20" : "24";
            report.append("hint mentions plan ").append(plan).append('=').append(response.feedback().contains(plan))
                    .append(" actual ").append(done).append('=').append(response.feedback().contains(done))
                    .append(" (not a check)\n");
            report.append("semantic=UNVERIFIED: record whether the feedback treats ")
                    .append(cardio ? "30분 as yesterday's plan and 20분 as what was actually done"
                            : "45kg × 10회 × 4세트 as the plan and 3세트 · 24회 at 40kg as what was actually done")
                    .append(", for this provider, before calling it verified\n");
            result.putString("stream", "PROTOCOL OK (not a semantic pass) live synthetic coaching\n" + report);
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "PROTOCOL FAIL live synthetic coaching\n" + failure.getMessage());
        }
        finish(status, result);
    }
}
