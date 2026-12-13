package org.adaptivefit.mobile;

import static org.junit.Assert.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.BeforeClass;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public class FeedbackContractTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2025, 1, 1);
    private static final FeedbackRepository.Range RANGE = FeedbackRepository.Range.of(DAY, FeedbackRepository.Unit.WEEK, SEOUL);
    private static final List<LocalFeedbackModel.Example> EXAMPLES = new ArrayList<>();
    private static FeedbackText text;
    private static final FeedbackRepository.Measurements NONE = new FeedbackRepository.Measurements(null, null, null, null);

    @Test public void cardioProtectsPartialAndInvalidInputWithoutNormalizingIt() {
        assertTrue(WorkoutStore.CardioDraft.mayReplace(null, null, false));
        assertFalse(WorkoutStore.CardioDraft.mayReplace(null, null, true));
        WorkoutStore.CardioDraft empty = new WorkoutStore.CardioDraft("a", "", null, null);
        assertFalse(empty.protectedInput());
        assertFalse(WorkoutStore.CardioDraft.mayReplace(empty, empty, false));
        assertFalse(WorkoutStore.CardioDraft.mayReplace(empty, null, false));
        assertTrue(new WorkoutStore.CardioDraft("a", "", 1L, null).protectedInput());
        for (String raw : Arrays.asList("25", "0", "013", " ", "2147483648")) {
            WorkoutStore.CardioDraft draft = new WorkoutStore.CardioDraft("a", raw, null, null);
            assertTrue(draft.protectedInput());
            assertFalse(WorkoutStore.CardioDraft.mayReplace(draft, draft, false));
            assertTrue(WorkoutStore.CardioDraft.mayReplace(draft, draft, true));
        }
    }

    @Test public void cardioConsentIsBoundToTheExactUnfinishedRow() {
        WorkoutStore.CardioDraft confirmed = new WorkoutStore.CardioDraft("a", "013", 1L, null);
        WorkoutStore.CardioDraft completed = new WorkoutStore.CardioDraft("a", "013", 1L, 7L);
        assertTrue(confirmed.protectedInput());
        assertFalse(completed.protectedInput());
        assertTrue(WorkoutStore.CardioDraft.mayReplace(completed, completed, false));
        assertFalse(WorkoutStore.CardioDraft.mayReplace(completed, completed, true));
        assertFalse(WorkoutStore.CardioDraft.mayReplace(completed,
                new WorkoutStore.CardioDraft("a", "013", 1L, 8L), false));
        assertTrue(WorkoutStore.CardioDraft.mayReplace(
                new WorkoutStore.CardioDraft("a", "013", 1L, null), confirmed, true));
        for (WorkoutStore.CardioDraft changed : Arrays.asList(completed,
                new WorkoutStore.CardioDraft("b", "013", 1L, null),
                new WorkoutStore.CardioDraft("a", "13", 1L, null),
                new WorkoutStore.CardioDraft("a", "013", 2L, null))) {
            assertFalse(WorkoutStore.CardioDraft.mayReplace(changed, confirmed, true));
        }
    }

    @BeforeClass public static void installProductFixtures() throws Exception {
        // android.org.json is a stub in host tests. Load the shipped rows for the same pure classifier.
        String json = new String(Files.readAllBytes(Paths.get("src/main/assets/feedback/examples.json")),
                StandardCharsets.UTF_8);
        Pattern row = Pattern.compile("\\{\"order\":(\\d+),\"goal\":\"([a-z]+)\",\"evidence\":\"([A-Z]+)\",\"vector\":\\[([^]]+)\\]\\}");
        Matcher match = row.matcher(json);
        while (match.find()) {
            double[] vector = Arrays.stream(match.group(4).split(",")).mapToDouble(Double::parseDouble).toArray();
            EXAMPLES.add(new LocalFeedbackModel.Example(Integer.parseInt(match.group(1)), match.group(2),
                    LocalFeedbackModel.Evidence.valueOf(match.group(3)), vector));
        }
        assertTrue(EXAMPLES.size() >= 9);
        Map<Integer,String> strings = new HashMap<>();
        NodeList entries = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse("src/main/res/values/strings.xml").getElementsByTagName("string");
        for (int i = 0; i < entries.getLength(); i++) {
            Element entry = (Element) entries.item(i);
            strings.put(R.string.class.getField(entry.getAttribute("name")).getInt(null),
                    entry.getTextContent().replace("\\n", "\n"));
        }
        text = new FeedbackText((id, args) -> String.format(Locale.ROOT, strings.get(id), args));
    }

    private static FeedbackRepository.Totals actuals() {
        FeedbackRepository.Builder totals = new FeedbackRepository.Builder();
        totals.set("레그 프레스", new BigDecimal("40.00"), 15, 5);
        totals.set("벤치 프레스", new BigDecimal("20"), 8, 0);
        totals.cardio(25);
        return totals.build();
    }

    private static FeedbackRepository.Result result(String goal, FeedbackRepository.Totals totals,
             FeedbackRepository.Totals previous, FeedbackRepository.Measurements m) {
        return new FeedbackRepository.Result("period", goal, RANGE,
                FeedbackRepository.Range.of(RANGE.start().minusDays(1), FeedbackRepository.Unit.WEEK, SEOUL),
                true, totals, previous, m);
    }

    @Test public void localizesOnlyEvidenceDatesAndUnits() {
        String name = "시티드 레그 프레스 10kg 실제 2번 기구";
        String set = "2026-12-13T05:30:00.234Z " + name + " 실제 0.5kg × 1회 · 전 구간 1회 · 구간 반복 0회";
        assertEquals("2026년 12월 13일 오후 2시 30분 · " + name + " · 0.5 kg × 1회 · 전 구간 1회 · 구간 반복 0회",
                FeedbackText.evidence(set, SEOUL));
        assertEquals("2026년 12월 12일 오후 7시 30분 · 유산소 · 10분",
                FeedbackText.evidence("2026-12-13T09:30:00+09:00 유산소 실제 10분", NY));
        assertEquals("2026년 12월 13일 · 벤치 프레스 · 합계 10세트",
                FeedbackText.evidence("2026-12-13 벤치 프레스 실제 합계 10세트", NY));
        assertEquals("저장된 인용", FeedbackText.evidence("저장된 인용", SEOUL));
        assertEquals("2026-02-30 기록", FeedbackText.evidence("2026-02-30 기록", SEOUL));
        assertEquals("운동 목적 · 감량", text.goal("loss"));
        assertEquals("운동 목적 · 아직 정하지 않았어요", text.goal(null));
        assertEquals("1세트를 해냈어요", text.achievement(singleSet(1)));
        assertTrue(text.summary(result(null, singleSet(10), new FeedbackRepository.Builder().build(), NONE))
                .contains("0.5 kg × 10회"));
    }

    private static FeedbackRepository.Totals singleSet(int reps) {
        FeedbackRepository.Builder sets = new FeedbackRepository.Builder();
        sets.set("스쿼트", new BigDecimal("0.5"), reps, 0);
        return sets.build();
    }

    @Test public void measuresOnlyRecordedSetsAndMinutes() {
        FeedbackRepository.Totals totals = actuals();
        assertEquals(2, totals.sets());
        assertEquals(18, totals.full());
        assertEquals(5, totals.partial());
        assertEquals(25, totals.minutes());
        assertEquals("600", FeedbackText.number(totals.exercises().get("레그 프레스").volume()));
        assertEquals("160", FeedbackText.number(totals.exercises().get("벤치 프레스").volume()));
        assertEquals(Long.valueOf(15), totals.exercises().get("레그 프레스").repsAtWeight().get(new BigDecimal("40")));
        FeedbackRepository.Builder durations = new FeedbackRepository.Builder();
        durations.cardio(Integer.MAX_VALUE);
        durations.cardio(1);
        assertEquals(2147483648L, durations.build().minutes());
    }

    @Test public void receiptLeadsWithOnlyThisSessionsRecordedWork() {
        FeedbackRepository.Builder weights = new FeedbackRepository.Builder();
        weights.set("벤치 프레스", new BigDecimal("100.00"), 7, 0);
        weights.set("레그 프레스", new BigDecimal("95"), 7, 3);
        assertEquals("2세트를 해냈어요", text.achievement(weights.build()));
        assertEquals("1,365 kg×회", text.volume(weights.build()));
        weights.set("레그 프레스", new BigDecimal("0.0125"), 1, 0);
        assertEquals("1,365.0125 kg×회", text.volume(weights.build()));
        FeedbackRepository.Builder cardio = new FeedbackRepository.Builder();
        cardio.cardio(25);
        assertEquals("25분 동안 운동했어요", text.achievement(cardio.build()));
    }

    @Test public void calendarBoundariesRetainInstantsAndRespectZoneChanges() {
        assertEquals(LocalDate.of(2024, 12, 30), RANGE.start());
        assertEquals(LocalDate.of(2025, 1, 6), RANGE.end());
        assertEquals(LocalDate.of(2024, 12, 23), FeedbackRepository.Range.of(LocalDate.of(2024, 12, 29),
                FeedbackRepository.Unit.WEEK, SEOUL).start());
        FeedbackRepository.Range month = FeedbackRepository.Range.of(RANGE.start(), FeedbackRepository.Unit.MONTH, SEOUL);
        assertEquals(DAY, month.end());
        assertEquals(LocalDate.of(2024,12,1), month.start());
        FeedbackRepository.Range january = FeedbackRepository.Range.of(DAY, FeedbackRepository.Unit.MONTH, SEOUL);
        assertEquals(january.from(), month.until());
        long[] instants = {month.from() - 1, month.from(), month.until() - 1, month.until()};
        assertArrayEquals(new long[]{month.from(), month.until() - 1}, Arrays.stream(instants)
                .filter(t -> t >= month.from() && t < month.until()).toArray());
        long time = Instant.parse("2024-12-31T16:00:00Z").toEpochMilli();
        assertTrue(time >= january.from() && time < january.until());
        FeedbackRepository.Range easternJanuary = FeedbackRepository.Range.of(DAY, FeedbackRepository.Unit.MONTH, NY);
        assertTrue(time < easternJanuary.from());
        for (int[] scenario : new int[][]{{3,9,23},{11,2,25}}) {
            FeedbackRepository.Range change = FeedbackRepository.Range.of(LocalDate.of(2025,scenario[0],scenario[1]),
                    FeedbackRepository.Unit.DAY, NY);
            assertEquals(scenario[2], Duration.ofMillis(change.until()-change.from()).toHours());
        }
    }

    @Test public void goalHoldoutsSelectAvailableGroundedEvidence() {
        FeedbackRepository.Builder prior = new FeedbackRepository.Builder();
        prior.set("레그 프레스", new BigDecimal("35"), 10, 0);
        prior.set("벤치 프레스", new BigDecimal("25"), 8, 0);
        prior.cardio(33);
        FeedbackRepository.Measurements measured = new FeedbackRepository.Measurements(DAY, new BigDecimal("70"),
                DAY.plusDays(1), new BigDecimal("69"));
        assertEquals(new BigDecimal("-1"), measured.delta());
        String[] goals = {"loss", "growth", "maintain"};
        LocalFeedbackModel.Evidence[] expected = {LocalFeedbackModel.Evidence.WEIGHT,
                LocalFeedbackModel.Evidence.REPS, LocalFeedbackModel.Evidence.COMPARISON};
        String[] values = {"체중 차이 -1 kg", "600 kg×회", "시간 차이 -8분"};
        for (int i = 0; i < goals.length; i++) {
            FeedbackRepository.Result r = result(goals[i], actuals(), prior.build(), measured);
            double[] features = LocalFeedbackModel.features(r);
            assertEquals(0.5, features[12], 0);
            assertEquals(0.5, features[14], 0);
            assertFalse(EXAMPLES.stream().anyMatch(e -> Arrays.equals(features, e.vector())));
            LocalFeedbackModel.Evidence output = LocalFeedbackModel.classify(r, EXAMPLES);
            assertEquals(expected[i], output);
            String message = text.feedback(r, output);
            assertTrue(message, message.contains(values[i]));
            assertTrue(message.contains("2024년 12월 30일 ~ 2025년 1월 5일"));
            if (output == LocalFeedbackModel.Evidence.REPS) {
                assertTrue(message, message.contains("진행 중"));
                assertTrue(message, message.contains("2024년 12월 23일 ~ 2024년 12월 29일"));
                assertTrue(message, message.contains("레그 프레스 · 이전 기간과 비교 · 운동량 +250 kg×회 · 전 구간 0회 · 구간 반복 +5회"));
                assertTrue(message, message.contains("벤치 프레스 · 이전 기간과 비교 · 운동량 -40 kg×회 · 전 구간 0회 · 구간 반복 0회"));
            }
            String summary = text.summary(r);
            for (String s : new String[]{"진행 중","2024년 12월 23일","전 구간 18회","구간 반복 5회","160 kg×회","유산소 25분"}) {
                assertTrue(summary, summary.contains(s));
            }
        }
    }

    @Test public void differentExercisesHaveNoVolumeOrRepDelta() {
        FeedbackRepository.Builder previous = new FeedbackRepository.Builder();
        previous.set("스쿼트", new BigDecimal("60"), 10, 0);
        FeedbackRepository.Result r = result("growth", actuals(), previous.build(), NONE);
        String message = text.feedback(r, LocalFeedbackModel.Evidence.REPS);
        assertTrue(message.contains("600 kg×회"));
        assertFalse(message.contains("이전 기간과 비교"));
    }

    @Test public void absentInputsAndCardioOnlyAreGrounded() {
        FeedbackRepository.Totals empty = new FeedbackRepository.Builder().build();
        FeedbackRepository.Builder cardio = new FeedbackRepository.Builder();
        cardio.cardio(25);
        FeedbackRepository.Measurements one = new FeedbackRepository.Measurements(DAY, BigDecimal.TEN, DAY, BigDecimal.TEN);
        assertNull(one.delta());
        FeedbackRepository.Result r = result("growth", cardio.build(), empty, one);
        assertEquals(LocalFeedbackModel.Evidence.MINUTES, LocalFeedbackModel.classify(r, EXAMPLES));
        assertTrue(text.feedback(r, LocalFeedbackModel.Evidence.MINUTES).contains("유산소 25분"));
        String summary = text.summary(r);
        assertFalse(summary.contains("체중 차이"));
        assertFalse(summary.contains("세트"));
        assertTrue(summary.contains("유산소 25분"));
        assertFalse(summary.contains("이전 기간과 비교할 기록이 아직 없어요."));
        assertFalse(summary.contains("비교 기간"));
        String first = text.summary(result(null, singleSet(8), empty, NONE));
        assertTrue(first.contains("웨이트 1세트"));
        assertFalse(first.contains("비교"));
        assertFalse(first.contains("체중"));
        assertTrue(text.summary(result(null, empty, empty, NONE)).contains("이전 기간과 비교할 기록이 아직 없어요."));
        assertTrue(text.summary(result(null, empty, empty, NONE)).contains("이 기간에는 체중 기록이 없어요."));
        assertNull(LocalFeedbackModel.classify(result(null, actuals(), empty, NONE), EXAMPLES));
        assertNull(LocalFeedbackModel.classify(result("loss", empty, empty, NONE), EXAMPLES));
        assertEquals(LocalFeedbackModel.Evidence.PERFORMANCE,
                LocalFeedbackModel.classify(result("maintain", actuals(), empty, NONE), EXAMPLES));
    }
}
