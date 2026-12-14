package org.adaptivefit.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.adaptivefit.mobile.MealLog.Basis;
import org.adaptivefit.mobile.MealLog.Food;
import org.adaptivefit.mobile.MealLog.FoodInput;
import org.adaptivefit.mobile.MealLog.Meal;
import org.adaptivefit.mobile.MealPhotoResult.Candidate;
import org.adaptivefit.mobile.MealPhotoResult.Kind;
import org.junit.Test;

public final class MealPhotoHistoryTest {
    private static final LocalDate DAY = LocalDate.of(2026, 11, 14);

    @Test public void ranksEachActualPortionAcrossMealsAndUsesStableTies() {
        var photo = List.of(photo("두부 부침"));
        Food recent = food("두부·부침", "75", "g", Basis.UNSPECIFIED);
        Food frequent = food("두부부침", "50", "g", Basis.UNSPECIFIED);
        Food dry = food("두부부침", "50", "g", Basis.DRY);
        Food unit = food("두부부침", "50", "mL", Basis.UNSPECIFIED);
        var history = new MealPhotoHistory(List.of(
                meal(4, DAY, recent, recent, recent, recent, unit, dry),
                meal(3, DAY.minusDays(1), frequent),
                meal(2, DAY.minusDays(2), frequent),
                meal(1, DAY.minusDays(3), frequent)), photo);
        var choices = history.choices("두부-부침", Kind.FOOD);
        assertEquals(List.of(frequent, recent, unit), List.of(choices.get(0).food(), choices.get(1).food(), choices.get(2).food()));
        assertEquals(3, choices.get(0).meals());
        assertEquals(1, choices.get(1).meals());
        assertEquals(1, choices.get(2).meals());
        assertEquals(4, history.suggestion().meal().id());
        assertTrue(history.choices("전혀 다른 한입", Kind.FOOD).isEmpty());

        var separated = new MealPhotoHistory(List.of(meal(7, DAY, frequent, dry, dry)), photo)
                .choices("두부부침", Kind.FOOD);
        assertEquals(2, separated.size());
        assertEquals(Basis.DRY, separated.get(1).food().basis());
        assertEquals(1, separated.get(1).meals());
    }

    @Test public void scoresUniqueCombinationKeysAndRequiresHalfOfBothSets() {
        List<Candidate> photo = List.of(photo("두부부침"), photo("두부·부침"), photo("두부 부침"),
                photo("현미밥"), sauce("토마토케첩"), photo("당근"));
        Food tofu = gram("두부부침"), oats = food("귀리_겉귀리_도정_생것", "45", "g", Basis.DRY);
        Food soy = food("두유", "175", "mL", Basis.UNSPECIFIED), cucumber = gram("오이");
        var linked = meal(2, DAY.minusDays(1), tofu, oats, soy, cucumber);
        var unrelated = meal(3, DAY, gram("버섯"), gram("귀리"), gram("오이"));
        var history = new MealPhotoHistory(List.of(unrelated, linked), photo);
        assertEquals(linked, history.suggestion().meal());
        assertEquals(2, history.suggestion().overlap());
        assertEquals(1, history.suggestion().exactNames());
        assertEquals(oats, history.choices("현미밥", Kind.FOOD).get(0).food());
        assertNull(new MealPhotoHistory(List.of(meal(2, DAY, tofu, oats, soy, cucumber, gram("감자"))), photo).suggestion());
        List<Candidate> larger = new ArrayList<>(photo);
        larger.add(photo("양배추"));
        assertNull(new MealPhotoHistory(List.of(linked), larger).suggestion());
        assertNull(new MealPhotoHistory(List.of(unrelated), photo).suggestion());

        var onlyRoleMatches = meal(8, DAY, gram("귀리"), gram("고추장"));
        assertNull(new MealPhotoHistory(List.of(onlyRoleMatches),
                List.of(photo("귀리"), sauce("고추장"))).suggestion());
        assertNull(new MealPhotoHistory(List.of(meal(10, DAY, gram("귀리"), gram("현미밥"))),
                List.of(photo("귀리"), photo("귀리"))).suggestion());
        assertNotNull(new MealPhotoHistory(List.of(meal(11, DAY, gram("귀리"), gram("귀리"))),
                List.of(photo("귀리"), photo("귀 리"))).suggestion());
    }

    @Test public void splitRowsWithConflictingKindsContributeOneKeyAndOilDoesNotAnchor() {
        var meal = meal(1, DAY, gram("두부부침"), gram("스리라차"), gram("비트"), gram("브로콜리"));
        List<Candidate> photo = List.of(photo("두부부침"), photo("합성양념"), sauce("합성 양념"),
                photo("당근"), photo("오이"));
        var suggested = new MealPhotoHistory(List.of(meal), photo).suggestion();
        assertNotNull(suggested);
        assertEquals(2, suggested.overlap());
        var oil = new Candidate("조리유", Kind.OIL, BigDecimal.ONE, false, false, false);
        assertNull(new MealPhotoHistory(List.of(meal(2, DAY, gram("조리유"), gram("귀리"))),
                List.of(oil, photo("현미밥"))).suggestion());
    }

