package org.adaptivefit.mobile;

import org.junit.Test;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

public class MealPhotoContractTest {
    @Test public void sensitiveAndLabelsTakePriorityAndEveryWindowMustSucceed() {
        var meal = new MealPhotoClassifier.Scores(.31, .22, .2, .24, .2);
        var edgePerson = new MealPhotoClassifier.Scores(.26, .2, .27, .2, .19);
        var edgeLabel = new MealPhotoClassifier.Scores(.29, .29, .20, .21, .19);
        var room = new MealPhotoClassifier.Scores(.22, .18, .20, .31, .16);
        var ambiguous = new MealPhotoClassifier.Scores(.26, .21, .20, .255, .19);
        var weak = new MealPhotoClassifier.Scores(.22, .21, .20, .20, .19);
        assertEquals(MealPhotoClassifier.Decision.FOOD, MealPhotoClassifier.decide(List.of(meal, room)));
        assertEquals(MealPhotoClassifier.Decision.MANUAL, MealPhotoClassifier.decide(List.of(meal, edgePerson)));
        assertEquals(MealPhotoClassifier.Decision.LABEL, MealPhotoClassifier.decide(List.of(meal, edgeLabel)));
        assertEquals(MealPhotoClassifier.Decision.MANUAL, MealPhotoClassifier.decide(List.of(meal, edgeLabel, edgePerson)));
        assertEquals(MealPhotoClassifier.Decision.MANUAL, MealPhotoClassifier.decide(Arrays.asList(meal, null)));
        assertEquals(MealPhotoClassifier.Decision.MANUAL, MealPhotoClassifier.decide(List.of(room)));
        assertEquals(MealPhotoClassifier.Decision.MANUAL, MealPhotoClassifier.decide(List.of(weak)));
        assertEquals(MealPhotoClassifier.Decision.CONFIRM_FOOD, MealPhotoClassifier.decide(List.of(ambiguous)));
    }

    @Test public void overlapCoversBothAxesAndRejectsUltraWidePhoto() {
        for (boolean horizontal : new boolean[]{true, false}) {
            int width = horizontal ? 400 : 100, height = horizontal ? 100 : 400;
            List<MealPhotoClassifier.Window> windows = MealPhotoClassifier.windows(width, height);
            assertEquals(new MealPhotoClassifier.Window(0, 0, width, height), windows.get(0));
            assertEquals(8, windows.size());
            for (int i = 1; i < windows.size(); i++) {
                var window = windows.get(i);
                assertEquals(horizontal ? (i - 1) * 50 : 0, window.x());
                assertEquals(horizontal ? 0 : (i - 1) * 50, window.y());
                assertEquals(100, window.width());
                assertEquals(100, window.height());
            }
        }
        assertTrue(MealPhotoClassifier.windows(401, 100).isEmpty());
    }

    @Test public void uncertaintyAndImpactSelectQuestionsIndependently() {
        assertEquals(MealPhotoResult.Question.NONE, row(true, true, false).question());
        assertEquals(MealPhotoResult.Question.NONE, row(false, false, true).question());
        assertEquals(MealPhotoResult.Question.NAME, row(true, false, true).question());
        assertEquals(MealPhotoResult.Question.AMOUNT, row(false, true, true).question());
        assertEquals(MealPhotoResult.Question.BOTH, row(true, true, true).question());
    }

    @Test public void shareAndLeftoverComposeAndDirectQuantityOverrides() {
        var visible = new BigDecimal("75");
        assertEquals(new BigDecimal("37.5"), MealPhotoResult.eaten(visible, 50, 0, ""));
        assertEquals(new BigDecimal("18.75"), MealPhotoResult.eaten(visible, 50, 50, ""));
        assertEquals(new BigDecimal("54.375"), MealPhotoResult.eaten(visible, 50, 50, "54.375"));
        assertEquals(new BigDecimal("12.5"), MealPhotoResult.eaten(null, 0, 100, "12.5"));
        assertNull(MealPhotoResult.eaten(null, 100, 0, ""));
        assertNull(MealPhotoResult.eaten(visible, 100, 100, ""));
        assertNull(MealPhotoResult.eaten(visible, 50, 0, "10001"));
        assertFalse(MealPhotoResult.validName("https://example.com"));
    }

    @Test public void exactDocumentAndExactModelAllowLists() {
        String media = "com.android.providers.media.documents";
        String storage = "com.android.externalstorage.documents";
        assertTrue(MealPhotoGate.trustedPackage(media, "com.google.android.providers.media.module"));
        assertFalse(MealPhotoGate.trustedPackage(media, "com.google.android.apps.photos"));
        assertTrue(MealPhotoGate.localId(media, "image:42"));
        assertFalse(MealPhotoGate.localId(media, "cloud:image:42"));
        assertTrue(MealPhotoGate.localId(storage, "primary:DCIM/meal.jpg"));
        assertTrue(MealPhotoGate.localId(storage, "home:meal.jpg"));
        assertFalse(MealPhotoGate.localId(storage, "home:../meal.jpg"));
        assertFalse(MealPhotoGate.localId(storage, "cloud:meal.jpg"));
        assertTrue(MealPhotoProvider.supports(CoachModels.Vendor.OPENAI, "gpt-6.2-sol"));
        assertTrue(MealPhotoProvider.supports(CoachModels.Vendor.ANTHROPIC, "claude-fable-5-2"));
        assertFalse(MealPhotoProvider.supports(CoachModels.Vendor.OPENAI, "gpt-6.2-sol-preview"));
        assertFalse(MealPhotoProvider.supports(CoachModels.Vendor.ANTHROPIC, "gpt-6.2-sol"));
    }

    private static MealPhotoResult.Candidate row(boolean name, boolean amount, boolean impact) {
        return new MealPhotoResult.Candidate("비빔밥", MealPhotoResult.Kind.FOOD, new BigDecimal("75"),
                name, amount, impact);
    }
}
