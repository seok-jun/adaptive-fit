package org.adaptivefit.mobile;

import android.content.Context;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

final class FeedbackText {
    interface Strings { String get(int resource, Object... values); }
    private final Strings strings;
    FeedbackText(Context context) { this(context::getString); }
    FeedbackText(Strings strings) { this.strings = strings; }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy년 M월 d일", Locale.KOREAN);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy년 M월 d일 a h시 m분", Locale.KOREAN);

    static String date(LocalDate day) { return DATE.format(day); }

    static String range(FeedbackRepository.Range range) {
        LocalDate last = range.end().minusDays(1);
        return range.start().equals(last) ? date(last) : date(range.start()) + " ~ " + date(last);
    }

    // Only the UI adapts DailyGoals' ISO prefix. Keep the request, saved citations and exercise names intact.
    static String evidence(String raw, ZoneId zone) {
        int firstSpace = raw.indexOf(' ');
        if (firstSpace < 0) return raw;
        String stamp = raw.substring(0, firstSpace);
        String detail = raw.substring(firstSpace);
        try {
            if (stamp.length() == 10) {
                int total = detail.lastIndexOf(" 실제 합계 ");
                if (total >= 0) detail = detail.substring(0, total) + " · 합계 " + detail.substring(total + " 실제 합계 ".length());
                return date(LocalDate.parse(stamp)) + " ·" + detail;
            }
            String time = TIME.format(OffsetDateTime.parse(stamp).atZoneSameInstant(zone));
            int actual = detail.lastIndexOf(" 실제 ");
            if (actual >= 0) {
                String value = detail.substring(actual + " 실제 ".length());
                detail = detail.substring(0, actual) + " · " + value.replaceFirst("^([0-9.]+)kg × ", "$1 kg × ");
            }
            return time + " ·" + detail;
        } catch (DateTimeParseException legacy) {
            return raw;
        }
    }

    static String number(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }
    private static String signed(BigDecimal value) { return (value.signum() > 0 ? "+" : "") + number(value); }
    private String text(int resource, Object... args) { return strings.get(resource, args); }

    String achievement(FeedbackRepository.Totals totals) {
        return totals.sets() > 0 ? text(R.string.finish_sets, totals.sets())
                : text(R.string.finish_minutes, totals.minutes());
    }

    String volume(FeedbackRepository.Totals totals) {
        BigDecimal total = BigDecimal.ZERO;
        for (FeedbackRepository.Exercise exercise : totals.exercises().values()) {
            total = total.add(exercise.volume());
        }
        NumberFormat display = NumberFormat.getNumberInstance(Locale.KOREA);
        display.setMaximumFractionDigits(Math.max(0, total.scale()));
        return text(R.string.finish_volume, display.format(total));
    }

    String goal(String goal) {
        int label = R.string.feedback_no_goal;
        if (CoachingStore.LOSS.equals(goal)) label = R.string.goal_loss;
        if (CoachingStore.GROWTH.equals(goal)) label = R.string.goal_growth;
        if (CoachingStore.MAINTAIN.equals(goal)) label = R.string.goal_maintain;
        return text(R.string.feedback_goal, text(label));
    }

    private String performance(FeedbackRepository.Totals totals) {
        StringJoiner lines = new StringJoiner("\n");
        if (totals.sets() > 0) lines.add(totals.partial() == 0
                ? text(R.string.feedback_sets_full, totals.sets(), totals.full())
                : text(R.string.feedback_sets, totals.sets(), totals.full(), totals.partial()));
        if (totals.minutes() > 0) lines.add(text(R.string.feedback_duration, totals.minutes()));
        return lines.toString();
    }

    private String exercises(FeedbackRepository.Totals totals) {
        StringJoiner lines = new StringJoiner("\n");
        for (Map.Entry<String,FeedbackRepository.Exercise> line : totals.exercises().entrySet()) {
            FeedbackRepository.Exercise e = line.getValue();
            lines.add(e.partial() == 0
                    ? text(R.string.feedback_exercise_full, line.getKey(), e.sets(), e.full(), number(e.volume()))
                    : text(R.string.feedback_exercise, line.getKey(), e.sets(), e.full(), e.partial(), number(e.volume())));
            StringJoiner loads = new StringJoiner(" · ");
            e.repsAtWeight().forEach((kg, reps) -> loads.add(text(R.string.feedback_load, number(kg), reps)));
            lines.add(loads.toString());
        }
        return lines.toString();
    }

    private String exerciseChanges(FeedbackRepository.Result r) {
        StringJoiner lines = new StringJoiner("\n");
        for (Map.Entry<String,FeedbackRepository.Exercise> entry : r.current().exercises().entrySet()) {
            FeedbackRepository.Exercise before = r.previous().exercises().get(entry.getKey());
            if (before == null) continue;
            FeedbackRepository.Exercise now = entry.getValue();
            lines.add(text(R.string.feedback_exercise_change, entry.getKey(),
                    signed(now.volume().subtract(before.volume())),
                    signed(BigDecimal.valueOf(now.full() - before.full())),
                    signed(BigDecimal.valueOf(now.partial() - before.partial()))));
        }
        return lines.toString();
    }

    private String growthEvidence(FeedbackRepository.Result r) {
        String current = exercises(r.current());
        String changes = exerciseChanges(r);
        if (changes.isEmpty()) return current;
        return current + "\n" + text(R.string.feedback_previous, range(r.previousRange())) + "\n" + changes;
    }

    private String measurements(FeedbackRepository.Measurements m) {
        if (m.first() == null) return text(R.string.feedback_no_measure);
        String first = text(R.string.feedback_measure, date(m.first()), number(m.firstKg()));
        if (m.delta() == null) return first;
        return first + "\n" + text(R.string.feedback_measure, date(m.last()), number(m.lastKg()))
                + "\n" + text(R.string.feedback_mass_change, signed(m.delta()));
    }

    private String comparison(FeedbackRepository.Result r) {
        StringJoiner lines = new StringJoiner("\n");
        if (r.previousRange() != null) lines.add(text(R.string.feedback_previous, range(r.previousRange())));
        if (r.compareSets()) lines.add(text(R.string.feedback_sets_change,
                signed(BigDecimal.valueOf(r.current().sets() - r.previous().sets()))));
        if (r.compareMinutes()) lines.add(text(R.string.feedback_minutes_change,
                signed(BigDecimal.valueOf(r.current().minutes() - r.previous().minutes()))));
        String changes = exerciseChanges(r);
        if (!changes.isEmpty()) lines.add(changes);
        if (!r.compareSets() && !r.compareMinutes()) lines.add(text(R.string.feedback_no_compare));
        return lines.toString();
    }

    private String currentRange(FeedbackRepository.Result r) {
        return range(r.range()) + (r.ongoing() ? " · " + text(R.string.feedback_ongoing) : "");
    }

    String summary(FeedbackRepository.Result r) {
        StringJoiner lines = new StringJoiner("\n");
        lines.add(text(R.string.feedback_current, currentRange(r)));
        lines.add(r.current().hasWorkout() ? performance(r.current()) : text(R.string.feedback_empty));
        if (r.current().sets() > 0) lines.add(exercises(r.current()));
        if (r.weights().first() != null || !r.current().hasWorkout()) lines.add(measurements(r.weights()));
        if (r.compareSets() || r.compareMinutes() || !r.current().hasWorkout()) lines.add(comparison(r));
        return lines.toString();
    }

    String feedback(FeedbackRepository.Result r, LocalFeedbackModel.Evidence choice) {
        if (choice == null || !choice.available(r)) throw new IllegalArgumentException("Unavailable evidence");
        String evidence = switch (choice) {
            case PERFORMANCE -> performance(r.current());
            case REPS -> growthEvidence(r);
            case MINUTES -> text(R.string.feedback_duration, r.current().minutes());
            case WEIGHT -> measurements(r.weights()) + "\n" + performance(r.current());
            case COMPARISON -> comparison(r);
        };
        return text(R.string.feedback_ai, currentRange(r), evidence);
    }
}
