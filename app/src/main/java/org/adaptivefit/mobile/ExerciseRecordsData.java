package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.adaptivefit.mobile.DashboardAggregation.DailyGoal;
import static org.adaptivefit.mobile.DashboardAggregation.SetPoint;

final class ExerciseRecordsData {
    enum Period {
        FOUR(4), EIGHT(8), TWELVE(12), ALL(0);

        final int weeks;
        Period(int weeks) { this.weeks = weeks; }

        LocalDate start(LocalDate monday, LocalDate first) {
            return this == ALL ? first : monday.minusWeeks(weeks - 1L);
        }
    }

    enum Verdict { MET, PARTIAL, BELOW, MISSED }
    record Category(boolean weights, Long cardioType, boolean unspecified) {
        static final Category WEIGHT = new Category(true, null, false);
        static final Category CARDIO_ALL = cardio(null);
        static final Category CARDIO_UNSPECIFIED = new Category(false, null, true);

        static Category cardio(Long type) { return new Category(false, type, false); }
    }

    record WeekGoal(long met, long planned, double percent, int roundedPercent) {
        WeekGoal(long met, long planned, double percent) {
            this(met, planned, percent, BigDecimal.valueOf(percent).setScale(0, RoundingMode.HALF_UP).intValue());
        }

        WeekGoal(GoalAchievement.Amount amount) {
            this(amount.met(), amount.target(), amount.ratio());
        }

        private WeekGoal(long met, long planned, GoalAchievement.Ratio ratio) {
            this(met, planned, ratio.doubleValue() * 100, ratio.percent());
        }
    }
    record GoalDay(Verdict verdict, Set<Long> matchingSetIds, GoalAchievement.Day achievement) {
        GoalDay(Verdict verdict, Set<Long> matchingSetIds) { this(verdict, matchingSetIds, null); }
    }
    record GoalProgress(WeekGoal week, Map<LocalDate, GoalDay> days, boolean supplied) {
        static final GoalProgress EMPTY = new GoalProgress(null, Collections.emptyMap(), false);
        static final GoalProgress NO_GOALS = new GoalProgress(null, Collections.emptyMap(), true);

        GoalProgress(WeekGoal week, Map<LocalDate, GoalDay> days) { this(week, days, week != null); }

        boolean hasNoWeekGoals() { return supplied && week == null; }
    }

    record Weekly(LocalDate monday, BigDecimal actual, BigDecimal planned) {}
    record CardioSessions(long minutes, long count) {
        CardioSessions plus(CardioSessions next) {
            return new CardioSessions(minutes + next.minutes, count + next.count);
        }
    }
    record CardioTypeSessions(String name, Map<LocalDate, CardioSessions> sessions) {}
    record CardioDay(LocalDate date, long minutes, Integer target) {}
    record Cardio(List<CardioDay> days, long total, Double average, int streak) {}
    record Session(LocalDate date, List<SetPoint> sets, Verdict verdict, boolean evidence) {}
    record KeyNumbers(BigDecimal maxKg, LocalDate firstMax, BigDecimal oneRepMax,
                      BigDecimal fourWeeks, BigDecimal previousFourWeeks) {
        BigDecimal changePercent() {
            if (previousFourWeeks.signum() == 0) return null;
            return fourWeeks.subtract(previousFourWeeks).multiply(BigDecimal.valueOf(100))
                    .divide(previousFourWeeks, MathContext.DECIMAL128);
        }
    }

    record Report(Exercise exercise, LocalDate start, LocalDate end, List<SetPoint> points,
                  List<Weekly> weeks, List<Session> sessions, long fullReps, long partialReps) {}

    private record SessionKey(LocalDate date, Long id) {}

    private static final int PREVIEW_SIZE = 5;
    private static final int RECENT_SESSIONS = 12;
    final LocalDate today;
    final LocalDate monday;
    final boolean dailyPlansAvailable;
    final List<Exercise> exercises;
    final List<Category> categories;
    final GoalProgress cardioProgress;
    private final Map<Category, CardioTypeSessions> cardioTypes;
    private final Map<LocalDate, DashboardAggregation.Day> days;
    private final Map<LocalDate, CardioSessions> cardioSessions;
    private final Set<LocalDate> activeCardioWeeks = new HashSet<>();
    private final Map<Long, LocalDate> cardioCitationDates;

    ExerciseRecordsData(LocalDate today, DashboardAggregation.Snapshot snapshot, Map<Long, Long> sessions,
                        Map<LocalDate, CardioSessions> cardioSessions, Map<String, ExerciseBodyPart> parts,
                        Map<String, GoalProgress> goals, boolean dailyPlansAvailable) {
        this(today, snapshot, sessions, cardioSessions, parts, goals, dailyPlansAvailable, Collections.emptyMap());
    }

