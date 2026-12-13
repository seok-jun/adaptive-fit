package org.adaptivefit.mobile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The app owns the evidence and daily goals. A provider can only propose a change. */
final class DailyCoach {
    interface Provider {
        Response answer(Request request) throws Exception;
    }

    /** A typed provider failure. The message is only the kind, never a key or a provider body. */
    static final class Failure extends Exception {
        enum Kind { AUTH, RATE_LIMIT, OFFLINE, TIMEOUT, MODEL, SERVER, INVALID, TRUNCATED, REFUSED, CHANGED }
        final Kind kind;

        Failure(Kind kind) {
            super(kind.name(), null, false, false);
            this.kind = kind;
        }

        static Failure forStatus(int status) {
            if (status == 401 || status == 403) return new Failure(Kind.AUTH);
            if (status == 429) return new Failure(Kind.RATE_LIMIT);
            if (status == 400 || status == 404 || status == 422) return new Failure(Kind.MODEL);
            if (status == 408) return new Failure(Kind.TIMEOUT);
            // Redirects are disabled, so 3xx is a server problem as well as 5xx and 529.
            return new Failure(Kind.SERVER);
        }

        static Kind of(Throwable failure) {
            return failure instanceof Failure typed ? typed.kind : null;
        }
    }

    record Target(BigDecimal kg, int reps, int sets, int minutes) {
        boolean valid(boolean cardio) {
            if (cardio) return kg == null && reps == 0 && sets == 0 && minutes > 0;
            return kg != null && kg.signum() >= 0 && reps >= 1 && reps <= 100 && sets > 0 && minutes == 0;
        }
    }

    record Evidence(String ref, String text) {}

    record Request(String id, String exercise, String question, String goal, LocalDate day, ZoneId zone,
                   Target yesterdayTarget, Target todayTarget, List<Evidence> evidence,
                   NutritionCoaching.Summary nutrition) {
        Request(String id, String exercise, String question, String goal, LocalDate day, ZoneId zone,
                Target yesterdayTarget, Target todayTarget, List<Evidence> evidence) {
            this(id, exercise, question, goal, day, zone, yesterdayTarget, todayTarget, evidence, null);
        }

        Request withNutrition(NutritionCoaching.Summary summary) {
            return new Request(id, exercise, NutritionCoaching.QUESTION, goal, day, zone,
                    yesterdayTarget, todayTarget, evidence, summary);
        }

        Request {
            evidence = Collections.unmodifiableList(new ArrayList<>(evidence));
        }
    }

    record Response(String requestId, String feedback, List<String> refs, Target proposal,
                    NutritionCoaching.Cue cue) {
        Response(String requestId, String feedback, List<String> refs, Target proposal) {
            this(requestId, feedback, refs, proposal, null);
        }

        Response {
            refs = refs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(refs));
        }

        boolean valid(Request request) {
            if (!request.id().equals(requestId) || refs.isEmpty()) return false;
            Set<String> available = new HashSet<>();
            for (Evidence item : request.evidence()) available.add(item.ref());
            if (request.nutrition() != null) {
                return feedback == null && proposal == null && cue == request.nutrition().cue()
                        && refs.contains(NutritionCoaching.REF)
                        && refs.stream().anyMatch(ref -> !NutritionCoaching.REF.equals(ref) && available.contains(ref))
                        && refs.stream().allMatch(ref -> NutritionCoaching.REF.equals(ref) || available.contains(ref));
            }
            return cue == null && feedback != null && !feedback.trim().isEmpty()
                    && (proposal == null || proposal.valid(request.exercise() == null)) && available.containsAll(refs);
        }
    }
}
