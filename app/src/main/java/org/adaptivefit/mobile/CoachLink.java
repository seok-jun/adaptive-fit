package org.adaptivefit.mobile;

import android.content.Context;
import java.net.HttpURLConnection;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

/** The one way automatic and manual coaching read the connection. */
final class CoachLink {
    /** A request keeps its provider and its permission from the moment it captures the connection. */
    record Link(String generation, String label, DailyCoach.Provider provider, CoachSettings.RequestPermit permit) {
        boolean valid(Context context) { return CoachSettings.canUseRequest(context, permit); }
    }

    // Tests may replace how a stored connection becomes a provider. The stored settings still gate it.
    static volatile Function<CoachSettings.Connection, DailyCoach.Provider> providers = CoachLink::provider;
    // Outbound calls by generation. Guarded by CoachSettings.LOCK, which is only held for checks, never I/O.
    private static final Set<Call> calls = new HashSet<>();

    /**
     * One send on its worker thread. Admitted to the wire only while its authorization is still valid
     * and the caller still wants exactly this request.
     */
    private static final class Call implements CoachHttp.Gate {
        final BooleanSupplier authorized;
        final Predicate<CoachSettings.KeyLineage> matchesKey;
        final BooleanSupplier wanted;
        final Thread worker = Thread.currentThread();
        HttpURLConnection connection;
        boolean cancelled;

        Call(BooleanSupplier authorized, Predicate<CoachSettings.KeyLineage> matchesKey, BooleanSupplier wanted) {
            this.authorized = authorized;
            this.matchesKey = matchesKey;
            this.wanted = wanted;
        }

        boolean wanted() {
            try {
                return wanted.getAsBoolean();
            } catch (RuntimeException unreadable) {
                return false;
            }
        }

        @Override public boolean admit(HttpURLConnection next) {
            synchronized (CoachSettings.LOCK) {
                if (cancelled || !authorized.getAsBoolean() || !wanted()) return false;
                connection = next;
                return true;
            }
        }
    }

    private CoachLink() {}

    static Link connect(Context context) {
        synchronized (CoachSettings.LOCK) {
            CoachSettings.Connection connection = CoachSettings.active(context);
            CoachSettings.RequestPermit permit = CoachSettings.captureRequest(context, connection);
            if (permit == null) return null;
            return new Link(connection.generation, label(context, connection), providers.apply(connection), permit);
        }
    }

    static String label(CoachSettings.Connection connection) {
        return label(null, connection);
    }

    static String label(Context context, CoachSettings.Connection connection) {
        String effort = CoachSettings.displayEffort(connection.effort);
        return (connection.vendor == CoachModels.Vendor.OPENAI ? "OpenAI" : "Claude") + " · "
                + CoachSettings.displayModel(context, connection)
                + " · " + (effort == null ? "기본 추론" : "추론 " + effort);
    }

    static DailyCoach.Provider provider(CoachSettings.Connection connection) {
        if (!CoachModels.selectable(connection.efforts, connection.effort)) {
            // Never substitute another effort or model for the user's choice.
            return request -> { throw new DailyCoach.Failure(DailyCoach.Failure.Kind.MODEL); };
        }
        return connection.vendor == CoachModels.Vendor.OPENAI
                ? new OpenAiCoach(connection.key(), connection.model, connection.effort)
                : new AnthropicCoach(connection.key(), connection.model, connection.effort, connection.adaptive);
    }

    static List<CoachModels.Choice> models(CoachModels.Vendor vendor, String key) throws DailyCoach.Failure {
        return vendor == CoachModels.Vendor.OPENAI ? OpenAiCoach.models(key) : AnthropicCoach.models(key);
    }

