package org.adaptivefit.mobile;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class ExerciseRecordsDates {
    private static final DateTimeFormatter IN_YEAR = DateTimeFormatter.ofPattern("M'월' d'일'", Locale.KOREAN);
    private static final DateTimeFormatter WITH_YEAR = DateTimeFormatter.ofPattern("uuuu'년' M'월' d'일'", Locale.KOREAN);

    private ExerciseRecordsDates() {}

    static String format(LocalDate date, LocalDate today) {
        return (date.getYear() == today.getYear() ? IN_YEAR : WITH_YEAR).format(date);
    }
}
