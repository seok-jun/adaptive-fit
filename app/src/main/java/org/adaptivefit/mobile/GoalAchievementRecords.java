package org.adaptivefit.mobile;

import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.adaptivefit.mobile.ExerciseRecordsData.GoalDay;
import static org.adaptivefit.mobile.ExerciseRecordsData.GoalProgress;
import static org.adaptivefit.mobile.ExerciseRecordsData.Verdict;
import static org.adaptivefit.mobile.ExerciseRecordsData.WeekGoal;

final class GoalAchievementRecords implements ExerciseRecordsRepository.Goals {
    @Override public Map<String, GoalProgress> read(DashboardAggregation.Snapshot snapshot, LocalDate today) {
        GoalAchievement achievement = GoalAchievement.calculate(snapshot, today);
        LocalDate monday = DashboardDateRange.week(today, snapshot.range().zone()).start();
        Map<String, GoalAchievement.Amount> week = achievement.week(monday).exercises();
        Map<String, Map<LocalDate, GoalDay>> daily = new HashMap<>();
        for (GoalAchievement.Day day : achievement.days()) {
            daily.computeIfAbsent(day.exercise(), name -> new HashMap<>()).put(day.date(),
                    new GoalDay(verdict(day), day.matchingSetIds(), day));
        }

        Map<String, GoalProgress> results = new HashMap<>();
        snapshot.exercises().keySet().forEach(name -> results.put(name, GoalProgress.NO_GOALS));
        results.put(GoalAchievement.CARDIO, GoalProgress.NO_GOALS);
        daily.forEach((name, days) -> {
            GoalAchievement.Amount amount = week.get(name);
            WeekGoal summary = amount == null ? null : new WeekGoal(amount);
            results.put(name, new GoalProgress(summary, Collections.unmodifiableMap(days), true));
        });
        return results;
    }

    private static Verdict verdict(GoalAchievement.Day day) {
        if (day.met() == day.target()) return Verdict.MET;
        if (day.met() > 0) return Verdict.PARTIAL;
        return day.hasRecords() ? Verdict.BELOW : Verdict.MISSED;
    }
}
