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

/** The one way automatic and manual coaching read the connection. */
final class CoachLink {
    /** A captured connection. Replies are honoured only while its generation is still current. */
    record Link(String generation, String label, DailyCoach.Provider provider) {}

    // Tests may replace how a stored connection becomes a provider. The stored settings still gate it.
    static volatile Function<CoachSettings.Connection, DailyCoach.Provider> providers = CoachLink::provider;
    // Outbound calls by generation. Guarded by CoachSettings.LOCK, which is only held for checks, never I/O.
    private static final Set<Call> calls = new HashSet<>();

    /**
     * One send on its worker thread. Admitted to the wire only while its generation is still current
     * and the caller still wants exactly this request.
     */
    private static final class Call implements CoachHttp.Gate {
        final Context context;
        final String generation;
        final BooleanSupplier wanted;
        final Thread worker = Thread.currentThread();
        HttpURLConnection connection;
        boolean cancelled;

        Call(Context context, String generation, BooleanSupplier wanted) {
            this.context = context;
            this.generation = generation;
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
                if (cancelled || !CoachSettings.isCurrent(context, generation) || !wanted()) return false;
                connection = next;
                return true;
            }
        }
    }

    private CoachLink() {}

    static Link connect(Context context) {
        CoachSettings.Connection connection = CoachSettings.active(context);
        if (connection == null || !connection.consented) return null;
        return new Link(connection.generation, label(connection), providers.apply(connection));
    }

    static String label(CoachSettings.Connection connection) {
        return (connection.vendor == CoachModels.Vendor.OPENAI ? "OpenAI" : "Claude") + " · " + connection.model
                + " · " + (connection.effort == null ? "기본 추론" : "추론 " + connection.effort);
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
     * cancellation. Generation, cancellation and {@link #fresh} are checked when the call registers and
     * again at the transport handoff right before the first byte; the generation once more when the reply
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
        Call call = new Call(context, link.generation(), wanted);
        synchronized (CoachSettings.LOCK) {
            if (!CoachSettings.isCurrent(context, link.generation()) || !call.wanted()) {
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
            if (!CoachSettings.isCurrent(context, link.generation())) {
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            }
            throw failure;
        } finally {
            CoachHttp.gate.remove();
            synchronized (CoachSettings.LOCK) {
                calls.remove(call);
            }
        }
        if (!CoachSettings.isCurrent(context, link.generation())) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
        }
        if (response == null || !response.valid(request)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        return response;
    }

    /** Called after settings changed: calls of any other generation stop and their exchange is closed. */
    static void cancelStale(Context context) {
        List<HttpURLConnection> open = new ArrayList<>();
        synchronized (CoachSettings.LOCK) {
            for (Iterator<Call> each = calls.iterator(); each.hasNext(); ) {
                Call call = each.next();
                if (CoachSettings.isCurrent(context, call.generation)) continue;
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
