package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public final class CoachSettingsDisplayTest {
    @Test public void knownModelWordsAndShortVersions() {
        Set<String> words = new HashSet<>(CoachSettings.KNOWN_MODEL_WORDS);
        words.addAll(List.of("gemini", "x"));
        for (String model : List.of("claude-opus-5-5", "gpt-6.2-sol-2026-10-01",
                "claude-sonnet-9-20261001", "gpt-6.9-sol", "gpt-4o-mini", "o4-mini", "o12-mini",
                "claude-haiku-v2.1", "claude-opus-5-5-preview", "o4-mini-instruct",
                "gpt-4.1", "gemini-2.5", "x-12.34", "1234", "claude-sonnet-1234-preview",
                "gpt-4.1-mini", "claude-sonnet-20251001", "claude-sonnet-2026-10-01",
                "claude-" + "preview-".repeat(50) + "latest")) {
            assertEquals(model, CoachSettings.displayModel(model, Set.of(), words));
        }
    }

    @Test public void unknownOrInvalidWordsUsePlaceholder() {
        for (String model : List.of("gpt-12.345-mini", "4.12345", "12345", "1.2.3.4.5",
                ".1234", "1234.", "1..23", "claude-sonnet-12345-preview", "gpt-4.12345-mini",
                "claude-haiku-v12345", "o12345-mini", "claude-sonnet-20251301", "claude-123456789",
                "", "gpt--mini", "gpt-mini-", "GPT-mini", " gpt", "claude_haiku", "claude-가",
                "gpt-6\t", "gpt-minix", "gpt-q", "claude-qmvtrpxznswkcjh", "claude-qmvtrpxznswkcjhf",
                "gpt-a1b2c3d4e5f6g7h8", "claude-qmvtrpxz.nswkcj")) {
            assertEquals("저장된 모델", CoachSettings.displayModel(model, Set.of(), CoachSettings.KNOWN_MODEL_WORDS));
        }
    }

    @Test public void hyphenatedDateIsValidatedAsOneWord() {
        assertEquals("저장된 모델", CoachSettings.displayModel("claude-sonnet-2026-02-30",
                Set.of(), CoachSettings.KNOWN_MODEL_WORDS));
        String leapDay = "claude-sonnet-2024-02-29";
        assertEquals(leapDay, CoachSettings.displayModel(leapDay, Set.of(), CoachSettings.KNOWN_MODEL_WORDS));
    }

    @Test public void exactCatalogMembershipAdmitsNewNames() {
        String listed = "claude-anniversary-9";
        for (String model : List.of(listed, "gpt-12.345-mini")) {
            assertEquals(model, CoachSettings.displayModel(model, Set.of(model), CoachSettings.KNOWN_MODEL_WORDS));
            assertEquals("저장된 모델", CoachSettings.displayModel(model,
                    Set.of(model.substring(0, model.length() - 1)), CoachSettings.KNOWN_MODEL_WORDS));
        }
    }

    @Test public void displayEffortsExposeOnlyKnownLevelsInOrder() {
        for (String level : CoachModels.LEVELS) assertEquals(level, CoachSettings.displayEffort(level));
        assertNull(CoachSettings.displayEffort(null));
        for (String value : List.of("medium ", "HIGH", "custom")) {
            assertEquals("저장된 추론 수준", CoachSettings.displayEffort(value));
        }
        assertEquals(List.of("none", "high"),
                CoachSettings.displayEfforts(List.of("high", "custom", "none", "high")));
    }

    @Test public void catalogRejectsEchoesAndUsesIdsInsteadOfProviderLabels() {
        var vendor = CoachModels.Vendor.ANTHROPIC;
        String fixture = "synthetic-fiftyfixture-12345-only";
        String newName = "claude-anniversary-9";
        var models = CoachModelCatalog.accept(vendor, List.of(
                new CoachModels.Choice(newName, fixture, List.of("low", "fiftyfixture", "high"), true),
                new CoachModels.Choice("claude-sonnet-fiftyfixture", "synthetic", List.of(), false),
                new CoachModels.Choice("claude-sonnet-12345-preview", "synthetic", List.of(), false),
                new CoachModels.Choice(newName, "duplicate", List.of("max"), false)), fixture);
        assertEquals(List.of(new CoachModels.Choice(newName, newName, List.of("low", "high"), true)), models);
    }
}