    ExerciseRecordsData(LocalDate today, DashboardAggregation.Snapshot snapshot, Map<Long, Long> sessions,
                        Map<LocalDate, CardioSessions> cardioSessions, Map<String, ExerciseBodyPart> parts,
                        Map<String, GoalProgress> goals, boolean dailyPlansAvailable,
                        Map<Long, LocalDate> cardioCitationDates) {
        this(today, snapshot, sessions, cardioSessions, parts, goals, dailyPlansAvailable, cardioCitationDates,
                Collections.emptyMap());
    }

    ExerciseRecordsData(LocalDate today, DashboardAggregation.Snapshot snapshot, Map<Long, Long> sessions,
                        Map<LocalDate, CardioSessions> cardioSessions, Map<String, ExerciseBodyPart> parts,
                        Map<String, GoalProgress> goals, boolean dailyPlansAvailable,
                        Map<Long, LocalDate> cardioCitationDates, Map<Category, CardioTypeSessions> cardioTypes) {
        this.today = today;
        this.dailyPlansAvailable = dailyPlansAvailable;
        monday = DashboardDateRange.week(today, snapshot.range().zone()).start();
        Map<String, List<SetPoint>> sets = new TreeMap<>();
        Map<String, Integer> latest = new HashMap<>();
        // The shared snapshot is in timestamp and set ID order, including sets on the same day.
        int index = 0;
        for (SetPoint point : snapshot.sets()) {
            if (point.date().isAfter(today)) continue;
            sets.computeIfAbsent(point.exercise(), name -> new ArrayList<>()).add(point);
            latest.put(point.exercise(), index++);
        }

        Map<String, Map<LocalDate, DailyGoal>> plans = new HashMap<>();
        snapshot.days().forEach((date, day) -> {
            for (DailyGoal goal : day.goals()) {
                if ("weight".equals(goal.kind()) && sets.containsKey(goal.exercise())) {
                    plans.computeIfAbsent(goal.exercise(), name -> new TreeMap<>()).put(date, goal);
                }
            }
        });
        List<Exercise> sorted = new ArrayList<>();
        sets.forEach((name, points) -> sorted.add(new Exercise(name, parts.get(name), points, sessions,
                plans.getOrDefault(name, Collections.emptyMap()), goals.getOrDefault(name, GoalProgress.EMPTY))));
        sorted.sort(Comparator.comparingInt((Exercise exercise) -> latest.get(exercise.name)).reversed());
        exercises = Collections.unmodifiableList(sorted);

        days = snapshot.days();
        this.cardioSessions = cardioSessions;
        this.cardioCitationDates = cardioCitationDates;
        days.forEach((date, day) -> {
            if (!date.isAfter(today) && day.cardioMinutes() > 0) activeCardioWeeks.add(mondayOf(date));
        });
        cardioProgress = goals.getOrDefault(GoalAchievement.CARDIO, GoalProgress.EMPTY);
        Map<Category, CardioTypeSessions> visibleTypes = new LinkedHashMap<>();
        cardioTypes.forEach((category, type) -> {
            if (type.sessions().keySet().stream().anyMatch(date -> !date.isAfter(today))) {
                visibleTypes.put(category, type);
            }
        });
        this.cardioTypes = Collections.unmodifiableMap(visibleTypes);
        List<Category> present = new ArrayList<>();
        if (!exercises.isEmpty()) present.add(Category.WEIGHT);
        if (!activeCardioWeeks.isEmpty()) present.add(Category.CARDIO_ALL);
        present.addAll(visibleTypes.keySet());
        categories = Collections.unmodifiableList(present);
    }

    List<ExerciseBodyPart> bodyParts() {
        EnumSet<ExerciseBodyPart> present = EnumSet.noneOf(ExerciseBodyPart.class);
        for (Exercise exercise : exercises) if (exercise.part != null) present.add(exercise.part);
        List<ExerciseBodyPart> ordered = new ArrayList<>();
        for (ExerciseBodyPart part : DashboardHomeData.PARTS) if (present.contains(part)) ordered.add(part);
        return ordered;
    }

    List<Exercise> visibleExercises(ExerciseBodyPart part, boolean expanded) {
        List<Exercise> visible = new ArrayList<>();
        for (Exercise exercise : exercises) {
            if (part == null || exercise.part == part) visible.add(exercise);
            if (!expanded && visible.size() == PREVIEW_SIZE) break;
        }
        return visible;
    }

