package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public final class ExerciseNameMatcherTest {
    private static final String[] CATALOG = {"레그 프레스", "벤치 프레스", "랫 풀다운", "스쿼트"};

    private static String match(String... lines) {
        return ExerciseNameMatcher.match(Collections.singletonList(Arrays.asList(lines)), CATALOG).exercise;
    }

    @Test public void bothLanguagesReturnTheExistingKey() {
        String[] english = {"Leg Press", "ＢＥＮＣＨ-PRESS", "LAT PULL DOWN", "sqUaT"};
        for (int i = 0; i < CATALOG.length; i++) {
            assertEquals(CATALOG[i], match(CATALOG[i]));
            assertEquals(CATALOG[i], match(english[i]));
        }
        assertEquals("랫 풀다운", match("LAT PULLDOWN"));
        assertEquals("랫 풀다운", match("랫풀다운"));
    }

    @Test public void acceptsCompleteAdjacentLinesWithinOneBlockOnly() {
        assertEquals("벤치 프레스", match("SERIAL 123", "BENCH", "PRESS", "벤치 프레스"));
        assertEquals("랫 풀다운", match("LAT", "PULL", "DOWN"));
        List<List<String>> separate = Arrays.asList(Collections.singletonList("LEG"),
                Collections.singletonList("PRESS"));
        assertSame(ExerciseNameMatcher.Result.UNKNOWN_PLATE, ExerciseNameMatcher.match(separate, CATALOG));
    }

    @Test public void ambiguousUnknownAndPartialLabelsProduceNoCandidate() {
        assertNull(match());
        assertNull(match("  "));
        assertNull(match("PRESS"));
        assertNull(match("SQUATTING"));
        assertNull(match("NEW LEG PRESS MACHINE"));
        assertNull(match("레그 프레스", "BENCH PRESS"));
        assertSame(ExerciseNameMatcher.Result.CONFLICT, ExerciseNameMatcher.match(Arrays.asList(Collections.singletonList("SQUAT"),
                Collections.singletonList("LEG PRESS")), CATALOG));
        assertSame(ExerciseNameMatcher.Result.UNKNOWN_PLATE, ExerciseNameMatcher.match(Collections.singletonList(Collections.singletonList("SQUAT")),
                new String[]{"벤치 프레스"}));
    }

    @Test public void acceptsOnlyBordersOutsideTheWholeLabel() {
        assertEquals("랫 풀다운", match("랫 풀다운 |"));
        assertEquals("벤치 프레스", match("| BENCH PRESS |"));
        assertEquals("랫 풀다운", match("|| LAT", "PULL DOWN ||"));
        assertNull(match("랫 풀"));
        assertNull(match("LAT|PULLDOWN"));
        assertNull(match("LAT |", "PULLDOWN"));
        assertNull(match("LAT", "| PULLDOWN"));
        assertNull(match("BENCH PRESS 2"));
        assertNull(match("NEW BENCH PRESS"));
        assertNull(match("SQUAT!"));
        assertNull(match("| LEG PRESS", "BENCH PRESS |"));
    }

    @Test public void onlyAbsentTextAllowsShapeInference() {
        for (String label : new String[]{"Life Fitness", "LEG EXTENSION", "펙덱 플라이", "Unknown",
                "PECTORAL FLY / REAR DELTOID"}) {
            assertSame(ExerciseNameMatcher.Result.UNKNOWN_PLATE,
                    ExerciseNameMatcher.match(Collections.singletonList(Collections.singletonList(label)), CATALOG));
        }
        assertSame(ExerciseNameMatcher.Result.NO_NAME,
                ExerciseNameMatcher.match(Collections.singletonList(Arrays.asList("  ", "")), CATALOG));
    }

    @Test public void matchesOnlyUnambiguousRegisteredNames() {
        String[] names = {"펙 덱 플라이", "레그 익스텐션", "My Row"};
        for (String label : new String[]{"Life Fitness PEC DECK FLY", "Pectoral Fly", "펙덱 플라이"}) {
            assertEquals(names[0], ExerciseNameMatcher.match(Collections.singletonList(
                    Collections.singletonList(label)), names).exercise);
        }
        assertEquals(names[1], ExerciseNameMatcher.match(Collections.singletonList(
                Arrays.asList("Life Fitness", "LEG", "EXTENSION")), names).exercise);
        assertEquals(names[2], ExerciseNameMatcher.match(Collections.singletonList(
                Arrays.asList("MY", "row")), names).exercise);
        assertNull(ExerciseNameMatcher.match(Collections.singletonList(
                Arrays.asList("PECTORAL FLY", "REAR DELTOID")), names).exercise);
        assertNull(ExerciseNameMatcher.match(Collections.singletonList(Collections.singletonList("Pectoral Fly")),
                new String[]{"펙덱 플라이", "Pectoral Fly"}).exercise);
    }

    @Test public void chestFlyDoesNotFallThroughToLegPress() {
        for (List<String> lines : Arrays.asList(Collections.singletonList("체스트 플라이"),
                Arrays.asList("Life Fitness", "CHEST", "FLY"), Collections.singletonList("PECTORAL FLY"))) {
            List<List<String>> blocks = Collections.singletonList(lines);
            ExerciseNameMatcher.Result absent = ExerciseNameMatcher.match(blocks, CATALOG);
            assertFalse(absent.allowsShape());
            assertNull(absent.exercise);
            String[] registered = {"체스트 플라이", "레그 프레스"};
            assertEquals("체스트 플라이", ExerciseNameMatcher.match(blocks, registered).exercise);
        }
        assertNull(match("CHEST FLY", "LEG PRESS"));
        assertNull(match("레그 프레스", "체스트 플라이"));
    }

    @Test public void neverSelectsOnlyOneFragmentOfAMultiLinePlate() {
        assertNull(match("HACK", "SQUAT"));
        assertNull(match("SQUAT", "MACHINE"));
        assertNull(ExerciseNameMatcher.match(Arrays.asList(Collections.singletonList("HACK"),
                Collections.singletonList("SQUAT")), CATALOG).exercise);
        assertNull(ExerciseNameMatcher.match(Collections.singletonList(
                Arrays.asList("PECTORAL FLY /", "REAR DELTOID")), new String[]{"Rear Deltoid"}).exercise);
        assertEquals("Hack Squat", ExerciseNameMatcher.match(Collections.singletonList(
                Arrays.asList("HACK", "SQUAT")), new String[]{"스쿼트", "Hack Squat"}).exercise);
    }
}
