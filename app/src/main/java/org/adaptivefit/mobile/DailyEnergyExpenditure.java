package org.adaptivefit.mobile;

import android.content.Context;
import android.os.Looper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.AbstractMap;
import java.util.Map;

/** Local, read-only inputs for a day's energy estimate and its independent workout reference. */
public final class DailyEnergyExpenditure {
    public enum UnavailableReason {
        FUTURE_DATE, SETTINGS_MISSING, SETTINGS_UNREADABLE, NOT_APPLICABLE,
        AGE_MISSING, GROUP_MISSING, LEVEL_MISSING, BODY_UNREADABLE,
        HEIGHT_MISSING, WEIGHT_MISSING, HEIGHT_AND_WEIGHT_MISSING, ESTIMATE_OUT_OF_RANGE
    }

    public record Result(LocalDate date, LocalDate effectiveDay, LocalDate weightMeasuredDay,
                         BigDecimal currentHeightCm, BigDecimal rawKcal, BigDecimal roundedKcal,
                         UnavailableReason unavailableReason) {}

    public enum WorkoutStatus { AVAILABLE, NO_RECORDS, CARDIO_UNAVAILABLE, READ_FAILED }

    public record WorkoutReference(WorkoutStatus status, long sets, long completedCardioMinutes) {}

    private DailyEnergyExpenditure() {}

    public static Result estimate(Context context, LocalDate date) {
        requireWorker();
        if (date.isAfter(LocalDate.now())) return unavailable(date, null, UnavailableReason.FUTURE_DATE);
        EnergyEstimateSettingsStore.Entry entry;
        try {
            entry = EnergyEstimateSettingsStore.read(context, date);
        } catch (RuntimeException failure) {
            return unavailable(date, null, UnavailableReason.SETTINGS_UNREADABLE);
        }
        if (entry == null) return unavailable(date, null, UnavailableReason.SETTINGS_MISSING);
        LocalDate effective = entry.day();
        var settings = entry.settings();
        if (!settings.applicable()) return unavailable(date, effective, UnavailableReason.NOT_APPLICABLE);
        if (settings.age() == null) return unavailable(date, effective, UnavailableReason.AGE_MISSING);
        if (settings.group() == null) return unavailable(date, effective, UnavailableReason.GROUP_MISSING);
        if (settings.level() == null) return unavailable(date, effective, UnavailableReason.LEVEL_MISSING);

        CoachingStore.Profile profile;
        try {
            profile = CoachingStore.readEnergyProfile(context);
        } catch (RuntimeException failure) {
            return unavailable(date, effective, UnavailableReason.BODY_UNREADABLE);
        }
        var height = profile.value(BodyProfileInput.Field.HEIGHT, null);
        var weight = latestWeight(profile, date);
        LocalDate measuredDay = weight == null ? null : weight.getKey();
        BigDecimal heightCm = height.number();
        UnavailableReason bodyReason = null;
        if (height.error() || (weight != null && weight.getValue().error())
                || (profile.legacyError() && !date.equals(measuredDay))) {
            // When the legacy history cannot be read, only a same-day SQLite weight is known to be latest.
            bodyReason = UnavailableReason.BODY_UNREADABLE;
        } else if (weight == null) {
            bodyReason = heightCm == null
                    ? UnavailableReason.HEIGHT_AND_WEIGHT_MISSING : UnavailableReason.WEIGHT_MISSING;
        } else if (heightCm == null) {
            bodyReason = UnavailableReason.HEIGHT_MISSING;
        }
        if (bodyReason != null) return new Result(date, effective, measuredDay, heightCm, null, null, bodyReason);

        EnergyExpenditureCalculator.Estimate energy = EnergyExpenditureCalculator.estimate(
                settings.age(), settings.group(), settings.level(), heightCm, weight.getValue().number());
        return energy == null
                ? new Result(date, effective, measuredDay, heightCm, null, null, UnavailableReason.ESTIMATE_OUT_OF_RANGE)
                : new Result(date, effective, measuredDay, heightCm, energy.rawKcal(), energy.roundedKcal(), null);
    }

    private static Map.Entry<LocalDate, CoachingStore.ProfileValue> latestWeight(
            CoachingStore.Profile profile, LocalDate limit) {
        for (var entry : profile.measurements().headMap(limit, true).descendingMap().entrySet()) {
            CoachingStore.ProfileValue value = entry.getValue().get(BodyProfileInput.Field.WEIGHT);
            if (value != null) return new AbstractMap.SimpleImmutableEntry<>(entry.getKey(), value);
        }
        return null;
    }

    public static WorkoutReference workoutReference(Context context, LocalDate date, ZoneId zone) {
        requireWorker();
        try {
            var workout = DashboardHomeWorkouts.read(context, DashboardDateRange.day(date, zone));
            long sets = workout.aggregation().sets().size();
            long minutes = workout.aggregation().cardioMinutes();
            WorkoutStatus status;
            if (!workout.completedCardioSupported()) status = WorkoutStatus.CARDIO_UNAVAILABLE;
            else if (sets == 0 && minutes == 0) status = WorkoutStatus.NO_RECORDS;
            else status = WorkoutStatus.AVAILABLE;
            return new WorkoutReference(status, sets, minutes);
        } catch (RuntimeException failure) {
            return new WorkoutReference(WorkoutStatus.READ_FAILED, 0, 0);
        }
    }

    private static Result unavailable(LocalDate date, LocalDate effective, UnavailableReason reason) {
        return new Result(date, effective, null, null, null, null, reason);
    }

    private static void requireWorker() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Energy estimate reads require a worker thread");
        }
    }
}
