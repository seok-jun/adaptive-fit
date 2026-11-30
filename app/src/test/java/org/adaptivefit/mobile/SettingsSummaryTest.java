package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import org.junit.Test;

public class SettingsSummaryTest {
    @Test public void disconnectedHasOnlyStatus() {
        assertEquals(new SettingsSummary(R.string.coach_card_disconnected, 0, null),
                summary(CoachSettings.CardStatus.DISCONNECTED, null, null));
    }

    @Test public void revokedRetainsSavedMetadata() {
        assertEquals(new SettingsSummary(R.string.coach_card_revoked,
                        R.string.coach_card_anthropic, "claude-synthetic"),
                summary(CoachSettings.CardStatus.REVOKED, CoachModels.Vendor.ANTHROPIC, "claude-synthetic"));
    }

    @Test public void unreadableHasAnExplicitStatusWithoutMetadata() {
        assertEquals(new SettingsSummary(R.string.coach_card_key_unreadable, 0, null),
                summary(CoachSettings.CardStatus.KEY_UNREADABLE, null, null));
    }

    @Test public void connectedProjectsOnlyProviderModelAndStatus() {
        assertEquals(new SettingsSummary(R.string.coach_card_connected,
                        R.string.coach_card_openai, "gpt-synthetic-snapshot"),
                SettingsSummary.from(new CoachSettings.CardConnection(CoachSettings.CardStatus.CONNECTED,
                        CoachModels.Vendor.OPENAI, "gpt-synthetic-snapshot", "high", List.of("low", "high"))));
    }

    @Test public void blankModelDoesNotRemoveProviderOrState() {
        for (String model : List.of("", " \t\n")) {
            SettingsSummary summary = summary(CoachSettings.CardStatus.REVOKED, CoachModels.Vendor.OPENAI, model);
            assertEquals(R.string.coach_card_openai, summary.provider());
            assertEquals(R.string.coach_card_revoked, summary.status());
            assertNull(summary.model());
        }
    }

    private static SettingsSummary summary(CoachSettings.CardStatus status, CoachModels.Vendor vendor, String model) {
        return SettingsSummary.from(new CoachSettings.CardConnection(status, vendor, model, null, List.of()));
    }
}