    Exercise exercise(String name) {
        for (Exercise exercise : exercises) if (exercise.name.equals(name)) return exercise;
        return null;
    }

    String cardioTypeName(Category category) {
        return cardioTypes.get(category).name();
    }

    LocalDate cardioStart(Category category) {
        if (Category.CARDIO_ALL.equals(category)) return monday;
        return cardioTypes.get(category).sessions().keySet().stream().filter(date -> !date.isAfter(today))
                .max(LocalDate::compareTo).map(ExerciseRecordsData::mondayOf).orElse(monday);
    }

    Cardio cardio(Category category) {
        return categories.contains(category) && !category.weights() ? cardio(category, cardioStart(category)) : null;
    }

    Cardio cardio(Category category, LocalDate week) {
        if (Category.CARDIO_ALL.equals(category)) return cardioWeek(week, null, activeCardioWeeks);
        CardioTypeSessions type = cardioTypes.get(category);
        if (type == null) return null;
        Set<LocalDate> weeks = new HashSet<>();
        for (LocalDate date : type.sessions().keySet()) {
            if (!date.isAfter(today)) weeks.add(mondayOf(date));
        }
        return cardioWeek(week, type.sessions(), weeks);
    }

    Map<Long, LocalDate> cardioCitationDates() { return cardioCitationDates; }

    private Cardio cardioWeek(LocalDate start, Map<LocalDate, CardioSessions> scoped, Set<LocalDate> activeWeeks) {
        long weeklyMinutes = 0;
        long weeklySessions = 0;
        boolean matchingSessionTotals = true;
        List<CardioDay> week = new ArrayList<>();
        for (int offset = 0; offset < 7; offset++) {
            LocalDate date = start.plusDays(offset);
            DashboardAggregation.Day day = days.get(date);
            CardioSessions daily = (scoped == null ? cardioSessions : scoped).get(date);
            long minutes = 0;
            if (!date.isAfter(today)) {
                if (scoped == null && day != null) minutes = day.cardioMinutes();
                if (scoped != null && daily != null) minutes = daily.minutes();
            }
            if (minutes > 0) {
                weeklyMinutes += minutes;
                if (daily == null || daily.minutes() != minutes) matchingSessionTotals = false;
                else weeklySessions += daily.count();
            }
            Integer target = null;
            if (scoped == null && day != null) {
                for (DailyGoal goal : day.goals()) if ("cardio".equals(goal.kind())) target = goal.minutes();
            }
            week.add(new CardioDay(date, minutes, target));
        }
        LocalDate last = activeWeeks.contains(start) ? start : start.minusWeeks(1);
        int streak = 0;
        while (activeWeeks.contains(last)) {
            streak++;
            last = last.minusWeeks(1);
        }
        Double average = !matchingSessionTotals || weeklySessions == 0 ? null : (double) weeklyMinutes / weeklySessions;
        return new Cardio(week, weeklyMinutes, average, streak);
    }

    final class Exercise {
        final String name;
        final ExerciseBodyPart part;
        final LocalDate latestDate;
        final List<SetPoint> latestSession;
        final KeyNumbers key;
        final GoalProgress progress;
        final List<SetPoint> points;
        private final Map<SessionKey, List<SetPoint>> sessions = new LinkedHashMap<>();
        private final Map<LocalDate, DailyGoal> plans;
        private final Set<LocalDate> setDays = new HashSet<>();

        private Exercise(String name, ExerciseBodyPart part, List<SetPoint> points,
                         Map<Long, Long> sessionIds, Map<LocalDate, DailyGoal> plans, GoalProgress progress) {
            this.name = name;
            this.part = part;
            this.points = Collections.unmodifiableList(points);
            this.plans = plans;
            this.progress = progress;
            SetPoint last = points.get(points.size() - 1);
            latestDate = last.date();
            for (SetPoint point : points) {
                setDays.add(point.date());
                SessionKey key = new SessionKey(point.date(), sessionIds.get(point.id()));
                sessions.computeIfAbsent(key, date -> new ArrayList<>()).add(point);
            }
            latestSession = Collections.unmodifiableList(sessions.get(new SessionKey(latestDate, sessionIds.get(last.id()))));
            key = keyNumbers();
        }

