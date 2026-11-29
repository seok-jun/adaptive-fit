package org.adaptivefit.mobile;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class CoachModelsTest {
    private static final List<String> SIXTH = Arrays.asList("low", "medium", "high", "xhigh", "max");

    @Test public void openAiOffersSourcedEffortsPerModel() {
        assertEquals(SIXTH, CoachModels.openAi("gpt-6.2-sol").efforts());
        assertEquals(SIXTH, CoachModels.openAi("gpt-6.2-astra").efforts());
        assertEquals(SIXTH, CoachModels.openAi("gpt-6.1-terra").efforts());
        assertEquals(SIXTH, CoachModels.openAi("gpt-6-luna").efforts());
        assertEquals(SIXTH, CoachModels.openAi("gpt-6.2-sol-2026-10-01").efforts());
        assertEquals(Arrays.asList("none", "low", "medium", "high", "xhigh"), CoachModels.openAi("gpt-5.2").efforts());
        assertEquals(Arrays.asList("minimal", "low", "medium", "high"), CoachModels.openAi("gpt-5-mini").efforts());
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-4.1").efforts());
        // The vendor-wide list is not handed to every model, and "ultra" is not a public API option.
        assertFalse(CoachModels.openAi("gpt-5").efforts().contains("xhigh"));
        assertFalse(CoachModels.openAi("gpt-6.2-sol").efforts().contains("ultra"));
    }

    @Test public void unknownMembersOfDocumentedFamiliesGetDefaultOnly() {
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-6.3-sol").efforts());
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-5.4-mini").efforts());
    }

    @Test public void openAiNeverOffersNonCoachingVariants() {
        for (String id : new String[]{"gpt-image-1", "dall-e-3", "whisper-1", "tts-1", "text-embedding-3-large",
                "gpt-4o-audio-preview", "gpt-realtime", "gpt-4o-realtime-preview", "gpt-5-codex", "gpt-5.1-codex-mini",
                "gpt-5-pro", "gpt-5.2-pro", "gpt-4o-search-preview", "gpt-5-search-api", "computer-use-preview",
                "o3-deep-research", "omni-moderation-latest", "gpt-5-chat-latest", "GPT-6.2-SOL", "gpt-6.2-sol-ultra",
                "davinci-002", "", "ft:gpt-4.1:org::id"}) {
            assertNull(id, CoachModels.openAi(id));
        }
        assertNull(CoachModels.openAi(null));
    }

    @Test public void anthropicUsesReportedCapabilities() {
        Map<String, Boolean> levels = new HashMap<>();
        levels.put("low", true);
        levels.put("medium", true);
        levels.put("high", true);
        levels.put("xhigh", false);
        levels.put("max", true);
        CoachModels.Choice opus = CoachModels.anthropic("claude-opus-5-5", "Claude Opus 5.5", levels, true, true);
        assertEquals(Arrays.asList("low", "medium", "high", "max"), opus.efforts());
        assertTrue(opus.adaptive());
        assertEquals("Claude Opus 5.5", opus.label());
        // Level flags without the top-level flag, or no capabilities at all, mean the default only.
        assertTrue(CoachModels.anthropic("claude-opus-5-5", null, levels, false, false).efforts().isEmpty());
        CoachModels.Choice bare = CoachModels.anthropic("claude-haiku-5-5", " ", new HashMap<>(), false, false);
        assertTrue(bare.efforts().isEmpty());
        assertEquals("claude-haiku-5-5", bare.label());
        assertNull(CoachModels.anthropic("not-claude", null, levels, true, false));
    }

    @Test public void outputBudgetsAreCappedPerEffort() {
        assertEquals(8192, CoachModels.outputBudget(null));
        assertEquals(4096, CoachModels.outputBudget("low"));
        assertEquals(16384, CoachModels.outputBudget("high"));
        assertEquals(32000, CoachModels.outputBudget("max"));
        assertTrue(CoachModels.selectable(SIXTH, null));
        assertFalse(CoachModels.selectable(Collections.emptyList(), "high"));
    }

    @Test public void httpStatusesBecomeTypedFailures() {
        assertEquals(DailyCoach.Failure.Kind.AUTH, DailyCoach.Failure.forStatus(401).kind);
        assertEquals(DailyCoach.Failure.Kind.AUTH, DailyCoach.Failure.forStatus(403).kind);
        assertEquals(DailyCoach.Failure.Kind.RATE_LIMIT, DailyCoach.Failure.forStatus(429).kind);
        assertEquals(DailyCoach.Failure.Kind.MODEL, DailyCoach.Failure.forStatus(404).kind);
        assertEquals(DailyCoach.Failure.Kind.MODEL, DailyCoach.Failure.forStatus(400).kind);
        assertEquals(DailyCoach.Failure.Kind.SERVER, DailyCoach.Failure.forStatus(307).kind);
        assertEquals(DailyCoach.Failure.Kind.SERVER, DailyCoach.Failure.forStatus(529).kind);
        assertEquals("AUTH", DailyCoach.Failure.forStatus(401).getMessage());
        assertNull(DailyCoach.Failure.of(new IllegalStateException("x")));
    }
}
