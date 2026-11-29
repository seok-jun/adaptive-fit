package org.adaptivefit.mobile;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

/** A half-open range of local dates. Civil days need not be 24 hours. */
public record DashboardDateRange(LocalDate start, LocalDate end, ZoneId zone) {
    public DashboardDateRange {
        Objects.requireNonNull(zone);
        if (!start.isBefore(end)) throw new IllegalArgumentException("Expected start before end");
    }

    public static DashboardDateRange day(LocalDate day, ZoneId zone) {
        return new DashboardDateRange(day, day.plusDays(1), zone);
    }

    public static DashboardDateRange week(LocalDate day, ZoneId zone) {
        LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return new DashboardDateRange(monday, monday.plusWeeks(1), zone);
    }

    public static DashboardDateRange month(LocalDate day, ZoneId zone) {
        LocalDate first = day.withDayOfMonth(1);
        return new DashboardDateRange(first, first.plusMonths(1), zone);
    }

    public long from() { return start.atStartOfDay(zone).toInstant().toEpochMilli(); }
    public long until() { return end.atStartOfDay(zone).toInstant().toEpochMilli(); }

    public LocalDate date(long millis) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
    }
}
