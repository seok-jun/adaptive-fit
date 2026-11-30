package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.time.LocalDate;

record AbilityEntry(Metric metric, String subject, String value, Integer repetitions, LocalDate date) {
    enum Metric {
        WORKING("working"), MAXIMUM("maximum"), TIME("time"), DISTANCE("distance");

        final String key;

        Metric(String key) { this.key = key; }

        static Metric fromKey(String key) {
            for (Metric metric : values()) {
                if (metric.key.equals(key)) return metric;
            }
            throw new IllegalArgumentException("Unknown ability metric");
        }
    }

    enum Problem { WEIGHT, REPETITIONS, TIME, DISTANCE }

    static final class InvalidInput extends IllegalArgumentException {
        final Problem problem;

        InvalidInput(Problem problem) { this.problem = problem; }
    }

    static AbilityEntry parse(Metric metric, String subject, String first, String second, LocalDate date) {
        return switch (metric) {
            case WORKING -> new AbilityEntry(metric, subject, decimal(first, Problem.WEIGHT),
                    whole(second, 100, Problem.REPETITIONS), date);
            case MAXIMUM -> new AbilityEntry(metric, subject, decimal(first, Problem.WEIGHT), null, date);
            case TIME -> new AbilityEntry(metric, subject,
                    Integer.toString(whole(first, Integer.MAX_VALUE, Problem.TIME)), null, date);
            case DISTANCE -> new AbilityEntry(metric, subject, decimal(first, Problem.DISTANCE), null, date);
        };
    }

    private static String decimal(String input, Problem problem) {
        String normalized = digits(input).replace(',', '.').replace('٫', '.');
        // The leading zero in a fraction is optional on input and added by toPlainString().
        int length = normalized.startsWith("0.") ? normalized.length() - 1 : normalized.length();
        if (length > 32 || !normalized.matches("(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)")) {
            throw new InvalidInput(problem);
        }
        BigDecimal value = new BigDecimal(normalized);
        if (problem == Problem.DISTANCE && value.signum() == 0) throw new InvalidInput(problem);
        return value.stripTrailingZeros().toPlainString();
    }

    private static int whole(String input, int maximum, Problem problem) {
        String normalized = digits(input);
        if (normalized.length() > 10 || !normalized.matches("[0-9]+")) throw new InvalidInput(problem);
        long value = Long.parseLong(normalized);
        if (value < 1 || value > maximum) throw new InvalidInput(problem);
        return (int) value;
    }

    private static String digits(String input) {
        String trimmed = input.trim();
        StringBuilder normalized = new StringBuilder(trimmed.length());
        trimmed.codePoints().forEach(codePoint -> {
            int digit = Character.digit(codePoint, 10);
            if (digit >= 0) normalized.append(digit);
            else normalized.appendCodePoint(codePoint);
        });
        return normalized.toString();
    }
}
