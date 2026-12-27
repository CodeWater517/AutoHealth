package dev.autohealth.app

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class FoodPresetsTest {
    private val day = LocalDate.of(2026, 12, 27)
    private val egg = foodByName.getValue("水煮鸡蛋")
    private val milk = foodByName.getValue("全脂牛奶")

    @Test fun catalogReferencesAndNamesAreUniqueAndUsable() {
        val foods = foodGroups.values.flatten()
        assertEquals(8, foodGroups.size)
        assertEquals(96, foods.size)
        assertEquals(foods.size, foodByName.size)
        assertEquals(foods.size, foods.map { it.reference }.distinct().size)
        foods.forEach { food ->
            assertTrue(food.reference.matches(Regex("[0-9]{6}|[A-Z][0-9]{7}")))
            assertTrue(food.size > 0 && food.kcal in 0..900)
            assertTrue(listOf(food.fat, food.protein, food.carbs).all { it in 0.0..100.0 })
            for (portion in listOf(FoodPortion(food), FoodPortion.parse(food, "125.75", true)!!)) {
                assertEquals(listOf(portion), parsePortions(portion.label))
            }
        }
    }

    @Test fun searchWorksAcrossTabsByAliasOrFoodGroup() {
        assertEquals(foodGroups.getValue("主食"), searchFoods("  ", "主食"))
        assertEquals(listOf("番茄"), searchFoods(" 西红柿 ", "肉蛋水产").map { it.name })
        assertTrue(egg in searchFoods("EGG", "全部"))
        assertTrue(milk in searchFoods("奶豆", "主食"))
        assertTrue(searchFoods("无此食物", "全部").isEmpty())
        assertEquals(96, searchFoods("", "全部").size)
    }

    @Test fun estimatesTwoEggsAndMilkFromEdibleMassThenRoundsOnce() {
        val portions = listOf(FoodPortion.parse(egg, "2", false)!!, FoodPortion.parse(milk, "250", true)!!)
        val fill = portions.estimate()
        assertEquals("水煮鸡蛋 2个、全脂牛奶 250ml", fill.name)
        assertEquals(307.5, fill.kcal!!, 0.0001)
        assertEquals(20.5, fill.protein!!, 0.0001)
        assertEquals(13.1, fill.carbs!!, 0.0001)
        assertEquals(18.8, fill.fat!!, 0.0001)
        assertEquals(portions, parsePortions(fill.name))
        assertEquals(250.0, FoodPortion(milk).grams.toDouble(), 0.0001)
        val halfBowl = listOf(FoodPortion.parse(foodByName.getValue("米饭"), ".5", false)!!).estimate()
        assertEquals(97.5, halfBowl.kcal!!, 0.0001)
    }

    @Test fun invalidOrAmbiguousPortionsDoNotChangeTheMeal() {
        for (value in listOf("", ".", "-1", "+1", "0", "0.00", "0.001", "NaN", "Infinity", "1e3", "10001")) {
            assertNull(value, FoodPortion.parse(egg, value, true))
        }
        assertNull(FoodPortion.parse(milk, "40.01", false))
        assertNotNull(FoodPortion.parse(milk, "40", false))
        assertEquals("水煮鸡蛋 0.5个", FoodPortion.parse(egg, "0,5", false)!!.label)
        for (value in listOf("水煮鸡蛋", "水煮鸡蛋 1", "水煮鸡蛋 1碗", "水煮鸡蛋 1个、未知 1个", "米饭 1碗、米饭 2碗")) {
            assertTrue(value, parsePortions(value).isEmpty())
        }
    }

    @Test fun selectedMealUsesExistingNutritionWireFormatAndCanBeCorrected() {
        val fill = listOf(FoodPortion(egg), FoodPortion(milk)).estimate()
        val draft = RecordDraft.from(null, day)
        draft.update("meal", "早餐")
        draft.update("notes", "运动后")
        assertFalse(draft.wouldReplaceMeal(fill))
        draft.applyMeal(fill)
        val entry = draft.entry(Kind.Food, false, null).copy(timezone = "Asia/Shanghai")
        assertEquals(FOOD_SOURCE, entry.source)
        assertEquals("早餐", entry.meal)
        assertEquals("运动后", entry.notes)
        assertEquals(day, entry.date)
        assertEquals(entry, readEntry(entry.id, "nutrition", entry.toData()))
        val reopened = RecordDraft.from(entry, day)
        assertEquals(fill, reopened.foodPortions().estimate())
        reopened.update("amount", "220")
        assertTrue(reopened.wouldReplaceMeal(fill))
        val revised = reopened.entry(Kind.Food, false, entry)
        assertEquals("食物库估算（已调整）", revised.source)
        assertEquals(220.0, revised.amount!!, 0.0001)
        assertEquals(entry.id, revised.id)
    }

    @Test fun repeatKeepsUnknownsBlankWithoutCopyingNotesDateOrIdentity() {
        val earlier = Entry(kind = Kind.Food, date = day.minusDays(2), name = "早餐", meal = "早餐",
            notes = "旧备注", amount = null, protein = 0.0)
        val draft = RecordDraft.from(null, day)
        draft.applyMeal(earlier.asMealFill())
        val result = draft.entry(Kind.Food, false, null)
        assertEquals(day, result.date)
        assertNotEquals(earlier.id, result.id)
        assertEquals("", result.notes)
        assertEquals("早餐", result.meal)
        assertNull(result.amount)
        assertNull(result.fat)
        assertEquals(0.0, result.protein!!, 0.0001)
        assertEquals("", draft["amount"])
    }

    @Test fun replacingPhotoOrManualInputRequiresConfirmationAndKeepsContext() {
        val saved = Entry(kind = Kind.Food, date = day, name = "鸡蛋", amount = 78.0, meal = "午餐",
            source = "图片识别", notes = "配餐")
        val draft = RecordDraft.from(saved, day)
        val replacement = listOf(FoodPortion(egg)).estimate().copy(meal = "早餐")
        assertTrue(draft.wouldReplaceMeal(replacement))
        assertEquals(saved, draft.entry(Kind.Food, false, saved))
        draft.applyMeal(replacement)
        assertEquals("午餐", draft["meal"])
        assertEquals(saved.id, draft["id"])
        assertEquals("配餐", draft["notes"])
        val partial = RecordDraft.from(null, day)
        partial.update("fat", "1.2")
        assertTrue(partial.wouldReplaceMeal(replacement))
    }

    @Test fun recentAndFrequentMealsExcludeTheCurrentAndNonFoodEntries() {
        val now = Entry(kind = Kind.Food, name = "牛奶", date = day, amount = 160.0)
        val earlier = now.copy(id = "old", date = day.minusDays(1), amount = 140.0)
        val only = now.copy(id = "once", name = "酸奶", date = day.minusDays(2))
        val other = now.copy(id = "other", kind = Kind.Health)
        val rows = listOf(earlier, only, now, other)
        assertEquals(MealHistory(listOf(now, only), listOf(now)), mealHistory(rows, "new"))
        assertEquals(MealHistory(listOf(earlier, only), emptyList()), mealHistory(rows, now.id))
    }

    @Test fun personalOrderPrioritizesRecognizedIngredientsWithoutDuplicatesOrFuzzyMatches() {
        val frequent = Entry(kind = Kind.Food, name = "蓝莓 1份、苹果 1个", date = day, source = FOOD_SOURCE)
        val history = mealHistory(listOf(
            frequent.copy(id = "old", date = day.minusDays(2)),
            frequent.copy(id = "another", name = "苹果味茶", source = "手动记录"),
            frequent.copy(id = "custom", name = "草莓", source = "手动记录"),
            frequent
        ), "new")
        val foods = searchFoods("", "", history)
        assertEquals(listOf("蓝莓", "苹果", "草莓"), foods.take(3).map { it.name })
        assertEquals(foodByName.size, foods.size)
        assertEquals(foodGroups["主食"], searchFoods("", "主食", history))
    }

    @Test fun wholeCatalogDoesNotTruncateToFitOneRecord() {
        val selection = foodByName.values.map { FoodPortion(it) }
        val meal = selection.estimate()
        assertTrue(meal.name.length > MAX_MEAL_NAME)
        assertEquals(selection, parsePortions(meal.name))
    }
}