        private KeyNumbers keyNumbers() {
            BigDecimal max = BigDecimal.ZERO;
            LocalDate first = points.get(0).date();
            BigDecimal estimate = BigDecimal.ZERO;
            BigDecimal four = BigDecimal.ZERO, previous = BigDecimal.ZERO;
            LocalDate start = Period.FOUR.start(monday, first);
            LocalDate priorStart = start.minusWeeks(4);
            for (SetPoint point : points) {
                if (point.kg().compareTo(max) > 0) {
                    max = point.kg();
                    first = point.date();
                }
                estimate = estimate.max(point.estimatedOneRepMax());
                if (!point.date().isBefore(start)) four = four.add(point.volume());
                else if (!point.date().isBefore(priorStart)) previous = previous.add(point.volume());
            }
            return new KeyNumbers(max, first, estimate, four, previous);
        }

        List<SparkLine.Sample> trend() {
            List<SparkLine.Sample> trend = new ArrayList<>();
            LocalDate start = Period.EIGHT.start(monday, monday);
            Map<LocalDate, Double> lastEight = new HashMap<>();
            for (SetPoint point : points) {
                if (point.date().isBefore(start)) continue;
                LocalDate week = mondayOf(point.date());
                lastEight.merge(week, point.estimatedOneRepMax().doubleValue(), Math::max);
            }
            for (LocalDate date = start; !date.isAfter(monday); date = date.plusWeeks(1)) {
                trend.add(new SparkLine.Sample(date, lastEight.get(date)));
            }
            return trend;
        }

        List<SetPoint> evidence(Set<Long> ids) {
            List<SetPoint> citations = new ArrayList<>();
            for (SetPoint point : points) if (ids.contains(point.id())) citations.add(point);
            return citations;
        }

        boolean hasPlan(LocalDate date) { return plans.containsKey(date); }

        Long evidenceMet(List<SetPoint> citations) {
            long count = 0;
            for (SetPoint point : citations) {
                GoalDay day = progress.days().get(point.date());
                if (day == null) return null;
                if (day.matchingSetIds().contains(point.id())) count++;
            }
            return count;
        }

        Report report(Period period, Set<Long> evidence) {
            LocalDate first = points.get(0).date();
            for (LocalDate date : plans.keySet()) if (date.isBefore(first)) first = date;
            LocalDate start = period.start(monday, mondayOf(first));
            List<SetPoint> visible = new ArrayList<>();
            Map<LocalDate, BigDecimal> actual = new HashMap<>();
            long full = 0, partial = 0;
            for (SetPoint point : points) {
                if (point.date().isBefore(start)) continue;
                visible.add(point);
                actual.merge(mondayOf(point.date()), point.volume(), BigDecimal::add);
                partial += point.partialReps();
                full += point.totalReps() - point.partialReps();
            }
            Map<LocalDate, BigDecimal> planned = new HashMap<>();
            plans.forEach((date, goal) -> {
                if (!date.isBefore(start)) {
                    BigDecimal volume = goal.kg().multiply(BigDecimal.valueOf((long) goal.reps() * goal.sets()));
                    planned.merge(mondayOf(date), volume, BigDecimal::add);
                }
            });
            List<Weekly> weeks = new ArrayList<>();
            for (LocalDate date = start; !date.isAfter(monday); date = date.plusWeeks(1)) {
                weeks.add(new Weekly(date, actual.getOrDefault(date, BigDecimal.ZERO), planned.get(date)));
            }
            return new Report(this, start, today, visible, weeks, recentSessions(start, evidence), full, partial);
        }

        private List<Session> recentSessions(LocalDate start, Set<Long> evidence) {
            List<Session> result = new ArrayList<>();
            sessions.forEach((key, sets) -> {
                boolean cited = false;
                for (SetPoint point : sets) if (evidence.contains(point.id())) cited = true;
                if (!key.date().isBefore(start)) {
                    GoalDay goalDay = progress.days().get(key.date());
                    result.add(new Session(key.date(), sets, goalDay == null ? null : goalDay.verdict(), cited));
                }
            });
            plans.forEach((date, plan) -> {
                if (!date.isBefore(start) && !date.isAfter(today) && !setDays.contains(date)) {
                    result.add(new Session(date, Collections.emptyList(), Verdict.MISSED, false));
                }
            });
            Collections.reverse(result);
            result.sort(Comparator.comparing(Session::date).reversed());
            List<Session> recent = new ArrayList<>();
            for (Session session : result) {
                if (recent.size() < RECENT_SESSIONS || session.evidence() || session.verdict() == Verdict.MISSED) {
                    recent.add(session);
                }
            }
            return recent;
        }
    }

    static LocalDate mondayOf(LocalDate date) {
        return date.minusDays(date.getDayOfWeek().getValue() - 1L);
    }
}