    static List<CoachModels.Choice> refreshModels(CoachModels.Vendor vendor, String key,
                                                 CoachSettings.KeyLineage lineage, BooleanSupplier authorized)
            throws DailyCoach.Failure {
        Call call = new Call(authorized, candidate -> candidate.vendor() == lineage.vendor()
                && candidate.number() == lineage.number() && candidate.generation().equals(lineage.generation()),
                () -> true);
        synchronized (CoachSettings.LOCK) {
            if (!authorized.getAsBoolean()) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            calls.add(call);
        }
        CoachHttp.gate.set(call);
        try {
            List<CoachModels.Choice> result = models(vendor, key);
            if (!authorized.getAsBoolean()) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            return result;
        } finally {
            CoachHttp.gate.remove();
            synchronized (CoachSettings.LOCK) { calls.remove(call); }
        }
    }

    /**
     * True while the request still describes now: the same local day and time zone and the same coaching
     * goal. The workout evidence is not re-read; a request is built per send and dropped on a day change.
     */
    static boolean fresh(Context context, DailyCoach.Request request) {
        ZoneId zone = ZoneId.systemDefault();
        if (!request.zone().equals(zone) || !request.day().equals(LocalDate.now(zone))) return false;
        try (CoachingStore coaching = new CoachingStore(context)) {
            return Objects.equals(request.goal(), coaching.goal());
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /**
     * Runs on a worker thread for automatic and manual coaching. {@code live} is the caller's own
     * cancellation. Authorization, cancellation and {@link #fresh} are checked when the call registers and
     * again at the transport handoff right before the first byte; authorization once more when the reply
     * arrives. A change in between cancels the call; a reply is kept only if the app could verify it.
     */
    static DailyCoach.Response send(Context context, Link link, DailyCoach.Request request, BooleanSupplier live)
            throws Exception {
        Context app = context.getApplicationContext();
        return exchange(app, link, request, () -> live.getAsBoolean() && fresh(app, request));
    }

    /** The opt-in live smoke check only: its synthetic request is not built from the app's own state. */
    static DailyCoach.Response sendSynthetic(Context context, Link link, DailyCoach.Request request) throws Exception {
        return exchange(context.getApplicationContext(), link, request, () -> true);
    }

    private static DailyCoach.Response exchange(Context context, Link link, DailyCoach.Request request,
                                                BooleanSupplier wanted) throws Exception {
        Call call = new Call(() -> link.valid(context), link.permit()::belongsTo, wanted);
        synchronized (CoachSettings.LOCK) {
            if (!link.valid(context) || !call.wanted()) {
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            }
            calls.add(call);
        }
        DailyCoach.Response response;
        CoachHttp.gate.set(call);
        try {
            response = link.provider().answer(request);
        } catch (Exception failure) {
            // A call cut off by a settings change reports the change, not the network error it caused.
            if (!link.valid(context)) {
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            }
            throw failure;
        } finally {
            CoachHttp.gate.remove();
            synchronized (CoachSettings.LOCK) {
                calls.remove(call);
            }
        }
        if (!link.valid(context)) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
        }
        if (response == null || !response.valid(request)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        return response;
    }

    static void cancelStale(Context context) {
        cancel(call -> !call.authorized.getAsBoolean());
    }

    static void cancelDeletedKey(CoachSettings.KeyLineage deleted) {
        CoachSettings.retireDeletedKey(deleted);
        cancel(call -> call.matchesKey.test(deleted));
    }

    private static void cancel(Predicate<Call> matches) {
        List<HttpURLConnection> open = new ArrayList<>();
        synchronized (CoachSettings.LOCK) {
            for (Iterator<Call> each = calls.iterator(); each.hasNext(); ) {
                Call call = each.next();
                if (!matches.test(call)) continue;
                call.cancelled = true;
                // Still registered, so the worker is inside send when the interrupt lands.
                call.worker.interrupt();
                if (call.connection != null) open.add(call.connection);
                each.remove();
            }
        }
        // Bytes already admitted cannot be recalled; closing stops the rest and the reply.
        for (HttpURLConnection connection : open) connection.disconnect();
    }
}
