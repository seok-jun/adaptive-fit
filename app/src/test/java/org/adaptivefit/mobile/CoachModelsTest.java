package org.adaptivefit.mobile;

import static org.junit.Assert.*;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class CoachModelsTest {
    private static final List<String> SIXTH = Arrays.asList("low", "medium", "high", "xhigh", "max");
    private static final List<String> FULL = Arrays.asList("none", "low", "medium", "high", "xhigh", "max");
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test public void openAiOffersSourcedEffortsPerModel() {
        for (String id : new String[]{"gpt-6.2-sol", "gpt-6.2-astra", "gpt-6-astra", "gpt-6.1-sol",
                "gpt-6.2-sol-2026-10-01"}) {
            assertEquals(id, SIXTH, CoachModels.openAi(id).efforts());
        }
        for (String id : new String[]{"gpt-6.1-terra", "gpt-6-luna", "gpt-6-sol", "gpt-5.6", "gpt-5.6-sol",
                "gpt-5.6-terra", "gpt-5.6-luna", "gpt-5.6-sol-2026-09-01"}) {
            assertEquals(id, FULL, CoachModels.openAi(id).efforts());
        }
        for (String id : new String[]{"gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.2"}) {
            assertEquals(id, Arrays.asList("none", "low", "medium", "high", "xhigh"), CoachModels.openAi(id).efforts());
        }
        assertEquals(Arrays.asList("minimal", "low", "medium", "high"), CoachModels.openAi("gpt-5-mini").efforts());
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-4.1").efforts());
        // The vendor-wide list is not handed to every model, and "ultra" is not a public API option.
        assertFalse(CoachModels.openAi("gpt-5").efforts().contains("xhigh"));
        assertFalse(CoachModels.openAi("gpt-6.2-sol").efforts().contains("ultra"));
    }

    @Test public void unknownMembersOfDocumentedFamiliesGetDefaultOnly() {
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-6.3-sol").efforts());
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-5.9-mini").efforts());
        assertEquals(Collections.emptyList(), CoachModels.openAi("gpt-5.7-terra").efforts());
    }

    @Test public void catalogRejectsShortKeyNumbersSplitByModelSeparators() {
        for (int sample : new int[]{783_62, 783_629, 7_836_291}) {
            String token = Integer.toString(sample);
            String first = token.substring(0, 2);
            String middle = token.substring(2, 4);
            String last = token.substring(4);
            var vendor = CoachModels.Vendor.ANTHROPIC;
            List<String> ids = List.of("claude-sonnet-" + token, "claude-sonnet-" + first + "." + middle + "." + last,
                    "claude-sonnet-" + first + "-" + middle + "-" + last,
                    "claude-sonnet-" + first + "." + middle + "-" + last, "claude-sonnet-9-2026-10-01");
            List<CoachModels.Choice> choices = ids.stream()
                    .map(id -> new CoachModels.Choice(id, id, List.of(), false)).toList();
            List<CoachModels.Choice> accepted = CoachModelCatalog.accept(vendor, choices, "fixture-" + token + "-end");
            assertEquals("only the ordinary date ID should remain", 1, accepted.size());
            assertTrue("ordinary date ID removed", ids.get(4).equals(accepted.get(0).id()));
        }
    }

    @Test public void catalogPreservesOpenAiSnapshotWhenTheKeyNumberOverlapsItsDate() {
        String date = "2025-04-14";
        String token = date.replace("-", "").substring(0, 6);
        List<CoachModels.Choice> choices = List.of(CoachModels.openAi("gpt-4.1"),
                CoachModels.openAi("gpt-4.1-" + date));
        assertTrue("OpenAI snapshot date overlap removed a valid choice",
                choices.equals(CoachModelCatalog.accept(CoachModels.Vendor.OPENAI, choices, "fixture-" + token + "-end")));
    }

    @Test public void catalogExemptsOnlyMatchesWhollyWithinOneValidCalendarDate() {
        String prefix = "claude-sonnet-9-";
        String date = "2025-02-28";
        String compact = date.replace("-", "");
        String invalidDate = "2025-02-29";
        List<String> safe = List.of(prefix + date, prefix + compact);
        for (int length = 5; length <= 7; length++) {
            String token = compact.substring(0, length);
            String split = token.substring(0, 2) + "." + token.substring(2, 4) + "-" + token.substring(4);
            List<String> ids = List.of(safe.get(0), safe.get(1), prefix + invalidDate,
                    prefix + invalidDate.replace("-", ""), prefix + split, prefix + date + "-" + split,
                    prefix + "v" + compact, prefix + compact + ".1");
            assertTrue("valid dates, invalid dates, or a second reflected occurrence were misclassified",
                    safe.equals(catalogIds(ids, token)));
        }
        assertTrue("a match starting inside the date removed a valid choice",
                safe.equals(catalogIds(safe, compact.substring(2))));

        String acrossVersionAndDate = "9" + compact.substring(0, 5);
        assertTrue("match crossing a version and a date was accepted",
                catalogIds(List.of(prefix + date), acrossVersionAndDate).isEmpty());
        String acrossDates = compact.substring(5) + compact.substring(0, 3);
        assertTrue("match crossing two dates was accepted",
                catalogIds(List.of(prefix + date + "-" + compact), acrossDates).isEmpty());
        assertTrue("eight-character key fragments remain excluded even in dates",
                catalogIds(safe, compact).isEmpty());
    }

    private static List<String> catalogIds(List<String> ids, String token) {
        List<CoachModels.Choice> choices = ids.stream()
                .map(id -> new CoachModels.Choice(id, id, List.of(), false)).toList();
        return CoachModelCatalog.accept(CoachModels.Vendor.ANTHROPIC, choices, "fixture-" + token + "-end")
                .stream().map(CoachModels.Choice::id).toList();
    }

    @Test public void passedShutdownDatesRemoveOpenAiModels() {
        assertTrue(CoachModels.shutDown(1_600_000_000, NOW));
        assertTrue(CoachModels.shutDown(NOW.getEpochSecond(), NOW));
        assertFalse(CoachModels.shutDown(4_102_444_800L, NOW));
        assertTrue(CoachModels.shutDown("2026-11-29", NOW));
        assertFalse(CoachModels.shutDown("2026-11-30", NOW));
        assertTrue(CoachModels.shutDown("2026-01-01T00:00:00Z", NOW));
        // Absent or unreadable dates keep the model; the provider decides when it is called.
        assertFalse(CoachModels.shutDown(null, NOW));
        assertFalse(CoachModels.shutDown("soon", NOW));
        assertFalse(CoachModels.shutDown(1.5e9, NOW));
    }

    @Test public void onlyRetiredAnthropicModelsAreDropped() {
        assertTrue(CoachModels.retired("retired"));
        assertFalse(CoachModels.retired("deprecated"));
        assertFalse(CoachModels.retired("active"));
        assertFalse(CoachModels.retired(null));
    }

    @Test public void openAiNeverOffersNonCoachingVariants() {
        for (String id : new String[]{"gpt-image-1", "dall-e-3", "whisper-1", "tts-1", "text-embedding-3-large",
                "gpt-4o-audio-preview", "gpt-realtime", "gpt-4o-realtime-preview", "gpt-5-codex", "gpt-5.1-codex-mini",
                "gpt-5-pro", "gpt-5.2-pro", "gpt-4o-search-preview", "gpt-5-search-api", "computer-use-preview",
                "o3-deep-research", "omni-moderation-latest", "gpt-5-chat-latest", "GPT-6.2-SOL", "gpt-6.2-sol-ultra",
                "davinci-002", "", "ft:gpt-4.1:org::id", "gpt-5.6-sol-realtime", "gpt-6.2-sol-audio",
                "gpt-5.6-codex", "gpt-5.6-pro", "gpt-image-2"}) {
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
