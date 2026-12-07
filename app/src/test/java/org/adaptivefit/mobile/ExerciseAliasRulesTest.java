package org.adaptivefit.mobile;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.junit.Assert.*;

public class ExerciseAliasRulesTest {
    private static final UnaryOperator<String> NORMAL = UnaryOperator.identity();
    private static final String NAME = "My Fly";
    private static final Map<String, ExerciseAliasRules.Link> LINKS = Collections.singletonMap(
            "moonarc", new ExerciseAliasRules.Link("Moon Arc", NAME));
    private static final List<ExerciseCatalog.Entry> VISIBLE = Collections.singletonList(
            new ExerciseCatalog.Entry(NAME, null, false));

    @Test public void remembersOnlyAnExerciseLabel() {
        for (String label : new String[]{"Moon Arc", "CHEST FLY", "체스트 플라이", "X-1"}) {
            assertTrue(label, ExerciseAliasRules.valid(label, NORMAL));
        }
        for (String label : new String[]{"", "  ", "Life Fitness", "라이프 피트니스", "Technogym", "Matrix",
                "Hammer Strength", "123", "Serial 123", "Moon Arc SERIAL 87362941", "Moon Serial-42 Arc",
                "Moon Arc 일련번호 123", "Life Fitness Chest Fly", "LEG PRESS + SQUAT",
                "Chest Fly / Rear Delt", "Fly AND Row", "Fly & Row", "Dual Fly", "Pectoral Fly Rear Deltoid",
                "Leg Press Squat", "Fly\nRow", "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvw"}) {
            assertFalse(label, ExerciseAliasRules.valid(label, NORMAL));
        }
    }

    private static ExerciseNameMatcher.Result resolve(List<List<String>> blocks,
            List<ExerciseCatalog.Entry> catalog, ExerciseNameMatcher.Result ordinary) {
        return ExerciseAliasRules.resolve(blocks, LINKS, catalog, ordinary, NORMAL);
    }

    @Test public void exactPlateOverridesSingleCandidateButNotAmbiguity() {
        ExerciseNameMatcher.Result other = new ExerciseNameMatcher.Result("Other");
        List<List<String>> lines = Collections.singletonList(Arrays.asList("Life Fitness", "MOON", "ar C", "Serial 45"));
        assertEquals(NAME, resolve(lines, VISIBLE, other).exercise);
        assertSame(ExerciseNameMatcher.Result.HIDDEN, resolve(lines, VISIBLE, ExerciseNameMatcher.Result.HIDDEN));
        assertSame(ExerciseNameMatcher.Result.CONFLICT, resolve(lines, VISIBLE, ExerciseNameMatcher.Result.CONFLICT));
        assertSame(ExerciseNameMatcher.Result.HIDDEN, resolve(lines, Collections.emptyList(), other));
        assertSame(ExerciseNameMatcher.Result.HIDDEN, resolve(lines, Collections.singletonList(
                new ExerciseCatalog.Entry(NAME, null, true)), other));
    }

    @Test public void separateLineAliasesCannotBeSilentlyCombined() {
        Map<String, ExerciseAliasRules.Link> links = new java.util.HashMap<>(LINKS);
        links.put("moon", new ExerciseAliasRules.Link("Moon", "A"));
        links.put("arc", new ExerciseAliasRules.Link("Arc", "B"));
        assertSame(ExerciseNameMatcher.Result.CONFLICT, ExerciseAliasRules.resolve(
                Collections.singletonList(Arrays.asList("Moon", "Arc")), links, VISIBLE,
                ExerciseNameMatcher.Result.UNKNOWN_PLATE, NORMAL));
        assertEquals(NAME, ExerciseAliasRules.resolve(Collections.singletonList(Collections.singletonList("Moon Arc")),
                links, VISIBLE, ExerciseNameMatcher.Result.UNKNOWN_PLATE, NORMAL).exercise);
    }

    @Test public void shortAliasDoesNotSuppressUnrelatedCatalogName() {
        ExerciseNameMatcher.Result squat = new ExerciseNameMatcher.Result("스쿼트");
        assertSame(squat, ExerciseAliasRules.resolve(Collections.singletonList(Collections.singletonList("Squat")),
                Collections.singletonMap("a", new ExerciseAliasRules.Link("A", NAME)), VISIBLE, squat, NORMAL));
    }

    @Test public void refusesPartialOrMixedPlatesWithoutShapeFallback() {
        for (List<List<String>> input : Arrays.asList(Collections.singletonList(Arrays.asList("MOON ARC", "Leg Press")),
                Arrays.asList(Collections.singletonList("MOON"), Collections.singletonList("ARC")),
                Collections.singletonList(Collections.singletonList("Moon Arc / Rear Delt")))) {
            assertSame(ExerciseNameMatcher.Result.CONFLICT, resolve(input, VISIBLE,
                    new ExerciseNameMatcher.Result("레그 프레스")));
        }
        assertSame(ExerciseNameMatcher.Result.NO_NAME,
                resolve(Collections.emptyList(), VISIBLE, ExerciseNameMatcher.Result.NO_NAME));
    }
}
