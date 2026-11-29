package org.adaptivefit.mobile;

import android.content.Context;
import java.util.List;
import java.util.function.Function;

/** The one way automatic and manual coaching read the connection. */
final class CoachLink {
    /** A captured connection. Replies are honoured only while its generation is still current. */
    record Link(String generation, String label, DailyCoach.Provider provider) {}

    // Tests may replace how a stored connection becomes a provider. The stored settings still gate it.
    static volatile Function<CoachSettings.Connection, DailyCoach.Provider> providers = CoachLink::provider;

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
     * Runs on a worker thread. Refuses to send once the captured generation was replaced, revoked or
     * deleted, then asks the provider and keeps only a reply that the app could verify.
     */
    static DailyCoach.Response send(Context context, Link link, DailyCoach.Request request) throws Exception {
        if (!CoachSettings.isCurrent(context, link.generation())) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
        }
        DailyCoach.Response response = link.provider().answer(request);
        if (response == null || !response.valid(request)) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        return response;
    }
}