    @Test public void photoCorrectionRanksEligibleMealsAndDoesNotQualifyUnrelatedMeals() {
        Food marker = corrected(gram("두부부침"));
        var ordinary = meal(3, DAY, gram("두부부침"), gram("현미밥"));
        var olderCorrected = meal(2, DAY.minusDays(1), marker, gram("귀리"));
        var unrelatedCorrected = meal(4, DAY, corrected(gram("달걀")), gram("귀리"));
        List<Candidate> photo = List.of(photo("두부부침"), photo("현미밥"));
        assertEquals(olderCorrected, new MealPhotoHistory(List.of(unrelatedCorrected, ordinary, olderCorrected), photo)
                .suggestion().meal());
        var editedWithoutMarker = meal(2, DAY.minusDays(1), gram("두부부침"), gram("귀리"));
        var afterEdit = new MealPhotoHistory(List.of(unrelatedCorrected, editedWithoutMarker), photo);
        assertFalse(afterEdit.suggestion().corrected());
        assertEquals(editedWithoutMarker, afterEdit.suggestion().meal());
        assertNull(new MealPhotoHistory(List.of(unrelatedCorrected), photo).suggestion());
    }

    @Test public void wholeSelectionDeduplicatesProtectsAndKeepsActualUnitsWithoutLineage() {
        Food protectedFood = food("합성 수프", "200", "mL", Basis.UNSPECIFIED);
        Food confirmed = corrected(food("두부부침", "1.5", "인분", Basis.UNSPECIFIED));
        var result = MealPhotoHistory.wholeMeal(meal(1, DAY, protectedFood,
                confirmed, gram("두부·부침"), food("귀리", "40", "g", Basis.DRY)),
                Set.of(MealPhotoHistory.key("합성-수프")), 1);
        assertTrue(result.available());
        assertEquals(2, result.skipped());
        assertEquals(List.of("인분", "g"), List.of(result.rows().get(0).unit(), result.rows().get(1).unit()));
        assertEquals(Basis.DRY, result.rows().get(1).basis());
        assertTrue(result.rows().stream().allMatch(row -> row.fromHistory() && !row.fromPhoto() && !row.corrected()));
        List<Food> foods = new ArrayList<>();
        for (int i = 0; i < 21; i++) foods.add(gram("합성 식품 " + i));
        assertTrue(MealPhotoHistory.wholeMeal(meal(1, DAY, foods.subList(0, 20).toArray(Food[]::new)),
                Set.of(), 0).available());
        assertFalse(MealPhotoHistory.wholeMeal(meal(1, DAY, foods.toArray(Food[]::new)), Set.of(), 0).available());
        assertFalse(MealPhotoHistory.wholeMeal(meal(1, DAY, foods.subList(0, 20).toArray(Food[]::new)),
                Set.of(), 1).available());
        assertFalse(MealPhotoHistory.wholeMeal(meal(1, DAY, gram("길".repeat(161))), Set.of(), 0).available());
    }

    @Test public void comparesIndividualHistoryToOriginalPhotoSnapshot() {
        var origin = new MealPhotoResult.Origin("귀리", new BigDecimal("75"));
        assertFalse(MealPhotoResult.Row.reviewed("귀리", new BigDecimal("75.00"), "g", Basis.UNSPECIFIED,
                true, origin).corrected());
        for (var row : List.of(
                MealPhotoResult.Row.reviewed("귀리", new BigDecimal("50"), "g", Basis.UNSPECIFIED, true, origin),
                MealPhotoResult.Row.reviewed("오트밀", new BigDecimal("75"), "g", Basis.UNSPECIFIED, true, origin),
                MealPhotoResult.Row.reviewed("귀리", new BigDecimal("75"), "mL", Basis.UNSPECIFIED, true, origin),
                MealPhotoResult.Row.reviewed("귀리", new BigDecimal("75"), "g", Basis.DRY, true, origin),
                MealPhotoResult.Row.reviewed("귀리", new BigDecimal("75"), "g", Basis.UNSPECIFIED, true,
                        new MealPhotoResult.Origin("귀리", null)))) {
            assertTrue(row.fromPhoto());
            assertTrue(row.corrected());
            assertTrue(MealPhotoResult.validRow(row));
        }
        assertNull(MealPhotoHistory.Target.read("wrong date", 1));
        assertNull(MealPhotoHistory.Target.read(DAY.toString(), -1));
        assertEquals(new MealPhotoHistory.Target(DAY, 0), MealPhotoHistory.Target.read(DAY.toString(), 0));
        assertEquals(new MealPhotoHistory.Target(DAY, 7), MealPhotoHistory.Target.read(DAY.toString(), 7));
    }

    private static Candidate photo(String name) {
        return new Candidate(name, Kind.FOOD, new BigDecimal("75"), false, false, false);
    }

    private static Candidate sauce(String name) {
        return new Candidate(name, Kind.SAUCE, new BigDecimal("12"), false, false, false);
    }

    private static Meal meal(long id, LocalDate day, Food... foods) {
        return new Meal(id, new MealLog.Entry(day, MealLog.Slot.BREAKFAST, List.of(foods)),
                ZoneOffset.UTC, Instant.EPOCH);
    }

    private static Food corrected(Food food) {
        var source = new MealLog.Source(null, null, null, null, null, null, null,
                MealPhotoResult.CONFIRMED, MealPhotoResult.CORRECTED);
        return new Food(food.name(), food.amount(), food.unit(), food.method(), food.nutrients(), source, food.basis());
    }

    private static Food gram(String name) {
        return food(name, "50", "g", Basis.UNSPECIFIED);
    }

    private static Food food(String name, String amount, String unit, Basis basis) {
        return new FoodInput(name, amount, unit, null, basis).confirmedFood();
    }
}
