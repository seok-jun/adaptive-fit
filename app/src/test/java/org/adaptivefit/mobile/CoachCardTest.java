package org.adaptivefit.mobile;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public final class CoachCardTest {
    @Test public void openAiMeterUsesSavedMinimumCurrentAndMaximum() {
        List<String> levels = CoachModels.openAi("gpt-6.2-sol").efforts();
        assertEquals(List.of("low", "medium", "high", "xhigh", "max"), levels);
        assertEquals(1, CoachCardView.filledLevels(levels, "low"));
        assertEquals(2, CoachCardView.filledLevels(levels, "medium"));
        assertEquals(5, CoachCardView.filledLevels(levels, "max"));
        assertEquals(0, CoachCardView.filledLevels(levels, null));
    }

    @Test public void anthropicMeterUsesSupportedLevelPositions() {
        List<String> levels = CoachModels.anthropic("claude-synthetic", null,
                Map.of("low", true, "medium", false, "high", true, "max", true), true, true).efforts();
        assertEquals(List.of("low", "high", "max"), levels);
        assertEquals(1, CoachCardView.filledLevels(levels, "low"));
        assertEquals(2, CoachCardView.filledLevels(levels, "high"));
        assertEquals(3, CoachCardView.filledLevels(levels, "max"));
        assertEquals(0, CoachCardView.filledLevels(List.of(), null));
    }

    @Test public void usesKoreanDatesAtYearAndWeekBoundaries() {
        LocalDate today = LocalDate.of(2026, 1, 4);
        LocalDate prior = today.minusDays(4);
        assertEquals("1월 4일", ExerciseRecordsDates.format(today, today));
        assertEquals("2025년 12월 31일", ExerciseRecordsDates.format(prior, today));
        assertEquals(LocalDate.of(2025, 12, 29), ExerciseRecordsData.mondayOf(today));
    }

    @Test public void historicalCardioUsesTheSameWeeklyRowsAndSessionAverage() {
        LocalDate monday = LocalDate.of(2026, 1, 5);
        LocalDate prior = monday.minusWeeks(1);
        DashboardAggregation.Builder history = new DashboardAggregation.Builder(
                new DashboardDateRange(prior, monday.plusWeeks(1), ZoneOffset.UTC));
        history.cardio(prior.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), 35);
        history.cardio(monday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), 10);
        history.goal(prior, new DashboardAggregation.DailyGoal("cardio", "", null, 0, 0, 25));
        history.set(9, monday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                "벤치 프레스", BigDecimal.TEN, 8, 0);
        ExerciseRecordsData data = new ExerciseRecordsData(monday, history.build(), Map.of(),
                Map.of(prior, new ExerciseRecordsData.CardioSessions(35, 2),
                        monday, new ExerciseRecordsData.CardioSessions(10, 1)),
                Map.of(), Map.of(), true, Map.of(9L, prior));
        ExerciseRecordsData.Category cardio = ExerciseRecordsData.Category.cardio(null);
        ExerciseRecordsData.Cardio previous = data.cardio(cardio, prior);
        assertEquals(35L, previous.total());
        assertEquals(Double.valueOf(17.5), previous.average());
        assertEquals(new ExerciseRecordsData.CardioDay(prior, 35, 25), previous.days().get(0));
        assertEquals(7, previous.days().size());
        assertEquals(10L, data.cardio(cardio).total());
        assertEquals(prior, data.cardioCitationDates().get(9L));
        assertEquals(9L, data.exercise("벤치 프레스").evidence(Set.of(9L)).get(0).id());
    }
}
